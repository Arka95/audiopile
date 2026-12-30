package com.audiopile.app.ui.playback;

import android.media.AudioManager;
import android.os.Build;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;

import com.audiopile.app.playback.PlaybackGesture;
import com.audiopile.app.ui.common.TapFeedback;

/** Binds cover art-only playback gestures without intercepting seek bars or transport controls.
 * The cover art follows horizontal drags, slides out/in on a track change and springs back otherwise,
 * with vibration on threshold crossings, volume steps, skips and rejected skips.
 */
final class NowPlayingGestures implements View.OnTouchListener {
    interface IActions {
        boolean canTransport(PlaybackGesture.Transport transport);
        void transport(PlaybackGesture.Transport transport);
    }

    private static final float DRAG_FOLLOW = .6f;
    private static final long OUT_MILLIS = 140;
    private static final long IN_MILLIS = 260;
    private static final long SPRING_MILLIS = 220;

    private final AudioManager audio;
    private final IActions actions;
    private PlaybackGesture gesture;
    private int lastVolume;
    private boolean armed;

    NowPlayingGestures(View coverArt, IActions actions) {
        audio = coverArt.getContext().getSystemService(AudioManager.class);
        this.actions = actions;
        coverArt.setOnTouchListener(this);
    }

    /** Lock each drag to transport or volume and use the real media-stream volume bounds.
     * Cancellation or additional fingers end the gesture without skipping a track.
     */
    @Override public boolean onTouch(View view, MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                if (audio == null) return false;
                view.animate().cancel();
                view.setTranslationX(0f);
                view.setAlpha(1f);
                int minimum = Build.VERSION.SDK_INT >= 28 ? audio.getStreamMinVolume(AudioManager.STREAM_MUSIC) : 0;
                lastVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
                var visible = new android.graphics.Rect();
                view.getGlobalVisibleRect(visible);
                gesture = new PlaybackGesture(event.getX(), event.getY(),
                        new PlaybackGesture.Geometry(Math.min(view.getHeight(), visible.height()),
                                ViewConfiguration.get(view.getContext()).getScaledTouchSlop() * 2f,
                                Math.max(48 * view.getResources().getDisplayMetrics().density, view.getWidth() * .2f)),
                        new PlaybackGesture.Volume(lastVolume, minimum, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)));
                armed = false;
                view.getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            }
            case MotionEvent.ACTION_MOVE -> {
                if (gesture == null) return true;
                track(view, event.getX(), event.getY());
                return true;
            }
            case MotionEvent.ACTION_UP -> {
                if (gesture == null) return true;
                track(view, event.getX(), event.getY());
                float offset = gesture.horizontalOffset(event.getX(), event.getY());
                var transport = gesture.release(event.getX(), event.getY());
                boolean tap = gesture.isTap();
                finish(view);
                if (transport != PlaybackGesture.Transport.NONE) skip(view, transport, offset);
                else if (tap) view.performClick();
                else springBack(view);
                return true;
            }
            case MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                finish(view);
                springBack(view);
                return true;
            }
            default -> { return true; }
        }
    }

    /** Follow the finger horizontally and tick when the skip threshold is crossed either way. */
    private void track(View view, float x, float y) {
        int volume = gesture.volumeAt(x, y);
        if (volume >= 0) setVolume(view, volume);
        float offset = gesture.horizontalOffset(x, y);
        view.setTranslationX(offset * DRAG_FOLLOW);
        view.setAlpha(1f - Math.min(.35f, Math.abs(offset) / Math.max(1, view.getWidth())));
        boolean past = gesture.pastSwipeThreshold(x, y);
        if (past != armed) {
            armed = past;
            TapFeedback.tick(view);
        }
    }

    /** Slide the cover art off in the drag direction, change track, then slide the new cover in. */
    private void skip(View view, PlaybackGesture.Transport transport, float offset) {
        if (!actions.canTransport(transport)) {
            TapFeedback.reject(view);
            springBack(view);
            return;
        }
        TapFeedback.click(view);
        actions.transport(transport);
        float direction = Math.signum(offset == 0 ? 1 : offset);
        float width = Math.max(1, view.getWidth());
        view.animate().translationX(direction * width).alpha(0f).setDuration(OUT_MILLIS)
                .setInterpolator(new AccelerateInterpolator())
                .withEndAction(() -> {
                    view.setTranslationX(-direction * width * .35f);
                    view.animate().translationX(0f).alpha(1f).setDuration(IN_MILLIS)
                            .setInterpolator(new DecelerateInterpolator(1.6f)).withEndAction(null).start();
                }).start();
    }

    private void springBack(View view) {
        view.animate().translationX(0f).alpha(1f).setDuration(SPRING_MILLIS)
                .setInterpolator(new OvershootInterpolator(1.2f)).withEndAction(null).start();
    }

    /** Apply a media-stream volume step with a tick and let Android show its standard volume panel. */
    private void setVolume(View view, int volume) {
        if (volume == lastVolume || audio.isVolumeFixed()) return;
        try {
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, volume, AudioManager.FLAG_SHOW_UI);
        } catch (SecurityException ignored) {
            // Restricted devices may deny changing the stream; keep the effective level.
        }
        int applied = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
        if (applied != lastVolume) TapFeedback.tick(view);
        lastVolume = applied;
    }

    private void finish(View view) {
        gesture = null;
        armed = false;
        view.getParent().requestDisallowInterceptTouchEvent(false);
    }
}
