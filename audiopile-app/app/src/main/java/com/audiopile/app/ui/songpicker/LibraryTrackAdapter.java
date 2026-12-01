package com.audiopile.app.ui.songpicker;

import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.audiopile.app.data.model.LibraryTrack;
import com.audiopile.app.databinding.ItemLibraryTrackBinding;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public final class LibraryTrackAdapter extends RecyclerView.Adapter<LibraryTrackAdapter.ViewHolder> {
    public interface SelectionListener {
        void onSelectionChanged(int count);
    }

    private final List<LibraryTrack> tracks = new ArrayList<>();
    private final Set<String> selectedPaths = new LinkedHashSet<>();
    private final SelectionListener listener;

    public LibraryTrackAdapter(SelectionListener listener) {
        this.listener = listener;
    }

    public void submitTracks(List<LibraryTrack> updatedTracks) {
        tracks.clear();
        tracks.addAll(updatedTracks);
        Set<String> availablePaths = new LinkedHashSet<>();
        for (LibraryTrack track : tracks) {
            availablePaths.add(track.getRelativePlaylistPath());
        }
        selectedPaths.retainAll(availablePaths);
        notifyDataSetChanged();
        listener.onSelectionChanged(selectedPaths.size());
    }

    public ArrayList<String> getSelectedPaths() {
        return new ArrayList<>(selectedPaths);
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        ItemLibraryTrackBinding binding = ItemLibraryTrackBinding.inflate(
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

    final class ViewHolder extends RecyclerView.ViewHolder {
        private final ItemLibraryTrackBinding binding;

        ViewHolder(ItemLibraryTrackBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }

        void bind(LibraryTrack track) {
            binding.title.setText(track.getDisplayName());
            binding.path.setText(track.getLibraryPath());
            binding.selected.setChecked(selectedPaths.contains(track.getRelativePlaylistPath()));
            binding.card.setOnClickListener(view -> {
                String path = track.getRelativePlaylistPath();
                if (!selectedPaths.add(path)) {
                    selectedPaths.remove(path);
                }
                binding.selected.setChecked(selectedPaths.contains(path));
                listener.onSelectionChanged(selectedPaths.size());
            });
        }
    }
}
