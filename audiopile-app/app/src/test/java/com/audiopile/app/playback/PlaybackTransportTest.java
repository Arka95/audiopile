package com.audiopile.app.playback;

import androidx.media3.common.Player;

import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

/** Transport units use a recording Player fake without constructing Android or audio runtimes. */
public class PlaybackTransportTest {
    @Test public void activePlaybackPausesWithoutResettingTheSong() {
        List<String> commands = new ArrayList<>();
        PlaybackConnection.toggle(player(true, Player.STATE_READY, commands));
        assertEquals(List.of("pause"), commands);
    }

    @Test public void pausedPlaybackResumesWithoutPreparingAgain() {
        List<String> commands = new ArrayList<>();
        PlaybackConnection.toggle(player(false, Player.STATE_READY, commands));
        assertEquals(List.of("play"), commands);
    }

    @Test public void endedPlaybackRestartsAndIdlePlaybackPrepares() {
        List<String> commands = new ArrayList<>();
        PlaybackConnection.toggle(player(true, Player.STATE_ENDED, commands));
        assertEquals(List.of("seekToDefaultPosition", "play"), commands);
        commands.clear();
        PlaybackConnection.toggle(player(false, Player.STATE_IDLE, commands));
        assertEquals(List.of("prepare", "play"), commands);
    }

    private static Player player(boolean playWhenReady, int state, List<String> commands) {
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getPlayWhenReady" -> playWhenReady;
                    case "getPlaybackState" -> state;
                    case "getPlayerError" -> null;
                    case "pause", "play", "prepare", "seekToDefaultPosition" -> {
                        commands.add(method.getName());
                        yield null;
                    }
                    default -> throw new AssertionError("Unexpected player operation: " + method.getName());
                });
    }
}
