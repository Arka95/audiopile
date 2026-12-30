package com.audiopile.app.importing.audio;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * Synthetic media bytes for the downloader tests, so they need no media codecs, processes or real recordings.
 *
 * <p>Static and stateless; {@link #m4a()} returns a minimal untagged M4A container with one chunk offset.
 */
final class AudioFixtures {
    static final String VIDEO = "https://www.youtube.com/watch?v=abcdefghijk";

    private AudioFixtures() {}

    /** Builds an ftyp, a moov holding one stco entry pointing at the mdat payload, and a four byte mdat. */
    static byte[] m4a() throws Exception {
        byte[] ftyp = box("ftyp", new byte[16]);
        byte[] chunkTable = new byte[12];
        ByteBuffer.wrap(chunkTable).putInt(4, 1).putInt(8, 60);
        byte[] moov = box("moov", box("stco", chunkTable));
        return join(ftyp, moov, box("mdat", new byte[]{1, 2, 3, 4}));
    }

    private static byte[] box(String name, byte[] payload) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream output = new DataOutputStream(bytes);
        output.writeInt(payload.length + 8);
        output.write(name.getBytes(StandardCharsets.ISO_8859_1));
        output.write(payload);
        return bytes.toByteArray();
    }

    private static byte[] join(byte[]... parts) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        for (byte[] part : parts) output.write(part);
        return output.toByteArray();
    }
}
