# Audiopile for Android

[Back to Audiopile](../README.md) | [User guide](docs/README.md) | [Development guide](docs/dev.readme.md)

Audiopile is a playlist-first Android library manager. Import public Amazon
Music, Apple Music, Spotify and YouTube Music playlists, edit local M3U playlists,
and play local songs with background audio and system media controls.

## Quick start

Requires Android 8.0 or later. To install without building, open
[Releases](https://github.com/Arka95/audiopile/releases) on the phone and download
the APK. The newest build from `main` is under
[Actions](https://github.com/Arka95/audiopile/actions/workflows/android.yml): open the
latest run while signed in to GitHub and download `Audiopile-<commit>.apk` from
**Artifacts**, where it stays for 30 days.

To build, install JDK 17, Gradle 8.9 and Android
SDK 35; `adb` from Android SDK Platform Tools is needed for command-line
installation. Open `audiopile-app` in Android Studio or configure the SDK in
`local.properties`. This project does not include a Gradle wrapper.

Keep `audiopile-core` beside `audiopile-app`: the build includes it and rebuilds its
jar when needed. From `audiopile-app`, build the debug APK:

```powershell
gradle :app:assembleDebug
```

The APK is written to `app\build\outputs\apk\debug\app-debug.apk`. With a
device connected and USB debugging enabled, install or update it:

```powershell
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

1. Open **Settings > Library location**, tap **Choose**, and select
   or create `Internal storage/Audiopile`.
2. Open **Downloads** (the arrow icon at the top of Playlists), tap **+**, and paste a
   public playlist or audio link. You can also share a link to Audiopile from a
   supported music app, or find a song with **Search**.
3. Follow the import in **Downloads**. Open **Playlists** to browse the result;
   tap a local song to play it in Audiopile. The mini-player stays above bottom
   navigation; tap it for Now Playing, seeking and queue controls.
4. Open **All Songs** to search the Music folder. The **Add songs** picker
   also supports search and keeps selections when you change the query.
5. In a local playlist, scroll below its songs to **Recommended for this playlist**.
   Its ordered suggestions persist when you reopen it; **Refresh** advances the
   list. Preview a suggestion, swipe left to dismiss it, or use **+** to download
   and append one; its row and notification show download progress.
   The adjacent playlist icon chooses another local destination. Recommendations
   are enabled by default with five songs; change these in **Settings > Recommendations**.
   Displayed suggestions prepare full temporary audio in the background for short local previews.
   See [recommendations](docs/README.md#playlist-recommendations)
   for requirements, retries and limitations.

The library folder must be writable and support document renames. Imports need
internet access; notification permission enables visible background progress.

## Library and imports

**Local Playlists** displays editable M3U/M3U8 files. **Remote Playlists**
displays imported playlists from the CSV files in `data`, including songs that
have not downloaded. Remote Sync refreshes the sources, updates those CSV files
and downloads new songs. Import creates a local playlist once;
later syncs only add new songs to the end of it. Deleted audio can be excluded from
future downloads in `data\blacklisted.csv`. Finish or cancel active downloads
before editing playlists or changing the library location.

```text
Audiopile/
  Music/       Downloaded audio
  Playlists/   Portable M3U playlists
  data/        Remote playlists, blocked songs and download records
```

[The Audiopile folder and its data](../docs/audiopile-core/library-data.md) explains
each file and how to move the library.

The default download preference is M4A at 192 kbps; actual bitrate depends on
available source streams. Settings also offer WebM, optional artwork
and download concurrency. See the [user guide](docs/README.md)
for editing, playback and settings.

Public providers may expose incomplete playlists; Audiopile identifies partial
or unverified totals. For tracks without a direct YouTube video, the initial
match uses the top search result, so check the recording when accuracy matters.
Source page changes and Android background restrictions can also affect imports.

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

**Backed by:** [job submission:35](app/src/main/java/com/audiopile/app/jobs/ImportJobs.java#L35),
[worker composition:37](app/src/main/java/com/audiopile/app/jobs/PlaylistImportWorker.java#L37),
[workflow:20](../audiopile-core/core/src/main/java/com/audiopile/core/importing/ImportWorkflow.java#L20),
[provider registry:88](app/src/main/java/com/audiopile/app/AudiopileApplication.java#L88)
and [library publication:33](../audiopile-core/core/src/main/java/com/audiopile/core/library/ImportLibrary.java#L33).

## Contributing

The [development guide](docs/dev.readme.md) covers module ownership,
provider adapters, build configuration, offline tests and opt-in device checks.
NewPipe Extractor is [GPL-3.0-or-later](https://github.com/TeamNewPipe/NewPipeExtractor/blob/v0.27.1/LICENSE);
redistribution must meet its license obligations.

## Documentation index

| Document | Dev guide | Purpose |
|---|---|---|
| [Android user guide](docs/README.md) | [Android development](docs/dev.readme.md) | Playlist workflows, library formats, implementation and tests |
| [Audiopile core](../docs/audiopile-core/README.md) | [Core development](../docs/audiopile-core/dev.readme.md) | The import and playlist library the app uses, and its command-line program |
| [Library data](../docs/audiopile-core/library-data.md) | [Core development](../docs/audiopile-core/dev.readme.md#saved-data) | The library folder, its files and how to move it |
| [Audiopile project](../README.md) | [Project development](../docs/dev.readme.md) | Project overview and module map |
