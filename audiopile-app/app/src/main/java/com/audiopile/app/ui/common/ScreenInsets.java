package com.audiopile.app.ui.common;

import android.util.TypedValue;
import android.view.View;
import android.view.Window;

import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

/** Keeps activity content clear of status/navigation bars and display cutouts on every supported API. */
public final class ScreenInsets {
    private ScreenInsets() {}

    /** Apply current system-bar/cutout padding relative to the original layout padding.
     * Consume handled insets so nested Material components do not apply the same spacing twice.
     */
    public static void apply(Window window, View root) {
        WindowCompat.setDecorFitsSystemWindows(window, false);
        TypedValue theme = new TypedValue();
        boolean light = root.getContext().getTheme().resolveAttribute(
                androidx.appcompat.R.attr.isLightTheme, theme, true) && theme.data != 0;
        WindowCompat.getInsetsController(window, root).setAppearanceLightNavigationBars(light);
        int left = root.getPaddingLeft();
        int top = root.getPaddingTop();
        int right = root.getPaddingRight();
        int bottom = root.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, windowInsets) -> {
            Insets safe = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            int keyboard = windowInsets.getInsets(WindowInsetsCompat.Type.ime()).bottom;
            view.setPadding(left + safe.left, top + safe.top, right + safe.right,
                    bottom + Math.max(safe.bottom, keyboard));
            return WindowInsetsCompat.CONSUMED;
        });
        ViewCompat.requestApplyInsets(root);
    }
}
