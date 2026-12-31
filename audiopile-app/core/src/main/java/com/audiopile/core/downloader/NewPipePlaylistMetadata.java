package com.audiopile.core.downloader;

import com.audiopile.core.importing.ImportFailure;
import com.audiopile.core.importing.providers.youtube.YouTubeLinks;
import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.ProviderPlaylist;
import com.audiopile.core.model.ProviderTrack;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.schabi.newpipe.extractor.Image;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
/**
 * Converts NewPipe playlist occurrences to stable Audiopile Track metadata without media execution.
 * Responsible for filtering private, deleted and non-video entries, canonicalizing video URLs, validating the
 * reported count, and choosing the thumbnails used as CoverArt.
 */
final class NewPipePlaylistMetadata {
    /** Static-only utility; never instantiated. */
    private NewPipePlaylistMetadata() {}

    /** Preserve available occurrences and native ID case while retaining explicit source totals.
     * Missing pages and unavailable entries produce a partial snapshot instead of invented completeness.
     */
    static ProviderPlaylist adapt(PlaylistLink source, String title, long count,
            List<StreamInfoItem> entries, boolean allPages) throws ImportFailure {
        if (title == null || title.isBlank() || count < -1 || count > Integer.MAX_VALUE) {
            throw ImportFailure.sourceUnavailable("The YouTube playlist metadata is incomplete.");
        }
        List<ProviderTrack> tracks = new ArrayList<>();
        for (int index = 0; index < entries.size(); index++) {
            StreamInfoItem item = entries.get(index);
            if (item == null || item.getName() == null || item.getName().isBlank()
                    || Set.of("[private video]", "[deleted video]").contains(item.getName().toLowerCase(Locale.ROOT))) {
                continue;
            }
            try {
                tracks.add(track(item.getUrl(), item.getName(), item.getUploaderName(),
                        index + 1, item.getDuration()));
            } catch (IllegalArgumentException unavailable) {
                // Unsupported/non-video entries never reach the shared download action.
            }

        }
        if (count >= 0 && count < entries.size()) {
            throw ImportFailure.sourceUnavailable("The YouTube playlist count is inconsistent.");
        }
        return new ProviderPlaylist(source, title, tracks, allPages && count >= 0 && count == tracks.size(), (int) count);
    }

    /** Build one Track with its video ID and canonical URL; a URL that is not one video raises IllegalArgumentException. */
    static ProviderTrack track(String videoUrl, String title, String uploader, int position, long duration) {
        String url = YouTubeLinks.canonicalVideo(videoUrl);
        String id = url.substring(url.lastIndexOf('=') + 1);
        return new ProviderTrack(YouTubeLinks.trackId(id), title, artist(uploader), "", position, duration, url,
                YouTubeLinks.coverArt(id), "");
    }

    /** Return the channel name as the artist, without the " - Topic" ending of YouTube's automatic artist channels. */
    private static String artist(String uploader) {
        return uploader == null ? "" : uploader.replaceFirst("\\s+- Topic$", "");
    }

    /** Choose a mobile-sized playlist thumbnail.
     * Prefer the smallest source meeting the output width, with larger-than-source upscaling last.
     */
    static String thumbnail(List<Image> images) {
        return images.stream().min(java.util.Comparator.comparingInt(image ->
                image.getWidth() >= 256 ? image.getWidth() : 1_000_000 - Math.max(0, image.getWidth())))
                .map(Image::getUrl).orElse("");
    }
}
