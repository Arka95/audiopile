"""YouTube matching, audio downloads and bounded batch execution."""

from concurrent.futures import Future, ThreadPoolExecutor, as_completed
from dataclasses import asdict, dataclass, replace
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import tempfile
from threading import Lock
from time import perf_counter, sleep

from imageio_ffmpeg import get_ffmpeg_exe
from yt_dlp import YoutubeDL

from ..common.paths import MUSIC_DIR
from .cache import AudioCache
from .inputs import Song, as_song, cache_youtube_urls, unique_songs, video_url
from .metadata import tag_audio
from .retry import DownloadFailure, ErrorCode, RetryHandler, RetryStrategy, classify_failure


DOWNLOADS = MUSIC_DIR
LOG_LOCK = Lock()


@dataclass(frozen=True)
class DownloadResult:
    song: Song
    path: Path | None = None
    youtube_url: str = ""
    error: str | None = None
    cached: bool = False
    attempts: int = 0
    error_code: str | None = None
    return_code: int | None = None
    fallback_used: bool = False


@dataclass(frozen=True)
class BatchResult:
    results: list[DownloadResult]
    elapsed_seconds: float
    bytes_downloaded: int
    log_path: Path

    @property
    def average_mib_per_second(self):
        return self.bytes_downloaded / (1024 * 1024 * self.elapsed_seconds) if self.elapsed_seconds else 0

    @property
    def average_seconds_per_song(self):
        return self.elapsed_seconds / len(self.results) if self.results else 0


def ffmpeg_executable():
    return shutil.which("ffmpeg") or get_ffmpeg_exe()


def _candidate_score(song, entry):
    """Rank fallback results by title, artist, audio attribution and CSV duration.
    Reject weak matches and unwanted recording versions before choosing a result.
    """
    matching_title = re.sub(
        r"[\(\[]\s*(?:feat\.?|ft\.?|from)\b.*?[\)\]]", "", song.title, flags=re.I,
    )
    matching_title = re.sub(r"\b(?:feat\.?|ft\.?)\s+.*$", "", matching_title, flags=re.I)
    title = set(re.findall(r"\w+", matching_title.casefold()))
    artist = set(re.findall(r"\w+", song.artist.casefold()))
    found_title = set(re.findall(r"\w+", (entry.get("title") or "").casefold()))
    found_artist = found_title | set(re.findall(
        r"\w+", (entry.get("channel") or entry.get("uploader") or "").casefold(),
    ))
    title_match = len(title & found_title) / len(title) if title else 0
    artist_match = len(artist & found_artist) / len(artist) if artist else 1
    versions = {"live", "remix", "cover", "karaoke", "slowed", "reverb", "instrumental"}
    requested_versions = title & versions
    if (
        title_match < 0.75 or artist_match < 0.6
        or (found_title & versions) - title - artist
        or not requested_versions <= found_title
    ):
        return -1
    duration = entry.get("duration")
    if song.duration_seconds and isinstance(duration, (int, float)):
        if abs(duration - song.duration_seconds) > max(10, song.duration_seconds * 0.15):
            return -1
    return (
        title_match + artist_match + (0.1 if "official" in found_artist else 0)
        + (0.2 if "audio" in found_title or "topic" in found_artist else 0)
    )


def find_video(song, search_attempt=0, excluded_urls=()):
    """Resolve an explicit video URL or one query variant without nested retries.
    Fallback variants inspect multiple results and require matching attribution.
    """
    song = as_song(song)
    if song.youtube_url:
        return song.youtube_url
    query = " ".join(part.strip() for part in (song.title, song.artist) if part.strip())
    if search_attempt == 1:
        query += " official audio"
    elif search_attempt >= 2:
        title = re.sub(r"\([^)]*\)|\[[^]]*\]", "", song.title).strip()
        query = f"{title} {song.artist} audio".strip()
    with YoutubeDL({
        "quiet": True, "extract_flat": True, "js_runtimes": {"node": {}},
        "socket_timeout": 20, "retries": 0, "extractor_retries": 0,
    }) as search:
        info = search.extract_info(f"ytsearch{5 if search_attempt else 1}:{query}", download=False)
    entries = info.get("entries") if info else None
    candidates = [entry for entry in entries or [] if entry]
    if search_attempt:
        candidates = [
            entry for entry in candidates if _candidate_score(song, entry) >= 0
            and entry.get("availability") not in {"private", "premium_only", "subscriber_only", "needs_auth"}
            and _entry_url(entry) not in excluded_urls
        ]
        candidates.sort(key=lambda entry: _candidate_score(song, entry), reverse=True)
    entry = next(iter(candidates), None)
    if not entry:
        raise DownloadFailure(ErrorCode.NO_MATCH, f"No YouTube match found for {query}.")
    return _entry_url(entry)


