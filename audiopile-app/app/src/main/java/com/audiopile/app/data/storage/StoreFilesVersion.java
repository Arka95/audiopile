package com.audiopile.app.data.storage;

import android.content.Context;
import android.net.Uri;

import androidx.documentfile.provider.DocumentFile;

import com.audiopile.core.library.SafeTextReplacement;
import com.audiopile.core.store.CsvPlaylistStore;

import java.io.IOException;
import java.util.List;
import java.util.Set;

/**
 * Identifies the current content of the Store's two CSV files from their document id, size and modified time.
 * Reading it costs two folder listings, while opening the Store reads and parses both files.
 */
public final class StoreFilesVersion {
    private static final Set<String> FILES = Set.of(CsvPlaylistStore.PLAYLIST_FILE, CsvPlaylistStore.TRACK_FILE);

    private StoreFilesVersion() {}

    /**
     * Lists the library's {@code data} folder and returns its CSV version. Returns "" when there is no folder yet or
     * {@link #of} cannot identify the content. Blocks on provider I/O.
     */
    public static String read(Context context, Uri root) throws IOException {
        DocumentFile library = DocumentFile.fromTreeUri(context, root);
        if (library == null) return "";
        for (FolderListing.Item child : FolderListing.read(context.getContentResolver(), library.getUri())) {
            if (child.isFolder() && child.name().equalsIgnoreCase("data")) {
                return of(child.uri().toString(),
                        FolderListing.read(context.getContentResolver(), child.uri()), System.currentTimeMillis());
            }
        }
        return "";
    }

    /**
     * Builds the version text from a listing of the {@code data} folder read at {@code now}. Returns "" when a file
     * was modified too recently to be told apart from a later write, or when a backup of an interrupted write waits
     * for recovery, which only opening the Store performs.
     */
    static String of(String folder, List<FolderListing.Item> items, long now) {
        StringBuilder version = new StringBuilder(folder);
        for (FolderListing.Item item : items) {
            String name = item.name();
            if (name.startsWith(SafeTextReplacement.BACKUP)
                    && FILES.contains(name.substring(SafeTextReplacement.BACKUP.length()))) return "";
            if (!FILES.contains(name)) continue;
            if (!ParsedFileCache.isSettled(item.modified(), now)) return "";
            version.append('\n').append(item.uri()).append(' ').append(item.size()).append(' ').append(item.modified());
        }
        return version.toString();
    }
}