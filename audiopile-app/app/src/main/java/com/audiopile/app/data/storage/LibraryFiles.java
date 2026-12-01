package com.audiopile.app.data.storage;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;

import androidx.documentfile.provider.DocumentFile;

import com.audiopile.app.data.catalog.CsvCatalogStore;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** SAF access to the selected Audiopile root: Music, Playlists and data, without broad storage access. */
public final class LibraryFiles {
    public record AudioFile(String path, DocumentFile document) {}
    private final ContentResolver resolver;
    private final DocumentFile root;

    public LibraryFiles(Context context, Uri rootUri) throws IOException {
        resolver = context.getApplicationContext().getContentResolver();
        root = DocumentFile.fromTreeUri(context, rootUri);
        if (root == null || !root.exists() || !root.isDirectory() || !root.canWrite()) {
            throw new IOException("Choose a writable Audiopile directory.");
        }
    }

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

    public CsvCatalogStore.Files csvFiles() throws IOException {
        DocumentFile data = directory("data");
        return new CsvCatalogStore.Files() {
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

    public void writeDiagnostic(String runId, String text) throws IOException {
        DocumentFile data = directory("data");
        writeText(data, "import-" + runId + ".metrics.json", text, "application/json");
        List<DocumentFile> records = new ArrayList<>();
        for (DocumentFile file : data.listFiles()) {
            if (file.getName() != null
                    && file.getName().matches("import-[0-9a-f-]{36}\\.metrics\\.json")) records.add(file);
        }
        records.sort(java.util.Comparator.comparingLong(DocumentFile::lastModified).reversed());
        for (int index = 20; index < records.size(); index++) records.get(index).delete();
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

    public String writePlaylist(String name, String text) throws IOException {
        return writeText(directory("Playlists"), name, text, "audio/x-mpegurl").getUri().toString();
    }

    public String playlistName(String documentUri, String fallback) throws IOException {
        if (!documentUri.isBlank()) {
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

    /** Copy a complete, tagged source audio file into the configured Music directory.
     * Publish only after a staged copy succeeds; existing files are never overwritten.
     */
    public String copyAudio(File source) throws IOException {
        DocumentFile music = directory("Music");
        String name = source.getName();
        if (child(music, name) != null) {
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
    private DocumentFile writeText(
            DocumentFile directory, String name, String text, String mime) throws IOException {
        recoverPrevious(directory, name);
        DocumentFile prior = child(directory, name);
        DocumentFile temporary = directory.createFile(mime, ".pending-" + UUID.randomUUID());
        if (temporary == null) {
            throw new IOException("Unable to stage library metadata.");
        }
        String backup = ".audiopile-previous-" + name;
        boolean priorRenamed = false;
        boolean committed = false;
        try {
            try (OutputStream output = resolver.openOutputStream(temporary.getUri(), "wt")) {
                if (output == null) {
                    throw new IOException("Unable to write library metadata.");
                }
                output.write(text.getBytes(StandardCharsets.UTF_8));
                output.flush();
            }
            if (prior != null) {
                priorRenamed = prior.renameTo(backup);
                if (!priorRenamed) {
                    throw new IOException("The selected provider does not support safe document replacement.");
                }
            }
            if (!temporary.renameTo(name)) {
                throw new IOException("Unable to publish library metadata.");
            }
            committed = true;
            if (prior != null) {
                prior.delete();
            }
            return temporary;
        } finally {
            if (!committed) {
                temporary.delete();
                if (priorRenamed && prior != null) {
                    prior.renameTo(name);
                }
            }
        }
    }

    private static void recoverPrevious(DocumentFile directory, String name) throws IOException {
        DocumentFile previous = child(directory, ".audiopile-previous-" + name);
        if (previous == null) {
            return;
        }
        if (child(directory, name) == null) {
            if (!previous.renameTo(name)) {
                throw new IOException("Unable to recover an interrupted metadata replacement.");
            }
        } else {
            previous.delete();
        }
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

    private static DocumentFile child(DocumentFile parent, String name) {
        for (DocumentFile file : parent.listFiles()) {
            if (name.equalsIgnoreCase(file.getName())) {
                return file;
            }
        }
        return null;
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
}
