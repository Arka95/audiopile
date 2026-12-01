"""Verify Android-written synthetic ID3 fixtures with the Python metadata/cache contract."""

from pathlib import Path
import shutil
import tempfile
import unittest

from mutagen.id3 import ID3

from src.downloader.cache import AudioCache
from src.downloader.inputs import Song


FIXTURE = (
    Path(__file__).resolve().parents[2] / "audiopile-app" / "app" / "src"
    / "test" / "resources" / "metadata" / "android-v23.id3"
)


class Id3InteropTests(unittest.TestCase):
    def test_android_v23_tags_are_readable_by_mutagen(self):
        """Read Java-generated standard/custom frames with the production Python reader.
        The fixture carries synthetic audio bytes, so this check performs no decoding.
        """
        tags = ID3(FIXTURE)
        self.assertEqual(tags.version, (2, 3, 0))
        for frame, expected in {
            "TIT2": "Caf\u00e9 \u266b",
            "TPE1": "Artist",
            "TALB": "Album",
            "TXXX:song_id": "AMAZON1",
            "TXXX:youtube_url": "https://www.youtube.com/watch?v=abcdefghijk",
        }.items():
            self.assertEqual(tags[frame].text, [expected])

    def test_android_id3_seeds_the_python_download_tracker(self):
        """Discover an Android-tagged file through the normal first-run tracker path.
        ID-first and metadata-only lookups must reuse its original portable location.
        """
        with tempfile.TemporaryDirectory() as directory:
            path = (Path(directory) / "portable.mp3").resolve()
            shutil.copyfile(FIXTURE, path)
            cache = AudioCache(directory)
            self.assertEqual(cache.find(Song(title="Renamed", song_id="amazon1")).path, path)
            self.assertEqual(cache.find(Song(title="Caf\u00e9 \u266b", artist="Artist")).path, path)


if __name__ == "__main__":
    unittest.main()
