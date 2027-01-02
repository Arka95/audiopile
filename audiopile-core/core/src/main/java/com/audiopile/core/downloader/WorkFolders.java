package com.audiopile.core.downloader;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Deletes the temporary folders that downloads create inside a job's work directory.
 * Responsible for removing a finished download's folder and the folders left by a process that ended
 * mid-download. Other files in the work directory are left alone and symbolic links are never followed.
 */
public final class WorkFolders {
    static final long ABANDONED_MILLIS = TimeUnit.DAYS.toMillis(1);
    // The names given by YouTubeAudioDownloader (run hash and UUID) and CoverArtLoader.Cache (random number).
    private static final Pattern OWNED = Pattern.compile("audiopile-[0-9a-f]{16}-[0-9a-f-]{36}|cover-art-\\d+");

    private WorkFolders() {}

    /**
     * Deletes download folders in {@code workDirectory} unchanged for a day, which no running job still uses.
     * Best effort: a folder that cannot be deleted is left for the next job and never fails this one.
     */
    public static void deleteAbandoned(File workDirectory, long now) {
        File[] folders = workDirectory.listFiles(file -> OWNED.matcher(file.getName()).matches());
        if (folders == null) return;
        for (File folder : folders) {
            long modified = folder.lastModified();
            if (modified <= 0 || now - modified <= ABANDONED_MILLIS) continue;
            try {
                delete(folder);
            } catch (IOException | RuntimeException kept) {
                // The next job tries again.
            }
        }
    }

    /** Deletes a folder and everything in it, removing links themselves rather than their targets; a missing folder is fine. */
    public static void delete(File folder) throws IOException {
        if (!Files.exists(folder.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;
        Files.walkFileTree(folder.toPath(), new SimpleFileVisitor<>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override public FileVisitResult postVisitDirectory(Path visited, IOException failure) throws IOException {
                if (failure != null) throw failure;
                Files.delete(visited);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}