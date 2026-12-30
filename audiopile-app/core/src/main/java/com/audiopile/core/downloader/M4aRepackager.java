package com.audiopile.core.downloader;

import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.metadata.AudioMetadata.InvalidAudioException;
import com.audiopile.core.model.AudioFormat;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
/** Rewrites a fragmented AAC M4A (moof/mdat pairs) as a conventional M4A (one mdat plus one moov).
 * The AAC samples are copied byte for byte; only the container indexes are rebuilt, so tagging
 * and playback work on every platform without a media framework.
 */
public final class M4aRepackager {
    private static final int MAX_FILE_BYTES = 96 * 1024 * 1024;
    private static final long MAX_UNSIGNED_INT = 0xFFFFFFFFL;
    private static final int SAMPLES_PER_CANCELLATION_CHECK = 1024;
    private static final String AAC_SAMPLE_TYPE = "mp4a";
    private static final byte[] FILE_TYPE = fileType();

    private M4aRepackager() {}

    private record Box(String type, int start, int end, int header) {
        int payload() { return start + header; }
    }

    private record Sample(int offset, int size, int duration) {}

    private record TrackDefaults(int duration, int size) {}

    @FunctionalInterface
    private interface IChildRewrite {
        byte[] apply(Box child) throws IOException;
    }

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

    /** Collect every sample of the wanted track from the movie fragments, in file order.
     * Each trun run locates its bytes from the fragment's base offset plus its data offset.
     */
    private static List<Sample> fragmentSamples(ByteBuffer d, List<Box> top, int trackId, TrackDefaults defaults,
            ICancellation stop) throws IOException, InterruptedException {
        List<Sample> samples = new ArrayList<>();
        for (Box moof : top) {
            if (!moof.type().equals("moof")) continue;
            stop.check();
            for (Box traf : boxes(d, moof.payload(), moof.end())) {
                if (!traf.type().equals("traf")) continue;
                List<Box> parts = boxes(d, traf.payload(), traf.end());
                Box header = only(parts, "tfhd");
                if (unsignedInt(d, header.payload() + 4) != trackId) continue;
                FragmentHeader fragment = fragmentHeader(d, header, moof.start(), defaults);
                long cursor = fragment.base();
                for (Box part : parts) {
                    if (part.type().equals("trun")) cursor = readRun(d, part, fragment, cursor, samples);
                }
            }
        }
        return samples;
    }

    private record FragmentHeader(long base, TrackDefaults defaults) {}

    private static FragmentHeader fragmentHeader(ByteBuffer d, Box tfhd, int moofStart, TrackDefaults defaults)
            throws IOException {
        int position = tfhd.payload();
        int flags = d.getInt(position) & 0xFFFFFF;
        position += 8;
        long base = moofStart;
        int optionalBytes = ((flags & 0x1) != 0 ? 8 : 0) + ((flags & 0x2) != 0 ? 4 : 0)
                + ((flags & 0x8) != 0 ? 4 : 0) + ((flags & 0x10) != 0 ? 4 : 0);
        require(d, position, tfhd.end(), optionalBytes);
        if ((flags & 0x1) != 0) { base = d.getLong(position); position += 8; }
        if ((flags & 0x2) != 0) position += 4;
        int duration = defaults.duration();
        int size = defaults.size();
        if ((flags & 0x8) != 0) { duration = d.getInt(position); position += 4; }
        if ((flags & 0x10) != 0) size = d.getInt(position);
        return new FragmentHeader(base, new TrackDefaults(duration, size));
    }

    private static long readRun(ByteBuffer d, Box trun, FragmentHeader fragment, long cursor, List<Sample> samples)
            throws IOException {
        int position = trun.payload();
        require(d, position, trun.end(), 8);
        int flags = d.getInt(position) & 0xFFFFFF;
        int count = d.getInt(position + 4);
        position += 8;
        long at = cursor;
        if ((flags & 0x1) != 0) { at = fragment.base() + d.getInt(position); position += 4; }
        if ((flags & 0x4) != 0) position += 4;
        int entryBytes = 4 * Integer.bitCount(flags & (0x100 | 0x200 | 0x400 | 0x800));
        if (count < 0 || (long) count * entryBytes > trun.end() - position) throw invalid("Invalid fragment run.");
        for (int index = 0; index < count; index++) {
            int duration = fragment.defaults().duration();
            int size = fragment.defaults().size();
            if ((flags & 0x100) != 0) { duration = d.getInt(position); position += 4; }
            if ((flags & 0x200) != 0) { size = d.getInt(position); position += 4; }
            if ((flags & 0x400) != 0) position += 4;
            if ((flags & 0x800) != 0) position += 4;
            if (duration < 0 || size <= 0 || at < 0 || at + size > d.limit()) throw invalid("Invalid fragment sample.");
            samples.add(new Sample((int) at, size, duration));
            at += size;
        }
        return at;
    }

