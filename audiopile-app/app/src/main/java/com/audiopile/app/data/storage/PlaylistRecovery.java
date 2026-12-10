package com.audiopile.app.data.storage;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.documentfile.provider.DocumentFile;

import com.audiopile.app.importing.ImportIds;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Recovers staged local playlist replacements and records their new document URI aliases. */
final class PlaylistRecovery {
    private static final String BACKUP_PREFIX = ".audiopile-previous-";
    private final Context context;
    private final LibraryPreferences preferences;

    PlaylistRecovery(Context context, LibraryPreferences preferences) {
        this.context = context;
        this.preferences = preferences;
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

    /** Follow every rewrite of a captured document, without resolving by a potentially reused name. */
    static String resolveAlias(String uri, Map<String, String> aliases) throws StorageException {
        java.util.Set<String> visited = new java.util.HashSet<>();
        while (aliases.containsKey(uri) && !uri.equals(aliases.get(uri))) {
            if (!visited.add(uri)) throw new StorageException("The playlist recovery links are inconsistent.");
            uri = aliases.get(uri);
        }
        return uri;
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
                if (!updatedUri.isEmpty()) {
                    // A finalized replacement is an identity link, never a same-name lookup.
                    recovered.put(oldUri, updatedUri);
                    if (!record.optBoolean("linked")) markLinked(files, oldUri);
                    continue;
                }
                DocumentFile restored = findChild(directory, record.getString("name"));
                if (restored == null) continue;
                String updated = restored.getUri().toString();
                recovered.put(oldUri, updated);
                if (updatedUri.isEmpty()) files.recordPlaylistReplacement(entry.getKey(), oldUri, updated);
                if (!record.optBoolean("linked")) markLinked(files, oldUri);
            }
            return recovered;
        } catch (IOException | SecurityException | JSONException exception) {
            throw new StorageException("Unable to recover an interrupted playlist update.", exception);
        }
    }

    /** Complete the local URI journal without mutating any remote catalog or initiating a sync. */
    void afterWrite(LibraryFiles files, String oldUri) {
        try {
            markLinked(files, oldUri);
        } catch (IOException | SecurityException deferred) {
            android.util.Log.w("Audiopile", "Playlist link repair deferred: " + deferred.getClass().getSimpleName());
        }

    }

    /** Read finalized identity links locally; never recover by a possibly reused playlist name. */
    Map<String, String> aliases(String root) throws StorageException {
        Map<String, String> aliases = new HashMap<>();
        if (root == null || root.isEmpty()) return aliases;
        try {
            var journal = context.getSharedPreferences("playlist_replacements", Context.MODE_PRIVATE);
            for (Object value : journal.getAll().values()) {
                if (!(value instanceof String text)) continue;
                JSONObject record = new JSONObject(text);
                if (!root.equals(record.optString("root"))) continue;
                String updated = record.optString("updated");
                if (!updated.isEmpty()) aliases.put(record.getString("uri"), updated);
            }
            return aliases;
        } catch (JSONException invalid) {
            throw new StorageException("Unable to read playlist identity links.", invalid);
        }
    }

    void forgetAliases(String uri) throws StorageException {
        SharedPreferences journal = context.getSharedPreferences("playlist_replacements", Context.MODE_PRIVATE);
        SharedPreferences.Editor edit = journal.edit();
        try {
            Map<String, String> aliases = new HashMap<>();
            Map<String, String> journalKeys = new HashMap<>();
            for (Map.Entry<String, ?> entry : journal.getAll().entrySet()) {
                if (!(entry.getValue() instanceof String value)) continue;
                JSONObject record = new JSONObject(value);
                if (!preferences.getLibraryRoot().toString().equals(record.optString("root"))) continue;
                String original = record.optString("uri");
                journalKeys.put(original, entry.getKey());
                String updated = record.optString("updated");
                if (!updated.isEmpty()) aliases.put(original, updated);
            }
            for (String original : journalKeys.keySet()) {
                if (uri.equals(resolveAlias(original, aliases))) edit.remove(journalKeys.get(original));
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

    private DocumentFile findChild(DocumentFile directory, String name) {
        return LibraryFiles.findChildIgnoreCase(context.getContentResolver(), directory, name);
    }
}
