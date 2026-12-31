package com.audiopile.core.library;

import java.io.IOException;
import java.util.Arrays;
import java.util.UUID;
/**
 * Replaces a text document in a folder so that a crash or failure at any step leaves either the old or the new
 * complete document, never a partial one.
 *
 * <p>Sequence: write the new bytes to a hidden pending file, read them back to verify, rename the current
 * document to a backup name, rename the pending file into place, then delete the backup. {@code recover} undoes
 * an interrupted run on the next access. Storage-agnostic through {@link IFiles}, because hosts differ in whether
 * rename is atomic or supported at all. Not thread-safe; callers serialize access per document name.
 *
 * @param <D> the host's file handle type
 */
public final class SafeTextReplacement<D> {
    /** File operations the host provides; all may block, and {@code rename} returns false when the host cannot rename safely. */
    public interface IFiles<D> {
        /** Returns the file with this name in the folder, or null if absent. */
        D find(String name) throws IOException;
        /** Creates an empty file with this name (the host may adjust it, see {@link #name}) and returns it, or null on failure. */
        D create(String name) throws IOException;
        /** Returns the file's actual current name. */
        String name(D file) throws IOException;
        /** Overwrites the file with the bytes. */
        void write(D file, byte[] bytes) throws IOException;
        /** Reads the file's complete bytes. */
        byte[] read(D file) throws IOException;
        /** Renames the file within its folder; returns false if the host refuses. */
        boolean rename(D file, String name) throws IOException;
        /** Deletes the file. */
        void delete(D file) throws IOException;
    }

    /** Name prefix of the backup an interrupted replacement leaves behind. */
    public static final String BACKUP = ".audiopile-previous-";
    private final IFiles<D> files;

    /** Creates a replacer that performs its file operations through the host's {@code files}. */
    public SafeTextReplacement(IFiles<D> files) { this.files = files; }

    /**
     * Repairs the state left by an interrupted replacement of {@code name}. If only the backup exists it is
     * renamed back; if the document exists too, the backup is stale and is deleted. A failed rename leaves the
     * backup intact so recovery can be attempted again.
     */
    public void recover(String name) throws IOException {
        D previous = files.find(BACKUP + name);
        if (previous == null) return;
        if (files.find(name) == null) {
            if (!files.rename(previous, name)) throw new IOException("Unable to recover the previous document.");
        } else {
            files.delete(previous);
        }
    }

    /**
     * Publishes {@code bytes} as the document {@code name}: recover first, stage and verify the complete bytes,
     * back up the current document, rename the staged file into place, then delete the backup (best effort). The
     * thread's interrupt flag is checked between steps so cancellation never lands mid-swap. On any failure the
     * previous document is restored and the staged file removed; cleanup errors are added as suppressed.
     *
     * @return the handle of the newly published document
     * @throws IOException if staging, verification or a rename fails
     */
    public D write(String name, byte[] bytes) throws IOException {
        recover(name);
        D prior = files.find(name);
        String pendingName = ".pending-" + UUID.randomUUID();
        D pending = files.create(pendingName);
        if (pending == null) throw new IOException("Unable to stage library metadata.");
        pendingName = files.name(pending);
        boolean published = false;
        Throwable failure = null;
        try {
            files.write(pending, bytes);
            if (Thread.currentThread().isInterrupted()) throw new IOException("Document replacement interrupted.");
            if (!Arrays.equals(bytes, files.read(pending))) throw new IOException("Incomplete staged document.");
            if (Thread.currentThread().isInterrupted()) throw new IOException("Document replacement interrupted.");
            if (prior != null && !files.rename(prior, BACKUP + name)) {
                throw new IOException("The provider does not support safe document replacement.");
            }
            if (Thread.currentThread().isInterrupted()) throw new IOException("Document replacement interrupted.");
            if (!files.rename(pending, name)) throw new IOException("Unable to publish library metadata.");
            published = true;
            if (prior != null) {
                try { files.delete(prior); } catch (IOException | RuntimeException ignored) {
                    // The next read can remove the retained recovery copy.
                }
            }
            return pending;
        } catch (IOException | RuntimeException | Error error) {
            failure = error;
            throw error;
        } finally {
            if (!published) {
                try {
                    recover(name);
                    D leftover = pendingName == null ? null : files.find(pendingName);
                    if (leftover != null) files.delete(leftover);
                } catch (IOException | RuntimeException cleanup) {
                    if (failure != null) failure.addSuppressed(cleanup); else throw cleanup;
                }
            }
        }
    }
}
