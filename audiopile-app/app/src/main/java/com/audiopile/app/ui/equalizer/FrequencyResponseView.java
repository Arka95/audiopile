package com.audiopile.app.ui.equalizer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;

import com.audiopile.app.R;
import com.audiopile.app.audio.eq.EqBand;
import com.audiopile.app.audio.eq.EqFilterPlan;
import com.audiopile.app.audio.eq.EqSettings;

/**
 * Interactive frequency-response graph: log-frequency grid, combined EQ curve and draggable band nodes.
 * Tapping a node selects its band. Dragging it horizontally changes frequency and vertically changes gain.
 */
public final class FrequencyResponseView extends View {
    /** Receives node selection and drag edits from the graph. */
    public interface IListener {
        void onBandSelected(int index);
        void onBandDragged(int index, double frequencyHz, double gainDb);
    }

    static final double MIN_HZ = 20, MAX_HZ = 20_000;
    private static final double RANGE_DB = 18;
    private static final double PREVIEW_SAMPLE_RATE = 48_000;
    private static final int CURVE_POINTS = 240;
    private static final double[] GRID_HZ = {50, 100, 200, 500, 1000, 2000, 5000, 10_000};
    private static final double[] GRID_DB = {-12, -6, 6, 12};

    private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint zero = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint curve = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint node = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path curvePath = new Path(), fillPath = new Path();
    private final float nodeRadius = dp(7), touchSlop = dp(28);
    private final double[] responseDb = new double[CURVE_POINTS];
    private EqSettings settings;
    private int selected = -1, dragging = -1;
    private IListener listener;

