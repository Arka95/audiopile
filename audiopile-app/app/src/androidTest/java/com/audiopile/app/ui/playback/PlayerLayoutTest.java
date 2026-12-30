package com.audiopile.app.ui.playback;

import android.graphics.Rect;
import android.content.res.Configuration;
import android.content.pm.ActivityInfo;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ScrollView;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.core.app.ActivityScenario;
import androidx.test.runner.lifecycle.ActivityLifecycleCallback;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;
import androidx.test.platform.app.InstrumentationRegistry;

import com.audiopile.app.R;
import com.audiopile.app.databinding.ActivityNowPlayingBinding;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

/** Checks player geometry and real activity rotation without starting audio or changing device settings. */
@RunWith(AndroidJUnit4.class)
public class PlayerLayoutTest {
    @Test public void rotatingTheActivitySelectsAndRestoresTheLandscapeLayout() throws Exception {
        try (var scenario = ActivityScenario.launch(NowPlayingActivity.class)) {
            rotate(scenario, false);
            scenario.onActivity(activity ->
                    assertNull(activity.findViewById(R.id.landscape_controls_pane)));
            rotate(scenario, true);
            scenario.onActivity(activity -> {
                assertNotNull(activity.findViewById(R.id.landscape_cover_art_pane));
                assertNotNull(activity.findViewById(R.id.landscape_controls_pane));
            });
            rotate(scenario, false);
            scenario.onActivity(activity ->
                    assertNull(activity.findViewById(R.id.landscape_controls_pane)));
        }
    }

    @Test public void metadataAndLoadingOverlaysKeepPlayerAnchorsFixed() {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        instrumentation.runOnMainSync(() -> {
            for (int[] size : List.of(new int[] {360, 760}, new int[] {640, 360})) {
                var context = context(size[0], size[1], 1f);
                float density = context.getResources().getDisplayMetrics().density;
                var view = ActivityNowPlayingBinding.inflate(LayoutInflater.from(context));
                view.title.setText("Short title");
                view.artist.setText("Artist");
                layout(view, Math.round(size[0] * density), Math.round(size[1] * density));
                var baseline = anchors(view);
                View previousOption = null;
                for (View option : List.of(view.share, view.queue, view.options, view.equalizer)) {
                    View group = (View) option.getParent();
                    if (previousOption != null) {
                        assertTrue("Shortcut groups need visible horizontal spacing.",
                                bounds(view, group).left - bounds(view, previousOption).right
                                        >= Math.round(8 * density));
                    }
                    previousOption = group;
                }
                assertTrue("Shortcuts need separation from transport controls.",
                        bounds(view, (View) view.share.getParent().getParent()).top
                                - bounds(view, view.playPause).bottom >= Math.round(16 * density));

                view.title.setText("A much longer song title that wraps onto the second line of its reserved metadata slot");
                view.artist.setText("A long artist credit that stays within its own single-line slot");
                view.buffering.setVisibility(View.VISIBLE);
                layout(view, Math.round(size[0] * density), Math.round(size[1] * density));
                assertEquals("Buffering and long metadata must not move player controls.", baseline, anchors(view));

                view.buffering.setVisibility(View.GONE);
                view.status.setText(R.string.playback_file_error);
                view.status.setVisibility(View.VISIBLE);
                layout(view, Math.round(size[0] * density), Math.round(size[1] * density));
                assertEquals("Error overlay must not consume layout space.", baseline, anchors(view));

                view.title.setText("");
                view.artist.setText("");
                view.status.setVisibility(View.GONE);
                layout(view, Math.round(size[0] * density), Math.round(size[1] * density));
                assertEquals("Missing metadata must preserve the same placeholders.", baseline, anchors(view));
            }
        });
    }

