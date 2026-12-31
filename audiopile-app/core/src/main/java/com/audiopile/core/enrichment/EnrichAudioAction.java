package com.audiopile.core.enrichment;

import com.audiopile.core.enrichment.EnrichmentReport.Outcome;
import com.audiopile.core.enrichment.IMetadataSource.Album;
import com.audiopile.core.enrichment.IMetadataSource.Release;
import com.audiopile.core.enrichment.MetadataMatcher.Reading;
import com.audiopile.core.importing.ImportMetrics;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.interfaces.ILibraryRoot;
import com.audiopile.core.metadata.AudioDetails;
import com.audiopile.core.metadata.AudioMetadata;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Lock;

/**
 * Fills the blank cover, genre, album and album artist of one audio file from a music catalogue. Values the file
 * already has are kept, and a file without a certain match is left alone.
 */
final class EnrichAudioAction {
    /** What the file holds now: its tags, and whether it should get a cover. */
    private record Current(AudioMetadata.Tags tags, boolean needsCover) {
        /** Whether something this action fills is blank. */
        boolean incomplete() {
            return needsCover || tags.album().isBlank() || tags.albumArtist().isBlank() || tags.genre().isBlank();
        }
    }

    private final ILibraryRoot root;
    private final Lock libraryLock;
    private final IAudioDurations durations;
    private final IMetadataSource source;
    private final ICoverArtSource covers;
    private final ICancellation cancellation;
    private final ImportMetrics metrics;

    /** Keeps the services; {@code libraryLock} is held only while a file is replaced. Null {@code covers} leaves covers alone. */
    EnrichAudioAction(ILibraryRoot root, Lock libraryLock, IAudioDurations durations, IMetadataSource source,
            ICoverArtSource covers, ICancellation cancellation, ImportMetrics metrics) {
        this.root = root;
        this.libraryLock = libraryLock;
        this.durations = durations;
        this.source = source;
        this.covers = covers;
        this.cancellation = cancellation;
        this.metrics = metrics;
    }

    /**
     * Fills one audio and tells what happened. A problem with the file is an outcome, so other audio can continue;
     * a catalogue that cannot answer and cancellation are thrown.
     */
    Outcome run(LibraryAudio audio) throws SourceUnavailableException, InterruptedException {
        if (!AudioMetadata.supportsDetails(audio.path())) return Outcome.UNSUPPORTED;
        try {
            Current current = metrics.measure("enrich_read", () -> read(audio.path()));
            if (!current.incomplete()) return Outcome.COMPLETE;
            Release release = metrics.measure("enrich_search", () -> find(audio, current.tags()));
            if (release == null) return Outcome.NOT_FOUND;
            Album album = metrics.measure("enrich_album", () -> source.album(release.groupId()));
            boolean sameAlbum = current.tags().album().isBlank()
                    || MetadataMatcher.sameAlbum(current.tags().album(), release.title());
            String albumArtist = album.artist().isBlank() ? release.artist() : album.artist();
            AudioDetails details = new AudioDetails(sameAlbum ? release.title() : "", sameAlbum ? albumArtist : "",
                    MetadataMatcher.genre(album)).missingFrom(current.tags());
            byte[] cover = sameAlbum && current.needsCover()
                    ? covers.load(source.coverArtUrl(release.groupId())) : null;
            if (details.isEmpty() && cover == null) return Outcome.NOT_FOUND;
            return metrics.measure("enrich_write", () -> write(audio.path(), details, cover))
                    ? Outcome.FILLED : Outcome.COMPLETE;
        } catch (SourceUnavailableException | InterruptedException stop) {
            throw stop;
        } catch (AudioMetadata.InvalidAudioException unsafe) {
            return Outcome.UNSUPPORTED;
        } catch (Exception failure) {
            cancellation.check();
            return Outcome.FAILED;
        }
    }

    /** Reads the tags and, when covers are added and the format can hold one, looks for a cover. */
    private Current read(String path) throws IOException {
        AudioMetadata.Tags tags;
        try (InputStream input = root.openAudio(path)) { tags = AudioMetadata.read(input, path); }
        if (covers == null || !AudioMetadata.supportsCoverArt(path)) return new Current(tags, false);
        try (InputStream input = root.openAudio(path)) {
            return new Current(tags, AudioMetadata.readCoverArt(input, path).length == 0);
        }
    }

    /** Searches with each reading of the title and artist until one gives a certain match; null when none does. */
    private Release find(LibraryAudio audio, AudioMetadata.Tags tags)
            throws SourceUnavailableException, InterruptedException {
        String title = tags.title().isBlank() ? audio.title() : tags.title();
        String artist = TitleReader.artists(tags.artist()).isEmpty() ? audio.artist() : tags.artist();
        List<Reading> readings = MetadataMatcher.readings(title, artist);
        if (readings.isEmpty()) return null;
        long millis = durations.millis(audio.path());
        for (Reading reading : readings) {
            cancellation.check();
            Release release = MetadataMatcher.best(reading, millis, tags.album(),
                    source.recordings(reading.title(), reading.artists()));
            if (release != null) return release;
        }
        return null;
    }

    /** Replaces the file with a filled copy while holding the library lock; waiting for the lock can be cancelled. */
    private boolean write(String path, AudioDetails details, byte[] cover) throws Exception {
        do cancellation.check(); while (!libraryLock.tryLock(250, TimeUnit.MILLISECONDS));
        try {
            return root.rewriteAudio(path, copy -> AudioMetadata.fillMissing(copy, details, cover), cancellation);
        } finally {
            libraryLock.unlock();
        }
    }
}
