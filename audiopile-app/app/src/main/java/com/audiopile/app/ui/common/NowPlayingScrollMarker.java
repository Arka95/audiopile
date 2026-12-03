package com.audiopile.app.ui.common;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.Nullable;

import com.audiopile.app.R;

/** Draws a green pointer beside a scrollable list at the playing song's relative position.
 * Tapping the pointer runs the jump callback so the list can scroll to that song.
 */
public final class NowPlayingScrollMarker extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path pointer = new Path();
    private final float density = getResources().getDisplayMetrics().density;
    private int index = -1;
    private int count;
    private Runnable onJump;

    public NowPlayingScrollMarker(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        paint.setColor(context.getColor(R.color.audiopile_primary));
        setContentDescription(context.getString(R.string.jump_to_now_playing));
    }

    public void setOnJump(Runnable onJump) { this.onJump = onJump; }

    /** Run the same jump as tapping the marker. */
    public void focusNowPlayingSong() {
        if (onJump != null) onJump.run();
    }

    /** Place the pointer for row index out of count rows; a negative index hides it. */
    public void setPosition(int index, int count) {
        if (this.index == index && this.count == count) return;
        this.index = index;
        this.count = count;
        setVisibility(index >= 0 && count > 0 ? VISIBLE : INVISIBLE);
        invalidate();
    }

    private float markerY() {
        float top = getPaddingTop();
        float span = getHeight() - top - getPaddingBottom();
        return top + span * (index + 0.5f) / count;
    }

    @Override protected void onDraw(Canvas canvas) {
        if (index < 0 || count <= 0) return;
        float y = markerY();
        float half = 7 * density;
        float right = getWidth();
        float left = right - 10 * density;
        pointer.reset();
        pointer.moveTo(left, y);
        pointer.lineTo(right, y - half);
        pointer.lineTo(right, y + half);
        pointer.close();
        canvas.drawPath(pointer, paint);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (index < 0 || Math.abs(event.getY() - markerY()) > 24 * density) return false;
        if (event.getAction() == MotionEvent.ACTION_UP) {
            performClick();
            if (onJump != null) onJump.run();
        }
        return true;
    }

    @Override public boolean performClick() {
        return super.performClick();
    }
}
