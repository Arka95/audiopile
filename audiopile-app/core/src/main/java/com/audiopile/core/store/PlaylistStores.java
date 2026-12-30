package com.audiopile.core.store;

import com.audiopile.core.model.StableIds;
import com.audiopile.core.interfaces.ILibraryRoot;
import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.interfaces.IStateStore;
import com.audiopile.core.interfaces.ITextFiles;
import java.io.IOException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
/**
 * Boundary factory and portable-export coordinator for the playlist store of one library.
 *
 * <p>Responsible for choosing the backend (SQLite by default, or the portable two-file CSV store), bootstrapping
 * an empty SQLite store from compatible CSV files, wrapping it so local changes are tracked, writing the portable
 * CSV pair with the ownership bookkeeping of {@link PortableStoreExport}, refusing exports that would overwrite
 * CSV files changed elsewhere, and migrating between backends. Static and stateless; callers hold the
 * configuration lock for the multi-step operations.
 */
public final class PlaylistStores {
    /** Why a portable export or refresh was refused: unreadable CSV, CSV edited by another tool, or both sides changed. */
    public enum PortableConflict { INVALID_CSV, EXTERNAL_CHANGE, DIVERGED }

    /** Thrown when exporting would overwrite portable files this device did not write; {@link #conflict()} says why so the UI can offer the right fix. */
    public static final class PortableStoreConflictException extends IOException {
        private final PortableConflict conflict;

        private PortableStoreConflictException(PortableConflict conflict, String message) {
            super(message);
            this.conflict = conflict;
        }

        public PortableConflict conflict() { return conflict; }
    }

    /** The two storage backends; the saved setting is the lower-case {@link #value()}. */
    public enum Backend {
        SQLITE, CSV;

        public String value() { return name().toLowerCase(Locale.ROOT); }

        /** Maps a saved or typed setting to a backend: "csv" (any case) selects CSV, anything else, including null, falls back to SQLite. */
        public static Backend parse(String value) {
            return "csv".equalsIgnoreCase(value) ? CSV : SQLITE;
        }
    }

    private PlaylistStores() {}

    /**
     * Opens the store for the selected backend. CSV opens the portable files directly. SQLite opens the
     * database scoped to this root (see {@link #sqlite}) and, only when it is empty and the device has no
     * unexported changes, bootstraps it from the CSV files already in the library; the result is wrapped to mark
     * the store dirty before any later change. On any failure the database is closed before rethrowing.
     */
    public static IPlaylistStore open(StoreHost host, Backend backend) throws IOException {
        ILibraryRoot root = host.root();
        if (backend == Backend.CSV) {
            return new CsvPlaylistStore(root.csvFiles());
        }
        SqlitePlaylistStore store = sqlite(host);
        try {
            PortableStoreExport exports = new PortableStoreExport(host.exportState());
            boolean phoneEmpty = store.playlists().isEmpty();
            boolean phoneHasChanges = false;
            if (phoneEmpty) {
                boolean dirty = exports.isDirty(root);
                String baseline = exports.deviceFingerprint(root);
                String phoneFingerprint = dirty || baseline != null ? renderedFingerprint(store) : null;
                phoneHasChanges = DriveStoreRefresh.hasUnexportedChanges(dirty, true, phoneFingerprint, baseline);
            }
            if (shouldBootstrap(phoneEmpty, phoneHasChanges)) {
                try (CsvPlaylistStore csv = new CsvPlaylistStore(root.csvFiles())) {
                    store.importFrom(csv);
                }
            }
            return new ChangeTrackingPlaylistStore(store, () -> exports.markDirty(root));
        } catch (IOException | RuntimeException exception) {
            store.close();
            throw exception;
        }
    }

    /**
     * Opens the SQLite store for this root. The file name embeds a hash of the root id so each library gets its
     * own database and never reuses another library's playlist paths.
     */
    static SqlitePlaylistStore sqlite(StoreHost host) throws IOException {
        // The "catalog-" prefix is a saved name: existing Android installs keep their database under it.
        String name = "catalog-" + StableIds.hash(host.root().id()).substring(0, 20) + ".sqlite";
        return new SqlitePlaylistStore(host.databases().open(name));
    }

