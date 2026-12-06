package com.audiopile.app.data.storage;

import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.audiopile.app.data.model.LibraryTrack;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Map;

import static org.junit.Assert.assertEquals;

/** Exercises index migration and metadata backfill in memory without touching library files or the user's database. */
@RunWith(AndroidJUnit4.class)
public class LibraryIndexStoreTest {
    @Test public void migrationPreservesRowsAndBackfillUpdatesTheSamePathWithoutDuplicates() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var helper = new SQLiteOpenHelper(context, null, null, 2) {
            @Override public void onCreate(SQLiteDatabase db) {
                db.execSQL("CREATE TABLE library_songs(root TEXT NOT NULL,path TEXT NOT NULL," +
                        "display_name TEXT NOT NULL,library_path TEXT NOT NULL,title TEXT NOT NULL," +
                        "artist TEXT NOT NULL,size INTEGER NOT NULL,modified INTEGER NOT NULL,PRIMARY KEY(root,path))");
                db.execSQL("CREATE TABLE library_index_state(root TEXT PRIMARY KEY NOT NULL,generation INTEGER NOT NULL)");
                db.execSQL("INSERT INTO library_songs VALUES('root','../Music/song.mp3','Song'," +
                        "'Music/song.mp3','Song','Artist',123,456)");
                db.execSQL("INSERT INTO library_index_state VALUES('root',9)");
                try (var migration = new LibraryIndexStore.Helper(context)) {
                    migration.onUpgrade(db, 1, 2);
                }
            }
            @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {}
        };
        try (var index = new LibraryIndexStore(helper)) {
            var previous = index.entries("root");
            var old = previous.get("../Music/song.mp3");
            assertEquals("Song", old.track().getTitle());
            assertEquals("", old.track().getAlbum());
            assertEquals(0, old.tagsVersion());
            assertEquals(9, index.generation("root"));
            var updated = new LibraryTrack("../Music/song.mp3", "Song", "Music/song.mp3",
                    "Song", "Artist", "Album", "Album artist", "Rock", 123, 456);
            index.reconcile("root", previous, Map.of("../Music/song.mp3",
                    new LibraryIndexStore.Entry(updated, 123, 456)));
            var current = index.entries("root");
            assertEquals(1, current.size());
            assertEquals("Album", current.get("../Music/song.mp3").track().getAlbum());
            assertEquals("Album artist", current.get("../Music/song.mp3").track().getAlbumArtist());
            assertEquals("Rock", current.get("../Music/song.mp3").track().getGenre());
            assertEquals(LibraryIndexStore.TAGS_VERSION, current.get("../Music/song.mp3").tagsVersion());
            assertEquals(10, index.generation("root"));
            index.reconcile("root", current, current);
            assertEquals(10, index.generation("root"));
        }
    }
}
