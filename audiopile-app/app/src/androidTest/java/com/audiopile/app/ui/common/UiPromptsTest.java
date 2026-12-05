package com.audiopile.app.ui.common;

import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.InsetDrawable;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.widget.TextView;
import android.widget.FrameLayout;

import androidx.appcompat.app.AlertDialog;
import androidx.core.graphics.ColorUtils;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.audiopile.app.R;
import com.audiopile.app.databinding.ActivitySettingsBinding;
import com.audiopile.app.databinding.SheetAddToPlaylistBinding;
import com.audiopile.app.ui.playback.NowPlayingActivity;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.snackbar.Snackbar;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** Checks confirmation gating and rendered transient surfaces without queuing jobs or playing media. */
@RunWith(AndroidJUnit4.class)
public class UiPromptsTest {
    @Test public void refreshAndSyncRunOnlyAfterExplicitConfirmation() {
        var calls = new AtomicInteger();
        try (var scenario = ActivityScenario.launch(NowPlayingActivity.class)) {
            scenario.onActivity(activity -> {
                for (int action : new int[] {R.string.refresh, R.string.sync}) {
                    var cancelled = UiPrompts.confirm(activity, action, "Confirm action", action, calls::incrementAndGet);
                    assertEquals(0, calls.get());
                    cancelled.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
                    assertEquals(0, calls.get());
                    var dismissed = UiPrompts.confirm(activity, action, "Confirm action", action, calls::incrementAndGet);
                    dismissed.cancel();
                    assertEquals(0, calls.get());
                }
                var accepted = UiPrompts.confirm(activity, R.string.sync, "Confirm action",
                        R.string.sync, calls::incrementAndGet);
                assertEquals(0, calls.get());
                accepted.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            assertEquals(1, calls.get());
        }
    }

    @Test public void dialogsSheetsDropdownsAndMessagesRemainReadableInBothThemes() {
        try (var scenario = ActivityScenario.launch(NowPlayingActivity.class)) {
            scenario.onActivity(activity -> {
                for (int theme : new int[] {R.style.Theme_Audiopile, R.style.Theme_Audiopile_Player}) {
                    for (int mode : new int[] {Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES}) {
                        var context = new ContextThemeWrapper(activity, theme);
                        var configuration = new Configuration(activity.getResources().getConfiguration());
                        configuration.uiMode = (configuration.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | mode;
                        context.applyOverrideConfiguration(configuration);
                        var dialog = UiPrompts.dialog(context).setTitle("Title").setMessage("Message")
                                .setPositiveButton(R.string.cancel, null).create();
                        try {
                            dialog.show();
                            assertPopupSurface(dialog.getWindow().getDecorView().getBackground(), context);
                            assertReadable(((TextView) dialog.findViewById(android.R.id.message)).getCurrentTextColor());
                            assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).getStateListAnimator() != null);
                        } finally {
                            dialog.dismiss();
                        }
                        var sheet = new BottomSheetDialog(UiPrompts.context(context));
                        var content = SheetAddToPlaylistBinding.inflate(LayoutInflater.from(sheet.getContext()));
                        sheet.setContentView(content.getRoot());
                        try {
                            sheet.show();
                            assertPopupSurface(sheet.findViewById(
                                    com.google.android.material.R.id.design_bottom_sheet).getBackground(), context);
                            assertReadable(content.emptyPlaylists.getCurrentTextColor());
                            assertEquals(context.getColor(R.color.audiopile_accent),
                                    content.newPlaylist.getBackgroundTintList().getDefaultColor());
                        } finally {
                            sheet.dismiss();
                        }
                        var anchor = new FrameLayout(context);
                        anchor.setId(android.R.id.content);
                        var snackbar = Snackbar.make(anchor, "Message", Snackbar.LENGTH_LONG);
                        assertPopupSurface(snackbar.getView().getBackground(), context);
                        assertEquals(Color.WHITE, ((TextView) snackbar.getView().findViewById(
                                com.google.android.material.R.id.snackbar_text)).getCurrentTextColor());
                        if (theme == R.style.Theme_Audiopile) {
                            var settings = ActivitySettingsBinding.inflate(LayoutInflater.from(context));
                            settings.preferredFormatDropdown.setSimpleItems(new String[] {"Format"});
                            TextView item = (TextView) settings.preferredFormatDropdown.getAdapter()
                                    .getView(0, null, settings.getRoot());
                            assertEquals(Color.WHITE, item.getCurrentTextColor());
                            assertPopupSurface(settings.preferredFormatDropdown.getDropDownBackground(), context);
                        }

                    }
                }
            });
        }
    }

    /** Require standard readable contrast on the shared black popup surface.
     * Both primary white and intentionally muted secondary text must remain legible.
     */
    private static void assertReadable(int color) {
        assertTrue("Popup text needs readable contrast on black.", ColorUtils.calculateContrast(color, Color.BLACK) >= 4.5);
    }

    /** Render the actual widget background to verify black fill and a visible green outline.
     * Unwrap window insets so the same check covers dialogs, bottom sheets and status messages.
     */
    private static void assertPopupSurface(Drawable drawable, android.content.Context context) {
        while (drawable instanceof InsetDrawable inset) drawable = inset.getDrawable();
        Bitmap bitmap = Bitmap.createBitmap(240, 240, Bitmap.Config.ARGB_8888);
        try {
            drawable.setBounds(0, 0, 240, 240);
            drawable.draw(new Canvas(bitmap));
            assertEquals("Transient surfaces must stay black.", Color.BLACK, bitmap.getPixel(120, 120));
            boolean green = false;
            for (int x = 0; x < 120; x++) green |= bitmap.getPixel(x, 120)
                    == context.getColor(R.color.audiopile_accent);
            assertTrue("Transient surfaces need the shared green outline.", green);
        } finally {
            bitmap.recycle();
        }
    }
}
