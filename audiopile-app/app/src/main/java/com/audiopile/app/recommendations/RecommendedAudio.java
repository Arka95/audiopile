package com.audiopile.app.recommendations;

import android.content.Context;
import android.net.Uri;

import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.data.storage.PlaylistRepository;
import com.audiopile.app.data.storage.StorageException;
import com.audiopile.core.downloader.YouTubeAudioDownloaderFactory;
import com.audiopile.core.importing.SingleTrackDownload;
import com.audiopile.core.importing.providers.youtube.YouTubeLinks;
import com.audiopile.core.interfaces.IAudioDownloaderFactory;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StableIds;

import java.io.File;
import java.util.function.IntConsumer;
import java.util.function.Consumer;
import java.util.function.BooleanSupplier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Shares bounded temporary preparation and retained audio across visible-list warming, previews and publication. */
public final class RecommendedAudio {
    private final Context context;
    private final PlaylistRepository repository;
    private final TemporaryRecommendationAudio temporary;
    private final RecommendationTransferSlots transfers = new RecommendationTransferSlots();
    private final ExecutorService background = Executors.newFixedThreadPool(2);

    public RecommendedAudio(Context context, PlaylistRepository repository) {
        this.context = context.getApplicationContext();
        this.repository = repository;
        temporary = new TemporaryRecommendationAudio(new File(context.getCacheDir(), "recommendation-audio"));
    }

    /**
     * Return the library's own Audio for this track, or null when the preview must be downloaded.
     * Ownership comes from the song index; an indexed song whose file is gone counts as not owned.
     */
    public String localAudio(OnlineTrack track, String root) throws Exception {
        var current = new LibraryPreferences(context).getLibraryRoot();
        if (current == null || !current.toString().equals(root)) {
            throw new java.io.IOException("The selected library changed.");
        }
        var owned = OnlineRecommender.findOwned(track, repository.getLibraryTracks(root));
        if (owned == null) return null;
        try {
            return repository.resolveAudio(Uri.parse(root), owned.getRelativePlaylistPath()).audioUri().toString();
        } catch (StorageException missing) {
            return null;
        }
    }

    /** Acquire reusable complete audio with explicit-action transfer priority and shared progress. */
    public TemporaryRecommendationAudio.Lease acquire(OnlineTrack track, ICancellation stop,
                                                       IntConsumer progress,
                                                       Consumer<IAudioDownloaderFactory> owner) throws Exception {
        return acquire(track, stop, progress, owner, false, ignored -> {});
    }

    /** Share bounded workers across screens; each warmer retains independent list/cancellation ownership. */
    public RecommendationPrefetch prefetch() {
        return new RecommendationPrefetch(background, (track, control) -> {
            try (var audio = acquire(track, control, ignored -> {},
                    factory -> control.owner(factory == null ? null : factory::cancel), true, control::protect)) {
                control.check();
            }
        });
    }

    /**
     * Prepares the Audio of {@code track} in a private temporary directory and returns a lease on it. The identity of
     * the preparation covers the URL, Track metadata and the Audio settings, so equal requests share one download.
     * The download itself is {@link SingleTrackDownload}, which gives recommendations the same retry rules (including
     * a new stream link after HTTP 403) as playlist imports. Blocks on a transfer slot, then on the transfer.
     */
    private TemporaryRecommendationAudio.Lease acquire(OnlineTrack track, ICancellation stop,
            IntConsumer progress, Consumer<IAudioDownloaderFactory> owner, boolean warming,
            Consumer<BooleanSupplier> protect) throws Exception {
        var settings = new LibraryPreferences(context).getAudioSettings();
        ProviderTrack providerTrack = track(track);
        String identity = StableIds.hash(track.url() + "\n" + StableIds.metadataSignature(providerTrack)
                + "\n" + settings.format().extension() + "\n" + settings.bitrateKbps()
                + "\n" + (settings.downloadCoverArt() ? providerTrack.coverArtUrl() : ""));
        stop.check();
        protect.accept(() -> temporary.hasOtherConsumers(identity));
        return temporary.acquire(identity, (directory, sharedProgress) -> {
            try (var slot = transfers.enter(warming, stop)) {
                var factory = new YouTubeAudioDownloaderFactory(new File(directory, "transfer"), identity,
                        settings, stop, null);
                owner.accept(factory);
                try {
                    File complete = new SingleTrackDownload(factory, stop)
                            .download(providerTrack, track.url(), directory, sharedProgress);
                    stop.check();
                    return complete;
                } finally {
                    factory.close();
                }
            } finally {
                owner.accept(null);
            }
        }, progress, stop);
    }

    /** Build the Track used by previews and permanent recommendation jobs, with the video's thumbnail as its CoverArt. */
    public static ProviderTrack track(OnlineTrack track) {
        String url = YouTubeLinks.canonicalVideo(track.url());
        String id = url.substring(url.length() - 11);
        return new ProviderTrack(YouTubeLinks.trackId(id), track.title(), track.artist(), "", 0,
                track.durationSeconds(), url, YouTubeLinks.coverArt(id), "");
    }
}
