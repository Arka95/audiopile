"""Local library loader for the recommender.

DESCRIPTION: Reads the portable Audiopile library (``Playlists/*.m3u`` plus ``data/downloaded.json``)
and turns it into immutable Track and Playlist objects. It owns track identity: the Amazon song id when
metadata knows the file, otherwise the normalized file name. Legacy ``Music/downloaded.json`` is
used only when the canonical tracker is absent.
"""

from dataclasses import dataclass
import json
from pathlib import Path
import re


ARTIST_SEPARATORS = re.compile(r"\s*(?:,|&|\bfeat\.?|\bft\.?|\bx\b|\band\b)\s*", re.IGNORECASE)


@dataclass(frozen=True)
class Track:
    """DESCRIPTION: One playable library song with the metadata used for content similarity."""

    key: str
    title: str
    artist: str
    album: str
    file_name: str

    @property
    def artists(self) -> frozenset[str]:
        """DESCRIPTION: Splits the artist credit on common separators into normalized artist names."""
        return frozenset(part.lower() for part in ARTIST_SEPARATORS.split(self.artist) if part.strip())

    @property
    def label(self) -> str:
        """DESCRIPTION: Returns a human-readable "artist - title" label."""
        return f"{self.artist} - {self.title}" if self.artist else self.title


@dataclass(frozen=True)
class Playlist:
    """DESCRIPTION: An ordered, de-duplicated list of track keys belonging to one named playlist."""

    name: str
    track_keys: tuple[str, ...]


@dataclass(frozen=True)
class Library:
    """DESCRIPTION: All tracks and playlists available to the recommender."""

    tracks: dict[str, Track]
    playlists: tuple[Playlist, ...]

    def playlist(self, name: str) -> Playlist:
        """DESCRIPTION: Finds a playlist by case-insensitive name; raises KeyError listing valid names."""
        for playlist in self.playlists:
            if playlist.name.lower() == name.strip().lower():
                return playlist
        names = ", ".join(sorted(p.name for p in self.playlists))
        raise KeyError(f"Unknown playlist {name!r}. Available: {names}")

    def find_track(self, query: str) -> Track:
        """DESCRIPTION: Finds the first track whose label contains the query (case-insensitive)."""
        needle = query.strip().lower()
        for track in self.tracks.values():
            if needle in track.label.lower():
                return track
        raise KeyError(f"No library track matches {query!r}.")


def load_library(data_dir: Path) -> Library:
    """DESCRIPTION: Loads canonical tracker metadata (legacy only if absent), then top-level M3Us.
    Files missing from metadata fall back to the M3U ``#EXTINF`` "artist - title" text."""
    data_dir = Path(data_dir)
    tracker = data_dir / "data" / "downloaded.json"
    if not tracker.exists():
        tracker = data_dir / "Music" / "downloaded.json"
    metadata = _load_metadata(tracker)
    tracks: dict[str, Track] = {track.key: track for track in metadata.values()}
    playlists = []
    for path in sorted((data_dir / "Playlists").glob("*.m3u")):
        keys = []
        for track in _parse_m3u(path, metadata):
            tracks.setdefault(track.key, track)
            if track.key not in keys:
                keys.append(track.key)
        if keys:
            playlists.append(Playlist(path.stem, tuple(keys)))
    if not playlists:
        raise FileNotFoundError(f"No non-empty playlists found in {data_dir / 'Playlists'}.")
    return Library(tracks, tuple(playlists))


def _load_metadata(path: Path) -> dict[str, Track]:
    """DESCRIPTION: Maps lower-cased audio file names to Tracks using downloaded.json entries."""
    if not path.exists():
        return {}
    by_file = {}
    for entry in json.loads(path.read_text(encoding="utf-8")):
        file_name = Path(str(entry.get("path", ""))).name
        song = entry.get("song") or {}
        if not file_name:
            continue
        key = song.get("song_id") or file_name.lower()
        by_file[file_name.lower()] = Track(
            key=key,
            title=song.get("title") or Path(file_name).stem,
            artist=song.get("artist") or "",
            album=song.get("album") or "",
            file_name=file_name,
        )
    return by_file


def _parse_m3u(path: Path, metadata: dict[str, Track]) -> list[Track]:
    """DESCRIPTION: Reads an extended M3U, resolving each entry through metadata or its EXTINF line."""
    tracks, extinf = [], ""
    for line in path.read_text(encoding="utf-8-sig").splitlines():
        line = line.strip()
        if line.startswith("#EXTINF:"):
            extinf = line.split(",", 1)[1] if "," in line else ""
        elif line and not line.startswith("#"):
            file_name = Path(line.replace("\\", "/")).name
            known = metadata.get(file_name.lower())
            tracks.append(known or _track_from_extinf(file_name, extinf))
            extinf = ""
    return tracks


def _track_from_extinf(file_name: str, extinf: str) -> Track:
    """DESCRIPTION: Builds a fallback Track from "artist - title" EXTINF text and the file name."""
    artist, _, title = extinf.partition(" - ")
    if not title:
        artist, title = "", extinf or Path(file_name).stem
    return Track(file_name.lower(), title.strip(), artist.strip(), "", file_name)
