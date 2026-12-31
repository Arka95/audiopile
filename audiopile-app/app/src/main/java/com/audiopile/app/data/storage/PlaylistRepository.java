package com.audiopile.app.data.storage;

import static com.audiopile.app.data.storage.LibraryFiles.isPlaylistFile;
import static com.audiopile.app.data.storage.LibraryFiles.playlistChild;
import static com.audiopile.app.data.storage.LibraryFiles.safeListFiles;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;

import androidx.annotation.Nullable;
import androidx.documentfile.provider.DocumentFile;

import com.audiopile.app.data.model.LibraryTrack;
import com.audiopile.core.model.PlaylistDocument;
import com.audiopile.core.model.PlaylistEntry;
import com.audiopile.app.data.model.PlaylistSummary;
import com.audiopile.core.library.M3uCodec;
import com.audiopile.core.library.PlaylistNames;
import com.audiopile.core.metadata.AudioMetadata;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

/**
 * File-backed playlist data source. M3U/M3U8 documents are always authoritative: this class
 * does not persist playlist membership, ordering, or mutations anywhere else.
 */
public final class PlaylistRepository {
    static record FavouriteUpdate(List<PlaylistEntry> entries, boolean favourite) {}

    public record AudioLocation(Uri audioUri, String mimeType) {}
    private final Context appContext;
    private final ContentResolver contentResolver;
    private final LibraryPreferences preferences;
    private final M3uCodec codec;
    private final LibraryScanner libraryScanner;
    private final PlaylistRecovery recovery;
    private final MusicFolders musicFolders;
    /** Entries of unchanged playlist files; guarded by this repository's monitor. */
    private final ParsedFileCache<List<PlaylistEntry>> parsedPlaylists =
            new ParsedFileCache<>(System::currentTimeMillis);
    private final AtomicBoolean diagnosticsRemoved = new AtomicBoolean();
    private final ReentrantLock configurationLock;

