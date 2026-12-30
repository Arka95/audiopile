package com.audiopile.core.downloader;

import static com.audiopile.core.downloader.Mp4Boxes.boxes;
import static com.audiopile.core.downloader.Mp4Boxes.invalid;
import static com.audiopile.core.downloader.Mp4Boxes.only;
import static com.audiopile.core.downloader.Mp4Boxes.require;
import static com.audiopile.core.downloader.Mp4Boxes.unsignedInt;

import com.audiopile.core.downloader.Mp4Boxes.Box;
import com.audiopile.core.interfaces.ICancellation;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads the movie fragments (moof/traf/trun) of one track into a flat list of AAC sample locations.
 * Used by the M4A repackager to turn a fragmented MP4 (as served for streamed Audio) into a plain sample table.
 * All offsets and sizes are validated against the buffer so a malformed file fails with an IOException instead of
 * an out-of-bounds read.
 */
final class FragmentedSamples {
    /** One AAC sample: where its bytes start in the source, its length and its duration. */
    record Sample(int offset, int size, int duration) {}

    /** Default sample duration and size declared for a track when a fragment or run omits them. */
    record TrackDefaults(int duration, int size) {}

    private record FragmentHeader(long base, TrackDefaults defaults) {}

    /** Static-only holder; never instantiated. */
    private FragmentedSamples() {}

    /** Collect every sample of the wanted track from the movie fragments, in file order.
     * Each trun run locates its bytes from the fragment's base offset plus its data offset.
     */
    static List<Sample> fragmentSamples(ByteBuffer d, List<Box> top, int trackId, TrackDefaults defaults,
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

    /**
     * Parse a tfhd box: 4 bytes of version/flags then the 4-byte track id (hence position += 8), followed by optional
     * fields in flag order (0x1 base data offset, 0x2 sample description index, 0x8 default duration, 0x10 default size).
     * Without 0x1 the base is the start of the enclosing moof. The optional bytes are bounds-checked before reading.
     */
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

    /**
     * Append the samples of one trun box and return the offset following its last sample (the next run's default start).
     * Per-run flags: 0x1 data offset relative to the fragment base, 0x4 first-sample flags (skipped); per-sample fields
     * 0x100 duration, 0x200 size, 0x400 flags and 0x800 composition offset (the last two skipped). The entry table size is
     * checked against the box before reading, and every sample must lie inside the buffer.
     */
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

    /**
     * Find the trex entry of the track inside the movie's mvex box and read its default sample duration and size
     * (payload offsets 12 and 16 after version/flags, track id and description index); zeros when absent.
     */
    static TrackDefaults defaults(ByteBuffer d, List<Box> movie, int trackId) throws IOException {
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
}
