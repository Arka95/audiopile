package com.audiopile.app.ui.search;

import android.content.Context;
import android.text.format.DateUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;

import com.audiopile.app.R;
import com.audiopile.app.databinding.ItemRecommendationBinding;
import com.audiopile.app.recommendations.OnlineTrack;
import com.audiopile.app.ui.common.TapFeedback;

import java.util.Locale;

/** Shows search results in the row of recommended songs: tap to play, with Download and Add to playlist buttons. */
final class SongResultAdapter extends ListAdapter<SongSearchViewModel.Row, SongResultAdapter.Holder> {
    /** Actions of a result row. */
    interface IListener {
        void play(OnlineTrack song);
        void download(OnlineTrack song);
        void addToPlaylist(OnlineTrack song);
    }

    /** Which result the player has, and whether it is playing or waiting for data. */
    record Playback(String url, boolean playing, boolean buffering) {
        static final Playback NONE = new Playback("", false, false);
    }

    private final IListener listener;
    private Playback playback = Playback.NONE;

    SongResultAdapter(IListener listener) {
        super(new DiffUtil.ItemCallback<>() {
            @Override public boolean areItemsTheSame(@NonNull SongSearchViewModel.Row left,
                    @NonNull SongSearchViewModel.Row right) {
                return left.song().url().equals(right.song().url());
            }
            @Override public boolean areContentsTheSame(@NonNull SongSearchViewModel.Row left,
                    @NonNull SongSearchViewModel.Row right) {
                return left.equals(right);
            }
        });
        this.listener = listener;
    }

    /** Redraws the rows only when the playing song or its state changed, because the player reports far more often. */
    void setPlayback(Playback updated) {
        if (updated.equals(playback)) return;
        playback = updated;
        notifyItemRangeChanged(0, getItemCount(), playback);
    }

    @NonNull @Override public Holder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
        return new Holder(ItemRecommendationBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override public void onBindViewHolder(@NonNull Holder holder, int position) {
        holder.bind(getItem(position), position + 1);
    }

    /** One result row; its buttons act on the song bound last. */
    final class Holder extends RecyclerView.ViewHolder {
        private final ItemRecommendationBinding row;
        private OnlineTrack song;

        Holder(ItemRecommendationBinding row) {
            super(row.getRoot());
            this.row = row;
            row.addRecommendation.setImageResource(R.drawable.ic_download);
            row.getRoot().setOnClickListener(view -> {
                TapFeedback.click(view);
                listener.play(song);
            });
            row.addRecommendation.setOnClickListener(view -> {
                TapFeedback.click(view);
                listener.download(song);
            });
            row.addRecommendationElsewhere.setOnClickListener(view -> {
                TapFeedback.click(view);
                listener.addToPlaylist(song);
            });
        }

        /** Fills the row; the buttons are off while the song is downloading, so a second tap queues nothing. */
        void bind(SongSearchViewModel.Row result, int number) {
            song = result.song();
            Context context = row.getRoot().getContext();
            boolean current = song.url().equals(playback.url());
            boolean playing = current && playback.playing();
            boolean buffering = playing && playback.buffering();
            row.recommendationNumber.setText(String.format(Locale.getDefault(), "%d", number));
            row.title.setText(song.title());
            row.title.setTextColor(context.getColor(
                    current ? R.color.audiopile_primary : R.color.audiopile_on_surface));
            row.artist.setText(detail(context, result));
            row.previewIcon.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
            row.previewIcon.setVisibility(buffering ? View.INVISIBLE : View.VISIBLE);
            row.addingProgress.setVisibility(buffering ? View.VISIBLE : View.GONE);
            row.getRoot().setContentDescription(context.getString(
                    playing ? R.string.search_pause_song : R.string.search_play_song,
                    song.title(), row.artist.getText()));
            boolean idle = result.download() != SongSearchViewModel.Download.ACTIVE;
            showButton(row.addRecommendation, idle,
                    context.getString(R.string.search_download_song, song.title()));
            showButton(row.addRecommendationElsewhere, idle,
                    context.getString(R.string.search_add_song, song.title()));
        }

        private void showButton(ImageButton button, boolean enabled, String description) {
            button.setEnabled(enabled);
            button.setAlpha(enabled ? 1f : 0.38f);
            button.setContentDescription(description);
        }

        /** Returns the download state, when there is one, followed by the length and the artist or channel. */
        private String detail(Context context, SongSearchViewModel.Row result) {
            String detail = context.getString(R.string.search_song_detail,
                    DateUtils.formatElapsedTime(result.song().durationSeconds()), result.song().artist());
            int state = switch (result.download()) {
                case ACTIVE -> R.string.search_downloading;
                case SAVED -> R.string.search_in_library;
                case FAILED -> R.string.search_download_failed;
                case NONE -> 0;
            };
            return state == 0 ? detail
                    : context.getString(R.string.search_song_detail, context.getString(state), detail);
        }
    }
}
