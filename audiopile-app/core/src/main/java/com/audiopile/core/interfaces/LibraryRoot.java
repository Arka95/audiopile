package com.audiopile.core.interfaces;

import com.audiopile.core.importing.Cancellation;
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
 */
public interface LibraryRoot {
    String MUSIC = "Music";
    String PLAYLISTS = "Playlists";
    String DATA = "data";

    /** Stable identity of this folder; it scopes the playlist store so libraries never share state. */
    String id();

    /** The CSV files in {@code data}. */
    TextFiles csvFiles() throws IOException;

    /** Reads a bookkeeping file from {@code Music} or {@code data}; empty when it does not exist. */
    Optional<String> readMetadata(String folder, String name) throws IOException;

    void writeMetadata(String folder, String name, String text) throws IOException;

    void deleteMetadata(String folder, String name) throws IOException;

    /** Copies a finished download into {@code Music} under a name that is not yet taken and returns its audio path. */
    String copyAudio(File source) throws IOException;

    InputStream openAudio(String audioPath) throws IOException;

    /** The audio path of every audio file under {@code Music}. */
    List<String> audioPaths() throws IOException;

    /** Embeds cover art into an audio file that has none, replacing the file only if tagging succeeds. */
    void addMissingCoverArt(String audioPath, byte[] coverArt, Cancellation cancellation) throws Exception;

    /** Returns the {@code ../Playlists/} path of an existing playlist document, or an empty string. */
    String existingPlaylist(String documentId, String filename) throws IOException;

    /** Writes a new M3U file in {@code Playlists} and returns its {@code ../Playlists/} path. */
    String writePlaylist(String filename, String text) throws IOException;
}
