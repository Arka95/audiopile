package com.audiopile.app.data.storage;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.documentfile.provider.DocumentFile;

import com.audiopile.core.model.StableIds;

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

    static void recoverNamed(String name, IBackupRecovery recovery) throws IOException {
        for (String extension : List.of(".m3u", ".m3u8")) recovery.recover(name + extension);
    }

    interface IBackupRecovery {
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

    /** The Playlists folder after recovery: replaced document URIs with their new URI, and the current files. */
    record Recovered(Map<String, String> aliases, List<FolderListing.Item> files) {
        /** Returns the playlist files in provider order. */
        List<FolderListing.Item> playlists() {
            return files.stream()
                    .filter(file -> file.isFile() && LibraryFiles.isPlaylistFile(file.name())).toList();
        }

        /** Returns the playlist file with this document URI, or null. */
        FolderListing.Item playlist(String uri) {
            for (FolderListing.Item file : playlists()) if (file.uri().toString().equals(uri)) return file;
            return null;
        }
    }

    /**
     * Restore interrupted files and revisit deferred links when the playlist list is read.
     * Normally this is one folder listing; the files are only touched when an update was interrupted.
     */
    Recovered recoverAll(DocumentFile directory) throws StorageException {
        Map<String, String> aliases = new HashMap<>();
        try {
            List<FolderListing.Item> files = FolderListing.read(context.getContentResolver(), directory.getUri());
            List<FolderListing.Item> backups = files.stream().filter(file -> file.name().startsWith(BACKUP_PREFIX)
                    && LibraryFiles.isPlaylistFile(file.name())).toList();
            if (!backups.isEmpty()) {
                LibraryFiles library = new LibraryFiles(context, preferences.getLibraryRoot());
                for (FolderListing.Item backup : backups) library.recoverPrevious(directory, originalName(backup));
                files = FolderListing.read(context.getContentResolver(), directory.getUri());
                for (FolderListing.Item backup : backups) {
                    FolderListing.Item restored = named(files, originalName(backup));
                    if (restored != null) aliases.put(backup.uri().toString(), restored.uri().toString());
                }
            }
            linkReplacements(files, aliases);
            return new Recovered(aliases, files);
        } catch (IOException | SecurityException | JSONException exception) {
            throw new StorageException("Unable to recover an interrupted playlist update.", exception);
        }
    }

    /** Collects this library's replacement links, finishing the ones an interrupted update left open. */
    private void linkReplacements(List<FolderListing.Item> files, Map<String, String> aliases)
            throws IOException, JSONException {
        for (Map.Entry<String, ?> entry : journal().getAll().entrySet()) {
            if (!(entry.getValue() instanceof String value)) continue;
            JSONObject record = new JSONObject(value);
            if (!preferences.getLibraryRoot().toString().equals(record.getString("root"))) continue;
            String oldUri = record.getString("uri");
            String updated = record.optString("updated");
            // A finalized replacement is an identity link, never a same-name lookup.
            if (updated.isEmpty()) {
                FolderListing.Item restored = named(files, record.getString("name"));
                if (restored == null) continue;
                updated = restored.uri().toString();
                new LibraryFiles(context, preferences.getLibraryRoot())
                        .recordPlaylistReplacement(entry.getKey(), oldUri, updated);
            }
            aliases.put(oldUri, updated);
            if (!record.optBoolean("linked")) markLinked(oldUri);
        }
    }

    /** Returns the playlist file name that a backup was made from. */
    private static String originalName(FolderListing.Item backup) {
        return backup.name().substring(BACKUP_PREFIX.length());
    }

    /** Finds a listed file by name, ignoring case; null when it is absent. */
    private static FolderListing.Item named(List<FolderListing.Item> files, String name) {
        for (FolderListing.Item file : files) if (file.name().equalsIgnoreCase(name)) return file;
        return null;
    }

    /** Complete the local URI journal without mutating any remote Store or initiating a sync. */
    void afterWrite(String oldUri) {
        try {
            markLinked(oldUri);
        } catch (IOException | SecurityException deferred) {
            android.util.Log.w("Audiopile", "Playlist link repair deferred: " + deferred.getClass().getSimpleName());
        }

    }

    /** Read finalized identity links locally; never recover by a possibly reused playlist name. */
    Map<String, String> aliases(String root) throws StorageException {
        Map<String, String> aliases = new HashMap<>();
        if (root == null || root.isEmpty()) return aliases;
        try {
            for (Object value : journal().getAll().values()) {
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
        SharedPreferences journal = journal();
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

    /** Marks the journal record of a replaced playlist as linked, so later reads skip it; no record means nothing to do. */
    private void markLinked(String uri) throws IOException {
        try {
            SharedPreferences journal = journal();
            String key = StableIds.hash(preferences.getLibraryRoot() + "\n" + uri);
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

    /** Opens the saved links from replaced playlist documents to their new ones. */
    private SharedPreferences journal() {
        return context.getSharedPreferences("playlist_replacements", Context.MODE_PRIVATE);
    }
}
