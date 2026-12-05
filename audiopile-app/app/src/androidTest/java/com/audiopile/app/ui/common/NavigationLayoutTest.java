package com.audiopile.app.ui.common;

import android.content.res.Configuration;
import android.graphics.Rect;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.audiopile.app.R;
import com.audiopile.app.databinding.ActivityMainBinding;
import com.audiopile.app.databinding.ActivityPlaylistBinding;
import com.audiopile.app.databinding.ActivityShellBinding;
import com.audiopile.app.ui.equalizer.EqualizerActivity;
import com.audiopile.app.ui.equalizer.EqualizerHelpActivity;

import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** Exercises landscape docking and navigation using synthetic rows without library or playback access. */
@RunWith(AndroidJUnit4.class)
public class NavigationLayoutTest {
    @Test public void equalizerMenuOpensScrollableHelpAndBackReturnsToEqualizer() {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var monitor = instrumentation.addMonitor(EqualizerHelpActivity.class.getName(), null, false);
        try (var scenario = ActivityScenario.launch(EqualizerActivity.class)) {
            scenario.onActivity(activity -> {
                var toolbar = (com.google.android.material.appbar.MaterialToolbar)
                        activity.findViewById(R.id.toolbar);
                assertTrue(toolbar.getMenu().performIdentifierAction(R.string.eq_help, 0));
            });
            var help = instrumentation.waitForMonitorWithTimeout(monitor, 5000);
            assertTrue("Help must open its own activity.", help instanceof EqualizerHelpActivity);
            instrumentation.waitForIdleSync();
            instrumentation.runOnMainSync(() -> {
                assertEquals(help.getString(R.string.eq_help_title), help.getTitle());
                var scroll = (androidx.core.widget.NestedScrollView) help.findViewById(R.id.activity_content);
                scroll.scrollTo(0, scroll.getChildAt(0).getHeight());
                assertTrue("All help sections must remain reachable by scrolling.",
                        scroll.canScrollVertically(-1));
                help.findViewById(R.id.back_button).performClick();
            });
            instrumentation.waitForIdleSync();
            scenario.onActivity(activity -> assertEquals(
                    androidx.lifecycle.Lifecycle.State.RESUMED, activity.getLifecycle().getCurrentState()));
        } finally {
            instrumentation.removeMonitor(monitor);
        }
    }

