package com.audiopile.app.data.catalog;

import android.content.Context;
import android.net.Uri;

import androidx.annotation.Nullable;

import com.audiopile.app.data.storage.LibraryFiles;
import com.audiopile.app.data.storage.LibraryLocation;

import java.io.IOException;

/** Keeps the app-private SQLite catalog aligned with the portable CSV catalog on a USB-C drive.
 * The drive can be edited on another phone or computer, so its data folder is the source when it changed.
 */
public final class DriveCatalogRefresh {
    public enum Outcome {
        NOT_APPLICABLE, UNCHANGED, EXPORTED_PHONE_CATALOG, LOADED_DRIVE_CATALOG,
        SKIPPED_ACTIVE_IMPORTS, INVALID_DRIVE_CATALOG
    }

    static final class InvalidDriveCatalogException extends IOException {
        InvalidDriveCatalogException(IOException cause) {
            super("The USB playlist catalog contains invalid CSV data.", cause);
        }
    }

    private DriveCatalogRefresh() {}

    /** Decide the refresh direction from the drive CSV, the phone catalog and this phone's export history.
     * A drive made only of versions this phone wrote (even half-finished) means the phone holds the newer data.
     */
    static Outcome decide(boolean driveEmpty, boolean phoneEmpty, String driveFingerprint,
                          @Nullable String phoneFingerprint, boolean driveOwnedByPhone) {
        if (driveEmpty) return phoneEmpty ? Outcome.UNCHANGED : Outcome.EXPORTED_PHONE_CATALOG;
        if (driveFingerprint.equals(phoneFingerprint)) return Outcome.UNCHANGED;
        if (!phoneEmpty && driveOwnedByPhone) return Outcome.EXPORTED_PHONE_CATALOG;
        return Outcome.LOADED_DRIVE_CATALOG;
    }

    /** Refresh the SQLite catalog for a USB-C root; other roots and the CSV backend are left untouched.
     * Callers must hold the library configuration lock with no unfinished imports.
     */
    public static Outcome refresh(Context context, Uri root, CatalogStores.Backend backend) throws IOException {
        if (backend == CatalogStores.Backend.CSV || !LibraryLocation.isUsbStorage(context, root)) {
            return Outcome.NOT_APPLICABLE;
        }
        LibraryFiles files = new LibraryFiles(context, root);
        CsvCatalogStore.Files drive = files.csvFiles();
        String playlists = drive.read(CsvCatalogStore.PLAYLIST_FILE);
        String songs = drive.read(CsvCatalogStore.SONG_FILE);
        String playlistsHash = PortableCatalogExports.hash(playlists);
        String songsHash = PortableCatalogExports.hash(songs);
        String driveFingerprint = CatalogStores.fingerprint(playlistsHash, songsHash);
        PortableCatalogExports exports = new PortableCatalogExports(context);
        try (SqliteCatalogStore phone = CatalogStores.sqlite(context, root)) {
            boolean phoneEmpty = phone.playlists().isEmpty();
            Outcome outcome = decide(playlists.isBlank() && songs.isBlank(), phoneEmpty, driveFingerprint,
                    phoneEmpty ? null : CatalogStores.renderedFingerprint(phone),
                    exports.ownedByPhone(root, playlistsHash, songsHash));
            switch (outcome) {
                case EXPORTED_PHONE_CATALOG -> CatalogStores.exportPortable(phone, files);
                case LOADED_DRIVE_CATALOG -> {
                    // Parse the text already read so a concurrent drive write cannot mix two versions.
                    CsvCatalogStore source;
                    try {
                        source = parseSnapshot(playlists, songs);
                    } catch (InvalidDriveCatalogException invalid) {
                        return Outcome.INVALID_DRIVE_CATALOG;
                    }
                    try (source) {
                        phone.replaceFrom(source);
                    }
                    exports.commit(root, playlistsHash, songsHash);
                }
                case UNCHANGED -> {
                    if (!playlists.isBlank() || !songs.isBlank()) exports.commit(root, playlistsHash, songsHash);
                }
                default -> { }
            }
            return outcome;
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
