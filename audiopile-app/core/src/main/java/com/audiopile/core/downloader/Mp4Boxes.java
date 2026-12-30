package com.audiopile.core.downloader;

import com.audiopile.core.metadata.AudioMetadata.InvalidAudioException;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads and writes the box structure of an MP4 container: box lists, lookups, bounds checks and encoders.
 * Every reader validates sizes against the enclosing range so corrupt Audio files raise an invalid-Audio
 * exception rather than reading out of bounds; every box uses the standard 4-byte size, 4-character type layout.
 */
final class Mp4Boxes {
    static final long MAX_UNSIGNED_INT = 0xFFFFFFFFL;

    /** Static-only utility; never instantiated. */
    private Mp4Boxes() {}

    /** Location of one box inside the source bytes: absolute start and end, and the header length. */
    record Box(String type, int start, int end, int header) {
        /** Absolute offset of the box content, just past its 8- or 16-byte header. */
        int payload() { return start + header; }
    }

    /**
     * Split the byte range into its direct child boxes, rejecting truncated or inconsistent sizes.
     * Size 1 means a 64-bit size follows the type (16-byte header); size 0 means the box runs to the end of the range.
     */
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

    /** Return the single box of the given type from a sibling list; fails when it is missing or ambiguous, since the rewriter handles one track only. */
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

    /** Read the 4 bytes at the position as an unsigned 32-bit value widened to long (ByteBuffer ints are signed). */
    static long unsignedInt(ByteBuffer d, int position) { return d.getInt(position) & MAX_UNSIGNED_INT; }

    /** Read a 4-character box type (ISO-8859-1) straight from the backing array, so the buffer must be array-backed. */
    static String type(ByteBuffer d, int position) {
        return new String(d.array(), position, 4, StandardCharsets.ISO_8859_1);
    }

    /** Encode a box with a plain 8-byte header: total size (header plus payload) then the 4-character type, followed by the payload. */
    static byte[] box(String type, byte[] payload) {
        ByteBuffer out = ByteBuffer.allocate(8 + payload.length);
        out.putInt(8 + payload.length).put(type.getBytes(StandardCharsets.ISO_8859_1)).put(payload);
        return out.array();
    }

    /** Encode the values as consecutive big-endian 32-bit integers, the body layout of the stts/stsc/stsz/stco tables. */
    static byte[] ints(int... values) {
        ByteBuffer out = ByteBuffer.allocate(values.length * 4);
        for (int value : values) out.putInt(value);
        return out.array();
    }

    /** Wrap a message in the invalid-Audio exception used for all container parsing failures, so callers can treat them as corrupt Audio. */
    static InvalidAudioException invalid(String message) {
        return new InvalidAudioException(message);
    }
}
