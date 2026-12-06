package com.audiopile.app.ui.common;

import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import com.audiopile.app.databinding.ActivityShellBinding;

/** Docks existing header/player/navigation views beside lists without replacing their state or listeners. */
final class LandscapeNavigation {
    private final ActivityShellBinding shell;
    private View header;
    private ViewGroup headerParent;
    private ViewGroup.LayoutParams headerParameters;
    private int headerIndex;
    private boolean split;

    LandscapeNavigation(ActivityShellBinding shell) {
        this.shell = shell;
    }

    /** Enable equal-width landscape panes and optionally pin a header above the player.
     * Disabling restores the original parents and ordering for other navigation destinations.
     */
    void show(boolean enabled, View fixedHeader) {
        if (shell.landscapeSidebar == null) return;
        if (!enabled) fixedHeader = null;
        if (split == enabled && header == fixedHeader) return;
        if (header != null) {
            ((ViewGroup) header.getParent()).removeView(header);
            headerParent.addView(header, headerIndex, headerParameters);
        }
        header = fixedHeader;
        if (header != null) {
            headerParent = (ViewGroup) header.getParent();
            headerIndex = headerParent.indexOfChild(header);
            headerParameters = header.getLayoutParams();
            headerParent.removeView(header);
            shell.landscapeHeader.addView(header, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        ViewGroup controlsParent = enabled ? shell.landscapeSidebar : shell.getRoot();
        move(shell.miniPlayer.getRoot(), controlsParent);
        move(shell.bottomNavigation, controlsParent);
        shell.landscapeSidebar.setVisibility(enabled ? View.VISIBLE : View.GONE);
        shell.screenContent.setLayoutParams(new LinearLayout.LayoutParams(
                enabled ? 0 : ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT, enabled ? 1f : 0f));
        split = enabled;
    }

    /** Move a control between vertical columns while preserving margins and its existing binding.
     * Both parents accept the same LinearLayout parameters, so touch targets remain unchanged.
     */
    private static void move(View view, ViewGroup parent) {
        ((ViewGroup) view.getParent()).removeView(view);
        parent.addView(view);
    }
}
