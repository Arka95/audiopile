package com.audiopile.app.data.storage;

import android.content.Context;

import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.interfaces.ITextFiles;
import com.audiopile.core.library.PortableAudioIndex;
import com.audiopile.core.metadata.AudioMetadata;
import com.audiopile.core.model.PlaylistEntry;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredTrack;
import com.audiopile.core.store.CsvPlaylistStore;
import com.audiopile.core.store.TrackBlacklist;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Snapshots the download records of one Audio file (Store tracks, portable audio index records and the blacklist)
 * so deleting that Audio can clear them and, if the deletion fails later, put them back.
 *
 * <p>Built on core's CSV {@link IPlaylistStore}, {@link TrackBlacklist} and {@link PortableAudioIndex}. Not thread
 * safe; the caller (the library lock holder) uses one instance per deletion and closes it to release the Store.
 */
final class AudioDownloadState implements AutoCloseable {
    private final LibraryFiles files;
    private final IPlaylistStore store;
    private final String path;
    private final List<StoredTrack> tracks = new ArrayList<>();
    private final Map<String, String> trackers = new LinkedHashMap<>();
    private final ITextFiles csvFiles;
    private final String previousBlacklist;
    private final TrackBlacklist blacklist;
    private final boolean blacklistDeletedAudio;

    /**
     * Reads every record that refers to {@code path}: Store tracks with the same normalised path, the identities in
     * both {@code downloaded.json} indexes and, when blacklisting, Store tracks matching the blacklisted
     * identities. Nothing is written; on failure the Store is closed before the exception propagates.
     */
    AudioDownloadState(Context context, LibraryPreferences preferences, String path, boolean blacklistDeletedAudio)
            throws IOException {
        this.path = path;
        this.blacklistDeletedAudio = blacklistDeletedAudio;
        files = new LibraryFiles(context, preferences.getLibraryRoot());
        csvFiles = files.csvFiles();
        previousBlacklist = csvFiles.read(TrackBlacklist.FILE);
        blacklist = new TrackBlacklist(previousBlacklist);
        store = new CsvPlaylistStore(csvFiles);
        try {
            List<StoredTrack> allTracks = new ArrayList<>();
            List<ProviderTrack> identities = new ArrayList<>();
            for (var playlist : store.playlists()) {
                for (StoredTrack track : store.tracks(playlist.url())) {
                    allTracks.add(track);
                    if (AudioDeletion.pathKey(track.localPath()).equals(AudioDeletion.pathKey(path))) {
                        tracks.add(track);
                        identities.add(track.track());
                    }
                }
            }
            for (String directory : List.of("data", "Music")) {
                var existing = files.readMetadata(directory, "downloaded.json");
                if (existing.isPresent()) {
                    trackers.put(directory, existing.get());
                    identities.addAll(PortableAudioIndex.tracksAtPath(existing.get(), path));
                }
            }
            if (blacklistDeletedAudio) {
                identities.removeIf(track -> track.trackId().isBlank() && track.title().isBlank());
                if (identities.isEmpty()) identities.add(identityFromTags());
                for (ProviderTrack track : identities) blacklist.add(track);
                for (StoredTrack track : allTracks) {
                    if (!tracks.contains(track) && blacklist.contains(track.track())) tracks.add(track);
                }
            }
        } catch (IOException | RuntimeException failure) {
            store.close();
            throw failure;
        }
    }

    /** Builds a blacklist identity from the Audio file's own tags, falling back to its file name for the title. */
    private ProviderTrack identityFromTags() throws IOException {
        try (var input = files.openAudio(path)) {
            AudioMetadata.Tags tags = AudioMetadata.read(input, path);
            String title = tags.title().isBlank() ? PlaylistEntry.fromPath(path).getTitle() : tags.title();
            return new ProviderTrack(tags.trackId(), title, tags.artist(), tags.album(), 0, -1, "", "", "");
        }
    }

    /**
     * Applies the deletion to the records: writes the blacklist (when requested) first, then removes the snapshotted
     * Store tracks, then rewrites each portable index without the path. Failures surface as a StorageException
     * and the caller is expected to call {@link #restore()}.
     */
    void clear() throws StorageException {
        try {
            if (blacklistDeletedAudio) csvFiles.write(TrackBlacklist.FILE, blacklist.text());
            for (StoredTrack track : tracks) store.deleteTrack(track.key());
            for (var tracker : trackers.entrySet()) {
                files.writeMetadata(tracker.getKey(), "downloaded.json",
                        PortableAudioIndex.withoutPath(tracker.getValue(), path));
            }
        } catch (IOException | SecurityException failure) {
            throw new StorageException("Unable to clear the song's download records.", failure);
        }
    }

    /**
     * Writes back the snapshot taken at construction: the previous blacklist text, every removed Store track and
     * every original portable index. Each step is attempted even if an earlier one failed; the first failure is
     * thrown with the others attached as suppressed.
     */
    void restore() throws StorageException {
        IOException error = null;
        if (blacklistDeletedAudio) {
            try { csvFiles.write(TrackBlacklist.FILE, previousBlacklist); }
            catch (IOException failure) { error = failure; }
        }
        for (StoredTrack track : tracks) {
            try { store.putTrack(track); }
            catch (IOException failure) {
                if (error == null) error = failure; else error.addSuppressed(failure);
            }
        }
        for (var tracker : trackers.entrySet()) {
            try { files.writeMetadata(tracker.getKey(), "downloaded.json", tracker.getValue()); }
            catch (IOException failure) {
                if (error == null) error = failure; else error.addSuppressed(failure);
            }
        }
        if (error != null) throw new StorageException("Unable to restore all download records.", error);
    }

    /** Releases the Store's files; does not throw. */
    @Override public void close() { store.close(); }
}
