package com.audiopile.app.data.catalog;

import android.content.Context;
import android.net.Uri;

import androidx.annotation.Nullable;

import com.audiopile.app.data.storage.LibraryFiles;

import java.io.IOException;

/** Unions the selected library's portable CSV catalog with its phone database before remote sync. */
public final class DriveCatalogRefresh {
    public enum Outcome {
        NOT_APPLICABLE, UNCHANGED, EXPORTED_PHONE_CATALOG, LOADED_DRIVE_CATALOG,
        SKIPPED_ACTIVE_IMPORTS, INVALID_DRIVE_CATALOG, CONFLICTING_CATALOGS
    }

    public interface Refresher {
        Outcome refresh() throws IOException;
    }

    static final class InvalidDriveCatalogException extends IOException {
        InvalidDriveCatalogException(IOException cause) {
            super("The playlist catalog contains invalid CSV data.", cause);
        }
    }

    private DriveCatalogRefresh() {}

    static boolean hasUnexportedChanges(boolean dirty, boolean phoneEmpty,
                                        @Nullable String phoneFingerprint, @Nullable String baselineFingerprint) {
        if (phoneEmpty && !dirty) return false;
        if (baselineFingerprint == null) return dirty || !phoneEmpty;
        return !baselineFingerprint.equals(phoneFingerprint);
    }

    /** Parse both CSVs and exclusions before transactionally merging into SQLite, then export the union.
     * Callers hold the configuration lock; concurrent external file changes abort export for a retry.
     */
    public static Outcome refresh(Context context, Uri root, CatalogStores.Backend backend) throws IOException {
        if (backend == CatalogStores.Backend.CSV) return Outcome.NOT_APPLICABLE;
        LibraryFiles files = new LibraryFiles(context, root);
        CsvCatalogStore.Files drive = files.csvFiles();
        String playlists = drive.read(CsvCatalogStore.PLAYLIST_FILE);
        String songs = drive.read(CsvCatalogStore.SONG_FILE);
        String playlistsHash = PortableCatalogExports.hash(playlists);
        String songsHash = PortableCatalogExports.hash(songs);
        String driveFingerprint = CatalogStores.fingerprint(playlistsHash, songsHash);
        PortableCatalogExports exports = new PortableCatalogExports(context);
        CsvCatalogStore source;
        SongBlacklist blacklist;
        try {
            source = parseSnapshot(playlists, songs);
            blacklist = new SongBlacklist(drive.read(SongBlacklist.FILE));
        } catch (IOException invalid) {
            return Outcome.INVALID_DRIVE_CATALOG;
        }
        try (source; SqliteCatalogStore phone = CatalogStores.sqlite(context, root)) {
            boolean phoneEmpty = phone.playlists().isEmpty();
            String before = CatalogStores.renderedFingerprint(phone);
            exports.markDirty(root);
            phone.mergeFrom(source, blacklist);
            String merged = CatalogStores.renderedFingerprint(phone);
            if (!driveFingerprint.equals(merged)) {
                CatalogStores.exportPortable(phone, files, driveFingerprint);
            } else {
                exports.commit(root, playlistsHash, songsHash, merged);
            }
            if (before.equals(merged) && driveFingerprint.equals(merged)) return Outcome.UNCHANGED;
            return !phoneEmpty && source.playlists().isEmpty()
                    ? Outcome.EXPORTED_PHONE_CATALOG : Outcome.LOADED_DRIVE_CATALOG;
        }
    }

    static CsvCatalogStore parseSnapshot(String playlists, String songs) throws InvalidDriveCatalogException {
        try {
            return new CsvCatalogStore(snapshot(playlists, songs));
        } catch (IOException invalid) {
            throw new InvalidDriveCatalogException(invalid);
        }
    }

    private static CsvCatalogStore.Files snapshot(String playlists, String songs) {
        return new CsvCatalogStore.Files() {
            @Override public String read(String name) {
                return CsvCatalogStore.PLAYLIST_FILE.equals(name) ? playlists
                        : CsvCatalogStore.SONG_FILE.equals(name) ? songs : "";
            }

            @Override public void write(String name, String text) throws IOException {
                throw new IOException("The drive catalog snapshot is read-only.");
            }
        };
    }
}
