package com.audiopile.app.importing.providers.amazon;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.audiopile.app.importing.Playlist;
import com.audiopile.app.importing.RemotePlaylist;
import com.audiopile.app.importing.audio.AudioMetadata;
import com.audiopile.app.importing.audio.AudioSettings;
import com.audiopile.app.importing.audio.AudioFormat;
import com.audiopile.app.importing.audio.NewPipeDownloader;

import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.*;

/** Opt-in live metadata and optional fresh-audio acceptance without publishing to the user's library. */
@RunWith(AndroidJUnit4.class)
public class AmazonPlaylistImportTest {
    @Test(timeout = 100_000) public void readsRenderedPublicPlaylistThroughTheProductionAdapter() throws Exception {
        String url = InstrumentationRegistry.getArguments().getString("amazon_playlist_url");
        Assume.assumeTrue("Requires an explicitly supplied public playlist URL.", url != null);
        RemotePlaylist result = new AmazonPlaylistImporter(
                InstrumentationRegistry.getInstrumentation().getTargetContext())
                .importPlaylist(new Playlist(url), () -> {});
        assertFalse(result.name().isBlank());
        assertFalse(result.tracks().isEmpty());
        String expected = InstrumentationRegistry.getArguments().getString("amazon_expected_count");
        if (expected != null) {
            assertEquals(Integer.parseInt(expected), result.tracks().size());
            assertTrue(result.countVerified());
        }
        assertTrue(result.tracks().stream().allMatch(track ->
                !track.title().isBlank() && !track.songId().isBlank() && !track.songUrl().isBlank()));
        if ("true".equals(InstrumentationRegistry.getArguments().getString("amazon_download_first_song"))) {
            var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
            var track = result.tracks().get(0);
            try (var group = new NewPipeDownloader.Group(
                    new java.io.File(context.getCacheDir(), "audiopile-import"),
                    "fresh-audio-probe-" + java.util.UUID.randomUUID(),
                    new AudioSettings(AudioFormat.M4A, 192, false), () -> {});
                 var downloader = group.open(track, ignored -> {})) {
                String video = downloader.search(track, 0, java.util.Set.of());
                java.io.File file = downloader.download(track, video, true);
                assertTrue(file.length() > 0);
                try (var input = java.nio.file.Files.newInputStream(file.toPath())) {
                    assertEquals(track.songId(), AudioMetadata.read(input, file.getName()).songId());
                }
            }
        }
    }
}
