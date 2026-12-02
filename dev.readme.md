# Audiopile development

## Documentation index

- [Usage manual](README.md)
- [Development and pipeline](dev.readme.md)
- [Debugging and TODO](debug.readme.md)
- [Android implementation and validation](audiopile-app/docs/dev.readme.md)

## Source map

| Source | Responsibility |
|---|---|
| `src\sync.py` | Read the playlist catalog, refresh the song CSV, invoke downloads. |
| `src\common\paths.py` | Shared repository-relative defaults: `data\Music` and `data\Playlists`. |
| `src\common\media.py` | Duration parsing shared by song matching and M3U metadata. |
| `src\playlists.py` | Offline CSV-to-M3U generation with relative music paths and unavailable-track counts. |
| `src\export_playlists.py` | Playwright discovery, virtualized-row extraction, CSV export and additions-only refresh. |
| `src\downloader\inputs.py` | `Song` inputs, URL normalization, deduplication, CSV loading and link persistence. |
| `src\downloader\cache.py` | Authoritative persistent download tracker and first-run MP3 discovery. |
| `src\downloader\core.py` | YouTube lookup, yt-dlp downloads, FFmpeg conversion, batches and metrics. |
| `src\downloader\retry.py` | Structured failure classification and a shared per-song budget of three total attempts. |
| `src\downloader\metadata.py` | Deterministic ID3 attribution with Mutagen. |
| `src\downloader\__main__.py` | Download CLI. Public Python exports are in `__init__.py`. |
| `src\tests\` | Export, refresh, download, tracker and sync regression tests. |

## Pipeline and persistence

1. Read direct playlist URLs from `amazonmusic.playlists.csv`. Playwright reads
   public Amazon page components; this is not an authenticated Amazon API client.
   Scrolling accumulates virtualized track rows.
2. `refresh_playlist` compares occurrence counts per playlist and song identity,
   appending newly visible occurrences. It preserves old rows and cached links;
   removals/reordering are not reconciled. The standalone exporter instead
   replaces its output using an atomic, UTF-8-BOM, spreadsheet-safe CSV writer.
3. Load unique songs: `song_id` first, normalized title + artist otherwise;
   URL-only inputs fall back to their video URL. First duplicate metadata wins,
   with a later duplicate's nonblank URL adopted if needed.
4. Load `data\Music\downloaded.json`. Only when absent, seed it from tagged MP3s,
   recovering older YouTube links from filenames where possible. Tracker hits
   are trusted without file checks, network downloads or metadata updates.
5. For untracked songs, reuse the supplied URL or search the top title + artist
   result. Use separate yt-dlp instances per worker. Execute strict batches of
   `max_workers` (1-10); wait for the whole batch before submitting the next.
   One `RetryHandler` budget covers lookup and download. Missing matches and
   authentication-required videos trigger ranked audio-search variants; invalid
   sources are quarantined before a fresh download. Network/Windows-lock failures
   receive bounded backoff. Rate limits, access denial and configuration/unknown
   failures stop without immediate retries. SDK-level retries are disabled.
6. Download audio, convert to 192 kbps MP3, verify a nonempty output within the
   target directory, tag it, then atomically persist its tracker entry. Tracker
   updates are thread-safe within one job, not coordinated across processes.
7. Record batch metrics and final results, including per-song attempt counts,
   stable error codes and available underlying HTTP/process codes. CSV links are
   atomically persisted at the end of the whole invocation, including initial
   links for failed downloads. Fallback links require success; replacing an
   existing link additionally compares it with the original value.
   Interrupted jobs can therefore lose new CSV links but retain tracked successes.
8. Explicitly run `python -m src.playlists` to rebuild portable playlists from the
   combined CSV and local tracker. Preserve repeated occurrences and numeric CSV
   ordering, omit unavailable files, and retain empty catalog playlists. Outputs
   are atomically replaced UTF-8 M3Us under `data\Playlists`, referencing
   `../Music/` paths. This overwrites matching app-edited playlists, so it is not
   an automatic sync/download step.

## Requirements and contracts

- Runtime: Python (tested with 3.12), Node.js, Playwright Chromium, yt-dlp,
  Mutagen and imageio-ffmpeg; versions are constrained in `requirements.txt`.
  Prefer a system FFmpeg, otherwise use the bundled executable.
- Accept one `Song`, query, URL or mapping, or a list; support CSV inputs.
  Keep playlist occurrences in exports while scheduling each unique song once.
- Song ID is the primary idempotency key and must be embedded in new MP3s.
  Never merge different nonempty IDs merely because their YouTube URLs match.
- Supplied metadata is authoritative: `song_title` -> `TIT2`, `artist_name` ->
  `TPE1`, `album_name` -> `TALB`, `song_id` -> `TXXX:song_id`.
  Missing supplied fields remain unset. Only metadata-free video requests use
  YouTube fallback values. Store the source link in `TXXX:youtube_url`.
- Never alter tracked audio. A tracked file can be absent; that is an intentional
  assumption, not a verification result. A malformed tracker fails the job.
- Recovery moves only the precise source path reported by yt-dlp, inside the
  configured music directory, and rejects tracked paths. Quarantined files use
  an `.invalid` suffix so neither first-run MP3 discovery nor Android music scans
  treat them as playable audio.
- Per-song errors are isolated. Infrastructure/CSV/logging errors can still abort
  a job; Windows progress-file replacement currently has bounded retries.
- Log elapsed time and aggregate bytes/elapsed MiB/s per invocation and worker
  batch, including lookup, conversion and tagging time. Cached songs add no
  transfer bytes; throughput is not a connection-speed measurement.
- Keep media, logs and tracker local under ignored `data\Music\`, and generated
  playlists under `data\Playlists\`. Tracker paths stay relative to the music
  directory, so moving the entire directory preserves cache identities.
  The public `DOWNLOADS` constant remains an alias of the shared `MUSIC_DIR`
  default for existing Python callers; explicit `output_dir` overrides still work.
  Keep credentials out of source, CSVs and Git. Public-page completeness must
  not be invented.

## Python API and validation

```python
from src.export_playlists import refresh_playlist
from src.downloader import Song, download_songs, load_songs_from_csv
from src.sync import sync_playlists

report = refresh_playlist(["https://music.amazon.in/user-playlists/PLAYLIST_ID"])
batch = download_songs(Song(title="Title", artist="Artist", album="Album", song_id="ID"))
batch = download_songs(
    load_songs_from_csv("all_songs.partial.csv"),
    max_workers=2, source_csv="all_songs.partial.csv",
)
result = sync_playlists(max_workers=2)
```

```powershell
python -m unittest src.tests.test_downloader src.tests.test_retry src.tests.test_playlists src.tests.test_id3_interop src.tests.test_sync src.tests.test_export_playlists.ExportTests
```

This runs offline functional units with mocked external effects. For the full
suite, including the browser-backed discovery fixture, first configure the
Playwright driver and Chromium described in the usage guide, then run:

```powershell
python -W error -m unittest discover -s .\src\tests -p 'test_*.py' -v
git --no-pager diff --check
```

Playlist tests use fake audio files and a local tracker to verify relocated
libraries, relative Unicode paths, track ordering, repeated occurrences, missing
audio, empty playlists and Windows-safe filename handling. They do not download
or decode media.

Retry tests mock search/download effects, HTTP/process failures and sleeps. They
verify the shared three-attempt ceiling, public-audio fallback after age blocks,
recording/duration matching, precisely scoped source quarantine, fresh-download
options, terminal failures and compare-and-replace persistence of successful links.
