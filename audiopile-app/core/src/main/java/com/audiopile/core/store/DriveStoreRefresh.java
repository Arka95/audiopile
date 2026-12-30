package com.audiopile.core.store;

import com.audiopile.core.interfaces.ITextFiles;
import java.io.IOException;
/**
 * Unions the selected library's portable CSV store (and its blacklist) into the device SQLite store before
 * remote sync, then writes the union back when the drive copy differs.
 *
 * <p>Static and stateless. Callers must hold the configuration lock; the export path detects external file
 * changes and aborts so the caller can retry.
 */
public final class DriveStoreRefresh {
    /**
     * Result of one refresh, for the host to report or to decide whether a sync is needed.
     *
     * <p>{@code NOT_APPLICABLE}: the library uses the CSV backend directly, so there is no device database to
     * merge. {@code UNCHANGED}: neither side changed. {@code EXPORTED_PHONE_STORE}: the device had data and the
     * drive none, so the drive files were written from the device. {@code LOADED_DRIVE_STORE}: drive data was
     * merged into the device store (and the drive rewritten if the union differed). {@code INVALID_DRIVE_STORE}:
     * the drive CSV or blacklist could not be parsed; nothing was merged or written. {@code SKIPPED_ACTIVE_IMPORTS}
     * and {@code CONFLICTING_STORES} are not produced by {@code refresh}; they are reserved for hosts that skip
     * the merge during imports or detect diverged stores.
     */
    public enum Outcome {
        NOT_APPLICABLE, UNCHANGED, EXPORTED_PHONE_STORE, LOADED_DRIVE_STORE,
        SKIPPED_ACTIVE_IMPORTS, INVALID_DRIVE_STORE, CONFLICTING_STORES
    }

    /** Marks a failure to parse the drive's CSV snapshot, so callers can tell it from I/O errors. */
    static final class InvalidDriveStoreException extends IOException {
        InvalidDriveStoreException(IOException cause) {
            super("The playlist store contains invalid CSV data.", cause);
        }
    }

    private DriveStoreRefresh() {}

    /**
     * Decides whether the device holds changes the drive files do not have. An empty, clean store has none; with
     * no recorded baseline any dirty or non-empty store counts; otherwise a fingerprint different from the
     * baseline (the last version this device exported) means unexported changes.
     */
    static boolean hasUnexportedChanges(boolean dirty, boolean phoneEmpty,
                                        String phoneFingerprint, String baselineFingerprint) {
        if (phoneEmpty && !dirty) return false;
        if (baselineFingerprint == null) return dirty || !phoneEmpty;
        return !baselineFingerprint.equals(phoneFingerprint);
    }

    /**
     * Parses both CSVs and the blacklist, then merges them into SQLite in one transaction and exports the union
     * if it differs from the drive text. The device is marked dirty before the merge so a crash mid-way is still
     * recognised as local divergence; if the union equals the drive text only the export state is committed.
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

    /** Builds a read-only CSV store over the given file texts; a parse failure is wrapped in {@link InvalidDriveStoreException}. */
    static CsvPlaylistStore parseSnapshot(String playlists, String tracks) throws InvalidDriveStoreException {
        try {
            return new CsvPlaylistStore(snapshot(playlists, tracks));
        } catch (IOException invalid) {
            throw new InvalidDriveStoreException(invalid);
        }
    }

    /** Serves the two already-read texts as text files (any other name reads as empty) so parsing uses the exact bytes that were hashed; writes always fail. */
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
