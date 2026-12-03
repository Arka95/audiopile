package com.audiopile.app.ui.common;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.audiopile.app.data.model.LibraryTrack;
import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.databinding.ItemSongBinding;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.BiConsumer;

/** Renders shared library rows as selectable picker entries or playable songs. */
public final class LibraryTrackAdapter extends RecyclerView.Adapter<LibraryTrackAdapter.ViewHolder> {
    private final List<LibraryTrack> tracks = new ArrayList<>();
    private final Map<String, Integer> positions = new HashMap<>();
    private final Set<String> selectedPaths = new LinkedHashSet<>();
    private final Consumer<LibraryTrack> onClick;
    private final boolean selectable;
    private final BiConsumer<LibraryTrack, LocalSongMenu.Action> onAction;
    private final LocalSongMenu.Scope menuScope;
    private LocalArtworkLoader artwork;
    private String playingPath;
    private int playingPosition = -1;

    public LibraryTrackAdapter(boolean selectable, Consumer<LibraryTrack> onClick,
                               BiConsumer<LibraryTrack, LocalSongMenu.Action> onAction) {
        this(selectable, LocalSongMenu.Scope.PICKER, onClick, onAction);
    }

    public LibraryTrackAdapter(boolean selectable, LocalSongMenu.Scope menuScope, Consumer<LibraryTrack> onClick,
                               BiConsumer<LibraryTrack, LocalSongMenu.Action> onAction) {
        this.selectable = selectable;
        this.menuScope = menuScope;
        this.onClick = onClick;
        this.onAction = onAction;
    }

    /** Highlight the row whose playlist path matches the playing song; null clears it.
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
        artwork = ((AudiopileApplication) parent.getContext().getApplicationContext()).getSongArtwork();
        ItemSongBinding binding = ItemSongBinding.inflate(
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

    @Override public void onViewAttachedToWindow(@NonNull ViewHolder holder) { holder.loadArtwork(); }
    @Override public void onViewDetachedFromWindow(@NonNull ViewHolder holder) { artwork.cancel(holder.binding.albumArt); }
    @Override public void onViewRecycled(@NonNull ViewHolder holder) { artwork.cancel(holder.binding.albumArt); }

    final class ViewHolder extends RecyclerView.ViewHolder {
        private final ItemSongBinding binding;
        private LibraryTrack track;

        ViewHolder(ItemSongBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }

        void bind(LibraryTrack track) {
            this.track = track;
            binding.title.setText(track.getTitle());
            binding.artist.setText(track.getArtist().isBlank() ? track.getLibraryPath() : track.getArtist());
            binding.trackNumber.setVisibility(View.GONE);
            binding.albumArt.setVisibility(View.VISIBLE);
            binding.selected.setVisibility(selectable ? View.VISIBLE : View.GONE);
            binding.selected.setChecked(selectedPaths.contains(track.getRelativePlaylistPath()));
            boolean playing = track.getRelativePlaylistPath().equals(playingPath);
            float density = itemView.getResources().getDisplayMetrics().density;
            binding.card.setStrokeColor(itemView.getContext().getColor(com.audiopile.app.R.color.audiopile_now_playing_border));
            binding.card.setStrokeWidth(playing ? Math.round(2 * density) : 0);
            binding.title.setTextColor(itemView.getContext().getColor(playing
                    ? com.audiopile.app.R.color.audiopile_primary : com.audiopile.app.R.color.audiopile_on_surface));
            binding.card.setOnClickListener(view -> {
                TapFeedback.click(view);
                onClick.accept(track);
            });
            binding.songMenu.setOnClickListener(view -> LocalSongMenu.show(view, menuScope, action -> {
                int position = getBindingAdapterPosition();
                if (position != RecyclerView.NO_POSITION
                        && tracks.get(position).getRelativePlaylistPath().equals(track.getRelativePlaylistPath())) {
                    onAction.accept(track, action);
                }
            }));
            artwork.cancel(binding.albumArt);
            binding.albumArt.setImageResource(com.audiopile.app.R.mipmap.ic_launcher);
            if (itemView.isAttachedToWindow()) loadArtwork();
        }

        void loadArtwork() {
            if (track != null) artwork.load(binding.albumArt, track.getRelativePlaylistPath(),
                    track.getArtworkVersion());
        }
    }
}
