package com.audiopile.app.playback;

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;
import androidx.media3.common.Player;
import androidx.media3.session.MediaController;

import java.util.function.Consumer;

/** Delivers player changes and position ticks only while its owning screen is started. */
public final class PlaybackObserver implements DefaultLifecycleObserver, Player.Listener {
    private final PlaybackConnection connection;
    private final Consumer<Player> render;
    private final Handler main = new Handler(Looper.getMainLooper());
    private MediaController player;
    private boolean started;
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            render.accept(player);
            if (started) main.postDelayed(this, 500);
        }
    };

    public PlaybackObserver(LifecycleOwner owner, PlaybackConnection connection, Consumer<Player> render) {
        this.connection = connection;
        this.render = render;
        connection.controller().observe(owner, this::attach);
        owner.getLifecycle().addObserver(this);
    }

    /** Subscribe to the shared session without taking ownership of its lifetime.
     * Hidden screens detach listeners and timers while service playback continues.
     */
    @Override public void onStart(@NonNull LifecycleOwner owner) {
        started = true;
        attach(connection.controller().getValue());
        connection.connect();
        main.post(tick);
    }

    @Override public void onStop(@NonNull LifecycleOwner owner) {
        started = false;
        main.removeCallbacks(tick);
        attach(null);
    }

    private void attach(MediaController next) {
        if (player != null) player.removeListener(this);
        player = started ? next : null;
        if (player != null) player.addListener(this);
        render.accept(player);
    }

    @Override public void onEvents(@NonNull Player player, @NonNull Player.Events events) {
        render.accept(player);
    }
}
