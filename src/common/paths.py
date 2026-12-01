"""Default repository-owned directories shared by desktop library commands."""

from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]
DATA_DIR = ROOT / "data"
MUSIC_DIR = DATA_DIR / "Music"
PLAYLISTS_DIR = DATA_DIR / "Playlists"
