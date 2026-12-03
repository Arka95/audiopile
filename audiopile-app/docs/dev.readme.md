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

For a new playlist provider, add its URL detection to `PlaylistType`, implement
and register a `PlaylistImporter` in `AudiopileApplication`, and add provider
labels/icons where applicable. Raise `ImportFailure.sourceFormatChanged` when
recognizable provider data cannot be parsed; distinguish unavailable content
and known incomplete lists. Add offline adapter and workflow tests for
metadata, identity, partial results and failure behavior. See
[Validation](#validation) for device-only checks and their prerequisites.

## Ownership and dependencies

| Module | Responsibility |
|---|---|
| `importing` | Shared provider contracts/routing, canonical metadata, portable identity/signatures, matching, ID3 codec, retry policy and effect-injected workflow |
| `importing/audio` | Validated format/bitrate settings, owned Java downloads, HTTP range resume and M4A/WebM attribution |
| `importing/providers/amazon`, `apple`, `spotify`, `youtube` | Each provider owns its URL rules, playlist adapter and metadata parser where applicable; provider tests mirror these packages |
| `data/catalog` | Shared column contract and interchangeable SQLite/CSV repositories |
| `data/storage` | SAF lifecycle, tracker/M3U mutations, remote catalog browsing and individual playlist actions |
| `jobs` | Independent WorkManager requests, foreground lifecycle, cancellation and safe progress/metrics |
| `playback` | Immutable song queues, shared MediaController connection, lifecycle observation and MediaSessionService-owned audio |
| `recommendations` | Online related-song ranking that excludes the library, and non-repeating batches of eight |
| `ui/playback` | Navigation mini-player, Now Playing and live queue editing |
| `ui` | Lifecycle-observed playlists/jobs, sharing intake and settings |

### UI and local actions

| Area | Responsibility and behavior |
|---|---|
| Navigation | `NavigationActivity` owns the pinned shell and IME insets. Bottom navigation switches between Playlists, All Songs and Downloads. The global header appears only on Playlists home; its drawer contains Settings and About. |
| Song browsing | `LibrarySongsContent` and `LibrarySongsViewModel` share an SQLite-indexed SAF library and case-insensitive search. Cached rows display immediately; background reconciliation reads tags only for changed files, prunes removed paths and preserves picker selections until refresh completes. |
| Song rows and reordering | Both local adapters bind `item_song`; selection, numbering and membership controls vary by screen. A playlist-only `ItemTouchHelper` handles long-press dragging, animated elevation and standard drag-start haptics; footer rows cannot drag. |
| Artwork | `LocalArtworkLoader` uses an 8 MiB bitmap/miss LRU, a 32 MiB/512-file disk-thumbnail cache, two workers and a bounded queue. Cache keys follow the persistent library generation; recycled rows cancel obsolete requests. |
| File actions | `SongFileActions` coordinates sharing, folder access and deletion. Song taps use native playback; external share intents grant temporary read access. |
| Playlist actions | `PlaylistActionsViewModel` and `PlaylistActions` coordinate sync and deletion. Local sync resolves the linked source; unfinished jobs prevent deletion. |
| Song deletion | `SongDeletion` stages removal from all local M3Us, clears catalog and tracker checkpoints, then deletes the audio. Failure attempts to restore prior state; remote membership remains for resync. |
| Settings | `ui/settings` owns library, backend, parallelism and audio preferences. Catalog migration and root changes use the import lock and active-job guards. |

`NavigationActivity` and the shared song rows keep their existing layout and
accessibility behavior. Provider badges use
[Simple Icons 14.0.0](https://github.com/simple-icons/simple-icons/tree/14.0.0/icons)
under [CC0](https://github.com/simple-icons/simple-icons/blob/14.0.0/LICENSE.md).

### Online recommendations

| Input | Processing | Output |
|---|---|---|
| Current M3U entries and refresh round | `OnlineRecommender.seeds` picks up to six evenly spread "artist title" queries, rotating on each exhausted refresh. | Seed queries |
| Seed queries | `YouTubeRelatedSongs` (NewPipe) searches each seed, reads its related videos and, when sparse, its `RD` radio mix. Fetches run three at a time and are cached per playlist screen. | Raw uploads per seed |
| Raw uploads, playlist and library index | `OnlineRecommender.rank` cleans "Artist - Title (Official …)" names, drops streams, non-songs and anything owned (video ID in file name, or title plus artist), merges duplicate uploads and scores seed support, related position, playlist artist match and library artist affinity. | Ranked online songs |
| Ranked songs, refresh | `RecommendationBatches` shows eight unseen songs, at most two per artist when alternatives exist. | Visible batch |
| Row tap | `PlaylistRecommendationsViewModel` resolves a progressive audio stream and plays it with `MediaPlayer`, pausing the main player. | Preview |
| + | `RecommendedSongWorker` downloads the recording with `NewPipeDownloader`, saves it through `ImportLibrary`, then appends it to the playlist (resolved by name) under the library configuration lock. | Library file and playlist entry |

`RelatedSongsSource` is the provider port; another source only needs `related`
and `previewStream`. Add jobs use their own WorkManager tag, retry transient
failures twice and show a data-sync notification. Read-only remote playlists do
not show recommendation controls.

Offline unit tests cover library exclusion, upload-name cleaning, duplicate
merging, seed rotation, non-repeating batches and the artist cap. They do not
access YouTube or devices.

### Jobs and synchronization

| Input | Processing | Output |
|---|---|---|
| Shared or pasted links | The registry validates links and submits WorkManager requests. One worker runs at a time; failures do not block later jobs. | Independent Downloads tiles |
| Sync request | The existing worker refreshes the source. Unique pending work suppresses duplicate syncs. | New or reused audio and updated catalog |
| Unique songs in a job | `DownloadBatches` fills rolling slots, default 3 and maximum 10. Each song owns its downloader, staging, extraction thread and connection. | Serialized catalog, tracker and audio checkpoints |
| Cancellation | Owned tasks are stopped and joined before finalization. Local edits and configuration changes share the import lock. | Pending successes remain eligible for publication |
| Download-tile removal | Logical job IDs are hidden in private preferences; Undo restores visibility. | Audio and catalog remain intact |

The workflow receives its source, downloader, library, catalog, cancellation,
progress and timing dependencies. NewPipe Extractor `v0.27.1` is loaded for
imports and comes from JitPack. Java 17 and NIO desugaring support API 26+.

The extractor version is compiled into BuildConfig. Its license is
[GPL-3.0-or-later](https://github.com/TeamNewPipe/NewPipeExtractor/blob/v0.27.1/LICENSE).

### Native playback

| Input | Boundary / operation | Output |
|---|---|---|
| Visible library results or local playlist entries | `PlaybackQueue` snapshots order and the selected occurrence; `PlaybackConnection` creates local MediaItems. | A service-owned queue, independent of screen/search changes |
| Queued local path and captured root | `PlaybackService` resolves one SAF URI on the player's I/O thread through `PlaylistRepository.resolveAudio(root, path)`. No queue-wide document scan. | A local audio source, or a confined file-access error |
| Media3 player/session | The service owns ExoPlayer, audio focus, noisy-device handling and a playback wake lock. MediaSessionService publishes notification and lock-screen controls. | Background playback with Android media controls |
| Visible activity | `PlaybackObserver` attaches listeners and position ticks while started; shared controls render the same service state. | Persistent mini-player or expanded Now Playing |
| Queue edit | The dialog traverses shuffle order and resolves stable occurrence IDs before changes. ItemTouchHelper supports lifted hold-and-drag with shuffle off and left-swipe removal; song selection gives light haptic feedback; full refreshes wait for gestures to finish. | Immediate timeline changes without playlist-file mutation |
| Add to Queue | Song menus create a unique media occurrence and append it to the existing session queue; an empty queue starts the selected song. | Current playback continues uninterrupted |
| Add to playlist | `AddToPlaylistViewModel` captures song/root, lists local destinations off-thread, then checks the root and pending imports under the library configuration lock before using the existing M3U writer. | Deduplicated membership in the selected local playlist |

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
Artwork and metadata retain stable geometry across song changes. Buffering
and file errors overlay the cover instead of inserting rows;
the title reserves two lines and artist/time labels keep their line heights.
`PlayerLayoutTest` checks these anchors across loading/error/metadata changes
in portrait and short landscape layouts without audio or file access.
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

## Playlist providers and canonical metadata

`Playlist` detects provider type without network access. `PlaylistImporter`
validates identity and returns `RemotePlaylist` / `RemoteTrack` records.
`AudiopileApplication` registers adapters for shared UI and worker routing.

Workers inject their owned metadata reader for cancellation and metrics.
See [Setup and contribution](#setup-and-contribution) to add a provider.

| Input | Adapter / transformation | Output |
|---|---|---|
| Public Amazon playlist | `AmazonPlaylistImporter` collects rendered virtual rows in an owned WebView and verifies the advertised count. | Audiopile playlist and ordered tracks, or an incomplete-source failure |
| Public Apple Music playlist | `AppleMusicPlaylistImporter` receives a `PlaylistPageReader`; `ApplePlaylistMetadata` selects the requested playlist's embedded server-data sections, excluding recommendations and rejecting known count mismatches. | The same Audiopile records |
| Public Spotify playlist | `SpotifyPlaylistImporter` reads the requested entity's base64 `initialState`, adapting V2/V3 metadata. A same-playlist embed expands a preview when its ordered prefix and count are consistent. | The same records, retaining the reported total and marking capped lists as partial |
| Public YouTube/Music playlist | `YouTubePlaylistImporter` receives a typed `PlaylistImport` backed by `NewPipeClient`. Available pages are followed; `NewPipePlaylistMetadata` preserves occurrences, uploader attribution and native ID case, skipping invalid/private/deleted entries. | The same records, retaining known source totals and marking incomplete or unknown totals unverified |
| Canonical track | Existing catalog/tracker lookup, direct source-video selection or YouTube matching, bounded retry/download, container tagging and SAF publication. | Original M4A/WebM, tracker/catalog and M3U |

| Metadata | Contract |
|---|---|
| Track identity | Amazon IDs remain unchanged; Apple IDs use `apple:`. Spotify and YouTube IDs use provider prefixes and lowercase hex-encoded native bytes to preserve case. Provider IDs are not interchangeable recording IDs. |
| Track fields | Source ID, title, artist, album, position, duration and source URL are provider-independent. |
| Artwork references | Song and playlist URLs retain source attribution. Optional CSV columns and SQLite v3 round-trip them without changing identity, filename signatures or checkpoints. |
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
| Fetch | Song art precedes the playlist fallback. HTTPS requests have a 15-second deadline, three redirects and a 2 MiB limit. |
| Cache and normalize | A job-owned disk cache coalesces requests and retains normalized images and misses until close. `BitmapArtwork` produces 256x256 JPEGs, quality 85, up to 128 KiB. Cancellation is not cached. |
| New and existing files | M4A uses `covr`; MP3 enrichment adds `APIC` while retaining tags and audio. Existing files use a staged same-path replacement; unsupported MP3 layouts remain unchanged. |
| WebM | Text tags are retained without cover attachments under the [container guidelines](https://www.webmproject.org/docs/container/). |

Artwork failures do not fail audio checkpoints; cancellation propagates.
`artwork_enrich` records the enrichment span.

## Typed workflow actions

WorkManager 2.10.5 includes a
[foreground-service fix](https://developer.android.com/jetpack/androidx/releases/work#2.10.5).
Terminal diagnostics record error codes and types without URLs or messages.

`ImportAction<I, O>` composes typed stages. `ImportWorkflow` publishes in
`finally`, including after cancellation or failure. A publication failure is
suppressed when another failure is already primary.

| Input | Action | Output |
|---|---|---|
| `Request`: typed playlist and retry-only flag | `ImportPlaylistAction` extracts and validates metadata, saves the catalog and appends new occurrences. Retry-only requests use existing catalog metadata. | `Prepared`: catalog playlist and ordered song records |
| `Prepared` | `DownloadSongsAction` reuses or downloads grouped identities in bounded rolling slots and saves per-occurrence results. | `Downloaded`: prepared records and a complete `DownloadSummary` |
| `PublicationRequest`: optional playlist and committed-song snapshot | `PublishPlaylistsAction` publishes pending successes and always attempts portable metadata export. | `Published`: optional playlist and newly published occurrence count |

`ImportContracts` validates stage data; `ImportRun` owns run state, counters
and the committed-audio journal. Actions share the workflow metrics run ID.
Factory-created downloaders close per group; the single-downloader constructor
borrows its caller-owned instance.

M3U and metadata updates use verified staged replacement and previous-document
recovery. Publication journals the original URI and filename. Local edits
repair catalog links and exports when a provider returns a new URI; interrupted
repairs resume on reads. URI aliases preserve active views until deletion.

Checkpoints are per-song. SQLite is the default; CSV and the tracker rewrite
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
is isolated behind `NewPipeDownloader.Extractor`. Offline tests inject this port
and HTTP connections without initializing the SDK or accessing the network.

| Input | Boundary / operation | Output |
|---|---|---|
| Public playlist URL | `PlaylistInfo` plus continuation pages, with typed metadata adaptation | `RemotePlaylist` |
| Recording metadata | `SearchInfo`, capped to five candidates for shared matching | Canonical watch URLs |
| Selected watch URL | `StreamInfo`, progressive audio-only URLs with original/unspecified audio track type | Offered M4A/WebM streams and native bitrates |
| Immutable job preferences | `AudioFormat.select`: highest offered bitrate at/below preference, otherwise lowest above; unknown bitrate last | One matching-container source or explicit unavailable-format failure |
| Source URL and owned staging file | `HttpAudioTransfer` requests 10 MiB ranges from byte zero, validates responses and resumes short transfers within the existing attempt budget | Complete original audio |
| Complete source audio and attribution | Container tags, followed by existing SAF publication | Music-relative tracker entry and portable M3U path |

Preferences use `preferred_audio_format` (default `m4a`) and
`preferred_audio_bitrate` (default `192`), captured once per worker. Invalid
values recover to defaults. Existing catalog/tracker hits reuse audio.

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
| M4A | Android media APIs copy encoded AAC without conversion. Tagging rewrites `moov` while preserving media offsets and unrelated iTunes tags. Fragmented input must first be prepared. |
| WebM | Matroska text tags are appended without moving clusters or cues. |
| MP3 | Existing ID3 attribution remains readable. |

Preparation modifies owned staging only; cancellation preserves the source and
removes partial output. M4A parsing supports ISO and Android QuickTime `meta`.

## Persistence and recovery

| Data | Ownership and recovery |
|---|---|
| SQLite catalog | App-private database scoped by root URI. Bootstrap and migration are transactional; rows retain attempts, local paths and publication checkpoints. |
| CSV catalog | Uses the same portable columns. Individual files use staged replacement; the two-file pair is not transactional. |
| Schema v2 | Adds playlist type and backfills it from URLs. Legacy CSV rows infer missing types. |
| Schema v3 | Adds artwork URLs with empty defaults; old rows remain readable. |
| Schema v4 | Adds `last_synced_at`, an epoch-millisecond timestamp for successful audio reuse/download and playlist publication. Metadata refreshes and failed, partially failed or cancelled jobs preserve it; failed export restores it. |
| Song attempts | Saved before external work. A resumed request keeps its budget; explicit retries receive a new one. |
| M3U | `#AUDIOPILE-KEY` identifies occurrences for idempotent publication. Editing preserves markers and does not retag audio. |
| Tracker | `data/downloaded.json` uses Music-relative paths. Existing entries are trusted; malformed JSON fails. Discovery runs only when both current and legacy trackers are absent. |

`PortableAudioIndex` merges legacy `Music/downloaded.json` into the data-folder
tracker, with current entries winning conflicts. It verifies the staged write
before removing the legacy file; failed migration preserves it.

## Background and storage boundaries

Workers use foreground `dataSync` notifications and cancel their own
connections and extraction threads. Amazon WebViews run on the main looper;
the waiting worker stays off-thread. The library requires a SAF grant.

Import timing remains in memory for the active job and is not exported into the
user's library folder. Old app-generated `import-<UUID>.metrics.json` files are
removed on the next local-playlist refresh.

## Validation

| Check | Coverage |
|---|---|
| Java unit suite | Fake network and storage cover provider adapters, retry, concurrency, recovery, catalog, playlist and song actions, metadata and transfers. No live downloads. |
| `gradle :app:assembleDebugAndroidTest` | Builds the opt-in instrumentation APK without installing it. A synthetic AAC fixture supports media readback, sample, decode, seek and cancellation checks. |
| Python interoperability | From the repository root, `python -m unittest src.tests.test_id3_interop` checks Python consumption of the Java ID3 fixture. |
| Live Amazon acceptance | `AmazonPlaylistImportTest` requires `amazon_playlist_url`; `amazon_expected_count` optionally checks completeness. `amazon_download_first_song=true` downloads to owned temporary cache without publishing to the library. |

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

Artwork checks cover normalization, cover readback, sample preservation,
cancellation, SAF replacement and catalog migration. `BitmapArtworkTest` uses
no files.

File-backed checks require `allow_artwork_files=true`. They create synthetic
audio in a new hidden Music subfolder and a private-cache database, then remove
their own fixtures. Existing songs, playlists and the real catalog remain intact.

After obtaining fixture-cleanup approval, this runs only those artwork checks:

```powershell
$artworkTests = 'com.audiopile.app.importing.audio.BitmapArtworkTest,' +
    'com.audiopile.app.importing.audio.ArtworkFileIntegrityTest,' +
    'com.audiopile.app.data.catalog.ArtworkCatalogMigrationTest'
adb -s $serial shell am instrument -w -e allow_artwork_files true -e class $artworkTests com.audiopile.app.test/androidx.test.runner.AndroidJUnitRunner
```

Use Gradle's `connectedDebugAndroidTest` task only on disposable test devices:
its managed cleanup can uninstall the target application and erase private
settings and download history. Do not use that cleanup on a personal library.

Live provider extraction, actual downloads and OEM background
limits require separate on-device acceptance checks. Compilation and offline
tests alone do not verify those integrations.
