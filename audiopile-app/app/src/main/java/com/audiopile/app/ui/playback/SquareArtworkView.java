package com.audiopile.app.ui.playback;

import android.content.Context;
import android.util.AttributeSet;

import androidx.appcompat.widget.AppCompatImageView;

/** Keeps the expanded cover square regardless of embedded artwork dimensions. */
public final class SquareArtworkView extends AppCompatImageView {
    /** Side scale giving 70% of the full-width cover area. */
    private static final double SIDE_SCALE = Math.sqrt(0.7);

    public SquareArtworkView(Context context, AttributeSet attributes) {
        super(context, attributes);
    }

    /** Use a centered square sized to 70% of the full-width cover area.
     * A bounded height caps the square so fixed landscape artwork never clips.
     */
    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        super.onMeasure(widthSpec, heightSpec);
        int side = (int) Math.round(getMeasuredWidth() * SIDE_SCALE);
        if (MeasureSpec.getMode(heightSpec) != MeasureSpec.UNSPECIFIED) {
            side = Math.min(side, MeasureSpec.getSize(heightSpec));
        }
        setMeasuredDimension(side, side);
    }
}
