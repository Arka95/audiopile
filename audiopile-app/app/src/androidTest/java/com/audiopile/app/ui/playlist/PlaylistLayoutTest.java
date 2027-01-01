package com.audiopile.app.ui.playlist;

import android.graphics.Rect;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;

import androidx.coordinatorlayout.widget.CoordinatorLayout;
import androidx.core.view.ViewCompat;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.audiopile.app.R;
import com.audiopile.app.databinding.ActivityDownloadsBinding;
import com.audiopile.app.databinding.ActivityPlaylistBinding;
import com.audiopile.app.databinding.ItemPlaylistCoverArtBinding;
import com.audiopile.app.databinding.ItemTrackBinding;
import com.audiopile.app.ui.common.InteractionMotion;
import com.google.android.material.appbar.AppBarLayout;

import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.*;

/** Checks shared playlist geometry and nested-scroll behavior without audio or library access. */
@RunWith(AndroidJUnit4.class)
public class PlaylistLayoutTest {
    @Test public void trackRowsHaveBalancedHorizontalInsetsInBothLayoutDirections() {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        instrumentation.runOnMainSync(() -> {
            var context = new ContextThemeWrapper(instrumentation.getTargetContext(), R.style.Theme_Audiopile);
            for (int direction : new int[] {View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL}) {
                var binding = ActivityPlaylistBinding.inflate(LayoutInflater.from(context));
                binding.getRoot().setLayoutDirection(direction);
                var adapter = new TrackAdapter(null, false);
                adapter.submitEntries(java.util.List.of(
                        com.audiopile.core.model.PlaylistEntry.fromPath("Music/Example.m4a")));
                binding.trackList.setLayoutManager(new androidx.recyclerview.widget.LinearLayoutManager(context));
                binding.trackList.setAdapter(adapter);
                for (int width : new int[] {320, 360, 600}) {
                    layout(binding, width);
                    var holder = binding.trackList.findViewHolderForAdapterPosition(0);
                    assertNotNull(holder);
                    Rect row = bounds(binding, holder.itemView);
                    Rect list = bounds(binding, binding.trackList);
                    assertTrue("Song outlines need clearance from both screen edges.", row.left > list.left);
                    assertEquals("Playlist rows must be centered rather than shifted toward one edge.",
                            row.left - list.left, list.right - row.right);
                }
            }
        });
    }

