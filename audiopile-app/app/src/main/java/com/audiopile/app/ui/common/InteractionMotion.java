package com.audiopile.app.ui.common;

import android.view.View;
import android.view.animation.AnimationUtils;

import com.audiopile.app.R;

/** Shares drag lift and cleanup while leaving gesture translation to Android's gesture handlers. */
public final class InteractionMotion {
    private InteractionMotion() {}

    /** Lift or settle a dragged row using the same timing as the shared press animation.
     * Ending the pressed state prevents a long press from leaving the row visually compressed.
     */
    public static void drag(View view, boolean lifted) {
        view.setPressed(false);
        if (view.getStateListAnimator() != null) view.getStateListAnimator().jumpToCurrentState();
        view.animate().translationZ(lifted
                        ? view.getResources().getDimension(R.dimen.interaction_drag_lift) : 0f)
                .setDuration(view.getResources().getInteger(R.integer.interaction_motion_duration))
                .setInterpolator(AnimationUtils.loadInterpolator(
                        view.getContext(), android.R.interpolator.fast_out_slow_in)).start();
    }

    /** Restore recycled or cancelled drag rows before another item takes over the view.
     * Only feedback-owned properties are reset; gesture translation remains untouched.
     */
    public static void reset(View view) {
        view.animate().cancel();
        view.setPressed(false);
        if (view.getStateListAnimator() != null) view.getStateListAnimator().jumpToCurrentState();
        view.setTranslationZ(0f);
        view.setHovered(false);
        view.setScaleX(1f);
        view.setScaleY(1f);
    }
}
