package com.audiopile.core.store;

import com.audiopile.core.model.StableIds;
import com.audiopile.core.interfaces.ILibraryRoot;
import com.audiopile.core.interfaces.IStateStore;
import java.io.IOException;
import java.util.HashSet;
import java.util.Set;
/**
 * Application-private record, kept in an {@link IStateStore}, of every portable CSV version this device wrote
 * to each library root.
 *
 * <p>Per-file content hashes let a half-finished export still be recognised as device-owned, not as "edited
 * elsewhere". State keys are {@code hash(root id):file:kind} with kinds {@code last} (last completed hash),
 * {@code pending} (hashes written or about to be written), {@code phone} (device fingerprint) and
 * {@code dirty} (device changes not yet exported).
 */
public final class PortableStoreExport {
    private final IStateStore state;

    public PortableStoreExport(IStateStore state) {
        this.state = state;
    }

    public static String hash(String text) {
        return StableIds.hash(text);
    }

    /**
     * Adds the hash of a file version to the pending set before that version is written, and commits the state
     * store. If the write is interrupted, the on-disk text is still recognised as ours by {@link #ownedByDevice}.
     */
    public void beginWrite(ILibraryRoot root, String file, String textHash) throws IOException {
        Set<String> pending = new HashSet<>(state.strings(key(root, file, "pending")));
        pending.add(textHash);
        state.edit().putStrings(key(root, file, "pending"), pending).commit();
    }

    /**
     * Records a complete, consistent drive store: sets both last-written hashes and the device fingerprint, and
     * clears the pending sets and the dirty flag, all in one editor commit so no half-updated state is visible.
     */
    public void commit(ILibraryRoot root, String playlistsHash, String tracksHash, String deviceFingerprint)
            throws IOException {
        state.edit()
                .putString(key(root, CsvPlaylistStore.PLAYLIST_FILE, "last"), playlistsHash)
                .putString(key(root, CsvPlaylistStore.TRACK_FILE, "last"), tracksHash)
                .putString(key(root, "", "phone"), deviceFingerprint)
                .remove(key(root, CsvPlaylistStore.PLAYLIST_FILE, "pending"))
                .remove(key(root, CsvPlaylistStore.TRACK_FILE, "pending"))
                .remove(key(root, "", "dirty"))
                .commit();
    }

    /** Persists local divergence before the database changes so a later drive refresh cannot discard it; does nothing if already marked. */
    void markDirty(ILibraryRoot root) throws IOException {
        String key = key(root, "", "dirty");
        if (!state.flag(key)) state.edit().putFlag(key, true).commit();
    }

    boolean isDirty(ILibraryRoot root) {
        return state.flag(key(root, "", "dirty"));
    }

    /**
     * Returns the fingerprint of the store this device last exported for the root: the saved value if present,
     * otherwise one derived from the last-written file hashes (older state), otherwise {@code null} when this
     * device has never exported.
     */
    String deviceFingerprint(ILibraryRoot root) {
        String saved = state.string(key(root, "", "phone"));
        if (saved != null) return saved;
        String playlists = state.string(key(root, CsvPlaylistStore.PLAYLIST_FILE, "last"));
        String tracks = state.string(key(root, CsvPlaylistStore.TRACK_FILE, "last"));
        return playlists == null || tracks == null ? null : PlaylistStores.fingerprint(playlists, tracks);
    }

    /** True when each drive file is a version this device wrote, completely or as part of an interrupted export. */
    public boolean ownedByDevice(ILibraryRoot root, String playlistsHash, String tracksHash) {
        return owned(root, CsvPlaylistStore.PLAYLIST_FILE, playlistsHash)
                && owned(root, CsvPlaylistStore.TRACK_FILE, tracksHash);
    }

    /** Looks up one file's last and pending hashes in the state store and tests the text hash against them. */
    private boolean owned(ILibraryRoot root, String file, String textHash) {
        return owns(textHash, state.string(key(root, file, "last")), state.strings(key(root, file, "pending")));
    }

    /** True when the hash equals the last completed version or is one of the pending (possibly interrupted) versions. */
    static boolean owns(String textHash, String lastHash, Set<String> pendingHashes) {
        return textHash.equals(lastHash) || pendingHashes.contains(textHash);
    }

    /** Builds a state key scoped to one library root, hashing the root id so it is safe as a key; {@code file} is empty for root-wide kinds. */
    private static String key(ILibraryRoot root, String file, String kind) {
        // The "phone" kind is a saved name: existing installs already store fingerprints under it.
        return StableIds.hash(root.id()) + ":" + file + ":" + kind;
    }
}
