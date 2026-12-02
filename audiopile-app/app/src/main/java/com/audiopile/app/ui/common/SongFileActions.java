package com.audiopile.app.ui.common;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.view.View;

import androidx.appcompat.app.AppCompatActivity;

import com.audiopile.app.R;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;

/** Shares file-action confirmation, external app handoff and deletion refresh behavior. */
public final class SongFileActions {
    private SongFileActions() {}

    public static void request(Context context, LibrarySongsViewModel model, LocalSongMenu.Action action,
                               String path, String title) {
        if (action == LocalSongMenu.Action.DELETE) {
            new MaterialAlertDialogBuilder(context).setTitle(R.string.delete_song)
                    .setMessage(context.getString(R.string.delete_song_question, title))
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.delete, (dialog, which) -> model.performFileAction(path, action))
                    .show();
        } else model.performFileAction(path, action);
    }

    /** Deliver each completed action once and refresh the current file-backed view after deletion.
     * Android chooses external handlers; failed actions leave navigation and selection intact.
     */
    public static void bind(AppCompatActivity activity, View root, LibrarySongsViewModel model,
                            Runnable onDeleted) {
        model.getFileActions().observe(activity, event -> {
            var state = event == null ? null : event.consume();
            if (state == null) return;
            if (state.getStatus() == UiState.Status.SUCCESS) {
                var result = state.getData();
                if (result.action() == LocalSongMenu.Action.DELETE) {
                    onDeleted.run();
                    Snackbar.make(root, R.string.song_deleted, Snackbar.LENGTH_SHORT).show();
                    return;
                }
                try {
                    activity.startActivity(result.intent());
                    return;
                } catch (ActivityNotFoundException | SecurityException ignored) {}
            }
            Snackbar.make(root, state.getMessage() == null
                    ? activity.getString(R.string.file_action_unavailable) : state.getMessage(),
                    Snackbar.LENGTH_LONG).show();
        });
    }
}
