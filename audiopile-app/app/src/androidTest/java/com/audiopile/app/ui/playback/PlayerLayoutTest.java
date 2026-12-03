package com.audiopile.app.ui.playback;

import android.graphics.Rect;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.audiopile.app.R;
import com.audiopile.app.databinding.ActivityNowPlayingBinding;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;

/** Layout-only regression checks never play audio, access user files or change device settings. */
@RunWith(AndroidJUnit4.class)
public class PlayerLayoutTest {
    @Test public void metadataAndLoadingOverlaysKeepPlayerAnchorsFixed() {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        instrumentation.runOnMainSync(() -> {
            var context = new ContextThemeWrapper(instrumentation.getTargetContext(), R.style.Theme_Audiopile_Player);
            float density = context.getResources().getDisplayMetrics().density;
            for (int[] size : List.of(new int[] {360, 760}, new int[] {640, 360})) {
                var view = ActivityNowPlayingBinding.inflate(LayoutInflater.from(context));
                view.title.setText("Short title");
                view.artist.setText("Artist");
                layout(view, Math.round(size[0] * density), Math.round(size[1] * density));
                var baseline = anchors(view);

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

    private static void layout(ActivityNowPlayingBinding view, int width, int height) {
        view.getRoot().measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        view.getRoot().layout(0, 0, width, height);
    }

    private static List<Rect> anchors(ActivityNowPlayingBinding view) {
        List<Rect> bounds = new ArrayList<>();
        ViewGroup root = view.getRoot();
        for (View anchor : List.of(view.artwork, view.title, view.artist, view.seek, view.playPause,
                view.share, view.queue, view.options)) {
            Rect rect = new Rect(0, 0, anchor.getWidth(), anchor.getHeight());
            root.offsetDescendantRectToMyCoords(anchor, rect);
            bounds.add(rect);
        }
        return bounds;
    }
}
