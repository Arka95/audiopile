"""Command line entry point for the local playlist recommender.

DESCRIPTION: Commands over the local library (``--data-dir`` = Audiopile data folder):
  python -m src.recommender embed [--workers N]                    analyze audio -> recommender/embeddings.npz
  python -m src.recommender train                                  learn personal projection -> recommender/projection.npz
  python -m src.recommender tune [--k N]                           fit personal weights -> recommender/profile.json
  python -m src.recommender evaluate [--k N]                       hold-out accuracy vs popularity
  python -m src.recommender recommend <playlist> [--activity A]    songs to add to a playlist
  python -m src.recommender similar <song text> [--activity A]     songs similar to one song
  python -m src.recommender mix <activity>                         songs for an activity (workout, study, ...)
recommend/similar/mix use the saved profile, audio analysis and feedback found under the data folder.
"""

import argparse
from pathlib import Path
import sys

from ..common.paths import DATA_DIR, ROOT
from .evaluation import evaluate, tune
from .library import Library, load_library
from .library_analysis import ACTIVITY_MOODS, LibraryAnalysis, analyze_library
from .model import ItemSimilarityRecommender, Recommendation
from .personalization import EmbeddingIndex, FeedbackProfile, TasteProfile
from .projection import PersonalProjection, fit_projection


def main(argv: list[str] | None = None) -> int:
    """DESCRIPTION: Parses arguments, loads the library plus personal state, and dispatches one command."""
    args = _parser().parse_args(argv)
    data_dir = Path(args.data_dir)
    library = load_library(data_dir)
    if args.command == "embed":
        return _embed(library, data_dir, Path(args.models_dir), args.workers)
    analysis = LibraryAnalysis.load(data_dir)
    if args.command == "train":
        return _train(library, data_dir, analysis)
    projection = PersonalProjection.load(data_dir) if analysis else None
    if projection is not None:
        embeddings = projection.index(analysis.keys, analysis.vectors)
    else:
        embeddings = analysis.embedding_index() if analysis else EmbeddingIndex.load(data_dir)
    genres = analysis.genre_index() if analysis else None
    trainer = _projection_trainer(analysis) if projection is not None else None
    if args.command == "tune":
        best = tune(library, k=args.k, embeddings=embeddings, genres=genres, embedding_trainer=trainer)
        print(f"Saved {best.save(data_dir)} (recall@{args.k} {best.recall:.1%}): {best.weights}")
        return 0
    profile = TasteProfile.load(data_dir)
    if args.command == "evaluate":
        report = evaluate(library, k=args.k, weights=profile.weights, embeddings=embeddings, genres=genres,
                          embedding_trainer=trainer)
        print(f"{report.playlists} playlists, {report.hidden_fraction:.0%} hidden, top-{report.k}")
        for method in report.methods:
            print(f"  {method.name:<11} hit-rate {method.hit_rate:6.1%}   recall {method.recall:6.1%}")
        return 0
    try:
        context = _activity(analysis, args.activity)
        seeds = _seeds(library, args)
    except (KeyError, ValueError) as error:
        print(error.args[0], file=sys.stderr)
        return 2
    model = ItemSimilarityRecommender(
        library, profile.weights, embeddings, FeedbackProfile.load(data_dir), genres=genres, context=context,
    ).fit()
    _print(model.recommend(seeds, args.limit), analysis)
    return 0


def _train(library: Library, data_dir: Path, analysis: LibraryAnalysis | None) -> int:
    """DESCRIPTION: Trains the personal projection on all playlists and saves projection.npz."""
    if analysis is None:
        print("Training needs audio analysis: run `python -m src.recommender embed` first.", file=sys.stderr)
        return 2
    projection = fit_projection(dict(zip(analysis.keys, analysis.vectors)), library.playlists)
    print(f"Saved {projection.save(data_dir)} ({projection.matrix.shape[0]} -> {projection.matrix.shape[1]} dims)")
    return 0


