package com.audiopile.app.data.catalog;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import com.audiopile.app.importing.ImportIds;

import java.io.IOException;
import java.util.HashSet;
import java.util.Set;

/** App-private record of every portable CSV version this phone wrote to each library root.
 * Per-file hashes let a half-finished export still be recognised as phone-owned, not "edited elsewhere".
 */
public final class PortableCatalogExports {
    private static final String PREFERENCES_NAME = "audiopile_portable_catalog_exports_v2";
    private final SharedPreferences preferences;

    public PortableCatalogExports(Context context) {
        preferences = context.getApplicationContext().getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE);
    }

    public static String hash(String text) {
        return ImportIds.hash(text);
    }

    /** Remember a file version before it is written, so an interrupted export stays recognisable. */
    public void beginWrite(Uri root, String file, String textHash) throws IOException {
        Set<String> pending = new HashSet<>(preferences.getStringSet(key(root, file, "pending"), Set.of()));
        pending.add(textHash);
        if (!preferences.edit().putStringSet(key(root, file, "pending"), pending).commit()) {
            throw new IOException("Unable to record the portable catalog replacement.");
        }
    }

    /** Record a complete, consistent drive catalog and drop older pending versions. */
    public void commit(Uri root, String playlistsHash, String songsHash, String phoneFingerprint) throws IOException {
        if (!preferences.edit()
                .putString(key(root, CsvCatalogStore.PLAYLIST_FILE, "last"), playlistsHash)
                .putString(key(root, CsvCatalogStore.SONG_FILE, "last"), songsHash)
                .putString(key(root, "", "phone"), phoneFingerprint)
                .remove(key(root, CsvCatalogStore.PLAYLIST_FILE, "pending"))
                .remove(key(root, CsvCatalogStore.SONG_FILE, "pending"))
                .remove(key(root, "", "dirty"))
                .commit()) {
            throw new IOException("Unable to record the portable catalog state.");
        }
    }

    /** Persist local divergence before changing SQLite so a later drive refresh cannot discard it. */
    void markDirty(Uri root) throws IOException {
        String key = key(root, "", "dirty");
        if (!preferences.getBoolean(key, false) && !preferences.edit().putBoolean(key, true).commit()) {
            throw new IOException("Unable to protect pending phone catalog changes.");
        }
    }

    boolean isDirty(Uri root) {
        return preferences.getBoolean(key(root, "", "dirty"), false);
    }

    String phoneFingerprint(Uri root) {
        String saved = preferences.getString(key(root, "", "phone"), null);
        if (saved != null) return saved;
        String playlists = preferences.getString(key(root, CsvCatalogStore.PLAYLIST_FILE, "last"), null);
        String songs = preferences.getString(key(root, CsvCatalogStore.SONG_FILE, "last"), null);
        return playlists == null || songs == null ? null : CatalogStores.fingerprint(playlists, songs);
    }

    /** True when each drive file is a version this phone wrote, completely or as part of an interrupted export. */
    public boolean ownedByPhone(Uri root, String playlistsHash, String songsHash) {
        return owned(root, CsvCatalogStore.PLAYLIST_FILE, playlistsHash)
                && owned(root, CsvCatalogStore.SONG_FILE, songsHash);
    }

    private boolean owned(Uri root, String file, String textHash) {
        return owns(textHash, preferences.getString(key(root, file, "last"), null),
                preferences.getStringSet(key(root, file, "pending"), Set.of()));
    }

    static boolean owns(String textHash, String lastHash, Set<String> pendingHashes) {
        return textHash.equals(lastHash) || pendingHashes.contains(textHash);
    }

    private static String key(Uri root, String file, String kind) {
        return ImportIds.hash(root.toString()) + ":" + file + ":" + kind;
    }
}
