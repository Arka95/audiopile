package com.audiopile.core.store;

import com.audiopile.core.model.StableIds;
import com.audiopile.core.interfaces.ILibraryRoot;
import com.audiopile.core.interfaces.IStateStore;
import java.io.IOException;
import java.util.HashSet;
import java.util.Set;
/** Application-private record of every portable CSV version this device wrote to each library root.
 * Per-file hashes let a half-finished export still be recognised as device-owned, not "edited elsewhere".
 */
public final class PortableStoreExport {
    private final IStateStore state;

    public PortableStoreExport(IStateStore state) {
        this.state = state;
    }

    public static String hash(String text) {
        return StableIds.hash(text);
    }

    /** Remember a file version before it is written, so an interrupted export stays recognisable. */
    public void beginWrite(ILibraryRoot root, String file, String textHash) throws IOException {
        Set<String> pending = new HashSet<>(state.strings(key(root, file, "pending")));
        pending.add(textHash);
        state.edit().putStrings(key(root, file, "pending"), pending).commit();
    }

    /** Record a complete, consistent drive store and drop older pending versions. */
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

    /** Persist local divergence before changing the database so a later drive refresh cannot discard it. */
    void markDirty(ILibraryRoot root) throws IOException {
        String key = key(root, "", "dirty");
        if (!state.flag(key)) state.edit().putFlag(key, true).commit();
    }

    boolean isDirty(ILibraryRoot root) {
        return state.flag(key(root, "", "dirty"));
    }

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

    private boolean owned(ILibraryRoot root, String file, String textHash) {
        return owns(textHash, state.string(key(root, file, "last")), state.strings(key(root, file, "pending")));
    }

    static boolean owns(String textHash, String lastHash, Set<String> pendingHashes) {
        return textHash.equals(lastHash) || pendingHashes.contains(textHash);
    }

    // The "phone" kind is a saved name: Android installs already store fingerprints under it.
    private static String key(ILibraryRoot root, String file, String kind) {
        return StableIds.hash(root.id()) + ":" + file + ":" + kind;
    }
}
