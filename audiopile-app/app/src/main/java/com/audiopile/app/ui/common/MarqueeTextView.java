package com.audiopile.app.ui.common;

import android.content.Context;
import android.text.TextUtils;
import android.util.AttributeSet;

import androidx.appcompat.widget.AppCompatTextView;

/** Displays single-line names with native horizontal scrolling while their view is visible. */
public final class MarqueeTextView extends AppCompatTextView {
    private boolean visibleForMarquee;

    /** Configure native marquee without taking input focus away from lists or search.
     * Text that fits its available width remains stationary.
     */
    public MarqueeTextView(Context context, AttributeSet attributes) {
        super(context, attributes);
        setSingleLine(true);
        setEllipsize(TextUtils.TruncateAt.MARQUEE);
        setMarqueeRepeatLimit(-1);
    }

    /** Start visible titles and stop hidden or detached titles through Android's visibility lifecycle.
     * Selection enables marquee without intercepting clicks, holds or drag gestures.
     */
    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        visibleForMarquee = visible;
        super.setSelected(visible);
    }

    /** Keep marquee eligibility independent of a parent row's playing/selection state.
     * Hidden titles remain stopped even when a parent propagates selection.
     */
    @Override public void setSelected(boolean selected) {
        super.setSelected(visibleForMarquee);
    }
}
