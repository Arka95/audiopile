package com.audiopile.app.ui.common;

import androidx.annotation.Nullable;

public final class UiState<T> {
    public enum Status { IDLE, LOADING, SUCCESS, ERROR }

    private final Status status;
    private final T data;
    private final String message;

    private UiState(Status status, @Nullable T data, @Nullable String message) {
        this.status = status;
        this.data = data;
        this.message = message;
    }

    public static <T> UiState<T> idle() {
        return new UiState<>(Status.IDLE, null, null);
    }

    public static <T> UiState<T> loading(@Nullable T currentData) {
        return new UiState<>(Status.LOADING, currentData, null);
    }

    public static <T> UiState<T> success(T data) {
        return new UiState<>(Status.SUCCESS, data, null);
    }

    public static <T> UiState<T> error(@Nullable T currentData, String message) {
        return new UiState<>(Status.ERROR, currentData, message);
    }

    public Status getStatus() {
        return status;
    }

    @Nullable
    public T getData() {
        return data;
    }

    @Nullable
    public String getMessage() {
        return message;
    }
}
