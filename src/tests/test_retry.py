"""Offline retry-policy tests using fake network, downloader and media effects."""

import csv
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import Mock, patch
from urllib.error import HTTPError

from src.downloader import (
    DownloadFailure, ErrorCode, RetryHandler, RetryStrategy, Song,
    cache_youtube_urls, download_songs, find_video, tag_audio,
)


VIDEO_URL = "https://www.youtube.com/watch?v=abcdefghijk"
AUDIO_URL = "https://www.youtube.com/watch?v=12345678901"


class RetryPolicyTests(unittest.TestCase):
    """Verify return-code dispatch, terminal failures and the shared attempt cap."""

    @patch("src.downloader.retry.sleep")
    def test_transient_http_error_stops_after_three_total_attempts(self, sleep):
        operation = Mock(side_effect=HTTPError(VIDEO_URL, 503, "Unavailable", {}, None))
        recover = Mock(return_value=True)

        outcome = RetryHandler().run(operation, recover)

        self.assertEqual(operation.call_count, 3)
        self.assertEqual(outcome.attempts, 3)
        self.assertEqual(outcome.failure.code, ErrorCode.TRANSIENT)
        self.assertEqual(outcome.failure.return_code, 503)
        self.assertEqual(recover.call_count, 2)
        self.assertEqual(recover.call_args.args[0], RetryStrategy.BACKOFF)
        self.assertEqual([call.args[0] for call in sleep.call_args_list], [0.5, 1.0])

    def test_terminal_codes_preserve_failure_without_retries(self):
        cases = [
            (HTTPError(VIDEO_URL, 403, "Forbidden", {}, None), ErrorCode.ACCESS_DENIED, 403),
            (HTTPError(VIDEO_URL, 429, "Rate limited", {}, None), ErrorCode.RATE_LIMITED, 429),
            (FileNotFoundError("missing tool"), ErrorCode.TOOL_MISSING, None),
            (ValueError("invalid input"), ErrorCode.INVALID_INPUT, None),
            (subprocess.CalledProcessError(7, ["tool"]), ErrorCode.UNKNOWN, 7),
        ]
        for error, code, return_code in cases:
            with self.subTest(code=code):
                operation = Mock(side_effect=error)
                recover = Mock(return_value=True)
                outcome = RetryHandler().run(operation, recover)
                operation.assert_called_once()
                recover.assert_not_called()
                self.assertEqual(outcome.failure.code, code)
                self.assertEqual(outcome.failure.return_code, return_code)

    @patch("src.downloader.retry.sleep")
    def test_wrapped_http_cause_dispatches_to_transient_recovery(self, sleep):
        wrapped = RuntimeError("wrapped download failure")
        wrapped.exc_info = (HTTPError, HTTPError(VIDEO_URL, 502, "Bad gateway", {}, None), None)
        operation = Mock(side_effect=[wrapped, "recovered"])

        outcome = RetryHandler().run(operation, Mock(return_value=True))

        self.assertEqual(outcome.value, "recovered")
        self.assertEqual(outcome.attempts, 2)
        self.assertIsNone(outcome.failure)

    def test_attempt_budget_cannot_be_raised_above_three(self):
        with self.assertRaises(ValueError):
            RetryHandler(max_attempts=4)


