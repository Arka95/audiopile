package com.audiopile.app.importing.providers.youtube;

import com.audiopile.core.downloader.NewPipeClient;
import com.audiopile.core.model.AudioCandidate;
import com.audiopile.core.model.AudioFormat;
import com.audiopile.app.recommendations.OnlineTrack;
import com.audiopile.app.recommendations.IRelatedTracksSource;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** YouTube related-tracks source: search a seed, then read its related videos and radio mix via core's NewPipe client. */
public final class YouTubeRelatedTracks implements IRelatedTracksSource {
    private static final int MIN_RELATED = 10;
    private final NewPipeClient client = new NewPipeClient();
    private final IMetadata metadata;

    /** Metadata seam keeps fallback and failure handling testable without contacting YouTube. */
    interface IMetadata {
        List<AudioCandidate> search(String query) throws Exception;
        List<OnlineTrack> related(String url) throws Exception;
        List<OnlineTrack> mix(String url) throws Exception;
    }

    public YouTubeRelatedTracks() {
        metadata = new IMetadata() {
            public List<AudioCandidate> search(String query) throws Exception {
                return client.search(query, YouTubeRelatedTracks::checkInterrupted);
            }
            public List<OnlineTrack> related(String url) throws Exception {
                return tracks(client.related(url, YouTubeRelatedTracks::checkInterrupted));
            }
            public List<OnlineTrack> mix(String url) throws Exception {
                return tracks(client.mix(url, YouTubeRelatedTracks::checkInterrupted));
            }
        };
    }

    YouTubeRelatedTracks(IMetadata metadata) {
        this.metadata = metadata;
    }

    /** Resolve the first search match for the seed, then collect related items plus its "RD" radio mix.
     * Raw upload titles/channels are returned; the recommender cleans and filters them.
     */
    @Override public List<OnlineTrack> related(String query) throws Exception {
        checkInterrupted();
        List<AudioCandidate> matches = metadata.search(query);
        if (matches.isEmpty()) return List.of();
        String seedUrl = matches.get(0).url();
        List<OnlineTrack> result = new ArrayList<>();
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
    @Override public String previewStream(String trackUrl) throws Exception {
        return client.source(trackUrl, YouTubeRelatedTracks::checkInterrupted).streams().stream()
                .max(Comparator.comparing((AudioFormat.Stream stream) -> stream.format() == AudioFormat.M4A)
                        .thenComparingInt(AudioFormat.Stream::bitrateKbps))
                .map(AudioFormat.Stream::url)
                .orElseThrow(() -> new IllegalStateException("No playable audio stream."));
    }

    /** Maps core's download candidates (canonical watch URL, title, uploader, duration) to the app's recommendation track type. */
    private static List<OnlineTrack> tracks(List<AudioCandidate> candidates) {
        List<OnlineTrack> result = new ArrayList<>();
        for (AudioCandidate candidate : candidates) {
            result.add(new OnlineTrack(candidate.url(), candidate.title(), candidate.channel(),
                    candidate.durationSeconds()));
        }
        return result;
    }

    private static void checkInterrupted() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
    }
}
