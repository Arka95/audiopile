package com.audiopile.app.ui.common;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.audiopile.app.data.model.LibraryTrack;
import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.databinding.ItemTrackBinding;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.BiConsumer;

/** Renders shared library rows as selectable picker entries or playable tracks. */
public final class LibraryTrackAdapter extends RecyclerView.Adapter<LibraryTrackAdapter.ViewHolder> {
    private final List<LibraryTrack> tracks = new ArrayList<>();
    private final Map<String, Integer> positions = new HashMap<>();
    private final Set<String> selectedPaths = new LinkedHashSet<>();
    private final Consumer<LibraryTrack> onClick;
    private final boolean selectable;
    private final BiConsumer<LibraryTrack, LocalAudioMenu.Action> onAction;
    private final LocalAudioMenu.Scope menuScope;
    private LocalCoverArtLoader coverArt;
    private String playingPath;
    private int playingPosition = -1;

    public LibraryTrackAdapter(boolean selectable, Consumer<LibraryTrack> onClick,
                               BiConsumer<LibraryTrack, LocalAudioMenu.Action> onAction) {
        this(selectable, LocalAudioMenu.Scope.PICKER, onClick, onAction);
    }

    public LibraryTrackAdapter(boolean selectable, LocalAudioMenu.Scope menuScope, Consumer<LibraryTrack> onClick,
                               BiConsumer<LibraryTrack, LocalAudioMenu.Action> onAction) {
        this.selectable = selectable;
        this.menuScope = menuScope;
        this.onClick = onClick;
        this.onAction = onAction;
    }

    /** Highlight the row whose playlist path matches the playing track; null clears it.
     * Returns the adapter position of the playing row, or -1 when it is not listed.
     */
    public int setPlayingPath(String path) {
        if (Objects.equals(playingPath, path)) return playingPosition;
        int previous = playingPosition;
        playingPath = path;
        playingPosition = indexOf(path);
        int current = playingPosition;
        if (previous != current) {
            if (previous >= 0) notifyItemChanged(previous);
            if (current >= 0) notifyItemChanged(current);
        }
        return current;
    }

    public int indexOf(String path) {
        return path == null ? -1 : positions.getOrDefault(path, -1);
    }

    public void submitTracks(List<LibraryTrack> updatedTracks) {
        tracks.clear();
        tracks.addAll(updatedTracks);
        positions.clear();
        for (int index = 0; index < tracks.size(); index++) {
            positions.putIfAbsent(tracks.get(index).getRelativePlaylistPath(), index);
        }
        playingPosition = indexOf(playingPath);
        notifyDataSetChanged();
    }

    public void submitSelection(List<String> paths) {
        Set<String> changed = new LinkedHashSet<>(selectedPaths);
        for (String path : paths) {
            if (!changed.add(path)) changed.remove(path);
        }
        selectedPaths.clear();
        selectedPaths.addAll(paths);
        for (int index = 0; index < tracks.size(); index++) {
            if (changed.contains(tracks.get(index).getRelativePlaylistPath())) notifyItemChanged(index);
        }
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        coverArt = ((AudiopileApplication) parent.getContext().getApplicationContext()).getTrackCoverArt();
        ItemTrackBinding binding = ItemTrackBinding.inflate(
                LayoutInflater.from(parent.getContext()), parent, false);
        return new ViewHolder(binding);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        holder.bind(tracks.get(position));
    }

    @Override
    public int getItemCount() {
        return tracks.size();
    }

    @Override public void onViewAttachedToWindow(@NonNull ViewHolder holder) { holder.loadCoverArt(); }
    @Override public void onViewDetachedFromWindow(@NonNull ViewHolder holder) { coverArt.cancel(holder.binding.coverArt); }
    @Override public void onViewRecycled(@NonNull ViewHolder holder) { coverArt.cancel(holder.binding.coverArt); }

    final class ViewHolder extends RecyclerView.ViewHolder {
        private final ItemTrackBinding binding;
        private LibraryTrack track;

        ViewHolder(ItemTrackBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }

        void bind(LibraryTrack track) {
            this.track = track;
            binding.title.setText(track.getTitle());
            binding.artist.setText(track.getArtist().isBlank() ? track.getLibraryPath() : track.getArtist());
            binding.trackNumber.setVisibility(View.GONE);
            binding.coverArt.setVisibility(View.VISIBLE);
            binding.selected.setVisibility(selectable ? View.VISIBLE : View.GONE);
            binding.selected.setChecked(selectedPaths.contains(track.getRelativePlaylistPath()));
            boolean playing = track.getRelativePlaylistPath().equals(playingPath);
            PlayingTrackRows.bind(binding, playing);
            binding.card.setOnClickListener(view -> {
                TapFeedback.click(view);
                onClick.accept(track);
            });
            binding.audioMenu.setOnClickListener(view -> LocalAudioMenu.show(view, menuScope, action -> {
                int position = getBindingAdapterPosition();
                if (position != RecyclerView.NO_POSITION
                        && tracks.get(position).getRelativePlaylistPath().equals(track.getRelativePlaylistPath())) {
                    onAction.accept(track, action);
                }
            }));
            coverArt.cancel(binding.coverArt);
            binding.coverArt.setImageResource(com.audiopile.app.R.drawable.ic_album_placeholder);
            if (itemView.isAttachedToWindow()) loadCoverArt();
        }

        void loadCoverArt() {
            if (track != null) coverArt.load(binding.coverArt, track.getRelativePlaylistPath(),
                    track.getCoverArtVersion());
        }
    }
}
