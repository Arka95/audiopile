package com.audiopile.app.ui.settings;

import android.content.Intent;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.audiopile.app.R;

import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** Confirms settings is a dedicated screen without the shared playback/navigation shell. */
@RunWith(AndroidJUnit4.class)
public class SettingsScreenTest {
    @Test public void settingsOpensWithoutBottomNavigationOrMiniPlayer() {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var context = instrumentation.getTargetContext();
        var activity = instrumentation.startActivitySync(new Intent(context, SettingsActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try {
            assertNull(activity.findViewById(R.id.bottom_navigation));
            assertNull(activity.findViewById(R.id.mini_player));
            assertTrue(activity.findViewById(R.id.library_root_guidance).isShown());
        } finally {
            instrumentation.runOnMainSync(activity::finish);
        }
    }
}
