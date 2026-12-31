package com.audiopile.app.ui.common;

import android.content.Context;
import android.content.DialogInterface;
import android.view.ContextThemeWrapper;
import android.view.View;

import androidx.annotation.StringRes;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.content.res.AppCompatResources;
import androidx.appcompat.widget.PopupMenu;

import com.audiopile.app.R;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/** Provides one black/green presentation boundary for app-owned dialogs, menus and confirmations. */
public final class UiPrompts {
    private UiPrompts() {}

    /** Wrap the caller's context with the shared transient palette.
     * Inflate custom dialog and sheet content from this context to preserve readable text.
     */
    public static Context context(Context context) {
        return new ContextThemeWrapper(context, R.style.ThemeOverlay_Audiopile_Transient);
    }

    /** Create a themed dialog builder with the shared rounded green border.
     * Callers retain the ordinary Material dialog content and button APIs.
     */
    public static MaterialAlertDialogBuilder dialog(Context context) {
        return dialog(context, 0);
    }

    /** Apply an optional content overlay while retaining the shared palette and background.
     * Cover art selection uses this overload without defining a separate visual theme.
     */
    public static MaterialAlertDialogBuilder dialog(Context context, int theme) {
        var builder = new MaterialAlertDialogBuilder(context(context), theme);
        return builder.setBackground(AppCompatResources.getDrawable(builder.getContext(), R.drawable.bg_cover_art_dialog));
    }

    /** Anchor a menu using the same palette as dialogs.
     * The wrapped context also themes menu labels, selection indicators and ripples.
     */
    public static PopupMenu popup(Context context, View anchor) {
        return new PopupMenu(context(context), anchor);
    }

    /** Run the requested operation only after the positive button is pressed.
     * Cancellation, outside taps and Back dismiss without invoking the operation.
     */
    public static AlertDialog confirm(Context context, @StringRes int title, String message,
                                      @StringRes int positive, Runnable action) {
        return dialog(context).setTitle(title).setMessage(message)
                .setNegativeButton(R.string.cancel, (dialog, which) ->
                        TapFeedback.click(((AlertDialog) dialog).getButton(DialogInterface.BUTTON_NEGATIVE)))
                .setPositiveButton(positive, (dialog, which) -> {
                    TapFeedback.click(((AlertDialog) dialog).getButton(DialogInterface.BUTTON_POSITIVE));
                    action.run();
                }).show();
    }
}
