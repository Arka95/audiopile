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
import com.audiopile.app.databinding.DialogPlaylistCoverArtBinding;
import com.audiopile.app.databinding.ItemPlaylistCoverArtBinding;
import com.audiopile.core.library.PlaylistNames;

import java.util.concurrent.ThreadLocalRandom;
import java.util.function.IntConsumer;

/** Persists randomly assigned local cover art and renders square covers for every playlist. */
public final class PlaylistCoverArt {
    // Keep slot order stable: existing playlist preferences store these indices.
    private static final int[] COVER_ART = {R.drawable.carnival_art, R.drawable.dance_art,
            R.drawable.depression_art, R.drawable.edm_art, R.drawable.explosion_art,
            R.drawable.gym_art, R.drawable.underwater_art, R.drawable.vinyl_art,
            R.drawable.trance_hippie_art, R.drawable.royal_opera_art,
            R.drawable.burning_city_art, R.drawable.desert_galaxy_art, R.drawable.echoing_faces_art,
            R.drawable.genre_blast_art, R.drawable.good_old_times_art, R.drawable.gothic_cathedral_art,
            R.drawable.indian_lofi_art, R.drawable.mind_storm_art, R.drawable.neon_drift_art,
            R.drawable.nitro_jump_art, R.drawable.racer_queen_art, R.drawable.street_racer_art,
            R.drawable.veiled_voice_art, R.drawable.wanderlust_compass_art, R.drawable.wildflower_dream_art,
            R.drawable.winter_cabin_art, R.drawable.pixel_heart_art, R.drawable.bubblegum_art,
            R.drawable.disco_cat_art, R.drawable.yin_yang_art, R.drawable.gothic_skull_art,
            R.drawable.pixel_adventure_art, R.drawable.festive_dhol_art};
    /** Position of the heart: Favourites starts with it and other playlists never receive it at random. */
    private static final int HEART = 26;

    private PlaylistCoverArt() {}

    /** Bind a stable local cover using library/name identity rather than a replaceable SAF URI.
     * Favourites shows the heart until another cover is chosen; other playlists without a choice receive
     * one of the bundled covers, saved in app-private preferences.
     */
    public static void bindLocal(ImageView view, String name) {
        var root = new LibraryPreferences(view.getContext()).getLibraryRoot();
        bindLocal(view, String.valueOf(root), name);
    }

    /** Use the selection's captured library identity so a delayed picker cannot read another root's cover. */
    public static void bindLocal(ImageView view, String root, String name) {
        Context context = view.getContext();
        SharedPreferences preferences = preferences(context);
        String key = key(root, name);
        int choice = preferences.getInt(key, defaultCover(name));
        if (choice < 0 || choice >= COVER_ART.length) {
            choice = ThreadLocalRandom.current().nextInt(COVER_ART.length - 1);
            if (choice >= HEART) choice++;
            preferences.edit().putInt(key, choice).apply();
        }
        view.setScaleType(ImageView.ScaleType.FIT_CENTER);
        view.setImageResource(COVER_ART[choice]);
        view.setContentDescription(context.getString(R.string.playlist_cover_art, name));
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
        var binding = DialogPlaylistCoverArtBinding.inflate(LayoutInflater.from(builder.getContext()));
        var dialog = builder
                .setTitle(R.string.change_playlist_cover_art)
                .setView(binding.getRoot()).setNegativeButton(R.string.cancel, null).create();
        int selected = preferences(context).getInt(key(context, name), Math.max(0, defaultCover(name)));
        binding.coverArtGallery.setLayoutManager(new GridLayoutManager(context, 3));
        binding.coverArtGallery.setAdapter(new CoverArtAdapter(selected, which -> {
            preferences(context).edit().putInt(key(context, name), which).apply();
            bindLocal(view, name);
            dialog.dismiss();
        }));
        binding.coverArtGallery.scrollToPosition(selected);
        dialog.show();
    }

    /** Binds bundled cover art previews with accessible labels and a visible selected border. */
    private static final class CoverArtAdapter extends RecyclerView.Adapter<CoverArtHolder> {
        private final int selected;
        private final IntConsumer select;

        CoverArtAdapter(int selected, IntConsumer select) {
            this.selected = selected;
            this.select = select;
        }

        @NonNull @Override public CoverArtHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            return new CoverArtHolder(ItemPlaylistCoverArtBinding.inflate(
                    LayoutInflater.from(parent.getContext()), parent, false));
        }

        @Override public void onBindViewHolder(@NonNull CoverArtHolder holder, int position) {
            Context context = holder.itemView.getContext();
            var binding = holder.binding;
            String label = context.getResources().getStringArray(R.array.playlist_cover_art_choices)[position];
            binding.coverArt.setScaleType(ImageView.ScaleType.FIT_CENTER);
            binding.coverArt.setImageResource(COVER_ART[position]);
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

        @Override public int getItemCount() { return COVER_ART.length; }
    }

    private static final class CoverArtHolder extends RecyclerView.ViewHolder {
        private final ItemPlaylistCoverArtBinding binding;

        CoverArtHolder(ItemPlaylistCoverArtBinding binding) {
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
        String oldKey = key(root, oldName);
        int choice = preferences.getInt(oldKey, defaultCover(oldName));
        if (choice >= 0) preferences.edit().remove(oldKey).putInt(key(root, newName), choice).apply();
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("playlist_artwork", Context.MODE_PRIVATE);
    }

    private static String key(Context context, String name) {
        return key(String.valueOf(new LibraryPreferences(context).getLibraryRoot()), name);
    }

    /** Names the saved choice for one playlist in one library. Favourites has its own prefix so a cover it was
     * given at random before the heart existed is not mistaken for the user's choice.
     */
    private static String key(String root, String name) {
        return (isFavourites(name) ? "favourites-cover:" : "cover:") + root + "\n" + name;
    }

    /** The cover shown before anything is saved: the heart for Favourites, or -1 when one should be picked. */
    private static int defaultCover(String name) { return isFavourites(name) ? HEART : -1; }

    private static boolean isFavourites(String name) { return name.equalsIgnoreCase(PlaylistNames.FAVOURITES); }
}
