package com.audiopile.app.data.storage;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import androidx.annotation.Nullable;
import com.audiopile.core.DeveloperOptions;
import com.audiopile.core.model.AudioSettings;
import com.audiopile.app.recommendations.RecommendationSettings;

public final class LibraryPreferences {
    private static final String PREFERENCES_NAME = "audiopile_preferences";
    private static final String KEY_LIBRARY_ROOT = "library_root_uri";
    private static final String KEY_REMOVED_DOWNLOADS = "removed_download_jobs";
    private static final String KEY_DOWNLOAD_COVER_ART = "download_album_art";
    private static final String KEY_RECOMMENDATIONS_ENABLED = "recommendations_enabled";
    private static final String KEY_RECOMMENDATION_COUNT = "recommendation_count";
    private static final String KEY_DATABASE_STAGING = "developer_database_staging";
    private static final String KEY_RECORD_PERFORMANCE = "developer_record_performance";

    private final SharedPreferences preferences;
    private final Context appContext;

    public LibraryPreferences(Context context) {
        appContext = context.getApplicationContext();
        preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE);
    }

    public void setLibraryRoot(Uri uri) {
        preferences.edit().putString(KEY_LIBRARY_ROOT, uri.toString()).apply();
    }

    @Nullable
    public Uri getLibraryRoot() {
        String value = preferences.getString(KEY_LIBRARY_ROOT, null);
        if (value != null) return Uri.parse(value);
        for (android.content.UriPermission permission : appContext.getContentResolver().getPersistedUriPermissions()) {
            if (!permission.isReadPermission() || !permission.isWritePermission()) continue;
            Uri uri = permission.getUri();
            try {
                if (isDefaultDocument(uri.getAuthority(),
                        android.provider.DocumentsContract.getTreeDocumentId(uri))) {
                    setLibraryRoot(uri);
                    return uri;
                }
            } catch (IllegalArgumentException ignored) {
                // Only an already-granted internal Audiopile tree is a usable implicit default.
            }
        }
        return null;
    }

    static boolean isDefaultDocument(String authority, String documentId) {
        return "com.android.externalstorage.documents".equals(authority)
                && "primary:Audiopile".equalsIgnoreCase(documentId);
    }

    public static Uri defaultRootUri() {
        return android.provider.DocumentsContract.buildDocumentUri(
                "com.android.externalstorage.documents", "primary:Audiopile");
    }

    public int getMaxParallelDownloads() {
        return com.audiopile.core.importing.DownloadBatches.limit(preferences.getInt(
                "max_parallel_downloads", com.audiopile.core.importing.DownloadBatches.DEFAULT_PARALLEL));
    }

    public void setMaxParallelDownloads(int maximum) {
        preferences.edit().putInt("max_parallel_downloads",
                com.audiopile.core.importing.DownloadBatches.limit(maximum)).apply();
    }

    public AudioSettings getAudioSettings() {
        return AudioSettings.restore(preferences.getString("preferred_audio_format", "m4a"),
                preferences.getInt("preferred_audio_bitrate", AudioSettings.DEFAULT_BITRATE),
                preferences.getBoolean(KEY_DOWNLOAD_COVER_ART, false));
    }

    /** Read validated recommendation defaults, tolerating corrupt or older preference types. */
    public RecommendationSettings getRecommendationSettings() {
        boolean enabled = true;
        int count = RecommendationSettings.DEFAULT_COUNT;
        try { enabled = preferences.getBoolean(KEY_RECOMMENDATIONS_ENABLED, true); }
        catch (ClassCastException invalid) { /* Keep the established default. */ }
        try { count = preferences.getInt(KEY_RECOMMENDATION_COUNT, RecommendationSettings.DEFAULT_COUNT); }
        catch (ClassCastException invalid) { /* Keep the established default. */ }
        return RecommendationSettings.restore(enabled, count);
    }

    /** Persist validated display choices without cancelling permanent jobs or deleting temporary audio. */
    public void setRecommendationSettings(RecommendationSettings settings) {
        preferences.edit().putBoolean(KEY_RECOMMENDATIONS_ENABLED, settings.enabled())
                .putInt(KEY_RECOMMENDATION_COUNT, settings.trackCount()).apply();
    }

    /** Observe only recommendation preferences and return the exact listener's lifecycle cleanup. */
    public Runnable observeRecommendationSettings(java.util.function.Consumer<RecommendationSettings> observer) {
        SharedPreferences.OnSharedPreferenceChangeListener listener = (store, key) -> {
            if (KEY_RECOMMENDATIONS_ENABLED.equals(key) || KEY_RECOMMENDATION_COUNT.equals(key)) {
                observer.accept(getRecommendationSettings());
            }
        };
        preferences.registerOnSharedPreferenceChangeListener(listener);
        return () -> preferences.unregisterOnSharedPreferenceChangeListener(listener);
    }

    /** Persist validated source preferences for subsequent jobs without modifying current downloads.
     * Immutable settings prevent audio or cover art preference changes midway through a job.
     */
    public void setAudioSettings(AudioSettings settings) {
        preferences.edit().putString("preferred_audio_format", settings.format().extension())
                .putInt("preferred_audio_bitrate", settings.bitrateKbps())
                .putBoolean(KEY_DOWNLOAD_COVER_ART, settings.downloadCoverArt()).apply();
    }

    /**
     * Reads the Developer options that the all-playlists Sync passes to core; both are off until switched on, which
     * is also what a missing or wrongly typed value reads as.
     */
    public DeveloperOptions getDeveloperOptions() {
        return developerOptions(preferences);
    }

    /** Reads both Developer option switches from {@code source} with the default off for a missing or corrupt value. */
    static DeveloperOptions developerOptions(SharedPreferences source) {
        return new DeveloperOptions(flag(source, KEY_DATABASE_STAGING), flag(source, KEY_RECORD_PERFORMANCE));
    }

    private static boolean flag(SharedPreferences source, String key) {
        try { return source.getBoolean(key, false); }
        catch (ClassCastException invalid) { return false; }
    }

    /** Persists the Developer options for the next Sync; a running job keeps the options it started with. */
    public void setDeveloperOptions(DeveloperOptions options) {
        preferences.edit().putBoolean(KEY_DATABASE_STAGING, options.databaseStaging())
                .putBoolean(KEY_RECORD_PERFORMANCE, options.recordPerformance()).apply();
    }

    public java.util.Set<String> getRemovedDownloadJobs() {
        return java.util.Set.copyOf(preferences.getStringSet(KEY_REMOVED_DOWNLOADS, java.util.Set.of()));
    }

    /** Persist removal by logical job identity so older retry attempts cannot reappear.
     * Undo removes the identity from this set without changing WorkManager or library files.
     */
    public void setDownloadJobRemoved(String identity, boolean removed) {
        java.util.Set<String> identities = new java.util.HashSet<>(getRemovedDownloadJobs());
        if (removed) identities.add(identity); else identities.remove(identity);
        preferences.edit().putStringSet(KEY_REMOVED_DOWNLOADS, identities).apply();
    }
}