    public FrequencyResponseView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        int accent = context.getColor(R.color.player_accent);
        grid.setColor(context.getColor(R.color.player_track));
        grid.setStrokeWidth(dp(1));
        zero.setColor(context.getColor(R.color.player_secondary));
        zero.setStrokeWidth(dp(1));
        label.setColor(context.getColor(R.color.player_secondary));
        label.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10,
                getResources().getDisplayMetrics()));
        curve.setColor(accent);
        curve.setStyle(Paint.Style.STROKE);
        curve.setStrokeWidth(dp(2.5f));
        fill.setColor((accent & 0x00FFFFFF) | 0x33000000);
        node.setColor(context.getColor(R.color.player_foreground));
        ring.setColor(accent);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(dp(2));
        ViewCompat.addAccessibilityAction(this, context.getString(R.string.eq_next_band),
                (view, arguments) -> selectNextBand());
    }

    /** Select the following band, wrapping at the end, for screen reader users who cannot tap a point. */
    private boolean selectNextBand() {
        if (listener == null || settings == null || settings.bands().isEmpty()) return false;
        listener.onBandSelected((selected + 1) % settings.bands().size());
        return true;
    }

    public void setListener(IListener value) { listener = value; }

    /** Show new settings and highlight the selected band; recomputes the curve once per call. */
    public void render(EqSettings value, int selectedIndex) {
        settings = value;
        selected = selectedIndex;
        EqFilterPlan plan = EqFilterPlan.build(value, PREVIEW_SAMPLE_RATE);
        for (int i = 0; i < CURVE_POINTS; i++) {
            responseDb[i] = plan.responseDb(frequencyAt(i / (double) (CURVE_POINTS - 1)), PREVIEW_SAMPLE_RATE);
        }
        curve.setAlpha(value.enabled() ? 255 : 110);
        setContentDescription(selected < 0 ? getContext().getString(R.string.eq_curve_description, value.bands().size())
                : getContext().getString(R.string.eq_curve_description_selected, value.bands().size(),
                        EqualizerActivity.hertz(value.bands().get(selected).frequencyHz())));
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (settings == null) return;
        drawGrid(canvas);
        curvePath.reset();
        fillPath.reset();
        float zeroY = yFor(0);
        fillPath.moveTo(0, zeroY);
        for (int i = 0; i < CURVE_POINTS; i++) {
            float x = getWidth() * i / (float) (CURVE_POINTS - 1), y = yFor(responseDb[i]);
            if (i == 0) curvePath.moveTo(x, y); else curvePath.lineTo(x, y);
            fillPath.lineTo(x, y);
        }
        fillPath.lineTo(getWidth(), zeroY);
        fillPath.close();
        canvas.drawPath(fillPath, fill);
        canvas.drawPath(curvePath, curve);
        for (int i = 0; i < settings.bands().size(); i++) drawNode(canvas, i);
    }

    private void drawGrid(Canvas canvas) {
        for (double hz : GRID_HZ) {
            float x = xFor(hz);
            canvas.drawLine(x, 0, x, getHeight(), grid);
            canvas.drawText(hz >= 1000 ? (int) (hz / 1000) + "k" : String.valueOf((int) hz), x + dp(2),
                    getHeight() - dp(3), label);
        }
        for (double db : GRID_DB) {
            float y = yFor(db);
            canvas.drawLine(0, y, getWidth(), y, grid);
            canvas.drawText((db > 0 ? "+" : "") + (int) db, dp(2), y - dp(2), label);
        }
        canvas.drawLine(0, yFor(0), getWidth(), yFor(0), zero);
    }

    private void drawNode(Canvas canvas, int index) {
        EqBand band = settings.bands().get(index);
        float x = xFor(band.frequencyHz()), y = yFor(band.type().usesGain() ? band.gainDb() : 0);
        node.setAlpha(band.enabled() ? 255 : 90);
        canvas.drawCircle(x, y, index == selected ? nodeRadius * 1.3f : nodeRadius, node);
        if (index == selected) canvas.drawCircle(x, y, nodeRadius * 2, ring);
    }

    /** Grab the nearest node on touch-down and translate drags to frequency/gain edits. */
    @Override public boolean onTouchEvent(MotionEvent event) {
        if (settings == null || listener == null) return false;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                dragging = nearestNode(event.getX(), event.getY());
                if (dragging < 0) return false;
                getParent().requestDisallowInterceptTouchEvent(true);
                listener.onBandSelected(dragging);
                return true;
            }
            case MotionEvent.ACTION_MOVE -> {
                if (dragging < 0 || dragging >= settings.bands().size()) return false;
                double frequency = frequencyAt(Math.max(0, Math.min(1, event.getX() / getWidth())));
                double gain = Math.round(dbAt(event.getY()) * 10) / 10.0;
                listener.onBandDragged(dragging, frequency, gain);
                return true;
            }
            case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging >= 0 && event.getActionMasked() == MotionEvent.ACTION_UP) performClick();
                dragging = -1;
                return true;
            }
            default -> { return dragging >= 0; }
        }
    }

    @Override public boolean performClick() {
        return super.performClick();
    }

    /**
     * Find the closest node within reach of a touch. The selected node wins when nodes overlap,
     * so a band added on top of another can be dragged away from it.
     */
    private int nearestNode(float x, float y) {
        int best = -1;
        double bestDistance = touchSlop;
        for (int i = 0; i < settings.bands().size(); i++) {
            EqBand band = settings.bands().get(i);
            double distance = Math.hypot(x - xFor(band.frequencyHz()),
                    y - yFor(band.type().usesGain() ? band.gainDb() : 0));
            if (i == selected) distance -= nodeRadius / 2;
            if (distance < bestDistance) {
                bestDistance = distance;
                best = i;
            }
        }
        return best;
    }

    static double frequencyAt(double fraction) {
        return MIN_HZ * Math.pow(MAX_HZ / MIN_HZ, fraction);
    }

    static double fractionOf(double frequencyHz) {
        return Math.log(frequencyHz / MIN_HZ) / Math.log(MAX_HZ / MIN_HZ);
    }

    private float xFor(double frequencyHz) {
        return (float) (fractionOf(Math.max(MIN_HZ, Math.min(MAX_HZ, frequencyHz))) * getWidth());
    }

    private float yFor(double db) {
        double clamped = Math.max(-RANGE_DB, Math.min(RANGE_DB, db));
        return (float) ((RANGE_DB - clamped) / (2 * RANGE_DB) * getHeight());
    }

    private double dbAt(float y) {
        return Math.max(-RANGE_DB, Math.min(RANGE_DB, RANGE_DB - y / getHeight() * 2 * RANGE_DB));
    }

    private float dp(float value) {
        return value * getResources().getDisplayMetrics().density;
    }
}
