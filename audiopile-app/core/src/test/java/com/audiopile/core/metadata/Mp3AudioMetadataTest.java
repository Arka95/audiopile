package com.audiopile.core.metadata;

import com.audiopile.core.model.ProviderTrack;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

/** ID3 attribution written by Audiopile and by the Python tools stays mutually readable. */
public class Mp3AudioMetadataTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void readsPythonMutagenStandardAndCustomTags() throws Exception {
        try (InputStream input = getClass().getResourceAsStream("/metadata/python-v23.id3")) {
            assertNotNull(input);
            Mp3AudioMetadata.Tags tags = Mp3AudioMetadata.read(input);
            assertEquals("Caf\u00e9 \u266b", tags.title());
            assertEquals("Artist", tags.artist());
            assertEquals("Album", tags.album());
            assertEquals("AMAZON1", tags.trackId());
            assertEquals("https://www.youtube.com/watch?v=abcdefghijk", tags.youtubeUrl());
        }
    }

    @Test public void id3UnicodeAttributionRoundTripsAndRetaggingPreservesAudio() throws Exception {
        File file = temporary.newFile("tagged.mp3");
        byte[] audio = new byte[128];
        Arrays.fill(audio, (byte) 42);
        Files.write(file.toPath(), audio);
        ProviderTrack track = new ProviderTrack("AMAZON1", "Caf\u00e9 \u266b", "Artist", "Album", 1, 120, "");
        Mp3AudioMetadata.write(file, track, "https://www.youtube.com/watch?v=abcdefghijk");
        try (InputStream input = new FileInputStream(file)) {
            Mp3AudioMetadata.Tags tags = Mp3AudioMetadata.read(input);
            assertEquals(track.title(), tags.title());
            assertEquals(track.artist(), tags.artist());
            assertEquals(track.album(), tags.album());
            assertEquals(track.trackId(), tags.trackId());
        }
        Mp3AudioMetadata.write(file, track, "https://www.youtube.com/watch?v=lmnopqrstuv");
        byte[] bytes = Files.readAllBytes(file.toPath());
        assertArrayEquals(audio, Arrays.copyOfRange(bytes, bytes.length - audio.length, bytes.length));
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
        tag.write(new byte[]{'I', 'D', '3', 3, 0, 0, 0, 0, 0, (byte) (10 + payload.size())});
        tag.write("TXXX".getBytes(StandardCharsets.ISO_8859_1));
        tag.write(new byte[]{0, 0, 0, (byte) payload.size(), 0, 0});
        payload.writeTo(tag);
        assertEquals("B012345678", Mp3AudioMetadata.read(new ByteArrayInputStream(tag.toByteArray())).trackId());
    }
}