def _projection_trainer(analysis: LibraryAnalysis):
    """DESCRIPTION: Returns a function that retrains the projection on given playlists (leak-free evaluation)."""
    vectors = dict(zip(analysis.keys, analysis.vectors))
    return lambda playlists: fit_projection(vectors, playlists).index(analysis.keys, analysis.vectors)


def _embed(library: Library, data_dir: Path, models_dir: Path, workers: int) -> int:
    """DESCRIPTION: Runs the pretrained audio models over all library songs (incremental)."""
    from .audio_models import MusicAnalyzer

    progress = lambda done, total: print(f"\ranalyzed {done}/{total}", end="", file=sys.stderr, flush=True)
    result = analyze_library(library, data_dir, MusicAnalyzer(models_dir), workers, progress)
    print(f"\n{len(result.keys)} songs analyzed with {result.model}")
    return 0


def _activity(analysis: LibraryAnalysis | None, name: str | None):
    """DESCRIPTION: Resolves an activity name to a context scorer; requires the audio analysis."""
    if not name:
        return None
    if analysis is None:
        raise ValueError("Activities need audio analysis: run `python -m src.recommender embed` first.")
    if name.lower() not in ACTIVITY_MOODS:
        raise KeyError(f"Unknown activity {name!r}. Choose from: {', '.join(ACTIVITY_MOODS)}")
    return analysis.activity(name)


def _seeds(library: Library, args) -> tuple[str, ...]:
    """DESCRIPTION: Seed songs for the command: a playlist, one matched song, or none for a mix."""
    if args.command == "recommend":
        return library.playlist(args.target).track_keys
    if args.command == "similar":
        track = library.find_track(args.target)
        print(f"Similar to {track.label}:")
        return (track.key,)
    return ()


def _parser() -> argparse.ArgumentParser:
    """DESCRIPTION: Builds the embed/tune/evaluate/recommend/similar/mix argument parser."""
    parser = argparse.ArgumentParser(prog="python -m src.recommender", description="Personal playlist recommender")
    parser.add_argument("--data-dir", default=str(DATA_DIR), help="Audiopile folder with Music, Playlists and data (default: repo data)")
    commands = parser.add_subparsers(dest="command", required=True)
    embed = commands.add_parser("embed", help="analyze library audio with pretrained models")
    embed.add_argument("--models-dir", default=str(ROOT / "models"), help="model download/cache folder")
    embed.add_argument("--workers", type=int, default=4, help="parallel ffmpeg decoders")
    for name in ("evaluate", "tune"):
        commands.add_parser(name).add_argument("--k", type=int, default=10)
    commands.add_parser("train", help="train the personal projection head on your playlists")
    targets = {"recommend": "playlist name", "similar": "text matching 'artist - title'",
               "mix": f"activity: {', '.join(ACTIVITY_MOODS)}"}
    for name, help_text in targets.items():
        command = commands.add_parser(name)
        command.add_argument("target" if name != "mix" else "activity", help=help_text)
        command.add_argument("--limit", type=int, default=10)
        if name != "mix":
            command.add_argument("--activity", help="bias toward an activity")
    return parser


def _print(recommendations: list[Recommendation], analysis: LibraryAnalysis | None) -> None:
    """DESCRIPTION: Prints ranked recommendations with score, reasons and top genre/mood tags."""
    if not recommendations:
        print("No recommendations: no related songs found.")
    for rank, item in enumerate(recommendations, 1):
        reasons = list(item.reasons)
        if analysis and item.track.key in analysis.keys:
            genres, moods = analysis.top_tags(item.track.key, 2)
            reasons.append("/".join(g.split("---")[-1] for g in genres) + " · " + ", ".join(moods))
        print(f"{rank:2}. {item.track.label}  [{item.score:.2f}]  {'; '.join(reasons)}")


if __name__ == "__main__":
    sys.exit(main())
