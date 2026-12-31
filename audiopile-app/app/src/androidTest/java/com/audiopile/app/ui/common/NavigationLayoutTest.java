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
import com.audiopile.app.databinding.ActivityLibraryFoldersBinding;
import com.audiopile.app.databinding.ActivityPlaylistBinding;
import com.audiopile.app.databinding.ActivityShellBinding;
import com.audiopile.app.ui.equalizer.EqualizerActivity;
import com.audiopile.app.ui.equalizer.EqualizerHelpActivity;
import com.audiopile.app.ui.folders.LibraryFoldersContent;
import com.audiopile.app.ui.home.MainActivity;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/** Exercises navigation and layout without starting playback or changing library files. */
@RunWith(AndroidJUnit4.class)
public class NavigationLayoutTest {
    @Test public void metadataButtonsOpenTheirBrowsersAndBackReturnsToAllTracks() throws InterruptedException {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var type = com.audiopile.app.ui.library.LibraryBrowseActivity.class;
        android.app.Instrumentation.ActivityMonitor monitor = null;
        var source = new AtomicReference<com.audiopile.app.ui.home.MainActivity>();
        var intent = new android.content.Intent(instrumentation.getTargetContext(),
                com.audiopile.app.ui.home.MainActivity.class)
                .putExtra(NavigationActivity.EXTRA_DESTINATION, R.id.nav_all_tracks);
        try (var scenario = ActivityScenario.<com.audiopile.app.ui.home.MainActivity>launch(intent)) {
            for (int[] shortcut : new int[][] {{R.id.artists_button, R.string.artists},
                    {R.id.albums_button, R.string.albums}, {R.id.genres_button, R.string.genres}}) {
                monitor = instrumentation.addMonitor(type.getName(), null, false);
                scenario.onActivity(activity -> {
                    source.set(activity);
                    assertTrue(activity.findViewById(shortcut[0]).performClick());
                });
                var browser = instrumentation.waitForMonitorWithTimeout(monitor, 5000);
                assertTrue("The " + instrumentation.getTargetContext().getString(shortcut[1])
                        + " shortcut must open its browser.", type.isInstance(browser));
                var ready = new CountDownLatch(1);
                var returned = new CountDownLatch(1);
                instrumentation.runOnMainSync(() -> ((com.audiopile.app.ui.library.LibraryBrowseActivity) browser)
                        .getLifecycle().addObserver((androidx.lifecycle.LifecycleEventObserver) (owner, event) -> {
                            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) ready.countDown();
                        }));
                assertTrue(ready.await(5, TimeUnit.SECONDS));
                instrumentation.runOnMainSync(() -> {
                    assertEquals(browser.getString(shortcut[1]),
                            ((TextView) browser.findViewById(R.id.browse_title)).getText().toString());
                    source.get().getLifecycle().addObserver((androidx.lifecycle.LifecycleEventObserver) (owner, event) -> {
                        if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) returned.countDown();
                    });
                    browser.findViewById(R.id.back_button).performClick();
                });
                assertTrue(returned.await(5, TimeUnit.SECONDS));
            }
        } finally {
            if (monitor != null) instrumentation.removeMonitor(monitor);
        }
    }

    @Test public void metadataShortcutsStayAboveSearchAndRemainReachableWithLargerText() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            for (int[] size : new int[][] {{320, 760}, {640, 320}}) {
                var context = context(size[0], size[1], 1.5f);
                var inflater = LayoutInflater.from(context);
                var shell = ActivityShellBinding.inflate(inflater);
                var main = ActivityMainBinding.inflate(inflater);
                shell.screenContent.addView(main.getRoot());
                main.toolbar.setVisibility(View.GONE);
                main.playlistsContent.setVisibility(View.GONE);
                main.allTracksContent.setVisibility(View.VISIBLE);
                new LandscapeNavigation(shell).show(true, null);
                layout(shell, size[0], size[1]);
                var strip = (android.widget.HorizontalScrollView) main.artistsButton.getParent().getParent();
                for (View button : List.of(main.artistsButton, main.albumsButton, main.genresButton)) {
                    assertTrue(button.getHeight() >= Math.round(48 * context.getResources().getDisplayMetrics().density));
                    assertTrue(bounds(shell, button).bottom <= bounds(shell, main.allTracksLibrary.searchBox).top);
                }
                strip.scrollTo(strip.getChildAt(0).getWidth(), 0);
                var last = bounds(shell, main.genresButton);
                var viewport = bounds(shell, strip);
                assertTrue("The last shortcut must be reachable on narrow screens.", last.right <= viewport.right);
                assertTrue(last.left >= viewport.left);
            }
        });
    }

    @Test public void folderNavigationRestoresDirectoryAndSearchThenBackMovesToParent() {
        try (var scenario = ActivityScenario.launch(
                com.audiopile.app.ui.folders.LibraryFoldersActivity.class)) {
            scenario.onActivity(activity -> {
                var model = new androidx.lifecycle.ViewModelProvider(activity).get(
                        LibraryFoldersContent.VIEW_MODEL_KEY, LibraryTracksViewModel.class);
                model.openFolder("Music/Example");
                model.setQuery("sample");
            });
            scenario.recreate();
            scenario.onActivity(activity -> {
                var path = (TextView) activity.findViewById(R.id.folder_path);
                var search = (TextView) activity.findViewById(R.id.search_input);
                var navigation = (com.google.android.material.bottomnavigation.BottomNavigationView)
                        activity.findViewById(R.id.bottom_navigation);
                assertEquals(R.id.nav_folders, navigation.getSelectedItemId());
                assertEquals("Music/Example", path.getText().toString());
                assertEquals("sample", search.getText().toString());
                activity.findViewById(R.id.back_button).performClick();
                assertEquals("Music", path.getText().toString());
                assertEquals("", search.getText().toString());
            });
        }
    }

    @Test public void primaryTabsRetainShellAndIndependentFolderStateAcrossSwitchesAndRecreation() {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var intent = new android.content.Intent(instrumentation.getTargetContext(), MainActivity.class)
                .putExtra(NavigationActivity.EXTRA_DESTINATION, R.id.nav_folders);
        var originalNavigation = new AtomicReference<View>();
        var originalPlayer = new AtomicReference<View>();
        var originalFolders = new AtomicReference<View>();
        try (var scenario = ActivityScenario.<MainActivity>launch(intent)) {
            scenario.onActivity(activity -> {
                originalNavigation.set(activity.findViewById(R.id.bottom_navigation));
                originalPlayer.set(activity.findViewById(R.id.open_player));
                var container = (ViewGroup) activity.findViewById(R.id.folders_content);
                originalFolders.set(container.getChildAt(0));
                var models = new androidx.lifecycle.ViewModelProvider(activity);
                var folders = models.get(LibraryFoldersContent.VIEW_MODEL_KEY, LibraryTracksViewModel.class);
                folders.openFolder("Music/Example");
                folders.setQuery("folder search");
                var tracks = models.get(LibraryTracksViewModel.class);
                tracks.setQuery("all songs search");
                assertTrue(!tracks.isFolderBrowsing());
            });
            for (int destination : new int[] {R.id.nav_downloads, R.id.nav_all_tracks,
                    R.id.nav_home, R.id.nav_folders, R.id.nav_folders}) {
                scenario.onActivity(activity -> {
                    var navigation = (com.google.android.material.bottomnavigation.BottomNavigationView)
                            activity.findViewById(R.id.bottom_navigation);
                    navigation.setSelectedItemId(destination);
                    assertSame(originalNavigation.get(), navigation);
                    assertSame(originalPlayer.get(), activity.findViewById(R.id.open_player));
                    var container = (ViewGroup) activity.findViewById(R.id.folders_content);
                    assertSame(originalFolders.get(), container.getChildAt(0));
                    assertEquals(destination, navigation.getSelectedItemId());
                    assertEquals(destination == R.id.nav_folders ? View.VISIBLE : View.GONE,
                            container.getVisibility());
                });
                instrumentation.waitForIdleSync();
                scenario.onActivity(activity -> assertEquals(
                        androidx.lifecycle.Lifecycle.State.RESUMED, activity.getLifecycle().getCurrentState()));
            }
            scenario.recreate();
            scenario.onActivity(activity -> {
                var container = (ViewGroup) activity.findViewById(R.id.folders_content);
                assertEquals(View.VISIBLE, container.getVisibility());
                assertEquals("Music/Example",
                        ((TextView) container.findViewById(R.id.folder_path)).getText().toString());
                assertEquals("folder search",
                        ((TextView) container.findViewById(R.id.search_input)).getText().toString());
                var tracks = (ViewGroup) activity.findViewById(R.id.all_tracks_content);
                assertEquals("all songs search",
                        ((TextView) tracks.findViewById(R.id.search_input)).getText().toString());
                container.findViewById(R.id.back_button).performClick();
                assertEquals("Music",
                        ((TextView) container.findViewById(R.id.folder_path)).getText().toString());
                container.findViewById(R.id.back_button).performClick();
                assertEquals(R.id.nav_home,
                        ((com.google.android.material.bottomnavigation.BottomNavigationView)
                                activity.findViewById(R.id.bottom_navigation)).getSelectedItemId());
            });
        }
    }

    @Test public void embeddedThumbnailsPreserveAspectRatioAndBothImageEdges() {
        for (int[] size : new int[][] {{200, 100}, {100, 200}}) {
            var source = android.graphics.Bitmap.createBitmap(size[0], size[1],
                    android.graphics.Bitmap.Config.ARGB_8888);
            var canvas = new android.graphics.Canvas(source);
            var paint = new android.graphics.Paint();
            canvas.drawColor(android.graphics.Color.BLACK);
            paint.setColor(android.graphics.Color.RED);
            canvas.drawRect(0, 0, size[0] / 5f, size[1], paint);
            paint.setColor(android.graphics.Color.BLUE);
            canvas.drawRect(size[0] * 4f / 5, 0, size[0], size[1], paint);
            var thumbnail = LocalCoverArtLoader.fitThumbnail(source, 50);
            try {
                assertEquals(size[0] / 4, thumbnail.getWidth());
                assertEquals(size[1] / 4, thumbnail.getHeight());
                assertEquals(android.graphics.Color.RED, thumbnail.getPixel(0, thumbnail.getHeight() / 2));
                assertEquals(android.graphics.Color.BLUE,
                        thumbnail.getPixel(thumbnail.getWidth() - 1, thumbnail.getHeight() / 2));
            } finally {
                thumbnail.recycle();
            }
        }
    }

    @Test public void foldersUseSharedRowsAndKeepNavigationBesideResultsInLandscape() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            for (int[] size : new int[][] {{320, 760}, {640, 320}}) {
                var context = context(size[0], size[1], 1.5f);
                var inflater = LayoutInflater.from(context);
                var shell = ActivityShellBinding.inflate(inflater);
                var folders = ActivityLibraryFoldersBinding.inflate(inflater);
                shell.screenContent.addView(folders.getRoot());
                folders.folderPath.setText("Music/Artist");
                var opened = new AtomicReference<String>();
                var adapter = new LibraryFolderAdapter(opened::set);
                adapter.submitList(List.of(new LibraryTrackList.Folder("Live", "Music/Artist/Live", 3)));
                folders.libraryTracks.trackList.setLayoutManager(new LinearLayoutManager(context));
                folders.libraryTracks.trackList.setAdapter(adapter);
                new LandscapeNavigation(shell).show(true, folders.folderHeader);
                layout(shell, size[0], size[1]);
                var header = bounds(shell, folders.folderHeader);
                var results = bounds(shell, folders.libraryTracks.trackList);
                assertTrue(shell.bottomNavigation.getMenu().findItem(R.id.nav_folders) != null);
                assertTrue(!Rect.intersects(header, results));
                if (size[0] > size[1]) {
                    assertEquals(shell.getRoot().getWidth() / 2, results.left, 1);
                    assertTrue(bounds(shell, shell.bottomNavigation).right <= results.left);
                }
                var row = folders.libraryTracks.trackList.findViewHolderForAdapterPosition(0).itemView;
                var icon = row.findViewById(R.id.cover_art);
                var title = (TextView) row.findViewById(R.id.title);
                assertEquals("Live", title.getText().toString());
                assertTrue(bounds(shell, icon).left > bounds(shell, row).left);
                assertTrue(bounds(shell, icon).right < bounds(shell, title).left);
                row.performClick();
                assertEquals("Music/Artist/Live", opened.get());
            }
        });
    }

    @Test public void equalizerMenuOpensScrollableHelpAndBackReturnsToEqualizer() throws InterruptedException {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var monitor = instrumentation.addMonitor(EqualizerHelpActivity.class.getName(), null, false);
        var source = new AtomicReference<EqualizerActivity>();
        var resumed = new CountDownLatch(1);
        try (var scenario = ActivityScenario.launch(EqualizerActivity.class)) {
            scenario.onActivity(activity -> {
                source.set(activity);
                var toolbar = (com.google.android.material.appbar.MaterialToolbar)
                        activity.findViewById(R.id.toolbar);
                assertTrue(toolbar.getMenu().performIdentifierAction(R.string.eq_help, 0));
            });
            var help = instrumentation.waitForMonitorWithTimeout(monitor, 5000);
            assertTrue("Help must open its own activity.", help instanceof EqualizerHelpActivity);
            var helpResumed = new CountDownLatch(1);
            instrumentation.runOnMainSync(() -> ((EqualizerHelpActivity) help).getLifecycle()
                    .addObserver((androidx.lifecycle.LifecycleEventObserver) (owner, event) -> {
                        if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) helpResumed.countDown();
                    }));
            assertTrue("Help must be resumed before interacting with its controls.",
                    helpResumed.await(5, TimeUnit.SECONDS));
            instrumentation.runOnMainSync(() -> {
                source.get().getLifecycle().addObserver((androidx.lifecycle.LifecycleEventObserver) (owner, event) -> {
                    if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) resumed.countDown();
                });
                assertEquals(help.getString(R.string.eq_help_title), help.getTitle());
                assertTrue("Dark player screens need light navigation icons regardless of phone theme.",
                        !androidx.core.view.WindowCompat.getInsetsController(
                                help.getWindow(), help.findViewById(android.R.id.content))
                                .isAppearanceLightNavigationBars());
                var scroll = (androidx.core.widget.NestedScrollView) help.findViewById(R.id.activity_content);
                scroll.scrollTo(0, scroll.getChildAt(0).getHeight());
                assertTrue("All help sections must remain reachable by scrolling.",
                        scroll.canScrollVertically(-1));
                help.findViewById(R.id.back_button).performClick();
            });
            assertTrue("Back must return to the equalizer after the activity transition.",
                    resumed.await(5, TimeUnit.SECONDS));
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

    @Test public void playlistHeaderAndPlaybackStayLeftWhileTracksScrollRight() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            for (float fontScale : new float[] {1f, 1.5f}) {
                var context = context(640, 360, fontScale);
                var inflater = LayoutInflater.from(context);
                var shell = ActivityShellBinding.inflate(inflater);
                var playlist = ActivityPlaylistBinding.inflate(inflater);
                shell.screenContent.addView(playlist.getRoot());
                shell.miniPlayer.getRoot().setVisibility(View.VISIBLE);
                playlist.trackList.setLayoutManager(new LinearLayoutManager(context));
                playlist.trackList.setAdapter(new RecyclerView.Adapter<RecyclerView.ViewHolder>() {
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
                Rect tracks = bounds(shell, playlist.trackList);
                assertEquals(shell.getRoot().getWidth() / 2, tracks.left, 1);
                assertTrue(header.right <= tracks.left);
                assertTrue(bounds(shell, shell.miniPlayer.getRoot()).right <= tracks.left);
                assertTrue(bounds(shell, shell.bottomNavigation).right <= tracks.left);
                assertTrue(bounds(shell, playlist.playlistHeaderActions).right <= tracks.left);
                playlist.trackList.scrollBy(0, 800);
                assertTrue(playlist.trackList.canScrollVertically(-1));
                assertEquals("Song scrolling must not move the left header.",
                        header, bounds(shell, playlist.playlistAppBar));
            }
        });
    }

    @Test public void allTracksSearchStaysRightAndOtherDestinationsRestoreTheOriginalShell() {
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
                main.allTracksContent.setVisibility(View.VISIBLE);
                var navigation = new LandscapeNavigation(shell);
                navigation.show(true, null);
                layout(shell, size[0], size[1]);
                Rect search = bounds(shell, main.allTracksLibrary.searchInput);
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
        Rect rect = new Rect();
        child.getDrawingRect(rect);
        root.offsetDescendantRectToMyCoords(child, rect);
        return rect;
    }
}
