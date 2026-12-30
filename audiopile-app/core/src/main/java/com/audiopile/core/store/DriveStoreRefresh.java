package com.audiopile.core.store;

import com.audiopile.core.interfaces.ITextFiles;
import java.io.IOException;
/** Unions the selected library's portable CSV store with its device database before remote sync. */
public final class DriveStoreRefresh {
    public enum Outcome {
        NOT_APPLICABLE, UNCHANGED, EXPORTED_PHONE_STORE, LOADED_DRIVE_STORE,
        SKIPPED_ACTIVE_IMPORTS, INVALID_DRIVE_STORE, CONFLICTING_STORES
    }

    public interface Refresher {
        Outcome refresh() throws IOException;
    }

    static final class InvalidDriveStoreException extends IOException {
        InvalidDriveStoreException(IOException cause) {
            super("The playlist store contains invalid CSV data.", cause);
        }
    }

    private DriveStoreRefresh() {}

    static boolean hasUnexportedChanges(boolean dirty, boolean phoneEmpty,
                                        String phoneFingerprint, String baselineFingerprint) {
        if (phoneEmpty && !dirty) return false;
        if (baselineFingerprint == null) return dirty || !phoneEmpty;
        return !baselineFingerprint.equals(phoneFingerprint);
    }

    /** Parse both CSVs and exclusions before transactionally merging into SQLite, then export the union.
     * Callers hold the configuration lock; concurrent external file changes abort export for a retry.
     */
    public static Outcome refresh(StoreHost host, PlaylistStores.Backend backend) throws IOException {
        if (backend == PlaylistStores.Backend.CSV) return Outcome.NOT_APPLICABLE;
        ITextFiles drive = host.root().csvFiles();
        String playlists = drive.read(CsvPlaylistStore.PLAYLIST_FILE);
        String tracks = drive.read(CsvPlaylistStore.TRACK_FILE);
        String playlistsHash = PortableStoreExport.hash(playlists);
        String tracksHash = PortableStoreExport.hash(tracks);
        String driveFingerprint = PlaylistStores.fingerprint(playlistsHash, tracksHash);
        PortableStoreExport exports = new PortableStoreExport(host.exportState());
        CsvPlaylistStore source;
        TrackBlacklist blacklist;
        try {
            source = parseSnapshot(playlists, tracks);
            blacklist = new TrackBlacklist(drive.read(TrackBlacklist.FILE));
        } catch (IOException invalid) {
            return Outcome.INVALID_DRIVE_STORE;
        }
        try (source; SqlitePlaylistStore phone = PlaylistStores.sqlite(host)) {
            boolean phoneEmpty = phone.playlists().isEmpty();
            String before = PlaylistStores.renderedFingerprint(phone);
            exports.markDirty(host.root());
            phone.mergeFrom(source, blacklist);
            String merged = PlaylistStores.renderedFingerprint(phone);
            if (!driveFingerprint.equals(merged)) {
                PlaylistStores.exportPortable(phone, host.root(), host.exportState(), driveFingerprint);
            } else {
                exports.commit(host.root(), playlistsHash, tracksHash, merged);
            }
            if (before.equals(merged) && driveFingerprint.equals(merged)) return Outcome.UNCHANGED;
            return !phoneEmpty && source.playlists().isEmpty()
                    ? Outcome.EXPORTED_PHONE_STORE : Outcome.LOADED_DRIVE_STORE;
        }
    }

    static CsvPlaylistStore parseSnapshot(String playlists, String tracks) throws InvalidDriveStoreException {
        try {
            return new CsvPlaylistStore(snapshot(playlists, tracks));
        } catch (IOException invalid) {
            throw new InvalidDriveStoreException(invalid);
        }
    }

    private static ITextFiles snapshot(String playlists, String tracks) {
        return new ITextFiles() {
            @Override public String read(String name) {
                return CsvPlaylistStore.PLAYLIST_FILE.equals(name) ? playlists
                        : CsvPlaylistStore.TRACK_FILE.equals(name) ? tracks : "";
            }

            @Override public void write(String name, String text) throws IOException {
                throw new IOException("The drive store snapshot is read-only.");
            }
        };
    }
}
