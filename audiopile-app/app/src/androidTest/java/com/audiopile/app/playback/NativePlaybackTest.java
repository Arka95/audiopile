package com.audiopile.app.playback;

import android.content.ComponentName;
import android.content.Intent;
import android.os.SystemClock;
import android.view.View;
import android.view.MotionEvent;
import android.view.ViewConfiguration;

import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.R;
import com.audiopile.app.ui.common.NavigationActivity;
import com.audiopile.app.ui.home.MainActivity;
import com.audiopile.app.ui.playback.NowPlayingActivity;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Locale;
import java.util.List;
import java.io.File;
import java.io.FileOutputStream;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** Opt-in device acceptance reads existing local audio without modifying library files. */
@RunWith(AndroidJUnit4.class)
public class NativePlaybackTest {
    @Test public void localQueueKeepsPlayingInBackgroundAndRespondsToSessionControls() throws Exception {
        assumeTrue("Requires explicit local playback authorization.",
                "true".equals(InstrumentationRegistry.getArguments().getString("allow_local_playback")));
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var application = (AudiopileApplication) instrumentation.getTargetContext().getApplicationContext();
        var tracks = application.getPlaylistRepository().getCachedLibraryTracks().stream()
                .filter(track -> track.getRelativePlaylistPath().toLowerCase(Locale.ROOT).endsWith(".m4a"))
                .limit(2).toList();
        assertEquals("Two existing M4A songs are required.", 2, tracks.size());
        var activity = instrumentation.startActivitySync(new Intent(application, MainActivity.class)
                .putExtra(NavigationActivity.EXTRA_DESTINATION, R.id.nav_all_tracks)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        main(() -> {
            activity.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            return null;
        });
        var future = main(() -> new MediaController.Builder(application,
                new SessionToken(application, new ComponentName(application, PlaybackService.class))).buildAsync());
        MediaController player = future.get(10, TimeUnit.SECONDS);
        try {
            main(() -> {
                application.getPlayback().play(PlaybackQueue.library(tracks, tracks.get(0)));
                return null;
            });
            await(() -> main(player::isPlaying), 15_000);
            assertEquals(2, (int) main(player::getMediaItemCount));
            verifyPlayerScreens(activity, player);
            long started = main(player::getCurrentPosition);
            instrumentation.getUiAutomation().performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME);
            await(() -> main(player::getCurrentPosition) > started + 1000 && main(player::isPlaying), 8_000);
            main(() -> { player.pause(); return null; });
            await(() -> !main(player::isPlaying), 5_000);
            main(() -> {
                player.setShuffleModeEnabled(true);
                player.setRepeatMode(Player.REPEAT_MODE_ALL);
                player.seekTo(5000);
                return null;
            });
            assertTrue(main(player::getShuffleModeEnabled));
            assertEquals(Player.REPEAT_MODE_ALL, (int) main(player::getRepeatMode));
            assertTrue(main(player::getCurrentPosition) >= 4500);
            main(() -> {
                player.setShuffleModeEnabled(false);
                player.seekToNextMediaItem();
                player.play();
                return null;
            });
            await(() -> main(player::getCurrentMediaItemIndex) == 1 && main(player::isPlaying), 10_000);
            main(() -> { player.removeMediaItem(0); return null; });
            assertEquals(1, (int) main(player::getMediaItemCount));
        } finally {
            main(() -> {
                player.stop();
                player.clearMediaItems();
                player.setRepeatMode(Player.REPEAT_MODE_OFF);
                player.setShuffleModeEnabled(false);
                player.release();
                activity.finish();
                return null;
            });
        }
    }

