package com.audiopile.app.ui.common;

import android.view.View;

import androidx.appcompat.widget.PopupMenu;

import com.audiopile.app.R;

import java.util.function.Consumer;

/** Provides identical file actions with optional playlist-membership removal. */
public final class LocalSongMenu {
    public enum Action { PLAY, OPEN_PLAYER, ADD_TO_QUEUE, ADD_TO_PLAYLIST, SHARE, DELETE, OPEN_FOLDER,
        REMOVE_FROM_PLAYLIST }
    private LocalSongMenu() {}

    public static void show(View anchor, boolean inPlaylist, Consumer<Action> callback) {
        show(anchor, inPlaylist, false, callback);
    }

    /** Show the shared song actions, optionally including the Add to playlist destination sheet. */
    public static void show(View anchor, boolean inPlaylist, boolean playlistActions, Consumer<Action> callback) {
        PopupMenu menu = new PopupMenu(anchor.getContext(), anchor);
        menu.inflate(R.menu.song_actions);
        menu.getMenu().findItem(R.id.action_remove_song).setVisible(inPlaylist);
        menu.getMenu().findItem(R.id.action_add_to_playlist).setVisible(playlistActions);
        menu.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            if (id == R.id.action_add_to_queue) callback.accept(Action.ADD_TO_QUEUE);
            else if (id == R.id.action_add_to_playlist) callback.accept(Action.ADD_TO_PLAYLIST);
            else if (id == R.id.action_share_song) callback.accept(Action.SHARE);
            else if (id == R.id.action_delete_song) callback.accept(Action.DELETE);
            else if (id == R.id.action_open_song_folder) callback.accept(Action.OPEN_FOLDER);
            else if (id == R.id.action_remove_song) callback.accept(Action.REMOVE_FROM_PLAYLIST);
            else return false;
            return true;
        });
        menu.show();
    }
}
