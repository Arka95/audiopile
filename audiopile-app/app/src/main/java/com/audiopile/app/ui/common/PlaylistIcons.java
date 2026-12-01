package com.audiopile.app.ui.common;

import androidx.annotation.DrawableRes;
import androidx.annotation.StringRes;

import com.audiopile.app.R;
import com.audiopile.app.importing.PlaylistType;

/** Maps persisted provider types to the same circular badges in playlist lists and headers. */
public final class PlaylistIcons {
    private PlaylistIcons() {}

    @DrawableRes public static int drawable(PlaylistType type) {
        return switch (type) {
            case APPLE -> R.drawable.ic_provider_apple_music;
            case AMAZON -> R.drawable.ic_provider_amazon_music;
            case SPOTIFY -> R.drawable.ic_provider_spotify;
            case YOUTUBE -> R.drawable.ic_provider_youtube_music;
            case UNKNOWN -> R.drawable.ic_folder;
        };
    }

    @StringRes public static int label(PlaylistType type) {
        return switch (type) {
            case APPLE -> R.string.provider_apple_music;
            case AMAZON -> R.string.provider_amazon_music;
            case SPOTIFY -> R.string.provider_spotify;
            case YOUTUBE -> R.string.provider_youtube_music;
            case UNKNOWN -> R.string.provider_unknown;
        };
    }
}
