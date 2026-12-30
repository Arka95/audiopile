# Audiopile core

`core` is a platform-independent Java 17 library that imports a playlist link into a music library. It reads the
playlist from its provider, downloads and tags each Track's Audio, records the Track in a playlist Store and
publishes an M3U playlist file. It has no Android, JDBC or desktop-graphics dependency, so the same code runs on a
desktop JVM (through [`core-cli`](#try-it-with-the-command-line)) and, once adopted, inside the Android app.

Related documents: [project README](../../../README.md) | [core developer guide](dev.readme.md) |
[Android app guide](../../docs/README.md)

## What it does

| Input | Step and responsibility | Output |
|---|---|---|
| Playlist link (Spotify, Apple Music, Amazon Music or YouTube) | **Import playlist**: choose the provider importer, read the playlist and its Tracks, validate them, save the playlist and add newly found Tracks to the Store. A retry-only run skips the provider and reuses the stored Tracks. | Playlist and Track rows in the Store |
| Tracks that have no Audio yet | **Download audio**: find a matching YouTube Audio candidate for each Track, download it, repackage it as a single-track M4A (or keep WebM), write the title, artist and CoverArt tags, and save the file in the library. Each Track's result is saved as soon as it is known, so an interrupted run can resume. | Audio files in the library's `Music` folder; per-Track outcome in the Store |
| Downloaded Tracks | **Publish playlists**: write the playlist's M3U file, export the Store to portable CSV files when the Store is SQLite, and record the sync time when every Track succeeded. This step also runs after a failure or cancellation, so Audio that was downloaded is never left unpublished. | `Playlists/<name>.m3u` file and portable playlist files |

The run returns an `ImportWorkflow.Report` with counts of downloaded, reused and failed Tracks, and calls an
`IProgressListener` and a metric-event consumer while it works.

## Vocabulary

| Term | Meaning |
|---|---|
| Audio | The sound file of one Track |
| Track | One playlist entry and its data: title, artist, provider ID and link, CoverArt link |
| CoverArt | The picture of a Track or a playlist |
| Store | The saved list of playlists and Tracks, kept as CSV files or an SQLite database |
| Library root | The folder that holds `Music`, `Playlists` and `data` |
| Host | The application that embeds core and supplies the platform pieces |

## Prerequisites

- JDK 17 and Gradle 8.9 (the project has no Gradle wrapper).
- Network access to the playlist provider and to YouTube for real imports. The tests use fakes and need no network.

## Use it from code

`PlaylistImportJob` is the single entry point. A host creates it with its platform pieces and the per-run options,
then calls `run`.

```java
PlaylistImportJob.Host host = new PlaylistImportJob.Host(
        libraryRoot, storeDatabases, stateStore,
        PlaylistImportJob.Host.NO_BROWSER, workDirectory);
PlaylistImportJob.Options options = new PlaylistImportJob.Options(
        PlaylistStores.Backend.SQLITE, audioSettings, 3, false);
ImportWorkflow.Report report = new PlaylistImportJob(host, options)
        .run(url, cancellation, progressListener, metricEvents::add);
```

| Host piece | Interface | Responsibility |
|---|---|---|
| Library folder | `ILibraryRoot` | Read and write the `Music`, `Playlists` and `data` files |
| Store databases | `IStoreDatabases` and `ISqlDatabase` | Open the SQLite Store and run SQL (not needed for the CSV Store) |
| Small saved state | `IStateStore` | Remember values such as the last portable export between runs |
| Browser | `IBrowserSession.IFactory` | Render Amazon Music pages; pass `Host.NO_BROWSER` to reject Amazon links |
| Work folder | `File` | Temporary files for downloads |

`core-cli` contains complete reference implementations of these pieces for a desktop.

## Try it with the command line

Build the command-line program from the `audiopile-app` folder. This compiles `core` and `core-cli` and creates a
runnable script:

```
gradle :core-cli:installDist
```

Run an import. This reads the playlist, downloads its Audio into the `Audiopile` folder and publishes the M3U file:

```
core-cli\build\install\core-cli\bin\core-cli.bat import <playlist-url> --root .\Audiopile
```

| Option | Meaning |
|---|---|
| `--root <folder>` | Library folder (required) |
| `--backend sqlite\|csv` | Store type; default is SQLite |
| `--format m4a\|webm` | Audio file format |
| `--bitrate <number>` | Audio bitrate in kbit/s; must be one of the supported values |
| `--parallel <number>` | Number of Tracks downloaded at the same time |
| `--cover-art` | Embed CoverArt in the Audio file |
| `--retry-only` | Skip the provider and retry only the Tracks that failed before |
| `--verbose` | Print progress for every Track |
| `--state-dir <folder>` | Folder for the Store databases and saved state; default `~/.audiopile-cli` |

Amazon Music links are rejected by the command-line program because it provides no browser.

## Run the tests

From the `audiopile-app` folder, this runs the unit tests of both modules and the two build guards (no Android SDK
and no package cycles):

```
gradle :core:test :core-cli:test :core:checkPlatformNeutral :core:checkPackageDependencies
```
