# Android app development

[App guide](README.md) | [Project development](../dev.readme.md) | [Back to Audiopile](../../README.md)

How the app is divided, how its screens, player and background jobs work, and how to test it.

| Topic | Page |
|---|---|
| Building and releases | [Project development](../dev.readme.md) |
| Sound processing | [Equalizer](equalizer.md#how-it-works) |
| Suggestions for a playlist | [Recommender](recommender.md#how-it-works) |
| Importing and downloading | [Core: importing](../audiopile-core/importing.md) |
| Playlist rules and tags | [Core: playlists and audio tags](../audiopile-core/metadata.md) |

## Architecture

```mermaid
%%{init: {"flowchart": {"wrappingWidth": 1100}}}%%
flowchart TB
    subgraph MAIN[" "]
        direction LR
        Link["Shared or pasted<br/>playlist or audio link"]:::ext --> Jobs["WorkManager<br/>import job"]:::msg
        Jobs --> Flow["Import workflow"]:::svc
        Flow --> Providers["Playlist adapters"]:::svc
        Providers --> Sources["Public playlist<br/>providers"]:::ext
        Flow --> Audio["NewPipe audio<br/>download"]:::svc
        Flow --> Catalog[("CSV<br/>catalog")]:::store
        Flow --> Library[("Music, M3U<br/>and metadata files")]:::store
    end
    MAIN ~~~ SUM
    SUM["<b>Figure - Android import.</b><br/><b>How to read:</b> Follow the link through the job and workflow. Purple: external input/provider; orange: job; blue: app logic; green: storage.<br/><b>Summary:</b> Provider metadata and downloaded audio become catalog entries and portable library files. Backed by the source links below."]:::caption
    style MAIN fill:none,stroke:none;
    classDef ext fill:#e6dcff,stroke:#6b46c1,color:#2d1b52;
    classDef msg fill:#ffe6cc,stroke:#dd6b20,color:#5a2d02;
    classDef svc fill:#cfe3ff,stroke:#2b6cb0,color:#0b2545;
    classDef store fill:#d6f5df,stroke:#2f855a,color:#12351f;
    classDef caption fill:#f7f7f7,stroke:#999,color:#222,font-size:16px;
```

**Backed by:** [`ImportJobs`](../../audiopile-app/app/src/main/java/com/audiopile/app/jobs/ImportJobs.java),
[`PlaylistImportWorker`](../../audiopile-app/app/src/main/java/com/audiopile/app/jobs/PlaylistImportWorker.java),
[`ImportWorkflow`](../../audiopile-core/core/src/main/java/com/audiopile/core/importing/ImportWorkflow.java),
[`AudiopileApplication`](../../audiopile-app/app/src/main/java/com/audiopile/app/AudiopileApplication.java) and
[`ImportLibrary`](../../audiopile-core/core/src/main/java/com/audiopile/core/library/ImportLibrary.java).

## Packages

Packages are under `com.audiopile.app`. Rules about playlists and library files belong in core; the app supplies file access,
background jobs and screens.

| Package | Responsibility |
|---|---|
| `host` | Supplies what core needs from Android: the library folder, databases, saved state and a browser |
| `importing.providers.youtube` | Finds related songs for the recommender |
| `data.storage` | Opens the library folder, indexes songs, and reads and changes playlists |
| `jobs` | Background downloads, syncs, refreshes and filling missing details |
| `playback` | Queue, player service and online songs |
| `audio.dsp`, `audio.eq` | Equalizer |
| `recommendations` | Recommender, and online search (`YouTubeSongSearch`) |
| `ui` | Screens, in one package each, with shared parts in `ui.common` |

## Screens

`MainActivity` shows Playlists, All Songs, Folders and Search inside one frame owned by `NavigationActivity`, so the bottom
navigation and mini-player stay in place when the content changes.

| Screen | Main classes |
|---|---|
| Playlists and an open playlist | `MainViewModel`, `PlaylistRows`, `PlaylistTrackList`, `PlaylistActions` |
| All Songs, and its groups | `LibraryTracksContent`, `LibraryBrowseActivity`, `LibraryGroups` |
| Folders | `LibraryFoldersContent`, `LibraryFolderAdapter` |
| Search | `SongSearchContent`, `YouTubeSongSearch` |
| Downloads | `DownloadsActivity`, `DownloadJobAdapter` |
| Now Playing | `NowPlayingActivity`, `NowPlayingGestures` |

Keep these rules when changing a screen:

- **Lists** share the `item_track` row and one song index, so opening a folder or group does not scan storage.
- **The playing song** is followed by entry, because a playlist can contain the same song twice (`PlayingTrackRows`).
- **Merging** by dragging only chooses the two playlists (`PlaylistMergeDrag`); core does the merge.
- **Refresh** makes the remote song lists match the provider: additions, removals, titles and order. **Sync** adds new songs
  and downloads them, and removes only blocked ones. Both ask before starting.
- **Song covers** are cached in memory and on disk until the audio file changes (`LocalCoverArtLoader`). Playlist covers are
  bundled pictures (`PlaylistCoverArt`); [cover art](cover-art.md) explains how to add one.
- **Dialogs and menus** use `UiPrompts`, and vibration uses `TapFeedback`.
- **Touch targets** are at least 48dp, even when a button looks smaller.
- **Landscape** puts the header, mini-player and navigation on the left and the list on the right (`LandscapeNavigation`).

## Playback

`PlaybackService` owns the player, so music continues when screens close. It uses Media3 ExoPlayer; Android's media session
supplies the notification, lock screen and headset controls.

| Input | Step and responsibility | Output |
|---|---|---|
| Tapped song and its list | `PlaybackQueue` copies the order and remembers the tapped entry | A queue that later list changes do not affect |
| Queue | `PlaybackConnection`, shared by all screens, sends it to the service | Playing queue |
| Library song | The service finds its file only when it is needed | Audio, or an error for that song |
| Online song | `StreamLinks` gets a temporary link and `SongDataSource` reads it in parts, because YouTube slows down whole-file requests | Audio, with nothing saved |
| Player state | `PlaybackObserver` updates the visible screen | Mini-player and Now Playing |

- Queue changes never change a playlist file.
- Sharing, adding to a playlist and opening another player first check that the library folder has not changed.
- The queue is not saved when Android ends the app.

## Background jobs

Android's WorkManager runs the jobs, so they continue after the app closes.

| Job | Started by | What it runs |
|---|---|---|
| `PlaylistImportWorker` | A playlist link, or Sync in one remote playlist | Core's `PlaylistImportJob` |
| `MultiPlaylistImportWorker` | Sync all remote playlists | Core's `MultiPlaylistImportJob`, leaving out playlists with their own unfinished job |
| `AudioImportWorker` | A song link | Core's `AudioImportJob`, then adds the song to Favourites |
| `RecommendedSongWorker` | Adding a recommended song | See [Add a song](recommender.md#add-a-song) |
| `FillDetailsWorker` | Fill missing details, and single or recommended songs just downloaded | Core's `EnrichmentJob`, then refreshes the index and covers |
| `PlaylistRefreshWorker` | Pulling down a list | Reads the library again, or core's `RemoteStoreRefresh` for remote playlists, which has a row in Downloads |

- **One download job at a time.** They share one thread. Remote refresh has its own, because it mostly waits for providers.
- **One lock for changes.** Jobs, playlist edits and a change of library folder use the same lock. Remote refresh takes it
  only while listing and saving playlists.
- **Remote refresh** reads several playlists at once, as many as the parallel downloads setting, and saves them one
  after another. It can still take minutes, so it shows a notification like the download jobs: Android stops
  jobs without one sooner, for example when the phone is warm. If it is stopped anyway, or retried, it reads only the
  playlists not updated since it was asked for.
- **Small input.** WorkManager limits a job's input to 10 KB, so Sync all reads its links from the CSV file.
- **Identity.** A `job:` tag connects every attempt with its row in Downloads. A retry keeps the tag.
- **Stopping** closes the job's connections without interrupting its thread, so a file being written is finished or restored.
- **Filling a playlist** runs 20 songs at a time as separate jobs with a shared tag, so downloads can run in between.

## Library access

Android opens the chosen folder through its Storage Access Framework, which is slow for many small reads. These classes avoid
repeated work:

| Input | Step and responsibility | Output |
|---|---|---|
| `Playlists` folder | `FolderListing` reads it in one query. `PlaylistRecovery` finishes or undoes interrupted writes | Current files |
| Playlist files | `ParsedFileCache` keeps a playlist until its file changes | Songs and counts |
| CSV files | `RemotePlaylistRepository` reads them again only when they change | Remote playlists |
| `Music` folder | `LibraryScanner` reads tags of new or changed files only | Song index |

The song index is an SQLite database in the app's private storage and can be rebuilt from `Music`. If a subfolder cannot be
read its songs stay in the index; if `Music` cannot be read the scan fails.

`AudioDeletion` and `AudioDownloadState` delete a song from playlists, CSV files and records before deleting the audio, and
restore the earlier steps after a failure.

Temporary files left behind when Android stops the app are removed by a later import or cover change, once they are a day old.

## Download timings

Each download job writes its timings to the Android log, and its last ten reports to `cache/import-metrics`, without song
names or links. [The names](../audiopile-core/importing.md#timing-names) are listed in the importing guide.

Show recent timings from a connected phone:

```powershell
adb logcat -d -s AudiopileMetrics
```

List the saved reports:

```powershell
adb shell run-as com.audiopile.app ls cache/import-metrics
```

## Tests

Unit tests are in `app/src/test` and use fakes for the network and storage. From `audiopile-app`, this runs them and checks
Android lint:

```powershell
gradle :app:testDebugUnitTest :app:lintDebug
```

### Tests on a phone

Tests in `app/src/androidTest` check layouts, playback, covers and the Amazon page reader. Finish downloads first. These
commands build both APKs, install them without removing the app's data, and run one test class:

```powershell
gradle :app:assembleDebug :app:assembleDebugAndroidTest
adb install -r app\build\outputs\apk\debug\app-debug.apk
adb install -r -t app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk
adb shell am instrument -w -e class com.audiopile.app.importing.audio.AudioContainerIntegrityTest com.audiopile.app.test/androidx.test.runner.AndroidJUnitRunner
```

| Test | Extra option | What it uses |
|---|---|---|
| `CoverArtFileIntegrityTest` | `-e allow_artwork_files true` | Creates and removes its own files in a hidden folder in `Music` |
| `NativePlaybackTest` | `-e allow_local_playback true` | Plays songs from your library aloud |

Use `gradle connectedDebugAndroidTest` only on a test phone. It can uninstall Audiopile and delete its settings.

## Licenses

| Component | License |
|---|---|
| [NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor/blob/v0.27.1/LICENSE), included in the APK | GPL-3.0-or-later; anyone sharing the APK must meet its terms |
| [Simple Icons 14.0.0](https://github.com/simple-icons/simple-icons/tree/14.0.0/icons), provider badges | [CC0](https://github.com/simple-icons/simple-icons/blob/14.0.0/LICENSE.md) |
| Amazon Music icon | From its [Google Play listing](https://play.google.com/store/apps/details?id=com.amazon.mp3) |