    private static void verifyPlayerScreens(android.app.Activity activity, MediaController player) throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        await(() -> main(() -> activity.findViewById(R.id.mini_player).getVisibility() == View.VISIBLE), 5_000);
        assertFalse("The global Audiopile header belongs only on Playlists home.",
                main(() -> activity.findViewById(R.id.toolbar).isShown()));
        assertTrue(main(() -> activity.findViewById(R.id.previous).isShown()));
        int miniPlayWidth = main(() -> activity.findViewById(R.id.play_pause).getWidth());
        screenshot("player-mini.png");
        List<MediaItem> original = main(() -> List.of(player.getMediaItemAt(0), player.getMediaItemAt(1)));
        var monitor = instrumentation.addMonitor(NowPlayingActivity.class.getName(), null, false);
        android.app.Activity nowPlaying = null;
        try {
            main(() -> activity.findViewById(R.id.open_player).performClick());
            nowPlaying = monitor.waitForActivityWithTimeout(5_000);
            assertNotNull("The mini-player must open Now Playing.", nowPlaying);
            instrumentation.waitForIdleSync();
            instrumentation.getUiAutomation().waitForIdle(300, 5_000);
            android.app.Activity screen = nowPlaying;
            main(() -> {
                screen.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                return null;
            });
            assertNull("Expanded playback must not include app navigation.",
                    main(() -> screen.findViewById(R.id.bottom_navigation)));
            assertTrue("Expanded playback keeps Android's system navigation bar visible.",
                    main(() -> ViewCompat.getRootWindowInsets(screen.getWindow().getDecorView())
                            .isVisible(WindowInsetsCompat.Type.navigationBars())));
            assertTrue(main(() -> screen.findViewById(R.id.seek).isEnabled()));
            assertTrue(main(() -> screen.findViewById(R.id.share).isShown()));
            assertTrue(main(() -> screen.findViewById(R.id.options).isShown()));
            assertTrue(main(() -> screen.findViewById(R.id.options)
                    .getGlobalVisibleRect(new android.graphics.Rect())));
            assertTrue(main(() -> screen.findViewById(R.id.play_pause).getWidth() > miniPlayWidth));
            screenshot("player-expanded.png");
            String currentId = main(() -> player.getCurrentMediaItem().mediaId);
            main(() -> { screen.findViewById(R.id.options).performClick(); return null; });
            instrumentation.waitForIdleSync();
            var options = instrumentation.getUiAutomation().getRootInActiveWindow();
            var addToQueue = options.findAccessibilityNodeInfosByText(screen.getString(R.string.add_to_queue));
            assertFalse("Song options must include Add to Queue.", addToQueue.isEmpty());
            var addToQueueAction = addToQueue.get(0);
            while (addToQueueAction != null && !addToQueueAction.isClickable()) {
                addToQueueAction = addToQueueAction.getParent();
            }
            assertNotNull("Add to Queue must be an actionable menu row.", addToQueueAction);
            assertTrue(addToQueueAction.performAction(
                    android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK));
            await(() -> main(player::getMediaItemCount) == 3, 5_000);
            assertEquals("Adding a song must not interrupt the current track.", currentId,
                    main(() -> player.getCurrentMediaItem().mediaId));
            main(() -> { player.removeMediaItem(2); return null; });
            verifyCoverArtTransport(screen, player);
            main(() -> {
                player.addMediaItem(original.get(0).buildUpon().setMediaId("duplicate-occurrence").build());
                return screen.findViewById(R.id.queue).performClick();
            });
            instrumentation.waitForIdleSync();
            instrumentation.getUiAutomation().waitForIdle(300, 5_000);
            assertNotNull("The queue must have an accessible window.",
                    instrumentation.getUiAutomation().getRootInActiveWindow());
            var dialog = instrumentation.getUiAutomation().getRootInActiveWindow();
            assertFalse(dialog.findAccessibilityNodeInfosByText(
                    screen.getString(R.string.playback_queue)).isEmpty());
            verifyQueueGestures(screen, player, original.get(0).mediaId);
        } finally {
            instrumentation.removeMonitor(monitor);
            if (nowPlaying != null) {
                android.app.Activity screen = nowPlaying;
                main(() -> { screen.finish(); return null; });
                instrumentation.waitForIdleSync();
            }
            main(() -> {
                player.setMediaItems(original, 0, 0);
                player.prepare();
                player.play();
                return null;
            });
            await(() -> main(player::isPlaying), 10_000);
        }
    }

    private static void verifyCoverArtTransport(android.app.Activity screen, MediaController player) {
        android.graphics.Rect coverArt = main(() -> {
            var bounds = new android.graphics.Rect();
            assertTrue(screen.findViewById(R.id.cover_art).getGlobalVisibleRect(bounds));
            return bounds;
        });
        touch(coverArt.centerX(), coverArt.centerY(), coverArt.right - 8, coverArt.centerY(), false, null);
        await(() -> main(player::getCurrentMediaItemIndex) == 1, 5_000);
        touch(coverArt.centerX(), coverArt.centerY(), coverArt.left + 8, coverArt.centerY(), false, null);
        await(() -> main(player::getCurrentMediaItemIndex) == 0, 5_000);
    }

    /** Exercise real touch gestures while playback and duplicate queue occurrences are present.
     * The queue is restored by the caller; no playlist or audio file is changed.
     */
    private static void verifyQueueGestures(android.app.Activity screen, MediaController player,
            String originalFirst) throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var windows = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
                .getUiAutomation().getRootInActiveWindow();
        var nodes = windows.findAccessibilityNodeInfosByViewId("com.audiopile.app:id/playback_queue_list");
        assertFalse("The queue list must be visible.", nodes.isEmpty());
        android.graphics.Rect bounds = new android.graphics.Rect();
        nodes.get(0).getBoundsInScreen(bounds);
        float density = screen.getResources().getDisplayMetrics().density;
        float rowHeight = 64 * density;
        float x = bounds.left + bounds.width() * .4f;
        float first = bounds.top + rowHeight / 2;
        float third = first + rowHeight * 2.35f;
        screenshot("player-queue.png");
        touch(x, first, x, third, true, null);
        screenshot("player-queue-after.png");
        await(() -> main(() -> player.getMediaItemAt(2).mediaId.equals(originalFirst)), 5_000);
        assertEquals("Moving a playing song must retain the current occurrence.",
                originalFirst, main(() -> player.getCurrentMediaItem().mediaId));
        float second = first + rowHeight;
        touch(bounds.right - 16 * density, second, bounds.left + 4 * density, second, false,
                () -> main(() -> { player.seekToDefaultPosition(0); return null; }));
        await(() -> main(player::getMediaItemCount) == 2, 5_000);
        assertTrue(main(() -> player.getMediaItemAt(1).mediaId.equals(originalFirst)));
        assertFalse(main(() -> player.getMediaItemAt(0).mediaId.equals("duplicate-occurrence")));
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
    }

    private static void touch(float fromX, float fromY, float toX, float toY,
            boolean hold, Runnable duringGesture) {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        long start = SystemClock.uptimeMillis();
        pointer(start, MotionEvent.ACTION_DOWN, fromX, fromY);
        if (hold) SystemClock.sleep(ViewConfiguration.getLongPressTimeout() + 150);
        for (int step = 1; step <= 20; step++) {
            pointer(start, MotionEvent.ACTION_MOVE, fromX + (toX - fromX) * step / 20,
                    fromY + (toY - fromY) * step / 20);
            if (step == 10 && duringGesture != null) duringGesture.run();
            SystemClock.sleep(20);
        }
        pointer(start, MotionEvent.ACTION_UP, toX, toY);
        instrumentation.waitForIdleSync();
    }

    private static void pointer(long start, int action, float x, float y) {
        MotionEvent event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, x, y, 0);
        event.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
        try {
            InstrumentationRegistry.getInstrumentation().sendPointerSync(event);
        } finally {
            event.recycle();
        }
    }

    private static void screenshot(String name) throws Exception {
        if (!"true".equals(InstrumentationRegistry.getArguments().getString("capture_player_ui"))) return;
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        instrumentation.waitForIdleSync();
        instrumentation.getUiAutomation().waitForIdle(300, 5_000);
        var bitmap = instrumentation.getUiAutomation().takeScreenshot();
        assertNotNull(bitmap);
        try (var output = new FileOutputStream(new File(instrumentation.getTargetContext().getCacheDir(), name))) {
            assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output));
        } finally {
            bitmap.recycle();
        }
    }

    private static <T> T main(Supplier<T> operation) {
        AtomicReference<T> result = new AtomicReference<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> result.set(operation.get()));
        return result.get();
    }

    private static void await(BooleanSupplier condition, long timeout) {
        long deadline = SystemClock.elapsedRealtime() + timeout;
        while (!condition.getAsBoolean() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100);
        assertTrue("The requested playback state did not arrive.", condition.getAsBoolean());
    }
}