def _entry_url(entry):
    """Normalize a search entry into one canonical video URL.
    Stable URLs let fallback search exclude previously blocked video candidates.
    """
    return video_url(
        entry.get("webpage_url") or entry.get("url")
        or f"https://www.youtube.com/watch?v={entry.get('id', '')}"
    )


def download_audio(url, output_dir=DOWNLOADS, song=None, on_bytes=None, _cache=None, fresh=False):
    """Perform one download/conversion attempt and register verified, tagged audio.
    Attach the precise source path to codec failures so recovery can quarantine it.
    """
    url = video_url(url)
    song = as_song(song) if song is not None else Song(youtube_url=url)
    output_dir = Path(output_dir).resolve()
    output_dir.mkdir(parents=True, exist_ok=True)
    song = replace(song, youtube_url=url)
    cache = _cache if _cache is not None else AudioCache(output_dir)
    existing = cache.find(song)
    if existing is not None:
        return existing.path
    signature = (song.title, song.artist, song.album, song.song_id)
    suffix = ""
    if any(signature):
        digest = hashlib.sha256(json.dumps(signature).encode("utf-8")).hexdigest()[:12]
        suffix = f" [{digest}]"
    last_bytes = 0
    source_path = None

    def progress(event):
        nonlocal last_bytes, source_path
        if event.get("filename"):
            source_path = Path(event["filename"]).resolve()
        if event.get("status") == "downloading":
            current = event.get("downloaded_bytes") or 0
            delta = max(0, current - last_bytes)
            last_bytes = current
            if on_bytes is not None:
                on_bytes(delta)

    options = {
        "format": "bestaudio[ext=m4a]/bestaudio",
        "outtmpl": str(output_dir / ("%(title)s [%(id)s]" + suffix + ".%(ext)s")),
        "windowsfilenames": True,
        "noplaylist": True,
        "overwrites": False,
        "final_ext": "mp3",
        "quiet": True,
        "noprogress": True,
        "js_runtimes": {"node": {}},
        "socket_timeout": 20,
        "retries": 0,
        "fragment_retries": 0,
        "extractor_retries": 0,
        "file_access_retries": 0,
        "continuedl": not fresh,
        "ffmpeg_location": ffmpeg_executable(),
        "postprocessors": [{
            "key": "FFmpegExtractAudio", "preferredcodec": "mp3", "preferredquality": "192",
        }],
        "progress_hooks": [progress],
    }
    with YoutubeDL(options) as downloader:
        try:
            info = downloader.extract_info(url, download=True)
        except Exception as error:
            failure = classify_failure(error)
            if failure.code is ErrorCode.INVALID_SOURCE:
                raise DownloadFailure(
                    failure.code, str(error), failure.return_code, source_path,
                ) from error
            raise
        if not info or info.get("_type") == "playlist":
            raise RuntimeError("No individual recording was downloaded.")
        path = Path(downloader.prepare_filename(info)).with_suffix(".mp3").resolve()
    if not path.is_relative_to(output_dir) or not path.is_file() or path.stat().st_size == 0:
        raise RuntimeError("The downloaded audio file could not be verified.")
    tag_audio(path, song, info)
    cache.remember(path)
    return path


def _quarantine_source(failure, output_dir, cache):
    """Preserve exactly the invalid, untracked source identified by the downloader.
    Reject outside/tracked paths and hide quarantined bytes from audio discovery.
    """
    if failure.source_path is None:
        return False
    source = Path(failure.source_path).resolve()
    root = Path(output_dir).resolve()
    if not source.is_relative_to(root) or not source.is_file() or cache.is_tracked_path(source):
        return False
    quarantine = root / ".quarantine"
    quarantine.mkdir(exist_ok=True)
    with tempfile.NamedTemporaryFile(
        dir=quarantine, prefix=source.stem[:100] + source.suffix + ".", suffix=".invalid", delete=False,
    ) as file:
        target = Path(file.name)
    try:
        os.replace(source, target)
    except OSError:
        target.unlink(missing_ok=True)
        raise
    return True


