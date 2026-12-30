package com.audiopile.app.host;

import android.content.Context;
import android.net.Uri;

import com.audiopile.app.data.storage.LibraryFiles;
import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.store.CsvPlaylistStore;

import java.io.IOException;

/**
 * Opens the playlist Store of the selected library for the app's own screens and actions.
 *
 * <p>The Store is the remote-playlist sync state (fetched playlist URLs, Tracks and which Audio is downloaded) that
 * import jobs read and write. It is kept only as the two portable CSV files in the library's {@code data} folder, so
 * opening it never touches a database. Static and stateless; each call returns a new store that the caller closes.
 */
public final class AndroidPlaylistStores {
    private AndroidPlaylistStores() {}

    /**
     * Opens the CSV Store through the Storage Access Framework tree. Both CSV files are read in full when the store is
     * created and every later change is written straight back, so there is no separate export step. Blocks on provider
     * I/O: call from a worker thread. Throws {@link IOException} when the tree is unavailable or a CSV file is invalid.
     */
    public static IPlaylistStore open(Context context, Uri root) throws IOException {
        return new CsvPlaylistStore(new AndroidTextFiles(new LibraryFiles(context, root).csvFiles()));
    }
}
