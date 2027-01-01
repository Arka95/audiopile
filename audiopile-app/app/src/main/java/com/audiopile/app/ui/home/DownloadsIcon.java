package com.audiopile.app.ui.home;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.res.ColorStateList;
import android.view.View;
import android.widget.ImageButton;

import androidx.annotation.NonNull;
import androidx.appcompat.widget.TooltipCompat;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;

import com.audiopile.app.R;

/**
 * The Downloads button in the toolbar. It blinks green while a download is queued or running, and only while the
 * screen is visible. With Android's animations turned off it stays green without blinking.
 */
final class DownloadsIcon implements DefaultLifecycleObserver {
    private static final float DIMMED = 0.2f;
    private static final long FADE_MILLIS = 600;
    private final ImageButton button;
    private final ObjectAnimator blink;
    private boolean active;
    private boolean visible;

    DownloadsIcon(LifecycleOwner owner, ImageButton button, View.OnClickListener open) {
        this.button = button;
        blink = ObjectAnimator.ofFloat(button, View.ALPHA, 1f, DIMMED);
        blink.setDuration(FADE_MILLIS);
        blink.setRepeatCount(ValueAnimator.INFINITE);
        blink.setRepeatMode(ValueAnimator.REVERSE);
        button.setOnClickListener(open);
        show();
        owner.getLifecycle().addObserver(this);
    }

    /** Switches between the normal icon and the blinking green one. */
    void setActive(boolean active) {
        if (this.active == active) return;
        this.active = active;
        show();
    }

    @Override public void onStart(@NonNull LifecycleOwner owner) {
        visible = true;
        show();
    }

    @Override public void onStop(@NonNull LifecycleOwner owner) {
        visible = false;
        show();
    }

    /** Applies color, description and blinking for the current state. */
    private void show() {
        String description = button.getContext().getString(
                active ? R.string.downloads_in_progress : R.string.downloads_tab);
        button.setContentDescription(description);
        TooltipCompat.setTooltipText(button, description);
        button.setImageTintList(ColorStateList.valueOf(button.getContext().getColor(
                active ? R.color.audiopile_primary : R.color.audiopile_on_surface)));
        if (active && visible && ValueAnimator.areAnimatorsEnabled()) {
            if (!blink.isStarted()) blink.start();
        } else {
            blink.cancel();
            button.setAlpha(1f);
        }
    }
}
