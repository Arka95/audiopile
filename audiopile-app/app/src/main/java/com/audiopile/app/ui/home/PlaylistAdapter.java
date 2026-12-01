package com.audiopile.app.ui.home;

import android.view.LayoutInflater;
import android.view.ViewGroup;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;
import androidx.appcompat.widget.PopupMenu;

import com.audiopile.app.R;
import com.audiopile.app.data.model.PlaylistSummary;
import com.audiopile.app.databinding.ItemPlaylistBinding;
import com.audiopile.app.ui.common.PlaylistIcons;

import java.util.Locale;

public final class PlaylistAdapter extends ListAdapter<PlaylistSummary, PlaylistAdapter.ViewHolder> {
    public interface Listener {
        void onPlaylistSelected(PlaylistSummary playlist);
        void onSyncRequested(PlaylistSummary playlist);
        void onDeleteRequested(PlaylistSummary playlist);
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

    final class ViewHolder extends RecyclerView.ViewHolder {
        private final ItemPlaylistBinding binding;

        ViewHolder(ItemPlaylistBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }

        void bind(PlaylistSummary playlist) {
            binding.providerIcon.setVisibility(playlist.isRemote() ? View.VISIBLE : View.GONE);
            binding.monogramContainer.setVisibility(playlist.isRemote() ? View.GONE : View.VISIBLE);
            if (playlist.isRemote()) {
                binding.providerIcon.setImageResource(PlaylistIcons.drawable(playlist.getRemotePlaylist().type()));
                binding.providerIcon.setContentDescription(binding.getRoot().getResources()
                        .getString(PlaylistIcons.label(playlist.getRemotePlaylist().type())));
            }
            String trimmed = playlist.getName().trim();
            binding.monogram.setText(trimmed.isEmpty()
                    ? "♪"
                    : trimmed.substring(0, 1).toUpperCase(Locale.getDefault()));
            binding.name.setText(playlist.getName());
            binding.details.setText(binding.getRoot().getResources().getQuantityString(
                    R.plurals.songs,
                    playlist.getSongCount(),
                    playlist.getSongCount()));
            binding.card.setOnClickListener(view -> listener.onPlaylistSelected(playlist));
            binding.playlistOptions.setOnClickListener(view -> {
                PopupMenu menu = new PopupMenu(view.getContext(), view);
                menu.inflate(R.menu.playlist_actions);
                menu.setOnMenuItemClickListener(item -> {
                    if (item.getItemId() == R.id.action_sync_playlist) listener.onSyncRequested(playlist);
                    else if (item.getItemId() == R.id.action_delete_playlist) listener.onDeleteRequested(playlist);
                    else return false;
                    return true;
                });
                menu.show();
            });
        }
    }
}
