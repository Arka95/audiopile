package com.audiopile.app.data.storage;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;

import androidx.documentfile.provider.DocumentFile;

import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.interfaces.ITextFiles;
import com.audiopile.core.library.SafeTextReplacement;
import com.audiopile.core.metadata.AudioMetadata;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** SAF access to the selected Audiopile root: Music, Playlists and data, without broad storage access. */
public final class LibraryFiles {
    public record AudioFile(String path, DocumentFile document) {}
    /** Staged files older than this belong to a job whose process died; no running job keeps one this long. */
    private static final long ABANDONED_MILLIS = java.util.concurrent.TimeUnit.DAYS.toMillis(1);
    private final ContentResolver resolver;
    private final DocumentFile root;
    private final File cacheDirectory;
    private final Context context;
    private final Uri rootUri;
    private final Object listingLock = new Object();
    private Map<String, String> musicListing;

    public LibraryFiles(Context context, Uri rootUri) throws IOException {
        this.context = context.getApplicationContext();
        this.rootUri = rootUri;
        resolver = context.getApplicationContext().getContentResolver();
        cacheDirectory = context.getCacheDir();
        root = DocumentFile.fromTreeUri(context, rootUri);
        if (root == null || !root.exists() || !root.isDirectory() || !root.canWrite()) {
            if (LibraryLocation.resolve(this.context, rootUri) == LibraryLocation.Kind.DISCONNECTED) {
                throw new IOException(DISCONNECTED_MESSAGE);
            }
            throw new IOException("Choose a writable Audiopile directory.");
        }
    }

    public static final String DISCONNECTED_MESSAGE =
            "The drive holding the Audiopile folder is not connected.";

    public Context context() { return context; }

    public Uri rootUri() { return rootUri; }

    /** Reuse case-insensitive existing folder names to keep desktop and Android roots interchangeable.
     * New libraries use the same Music/Playlists names already understood by the app.
     */
    public DocumentFile directory(String name) throws IOException {
        DocumentFile result = child(root, name);
        if (result == null) {
            result = root.createDirectory(name);
        }
        if (result == null || !result.isDirectory() || !result.canWrite()) {
            throw new IOException("The library folder is unavailable: " + name);
        }
        return result;
    }

    /**
     * Returns the text-file view of the {@code data} folder, creating the folder when it is missing. Reads
     * treat a missing file as empty text; writes stage a new document and rename it over the old one, so a
     * reader never sees half a file. Blocking provider I/O: call from worker threads only.
     */
    public ITextFiles csvFiles() throws IOException {
        DocumentFile data = directory("data");
        return new ITextFiles() {
            @Override public String read(String name) throws IOException {
                return readText(data, name);
            }

            @Override public void write(String name, String text) throws IOException {
                writeText(data, name, text, "text/csv");
            }
        };
    }

    public Optional<String> readMetadata(String folder, String name) throws IOException {
        DocumentFile directory = directory(folder);
        recoverPrevious(directory, name);
        return child(directory, name) == null ? Optional.empty() : Optional.of(readText(directory, name));
    }

    /** Deletes the per-import metric files that earlier versions left in {@code data}, and returns how many. */
    int removeImportDiagnostics() throws IOException {
        DocumentFile data = child(root, "data");
        if (data == null || !data.isDirectory()) return 0;
        int removed = 0;
        for (FolderListing.Item file : FolderListing.read(resolver, data.getUri())) {
            if (!file.name().matches(
                    "import-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.metrics\\.json")) continue;
            if (!DocumentsContract.deleteDocument(resolver, file.uri())) {
                throw new IOException("Unable to remove an old import diagnostic file.");
            }
            removed++;
        }
        return removed;
    }

    public void writeMetadata(String folder, String name, String text) throws IOException {
        writeText(directory(folder), name, text, "application/json");
    }

    public void deleteMetadata(String folder, String name) throws IOException {
        DocumentFile file = child(directory(folder), name);
        if (file != null && !file.delete()) throw new IOException("Unable to remove migrated library metadata.");
    }

    public String readPlaylist(String name) throws IOException {
        return readText(directory("Playlists"), name);
    }

