package com.audiopile.app.host;

import com.audiopile.app.data.storage.LibraryFiles;
import com.audiopile.core.interfaces.AudioPaths;
import com.audiopile.core.interfaces.IAudioEdit;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.interfaces.ILibraryRoot;
import com.audiopile.core.interfaces.ITextFiles;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Android implementation of {@link ILibraryRoot} over the Storage Access Framework tree the user chose.
 *
 * <p>Responsible for presenting the {@code Music}, {@code Playlists} and {@code data} folders to core. It does not
 * reimplement file access: every call delegates to {@link LibraryFiles}, which already stages writes in a hidden
 * document and renames it into place, restores an interrupted replacement, and never overwrites existing audio.
 * Audio paths keep the {@code ../Music/<folder>/<file>} form. Playlist document ids stay SAF document URIs, as
 * saved by earlier app versions; a {@code ../Playlists/<file>} id written by another host is resolved by file name.
 * All calls block on provider I/O and must run on worker threads. Playlist document reads and writes and CoverArt
 * tagging take the app's playlist lock, so an import cannot interleave with a playlist edit made from the UI.
 */
public final class AndroidLibraryRoot implements ILibraryRoot {
    private static final String PLAYLIST_PREFIX = "../" + PLAYLISTS + "/";

    private final LibraryFiles files;
    private final Object playlistLock;

    /**
     * Wraps already validated library access; {@link LibraryFiles} has checked that the tree is a writable directory.
     * {@code playlistLock} is the monitor the app's playlist repository synchronizes its playlist edits on.
     */
    public AndroidLibraryRoot(LibraryFiles files, Object playlistLock) {
        this.files = files;
        this.playlistLock = playlistLock;
    }

    /** The tree URI string the user granted, which is what the app has always hashed to name its database and export state, so existing data is found again. */
    @Override public String id() {
        return files.rootUri().toString();
    }

    /** A text view of the {@code data} folder; reads give "" for missing files and writes replace atomically. */
    @Override public ITextFiles csvFiles() throws IOException {
        return files.csvFiles();
    }

    /** Reads the bookkeeping file after recovering any interrupted replacement of it; empty when it does not exist. */
    @Override public Optional<String> readMetadata(String folder, String name) throws IOException {
        return files.readMetadata(folder, name);
    }

    /** Replaces the bookkeeping file by staging a new document and renaming it over the old one, creating the folder if needed. */
    @Override public void writeMetadata(String folder, String name, String text) throws IOException {
        files.writeMetadata(folder, name, text);
    }

    /** Deletes the bookkeeping file; a file that is already gone is not an error. */
    @Override public void deleteMetadata(String folder, String name) throws IOException {
        files.deleteMetadata(folder, name);
    }

    /**
     * Copies the download into a hidden staging document in {@code Music} and renames it to its final name only after
     * the whole file was copied; a taken name gets a bracketed random suffix, so existing audio is never overwritten.
     */
    @Override public String copyAudio(File source) throws IOException {
        return files.copyAudio(source);
    }

    /** Opens the audio document for reading; paths outside {@code Music} or containing {@code ..} are rejected with an {@link IOException}. */
    @Override public InputStream openAudio(String audioPath) throws IOException {
        return files.openAudio(audioPath);
    }

    /** Walks {@code Music} recursively and returns the audio path of every non-empty mp3, m4a or webm file, skipping hidden staging files. */
    @Override public List<String> audioPaths() throws IOException {
        List<String> paths = new ArrayList<>();
        for (LibraryFiles.AudioFile audio : files.audioFiles()) {
            paths.add(AudioPaths.of(audio.path()));
        }
        return paths;
    }

    /**
     * Edits a staged copy in the app cache and publishes it over the original by renaming; the original is kept until
     * the publish succeeds and is restored on cancellation or failure. Cancellation is checked while copying.
     */
    @Override public boolean rewriteAudio(String audioPath, IAudioEdit edit, ICancellation cancellation)
            throws IOException, InterruptedException {
        synchronized (playlistLock) {
            return files.rewriteAudio(audioPath, edit, cancellation);
        }
    }

    /**
     * Finds the published playlist document. A SAF document URI is matched first, then the file name ignoring letter
     * case; when no document exists a previously saved id makes the call fail instead of creating a duplicate. An id in
     * the {@code ../Playlists/<file>} form (written by a desktop host) is looked up by its file name instead.
     */
    @Override public String existingPlaylist(String documentId, String filename) throws IOException {
        synchronized (playlistLock) {
            if (documentId.regionMatches(true, 0, PLAYLIST_PREFIX, 0, PLAYLIST_PREFIX.length())) {
                String saved = files.existingPlaylist("", documentId.substring(PLAYLIST_PREFIX.length()));
                return saved.isEmpty() ? files.existingPlaylist("", filename) : saved;
            }
            return files.existingPlaylist(documentId, filename);
        }
    }

    /** Writes the M3U text by staging and renaming (keeping the previous document until the rename succeeds) and returns the new document's URI as its id. */
    @Override public String writePlaylist(String filename, String text) throws IOException {
        synchronized (playlistLock) {
            return files.writePlaylist(filename, text);
        }
    }
}
