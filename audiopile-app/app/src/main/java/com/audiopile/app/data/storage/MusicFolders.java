package com.audiopile.app.data.storage;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract.Document;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Finds audio files under Music by path, remembering each folder's listing.
 * Playback and cover art look up one song at a time, so without this each lookup lists the whole folder again.
 * Safe to call from several threads.
 */
final class MusicFolders {
    /** One audio file with the folder that holds it, as the provider named them. */
    record Audio(Uri uri, Uri folder, String name, String mime) {}

    /** Opens the Music folder of a library, or explains why it is unavailable. */
    interface IMusicRoot {
        Uri open(Uri libraryRoot) throws StorageException;
    }

    private record FolderKey(Uri libraryRoot, String path) {}

    private record Folder(Uri uri, Map<String, FolderListing.Item> children) {}

    private final ContentResolver resolver;
    private final IMusicRoot music;
    private final Map<FolderKey, Folder> folders = new ConcurrentHashMap<>();

    /** Uses the given way to open a library's Music folder; nothing is listed until the first lookup. */
    MusicFolders(ContentResolver resolver, IMusicRoot music) {
        this.resolver = resolver;
        this.music = music;
    }

    /**
     * Resolves path segments below Music, ignoring case.
     * A remembered result is checked with one query; if it is stale or missing, the folders are listed again.
     */
    Audio find(Uri libraryRoot, List<String> segments) throws StorageException {
        if (folders.containsKey(new FolderKey(libraryRoot, ""))) {
            Audio known = lookup(libraryRoot, segments);
            if (known != null && stillExists(known)) return known;
            folders.keySet().removeIf(key -> key.libraryRoot().equals(libraryRoot));
        }
        Audio found = lookup(libraryRoot, segments);
        if (found == null) throw new StorageException("The audio file is unavailable.");
        return found;
    }

    /** Walks the segments through remembered listings, listing a folder on first use; null when a part is missing. */
    private Audio lookup(Uri libraryRoot, List<String> segments) throws StorageException {
        Folder folder = folder(new FolderKey(libraryRoot, ""), null);
        StringBuilder path = new StringBuilder();
        for (String segment : segments.subList(0, segments.size() - 1)) {
            FolderListing.Item child = folder.children().get(key(segment));
            if (child == null || !child.isFolder()) return null;
            path.append('/').append(key(segment));
            folder = folder(new FolderKey(libraryRoot, path.toString()), child.uri());
        }
        FolderListing.Item file = folder.children().get(key(segments.get(segments.size() - 1)));
        return file == null || !file.isFile() ? null
                : new Audio(file.uri(), folder.uri(), file.name(), file.mime());
    }

    /** Returns the remembered folder or lists it; a null URI means the Music folder itself. */
    private Folder folder(FolderKey key, Uri uri) throws StorageException {
        Folder known = folders.get(key);
        if (known != null) return known;
        Uri location = uri == null ? music.open(key.libraryRoot()) : uri;
        Map<String, FolderListing.Item> children = new HashMap<>();
        try {
            for (FolderListing.Item item : FolderListing.read(resolver, location)) {
                children.putIfAbsent(key(item.name()), item);
            }
        } catch (IOException failure) {
            throw new StorageException("The music folder cannot be read.", failure);
        }
        Folder listed = new Folder(location, children);
        folders.put(key, listed);
        return listed;
    }

    /** Asks the provider for the file's current name; false when it was removed, renamed or cannot be queried. */
    private boolean stillExists(Audio audio) {
        try (Cursor cursor = resolver.query(audio.uri(),
                new String[]{Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            return cursor != null && cursor.moveToFirst() && audio.name().equalsIgnoreCase(cursor.getString(0));
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    /** Folds a name to lower case, so lookups ignore case like the drives that hold the library. */
    private static String key(String name) { return name.toLowerCase(Locale.ROOT); }
}