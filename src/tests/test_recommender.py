"""Offline tests for the local playlist recommender: loading, ranking, personalization and tuning."""

import json
from pathlib import Path
import tempfile
import unittest

from src.recommender import ItemSimilarityRecommender, ScoringWeights, load_library
from src.recommender.evaluation import evaluate
from src.recommender.personalization import EmbeddingIndex, FeedbackProfile, TasteProfile


SONGS = {
    "a.mp3": ("A1", "Alpha", "Band One"), "b.mp3": ("B1", "Beta", "Band One"),
    "c.mp3": ("C1", "Gamma", "Band Two"), "d.mp3": ("D1", "Delta", "Band Three"),
    "e.mp3": ("E1", "Eps", "Band Four"), "f.mp3": ("F1", "Phi", "Band Five"),
}


def _write_library(root: Path, playlists: dict[str, list[str]]) -> None:
    """DESCRIPTION: Writes a minimal downloaded.json and M3U playlists under ``root``."""
    (root / "Music").mkdir()
    (root / "Playlists").mkdir()
    entries = [{"path": name, "song": {"song_id": sid, "title": t, "artist": a, "album": ""}}
               for name, (sid, t, a) in SONGS.items()]
    (root / "Music" / "downloaded.json").write_text(json.dumps(entries), encoding="utf-8")
    for name, files in playlists.items():
        lines = ["#EXTM3U"] + [f"../Music/{file}" for file in files]
        (root / "Playlists" / f"{name}.m3u").write_text("\n".join(lines), encoding="utf-8")


class RecommenderTests(unittest.TestCase):
    def setUp(self):
        self._dir = tempfile.TemporaryDirectory()
        self.root = Path(self._dir.name)
        _write_library(self.root, {
            "one": ["a.mp3", "c.mp3", "unknown.mp3"],
            "two": ["a.mp3", "c.mp3", "d.mp3"],
            "target": ["a.mp3", "a.mp3"],
        })
        self.library = load_library(self.root)

    def tearDown(self):
        self._dir.cleanup()

    def test_loader_dedupes_and_falls_back_for_unknown_files(self):
        self.assertEqual(self.library.playlist("TARGET").track_keys, ("A1",))
        self.assertIn("unknown.mp3", self.library.tracks)

    def test_co_occurrence_and_artist_rank_candidates_outside_seeds(self):
        model = ItemSimilarityRecommender(self.library, ScoringWeights(1, 0.5, 0, 0)).fit()
        ranked = [r.track.key for r in model.recommend(["A1"], limit=4)]
        self.assertEqual(ranked[0], "C1")
        self.assertIn("B1", ranked)
        self.assertNotIn("A1", ranked)
        self.assertNotIn("E1", ranked)

    def test_embeddings_surface_songs_without_playlist_or_artist_links(self):
        index = EmbeddingIndex(["A1", "E1", "F1"], [[1, 0], [0.9, 0.1], [0, 1]])
        model = ItemSimilarityRecommender(self.library, ScoringWeights(0, 0, 0, 0, 1, 0), index).fit()
        ranked = [r.track.key for r in model.recommend(["A1"], limit=5)]
        self.assertEqual(ranked[0], "E1")
        self.assertNotIn("F1", ranked)

    def test_dislike_feedback_pushes_song_down(self):
        feedback = FeedbackProfile({"C1": {"plays": 1, "dislikes": 1}})
        model = ItemSimilarityRecommender(self.library, ScoringWeights(1, 1, 0, 0, 0, 1), feedback=feedback).fit()
        ranked = [r.track.key for r in model.recommend(["A1"], limit=3)]
        self.assertNotEqual(ranked[0], "C1")

    def test_taste_profile_round_trips_and_evaluation_runs(self):
        TasteProfile(ScoringWeights(artist=1.5), 0.25).save(self.root)
        loaded = TasteProfile.load(self.root)
        self.assertEqual(loaded.weights.artist, 1.5)
        report = evaluate(self.library, k=3, min_tracks=3)
        self.assertEqual(report.playlists, 2)


if __name__ == "__main__":
    unittest.main()
