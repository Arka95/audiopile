"""Item-to-item playlist recommender.

DESCRIPTION: Amazon-style item-to-item collaborative filtering where playlists play the role of
shopping baskets. Two songs are similar when they share playlists (cosine-normalized co-occurrence).
Artist and album affinity add a content signal so sparse songs still get sensible suggestions.
"""

from collections import Counter, defaultdict
from dataclasses import dataclass, field
from itertools import combinations
import math
from typing import Iterable, Protocol

import numpy as np

from .library import Library, Playlist, Track


@dataclass(frozen=True)
class ScoringWeights:
    """DESCRIPTION: Relative weight of each normalized signal in the final score."""

    co_occurrence: float = 0.5
    artist: float = 2.0
    album: float = 1.0
    popularity: float = 0.05
    embedding: float = 1.0
    genre: float = 0.5
    feedback: float = 0.5
    context: float = 1.5


SIGNALS = tuple(ScoringWeights.__dataclass_fields__)
RELEVANCE_SIGNALS = frozenset(SIGNALS) - {"popularity", "feedback"}


class SeedScorer(Protocol):
    """DESCRIPTION: Optional signal (e.g. audio embeddings) scoring candidates against seed songs."""

    def scores(self, seeds: Iterable[str], candidates: Iterable[str]) -> dict[str, float]: ...


class SongAffinity(Protocol):
    """DESCRIPTION: Optional per-song listener affinity (e.g. play/skip feedback); may be negative."""

    def affinity(self, key: str) -> float: ...


@dataclass(frozen=True)
class Recommendation:
    """DESCRIPTION: One suggested track with its final score and the human-readable reasons."""

    track: Track
    score: float
    reasons: tuple[str, ...] = field(default=())


