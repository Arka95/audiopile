package com.audiopile.app.host;

import android.content.Context;
import android.net.Uri;

import com.audiopile.app.data.storage.LibraryFiles;
import com.audiopile.core.PlaylistImportJob;

import java.io.File;
import java.io.IOException;

/**
 * Builds the {@link PlaylistImportJob.Host} that lets core import playlists on Android.
 *
 * <p>Responsible only for wiring the Android adapters: the library folder ({@link AndroidLibraryRoot}), the
 * developer databases ({@link AndroidStoreDatabases}, opened only when a developer option is on), the WebView
 * browser and a work folder in the app cache. The Store itself is CSV and lives in the library folder.
 * Cancellation and progress are per-run arguments of {@code PlaylistImportJob.run}, so the caller supplies them.
 */
public final class AndroidImportHost {
    /** Cache sub-folder for temporary downloads, the one the earlier importer used. */
    static final String WORK_DIRECTORY = "audiopile-import";

    private AndroidImportHost() {}

    /**
     * Opens the library tree and returns a host for it.
     *
     * @param libraryRoot the tree URI the user granted
     * @param playlistLock monitor that serializes playlist edits between imports and the UI (the playlist repository)
     * @throws IOException if the tree is not a reachable, writable directory
     */
    public static PlaylistImportJob.Host create(Context context, Uri libraryRoot, Object playlistLock)
            throws IOException {
        return create(context, new LibraryFiles(context, libraryRoot), playlistLock);
    }

    /** Builds the host around already opened library access, so a caller that holds one does not open the tree twice; nothing blocks here. */
    public static PlaylistImportJob.Host create(Context context, LibraryFiles files, Object playlistLock) {
        Context application = context.getApplicationContext();
        return new PlaylistImportJob.Host(
                new AndroidLibraryRoot(files, playlistLock),
                new AndroidStoreDatabases(application),
                new WebViewBrowserSessionFactory(application),
                new File(application.getCacheDir(), WORK_DIRECTORY));
    }
}
