"""Library-wide audio analysis store and activity context.

DESCRIPTION: Runs a MusicAnalyzer over every library song (incrementally, decoding in parallel threads)
and persists the results as ``data/recommender/embeddings.npz``: keys, 1280-D vectors, 400 genre and 56
mood/theme probabilities plus their labels. Also maps user-chosen activities (workout, study, ...) to
mood/theme tags so recommendations can follow what the listener is doing.
"""

from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass
from pathlib import Path
import sys
from typing import Callable

import numpy as np

from .audio_features import AudioDecodeError, decode_excerpt
from .library import Library
from .personalization import EMBEDDINGS_FILE, EmbeddingIndex, profile_dir


ACTIVITY_MOODS = {
    "workout": ("sport", "energetic", "powerful", "motivational", "upbeat", "fast"),
    "study": ("background", "calm", "meditative", "soft", "relaxing", "deep"),
    "sleep": ("relaxing", "calm", "soft", "slow", "meditative", "dream"),
    "commute": ("travel", "upbeat", "happy", "groovy", "cool", "positive"),
    "party": ("party", "fun", "energetic", "groovy", "upbeat", "summer"),
    "focus": ("background", "deep", "calm", "melodic", "inspiring", "space"),
    "chill": ("relaxing", "cool", "summer", "soft", "groovy", "melodic"),
    "sad": ("sad", "melancholic", "emotional", "ballad", "slow", "dark"),
    "romance": ("love", "romantic", "sexy", "soft", "ballad", "emotional"),
}
CHUNK_SIZE = 50


@dataclass(frozen=True)
class LibraryAnalysis:
    """DESCRIPTION: Per-song model outputs aligned by row with ``keys``."""

    keys: tuple[str, ...]
    vectors: np.ndarray
    genres: np.ndarray
    moods: np.ndarray
    genre_labels: tuple[str, ...]
    mood_labels: tuple[str, ...]
    model: str

    @classmethod
    def load(cls, data_dir: Path) -> "LibraryAnalysis | None":
        """DESCRIPTION: Reads embeddings.npz when it contains genre/mood arrays; otherwise None."""
        path = profile_dir(data_dir) / EMBEDDINGS_FILE
        if not path.exists():
            return None
        with np.load(path, allow_pickle=False) as archive:
            if "moods" not in archive:
                return None
            return cls(
                tuple(archive["keys"].tolist()), archive["vectors"], archive["genres"], archive["moods"],
                tuple(archive["genre_labels"].tolist()), tuple(archive["mood_labels"].tolist()),
                str(archive["model"]),
            )

    def save(self, data_dir: Path) -> Path:
        """DESCRIPTION: Writes the arrays (no pickles) to embeddings.npz via a temp file."""
        path = profile_dir(data_dir) / EMBEDDINGS_FILE
        path.parent.mkdir(parents=True, exist_ok=True)
        partial = path.with_name(path.stem + ".partial.npz")
        np.savez_compressed(
            partial, keys=np.array(self.keys), vectors=self.vectors.astype(np.float32),
            genres=self.genres.astype(np.float32), moods=self.moods.astype(np.float32),
            genre_labels=np.array(self.genre_labels), mood_labels=np.array(self.mood_labels),
            model=np.array(self.model),
        )
        partial.replace(path)
        return path

    def embedding_index(self) -> EmbeddingIndex:
        """DESCRIPTION: Audio-similarity scorer over the 1280-D embeddings."""
        return EmbeddingIndex(self.keys, self.vectors)

    def genre_index(self) -> EmbeddingIndex:
        """DESCRIPTION: Style-similarity scorer over the 400 genre probabilities."""
        return EmbeddingIndex(self.keys, self.genres)

    def activity(self, name: str) -> "ActivityContext":
        """DESCRIPTION: Builds an activity scorer from ACTIVITY_MOODS; raises KeyError for unknown names."""
        tags = ACTIVITY_MOODS[name.lower()]
        columns = [self.mood_labels.index(tag) for tag in tags if tag in self.mood_labels]
        return ActivityContext(name, dict(zip(self.keys, self.moods[:, columns].mean(axis=1).tolist())))

    def top_tags(self, key: str, count: int = 3) -> tuple[list[str], list[str]]:
        """DESCRIPTION: Returns the strongest genre and mood labels for one song (for explanations)."""
        row = self.keys.index(key)
        genres = [self.genre_labels[i] for i in np.argsort(self.genres[row])[::-1][:count]]
        moods = [self.mood_labels[i] for i in np.argsort(self.moods[row])[::-1][:count]]
        return genres, moods


@dataclass(frozen=True)
class ActivityContext:
    """DESCRIPTION: Song affinity for one activity = mean probability of that activity's mood tags."""

    name: str
    scores: dict[str, float]

    def affinity(self, key: str) -> float:
        return self.scores.get(key, 0.0)


def analyze_library(
    library: Library,
    data_dir: Path,
    analyzer,
    workers: int = 4,
    progress: Callable[[int, int], None] | None = None,
) -> LibraryAnalysis:
    """DESCRIPTION: Analyzes songs missing from the existing store (same model only): ffmpeg decodes a
    bounded chunk in a thread pool, ONNX inference runs on the main thread, and the store is saved per chunk."""
    music_dir = Path(data_dir) / "Music"
    model_name = analyzer.model_name
    existing = LibraryAnalysis.load(data_dir)
    rows = {}
    if existing and existing.model == model_name:
        rows = {key: (existing.vectors[i], existing.genres[i], existing.moods[i]) for i, key in enumerate(existing.keys)}
    pending = [t for t in library.tracks.values() if t.key not in rows and (music_dir / t.file_name).exists()]

    def build() -> LibraryAnalysis:
        keys = tuple(rows)
        stack = lambda i: np.stack([rows[k][i] for k in keys]) if keys else np.zeros((0, 0), np.float32)
        return LibraryAnalysis(keys, stack(0), stack(1), stack(2), analyzer.genre_labels, analyzer.mood_labels, model_name)

    with ThreadPoolExecutor(max_workers=workers) as pool:
        for start in range(0, len(pending), CHUNK_SIZE):
            chunk = pending[start:start + CHUNK_SIZE]
            decoded = pool.map(_safe_decode, [music_dir / track.file_name for track in chunk])
            for track, signal in zip(chunk, decoded):
                if signal is not None:
                    result = analyzer.analyze(signal)
                    rows[track.key] = (result.embedding, result.genres, result.moods)
            if progress:
                progress(min(start + CHUNK_SIZE, len(pending)), len(pending))
            build().save(data_dir)
    analysis = build()
    analysis.save(data_dir)
    return analysis


def _safe_decode(path: Path) -> np.ndarray | None:
    """DESCRIPTION: Decodes an excerpt, logging and returning None for undecodable files."""
    try:
        return decode_excerpt(path)
    except AudioDecodeError as error:
        print(f"skip: {error}", file=sys.stderr)
        return None
