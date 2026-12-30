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
/** Boundary factory selecting SQLite by default while retaining portable two-file CSV stores. */
public final class PlaylistStores {
    public enum PortableConflict { INVALID_CSV, EXTERNAL_CHANGE, DIVERGED }

    public static final class PortableStoreConflictException extends IOException {
        private final PortableConflict conflict;

        private PortableStoreConflictException(PortableConflict conflict, String message) {
            super(message);
            this.conflict = conflict;
        }

        public PortableConflict conflict() { return conflict; }
    }

    public enum Backend {
        SQLITE, CSV;

        public String value() { return name().toLowerCase(Locale.ROOT); }

        public static Backend parse(String value) {
            return "csv".equalsIgnoreCase(value) ? CSV : SQLITE;
        }
    }

    private PlaylistStores() {}

    /** Scope the database to the selected root, preventing reuse of another library's paths.
     * An empty SQLite store is bootstrapped from compatible CSV files when present.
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

    // The "catalog-" prefix is a saved name: existing Android installs keep their database under it.
    static SqlitePlaylistStore sqlite(StoreHost host) throws IOException {
        String name = "catalog-" + StableIds.hash(host.root().id()).substring(0, 20) + ".sqlite";
        return new SqlitePlaylistStore(host.databases().open(name));
    }

    /** Write the portable CSV pair, registering each file version before it is written.
     * Hashes come from the written text, so no extra read from the drive is needed.
     */
    public static void exportPortable(IPlaylistStore source, ILibraryRoot root, IStateStore state) throws IOException {
        exportPortable(source, root, state, null);
    }

    /** Allow export of a reconciled snapshot only while the external CSV pair is still unchanged. */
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

    /** Check for external edits before a job can overwrite the portable store. */
    public static void requirePortableExportReady(ILibraryRoot root, IStateStore state) throws IOException {
        requirePortableExportReady(root, root.csvFiles(), new PortableStoreExport(state));
    }

    private static void requirePortableExportReady(
            ILibraryRoot root, ITextFiles drive, PortableStoreExport exports) throws IOException {
        String playlists = drive.read(CsvPlaylistStore.PLAYLIST_FILE);
        String tracks = drive.read(CsvPlaylistStore.TRACK_FILE);
        boolean owned = exports.ownedByDevice(root,
                PortableStoreExport.hash(playlists), PortableStoreExport.hash(tracks));
        requirePortableExportSafe(true, playlists, tracks, owned, exports.isDirty(root));
    }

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

    /** Fingerprint the CSV text a store would export, without writing anything. */
    static String renderedFingerprint(IPlaylistStore source) throws IOException {
        CapturingFiles capture = new CapturingFiles(null, null);
        try (CsvPlaylistStore csv = new CsvPlaylistStore(capture)) {
            csv.copyFrom(source);
        }
        return fingerprint(capture.hash(CsvPlaylistStore.PLAYLIST_FILE), capture.hash(CsvPlaylistStore.TRACK_FILE));
    }

    static boolean isPortableExportSafe(boolean usbRoot, boolean driveEmpty, boolean phoneOwned) {
        return !usbRoot || driveEmpty || phoneOwned;
    }

    static boolean shouldBootstrap(boolean phoneEmpty, boolean phoneHasChanges) {
        return phoneEmpty && !phoneHasChanges;
    }

    static String fingerprint(String playlistsHash, String tracksHash) {
        return playlistsHash + ':' + tracksHash;
    }

    /** Records hashes of written CSV text without rereading the existing files being replaced. */
    private static final class CapturingFiles implements ITextFiles {
        private final ITextFiles delegate;
        private final IBeforeWrite beforeWrite;
        private final Map<String, String> written = new HashMap<>();

        CapturingFiles(ITextFiles delegate, IBeforeWrite beforeWrite) {
            this.delegate = delegate;
            this.beforeWrite = beforeWrite;
        }

        @Override public String read(String name) throws IOException {
            return "";
        }

        @Override public void write(String name, String text) throws IOException {
            String hash = PortableStoreExport.hash(text);
            if (beforeWrite != null) beforeWrite.accept(name, hash);
            if (delegate != null) delegate.write(name, text);
            written.put(name, hash);
        }

        String hash(String name) {
            return written.getOrDefault(name, PortableStoreExport.hash(""));
        }
    }

    private interface IBeforeWrite {
        void accept(String name, String hash) throws IOException;
    }

    /** Moves the whole store from one backend to the other; migrating to the same backend does nothing. */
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
