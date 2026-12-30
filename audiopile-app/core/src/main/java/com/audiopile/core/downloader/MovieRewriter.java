package com.audiopile.core.downloader;

import static com.audiopile.core.downloader.Mp4Boxes.box;
import static com.audiopile.core.downloader.Mp4Boxes.boxes;
import static com.audiopile.core.downloader.Mp4Boxes.ints;
import static com.audiopile.core.downloader.Mp4Boxes.invalid;

import com.audiopile.core.downloader.FragmentedSamples.Sample;
import com.audiopile.core.downloader.Mp4Boxes.Box;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Copies a movie (moov) box while dropping fragment declarations (mvex) and replacing the sample indexes
 * (stts, stsc, stsz, stco) with ones describing the single rebuilt mdat chunk. Descriptive boxes such as stsd
 * and any unrelated child are copied verbatim, so codec configuration and metadata are preserved.
 */
final class MovieRewriter {
    /** Maps one child box to its replacement bytes, or null to drop it. */
    @FunctionalInterface
    private interface IChildRewrite {
        byte[] apply(Box child) throws IOException;
    }

    private final ByteBuffer source;
    private final List<Sample> samples;
    private final long chunkOffset;
    private final long mediaDuration;
    private final long movieDuration;

    /**
     * Capture the source bytes, the flat sample list, the absolute offset of the first sample in the new file, and the
     * media/movie durations (in their own timescales) that replace the zero or missing durations of a fragmented file.
     */
    MovieRewriter(ByteBuffer source, List<Sample> samples, long chunkOffset, long mediaDuration,
            long movieDuration) {
        this.source = source;
        this.samples = samples;
        this.chunkOffset = chunkOffset;
        this.mediaDuration = mediaDuration;
        this.movieDuration = movieDuration;
    }

    /**
     * Rebuild the moov box: drop mvex (the file is no longer fragmented), patch the movie duration in mvhd, rewrite the
     * track, and copy everything else untouched.
     */
    byte[] movie(Box moov) throws IOException {
        return container(moov, child -> switch (child.type()) {
            case "mvex" -> null;
            case "mvhd" -> withDuration(child, 16, movieDuration);
            case "trak" -> track(child);
            default -> raw(child);
        });
    }

    /** Rebuild a trak: patch the tkhd duration (20 bytes after the version byte in version 0), fix the edit list, and rewrite mdia. */
    private byte[] track(Box trak) throws IOException {
        return container(trak, child -> switch (child.type()) {
            case "tkhd" -> withDuration(child, 20, movieDuration);
            case "edts" -> edits(child);
            case "mdia" -> media(child);
            default -> raw(child);
        });
    }

    /** Rebuild an mdia: patch the media duration in mdhd (media timescale) and rewrite only the stbl inside minf. */
    private byte[] media(Box mdia) throws IOException {
        return container(mdia, child -> switch (child.type()) {
            case "mdhd" -> withDuration(child, 16, mediaDuration);
            case "minf" -> container(child, inner -> inner.type().equals("stbl") ? sampleTable(inner) : raw(inner));
            default -> raw(child);
        });
    }

    /**
     * Keep only the sample description and add the indexes for the single rebuilt chunk. The fragmented source has empty
     * tables, so stsc maps all samples to chunk 1 and stco holds the one absolute offset of the new mdat payload.
     */
    private byte[] sampleTable(Box stbl) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (Box child : boxes(source, stbl.payload(), stbl.end())) {
            if (child.type().equals("stsd")) out.write(raw(child));
        }
        out.write(timeToSample());
        // stsc: version/flags, one entry: first chunk 1, all samples in that chunk, sample description 1.
        out.write(box("stsc", ints(0, 1, 1, samples.size(), 1)));
        out.write(sampleSizes());
        out.write(box("stco", ints(0, 1, (int) chunkOffset)));
        return box("stbl", out.toByteArray());
    }

    /** Build the stts box, run-length encoding consecutive samples that share a duration. */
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

    /**
     * Build the stsz box with one 4-byte size per sample: version/flags 0, sample_size 0 (meaning "varies per sample"),
     * the sample count, then the sizes.
     */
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

    /**
     * Patch an elst box in a copy: each entry's segment duration is 8 bytes (version 1) or 4 bytes (version 0) followed by
     * media time and rate, so entries are 20 or 12 bytes. Only zero durations are replaced; the entry count is bounds-checked.
     */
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

    /** Copy a versioned header box and overwrite its duration field, whose position depends on the version.
     * Version 1 headers carry 8-byte creation/modification times, so the duration moves 8 bytes later and is 8 bytes wide.
     */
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

    /** Copy the box's exact source bytes, including its header, into a new array that can be patched safely. */
    private byte[] raw(Box box) { return Arrays.copyOfRange(source.array(), box.start(), box.end()); }

    /** Rebuild a parent box from its children; a child rewritten to null is dropped. */
    private byte[] container(Box parent, IChildRewrite rewrite) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (Box child : boxes(source, parent.payload(), parent.end())) {
            byte[] rewritten = rewrite.apply(child);
            if (rewritten != null) out.write(rewritten);
        }
        return box(parent.type(), out.toByteArray());
    }
}
