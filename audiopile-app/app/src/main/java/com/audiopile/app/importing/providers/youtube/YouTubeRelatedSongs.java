package com.audiopile.app.importing.providers.youtube;

import com.audiopile.core.downloader.NewPipeClient;
import com.audiopile.core.model.AudioCandidate;
import com.audiopile.core.model.AudioFormat;
import com.audiopile.app.recommendations.OnlineSong;
import com.audiopile.app.recommendations.IRelatedSongsSource;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** YouTube related-songs source: search a seed, then read its related videos and radio mix via core's NewPipe client. */
public final class YouTubeRelatedSongs implements IRelatedSongsSource {
    private static final int MIN_RELATED = 10;
    private final NewPipeClient client = new NewPipeClient();
    private final IMetadata metadata;

    /** Metadata seam keeps fallback and failure handling testable without contacting YouTube. */
    interface IMetadata {
        List<AudioCandidate> search(String query) throws Exception;
        List<OnlineSong> related(String url) throws Exception;
        List<OnlineSong> mix(String url) throws Exception;
    }

    public YouTubeRelatedSongs() {
        metadata = new IMetadata() {
            public List<AudioCandidate> search(String query) throws Exception {
                return client.search(query, YouTubeRelatedSongs::checkInterrupted);
            }
            public List<OnlineSong> related(String url) throws Exception {
                return songs(client.related(url, YouTubeRelatedSongs::checkInterrupted));
            }
            public List<OnlineSong> mix(String url) throws Exception {
                return songs(client.mix(url, YouTubeRelatedSongs::checkInterrupted));
            }
        };
    }

    YouTubeRelatedSongs(IMetadata metadata) {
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

    /** Maps core's download candidates (canonical watch URL, title, uploader, duration) to the app's recommendation song type. */
    private static List<OnlineSong> songs(List<AudioCandidate> candidates) {
        List<OnlineSong> result = new ArrayList<>();
        for (AudioCandidate candidate : candidates) {
            result.add(new OnlineSong(candidate.url(), candidate.title(), candidate.channel(),
                    candidate.durationSeconds()));
        }
        return result;
    }

    private static void checkInterrupted() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
    }
}
