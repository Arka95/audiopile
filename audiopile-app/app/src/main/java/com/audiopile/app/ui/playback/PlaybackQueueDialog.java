package com.audiopile.app.ui.playback;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.HapticFeedbackConstants;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.common.Timeline;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.audiopile.app.R;
import com.audiopile.app.databinding.ItemPlaybackQueueBinding;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.color.MaterialColors;

import java.util.ArrayList;
import java.util.List;

/** Displays and edits the service queue, retaining occurrence indices even with shuffle enabled. */
final class PlaybackQueueDialog extends BottomSheetDialog implements Player.Listener {
    private final Player player;
    private final QueueAdapter adapter = new QueueAdapter();
    private final TextView gestureHint;
    private boolean gesturing;

    PlaybackQueueDialog(Context context, Player player) {
        super(context);
        this.player = player;
        context = getContext();
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        TextView heading = new TextView(context);
        heading.setText(R.string.playback_queue);
        heading.setTextAppearance(R.style.TextAppearance_Audiopile_SectionTitle);
        int padding = (int) (16 * context.getResources().getDisplayMetrics().density);
        heading.setPadding(padding, padding, padding, padding);
        androidx.core.view.ViewCompat.setAccessibilityHeading(heading, true);
        content.addView(heading);
        gestureHint = new TextView(context);
        gestureHint.setTextAppearance(R.style.TextAppearance_Audiopile_Caption);
        gestureHint.setTextColor(MaterialColors.getColor(gestureHint,
                com.google.android.material.R.attr.colorOnSurfaceVariant));
        gestureHint.setPadding(padding, 0, padding, padding);
        content.addView(gestureHint);
        RecyclerView list = new RecyclerView(context);
        list.setId(R.id.playback_queue_list);
        list.setLayoutManager(new LinearLayoutManager(context));
        list.setAdapter(adapter);
        new PlaybackQueueGestures(list, new PlaybackQueueGestures.Actions() {
            @Override public boolean canDrag() { return !player.getShuffleModeEnabled(); }
            @Override public void gesturing(boolean active) {
                gesturing = active;
                if (!active) refresh();
            }
            @Override public boolean move(int from, int to) { return adapter.move(from, to); }
            @Override public void remove(int position) { adapter.remove(position); }
        });
        content.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                (int) (context.getResources().getDisplayMetrics().heightPixels * .55f)));
        setContentView(content);
        setOnDismissListener(ignored -> player.removeListener(this));
    }

    @Override public void show() {
        super.show();
        player.addListener(this);
        refresh();
    }

    @Override public void onEvents(@NonNull Player player, @NonNull Player.Events events) {
        if (events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
                Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED) && !gesturing) refresh();
    }

    private void refresh() {
        List<MediaItem> items = new ArrayList<>();
        Timeline timeline = player.getCurrentTimeline();
        boolean shuffle = player.getShuffleModeEnabled();
        int index = timeline.getFirstWindowIndex(shuffle);
        while (index != androidx.media3.common.C.INDEX_UNSET && items.size() < timeline.getWindowCount()) {
            items.add(player.getMediaItemAt(index));
            index = timeline.getNextWindowIndex(index, Player.REPEAT_MODE_OFF, shuffle);
        }
        gestureHint.setText(shuffle ? R.string.queue_shuffle_gestures : R.string.queue_gestures);
        adapter.items = items;
        adapter.notifyDataSetChanged();
    }

    private final class QueueAdapter extends RecyclerView.Adapter<QueueHolder> {
        private List<MediaItem> items = new ArrayList<>();

        @NonNull @Override public QueueHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            return new QueueHolder(ItemPlaybackQueueBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
        }

        @Override public void onBindViewHolder(@NonNull QueueHolder holder, int position) {
            var item = items.get(position);
            holder.view.title.setText(item.mediaMetadata.title);
            holder.view.artist.setText(item.mediaMetadata.artist);
            var currentItem = player.getCurrentMediaItem();
            boolean current = currentItem != null && item.mediaId.equals(currentItem.mediaId);
            holder.view.selectSong.setSelected(current);
            holder.view.title.setTextColor(MaterialColors.getColor(holder.itemView, current
                    ? com.google.android.material.R.attr.colorPrimary
                    : com.google.android.material.R.attr.colorOnSurface));
            holder.view.selectSong.setOnClickListener(ignored -> {
                int index = mediaIndex(item.mediaId);
                if (index < 0) return;
                holder.view.selectSong.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                player.seekToDefaultPosition(index);
                player.prepare();
                player.play();
            });
            ViewCompat.replaceAccessibilityAction(holder.view.selectSong, AccessibilityActionCompat.ACTION_DISMISS,
                    getContext().getString(R.string.remove_from_queue), (view, arguments) -> {
                        int index = mediaIndex(item.mediaId);
                        if (index >= 0) player.removeMediaItem(index);
                        return true;
                    });
            bindAccessibleMove(holder, item.mediaId, R.id.queue_move_up, R.string.move_up_queue, -1);
            bindAccessibleMove(holder, item.mediaId, R.id.queue_move_down, R.string.move_down_queue, 1);
        }

        @Override public int getItemCount() { return items.size(); }

        /** Move the displayed occurrence and its matching live media item together.
         * Stable media IDs keep duplicate songs and concurrent queue changes unambiguous.
         */
        private boolean move(int from, int to) {
            if (player.getShuffleModeEnabled() || !valid(from) || !valid(to) || from == to) return false;
            int source = mediaIndex(items.get(from).mediaId);
            int target = mediaIndex(items.get(to).mediaId);
            if (source < 0 || target < 0) return false;
            items.add(to, items.remove(from));
            notifyItemMoved(from, to);
            player.moveMediaItem(source, target);
            return true;
        }

        private void remove(int position) {
            if (!valid(position)) return;
            int index = mediaIndex(items.get(position).mediaId);
            if (index < 0) { refresh(); return; }
            items.remove(position);
            notifyItemRemoved(position);
            player.removeMediaItem(index);
        }

        private boolean valid(int position) { return position >= 0 && position < items.size(); }
    }

    private int mediaIndex(String identity) {
        for (int index = 0; index < player.getMediaItemCount(); index++) {
            if (identity.equals(player.getMediaItemAt(index).mediaId)) return index;
        }
        return -1;
    }

    private void bindAccessibleMove(QueueHolder holder, String identity, int action, int label, int delta) {
        ViewCompat.removeAccessibilityAction(holder.view.selectSong, action);
        int index = mediaIndex(identity);
        if (player.getShuffleModeEnabled() || index < 0 || index + delta < 0
                || index + delta >= player.getMediaItemCount()) return;
        ViewCompat.replaceAccessibilityAction(holder.view.selectSong,
                new AccessibilityActionCompat(action, getContext().getString(label)),
                getContext().getString(label), (view, arguments) -> {
                    int current = mediaIndex(identity);
                    int target = current + delta;
                    if (!player.getShuffleModeEnabled() && current >= 0
                            && target >= 0 && target < player.getMediaItemCount()) player.moveMediaItem(current, target);
                    return true;
                });
    }

    private static final class QueueHolder extends RecyclerView.ViewHolder {
        private final ItemPlaybackQueueBinding view;
        QueueHolder(ItemPlaybackQueueBinding view) {
            super(view.getRoot());
            this.view = view;
        }
    }
}
