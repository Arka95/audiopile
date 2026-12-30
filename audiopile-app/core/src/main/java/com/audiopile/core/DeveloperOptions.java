package com.audiopile.core;

/**
 * Opt-in developer switches of the multi-playlist import job. Both default to off, so a normal run uses an
 * in-memory staging and opens no extra database. The third developer switch, the SQLite Store backend, is
 * already {@link PlaylistImportJob.Options#backend()}.
 *
 * @param databaseStaging keep the parsed playlists in the {@code import-staging} database instead of memory
 * @param recordPerformance record job and download timings in the {@code performance-stats} database
 */
public record DeveloperOptions(boolean databaseStaging, boolean recordPerformance) {
    /** Both switches off. */
    public static final DeveloperOptions OFF = new DeveloperOptions(false, false);
}
