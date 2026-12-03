package com.audiopile.app.audio.eq;

/**
 * Audio output categories that each keep their own equalizer profile.
 * {@link #ALL} is used when per-output profiles are turned off.
 */
public enum OutputRoute {
    SPEAKER, WIRED, BLUETOOTH, USB, ALL
}