def _download_with_retry(song, output_dir, cache, on_bytes):
    """Apply one per-song retry budget while preserving authoritative cache hits.
    Recover searches and invalid sources without re-downloading tracked audio.
    """
    existing = cache.find(song)
    url = (existing.song.youtube_url if existing else "") or song.youtube_url
    path = existing.path if existing else None
    cached = existing is not None
    if cached and url:
        return DownloadResult(song, path=path, youtube_url=url, cached=True)
    search_attempt = 0
    fresh = False
    excluded_urls = set()

    def operation():
        nonlocal url, path, cached
        if not url:
            url = (
                find_video(
                    replace(song, youtube_url=""), search_attempt=search_attempt,
                    excluded_urls=excluded_urls,
                )
                if search_attempt else find_video(song)
            )
        found = existing or cache.find(replace(song, youtube_url=url))
        if found is not None:
            cached = True
            return found.path
        kwargs = {"_cache": cache}
        if fresh:
            kwargs["fresh"] = True
        return download_audio(url, output_dir, song, on_bytes, **kwargs)

    def recover(strategy, failure):
        nonlocal search_attempt, fresh, url
        if strategy is RetryStrategy.SEARCH:
            if not song.title.strip():
                return False
            if failure.code is ErrorCode.AUTH_REQUIRED and url:
                excluded_urls.add(url)
                url = ""
                fresh = False
            search_attempt += 1
            return True
        if strategy is RetryStrategy.REDOWNLOAD and not cached:
            fresh = _quarantine_source(failure, output_dir, cache)
            return fresh
        return strategy is RetryStrategy.BACKOFF

    outcome = RetryHandler().run(operation, recover)
    failure = outcome.failure
    error = str(failure) if failure is not None else None
    if failure is not None and cached:
        error = f"Audio reused, but YouTube link lookup failed: {error}"
    return DownloadResult(
        song, path=outcome.value if failure is None else path, youtube_url=url,
        cached=cached, error=error, attempts=outcome.attempts,
        error_code=failure.code.value if failure else None,
        return_code=failure.return_code if failure else None,
        fallback_used=search_attempt > 0,
    )


