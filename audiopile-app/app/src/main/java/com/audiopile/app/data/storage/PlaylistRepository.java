package com.audiopile.app.data.storage;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;

import androidx.annotation.Nullable;
import androidx.documentfile.provider.DocumentFile;

import com.audiopile.app.data.model.LibraryTrack;
import com.audiopile.app.data.model.PlaylistDocument;
import com.audiopile.app.data.model.PlaylistEntry;
import com.audiopile.app.data.model.PlaylistSummary;
import com.audiopile.app.importing.audio.AudioMetadata;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * File-backed playlist data source. M3U/M3U8 documents are always authoritative: this class
 * does not persist playlist membership, ordering, or mutations anywhere else.
 */
public final class PlaylistRepository {
    public record AudioLocation(Uri audioUri, Uri folderUri, String mimeType) {}
    private static final Set<String> AUDIO_EXTENSIONS = Set.of(
            "mp3", "m4a", "webm", "aac", "flac", "wav", "ogg", "opus", "wma", "alac", "ape", "dsf");

    private final Context appContext;
    private final ContentResolver contentResolver;
    private final LibraryPreferences preferences;
    private final M3uCodec codec;

    public PlaylistRepository(Context context, LibraryPreferences preferences) {
        this.appContext = context.getApplicationContext();
        this.contentResolver = appContext.getContentResolver();
        this.preferences = preferences;
        this.codec = new M3uCodec();
    }

    public void setLibraryRoot(Uri uri) {
        preferences.setLibraryRoot(uri);
    }

    public boolean isConfigured() {
        return preferences.getLibraryRoot() != null;
    }

    public String getLibraryDisplayName() {
        Uri uri = preferences.getLibraryRoot();
        if (uri == null) {
            return "";
        }
        DocumentFile root = DocumentFile.fromTreeUri(appContext, uri);
        return root != null && root.getName() != null ? root.getName() : "Audiopile directory";
    }

    public synchronized List<PlaylistSummary> loadPlaylistSummaries() throws StorageException {
        DocumentFile playlistsDirectory = requireChildDirectory("Playlists", true);
        List<PlaylistSummary> playlists = new ArrayList<>();
        for (DocumentFile file : safeListFiles(playlistsDirectory)) {
            if (!file.isFile() || !isPlaylistFile(file.getName())) {
                continue;
            }
            PlaylistDocument playlist = readPlaylist(file);
            playlists.add(new PlaylistSummary(
                    playlist.getName(),
                    safeName(file),
                    playlist.getDocumentUri(),
                    playlist.getEntries().size(),
                    file.lastModified()));
        }
        playlists.sort(Comparator.comparing(PlaylistSummary::getFileName, String.CASE_INSENSITIVE_ORDER));
        return playlists;
    }

    public synchronized PlaylistDocument loadPlaylist(String documentUri) throws StorageException {
        DocumentFile file = DocumentFile.fromSingleUri(appContext, Uri.parse(documentUri));
        if (file == null || !file.exists() || !file.canRead()) {
            throw new StorageException("The playlist file is unavailable or cannot be read.");
        }
        PlaylistDocument playlist = readPlaylist(file);
        List<PlaylistEntry> entries = new ArrayList<>();
        for (PlaylistEntry entry : playlist.getEntries()) {
            PlaylistEntry metadata = entry.hasMetadata() ? entry : entryWithTags(entry.getPath());
            entries.add(new PlaylistEntry(metadata.getPath(), metadata.getTitle(), metadata.getArtist(),
                    entry.getDurationSeconds(), entry.getImportKey()));
        }
        return new PlaylistDocument(playlist.getName(), playlist.getDocumentUri(), entries);
    }

    /** Delete only a selected M3U document inside the configured Playlists directory.
     * Membership paths are never followed, so associated audio remains untouched.
     */
    public synchronized void deletePlaylist(String documentUri) throws StorageException {
        try {
            DocumentFile directory = requireChildDirectory("Playlists", false);
            for (DocumentFile file : safeListFiles(directory)) {
                if (file.getUri().toString().equals(documentUri)
                        && file.isFile() && isPlaylistFile(file.getName())) {
                    if (!file.delete()) throw new StorageException("Unable to delete the playlist file.");
                    return;
                }
            }
            throw new StorageException("The playlist file is no longer available. Refresh and try again.");
        } catch (SecurityException exception) {
            throw new StorageException("Audiopile no longer has access to this playlist.", exception);
        }
    }