    private static TrackDefaults defaults(ByteBuffer d, List<Box> movie, int trackId) throws IOException {
        for (Box mvex : movie) {
            if (!mvex.type().equals("mvex")) continue;
            for (Box trex : boxes(d, mvex.payload(), mvex.end())) {
                if (trex.type().equals("trex") && unsignedInt(d, require(d, trex.payload(), trex.end(), 20) + 4) == trackId) {
                    return new TrackDefaults(d.getInt(trex.payload() + 12), d.getInt(trex.payload() + 16));
                }
            }
        }
        return new TrackDefaults(0, 0);
    }

    private static int trackId(ByteBuffer d, Box track) throws IOException {
        Box header = only(boxes(d, track.payload(), track.end()), "tkhd");
        int offset = d.get(header.payload()) == 1 ? 20 : 12;
        return (int) unsignedInt(d, require(d, header.payload() + offset, header.end(), 4));
    }

    private static Box mediaHeader(ByteBuffer d, Box track) throws IOException {
        Box media = only(boxes(d, track.payload(), track.end()), "mdia");
        return only(boxes(d, media.payload(), media.end()), "mdhd");
    }

    private static long timescale(ByteBuffer d, Box header) throws IOException {
        int offset = d.get(header.payload()) == 1 ? 20 : 12;
        long timescale = unsignedInt(d, require(d, header.payload() + offset, header.end(), 4));
        if (timescale == 0) throw invalid("The source AAC container has no timescale.");
        return timescale;
    }

    private static void requireAac(ByteBuffer d, Box track) throws IOException {
        Box media = only(boxes(d, track.payload(), track.end()), "mdia");
        Box info = only(boxes(d, media.payload(), media.end()), "minf");
        Box table = only(boxes(d, info.payload(), info.end()), "stbl");
        Box description = only(boxes(d, table.payload(), table.end()), "stsd");
        int entry = require(d, description.payload() + 8, description.end(), 8);
        if (!type(d, entry + 4).equals(AAC_SAMPLE_TYPE)) throw invalid("The source audio is not AAC.");
    }

    /** Copies a movie box while dropping fragment declarations and replacing the sample indexes. */
    private static final class MovieRewriter {
        private final ByteBuffer source;
        private final List<Sample> samples;
        private final long chunkOffset;
        private final long mediaDuration;
        private final long movieDuration;

        MovieRewriter(ByteBuffer source, List<Sample> samples, long chunkOffset, long mediaDuration,
                long movieDuration) {
            this.source = source;
            this.samples = samples;
            this.chunkOffset = chunkOffset;
            this.mediaDuration = mediaDuration;
            this.movieDuration = movieDuration;
        }

        byte[] movie(Box moov) throws IOException {
            return container(moov, child -> switch (child.type()) {
                case "mvex" -> null;
                case "mvhd" -> withDuration(child, 16, movieDuration);
                case "trak" -> track(child);
                default -> raw(child);
            });
        }

        private byte[] track(Box trak) throws IOException {
            return container(trak, child -> switch (child.type()) {
                case "tkhd" -> withDuration(child, 20, movieDuration);
                case "edts" -> edits(child);
                case "mdia" -> media(child);
                default -> raw(child);
            });
        }

        private byte[] media(Box mdia) throws IOException {
            return container(mdia, child -> switch (child.type()) {
                case "mdhd" -> withDuration(child, 16, mediaDuration);
                case "minf" -> container(child, inner -> inner.type().equals("stbl") ? sampleTable(inner) : raw(inner));
                default -> raw(child);
            });
        }

        /** Keep only the sample description and add the indexes for the single rebuilt chunk. */
        private byte[] sampleTable(Box stbl) throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            for (Box child : boxes(source, stbl.payload(), stbl.end())) {
                if (child.type().equals("stsd")) out.write(raw(child));
            }
            out.write(timeToSample());
            out.write(box("stsc", ints(0, 1, 1, samples.size(), 1)));
            out.write(sampleSizes());
            out.write(box("stco", ints(0, 1, (int) chunkOffset)));
            return box("stbl", out.toByteArray());
        }

        private byte[] timeToSample() {
            List<int[]> runs = new ArrayList<>();
            for (Sample sample : samples) {
                int[] last = runs.isEmpty() ? null : runs.get(runs.size() - 1);
                if (last != null && last[1] == sample.duration()) last[0]++;
                else runs.add(new int[] {1, sample.duration()});
            }
            int[] values = new int[2 + runs.size() * 2];
            values[1] = runs.size();
            for (int index = 0; index < runs.size(); index++) {
                values[2 + index * 2] = runs.get(index)[0];
                values[3 + index * 2] = runs.get(index)[1];
            }
            return box("stts", ints(values));
        }