    /**
     * Writes the portable CSV pair, registering each file version before it is written.
     * Hashes come from the written text, so no extra read from the drive is needed. Refuses to overwrite
     * CSV files this device did not write (see {@link PortableStoreConflictException}).
     */
    public static void exportPortable(IPlaylistStore source, ILibraryRoot root, IStateStore state) throws IOException {
        exportPortable(source, root, state, null);
    }

    /**
     * Allows export of a reconciled snapshot only while the external CSV pair is still unchanged.
     * With {@code expectedSnapshot == null} the ownership check of {@link #requirePortableExportReady} applies;
     * otherwise the current file fingerprint must equal the snapshot that was merged, so a change made during
     * reconciliation aborts the export instead of being overwritten.
     */
    static void exportPortable(IPlaylistStore source, ILibraryRoot root, IStateStore state, String expectedSnapshot)
            throws IOException {
        PortableStoreExport exports = new PortableStoreExport(state);
        ITextFiles driveFiles = root.csvFiles();
        if (expectedSnapshot == null) {
            requirePortableExportReady(root, driveFiles, exports);
        } else {
            String current = fingerprint(PortableStoreExport.hash(driveFiles.read(CsvPlaylistStore.PLAYLIST_FILE)),
                    PortableStoreExport.hash(driveFiles.read(CsvPlaylistStore.TRACK_FILE)));
            if (!expectedSnapshot.equals(current)) {
                throw new PortableStoreConflictException(PortableConflict.EXTERNAL_CHANGE,
                        "The playlist CSV files changed during reconciliation; sync again.");
            }
        }
        CapturingFiles capture = new CapturingFiles(driveFiles,
                (name, hash) -> exports.beginWrite(root, name, hash));
        try (CsvPlaylistStore csv = new CsvPlaylistStore(capture)) {
            csv.copyFrom(source);
        }
        String playlistsHash = capture.hash(CsvPlaylistStore.PLAYLIST_FILE);
        String tracksHash = capture.hash(CsvPlaylistStore.TRACK_FILE);
        exports.commit(root, playlistsHash, tracksHash, fingerprint(playlistsHash, tracksHash));
    }

    /** Reads both drive files and throws unless {@link #requirePortableExportSafe} allows overwriting them; "owned" means each file hash is a version this device wrote. */
    private static void requirePortableExportReady(
            ILibraryRoot root, ITextFiles drive, PortableStoreExport exports) throws IOException {
        String playlists = drive.read(CsvPlaylistStore.PLAYLIST_FILE);
        String tracks = drive.read(CsvPlaylistStore.TRACK_FILE);
        boolean owned = exports.ownedByDevice(root,
                PortableStoreExport.hash(playlists), PortableStoreExport.hash(tracks));
        requirePortableExportSafe(true, playlists, tracks, owned, exports.isDirty(root));
    }

    /**
     * Throws the conflict that explains why an export is unsafe, or returns when it is safe. Classification:
     * both sides changed (device dirty) is DIVERGED; otherwise parseable CSV that we did not write is
     * EXTERNAL_CHANGE and unparseable CSV is INVALID_CSV.
     */
    static void requirePortableExportSafe(boolean usb, String playlists, String tracks,
                                          boolean phoneOwned, boolean phoneDirty) throws IOException {
        if (isPortableExportSafe(usb, playlists.isBlank() && tracks.isBlank(), phoneOwned)) return;
        if (phoneDirty) {
            throw new PortableStoreConflictException(PortableConflict.DIVERGED,
                    "The USB and phone playlist stores both changed; back up the USB CSV files before reconciling.");
        }
        try (CsvPlaylistStore ignored = DriveStoreRefresh.parseSnapshot(playlists, tracks)) {
            throw new PortableStoreConflictException(PortableConflict.EXTERNAL_CHANGE,
                    "The USB playlist store changed elsewhere; refresh it before syncing.");
        } catch (DriveStoreRefresh.InvalidDriveStoreException invalid) {
            throw new PortableStoreConflictException(PortableConflict.INVALID_CSV,
                    "The USB playlist store contains invalid CSV data; repair it before syncing.");
        }
    }

