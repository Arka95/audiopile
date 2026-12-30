package com.audiopile.app.ui.common;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;

import androidx.appcompat.app.AlertDialog;

import com.audiopile.app.R;
import com.audiopile.app.databinding.DialogAddDownloadBinding;
import com.audiopile.core.importing.PlaylistImporterRegistry;
import com.audiopile.core.model.PlaylistLink;

import java.util.List;
import java.util.function.Consumer;

/** Shares the playlist URL form between Downloads and remote playlists. */
public final class AddDownloadDialog {
    private AddDownloadDialog() {}

    /** Keep invalid input available for correction and submit canonical links to the caller.
     * The button and keyboard action use the same validation.
     */
    public static void show(Context context, PlaylistImporterRegistry importers, Consumer<List<PlaylistLink>> submit) {
        var builder = UiPrompts.dialog(context);
        var form = DialogAddDownloadBinding.inflate(LayoutInflater.from(builder.getContext()));
        AlertDialog dialog = builder.setTitle(R.string.add_download).setView(form.getRoot())
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.download, null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            CharSequence text = form.playlistLink.getText();
            List<PlaylistLink> playlists = importers.fromText(List.of(text == null ? "" : text));
            if (playlists.isEmpty()) {
                form.getRoot().setError(context.getString(R.string.invalid_share));
                return;
            }
            dialog.dismiss();
            submit.accept(playlists);
        });
        form.playlistLink.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            return true;
        });
        form.playlistLink.requestFocus();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
    }
}
