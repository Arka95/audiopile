"""Personal projection head trained on the listener's playlists.

DESCRIPTION: Learns a linear map W (D x k) from pretrained audio embeddings to a "personal taste" space
in which songs from the same playlist sit close together. Training is closed-form regularized Fisher LDA
(playlists = classes, shrinkage toward identity), so it is fast, stable on ~1k songs and exports as a
single matrix multiply (``projection.npz`` / ONNX MatMul) for Android.
"""

from dataclasses import dataclass
from pathlib import Path
from typing import Iterable, Mapping

import numpy as np

from .library import Playlist
from .personalization import EmbeddingIndex, profile_dir


PROJECTION_FILE = "projection.npz"


@dataclass(frozen=True)
class PersonalProjection:
    """DESCRIPTION: Centering mean and projection matrix learned from playlists."""

    mean: np.ndarray
    matrix: np.ndarray

    def transform(self, vectors: np.ndarray) -> np.ndarray:
        """DESCRIPTION: Centers and projects [n, D] vectors to [n, k]."""
        return (np.asarray(vectors, dtype=np.float64) - self.mean) @ self.matrix

    def index(self, keys: Iterable[str], vectors: np.ndarray) -> EmbeddingIndex:
        """DESCRIPTION: Builds a similarity scorer over projected vectors."""
        return EmbeddingIndex(list(keys), self.transform(vectors))

    def save(self, data_dir: Path) -> Path:
        path = profile_dir(data_dir) / PROJECTION_FILE
        np.savez(path, mean=self.mean.astype(np.float32), matrix=self.matrix.astype(np.float32))
        return path

    @classmethod
    def load(cls, data_dir: Path) -> "PersonalProjection | None":
        path = profile_dir(data_dir) / PROJECTION_FILE
        if not path.exists():
            return None
        with np.load(path) as archive:
            return cls(archive["mean"], archive["matrix"])


def fit_projection(
    vectors: Mapping[str, np.ndarray],
    playlists: Iterable[Playlist],
    dims: int = 24,
    shrinkage: float = 0.5,
) -> PersonalProjection:
    """DESCRIPTION: Solves Sb w = lambda (Sw + shrink) w with playlists as classes. Within-class scatter is
    shrunk toward its average variance (``shrinkage`` in [0, 1]) to stay well-posed with few songs."""
    analyzed_groups = [[vectors[k] for k in p.track_keys if k in vectors] for p in playlists]
    groups = [np.stack(group) for group in analyzed_groups if len(group) >= 2]
    groups = [g / np.linalg.norm(g, axis=1, keepdims=True).clip(1e-9) for g in groups]
    if len(groups) < 2:
        raise ValueError("Need at least two playlists with analyzed songs to train a projection.")
    everything = np.concatenate(groups).astype(np.float64)
    mean = everything.mean(axis=0)
    within = sum((g - g.mean(axis=0)).T @ (g - g.mean(axis=0)) for g in groups) / len(everything)
    between = sum(len(g) * np.outer(g.mean(axis=0) - mean, g.mean(axis=0) - mean) for g in groups) / len(everything)
    target = np.trace(within) / len(within)
    within = (1 - shrinkage) * within + shrinkage * target * np.eye(len(within))
    whitening = _inverse_sqrt(within)
    eigenvalues, eigenvectors = np.linalg.eigh(whitening @ between @ whitening)
    top = np.argsort(eigenvalues)[::-1][: min(dims, len(groups) - 1)]
    return PersonalProjection(mean, whitening @ eigenvectors[:, top])


def _inverse_sqrt(matrix: np.ndarray) -> np.ndarray:
    """DESCRIPTION: Symmetric inverse square root via eigen-decomposition."""
    values, vectors = np.linalg.eigh(matrix)
    return (vectors / np.sqrt(np.clip(values, 1e-12, None))) @ vectors.T
