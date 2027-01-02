# Audiopile core

`core` is a platform-independent Java 17 library that imports a playlist or audio link into a music library. It reads the
playlist from its provider, downloads and tags each Track's Audio, records the Track in a playlist Store and
publishes an M3U playlist file. It has no Android, JDBC or desktop-graphics dependency, so the same code runs on a
desktop JVM (through [`core-cli`](#try-it-with-the-command-line)) and inside the Android app.

**Start with [The Audiopile folder and its data](library-data.md)** to understand what a library contains, how its files
refer to each other and how to move it between devices.

Related documents: [project README](../../README.md) | [core developer guide](dev.readme.md) |
[Android app guide](../../audiopile-app/docs/README.md)

## What it does

| Input | Step and responsibility | Output |
|---|---|---|
| Playlist link (Spotify, Apple Music, Amazon Music or YouTube) | **Import playlist**: choose the provider importer, read the playlist and its Tracks, validate them, save the playlist and add newly found Tracks to the Store. A retry-only run skips the provider and reuses the stored Tracks. | Playlist and Track rows in the Store |
| Tracks that have no Audio yet | **Download audio**: find a matching YouTube Audio candidate for each Track, download it, repackage it as a single-track M4A (or keep WebM), write the title, artist, album, album artist, genre and CoverArt tags that are known, and save the file in the library. Each Track's result is saved as soon as it is known, so an interrupted run can resume. | Audio files in the library's `Music` folder; per-Track outcome in the Store |
| Downloaded Tracks | **Publish playlists**: write the playlist's M3U file, reconcile the audio index with the Store, and record the sync time when every Track succeeded. This step also runs after a failure or cancellation, so Audio that was downloaded is never left unpublished. | `Playlists/<name>.m3u` file |

The run returns an `ImportWorkflow.Report` with counts of downloaded, reused and failed Tracks, and calls an
`IProgressListener` and a metric-event consumer while it works.

A Track whose download is refused with HTTP 403 (`access_denied`) is retried with a newly extracted stream link for the
same video (a 403 is usually a bad link, not a bad video); if the same video is refused again, another search result is
used. A Track that needs sign-in (`auth_required`) is retried with another search result. Each Track gets up to three
attempts before it is reported as failed.

### Details each provider gives

| Provider | Album | Album artist | Genre |
|---|---|---|---|
| Amazon Music | Yes | No | No |
| Apple Music | Yes | Yes | Yes |
| Spotify | Yes | No | No |
| YouTube | Official audio only | No | No |

A Track without an album gets the one named by the YouTube video it is downloaded from, when that video is official
audio. `EnrichmentJob` can fill what is still missing.

### Import one audio

`AudioImportJob` imports a link to a single Audio. The provider importer decides whether a link names a playlist or one
Audio (`LinkType`).

| Input | Step and responsibility | Output |
|---|---|---|
| Audio link | Read the title, artist and provider ID, then look for the same Audio in the library by the rules playlist imports use. Existing Audio without CoverArt gets it when CoverArt is enabled. | The existing file, or none |
| Audio that is not in the library | Download it with the same retries as a playlist Track, tag it and save it | Audio file in `Music` |

The result holds the Track details, the library path and whether the file was reused. The playlist Store is unchanged.

### Fill missing details

`EnrichmentJob` completes audio that is already in the library with details from
[MusicBrainz](https://musicbrainz.org/) and the [Cover Art Archive](https://coverartarchive.org/).

| Input | Step and responsibility | Output |
|---|---|---|
| Audio files in the library | Look up each file by title, artist and length, then add its cover, genre, album and album artist where they are blank. Tags that already have a value are kept. | Updated files and a count per outcome |

The host decides whether covers are added; the text details are always filled. M4A and MP3 files can hold all four
details; WebM files get the text tags. FLAC, OGG, Opus and WAV files are reported as
unsupported. The run stops with a reason when MusicBrainz cannot be reached or refuses the lookup.

### Import several playlists as one job

`MultiPlaylistImportJob` imports a list of playlist links as one job. A Track that appears in several playlists is
downloaded once, and every playlist that contains it is published with that Audio.

| Input | Step and responsibility | Output |
|---|---|---|
| Playlist links | **Parse**: read each link in order and stage its playlist and Tracks with the time it took. A link that cannot be read is recorded and skipped; the other links continue. | Staged playlists, per-playlist parse time |
| Staged playlists | **Store**: save each playlist and its new Tracks through the same step as a single import. | Playlist and Track rows in the Store |
| Distinct Tracks | **Download**: page through the distinct Tracks of all playlists, download each once and save the result for every occurrence. | Audio files; per-Track outcome in the Store |
| Stored playlists | **Publish**: write each playlist's M3U file, even after a failure or cancellation. | `Playlists/<name>.m3u` files |

```java
MultiPlaylistImportJob.Report report = new MultiPlaylistImportJob(host, options, developerOptions)
        .run(urls, cancellation, progressListener, metricEvents::add);
```

The report holds the job status, one outcome per playlist, the distinct Track and occurrence counts, and the parse,
download and total times. The status is `COMPLETED`; `PARTIAL` when a playlist could not be imported or a Track
failed to download; a cancelled or failed job throws (after publishing what was downloaded) and is recorded as
`CANCELLED` or `FAILED` when performance stats are on.

### Developer options

`DeveloperOptions` holds two opt-in switches, both off by default.

| Switch | Effect when on | Databases it opens |
|---|---|---|
| Database staging (`databaseStaging`) | Keep the parsed playlists in a database instead of in memory, so very large jobs need little memory. The job's rows are deleted when it ends, also after a failure or cancellation. | `import-staging.sqlite` |
| Performance stats (`recordPerformance`) | Record one summary per job and one row per download attempt, including the full failure trace of a failed job. Stats are kept for 7 days and then deleted. | `performance-stats.sqlite` |

When a switch is off its database is never opened. When either is on, the start of a job also recovers earlier jobs
that were interrupted: a job still `RUNNING` after 24 hours is marked `ABANDONED` and its staged rows are deleted.

## Vocabulary

| Term | Meaning |
|---|---|
| Audio | The sound file of one Track |
| Track | One playlist entry and its data: title, artist, provider ID and link, CoverArt link |
| CoverArt | The picture of a Track or a playlist |
| Store | The saved list of playlists and Tracks, kept as two CSV files in the library root |
| Library root | The folder that holds `Music`, `Playlists` and `data`; see [its structure](library-data.md#folder-structure) |
| Host | The application that embeds core and supplies the platform pieces |

## Prerequisites

- JDK 17 and Gradle 8.9 (the project has no Gradle wrapper).
- Network access to the playlist provider and to YouTube for real imports. The tests use fakes and need no network.

## Use it from code

`PlaylistImportJob` is the single entry point. A host creates it with its platform pieces and the per-run options,
then calls `run`.

```java
PlaylistImportJob.Host host = new PlaylistImportJob.Host(
        libraryRoot, storeDatabases,
        PlaylistImportJob.Host.NO_BROWSER, workDirectory);
PlaylistImportJob.Options options = new PlaylistImportJob.Options(
        audioSettings, 3, false);
ImportWorkflow.Report report = new PlaylistImportJob(host, options)
        .run(url, cancellation, progressListener, metricEvents::add);
```

| Host piece | Interface | Responsibility |
|---|---|---|
| Library folder | `ILibraryRoot` | Read and write the `Music`, `Playlists` and `data` files |
| Store databases | `IStoreDatabases` and `ISqlDatabase` | Open the import-staging and performance-stats SQLite databases and run SQL (only needed when a developer option is on) |
| Browser | `IBrowserSession.IFactory` | Render Amazon Music pages; pass `Host.NO_BROWSER` to reject Amazon links |
| Work folder | `File` | Temporary files for downloads |

`core-cli` contains complete reference implementations of these pieces for a desktop.

## Try it with the command line

Build the command-line program from the `audiopile-core` folder. This compiles `core` and `core-cli` and creates a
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
| `--format m4a\|webm` | Audio file format |
| `--bitrate <number>` | Audio bitrate in kbit/s; must be one of the supported values |
| `--parallel <number>` | Number of Tracks downloaded at the same time |
| `--cover-art` | Embed CoverArt in the Audio file |
| `--retry-only` | Skip the provider and retry only the Tracks that failed before |
| `--verbose` | Print progress for every Track |
| `--state-dir <folder>` | Folder for the Store databases and saved state; default `~/.audiopile-cli` |

Amazon Music links are rejected by the command-line program because it provides no browser. Import them in the Android
app; the library folder can then be used on either.

Import several playlists as one job. Links can be given on the command line, read from a text file (one link per
line; blank lines and lines starting with `#` are ignored), or both:

```
core-cli\build\install\core-cli\bin\core-cli.bat import-many <url> <url> --file links.txt --root .\Audiopile --database-staging --record-performance
```

`import-many` takes the same options as `import` except `--retry-only`, plus:

| Option | Meaning |
|---|---|
| `--file <links.txt>` | Read playlist links from a text file |
| `--database-staging` | Keep parsed playlists in the `import-staging` database instead of in memory |
| `--record-performance` | Record job and download timings in the `performance-stats` database for 7 days |

It prints the status, one line per playlist and the totals, and exits with 0 only when the job is `COMPLETED`.
Both databases are created in `--state-dir`.

## Run the tests

From the `audiopile-core` folder, this runs the unit tests of both modules and the two build guards (no Android SDK
and no package cycles):

```
gradle :core:test :core-cli:test :core:checkPlatformNeutral :core:checkPackageDependencies
```
