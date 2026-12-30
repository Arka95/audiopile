package com.audiopile.app.ui.playlist;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListUpdateCallback;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;

import com.audiopile.app.R;
import com.audiopile.core.model.PlaylistEntry;
import com.audiopile.app.recommendations.OnlineSong;
import com.audiopile.app.databinding.ItemRecommendationsFooterBinding;
import com.audiopile.app.databinding.ItemSongBinding;
import com.audiopile.app.databinding.ItemRecommendationBinding;
import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.ui.common.LocalCoverArtLoader;
import com.audiopile.app.ui.common.LocalSongMenu;
import com.audiopile.app.ui.common.UiState;
import com.audiopile.app.ui.common.PlayingSongRows;
import com.audiopile.app.ui.common.TapFeedback;

import java.util.List;

public final class SongAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
    public interface IListener {
        void onRemoveRequested(int position, PlaylistEntry entry);
        void onShareRequested(PlaylistEntry entry);
        void onQueueRequested(PlaylistEntry entry);
        void onAddToPlaylistRequested(PlaylistEntry entry);
        void onOpenFolderRequested(PlaylistEntry entry);
        void onPlayRequested(int position, PlaylistEntry entry);
        void onDeleteRequested(PlaylistEntry entry);
        void onRefreshRecommendations();
        void onAddRecommendation(OnlineSong song);
        void onPreviewRecommendation(OnlineSong song);
        void onChooseRecommendationDestination(OnlineSong song);
        void onDismissRecommendation(OnlineSong song);
    }

    private static final int VIEW_TYPE_SONG = 1;
    private static final int VIEW_TYPE_RECOMMENDATIONS = 2;
    private static final int VIEW_TYPE_RECOMMENDATION = 3;
    private static final Object RECOMMENDATION_STATE = new Object();

    private final PlaylistSongList entries = new PlaylistSongList();
    private final IListener listener;
    private final boolean editable;
    private LocalCoverArtLoader coverArt;
    private UiState<PlaylistRecommendationsViewModel.Batch> recommendations = UiState.idle();
    private boolean playlistBusy;

    public SongAdapter(IListener listener, boolean editable) {
        this.listener = listener;
        this.editable = editable;
    }

    public void submitEntries(List<PlaylistEntry> updatedEntries) {
        entries.submit(updatedEntries);
        notifyDataSetChanged();
    }

    /** Update recommendation rows in place so progress cannot replace an active action target. */
    public void submitRecommendations(UiState<PlaylistRecommendationsViewModel.Batch> state) {
        boolean previouslyVisible = hasRecommendationSection();
        List<OnlineSong> previous = recommendedSongs();
        recommendations = state;
        if (!editable) return;
        List<OnlineSong> updated = recommendedSongs();
        if (previouslyVisible != hasRecommendationSection()) {
            if (previouslyVisible) notifyItemRangeRemoved(entries.size(), previous.size() + 1);
            else notifyItemRangeInserted(entries.size(), updated.size() + 1);
            return;
        }
        if (!hasRecommendationSection()) return;
        int offset = entries.size() + 1;
        DiffUtil.calculateDiff(new DiffUtil.Callback() {
            public int getOldListSize() { return previous.size(); }
            public int getNewListSize() { return updated.size(); }
            public boolean areItemsTheSame(int oldPosition, int newPosition) {
                return previous.get(oldPosition).url().equals(updated.get(newPosition).url());
            }
            public boolean areContentsTheSame(int oldPosition, int newPosition) { return false; }
            public Object getChangePayload(int oldPosition, int newPosition) { return RECOMMENDATION_STATE; }
        }).dispatchUpdatesTo(new ListUpdateCallback() {
            public void onInserted(int position, int count) { notifyItemRangeInserted(offset + position, count); }
            public void onRemoved(int position, int count) { notifyItemRangeRemoved(offset + position, count); }
            public void onMoved(int from, int to) { notifyItemMoved(offset + from, offset + to); }
            public void onChanged(int position, int count, Object payload) {
                notifyItemRangeChanged(offset + position, count, payload);
            }
        });
        notifyItemChanged(entries.size(), RECOMMENDATION_STATE);
    }

    public void setPlaylistBusy(boolean busy) {
        playlistBusy = busy;
        if (hasRecommendationSection()) {
            notifyItemRangeChanged(entries.size(), 1 + recommendedSongs().size(), RECOMMENDATION_STATE);
        }
    }

    public boolean move(int fromPosition, int toPosition) {
        if (!editable || !entries.move(fromPosition, toPosition)) {
            return false;
        }
        notifyItemMoved(fromPosition, toPosition);
        return true;
    }

    public List<PlaylistEntry> snapshot() {
        return entries.snapshot();
    }

    public boolean isSongPosition(int position) {
        return entries.containsPosition(position);
    }

    private List<OnlineSong> recommendedSongs() {
        var batch = recommendations.getData();
        return batch == null ? List.of() : batch.songs();
    }

    private boolean hasRecommendationSection() {
        return editable && recommendations.getStatus() != UiState.Status.IDLE;
    }

    public boolean isRecommendationPosition(int position) {
        int index = position - entries.size() - 1;
        return hasRecommendationSection() && index >= 0 && index < recommendedSongs().size();
    }

    public void dismissRecommendation(int position) {
        if (isRecommendationPosition(position)) {
            listener.onDismissRecommendation(recommendedSongs().get(position - entries.size() - 1));
        }
    }

    /** Update only changed playing rows without disturbing cover art or an active drag.
     * The player occurrence distinguishes duplicate song paths in a local playlist.
     */
    public int setPlayingSong(String path, String mediaId, int occurrence) {
        int previous = entries.playingPosition();
        int current = entries.setPlaying(path, mediaId, occurrence);
        if (previous != current) {
            if (previous >= 0) notifyItemChanged(previous, Boolean.TRUE);
            if (current >= 0) notifyItemChanged(current, Boolean.TRUE);
        }
        return current;
    }

    public int playingPosition() { return entries.playingPosition(); }

    @Override
    public int getItemViewType(int position) {
        if (isSongPosition(position)) return VIEW_TYPE_SONG;
        return position == entries.size() ? VIEW_TYPE_RECOMMENDATIONS : VIEW_TYPE_RECOMMENDATION;
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        LayoutInflater inflater = LayoutInflater.from(parent.getContext());
        if (viewType == VIEW_TYPE_SONG) {
            if (editable) coverArt = ((AudiopileApplication) parent.getContext().getApplicationContext()).getSongCoverArt();
            return new SongViewHolder(ItemSongBinding.inflate(inflater, parent, false));
        }
        if (viewType == VIEW_TYPE_RECOMMENDATION) {
            return new RecommendationViewHolder(ItemRecommendationBinding.inflate(inflater, parent, false));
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
        } else if (holder instanceof RecommendationViewHolder recommendation) {
            int index = position - entries.size() - 1;
            recommendation.bind(recommendedSongs().get(index), index + 1);
        }
    }

    @Override public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position,
                                         @NonNull List<Object> payloads) {
        if (!payloads.isEmpty() && holder instanceof SongViewHolder song) {
            PlayingSongRows.bind(song.binding, editable && position == entries.playingPosition());
        } else {
            onBindViewHolder(holder, position);
        }
    }

    @Override
    public int getItemCount() {
        return entries.size() + (hasRecommendationSection() ? 1 + recommendedSongs().size() : 0);
    }

    @Override public void onViewAttachedToWindow(@NonNull RecyclerView.ViewHolder holder) {
        if (editable && holder instanceof SongViewHolder song) song.loadCoverArt();
    }

    @Override public void onViewDetachedFromWindow(@NonNull RecyclerView.ViewHolder holder) {
        if (editable && holder instanceof SongViewHolder song) coverArt.cancel(song.binding.coverArt);
    }

    @Override public void onViewRecycled(@NonNull RecyclerView.ViewHolder holder) {
        if (editable && holder instanceof SongViewHolder song) coverArt.cancel(song.binding.coverArt);
    }

    final class SongViewHolder extends RecyclerView.ViewHolder {
        private final ItemSongBinding binding;
        private PlaylistEntry entry;

        SongViewHolder(ItemSongBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
            if (editable) binding.getRoot().setOnClickListener(view -> {
                int position = getBindingAdapterPosition();
                if (isSongPosition(position)) {
                    com.audiopile.app.ui.common.TapFeedback.click(view);
                    listener.onPlayRequested(position, entries.get(position));
                }
            });
        }

        void bind(PlaylistEntry entry, int position) {
            this.entry = entry;
            binding.card.setClickable(editable);
            binding.card.setFocusable(editable);
            binding.trackNumber.setText(Integer.toString(position + 1));
            binding.title.setText(entry.getTitle());
            PlayingSongRows.bind(binding, editable && position == entries.playingPosition());
            binding.artist.setText(entry.getArtist());
            binding.artist.setVisibility(entry.getArtist().isBlank() ? View.GONE : View.VISIBLE);
            binding.songMenu.setVisibility(editable ? View.VISIBLE : View.GONE);
            binding.songMenu.setOnClickListener(editable ? view -> showMenu(entry) : null);
            binding.selected.setVisibility(View.GONE);
            binding.coverArt.setVisibility(editable ? View.VISIBLE : View.GONE);
            if (editable) {
                coverArt.cancel(binding.coverArt);
                binding.coverArt.setImageResource(R.drawable.ic_album_placeholder);
                if (itemView.isAttachedToWindow()) loadCoverArt();
            }
        }

        private void showMenu(PlaylistEntry entry) {
            LocalSongMenu.show(binding.songMenu, LocalSongMenu.Scope.PLAYLIST, action -> {
                int position = getBindingAdapterPosition();
                if (!isSongPosition(position) || !entries.get(position).getPath().equals(entry.getPath())) return;
                if (action == LocalSongMenu.Action.ADD_TO_QUEUE) listener.onQueueRequested(entry);
                else if (action == LocalSongMenu.Action.ADD_TO_PLAYLIST) listener.onAddToPlaylistRequested(entry);
                else if (action == LocalSongMenu.Action.SHARE) listener.onShareRequested(entry);
                else if (action == LocalSongMenu.Action.OPEN_FOLDER) listener.onOpenFolderRequested(entry);
                else if (action == LocalSongMenu.Action.DELETE) listener.onDeleteRequested(entry);
                else if (action == LocalSongMenu.Action.REMOVE_FROM_PLAYLIST) listener.onRemoveRequested(position, entry);
            });
        }

        void loadCoverArt() { if (entry != null) coverArt.load(binding.coverArt, entry.getPath()); }
    }

    final class RecommendationsViewHolder extends RecyclerView.ViewHolder {
        private final ItemRecommendationsFooterBinding binding;

        RecommendationsViewHolder(ItemRecommendationsFooterBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
            binding.refreshRecommendations.setOnClickListener(view -> {
                TapFeedback.click(view);
                listener.onRefreshRecommendations();
            });
        }

        void bind() {
            var batch = recommendations.getData();
            boolean loading = recommendations.getStatus() == UiState.Status.LOADING;
            boolean error = recommendations.getStatus() == UiState.Status.ERROR;
            binding.recommendationsProgress.setVisibility(loading ? View.VISIBLE : View.GONE);
            binding.refreshRecommendations.setEnabled(!loading && !playlistBusy && batch != null && batch.hasSeeds());
            int detail = error ? R.string.recommendations_unavailable
                    : loading ? R.string.recommendations_loading
                    : batch != null && !batch.hasSeeds() ? R.string.recommendations_need_songs
                    : batch == null || batch.songs().isEmpty() ? R.string.recommendations_empty
                    : batch.partial() ? R.string.recommendations_partial
                    : R.string.recommendations_online;
            binding.recommendationsDetail.setText(detail);
        }
    }

    /** Keep action targets stable during progress updates instead of replacing all nested footer children. */
    final class RecommendationViewHolder extends RecyclerView.ViewHolder {
        private final ItemRecommendationBinding row;
        private OnlineSong song;

        RecommendationViewHolder(ItemRecommendationBinding row) {
            super(row.getRoot());
            this.row = row;
            row.getRoot().setOnClickListener(view -> {
                if (song == null) return;
                TapFeedback.click(view);
                listener.onPreviewRecommendation(song);
            });
            row.addRecommendation.setOnClickListener(view -> {
                if (song == null || !row.addRecommendation.isEnabled()) return;
                TapFeedback.click(view);
                listener.onAddRecommendation(song);
            });
            row.addRecommendationElsewhere.setOnClickListener(view -> {
                if (song == null || !row.addRecommendationElsewhere.isEnabled()) return;
                TapFeedback.click(view);
                listener.onChooseRecommendationDestination(song);
            });
            ViewCompat.replaceAccessibilityAction(row.getRoot(),
                    AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_DISMISS,
                    row.getRoot().getContext().getString(R.string.dismiss_recommendation),
                    (view, arguments) -> {
                        if (song == null) return false;
                        listener.onDismissRecommendation(song);
                        return true;
                    });
        }

        void bind(OnlineSong song, int rank) {
            this.song = song;
            var context = row.getRoot().getContext();
            var batch = recommendations.getData();
            if (batch == null) return;
            row.recommendationNumber.setText(Integer.toString(rank));
            boolean adding = batch.adding().contains(song.url());
            boolean choosing = song.url().equals(batch.choosingDestination());
            boolean previewing = song.url().equals(batch.previewing());
            boolean previewLoading = previewing && batch.previewPreparing();
            row.title.setText(song.title());
            row.artist.setText(song.artist());
            row.artist.setVisibility(song.artist().isBlank() ? View.GONE : View.VISIBLE);
            row.previewIcon.setImageResource(previewing ? R.drawable.ic_stop : R.drawable.ic_play);
            row.getRoot().setContentDescription(context.getString(
                    previewing ? R.string.stop_recommendation_preview : R.string.preview_recommendation,
                    song.title()));
            row.previewIcon.setVisibility(adding || choosing || previewLoading ? View.INVISIBLE : View.VISIBLE);
            int percent = adding ? batch.downloadProgress().getOrDefault(song.url(), -1)
                    : previewLoading ? batch.previewPercent() : -1;
            if (row.addingProgress.isIndeterminate() != (percent < 0)) {
                row.addingProgress.setVisibility(View.GONE);
            }
            row.addingProgress.setIndeterminate(percent < 0);
            row.addingProgress.setMax(100);
            row.addingProgress.setProgress(Math.max(0, percent));
            row.addingProgress.setVisibility(adding || choosing || previewLoading ? View.VISIBLE : View.GONE);
            String progressDescription;
            if (choosing) progressDescription = context.getString(R.string.add_to_another_playlist);
            else if (previewLoading && !adding) progressDescription = percent < 0
                    ? context.getString(R.string.recommendation_preparing_preview)
                    : context.getString(R.string.recommendation_preview_progress, song.title(), percent);
            else progressDescription = percent < 0 ? context.getString(R.string.recommendation_downloading)
                    : context.getString(R.string.recommendation_download_progress, song.title(), percent);
            row.addingProgress.setContentDescription(progressDescription);
            row.addRecommendation.setContentDescription(
                    context.getString(R.string.add_recommended_song, song.title()));
            row.addRecommendation.setEnabled(!playlistBusy && !choosing && !adding
                    && recommendations.getStatus() != UiState.Status.LOADING);
            row.addRecommendationElsewhere.setContentDescription(
                    context.getString(R.string.add_recommended_song_elsewhere, song.title()));
            row.addRecommendationElsewhere.setEnabled(!playlistBusy && !choosing && !adding
                    && recommendations.getStatus() != UiState.Status.LOADING);
        }
    }
}
