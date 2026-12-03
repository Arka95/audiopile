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
import java.util.Map;
import java.util.Set;

/**
 * File-backed playlist data source. M3U/M3U8 documents are always authoritative: this class
 * does not persist playlist membership, ordering, or mutations anywhere else.
 */
public final class PlaylistRepository {
    static record FavouriteUpdate(List<PlaylistEntry> entries, boolean favourite) {}

    public record AudioLocation(Uri audioUri, Uri folderUri, String mimeType) {}
    private static final Set<String> AUDIO_EXTENSIONS = Set.of(
            "mp3", "m4a", "webm", "aac", "flac", "wav", "ogg", "opus", "wma", "alac", "ape", "dsf");

    private final Context appContext;
    private final ContentResolver contentResolver;
    private final LibraryPreferences preferences;
    private final M3uCodec codec;
    private final LibraryIndexStore libraryIndex;

    public PlaylistRepository(Context context, LibraryPreferences preferences) {
        this.appContext = context.getApplicationContext();
        this.contentResolver = appContext.getContentResolver();
        this.preferences = preferences;
        this.codec = new M3uCodec();
        this.libraryIndex = new LibraryIndexStore(appContext);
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
        try {
            int removed = new LibraryFiles(appContext, preferences.getLibraryRoot()).removeImportDiagnostics();
            if (removed > 0) android.util.Log.i(
                    "AudiopileStorage", "Removed obsolete import metric files: " + removed);
        } catch (IOException exception) {
            throw new StorageException("Unable to remove old import diagnostic files.", exception);
        }
        DocumentFile playlistsDirectory = requireChildDirectory("Playlists", true);
        recoverPlaylists(playlistsDirectory);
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
        DocumentFile directory = requireChildDirectory("Playlists", false);
        documentUri = recoverPlaylists(directory).getOrDefault(documentUri, documentUri);
        DocumentFile file = playlistChild(directory, documentUri);
        if (file == null || !file.canRead()) {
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
            documentUri = recoverPlaylists(directory).getOrDefault(documentUri, documentUri);
            for (DocumentFile file : safeListFiles(directory)) {
                if (file.getUri().toString().equals(documentUri)
                        && file.isFile() && isPlaylistFile(file.getName())) {
                    if (!file.delete()) throw new StorageException("Unable to delete the playlist file.");
                    forgetAliases(documentUri);
                    return;
                }
            }
            throw new StorageException("The playlist file is no longer available. Refresh and try again.");
        } catch (SecurityException exception) {
            throw new StorageException("Audiopile no longer has access to this playlist.", exception);
        }
    }

    public List<LibraryTrack> getCachedLibraryTracks() throws StorageException {
        Uri root = preferences.getLibraryRoot();
        if (root == null) return List.of();
        return libraryIndex.tracks(root.toString());
    }

    public long getLibraryIndexGeneration() throws StorageException {
        Uri root = preferences.getLibraryRoot();
        return root == null ? 0 : libraryIndex.generation(root.toString());
    }

