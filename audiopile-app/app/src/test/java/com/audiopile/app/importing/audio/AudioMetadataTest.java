package com.audiopile.app.importing.audio;

import com.audiopile.app.importing.Mp3Metadata;
import com.audiopile.app.importing.RemoteTrack;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import static org.junit.Assert.*;

/** Synthetic container fixtures verify tagging without media codecs, processes or real recordings. */
public class AudioMetadataTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    static final RemoteTrack TRACK = new RemoteTrack("youtube:616263", "Example", "Artist", "Album", 1, 200, "");
    static final String VIDEO = "https://www.youtube.com/watch?v=abcdefghijk";

    @Test public void m4aMetadataKeepsMediaPositionsAndAbsoluteChunkOffsets() throws Exception {
        File file = temp.newFile("example.m4a");
        byte[] source = m4a();
        Files.write(file.toPath(), source);
        AudioMetadata.write(file, TRACK, VIDEO);
        byte[] tagged = Files.readAllBytes(file.toPath());
        int movie = 24;
        assertEquals("free", new String(tagged, movie + 4, 4, StandardCharsets.ISO_8859_1));
        assertArrayEquals(Arrays.copyOfRange(source, movie + 8, source.length),
                Arrays.copyOfRange(tagged, movie + 8, source.length));
        assertEquals("moov", new String(tagged, source.length + 4, 4, StandardCharsets.ISO_8859_1));
        assertEquals(60, ByteBuffer.wrap(tagged).getInt(source.length + 24));
        assertTags(file);
        AudioMetadata.write(file, TRACK, VIDEO);
        assertTags(file);
    }

    @Test public void zeroSizedMediaAtomIsBoundedBeforeAppendingNewMovie() throws Exception {
        byte[] source = m4a();
        int media = source.length - 12;
        ByteBuffer.wrap(source).putInt(media, 0);
        File file = temp.newFile("open.m4a");
        Files.write(file.toPath(), source);
        AudioMetadata.write(file, TRACK, VIDEO);
        assertEquals(12, ByteBuffer.wrap(Files.readAllBytes(file.toPath())).getInt(media));
        assertTags(file);
    }

    @Test public void webmTagsExtendSegmentWithoutChangingClusters() throws Exception {
        File file = temp.newFile("example.webm");
        byte[] source = webm();
        Files.write(file.toPath(), source);
        AudioMetadata.write(file, TRACK, VIDEO);
        byte[] tagged = Files.readAllBytes(file.toPath());
        assertArrayEquals(Arrays.copyOfRange(source, 10, source.length),
                Arrays.copyOfRange(tagged, 10, source.length));
        assertEquals(0xff, tagged[9] & 0xff);
        assertTags(file);
    }

    @Test public void legacyMp3AttributionRemainsReadableAndMalformedNewAudioIsRejected() throws Exception {
        File mp3 = temp.newFile("existing.mp3");
        Files.write(mp3.toPath(), new byte[64]);
        Mp3Metadata.write(mp3, TRACK, VIDEO);
        assertTags(mp3);
        for (String extension : new String[]{"m4a", "webm"}) {
            File broken = temp.newFile("broken." + extension);
            Files.write(broken.toPath(), "not audio".getBytes(StandardCharsets.UTF_8));
            assertThrows(java.io.IOException.class, () -> AudioMetadata.write(broken, TRACK, VIDEO));
        }
    }

    @Test public void tagsRemainDiscoverableAfterUnknownLengthWebmClusters() throws Exception {
        byte[] source = webm();
        source[14] = (byte) 0xff;
        source[15] = (byte) 0xe7;
        source[16] = (byte) 0x81;
        File file = temp.newFile("unbounded.webm");
        Files.write(file.toPath(), source);
        AudioMetadata.write(file, TRACK, VIDEO);
        assertTags(file);
    }

    @Test public void fragmentedM4aMustBePreparedBeforeTaggingWithoutChangingItsInitialization() throws Exception {
        File file = temp.newFile("fragmented.m4a");
        byte[] source = join(m4a(), box("moof", new byte[0]));
        Files.write(file.toPath(), source);
        assertThrows(AudioMetadata.InvalidAudioException.class, () -> AudioMetadata.write(file, TRACK, VIDEO));
        assertArrayEquals(source, Files.readAllBytes(file.toPath()));
    }

    @Test public void androidQuickTimeMetadataCanCoexistWithReadableAudiopileTags() throws Exception {
        for (boolean nested : new boolean[]{false, true}) {
            byte[] metadata = box("meta", box("hdlr", new byte[24]));
            File file = temp.newFile("android-" + nested + ".m4a");
            Files.write(file.toPath(), join(box("ftyp", new byte[16]),
                    box("mdat", new byte[]{1, 2, 3, 4}),
                    box("moov", nested ? box("udta", metadata) : metadata)));
            AudioMetadata.write(file, TRACK, VIDEO);
            assertTags(file);
            AudioMetadata.write(file, TRACK, VIDEO);
            assertTags(file);
        }
    }

    private static void assertTags(File file) throws Exception {
        try (var input = Files.newInputStream(file.toPath())) {
            assertEquals(new AudioMetadata.Tags("Example", "Artist", "Album", "youtube:616263", VIDEO),
                    AudioMetadata.read(input, file.getName()));
        }
    }

    static byte[] m4a() throws Exception {
        byte[] ftyp = box("ftyp", new byte[16]);
        byte[] chunkTable = new byte[12];
        ByteBuffer.wrap(chunkTable).putInt(4, 1).putInt(8, 60);
        byte[] moov = box("moov", box("stco", chunkTable));
        return join(ftyp, moov, box("mdat", new byte[]{1, 2, 3, 4}));
    }

    static byte[] webm() {
        return new byte[]{0x1a, 0x45, (byte) 0xdf, (byte) 0xa3, (byte) 0x80,
                0x18, 0x53, (byte) 0x80, 0x67, (byte) 0x88,
                0x1f, 0x43, (byte) 0xb6, 0x75, (byte) 0x83, 1, 2, 3};
    }

    private static byte[] box(String name, byte[] payload) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream output = new DataOutputStream(bytes);
        output.writeInt(payload.length + 8);
        output.write(name.getBytes(StandardCharsets.ISO_8859_1));
        output.write(payload);
        return bytes.toByteArray();
    }

    private static byte[] join(byte[]... parts) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        for (byte[] part : parts) output.write(part);
        return output.toByteArray();
    }
}
