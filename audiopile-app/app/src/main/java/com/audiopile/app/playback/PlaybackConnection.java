package com.audiopile.app.playback;

import android.content.ComponentName;
import android.content.Context;
import android.net.Uri;
import android.os.Bundle;

import androidx.core.content.ContextCompat;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;

import com.audiopile.app.R;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.ui.common.Event;
import com.audiopile.core.importing.providers.youtube.YouTubeLinks;
import com.google.common.util.concurrent.ListenableFuture;

import java.util.ArrayList;
import java.util.UUID;

/**
 * Shares one app-scoped controller; the service, rather than any screen, owns playback. It also defines how a queued
 * song is addressed: "audiopile://local/..." for a library file and "audiopile://youtube/ID" for an online song.
 */
public final class PlaybackConnection {
    public static final String EXTRA_PATH = "playback_path";
    private static final String EXTRA_ROOT = "playback_root";
    private static final String EXTRA_ONLINE_URL = "playback_online_url";
    private static final String ONLINE_AUTHORITY = "youtube";
    private final Context context;
    private final MutableLiveData<MediaController> controller = new MutableLiveData<>();
    private final MutableLiveData<Event<String>> messages = new MutableLiveData<>();
    private ListenableFuture<MediaController> connecting;
    private PlaybackQueue pending;
    private final ArrayList<QueueAddition> pendingAdditions = new ArrayList<>();

    private record QueueAddition(PlaybackQueue.Track track, Uri root) {}

    public PlaybackConnection(Context context) {
        this.context = context.getApplicationContext();
    }

    public LiveData<MediaController> controller() { return controller; }
    public LiveData<Event<String>> messages() { return messages; }

    /** Connect lazily and retain the controller across navigation and activity recreation.
     * A failed/disconnected session can be reconnected on the next visible screen or play request.
     */
    public void connect() {
        if (controller.getValue() != null || connecting != null) return;
        connecting = new MediaController.Builder(context,
                new SessionToken(context, new ComponentName(context, PlaybackService.class)))
                .setListener(new MediaController.Listener() {
                    @Override public void onDisconnected(MediaController disconnected) {
                        if (controller.getValue() == disconnected) {
                            controller.setValue(null);
                            disconnected.release();
                        }
                    }
                }).buildAsync();
        ListenableFuture<MediaController> future = connecting;
        future.addListener(() -> {
            connecting = null;
            try {
                MediaController connected = future.get();
                controller.setValue(connected);
                if (pending != null) {
                    PlaybackQueue queue = pending;
                    pending = null;
                    start(connected, queue);
                }
                while (!pendingAdditions.isEmpty()) append(connected, pendingAdditions.remove(0));
            } catch (Exception failure) {
                pending = null;
                pendingAdditions.clear();
                messages.setValue(new Event<>(context.getString(R.string.playback_unavailable)));
            }
        }, ContextCompat.getMainExecutor(context));
    }

    /** Replace the queue only on an explicit track tap, keeping the latest tap while connecting.
     * SAF resolution is deferred until the player opens each track rather than scanning the queue.
     */
    public void play(PlaybackQueue queue) {
        MediaController player = controller.getValue();
        if (player == null) {
            pending = queue;
            connect();
        } else start(player, queue);
    }

    /** Append a track after the current queue without replacing or interrupting its playback.
     * If no queue exists, start the requested track so the new item is reachable immediately.
     */
    public boolean addToQueue(PlaybackQueue.Track track) {
        Uri root = new LibraryPreferences(context).getLibraryRoot();
        if (root == null) {
            messages.setValue(new Event<>(context.getString(R.string.playback_unavailable)));
            return false;
        }
        QueueAddition addition = new QueueAddition(track, root);
        MediaController player = controller.getValue();
        if (player == null) {
            pendingAdditions.add(addition);
            connect();
        } else append(player, addition);
        return true;
    }

    /** Remove every queued occurrence of a deleted library track, including the playing one.
     * Media3 advances to the following item when the current item is removed.
     */
    public void removeFromQueue(String root, String path) {
        MediaController player = controller.getValue();
        if (player == null) return;
        for (int index = player.getMediaItemCount() - 1; index >= 0; index--) {
            MediaItem item = player.getMediaItemAt(index);
            if (path.equals(path(item)) && root.equals(root(item))) player.removeMediaItem(index);
        }
    }

