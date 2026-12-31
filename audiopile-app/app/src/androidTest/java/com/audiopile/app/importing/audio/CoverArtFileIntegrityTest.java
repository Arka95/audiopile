package com.audiopile.app.importing.audio;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.media.MediaMetadataRetriever;

import androidx.documentfile.provider.DocumentFile;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.audiopile.app.data.storage.LibraryFiles;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.core.downloader.M4aRepackager;
import com.audiopile.core.image.CoverArtResizer;
import com.audiopile.core.metadata.AudioMetadata;
import com.audiopile.core.model.AudioFormat;
import com.audiopile.core.model.ProviderTrack;

import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.UUID;

import static org.junit.Assert.*;

/** Explicitly opted-in SAF checks modify only synthetic audio in a newly owned hidden test folder. */
@RunWith(AndroidJUnit4.class)
public class CoverArtFileIntegrityTest {
    private static final ProviderTrack TRACK = new ProviderTrack(
            "artwork-fixture", "Artwork fixture", "Synthetic artist", "Synthetic album", 1, 2, "");
    private Context context;
    private LibraryFiles files;
    private DocumentFile directory;
    private File source;
    private File published;
    private String path;

    @Before public void createOwnedFixture() throws Exception {
        Assume.assumeTrue("Requires explicit fixture creation/cleanup approval.",
                Boolean.parseBoolean(InstrumentationRegistry.getArguments().getString("allow_artwork_files")));
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        android.net.Uri root = new LibraryPreferences(context).getLibraryRoot();
        assertNotNull("An existing library grant is required.", root);
        files = new LibraryFiles(context, root);
        directory = files.directory("Music").createDirectory(".artwork-test-" + UUID.randomUUID());
        assertNotNull(directory);
        path = "../Music/" + directory.getName() + "/fixture.m4a";
        source = File.createTempFile("artwork-source-", ".m4a", context.getCacheDir());
        published = File.createTempFile("artwork-published-", ".m4a", context.getCacheDir());
        try (InputStream input = InstrumentationRegistry.getInstrumentation().getContext()
                .getAssets().open("fragmented-aac.m4a")) {
            Files.copy(input, source.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        M4aRepackager.prepare(source, AudioFormat.M4A, () -> {});
        AudioMetadata.write(source, TRACK, "");
        DocumentFile target = directory.createFile("audio/mp4", "fixture.m4a");
        assertNotNull(target);
        try (InputStream input = Files.newInputStream(source.toPath());
             OutputStream output = context.getContentResolver().openOutputStream(target.getUri(), "wt")) {
            assertNotNull(output);
            copy(input, output);
        }
    }

    @After public void removeOnlyOwnedFixtures() throws Exception {
        if (directory != null) {
            for (DocumentFile file : directory.listFiles()) {
                assertTrue(file.isFile());
                assertTrue(file.getName().equals("fixture.m4a")
                        || file.getName().equals(".audiopile-previous-fixture.m4a")
                        || file.getName().startsWith(".artwork-"));
                assertTrue(file.delete());
            }
            assertTrue(directory.delete());
        }
        if (source != null) Files.deleteIfExists(source.toPath());
        if (published != null) Files.deleteIfExists(published.toPath());
    }

    @Test(timeout = 30_000) public void coverArtBackfillPreservesSamplesTagsSeekingAndTheSamePortablePath() throws Exception {
        byte[] samples = AudioContainerIntegrityTest.encodedSamples(source);
        byte[] coverArt = coverArt();
        files.rewriteAudio(path, copy -> AudioMetadata.addMissingCoverArt(copy, coverArt), () -> {});
        DocumentFile updated = directory.findFile("fixture.m4a");
        assertNotNull(updated);
        MediaMetadataRetriever reader = new MediaMetadataRetriever();
        Bitmap decoded = null;
        try {
            reader.setDataSource(context, updated.getUri());
            assertEquals(TRACK.title(), reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE));
            byte[] embedded = reader.getEmbeddedPicture();
            assertNotNull("Android's independent reader must recognize covr artwork.", embedded);
            decoded = BitmapFactory.decodeByteArray(embedded, 0, embedded.length);
            assertNotNull(decoded);
            assertEquals(256, decoded.getWidth());
            assertEquals(256, decoded.getHeight());
        } finally {
            reader.release();
            if (decoded != null) decoded.recycle();
        }
        readPublished();
        assertArrayEquals(samples, AudioContainerIntegrityTest.encodedSamples(published));
        AudioContainerIntegrityTest.assertDecodingAndSeeking(published);
        try (InputStream input = files.openAudio(path)) {
            assertEquals(new AudioMetadata.Tags(TRACK.title(), TRACK.artist(), TRACK.album(), TRACK.trackId(), ""),
                    AudioMetadata.read(input, path));
        }
        byte[] before = Files.readAllBytes(published.toPath());
        files.rewriteAudio(path, copy -> AudioMetadata.addMissingCoverArt(copy, new byte[]{1, 2, 3}), () -> {});
        readPublished();
        assertArrayEquals("An existing cover must prevent any rewrite.", before, Files.readAllBytes(published.toPath()));
        assertEquals(1, directory.listFiles().length);
    }

    @Test(timeout = 30_000) public void cancelledBackfillLeavesTheOriginalFixtureAndNoPublishedPartial() throws Exception {
        byte[] before = Files.readAllBytes(source.toPath());
        byte[] cover = coverArt();
        assertThrows(InterruptedException.class, () -> files.rewriteAudio(path,
                copy -> AudioMetadata.addMissingCoverArt(copy, cover), () -> {
            throw new InterruptedException();
        }));
        readPublished();
        assertArrayEquals(before, Files.readAllBytes(published.toPath()));
        assertEquals(1, directory.listFiles().length);
    }

    private void readPublished() throws Exception {
        try (InputStream input = files.openAudio(path);
             OutputStream output = Files.newOutputStream(published.toPath())) {
            copy(input, output);
        }
    }

    private static byte[] coverArt() throws Exception {
        Bitmap bitmap = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888);
        try {
            bitmap.eraseColor(Color.GREEN);
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output));
            return CoverArtResizer.normalize(output.toByteArray());
        } finally { bitmap.recycle(); }
    }

    private static void copy(InputStream input, OutputStream output) throws Exception {
        byte[] buffer = new byte[16_384];
        for (int count; (count = input.read(buffer)) != -1;) output.write(buffer, 0, count);
    }
}
