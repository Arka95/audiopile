package com.audiopile.app.ui.equalizer;

import android.view.ContextThemeWrapper;
import android.view.View;
import android.widget.LinearLayout;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.audiopile.app.R;
import com.google.android.material.slider.Slider;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Locale;

import static org.junit.Assert.assertTrue;

/** Checks spoken equalizer values without starting playback or modifying audio settings. */
@RunWith(AndroidJUnit4.class)
public class EqSliderRowAccessibilityTest {
    @Test public void linearGainAnnouncesDecibelsAndTracksValueChanges() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            var parent = parent();
            var row = EqSliderRow.linear(parent, "Gain", -12, 12,
                    value -> String.format(Locale.ROOT, "%+.1f dB", value), ignored -> {});
            row.show(6);
            assertSpokenValue(parent, "+6.0 dB");
            row.show(-3);
            assertSpokenValue(parent, "-3.0 dB");
        });
    }

    @Test public void logarithmicFrequencyAnnouncesHertzInsteadOfNormalizedPosition() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            var parent = parent();
            var row = EqSliderRow.logarithmic(parent, "Frequency", 20, 20000,
                    value -> String.format(Locale.ROOT, "%.0f Hz", value), ignored -> {});
            row.show(1000);
            assertSpokenValue(parent, "1000 Hz");
        });
    }

    /** Create a themed row host without an activity, service or audio device.
     * The same equalizer theme supplies the Material slider's accessibility delegate.
     */
    private static LinearLayout parent() {
        var context = new ContextThemeWrapper(
                InstrumentationRegistry.getInstrumentation().getTargetContext(), R.style.Theme_Audiopile_Player);
        return new LinearLayout(context);
    }

    /** Inspect the slider thumb exposed to accessibility services.
     * Its description must contain the converted value rather than the internal 0..1 position.
     */
    private static void assertSpokenValue(LinearLayout parent, String expected) {
        Slider slider = parent.findViewById(R.id.slider);
        int width = Math.round(320 * parent.getResources().getDisplayMetrics().density);
        parent.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.AT_MOST));
        parent.layout(0, 0, parent.getMeasuredWidth(), parent.getMeasuredHeight());
        var thumb = slider.getAccessibilityNodeProvider().createAccessibilityNodeInfo(0);
        assertTrue("The accessible thumb must announce the formatted parameter value.",
                String.valueOf(thumb.getContentDescription()).contains(expected));
    }
}
