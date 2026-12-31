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
import com.audiopile.app.recommendations.OnlineTrack;
import com.audiopile.app.databinding.ItemRecommendationsFooterBinding;
import com.audiopile.app.databinding.ItemTrackBinding;
import com.audiopile.app.databinding.ItemRecommendationBinding;
import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.ui.common.LocalCoverArtLoader;
import com.audiopile.app.ui.common.LocalAudioMenu;
import com.audiopile.app.ui.common.UiState;
import com.audiopile.app.ui.common.PlayingTrackRows;
import com.audiopile.app.ui.common.TapFeedback;

import java.util.List;

public final class TrackAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
    public interface IListener {
        void onRemoveRequested(int position, PlaylistEntry entry);
        void onShareRequested(PlaylistEntry entry);
        void onQueueRequested(PlaylistEntry entry);
        void onAddToPlaylistRequested(PlaylistEntry entry);
        void onFillDetailsRequested(PlaylistEntry entry);
        void onPlayRequested(int position, PlaylistEntry entry);
        void onDeleteRequested(PlaylistEntry entry);
        void onRefreshRecommendations();
        void onAddRecommendation(OnlineTrack track);
        void onPreviewRecommendation(OnlineTrack track);
        void onChooseRecommendationDestination(OnlineTrack track);
        void onDismissRecommendation(OnlineTrack track);
    }

    private static final int VIEW_TYPE_TRACK = 1;
    private static final int VIEW_TYPE_RECOMMENDATIONS = 2;
    private static final int VIEW_TYPE_RECOMMENDATION = 3;
    private static final Object RECOMMENDATION_STATE = new Object();
    private static final Object TRACK_POSITION = new Object();

    private final PlaylistTrackList entries = new PlaylistTrackList();
    private final IListener listener;
    private final boolean editable;
    private LocalCoverArtLoader coverArt;
    private UiState<PlaylistRecommendationsViewModel.Batch> recommendations = UiState.idle();
    private boolean playlistBusy;

    public TrackAdapter(IListener listener, boolean editable) {
        this.listener = listener;
        this.editable = editable;
    }

    /** Replace the tracks and redraw only the rows that changed, so a reload keeps covers and the scroll position.
     * A row that only moved updates its number and highlight.
     */
    public void submitEntries(List<PlaylistEntry> updatedEntries) {
        List<PlaylistEntry> previous = entries.snapshot();
        int previouslyPlaying = entries.playingPosition();
        entries.submit(updatedEntries);
        trackChanges(previous, updatedEntries, previouslyPlaying, entries.playingPosition()).dispatchUpdatesTo(this);
    }

    /** Compare two track lists by path, displayed text, position and playing row; track rows start at adapter position 0. */
    private static DiffUtil.DiffResult trackChanges(List<PlaylistEntry> previous, List<PlaylistEntry> updated,
                                                    int previouslyPlaying, int playing) {
        return DiffUtil.calculateDiff(new DiffUtil.Callback() {
            public int getOldListSize() { return previous.size(); }
            public int getNewListSize() { return updated.size(); }
            public boolean areItemsTheSame(int oldPosition, int newPosition) {
                return previous.get(oldPosition).getPath().equals(updated.get(newPosition).getPath());
            }
            public boolean areContentsTheSame(int oldPosition, int newPosition) {
                return oldPosition == newPosition && sameText(oldPosition, newPosition)
                        && (oldPosition == previouslyPlaying) == (newPosition == playing);
            }
            public Object getChangePayload(int oldPosition, int newPosition) {
                return sameText(oldPosition, newPosition) ? TRACK_POSITION : null;
            }
            private boolean sameText(int oldPosition, int newPosition) {
                PlaylistEntry before = previous.get(oldPosition);
                PlaylistEntry after = updated.get(newPosition);
                return before.getTitle().equals(after.getTitle()) && before.getArtist().equals(after.getArtist());
            }
        }, false);
    }

    /** Update recommendation rows in place so progress cannot replace an active action target. */
    public void submitRecommendations(UiState<PlaylistRecommendationsViewModel.Batch> state) {
        boolean previouslyVisible = hasRecommendationSection();
        List<OnlineTrack> previous = recommendedTracks();
        recommendations = state;
        if (!editable) return;
        List<OnlineTrack> updated = recommendedTracks();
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
            notifyItemRangeChanged(entries.size(), 1 + recommendedTracks().size(), RECOMMENDATION_STATE);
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

    public boolean isTrackPosition(int position) {
        return entries.containsPosition(position);
    }

    private List<OnlineTrack> recommendedTracks() {
        var batch = recommendations.getData();
        return batch == null ? List.of() : batch.tracks();
    }

    private boolean hasRecommendationSection() {
        return editable && recommendations.getStatus() != UiState.Status.IDLE;
    }

    public boolean isRecommendationPosition(int position) {
        int index = position - entries.size() - 1;
        return hasRecommendationSection() && index >= 0 && index < recommendedTracks().size();
    }

    public void dismissRecommendation(int position) {
        if (isRecommendationPosition(position)) {
            listener.onDismissRecommendation(recommendedTracks().get(position - entries.size() - 1));
        }
    }

    /** Update only changed playing rows without disturbing cover art or an active drag.
     * The player occurrence distinguishes duplicate track paths in a local playlist.
     */
    public int setPlayingTrack(String path, String mediaId, int occurrence) {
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
        if (isTrackPosition(position)) return VIEW_TYPE_TRACK;
        return position == entries.size() ? VIEW_TYPE_RECOMMENDATIONS : VIEW_TYPE_RECOMMENDATION;
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        LayoutInflater inflater = LayoutInflater.from(parent.getContext());
        if (viewType == VIEW_TYPE_TRACK) {
            if (editable) coverArt = ((AudiopileApplication) parent.getContext().getApplicationContext()).getTrackCoverArt();
            return new TrackViewHolder(ItemTrackBinding.inflate(inflater, parent, false));
        }
        if (viewType == VIEW_TYPE_RECOMMENDATION) {
            return new RecommendationViewHolder(ItemRecommendationBinding.inflate(inflater, parent, false));
        }
        return new RecommendationsViewHolder(
                ItemRecommendationsFooterBinding.inflate(inflater, parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
        if (holder instanceof TrackViewHolder) {
            ((TrackViewHolder) holder).bind(entries.get(position), position);
        } else if (holder instanceof RecommendationsViewHolder footer) {
            footer.bind();
        } else if (holder instanceof RecommendationViewHolder recommendation) {
            int index = position - entries.size() - 1;
            recommendation.bind(recommendedTracks().get(index), index + 1);
        }
    }

    @Override public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position,
                                         @NonNull List<Object> payloads) {
        if (!payloads.isEmpty() && holder instanceof TrackViewHolder track) {
            track.bindPosition(position);
        } else {
            onBindViewHolder(holder, position);
        }
    }

    @Override
    public int getItemCount() {
        return entries.size() + (hasRecommendationSection() ? 1 + recommendedTracks().size() : 0);
    }

    @Override public void onViewAttachedToWindow(@NonNull RecyclerView.ViewHolder holder) {
        if (editable && holder instanceof TrackViewHolder track) track.loadCoverArt();
    }

    @Override public void onViewDetachedFromWindow(@NonNull RecyclerView.ViewHolder holder) {
        if (editable && holder instanceof TrackViewHolder track) coverArt.cancel(track.binding.coverArt);
    }

    @Override public void onViewRecycled(@NonNull RecyclerView.ViewHolder holder) {
        if (editable && holder instanceof TrackViewHolder track) coverArt.cancel(track.binding.coverArt);
    }

    final class TrackViewHolder extends RecyclerView.ViewHolder {
        private final ItemTrackBinding binding;
        private PlaylistEntry entry;

        TrackViewHolder(ItemTrackBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
            if (editable) binding.getRoot().setOnClickListener(view -> {
                int position = getBindingAdapterPosition();
                if (isTrackPosition(position)) {
                    com.audiopile.app.ui.common.TapFeedback.click(view);
                    listener.onPlayRequested(position, entries.get(position));
                }
            });
        }

        void bind(PlaylistEntry entry, int position) {
            this.entry = entry;
            binding.card.setClickable(editable);
            binding.card.setFocusable(editable);
            binding.title.setText(entry.getTitle());
            bindPosition(position);
            binding.artist.setText(entry.getArtist());
            binding.artist.setVisibility(entry.getArtist().isBlank() ? View.GONE : View.VISIBLE);
            binding.audioMenu.setVisibility(editable ? View.VISIBLE : View.GONE);
            binding.audioMenu.setOnClickListener(editable ? view -> showMenu(entry) : null);
            binding.selected.setVisibility(View.GONE);
            binding.coverArt.setVisibility(editable ? View.VISIBLE : View.GONE);
            if (editable && itemView.isAttachedToWindow()) loadCoverArt();
        }

        /** Show the parts that depend on the row's place in the playlist: its number and the playing highlight. */
        void bindPosition(int position) {
            binding.trackNumber.setText(Integer.toString(position + 1));
            PlayingTrackRows.bind(binding, editable && position == entries.playingPosition());
        }

        /** Open the row menu and act on the row's current entry, which a reload may have replaced since the row was drawn. */
        private void showMenu(PlaylistEntry shown) {
            LocalAudioMenu.show(binding.audioMenu, LocalAudioMenu.Scope.PLAYLIST, action -> {
                int position = getBindingAdapterPosition();
                if (!isTrackPosition(position) || !entries.get(position).getPath().equals(shown.getPath())) return;
                PlaylistEntry entry = entries.get(position);
                if (action == LocalAudioMenu.Action.ADD_TO_QUEUE) listener.onQueueRequested(entry);
                else if (action == LocalAudioMenu.Action.ADD_TO_PLAYLIST) listener.onAddToPlaylistRequested(entry);
                else if (action == LocalAudioMenu.Action.SHARE) listener.onShareRequested(entry);
                else if (action == LocalAudioMenu.Action.FILL_DETAILS) listener.onFillDetailsRequested(entry);
                else if (action == LocalAudioMenu.Action.DELETE) listener.onDeleteRequested(entry);
                else if (action == LocalAudioMenu.Action.REMOVE_FROM_PLAYLIST) listener.onRemoveRequested(position, entry);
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
                    : batch != null && !batch.hasSeeds() ? R.string.recommendations_need_tracks
                    : batch == null || batch.tracks().isEmpty() ? R.string.recommendations_empty
                    : batch.partial() ? R.string.recommendations_partial
                    : R.string.recommendations_online;
            binding.recommendationsDetail.setText(detail);
        }
    }

    /** Keep action targets stable during progress updates instead of replacing all nested footer children. */
    final class RecommendationViewHolder extends RecyclerView.ViewHolder {
        private final ItemRecommendationBinding row;
        private OnlineTrack track;

        RecommendationViewHolder(ItemRecommendationBinding row) {
            super(row.getRoot());
            this.row = row;
            row.getRoot().setOnClickListener(view -> {
                if (track == null) return;
                TapFeedback.click(view);
                listener.onPreviewRecommendation(track);
            });
            row.addRecommendation.setOnClickListener(view -> {
                if (track == null || !row.addRecommendation.isEnabled()) return;
                TapFeedback.click(view);
                listener.onAddRecommendation(track);
            });
            row.addRecommendationElsewhere.setOnClickListener(view -> {
                if (track == null || !row.addRecommendationElsewhere.isEnabled()) return;
                TapFeedback.click(view);
                listener.onChooseRecommendationDestination(track);
            });
            ViewCompat.replaceAccessibilityAction(row.getRoot(),
                    AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_DISMISS,
                    row.getRoot().getContext().getString(R.string.dismiss_recommendation),
                    (view, arguments) -> {
                        if (track == null) return false;
                        listener.onDismissRecommendation(track);
                        return true;
                    });
        }

        void bind(OnlineTrack track, int rank) {
            this.track = track;
            var context = row.getRoot().getContext();
            var batch = recommendations.getData();
            if (batch == null) return;
            row.recommendationNumber.setText(Integer.toString(rank));
            boolean adding = batch.adding().contains(track.url());
            boolean choosing = track.url().equals(batch.choosingDestination());
            boolean previewing = track.url().equals(batch.previewing());
            boolean previewLoading = previewing && batch.previewPreparing();
            row.title.setText(track.title());
            row.artist.setText(track.artist());
            row.artist.setVisibility(track.artist().isBlank() ? View.GONE : View.VISIBLE);
            row.previewIcon.setImageResource(previewing ? R.drawable.ic_stop : R.drawable.ic_play);
            row.getRoot().setContentDescription(context.getString(
                    previewing ? R.string.stop_recommendation_preview : R.string.preview_recommendation,
                    track.title()));
            row.previewIcon.setVisibility(adding || choosing || previewLoading ? View.INVISIBLE : View.VISIBLE);
            int percent = adding ? batch.downloadProgress().getOrDefault(track.url(), -1)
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
                    : context.getString(R.string.recommendation_preview_progress, track.title(), percent);
            else progressDescription = percent < 0 ? context.getString(R.string.recommendation_downloading)
                    : context.getString(R.string.recommendation_download_progress, track.title(), percent);
            row.addingProgress.setContentDescription(progressDescription);
            row.addRecommendation.setContentDescription(
                    context.getString(R.string.add_recommended_track, track.title()));
            row.addRecommendation.setEnabled(!playlistBusy && !choosing && !adding
                    && recommendations.getStatus() != UiState.Status.LOADING);
            row.addRecommendationElsewhere.setContentDescription(
                    context.getString(R.string.add_recommended_track_elsewhere, track.title()));
            row.addRecommendationElsewhere.setEnabled(!playlistBusy && !choosing && !adding
                    && recommendations.getStatus() != UiState.Status.LOADING);
        }
    }
}
