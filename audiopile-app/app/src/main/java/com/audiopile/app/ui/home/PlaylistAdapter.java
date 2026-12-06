package com.audiopile.app.ui.home;

import android.view.LayoutInflater;
import android.view.ViewGroup;
import android.view.View;
import android.view.DragEvent;
import android.content.ClipData;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;
import androidx.appcompat.widget.PopupMenu;

import com.audiopile.app.R;
import com.audiopile.app.data.model.PlaylistSummary;
import com.audiopile.app.databinding.ItemPlaylistBinding;
import com.audiopile.app.ui.common.PlaylistArtwork;
import com.audiopile.app.ui.common.TapFeedback;
import com.audiopile.app.ui.common.InteractionMotion;

public final class PlaylistAdapter extends ListAdapter<PlaylistSummary, PlaylistAdapter.ViewHolder> {
    public interface Listener {
        void onPlaylistSelected(PlaylistSummary playlist);
        void onSyncRequested(PlaylistSummary playlist);
        void onDeleteRequested(PlaylistSummary playlist);
        void onRenameRequested(PlaylistSummary playlist);
        void onMergeRequested(PlaylistSummary source, PlaylistSummary target);
    }

    private static final DiffUtil.ItemCallback<PlaylistSummary> DIFF_CALLBACK =
            new DiffUtil.ItemCallback<>() {
                @Override
                public boolean areItemsTheSame(
                        @NonNull PlaylistSummary oldItem,
                        @NonNull PlaylistSummary newItem) {
                    return oldItem.getIdentity().equals(newItem.getIdentity());
                }

                @Override
                public boolean areContentsTheSame(
                        @NonNull PlaylistSummary oldItem,
                        @NonNull PlaylistSummary newItem) {
                    return oldItem.getName().equals(newItem.getName())
                            && oldItem.getFileName().equals(newItem.getFileName())
                            && oldItem.getSongCount() == newItem.getSongCount()
                            && oldItem.getLastModified() == newItem.getLastModified()
                            && java.util.Objects.equals(oldItem.getRemotePlaylist(), newItem.getRemotePlaylist());
                }
            };

    private final Listener listener;
    private View dragSource;

    public PlaylistAdapter(Listener listener) {
        super(DIFF_CALLBACK);
        this.listener = listener;
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        ItemPlaylistBinding binding = ItemPlaylistBinding.inflate(
                LayoutInflater.from(parent.getContext()), parent, false);
        return new ViewHolder(binding);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        holder.bind(getItem(position));
    }

    @Override public void onViewRecycled(@NonNull ViewHolder holder) {
        InteractionMotion.reset(holder.itemView);
        if (dragSource == holder.itemView) dragSource = null;
        super.onViewRecycled(holder);
    }

    final class ViewHolder extends RecyclerView.ViewHolder {
        private final ItemPlaylistBinding binding;

        ViewHolder(ItemPlaylistBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }

        void bind(PlaylistSummary playlist) {
            if (playlist.isRemote()) {
                PlaylistArtwork.bindRemote(binding.providerIcon, playlist.getRemotePlaylist().type());
            } else {
                PlaylistArtwork.bindLocal(binding.providerIcon, playlist.getName());
            }
            binding.name.setText(playlist.getName());
            binding.details.setText(binding.getRoot().getResources().getQuantityString(
                    R.plurals.songs,
                    playlist.getSongCount(),
                    playlist.getSongCount()));
            binding.card.setOnClickListener(view -> {
                TapFeedback.click(view);
                listener.onPlaylistSelected(playlist);
            });
            binding.card.setOnLongClickListener(view -> {
                if (playlist.isRemote()) return false;
                boolean started = view.startDragAndDrop(ClipData.newPlainText("", ""),
                        new View.DragShadowBuilder(view), playlist, 0);
                if (started) {
                    TapFeedback.heavy(view);
                    dragSource = view;
                    InteractionMotion.drag(view, true);
                }
                return started;
            });
            binding.card.setOnDragListener((view, event) -> {
                if (playlist.isRemote() || !(event.getLocalState() instanceof PlaylistSummary source)
                        || source.isRemote()) {
                    return false;
                }
                boolean samePlaylist = source.getIdentity().equals(playlist.getIdentity());
                switch (event.getAction()) {
                    case DragEvent.ACTION_DRAG_ENTERED -> {
                        if (!samePlaylist) {
                            TapFeedback.tick(view);
                            view.setHovered(true);
                        }
                    }
                    case DragEvent.ACTION_DRAG_EXITED -> view.setHovered(false);
                    case DragEvent.ACTION_DRAG_ENDED -> {
                        view.setHovered(false);
                        if (dragSource != null) InteractionMotion.drag(dragSource, false);
                        dragSource = null;
                    }
                    case DragEvent.ACTION_DROP -> {
                        view.setHovered(false);
                        if (!samePlaylist) listener.onMergeRequested(source, playlist);
                    }
                    default -> { }
                }
                return true;
            });
            binding.card.setHovered(false);
            binding.playlistOptions.setOnClickListener(view -> {
                TapFeedback.click(view);
                PopupMenu menu = com.audiopile.app.ui.common.UiPrompts.popup(view.getContext(), view);
                menu.inflate(R.menu.playlist_actions);
                menu.getMenu().findItem(R.id.action_sync_playlist).setVisible(playlist.isRemote());
                menu.getMenu().findItem(R.id.action_rename_playlist).setVisible(!playlist.isRemote());
                menu.setOnMenuItemClickListener(item -> {
                    TapFeedback.click(view);
                    if (item.getItemId() == R.id.action_sync_playlist) listener.onSyncRequested(playlist);
                    else if (item.getItemId() == R.id.action_rename_playlist) listener.onRenameRequested(playlist);
                    else if (item.getItemId() == R.id.action_delete_playlist) listener.onDeleteRequested(playlist);
                    else return false;
                    return true;
                });
                menu.show();
            });
        }
    }
}
