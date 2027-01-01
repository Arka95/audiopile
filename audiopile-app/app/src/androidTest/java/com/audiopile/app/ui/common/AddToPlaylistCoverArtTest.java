package com.audiopile.app.ui.common;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.FrameLayout;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.audiopile.app.R;
import com.audiopile.app.data.model.PlaylistSummary;
import com.audiopile.app.databinding.ItemPlaylistBinding;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/** Verifies actual picker cover art, captured-root identity and recycled selection binding without library I/O. */
@RunWith(AndroidJUnit4.class)
public class AddToPlaylistCoverArtTest {
    @Test public void chosenCoverArtMatchesHomeAndStaysIsolatedByRootWhenRowsAreRecycled() {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        instrumentation.runOnMainSync(() -> {
            var context = new ContextThemeWrapper(instrumentation.getTargetContext(), R.style.Theme_Audiopile);
            var preferences = context.getSharedPreferences("playlist_artwork", Context.MODE_PRIVATE);
            String rootA = "picker-art-test:" + UUID.randomUUID();
            String rootB = "picker-art-test:" + UUID.randomUUID();
            var first = new PlaylistSummary("Cover one", "one.m3u", "uri-one", 7, 0);
            var second = new PlaylistSummary("Cover two", "two.m3u", "uri-two", 12, 0);
            List<String> keys = List.of(key(rootA, first), key(rootB, first), key(rootA, second));
            preferences.edit().putInt(keys.get(0), 0).putInt(keys.get(1), 1).putInt(keys.get(2), 2).commit();
            try {
                var selected = new AtomicReference<PlaylistSummary>();
                var adapter = new AddToPlaylistSheet.ChoiceAdapter(rootA, List.of(first, second), selected::set);
                var holder = adapter.onCreateViewHolder(new FrameLayout(context), 0);
                adapter.onBindViewHolder(holder, 0);
                var home = ItemPlaylistBinding.inflate(LayoutInflater.from(context));
                PlaylistRows.bind(home, first, rootA);
                assertArrayEquals(pixels(home.providerIcon.getDrawable()), pixels(holder.binding.providerIcon.getDrawable()));
                assertEquals(View.GONE, holder.binding.playlistOptions.getVisibility());

                var otherRoot = new AddToPlaylistSheet.ChoiceAdapter(rootB, List.of(first), ignored -> {});
                var otherHolder = otherRoot.onCreateViewHolder(new FrameLayout(context), 0);
                otherRoot.onBindViewHolder(otherHolder, 0);
                assertFalse(Arrays.equals(pixels(holder.binding.providerIcon.getDrawable()),
                        pixels(otherHolder.binding.providerIcon.getDrawable())));

                adapter.onViewRecycled(holder);
                assertFalse(holder.itemView.performClick());
                assertNull(selected.get());
                adapter.onBindViewHolder(holder, 1);
                PlaylistRows.bind(home, second, rootA);
                assertArrayEquals(pixels(home.providerIcon.getDrawable()), pixels(holder.binding.providerIcon.getDrawable()));
                assertEquals(second.getName(), holder.binding.name.getText().toString());
                assertEquals(context.getString(R.string.playlist_cover_art, second.getName()),
                        holder.binding.providerIcon.getContentDescription());
                assertTrue(holder.itemView.performClick());
                assertSame(second, selected.get());
                assertEquals("uri-two", selected.get().getDocumentUri());
            } finally {
                var edit = preferences.edit();
                keys.forEach(edit::remove);
                edit.commit();
            }
        });
    }

    @Test public void favouritesKeepTheirChosenCoverArtAndInvalidChoicesUseTheSharedStableFallback() {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        instrumentation.runOnMainSync(() -> {
            var context = new ContextThemeWrapper(instrumentation.getTargetContext(), R.style.Theme_Audiopile);
            var preferences = context.getSharedPreferences("playlist_artwork", Context.MODE_PRIVATE);
            String root = "picker-art-test:" + UUID.randomUUID();
            var favourites = new PlaylistSummary("Favourites", "Favourites.m3u", "favourites-uri", 5, 0);
            var fallback = new PlaylistSummary("Missing artwork", "fallback.m3u", "fallback-uri", 0, 0);
            preferences.edit().putInt(key(root, favourites), 3).putInt(key(root, fallback), 999).commit();
            try {
                var adapter = new AddToPlaylistSheet.ChoiceAdapter(root, List.of(favourites, fallback), ignored -> {});
                var holder = adapter.onCreateViewHolder(new FrameLayout(context), 0);
                adapter.onBindViewHolder(holder, 0);
                var home = ItemPlaylistBinding.inflate(LayoutInflater.from(context));
                PlaylistRows.bind(home, favourites, root);
                assertArrayEquals(pixels(home.providerIcon.getDrawable()), pixels(holder.binding.providerIcon.getDrawable()));
                adapter.onBindViewHolder(holder, 1);
                int selected = preferences.getInt(key(root, fallback), -1);
                assertTrue(selected >= 0 && selected != 999);
                int[] coverArt = pixels(holder.binding.providerIcon.getDrawable());
                PlaylistRows.bind(home, fallback, root);
                assertArrayEquals(coverArt, pixels(home.providerIcon.getDrawable()));
                adapter.onViewRecycled(holder);
                adapter.onBindViewHolder(holder, 1);
                assertArrayEquals(coverArt, pixels(holder.binding.providerIcon.getDrawable()));
                assertEquals(context.getString(R.string.playlist_cover_art, fallback.getName()),
                        holder.binding.providerIcon.getContentDescription());
            } finally {
                preferences.edit().remove(key(root, favourites)).remove(key(root, fallback)).commit();
            }
        });
    }

    private static String key(String root, PlaylistSummary playlist) {
        return (playlist.isFavourites() ? "favourites-cover:" : "cover:") + root + "\n" + playlist.getName();
    }

    /** Compare rendered cover art rather than resource identifiers or drawable implementation details. */
    private static int[] pixels(Drawable drawable) {
        assertNotNull(drawable);
        Bitmap bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888);
        var bounds = drawable.copyBounds();
        try {
            drawable.setBounds(0, 0, 32, 32);
            drawable.draw(new Canvas(bitmap));
            int[] pixels = new int[32 * 32];
            bitmap.getPixels(pixels, 0, 32, 0, 0, 32, 32);
            return pixels;
        } finally {
            drawable.setBounds(bounds);
            bitmap.recycle();
        }
    }
}
