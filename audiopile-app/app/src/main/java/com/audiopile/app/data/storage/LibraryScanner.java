package com.audiopile.app.data.storage;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.media.MediaMetadataRetriever;

import androidx.documentfile.provider.DocumentFile;

import com.audiopile.app.data.model.LibraryTrack;
import com.audiopile.app.importing.audio.AudioMetadata;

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

    LibraryScanner(Context context) {
        this.context = context.getApplicationContext();
        resolver = context.getContentResolver();
        index = new LibraryIndexStore(context);
    }

    List<LibraryTrack> cachedTracks(Uri root) throws StorageException {
        return root == null ? List.of() : index.tracks(root.toString());
    }

    void forget(Uri root, String playlistPath) throws StorageException {
        if (root != null) index.remove(root.toString(), playlistPath);
    }

    long generation(Uri root) throws StorageException {
        return root == null ? 0 : index.generation(root.toString());
    }

    /** Reuse unchanged indexed tags and read audio metadata only for new or modified files. */
    List<LibraryTrack> scan(Uri root, DocumentFile musicDirectory) throws StorageException {
        Map<String, LibraryIndexStore.Entry> previous = index.entries(root.toString());
        Map<String, LibraryIndexStore.Entry> current = new HashMap<>();
        Deque<DirectoryNode> pending = new ArrayDeque<>();
        pending.add(new DirectoryNode(musicDirectory, ""));
        Set<String> visitedUris = new HashSet<>();

        while (!pending.isEmpty()) {
            DirectoryNode node = pending.removeFirst();
            if (!visitedUris.add(node.directory().getUri().toString())) continue;
            for (DocumentFile child : LibraryFiles.safeListFiles(node.directory())) {
                String name = child.getName();
                if (name == null || name.isBlank() || name.startsWith(".audiopile-")) continue;
                String libraryPath = node.relativePath().isEmpty()
                        ? name : node.relativePath() + "/" + name;
                if (child.isDirectory()) {
                    pending.addLast(new DirectoryNode(child, libraryPath));
                } else if (child.isFile() && isAudioFile(name)) {
                    String playlistPath = "../" + musicDirectory.getName() + "/" + libraryPath;
                    long size = child.length();
                    long modified = child.lastModified();
                    LibraryIndexStore.Entry old = previous.get(playlistPath);
                    boolean unchanged = old != null && old.tagsVersion() == LibraryIndexStore.TAGS_VERSION
                            && old.size() == size && old.modified() == modified
                            && (size > 0 || modified > 0);
                    current.put(playlistPath, unchanged ? old
                            : indexEntry(child, name, libraryPath, playlistPath, size, modified));
                }
            }
        }
        index.reconcile(root.toString(), previous, current);
        List<LibraryTrack> tracks = new ArrayList<>();
        for (LibraryIndexStore.Entry entry : current.values()) tracks.add(entry.track());
        tracks.sort(Comparator.comparing(LibraryTrack::getLibraryPath, String.CASE_INSENSITIVE_ORDER));
        return tracks;
    }

    private LibraryIndexStore.Entry indexEntry(DocumentFile file, String name, String libraryPath,
                                                String playlistPath, long size, long modified) {
        AudioMetadata.Tags tags = readTags(file);
        MediaTags media = readMediaTags(file);
        String title = prefer(tags.title(), media.title());
        String artist = prefer(tags.artist(), media.artist());
        String album = prefer(tags.album(), media.album());
        if (title.isBlank()) title = displayName(name);
        String label = artist.isBlank() ? title : artist + " - " + title;
        return new LibraryIndexStore.Entry(new LibraryTrack(
                playlistPath, label, "Music/" + libraryPath, title, artist, album,
                media.albumArtist(), media.genre(), size, modified),
                size, modified);
    }

    private record MediaTags(String title, String artist, String album, String albumArtist, String genre) {
        private static final MediaTags EMPTY = new MediaTags("", "", "", "", "");
    }

    /** Read grouping tags through Android's container support on the scanner worker.
     * Unsupported or unreadable media keeps the existing portable-tag/filename fallback.
     */
    private MediaTags readMediaTags(DocumentFile file) {
        MediaMetadataRetriever reader = new MediaMetadataRetriever();
        try {
            reader.setDataSource(context, file.getUri());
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
    AudioMetadata.Tags readTags(DocumentFile file) {
        String name = file.getName();
        if (name != null) {
            try (InputStream input = resolver.openInputStream(file.getUri())) {
                if (input != null) return AudioMetadata.read(input, name);
            } catch (IOException | SecurityException ignored) {
                // Unreadable/untagged media retains its filename label and playlist path.
            }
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

    private record DirectoryNode(DocumentFile directory, String relativePath) {}
}
