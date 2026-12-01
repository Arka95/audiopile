package com.audiopile.app.ui.home;

import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;

import com.audiopile.app.R;
import com.audiopile.app.data.model.PlaylistSummary;
import com.audiopile.app.databinding.ItemPlaylistBinding;

import java.util.Locale;

public final class PlaylistAdapter extends ListAdapter<PlaylistSummary, PlaylistAdapter.ViewHolder> {
    public interface Listener {
        void onPlaylistSelected(PlaylistSummary playlist);
    }

    private static final DiffUtil.ItemCallback<PlaylistSummary> DIFF_CALLBACK =
            new DiffUtil.ItemCallback<>() {
                @Override
                public boolean areItemsTheSame(
                        @NonNull PlaylistSummary oldItem,
                        @NonNull PlaylistSummary newItem) {
                    return oldItem.getDocumentUri().equals(newItem.getDocumentUri());
                }

                @Override
                public boolean areContentsTheSame(
                        @NonNull PlaylistSummary oldItem,
                        @NonNull PlaylistSummary newItem) {
                    return oldItem.getName().equals(newItem.getName())
                            && oldItem.getFileName().equals(newItem.getFileName())
                            && oldItem.getSongCount() == newItem.getSongCount()
                            && oldItem.getLastModified() == newItem.getLastModified();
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
        }
    }
}