    public List<LibraryTrack> loadLibraryTracks() throws StorageException {
        DocumentFile musicDirectory = requireChildDirectory("Music", false);
        List<LibraryTrack> tracks = new ArrayList<>();
        Deque<DirectoryNode> pending = new ArrayDeque<>();
        pending.add(new DirectoryNode(musicDirectory, ""));
        Set<String> visitedUris = new HashSet<>();

        while (!pending.isEmpty()) {
            DirectoryNode node = pending.removeFirst();
            if (!visitedUris.add(node.directory.getUri().toString())) {
                continue;
            }
            for (DocumentFile child : safeListFiles(node.directory)) {
                String name = child.getName();
                if (name == null || name.isBlank()) {
                    continue;
                }
                String libraryPath = node.relativePath.isEmpty()
                        ? name
                        : node.relativePath + "/" + name;
                if (child.isDirectory()) {
                    pending.addLast(new DirectoryNode(child, libraryPath));
                } else if (child.isFile() && isAudioFile(name)) {
                    String playlistPath = "../" + musicDirectory.getName() + "/" + libraryPath;
                    AudioMetadata.Tags tags = readTags(child);
                    String label = tags.title().isBlank() ? displayName(name)
                            : tags.artist().isBlank() ? tags.title() : tags.artist() + " - " + tags.title();
                    tracks.add(new LibraryTrack(
                            playlistPath,
                            label,
                            "Music/" + libraryPath));
                }
            }
        }
        tracks.sort(Comparator.comparing(LibraryTrack::getLibraryPath, String.CASE_INSENSITIVE_ORDER));
        return tracks;
    }

    public synchronized PlaylistDocument addTracks(String documentUri, List<String> paths) throws StorageException {
        PlaylistDocument current = loadPlaylist(documentUri);
        List<PlaylistEntry> updated = new ArrayList<>(current.getEntries());
        Set<String> existingPaths = new LinkedHashSet<>();
        for (PlaylistEntry entry : updated) {
            existingPaths.add(normalizePath(entry.getPath()));
        }
        for (String path : paths) {
            if (existingPaths.add(normalizePath(path))) {
                updated.add(entryWithTags(path));
            }
        }
        writePlaylist(documentUri, updated);
        return new PlaylistDocument(current.getName(), documentUri, updated);
    }

    public synchronized PlaylistDocument removeTrack(String documentUri, int index, String expectedPath)
            throws StorageException {
        PlaylistDocument current = loadPlaylist(documentUri);
        List<PlaylistEntry> updated = new ArrayList<>(current.getEntries());
        if (index < 0
                || index >= updated.size()
                || !normalizePath(updated.get(index).getPath()).equals(normalizePath(expectedPath))) {
            throw new StorageException("The playlist changed outside Audiopile. Sync and try again.");
        }
        updated.remove(index);
        writePlaylist(documentUri, updated);
        return new PlaylistDocument(current.getName(), documentUri, updated);
    }

    public synchronized PlaylistDocument reorderTracks(String documentUri, List<PlaylistEntry> orderedEntries)
            throws StorageException {
        PlaylistDocument current = loadPlaylist(documentUri);
        if (!sameMembership(current.getEntries(), orderedEntries)) {
            throw new StorageException("The playlist changed while it was being reordered. Sync and try again.");
        }
        List<PlaylistEntry> snapshot = List.copyOf(orderedEntries);
        writePlaylist(documentUri, snapshot);
        return new PlaylistDocument(current.getName(), documentUri, snapshot);
    }

    private PlaylistDocument readPlaylist(DocumentFile file) throws StorageException {
        try (InputStream input = contentResolver.openInputStream(file.getUri())) {
            if (input == null) {
                throw new StorageException("The playlist provider did not return readable content.");
            }

            List<PlaylistEntry> entries = codec.read(
                    new InputStreamReader(input, StandardCharsets.UTF_8));
            return new PlaylistDocument(
                    removePlaylistExtension(file.getName()),
                    file.getUri().toString(),
                    entries);
        } catch (IOException | SecurityException exception) {
            throw new StorageException("Unable to read playlist " + safeName(file) + '.', exception);
        }
    }

    /** Resolve an audio file and its actual containing SAF directory inside the granted Music tree.
     * Share and folder intents use these content URIs rather than exposing filesystem paths.
     */
    public AudioLocation resolveAudio(String path) throws StorageException {
        try {
            DocumentFile file = musicFile(path);
            DocumentFile parent = file.getParentFile();
            if (parent == null) throw new StorageException("The containing music folder is unavailable.");
            String mime = file.getType();
            return new AudioLocation(file.getUri(), parent.getUri(),
                    mime != null && mime.startsWith("audio/") ? mime : "audio/*");
        } catch (SecurityException exception) {
            throw new StorageException("Audiopile no longer has access to this audio file.", exception);
        }
    }

    static List<String> musicSegments(String path) throws StorageException {
        String normalized = path.replace('\\', '/');
        if (!normalized.regionMatches(true, 0, "../Music/", 0, "../Music/".length())) {
            throw new StorageException("The audio file must be inside the library Music folder.");
        }
        List<String> parts = List.of(normalized.substring("../Music/".length()).split("/", -1));
        if (parts.stream().anyMatch(part -> part.isBlank() || part.equals(".") || part.equals(".."))) {
            throw new StorageException("The audio path is invalid.");
        }
        return parts;
    }

    private DocumentFile musicFile(String path) throws StorageException {
        List<String> parts = musicSegments(path);
        DocumentFile file = requireChildDirectory("Music", false);
        for (String part : parts) {
            file = findChildIgnoreCase(file, part);
            if (file == null) throw new StorageException("The audio file is unavailable.");
        }
        if (!file.isFile() || !file.canRead()) throw new StorageException("The audio file cannot be read.");
        return file;
    }

