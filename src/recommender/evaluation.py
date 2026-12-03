"""Offline hold-out evaluation for the recommender.

DESCRIPTION: For each playlist, hides a seeded random fraction of its songs, refits the model on the
remaining data, and measures how many hidden songs reappear in the top-k (hit rate, recall). A
popularity ranking is reported alongside as a baseline.
"""

from dataclasses import dataclass, replace
from itertools import product
import random
from typing import Callable

from .library import Library, Playlist
from .model import ItemSimilarityRecommender, ScoringWeights, SeedScorer
from .personalization import TasteProfile


TUNING_GRID = {
    "co_occurrence": (0.0, 0.5, 1.0),
    "artist": (0.5, 1.0, 2.0),
    "album": (0.0, 0.5, 1.0),
    "embedding": (0.0, 0.5, 1.0, 2.0, 4.0),
    "genre": (0.0, 0.5, 1.0, 2.0),
}


@dataclass(frozen=True)
class MethodScore:
    """DESCRIPTION: Aggregate metrics for one ranking method across evaluated playlists."""

    name: str
    hit_rate: float
    recall: float


@dataclass(frozen=True)
class EvaluationReport:
    """DESCRIPTION: Evaluation setup plus per-method scores."""

    playlists: int
    hidden_fraction: float
    k: int
    methods: tuple[MethodScore, ...]


@dataclass(frozen=True)
class HoldoutCase:
    """DESCRIPTION: One playlist split: hidden songs plus the cached candidate signal matrix."""

    hidden: frozenset[str]
    visible: tuple[str, ...]
    keys: list[str]
    matrix: object
    popular: tuple[str, ...]


def holdout_cases(
    library: Library,
    hidden_fraction: float = 0.2,
    min_tracks: int = 5,
    seed: int = 7,
    embeddings: SeedScorer | None = None,
    genres: SeedScorer | None = None,
    embedding_trainer: Callable[[list[Playlist]], SeedScorer] | None = None,
) -> tuple[list[HoldoutCase], ItemSimilarityRecommender]:
    """DESCRIPTION: Hides a seeded random fraction of each playlist, refits co-occurrence (and, with
    ``embedding_trainer``, the personal projection) without it, and caches the candidate signal matrix
    so many weight settings can be scored without refitting."""
    rng = random.Random(seed)
    cases, model = [], None
    for index, playlist in enumerate(library.playlists):
        if len(playlist.track_keys) < min_tracks:
            continue
        keys = list(playlist.track_keys)
        hidden = frozenset(rng.sample(keys, max(1, round(len(keys) * hidden_fraction))))
        visible = tuple(key for key in keys if key not in hidden)
        training = list(library.playlists)
        training[index] = Playlist(playlist.name, visible)
        case_embeddings = embedding_trainer(training) if embedding_trainer else embeddings
        model = ItemSimilarityRecommender(library, embeddings=case_embeddings, genres=genres).fit(training)
        candidate_keys, matrix = model.signal_matrix(list(visible))
        cases.append(HoldoutCase(hidden, visible, candidate_keys, matrix, tuple(model.popular(visible, 50))))
    return cases, model


def score_cases(cases, model: ItemSimilarityRecommender, weights: ScoringWeights, k: int) -> tuple[MethodScore, ...]:
    """DESCRIPTION: Averages hit rate@k and recall@k over cases for the weighted ranking and popularity."""
    totals = {"personal": [0.0, 0.0], "popularity": [0.0, 0.0]}
    for case in cases:
        rankings = {
            "personal": [key for _, key in model.rank(case.keys, case.matrix, weights, k)],
            "popularity": list(case.popular[:k]),
        }
        for name, ranked in rankings.items():
            found = len(case.hidden & set(ranked))
            totals[name][0] += 1 if found else 0
            totals[name][1] += found / len(case.hidden)
    count = max(len(cases), 1)
    return tuple(MethodScore(name, hits / count, recall / count) for name, (hits, recall) in totals.items())


def evaluate(
    library: Library,
    k: int = 10,
    weights: ScoringWeights | None = None,
    embeddings: SeedScorer | None = None,
    genres: SeedScorer | None = None,
    **split_options,
) -> EvaluationReport:
    """DESCRIPTION: Hold-out evaluation of one weight setting against the popularity baseline.
    Feedback and activity context are excluded (zero) to avoid leakage."""
    cases, model = holdout_cases(library, embeddings=embeddings, genres=genres, **split_options)
    weights = replace(weights or ScoringWeights(), feedback=0.0, context=0.0)
    methods = score_cases(cases, model, weights, k) if cases else ()
    return EvaluationReport(len(cases), split_options.get("hidden_fraction", 0.2), k, methods)


def tune(
    library: Library,
    k: int = 10,
    embeddings: SeedScorer | None = None,
    genres: SeedScorer | None = None,
    embedding_trainer: Callable[[list[Playlist]], SeedScorer] | None = None,
) -> TasteProfile:
    """DESCRIPTION: Grid-searches signal weights on the listener's own playlists (hold-out recall@k)
    and returns the best as a TasteProfile. Audio axes are searched only when that signal exists;
    ``embedding_trainer`` retrains the personal projection per split so tuning never sees hidden songs."""
    grid = dict(TUNING_GRID)
    if embeddings is None and embedding_trainer is None:
        grid["embedding"] = (0.0,)
    if genres is None:
        grid["genre"] = (0.0,)
    cases, model = holdout_cases(library, embeddings=embeddings, genres=genres, embedding_trainer=embedding_trainer)
    best = TasteProfile(recall=-1.0)
    for values in product(*grid.values()):
        weights = replace(ScoringWeights(), **dict(zip(grid, values)), feedback=0.0, context=0.0)
        recall = score_cases(cases, model, weights, k)[0].recall
        if recall > best.recall:
            best = TasteProfile(replace(weights, feedback=ScoringWeights.feedback, context=ScoringWeights.context),
                                round(recall, 4))
    return best
