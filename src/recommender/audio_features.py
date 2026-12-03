"""Audio front-end for pretrained music models.

DESCRIPTION: Decodes any audio file to mono float PCM with the bundled ffmpeg and computes the
Essentia ``TensorflowInputMusiCNN`` log-mel representation (16 kHz, 512/256 Hann frames, 96 Slaney
mel bands, log10(1 + 10000 x)) cut into fixed-size patches. Pure numpy so the same math can be
ported to the Android app (Java/Kotlin) next to an ONNX Runtime session.
"""

from dataclasses import dataclass
from pathlib import Path
import subprocess

import numpy as np


SAMPLE_RATE = 16000
FRAME_SIZE = 512
HOP_SIZE = 256
MEL_BANDS = 96


class AudioDecodeError(RuntimeError):
    """DESCRIPTION: Raised when ffmpeg cannot decode a file into PCM."""


@dataclass(frozen=True)
class PatchSpec:
    """DESCRIPTION: How a model wants its mel patches: frames per patch and hop between patches."""

    frames: int = 128
    hop: int = 62


def decode_excerpt(path: Path, seconds: float = 60.0, sample_rate: int = SAMPLE_RATE) -> np.ndarray:
    """DESCRIPTION: Decodes the whole file to mono float32 via ffmpeg and returns its centered
    ``seconds``-long excerpt (or the full signal when shorter)."""
    import imageio_ffmpeg

    command = [
        imageio_ffmpeg.get_ffmpeg_exe(), "-v", "error", "-nostdin", "-i", str(path),
        "-ac", "1", "-ar", str(sample_rate), "-f", "f32le", "pipe:1",
    ]
    result = subprocess.run(command, capture_output=True, check=False)
    if result.returncode != 0 or not result.stdout:
        raise AudioDecodeError(f"ffmpeg could not decode {Path(path).name}")
    signal = np.frombuffer(result.stdout, dtype=np.float32)
    wanted = int(seconds * sample_rate)
    if len(signal) <= wanted:
        return signal
    start = (len(signal) - wanted) // 2
    return signal[start:start + wanted]


def log_mel_spectrogram(signal: np.ndarray) -> np.ndarray:
    """DESCRIPTION: Frames the signal (unnormalized Hann, as Essentia configures it), takes power spectra,
    applies the Slaney unit-area mel filterbank and log-compresses. Returns [frames, 96] float32."""
    if len(signal) < FRAME_SIZE:
        signal = np.pad(signal, (0, FRAME_SIZE - len(signal)))
    padded = np.pad(signal, (FRAME_SIZE // 2, FRAME_SIZE // 2))
    count = 1 + (len(padded) - FRAME_SIZE) // HOP_SIZE
    frames = np.lib.stride_tricks.sliding_window_view(padded, FRAME_SIZE)[::HOP_SIZE][:count]
    window = np.hanning(FRAME_SIZE).astype(np.float32)
    power = np.abs(np.fft.rfft(frames * window, axis=1)) ** 2
    mel = power @ _mel_filterbank().T
    return np.log10(1 + 10000 * mel).astype(np.float32)


def mel_patches(mel: np.ndarray, spec: PatchSpec = PatchSpec()) -> np.ndarray:
    """DESCRIPTION: Slides a ``spec.frames`` window with ``spec.hop`` over mel frames, zero-padding
    short inputs to one patch. Returns [patches, frames, bands]."""
    if len(mel) < spec.frames:
        mel = np.pad(mel, ((0, spec.frames - len(mel)), (0, 0)))
    starts = range(0, len(mel) - spec.frames + 1, spec.hop)
    return np.stack([mel[s:s + spec.frames] for s in starts]).astype(np.float32)


def _mel_filterbank(bands: int = MEL_BANDS, high_hz: float = SAMPLE_RATE / 2) -> np.ndarray:
    """DESCRIPTION: Builds [bands, FRAME_SIZE/2+1] Slaney-mel triangles normalized to unit area."""
    edges_hz = _mel_to_hz(np.linspace(_hz_to_mel(0.0), _hz_to_mel(high_hz), bands + 2))
    bins_hz = np.arange(FRAME_SIZE // 2 + 1) * SAMPLE_RATE / FRAME_SIZE
    bank = np.zeros((bands, len(bins_hz)), dtype=np.float32)
    for band in range(bands):
        low, centre, high = edges_hz[band:band + 3]
        rising = (bins_hz - low) / (centre - low)
        falling = (high - bins_hz) / (high - centre)
        bank[band] = np.maximum(0, np.minimum(rising, falling)) * (2 / (high - low))
    return bank


def _hz_to_mel(hz):
    """DESCRIPTION: Slaney mel scale: linear below 1 kHz, logarithmic above."""
    hz = np.asarray(hz, dtype=np.float64)
    return np.where(hz < 1000, hz * 3 / 200, 15 + np.log(np.maximum(hz, 1e-9) / 1000) * 27 / np.log(6.4))


def _mel_to_hz(mel):
    """DESCRIPTION: Inverse of the Slaney mel scale."""
    mel = np.asarray(mel, dtype=np.float64)
    return np.where(mel < 15, mel * 200 / 3, 1000 * np.exp((mel - 15) * np.log(6.4) / 27))
