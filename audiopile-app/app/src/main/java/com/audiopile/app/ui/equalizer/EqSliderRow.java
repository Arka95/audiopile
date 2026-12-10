package com.audiopile.app.ui.equalizer;

import android.view.LayoutInflater;
import android.view.ViewGroup;

import com.audiopile.app.databinding.ItemEqSliderBinding;
import com.google.android.material.slider.Slider;

import java.util.function.DoubleConsumer;
import java.util.function.DoubleFunction;
import java.util.function.DoubleUnaryOperator;

/**
 * One labelled equalizer slider with a live value readout.
 * Maps between a 0..1 slider position and the real parameter value so log and linear scales share one row type.
 */
final class EqSliderRow {
    private final ItemEqSliderBinding view;
    private final DoubleUnaryOperator toPosition;
    private final DoubleFunction<String> format;
    private boolean dragging;

    private EqSliderRow(ItemEqSliderBinding view, DoubleUnaryOperator toValue, DoubleUnaryOperator toPosition,
                        DoubleFunction<String> format, DoubleConsumer onUserChange) {
        this.view = view;
        this.toPosition = toPosition;
        this.format = format;
        view.slider.setLabelFormatter(position -> format.apply(toValue.applyAsDouble(position)));
        view.slider.addOnChangeListener((slider, position, fromUser) -> {
            double value = toValue.applyAsDouble(position);
            view.value.setText(format.apply(value));
            if (fromUser) onUserChange.accept(value);
        });
        view.slider.addOnSliderTouchListener(new Slider.OnSliderTouchListener() {
            @Override public void onStartTrackingTouch(Slider slider) { dragging = true; }
            @Override public void onStopTrackingTouch(Slider slider) { dragging = false; }
        });
    }

    /** Linear row from min to max. */
    static EqSliderRow linear(ViewGroup parent, String label, double min, double max,
                              DoubleFunction<String> format, DoubleConsumer onUserChange) {
        return create(parent, label, p -> min + p * (max - min), v -> (v - min) / (max - min), format, onUserChange);
    }

    /** Logarithmic row from min to max, used for frequency and Q. */
    static EqSliderRow logarithmic(ViewGroup parent, String label, double min, double max,
                                   DoubleFunction<String> format, DoubleConsumer onUserChange) {
        double ratio = Math.log(max / min);
        return create(parent, label, p -> min * Math.exp(p * ratio), v -> Math.log(v / min) / ratio, format,
                onUserChange);
    }

    private static EqSliderRow create(ViewGroup parent, String label, DoubleUnaryOperator toValue,
                                      DoubleUnaryOperator toPosition, DoubleFunction<String> format,
                                      DoubleConsumer onUserChange) {
        ItemEqSliderBinding view = ItemEqSliderBinding.inflate(LayoutInflater.from(parent.getContext()), parent, true);
        view.label.setText(label);
        view.slider.setContentDescription(label);
        return new EqSliderRow(view, toValue, toPosition, format, onUserChange);
    }

    /** Show a value without notifying the edit callback; skipped while the user is dragging. */
    void show(double value) {
        if (dragging) return;
        float position = (float) Math.max(0, Math.min(1, toPosition.applyAsDouble(value)));
        if (Math.abs(view.slider.getValue() - position) > 1e-4) view.slider.setValue(position);
        view.value.setText(format.apply(value));
    }

    void setEnabled(boolean enabled) {
        view.slider.setEnabled(enabled);
        view.getRoot().setAlpha(enabled ? 1f : 0.45f);
    }
}
