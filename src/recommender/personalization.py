"""Personal taste layer for the recommender.

DESCRIPTION: Holds everything that makes recommendations specific to one listener and stores it in the
library root (``data/recommender``) so it travels with the portable library:
  * TasteProfile   - scoring weights tuned on the listener's own playlists (profile.json)
  * EmbeddingIndex - optional per-song audio embeddings from any pretrained model (embeddings.npz)
  * FeedbackProfile - plays/completions/skips/likes/dislikes per song (feedback.json)
"""

from dataclasses import asdict, dataclass, field
import json
from pathlib import Path
from typing import Iterable, Mapping

from .model import ScoringWeights


PROFILE_DIR_NAME = "recommender"
PROFILE_FILE = "profile.json"
EMBEDDINGS_FILE = "embeddings.npz"
FEEDBACK_FILE = "feedback.json"
FEEDBACK_EVENT_WEIGHTS = {"completes": 1.0, "likes": 3.0, "skips": -0.5, "dislikes": -4.0}


def profile_dir(data_dir: Path) -> Path:
    """DESCRIPTION: Returns the per-library folder that stores personal recommender state."""
    return Path(data_dir) / PROFILE_DIR_NAME


@dataclass(frozen=True)
class TasteProfile:
    """DESCRIPTION: Persisted scoring weights plus the hold-out score that justified them."""

    weights: ScoringWeights = field(default_factory=ScoringWeights)
    recall: float | None = None

    @classmethod
    def load(cls, data_dir: Path) -> "TasteProfile":
        """DESCRIPTION: Reads profile.json; returns default weights when no profile exists yet."""
        path = profile_dir(data_dir) / PROFILE_FILE
        if not path.exists():
            return cls()
        raw = json.loads(path.read_text(encoding="utf-8"))
        return cls(ScoringWeights(**raw.get("weights", {})), raw.get("recall"))

    def save(self, data_dir: Path) -> Path:
        """DESCRIPTION: Writes the profile as JSON next to the library data and returns its path."""
        path = profile_dir(data_dir) / PROFILE_FILE
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps({"weights": asdict(self.weights), "recall": self.recall}, indent=2), "utf-8")
        return path


class EmbeddingIndex:
    """DESCRIPTION: Song-key -> L2-normalized vector lookup. Scores candidates by blending cosine to the
    seed centroid (overall taste) with cosine to the nearest seeds (keeps mixed-mood playlists intact)."""

    def __init__(self, keys: Iterable[str], vectors):
        import numpy as np

        matrix = np.asarray(vectors, dtype=np.float32)
        norms = np.linalg.norm(matrix, axis=1, keepdims=True)
        self._np = np
        self._matrix = matrix / np.where(norms == 0, 1, norms)
        self._rows = {key: row for row, key in enumerate(keys)}

    @classmethod
    def load(cls, data_dir: Path) -> "EmbeddingIndex | None":
        """DESCRIPTION: Loads embeddings.npz (arrays ``keys`` and ``vectors``) when it exists."""
        path = profile_dir(data_dir) / EMBEDDINGS_FILE
        if not path.exists():
            return None
        import numpy as np

        with np.load(path, allow_pickle=False) as archive:
            return cls(archive["keys"].tolist(), archive["vectors"])

    def scores(self, seeds: Iterable[str], candidates: Iterable[str], nearest: int = 3) -> dict[str, float]:
        """DESCRIPTION: Returns 0.5*centroid cosine + 0.5*mean of the top-``nearest`` seed cosines,
        for candidates that have embeddings; seeds without embeddings are ignored."""
        np = self._np
        seed_rows = [self._rows[key] for key in seeds if key in self._rows]
        pairs = [(key, self._rows[key]) for key in candidates if key in self._rows]
        if not seed_rows or not pairs:
            return {}
        seed_matrix = self._matrix[seed_rows]
        centroid = seed_matrix.mean(axis=0)
        centroid /= np.linalg.norm(centroid) or 1
        candidate_matrix = self._matrix[[row for _, row in pairs]]
        to_seeds = candidate_matrix @ seed_matrix.T
        top = np.sort(to_seeds, axis=1)[:, -min(nearest, len(seed_rows)):].mean(axis=1)
        blended = 0.5 * (candidate_matrix @ centroid) + 0.5 * top
        return {key: float(max(score, 0.0)) for (key, _), score in zip(pairs, blended)}


class FeedbackProfile:
    """DESCRIPTION: Implicit and explicit listening feedback per song, turned into a signed affinity.
    Skips are weak negatives; explicit dislikes are strong negatives that can bury a song."""

    def __init__(self, events: Mapping[str, Mapping[str, int]] | None = None):
        self.events = {key: dict(counts) for key, counts in (events or {}).items()}

    @classmethod
    def load(cls, data_dir: Path) -> "FeedbackProfile":
        """DESCRIPTION: Reads feedback.json ({song_key: {plays, completes, skips, likes, dislikes}})."""
        path = profile_dir(data_dir) / FEEDBACK_FILE
        return cls(json.loads(path.read_text(encoding="utf-8")) if path.exists() else {})

    def affinity(self, key: str) -> float:
        """DESCRIPTION: Weighted event sum divided by plays+1, so frequent listens do not dominate."""
        counts = self.events.get(key)
        if not counts:
            return 0.0
        total = sum(weight * counts.get(name, 0) for name, weight in FEEDBACK_EVENT_WEIGHTS.items())
        return total / (counts.get("plays", 0) + 1)
