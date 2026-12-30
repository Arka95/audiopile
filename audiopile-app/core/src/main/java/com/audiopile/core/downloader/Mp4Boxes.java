package com.audiopile.core.downloader;

import com.audiopile.core.metadata.AudioMetadata.InvalidAudioException;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Reads and writes the box structure of an MP4 container: box lists, lookups, bounds checks and encoders. */
final class Mp4Boxes {
    static final long MAX_UNSIGNED_INT = 0xFFFFFFFFL;

    private Mp4Boxes() {}

    /** Location of one box inside the source bytes: absolute start and end, and the header length. */
    record Box(String type, int start, int end, int header) {
        int payload() { return start + header; }
    }

    /** Split the byte range into its direct child boxes, rejecting truncated or inconsistent sizes. */
    static List<Box> boxes(ByteBuffer d, int from, int to) throws IOException {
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

    static Box only(List<Box> boxes, String type) throws IOException {
        Box found = null;
        for (Box box : boxes) {
            if (!box.type().equals(type)) continue;
            if (found != null) throw invalid("Unsupported M4A with several " + type + " boxes.");
            found = box;
        }
        if (found == null) throw invalid("The source AAC container has no " + type + " box.");
        return found;
    }

    /** Check that length bytes starting at position fit inside the box end and the data; return the position. */
    static int require(ByteBuffer d, int position, int end, int length) throws IOException {
        if (position < 0 || position + length > end || position + length > d.limit()) throw invalid("Truncated M4A box.");
        return position;
    }

    static long unsignedInt(ByteBuffer d, int position) { return d.getInt(position) & MAX_UNSIGNED_INT; }

    static String type(ByteBuffer d, int position) {
        return new String(d.array(), position, 4, StandardCharsets.ISO_8859_1);
    }

    static byte[] box(String type, byte[] payload) {
        ByteBuffer out = ByteBuffer.allocate(8 + payload.length);
        out.putInt(8 + payload.length).put(type.getBytes(StandardCharsets.ISO_8859_1)).put(payload);
        return out.array();
    }

    static byte[] ints(int... values) {
        ByteBuffer out = ByteBuffer.allocate(values.length * 4);
        for (int value : values) out.putInt(value);
        return out.array();
    }

    static InvalidAudioException invalid(String message) {
        return new InvalidAudioException(message);
    }
}