    public PlaylistRepository(Context context, LibraryPreferences preferences, ReentrantLock configurationLock) {
        this.appContext = context.getApplicationContext();
        this.contentResolver = appContext.getContentResolver();
        this.preferences = preferences;
        this.codec = new M3uCodec();
        this.libraryScanner = new LibraryScanner(appContext);
        this.configurationLock = configurationLock;
        this.recovery = new PlaylistRecovery(appContext, preferences);
        this.musicFolders = new MusicFolders(contentResolver,
                root -> requireChildDirectory(root, "Music", false).getUri());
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

    /** Lists the local playlists after recovering interrupted updates; only changed M3U files are read again. */
    public synchronized List<PlaylistSummary> loadPlaylistSummaries() throws StorageException {
        return readSummaries(recovery.recoverAll(requireChildDirectory("Playlists", true)), false);
    }

    /** Reads the listed playlists, taking unchanged files from memory, and sorts them by file name. */
    private List<PlaylistSummary> readSummaries(PlaylistRecovery.Recovered folder, boolean writableOnly)
            throws StorageException {
        List<PlaylistSummary> playlists = new ArrayList<>();
        Set<String> present = new HashSet<>();
        for (FolderListing.Item file : folder.playlists()) {
            present.add(file.uri().toString());
            if (writableOnly && !file.writable()) continue;
            playlists.add(new PlaylistSummary(
                    removePlaylistExtension(file.name()),
                    file.name(),
                    file.uri().toString(),
                    readEntries(file).size(),
                    file.modified()));
        }
        parsedPlaylists.keepOnly(present);
        playlists.sort(Comparator.comparing(PlaylistSummary::getFileName, String.CASE_INSENSITIVE_ORDER));
        return playlists;
    }

    /** Loads one local playlist from its M3U file, following a replaced document to its new URI. */
    public synchronized PlaylistDocument loadPlaylist(String documentUri) throws StorageException {
        PlaylistRecovery.Recovered folder = recovery.recoverAll(requireChildDirectory("Playlists", false));
        FolderListing.Item file = folder.playlist(PlaylistRecovery.resolveAlias(documentUri, folder.aliases()));
        if (file == null) throw new StorageException("The playlist file is unavailable or cannot be read.");
        return new PlaylistDocument(removePlaylistExtension(file.name()), file.uri().toString(),
                withMissingMetadata(readEntries(file)));
    }

    /**
     * Fills in titles and artists for entries whose playlist file has none.
     * The library index answers for scanned songs; only songs missing from it are opened to read their tags.
     */
    private List<PlaylistEntry> withMissingMetadata(List<PlaylistEntry> entries) throws StorageException {
        if (entries.stream().allMatch(PlaylistEntry::hasMetadata)) return entries;
        Map<String, LibraryTrack> indexed = new HashMap<>();
        for (LibraryTrack track : getCachedLibraryTracks()) {
            indexed.put(normalizePath(track.getRelativePlaylistPath()), track);
        }
        List<PlaylistEntry> complete = new ArrayList<>(entries.size());
        for (PlaylistEntry entry : entries) {
            LibraryTrack track = entry.hasMetadata() ? null : indexed.get(normalizePath(entry.getPath()));
            if (track != null) {
                complete.add(entry.withDisplayMetadata(track.getTitle(), track.getArtist()));
            } else {
                PlaylistEntry metadata = entry.hasMetadata() ? entry : entryWithTags(entry.getPath());
                complete.add(entry.withDisplayMetadata(metadata.getTitle(), metadata.getArtist()));
            }
        }
        return complete;
    }

    /** Return writable local documents for destination pickers, requiring writable replacement storage too. */
    public synchronized List<PlaylistSummary> loadWritablePlaylistSummaries() throws StorageException {
        DocumentFile directory = requireChildDirectory("Playlists", false);
        if (!directory.canWrite()) return List.of();
        return List.copyOf(readSummaries(recovery.recoverAll(directory), true));
    }

    /** Delete only a selected M3U document inside the configured Playlists directory.
     * Membership paths are never followed, so associated audio remains untouched.
     */
    public synchronized void deletePlaylist(String documentUri) throws StorageException {
        try {
            DocumentFile directory = requireChildDirectory("Playlists", false);
            documentUri = recovery.recoverAll(directory).aliases().getOrDefault(documentUri, documentUri);
            for (DocumentFile file : safeListFiles(directory)) {
                if (file.getUri().toString().equals(documentUri)
                        && file.isFile() && isPlaylistFile(file.getName())) {
                    if (!file.delete()) throw new StorageException("Unable to delete the playlist file.");
                    recovery.forgetAliases(documentUri);
                    return;
                }
            }
            throw new StorageException("The playlist file is no longer available. Refresh and try again.");
        } catch (SecurityException exception) {
            throw new StorageException("Audiopile no longer has access to this playlist.", exception);
        }
    }

    /** Rename a local playlist without rewriting its entries, comments or audio.
     * Existing sibling names are rejected and M3U/M3U8 extensions are preserved.
     */
    public synchronized PlaylistDocument renamePlaylist(String documentUri, String requestedName)
            throws StorageException {
        String name = PlaylistNameChecks.validate(requestedName);
        try {
            DocumentFile directory = requireChildDirectory("Playlists", false);
            documentUri = recovery.recoverAll(directory).aliases().getOrDefault(documentUri, documentUri);
            DocumentFile file = playlistChild(directory, documentUri);
            if (file == null) throw new StorageException("The playlist file is no longer available.");
            String filename = safeName(file);
            String renamed = name + filename.substring(filename.lastIndexOf('.'));
            if (filename.equals(renamed)) return loadPlaylist(documentUri);
            for (DocumentFile sibling : safeListFiles(directory)) {
                if (!sibling.getUri().equals(file.getUri()) && sibling.isFile()
                        && isPlaylistFile(sibling.getName())
                        && removePlaylistExtension(sibling.getName()).equalsIgnoreCase(name)) {
                    throw new StorageException("A playlist with that name already exists.");
                }
            }
            PlaylistDocument current = readPlaylist(file);
            LibraryFiles files = new LibraryFiles(appContext, preferences.getLibraryRoot());
            String updated = files.renamePlaylist(file, renamed);
            recovery.afterWrite(documentUri);
            return new PlaylistDocument(removePlaylistExtension(safeName(file)), updated, current.getEntries());
        } catch (IOException | SecurityException exception) {
            throw new StorageException("Unable to rename the playlist. Check folder access and try again.", exception);
        }
    }

    public List<LibraryTrack> getCachedLibraryTracks() throws StorageException {
        return libraryScanner.cachedTracks(preferences.getLibraryRoot());
    }

    /** Return this root's finalized URI replacement links for exact-identity local state restoration. */
    public synchronized Map<String, String> getPlaylistAliases(String root) throws StorageException {
        return recovery.aliases(root);
    }

    /** Read indexed ownership for a captured root without changing configuration or scanning media. */
    public List<LibraryTrack> getCachedLibraryTracks(String root) throws StorageException {
        return libraryScanner.cachedTracks(Uri.parse(root));
    }

    /**
     * Return the songs of a captured root from its index, scanning only when nothing is indexed yet.
     * Takes no configuration lock, so it also works while a Sync is running. Throws when the root changed.
     */
    public List<LibraryTrack> getLibraryTracks(String root) throws StorageException {
        List<LibraryTrack> indexed = getCachedLibraryTracks(root);
        if (!indexed.isEmpty()) return indexed;
        if (!root.equals(String.valueOf(preferences.getLibraryRoot()))) {
            throw new StorageException("The selected library changed.");
        }
        return loadLibraryTracks();
    }

    /** Returns the indexed cover art version of a playlist entry's song, or "" when the song is not indexed. */
    public String getCoverArtVersion(String root, String playlistPath) throws StorageException {
        return libraryScanner.coverArtVersion(root, playlistPath);
    }

    public long getLibraryIndexGeneration() throws StorageException {
        return libraryScanner.generation(preferences.getLibraryRoot());
    }

    /**
     * Reconcile SAF files into the persistent index, re-reading tags only for changed files.
     * Runs outside this repository's monitor, so opening or editing a playlist never waits for a scan.
     */
    public List<LibraryTrack> loadLibraryTracks() throws StorageException {
        Uri root = preferences.getLibraryRoot();
        if (root == null) throw new StorageException("Choose an Audiopile directory first.");
        DocumentFile musicDirectory = requireChildDirectory(root, "Music", false);
        List<LibraryTrack> tracks = libraryScanner.scan(root, musicDirectory);
        if (diagnosticsRemoved.compareAndSet(false, true)) removeImportDiagnostics(root);
        return tracks;
    }

    /** Delete obsolete metric files of earlier versions; a failure is only logged and never affects the scan. */
    private void removeImportDiagnostics(Uri root) {
        try {
            int removed = new LibraryFiles(appContext, root).removeImportDiagnostics();
            if (removed > 0) android.util.Log.i(
                    "AudiopileStorage", "Removed obsolete import metric files: " + removed);
        } catch (IOException | RuntimeException failure) {
            android.util.Log.w("AudiopileStorage",
                    "Obsolete import metric files kept: " + failure.getClass().getSimpleName());
        }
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
        String uri = writePlaylist(current.getDocumentUri(), current.getEntries(), updated);
        return loadPlaylist(uri);
    }

    /** Merge local M3Us under the repository monitor using snapshot-checked, recoverable writes.
     * Only the dragged document is deleted; audio, target identity and Store stay unchanged.
     */
    public synchronized void mergePlaylists(String sourceUri, String targetUri) throws StorageException {
        PlaylistMerge.merge(new PlaylistMerge.IFiles() {
            @Override public PlaylistDocument load(String uri) throws StorageException {
                return loadPlaylist(uri);
            }

            @Override public void save(PlaylistDocument target, List<PlaylistEntry> entries)
                    throws StorageException {
                writePlaylist(target.getDocumentUri(), target.getEntries(), entries);
            }

            @Override public void delete(PlaylistDocument source) throws StorageException {
                PlaylistDocument current = loadPlaylist(source.getDocumentUri());
                if (!sameSnapshot(current.getEntries(), source.getEntries())) {
                    throw new StorageException("The source playlist changed during the merge.");
                }
                deletePlaylist(current.getDocumentUri());
            }
        }, sourceUri, targetUri);
    }

    /** Create an empty local M3U playlist in the Playlists folder.
     * The name is validated by {@link PlaylistNameChecks} and must not collide with an existing playlist.
     */
    public synchronized PlaylistSummary createPlaylist(String requestedName) throws StorageException {
        String name = PlaylistNameChecks.validate(requestedName);
        return new PlaylistSummary(name, name + ".m3u", writeNewPlaylist(name, List.of()), 0,
                System.currentTimeMillis());
    }

    /** Report whether the named local playlist currently contains a library track path. */
    public synchronized boolean containsTrack(String playlistName, String path) throws StorageException {
        DocumentFile directory = requireChildDirectory("Playlists", true);
        recovery.recoverNamed(directory, playlistName);
        DocumentFile file = findPlaylistByName(directory, playlistName);
        if (file == null) return false;
        return containsPath(readPlaylist(file).getEntries(), path);
    }

    /** Add or remove a track from the Favourites playlist, creating the playlist on first use.
     * Returns the new favourite state.
     */
    public synchronized boolean toggleFavourite(String path) throws StorageException {
        DocumentFile directory = requireChildDirectory("Playlists", true);
        recovery.recoverAll(directory);
        DocumentFile file = findPlaylistByName(directory, PlaylistNames.FAVOURITES);
        if (file == null) {
            writeNewPlaylist(PlaylistNames.FAVOURITES, List.of(entryWithTags(path)));
            return true;
        }
        PlaylistDocument current = readPlaylist(file);
        FavouriteUpdate update = toggleFavouriteEntries(current.getEntries(), entryWithTags(path));
        writePlaylist(current.getDocumentUri(), current.getEntries(), update.entries());
        return update.favourite();
    }

    /** Add a track to the Favourites playlist, creating the playlist on first use; a track already there is kept as it is. */
    public synchronized void addFavourite(String path) throws StorageException {
        DocumentFile directory = requireChildDirectory("Playlists", true);
        recovery.recoverAll(directory);
        DocumentFile file = findPlaylistByName(directory, PlaylistNames.FAVOURITES);
        if (file == null) {
            writeNewPlaylist(PlaylistNames.FAVOURITES, List.of(entryWithTags(path)));
            return;
        }
        PlaylistDocument current = readPlaylist(file);
        if (containsPath(current.getEntries(), path)) return;
        List<PlaylistEntry> updated = new ArrayList<>(current.getEntries());
        updated.add(entryWithTags(path));
        writePlaylist(current.getDocumentUri(), current.getEntries(), updated);
    }

    /** Whether an entry points to the same file, ignoring letter case and the kind of slash. */
    static boolean containsPath(List<PlaylistEntry> entries, String path) {
        String wanted = normalizePath(path);
        return entries.stream().anyMatch(entry -> normalizePath(entry.getPath()).equals(wanted));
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
        recovery.recoverAll(directory);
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
        String uri = writePlaylist(current.getDocumentUri(), current.getEntries(), updated);
        return loadPlaylist(uri);
    }

    public synchronized PlaylistDocument reorderTracks(String documentUri, List<PlaylistEntry> orderedEntries)
            throws StorageException {
        PlaylistDocument current = loadPlaylist(documentUri);
        if (!sameMembership(current.getEntries(), orderedEntries)) {
            throw new StorageException("The playlist changed while it was being reordered. Sync and try again.");
        }
        List<PlaylistEntry> snapshot = List.copyOf(orderedEntries);
        String uri = writePlaylist(current.getDocumentUri(), current.getEntries(), snapshot);
        return loadPlaylist(uri);
    }

    /** Returns the entries of a listed playlist, reading the file only when it changed since the last read. */
    private List<PlaylistEntry> readEntries(FolderListing.Item file) throws StorageException {
        return parsedPlaylists.get(file.uri().toString(), file.size(), file.modified(),
                () -> readPlaylistDocument(file.uri(), file.name()).entries());
    }

    private PlaylistDocument readPlaylist(DocumentFile file) throws StorageException {
        M3uCodec.Document content = readPlaylistDocument(file.getUri(), safeName(file));
        return new PlaylistDocument(
                removePlaylistExtension(file.getName()),
                file.getUri().toString(),
                content.entries());
    }

    /** Reads and parses one M3U file; the name is only used in the error message. */
    private M3uCodec.Document readPlaylistDocument(Uri file, String name) throws StorageException {
        try (InputStream input = contentResolver.openInputStream(file)) {
            if (input == null) {
                throw new StorageException("The playlist provider did not return readable content.");
            }
            return codec.readDocument(new InputStreamReader(input, StandardCharsets.UTF_8));
        } catch (IOException | SecurityException exception) {
            throw new StorageException("Unable to read playlist " + name + '.', exception);
        }
    }

    /** Resolve an audio file inside the granted Music tree.
     * Share and player intents use its content URI rather than exposing filesystem paths.
     */
    public AudioLocation resolveAudio(String path) throws StorageException {
        return resolveAudio(preferences.getLibraryRoot(), path);
    }

    /** Resolve playback against its captured library instead of rereading mutable preferences.
     * Queued paths cannot switch to another library during concurrent configuration changes.
     */
    public AudioLocation resolveAudio(Uri root, String path) throws StorageException {
        try {
            MusicFolders.Audio audio = musicFolders.find(root, musicSegments(path));
            return new AudioLocation(audio.uri(),
                    audio.mime().startsWith("audio/") ? audio.mime() : "audio/*");
        } catch (SecurityException exception) {
            throw new StorageException("Audiopile no longer has access to this audio file.", exception);
        }
    }

    /** Delete one confined Music file only after removing all local memberships and checkpoints.
     * The shared import lock prevents deletion racing downloads or library reconfiguration.
     */
    public void deleteAudio(String path) throws StorageException {
        deleteAudio(path, true);
    }

    /** Delete the Audio and its Store rows, optionally persisting a future-download exclusion.
     * The same configuration lock protects blacklist, tracker and playlist compensation.
     */
    public void deleteAudio(String path, boolean blacklist) throws StorageException {
        var lock = configurationLock;
        if (!lock.tryLock()) throw new StorageException(appContext.getString(com.audiopile.app.R.string.configuration_locked));
        try {
            if (!com.audiopile.app.jobs.ImportJobs.pendingSources(appContext).isEmpty()) {
                throw new StorageException(appContext.getString(com.audiopile.app.R.string.configuration_locked));
            }
            synchronized (this) { deleteAudioLocked(path, blacklist); }
        } catch (IOException | SecurityException failure) {
            throw new StorageException("Unable to delete the song safely.", failure);
        } finally {
            lock.unlock();
        }
    }

    private void deleteAudioLocked(String path, boolean blacklist) throws IOException, StorageException {
        DocumentFile target = musicFile(path);
        try (AudioDownloadState checkpoints = new AudioDownloadState(appContext, preferences, path, blacklist)) {
            AudioDeletion.delete(new AudioDeletion.IStorage() {
                public List<PlaylistDocument> playlists() throws StorageException {
                    DocumentFile directory = requireChildDirectory("Playlists", true);
                    recovery.recoverAll(directory);
                    List<PlaylistDocument> result = new ArrayList<>();
                    for (DocumentFile file : safeListFiles(directory)) {
                        if (file.isFile() && isPlaylistFile(file.getName())
                                && !safeName(file).startsWith(".audiopile-")) result.add(readPlaylist(file));
                    }
                    return result;
                }
                public String writePlaylist(String uri, List<PlaylistEntry> entries) throws StorageException {
                    uri = recovery.recoverAll(requireChildDirectory("Playlists", false))
                            .aliases().getOrDefault(uri, uri);
                    return PlaylistRepository.this.writePlaylist(uri, entries);
                }
                public void clearCheckpoints() throws StorageException { checkpoints.clear(); }
                public void restoreCheckpoints() throws StorageException { checkpoints.restore(); }
                public void deleteFile() throws StorageException {
                    if (!target.delete()) throw new StorageException("The audio provider could not delete this song.");
                }
            }, path);
        }
        libraryScanner.forget(preferences.getLibraryRoot(), path);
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

    /** Build an entry titled from the audio file's own tags, or from its filename when the file cannot be read. */
    private PlaylistEntry entryWithTags(String path) {
        try {
            MusicFolders.Audio audio = musicFolders.find(preferences.getLibraryRoot(), musicSegments(path));
            AudioMetadata.Tags tags = libraryScanner.readTags(audio.uri(), audio.name());
            return new PlaylistEntry(path, tags.title(), tags.artist(), -1);
        } catch (StorageException | SecurityException exception) {
            return PlaylistEntry.fromPath(path);
        }
    }

    private String writePlaylist(String documentUri, List<PlaylistEntry> entries) throws StorageException {
        return writePlaylist(documentUri, null, entries);
    }

    private String writePlaylist(String documentUri, @Nullable List<PlaylistEntry> expected,
                                 List<PlaylistEntry> entries) throws StorageException {
        try {
            DocumentFile directory = requireChildDirectory("Playlists", false);
            DocumentFile current = playlistChild(directory, documentUri);
            if (current == null || current.getName() == null) {
                throw new StorageException("The playlist file is no longer available.");
            }
            M3uCodec.Document document = readPlaylistDocument(current.getUri(), safeName(current));
            if (expected != null && !sameSnapshot(document.entries(), expected)) {
                throw new StorageException("The playlist changed outside Audiopile. Refresh and try again.");
            }
            byte[] bytes = serialize(document.withEntries(entries));
            LibraryFiles files = new LibraryFiles(appContext, preferences.getLibraryRoot());
            String updated = files.writePlaylist(current.getName(), new String(bytes, StandardCharsets.UTF_8));
            recovery.afterWrite(documentUri);
            return updated;
        } catch (IOException | SecurityException exception) {
            throw new StorageException("Unable to update the playlist file.", exception);
        }
    }

    private byte[] serialize(List<PlaylistEntry> entries) throws StorageException {
        return serialize(M3uCodec.newDocument(entries));
    }

    private byte[] serialize(M3uCodec.Document document) throws StorageException {
        try (ByteArrayOutputStream output = new ByteArrayOutputStream();
             OutputStreamWriter writer = new OutputStreamWriter(output, StandardCharsets.UTF_8)) {
            codec.writeDocument(writer, document);
            return output.toByteArray();
        } catch (IOException exception) {
            throw new StorageException("Unable to prepare the playlist update.", exception);
        }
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
        return LibraryFiles.findChildIgnoreCase(contentResolver, parent, name);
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

    private static String normalizePath(String path) {
        return path.replace('\\', '/').trim().toLowerCase(Locale.ROOT);
    }

    static boolean sameMembership(List<PlaylistEntry> current, List<PlaylistEntry> proposed) {
        return occurrences(current).equals(occurrences(proposed));
    }

    private static Map<Occurrence, Integer> occurrences(List<PlaylistEntry> entries) {
        Map<Occurrence, Integer> counts = new HashMap<>();
        for (PlaylistEntry entry : entries) {
            counts.merge(occurrence(entry), 1, Integer::sum);
        }
        return counts;
    }

    static boolean sameSnapshot(List<PlaylistEntry> current, List<PlaylistEntry> expected) {
        if (current.size() != expected.size()) return false;
        for (int index = 0; index < current.size(); index++) {
            if (!occurrence(current.get(index)).equals(occurrence(expected.get(index)))) return false;
        }
        return true;
    }

    private static Occurrence occurrence(PlaylistEntry entry) {
        return new Occurrence(normalizePath(entry.getPath()), entry.getImportKey(), entry.getM3uDirectives());
    }

    private record Occurrence(String path, String importKey, List<String> directives) {}

    private static String safeName(DocumentFile file) {
        return file.getName() == null ? "file" : file.getName();
    }

}
