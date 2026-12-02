package com.audiopile.app.data.storage;

import java.io.IOException;
import java.util.Arrays;
import java.util.UUID;

/** Stages and verifies a text document while retaining a recoverable previous version. */
final class SafeTextReplacement<D> {
    interface Files<D> {
        D find(String name) throws IOException;
        D create(String name) throws IOException;
        String name(D file) throws IOException;
        void write(D file, byte[] bytes) throws IOException;
        byte[] read(D file) throws IOException;
        boolean rename(D file, String name) throws IOException;
        void delete(D file) throws IOException;
    }

    private static final String BACKUP = ".audiopile-previous-";
    private final Files<D> files;

    SafeTextReplacement(Files<D> files) { this.files = files; }

    /** Restore an interrupted rename or discard a backup after successful publication.
     * A failed restore leaves the backup intact for another recovery attempt.
     */
    void recover(String name) throws IOException {
        D previous = files.find(BACKUP + name);
        if (previous == null) return;
        if (files.find(name) == null) {
            if (!files.rename(previous, name)) throw new IOException("Unable to recover the previous document.");
        } else {
            files.delete(previous);
        }
    }

    /** Verify complete staged bytes before renaming either document.
     * Failure retains or restores the previous document and preserves cleanup failures.
     */
    D write(String name, byte[] bytes) throws IOException {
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