    @Test public void headerStacksTitleAndCountBesideCoverArtWithOverlayBackAndSpacedActions() {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        instrumentation.runOnMainSync(() -> {
            var context = new ContextThemeWrapper(instrumentation.getTargetContext(), R.style.Theme_Audiopile);
            var binding = ActivityPlaylistBinding.inflate(LayoutInflater.from(context));
            var downloadsButton = ActivityDownloadsBinding.inflate(LayoutInflater.from(context)).addDownloadButton;
            binding.playlistName.setText("A very long playlist title that must stay on a single line "
                    + "without pushing the artwork or action buttons out of the header");
            binding.trackCount.setText("100 songs");
            float density = context.getResources().getDisplayMetrics().density;
            for (int width : new int[] {320, 360, 600}) {
                for (int action : new int[] {R.drawable.ic_add, R.drawable.ic_share}) {
                    boolean remote = action == R.drawable.ic_share;
                    binding.syncPlaylistButton.setVisibility(remote ? View.VISIBLE : View.GONE);
                    binding.playPlaylistButton.setVisibility(remote ? View.GONE : View.VISIBLE);
                    binding.playlistActionButton.setImageResource(action);
                    layout(binding, width);
                    Rect coverArt = bounds(binding, binding.providerIcon);
                    Rect title = bounds(binding, binding.playlistName);
                    assertTrue(coverArt.width() > 0);
                    assertEquals(coverArt.width(), coverArt.height());
                    assertTrue("Artwork must precede the title.", coverArt.right <= title.left);
                    assertTrue("Title needs visible width.", title.width() > 0);
                    assertEquals(1, binding.playlistName.getLineCount());
                    Rect button = bounds(binding, binding.playlistActionButton);
                    Rect count = bounds(binding, binding.trackCount);
                    assertTrue("Song count belongs below the title.", count.top >= title.bottom);
                    assertEquals(title.left, count.left);
                    assertTrue("Metadata must stay beside the artwork.",
                            count.bottom <= coverArt.bottom && title.top >= coverArt.top);
                    assertTrue("Back overlays the corner instead of consuming header space.",
                            Rect.intersects(bounds(binding, binding.backButton), coverArt));
                    int headerHeight = binding.playlistHeader.getHeight();
                    binding.backButton.setVisibility(View.GONE);
                    layout(binding, width);
                    assertEquals(headerHeight, binding.playlistHeader.getHeight());
                    assertEquals(coverArt, bounds(binding, binding.providerIcon));
                    assertEquals(title, bounds(binding, binding.playlistName));
                    binding.backButton.setVisibility(View.VISIBLE);
                    layout(binding, width);
                    assertTrue("Actions belong directly below the count beside the artwork.",
                            button.top >= count.bottom && button.top < coverArt.bottom);
                    assertEquals(title.right, bounds(binding, binding.playlistHeaderActions).right);
                    assertEquals(Math.round(48 * density), button.width());
                    assertEquals(button.width(), button.height());
                    Rect first = bounds(binding, remote ? binding.syncPlaylistButton : binding.playlistActionButton);
                    Rect last = bounds(binding, remote ? binding.playlistActionButton : binding.playPlaylistButton);
                    assertEquals(first.width(), last.width());
                    Rect insets = new Rect();
                    binding.playlistActionButton.getBackground().getPadding(insets);
                    assertTrue("Compact faces must preserve the larger touch target.",
                            insets.left > 0 && insets.right > 0);
                    assertTrue("Compact button faces still need visible spacing.",
                            last.left >= first.right
                                    && last.left + insets.left > first.right - insets.right);
                    Rect options = bounds(binding, binding.playlistOptionsButton);
                    assertTrue(options.left >= last.right);
                    assertEquals(bounds(binding, binding.playlistHeaderActions).right, options.right);
                    assertTrue("All actions must fit beside the artwork.", options.right <= title.right);
                    for (var headerButton : new androidx.appcompat.widget.AppCompatImageButton[] {
                            binding.syncPlaylistButton, binding.playlistActionButton,
                            binding.playPlaylistButton, binding.playlistOptionsButton}) {
                        assertEquals(downloadsButton.getBackgroundTintList().getDefaultColor(),
                                headerButton.getBackgroundTintList().getDefaultColor());
                        assertEquals(downloadsButton.getImageTintList().getDefaultColor(),
                                headerButton.getImageTintList().getDefaultColor());
                    }
                }
            }
        });
    }

    @Test public void visibleMarqueeSurvivesRowSelectionButStopsWhenHidden() {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        instrumentation.runOnMainSync(() -> {
            var context = new ContextThemeWrapper(instrumentation.getTargetContext(), R.style.Theme_Audiopile);
            var binding = ItemTrackBinding.inflate(LayoutInflater.from(context));
            binding.title.onVisibilityAggregated(true);
            binding.card.setSelected(true);
            binding.card.setSelected(false);
            assertTrue(binding.title.isSelected());
            assertFalse(binding.title.hasFocus());
            binding.title.onVisibilityAggregated(false);
            binding.card.setSelected(true);
            assertFalse(binding.title.isSelected());
        });
    }

    @Test public void sharedPressFeedbackReleasesCleanlyBeforeDragAndAfterCancellation() {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        instrumentation.runOnMainSync(() -> {
            var context = new ContextThemeWrapper(instrumentation.getTargetContext(), R.style.Theme_Audiopile);
            int[][] samples = {
                    {R.layout.activity_main, R.id.new_playlist_button},
                    {R.layout.activity_downloads, R.id.add_download_button},
                    {R.layout.activity_main, R.id.sort_button},
                    {R.layout.item_track, R.id.card},
                    {R.layout.item_playlist, R.id.card},
                    {R.layout.item_playlist_cover_art, View.NO_ID},
                    {R.layout.view_mini_player, R.id.open_player},
                    {R.layout.item_playback_queue, R.id.select_track},
                    {R.layout.activity_now_playing, R.id.play_pause}
            };
            for (int[] sample : samples) {
                var root = LayoutInflater.from(context).inflate(sample[0], null);
                View view = sample[1] == View.NO_ID ? root : root.findViewById(sample[1]);
                assertNotNull("Every shared control and row needs press feedback.", view.getStateListAnimator());
                view.setPressed(true);
                view.getStateListAnimator().jumpToCurrentState();
                assertTrue(view.getScaleX() < 1f && view.getScaleY() < 1f);
                view.setPressed(false);
                view.getStateListAnimator().jumpToCurrentState();
                assertEquals(1f, view.getScaleX(), 0f);
                assertEquals(1f, view.getScaleY(), 0f);
                view.setPressed(true);
                view.getStateListAnimator().jumpToCurrentState();
                InteractionMotion.drag(view, true);
                assertFalse(view.isPressed());
                assertEquals(1f, view.getScaleX(), 0f);
                InteractionMotion.reset(view);
                assertEquals(0f, view.getTranslationZ(), 0f);
                assertEquals(1f, view.getScaleY(), 0f);
            }
        });
    }

