package com.audiopile.app.ui.common;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;

import com.audiopile.app.R;
import com.audiopile.app.databinding.ItemTrackBinding;

import java.util.function.Consumer;

/** Renders metadata groups with representative cover art and the shared square track-row layout. */
public final class LibraryGroupAdapter extends ListAdapter<LibraryGroups.Group, LibraryGroupAdapter.Holder> {
    private final LibraryGroups.Kind kind;
    private final LocalCoverArtLoader coverArt;
    private final Consumer<LibraryGroups.Group> open;

    public LibraryGroupAdapter(LibraryGroups.Kind kind, LocalCoverArtLoader coverArt,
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
        this.coverArt = coverArt;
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
        return new Holder(ItemTrackBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override public void onBindViewHolder(@NonNull Holder holder, int position) { holder.bind(getItem(position)); }
    @Override public void onViewAttachedToWindow(@NonNull Holder holder) { holder.loadCoverArt(); }
    @Override public void onViewDetachedFromWindow(@NonNull Holder holder) { coverArt.cancel(holder.binding.coverArt); }
    @Override public void onViewRecycled(@NonNull Holder holder) { coverArt.cancel(holder.binding.coverArt); }

    /** Keeps group cover art lifecycle-bound so scrolling cancels obsolete thumbnail requests. */
    final class Holder extends RecyclerView.ViewHolder {
        private final ItemTrackBinding binding;
        private LibraryGroups.Group group;

        Holder(ItemTrackBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
            binding.trackNumber.setVisibility(View.GONE);
            binding.audioMenu.setVisibility(View.GONE);
            binding.coverArt.setVisibility(View.VISIBLE);
        }

        void bind(LibraryGroups.Group group) {
            this.group = group;
            binding.title.setText(group.name().isBlank() ? itemView.getContext().getString(unknown(kind)) : group.name());
            String tracks = itemView.getResources().getQuantityString(
                    R.plurals.tracks, group.tracks().size(), group.tracks().size());
            binding.artist.setText(group.artist().isBlank() ? tracks
                    : itemView.getContext().getString(R.string.group_artist_count, group.artist(), tracks));
            binding.card.setOnClickListener(view -> {
                TapFeedback.click(view);
                open.accept(group);
            });
            coverArt.cancel(binding.coverArt);
            binding.coverArt.setImageResource(R.drawable.ic_album_placeholder);
            if (itemView.isAttachedToWindow()) loadCoverArt();
        }

        void loadCoverArt() {
            if (group == null) return;
            var track = group.tracks().get(0);
            coverArt.load(binding.coverArt, track.getRelativePlaylistPath(), track.getCoverArtVersion());
        }
    }
}
