package com.audiopile.app.recommendations;

import android.content.Context;
import android.net.Uri;

import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.data.storage.PlaylistRepository;
import com.audiopile.app.importing.ImportIds;
import com.audiopile.app.importing.PlaylistType;
import com.audiopile.app.importing.RemoteTrack;
import com.audiopile.app.importing.SongRetryHandler;
import com.audiopile.app.importing.audio.NewPipeDownloader;

import java.io.File;
import java.nio.file.Files;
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

    /** Check actual library-owned tracks first; private temporary recordings never participate in ownership. */
    public String localAudio(OnlineSong song, String root) throws Exception {
        var current = new LibraryPreferences(context).getLibraryRoot();
        if (current == null || !current.toString().equals(root)) {
            throw new java.io.IOException("The selected library changed.");
        }
        var owned = OnlineRecommender.findOwned(song, repository.loadLibraryTracks());
        return owned == null ? null : repository.resolveAudio(Uri.parse(root),
                owned.getRelativePlaylistPath()).audioUri().toString();
    }

    /** Acquire reusable complete audio with explicit-action transfer priority and shared progress. */
    public TemporaryRecommendationAudio.Lease acquire(OnlineSong song, SongRetryHandler.Cancellation stop,
                                                       IntConsumer progress,
                                                       Consumer<NewPipeDownloader.Group> owner) throws Exception {
        return acquire(song, stop, progress, owner, false, ignored -> {});
    }

    /** Share bounded workers across screens; each warmer retains independent list/cancellation ownership. */
    public RecommendationPrefetch prefetch() {
        return new RecommendationPrefetch(background, (song, control) -> {
            try (var audio = acquire(song, control, ignored -> {},
                    group -> control.owner(group == null ? null : group::cancel), true, control::protect)) {
                control.check();
            }
        });
    }

    private TemporaryRecommendationAudio.Lease acquire(OnlineSong song, SongRetryHandler.Cancellation stop,
            IntConsumer progress, Consumer<NewPipeDownloader.Group> owner, boolean warming,
            Consumer<BooleanSupplier> protect) throws Exception {
        var settings = new LibraryPreferences(context).getAudioSettings();
        RemoteTrack track = track(song);
        String identity = ImportIds.hash(song.url() + "\n" + ImportIds.metadataSignature(track)
                + "\n" + settings.format().extension() + "\n" + settings.bitrateKbps()
                + "\n" + settings.downloadCoverArt());
        stop.check();
        protect.accept(() -> temporary.hasOtherConsumers(identity));
        return temporary.acquire(identity, (directory, sharedProgress) -> {
            try (var slot = transfers.enter(warming, stop);
                 var group = new NewPipeDownloader.Group(new File(directory, "transfer"), identity, settings, stop);
                 var downloader = group.open(track, sharedProgress)) {
                owner.accept(group);
                File staged = downloader.download(track, song.url(), true);
                stop.check();
                File complete = new File(directory, staged.getName());
                Files.copy(staged.toPath(), complete.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                stop.check();
                return complete;
            } finally {
                owner.accept(null);
            }
        }, progress, stop);
    }

    /** Preserve the same provider identity and metadata contract used by permanent recommendation jobs. */
    public static RemoteTrack track(OnlineSong song) {
        String url = com.audiopile.app.importing.providers.youtube.YouTubeLinks.canonicalVideo(song.url());
        return new RemoteTrack(ImportIds.providerSongId(PlaylistType.YOUTUBE, url.substring(url.length() - 11)),
                song.title(), song.artist(), "", 0, song.durationSeconds(), url);
    }
}