    /** Fingerprints the CSV text a store would export, without writing anything: copies the store into a capturing file set whose reads are empty and writes are only hashed. */
    static String renderedFingerprint(IPlaylistStore source) throws IOException {
        CapturingFiles capture = new CapturingFiles(null, null);
        try (CsvPlaylistStore csv = new CsvPlaylistStore(capture)) {
            csv.copyFrom(source);
        }
        return fingerprint(capture.hash(CsvPlaylistStore.PLAYLIST_FILE), capture.hash(CsvPlaylistStore.TRACK_FILE));
    }

    /** Export policy: only a USB-style (shared) root needs protection, and it is safe to write when the drive files are empty or were written by this device. */
    static boolean isPortableExportSafe(boolean usbRoot, boolean driveEmpty, boolean phoneOwned) {
        return !usbRoot || driveEmpty || phoneOwned;
    }

    /** Bootstrap policy: import CSV into SQLite only into an empty store that holds no unexported local changes, so existing work is never overwritten. */
    static boolean shouldBootstrap(boolean phoneEmpty, boolean phoneHasChanges) {
        return phoneEmpty && !phoneHasChanges;
    }

    /** Joins the two file hashes as {@code playlists:tracks}; this string is the saved "version of the whole CSV pair" compared across runs. */
    static String fingerprint(String playlistsHash, String tracksHash) {
        return playlistsHash + ':' + tracksHash;
    }

    /** Records hashes of written CSV text without rereading the existing files being replaced; reads return empty so the store starts blank, and the optional hook runs before each write. */
    private static final class CapturingFiles implements ITextFiles {
        private final ITextFiles delegate;
        private final IBeforeWrite beforeWrite;
        private final Map<String, String> written = new HashMap<>();

        CapturingFiles(ITextFiles delegate, IBeforeWrite beforeWrite) {
            this.delegate = delegate;
            this.beforeWrite = beforeWrite;
        }

        /** Always empty: this view exists only to capture what a store would write, never to supply existing content. */
        @Override public String read(String name) throws IOException {
            return "";
        }

        /** Hashes the text, runs the before-write hook (which registers the version as device-written), then writes it through when a target exists; a null delegate makes this a dry run. */
        @Override public void write(String name, String text) throws IOException {
            String hash = PortableStoreExport.hash(text);
            if (beforeWrite != null) beforeWrite.accept(name, hash);
            if (delegate != null) delegate.write(name, text);
            written.put(name, hash);
        }

        /** Returns the hash of the last text written under this name, or the hash of empty text when nothing was written. */
        String hash(String name) {
            return written.getOrDefault(name, PortableStoreExport.hash(""));
        }
    }

    /** Callback run with the name and hash of a file just before it is written. */
    private interface IBeforeWrite {
        /** Registers the about-to-be-written version; throwing stops the write. */
        void accept(String name, String hash) throws IOException;
    }

    /**
     * Moves the whole store from one backend to the other; migrating to the same backend does nothing.
     * Leaving SQLite first refreshes from the drive and refuses to continue while imports are active or the
     * drive store is invalid or conflicting; then the source is exported to CSV or replaces the SQLite contents.
     */
    public static void migrate(StoreHost host, Backend current, Backend target) throws IOException {
        if (current == target) return;
        if (current == Backend.SQLITE) {
            DriveStoreRefresh.Outcome refresh = DriveStoreRefresh.refresh(host, current);
            if (refresh == DriveStoreRefresh.Outcome.SKIPPED_ACTIVE_IMPORTS
                    || refresh == DriveStoreRefresh.Outcome.INVALID_DRIVE_STORE
                    || refresh == DriveStoreRefresh.Outcome.CONFLICTING_STORES) {
                throw new IOException(switch (refresh) {
                    case SKIPPED_ACTIVE_IMPORTS -> "Imports are active; retry the store migration after they finish.";
                    case INVALID_DRIVE_STORE -> "The USB playlist store is invalid; fix it before changing the backend.";
                    default -> "The USB and phone playlist stores both changed; reconcile them before changing the backend.";
                });
            }
        }
        try (IPlaylistStore source = open(host, current)) {
            if (target == Backend.CSV) {
                exportPortable(source, host.root(), host.exportState());
            } else {
                try (SqlitePlaylistStore sqlite = sqlite(host)) {
                    sqlite.replaceFrom(source);
                }
            }
        }
    }
}
