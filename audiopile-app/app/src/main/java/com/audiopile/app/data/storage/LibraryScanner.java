package com.audiopile.app.data.storage;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.media.MediaMetadataRetriever;

import androidx.documentfile.provider.DocumentFile;

import com.audiopile.app.data.model.LibraryTrack;
import com.audiopile.core.metadata.AudioMetadata;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Reconciles the selected Music tree with the persistent, metadata-aware library index. */
final class LibraryScanner {
    private static final Set<String> AUDIO_EXTENSIONS = Set.of(
            "mp3", "m4a", "webm", "aac", "flac", "wav", "ogg", "opus", "wma", "alac", "ape", "dsf");

    private final ContentResolver resolver;
    private final Context context;
    private final LibraryIndexStore index;
    /** Held for a whole scan, so only another scan waits for it. */
    private final Object scanLock = new Object();
    /** Held only around index updates, so deleting a song never waits for a scan. */
    private final Object indexLock = new Object();
    private final Set<String> deletedDuringScan = new HashSet<>();

    LibraryScanner(Context context) {
        this.context = context.getApplicationContext();
        resolver = context.getContentResolver();
        index = new LibraryIndexStore(context);
    }

    List<LibraryTrack> cachedTracks(Uri root) throws StorageException {
        return root == null ? List.of() : index.tracks(root.toString());
    }

    /**
     * Drops a deleted song from the index. Does not wait for a running scan, which may already have listed the
     * file; the scan leaves out every path recorded here.
     */
    void forget(Uri root, String playlistPath) throws StorageException {
        if (root == null) return;
        synchronized (indexLock) {
            deletedDuringScan.add(deletionKey(root, playlistPath));
            index.remove(root.toString(), playlistPath);
        }
    }

    private static String deletionKey(Uri root, String playlistPath) { return root + "\n" + playlistPath; }

    /** Looks up the cover art version of one indexed song without reading storage; "" when it is not indexed. */
    String coverArtVersion(String root, String playlistPath) throws StorageException {
        return index.coverArtVersion(root, playlistPath);
    }

    long generation(Uri root) throws StorageException {
        return root == null ? 0 : index.generation(root.toString());
    }

    /**
     * Reuse unchanged indexed tags and read audio metadata only for new or modified files. One scan runs at a time.
     * An unreadable Music folder fails the scan; an unreadable subfolder keeps its previously indexed songs.
     */
    List<LibraryTrack> scan(Uri root, DocumentFile musicDirectory) throws StorageException {
        synchronized (scanLock) {
            Map<String, LibraryIndexStore.Entry> previous;
            synchronized (indexLock) {
                deletedDuringScan.clear();
                previous = index.entries(root.toString());
            }
            Map<String, LibraryIndexStore.Entry> current = readMusic(musicDirectory, previous);
            synchronized (indexLock) {
                current.keySet().removeIf(path -> deletedDuringScan.contains(deletionKey(root, path)));
                index.reconcile(root.toString(), previous, current);
            }
            List<LibraryTrack> tracks = new ArrayList<>();
            for (LibraryIndexStore.Entry entry : current.values()) tracks.add(entry.track());
            tracks.sort(Comparator.comparing(LibraryTrack::getLibraryPath, String.CASE_INSENSITIVE_ORDER));
            return tracks;
        }
    }

    /** Lists Music and its subfolders, one query per folder, keeping the indexed entry of every unchanged song. */
    private Map<String, LibraryIndexStore.Entry> readMusic(DocumentFile musicDirectory,
            Map<String, LibraryIndexStore.Entry> previous) throws StorageException {
        Map<String, LibraryIndexStore.Entry> current = new HashMap<>();
        String musicPath = "../" + musicDirectory.getName() + "/";
        Deque<Folder> pending = new ArrayDeque<>();
        pending.add(new Folder(musicDirectory.getUri(), ""));
        Set<Uri> visited = new HashSet<>();
        while (!pending.isEmpty()) {
            Folder folder = pending.removeFirst();
            if (!visited.add(folder.uri())) continue;
            List<FolderListing.Item> children;
            try {
                children = FolderListing.read(resolver, folder.uri());
            } catch (IOException unreadable) {
                if (folder.path().isEmpty()) {
                    throw new StorageException("The music folder cannot be read.", unreadable);
                }
                previous.forEach((path, entry) -> {
                    if (path.startsWith(musicPath + folder.path())) current.putIfAbsent(path, entry);
                });
                continue;
            }
            for (FolderListing.Item child : children) {
                if (child.name().isBlank() || child.name().startsWith(".audiopile-")) continue;
                String libraryPath = folder.path() + child.name();
                if (child.isFolder()) {
                    pending.addLast(new Folder(child.uri(), libraryPath + "/"));
                } else if (child.isFile() && isAudioFile(child.name())) {
                    String playlistPath = musicPath + libraryPath;
                    LibraryIndexStore.Entry old = previous.get(playlistPath);
                    current.put(playlistPath, isUnchanged(old, child) ? old
                            : indexEntry(child, libraryPath, playlistPath));
                }
            }
        }
        return current;
    }