def download_songs(songs, max_workers=10, output_dir=DOWNLOADS, source_csv=None):
    if not isinstance(max_workers, int) or not 1 <= max_workers <= 10:
        raise ValueError("max_workers must be an integer from 1 to 10.")
    songs = unique_songs(songs)
    started_at = datetime.now(timezone.utc).isoformat()
    started = perf_counter()
    output_dir = Path(output_dir).resolve()
    output_dir.mkdir(parents=True, exist_ok=True)
    cache = AudioCache(output_dir)
    resolved = {}
    guard = Lock()
    bytes_downloaded = 0
    completed = 0
    succeeded = 0
    failed = 0
    cached = 0
    current_batch = 0
    total_batches = (len(songs) + max_workers - 1) // max_workers
    progress_path = output_dir / "progress.json"

    def save_progress(status, latest=None, error=None):
        elapsed = perf_counter() - started
        with guard:
            transferred = bytes_downloaded
        record = {
            "status": status, "started_at": started_at, "total": len(songs),
            "completed": completed, "succeeded": succeeded, "failed": failed,
            "cached": cached, "current_batch": current_batch, "total_batches": total_batches,
            "workers": max_workers, "elapsed_seconds": elapsed,
            "bytes_downloaded": transferred,
            "average_mib_per_second": transferred / (1024 * 1024 * elapsed) if elapsed else 0,
            "latest_song": latest.song.title if latest else "",
            "error": error,
        }
        temporary = None
        try:
            with tempfile.NamedTemporaryFile(
                mode="w", encoding="utf-8", dir=output_dir,
                prefix="progress.", suffix=".tmp", delete=False,
            ) as file:
                temporary = Path(file.name)
                json.dump(record, file)
            for attempt in range(6):
                try:
                    os.replace(temporary, progress_path)
                    break
                except PermissionError:
                    if attempt == 5:
                        raise
                    sleep(0.05 * (attempt + 1))
        finally:
            if temporary is not None:
                temporary.unlink(missing_ok=True)

    def count_bytes(delta):
        nonlocal bytes_downloaded
        with guard:
            bytes_downloaded += delta

    def worker(song):
        key = (
            ("id", song.song_id.strip().casefold()) if song.song_id
            else (song.youtube_url, song.title, song.artist, song.album)
        )
        with guard:
            owner = key not in resolved
            if owner:
                resolved[key] = Future()
            shared = resolved[key]
        try:
            if owner:
                try:
                    shared.set_result(_download_with_retry(song, output_dir, cache, count_bytes))
                except Exception as error:
                    shared.set_exception(error)
            return shared.result()
        except Exception as error:
            failure = classify_failure(error)
            return DownloadResult(
                song, error=str(error), error_code=failure.code.value,
                return_code=failure.return_code,
            )

    save_progress("running")
    results = [None] * len(songs)
    with ThreadPoolExecutor(max_workers=max_workers) as pool:
        for offset in range(0, len(songs), max_workers):
            current_batch += 1
            wave_started = perf_counter()
            wave_bytes = bytes_downloaded
            wave_results = []
            save_progress("running")
            futures = {
                pool.submit(worker, song): offset + index
                for index, song in enumerate(songs[offset:offset + max_workers])
            }
            for future in as_completed(futures):
                result = future.result()
                results[futures[future]] = result
                wave_results.append(result)
                completed += 1
                succeeded += result.error is None
                failed += result.error is not None
                cached += result.cached
                save_progress("running", result)
            elapsed = perf_counter() - wave_started
            transferred = bytes_downloaded - wave_bytes
            with LOG_LOCK, (output_dir / "worker_batches.jsonl").open("a", encoding="utf-8") as file:
                file.write(json.dumps({
                    "started_at": started_at, "batch": current_batch, "songs": len(wave_results),
                    "succeeded": sum(result.error is None for result in wave_results),
                    "cached": sum(result.cached for result in wave_results),
                    "failed": sum(result.error is not None for result in wave_results),
                    "elapsed_seconds": elapsed, "bytes_downloaded": transferred,
                    "average_mib_per_second": transferred / (1024 * 1024 * elapsed) if elapsed else 0,
                }) + "\n")
    batch = BatchResult(
        results, perf_counter() - started, bytes_downloaded,
        output_dir / "batches.jsonl",
    )
    record = {
        "started_at": started_at,
        "finished_at": datetime.now(timezone.utc).isoformat(),
        "workers": max_workers,
        "songs": len(results),
        "succeeded": sum(result.error is None for result in results),
        "failed": sum(result.error is not None for result in results),
        "cached": sum(result.cached for result in results),
        "elapsed_seconds": batch.elapsed_seconds,
        "average_seconds_per_song": batch.average_seconds_per_song,
        "bytes_downloaded": bytes_downloaded,
        "average_mib_per_second": batch.average_mib_per_second,
    }
    with LOG_LOCK, batch.log_path.open("a", encoding="utf-8") as file:
        file.write(json.dumps(record) + "\n")
    (output_dir / "results.json").write_text(json.dumps([
        {
            "song": asdict(result.song), "youtube_url": result.youtube_url,
            "path": str(result.path) if result.path else None, "error": result.error,
            "cached": result.cached, "attempts": result.attempts,
            "error_code": result.error_code, "return_code": result.return_code,
            "fallback_used": result.fallback_used,
        }
        for result in results
    ], ensure_ascii=False, indent=2), encoding="utf-8")
    if source_csv is not None:
        try:
            cache_youtube_urls(
                source_csv, [
                    (result.song, result.youtube_url) for result in results
                    if result.youtube_url and (not result.fallback_used or result.error is None)
                ],
                replacements=[
                    (result.song, result.song.youtube_url, result.youtube_url)
                    for result in results if result.fallback_used and result.error is None
                    and result.song.youtube_url and result.youtube_url != result.song.youtube_url
                ],
            )
        except (OSError, ValueError) as error:
            save_progress("failed", error=str(error))
            raise
    save_progress("completed")
    return batch
