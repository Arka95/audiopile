# Android development

[Back to Audiopile](../README.md) | [Android user guide](README.md)

## Setup and contribution

Use JDK 17, Gradle 8.9 and Android SDK 35. Open `audiopile-app` in Android
Studio or set the SDK location in `audiopile-app/local.properties`; Gradle and
the JDK must be available on `PATH` for the commands below. The project does
not include a Gradle wrapper.

From `audiopile-app`, run the offline Java functional tests:

```powershell
gradle :app:testDebugUnitTest
```

Build the debug APK and check Android lint:

```powershell
gradle :app:assembleDebug :app:lintDebug
```

For a new provider, add its URL detection to core's `Provider.detect`, implement
a `ProviderPlaylistImporter` under `core/importing/providers`, register it in
`PlaylistImportJob.linkRegistry`, and add provider
labels/icons where applicable. Raise core's `ImportFailure.sourceFormatChanged` when
recognizable provider data cannot be parsed; distinguish unavailable content
and known incomplete lists. Add offline adapter and workflow tests for
metadata, identity, partial results and failure behavior. See
[Validation](#validation) for device-only checks and their prerequisites.

## Ownership and dependencies

| Module | Responsibility |
|---|---|
| `host` | Android adapters for core's host interfaces (SAF library root, SQL databases, preferences state, WebView browser sessions) and `AndroidImportHost` |
| `importing/providers/youtube` | `YouTubeRelatedTracks`, the related-song lookup for recommendations on top of core's `NewPipeClient` |
| `core` (`audiopile-app/core`) | Playlist import, providers, downloading, retry, tagging, CoverArt images, the CSV Store and library files; see the [core developer guide](../core/docs/dev.readme.md) |
| `data/storage` | SAF lifecycle, `LibraryScanner` indexing, `PlaylistRecovery` journal repair, M3U mutations, playlist actions and `RemotePlaylistRepository`, the app-side access to core's CSV Store |
| `jobs` | Independent WorkManager requests, foreground lifecycle, cancellation and safe progress/metrics |
| `playback` | Immutable song queues, shared MediaController connection, lifecycle observation and MediaSessionService-owned audio |
| `recommendations` | Online ranking, persistent playlist-scoped ordered batches/dismissals, and retained temporary preview audio |
| `ui/playback` | Navigation mini-player, Now Playing and live queue editing |
| `ui` | Lifecycle-observed playlists/jobs, sharing intake and settings |

### UI and local actions

| Area | Responsibility and behavior |
|---|---|
| Navigation | `NavigationActivity` owns the pinned shell and IME insets. `MainActivity` switches Playlists, All Songs, Folders and Search within that same shell; reselecting a tab does not reopen it. The global header appears only on Playlists home and contains Downloads, Settings and About. |
| Downloads | `DownloadsActivity` lists the jobs from `ImportJobs.downloads`: links, syncs and songs added to a playlist. `DownloadsIcon` is its header button; it blinks green while any of them is unfinished and the screen is visible, and stays steady green when Android animations are off. |
| Online search | `SongSearchContent` shows the Search page and `SongSearchViewModel` keeps its results across rotation. `YouTubeSongSearch` reads 20 results for the typed words plus "official audio"; core's `AudioMatcher.songsFirst` moves other versions and uploads over 15 minutes to the end, and `OnlineRecommender.asSong` cleans the titles. Row states combine the jobs for the song's link with the library index. |
| Song browsing | `LibraryTracksContent` and `LibraryTracksViewModel` share an SQLite-indexed SAF library and case-insensitive search. `LibraryScanner` reconciles the tree, reuses unchanged tags and prunes removed paths; cached rows display immediately. See [Playlist and library loading](#playlist-and-library-loading). |
| Folder browsing | `LibraryFoldersContent` scopes the same indexed snapshot to a saved Music path, embedded in Home or hosted by the legacy `LibraryFoldersActivity`. Its keyed models and separately saved widget hierarchy keep folder search independent of All Songs across tab switches and recreation. `LibraryTrackList` derives immediate child directories and direct songs with exact path boundaries; folder counts include descendants. `LibraryFolderAdapter` prefixes shared song rows through `ConcatAdapter`, preserving song actions and playing-row offsets. Search applies to the current level and clears on directory changes. No extra storage scan or permission is introduced. Unit tests cover grouping, nested paths, search, refresh and confinement; synthetic layout checks cover row spacing and portrait/landscape docking. |
| Artists, albums and genres | All Songs shortcuts open `LibraryBrowseActivity`. `LibraryGroups` derives case-insensitive identities and preserves song order; albums use album artist, falling back to track artist. Shared rows, song actions, scoped playback queues and landscape docking remain consistent. Search and selected group survive recreation. Index schema v2 adds album/album-artist/genre fields and a tag-version marker; the next background scan backfills older rows once, then reuses unchanged metadata. Android reads these tags alongside portable attribution, including supported local formats beyond the download containers. Pure tests cover grouping/search/restoration; an in-memory SQLite test covers migration and same-path backfill. |
| Song rows and reordering | Both local adapters bind `item_track`; selection, numbering and membership controls vary by screen. A playlist-only `ItemTouchHelper` handles long-press dragging, animated elevation and `TapFeedback` vibration (heavy on pickup, tick per move); footer rows cannot drag. |
| Artwork | `LocalCoverArtLoader` uses an 8 MiB bitmap/miss LRU, a 32 MiB/512-file disk-thumbnail cache, two workers and a queue that holds only covers on screen, because rows cancel their request when they leave. Thumbnails preserve the complete image and aspect ratio; their format identity prevents reuse of older cropped thumbnails. A disk thumbnail is keyed by the song's indexed size and modified time, so it survives syncs until that audio file changes and is shared by All Songs and playlists. Covers in memory are dropped when a job finishes, a song is deleted or the index changes, and every visible list then redraws. |
| File actions | `AudioFileActions` coordinates sharing, filling missing details and deletion. Song taps use native playback; external share intents grant temporary read access. |
| Playlist actions | `PlaylistActionsViewModel` and `PlaylistActions` coordinate remote-only sync and view-scoped deletion. Local M3U edits and URI recovery never mutate the remote Store; unfinished jobs prevent deletion. |
| Fill missing details | `FillDetailsJobs` queues one audio or one local playlist under its own work tag, one job after another. `RecommendedSongWorker` and `AudioImportWorker` queue each newly saved file through `FillDetailsJobs.downloaded`, which adds covers only when **Download album art** is on and shows no message. A playlist is filled 20 audio files at a time; each batch queues the next with the counts so far, so downloads waiting for the shared job thread run in between and one result is shown at the end. `FillDetailsWorker` runs core's `EnrichmentJob`, then rescans changed files and reloads covers. `AudioFileActions` shows each result once and refreshes the open screen. |
| Playlist renaming | Local-only rename uses the same import/configuration guard, validates names and rejects sibling-name collisions. SAF renames retain file bytes and extension; the replacement journal follows changed URIs. The view model migrates artwork preferences and the detail screen reloads the returned identity. |
| Playlist merging | Native local-row drag/drop confirms the drop target. `PlaylistActions` guards merges with the import/configuration lock and pending-job check; `PlaylistMerge` saves deduplicated membership through recoverable M3U writes before deleting the source. A failed deletion retains both playlists and permits an idempotent retry. |
| Playlist choice rows | `PlaylistRows` binds `item_playlist` for Home and both `AddToPlaylistSheet` modes. It replaces artwork, labels and counts on every bind through `PlaylistCoverArt`: saved local gallery cover/generated default or remote provider icon. Pickers use their captured library root, hide playlist menus and retain the same cover identity as Home without leaking recycled-row artwork. |
| Playlist presentation | `PlaylistCoverArt` assigns one of the bundled 256px lossless `<name>_art.webp` covers, saved by library root/name. Favourites shows `pixel_heart_art` until another cover is chosen; its choice has its own preference prefix, and the heart is never assigned at random. `MainViewModel` sorts Favourites first. Resource and label slots remain stable across replacements to preserve saved selections; see [artwork direction](default-album-art-prompt.md). Its black, green-outlined dialog uses a three-column, full-tile image gallery with accessible cover labels and a green selection border. Cover-prefixed preference keys migrate former icon assignments to actual artwork. Remote provider drawables are square tiles rendered directly. Shared headers stack title, count and right-aligned actions beside artwork, without a separate action row below it. Back is an unfilled arrow overlay that does not affect measurement. `Widget.Audiopile.IconButton.Compact` keeps 36dp faces inside 48dp touch targets. Local overflow offers Rename/Delete; remote playlist-screen overflow offers Delete. Portrait app-bar `scroll` without `enterAlways` restores the header after song scrolling reaches the top. |
| Landscape navigation | `layout-land/activity_shell.xml` and `LandscapeNavigation` dock the existing playlist app bar, mini-player and bottom navigation left of the full-height song list. All Songs uses the same split with search/list on the right. Other destinations restore the original full-width shell. Header controls remain reachable on short screens through the left pane's overflow scrolling. `NavigationLayoutTest` checks independent list scrolling, larger text, portrait preservation and destination changes with synthetic rows. |
| Overlay navigation | Activity content fills its frame beneath `Widget.Audiopile.BackOverlay`; 48dp unfilled controls keep shared press motion and haptics. Now Playing and Equalizer retain their menus in 48dp overflow overlays. Select Songs insets only its search field beside Back. Layout checks verify full-height content, unchanged geometry when overlays hide and unobstructed controls in portrait/landscape with larger text. |
| Pull-to-refresh | `PlaylistRefreshControl` confirms each new user request before enqueueing work and restores the actual job indicator after cancellation. Playlist-screen pulls begin only when the header is expanded and the song list is at its start. Unique, root/mode-scoped requests survive navigation and remain separate from download jobs. All user-facing Sync entry points also confirm before preparing or queuing downloads. |
| Transient UI | `UiPrompts` wraps dialog/menu/custom-content contexts with one black/green palette and reuses the gallery border. Bottom sheets, dropdowns and snackbars share the same tokens. Player and main themes inherit the same prompt/widget styles; domain colors, provider artwork and light/dark screen backgrounds remain intentional. Visible action names use sentence case; Refresh means metadata and Sync means downloads. |
| Playing rows | `PlayingTrackRows` shares primary-green outlines, title tint, library ownership checks and one-third-viewport scroll focus. `PlaylistTrackList` retains the playing occurrence across moves/reloads. The playlist screen observes the session, follows new songs and defers playback rebinds while dragging. |
| Interaction feedback | Theme/widget styles share `interaction_press` scaling and themed ripples across buttons, cards, gallery tiles, mini-player and queue rows. `InteractionMotion` shares drag lift/settle timing and restores recycled playlist rows. Native press cancellation is preserved without consuming touch events. `TapFeedback` supplies click vibration, heavy pickup, and light drag-step/drop/refresh feedback through the vibrator service. |
| Song deletion | `AudioDeletion` stages removal from all local M3Us. `AudioDownloadState` saves the optional blacklist exclusion, deletes Store rows and tracker records, then deletes the audio. Failure compensates the blacklist, Store, tracker and local playlists. |
| Settings | `ui/settings` owns library, parallelism, audio, recommendation and Developer option preferences. Root changes use the import lock and active-job guards. The Developer options (`LibraryPreferences` keys `developer_database_staging` and `developer_record_performance`, both default off) become core's `DeveloperOptions` for the next Sync; `AndroidStoreDatabases` serves the `import-staging.sqlite` and `performance-stats.sqlite` databases from the app's private database folder. There is no statistics viewer; read the database directly. |

`NavigationActivity` and the shared song rows keep their existing layout and
accessibility behavior. Amazon Music uses a square 384px WebP of the app icon from its
[official Google Play listing](https://play.google.com/store/apps/details?id=com.amazon.mp3),
bundled locally and displayed with fit-center scaling.
This covers the 96dp header through xxxhdpi; the other provider logos remain vectors.
Launcher foreground and monochrome layers retain their standard density sizes.
With a minimum API of 26, the adaptive launcher replaces obsolete pre-26 bitmap variants.
The colored launcher uses a green background rim around edge-filling artwork inside the
adaptive safe area; Android controls themed-icon colors. Missing album art uses
the separate square `ic_album_placeholder.webp` in song rows and both players,
with artwork extending directly to its green border. This lossless 384px resource preserves
square geometry independently of the launcher's mask.
The other provider badges use
[Simple Icons 14.0.0](https://github.com/simple-icons/simple-icons/tree/14.0.0/icons)
under [CC0](https://github.com/simple-icons/simple-icons/blob/14.0.0/LICENSE.md).

### Online recommendations

| Input | Processing | Output |
|---|---|---|
| Current M3U entries and refresh round | `OnlineRecommender.seeds` picks up to six evenly spread "artist title" queries, rotating on each exhausted refresh. | Seed queries |
| Seed queries | `YouTubeRelatedTracks` (NewPipe) uses the first search match, reads related videos and tries its `RD` mix when fewer than ten are returned or the related lookup fails. A failed mix preserves available related items. | Raw uploads per seed |
| Raw uploads, playlist and library index | `OnlineRecommender.rank` cleans upload names, retains 60–900-second candidates, filters obvious non-songs and owned identities (filename video ID or title/artist), merges uploads and scores seed support, position and playlist/library artist affinity. | Ranked online songs; heuristic identity and relevance |
| Ranked songs, refresh | `RecommendationBatches` shows the configured 3–8 recordings (default 5), preferring at most two per artist before filling remaining slots. Exhaustion rotates seeds; it does not clear seen identities. | Next batch, possibly short or empty |
| Reopen/recreate | `RecommendationSnapshots` restores the exact root/document's ordered metadata and history; the ViewModel prunes against the existing local index without a provider request. While no fetch has succeeded for the playlist, opening it fetches the first list. | Restored batch, or a first list; a failed or cancelled first fetch saves nothing and is tried again on the next open |
| Rendered list | `RecommendationPrefetch` warms only current displayed songs through the shared `RecommendedAudio` store, reusing cached or in-flight preparation. | Complete temporary recordings, without permanent publication |
| Row tap | `RecommendedAudio` checks library audio, otherwise acquires prepared temporary audio or joins/starts its preparation. The ViewModel plays the local URI with `MediaPlayer` and transient audio focus, pausing main playback without automatic resume. | Up to 30 seconds from one-third of duration, capped at a 60-second start |
| + | `RecommendedSongWorker` reuses library audio or acquires compatible temporary audio, downloading on a miss with current audio settings. It saves through core's `ImportLibrary`, then appends under the library configuration lock. | Library file and entry in the current captured playlist document |
| Icon immediately after + | `RecommendationDestinations` captures the song, root, source screen and offered writable local documents. `AddToPlaylistSheet.chooseDestination` queues work only after selection; dismissal is a no-op. | The same worker targeting the selected different local playlist, never the source by fallback |

`IRelatedTracksSource` supplies related metadata; previews now use `RecommendedAudio`,
not its legacy `previewStream` method. `PlaylistRecommendationLoader` fetches at most six seeds
using three network threads and caches successful results, including empty ones.
Each provider load reads the song index before ranking, and scans the library only when the index is empty. It
does not take the library configuration lock, so recommendations also load during a sync. An unreadable library
fails the load. Failures log only the exception type under the `AudiopileRecommend` tag.
Partial failures retain available results and retry missing seeds on Refresh;
total failure without cached results surfaces an error. Removed playlist seeds
stop influencing ranking. Seed-fetch caches remain in memory; reopening uses the
saved list rather than rebuilding that cache. Refresh advances unseen saved
candidates or fetches another round, replacing the list only on success; failed
requests retain the prior batch.

`RecommendationSettings` validates an app-wide enabled flag (default true) and
3–8-song count (default 5), persisted/observed through `LibraryPreferences` and
edited under Settings > Recommendations. Invalid saved counts restore to 5.
Disable hides the section and stops screen-owned metadata/preview/prefetch work,
not durable add jobs; saved lists and completed audio remain. Re-enable restores
the list locally. Count changes resize from the retained ordered selection and
known pool without a provider request; shrinking retains a hidden ordered tail
for later expansion.

Snapshots live under `filesDir/recommendation-lists`, partitioned by hashed
library root and exact document URI. Only recorded replacement-journal aliases
migrate identity, never a reused playlist name. Writes sync a complete staging
file before atomic replacement where supported. Each snapshot retains at most
8 selected songs at maximum (including any hidden count-change tail), 256 ranked
candidates and 2,048 identities in each seen/dismissed
history; files are limited to 4 MiB. There is no global expiry policy.
Only recommendation metadata, round and result flags persist—not transient
preview/progress/job state or extracted stream URLs. A snapshot saved without a
successful fetch, including one written by an earlier version, counts as missing.

Left swipe and the accessibility dismiss action apply only to recommendation
RecyclerView rows. Dismissal persists per playlist, merges removal history
against stale screen writes and stops only the matching preview; it never
deletes audio/cache files or cancels an add job. After a successful add, the
worker prunes that recording from all snapshots in the same root even while
screens are closed. Ordinary song rows retain reorder behavior; footer rows
cannot swipe or drag. Recommendation rows share the song row's themed card,
72dp minimum height and 48dp action targets. Progress occupies a fixed leading
slot; progress rebinds retain action views rather than rebuilding row children.

Preview preparation allows 120 seconds for full transfer and local preparation.
Generation checks discard stale
fetch/preview results; activity pause, refresh, add, focus loss and main-player
playback stop previews. Remote playlists have no recommendation controls.
Preview-preparation progress descriptions are distinct from permanent-add progress.

`RecommendedAudio` owns `cacheDir/recommendation-audio` through
`TemporaryRecommendationAudio`, separate from library ownership/exclusion.
Cache identity includes URL, metadata signature, format, bitrate and artwork
preference. Acquisition reuses a complete artifact or joins an in-flight fetch.
NewPipe validates/prepares and tags the full recording through core's
`SingleTrackDownload`, which applies the same retry as playlist imports
(including a new stream link after HTTP 403), before the ready marker admits it for reuse. Incomplete staging is discarded on
recovery; failed/invalid temporary downloads are discarded, and subsequent
attempts start fresh rather than resuming partial bytes across attempts.
Replay reuses a complete compatible artifact while it remains valid and retained.

After adapter rendering, an active enabled screen admits only its displayed
list to `RecommendationPrefetch`, not the saved ranked pool. Two shared background
workers use `RecommendationTransferSlots`: at most three recommendation transfers,
at most two background, with admission priority/reserved capacity for explicit
preview/add actions. Cached/coalesced consumers need no transfer slot. List
changes, screen exit and disable retire obsolete warming; another consumer
protects a shared producer, and surviving explicit consumers can reacquire after
producer cancellation. Prefetch failures do not retry-loop or prevent rendering;
an explicit preview/add can retry. Warming only prepares temporary audio, never
mutates playlists or makes songs library-owned. Other displayed songs may still
transfer while a cached preview is playing.

The store admits at most 20 recordings and persists last-actually-played
timestamps for eviction, not acquisition order. Leases protect playback,
downloads and publication; only unleased complete temporary entries can be
evicted. A full, entirely leased store reports an error instead of deleting
in-use or permanent audio. Android may clear private cache files. Either add
action promotes acquired bytes only after both library publication and playlist
append succeed; temporary deletion waits for remaining leases to close.

Add jobs require connectivity and use unique root/playlist-name/URL work with
`KEEP`. The captured root must still match. Destination resolution follows the
captured document URI through recovery aliases, never a same-name replacement;
missing destinations fail before downloading. Existing membership is not
duplicated. WorkManager retains queued adds across process restart; legacy jobs
without captured root/URI fail safely and must be requeued.
Transport/rate-limit failures permit two WorkManager retries with
linear backoff starting at ten seconds; storage and invalid destinations are
terminal. These are separate from playlist-import retries.
NewPipe percentage callbacks flow through `RecommendedTrackProgress`, which bounds
values to -1–100 and coalesces unchanged values while allowing retry resets.
`RecommendedSongWorker` publishes them to WorkManager and the cancellable
data-sync notification. The ViewModel's per-URL progress map drives
`TrackAdapter`'s circular row indicator and accessible percentage description.
Preparation uses indeterminate progress; known percentages use determinate
progress. Transfer completion is not playlist-append confirmation: audio
publication and append are separate, so append failure can leave saved audio.

Offline tests cover ranking/exclusion, seed rotation, recording-level unseen
batches, diversity, loader caching/partial recovery/concurrency, related-to-mix
fallback, retry classification, progress coalescing/resets and URI-alias chains.
They do not establish live YouTube availability, useful recommendations,
audible previews or end-to-end
download/append success. Those device acceptance checks and independent review
remain unverified for this recommendation change.

### Jobs and synchronization

| Input | Processing | Output |
|---|---|---|
| Shared or pasted links | `PlaylistImporterRegistry.sharedLinks` asks each provider for the link's `LinkType`; `ImportJobs.enqueue` submits one WorkManager request per link. One worker runs at a time; failures do not block later jobs. | Independent Downloads tiles |
| Remote sync request | `MultiPlaylistImportWorker` (one WorkManager job, tags `sync-all` and `job:`; unique work `audiopile-sync-all:<root hash>`, KEEP) reads every stored remote playlist link itself (only `library_root` travels in the input Data, which WorkManager limits to 10 KB), leaves links that have their own unfinished single-playlist job to that job (`MultiSyncPlan`), and runs core's `MultiPlaylistImportJob` under the configuration lock. Distinct Tracks are downloaded once across all playlists; the global parallel limit is the number of playlists processed at once, each fully (read, stored, downloaded, published) before the worker takes the next, and every imported playlist is published even when the job is cancelled or partly failed. `ImportJobs.pendingSources` reports an unfinished sync-all as the marker `*`, so a stored playlist's Sync is refused while it runs. | One Downloads tile ("Syncing N playlists") with aggregate progress; new or reused audio and the CSV Store; a PARTIAL result lists how many playlists failed |
| Audio link | `AudioImportWorker` (tag `single-audio`) runs core's `AudioImportJob` under the configuration lock, then `PlaylistRepository.addFavourite` adds the path if it is absent. The playlist Store is unchanged. | New or reused audio and one Favourites entry |
| Local refresh | `PlaylistRefreshWorker` checks the captured root under the shared lock, reloads local playlists, and reconciles the Music index; covers in memory are dropped when it finishes. | Refreshed local metadata; no provider requests |
| Remote refresh | `PlaylistRefreshWorker` runs on its own thread, so the download jobs' shared thread stays free. Core's `RemoteStoreRefresh` reads provider snapshots without invoking download/publication actions, and takes the configuration lock only to list playlists and to save each one. A playlist deleted or changed by another job during the read keeps that newer state. Complete snapshots replace membership; partial snapshots retain missing rows. | Persisted names/order/membership, blacklist filtering and retained occurrence/download checkpoints |
| Unique songs in a job | core's `DownloadBatches` fills rolling slots, default 3 and maximum 10. Each song owns its downloader, staging, extraction thread and connection. | Serialized Store, tracker and audio checkpoints |
| Cancellation | The job checks for a stop request four times a second, disconnects its running downloads and joins its tasks before finalization. Local edits and configuration changes share the import lock. | Pending successes remain eligible for publication |
| Download-tile removal | Logical job IDs are hidden in private preferences; Undo restores visibility. | Audio and Store remain intact |

The workflow receives its source, downloader, library, Store, cancellation,
progress and timing dependencies. NewPipe Extractor `v0.27.1` is loaded for
imports and comes from JitPack. Java 17 and NIO desugaring support API 26+.

Remote-refresh replacements use two bulk CSV writes
with compensation. Provider failures
are counted independently and do not erase membership or block other sources.
Offline refresh tests cover authoritative removals, partial/empty snapshots,
ordering, repeated occurrences, checkpoint preservation, blacklists, cancellation
and failed writes. Gesture, lifecycle and gallery interaction checks
require an opted-in Android device run.

The extractor version is pinned in `core\build.gradle`. Its license is
[GPL-3.0-or-later](https://github.com/TeamNewPipe/NewPipeExtractor/blob/v0.27.1/LICENSE).

### Native playback

| Input | Boundary / operation | Output |
|---|---|---|
| Visible library results or local playlist entries | `PlaybackQueue` snapshots order and the selected occurrence; `PlaybackConnection` creates local MediaItems. | A service-owned queue, independent of screen/search changes |
| Queued local path and captured root | `PlaybackService` resolves one SAF URI on the player's I/O thread through `PlaylistRepository.resolveAudio(root, path)`. No queue-wide document scan. | A local audio source, or a confined file-access error |
| Search result | `PlaybackQueue.online` queues the song's watch URL. `SongDataSource` gets the temporary audio link from `StreamLinks` and reads it with byte ranges, because YouTube slows requests without one. A refused link is forgotten and looked up again. | A streamed song; no audio is written to the library |
| Media3 player/session | The service owns ExoPlayer, audio focus, noisy-device handling and a playback wake lock. MediaSessionService publishes notification and lock-screen controls. | Background playback with Android media controls |
| Visible activity | `PlaybackObserver` attaches listeners and position ticks while started; shared controls render the same service state. | Persistent mini-player or expanded Now Playing |
| Queue edit | The dialog traverses shuffle order and resolves stable occurrence IDs before changes. ItemTouchHelper supports lifted hold-and-drag with shuffle off and left-swipe removal; song selection gives light haptic feedback; full refreshes wait for gestures to finish. | Immediate timeline changes without playlist-file mutation |
| Add to queue | Song menus create a unique media occurrence and append it to the existing session queue; an empty queue starts the selected song. | Current playback continues uninterrupted |
| Add to playlist | `AddToPlaylistViewModel` captures song/root and lists destinations off-thread. `LibraryAccess` checks the captured root under the shared configuration lock before edits. | Deduplicated membership in the selected local playlist |

Media3 ExoPlayer and Session 1.5.1 are compatible with the project's SDK 35 /
Android 8 baseline. A single application-scoped controller survives navigation;
the service releases its player/session when an inactive task is dismissed.
Controllers are limited to the application UID or Android-trusted clients.
Process-death queue restoration is not configured. Artwork uses the existing bounded thumbnail
cache with separate row/full-player sizes; embedded media metadata supplies
system artwork when available. The Now Playing menu retains an external-player
handoff for formats the native backend cannot decode.
Expanded playback has its own dark, green-accented activity theme and does not
use the app's navigation shell; Android's system bars remain visible.
Its `layout-land` variant splits fixed square artwork on the left from scrollable
controls and shortcuts on the right. `SquareCoverArtView` caps artwork to the
available height; portrait retains its existing width-based sizing.
Artwork and metadata retain stable geometry across song changes. Buffering
and file errors overlay the cover instead of inserting rows;
the title reserves one line and artist/time labels keep their line heights.
`MarqueeTextView` gives song/playlist names native horizontal scrolling without
stealing input focus; visibility changes stop hidden titles.
`PlayerLayoutTest` checks these anchors across loading/error/metadata changes
in portrait and short landscape layouts; an activity-rotation check verifies Android
selects and restores the orientation-specific resources without starting playback.
`PlaybackGesture` isolates axis locking, deliberate horizontal-swipe thresholds
and artwork-height-relative volume-step math from Android. `NowPlayingGestures`
binds only artwork touches to media-stream volume and transport; the seek bar
and buttons retain their own gestures. Volume changes pass `FLAG_SHOW_UI` so Android shows
its standard volume panel.
Share and external-player actions resolve against the captured root. The home
toolbar is shown only for the playlist destination; settings and About are
toolbar actions, with no navigation drawer. Settings opens as a standalone
activity without the bottom navigation or mini-player. Android retains control
over system media-player sizing and progress placement.

Offline queue/gesture tests cover selected rows, search-result order, repeated playlist
occurrences, immutable snapshots, transport direction, volume-step precision,
axis locking and volume bounds without audio hardware. Foreground-service lifetime,
audio focus, headset controls and lock-screen playback require on-device checks;
unit tests do not execute audio or contact music providers.
The opt-in `NativePlaybackTest` exercises expanded/mini-player navigation,
duplicate-occurrence drag/swipe gestures during a playback transition, and
background transport against existing local audio without editing library files.
`PlayerLibraryActionsTest` checks stale-library rejection before share,
external-player or playlist actions can access a file.

### Equalizer

The equalizer is in-app DSP installed as a Media3 `AudioProcessor` in the
`PlaybackService` audio sink, so it is independent of device `audiofx` support.

| Step | Owner | Responsibility |
|---|---|---|
| Settings | `audio.eq.EqSettings`, `EqPresets` | Immutable, clamped bands/tone/stereo/limiter snapshot and built-in presets |
| State | `audio.eq.EqualizerController` | Per-output profiles, custom presets, route detection, debounced `SharedPreferences` JSON (`EqJson`) |
| Plan | `audio.eq.EqFilterPlan` | Bands + tone/loudness shelves → biquad sections and auto preamp; also drives the UI curve |
| Render | `audio.eq.EqualizerAudioProcessor` | PCM16/float: ramped preamp → 64-bit biquad cascade → stereo imager → peak limiter |
| UI | `ui.equalizer.EqualizerActivity`, `FrequencyResponseView` | Curve with draggable nodes, band editor, presets, AutoEQ import |
| Help | `ui.equalizer.EqualizerHelpActivity` | Actual control references with short usage notes; read-only example images leave saved profiles unchanged |

Help references are lossless `eq_help_*.webp` images, captured from the equalizer
views with a flat demonstration snapshot. Update the matching image when changing
a control layout. `NavigationLayoutTest` checks Help navigation, scrolling, overlay
geometry and dark-theme navigation-icon contrast.

The audio thread reads `EqualizerController.active()` lock-free and re-plans only
when the settings reference changes. Unit tests check RBJ filter responses, AutoEQ
parsing, settings clamping/JSON round-trip, and processor output (pass-through,
+6 dB peak, limiter ceiling). Listening checks need a device.

## Playlist providers and canonical metadata

`Provider.detect` detects the provider without network access. A core `ProviderPlaylistImporter`
validates identity and returns `ProviderPlaylist` / `ProviderTrack` records.
`PlaylistImportJob.linkRegistry` registers the adapters; `AudiopileApplication` exposes the registry for shared UI and worker routing.

Workers inject their owned metadata reader for cancellation and metrics.
See [Setup and contribution](#setup-and-contribution) to add a provider.

| Input | Adapter / transformation | Output |
|---|---|---|
| Public Amazon playlist | `AmazonPlaylistImporter` (core) collects rendered virtual rows in a browser session; the app supplies an owned WebView through `WebViewBrowserSession` and verifies the advertised count. | Audiopile playlist and ordered tracks, or an incomplete-source failure |
| Public Apple Music playlist | `AppleMusicPlaylistImporter` receives an `IPlaylistPageReader`; `ApplePlaylistMetadata` selects the requested playlist's embedded server-data sections, excluding recommendations and rejecting known count mismatches. | The same Audiopile records |
| Public Spotify playlist | `SpotifyPlaylistImporter` reads the requested entity's base64 `initialState`, adapting V2/V3 metadata. A same-playlist embed expands a preview when its ordered prefix and count are consistent. | The same records, retaining the reported total and marking capped lists as partial |
| Public YouTube/Music playlist | `YouTubePlaylistImporter` receives a typed `IPlaylistImporter` backed by `NewPipeClient`. Available pages are followed; `NewPipePlaylistMetadata` preserves occurrences, the uploader as artist (without the " - Topic" ending of automatic artist channels) and native ID case, skipping invalid/private/deleted entries. | The same records, retaining known source totals and marking incomplete or unknown totals unverified |
| Canonical track | Existing Store/tracker lookup, direct source-video selection or YouTube matching, bounded retry/download, container tagging and SAF publication. | Original M4A/WebM, tracker/Store and M3U |

| Metadata | Contract |
|---|---|
| Track identity | Amazon IDs remain unchanged; Apple IDs use `apple:`. Spotify and YouTube IDs use provider prefixes and lowercase hex-encoded native bytes to preserve case. Provider IDs are not interchangeable recording IDs. |
| Track fields | Source ID, title, artist, album, position, duration and source URL are provider-independent. |
| Artwork references | Song and playlist URLs retain source attribution. Optional CSV columns round-trip them without changing identity, filename signatures or checkpoints. |
| Amazon rows | Legacy and React layouts are covered by isolated WebView fixtures. React `trackRef` rows are scoped to the current playlist. A recognized header with advertised or candidate tracks but no readable rows indicates a possible format change. |
| YouTube continuation | Pages are followed without an app-imposed cap. Unavailable pages or entries produce partial results; structural NewPipe parsing failures stop the job. Source video is tried before fallback matching. |
| Spotify preview | The largest consistent page/embed result retains the reported total. An unavailable or inconsistent embed leaves the preview usable; a malformed embed schema fails the import. Embed-only tracks may lack album metadata. |

Recognizable but incompatible playlist data raises `source_format_changed` and
fails the job before new tracks are added or downloaded. The Downloads tile says
the format *may* have changed; the cause is not certain. Missing or inaccessible
pages remain separate. Known incomplete Amazon and Apple lists raise
`source_incomplete`; Spotify caps and unavailable YouTube entries retain their
existing partial behavior. Playlist extraction failures are not automatically
retried; manual retry reads the source again. Some layout changes cannot be
identified when the page contains no recognizable playlist evidence.

`HttpPlaylistPageReader` owns bounded transport and cleanup; adapters supply
redirect rules. Spotify's authenticated API is not configured.

### Artwork

| Stage | Behavior |
|---|---|
| Preference | Off by default and captured per job. Disabled jobs skip retrieval and enrichment. |
| Fetch | Song art precedes the playlist fallback. HTTPS requests have a 15-second deadline, three redirects and a 2 MiB limit. YouTube and Recommended audio use the plain `mqdefault.jpg` address (`YouTubeLinks.coverArt`), because YouTube's signed thumbnail addresses return WebP, which `CoverArtResizer` cannot read. |
| Cache and normalize | A job-owned disk cache coalesces requests and retains normalized images and misses until close. core's pure-Java `CoverArtResizer` produces 256x256 JPEGs, quality 85, up to 128 KiB. Cancellation is not cached. |
| New and existing files | M4A uses `covr`; MP3 enrichment adds `APIC` while retaining tags and audio. Existing files use a staged same-path replacement; unsupported MP3 layouts remain unchanged. |
| WebM | Text tags are retained without cover attachments under the [container guidelines](https://www.webmproject.org/docs/container/). |

Artwork failures do not fail audio checkpoints; cancellation propagates.
`cover_art_enrich` records the enrichment span. `cover_art_fetch` and `cover_art_resize` count covers
that could not be downloaded or read, so a song left without a picture can be traced to a step.

## Typed workflow actions

WorkManager 2.10.5 includes a
[foreground-service fix](https://developer.android.com/jetpack/androidx/releases/work#2.10.5).
Terminal diagnostics record error codes and types without URLs or messages.

### Download timings

Each running job logs stage start/end events under the `AudiopileMetrics` tag.
Completion, failure and cancellation also log a JSON summary and attempt to save
an app-private report in `cache/import-metrics`. The last ten completed reports are
retained; temporary writes and unrelated files are preserved. Reports contain
the workflow run ID, `wall_ms`, and each stage's `calls`, `failures` and
`total_ms`. Song names, queries, source URLs and exception messages are omitted.

| Input | Timed boundary | Output |
|---|---|---|
| Library CSVs and tracker | `store_open`, `audio_index_reconcile` | Opened Store and loaded download tracker |
| Remote playlist and source metadata | `playlist_extract`, `store_update`, `youtube_lookup`, `source_search`, `source_streams` | Checkpointed source songs and selected media stream |
| Source audio stream | `audio_download`, `audio_transfer`, `container_prepare`, `cover_art_load` (`cover_art_fetch`, `cover_art_resize`), `audio_tag` | Downloaded, prepared and tagged temporary audio |
| Song identity, tagged audio and attribution | `audio_lookup`, `audio_publish`, `music_publish`, `tracker_checkpoint`, `store_checkpoint` | Reused or published library audio and durable download records |
| Completed or interrupted workflow | `playlist_publish`, `tracker_reconcile` | Initial local copy when applicable, portable metadata and timing report |

Stages may nest and run in parallel: their totals must not be added together
as wall time. Failed attempts contribute to their stage's calls and durations.
No synchronous report writes occur during individual audio chunks.

Read recent timing events and summaries from a connected device:

```powershell
adb logcat -d -s AudiopileMetrics
```

List saved reports in the debuggable app's private cache:

```powershell
adb shell run-as com.audiopile.app ls cache/import-metrics
```

Core's `IImportAction<I, O>` composes typed stages. `ImportWorkflow` publishes in
`finally`, including after cancellation or failure. A publication failure is
suppressed when another failure is already primary.

| Input | Action | Output |
|---|---|---|
| `Request`: typed playlist and retry-only flag | `ImportPlaylistAction` extracts and validates metadata, saves the Store and appends new occurrences. Retry-only requests use existing Store metadata. | `Prepared`: Store playlist and ordered song records |
| `Prepared` | `DownloadAudioAction` reuses or downloads grouped identities in bounded rolling slots and saves per-occurrence results. | `Downloaded`: prepared records and a complete `DownloadSummary` |
| `PublicationRequest`: optional playlist and committed-song snapshot | `PublishPlaylistsAction` creates an initial independent M3U when no document marker exists and always attempts portable metadata export. Later syncs never publish into existing local playlists. | `Published`: optional playlist and newly published occurrence count |

`ImportStages` validates stage data; `ImportRun` owns run state, counters
and the committed-audio journal. Actions share the workflow metrics run ID.
Factory-created downloaders close per group; the single-downloader constructor
borrows its caller-owned instance.

M3U and metadata updates use verified staged replacement and previous-document
recovery. `PlaylistRecovery` owns local URI journals; frequent favourite checks
recover only the named M3U. URI aliases preserve active local views until deletion,
without relinking or refreshing remote Store entries.

Checkpoints are per-song; the CSV Store and the tracker rewrite
their full files. A JVM serialization benchmark used fake writes and seven
samples; the medians below exclude SAF and device I/O.

| Rows | CSV | Tracker |
|---|---|---|
| 184 | 1.85 ms | 1.33 ms |
| 1,000 | 6.82 ms | 6.64 ms |
| 10,000 | 22.49 ms | 43.20 ms |

If device measurements justify batching, evaluate an append-only journal with
crash/replay tests while retaining durable per-song recovery.

WorkManager UUIDs identify attempts; a persistent `job:` tag identifies the
tile. Explicit retries keep the tag, receive a new UUID and three-attempt
budget, and use unique work. Historical untagged jobs use their original UUID.

Only failed requests and successful requests with failed songs allow retry.

## Java downloader library contract

The [pinned NewPipe API](https://github.com/TeamNewPipe/NewPipeExtractor/tree/v0.27.1)
is isolated behind core's `YouTubeAudioDownloader.IExtractor`, implemented by `NewPipeClient`. Offline tests inject this port
and HTTP connections without initializing the SDK or accessing the network.

| Input | Boundary / operation | Output |
|---|---|---|
| Public playlist URL | `PlaylistInfo` plus continuation pages, with typed metadata adaptation | `ProviderPlaylist` |
| Recording metadata | `SearchInfo`, capped to five candidates for shared matching | Canonical watch URLs |
| Selected watch URL | `StreamInfo`, progressive audio-only URLs with original/unspecified audio track type | Offered M4A/WebM streams and native bitrates |
| Immutable job preferences | `AudioFormat.select`: highest offered bitrate at/below preference, otherwise lowest above; unknown bitrate last | One matching-container source or explicit unavailable-format failure |
| Source URL and owned staging file | `HttpAudioDownloader` requests 10 MiB ranges from byte zero, validates responses and resumes short transfers within the existing attempt budget | Complete original audio |
| Complete source audio and attribution | Container tags, followed by existing SAF publication | Music-relative tracker entry and portable M3U path |

Preferences use `preferred_audio_format` (default `m4a`) and
`preferred_audio_bitrate` (default `192`), captured once per worker. Invalid
values recover to defaults. Existing Store/tracker hits reuse audio.

Every request includes a bounded `Range`. A `206` must match the requested
start, end and source total; a `200` restarts the owned file. Smaller valid
ranges continue without consuming song retries.

### Download transfer performance

Local Java 17 / NewPipe v0.27.1 measurements on 2026-12-02 compared the same
source's whole-file and bounded-range transfers:

| Transfer | Payload | Transfer time | Average speed |
|---|---|---|---|
| Whole-file request, stopped after the sample window | 0.39 MB, incomplete | 12.07 s | 33 KB/s |
| Production ranged downloader | 5.68 MB, complete | 0.58 s | 9.76 MB/s |
| Forced interruption at 1 MiB, then resume | 5.68 MB, complete | 0.57 s | 9.99 MB/s |
| Production downloader across two chunks | 14.37 MB, complete | 1.42 s | 10.12 MB/s |

MB/KB are decimal; range sizes are binary MiB. Times include connection setup
and temporary-file writes, excluding extraction, preparation and publication.
First-recording extraction took 1.80 s. These are local results, not guaranteed
Android speeds.

Resumed bytes matched by SHA-256. An independent M4A reader checked tags and
duration; Android integrity checks also verify AAC samples, decoding and seeking.

| Container | Preparation and tagging |
|---|---|
| M4A | core's pure-Java `M4aRepackager` copies encoded AAC without conversion. Tagging rewrites `moov` while preserving media offsets and unrelated iTunes tags. Fragmented input must first be prepared. |
| WebM | Matroska text tags are appended without moving clusters or cues. |
| MP3 | Existing ID3 attribution remains readable. |

Preparation modifies owned staging only; cancellation preserves the source and
removes partial output. M4A parsing supports ISO and Android QuickTime `meta`.

## Persistence and recovery

| Data | Ownership and recovery |
|---|---|
| Store reconciliation | core's `RemoteStoreRefresh` and the import job parse the CSV pair and blacklist and merge provider snapshots into the Store. Existing downloaded checkpoints and local-copy markers survive; excluded songs are removed. |
| Song blacklist | `data\blacklisted.csv` has `song_id,song_title,artist_name` columns. Deletion recovers identities from Store rows, current/legacy trackers or audio tags. `ImportPlaylistAction` excludes them before checkpoint creation and removes excluded retry rows before downloader allocation. |
| CSV Store | The only Store backend; it uses the portable columns. Individual files use staged replacement; the two-file pair is not transactional. The former SQLite Store files (`catalog-*.sqlite`) and the `catalog_backend` preference are no longer read. |
| Schema v2 | Adds playlist type and backfills it from URLs. Legacy CSV rows infer missing types. |
| Schema v3 | Adds artwork URLs with empty defaults; old rows remain readable. |
| Schema v4 | Adds `last_synced_at`, an epoch-millisecond timestamp for successful audio reuse/download and playlist publication. Metadata refreshes and failed, partially failed or cancelled jobs preserve it; failed export restores it. |
| Song attempts | Saved before external work. A resumed request keeps its budget; explicit retries receive a new one. |
| M3U | `#AUDIOPILE-KEY` identifies occurrences for idempotent publication. Playlist-level directives, occurrence directives and trailing comments survive edits and publication; directives before the first entry marker are playlist-level. |
| Tracker | `data/downloaded.json` uses Music-relative paths. Existing entries are trusted; malformed JSON fails. Each import also adds audio in `Music` that the tracker does not list, using the track ID in its tags, so copied-in files are reused instead of downloaded again. |

### Playlist and library loading

Local playlists are read directly from their M3U files and remote playlists from the CSV Store. SQLite holds only
the index of songs found in Music. The caches below live in the app process and are never written to the library.

| Input | Step and responsibility | Output |
|---|---|---|
| Playlists folder | `FolderListing` reads names, sizes and modified times in one query. `PlaylistRecovery` uses that listing to find interrupted updates and touches files only when there is one. | Current playlist files |
| Playlist files | `ParsedFileCache` keeps each parsed M3U until its size or modified time changes. A file modified in the last three seconds, or without a modified time, is read again. | Playlist rows and counts |
| Playlist entries without a title | `PlaylistRepository` takes the title from the song index and reads audio tags only for songs that are not indexed. | Titled song rows |
| Remote playlists | `StoreFilesVersion` identifies both CSV files by document, size and modified time. `RemotePlaylistRepository` reuses the parsed Store while that version is unchanged. | Remote rows without reparsing |
| Audio path | `MusicFolders` remembers folder listings, so playing songs or reading covers from one folder lists it once. | Audio document |
| Music folder | `LibraryScanner` lists each folder once and reads tags only for new or changed files. An unreadable subfolder keeps its indexed songs; an unreadable Music folder fails the scan. | Updated song index |

`LibraryScanner` has two locks. `scanLock` covers a whole scan, so two screens never scan the same library at once.
`indexLock` covers only index updates, so deleting a song does not wait for a scan; the running scan leaves out
songs deleted meanwhile. Loading playlists takes neither lock.

### Cleanup after jobs

| Leftover | Removed |
|---|---|
| Download work folders, including rejected audio | When the download closes; folders of an ended process are removed by the next import once they are a day old |
| `.download-*.part` and `.artwork-*.part` in Music | On failure by the job itself; after a process death, by the next import that lists Music once they are a day old |
| `audiopile-artwork-*` working copies in the app cache | After each cover edit; after a process death, by the next cover edit once they are a day old |

`PortableAudioIndex` merges legacy `Music/downloaded.json` into the data-folder
tracker, with current entries winning conflicts. It verifies the staged write
before removing the legacy file; failed migration preserves it.

## Background and storage boundaries

Workers use foreground `dataSync` notifications. A stop closes their
connections instead of interrupting the worker thread, so the write that restores
a half-finished change can still complete. Amazon WebViews run on the main looper;
the waiting worker stays off-thread. The library requires a SAF grant.

Import timing remains in memory for the active job and is not exported into the
user's library folder. Old app-generated `import-<UUID>.metrics.json` files are
removed with the first library scan after the app starts.

## Validation

| Check | Coverage |
|---|---|
| Java unit suite | Fake network and storage cover app-side logic (library, playlist and song actions, recommendations, host adapters, workers); provider adapters, retry, concurrency, Store, tags and transfers are covered by the `core` suite (see the [core developer guide](../core/docs/dev.readme.md)). No live downloads. |
| `gradle :app:assembleDebugAndroidTest` | Builds the opt-in instrumentation APK without installing it. A synthetic AAC fixture supports media readback, sample, decode, seek and cancellation checks. |
| Python interoperability | From the repository root, `python -m unittest src.tests.test_id3_interop` checks Python consumption of the Java ID3 fixture. |
| Amazon snapshot fixtures | `AmazonPlaylistSnapshotTest` (instrumentation, in package `com.audiopile.core.importing.providers.amazon`) runs core's Amazon page-reading logic against isolated WebView fixtures. |

On an idle device, install updates and invoke instrumentation directly from
`audiopile-app`:

```powershell
$serial = 'YOUR_DEVICE_SERIAL'
gradle :app:assembleDebug :app:assembleDebugAndroidTest
adb -s $serial install -r app\build\outputs\apk\debug\app-debug.apk
adb -s $serial install -r -t app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk
adb -s $serial shell am instrument -w -e class com.audiopile.app.importing.audio.AudioContainerIntegrityTest com.audiopile.app.test/androidx.test.runner.AndroidJUnitRunner
```

The build produces both APKs; `install -r` retains app data. `am instrument`
runs only the named media suite. Finish imports first and obtain approval for
tests that delete files or playlists.

Artwork checks cover normalization and cover readback through core's `CoverArtResizer`,
sample preservation and cancellation. They use no real library files.

File-backed checks require `allow_artwork_files=true`. They create synthetic
audio in a new hidden Music subfolder, then remove
their own fixtures. Existing songs, playlists and the real Store remain intact.

After obtaining fixture-cleanup approval, this runs only those artwork checks:

```powershell
$artworkTests = 'com.audiopile.app.importing.audio.CoverArtFileIntegrityTest'
adb -s $serial shell am instrument -w -e allow_artwork_files true -e class $artworkTests com.audiopile.app.test/androidx.test.runner.AndroidJUnitRunner
```

Use Gradle's `connectedDebugAndroidTest` task only on disposable test devices:
its managed cleanup can uninstall the target application and erase private
settings and download history. Do not use that cleanup on a personal library.

Live provider extraction, actual downloads and OEM background
limits require separate on-device acceptance checks. Compilation and offline
tests alone do not verify those integrations.