    /** Allocate a distinct filename for an initial local snapshot without modifying existing M3Us.
     * Later remote syncs keep their saved snapshot marker and never call this boundary again.
     */
    public String unusedPlaylistName(String preferred) throws IOException {
        DocumentFile playlists = directory("Playlists");
        String candidate = preferred;
        int suffix = 2;
        while (child(playlists, candidate) != null || child(playlists, ".audiopile-previous-" + candidate) != null) {
            candidate = preferred.substring(0, preferred.length() - 4) + " (" + suffix++ + ").m3u";
        }
        return candidate;
    }

    /** Resolve a prior publication by its saved URI or expected filename without rewriting it.
     * A missing mapped document or an unreadable drive aborts publication rather than allocating a duplicate.
     */
    public String existingPlaylist(String documentUri, String name) throws IOException {
        DocumentFile playlists = directory("Playlists");
        if (!playlists.exists() || !playlists.canRead()) throw new IOException(DISCONNECTED_MESSAGE);
        recoverPrevious(playlists, name);
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(
                playlists.getUri(), DocumentsContract.getDocumentId(playlists.getUri()));
        Uri candidate = null;
        try (Cursor cursor = resolver.query(children, new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            if (cursor == null) throw new IOException("Unable to list library playlists.");
            while (cursor.moveToNext()) {
                Uri uri = DocumentsContract.buildDocumentUriUsingTree(
                        playlists.getUri(), cursor.getString(0));
                if (uri.toString().equals(documentUri)) {
                    candidate = uri;
                    break;
                }
                if (name.equalsIgnoreCase(cursor.getString(1))) candidate = uri;
            }
        }
        if (candidate == null) {
            if (!playlists.exists() || !playlists.canRead()) throw new IOException(DISCONNECTED_MESSAGE);
            if (!documentUri.isBlank()) throw new IOException("The previously published playlist is unavailable.");
            return "";
        }
        try (InputStream input = resolver.openInputStream(candidate)) {
            if (input == null || input.read() < 0) throw new IOException("The published playlist is unreadable or empty.");
        }
        return candidate.toString();
    }

    public String writePlaylist(String name, String text) throws IOException {
        DocumentFile directory = directory("Playlists");
        recoverPrevious(directory, name);
        DocumentFile prior = child(directory, name);
        String oldUri = prior == null ? "" : prior.getUri().toString();
        String key = oldUri.isEmpty() ? "" : rememberPlaylistReplacement(oldUri, name);
        String updated = writeText(directory, name, text, "audio/x-mpegurl").getUri().toString();
        if (!key.isEmpty()) recordPlaylistReplacement(key, oldUri, updated);
        return updated;
    }

    private String rememberPlaylistReplacement(String uri, String name) throws IOException {
        return rememberPlaylistReplacement(uri, name, "");
    }

    /** Rename the document itself, retaining its bytes and recoverable URI aliases.
     * A rejected provider rename restores the previous journal entry without removing files.
     */
    String renamePlaylist(DocumentFile document, String name) throws IOException {
        String oldUri = document.getUri().toString();
        String key = com.audiopile.core.model.StableIds.hash(rootUri + "\n" + oldUri);
        String previous = replacementJournal().getString(key, null);
        rememberPlaylistReplacement(oldUri, name, oldUri);
        try {
            if (!document.renameTo(name)) throw new IOException("The storage provider could not rename this playlist.");
        } catch (IOException | RuntimeException exception) {
            var edit = replacementJournal().edit();
            if (previous == null) edit.remove(key); else edit.putString(key, previous);
            if (!edit.commit()) exception.addSuppressed(new IOException("Unable to restore the rename journal."));
            throw exception;
        }
        String updated = document.getUri().toString();
        recordPlaylistReplacement(key, oldUri, updated);
        return updated;
    }

    private String rememberPlaylistReplacement(String uri, String name, String updated) throws IOException {
        try {
            String key = com.audiopile.core.model.StableIds.hash(rootUri + "\n" + uri);
            var record = new org.json.JSONObject().put("root", rootUri.toString())
                    .put("uri", uri).put("name", name);
            if (!updated.isEmpty()) record.put("updated", updated);
            if (!replacementJournal().edit().putString(key, record.toString()).commit()) {
                throw new IOException("Unable to record playlist recovery.");
            }
            return key;
        } catch (org.json.JSONException exception) {
            throw new IOException("Unable to record playlist recovery.", exception);
        }
    }

    void recordPlaylistReplacement(String key, String oldUri, String updated) throws IOException {
        try {
            android.content.SharedPreferences journal = replacementJournal();
            android.content.SharedPreferences.Editor edit = journal.edit();
            for (java.util.Map.Entry<String, ?> entry : journal.getAll().entrySet()) {
                if (!(entry.getValue() instanceof String value)) continue;
                org.json.JSONObject record = new org.json.JSONObject(value);
                if (!rootUri.toString().equals(record.optString("root"))) continue;
                if (entry.getKey().equals(key) || oldUri.equals(record.optString("updated"))) {
                    record.put("updated", updated);
                    edit.putString(entry.getKey(), record.toString());
                }
            }
            if (!edit.commit()) throw new IOException("Unable to record the published playlist URI.");
        } catch (org.json.JSONException exception) {
            throw new IOException("Unable to record the published playlist URI.", exception);
        }
    }

    android.content.SharedPreferences replacementJournal() {
        return context.getSharedPreferences("playlist_replacements", Context.MODE_PRIVATE);
    }

    public String playlistName(String documentUri, String fallback) throws IOException {
        if (!documentUri.isBlank()) {
            try {
                String key = com.audiopile.core.model.StableIds.hash(rootUri + "\n" + documentUri);
                String value = replacementJournal().getString(key, null);
                if (value != null) {
                    org.json.JSONObject record = new org.json.JSONObject(value);
                    documentUri = record.optString("updated", documentUri);
                }
            } catch (org.json.JSONException exception) {
                throw new IOException("Unable to read playlist recovery records.", exception);
            }
            for (DocumentFile file : directory("Playlists").listFiles()) {
                if (file.isFile() && file.getUri().toString().equals(documentUri) && file.getName() != null) {
                    return file.getName();
                }
            }
        }
        return fallback;
    }

    public List<AudioFile> audioFiles() throws IOException {
        List<AudioFile> result = new ArrayList<>();
        collect(directory("Music"), "", result);
        return result;
    }

    public InputStream open(AudioFile file) throws IOException {
        InputStream input = resolver.openInputStream(file.document().getUri());
        if (input == null) {
            throw new IOException("The audio provider returned no content.");
        }
        return input;
    }

    /** Open an attributed relative audio path within the granted Music tree.
     * Recovery restores a previous document if an interrupted staged replacement hid its name.
     */
    public InputStream openAudio(String path) throws IOException {
        Uri known = knownAudioUri(path);
        if (known != null) {
            try {
                InputStream input = resolver.openInputStream(known);
                if (input != null) return input;
            } catch (IOException | SecurityException stale) {
                // The cached listing is out of date; resolve the document the slow way below.
            }
            invalidateMusicListing();
        }
        return openAudioDocument(audioDocument(path));
    }

    /**
     * Resolves a file directly inside Music from one cached name listing of that folder, so repeated opens
     * do not list the whole folder each time. Returns null when the path is nested, the name is not listed
     * or an interrupted replacement left a backup of it; the caller then takes the full recovery path.
     */
    private Uri knownAudioUri(String path) throws IOException {
        List<String> parts;
        try { parts = PlaylistRepository.musicSegments(path); }
        catch (StorageException invalid) { return null; }
        if (parts.size() != 1) return null;
        DocumentFile music = directory("Music");
        Map<String, String> ids = musicListing(music);
        String name = parts.get(0).toLowerCase(Locale.ROOT);
        String id = ids.get(name);
        if (id == null || ids.containsKey(SafeTextReplacement.BACKUP.toLowerCase(Locale.ROOT) + name)) return null;
        return DocumentsContract.buildDocumentUriUsingTree(music.getUri(), id);
    }

    /**
     * Returns the lower-cased file name to document id map of Music, listing the folder once until it is
     * invalidated. Staged files that an interrupted job left behind more than a day ago are deleted on the way.
     */
    private Map<String, String> musicListing(DocumentFile music) throws IOException {
        synchronized (listingLock) {
            if (musicListing != null) return musicListing;
            Map<String, String> ids = new HashMap<>();
            for (FolderListing.Item item : FolderListing.read(resolver, music.getUri())) {
                if (isAbandonedStaging(item)) deleteAbandoned(item);
                else ids.putIfAbsent(item.name().toLowerCase(Locale.ROOT),
                        DocumentsContract.getDocumentId(item.uri()));
            }
            musicListing = ids;
            return ids;
        }
    }

    /** Tells whether a Music file is a partial copy this app started over a day ago, judged by its name and modified time. */
    private static boolean isAbandonedStaging(FolderListing.Item item) {
        return item.isFile() && item.name().endsWith(".part")
                && (item.name().startsWith(".download-") || item.name().startsWith(".artwork-"))
                && item.modified() > 0 && System.currentTimeMillis() - item.modified() > ABANDONED_MILLIS;
    }

    /** Deletes one abandoned partial copy; a failure is logged by type and the file is tried again on a later listing. */
    private void deleteAbandoned(FolderListing.Item item) {
        try {
            DocumentsContract.deleteDocument(resolver, item.uri());
        } catch (IOException | RuntimeException failure) {
            android.util.Log.w("AudiopileStorage",
                    "Abandoned staging file kept: " + failure.getClass().getSimpleName());
        }
    }

    /** Deletes cover art working copies in the app cache that are over a day old, left when the app process ended mid-edit. */
    private void deleteAbandonedCovers() {
        long oldest = System.currentTimeMillis() - ABANDONED_MILLIS;
        File[] abandoned = cacheDirectory.listFiles(file -> file.getName().startsWith("audiopile-artwork-")
                && file.lastModified() > 0 && file.lastModified() < oldest);
        if (abandoned != null) for (File file : abandoned) file.delete();
    }

    /** Drops the cached Music listing after this class changes or loses track of a file in that folder. */
    private void invalidateMusicListing() {
        synchronized (listingLock) { musicListing = null; }
    }

    private InputStream openAudioDocument(DocumentFile file) throws IOException {
        InputStream input = resolver.openInputStream(file.getUri());
        if (input == null) throw new IOException("The audio provider returned no content.");
        return input;
    }

    /** Stage a cover-only edit, keeping the prior Audio until the same-name publish succeeds.
     * Encoded audio, source tags, filename and relative playlist path remain unchanged.
     */
    public void addMissingCoverArt(String path, byte[] coverArt, ICancellation stop)
            throws IOException, InterruptedException {
        DocumentFile prior = audioDocument(path);
        try (InputStream input = openAudioDocument(prior)) {
            if (AudioMetadata.readCoverArt(input, path).length > 0) return;
        }
        DocumentFile parent = prior.getParentFile();
        String name = prior.getName();
        if (parent == null || name == null) throw new IOException("The audio folder is unavailable.");
        deleteAbandonedCovers();
        File staged = File.createTempFile("audiopile-artwork-",
                name.substring(name.lastIndexOf('.')), cacheDirectory);
        DocumentFile pending = null;
        boolean renamed = false;
        boolean committed = false;
        long previousLength = prior.length();
        long previousModified = prior.lastModified();
        try {
            try (InputStream input = openAudioDocument(prior); FileOutputStream output = new FileOutputStream(staged)) {
                if (copy(input, output, stop) != previousLength) {
                    throw new IOException("The existing audio changed during staging.");
                }
                output.getFD().sync();
            }
            stop.check();
            AudioMetadata.addMissingCoverArt(staged, coverArt);
            pending = parent.createFile("application/octet-stream", ".artwork-" + UUID.randomUUID() + ".part");
            if (pending == null) throw new IOException("Unable to stage the cover art.");
            try (InputStream input = new FileInputStream(staged);
                 OutputStream output = resolver.openOutputStream(pending.getUri(), "wt")) {
                if (output == null || copy(input, output, stop) != staged.length()) {
                    throw new IOException("Unable to copy the complete cover art.");
                }
                output.flush();
            }
            if (pending.length() != staged.length()) {
                throw new IOException("The provider did not retain the complete staged audio.");
            }
            stop.check();
            if (prior.length() != previousLength || prior.lastModified() != previousModified) {
                throw new IOException("The existing audio changed before publication.");
            }
            renamed = prior.renameTo(".audiopile-previous-" + name);
            if (!renamed || !pending.renameTo(name)) {
                throw new IOException("The provider could not safely publish the cover art.");
            }
            committed = true;
            prior.delete();
        } finally {
            invalidateMusicListing();
            if (!committed) {
                if (pending != null) pending.delete();
                if (renamed) prior.renameTo(name);
            }
            java.nio.file.Files.deleteIfExists(staged.toPath());
        }
    }

    private DocumentFile audioDocument(String path) throws IOException {
        List<String> parts;
        try { parts = PlaylistRepository.musicSegments(path); }
        catch (StorageException invalid) { throw new IOException("The library audio path is invalid.", invalid); }
        DocumentFile parent = directory("Music");
        for (int index = 0; index < parts.size() - 1; index++) {
            parent = child(parent, parts.get(index));
            if (parent == null || !parent.isDirectory()) throw new IOException("The audio folder is unavailable.");
        }
        String name = parts.get(parts.size() - 1);
        recoverPrevious(parent, name);
        DocumentFile audio = child(parent, name);
        if (audio == null || !audio.isFile()) throw new IOException("The existing song is unavailable.");
        return audio;
    }

    /** Copy a complete, tagged source audio file into the configured Music directory.
     * Publish only after a staged copy succeeds; existing files are never overwritten.
     */
    public String copyAudio(File source) throws IOException {
        DocumentFile music = directory("Music");
        String name = source.getName();
        if (musicListing(music).containsKey(name.toLowerCase(Locale.ROOT))) {
            int dot = name.lastIndexOf('.');
            name = name.substring(0, dot) + " [" + UUID.randomUUID().toString().substring(0, 8) + "]" + name.substring(dot);
        }
        DocumentFile temporary = music.createFile("application/octet-stream", ".download-" + UUID.randomUUID() + ".part");
        if (temporary == null) {
            throw new IOException("Unable to stage the downloaded song.");
        }
        boolean committed = false;
        try {
            long copied;
            try (InputStream input = new FileInputStream(source);
                 OutputStream output = resolver.openOutputStream(temporary.getUri(), "wt")) {
                if (output == null) {
                    throw new IOException("Unable to write the downloaded song.");
                }
                copied = copy(input, output);
                output.flush();
            }
            if (copied != source.length() || copied == 0 || !temporary.renameTo(name)) {
                throw new IOException("Unable to publish the complete downloaded song.");
            }
            committed = true;
            return "../" + music.getName() + "/" + name;
        } finally {
            invalidateMusicListing();
            if (!committed) temporary.delete();
        }
    }

    private String readText(DocumentFile directory, String name) throws IOException {
        recoverPrevious(directory, name);
        DocumentFile file = child(directory, name);
        if (file == null) {
            return "";
        }
        try (InputStream input = resolver.openInputStream(file.getUri());
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            if (input == null) {
                throw new IOException("Unable to read library metadata.");
            }
            copy(input, output);
            return output.toString(StandardCharsets.UTF_8.name());
        }
    }

    /** Stage text and retain the prior document until the replacement rename succeeds.
     * Providers that cannot rename fail without truncating the user's existing document.
     */
    DocumentFile writeText(
            DocumentFile directory, String name, String text, String mime) throws IOException {
        return textReplacement(directory, mime).write(name, text.getBytes(StandardCharsets.UTF_8));
    }

    void recoverPrevious(DocumentFile directory, String name) throws IOException {
        textReplacement(directory, "application/octet-stream").recover(name);
    }

    private SafeTextReplacement<DocumentFile> textReplacement(DocumentFile directory, String mime) {
        return new SafeTextReplacement<>(new SafeTextReplacement.IFiles<>() {
            @Override public DocumentFile find(String name) throws IOException { return child(directory, name); }
            @Override public DocumentFile create(String name) { return directory.createFile(mime, name); }
            @Override public String name(DocumentFile file) { return file.getName(); }
            @Override public void write(DocumentFile file, byte[] bytes) throws IOException {
                try (OutputStream output = resolver.openOutputStream(file.getUri(), "wt")) {
                    if (output == null) throw new IOException("Unable to write staged metadata.");
                    output.write(bytes);
                    output.flush();
                }
            }
            @Override public byte[] read(DocumentFile file) throws IOException {
                try (InputStream input = resolver.openInputStream(file.getUri());
                     ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                    if (input == null) throw new IOException("Unable to verify staged metadata.");
                    copy(input, output);
                    return output.toByteArray();
                }
            }
            @Override public boolean rename(DocumentFile file, String name) { return file.renameTo(name); }
            @Override public void delete(DocumentFile file) throws IOException {
                if (file.exists() && !file.delete()) throw new IOException("Unable to remove a staged document.");
            }
        });
    }

    private void collect(DocumentFile directory, String prefix, List<AudioFile> output) {
        for (DocumentFile file : directory.listFiles()) {
            String name = file.getName();
            if (name == null || name.startsWith(".")) {
                continue;
            }
            String path = prefix + name;
            if (file.isDirectory()) {
                collect(file, path + "/", output);
            } else if (file.length() > 0 && name.toLowerCase(java.util.Locale.ROOT).matches(".*\\.(mp3|m4a|webm)$")) {
                output.add(new AudioFile(path, file));
            }
        }
    }

    /** Match names in one provider query instead of a separate IPC for every sibling.
     * Return the parent's own document wrapper so parent navigation remains intact.
     */
    private DocumentFile child(DocumentFile parent, String name) throws IOException {
        return findChild(resolver, parent, name);
    }

    static DocumentFile findChild(android.content.ContentResolver resolver, DocumentFile parent, String name)
            throws IOException {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(
                parent.getUri(), DocumentsContract.getDocumentId(parent.getUri()));
        String documentId = null;
        try (Cursor cursor = resolver.query(children, new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            if (cursor == null) throw new IOException("Unable to list library documents.");
            while (cursor.moveToNext()) {
                if (name.equalsIgnoreCase(cursor.getString(1))) {
                    documentId = cursor.getString(0);
                    break;
                }
            }
        }
        if (documentId == null) return null;
        for (DocumentFile file : parent.listFiles()) {
            if (documentId.equals(DocumentsContract.getDocumentId(file.getUri()))) {
                return file;
            }
        }
        throw new IOException("The library document disappeared during lookup.");
    }

    static DocumentFile[] safeListFiles(DocumentFile directory) {
        try {
            return directory.listFiles();
        } catch (SecurityException exception) {
            return new DocumentFile[0];
        }
    }

    static DocumentFile findChildIgnoreCase(ContentResolver resolver, DocumentFile parent, String name) {
        try {
            return findChild(resolver, parent, name);
        } catch (IOException | IllegalArgumentException | UnsupportedOperationException unsupported) {
            // Providers without child projections retain name-based lookup.
        }
        for (DocumentFile child : safeListFiles(parent)) {
            if (child.getName() != null && child.getName().equalsIgnoreCase(name)) return child;
        }
        return null;
    }

    static DocumentFile playlistChild(DocumentFile directory, String uri) {
        for (DocumentFile file : safeListFiles(directory)) {
            if (file.isFile() && isPlaylistFile(file.getName()) && file.getUri().toString().equals(uri)) return file;
        }
        return null;
    }

    static boolean isPlaylistFile(String name) {
        if (name == null) return false;
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        return lower.endsWith(".m3u") || lower.endsWith(".m3u8");
    }

    private static long copy(InputStream input, OutputStream output) throws IOException {
        byte[] buffer = new byte[32768];
        long total = 0;
        int count;
        while ((count = input.read(buffer)) != -1) {
            output.write(buffer, 0, count);
            total += count;
        }
        return total;
    }

    private static long copy(InputStream input, OutputStream output, ICancellation stop)
            throws IOException, InterruptedException {
        byte[] buffer = new byte[32768];
        long total = 0;
        for (int count; (count = input.read(buffer)) != -1;) {
            stop.check();
            output.write(buffer, 0, count);
            total += count;
        }
        return total;
    }
}
