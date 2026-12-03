package com.audiopile.app.data.catalog;

import android.content.Context;
import android.net.Uri;

import com.audiopile.app.data.storage.LibraryFiles;
import com.audiopile.app.data.storage.LibraryLocation;
import com.audiopile.app.importing.ImportIds;

import java.io.IOException;
import java.util.Locale;

/** Boundary factory selecting SQLite by default while retaining portable two-file CSV catalogs. */
public final class CatalogStores {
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
            if (store.playlists().isEmpty()) {
                try (CsvCatalogStore csv = new CsvCatalogStore(files.csvFiles())) {
                    store.importFrom(csv);
                }
            }
            return store;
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
        PortableCatalogExports exports = new PortableCatalogExports(files.context());
        CsvCatalogStore.Files driveFiles = files.csvFiles();
        boolean usbRoot = LibraryLocation.isUsbStorage(files.context(), files.rootUri());
        if (usbRoot) {
            String playlists = driveFiles.read(CsvCatalogStore.PLAYLIST_FILE);
            String songs = driveFiles.read(CsvCatalogStore.SONG_FILE);
            boolean empty = playlists.isBlank() && songs.isBlank();
            boolean phoneOwned = exports.ownedByPhone(files.rootUri(),
                    PortableCatalogExports.hash(playlists), PortableCatalogExports.hash(songs));
            if (!isPortableExportSafe(usbRoot, empty, phoneOwned)) {
                throw new IOException("The USB playlist catalog changed outside Audiopile; refresh it before saving.");
            }
        }
        CapturingFiles capture = new CapturingFiles(driveFiles,
                (name, hash) -> exports.beginWrite(files.rootUri(), name, hash));
        try (CsvCatalogStore csv = new CsvCatalogStore(capture)) {
            csv.copyFrom(source);
        }
        exports.commit(files.rootUri(), capture.hash(CsvCatalogStore.PLAYLIST_FILE),
                capture.hash(CsvCatalogStore.SONG_FILE));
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

    static String fingerprint(String playlistsHash, String songsHash) {
        return playlistsHash + ':' + songsHash;
    }

    /** Records hashes of written CSV text without rereading the existing files being replaced. */
    private static final class CapturingFiles implements CsvCatalogStore.Files {
        private final CsvCatalogStore.Files delegate;
        private final java.util.function.BiConsumer<String, String> beforeWrite;
        private final java.util.Map<String, String> written = new java.util.HashMap<>();

        CapturingFiles(CsvCatalogStore.Files delegate, java.util.function.BiConsumer<String, String> beforeWrite) {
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

    public static void migrate(Context context, Uri root, Backend current, Backend target) throws IOException {
        if (current == Backend.SQLITE) {
            DriveCatalogRefresh.Outcome refresh = DriveCatalogRefresh.refresh(context, root, current);
            if (refresh == DriveCatalogRefresh.Outcome.SKIPPED_ACTIVE_IMPORTS
                    || refresh == DriveCatalogRefresh.Outcome.INVALID_DRIVE_CATALOG) {
                throw new IOException(refresh == DriveCatalogRefresh.Outcome.SKIPPED_ACTIVE_IMPORTS
                        ? "Imports are active; retry the catalog migration after they finish."
                        : "The USB playlist catalog is invalid; fix it before changing the catalog backend.");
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
