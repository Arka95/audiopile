"""Pure media-metadata transformations shared by matching and playlist export."""

import math


def parse_duration_seconds(value, unknown=None):
    """Parse numeric seconds or an MM:SS/HH:MM:SS duration into whole seconds.
    Missing, negative or malformed metadata returns the caller's unknown value.
    """
    if isinstance(value, (int, float)):
        return int(value) if math.isfinite(value) and value >= 0 else unknown
    parts = str(value or "").strip().split(":")
    if not 1 <= len(parts) <= 3 or not all(part.isdigit() for part in parts):
        return unknown
    seconds = 0
    for part in parts:
        seconds = seconds * 60 + int(part)
    return seconds
