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
import static org.junit.Assert.assertEquals;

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
                view.directoryStatus.setText("Location: USB drive / Audiopile / A long selected music library directory");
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
                for (var description : List.of(view.directoryStatus, view.libraryRootGuidance)) {
                    var textLayout = description.getLayout();
                    assertTrue("Library descriptions must wrap instead of truncating.", textLayout.getLineCount() > 1);
                    assertEquals(description.length(), textLayout.getLineEnd(textLayout.getLineCount() - 1));
                    for (int line = 0; line < textLayout.getLineCount(); line++) {
                        assertEquals("Every line must remain readable.", 0, textLayout.getEllipsisCount(line));
                    }
                    assertTrue(description.getHeight() - description.getCompoundPaddingTop()
                            - description.getCompoundPaddingBottom() >= textLayout.getHeight());
                }
                assertTrue(bounds(view.getRoot(), view.directoryStatus).bottom
                        <= bounds(view.getRoot(), view.libraryRootGuidance).top);
                assertTrue(bounds(view.getRoot(), view.libraryRootGuidance).bottom
                        <= bounds(view.getRoot(), view.backendButton).top);
            }
        });
    }

    private static Rect bounds(ViewGroup root, View child) {
        Rect bounds = new Rect(0, 0, child.getWidth(), child.getHeight());
        root.offsetDescendantRectToMyCoords(child, bounds);
        return bounds;
    }
}
