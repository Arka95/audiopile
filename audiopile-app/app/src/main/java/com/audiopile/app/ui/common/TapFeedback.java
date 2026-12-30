package com.audiopile.app.ui.common;

import android.content.Context;
import android.os.Build;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.view.HapticFeedbackConstants;
import android.view.View;

/** Consistent vibration feedback for taps, gestures, drags and swipes across the app.
 * Uses the vibrator service so feedback is felt even when Android's subtle touch feedback is off.
 */
public final class TapFeedback {
    private enum Kind {
        CLICK(Build.VERSION.SDK_INT >= 29 ? VibrationEffect.EFFECT_CLICK : 0, 20, HapticFeedbackConstants.VIRTUAL_KEY),
        TICK(Build.VERSION.SDK_INT >= 29 ? VibrationEffect.EFFECT_TICK : 0, 8, HapticFeedbackConstants.CLOCK_TICK),
        HEAVY(Build.VERSION.SDK_INT >= 29 ? VibrationEffect.EFFECT_HEAVY_CLICK : 0, 35, HapticFeedbackConstants.LONG_PRESS),
        REJECT(Build.VERSION.SDK_INT >= 29 ? VibrationEffect.EFFECT_DOUBLE_CLICK : 0, 30, HapticFeedbackConstants.LONG_PRESS);

        final int predefined;
        final long fallbackMillis;
        final int viewConstant;

        Kind(int predefined, long fallbackMillis, int viewConstant) {
            this.predefined = predefined;
            this.fallbackMillis = fallbackMillis;
            this.viewConstant = viewConstant;
        }
    }

    private TapFeedback() {}

    /** Firm click for taps that start or toggle playback, skip tracks or select queue entries. */
    public static void click(View view) { vibrate(view, Kind.CLICK); }

    /** Light tick for continuous gestures: drag reorder steps, volume steps and swipe thresholds. */
    public static void tick(View view) { vibrate(view, Kind.TICK); }

    /** Heavy click for long-press drag pickup and completed swipe actions such as remove or retry. */
    public static void heavy(View view) { vibrate(view, Kind.HEAVY); }

    /** Double click when a gesture is recognised but cannot be applied, such as swiping past the queue end. */
    public static void reject(View view) { vibrate(view, Kind.REJECT); }

    /** Play a predefined effect, falling back to a one-shot pulse or view haptics when unavailable. */
    private static void vibrate(View view, Kind kind) {
        if (view == null) return;
        Vibrator vibrator = vibrator(view.getContext());
        if (vibrator == null || !vibrator.hasVibrator()) {
            view.performHapticFeedback(kind.viewConstant);
            return;
        }
        try {
            vibrator.vibrate(Build.VERSION.SDK_INT >= 29
                    ? VibrationEffect.createPredefined(kind.predefined)
                    : VibrationEffect.createOneShot(kind.fallbackMillis, VibrationEffect.DEFAULT_AMPLITUDE));
        } catch (RuntimeException unavailable) {
            view.performHapticFeedback(kind.viewConstant);
        }
    }

    private static Vibrator vibrator(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            VibratorManager manager = context.getSystemService(VibratorManager.class);
            return manager == null ? null : manager.getDefaultVibrator();
        }
        return context.getSystemService(Vibrator.class);
    }
}
