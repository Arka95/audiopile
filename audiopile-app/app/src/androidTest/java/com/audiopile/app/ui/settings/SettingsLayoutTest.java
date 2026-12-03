package com.audiopile.app.ui.settings;

import android.graphics.Rect;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.audiopile.app.R;
import com.audiopile.app.databinding.ActivitySettingsBinding;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.List;

import static org.junit.Assert.assertTrue;

/** Inflates compact settings without opening preferences or changing user configuration. */
@RunWith(AndroidJUnit4.class)
public class SettingsLayoutTest {
    @Test public void controlsStayBesideTheirLabelsOnNarrowAndRegularScreens() {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        instrumentation.runOnMainSync(() -> {
            var context = new ContextThemeWrapper(instrumentation.getTargetContext(), R.style.Theme_Audiopile);
            float density = context.getResources().getDisplayMetrics().density;
            for (int widthDp : List.of(320, 412)) {
                var view = ActivitySettingsBinding.inflate(LayoutInflater.from(context));
                view.chooseDirectoryButton.setText(R.string.change_directory);
                view.backendButton.setText(R.string.backend_sqlite_short);
                view.parallelButton.setText("10");
                view.preferredFormatDropdown.setText("WebM (Opus/Vorbis)", false);
                view.preferredBitrateDropdown.setText("192 kbps", false);
                view.directoryStatus.setText("A long selected library directory name that should stay on one line");
                int width = Math.round(widthDp * density);
                int height = Math.round(800 * density);
                view.getRoot().measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
                view.getRoot().layout(0, 0, width, height);
                for (View[] row : List.of(new View[] {view.libraryLabel, view.chooseDirectoryButton},
                        new View[] {view.backendLabel, view.backendButton},
                        new View[] {view.parallelLabel, view.parallelButton},
                        new View[] {view.formatLabel, view.preferredFormatDropdown},
                        new View[] {view.bitrateLabel, view.preferredBitrateDropdown})) {
                    Rect label = bounds(view.getRoot(), row[0]);
                    Rect control = bounds(view.getRoot(), row[1]);
                    assertTrue("Setting names need usable space.", label.width() > 0);
                    assertTrue("Controls belong to the right of their names.", label.right <= control.left);
                    assertTrue("Name and control must share a row.",
                            label.top < control.bottom && control.top < label.bottom);
                    assertTrue("Controls must fit the screen.", control.right <= width);
                }
                assertTrue(view.directoryStatus.getLineCount() <= 1);
            }
        });
    }

    private static Rect bounds(ViewGroup root, View child) {
        Rect bounds = new Rect(0, 0, child.getWidth(), child.getHeight());
        root.offsetDescendantRectToMyCoords(child, bounds);
        return bounds;
    }
}
