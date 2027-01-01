package com.audiopile.app.playback;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;

import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.ResolvingDataSource;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.session.MediaSession;
import androidx.media3.session.MediaSessionService;
import androidx.media3.session.MediaConstants;

import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.audio.eq.EqualizerAudioProcessor;
import com.audiopile.app.audio.eq.EqualizerController;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.data.storage.StorageException;
import com.audiopile.app.importing.providers.youtube.YouTubeRelatedTracks;
import com.audiopile.app.ui.playback.NowPlayingActivity;

import java.io.IOException;

/** Owns library and online audio, audio focus and the media session behind background/system controls. */
@OptIn(markerClass = UnstableApi.class)
public final class PlaybackService extends MediaSessionService {
    private MediaSession session;

    /** Create one audio player and let Media3 post the foreground media notification and system media controls.
     * Document paths resolve on the player's I/O thread only when each source is opened.
     */
    @Override public void onCreate() {
        super.onCreate();
        var application = (AudiopileApplication) getApplication();
        var files = new ResolvingDataSource.Factory(new DefaultDataSource.Factory(this), data -> {
            Uri uri = data.uri;
            if (!"audiopile".equals(uri.getScheme())) {
                throw new IOException("Only Audiopile library audio is supported.");
            }
            String root = uri.getQueryParameter("root");
            String path = uri.getLastPathSegment();
            if (path == null || root == null
                    || !root.equals(String.valueOf(new LibraryPreferences(this).getLibraryRoot()))) {
                throw new IOException("The playback library has changed.");
            }
            try {
                return data.withUri(application.getPlaylistRepository().resolveAudio(Uri.parse(root), path).audioUri());
            } catch (StorageException unavailable) {
                throw new IOException("The local audio file is unavailable.", unavailable);
            }
        });
        var network = new DefaultHttpDataSource.Factory().setUserAgent("Mozilla/5.0 (Android)");
        var links = new StreamLinks(new YouTubeRelatedTracks()::previewStream);
        DataSource.Factory sources = () -> new SongDataSource(
                files.createDataSource(), network.createDataSource(), links);
        ExoPlayer player = new ExoPlayer.Builder(this, equalizedRenderers(application.getEqualizer()))
                .setMediaSourceFactory(new DefaultMediaSourceFactory(sources))
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
                .setHandleAudioBecomingNoisy(true).build();
        player.setWakeMode(C.WAKE_MODE_LOCAL);
        player.addListener(new Player.Listener() {
            /** Keep Wi-Fi awake with the screen off only while the current song is read from the network. */
            @Override public void onMediaItemTransition(@Nullable MediaItem item, int reason) {
                player.setWakeMode(PlaybackConnection.onlineUrl(item).isEmpty()
                        ? C.WAKE_MODE_LOCAL : C.WAKE_MODE_NETWORK);
            }
        });
        PendingIntent openPlayer = PendingIntent.getActivity(this, 0,
                new Intent(this, NowPlayingActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Bundle controls = new Bundle();
        controls.putBoolean(MediaConstants.EXTRAS_KEY_SLOT_RESERVATION_SEEK_TO_PREV, true);
        controls.putBoolean(MediaConstants.EXTRAS_KEY_SLOT_RESERVATION_SEEK_TO_NEXT, true);
        session = new MediaSession.Builder(this, player).setSessionActivity(openPlayer)
                .setSessionExtras(controls).build();
    }

    /** Renderers whose audio sink runs the Audiopile equalizer chain before PCM reaches AudioTrack.
     * The processor reads the controller's active snapshot, so EQ edits apply without rebuilding the player.
     */
    private DefaultRenderersFactory equalizedRenderers(EqualizerController equalizer) {
        return new DefaultRenderersFactory(this) {
            @Override protected AudioSink buildAudioSink(Context context, boolean enableFloatOutput,
                                                         boolean enableAudioTrackPlaybackParams) {
                return new DefaultAudioSink.Builder(context)
                        .setEnableFloatOutput(enableFloatOutput)
                        .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                        .setAudioProcessors(new AudioProcessor[] {new EqualizerAudioProcessor(equalizer::active)})
                        .build();
            }
        };
    }

    @Nullable @Override public MediaSession onGetSession(MediaSession.ControllerInfo controller) {
        return controller.getUid() == android.os.Process.myUid() || controller.isTrusted() ? session : null;
    }

    @Override public void onTaskRemoved(@Nullable Intent intent) {
        if (!isPlaybackOngoing()) {
            releaseSession();
            stopSelf();
        }
    }

    /** Release owned audio and session resources when the playback service stops.
     * Navigation does not stop or recreate this service while audio is playing.
     */
    @Override public void onDestroy() {
        releaseSession();
        super.onDestroy();
    }

    private void releaseSession() {
        if (session != null) {
            session.getPlayer().release();
            session.release();
            session = null;
        }
    }
}