    private PlaylistEntry entryWithTags(String path) {
        try {
            DocumentFile file = musicFile(path);
            AudioMetadata.Tags tags = readTags(file);
            return new PlaylistEntry(path, tags.title(), tags.artist(), -1);
        } catch (StorageException | SecurityException exception) {
            return PlaylistEntry.fromPath(path);
        }
    }

    private AudioMetadata.Tags readTags(DocumentFile file) {
        String name = file.getName();
        if (name != null) {
            try (InputStream input = contentResolver.openInputStream(file.getUri())) {
                if (input != null) return AudioMetadata.read(input, name);
            } catch (IOException | SecurityException ignored) {
                // Unreadable/untagged media retains its filename label and playlist path.
            }
        }
        return AudioMetadata.EMPTY;
    }

    private void writePlaylist(String documentUri, List<PlaylistEntry> entries) throws StorageException {
        Uri uri = Uri.parse(documentUri);
        byte[] bytes = serialize(entries);
        try (OutputStream output = contentResolver.openOutputStream(uri, "rwt")) {
            if (output == null) {
                throw new StorageException("The playlist provider did not return writable content.");
            }
            output.write(bytes);
            output.flush();
        } catch (IOException | SecurityException exception) {
            throw new StorageException("Unable to update the playlist file.", exception);
        }
    }

    private byte[] serialize(List<PlaylistEntry> entries) throws StorageException {
        try (ByteArrayOutputStream output = new ByteArrayOutputStream();
             OutputStreamWriter writer = new OutputStreamWriter(output, StandardCharsets.UTF_8)) {
            codec.write(writer, entries);
            return output.toByteArray();
        } catch (IOException exception) {
            throw new StorageException("Unable to prepare the playlist update.", exception);
        }
    }

    private DocumentFile requireRoot() throws StorageException {
        Uri rootUri = preferences.getLibraryRoot();
        if (rootUri == null) {
            throw new StorageException("Choose an Audiopile directory first.");
        }
        DocumentFile root = DocumentFile.fromTreeUri(appContext, rootUri);
        if (root == null || !root.exists() || !root.canRead()) {
            throw new StorageException("Audiopile no longer has access to the configured directory.");
        }
        return root;
    }

    private DocumentFile requireChildDirectory(String name, boolean createIfMissing)
            throws StorageException {
        DocumentFile root = requireRoot();
        DocumentFile directory = findChildIgnoreCase(root, name);
        if (directory == null && createIfMissing && root.canWrite()) {
            directory = root.createDirectory(name);
        }
        if (directory == null || !directory.isDirectory() || !directory.canRead()) {
            throw new StorageException("The configured directory does not contain a readable " + name + " folder.");
        }
        return directory;
    }

    @Nullable
    private static DocumentFile findChildIgnoreCase(DocumentFile parent, String name) {
        for (DocumentFile child : safeListFiles(parent)) {
            if (child.getName() != null && child.getName().equalsIgnoreCase(name)) {
                return child;
            }
        }
        return null;
    }

    private static DocumentFile[] safeListFiles(DocumentFile directory) {
        try {
            return directory.listFiles();
        } catch (SecurityException exception) {
            return new DocumentFile[0];
        }
    }

    private static boolean isPlaylistFile(@Nullable String name) {
        if (name == null) {
            return false;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".m3u") || lower.endsWith(".m3u8");
    }

    private static boolean isAudioFile(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 && AUDIO_EXTENSIONS.contains(name.substring(dot + 1).toLowerCase(Locale.ROOT));
    }

    private static String removePlaylistExtension(@Nullable String name) {
        if (name == null || name.isBlank()) {
            return "Untitled playlist";
        }
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".m3u8")) {
            return name.substring(0, name.length() - 5);
        }
        if (lower.endsWith(".m3u")) {
            return name.substring(0, name.length() - 4);
        }
        return name;
    }

    private static String displayName(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }

    private static String normalizePath(String path) {
        return path.replace('\\', '/').trim().toLowerCase(Locale.ROOT);
    }

    private static boolean sameMembership(List<PlaylistEntry> current, List<PlaylistEntry> proposed) {
        if (current.size() != proposed.size()) {
            return false;
        }
        List<String> currentPaths = new ArrayList<>();
        List<String> proposedPaths = new ArrayList<>();
        for (PlaylistEntry entry : current) {
            currentPaths.add(normalizePath(entry.getPath()));
        }
        for (PlaylistEntry entry : proposed) {
            proposedPaths.add(normalizePath(entry.getPath()));
        }
        currentPaths.sort(String::compareTo);
        proposedPaths.sort(String::compareTo);
        return currentPaths.equals(proposedPaths);
    }

    private static String safeName(DocumentFile file) {
        return file.getName() == null ? "file" : file.getName();
    }

    private static final class DirectoryNode {
        private final DocumentFile directory;
        private final String relativePath;

        private DirectoryNode(DocumentFile directory, String relativePath) {
            this.directory = directory;
            this.relativePath = relativePath;
        }
    }
}
