"""Pretrained ONNX music models (adapters) for embeddings, genre and mood/activity tags.

DESCRIPTION: A generic ONNX model loader plus the Discogs-EffNet adapter (1280-D embedding + 400
Discogs styles) and the MTG-Jamendo mood/theme head (56 tags incl. sport, relaxing, party, travel).
Models are downloaded on first use into a models folder and loaded lazily with onnxruntime; the same
ONNX files run on Android with ONNX Runtime Mobile. Weights are MTG CC BY-NC-SA 4.0 (personal use).
"""

from dataclasses import dataclass
import json
from pathlib import Path
import urllib.request

import numpy as np

from .audio_features import PatchSpec, mel_patches, log_mel_spectrogram


ESSENTIA_MODELS = "https://essentia.upf.edu/models"


@dataclass(frozen=True)
class ModelSpec:
    """DESCRIPTION: Where to fetch a model, its expected byte size and its metadata JSON."""

    name: str
    onnx_url: str
    metadata_url: str
    size_bytes: int


DISCOGS_EFFNET = ModelSpec(
    "discogs-effnet-bsdynamic-1",
    f"{ESSENTIA_MODELS}/feature-extractors/discogs-effnet/discogs-effnet-bsdynamic-1.onnx",
    f"{ESSENTIA_MODELS}/feature-extractors/discogs-effnet/discogs-effnet-bsdynamic-1.json",
    18027718,
)
JAMENDO_MOOD = ModelSpec(
    "mtg_jamendo_moodtheme-discogs-effnet-1",
    f"{ESSENTIA_MODELS}/classification-heads/mtg_jamendo_moodtheme/mtg_jamendo_moodtheme-discogs-effnet-1.onnx",
    f"{ESSENTIA_MODELS}/classification-heads/mtg_jamendo_moodtheme/mtg_jamendo_moodtheme-discogs-effnet-1.json",
    2739322,
)


@dataclass(frozen=True)
class SongAnalysis:
    """DESCRIPTION: Track-level model outputs averaged over patches."""

    embedding: np.ndarray
    genres: np.ndarray
    moods: np.ndarray


class OnnxModel:
    """DESCRIPTION: Downloads (once), verifies size, and runs one ONNX model on CPU; exposes class labels."""

    def __init__(self, spec: ModelSpec, models_dir: Path):
        import onnxruntime

        folder = Path(models_dir) / "recommender"
        model_path = _ensure_file(spec.onnx_url, folder / f"{spec.name}.onnx", spec.size_bytes)
        metadata_path = _ensure_file(spec.metadata_url, folder / f"{spec.name}.json")
        self.classes = tuple(json.loads(metadata_path.read_text(encoding="utf-8"))["classes"])
        self.session = onnxruntime.InferenceSession(str(model_path), providers=["CPUExecutionProvider"])
        self.input_name = self.session.get_inputs()[0].name
        self.output_names = [output.name for output in self.session.get_outputs()]

    def run(self, batch: np.ndarray) -> dict[str, np.ndarray]:
        """DESCRIPTION: Runs the model on a float32 batch and returns outputs keyed by output name."""
        outputs = self.session.run(None, {self.input_name: batch.astype(np.float32)})
        return dict(zip(self.output_names, outputs))


class MusicAnalyzer:
    """DESCRIPTION: Discogs-EffNet + mood head adapter: waveform -> SongAnalysis (embedding, 400 genre
    probabilities, 56 mood/theme probabilities), each averaged over 128-frame mel patches."""

    def __init__(self, models_dir: Path, batch_size: int = 32):
        self.backbone = OnnxModel(DISCOGS_EFFNET, models_dir)
        self.mood_head = OnnxModel(JAMENDO_MOOD, models_dir)
        self.model_name = f"{DISCOGS_EFFNET.name}+{JAMENDO_MOOD.name}"
        self.batch_size = batch_size
        self.patch_spec = PatchSpec(frames=128, hop=62)

    @property
    def genre_labels(self) -> tuple[str, ...]:
        return self.backbone.classes

    @property
    def mood_labels(self) -> tuple[str, ...]:
        return self.mood_head.classes

    def analyze(self, signal: np.ndarray) -> SongAnalysis:
        """DESCRIPTION: Mel patches -> backbone (predictions + embeddings) in batches -> mood head on
        per-patch embeddings -> mean over patches."""
        patches = mel_patches(log_mel_spectrogram(signal), self.patch_spec)
        embeddings, genres = [], []
        for start in range(0, len(patches), self.batch_size):
            outputs = list(self.backbone.run(patches[start:start + self.batch_size]).values())
            genres.append(_by_width(outputs, len(self.genre_labels)))
            embeddings.append(_by_width(outputs, 1280))
        embedding = np.concatenate(embeddings)
        moods = _by_width(list(self.mood_head.run(embedding).values()), len(self.mood_labels))
        return SongAnalysis(embedding.mean(axis=0), np.concatenate(genres).mean(axis=0), moods.mean(axis=0))


def _by_width(outputs: list[np.ndarray], width: int) -> np.ndarray:
    """DESCRIPTION: Picks the first 2-D output whose last dimension equals ``width``."""
    for output in outputs:
        if output.ndim == 2 and output.shape[1] == width:
            return output
    raise ValueError(f"Model has no output with width {width}.")


def _ensure_file(url: str, path: Path, size_bytes: int | None = None) -> Path:
    """DESCRIPTION: Downloads ``url`` to ``path`` via a temp file unless a correctly sized copy exists."""
    if path.exists() and (size_bytes is None or path.stat().st_size == size_bytes):
        return path
    path.parent.mkdir(parents=True, exist_ok=True)
    partial = path.with_suffix(path.suffix + ".part")
    urllib.request.urlretrieve(url, partial)
    if size_bytes is not None and partial.stat().st_size != size_bytes:
        partial.unlink()
        raise IOError(f"Downloaded {path.name} has unexpected size.")
    partial.replace(path)
    return path
