"""Build portable UTF-8 M3U playlists from CSV attribution and downloaded audio."""

import argparse
import csv
from dataclasses import dataclass, field
import os
from pathlib import Path
import re
import tempfile

from .common.paths import MUSIC_DIR, PLAYLISTS_DIR, ROOT
from .common.media import parse_duration_seconds
from .downloader.cache import AudioCache
from .downloader.inputs import Song, as_song


@dataclass(frozen=True)
class PlaylistTrack:
    """CSV song attribution, original playlist position and duration."""

    song: Song
    position: int
    duration_seconds: int


@dataclass
class Playlist:
    """Named CSV playlist retaining every attributed track occurrence."""

    name: str
    tracks: list[PlaylistTrack] = field(default_factory=list)


@dataclass(frozen=True)
class PlaylistExport:
    """Output playlist location and counts of written and unavailable tracks."""

    path: Path
    written: int
    missing: int


def _playlist_filename(name: str) -> str:
    """Make a Windows-safe M3U filename while retaining readable Unicode names.
    Reserved device names and empty names receive a safe prefix or fallback.
    """
    stem = re.sub(r'[<>:"/\\|?*\x00-\x1f]', "_", name).strip(" .")[:160]
    stem = stem.rstrip(" .") or "Playlist"
    if re.fullmatch(r"(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\..*)?", stem, re.I):
        stem = "_" + stem
    return stem + ".m3u"


def _read_playlists(songs_path: Path, catalog_path: Path | None) -> list[Playlist]:
    """Group CSV rows by playlist name without deduplicating song occurrences.
    Optional catalog entries retain empty playlists; positions determine track order.
    """
    playlists = {}
    if catalog_path is not None:
        with Path(catalog_path).open(encoding="utf-8-sig", newline="") as file:
            for row in csv.DictReader(file):
                name = (row.get("playlist_name") or "").strip()
                if name:
                    playlists.setdefault(name, Playlist(name))
    with Path(songs_path).open(encoding="utf-8-sig", newline="") as file:
        reader = csv.DictReader(file)
        if "playlist_name" not in (reader.fieldnames or []):
            raise ValueError("Song CSV needs a playlist_name column.")
        for row in reader:
            name = (row.get("playlist_name") or "").strip()
            if not name:
                raise ValueError(f"CSV line {reader.line_num}: playlist_name is empty.")
            position = (row.get("playlist_position") or "").strip()
            track = PlaylistTrack(
                as_song(row),
                int(position) if position.isdigit() else 2**63 - 1,
                parse_duration_seconds(row.get("duration"), unknown=-1),
            )
            playlists.setdefault(name, Playlist(name)).tracks.append(track)
    return list(playlists.values())


def create_playlists(
    songs_path: Path = ROOT / "all_songs.partial.csv",
    music_dir: Path = MUSIC_DIR,
    playlists_dir: Path = PLAYLISTS_DIR,
    catalog_path: Path | None = None,
) -> list[PlaylistExport]:
    """Write CSV-attributed playlists using existing, tracked local audio files.
    Preserve positions and duplicates, report unavailable tracks and use relative paths.
    """
    playlists = _read_playlists(songs_path, catalog_path)
    filenames = [_playlist_filename(playlist.name) for playlist in playlists]
    if len({name.casefold() for name in filenames}) != len(filenames):
        raise ValueError("Playlist names produce colliding filenames; rename them before exporting.")
    cache = AudioCache(music_dir)
    directory = Path(playlists_dir).resolve()
    directory.mkdir(parents=True, exist_ok=True)
    exports = []
    for playlist, filename in zip(playlists, filenames):
        lines = ["#EXTM3U"]
        missing = 0
        for track in sorted(playlist.tracks, key=lambda item: item.position):
            audio = cache.find(track.song)
            if audio is None or not audio.path.is_file():
                missing += 1
                continue
            relative = Path(os.path.relpath(audio.path, directory)).as_posix()
            label = " - ".join(part for part in (track.song.artist, track.song.title) if part)
            label = " ".join(label.splitlines())
            lines.extend((f"#EXTINF:{track.duration_seconds},{label}", relative))
        target = directory / filename
        temporary = None
        try:
            with tempfile.NamedTemporaryFile(
                mode="w", encoding="utf-8", newline="\n", dir=directory,
                prefix=filename + ".", suffix=".tmp", delete=False,
            ) as file:
                temporary = Path(file.name)
                file.write("\n".join(lines) + "\n")
            os.replace(temporary, target)
        finally:
            if temporary is not None:
                temporary.unlink(missing_ok=True)
        exports.append(PlaylistExport(target, (len(lines) - 1) // 2, missing))
    return exports


def main(argv=None):
    """Expose offline playlist generation with configurable CSV and library paths.
    Print aggregate results and return a nonzero exit status for input or I/O errors.
    """
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--songs", type=Path, default=ROOT / "all_songs.partial.csv")
    parser.add_argument("--catalog", type=Path, default=ROOT / "amazonmusic.playlists.csv")
    parser.add_argument("--music-dir", type=Path, default=MUSIC_DIR)
    parser.add_argument("--playlists-dir", type=Path, default=PLAYLISTS_DIR)
    args = parser.parse_args(argv)
    try:
        exports = create_playlists(args.songs, args.music_dir, args.playlists_dir, args.catalog)
    except (ValueError, OSError) as error:
        parser.exit(1, f"Playlist export failed: {error}\n")
    print(f"Playlists: {len(exports)}; tracks: {sum(item.written for item in exports)}; "
          f"unavailable CSV occurrences: {sum(item.missing for item in exports)}.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