    @Test public void activityBackButtonsOverlayContentWithoutReservingARow() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            for (int[] size : new int[][] {{320, 760}, {640, 320}}) {
                var context = context(size[0], size[1], 1.5f);
                for (int resource : new int[] {R.layout.activity_now_playing, R.layout.activity_equalizer,
                        R.layout.activity_settings, R.layout.activity_song_picker, R.layout.activity_equalizer_help}) {
                    var root = (ViewGroup) LayoutInflater.from(context).inflate(resource, null, false);
                    View back = root.findViewById(R.id.back_button);
                    View body = root.findViewById(R.id.activity_content);
                    if (body == null) body = root.findViewById(R.id.portrait_controls_pane);
                    if (body == null) body = root.findViewById(R.id.landscape_content);
                    var toolbar = (com.google.android.material.appbar.MaterialToolbar) root.findViewById(R.id.toolbar);
                    if (toolbar != null) toolbar.getMenu().add(R.string.playlist_options);
                    layout(root, size[0], size[1]);
                    Rect content = bounds(root, body);
                    assertEquals("Navigation must not reserve vertical content space.",
                            new Rect(0, 0, root.getWidth(), root.getHeight()), content);
                    Rect button = bounds(root, back);
                    int target = Math.round(48 * context.getResources().getDisplayMetrics().density);
                    assertEquals(target, button.width());
                    assertEquals(target, button.height());
                    for (int controlId : new int[] {R.id.library_label, R.id.enabled, R.id.seek}) {
                        View control = root.findViewById(controlId);
                        if (control != null) assertTrue("Back must not cover an existing control.",
                                !Rect.intersects(button, bounds(root, control)));
                    }
                    back.setVisibility(View.GONE);
                    if (toolbar != null) toolbar.setVisibility(View.GONE);
                    layout(root, size[0], size[1]);
                    assertEquals("Hiding overlays must not reflow the screen.", content, bounds(root, body));
                }
            }
        });
    }

    @Test public void playlistHeaderAndPlaybackStayLeftWhileSongsScrollRight() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            for (float fontScale : new float[] {1f, 1.5f}) {
                var context = context(640, 360, fontScale);
                var inflater = LayoutInflater.from(context);
                var shell = ActivityShellBinding.inflate(inflater);
                var playlist = ActivityPlaylistBinding.inflate(inflater);
                shell.screenContent.addView(playlist.getRoot());
                shell.miniPlayer.getRoot().setVisibility(View.VISIBLE);
                playlist.songList.setLayoutManager(new LinearLayoutManager(context));
                playlist.songList.setAdapter(new RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                    @Override public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int type) {
                        var row = new TextView(parent.getContext());
                        row.setLayoutParams(new RecyclerView.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, Math.round(56 * context.getResources()
                                        .getDisplayMetrics().density)));
                        return new RecyclerView.ViewHolder(row) {};
                    }
                    @Override public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
                        ((TextView) holder.itemView).setText("Song " + position);
                    }
                    @Override public int getItemCount() { return 40; }
                });
                new LandscapeNavigation(shell).show(true, playlist.playlistAppBar);
                layout(shell, 640, 360);
                Rect header = bounds(shell, playlist.playlistAppBar);
                Rect songs = bounds(shell, playlist.songList);
                assertEquals(shell.getRoot().getWidth() / 2, songs.left, 1);
                assertTrue(header.right <= songs.left);
                assertTrue(bounds(shell, shell.miniPlayer.getRoot()).right <= songs.left);
                assertTrue(bounds(shell, shell.bottomNavigation).right <= songs.left);
                assertTrue(bounds(shell, playlist.playlistHeaderActions).right <= songs.left);
                playlist.songList.scrollBy(0, 800);
                assertTrue(playlist.songList.canScrollVertically(-1));
                assertEquals("Song scrolling must not move the left header.",
                        header, bounds(shell, playlist.playlistAppBar));
            }
        });
    }

    @Test public void allSongsSearchStaysRightAndOtherDestinationsRestoreTheOriginalShell() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            for (int[] size : new int[][] {{640, 360}, {360, 760}}) {
                var context = context(size[0], size[1], 1f);
                var inflater = LayoutInflater.from(context);
                var shell = ActivityShellBinding.inflate(inflater);
                var main = ActivityMainBinding.inflate(inflater);
                shell.screenContent.addView(main.getRoot());
                shell.miniPlayer.getRoot().setVisibility(View.VISIBLE);
                main.toolbar.setVisibility(View.GONE);
                main.playlistsContent.setVisibility(View.GONE);
                main.allSongsContent.setVisibility(View.VISIBLE);
                var navigation = new LandscapeNavigation(shell);
                navigation.show(true, null);
                layout(shell, size[0], size[1]);
                Rect search = bounds(shell, main.allSongsLibrary.searchInput);
                if (size[0] > size[1]) {
                    assertTrue(search.left >= shell.getRoot().getWidth() / 2);
                    assertTrue(bounds(shell, shell.bottomNavigation).right <= search.left);
                    assertTrue(bounds(shell, shell.miniPlayer.getRoot()).right <= search.left);
                } else {
                    assertEquals(shell.getRoot().getWidth(), shell.bottomNavigation.getWidth());
                }
                navigation.show(false, null);
                layout(shell, size[0], size[1]);
                assertEquals(shell.getRoot().getWidth(), shell.bottomNavigation.getWidth());
                assertEquals(shell.getRoot().getWidth(), shell.screenContent.getWidth());
                assertTrue(bounds(shell, shell.miniPlayer.getRoot()).bottom
                        <= bounds(shell, shell.bottomNavigation).top);
            }
        });
    }

    /** Select real orientation resources while keeping display measurements local to the test.
     * The supplied dimensions and font scale exercise short screens and larger system text.
     */
    private static ContextThemeWrapper context(int width, int height, float fontScale) {
        var base = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var configuration = new Configuration(base.getResources().getConfiguration());
        configuration.orientation = width > height
                ? Configuration.ORIENTATION_LANDSCAPE : Configuration.ORIENTATION_PORTRAIT;
        configuration.screenWidthDp = width;
        configuration.screenHeightDp = height;
        configuration.fontScale = fontScale;
        return new ContextThemeWrapper(base.createConfigurationContext(configuration), R.style.Theme_Audiopile);
    }

    /** Measure and position the complete shell at a synthetic device size.
     * Converting dp using the configured density preserves actual widget touch-target dimensions.
     */
    private static void layout(ActivityShellBinding shell, int width, int height) {
        layout(shell.getRoot(), width, height);
    }

    /** Measure a standalone activity layout using the same synthetic screen dimensions.
     * Overlay checks can then compare content geometry before and after navigation is hidden.
     */
    private static void layout(ViewGroup root, int width, int height) {
        float density = root.getResources().getDisplayMetrics().density;
        int pixelsWide = Math.round(width * density);
        int pixelsHigh = Math.round(height * density);
        root.measure(View.MeasureSpec.makeMeasureSpec(pixelsWide, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(pixelsHigh, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, pixelsWide, pixelsHigh);
    }

    /** Return a descendant's visible position in shell coordinates.
     * Common coordinates allow assertions across independently scrolling panes.
     */
    private static Rect bounds(ActivityShellBinding shell, View child) {
        return bounds(shell.getRoot(), child);
    }

    /** Express an activity child in root coordinates for overlay and control comparisons.
     * Descendant offsets include nesting and scroll positions rather than only local bounds.
     */
    private static Rect bounds(ViewGroup root, View child) {
        Rect rect = new Rect(0, 0, child.getWidth(), child.getHeight());
        root.offsetDescendantRectToMyCoords(child, rect);
        return rect;
    }
}
