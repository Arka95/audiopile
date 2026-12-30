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

/** Reads identity and format details of a track box: its id, its time scales and its sample type. */
final class TrackInfo {
    private static final String AAC_SAMPLE_TYPE = "mp4a";

    private TrackInfo() {}

    static int trackId(ByteBuffer d, Box track) throws IOException {
        Box header = only(boxes(d, track.payload(), track.end()), "tkhd");
        int offset = d.get(header.payload()) == 1 ? 20 : 12;
        return (int) unsignedInt(d, require(d, header.payload() + offset, header.end(), 4));
    }

    static Box mediaHeader(ByteBuffer d, Box track) throws IOException {
        Box media = only(boxes(d, track.payload(), track.end()), "mdia");
        return only(boxes(d, media.payload(), media.end()), "mdhd");
    }

    /** Read the time scale of a movie or media header box; a zero scale is rejected. */
    static long timescale(ByteBuffer d, Box header) throws IOException {
        int offset = d.get(header.payload()) == 1 ? 20 : 12;
        long timescale = unsignedInt(d, require(d, header.payload() + offset, header.end(), 4));
        if (timescale == 0) throw invalid("The source AAC container has no timescale.");
        return timescale;
    }

    static void requireAac(ByteBuffer d, Box track) throws IOException {
        Box media = only(boxes(d, track.payload(), track.end()), "mdia");
        Box info = only(boxes(d, media.payload(), media.end()), "minf");
        Box table = only(boxes(d, info.payload(), info.end()), "stbl");
        Box description = only(boxes(d, table.payload(), table.end()), "stsd");
        int entry = require(d, description.payload() + 8, description.end(), 8);
        if (!type(d, entry + 4).equals(AAC_SAMPLE_TYPE)) throw invalid("The source audio is not AAC.");
    }
}
