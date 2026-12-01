package com.audiopile.app.data.catalog;

import android.content.Context;
import android.net.Uri;

import com.audiopile.app.data.storage.LibraryFiles;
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
        SqliteCatalogStore store = new SqliteCatalogStore(
                context, "catalog-" + ImportIds.hash(root.toString()).substring(0, 20) + ".sqlite");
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

    public static void exportPortable(CatalogStore source, LibraryFiles files) throws IOException {
        try (CsvCatalogStore csv = new CsvCatalogStore(files.csvFiles())) {
            csv.copyFrom(source);
        }
    }

    public static void migrate(Context context, Uri root, Backend current, Backend target) throws IOException {
        LibraryFiles files = new LibraryFiles(context, root);
        try (CatalogStore source = open(context, root, current, files)) {
            if (target == Backend.CSV) {
                exportPortable(source, files);
            } else {
                try (SqliteCatalogStore sqlite = new SqliteCatalogStore(
                        context, "catalog-" + ImportIds.hash(root.toString()).substring(0, 20) + ".sqlite")) {
                    sqlite.replaceFrom(source);
                }
            }
        }
    }
}
