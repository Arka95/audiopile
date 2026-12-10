package com.audiopile.app.importing.providers.youtube;

import com.audiopile.app.importing.AudioCandidate;
import com.audiopile.app.importing.audio.AudioFormat;
import com.audiopile.app.recommendations.OnlineSong;
import com.audiopile.app.recommendations.RelatedSongsSource;

import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.playlist.PlaylistInfo;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** YouTube related-songs source: search a seed, then read its related videos and radio mix via NewPipe. */
public final class YouTubeRelatedSongs implements RelatedSongsSource {
    private static final int MIN_RELATED = 10;
    private final NewPipeClient client = new NewPipeClient();
    private final Metadata metadata;

    /** Metadata seam keeps fallback and failure handling testable without contacting YouTube. */
    interface Metadata {
        List<AudioCandidate> search(String query) throws Exception;
        List<OnlineSong> related(String url) throws Exception;
        List<OnlineSong> mix(String url) throws Exception;
    }

    public YouTubeRelatedSongs() {
        metadata = new Metadata() {
            public List<AudioCandidate> search(String query) throws Exception {
                return client.search(query, YouTubeRelatedSongs::checkInterrupted);
            }
            public List<OnlineSong> related(String url) throws Exception {
                checkInterrupted();
                return songs(StreamInfo.getInfo(ServiceList.YouTube, url).getRelatedItems());
            }
            public List<OnlineSong> mix(String url) throws Exception {
                checkInterrupted();
                return songs(PlaylistInfo.getInfo(ServiceList.YouTube, url).getRelatedItems());
            }
        };
    }

    YouTubeRelatedSongs(Metadata metadata) {
        this.metadata = metadata;
    }

    /** Resolve the first search match for the seed, then collect related items plus its "RD" radio mix.
     * Raw upload titles/channels are returned; the recommender cleans and filters them.
     */
    @Override public List<OnlineSong> related(String query) throws Exception {
        checkInterrupted();
        List<AudioCandidate> matches = metadata.search(query);
        if (matches.isEmpty()) return List.of();
        String seedUrl = matches.get(0).url();
        List<OnlineSong> result = new ArrayList<>();
        Exception relatedFailure = null;
        try {
            result.addAll(metadata.related(seedUrl));
        } catch (InterruptedException interrupted) {
            throw interrupted;
        } catch (Exception failure) {
            relatedFailure = failure;
        }
        if (result.size() < MIN_RELATED) {
            String id = seedUrl.substring(seedUrl.length() - 11);
            try {
                result.addAll(metadata.mix("https://www.youtube.com/watch?v=" + id + "&list=RD" + id));
            } catch (InterruptedException interrupted) {
                throw interrupted;
            } catch (Exception failure) {
                if (result.isEmpty()) throw relatedFailure == null ? failure : relatedFailure;
            }
        }
        checkInterrupted();
        return result;
    }

    /** Pick the highest-bitrate progressive M4A stream, falling back to WebM audio. */
    @Override public String previewStream(String songUrl) throws Exception {
        return client.streams(songUrl, YouTubeRelatedSongs::checkInterrupted).stream()
                .max(Comparator.comparing((AudioFormat.Stream stream) -> stream.format() == AudioFormat.M4A)
                        .thenComparingInt(AudioFormat.Stream::bitrateKbps))
                .map(AudioFormat.Stream::url)
                .orElseThrow(() -> new IllegalStateException("No playable audio stream."));
    }

    private static List<OnlineSong> songs(List<? extends InfoItem> items) {
        List<OnlineSong> result = new ArrayList<>();
        if (items == null) return result;
        for (InfoItem item : items) {
            if (!(item instanceof StreamInfoItem stream)) continue;
            try {
                result.add(new OnlineSong(YouTubeLinks.canonicalVideo(stream.getUrl()), stream.getName(),
                        stream.getUploaderName(), stream.getDuration()));
            } catch (IllegalArgumentException ignored) {
                // Shorts, channels and other non-watch rows cannot be downloaded.
            }
        }
        return result;
    }

    private static void checkInterrupted() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
    }
}
