package com.audiopile.app.data.catalog;

import android.content.ContentValues;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.audiopile.app.importing.RemoteTrack;

import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/** An opted-in, private synthetic v2 database verifies migration without changing the user's catalog. */
@RunWith(AndroidJUnit4.class)
public class ArtworkCatalogMigrationTest {
    @Test public void versionTwoMigrationPreservesCheckpointsAndPersistsOptionalArtwork() throws Exception {
        Assume.assumeTrue("Requires explicit generated-fixture cleanup approval.",
                Boolean.parseBoolean(InstrumentationRegistry.getArguments().getString("allow_artwork_files")));
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File directory = Files.createTempDirectory(context.getCacheDir().toPath(), "artwork-catalog-").toFile();
        File database = new File(directory, "fixture.sqlite");
        CatalogPlaylist playlist = new CatalogPlaylist("https://music.amazon.in/playlists/FIXTURE",
                "Fixture", "content://fixture/playlist", true, 1, 123);
        RemoteTrack track = new RemoteTrack("ID", "Title", "Artist", "Album", 1, 200, "");
        CatalogSong original = CatalogSong.pending("key", playlist.url(), track).beginAttempt("original-run")
                .completed("video", "../Music/original.m4a").markPublished();
        List<String> legacy = CatalogColumns.SONGS.stream().filter(field -> !field.contains("artwork")).toList();
        List<String> legacyPlaylists = CatalogColumns.PLAYLISTS.stream()
                .filter(field -> !field.equals("last_synced_at")).toList();
        try {
            try (SQLiteDatabase old = SQLiteDatabase.openOrCreateDatabase(database, null)) {
                old.execSQL(schema("playlists", legacyPlaylists, "playlist_url", ""));
                old.execSQL(schema("songs", legacy, "song_key", ", identity TEXT NOT NULL"));
                old.insertOrThrow("playlists", null, values(CatalogColumns.row(playlist), legacyPlaylists));
                ContentValues song = values(CatalogColumns.row(original, playlist.name()), legacy);
                song.put("identity", track.identity());
                old.insertOrThrow("songs", null, song);
                old.setVersion(2);
            }
            CatalogSong enriched = original.withArtwork(track.withArtwork(
                    "https://images.example/song.jpg", "https://images.example/playlist.jpg"));
            try (SqliteCatalogStore migrated = new SqliteCatalogStore(context, database.getAbsolutePath())) {
                assertEquals(playlist, migrated.playlist(playlist.url()));
                assertEquals(List.of(original), migrated.songs(playlist.url()));
                migrated.putSong(enriched);
                migrated.putPlaylist(playlist.withLastSyncedAt(456));
            }
            try (SqliteCatalogStore reopened = new SqliteCatalogStore(context, database.getAbsolutePath())) {
                assertEquals(List.of(enriched), reopened.songs(playlist.url()));
                assertEquals(enriched, reopened.downloaded(track));
                assertEquals(456, reopened.playlist(playlist.url()).lastSyncedAt());
            }
        } finally {
            SQLiteDatabase.deleteDatabase(database);
            Files.deleteIfExists(directory.toPath());
        }
    }

    private static ContentValues values(Map<String, String> row, List<String> columns) {
        ContentValues values = new ContentValues();
        for (String column : columns) values.put(column, row.get(column));
        return values;
    }

    private static String schema(String table, List<String> fields, String primary, String extra) {
        return "CREATE TABLE " + table + " (" + String.join(",", fields.stream().map(field ->
                field + " TEXT NOT NULL" + (field.equals(primary) ? " PRIMARY KEY" : "")).toList()) + extra + ")";
    }
}