    private void start(MediaController player, PlaybackQueue queue) {
        Uri root = new LibraryPreferences(context).getLibraryRoot();
        if (root == null && !queue.tracks().stream().allMatch(PlaybackQueue.Track::isOnline)) {
            messages.setValue(new Event<>(context.getString(R.string.playback_unavailable)));
            return;
        }
        ArrayList<MediaItem> items = new ArrayList<>();
        String queueIdentity = UUID.randomUUID().toString();
        for (int index = 0; index < queue.tracks().size(); index++) {
            items.add(createMediaItem(queue.tracks().get(index), root, queueIdentity + ":" + index));
        }
        player.setMediaItems(items, queue.selectedIndex(), 0);
        player.prepare();
        player.play();
    }

    private void append(MediaController player, QueueAddition addition) {
        int index = player.getMediaItemCount();
        boolean start = index == 0 || player.getPlaybackState() == Player.STATE_ENDED;
        player.addMediaItem(createMediaItem(addition.track(), addition.root(),
                "queued:" + UUID.randomUUID()));
        if (start) {
            player.seekToDefaultPosition(index);
            player.prepare();
            player.play();
        }
    }

    /** Describe a queued song to the player. An online song carries its watch URL and artwork address and has no
     * library path or root, so library actions never apply to it.
     */
    private static MediaItem createMediaItem(PlaybackQueue.Track track, Uri root, String id) {
        if (track.isOnline()) return createOnlineItem(track, id);
        Bundle extras = new Bundle();
        extras.putString(EXTRA_PATH, track.path());
        extras.putString(EXTRA_ROOT, root.toString());
        Uri uri = new Uri.Builder().scheme("audiopile").authority("local")
                .appendPath(track.path()).appendQueryParameter("root", root.toString()).build();
        return new MediaItem.Builder().setMediaId(id).setUri(uri)
                .setMediaMetadata(new MediaMetadata.Builder().setTitle(track.title())
                        .setArtist(track.artist()).setExtras(extras).build()).build();
    }

    private static MediaItem createOnlineItem(PlaybackQueue.Track track, String id) {
        String url = YouTubeLinks.canonicalVideo(track.onlineUrl());
        String songId = url.substring(url.length() - 11);
        Bundle extras = new Bundle();
        extras.putString(EXTRA_ONLINE_URL, url);
        Uri uri = new Uri.Builder().scheme("audiopile").authority(ONLINE_AUTHORITY).appendPath(songId).build();
        return new MediaItem.Builder().setMediaId(id).setUri(uri)
                .setMediaMetadata(new MediaMetadata.Builder().setTitle(track.title()).setArtist(track.artist())
                        .setArtworkUri(Uri.parse(YouTubeLinks.coverArt(songId))).setExtras(extras).build()).build();
    }

    /** Return the watch URL of an online song's player address, or null when the address is a library file. */
    static String onlineUrl(Uri uri) {
        if (!"audiopile".equals(uri.getScheme()) || !ONLINE_AUTHORITY.equals(uri.getAuthority())) return null;
        return YouTubeLinks.canonicalVideo("https://www.youtube.com/watch?v=" + uri.getLastPathSegment());
    }

    /** Return the watch URL when the queued item is an online song, otherwise an empty text. */
    public static String onlineUrl(MediaItem item) {
        Bundle extras = item == null ? null : item.mediaMetadata.extras;
        return extras == null ? "" : extras.getString(EXTRA_ONLINE_URL, "");
    }

    /** Return the message that explains why the current item stopped: a file problem or a streaming problem. */
    public static int errorMessage(Player player) {
        return onlineUrl(player.getCurrentMediaItem()).isEmpty()
                ? R.string.playback_file_error : R.string.playback_stream_error;
    }

    /** Restart an ended or failed queue before playing; otherwise toggle the current pause state.
     * Both the mini-player and full player use the same restart behavior.
     */
    public static void toggle(Player player) {
        if (isPlayRequested(player)) {
            player.pause();
        } else {
            if (player.getPlaybackState() == Player.STATE_ENDED) player.seekToDefaultPosition();
            if (player.getPlaybackState() == Player.STATE_IDLE || player.getPlayerError() != null) player.prepare();
            player.play();
        }
    }

    public static boolean isPlayRequested(Player player) {
        return player != null && player.getPlayWhenReady()
                && player.getPlaybackState() != Player.STATE_ENDED && player.getPlayerError() == null;
    }

    public static String path(MediaItem item) {
        Bundle extras = item == null ? null : item.mediaMetadata.extras;
        return extras == null ? "" : extras.getString(EXTRA_PATH, "");
    }

    public static String root(MediaItem item) {
        Bundle extras = item == null ? null : item.mediaMetadata.extras;
        return extras == null ? "" : extras.getString(EXTRA_ROOT, "");
    }

    public static long duration(Player player) {
        long value = player.getDuration();
        return value == C.TIME_UNSET ? 0 : Math.max(0, value);
    }
}
