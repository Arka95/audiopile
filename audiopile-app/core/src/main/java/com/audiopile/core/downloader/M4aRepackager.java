package com.audiopile.core.downloader;

import static com.audiopile.core.downloader.FragmentedSamples.defaults;
import static com.audiopile.core.downloader.FragmentedSamples.fragmentSamples;
import static com.audiopile.core.downloader.Mp4Boxes.MAX_UNSIGNED_INT;
import static com.audiopile.core.downloader.Mp4Boxes.boxes;
import static com.audiopile.core.downloader.Mp4Boxes.invalid;
import static com.audiopile.core.downloader.Mp4Boxes.only;
import static com.audiopile.core.downloader.TrackInfo.mediaHeader;
import static com.audiopile.core.downloader.TrackInfo.requireAac;
import static com.audiopile.core.downloader.TrackInfo.timescale;
import static com.audiopile.core.downloader.TrackInfo.trackId;

import com.audiopile.core.downloader.FragmentedSamples.Sample;
import com.audiopile.core.downloader.Mp4Boxes.Box;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.model.AudioFormat;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.List;

/**
 * Rewrites a fragmented AAC M4A (moof/mdat pairs) as a conventional M4A (one mdat plus one moov).
 * The AAC samples are copied byte for byte; only the container indexes are rebuilt, so tagging
 * and playback work on every platform without a media framework. The whole file is held in memory
 * (capped at 96 MiB) and any malformed structure surfaces as an invalid-Audio IOException.
 */
public final class M4aRepackager {
    private static final int MAX_FILE_BYTES = 96 * 1024 * 1024;
    private static final int SAMPLES_PER_CANCELLATION_CHECK = 1024;
    private static final byte[] FILE_TYPE = fileType();

    /** Static-only utility; never instantiated. */
    private M4aRepackager() {}

    /** Replace the file with a conventional M4A when it holds movie fragments; keep it when it does not.
     * The new file is written beside the source and moved over it only after it is complete.
     */
    public static void prepare(File file, AudioFormat format, ICancellation stop)
            throws IOException, InterruptedException {
        if (format != AudioFormat.M4A) return;
        stop.check();
        if (file.length() > MAX_FILE_BYTES) throw invalid("The source AAC container is too large.");
        try {
            repackage(file, ByteBuffer.wrap(Files.readAllBytes(file.toPath())), stop);
        } catch (IndexOutOfBoundsException | IllegalArgumentException | NegativeArraySizeException malformed) {
            throw invalid("The source AAC container is malformed.");
        }
    }

    /**
     * Parse the whole container and, if it contains moof boxes, write a rebuilt file and atomically move it over the source.
     * Requires exactly one moov and one trak holding AAC; media and movie durations are summed from the samples and rescaled
     * between the two timescales. The temp file is always deleted, so a failure or cancellation leaves the original intact.
     */
    private static void repackage(File file, ByteBuffer source, ICancellation stop)
            throws IOException, InterruptedException {
        List<Box> top = boxes(source, 0, source.limit());
        if (top.stream().noneMatch(box -> box.type().equals("moof"))) return;

        Box moov = only(top, "moov");
        List<Box> movie = boxes(source, moov.payload(), moov.end());
        Box track = only(movie, "trak");
        int trackId = trackId(source, track);
        requireAac(source, track);
        List<Sample> samples = fragmentSamples(source, top, trackId, defaults(source, movie, trackId), stop);
        if (samples.isEmpty()) throw invalid("The source AAC container has no audio samples.");

        long mediaDuration = samples.stream().mapToLong(Sample::duration).sum();
        long movieDuration = mediaDuration * timescale(source, only(movie, "mvhd"))
                / timescale(source, mediaHeader(source, track));
        long dataSize = samples.stream().mapToLong(Sample::size).sum();
        // The single chunk starts after ftyp plus the 8-byte mdat header; stco holds 32-bit offsets, hence the limit.
        long chunkOffset = FILE_TYPE.length + 8L;
        if (chunkOffset + dataSize > MAX_UNSIGNED_INT) throw invalid("The source AAC container is too large.");

        byte[] rebuilt = new MovieRewriter(source, samples, chunkOffset, mediaDuration, movieDuration).movie(moov);
        File temporary = File.createTempFile("container-", ".m4a", file.getParentFile());
        try {
            write(temporary, source, samples, dataSize, rebuilt, stop);
            stop.check();
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary.toPath());
        }
    }

    /**
     * Write ftyp, then one mdat containing every sample back to back, then the rebuilt moov (moov last is fine because
     * chunkOffset was computed from the fixed ftyp size). Checks cancellation every 1024 samples to keep large files responsive.
     */
    private static void write(File target, ByteBuffer source, List<Sample> samples, long dataSize, byte[] movie,
            ICancellation stop) throws IOException, InterruptedException {
        try (DataOutputStream output = new DataOutputStream(new BufferedOutputStream(
                Files.newOutputStream(target.toPath())))) {
            output.write(FILE_TYPE);
            output.writeInt((int) (dataSize + 8));
            output.writeBytes("mdat");
            int written = 0;
            for (Sample sample : samples) {
                if (++written % SAMPLES_PER_CANCELLATION_CHECK == 0) stop.check();
                output.write(source.array(), sample.offset(), sample.size());
            }
            output.write(movie);
        }
    }

    /** Build the fixed 28-byte ftyp box: size, major brand "M4A ", minor version 0, then compatible brands "M4A ", "mp42", "isom". */
    private static byte[] fileType() {
        ByteBuffer out = ByteBuffer.allocate(28);
        out.putInt(28).put("ftypM4A ".getBytes(StandardCharsets.ISO_8859_1)).putInt(0);
        out.put("M4A mp42isom".getBytes(StandardCharsets.ISO_8859_1));
        return out.array();
    }
}
