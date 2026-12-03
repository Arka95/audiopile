package com.audiopile.app.ui.playlist;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.audiopile.app.R;
import com.audiopile.app.data.model.PlaylistEntry;
import com.audiopile.app.recommendations.OnlineSong;
import com.audiopile.app.databinding.ItemRecommendationsFooterBinding;
import com.audiopile.app.databinding.ItemSongBinding;
import com.audiopile.app.databinding.ItemRecommendationBinding;
import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.ui.common.LocalArtworkLoader;
import com.audiopile.app.ui.common.LocalSongMenu;
import com.audiopile.app.ui.common.UiState;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class SongAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
    public interface Listener {
        void onRemoveRequested(int position, PlaylistEntry entry);
        void onShareRequested(PlaylistEntry entry);
        void onQueueRequested(PlaylistEntry entry);
        void onOpenFolderRequested(PlaylistEntry entry);
        void onPlayRequested(PlaylistEntry entry);
        void onDeleteRequested(PlaylistEntry entry);
        void onRefreshRecommendations();
        void onAddRecommendation(OnlineSong song);
        void onPreviewRecommendation(OnlineSong song);
    }

    private static final int VIEW_TYPE_SONG = 1;
    private static final int VIEW_TYPE_RECOMMENDATIONS = 2;

    private final List<PlaylistEntry> entries = new ArrayList<>();
    private final Listener listener;
    private final boolean editable;
    private LocalArtworkLoader artwork;
    private UiState<PlaylistRecommendationsViewModel.Batch> recommendations = UiState.idle();
    private boolean playlistBusy;

    public SongAdapter(Listener listener, boolean editable) {
        this.listener = listener;
        this.editable = editable;
    }

    public void submitEntries(List<PlaylistEntry> updatedEntries) {
        entries.clear();
        entries.addAll(updatedEntries);
        notifyDataSetChanged();
    }

    public void submitRecommendations(UiState<PlaylistRecommendationsViewModel.Batch> state) {
        recommendations = state;
        if (editable) notifyItemChanged(entries.size());
    }

    public void setPlaylistBusy(boolean busy) {
        playlistBusy = busy;
        if (editable) notifyItemChanged(entries.size());
    }

    public boolean move(int fromPosition, int toPosition) {
        if (!editable || !isSongPosition(fromPosition) || !isSongPosition(toPosition)) {
            return false;
        }
        Collections.swap(entries, fromPosition, toPosition);
        notifyItemMoved(fromPosition, toPosition);
        return true;
    }

    public List<PlaylistEntry> snapshot() {
        return List.copyOf(entries);
    }

    public boolean isSongPosition(int position) {
        return position >= 0 && position < entries.size();
    }

    @Override
    public int getItemViewType(int position) {
        return isSongPosition(position) ? VIEW_TYPE_SONG : VIEW_TYPE_RECOMMENDATIONS;
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        LayoutInflater inflater = LayoutInflater.from(parent.getContext());
        if (viewType == VIEW_TYPE_SONG) {
            if (editable) artwork = ((AudiopileApplication) parent.getContext().getApplicationContext()).getSongArtwork();
            return new SongViewHolder(ItemSongBinding.inflate(inflater, parent, false));
        }
        return new RecommendationsViewHolder(
                ItemRecommendationsFooterBinding.inflate(inflater, parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
        if (holder instanceof SongViewHolder) {
            ((SongViewHolder) holder).bind(entries.get(position), position);
        } else if (holder instanceof RecommendationsViewHolder footer) {
            footer.bind();
        }
    }

    @Override
    public int getItemCount() {
        return entries.size() + (editable ? 1 : 0);
    }

    @Override public void onViewAttachedToWindow(@NonNull RecyclerView.ViewHolder holder) {
        if (editable && holder instanceof SongViewHolder song) song.loadArtwork();
    }

    @Override public void onViewDetachedFromWindow(@NonNull RecyclerView.ViewHolder holder) {
        if (editable && holder instanceof SongViewHolder song) artwork.cancel(song.binding.albumArt);
    }

    @Override public void onViewRecycled(@NonNull RecyclerView.ViewHolder holder) {
        if (editable && holder instanceof SongViewHolder song) artwork.cancel(song.binding.albumArt);
    }

    final class SongViewHolder extends RecyclerView.ViewHolder {
        private final ItemSongBinding binding;
        private PlaylistEntry entry;

        SongViewHolder(ItemSongBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
            if (editable) binding.getRoot().setOnClickListener(view -> {
                int position = getBindingAdapterPosition();
                if (isSongPosition(position)) listener.onPlayRequested(entries.get(position));
            });
        }

        void bind(PlaylistEntry entry, int position) {
            this.entry = entry;
            binding.card.setClickable(editable);
            binding.card.setFocusable(editable);
            binding.trackNumber.setText(Integer.toString(position + 1));
            binding.title.setText(entry.getTitle());
            binding.artist.setText(entry.getArtist());
            binding.artist.setVisibility(entry.getArtist().isBlank() ? View.GONE : View.VISIBLE);
            binding.songMenu.setVisibility(editable ? View.VISIBLE : View.GONE);
            binding.songMenu.setOnClickListener(editable ? view -> showMenu(entry) : null);
            binding.selected.setVisibility(View.GONE);
            binding.albumArt.setVisibility(editable ? View.VISIBLE : View.GONE);
            if (editable) {
                artwork.cancel(binding.albumArt);
                binding.albumArt.setImageResource(R.mipmap.ic_launcher);
                if (itemView.isAttachedToWindow()) loadArtwork();
            }
        }

        private void showMenu(PlaylistEntry entry) {
            LocalSongMenu.show(binding.songMenu, true, action -> {
                int position = getBindingAdapterPosition();
                if (!isSongPosition(position) || !entries.get(position).getPath().equals(entry.getPath())) return;
                if (action == LocalSongMenu.Action.ADD_TO_QUEUE) listener.onQueueRequested(entry);
                else if (action == LocalSongMenu.Action.SHARE) listener.onShareRequested(entry);
                else if (action == LocalSongMenu.Action.OPEN_FOLDER) listener.onOpenFolderRequested(entry);
                else if (action == LocalSongMenu.Action.DELETE) listener.onDeleteRequested(entry);
                else if (action == LocalSongMenu.Action.REMOVE_FROM_PLAYLIST) listener.onRemoveRequested(position, entry);
            });
        }

        void loadArtwork() { if (entry != null) artwork.load(binding.albumArt, entry.getPath()); }
    }

    final class RecommendationsViewHolder extends RecyclerView.ViewHolder {
        private final ItemRecommendationsFooterBinding binding;

        RecommendationsViewHolder(ItemRecommendationsFooterBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
            binding.refreshRecommendations.setOnClickListener(view -> {
                listener.onRefreshRecommendations();
            });
        }

        void bind() {
            var context = binding.getRoot().getContext();
            var batch = recommendations.getData();
            boolean loading = recommendations.getStatus() == UiState.Status.LOADING
                    || recommendations.getStatus() == UiState.Status.IDLE;
            boolean error = recommendations.getStatus() == UiState.Status.ERROR;
            binding.recommendationsProgress.setVisibility(loading ? View.VISIBLE : View.GONE);
            binding.refreshRecommendations.setEnabled(!loading && !playlistBusy);
            int detail = error ? R.string.recommendations_unavailable
                    : loading ? R.string.recommendations_loading
                    : batch == null || batch.songs().isEmpty() ? R.string.recommendations_empty
                    : R.string.recommendations_online;
            binding.recommendationsDetail.setText(detail);
            binding.recommendedSongs.removeAllViews();
            if (batch == null) return;
            for (OnlineSong song : batch.songs()) {
                ItemRecommendationBinding row = ItemRecommendationBinding.inflate(
                        LayoutInflater.from(context), binding.recommendedSongs, false);
                boolean adding = batch.adding().contains(song.url());
                boolean previewing = song.url().equals(batch.previewing());
                row.title.setText(song.title());
                row.artist.setText(song.artist());
                row.artist.setVisibility(song.artist().isBlank() ? View.GONE : View.VISIBLE);
                row.previewIcon.setImageResource(previewing ? R.drawable.ic_stop : R.drawable.ic_play);
                row.getRoot().setContentDescription(context.getString(
                        previewing ? R.string.stop_recommendation_preview : R.string.preview_recommendation,
                        song.title()));
                row.getRoot().setOnClickListener(view -> {
                    listener.onPreviewRecommendation(song);
                });
                row.addingProgress.setVisibility(adding ? View.VISIBLE : View.GONE);
                row.addRecommendation.setVisibility(adding ? View.GONE : View.VISIBLE);
                row.addRecommendation.setContentDescription(
                        context.getString(R.string.add_recommended_song, song.title()));
                row.addRecommendation.setEnabled(!playlistBusy);
                row.addRecommendation.setOnClickListener(view -> {
                    if (playlistBusy) return;
                    listener.onAddRecommendation(song);
                });
                binding.recommendedSongs.addView(row.getRoot());
            }
        }
    }
}
