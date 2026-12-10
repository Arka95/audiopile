package com.audiopile.app.ui.common;

import android.app.ActivityOptions;
import android.content.Intent;
import android.os.Build;
import android.view.View;

import androidx.appcompat.app.AppCompatActivity;

import com.audiopile.app.R;
import com.audiopile.app.databinding.ActivityShellBinding;
import com.audiopile.app.ui.home.MainActivity;
import com.google.android.material.bottomnavigation.BottomNavigationView;

/** Provides one pinned navigation shell for every Audiopile activity. */
public abstract class NavigationActivity extends AppCompatActivity {
    public static final String EXTRA_DESTINATION = "navigation_destination";
    private static int activeDestination = R.id.nav_home;
    private ActivityShellBinding shell;
    private LandscapeNavigation landscape;

    @Override public void setContentView(View content) {
        shell = ActivityShellBinding.inflate(getLayoutInflater());
        landscape = new LandscapeNavigation(shell);
        shell.screenContent.addView(content);
        super.setContentView(shell.getRoot());
        ScreenInsets.apply(getWindow(), shell.getRoot());
        shell.bottomNavigation.setOnItemSelectedListener(item -> {
            TapFeedback.click(shell.bottomNavigation);
            if (Build.VERSION.SDK_INT >= 34) {
                overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0);
            }
            startActivity(new Intent(this, MainActivity.class)
                    .putExtra(EXTRA_DESTINATION, item.getItemId())
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP
                            | Intent.FLAG_ACTIVITY_NO_ANIMATION),
                    ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle());
            overridePendingTransition(0, 0);
            return true;
        });
        shell.bottomNavigation.getMenu().findItem(activeDestination).setChecked(true);
        if (showMiniPlayer()) new com.audiopile.app.ui.playback.MiniPlayer(
                this, shell.miniPlayer, this::onMiniPlayerPlayPause);
    }

    protected boolean showMiniPlayer() { return true; }
    protected void onMiniPlayerPlayPause() {}

    protected BottomNavigationView bottomNavigation() { return shell.bottomNavigation; }

    /** Dock static content and playback/navigation left of the current list in landscape.
     * Portrait and destinations that opt out retain the existing full-width shell.
     */
    protected void setLandscapeContent(boolean enabled, View header) {
        landscape.show(enabled, header);
    }

    protected void selectNavigationDestination(int destination) {
        activeDestination = destination;
        shell.bottomNavigation.getMenu().findItem(destination).setChecked(true);
    }
}
