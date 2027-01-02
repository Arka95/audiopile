package com.audiopile.core.metadata;

import com.audiopile.core.metadata.Mp3AudioMetadata;
import com.audiopile.core.model.ProviderTrack;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;
/** Synthetic container fixtures verify tagging without media codecs, processes or real audio. */
public class AudioMetadataTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    static final ProviderTrack TRACK = new ProviderTrack("youtube:616263", "Example", "Artist", "Album", 1, 200, "");
    public static final String VIDEO = "https://www.youtube.com/watch?v=abcdefghijk";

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
        Mp3AudioMetadata.write(mp3, TRACK, VIDEO);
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

    @Test public void albumArtistAndGenreOfTheTrackAreSaved() throws Exception {
        for (String name : new String[]{"details.m4a", "details.webm"}) {
            File file = temp.newFile(name);
            Files.write(file.toPath(), name.endsWith("m4a") ? m4a() : webm());
            AudioMetadata.write(file, TRACK.withDetails("Album", "Older Artist", "Pop"), VIDEO);
            AudioMetadata.write(file, TRACK.withDetails("Album", "Various Artists", "Rock"), VIDEO);
            try (var input = Files.newInputStream(file.toPath())) {
                AudioMetadata.Tags tags = AudioMetadata.read(input, name);
                assertEquals(name, "Various Artists/Rock", tags.albumArtist() + "/" + tags.genre());
            }
        }
    }

    private static void assertTags(File file) throws Exception {
        try (var input = Files.newInputStream(file.toPath())) {
            assertEquals(new AudioMetadata.Tags("Example", "Artist", "Album", "youtube:616263", VIDEO),
                    AudioMetadata.read(input, file.getName()));
        }
    }

    @Test public void m4aEmbedsBinaryJpegCoverWithoutMovingEncodedMedia() throws Exception {
        File file = temp.newFile("cover.m4a");
        byte[] source = m4a();
        byte[] jpeg = {(byte) 0xff, (byte) 0xd8, 0, (byte) 0xff, (byte) 0xd9};
        Files.write(file.toPath(), source);
        AudioMetadata.write(file, TRACK, VIDEO, jpeg);
        byte[] tagged = Files.readAllBytes(file.toPath());
        int cover = new String(tagged, StandardCharsets.ISO_8859_1).lastIndexOf("covr");
        assertTrue(cover > source.length);
        assertEquals(13, ByteBuffer.wrap(tagged).getInt(cover + 12));
        assertArrayEquals(Arrays.copyOfRange(source, source.length - 4, source.length),
                Arrays.copyOfRange(tagged, source.length - 4, source.length));
        assertEquals(60, ByteBuffer.wrap(tagged).getInt(source.length + 24));
        try (var input = Files.newInputStream(file.toPath())) {
            assertArrayEquals(jpeg, AudioMetadata.readCoverArt(input, file.getName()));
        }
        assertTags(file);
        AudioMetadata.write(file, TRACK, VIDEO);
        try (var input = Files.newInputStream(file.toPath())) {
            assertArrayEquals(jpeg, AudioMetadata.readCoverArt(input, file.getName()));
        }
    }

    @Test public void missingCoverEnrichmentPreservesTextAndNeverReplacesAnExistingCover() throws Exception {
        File file = temp.newFile("enriched.m4a");
        Files.write(file.toPath(), m4a());
        AudioMetadata.write(file, TRACK, VIDEO);
        byte[] jpeg = {(byte) 0xff, (byte) 0xd8, 5, (byte) 0xff, (byte) 0xd9};
        AudioMetadata.addMissingCoverArt(file, jpeg);
        assertTags(file);
        try (var input = Files.newInputStream(file.toPath())) {
            assertArrayEquals(jpeg, AudioMetadata.readCoverArt(input, file.getName()));
        }
        byte[] enriched = Files.readAllBytes(file.toPath());
        AudioMetadata.addMissingCoverArt(file, new byte[]{1, 2, 3});
        assertArrayEquals(enriched, Files.readAllBytes(file.toPath()));
    }

    @Test public void mp3CoverEnrichmentPreservesAudioAndRawV3V4Frames() throws Exception {
        byte[] audio = new byte[64];
        for (int index = 0; index < audio.length; index++) audio[index] = (byte) index;
        byte[] jpeg = new byte[300];
        jpeg[0] = (byte) 0xff; jpeg[1] = (byte) 0xd8;
        jpeg[298] = (byte) 0xff; jpeg[299] = (byte) 0xd9;
        for (int version : new int[]{0, 3, 4}) {
            File file = temp.newFile("cover-v" + version + ".mp3");
            Files.write(file.toPath(), audio);
            if (version != 0) Mp3AudioMetadata.write(file, TRACK, VIDEO);
            byte[] original = Files.readAllBytes(file.toPath());
            int oldTag = version == 0 ? 0 : mp3TagLength(original);
            if (version != 0) {
                boolean privateFrame = false;
                original[3] = (byte) version;
                for (int position = 10; position < oldTag;) {
                    int size = ByteBuffer.wrap(original).getInt(position + 4);
                    String name = new String(original, position, 4, StandardCharsets.ISO_8859_1);
                    if (!privateFrame && name.equals("TXXX")) {
                        System.arraycopy("XZZZ".getBytes(StandardCharsets.ISO_8859_1), 0, original, position, 4);
                        privateFrame = true;
                    }
                    if (version == 4) {
                        for (int index = 0; index < 4; index++) {
                            original[position + 4 + index] = (byte) (size >>> (21 - 7 * index) & 127);
                        }
                    }
                    position += 10 + size;
                }
                Files.write(file.toPath(), original);
            }
            AudioMetadata.Tags tags;
            try (var input = Files.newInputStream(file.toPath())) {
                tags = AudioMetadata.read(input, file.getName());
            }
            AudioMetadata.addMissingCoverArt(file, jpeg);
            byte[] updated = Files.readAllBytes(file.toPath());
            assertEquals(version == 0 ? 3 : version, updated[3]);
            assertArrayEquals(audio, Arrays.copyOfRange(updated, mp3TagLength(updated), updated.length));
            if (oldTag > 0) {
                assertArrayEquals(Arrays.copyOfRange(original, 10, oldTag),
                        Arrays.copyOfRange(updated, 10, oldTag));
            }
            try (var input = Files.newInputStream(file.toPath())) {
                assertEquals(tags, AudioMetadata.read(input, file.getName()));
            }
            try (var input = Files.newInputStream(file.toPath())) {
                assertArrayEquals(jpeg, AudioMetadata.readCoverArt(input, file.getName()));
            }
            AudioMetadata.addMissingCoverArt(file, new byte[]{1, 2, 3});
            assertArrayEquals(updated, Files.readAllBytes(file.toPath()));
        }
    }

    @Test public void fillingMissingDetailsAddsOnlyBlankTagsAndKeepsTheSound() throws Exception {
        ProviderTrack blankAlbum = new ProviderTrack("youtube:616263", "Example", "Artist", "", 0, -1, "");
        AudioDetails details = new AudioDetails("New Album", "Band", "Rock");
        for (String type : new String[]{"m4a", "webm", "mp3"}) {
            File file = temp.newFile("fill." + type);
            byte[] source = type.equals("m4a") ? m4a() : type.equals("webm") ? webm()
                    : "sixteen bytes ok".getBytes(StandardCharsets.UTF_8);
            Files.write(file.toPath(), source);
            if (type.equals("mp3")) Mp3AudioMetadata.write(file, blankAlbum, VIDEO);
            else AudioMetadata.write(file, blankAlbum, VIDEO);

            assertTrue(type, AudioMetadata.fillMissing(file, details, null));
            assertEquals(type, new AudioMetadata.Tags("Example", "Artist", "New Album", "youtube:616263", VIDEO,
                    "Band", "Rock"), tags(file));
            byte[] filled = Files.readAllBytes(file.toPath());
            if (type.equals("mp3")) {
                assertArrayEquals(source, Arrays.copyOfRange(filled, mp3TagLength(filled), filled.length));
            } else {
                assertArrayEquals(Arrays.copyOfRange(source, source.length - 3, source.length),
                        Arrays.copyOfRange(filled, source.length - 3, source.length));
            }

            assertFalse(type, AudioMetadata.fillMissing(file, new AudioDetails("Other", "Other", "Other"), null));
            assertArrayEquals(type, filled, Files.readAllBytes(file.toPath()));
        }
    }

    @Test public void fillingAnM4aKeepsItsNumberedGenre() throws Exception {
        File file = temp.newFile("genre.m4a");
        byte[] items = box("ilst", box("gnre", box("data", new byte[]{0, 0, 0, 0, 0, 0, 0, 0, 0, 18})));
        Files.write(file.toPath(), join(box("ftyp", new byte[16]), box("mdat", new byte[]{1, 2, 3, 4}),
                box("moov", box("udta", box("meta", join(new byte[4], box("hdlr", new byte[24]), items))))));

        assertTrue(AudioMetadata.fillMissing(file, new AudioDetails("Album", "", "Rock"), null));

        assertEquals("Album", tags(file).album());
        assertEquals("", tags(file).genre());
        assertTrue(new String(Files.readAllBytes(file.toPath()), StandardCharsets.ISO_8859_1).lastIndexOf("gnre")
                > 60);
    }

    private static AudioMetadata.Tags tags(File file) throws Exception {
        try (var input = Files.newInputStream(file.toPath())) { return AudioMetadata.read(input, file.getName()); }
    }

    @Test public void unsupportedMp3TagLayoutsAreNotModified() throws Exception {
        File file = temp.newFile("extended.mp3");
        Files.write(file.toPath(), new byte[64]);
        Mp3AudioMetadata.write(file, TRACK, VIDEO);
        byte[] original = Files.readAllBytes(file.toPath());
        original[5] = 0x40;
        Files.write(file.toPath(), original);
        assertThrows(java.io.IOException.class, () -> AudioMetadata.addMissingCoverArt(file, new byte[]{1}));
        assertArrayEquals(original, Files.readAllBytes(file.toPath()));
    }

    private static int mp3TagLength(byte[] bytes) {
        return 10 + ((bytes[6] & 127) << 21 | (bytes[7] & 127) << 14
                | (bytes[8] & 127) << 7 | bytes[9] & 127);
    }

    public static byte[] m4a() throws Exception {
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
