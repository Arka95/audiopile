package com.audiopile.app.ui.playback;

import android.content.Context;
import android.util.AttributeSet;

import androidx.appcompat.widget.AppCompatImageView;

/** Keeps the expanded cover square regardless of embedded artwork dimensions. */
public final class SquareArtworkView extends AppCompatImageView {
    public SquareArtworkView(Context context, AttributeSet attributes) {
        super(context, attributes);
    }

    /** Use the available content width for both cover dimensions.
     * The surrounding scroll view handles short screens and enlarged text.
     */
    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        super.onMeasure(widthSpec, heightSpec);
        setMeasuredDimension(getMeasuredWidth(), getMeasuredWidth());
    }
}
