package com.audiopile.app.importing.audio;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import com.audiopile.app.importing.SongRetryHandler;
import com.audiopile.core.metadata.AudioMetadata;
import com.audiopile.core.model.AudioFormat;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/** Repackages downloaded AAC samples into a conventional M4A using Android's built-in muxer. */
final class M4aAudioContainer {
    private M4aAudioContainer() {}

    /** Copy encoded AAC samples without decoding, preserving audio while rebuilding playback indexes.
     * Replace only the owned staging file after the muxer finishes; failures retain the source.
     */
    static void prepare(File file, AudioFormat format, SongRetryHandler.Cancellation stop) throws Exception {
        if (format != AudioFormat.M4A) return;
        stop.check();
        File temporary = File.createTempFile("container-", ".m4a", file.getParentFile());
        MediaExtractor extractor = new MediaExtractor();
        MediaMuxer muxer = null;
        try (FileInputStream input = new FileInputStream(file)) {
            try { extractor.setDataSource(input.getFD()); }
            catch (IOException malformed) { throw invalid(); }
            int track = audioTrack(extractor);
            MediaFormat audio = extractor.getTrackFormat(track);
            if (!MediaFormat.MIMETYPE_AUDIO_AAC.equals(audio.getString(MediaFormat.KEY_MIME))) throw invalid();
            muxer = new MediaMuxer(temporary.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int outputTrack = muxer.addTrack(audio);
            extractor.selectTrack(track);
            muxer.start();
            copySamples(extractor, muxer, outputTrack, stop);
            muxer.stop();
            muxer.release();
            muxer = null;
            stop.check();
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IllegalArgumentException | IllegalStateException malformed) {
            throw invalid();
        } finally {
            try {
                if (muxer != null) {
                    try { muxer.release(); } catch (RuntimeException ignored) { /* Preserve cancellation/failure. */ }
                }
            } finally {
                extractor.release();
                Files.deleteIfExists(temporary.toPath());
            }
        }
    }

    private static int audioTrack(MediaExtractor extractor) throws IOException {
        for (int index = 0; index < extractor.getTrackCount(); index++) {
            String mime = extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("audio/")) return index;
        }
        throw invalid();
    }

    private static void copySamples(MediaExtractor extractor, MediaMuxer muxer, int track,
            SongRetryHandler.Cancellation stop) throws Exception {
        ByteBuffer buffer = ByteBuffer.allocateDirect(1024 * 1024);
        MediaCodec.BufferInfo sample = new MediaCodec.BufferInfo();
        long first = -1;
        long previous = -1;
        int samples = 0;
        while (true) {
            stop.check();
            buffer.clear();
            int size = extractor.readSampleData(buffer, 0);
            if (size < 0) break;
            long time = extractor.getSampleTime();
            if (samples == 0) first = time;
            long timestamp = time - first;
            int flags = extractor.getSampleFlags();
            if (timestamp < previous || (flags & (MediaExtractor.SAMPLE_FLAG_ENCRYPTED
                    | MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME)) != 0) throw invalid();
            sample.set(0, size, timestamp, (flags & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                    ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0);
            muxer.writeSampleData(track, buffer, sample);
            previous = timestamp;
            samples++;
            if (!extractor.advance()) break;
        }
        if (samples == 0) throw invalid();
    }

    private static AudioMetadata.InvalidAudioException invalid() {
        return new AudioMetadata.InvalidAudioException("The source AAC container could not be prepared.");
    }
}
