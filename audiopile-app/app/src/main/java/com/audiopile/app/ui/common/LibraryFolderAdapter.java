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

/** Displays music directories using the same padded square-icon rows as library songs. */
public final class LibraryFolderAdapter extends ListAdapter<LibrarySongList.Folder, LibraryFolderAdapter.Holder> {
    private final Consumer<String> open;

    public LibraryFolderAdapter(Consumer<String> open) {
        super(new DiffUtil.ItemCallback<>() {
            @Override public boolean areItemsTheSame(@NonNull LibrarySongList.Folder first,
                                                     @NonNull LibrarySongList.Folder second) {
                return first.path().equals(second.path());
            }
            @Override public boolean areContentsTheSame(@NonNull LibrarySongList.Folder first,
                                                        @NonNull LibrarySongList.Folder second) {
                return first.equals(second);
            }
        });
        this.open = open;
    }

    @NonNull @Override public Holder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
        return new Holder(ItemSongBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override public void onBindViewHolder(@NonNull Holder holder, int position) {
        LibrarySongList.Folder folder = getItem(position);
        var binding = holder.binding;
        binding.title.setText(folder.name());
        binding.artist.setText(binding.getRoot().getResources()
                .getQuantityString(R.plurals.songs, folder.songCount(), folder.songCount()));
        binding.card.setOnClickListener(view -> {
            TapFeedback.click(view);
            open.accept(folder.path());
        });
    }

    /** Configures a directory row once; recycled rows only replace their name and count. */
    static final class Holder extends RecyclerView.ViewHolder {
        private final ItemSongBinding binding;

        Holder(ItemSongBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
            binding.trackNumber.setVisibility(View.GONE);
            binding.songMenu.setVisibility(View.GONE);
            binding.albumArt.setVisibility(View.VISIBLE);
            binding.albumArt.setImageResource(R.drawable.ic_folder);
            binding.albumArt.setImageTintList(android.content.res.ColorStateList.valueOf(
                    androidx.core.content.ContextCompat.getColor(itemView.getContext(), R.color.audiopile_primary)));
        }
    }
}
