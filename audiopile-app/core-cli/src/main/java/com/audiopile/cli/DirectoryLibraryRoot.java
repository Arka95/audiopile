package com.audiopile.cli;

import com.audiopile.core.interfaces.AudioPaths;
import com.audiopile.core.interfaces.IAudioEdit;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.interfaces.ILibraryRoot;
import com.audiopile.core.interfaces.ITextFiles;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Command-line implementation of {@link ILibraryRoot} over an ordinary directory.
 *
 * <p>Responsible for locating (and creating) the {@code Music}, {@code Playlists} and {@code data}
 * sub-folders, copying downloaded audio in, listing it, and writing text files. Every write goes through
 * a hidden staging file in the destination folder and is then moved into place, so readers never see a
 * partial file. Not guarded by a lock: the CLI runs one import at a time.
 */
final class DirectoryLibraryRoot implements ILibraryRoot {
    private static final String PLAYLIST_PREFIX = "../" + PLAYLISTS + "/";

    private final Path root;

    /** Remembers the absolute, normalized root so later relative lookups and {@link #id()} are stable; nothing is created yet. */
    DirectoryLibraryRoot(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    /** Returns the root as a {@code file:} URI ending in {@code /}, so the same folder always yields the same store identity. */
    @Override public String id() {
        String uri = root.toUri().toString();
        return uri.endsWith("/") ? uri : uri + "/";
    }

    /** Returns a text-file view of the {@code data} folder; reads give "" for missing files and writes are atomic replaces. */
    @Override public ITextFiles csvFiles() throws IOException {
        Path data = directory(DATA);
        return new ITextFiles() {
            @Override public String read(String name) throws IOException {
                return readText(data.resolve(name));
            }

            @Override public void write(String name, String text) throws IOException {
                writeText(data.resolve(name), text);
            }
        };
    }

    /** Reads the UTF-8 file {@code name} from the folder (the folder is matched ignoring letter case); empty if it is not a regular file. */
    @Override public Optional<String> readMetadata(String folder, String name) throws IOException {
        Path file = directory(folder).resolve(name);
        return Files.isRegularFile(file) ? Optional.of(readText(file)) : Optional.empty();
    }

    /** Writes the file through a staged copy and an atomic move, creating the folder if needed. */
    @Override public void writeMetadata(String folder, String name, String text) throws IOException {
        writeText(directory(folder).resolve(name), text);
    }

    /** Deletes the file if present; a missing file is not an error, so callers may use it for idempotent cleanup. */
    @Override public void deleteMetadata(String folder, String name) throws IOException {
        Files.deleteIfExists(directory(folder).resolve(name));
    }

    /**
     * Copies through a hidden staging file so a half-copied download never appears in Music.
     * If the file name is taken, an 8-character random suffix in brackets is inserted before the extension
     * so an existing audio file is never overwritten; the staging file is always removed afterwards.
     */
    @Override public String copyAudio(File source) throws IOException {
        Path music = directory(MUSIC);
        String name = source.getName();
        if (Files.exists(music.resolve(name))) {
            int dot = name.lastIndexOf('.');
            if (dot < 0) dot = name.length();
            name = name.substring(0, dot) + " [" + UUID.randomUUID().toString().substring(0, 8) + "]"
                    + name.substring(dot);
        }
        Path staged = music.resolve(".download-" + UUID.randomUUID() + ".part");
        try {
            Files.copy(source.toPath(), staged);
            Files.move(staged, music.resolve(name));
        } finally {
            Files.deleteIfExists(staged);
        }
        return AudioPaths.of(name);
    }

    /** Opens the audio file for reading after {@link #audioFile} has confirmed the path stays inside Music; the caller closes the stream. */
    @Override public InputStream openAudio(String audioPath) throws IOException {
        return Files.newInputStream(audioFile(audioPath));
    }

    /**
     * Walks Music recursively and returns the audio path of every non-empty {@code .mp3}, {@code .m4a} or
     * {@code .webm} file. Files and folders whose name starts with a dot (staging files) are skipped.
     */
    @Override public List<String> audioPaths() throws IOException {
        Path music = directory(MUSIC);
        List<String> paths = new ArrayList<>();
        try (Stream<Path> files = Files.walk(music)) {
            for (Path file : (Iterable<Path>) files::iterator) {
                String name = file.getFileName().toString();
                if (!Files.isRegularFile(file) || isHidden(music, file) || Files.size(file) == 0
                        || !name.toLowerCase(Locale.ROOT).matches(".*\\.(mp3|m4a|webm)")) {
                    continue;
                }
                paths.add(AudioPaths.of(music.relativize(file).toString().replace('\\', '/')));
            }
        }
        return paths;
    }

    /**
     * Edits a staged copy and swaps it in, so the original stays intact if the edit fails. The copy keeps the file
     * extension, which selects the tag format; its leading dot keeps it out of {@link #audioPaths}.
     * Cancellation is checked before the edit and before the swap; any failure leaves the original untouched.
     */
    @Override public boolean rewriteAudio(String audioPath, IAudioEdit edit, ICancellation cancellation)
            throws Exception {
        Path audio = audioFile(audioPath);
        String name = audio.getFileName().toString();
        Path staged = Files.createTempFile(audio.getParent(), ".tags-", name.substring(name.lastIndexOf('.')));
        try {
            Files.copy(audio, staged, StandardCopyOption.REPLACE_EXISTING);
            cancellation.check();
            if (!edit.apply(staged.toFile())) return false;
            cancellation.check();
            replace(staged, audio);
            return true;
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    /**
     * Finds the playlist document: first by the stored {@code ../Playlists/} id if that file still exists,
     * then by file name ignoring letter case. Returns "" when neither matches.
     */
    @Override public String existingPlaylist(String documentId, String filename) throws IOException {
        Path playlists = directory(PLAYLISTS);
        if (documentId.startsWith(PLAYLIST_PREFIX) && Files.isRegularFile(playlists.resolve(
                documentId.substring(PLAYLIST_PREFIX.length())))) {
            return documentId;
        }
        try (Stream<Path> files = Files.list(playlists)) {
            return files.map(file -> file.getFileName().toString())
                    .filter(name -> name.equalsIgnoreCase(filename)).findFirst()
                    .map(name -> PLAYLIST_PREFIX + name).orElse("");
        }
    }

    /** Atomically writes (or replaces) the M3U file in Playlists and returns its {@code ../Playlists/<filename>} path. */
    @Override public String writePlaylist(String filename, String text) throws IOException {
        writeText(directory(PLAYLISTS).resolve(filename), text);
        return PLAYLIST_PREFIX + filename;
    }

    /** Reuses an existing folder whatever its letter case, so roots stay interchangeable between platforms. */
    private Path directory(String name) throws IOException {
        Files.createDirectories(root);
        try (Stream<Path> children = Files.list(root)) {
            Optional<Path> existing = children.filter(Files::isDirectory)
                    .filter(child -> child.getFileName().toString().equalsIgnoreCase(name)).findFirst();
            if (existing.isPresent()) return existing.get();
        }
        return Files.createDirectories(root.resolve(name));
    }

    /**
     * Resolves an audio path to a file under Music. Rejects paths without the {@code ../Music/} prefix and
     * paths that normalize outside Music (e.g. via {@code ..}), so playlist data cannot reach other files.
     */
    private Path audioFile(String audioPath) throws IOException {
        String normalized = audioPath.replace('\\', '/');
        if (!AudioPaths.isAudioPath(normalized)) {
            throw new IOException("The audio file must be inside the library Music folder.");
        }
        Path music = directory(MUSIC);
        Path file = music.resolve(AudioPaths.stripPrefix(normalized)).normalize();
        if (!file.startsWith(music) || !Files.isRegularFile(file)) {
            throw new IOException("The audio file is unavailable.");
        }
        return file;
    }

    /** True when any path segment below Music starts with a dot, which marks our own staging files. */
    private static boolean isHidden(Path music, Path file) {
        for (Path part : music.relativize(file)) {
            if (part.toString().startsWith(".")) return true;
        }
        return false;
    }

    /** Reads a UTF-8 file, returning "" when it does not exist (the {@link ITextFiles} contract). */
    private static String readText(Path file) throws IOException {
        return Files.isRegularFile(file) ? Files.readString(file, StandardCharsets.UTF_8) : "";
    }

    /** Writes UTF-8 text to a hidden sibling {@code .part} file, then {@link #replace}s the target with it; the staging file is removed on any outcome. */
    private static void writeText(Path file, String text) throws IOException {
        Path staged = file.resolveSibling("." + file.getFileName() + "." + UUID.randomUUID() + ".part");
        try {
            Files.writeString(staged, text, StandardCharsets.UTF_8);
            replace(staged, file);
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    /** Moves the staged file over the target atomically, falling back to a plain replacing move where the file system cannot do atomic moves. */
    private static void replace(Path staged, Path target) throws IOException {
        try {
            Files.move(staged, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException unsupported) {
            Files.move(staged, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
