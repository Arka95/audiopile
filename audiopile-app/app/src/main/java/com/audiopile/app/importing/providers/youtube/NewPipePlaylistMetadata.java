package com.audiopile.app.importing.providers.youtube;

import com.audiopile.app.importing.ImportFailure;
import com.audiopile.app.importing.Playlist;
import com.audiopile.app.importing.RemotePlaylist;
import com.audiopile.app.importing.RemoteTrack;

import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.extractor.Image;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Converts NewPipe playlist occurrences to stable Audiopile metadata without media execution. */
final class NewPipePlaylistMetadata {
    private NewPipePlaylistMetadata() {}

    /** Preserve available occurrences and native ID case while retaining explicit source totals.
     * Missing pages and unavailable entries produce a partial snapshot instead of invented completeness.
     */
    static RemotePlaylist adapt(Playlist source, String title, long count,
            List<StreamInfoItem> entries, boolean allPages) throws ImportFailure {
        if (title == null || title.isBlank() || count < -1 || count > Integer.MAX_VALUE) {
            throw ImportFailure.sourceUnavailable("The YouTube playlist metadata is incomplete.");
        }
        List<RemoteTrack> tracks = new ArrayList<>();
        for (int index = 0; index < entries.size(); index++) {
            StreamInfoItem item = entries.get(index);
            if (item == null || item.getName() == null || item.getName().isBlank()
                    || Set.of("[private video]", "[deleted video]").contains(item.getName().toLowerCase(Locale.ROOT))) {
                continue;
            }
            try {
                String url = YouTubeLinks.canonicalVideo(item.getUrl());
                String id = url.substring(url.lastIndexOf('=') + 1);
                tracks.add(new RemoteTrack(YouTubeLinks.songId(id), item.getName(), item.getUploaderName(), "",
                        index + 1, item.getDuration(), url, thumbnail(item.getThumbnails()), ""));
            } catch (IllegalArgumentException unavailable) {
                // Unsupported/non-video entries never reach the shared download action.
            }

        }
        if (count >= 0 && count < entries.size()) {
            throw ImportFailure.sourceUnavailable("The YouTube playlist count is inconsistent.");
        }
        return new RemotePlaylist(source, title, tracks, allPages && count >= 0 && count == tracks.size(), (int) count);
    }

    /** Choose a mobile-sized native video thumbnail when no album artwork is exposed.
     * Prefer the smallest source meeting the output width, with larger-than-source upscaling last.
     */
    static String thumbnail(List<Image> images) {
        return images.stream().min(java.util.Comparator.comparingInt(image ->
                image.getWidth() >= 256 ? image.getWidth() : 1_000_000 - Math.max(0, image.getWidth())))
                .map(Image::getUrl).orElse("");
    }
}