    @Test public void landscapeArtStaysFixedAndSquareWhileControlsScrollIndependently() {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        instrumentation.runOnMainSync(() -> {
            for (float fontScale : new float[] {1f, 1.5f}) {
                var context = context(640, 240, fontScale);
                float density = context.getResources().getDisplayMetrics().density;
                var view = ActivityNowPlayingBinding.inflate(LayoutInflater.from(context));
                view.title.setText("A long song title that scrolls horizontally");
                view.artist.setText("Artist");
                layout(view, Math.round(640 * density), Math.round(240 * density));
                Rect coverArt = bounds(view, view.coverArt);
                var pane = (ScrollView) view.getRoot().findViewById(R.id.landscape_controls_pane);
                Rect controls = bounds(view, pane);
                assertEquals(coverArt.width(), coverArt.height());
                assertTrue(coverArt.width() > 0);
                assertTrue(coverArt.top >= 0);
                assertTrue(coverArt.bottom <= view.getRoot().getHeight());
                assertTrue(coverArt.right <= controls.left);
                assertTrue(bounds(view, view.seek).left >= controls.left);
                int distance = pane.getChildAt(0).getHeight() - pane.getHeight();
                assertTrue("Short landscape must keep overflowing options reachable.", distance > 0);
                pane.scrollTo(0, distance);
                assertEquals("Scrolling controls must not move album art.", coverArt, bounds(view, view.coverArt));
                for (View option : List.of(view.share, view.queue, view.options, view.equalizer)) {
                    Rect button = bounds(view, option);
                    assertTrue(button.left >= controls.left && button.right <= controls.right);
                    assertTrue(button.top >= controls.top && button.bottom <= controls.bottom);
                }
            }
        });
    }

    private static ContextThemeWrapper context(int width, int height, float fontScale) {
        var base = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var configuration = new Configuration(base.getResources().getConfiguration());
        configuration.orientation = width > height
                ? Configuration.ORIENTATION_LANDSCAPE : Configuration.ORIENTATION_PORTRAIT;
        configuration.screenWidthDp = width;
        configuration.screenHeightDp = height;
        configuration.fontScale = fontScale;
        return new ContextThemeWrapper(base.createConfigurationContext(configuration), R.style.Theme_Audiopile_Player);
    }

    /** Wait for the activity to resume using the requested orientation's resources.
     * Activity-local requests exercise Android recreation without altering auto-rotate settings.
     */
    private static void rotate(ActivityScenario<NowPlayingActivity> scenario, boolean landscape) throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        int orientation = landscape ? Configuration.ORIENTATION_LANDSCAPE : Configuration.ORIENTATION_PORTRAIT;
        var resumed = new CountDownLatch(1);
        ActivityLifecycleCallback callback = (activity, stage) -> {
            if (activity instanceof NowPlayingActivity && stage == Stage.RESUMED
                    && activity.getResources().getConfiguration().orientation == orientation) resumed.countDown();
        };
        instrumentation.runOnMainSync(() ->
                ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(callback));
        try {
            scenario.onActivity(activity -> {
                activity.setRequestedOrientation(landscape
                        ? ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
                if (activity.getResources().getConfiguration().orientation == orientation) resumed.countDown();
            });
            assertTrue("The activity must recreate in the requested orientation.", resumed.await(10, TimeUnit.SECONDS));
            instrumentation.waitForIdleSync();
        } finally {
            instrumentation.runOnMainSync(() ->
                    ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(callback));
        }
    }

    private static Rect bounds(ActivityNowPlayingBinding view, View child) {
        Rect rect = new Rect(0, 0, child.getWidth(), child.getHeight());
        view.getRoot().offsetDescendantRectToMyCoords(child, rect);
        return rect;
    }

    private static void layout(ActivityNowPlayingBinding view, int width, int height) {
        view.getRoot().measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        view.getRoot().layout(0, 0, width, height);
    }

    private static List<Rect> anchors(ActivityNowPlayingBinding view) {
        List<Rect> bounds = new ArrayList<>();
        ViewGroup root = view.getRoot();
        for (View anchor : List.of(view.coverArt, view.title, view.artist, view.seek, view.playPause,
                view.share, view.queue, view.options, view.equalizer)) {
            Rect rect = new Rect(0, 0, anchor.getWidth(), anchor.getHeight());
            root.offsetDescendantRectToMyCoords(anchor, rect);
            bounds.add(rect);
        }
        return bounds;
    }
}
