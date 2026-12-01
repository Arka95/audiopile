"""Offline tests for CSV attribution, portable playlists and safe output naming."""

import csv
import json
from pathlib import Path
import tempfile
import unittest

from src.playlists import create_playlists


class PlaylistTests(unittest.TestCase):
    def test_moved_library_preserves_positions_duplicates_and_relative_unicode_paths(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            old = root / "downloads"
            old.mkdir()
            (old / "Artist").mkdir()
            filename = "Artist/\u66f2.mp3"
            (old / filename).write_bytes(b"fake audio")
            records = [
                {"path": filename, "song": {"song_id": "A", "title": "First", "artist": "Artist"}},
                {"path": "missing.mp3", "song": {"song_id": "B", "title": "Missing"}},
            ]
            (old / "downloaded.json").write_text(json.dumps(records), encoding="utf-8")
            data = root / "data"
            data.mkdir()
            music = data / "Music"
            old.rename(music)
            songs = root / "songs.csv"
            fields = [
                "playlist_name", "playlist_position", "song_id",
                "song_title", "artist_name", "duration",
            ]
            rows = [
                ["List", "10", "a", "Later", "Artist", ""],
                ["List", "2", "A", "First", "Artist", "03:35"],
                ["List", "3", "B", "Missing file", "", ""],
                ["List", "4", "C", "Not downloaded", "", ""],
            ]
            with songs.open("w", encoding="utf-8-sig", newline="") as file:
                writer = csv.writer(file)
                writer.writerow(fields)
                writer.writerows(rows)
            catalog = root / "catalog.csv"
            catalog.write_text("playlist_name,playlist_url\nList,url\nEmpty,other\n", encoding="utf-8")
            target = data / "Playlists"
            exports = create_playlists(songs, music, target, catalog)

            self.assertEqual([(item.written, item.missing) for item in exports], [(2, 2), (0, 0)])
            self.assertEqual((target / "List.m3u").read_text(encoding="utf-8"), (
                "#EXTM3U\n#EXTINF:215,Artist - First\n../Music/Artist/\u66f2.mp3\n"
                "#EXTINF:-1,Artist - Later\n../Music/Artist/\u66f2.mp3\n"
            ))
            self.assertEqual((target / "Empty.m3u").read_text(encoding="utf-8"), "#EXTM3U\n")
            self.assertEqual((music / filename).read_bytes(), b"fake audio")
            self.assertEqual(json.loads((music / "downloaded.json").read_text()), records)
            for path in target.glob("*.m3u"):
                for line in path.read_text(encoding="utf-8").splitlines():
                    if not line.startswith("#"):
                        self.assertTrue((path.parent / line).is_file())

    def test_unsafe_playlist_names_are_sanitized_without_leaving_output_directory(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            songs = root / "songs.csv"
            songs.write_text(
                "playlist_name,song_id,song_title\n../Outside,A,Title\nCON,B,Other\n",
                encoding="utf-8",
            )
            exports = create_playlists(songs, root / "Music", root / "Playlists")
            self.assertEqual({item.path.name for item in exports}, {"_Outside.m3u", "_CON.m3u"})
            self.assertTrue(all(item.path.parent == (root / "Playlists").resolve() for item in exports))
            self.assertFalse((root / "Outside.m3u").exists())

    def test_filename_collisions_fail_before_overwriting_existing_playlists(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            target = root / "Playlists"
            target.mkdir()
            existing = target / "A_B.m3u"
            existing.write_text("existing edits\n")
            songs = root / "songs.csv"
            songs.write_text(
                "playlist_name,song_id,song_title\nA/B,A,First\nA:B,B,Second\n",
                encoding="utf-8",
            )
            with self.assertRaisesRegex(ValueError, "colliding filenames"):
                create_playlists(songs, root / "Music", target)
            self.assertEqual(existing.read_text(), "existing edits\n")


if __name__ == "__main__":
    unittest.main()