        private byte[] sampleSizes() {
            int[] values = new int[3 + samples.size()];
            values[2] = samples.size();
            for (int index = 0; index < samples.size(); index++) values[3 + index] = samples.get(index).size();
            return box("stsz", ints(values));
        }

        /** Fragmented files often declare a zero-length edit; give it the full movie duration. */
        private byte[] edits(Box edts) throws IOException {
            return container(edts, child -> child.type().equals("elst") ? editList(child) : raw(child));
        }

        private byte[] editList(Box elst) throws IOException {
            byte[] copy = raw(elst);
            ByteBuffer view = ByteBuffer.wrap(copy);
            int position = elst.header();
            boolean wide = copy[position] == 1;
            int entryBytes = wide ? 20 : 12;
            int count = view.getInt(position + 4);
            if (count < 0 || (long) count * entryBytes > copy.length - position - 8) throw invalid("Invalid edit list.");
            for (int index = 0; index < count; index++) {
                int entry = position + 8 + index * entryBytes;
                if (wide && view.getLong(entry) == 0) view.putLong(entry, movieDuration);
                if (!wide && view.getInt(entry) == 0) view.putInt(entry, (int) movieDuration);
            }
            return copy;
        }

        private byte[] withDuration(Box header, int versionZeroOffset, long duration) throws IOException {
            byte[] copy = raw(header);
            int version = copy[header.header()];
            if (version != 0 && version != 1) throw invalid("Unsupported header version.");
            int offset = header.header() + versionZeroOffset + (version == 1 ? 8 : 0);
            if (offset + (version == 1 ? 8 : 4) > copy.length) throw invalid("Truncated header.");
            ByteBuffer view = ByteBuffer.wrap(copy);
            if (version == 1) view.putLong(offset, duration);
            else view.putInt(offset, (int) duration);
            return copy;
        }

        private byte[] raw(Box box) { return Arrays.copyOfRange(source.array(), box.start(), box.end()); }

        private byte[] container(Box parent, IChildRewrite rewrite) throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            for (Box child : boxes(source, parent.payload(), parent.end())) {
                byte[] rewritten = rewrite.apply(child);
                if (rewritten != null) out.write(rewritten);
            }
            return box(parent.type(), out.toByteArray());
        }
    }

    private static List<Box> boxes(ByteBuffer d, int from, int to) throws IOException {
        List<Box> boxes = new ArrayList<>();
        int position = from;
        while (position < to) {
            if (to - position < 8) throw invalid("Truncated M4A box.");
            long size = unsignedInt(d, position);
            int header = 8;
            if (size == 1) {
                if (to - position < 16) throw invalid("Truncated M4A box.");
                size = d.getLong(position + 8);
                header = 16;
            } else if (size == 0) {
                size = to - position;
            }
            if (size < header || size > to - position) throw invalid("Invalid M4A box size.");
            boxes.add(new Box(type(d, position + 4), position, position + (int) size, header));
            position += (int) size;
        }
        return boxes;
    }

    private static Box only(List<Box> boxes, String type) throws IOException {
        Box found = null;
        for (Box box : boxes) {
            if (!box.type().equals(type)) continue;
            if (found != null) throw invalid("Unsupported M4A with several " + type + " boxes.");
            found = box;
        }
        if (found == null) throw invalid("The source AAC container has no " + type + " box.");
        return found;
    }

    private static int require(ByteBuffer d, int position, int end, int length) throws IOException {
        if (position < 0 || position + length > end || position + length > d.limit()) throw invalid("Truncated M4A box.");
        return position;
    }

    private static long unsignedInt(ByteBuffer d, int position) { return d.getInt(position) & MAX_UNSIGNED_INT; }

    private static String type(ByteBuffer d, int position) {
        return new String(d.array(), position, 4, StandardCharsets.ISO_8859_1);
    }

    private static byte[] box(String type, byte[] payload) {
        ByteBuffer out = ByteBuffer.allocate(8 + payload.length);
        out.putInt(8 + payload.length).put(type.getBytes(StandardCharsets.ISO_8859_1)).put(payload);
        return out.array();
    }

    private static byte[] ints(int... values) {
        ByteBuffer out = ByteBuffer.allocate(values.length * 4);
        for (int value : values) out.putInt(value);
        return out.array();
    }

    private static byte[] fileType() {
        ByteBuffer out = ByteBuffer.allocate(28);
        out.putInt(28).put("ftypM4A ".getBytes(StandardCharsets.ISO_8859_1)).putInt(0);
        out.put("M4A mp42isom".getBytes(StandardCharsets.ISO_8859_1));
        return out.array();
    }

    private static InvalidAudioException invalid(String message) {
        return new InvalidAudioException(message);
    }
}
