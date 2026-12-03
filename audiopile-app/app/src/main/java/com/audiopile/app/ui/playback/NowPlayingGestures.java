package com.audiopile.app.ui.playback;

import android.media.AudioManager;
import android.os.Build;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import com.audiopile.app.playback.PlaybackGesture;

/** Binds artwork-only playback gestures without intercepting seek bars or transport controls. */
final class NowPlayingGestures implements View.OnTouchListener {
    interface Actions {
        void transport(PlaybackGesture.Transport transport);
    }

    private final AudioManager audio;
    private final Actions actions;
    private PlaybackGesture gesture;
    private int lastVolume;

    NowPlayingGestures(View artwork, Actions actions) {
        audio = artwork.getContext().getSystemService(AudioManager.class);
        this.actions = actions;
        artwork.setOnTouchListener(this);
    }

    /** Lock each drag to transport or volume and use the real media-stream volume bounds.
     * Cancellation or additional fingers end the gesture without skipping a song.
     */
    @Override public boolean onTouch(View view, MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                if (audio == null) return false;
                int minimum = Build.VERSION.SDK_INT >= 28 ? audio.getStreamMinVolume(AudioManager.STREAM_MUSIC) : 0;
                lastVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
                var visible = new android.graphics.Rect();
                view.getGlobalVisibleRect(visible);
                gesture = new PlaybackGesture(event.getX(), event.getY(),
                        new PlaybackGesture.Geometry(Math.min(view.getHeight(), visible.height()),
                                ViewConfiguration.get(view.getContext()).getScaledTouchSlop() * 2f,
                                Math.max(48 * view.getResources().getDisplayMetrics().density, view.getWidth() * .2f)),
                        new PlaybackGesture.Volume(lastVolume, minimum, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)));
                view.getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            }
            case MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                if (gesture == null) return true;
                int volume = gesture.volumeAt(event.getX(), event.getY());
                if (volume >= 0) setVolume(volume);
                if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                    actions.transport(gesture.release(event.getX(), event.getY()));
                    if (gesture.isTap()) view.performClick();
                    finish(view);
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                finish(view);
                return true;
            }
            default -> { return true; }
        }
    }

    /** Apply a media-stream volume step and let Android show its standard volume panel. */
    private void setVolume(int volume) {
        if (volume == lastVolume || audio.isVolumeFixed()) return;
        try {
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, volume, AudioManager.FLAG_SHOW_UI);
        } catch (SecurityException ignored) {
            // Restricted devices may deny changing the stream; keep the effective level.
        }
        lastVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
    }

    private void finish(View view) {
        gesture = null;
        view.getParent().requestDisallowInterceptTouchEvent(false);
    }
}
