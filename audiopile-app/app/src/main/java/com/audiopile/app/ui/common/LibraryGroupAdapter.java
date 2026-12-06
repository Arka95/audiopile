package com.audiopile.app.ui.common;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;

import com.audiopile.app.R;
import com.audiopile.app.databinding.ItemSongBinding;

import java.util.function.Consumer;

/** Renders metadata groups with representative artwork and the shared square song-row layout. */
public final class LibraryGroupAdapter extends ListAdapter<LibraryGroups.Group, LibraryGroupAdapter.Holder> {
    private final LibraryGroups.Kind kind;
    private final LocalArtworkLoader artwork;
    private final Consumer<LibraryGroups.Group> open;

    public LibraryGroupAdapter(LibraryGroups.Kind kind, LocalArtworkLoader artwork,
                               Consumer<LibraryGroups.Group> open) {
        super(new DiffUtil.ItemCallback<>() {
            @Override public boolean areItemsTheSame(@NonNull LibraryGroups.Group first,
                                                     @NonNull LibraryGroups.Group second) {
                return first.key().equals(second.key());
            }
            @Override public boolean areContentsTheSame(@NonNull LibraryGroups.Group first,
                                                        @NonNull LibraryGroups.Group second) {
                return first.equals(second);
            }
        });
        this.kind = kind;
        this.artwork = artwork;
        this.open = open;
    }

    public static int title(LibraryGroups.Kind kind) {
        return switch (kind) { case ARTISTS -> R.string.artists; case ALBUMS -> R.string.albums;
            case GENRES -> R.string.genres; };
    }

    public static int unknown(LibraryGroups.Kind kind) {
        return switch (kind) { case ARTISTS -> R.string.unknown_artist; case ALBUMS -> R.string.unknown_album;
            case GENRES -> R.string.unknown_genre; };
    }

    public static int count(LibraryGroups.Kind kind) {
        return switch (kind) { case ARTISTS -> R.plurals.artists; case ALBUMS -> R.plurals.albums;
            case GENRES -> R.plurals.genres; };
    }

    @NonNull @Override public Holder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
        return new Holder(ItemSongBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override public void onBindViewHolder(@NonNull Holder holder, int position) { holder.bind(getItem(position)); }
    @Override public void onViewAttachedToWindow(@NonNull Holder holder) { holder.loadArtwork(); }
    @Override public void onViewDetachedFromWindow(@NonNull Holder holder) { artwork.cancel(holder.binding.albumArt); }
    @Override public void onViewRecycled(@NonNull Holder holder) { artwork.cancel(holder.binding.albumArt); }

    /** Keeps group artwork lifecycle-bound so scrolling cancels obsolete thumbnail requests. */
    final class Holder extends RecyclerView.ViewHolder {
        private final ItemSongBinding binding;
        private LibraryGroups.Group group;

        Holder(ItemSongBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
            binding.trackNumber.setVisibility(View.GONE);
            binding.songMenu.setVisibility(View.GONE);
            binding.albumArt.setVisibility(View.VISIBLE);
        }

        void bind(LibraryGroups.Group group) {
            this.group = group;
            binding.title.setText(group.name().isBlank() ? itemView.getContext().getString(unknown(kind)) : group.name());
            String songs = itemView.getResources().getQuantityString(
                    R.plurals.songs, group.tracks().size(), group.tracks().size());
            binding.artist.setText(group.artist().isBlank() ? songs
                    : itemView.getContext().getString(R.string.group_artist_count, group.artist(), songs));
            binding.card.setOnClickListener(view -> {
                TapFeedback.click(view);
                open.accept(group);
            });
            artwork.cancel(binding.albumArt);
            binding.albumArt.setImageResource(R.drawable.ic_album_placeholder);
            if (itemView.isAttachedToWindow()) loadArtwork();
        }

        void loadArtwork() {
            if (group == null) return;
            var track = group.tracks().get(0);
            artwork.load(binding.albumArt, track.getRelativePlaylistPath(), track.getArtworkVersion());
        }
    }
}
