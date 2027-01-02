package com.audiopile.core.downloader;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.audiopile.core.metadata.AudioMetadata;
import com.audiopile.core.metadata.AudioMetadata.InvalidAudioException;
import com.audiopile.core.model.AudioFormat;
import com.audiopile.core.model.ProviderTrack;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class M4aRepackagerTest {
    private static final byte[] FIRST_FRAGMENT = {1, 2, 3, 4, 5, 6, 7};
    private static final byte[] SECOND_FRAGMENT = {8, 9, 10};

    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void repackagedFileHasNoFragmentsAndKeepsEverySampleByteForByte() throws Exception {
        File file = write(fragmentedM4a("mp4a"));

        M4aRepackager.prepare(file, AudioFormat.M4A, () -> {});

        byte[] result = Files.readAllBytes(file.toPath());
        assertFalse(contains(result, "moof"));
        assertFalse(contains(result, "mvex"));
        assertTrue(contains(result, "stco"));
        byte[] samples = concat(FIRST_FRAGMENT, SECOND_FRAGMENT);
        int mdat = indexOf(result, "mdat") + 4;
        assertArrayEquals(samples, Arrays.copyOfRange(result, mdat, mdat + samples.length));
    }

    @Test public void repackagedFileCanBeTaggedAndReadBack() throws Exception {
        File file = write(fragmentedM4a("mp4a"));
        M4aRepackager.prepare(file, AudioFormat.M4A, () -> {});
        ProviderTrack track = new ProviderTrack("youtube:616263", "Example", "Artist", "Album", 1, 200, "");

        AudioMetadata.write(file, track, "https://www.youtube.com/watch?v=abc");

        try (InputStream input = Files.newInputStream(file.toPath())) {
            assertEquals("Example", AudioMetadata.read(input, file.getName()).title());
        }
    }

    @Test public void fileWithoutFragmentsIsLeftUntouched() throws Exception {
        byte[] plain = concat(box("ftyp", new byte[16]), box("moov", new byte[8]), box("mdat", new byte[]{1, 2}));
        File file = write(plain);

        M4aRepackager.prepare(file, AudioFormat.M4A, () -> {});

        assertArrayEquals(plain, Files.readAllBytes(file.toPath()));
    }

    @Test public void webmFilesAreNotTouched() throws Exception {
        byte[] bytes = fragmentedM4a("mp4a");
        File file = write(bytes);

        M4aRepackager.prepare(file, AudioFormat.WEBM, () -> {});

        assertArrayEquals(bytes, Files.readAllBytes(file.toPath()));
    }

    @Test(expected = InvalidAudioException.class) public void nonAacAudioIsRejected() throws Exception {
        M4aRepackager.prepare(write(fragmentedM4a("alac")), AudioFormat.M4A, () -> {});
    }

    @Test(expected = InvalidAudioException.class) public void truncatedFileIsRejected() throws Exception {
        byte[] bytes = fragmentedM4a("mp4a");
        M4aRepackager.prepare(write(Arrays.copyOf(bytes, bytes.length - 5)), AudioFormat.M4A, () -> {});
    }

    @Test(expected = InvalidAudioException.class) public void fragmentsOfAnotherTrackAreRejected() throws Exception {
        M4aRepackager.prepare(write(fragmentedM4a("mp4a", 2)), AudioFormat.M4A, () -> {});
    }

    @Test public void cancellationBeforeStartLeavesTheFileUntouched() throws Exception {
        byte[] bytes = fragmentedM4a("mp4a");
        File file = write(bytes);

        assertCancelled(file, 1);

        assertArrayEquals(bytes, Files.readAllBytes(file.toPath()));
        assertNoTemporaryFiles();
    }

    @Test public void cancellationAfterTheNewFileIsWrittenLeavesTheOriginalAndNoTemporaryFile() throws Exception {
        byte[] bytes = fragmentedM4a("mp4a");
        File file = write(bytes);
        int[] checks = {0};
        M4aRepackager.prepare(write(bytes, "counting.m4a"), AudioFormat.M4A, () -> checks[0]++);

        assertCancelled(file, checks[0]);

        assertArrayEquals(bytes, Files.readAllBytes(file.toPath()));
        assertNoTemporaryFiles();
    }

    private static void assertCancelled(File file, int cancelAtCheck) throws Exception {
        int[] checks = {0};
        try {
            M4aRepackager.prepare(file, AudioFormat.M4A, () -> {
                if (++checks[0] == cancelAtCheck) throw new InterruptedException("cancelled");
            });
        } catch (InterruptedException expected) {
            return;
        }
        throw new AssertionError("Expected an InterruptedException");
    }

    private void assertNoTemporaryFiles() {
        String[] leftovers = folder.getRoot().list((directory, name) -> name.startsWith("container-"));
        assertEquals(0, leftovers.length);
    }

    private File write(byte[] bytes) throws Exception {
        return write(bytes, "source.m4a");
    }

    private File write(byte[] bytes, String name) throws Exception {
        File file = folder.newFile(name);
        Files.write(file.toPath(), bytes);
        return file;
    }

    /** One AAC track whose samples sit in two movie fragments, as YouTube streams deliver them. */
    private static byte[] fragmentedM4a(String sampleType) {
        return fragmentedM4a(sampleType, 1);
    }

    /** The fragments always belong to track 1, so another {@code trackId} leaves the movie track without samples. */
    private static byte[] fragmentedM4a(String sampleType, int trackId) {
        byte[] movie = box("moov", concat(
                box("mvhd", header(1000, 0)),
                box("trak", concat(box("tkhd", trackHeader(trackId)),
                        box("mdia", concat(box("mdhd", header(44100, 0)),
                                box("minf", box("stbl", box("stsd", sampleDescription(sampleType)))))))),
                box("mvex", box("trex", ints(0, 1, 1, 1024, 0, 0)))));
        return concat(box("ftyp", new byte[16]), movie, fragment(FIRST_FRAGMENT, 3, 4), fragment(SECOND_FRAGMENT, 1, 2));
    }

    /** A movie fragment holding {@code sizes} as consecutive samples taken from {@code data}. */
    private static byte[] fragment(byte[] data, int... sizes) {
        int moofSize = box("moof", moof(0, sizes)).length;
        return concat(box("moof", moof(moofSize + 8, sizes)), box("mdat", data));
    }

    private static byte[] moof(int dataOffset, int... sizes) {
        int[] run = new int[3 + sizes.length];
        run[0] = 0x201;
        run[1] = sizes.length;
        run[2] = dataOffset;
        System.arraycopy(sizes, 0, run, 3, sizes.length);
        return concat(box("mfhd", ints(0, 1)),
                box("traf", concat(box("tfhd", ints(0, 1)), box("trun", ints(run)))));
    }

    private static byte[] header(int timescale, int duration) {
        return ints(0, 0, 0, timescale, duration, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
    }

    private static byte[] trackHeader(int trackId) {
        return ints(0, 0, 0, trackId, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
    }

    private static byte[] sampleDescription(String sampleType) {
        return concat(ints(0, 1), box(sampleType, new byte[28]));
    }

    private static byte[] box(String type, byte[] payload) {
        return ByteBuffer.allocate(8 + payload.length).putInt(8 + payload.length)
                .put(type.getBytes(StandardCharsets.ISO_8859_1)).put(payload).array();
    }

    private static byte[] ints(int... values) {
        ByteBuffer out = ByteBuffer.allocate(values.length * 4);
        for (int value : values) out.putInt(value);
        return out.array();
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) out.writeBytes(part);
        return out.toByteArray();
    }

    private static boolean contains(byte[] bytes, String text) {
        return indexOf(bytes, text) >= 0;
    }

    private static int indexOf(byte[] bytes, String text) {
        byte[] wanted = text.getBytes(StandardCharsets.ISO_8859_1);
        for (int index = 0; index + wanted.length <= bytes.length; index++) {
            if (Arrays.equals(bytes, index, index + wanted.length, wanted, 0, wanted.length)) return index;
        }
        return -1;
    }
}
