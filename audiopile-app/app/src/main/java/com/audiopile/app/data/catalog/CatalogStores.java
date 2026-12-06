package com.audiopile.app.data.catalog;

import android.content.Context;
import android.net.Uri;

import com.audiopile.app.data.storage.LibraryFiles;
import com.audiopile.app.importing.ImportIds;

import java.io.IOException;
import java.util.Locale;

/** Boundary factory selecting SQLite by default while retaining portable two-file CSV catalogs. */
public final class CatalogStores {
    public enum PortableConflict { INVALID_CSV, EXTERNAL_CHANGE, DIVERGED }

    public static final class PortableCatalogConflictException extends IOException {
        private final PortableConflict conflict;

        private PortableCatalogConflictException(PortableConflict conflict, String message) {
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

    private CatalogStores() {}

    /** Scope the database to the selected root, preventing reuse of another library's paths.
     * An empty SQLite catalog is bootstrapped from compatible CSV files when present.
     */
    public static CatalogStore open(Context context, Uri root, Backend backend, LibraryFiles files)
            throws IOException {
        if (backend == Backend.CSV) {
            return new CsvCatalogStore(files.csvFiles());
        }
        SqliteCatalogStore store = sqlite(context, root);
        try {
            PortableCatalogExports exports = new PortableCatalogExports(context);
            boolean phoneEmpty = store.playlists().isEmpty();
            boolean phoneHasChanges = false;
            if (phoneEmpty) {
                boolean dirty = exports.isDirty(root);
                String baseline = exports.phoneFingerprint(root);
                String phoneFingerprint = dirty || baseline != null ? renderedFingerprint(store) : null;
                phoneHasChanges = DriveCatalogRefresh.hasUnexportedChanges(dirty, true, phoneFingerprint, baseline);
            }
            if (shouldBootstrap(phoneEmpty, phoneHasChanges)) {
                try (CsvCatalogStore csv = new CsvCatalogStore(files.csvFiles())) {
                    store.importFrom(csv);
                }
            }
            return new ChangeTrackedCatalogStore(store, () -> exports.markDirty(root));
        } catch (IOException | RuntimeException exception) {
            store.close();
            throw exception;
        }
    }

    static SqliteCatalogStore sqlite(Context context, Uri root) {
        return new SqliteCatalogStore(
                context, "catalog-" + ImportIds.hash(root.toString()).substring(0, 20) + ".sqlite");
    }

    /** Write the portable CSV pair, registering each file version before it is written.
     * Hashes come from the written text, so no extra read from the drive is needed.
     */
    public static void exportPortable(CatalogStore source, LibraryFiles files) throws IOException {
        exportPortable(source, files, null);
    }

    /** Allow export of a reconciled snapshot only while the external CSV pair is still unchanged. */
    static void exportPortable(CatalogStore source, LibraryFiles files, String expectedSnapshot) throws IOException {
        PortableCatalogExports exports = new PortableCatalogExports(files.context());
        CsvCatalogStore.Files driveFiles = files.csvFiles();
        if (expectedSnapshot == null) {
            requirePortableExportReady(files, driveFiles, exports);
        } else {
            String current = fingerprint(PortableCatalogExports.hash(driveFiles.read(CsvCatalogStore.PLAYLIST_FILE)),
                    PortableCatalogExports.hash(driveFiles.read(CsvCatalogStore.SONG_FILE)));
            if (!expectedSnapshot.equals(current)) {
                throw new PortableCatalogConflictException(PortableConflict.EXTERNAL_CHANGE,
                        "The playlist CSV files changed during reconciliation; sync again.");
            }
        }
        CapturingFiles capture = new CapturingFiles(driveFiles,
                (name, hash) -> exports.beginWrite(files.rootUri(), name, hash));
        try (CsvCatalogStore csv = new CsvCatalogStore(capture)) {
            csv.copyFrom(source);
        }
        String playlistsHash = capture.hash(CsvCatalogStore.PLAYLIST_FILE);
        String songsHash = capture.hash(CsvCatalogStore.SONG_FILE);
        exports.commit(files.rootUri(), playlistsHash, songsHash, fingerprint(playlistsHash, songsHash));
    }

    /** Check for external edits before a job can overwrite the portable catalog. */
    public static void requirePortableExportReady(LibraryFiles files) throws IOException {
        requirePortableExportReady(files, files.csvFiles(), new PortableCatalogExports(files.context()));
    }

    private static void requirePortableExportReady(
            LibraryFiles files, CsvCatalogStore.Files drive, PortableCatalogExports exports) throws IOException {
        String playlists = drive.read(CsvCatalogStore.PLAYLIST_FILE);
        String songs = drive.read(CsvCatalogStore.SONG_FILE);
        boolean owned = exports.ownedByPhone(files.rootUri(),
                PortableCatalogExports.hash(playlists), PortableCatalogExports.hash(songs));
        requirePortableExportSafe(true, playlists, songs, owned, exports.isDirty(files.rootUri()));
    }

    static void requirePortableExportSafe(boolean usb, String playlists, String songs,
                                          boolean phoneOwned, boolean phoneDirty) throws IOException {
        if (isPortableExportSafe(usb, playlists.isBlank() && songs.isBlank(), phoneOwned)) return;
        if (phoneDirty) {
            throw new PortableCatalogConflictException(PortableConflict.DIVERGED,
                    "The USB and phone playlist catalogs both changed; back up the USB CSV files before reconciling.");
        }
        try (CsvCatalogStore ignored = DriveCatalogRefresh.parseSnapshot(playlists, songs)) {
            throw new PortableCatalogConflictException(PortableConflict.EXTERNAL_CHANGE,
                    "The USB playlist catalog changed elsewhere; refresh it before syncing.");
        } catch (DriveCatalogRefresh.InvalidDriveCatalogException invalid) {
            throw new PortableCatalogConflictException(PortableConflict.INVALID_CSV,
                    "The USB playlist catalog contains invalid CSV data; repair it before syncing.");
        }
    }

    /** Fingerprint the CSV text a catalog would export, without writing anything. */
    static String renderedFingerprint(CatalogStore source) throws IOException {
        CapturingFiles capture = new CapturingFiles(null, null);
        try (CsvCatalogStore csv = new CsvCatalogStore(capture)) {
            csv.copyFrom(source);
        }
        return fingerprint(capture.hash(CsvCatalogStore.PLAYLIST_FILE), capture.hash(CsvCatalogStore.SONG_FILE));
    }

    static boolean isPortableExportSafe(boolean usbRoot, boolean driveEmpty, boolean phoneOwned) {
        return !usbRoot || driveEmpty || phoneOwned;
    }

    static boolean shouldBootstrap(boolean phoneEmpty, boolean phoneHasChanges) {
        return phoneEmpty && !phoneHasChanges;
    }

    static String fingerprint(String playlistsHash, String songsHash) {
        return playlistsHash + ':' + songsHash;
    }

    /** Records hashes of written CSV text without rereading the existing files being replaced. */
    private static final class CapturingFiles implements CsvCatalogStore.Files {
        private final CsvCatalogStore.Files delegate;
        private final BeforeWrite beforeWrite;
        private final java.util.Map<String, String> written = new java.util.HashMap<>();

        CapturingFiles(CsvCatalogStore.Files delegate, BeforeWrite beforeWrite) {
            this.delegate = delegate;
            this.beforeWrite = beforeWrite;
        }

        @Override public String read(String name) throws IOException {
            return "";
        }

        @Override public void write(String name, String text) throws IOException {
            String hash = PortableCatalogExports.hash(text);
            if (beforeWrite != null) beforeWrite.accept(name, hash);
            if (delegate != null) delegate.write(name, text);
            written.put(name, hash);
        }

        String hash(String name) {
            return written.getOrDefault(name, PortableCatalogExports.hash(""));
        }
    }

    private interface BeforeWrite {
        void accept(String name, String hash) throws IOException;
    }

    public static void migrate(Context context, Uri root, Backend current, Backend target) throws IOException {
        if (current == Backend.SQLITE) {
            DriveCatalogRefresh.Outcome refresh = DriveCatalogRefresh.refresh(context, root, current);
            if (refresh == DriveCatalogRefresh.Outcome.SKIPPED_ACTIVE_IMPORTS
                    || refresh == DriveCatalogRefresh.Outcome.INVALID_DRIVE_CATALOG
                    || refresh == DriveCatalogRefresh.Outcome.CONFLICTING_CATALOGS) {
                throw new IOException(switch (refresh) {
                    case SKIPPED_ACTIVE_IMPORTS -> "Imports are active; retry the catalog migration after they finish.";
                    case INVALID_DRIVE_CATALOG -> "The USB playlist catalog is invalid; fix it before changing the backend.";
                    default -> "The USB and phone playlist catalogs both changed; reconcile them before changing the backend.";
                });
            }
        }
        LibraryFiles files = new LibraryFiles(context, root);
        try (CatalogStore source = open(context, root, current, files)) {
            if (target == Backend.CSV) {
                exportPortable(source, files);
            } else {
                try (SqliteCatalogStore sqlite = sqlite(context, root)) {
                    sqlite.replaceFrom(source);
                }
            }
        }
    }
}
