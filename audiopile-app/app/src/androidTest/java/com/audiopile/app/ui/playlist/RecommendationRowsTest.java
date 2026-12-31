package com.audiopile.app.ui.playlist;

import android.graphics.Rect;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.audiopile.app.R;
import com.audiopile.core.model.PlaylistEntry;
import com.audiopile.app.recommendations.OnlineTrack;
import com.audiopile.app.ui.common.UiState;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.*;

/** Checks bound row action routing, stable progress geometry and accessible suggestion-only removal. */
@RunWith(AndroidJUnit4.class)
public class RecommendationRowsTest {
    @Test public void adjacentActionsRemainReachableDuringPreviewPreparationWithoutStartingAnotherPreview() {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        instrumentation.runOnMainSync(() -> {
            var context = new ContextThemeWrapper(instrumentation.getTargetContext(), R.style.Theme_Audiopile);
            var listener = new Actions();
            var adapter = new TrackAdapter(listener, true);
            var track = new OnlineTrack("https://www.youtube.com/watch?v=00000000001", "Long Song Title",
                    "Artist", 200);
            adapter.submitEntries(List.of(PlaylistEntry.fromPath("../Music/source.m4a")));
            adapter.submitRecommendations(UiState.success(batch(track, false)));
            int position = 2;
            var holder = adapter.onCreateViewHolder(new FrameLayout(context), adapter.getItemViewType(position));
            adapter.onBindViewHolder(holder, position);
            var row = (ViewGroup) holder.itemView;
            layout(row, 360);
            View here = row.findViewById(R.id.add_recommendation);
            View elsewhere = row.findViewById(R.id.add_recommendation_elsewhere);
            Rect titleBefore = bounds(row, row.findViewById(R.id.title));
            Rect otherBefore = bounds(row, elsewhere);
            assertTrue(elsewhere.performClick());
            assertTrue(here.performClick());
            assertEquals(1, listener.other);
            assertEquals(1, listener.here);
            assertEquals(0, listener.preview);

            adapter.submitRecommendations(UiState.success(batch(track, true)));
            adapter.onBindViewHolder(holder, position, List.of(Boolean.TRUE));
            layout(row, 360);
            assertEquals(titleBefore, bounds(row, row.findViewById(R.id.title)));
            assertEquals(otherBefore, bounds(row, elsewhere));
            assertTrue(elsewhere.performClick());
            assertEquals(2, listener.other);
            assertEquals(0, listener.preview);
            assertTrue(ViewCompat.performAccessibilityAction(row,
                    AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_DISMISS.getId(), null));
            assertEquals(1, listener.dismiss);
            adapter.submitRecommendations(UiState.success(new PlaylistRecommendationsViewModel.Batch(
                    List.of(track), Set.of(track.url()), track.url(), false, true, Map.of(),
                    null, true, 99)));
            adapter.onBindViewHolder(holder, position);
            layout(row, 360);
            assertFalse(here.isEnabled());
            assertFalse(elsewhere.isEnabled());
            assertEquals(otherBefore, bounds(row, elsewhere));
        });
    }

    @Test public void recommendationRowsMatchSharedTrackGeometryAndKeepDistinctActionTargetsAtNarrowWidths() {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        instrumentation.runOnMainSync(() -> {
            var context = new ContextThemeWrapper(instrumentation.getTargetContext(), R.style.Theme_Audiopile);
            var inflater = android.view.LayoutInflater.from(context);
            var normal = (ViewGroup) inflater.inflate(R.layout.item_track, null);
            normal.findViewById(R.id.cover_art).setVisibility(View.VISIBLE);
            var recommended = (ViewGroup) inflater.inflate(R.layout.item_recommendation, null);
            for (int width : new int[]{320, 360, 600}) {
                layout(normal, width);
                layout(recommended, width);
                assertEquals(normal.getMeasuredHeight(), recommended.getMeasuredHeight());
                assertEquals(bounds(normal, normal.findViewById(R.id.title)).left,
                        bounds(recommended, recommended.findViewById(R.id.title)).left);
                Rect here = bounds(recommended, recommended.findViewById(R.id.add_recommendation));
                Rect other = bounds(recommended, recommended.findViewById(R.id.add_recommendation_elsewhere));
                assertTrue(here.right <= other.left);
                assertEquals(Math.round(48 * context.getResources().getDisplayMetrics().density), other.width());
                assertTrue(bounds(recommended, recommended.findViewById(R.id.title)).width() > 0);
                assertTrue(other.right <= recommended.getWidth());
            }
        });
    }

    private static PlaylistRecommendationsViewModel.Batch batch(OnlineTrack track, boolean preparing) {
        return new PlaylistRecommendationsViewModel.Batch(List.of(track), Set.of(), preparing ? track.url() : null,
                false, true, Map.of(), null, preparing, preparing ? 99 : -1);
    }

    private static void layout(View row, int widthDp) {
        float density = row.getResources().getDisplayMetrics().density;
        row.measure(View.MeasureSpec.makeMeasureSpec(Math.round(widthDp * density), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        row.layout(0, 0, row.getMeasuredWidth(), row.getMeasuredHeight());
    }

    private static Rect bounds(ViewGroup root, View child) {
        Rect bounds = new Rect(0, 0, child.getWidth(), child.getHeight());
        root.offsetDescendantRectToMyCoords(child, bounds);
        return bounds;
    }

    private static final class Actions implements TrackAdapter.IListener {
        int here, other, preview, dismiss;
        public void onAddRecommendation(OnlineTrack track) { here++; }
        public void onChooseRecommendationDestination(OnlineTrack track) { other++; }
        public void onPreviewRecommendation(OnlineTrack track) { preview++; }
        public void onDismissRecommendation(OnlineTrack track) { dismiss++; }
        public void onRemoveRequested(int position, PlaylistEntry entry) {}
        public void onShareRequested(PlaylistEntry entry) {}
        public void onQueueRequested(PlaylistEntry entry) {}
        public void onAddToPlaylistRequested(PlaylistEntry entry) {}
        public void onFillDetailsRequested(PlaylistEntry entry) {}
        public void onPlayRequested(int position, PlaylistEntry entry) {}
        public void onDeleteRequested(PlaylistEntry entry) {}
        public void onRefreshRecommendations() {}
    }
}
