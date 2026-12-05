package com.audiopile.app.ui.common;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.audiopile.app.R;
import com.audiopile.app.data.model.PlaylistSummary;
import com.audiopile.app.data.storage.PlaylistNames;
import com.audiopile.app.databinding.ItemPlaylistChoiceBinding;
import com.audiopile.app.databinding.SheetAddToPlaylistBinding;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.snackbar.Snackbar;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/** Spotify-style bottom sheet for choosing a local playlist or creating a new one for a song.
 * Owns the sheet and name prompt for one screen and reports results through Snackbars.
 */
public final class AddToPlaylistSheet {
    private final AppCompatActivity activity;
    private final View root;
    private final AddToPlaylistViewModel model;
    private BottomSheetDialog sheet;

    private AddToPlaylistSheet(AppCompatActivity activity, View root, AddToPlaylistViewModel model) {
        this.activity = activity;
        this.root = root;
        this.model = model;
    }

    /** Observe choices, messages and created playlists for a screen.
     * onCreated runs after a playlist file is created, so screens can refresh their lists.
     */
    public static AddToPlaylistSheet bind(AppCompatActivity activity, View root, AddToPlaylistViewModel model,
                                          Consumer<PlaylistSummary> onCreated) {
        return bind(activity, root, model, onCreated, ignored -> {});
    }

    public static AddToPlaylistSheet bind(AppCompatActivity activity, View root, AddToPlaylistViewModel model,
                                          Consumer<PlaylistSummary> onCreated,
                                          Consumer<AddToPlaylistViewModel.Added> onAdded) {
        AddToPlaylistSheet binding = new AddToPlaylistSheet(activity, root, model);
        model.choices().observe(activity, event -> {
            var state = event == null ? null : event.consume();
            if (state == null) return;
            if (state.getStatus() == UiState.Status.ERROR) {
                Snackbar.make(root, state.getMessage(), Snackbar.LENGTH_LONG).show();
            } else if (state.getData() != null) {
                binding.show(state.getData());
            }
        });
        model.messages().observe(activity, event -> {
            String message = event == null ? null : event.consume();
            if (message != null) Snackbar.make(root, message, Snackbar.LENGTH_LONG).show();
        });
        model.created().observe(activity, event -> {
            var playlist = event == null ? null : event.consume();
            if (playlist != null) onCreated.accept(playlist);
        });
        model.added().observe(activity, event -> {
            var addition = event == null ? null : event.consume();
            if (addition != null) onAdded.accept(addition);
        });
        return binding;
    }

    /** Ask for a playlist name and create it, adding the selected song when one is given. */
    public void promptNewPlaylist(AddToPlaylistViewModel.Selection selection) {
        promptName(activity, name -> model.createPlaylist(name, selection));
    }

    public void dismiss() {
        if (sheet != null) sheet.dismiss();
    }

    private void show(AddToPlaylistViewModel.Selection selection) {
        dismiss();
        sheet = new BottomSheetDialog(UiPrompts.context(activity));
        var view = SheetAddToPlaylistBinding.inflate(LayoutInflater.from(sheet.getContext()));
        sheet.setContentView(view.getRoot());
        view.newPlaylist.setOnClickListener(clicked -> {
            sheet.dismiss();
            promptNewPlaylist(selection);
        });
        view.emptyPlaylists.setVisibility(selection.playlists().isEmpty() ? View.VISIBLE : View.GONE);
        view.playlistChoices.setLayoutManager(new LinearLayoutManager(activity));
        view.playlistChoices.setAdapter(new ChoiceAdapter(selection.playlists(), playlist -> {
            sheet.dismiss();
            model.add(selection, playlist);
        }));
        sheet.getBehavior().setSkipCollapsed(true);
        sheet.getBehavior().setState(com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED);
        sheet.show();
    }

    /** Show a single-field dialog and pass the trimmed name to onName. */
    public static void promptName(Context context, Consumer<String> onName) {
        promptName(context, R.string.new_playlist, R.string.create, "", onName);
    }

    /** Show a prefilled playlist-name prompt with action-specific title and confirmation text.
     * The same input contract supports creation and local renaming.
     */
    public static void promptName(Context context, int title, int action, String initialName, Consumer<String> onName) {
        var builder = UiPrompts.dialog(context);
        TextInputLayout layout = new TextInputLayout(builder.getContext());
        layout.setHint(context.getString(R.string.playlist_name));
        TextInputEditText input = new TextInputEditText(layout.getContext());
        input.setSingleLine(true);
        input.setText(initialName);
        input.selectAll();
        layout.addView(input);
        FrameLayout container = new FrameLayout(builder.getContext());
        int padding = (int) (20 * context.getResources().getDisplayMetrics().density);
        container.setPadding(padding, padding / 2, padding, 0);
        container.addView(layout);
        builder.setTitle(title).setView(container)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(action, (dialog, which) -> {
                    String name = input.getText() == null ? "" : input.getText().toString().strip();
                    if (!name.isEmpty()) onName.accept(name);
                }).show();
        input.requestFocus();
    }

    private static final class ChoiceAdapter extends RecyclerView.Adapter<ChoiceAdapter.Holder> {
        private final List<PlaylistSummary> playlists;
        private final Consumer<PlaylistSummary> onChoose;

        ChoiceAdapter(List<PlaylistSummary> playlists, Consumer<PlaylistSummary> onChoose) {
            this.playlists = playlists;
            this.onChoose = onChoose;
        }

        @NonNull @Override public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new Holder(ItemPlaylistChoiceBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
        }

        @Override public void onBindViewHolder(@NonNull Holder holder, int position) {
            PlaylistSummary playlist = playlists.get(position);
            boolean favourites = playlist.getName().equalsIgnoreCase(PlaylistNames.FAVOURITES);
            var view = holder.binding;
            view.name.setText(playlist.getName());
            view.details.setText(view.getRoot().getResources().getQuantityString(
                    R.plurals.songs, playlist.getSongCount(), playlist.getSongCount()));
            view.coverIcon.setVisibility(favourites ? View.VISIBLE : View.GONE);
            view.monogram.setText(favourites || playlist.getName().isEmpty() ? ""
                    : playlist.getName().substring(0, 1).toUpperCase(Locale.ROOT));
            view.getRoot().setOnClickListener(clicked -> {
                TapFeedback.click(clicked);
                onChoose.accept(playlist);
            });
        }

        @Override public int getItemCount() { return playlists.size(); }

        static final class Holder extends RecyclerView.ViewHolder {
            final ItemPlaylistChoiceBinding binding;
            Holder(ItemPlaylistChoiceBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }
    }
}
