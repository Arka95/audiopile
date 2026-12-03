package com.audiopile.app.data.storage;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.documentfile.provider.DocumentFile;

import com.audiopile.app.data.catalog.CatalogPlaylist;
import com.audiopile.app.data.catalog.CatalogStore;
import com.audiopile.app.data.catalog.CatalogStores;
import com.audiopile.app.data.catalog.DriveCatalogRefresh;
import com.audiopile.app.importing.ImportIds;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/** Recovers staged playlist replacements and repairs their catalog URI links. */
final class PlaylistRecovery {
    private static final String BACKUP_PREFIX = ".audiopile-previous-";
    private final Context context;
    private final LibraryPreferences preferences;
    private final ReentrantLock configurationLock;
    private final DriveCatalogRefresh.Refresher refreshCatalog;

    PlaylistRecovery(Context context, LibraryPreferences preferences, ReentrantLock configurationLock,
                     DriveCatalogRefresh.Refresher refreshCatalog) {
        this.context = context;
        this.preferences = preferences;
        this.configurationLock = configurationLock;
        this.refreshCatalog = refreshCatalog;
    }

    /** Recover only the named playlist's backups for frequent membership lookups. */
    void recoverNamed(DocumentFile directory, String name) throws StorageException {
        try {
            LibraryFiles files = new LibraryFiles(context, preferences.getLibraryRoot());
            recoverNamed(name, original -> files.recoverPrevious(directory, original));
        } catch (IOException | SecurityException exception) {
            throw new StorageException("Unable to recover an interrupted playlist update.", exception);
        }
    }

    static void recoverNamed(String name, BackupRecovery recovery) throws IOException {
        for (String extension : List.of(".m3u", ".m3u8")) recovery.recover(name + extension);
    }

    interface BackupRecovery {
        void recover(String name) throws IOException;
    }

    /** Restore interrupted files and revisit deferred links when the playlist list is read. */
    Map<String, String> recoverAll(DocumentFile directory) throws StorageException {
        Map<String, String> recovered = new HashMap<>();
        try {
            LibraryFiles files = new LibraryFiles(context, preferences.getLibraryRoot());
            for (DocumentFile file : LibraryFiles.safeListFiles(directory)) {
                String name = file.getName();
                if (name == null || !name.startsWith(BACKUP_PREFIX) || !LibraryFiles.isPlaylistFile(name)) continue;
                String oldUri = file.getUri().toString();
                String originalName = name.substring(BACKUP_PREFIX.length());
                files.recoverPrevious(directory, originalName);
                DocumentFile restored = findChild(directory, originalName);
                if (restored != null) recovered.put(oldUri, restored.getUri().toString());
            }
            for (Map.Entry<String, ?> entry : files.replacementJournal().getAll().entrySet()) {
                if (!(entry.getValue() instanceof String value)) continue;
                JSONObject record = new JSONObject(value);
                if (!preferences.getLibraryRoot().toString().equals(record.getString("root"))) continue;
                String oldUri = record.getString("uri");
                String updatedUri = record.optString("updated");
                DocumentFile restored = updatedUri.isEmpty()
                        ? findChild(directory, record.getString("name"))
                        : LibraryFiles.playlistChild(directory, updatedUri);
                if (restored == null) restored = findChild(directory, record.getString("name"));
                if (restored == null) continue;
                String updated = restored.getUri().toString();
                recovered.put(oldUri, updated);
                if (updatedUri.isEmpty()) files.recordPlaylistReplacement(entry.getKey(), oldUri, updated);
                if (record.optBoolean("linked") || !configurationLock.tryLock()) continue;
                try {
                    if (relinkCatalog(oldUri, updated)) markLinked(files, oldUri);
                } finally {
                    configurationLock.unlock();
                }
            }
            return recovered;
        } catch (IOException | SecurityException | JSONException exception) {
            throw new StorageException("Unable to recover an interrupted playlist update.", exception);
        }
    }

    /** Repair a successful write immediately when the catalog is available, otherwise leave its journal. */
    void afterWrite(LibraryFiles files, String oldUri, String updatedUri) {
        try {
            if (relinkCatalog(oldUri, updatedUri)) markLinked(files, oldUri);
        } catch (IOException | SecurityException deferred) {
            android.util.Log.w("Audiopile", "Playlist link repair deferred: " + deferred.getClass().getSimpleName());
        }
    }

    void forgetAliases(String uri) throws StorageException {
        SharedPreferences journal = context.getSharedPreferences("playlist_replacements", Context.MODE_PRIVATE);
        SharedPreferences.Editor edit = journal.edit();
        try {
            for (Map.Entry<String, ?> entry : journal.getAll().entrySet()) {
                if (!(entry.getValue() instanceof String value)) continue;
                JSONObject record = new JSONObject(value);
                if (preferences.getLibraryRoot().toString().equals(record.optString("root"))
                        && uri.equals(record.optString("updated"))) edit.remove(entry.getKey());
            }
            edit.commit();
        } catch (JSONException exception) {
            throw new StorageException("Unable to clear playlist recovery records.", exception);
        }
    }

    private void markLinked(LibraryFiles files, String uri) throws IOException {
        try {
            SharedPreferences journal = files.replacementJournal();
            String key = ImportIds.hash(preferences.getLibraryRoot() + "\n" + uri);
            String value = journal.getString(key, null);
            if (value == null) return;
            JSONObject record = new JSONObject(value).put("linked", true);
            if (!journal.edit().putString(key, record.toString()).commit()) {
                throw new IOException("Unable to record repaired playlist linkage.");
            }
        } catch (JSONException exception) {
            throw new IOException("Unable to record repaired playlist linkage.", exception);
        }
    }

    private boolean relinkCatalog(String oldUri, String newUri) throws IOException {
        LibraryFiles files = new LibraryFiles(context, preferences.getLibraryRoot());
        boolean sqlite = preferences.getBackend() == CatalogStores.Backend.SQLITE;
        if (sqlite) {
            DriveCatalogRefresh.Outcome refresh = refreshCatalog.refresh();
            if (refresh == DriveCatalogRefresh.Outcome.SKIPPED_ACTIVE_IMPORTS
                    || refresh == DriveCatalogRefresh.Outcome.INVALID_DRIVE_CATALOG
                    || refresh == DriveCatalogRefresh.Outcome.CONFLICTING_CATALOGS) return false;
        }
        boolean relinked = false;
        try (CatalogStore store = CatalogStores.open(
                context, preferences.getLibraryRoot(), preferences.getBackend(), files)) {
            for (CatalogPlaylist playlist : store.playlists()) {
                if (oldUri.equals(playlist.documentUri())) {
                    store.putPlaylist(playlist.withDocument(newUri));
                    relinked = true;
                }
            }
            if (sqlite && relinked) CatalogStores.exportPortable(store, files);
        }
        return true;
    }

    private DocumentFile findChild(DocumentFile directory, String name) {
        return LibraryFiles.findChildIgnoreCase(context.getContentResolver(), directory, name);
    }
}