class DownloadRetryTests(unittest.TestCase):
    """Exercise recovery through public download APIs without real media or requests."""

    @patch("src.downloader.core.download_audio")
    @patch("src.downloader.core.YoutubeDL")
    def test_empty_searches_exhaust_three_query_variants_without_downloading(self, factory, download):
        search = factory.return_value.__enter__.return_value
        search.extract_info.return_value = {"entries": []}
        with tempfile.TemporaryDirectory() as directory:
            result = download_songs(
                Song(title="Title (feat. Guest)", artist="Artist"), output_dir=directory,
            ).results[0]

        self.assertEqual(result.attempts, 3)
        self.assertEqual(result.error_code, ErrorCode.NO_MATCH.value)
        self.assertEqual([call.args[0] for call in search.extract_info.call_args_list], [
            "ytsearch1:Title (feat. Guest) Artist",
            "ytsearch5:Title (feat. Guest) Artist official audio",
            "ytsearch5:Title Artist audio",
        ])
        download.assert_not_called()

    @patch("src.downloader.core.download_audio")
    @patch("src.downloader.core.find_video")
    def test_lookup_and_source_recovery_share_one_three_attempt_budget(self, find, download):
        find.side_effect = [
            DownloadFailure(ErrorCode.NO_MATCH, "no initial match"),
            AUDIO_URL,
        ]
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source = root / "broken.m4a"
            source.write_bytes(b"invalid source")
            neighbor = root / "unrelated.m4a"
            neighbor.write_bytes(b"unrelated")
            download.side_effect = [
                DownloadFailure(ErrorCode.INVALID_SOURCE, "invalid container", source_path=source),
                root / "complete.mp3",
            ]

            batch = download_songs(Song(title="Title", artist="Artist", song_id="A"), output_dir=root)

            result = batch.results[0]
            self.assertIsNone(result.error)
            self.assertEqual(result.attempts, 3)
            self.assertEqual(find.call_count, 2)
            self.assertEqual(download.call_count, 2)
            self.assertTrue(download.call_args.kwargs["fresh"])
            quarantined = list((root / ".quarantine").glob("*.invalid"))
            self.assertEqual(len(quarantined), 1)
            self.assertEqual(quarantined[0].read_bytes(), b"invalid source")
            self.assertFalse(source.exists())
            self.assertEqual(neighbor.read_bytes(), b"unrelated")
            record = json.loads((root / "results.json").read_text())[0]
            self.assertEqual(record["attempts"], 3)
            self.assertTrue(record["fallback_used"])

    @patch("src.downloader.core.download_audio")
    def test_age_block_searches_audio_and_replaces_csv_only_after_success(self, download):
        song = Song(title="Title", artist="Artist", song_id="A", youtube_url=VIDEO_URL)
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            csv_path = root / "songs.csv"
            csv_path.write_text(
                f"song_id,song_title,artist_name,youtube_url\nA,Title,Artist,{VIDEO_URL}\n",
                encoding="utf-8",
            )
            download.side_effect = [
                RuntimeError("Sign in to confirm your age."),
                root / "audio.mp3",
            ]
            with patch("src.downloader.core.find_video", return_value=AUDIO_URL) as find:
                result = download_songs(song, output_dir=root, source_csv=csv_path).results[0]

            self.assertIsNone(result.error)
            self.assertEqual(result.attempts, 2)
            self.assertTrue(result.fallback_used)
            self.assertEqual(find.call_args.args[0].youtube_url, "")
            self.assertEqual(find.call_args.kwargs["search_attempt"], 1)
            self.assertIn(VIDEO_URL, find.call_args.kwargs["excluded_urls"])
            self.assertEqual([call.args[0] for call in download.call_args_list], [VIDEO_URL, AUDIO_URL])
            with csv_path.open(encoding="utf-8-sig", newline="") as file:
                self.assertEqual(next(csv.DictReader(file))["youtube_url"], AUDIO_URL)

    @patch("src.downloader.core.download_audio")
    def test_failed_audio_alternative_preserves_existing_csv_link_and_stops_at_three(self, download):
        song = Song(title="Title", artist="Artist", song_id="A", youtube_url=VIDEO_URL)
        download.side_effect = RuntimeError("Sign in to confirm your age.")
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            csv_path = root / "songs.csv"
            csv_path.write_text(
                f"song_id,song_title,artist_name,youtube_url\nA,Title,Artist,{VIDEO_URL}\n",
                encoding="utf-8",
            )
            with patch("src.downloader.core.find_video", return_value=AUDIO_URL):
                result = download_songs(song, output_dir=root, source_csv=csv_path).results[0]

            self.assertEqual(result.error_code, ErrorCode.AUTH_REQUIRED.value)
            self.assertEqual(result.attempts, 3)
            self.assertEqual(download.call_count, 3)
            with csv_path.open(encoding="utf-8-sig", newline="") as file:
                self.assertEqual(next(csv.DictReader(file))["youtube_url"], VIDEO_URL)

    @patch("src.downloader.core.download_audio", side_effect=RuntimeError("unavailable"))
    @patch("src.downloader.core.find_video")
    def test_unverified_fallback_does_not_fill_a_blank_csv_link(self, find, download):
        find.side_effect = [DownloadFailure(ErrorCode.NO_MATCH, "no initial match"), AUDIO_URL]
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            csv_path = root / "songs.csv"
            csv_path.write_text("song_id,song_title,youtube_url\nA,Title,\n", encoding="utf-8")
            result = download_songs(
                Song(title="Title", song_id="A"), output_dir=root, source_csv=csv_path,
            ).results[0]

            self.assertEqual(result.attempts, 2)
            self.assertIsNotNone(result.error)
            with csv_path.open(encoding="utf-8-sig", newline="") as file:
                self.assertEqual(next(csv.DictReader(file))["youtube_url"], "")

    @patch("src.downloader.core.download_audio", side_effect=RuntimeError("Sign in to confirm your age."))
    @patch("src.downloader.core.find_video")
    def test_url_only_age_block_stops_without_an_unattributed_search(self, find, download):
        with tempfile.TemporaryDirectory() as directory:
            result = download_songs(VIDEO_URL, output_dir=directory).results[0]
            self.assertEqual(result.error_code, ErrorCode.AUTH_REQUIRED.value)
            self.assertEqual(result.attempts, 1)
            find.assert_not_called()
            download.assert_called_once()

    @patch("src.downloader.core.YoutubeDL")
    def test_fallback_prefers_matching_audio_and_excludes_blocked_or_wrong_versions(self, factory):
        search = factory.return_value.__enter__.return_value
        search.extract_info.return_value = {"entries": [
            {"id": "abcdefghijk", "title": "Artist - Title Official Audio", "channel": "Artist"},
            {"id": "cover000001", "title": "Artist - Title Cover", "channel": "Artist"},
            {"id": "wrong000001", "title": "Unrelated Song", "channel": "Other"},
            {"id": "long0000001", "title": "Artist - Title Official Audio", "duration": 900},
            {"id": "12345678901", "title": "Title [Official Audio]", "channel": "Artist", "duration": 181},
        ]}

        result = find_video(
            {"song_title": "Title", "artist_name": "Artist", "duration": "03:01"},
            search_attempt=1, excluded_urls={VIDEO_URL},
        )

        self.assertEqual(result, AUDIO_URL)
        search.extract_info.assert_called_once_with("ytsearch5:Title Artist official audio", download=False)

    @patch("src.downloader.core.YoutubeDL")
    def test_featured_artist_credits_do_not_hide_a_matching_audio_title(self, factory):
        search = factory.return_value.__enter__.return_value
        search.extract_info.return_value = {"entries": [{
            "id": "12345678901", "title": "Artist - Happy Endings [Official Audio]",
            "channel": "Artist",
        }]}

        result = find_video(
            Song(title="Happy Endings (feat. Guest One and Guest Two)", artist="Artist"),
            search_attempt=2,
        )

        self.assertEqual(result, AUDIO_URL)

    @patch("src.downloader.retry.sleep")
    @patch("src.downloader.core.YoutubeDL")
    def test_sdk_retries_are_disabled_under_the_three_attempt_handler(self, factory, sleep):
        downloader = factory.return_value.__enter__.return_value
        downloader.extract_info.side_effect = TimeoutError("timed out")
        with tempfile.TemporaryDirectory() as directory:
            result = download_songs(VIDEO_URL, output_dir=directory).results[0]

        self.assertEqual(result.attempts, 3)
        self.assertEqual(result.error_code, ErrorCode.TRANSIENT.value)
        self.assertEqual(factory.call_count, 3)
        for call in factory.call_args_list:
            self.assertEqual(call.args[0]["retries"], 0)
            self.assertEqual(call.args[0]["fragment_retries"], 0)
            self.assertEqual(call.args[0]["extractor_retries"], 0)

    @patch("src.downloader.core.YoutubeDL")
    def test_codec_error_quarantines_exact_hook_source_and_starts_fresh(self, factory):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source = root / "broken.m4a"
            source.write_bytes(b"invalid source")
            output = root / "completed.mp3"
            calls = 0

            def extract(url, download):
                nonlocal calls
                calls += 1
                options = factory.call_args.args[0]
                options["progress_hooks"][0]({"status": "finished", "filename": str(source)})
                if calls == 1:
                    raise RuntimeError("Postprocessing: unable to obtain file audio codec with ffprobe")
                self.assertFalse(options["continuedl"])
                output.write_bytes(b"fake audio")
                return {"id": "abcdefghijk", "ext": "m4a"}

            downloader = factory.return_value.__enter__.return_value
            downloader.extract_info.side_effect = extract
            downloader.prepare_filename.return_value = str(output.with_suffix(".m4a"))
            result = download_songs(
                Song(title="Title", song_id="A", youtube_url=VIDEO_URL), output_dir=root,
            ).results[0]

            self.assertIsNone(result.error)
            self.assertEqual(result.attempts, 2)
            self.assertTrue(output.is_file())
            self.assertFalse(source.exists())
            self.assertEqual(len(list((root / ".quarantine").glob("*.invalid"))), 1)
            records = json.loads((root / "downloaded.json").read_text(encoding="utf-8"))
            self.assertEqual([record["path"] for record in records], ["completed.mp3"])

    @patch("src.downloader.core.download_audio")
    def test_recovery_never_moves_tracked_or_outside_files(self, download):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            music = root / "Music"
            music.mkdir()
            tracked = music / "tracked.mp3"
            tracked.write_bytes(b"tracked audio")
            tag_audio(tracked, Song(title="Existing", song_id="OLD", youtube_url=AUDIO_URL))
            outside = root / "outside.m4a"
            outside.write_bytes(b"outside source")
            for source in (tracked, outside):
                with self.subTest(source=source):
                    before = source.read_bytes()
                    download.side_effect = DownloadFailure(
                        ErrorCode.INVALID_SOURCE, "invalid source", source_path=source,
                    )
                    result = download_songs(
                        Song(title="New", song_id="NEW", youtube_url=VIDEO_URL), output_dir=music,
                    ).results[0]
                    self.assertEqual(result.attempts, 1)
                    self.assertEqual(result.error_code, ErrorCode.INVALID_SOURCE.value)
                    self.assertEqual(source.read_bytes(), before)
            self.assertFalse((music / ".quarantine").exists())

    def test_verified_url_replacement_preserves_concurrently_changed_links(self):
        song = Song(title="Title", song_id="A")
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "songs.csv"
            other = "https://www.youtube.com/watch?v=other000001"
            path.write_text(
                "song_id,song_title,youtube_url\n"
                f"A,Title,{VIDEO_URL}\nA,Title,{other}\n",
                encoding="utf-8",
            )
            cache_youtube_urls(
                path, [(song, AUDIO_URL)], replacements=[(song, VIDEO_URL, AUDIO_URL)],
            )
            with path.open(encoding="utf-8-sig", newline="") as file:
                urls = [row["youtube_url"] for row in csv.DictReader(file)]
            self.assertEqual(urls, [AUDIO_URL, other])


if __name__ == "__main__":
    unittest.main()