class ItemSimilarityRecommender:
    """DESCRIPTION: Learns song-to-song similarity from playlist co-membership and ranks candidates
    for a seed set (a playlist or a single song). Fit once; recommend many times."""

    def __init__(
        self,
        library: Library,
        weights: ScoringWeights | None = None,
        embeddings: SeedScorer | None = None,
        feedback: SongAffinity | None = None,
        max_per_artist: int = 3,
        genres: SeedScorer | None = None,
        context: SongAffinity | None = None,
    ):
        self.library = library
        self.weights = weights or ScoringWeights()
        self.embeddings = embeddings
        self.genres = genres
        self.feedback = feedback
        self.context = context
        self.max_per_artist = max_per_artist
        self._co: dict[str, Counter] = defaultdict(Counter)
        self._membership: Counter = Counter()

    def fit(self, playlists: Iterable[Playlist] | None = None) -> "ItemSimilarityRecommender":
        """DESCRIPTION: Counts per-song playlist membership and pairwise co-occurrence across
        the given playlists (defaults to the whole library)."""
        self._co.clear()
        self._membership.clear()
        for playlist in playlists if playlists is not None else self.library.playlists:
            keys = set(playlist.track_keys)
            self._membership.update(keys)
            for left, right in combinations(keys, 2):
                self._co[left][right] += 1
                self._co[right][left] += 1
        return self

    def similarity(self, left: str, right: str) -> float:
        """DESCRIPTION: Cosine similarity of two songs' playlist-membership vectors."""
        shared = self._co.get(left, {}).get(right, 0)
        if not shared:
            return 0.0
        return shared / math.sqrt(self._membership[left] * self._membership[right])

    def recommend(self, seed_keys: Iterable[str], limit: int = 10) -> list[Recommendation]:
        """DESCRIPTION: Scores every library song outside the seeds with every signal in SIGNALS
        (co-occurrence, artist/album share, popularity, audio embedding, genre, feedback, activity context).
        Each signal is normalized by its max magnitude, weighted and summed; results are capped per artist."""
        seeds = [key for key in dict.fromkeys(seed_keys) if key in self.library.tracks]
        if not seeds and self.context is None:
            return []
        keys, matrix = self.signal_matrix(seeds)
        ranked = self.rank(keys, matrix, self.weights, limit)
        return [self._explain(key, score, seeds) for score, key in ranked]

    def signal_matrix(self, seeds: list[str]) -> tuple[list[str], np.ndarray]:
        """DESCRIPTION: Returns relevant candidate keys and their max-abs-normalized [n, len(SIGNALS)]
        signal matrix; candidates with no relevance signal (only popularity/feedback) are dropped."""
        seed_set = set(seeds)
        candidates = [key for key in self.library.tracks if key not in seed_set]
        signals = self._signals(seeds, seed_set, candidates)
        relevant = [i for i, name in enumerate(SIGNALS) if name in RELEVANCE_SIGNALS]
        keys = [key for key, values in signals.items() if any(values[i] for i in relevant)]
        matrix = np.array([signals[key] for key in keys], dtype=np.float64).reshape(len(keys), len(SIGNALS))
        if len(keys):
            matrix /= np.where((peak := np.abs(matrix).max(axis=0)) == 0, 1, peak)
        return keys, matrix

    def rank(self, keys: list[str], matrix: np.ndarray, weights: ScoringWeights, limit: int):
        """DESCRIPTION: Weighted sum of normalized signals, sorted by score then label, artist-capped."""
        scores = matrix @ np.array([getattr(weights, name) for name in SIGNALS]) if len(keys) else np.zeros(0)
        top = np.argsort(-scores, kind="stable")[: max(limit * (self.max_per_artist + 5), 50)]
        ranked = sorted(((float(scores[i]), keys[i]) for i in top),
                        key=lambda item: (-item[0], self.library.tracks[item[1]].label))
        return self._diversify(ranked, limit)

    def _signals(self, seeds: list[str], seed_set: set[str], candidates: list[str]) -> dict[str, tuple]:
        """DESCRIPTION: Computes the raw signal tuple (ordered as SIGNALS) for each candidate."""
        collaborative = self._collaborative_scores(seeds, seed_set)
        artists, albums = self._seed_profile(seeds)
        embedded = self.embeddings.scores(seeds, candidates) if self.embeddings and seeds else {}
        genre = self.genres.scores(seeds, candidates) if self.genres and seeds else {}
        signals = {}
        for key in candidates:
            track = self.library.tracks[key]
            signals[key] = (
                collaborative.get(key, 0.0),
                max((artists[a] for a in track.artists), default=0),
                albums.get(_album_key(track), 0) if track.album else 0,
                self._membership.get(key, 0),
                embedded.get(key, 0.0),
                genre.get(key, 0.0),
                self.feedback.affinity(key) if self.feedback else 0.0,
                self.context.affinity(key) if self.context else 0.0,
            )
        return signals

    def _diversify(self, ranked: list[tuple[float, str]], limit: int) -> list[tuple[float, str]]:
        """DESCRIPTION: Keeps ranking order but allows at most ``max_per_artist`` songs per lead artist."""
        picked, per_artist = [], Counter()
        for score, key in ranked:
            lead = min(self.library.tracks[key].artists, default="")
            if lead and per_artist[lead] >= self.max_per_artist:
                continue
            per_artist[lead] += 1
            picked.append((score, key))
            if len(picked) == limit:
                break
        return picked

    def popular(self, exclude: Iterable[str], limit: int = 10) -> list[str]:
        """DESCRIPTION: Baseline ranking of the most playlisted songs not in ``exclude``."""
        excluded = set(exclude)
        ranked = sorted(
            (key for key in self.library.tracks if key not in excluded),
            key=lambda key: (-self._membership.get(key, 0), key),
        )
        return ranked[:limit]

    def _collaborative_scores(self, seeds: list[str], seed_set: set[str]) -> dict[str, float]:
        """DESCRIPTION: Sums cosine similarity from each seed to each co-occurring candidate."""
        scores: dict[str, float] = defaultdict(float)
        for seed in seeds:
            for candidate in self._co.get(seed, {}):
                if candidate not in seed_set:
                    scores[candidate] += self.similarity(seed, candidate)
        return scores

    def _seed_profile(self, seeds: list[str]) -> tuple[Counter, Counter]:
        """DESCRIPTION: Counts how often each artist and album appears among the seed songs."""
        artists, albums = Counter(), Counter()
        for key in seeds:
            track = self.library.tracks[key]
            artists.update(track.artists)
            if track.album:
                albums[_album_key(track)] += 1
        return artists, albums

    def _explain(self, key: str, score: float, seeds: list[str]) -> Recommendation:
        """DESCRIPTION: Builds reasons naming the strongest co-occurring seed and shared artists."""
        track = self.library.tracks[key]
        reasons = []
        best = max(seeds, key=lambda seed: self.similarity(seed, key), default=None)
        shared = self._co.get(best, {}).get(key, 0) if best else 0
        if shared:
            reasons.append(f"in {shared} playlist(s) with {self.library.tracks[best].label}")
        seed_artists = set().union(*(self.library.tracks[s].artists for s in seeds))
        common = sorted(track.artists & seed_artists)
        if common:
            reasons.append("same artist: " + ", ".join(common))
        return Recommendation(track, round(score, 4), tuple(reasons))


def _album_key(track: Track) -> str:
    """DESCRIPTION: Album identity, scoped by artist so generic album names do not collide."""
    return f"{track.artist.lower()}|{track.album.lower()}"
