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
 * <p>Responsible only for wiring the Android adapters: the library folder ({@link AndroidLibraryRoot}), the SQLite
 * store files ({@link AndroidStoreDatabases}), the saved export state ({@link SharedPreferencesStateStore} over the
 * preference file the app already uses for it), the WebView browser and a work folder in the app cache.
 * Cancellation and progress are per-run arguments of {@code PlaylistImportJob.run}, so the caller supplies them.
 */
public final class AndroidImportHost {
    /** Preference file that holds the portable-export record; the same file and keys earlier app versions wrote. */
    static final String EXPORT_STATE_PREFERENCES = "audiopile_portable_catalog_exports_v2";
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
                new SharedPreferencesStateStore(
                        application.getSharedPreferences(EXPORT_STATE_PREFERENCES, Context.MODE_PRIVATE)),
                new WebViewBrowserSessionFactory(application),
                new File(application.getCacheDir(), WORK_DIRECTORY));
    }
}