    @Test public void coverArtFillsItsSquareGalleryTile() {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        instrumentation.runOnMainSync(() -> {
            var context = new ContextThemeWrapper(instrumentation.getTargetContext(), R.style.Theme_Audiopile);
            var binding = ItemPlaylistCoverArtBinding.inflate(LayoutInflater.from(context));
            binding.coverArt.setImageResource(R.drawable.carnival_art);
            int width = Math.round(112 * context.getResources().getDisplayMetrics().density);
            var tile = binding.getRoot();
            tile.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(width * 3, View.MeasureSpec.AT_MOST));
            tile.layout(0, 0, tile.getMeasuredWidth(), tile.getMeasuredHeight());
            assertEquals(tile.getWidth(), tile.getHeight());
            assertEquals(new Rect(0, 0, width, width),
                    new Rect(binding.coverArt.getLeft(), binding.coverArt.getTop(),
                            binding.coverArt.getRight(), binding.coverArt.getBottom()));
        });
    }

    @Test public void headerExpandsOnlyAfterTrackListReturnsUnconsumedScroll() {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        instrumentation.runOnMainSync(() -> {
            var context = new ContextThemeWrapper(instrumentation.getTargetContext(), R.style.Theme_Audiopile);
            var binding = ActivityPlaylistBinding.inflate(LayoutInflater.from(context));
            layout(binding);
            var appBar = binding.playlistAppBar;
            var parent = (CoordinatorLayout) appBar.getParent();
            var params = (CoordinatorLayout.LayoutParams) appBar.getLayoutParams();
            var behavior = (AppBarLayout.Behavior) params.getBehavior();
            assertNotNull(behavior);
            int range = appBar.getTotalScrollRange();
            assertTrue(range > 0);
            behavior.onNestedPreScroll(parent, appBar, binding.trackList, 0, range,
                    new int[2], ViewCompat.TYPE_TOUCH);
            int collapsed = behavior.getTopAndBottomOffset();
            assertTrue(collapsed < 0);

            behavior.onNestedPreScroll(parent, appBar, binding.trackList, 0, -range / 2,
                    new int[2], ViewCompat.TYPE_TOUCH);
            assertEquals("Scrolling songs toward the start must not reveal the header early.",
                    collapsed, behavior.getTopAndBottomOffset());

            behavior.onNestedScroll(parent, appBar, binding.trackList, 0, 0, 0, -range / 2,
                    ViewCompat.TYPE_TOUCH, new int[2]);
            assertTrue("Unconsumed scroll at the list start should reveal the header.",
                    behavior.getTopAndBottomOffset() > collapsed);
        });
    }

    private static void layout(ActivityPlaylistBinding binding) {
        layout(binding, 360);
    }

    private static void layout(ActivityPlaylistBinding binding, int widthDp) {
        float density = binding.getRoot().getResources().getDisplayMetrics().density;
        binding.getRoot().measure(
                View.MeasureSpec.makeMeasureSpec(Math.round(widthDp * density), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(Math.round(760 * density), View.MeasureSpec.EXACTLY));
        binding.getRoot().layout(0, 0, binding.getRoot().getMeasuredWidth(), binding.getRoot().getMeasuredHeight());
    }

    private static Rect bounds(ActivityPlaylistBinding binding, View view) {
        Rect rect = new Rect(0, 0, view.getWidth(), view.getHeight());
        binding.getRoot().offsetDescendantRectToMyCoords(view, rect);
        return rect;
    }
}