    /** Tells whether an indexed song can keep its tags: same size and modified time, read by the current tag version. */
    private static boolean isUnchanged(LibraryIndexStore.Entry old, FolderListing.Item file) {
        return old != null && old.tagsVersion() == LibraryIndexStore.TAGS_VERSION
                && old.size() == file.size() && old.modified() == file.modified()
                && (file.size() > 0 || file.modified() > 0);
    }

    /** Reads the tags of a new or changed song and builds its index entry, falling back to the file name as title. */
    private LibraryIndexStore.Entry indexEntry(FolderListing.Item file, String libraryPath, String playlistPath) {
        AudioMetadata.Tags tags = readTags(file.uri(), file.name());
        MediaTags media = readMediaTags(file.uri());
        String title = prefer(tags.title(), media.title());
        String artist = prefer(tags.artist(), media.artist());
        String album = prefer(tags.album(), media.album());
        if (title.isBlank()) title = displayName(file.name());
        String label = artist.isBlank() ? title : artist + " - " + title;
        return new LibraryIndexStore.Entry(new LibraryTrack(
                playlistPath, label, "Music/" + libraryPath, title, artist, album,
                prefer(media.albumArtist(), tags.albumArtist()), prefer(media.genre(), tags.genre()), file.size(), file.modified()),
                file.size(), file.modified());
    }

    private record MediaTags(String title, String artist, String album, String albumArtist, String genre) {
        private static final MediaTags EMPTY = new MediaTags("", "", "", "", "");
    }

    /** Read grouping tags through Android's container support on the scanner worker.
     * Unsupported or unreadable media keeps the existing portable-tag/filename fallback.
     */
    private MediaTags readMediaTags(Uri file) {
        MediaMetadataRetriever reader = new MediaMetadataRetriever();
        try {
            reader.setDataSource(context, file);
            return new MediaTags(text(reader, MediaMetadataRetriever.METADATA_KEY_TITLE),
                    text(reader, MediaMetadataRetriever.METADATA_KEY_ARTIST),
                    text(reader, MediaMetadataRetriever.METADATA_KEY_ALBUM),
                    text(reader, MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST),
                    text(reader, MediaMetadataRetriever.METADATA_KEY_GENRE));
        } catch (RuntimeException unreadable) {
            return MediaTags.EMPTY;
        } finally {
            try { reader.release(); } catch (IOException | RuntimeException ignored) {}
        }
    }

    private static String text(MediaMetadataRetriever reader, int key) {
        String value = reader.extractMetadata(key);
        return value == null ? "" : value.strip();
    }

    private static String prefer(String primary, String fallback) {
        return primary.isBlank() ? fallback : primary;
    }

    /** Read available audio tags, falling back to filename-based display for unreadable media. */
    AudioMetadata.Tags readTags(Uri file, String name) {
        try (InputStream input = resolver.openInputStream(file)) {
            if (input != null) return AudioMetadata.read(input, name);
        } catch (IOException | SecurityException ignored) {
            // Unreadable/untagged media retains its filename label and playlist path.
        }
        return AudioMetadata.EMPTY;
    }

    private static boolean isAudioFile(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 && AUDIO_EXTENSIONS.contains(name.substring(dot + 1).toLowerCase(Locale.ROOT));
    }

    private static String displayName(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }

    /** A folder still to list. Its path is relative to Music and ends with a slash, or is empty for Music. */
    private record Folder(Uri uri, String path) {}
}
