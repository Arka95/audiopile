package com.audiopile.app.ui.home;

import android.view.LayoutInflater;
import android.view.ViewGroup;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.core.widget.NestedScrollView;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;
import androidx.appcompat.widget.PopupMenu;

import com.audiopile.app.R;
import com.audiopile.app.data.model.PlaylistSummary;
import com.audiopile.app.databinding.ItemPlaylistBinding;
import com.audiopile.app.ui.common.PlaylistRows;
import com.audiopile.app.ui.common.TapFeedback;

/** Shows playlist rows and passes taps, menu choices and drag-to-merge drops to the playlists screen. */
public final class PlaylistAdapter extends ListAdapter<PlaylistSummary, PlaylistAdapter.ViewHolder> {
    public interface IListener {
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
                            && oldItem.getTrackCount() == newItem.getTrackCount()
                            && oldItem.getLastModified() == newItem.getLastModified()
                            && java.util.Objects.equals(oldItem.getRemotePlaylist(), newItem.getRemotePlaylist());
                }
            };

    private final IListener listener;
    private final NestedScrollView page;
    private PlaylistMergeDrag mergeDrag;

    /** Creates rows for a list inside the given page, which scrolls while a playlist is dragged. */
    public PlaylistAdapter(NestedScrollView page, IListener listener) {
        super(DIFF_CALLBACK);
        this.page = page;
        this.listener = listener;
    }

    @Override public void onAttachedToRecyclerView(@NonNull RecyclerView list) {
        super.onAttachedToRecyclerView(list);
        mergeDrag = new PlaylistMergeDrag(page, list,
                (source, target) -> listener.onMergeRequested(getItem(source), getItem(target)));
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
        mergeDrag.onRowRecycled(holder.itemView);
        super.onViewRecycled(holder);
    }

    final class ViewHolder extends RecyclerView.ViewHolder {
        private final ItemPlaylistBinding binding;

        ViewHolder(ItemPlaylistBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }

        void bind(PlaylistSummary playlist) {
            PlaylistRows.bind(binding, playlist);
            binding.card.setOnClickListener(view -> {
                TapFeedback.click(view);
                listener.onPlaylistSelected(playlist);
            });
            binding.card.setOnLongClickListener(view -> !playlist.isRemote() && mergeDrag.start(view));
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
