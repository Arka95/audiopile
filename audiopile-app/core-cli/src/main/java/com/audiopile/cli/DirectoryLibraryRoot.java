package com.audiopile.cli;

import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.interfaces.ILibraryRoot;
import com.audiopile.core.interfaces.ITextFiles;
import com.audiopile.core.metadata.AudioMetadata;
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

/** A {@link ILibraryRoot} backed by an ordinary directory containing Music, Playlists and data folders. */
final class DirectoryLibraryRoot implements ILibraryRoot {
    private static final String AUDIO_PREFIX = "../" + MUSIC + "/";
    private static final String PLAYLIST_PREFIX = "../" + PLAYLISTS + "/";

    private final Path root;

    DirectoryLibraryRoot(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    @Override public String id() {
        String uri = root.toUri().toString();
        return uri.endsWith("/") ? uri : uri + "/";
    }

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

    @Override public Optional<String> readMetadata(String folder, String name) throws IOException {
        Path file = directory(folder).resolve(name);
        return Files.isRegularFile(file) ? Optional.of(readText(file)) : Optional.empty();
    }

    @Override public void writeMetadata(String folder, String name, String text) throws IOException {
        writeText(directory(folder).resolve(name), text);
    }

    @Override public void deleteMetadata(String folder, String name) throws IOException {
        Files.deleteIfExists(directory(folder).resolve(name));
    }

    /** Copies through a hidden staging file so a half-copied download never appears in Music. */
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
        return AUDIO_PREFIX + name;
    }

    @Override public InputStream openAudio(String audioPath) throws IOException {
        return Files.newInputStream(audioFile(audioPath));
    }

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
                paths.add(AUDIO_PREFIX + music.relativize(file).toString().replace('\\', '/'));
            }
        }
        return paths;
    }

    /** Tags a staged copy and swaps it in, so the original stays intact if tagging fails. */
    @Override public void addMissingCoverArt(String audioPath, byte[] coverArt, ICancellation cancellation)
            throws Exception {
        Path audio = audioFile(audioPath);
        Path staged = Files.createTempFile(audio.getParent(), ".cover-art-", ".part");
        try {
            Files.copy(audio, staged, StandardCopyOption.REPLACE_EXISTING);
            cancellation.check();
            AudioMetadata.addMissingCoverArt(staged.toFile(), coverArt);
            replace(staged, audio);
        } finally {
            Files.deleteIfExists(staged);
        }
    }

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

    private Path audioFile(String audioPath) throws IOException {
        String normalized = audioPath.replace('\\', '/');
        if (!normalized.regionMatches(true, 0, AUDIO_PREFIX, 0, AUDIO_PREFIX.length())) {
            throw new IOException("The audio file must be inside the library Music folder.");
        }
        Path music = directory(MUSIC);
        Path file = music.resolve(normalized.substring(AUDIO_PREFIX.length())).normalize();
        if (!file.startsWith(music) || !Files.isRegularFile(file)) {
            throw new IOException("The audio file is unavailable.");
        }
        return file;
    }

    private static boolean isHidden(Path music, Path file) {
        for (Path part : music.relativize(file)) {
            if (part.toString().startsWith(".")) return true;
        }
        return false;
    }

    private static String readText(Path file) throws IOException {
        return Files.isRegularFile(file) ? Files.readString(file, StandardCharsets.UTF_8) : "";
    }

    private static void writeText(Path file, String text) throws IOException {
        Path staged = file.resolveSibling("." + file.getFileName() + "." + UUID.randomUUID() + ".part");
        try {
            Files.writeString(staged, text, StandardCharsets.UTF_8);
            replace(staged, file);
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    private static void replace(Path staged, Path target) throws IOException {
        try {
            Files.move(staged, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException unsupported) {
            Files.move(staged, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
