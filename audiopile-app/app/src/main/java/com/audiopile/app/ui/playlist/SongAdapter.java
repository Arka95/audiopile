package com.audiopile.app.ui.playlist;

import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.audiopile.app.data.model.PlaylistEntry;
import com.audiopile.app.databinding.ItemRecommendationsFooterBinding;
import com.audiopile.app.databinding.ItemSongBinding;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class SongAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
    public interface Listener {
        void onRemoveRequested(int position, PlaylistEntry entry);
        void onDragRequested(RecyclerView.ViewHolder holder);
    }

    private static final int VIEW_TYPE_SONG = 1;
    private static final int VIEW_TYPE_RECOMMENDATIONS = 2;

    private final List<PlaylistEntry> entries = new ArrayList<>();
    private final Listener listener;

    public SongAdapter(Listener listener) {
        this.listener = listener;
    }

    public void submitEntries(List<PlaylistEntry> updatedEntries) {
        entries.clear();
        entries.addAll(updatedEntries);
        notifyDataSetChanged();
    }

    public boolean move(int fromPosition, int toPosition) {
        if (!isSongPosition(fromPosition) || !isSongPosition(toPosition)) {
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
            return new SongViewHolder(ItemSongBinding.inflate(inflater, parent, false));
        }
        return new RecommendationsViewHolder(
                ItemRecommendationsFooterBinding.inflate(inflater, parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
        if (holder instanceof SongViewHolder) {
            ((SongViewHolder) holder).bind(entries.get(position), position);
        }
    }

    @Override
    public int getItemCount() {
        return entries.size() + 1;
    }

    final class SongViewHolder extends RecyclerView.ViewHolder {
        private final ItemSongBinding binding;

        SongViewHolder(ItemSongBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
            binding.dragHandle.setOnTouchListener((view, event) -> {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    listener.onDragRequested(this);
                    return true;
                }
                return false;
            });
        }

        void bind(PlaylistEntry entry, int position) {
            binding.trackNumber.setText(Integer.toString(position + 1));
            binding.title.setText(entry.getTitle());
            binding.path.setText(entry.getPath());
            binding.deleteButton.setOnClickListener(
                    view -> listener.onRemoveRequested(getBindingAdapterPosition(), entry));
        }
    }

    static final class RecommendationsViewHolder extends RecyclerView.ViewHolder {
        RecommendationsViewHolder(ItemRecommendationsFooterBinding binding) {
            super(binding.getRoot());
        }
    }
}
