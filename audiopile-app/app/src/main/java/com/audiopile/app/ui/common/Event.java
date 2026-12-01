package com.audiopile.app.ui.common;

import androidx.annotation.Nullable;

/** Delivers a UI event at most once across configuration changes. */
public final class Event<T> {
    private final T content;
    private boolean handled;

    public Event(T content) {
        this.content = content;
    }

    @Nullable
    public T consume() {
        if (handled) {
            return null;
        }
        handled = true;
        return content;
    }
}
