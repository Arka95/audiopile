package com.audiopile.core.downloader;

import static com.audiopile.core.downloader.Mp4Boxes.boxes;
import static com.audiopile.core.downloader.Mp4Boxes.invalid;
import static com.audiopile.core.downloader.Mp4Boxes.only;
import static com.audiopile.core.downloader.Mp4Boxes.require;
import static com.audiopile.core.downloader.Mp4Boxes.type;
import static com.audiopile.core.downloader.Mp4Boxes.unsignedInt;

import com.audiopile.core.downloader.Mp4Boxes.Box;

import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * Reads identity and format details of a track (trak) box: its id, its time scales and its sample type.
 * All reads are bounds-checked through {@link Mp4Boxes}, so a malformed container yields an invalid-Audio exception.
 */
final class TrackInfo {
    private static final String AAC_SAMPLE_TYPE = "mp4a";

    /** Static-only utility; never instantiated. */
    private TrackInfo() {}

    /**
     * Read the track id from the tkhd box. After the version/flags word it follows the creation and modification times,
     * which are 4 bytes each in version 0 (id at +12) and 8 bytes each in version 1 (id at +20).
     */
    static int trackId(ByteBuffer d, Box track) throws IOException {
        Box header = only(boxes(d, track.payload(), track.end()), "tkhd");
        int offset = d.get(header.payload()) == 1 ? 20 : 12;
        return (int) unsignedInt(d, require(d, header.payload() + offset, header.end(), 4));
    }

    /** Locate the mdhd (media header) box by descending trak, then mdia; exactly one of each must exist. */
    static Box mediaHeader(ByteBuffer d, Box track) throws IOException {
        Box media = only(boxes(d, track.payload(), track.end()), "mdia");
        return only(boxes(d, media.payload(), media.end()), "mdhd");
    }

    /** Read the time scale of a movie or media header box (same position as the track id: +12, or +20 in version 1); a zero scale is rejected. */
    static long timescale(ByteBuffer d, Box header) throws IOException {
        int offset = d.get(header.payload()) == 1 ? 20 : 12;
        long timescale = unsignedInt(d, require(d, header.payload() + offset, header.end(), 4));
        if (timescale == 0) throw invalid("The source AAC container has no timescale.");
        return timescale;
    }

    /**
     * Verify the track's first sample description (stsd, reached via mdia/minf/stbl) is "mp4a", i.e. AAC; anything else
     * is rejected because the repackager only rebuilds AAC indexes. The first entry starts 8 bytes into the stsd payload
     * (after version/flags and the entry count); its 4-character type follows its 4-byte size.
     */
    static void requireAac(ByteBuffer d, Box track) throws IOException {
        Box media = only(boxes(d, track.payload(), track.end()), "mdia");
        Box info = only(boxes(d, media.payload(), media.end()), "minf");
        Box table = only(boxes(d, info.payload(), info.end()), "stbl");
        Box description = only(boxes(d, table.payload(), table.end()), "stsd");
        int entry = require(d, description.payload() + 8, description.end(), 8);
        if (!type(d, entry + 4).equals(AAC_SAMPLE_TYPE)) throw invalid("The source audio is not AAC.");
    }
}
