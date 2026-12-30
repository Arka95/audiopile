package com.audiopile.app.ui.common;

import android.view.View;

import androidx.appcompat.widget.PopupMenu;

import com.audiopile.app.R;

import java.util.function.Consumer;

/** Provides identical file actions with optional playlist-membership removal. */
public final class LocalAudioMenu {
    public enum Action { PLAY, OPEN_PLAYER, ADD_TO_QUEUE, ADD_TO_PLAYLIST, SHARE, DELETE, OPEN_FOLDER,
        REMOVE_FROM_PLAYLIST }
    public enum Scope { PICKER, LIBRARY, PLAYLIST }
    private LocalAudioMenu() {}

    /** Show the same Audio actions with the additions appropriate to the originating screen. */
    public static void show(View anchor, Scope scope, Consumer<Action> callback) {
        TapFeedback.click(anchor);
        PopupMenu menu = UiPrompts.popup(anchor.getContext(), anchor);
        menu.inflate(R.menu.audio_actions);
        menu.getMenu().findItem(R.id.action_remove_track).setVisible(scope == Scope.PLAYLIST);
        menu.getMenu().findItem(R.id.action_add_to_playlist).setVisible(scope != Scope.PICKER);
        menu.setOnMenuItemClickListener(item -> {
            TapFeedback.click(anchor);
            int id = item.getItemId();
            if (id == R.id.action_add_to_queue) callback.accept(Action.ADD_TO_QUEUE);
            else if (id == R.id.action_add_to_playlist) callback.accept(Action.ADD_TO_PLAYLIST);
            else if (id == R.id.action_share_audio) callback.accept(Action.SHARE);
            else if (id == R.id.action_delete_audio) callback.accept(Action.DELETE);
            else if (id == R.id.action_open_audio_folder) callback.accept(Action.OPEN_FOLDER);
            else if (id == R.id.action_remove_track) callback.accept(Action.REMOVE_FROM_PLAYLIST);
            else return false;
            return true;
        });
        menu.show();
    }
}