    /** Reconcile SAF files into the persistent index, re-reading tags only for changed files. */
    public synchronized List<LibraryTrack> loadLibraryTracks() throws StorageException {
        Uri root = preferences.getLibraryRoot();
        if (root == null) throw new StorageException("Choose an Audiopile directory first.");
        Map<String, LibraryIndexStore.Entry> previous = libraryIndex.entries(root.toString());
        Map<String, LibraryIndexStore.Entry> current = new java.util.HashMap<>();
        DocumentFile musicDirectory = requireChildDirectory("Music", false);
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
                if (name == null || name.isBlank() || name.startsWith(".audiopile-")) {
                    continue;
                }
                String libraryPath = node.relativePath.isEmpty()
                        ? name
                        : node.relativePath + "/" + name;
                if (child.isDirectory()) {
                    pending.addLast(new DirectoryNode(child, libraryPath));
                } else if (child.isFile() && isAudioFile(name)) {
                    String playlistPath = "../" + musicDirectory.getName() + "/" + libraryPath;
                    String indexPath = playlistPath;
                    long size = child.length();
                    long modified = child.lastModified();
                    LibraryIndexStore.Entry old = previous.get(indexPath);
                    boolean unchanged = old != null && old.size() == size && old.modified() == modified
                            && (size > 0 || modified > 0);
                    LibraryIndexStore.Entry entry;
                    if (unchanged) {
                        entry = old;
                    } else {
                        AudioMetadata.Tags tags = readTags(child);
                        String title = tags.title().isBlank() ? displayName(name) : tags.title();
                        String label = title;
                        if (!tags.artist().isBlank() && !tags.title().isBlank()) {
                            label = tags.artist() + " - " + tags.title();
                        }
                        entry = new LibraryIndexStore.Entry(new LibraryTrack(
                                playlistPath, label, "Music/" + libraryPath, title, tags.artist(), size, modified),
                                size, modified);
                    }
                    current.put(indexPath, entry);
                }
            }
        }
        libraryIndex.reconcile(root.toString(), previous, current);
        List<LibraryTrack> tracks = new ArrayList<>();
        for (LibraryIndexStore.Entry entry : current.values()) tracks.add(entry.track());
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
        String uri = writePlaylist(current.getDocumentUri(), updated);
        return new PlaylistDocument(current.getName(), uri, updated);
    }

    /** Create an empty local M3U playlist in the Playlists folder.
     * The name is validated by PlaylistNames and must not collide with an existing playlist.
     */
    public synchronized PlaylistSummary createPlaylist(String requestedName) throws StorageException {
        String name = PlaylistNames.validate(requestedName);
        return new PlaylistSummary(name, name + ".m3u", writeNewPlaylist(name, List.of()), 0,
                System.currentTimeMillis());
    }

    /** Report whether the named local playlist currently contains a library song path. */
    public synchronized boolean containsTrack(String playlistName, String path) throws StorageException {
        DocumentFile directory = requireChildDirectory("Playlists", true);
        recoverPlaylists(directory);
        DocumentFile file = findPlaylistByName(directory, playlistName);
        if (file == null) return false;
        String wanted = normalizePath(path);
        return readPlaylist(file).getEntries().stream().anyMatch(entry -> normalizePath(entry.getPath()).equals(wanted));
    }

    /** Add or remove a song from the Favourites playlist, creating the playlist on first use.
     * Returns the new favourite state.
     */
    public synchronized boolean toggleFavourite(String path) throws StorageException {
        DocumentFile directory = requireChildDirectory("Playlists", true);
        recoverPlaylists(directory);
        DocumentFile file = findPlaylistByName(directory, PlaylistNames.FAVOURITES);
        if (file == null) {
            writeNewPlaylist(PlaylistNames.FAVOURITES, List.of(entryWithTags(path)));
            return true;
        }
        PlaylistDocument current = readPlaylist(file);
        FavouriteUpdate update = toggleFavouriteEntries(current.getEntries(), entryWithTags(path));
        writePlaylist(current.getDocumentUri(), update.entries());
        return update.favourite();
    }

    static FavouriteUpdate toggleFavouriteEntries(List<PlaylistEntry> current, PlaylistEntry candidate) {
        List<PlaylistEntry> updated = new ArrayList<>(current);
        String wanted = normalizePath(candidate.getPath());
        boolean removed = updated.removeIf(entry -> normalizePath(entry.getPath()).equals(wanted));
        if (!removed) updated.add(candidate);
        return new FavouriteUpdate(List.copyOf(updated), !removed);
    }

    @Nullable
    private DocumentFile findPlaylistByName(DocumentFile directory, String name) throws StorageException {
        try {
            for (String extension : List.of(".m3u", ".m3u8")) {
                DocumentFile file = LibraryFiles.findChild(appContext.getContentResolver(), directory,
                        name + extension);
                if (file != null && file.isFile()) return file;
            }
        } catch (IOException | SecurityException exception) {
            throw new StorageException("Unable to find the local playlist.", exception);
        }
        return null;
    }

    private String writeNewPlaylist(String name, List<PlaylistEntry> entries) throws StorageException {
        DocumentFile directory = requireChildDirectory("Playlists", true);
        recoverPlaylists(directory);
        if (findPlaylistByName(directory, name) != null) {
            throw new StorageException("A playlist named " + name + " already exists.");
        }
        byte[] bytes = serialize(entries);
        try {
            return new LibraryFiles(appContext, preferences.getLibraryRoot())
                    .writePlaylist(name + ".m3u", new String(bytes, StandardCharsets.UTF_8));
        } catch (IOException | SecurityException exception) {
            throw new StorageException("Unable to create the playlist file.", exception);
        }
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
        String uri = writePlaylist(current.getDocumentUri(), updated);
        return new PlaylistDocument(current.getName(), uri, updated);
    }

    public synchronized PlaylistDocument reorderTracks(String documentUri, List<PlaylistEntry> orderedEntries)
            throws StorageException {
        PlaylistDocument current = loadPlaylist(documentUri);
        if (!sameMembership(current.getEntries(), orderedEntries)) {
            throw new StorageException("The playlist changed while it was being reordered. Sync and try again.");
        }
        List<PlaylistEntry> snapshot = List.copyOf(orderedEntries);
        String uri = writePlaylist(current.getDocumentUri(), snapshot);
        return new PlaylistDocument(current.getName(), uri, snapshot);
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
        return resolveAudio(preferences.getLibraryRoot(), path);
    }

    /** Resolve playback against its captured library instead of rereading mutable preferences.
     * Queued paths cannot switch to another library during concurrent configuration changes.
     */
    public AudioLocation resolveAudio(Uri root, String path) throws StorageException {
        try {
            DocumentFile file = musicFile(root, path);
            DocumentFile parent = file.getParentFile();
            if (parent == null) throw new StorageException("The containing music folder is unavailable.");
            String mime = file.getType();
            return new AudioLocation(file.getUri(), parent.getUri(),
                    mime != null && mime.startsWith("audio/") ? mime : "audio/*");
        } catch (SecurityException exception) {
            throw new StorageException("Audiopile no longer has access to this audio file.", exception);
        }
    }

    /** Delete one confined Music file only after removing all local memberships and checkpoints.
     * The shared import lock prevents deletion racing downloads or library reconfiguration.
     */
    public void deleteAudio(String path) throws StorageException {
        var lock = ((com.audiopile.app.AudiopileApplication) appContext).getLibraryConfigurationLock();
        if (!lock.tryLock()) throw new StorageException(appContext.getString(com.audiopile.app.R.string.configuration_locked));
        try {
            if (!com.audiopile.app.jobs.ImportJobs.pendingSources(appContext).isEmpty()) {
                throw new StorageException(appContext.getString(com.audiopile.app.R.string.configuration_locked));
            }
            synchronized (this) { deleteAudioLocked(path); }
        } catch (IOException | SecurityException failure) {
            throw new StorageException("Unable to delete the song safely.", failure);
        } finally {
            lock.unlock();
        }
    }

    private void deleteAudioLocked(String path) throws IOException, StorageException {
        DocumentFile target = musicFile(path);
        try (SongDownloadState checkpoints = new SongDownloadState(appContext, preferences, path)) {
            SongDeletion.delete(new SongDeletion.Storage() {
                public List<PlaylistDocument> playlists() throws StorageException {
                    DocumentFile directory = requireChildDirectory("Playlists", true);
                    recoverPlaylists(directory);
                    List<PlaylistDocument> result = new ArrayList<>();
                    for (DocumentFile file : safeListFiles(directory)) {
                        if (file.isFile() && isPlaylistFile(file.getName())
                                && !safeName(file).startsWith(".audiopile-")) result.add(readPlaylist(file));
                    }
                    return result;
                }
                public String writePlaylist(String uri, List<PlaylistEntry> entries) throws StorageException {
                    uri = recoverPlaylists(requireChildDirectory("Playlists", false)).getOrDefault(uri, uri);
                    return PlaylistRepository.this.writePlaylist(uri, entries);
                }
                public void clearCheckpoints() throws StorageException { checkpoints.clear(); }
                public void restoreCheckpoints() throws StorageException { checkpoints.restore(); }
                public void deleteFile() throws StorageException {
                    if (!target.delete()) throw new StorageException("The audio provider could not delete this song.");
                }
            }, path);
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
        return musicFile(preferences.getLibraryRoot(), path);
    }

    private DocumentFile musicFile(Uri root, String path) throws StorageException {
        List<String> parts = musicSegments(path);
        DocumentFile file = requireChildDirectory(root, "Music", false);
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

    private String writePlaylist(String documentUri, List<PlaylistEntry> entries) throws StorageException {
        byte[] bytes = serialize(entries);
        try {
            DocumentFile directory = requireChildDirectory("Playlists", false);
            DocumentFile current = playlistChild(directory, documentUri);
            if (current == null || current.getName() == null) {
                throw new StorageException("The playlist file is no longer available.");
            }
            LibraryFiles files = new LibraryFiles(appContext, preferences.getLibraryRoot());
            String updated = files.writePlaylist(current.getName(), new String(bytes, StandardCharsets.UTF_8));
            try {
                if (relinkCatalog(documentUri, updated)) markLinked(files, documentUri);
            } catch (IOException | SecurityException deferred) {
                android.util.Log.w("Audiopile", "Playlist link repair deferred: " + deferred.getClass().getSimpleName());
            }
            return updated;
        } catch (IOException | SecurityException exception) {
            throw new StorageException("Unable to update the playlist file.", exception);
        }
    }

    private DocumentFile playlistChild(DocumentFile directory, String uri) {
        for (DocumentFile file : safeListFiles(directory)) {
            if (file.isFile() && isPlaylistFile(file.getName()) && file.getUri().toString().equals(uri)) return file;
        }
        return null;
    }

    private java.util.Map<String, String> recoverPlaylists(DocumentFile directory) throws StorageException {
        java.util.Map<String, String> recovered = new java.util.HashMap<>();
        try {
            LibraryFiles files = new LibraryFiles(appContext, preferences.getLibraryRoot());
            String prefix = ".audiopile-previous-";
            for (DocumentFile file : safeListFiles(directory)) {
                String name = file.getName();
                if (name == null || !name.startsWith(prefix) || !isPlaylistFile(name)) continue;
                String oldUri = file.getUri().toString();
                String originalName = name.substring(prefix.length());
                files.recoverPrevious(directory, originalName);
                DocumentFile restored = findChildIgnoreCase(directory, originalName);
                if (restored != null) {
                    String updated = restored.getUri().toString();
                    recovered.put(oldUri, updated);
                }
            }
            android.content.SharedPreferences journal =
                    appContext.getSharedPreferences("playlist_replacements", Context.MODE_PRIVATE);
            for (java.util.Map.Entry<String, ?> entry : journal.getAll().entrySet()) {
                if (!(entry.getValue() instanceof String value)) continue;
                org.json.JSONObject record = new org.json.JSONObject(value);
                if (!preferences.getLibraryRoot().toString().equals(record.getString("root"))) continue;
                String oldUri = record.getString("uri");
                String updatedUri = record.optString("updated");
                DocumentFile restored = updatedUri.isEmpty()
                        ? findChildIgnoreCase(directory, record.getString("name"))
                        : playlistChild(directory, updatedUri);
                if (restored == null) restored = findChildIgnoreCase(directory, record.getString("name"));
                if (restored == null) continue;
                String updated = restored.getUri().toString();
                recovered.put(oldUri, updated);
                if (updatedUri.isEmpty()) files.recordPlaylistReplacement(entry.getKey(), oldUri, updated);
                if (record.optBoolean("linked")) continue;
                java.util.concurrent.locks.ReentrantLock lock =
                        ((com.audiopile.app.AudiopileApplication) appContext).getLibraryConfigurationLock();
                if (!lock.tryLock()) continue;
                try {
                    if (relinkCatalog(oldUri, updated)) markLinked(files, oldUri);
                } finally {
                    lock.unlock();
                }
            }
            return recovered;
        } catch (IOException | SecurityException | org.json.JSONException exception) {
            throw new StorageException("Unable to recover an interrupted playlist update.", exception);
        }
    }

    private void markLinked(LibraryFiles files, String uri) throws IOException {
        try {
            android.content.SharedPreferences journal = files.replacementJournal();
            String key = com.audiopile.app.importing.ImportIds.hash(preferences.getLibraryRoot() + "\n" + uri);
            String value = journal.getString(key, null);
            if (value == null) return;
            org.json.JSONObject record = new org.json.JSONObject(value).put("linked", true);
            if (!journal.edit().putString(key, record.toString()).commit()) {
                throw new IOException("Unable to record repaired playlist linkage.");
            }

        } catch (org.json.JSONException exception) {
            throw new IOException("Unable to record repaired playlist linkage.", exception);
        }
    }

    private void forgetAliases(String uri) throws StorageException {
        android.content.SharedPreferences journal =
                appContext.getSharedPreferences("playlist_replacements", Context.MODE_PRIVATE);
        android.content.SharedPreferences.Editor edit = journal.edit();
        try {
            for (java.util.Map.Entry<String, ?> entry : journal.getAll().entrySet()) {
                if (!(entry.getValue() instanceof String value)) continue;
                org.json.JSONObject record = new org.json.JSONObject(value);
                if (preferences.getLibraryRoot().toString().equals(record.optString("root"))
                        && uri.equals(record.optString("updated"))) edit.remove(entry.getKey());
            }
            edit.commit();
        } catch (org.json.JSONException exception) {
            throw new StorageException("Unable to clear playlist recovery records.", exception);
        }
    }

    private boolean relinkCatalog(String oldUri, String newUri) throws IOException {
        LibraryFiles files = new LibraryFiles(appContext, preferences.getLibraryRoot());
        boolean sqlite = preferences.getBackend()
                == com.audiopile.app.data.catalog.CatalogStores.Backend.SQLITE;
        if (sqlite) {
            com.audiopile.app.data.catalog.DriveCatalogRefresh.Outcome refresh =
                    ((com.audiopile.app.AudiopileApplication) appContext).refreshDriveCatalog();
            if (refresh == com.audiopile.app.data.catalog.DriveCatalogRefresh.Outcome.SKIPPED_ACTIVE_IMPORTS
                    || refresh == com.audiopile.app.data.catalog.DriveCatalogRefresh.Outcome.INVALID_DRIVE_CATALOG) {
                return false;
            }
        }
        boolean relinked = false;
        try (com.audiopile.app.data.catalog.CatalogStore store =
                     com.audiopile.app.data.catalog.CatalogStores.open(
                             appContext, preferences.getLibraryRoot(), preferences.getBackend(), files)) {
            for (com.audiopile.app.data.catalog.CatalogPlaylist playlist : store.playlists()) {
                if (oldUri.equals(playlist.documentUri())) {
                    store.putPlaylist(playlist.withDocument(newUri));
                    relinked = true;
                }
            }
            if (sqlite && relinked) {
                com.audiopile.app.data.catalog.CatalogStores.exportPortable(store, files);
            }
        }
        return true;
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
        return requireRoot(preferences.getLibraryRoot());
    }

    private DocumentFile requireRoot(Uri rootUri) throws StorageException {
        if (rootUri == null) {
            throw new StorageException("Choose an Audiopile directory first.");
        }
        DocumentFile root = DocumentFile.fromTreeUri(appContext, rootUri);
        if (root == null || !root.exists() || !root.canRead()) {
            if (LibraryLocation.resolve(appContext, rootUri) == LibraryLocation.Kind.DISCONNECTED) {
                throw new StorageException(LibraryFiles.DISCONNECTED_MESSAGE);
            }
            throw new StorageException("Audiopile no longer has access to the configured directory.");
        }
        return root;
    }

    private DocumentFile requireChildDirectory(String name, boolean createIfMissing)
            throws StorageException {
        return requireChildDirectory(preferences.getLibraryRoot(), name, createIfMissing);
    }

    private DocumentFile requireChildDirectory(Uri rootUri, String name, boolean createIfMissing)
            throws StorageException {
        DocumentFile root = requireRoot(rootUri);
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
    private DocumentFile findChildIgnoreCase(DocumentFile parent, String name) {
        try {
            return LibraryFiles.findChild(contentResolver, parent, name);
        } catch (IOException | IllegalArgumentException | UnsupportedOperationException unsupported) {
            // Providers without child projections retain the existing name-based lookup.
        }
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
