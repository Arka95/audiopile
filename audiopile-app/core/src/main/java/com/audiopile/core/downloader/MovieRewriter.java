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

/** Copies a movie box while dropping fragment declarations and replacing the sample indexes. */
final class MovieRewriter {
    @FunctionalInterface
    private interface IChildRewrite {
        byte[] apply(Box child) throws IOException;
    }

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

    /** Copy a versioned header box and overwrite its duration field, whose position depends on the version. */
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
