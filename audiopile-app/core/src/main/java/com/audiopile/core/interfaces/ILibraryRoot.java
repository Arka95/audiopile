package com.audiopile.core.interfaces;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Optional;

/**
 * The user's Audiopile folder, supplied by the host platform.
 *
 * <p>The folder holds three sub-folders: {@code Music} (audio files), {@code Playlists} (M3U files)
 * and {@code data} (CSV and JSON bookkeeping). An <em>audio path</em> is written the way playlists
 * refer to audio: {@code ../Music/<folder>/<file>} with {@code /} separators. Every method that takes or
 * returns an audio file uses that form. Playlist documents are identified by an opaque host-defined string.
 *
 * <p>Implemented by each host (the command-line host uses a plain directory). All methods block on file
 * I/O and may be called from import worker threads, never from a UI thread. Core serializes writes that
 * must not interleave, but the host must make each single write atomic: a reader or a crash must never
 * see a half-written file, and a failed write must leave the previous content intact.
 */
public interface ILibraryRoot {
    String MUSIC = "Music";
    String PLAYLISTS = "Playlists";
    String DATA = "data";

    /** Stable identity of this folder; it scopes the playlist store so libraries never share state. */
    String id();

    /** The CSV files in {@code data}; the returned view follows the {@link ITextFiles} contract (missing file reads as empty, writes replace atomically). */
    ITextFiles csvFiles() throws IOException;

    /**
     * Reads a bookkeeping file from {@code Music} or {@code data}; empty when it does not exist.
     *
     * @param folder {@link #MUSIC} or {@link #DATA}
     * @param name the file name inside that folder
     */
    Optional<String> readMetadata(String folder, String name) throws IOException;

    /** Replaces the bookkeeping file with the UTF-8 text as one atomic step, creating the folder when needed. */
    void writeMetadata(String folder, String name, String text) throws IOException;

    /** Removes the bookkeeping file; succeeds when it is already gone, so cleanup can be repeated. */
    void deleteMetadata(String folder, String name) throws IOException;

    /**
     * Copies a finished download into {@code Music} under a name that is not yet taken and returns its audio path.
     * The file must appear in {@code Music} only when completely copied, and an existing audio file is never overwritten.
     */
    String copyAudio(File source) throws IOException;

    /**
     * Opens an audio file for reading; the caller closes the stream.
     *
     * @param audioPath an audio path inside {@code Music}
     * @throws IOException if the path is outside {@code Music} or the file is unavailable
     */
    InputStream openAudio(String audioPath) throws IOException;

    /** The audio path of every audio file under {@code Music}; unfinished staging files and empty files are not listed. */
    List<String> audioPaths() throws IOException;

    /**
     * Applies a tag edit to a private copy of an audio file and replaces the file only if the edit changed it.
     *
     * @param edit changes the copy, which keeps the original's file extension
     * @param cancellation checked before the file is replaced; the original stays untouched on cancel or failure
     * @return whether the file was replaced
     */
    boolean rewriteAudio(String audioPath, IAudioEdit edit, ICancellation cancellation) throws Exception;

    /**
     * Returns the {@code ../Playlists/} path of an existing playlist document, or an empty string.
     *
     * @param documentId the document id saved earlier for the playlist, tried first
     * @param filename the file name a new document would get, tried second ignoring letter case
     */
    String existingPlaylist(String documentId, String filename) throws IOException;

    /** Writes a new M3U file in {@code Playlists} atomically and returns its {@code ../Playlists/} path. */
    String writePlaylist(String filename, String text) throws IOException;
}
