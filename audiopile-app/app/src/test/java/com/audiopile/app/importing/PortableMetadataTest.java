package com.audiopile.app.importing;

import com.audiopile.app.importing.providers.amazon.AmazonLinks;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

import static org.junit.Assert.*;

/** Cross-platform signatures, ID3 attribution and share parsing without real media or network. */
public class PortableMetadataTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void invalidExtractorOptionsStopWithoutBlindRetries() throws Exception {
        java.util.ArrayList<Integer> attempts = new java.util.ArrayList<>();
        SongRetryHandler.Outcome<String> outcome = new SongRetryHandler(delay -> {}).run(0,
                () -> { throw new Exception("yt-dlp: error: no such option: --unsupported-option"); },
                attempts::add, (strategy, failure) -> true, () -> {});
        assertEquals(ImportFailure.Code.INVALID_INPUT, outcome.failure().code());
        assertEquals(List.of(1), attempts);
    }

    @Test public void metadataSignatureMatchesPythonJsonGoldenValue() {
        assertEquals("264475112e4c", ImportIds.metadataSignature(
                new RemoteTrack("AMAZON1", "Caf\u00e9 \u266b", "Artist", "Album", 1, 120, "")));
        assertTrue(new RemoteTrack("ID", " Title ", " Artist ", "", 1, -1, "").matches(
                new RemoteTrack("", "title", "artist", "", 0, -1, "")));
        assertFalse(new RemoteTrack("OTHER", "Title", "Artist", "", 1, -1, "").matches(
                new RemoteTrack("ID", "Title", "Artist", "", 0, -1, "")));
    }

    @Test public void readsPythonMutagenStandardAndCustomTags() throws Exception {
        try (InputStream input = getClass().getResourceAsStream("/metadata/python-v23.id3")) {
            assertNotNull(input);
            Mp3Metadata.Tags tags = Mp3Metadata.read(input);
            assertEquals("Caf\u00e9 \u266b", tags.title());
            assertEquals("Artist", tags.artist());
            assertEquals("Album", tags.album());
            assertEquals("AMAZON1", tags.songId());
            assertEquals("https://www.youtube.com/watch?v=abcdefghijk", tags.youtubeUrl());
        }
    }

    @Test public void id3UnicodeAttributionRoundTripsAndRetaggingPreservesAudio() throws Exception {
        File file = temporary.newFile("tagged.mp3");
        byte[] audio = new byte[128];
        java.util.Arrays.fill(audio, (byte) 42);
        Files.write(file.toPath(), audio);
        RemoteTrack track = new RemoteTrack("AMAZON1", "Caf\u00e9 \u266b", "Artist", "Album", 1, 120, "");
        Mp3Metadata.write(file, track, "https://www.youtube.com/watch?v=abcdefghijk");
        try (InputStream input = new FileInputStream(file)) {
            Mp3Metadata.Tags tags = Mp3Metadata.read(input);
            assertEquals(track.title(), tags.title());
            assertEquals(track.artist(), tags.artist());
            assertEquals(track.album(), tags.album());
            assertEquals(track.songId(), tags.songId());
        }
        Mp3Metadata.write(file, track, "https://www.youtube.com/watch?v=lmnopqrstuv");
        byte[] bytes = Files.readAllBytes(file.toPath());
        assertArrayEquals(audio, java.util.Arrays.copyOfRange(bytes, bytes.length - audio.length, bytes.length));
        assertEquals(3, bytes[3]);
    }

    @Test public void readsMutagenCompatibleLittleEndianCustomFrame() throws Exception {
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        payload.write(1);
        payload.write(new byte[]{(byte) 255, (byte) 254});
        payload.write("song_id".getBytes(StandardCharsets.UTF_16LE));
        payload.write(new byte[]{0, 0, (byte) 255, (byte) 254});
        payload.write("B012345678".getBytes(StandardCharsets.UTF_16LE));
        ByteArrayOutputStream tag = new ByteArrayOutputStream();
        tag.write(new byte[]{'I','D','3',3,0,0,0,0,0,(byte)(10 + payload.size())});
        tag.write("TXXX".getBytes(StandardCharsets.ISO_8859_1));
        tag.write(new byte[]{0,0,0,(byte)payload.size(),0,0});
        payload.writeTo(tag);
        assertEquals("B012345678", Mp3Metadata.read(new ByteArrayInputStream(tag.toByteArray())).songId());
    }

    @Test public void shareParserAcceptsMultiplePlaylistsAndRejectsOtherHosts() {
        assertEquals(List.of("https://music.amazon.in/playlists/ONE",
                        "https://music.amazon.com/user-playlists/TWO"),
                AmazonLinks.fromText(List.of("Listen https://music.amazon.in/playlists/ONE?ref=share\n"
                        + "https://music.amazon.com/user-playlists/TWO. "
                        + "https://music.amazon.in/playlists/ONE "
                        + "https://evil.example/playlists/BAD")));
    }

    @Test public void retryPolicyBackoffIsBoundedAndCancellationPropagates() throws Exception {
        java.util.ArrayList<Long> waits = new java.util.ArrayList<>();
        java.util.ArrayList<Integer> attempts = new java.util.ArrayList<>();
        SongRetryHandler.Outcome<String> outcome = new SongRetryHandler(waits::add).run(0,
                () -> { throw new java.net.SocketTimeoutException(); }, attempts::add,
                (strategy, failure) -> true, () -> {});
        assertEquals(List.of(1, 2, 3), attempts);
        assertEquals(List.of(500L, 1000L), waits);
        assertEquals(ImportFailure.Code.TRANSIENT, outcome.failure().code());
        assertThrows(InterruptedException.class, () -> new SongRetryHandler().run(0,
                () -> { throw new InterruptedException(); }, ignored -> {}, (strategy, failure) -> true, () -> {}));
    }
}
