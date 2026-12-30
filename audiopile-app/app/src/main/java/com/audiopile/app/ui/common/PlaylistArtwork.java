package com.audiopile.app.ui.common;

import android.content.Context;
import android.content.SharedPreferences;
import android.widget.ImageView;
import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.audiopile.app.R;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.databinding.DialogPlaylistArtworkBinding;
import com.audiopile.app.databinding.ItemPlaylistArtworkBinding;

import java.util.concurrent.ThreadLocalRandom;
import java.util.function.IntConsumer;

/** Persists randomly assigned local artwork and renders square covers for every playlist. */
public final class PlaylistArtwork {
    // Keep slot order stable: existing playlist preferences store these indices.
    private static final int[] ARTWORK = {R.drawable.carnival_art, R.drawable.dance_art,
            R.drawable.depression_art, R.drawable.edm_art, R.drawable.explosion_art,
            R.drawable.gym_art, R.drawable.underwater_art, R.drawable.vinyl_art,
            R.drawable.trance_hippie_art, R.drawable.royal_opera_art,
            R.drawable.burning_city_art, R.drawable.desert_galaxy_art, R.drawable.echoing_faces_art,
            R.drawable.genre_blast_art, R.drawable.good_old_times_art, R.drawable.gothic_cathedral_art,
            R.drawable.indian_lofi_art, R.drawable.mind_storm_art, R.drawable.neon_drift_art,
            R.drawable.nitro_jump_art, R.drawable.racer_queen_art, R.drawable.street_racer_art,
            R.drawable.veiled_voice_art, R.drawable.wanderlust_compass_art, R.drawable.wildflower_dream_art,
            R.drawable.winter_cabin_art};

    private PlaylistArtwork() {}

    /** Bind a stable local cover using library/name identity rather than a replaceable SAF URI.
     * Missing choices receive one of the bundled generated covers, saved in app-private preferences.
     */
    public static void bindLocal(ImageView view, String name) {
        var root = new LibraryPreferences(view.getContext()).getLibraryRoot();
        bindLocal(view, String.valueOf(root), name);
    }

    /** Use the selection's captured library identity so a delayed picker cannot read another root's cover. */
    public static void bindLocal(ImageView view, String root, String name) {
        Context context = view.getContext();
        SharedPreferences preferences = preferences(context);
        String key = "cover:" + root + "\n" + name;
        int choice = preferences.getInt(key, -1);
        if (choice < 0 || choice >= ARTWORK.length) {
            choice = ThreadLocalRandom.current().nextInt(ARTWORK.length);
            preferences.edit().putInt(key, choice).apply();
        }
        view.setScaleType(ImageView.ScaleType.FIT_CENTER);
        view.setImageResource(ARTWORK[choice]);
        view.setContentDescription(context.getString(R.string.playlist_artwork, name));
    }

    /** Display the provider's square drawable directly without decorative frames or insets.
     * The same full-size logo is used in playlist rows and headers.
     */
    public static void bindRemote(ImageView view, com.audiopile.core.model.Provider type) {
        view.setScaleType(ImageView.ScaleType.FIT_CENTER);
        view.setImageResource(PlaylistIcons.drawable(type));
        view.setContentDescription(view.getContext().getString(PlaylistIcons.label(type)));
    }

    /** Show a scrollable visual gallery of bundled covers and highlight the current choice.
     * Selecting a cover persists it for both the home row and playlist screen.
     */
    public static void choose(ImageView view, String name) {
        TapFeedback.click(view);
        Context context = view.getContext();
        var builder = UiPrompts.dialog(context);
        var binding = DialogPlaylistArtworkBinding.inflate(LayoutInflater.from(builder.getContext()));
        var dialog = builder
                .setTitle(R.string.change_playlist_artwork)
                .setView(binding.getRoot()).setNegativeButton(R.string.cancel, null).create();
        int selected = preferences(context).getInt(key(context, name), 0);
        binding.artworkGallery.setLayoutManager(new GridLayoutManager(context, 3));
        binding.artworkGallery.setAdapter(new ArtworkAdapter(selected, which -> {
            preferences(context).edit().putInt(key(context, name), which).apply();
            bindLocal(view, name);
            dialog.dismiss();
        }));
        binding.artworkGallery.scrollToPosition(selected);
        dialog.show();
    }

    /** Binds bundled artwork previews with accessible labels and a visible selected border. */
    private static final class ArtworkAdapter extends RecyclerView.Adapter<ArtworkHolder> {
        private final int selected;
        private final IntConsumer select;

        ArtworkAdapter(int selected, IntConsumer select) {
            this.selected = selected;
            this.select = select;
        }

        @NonNull @Override public ArtworkHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            return new ArtworkHolder(ItemPlaylistArtworkBinding.inflate(
                    LayoutInflater.from(parent.getContext()), parent, false));
        }

        @Override public void onBindViewHolder(@NonNull ArtworkHolder holder, int position) {
            Context context = holder.itemView.getContext();
            var binding = holder.binding;
            String label = context.getResources().getStringArray(R.array.playlist_artwork_choices)[position];
            binding.artwork.setScaleType(ImageView.ScaleType.FIT_CENTER);
            binding.artwork.setImageResource(ARTWORK[position]);
            binding.getRoot().setContentDescription(label);
            binding.getRoot().setSelected(position == selected);
            binding.getRoot().setStrokeColor(ContextCompat.getColor(context, R.color.audiopile_accent));
            binding.getRoot().setStrokeWidth(position == selected
                    ? Math.round(2 * context.getResources().getDisplayMetrics().density) : 0);
            binding.getRoot().setOnClickListener(clicked -> {
                TapFeedback.click(clicked);
                select.accept(position);
            });
        }

        @Override public int getItemCount() { return ARTWORK.length; }
    }

    private static final class ArtworkHolder extends RecyclerView.ViewHolder {
        private final ItemPlaylistArtworkBinding binding;

        ArtworkHolder(ItemPlaylistArtworkBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }

    /** Move the chosen cover to the renamed playlist's stable identity.
     * The captured library root prevents a later directory switch from moving another library's art.
     */
    public static void rename(Context context, String root, String oldName, String newName) {
        if (oldName.equals(newName)) return;
        SharedPreferences preferences = preferences(context);
        String oldKey = "cover:" + root + "\n" + oldName;
        String newKey = "cover:" + root + "\n" + newName;
        if (preferences.contains(oldKey)) preferences.edit()
                .putInt(newKey, preferences.getInt(oldKey, 0)).remove(oldKey).apply();
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("playlist_artwork", Context.MODE_PRIVATE);
    }

    private static String key(Context context, String name) {
        return "cover:" + new LibraryPreferences(context).getLibraryRoot() + "\n" + name;
    }
}
