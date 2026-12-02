# Audiopile for Android

[Back to Audiopile](../README.md) | [Development guide](../docs/android/dev.readme.md)

Audiopile is a **playlist-first Android library manager**. M3U/M3U8 files own
playlist membership and order. Edit those files through the app, import public
playlists into a local audio library, and open the same portable playlists in
players such as Musicolet.

The **Playlists** tab manages your library; **Downloads** tracks background
imports. SQLite or CSV retains import metadata and recovery checkpoints.
Light and dark themes follow Android's system appearance, with neutral surfaces,
green pill-shaped controls and compact library rows. Playlist details use a
scrolling gradient header; Downloads and Settings share the same typography and
spacing.

## Set up the library

1. The default root is **Internal storage/Audiopile**, matched case-insensitively.
   Existing folder access is reused automatically. On a fresh install, open
   **Settings > Library location**, tap **Allow folder access** and grant Android
   access to that folder.
2. Share a direct public Amazon Music, Apple Music, Spotify or YouTube Music
   playlist link to Audiopile. Imports identify partial lists when only some
   source songs are available.
3. Open **Downloads** to follow the queue, cancel a job, or retry its failed songs.
   One share can contain multiple links; each distinct playlist becomes a job.

Scoped storage requires one Android access grant. Sharing playlists does not open
configuration dialogs; jobs wait for access and network connectivity. The app
creates this layout inside the root:

```text
Internal storage
  Audiopile
    Music
      Example.mp3
    Playlists
      Favourites.m3u
    data
      downloaded.json
      amazonmusic.playlists.csv
      all_songs.partial.csv
```

Audio always goes to this root's `Music` folder, including new downloads.
Existing `music` casing is retained in portable paths. Existing folder names are
recognized case-insensitively. Keep the root unchanged while jobs are queued;
finish or cancel them before switching libraries.

## Portable playlist paths

Put playlist files **directly inside `Audiopile/Playlists`** for detection by
Audiopile. Audio lives in its sibling **`Audiopile/Music`** directory and may
use subfolders.

Paths inside an M3U are relative to the **directory containing that M3U**.
For `Audiopile/Playlists/Favourites.m3u`, this is a complete example:

```m3u
#EXTM3U
#EXTINF:185,Example Artist - Example Song
../Music/Example.mp3
```

`..` moves from `Playlists` to `Audiopile`; `Music/Example.mp3` then selects
the audio file. A nested audio file uses `../Music/Artist/Example.mp3`.
Use forward slashes inside playlist entries, even when copying files from
Windows. Preserve exact filenames, extensions and directory casing.

| File | Path convention |
|---|---|
| `Playlists/*.m3u` or `*.m3u8` | Audio paths relative to `Playlists`, normally `../Music/...` |
| `data/downloaded.json` | Audio paths relative to `Music`, normally `Example.mp3` |
| Catalog CSV `local_path` | The portable playlist path, normally `../Music/...` |

Move or copy the **whole Audiopile folder**, keeping Music and Playlists as
siblings. Moving only an M3U, or renaming its referenced audio without updating
the entry, breaks resolution. These relative paths let another player use the
library without Audiopile's private database.

## Open playlists in Musicolet

1. Allow Musicolet access to local music and include **Audiopile/Music** in its
   music scan. If restricting scanned folders, include the Audiopile root so
   playlist discovery can also reach **Audiopile/Playlists**.
2. Open Musicolet's **Playlists** tab and choose **External playlists**.
3. Browse to **Internal storage > Audiopile > Playlists** and open the `.m3u`
   or `.m3u8` file. Grant folder access if prompted; both the playlist and its
   referenced Music directory must be accessible.
4. Play the external playlist. After Audiopile updates its file, refresh or
   reopen it in Musicolet so the current entries are loaded.

Menu placement and wording can vary by Musicolet version. Its external-playlist
view opens the file-backed playlist; importing tracks into a Musicolet-managed
playlist creates a separate copy. Audiopile updates the external file.
An already loaded playback queue may need to be reopened after a file changes.

If entries are missing, first confirm the audio files exist, their paths resolve
from the M3U's directory, and Musicolet's permissions/scan exclusions allow them.
A successful import with zero playable tracks usually needs those checks.
See the [Musicolet overview](https://krosbits.in/musicolet/) and the
[external-playlist workflow discussion](https://www.reddit.com/r/androidapps/comments/10c72ky/musicolet_bulk_import_playlists/).

## Supported playlist providers

| Provider | Shared links | Metadata adaptation |
|---|---|---|
| Amazon Music | Direct public `music.amazon.in/playlists/...`, `music.amazon.com/user-playlists/...` and supported regional music.amazon hosts | Rendered playlist rows supply song IDs, titles, artists, albums, positions and available durations. |
| Apple Music | Direct public `music.apple.com/<storefront>/playlist/<name>/pl...` links | Embedded public track data supplies the same fields; incomplete known-count lists fail before downloads. |
| Spotify | Direct public `open.spotify.com/playlist/<id>` links, including locale-prefixed and embed URLs | Public page metadata and, when needed, the same playlist's embed supply ordered tracks. Capped lists import the available songs and retain the reported total; embed-only tracks can lack album tags. |
| YouTube / YouTube Music | Public `youtube.com/playlist?list=<id>` and `music.youtube.com/playlist?list=<id>` links, including video links with a playlist `list` parameter | NewPipe Extractor supplies ordered videos and uploader attribution across available pages. Unavailable entries are skipped; known source totals are retained, and the original video is preferred for download. |

Each provider has its own extractor behind a shared interface. All produce the
same Audiopile track model before catalog lookup, source-video selection or YouTube matching, downloads,
tagging and M3U publication. The desktop playlist scanner currently imports
Amazon Music; its downloader can consume the portable CSVs exported by Android.

Spotify can expose only a preview even for a public playlist. For example, a
200-song playlist may expose 30 songs on its public page and 100 in its embed.
Audiopile imports the 100 exposed songs and identifies the playlist as partial:
100 of 200 songs available. If the embed is unavailable, the valid public-page
list can still be imported. Spotify login/API integration is not configured.

For YouTube Music, copy the playlist's link, such as
`https://music.youtube.com/playlist?list=PL5dCVHASbhlwRX3zJdl20Q5MHEpnfayEO`.
The `list` parameter identifies the playlist; the Music homepage alone cannot
select one. Private or deleted videos are omitted, repeated available videos
retain their playlist positions, and an unknown source total remains unverified.

## File formats and metadata conventions

| Asset | Convention |
|---|---|
| Playlists | UTF-8 extended M3U; `.m3u` and `.m3u8` accepted, new imports create `.m3u`. `#EXTINF` stores duration in seconds and the artist/title label. |
| Imported audio | Original M4A/AAC or WebM audio, stored under Music. Default preferences: M4A and 192 kbps. |
| Audio tags | M4A iTunes tags and WebM Matroska tags store title, artist, album and source IDs. Existing ID3v2.3/v2.4 MP3 tags remain readable. |
| Existing local audio | The song picker recognizes MP3, M4A, WebM, AAC, FLAC, WAV, OGG, OPUS, WMA, ALAC, APE and DSF files. Playback support depends on the chosen player. |
| Portable catalog | UTF-8 CSV files in `data`, with the same columns across providers and persistence backends. |
| Download tracker | `data/downloaded.json` records audio paths and attribution; paths remain relative to Music. |

Audiopile also writes `#AUDIOPILE-KEY` comments to imported M3U entries for
idempotent recovery. Other players can ignore these comments. Repeated playlist
occurrences are preserved while a song's audio is downloaded once per identity.

In **Settings > Preferred download settings**, choose the **format** and
**bitrate** from separate dropdowns. Formats are **M4A (AAC)** and **WebM
(Opus/Vorbis)**; bitrate choices are **96, 128, 160, 192, 256 and 320 kbps**.
The next job uses these preferences. Selection takes the highest offered bitrate
at or below the preference, or the lowest above it when necessary. For example,
a source offering only 128 kbps M4A downloads at 128 kbps with the default 192 kbps
preference. AAC samples are losslessly repackaged into a conventional M4A before
tagging, using Android's built-in media APIs. Audio is not re-encoded. An unavailable selected
format is reported explicitly. Existing downloaded audio is reused unchanged.

### Download transfer performance

Audio requests use **10 MiB HTTP ranges from byte zero**, continuing with bounded
ranges until the source is complete. Whole-file YouTube requests were throttled
to about **33 KB/s** in controlled local checks; ranged requests to the same
NewPipe-extracted audio URL transferred much faster. yt-dlp also uses 10 MiB
chunks. FFmpeg handles conversion and does not provide this transfer behavior.

Local Java 17 / NewPipe v0.27.1 measurements on 2026-12-02:

| Transfer | Payload | Transfer time | Average speed |
|---|---|---|---|
| Whole-file request, stopped after the sample window | 0.39 MB, incomplete | 12.07 s | 33 KB/s |
| Production ranged downloader | 5.68 MB, complete | 0.58 s | 9.76 MB/s |
| Production downloader with a forced interruption at 1 MiB, then resume | 5.68 MB, complete | 0.57 s | 9.99 MB/s |
| Production downloader across two chunks | 14.37 MB, complete | 1.42 s | 10.12 MB/s |

MB/KB use decimal units; range sizes use binary MiB. Transfer timings include
connection setup and temporary-file writes, excluding extraction, container preparation, tagging and
library publication. Extraction took 1.80 s for the first recording. Resumed
bytes matched the uninterrupted download by SHA-256; an independent M4A reader
read the completed files' tags and durations. These are local measurements,
not guaranteed Android speeds; device, connection and CDN conditions vary.
Metadata readback alone does not establish playability. The Android integrity
checks also verify encoded AAC sample identity, actual decoding and seeking.

## Import workflow

| Input | Step | Output |
|---|---|---|
| Shared playlist links | Queue independent, durable WorkManager jobs. One playlist runs at a time; cancelling one leaves the others queued. | Downloads-tab jobs |
| Supported public playlist | The provider adapter reads metadata and normalizes it to Audiopile tracks, retaining attribution and repeated occurrences. Refresh appends additions. | Playlist/song catalog |
| Song metadata and catalog/tracker | Reuse completed songs by source ID, or title/artist for metadata-only inputs. Select and download missing recordings in the preferred source container/bitrate. | Tagged original-format files in `Music` |
| Successful downloads, including partial jobs | Publish pending occurrences while preserving existing M3U order and local edits. Export portable metadata. | Updated M3Us, tracker and CSVs |

Each song has at most **three total attempts**, including lookup and download.
Missing matches and age-blocked videos trigger public-audio searches. Transient
failures use bounded backoff; invalid owned sources are quarantined before a
fresh attempt. Rate limits and permanent access/configuration errors stop.
Retrying failed songs starts a fresh attempt and budget, reusing completed audio.
The retry attempt updates the **same Downloads tile**. Only partially or fully
failed jobs offer retry; successful and cancelled jobs do not. Sharing a link
again deliberately creates a separate job.

To start an import inside the app, open **Downloads**, tap the floating **+**,
paste a public playlist link and tap **Download**. Invalid links remain editable.
This uses the same provider detection, job queue and permission handling as
Android sharing.

Swipe **right** on an eligible failed tile to retry using the same logical
record. Swipe **left** on a completed, failed or cancelled tile to remove its
record from Downloads; **Undo** restores it. Removal persists across restarts
and never deletes audio, playlists or catalog checkpoints. Active tiles cannot
be removed.

Open **Settings** from the drawer for the library location, catalog backend and
parallel download limit. The drawer uses the same Audiopile icon as the launcher.
**Max parallel downloads** accepts **1-10**, with a default
of **3**, and applies to the next job. Unique songs run in bounded batches; the
entire batch finishes before another starts. Repeated occurrences share one
download. Playlist jobs remain queued one at a time. Higher limits need enough
free memory and network capacity for overlapping Java extraction and transfers.

Playlist publication also runs after partial failure or cancellation. A failed
file update leaves publication checkpoints pending for recovery on another job.
Totals are shown as unverified when the source does not provide confirmation.
Remote playlist renames keep publishing to the existing linked M3U, preserving
its edited contents.

Imports can continue while Audiopile is minimized. Allow Android notifications
to see the ongoing job notification, open Downloads or cancel the job.
Android background/battery restrictions can affect execution.

## Playlists and persistence

Tap or swipe the **Local Playlists / Remote Playlists** header in any direction
to switch the list below it.
**Local Playlists** lists M3U/M3U8 files with filename sorting. Open one to add
local tracks, remove entries or drag to reorder; edits are saved to its file.
**Remote Playlists** lists imported catalog entries with their provider icons.
Opening one displays its saved catalog songs, including tracks not downloaded
yet. Remote song rows are read-only and have no action menu. Use the share icon
on the right of a remote playlist's header to share its original playlist link.
Local edits and remote catalog membership remain separate.

The header's **Sync icon** refreshes **all supported remote playlists** through
the existing import/download workflow, from either view. Each playlist gets a
background job: refresh its song list, reuse existing audio, download new or
missing songs and publish the local playlist. Repeated Sync taps do not duplicate
an already pending refresh of the same source.

Use a playlist row's **three-dot menu**, or the menu in its detail toolbar, for
**Sync playlist** and **Delete playlist**. Individual sync uses the same download
workflow and skips sources already queued or running. A local playlist needs a
linked imported source. For an unlinked M3U, import its source playlist URL from
Downloads to create a source-linked playlist.

Deletion requires confirmation and affects only the selected view:

| Selected view | Removed | Kept |
|---|---|---|
| Local Playlists | Selected M3U/M3U8 file | Audio, tracker and remote catalog entry; syncing that source can recreate the local playlist |
| Remote Playlists | Selected Audiopile catalog entry and its song occurrences | Local M3Us, audio, tracker and the original playlist on the music service |

Finish or cancel queued downloads before deleting playlists. A local playlist
whose remote catalog entry was deleted needs its source link imported again
before it can sync.

Song rows show title and artist. Each local row's menu offers **Share** (the audio
file), **Remove from playlist** for local playlists, and **Open in folder** (the containing
directory in a compatible file manager). File actions require readable audio
inside the granted Music folder. The playlist header scrolls with the songs;
the back toolbar stays available.
All screens respect the status bar, navigation bar and camera cutout.

**Settings > Catalog persistence** selects **SQLite** (default) or **CSV**.
Switching migrates the current catalog and is disabled during queued jobs.
SQLite uses two application tables: `playlists` and attributed song occurrences
in `songs`. Its catalog is scoped to the selected root. The playlist's provider
type is stored explicitly alongside its source URL; existing SQLite catalogs
are migrated without removing playlists, songs or download checkpoints.

Both backends publish `data/amazonmusic.playlists.csv` and
`data/all_songs.partial.csv`. A new SQLite library can import these existing
files. Keep these alongside the Music and Playlists folders when transferring
a library. The CSV pair is written one file at a time.

## Audio tags and desktop interchange

Existing desktop MP3s use ID3v2.3: title (`TIT2`), artist (`TPE1`), album (`TALB`),
source song ID (`TXXX:song_id`) and recording URL (`TXXX:youtube_url`).
The app reads these fields from ID3v2.3/v2.4 files. The song picker uses tag
titles/artists; path-only playlist entries use tags when available, retaining
filename fallback for untagged files. Editing a playlist does not retag audio.
New Android M4A files use standard iTunes title/artist/album tags and freeform
`com.apple.iTunes:song_id` / `youtube_url` fields. WebM uses Matroska
`TITLE`, `ARTIST`, `ALBUM`, `SONG_ID` and `YOUTUBE_URL` text tags.

`data/downloaded.json` has the same Music-relative paths and song-object format as
Python. Existing entries are authoritative, including entries whose files are
missing. Only an absent tracker triggers discovery from existing MP3, M4A and WebM tags;
malformed trackers fail instead of silently redownloading.

Existing `Music/downloaded.json` records migrate into the data-folder tracker on
the next import. Both files are merged if present, with data-folder entries
winning path conflicts. The old file is removed only after the new tracker is
written and verified. For the desktop downloader, which still keeps its tracker
inside Music, copy the Android tracker to `Music/downloaded.json` before resuming.

Existing Amazon IDs remain unchanged; Apple IDs use `apple:<catalog-id>` and
Spotify IDs use `spotify:<hex-encoded-native-id>` to avoid provider collisions
and preserve case-sensitive Spotify IDs in portable indexes.
CSV columns, tracker structure, filename signatures
and legacy MP3 ID3 fields remain compatible with Python. Preserve the tracker
when moving new M4A/WebM audio to the desktop; desktop tag-only rebuilding is MP3-based.
Identified tracks from different
providers are not automatically treated as the same recording. The portable
playlist CSV retains its existing `amazonmusic.playlists.csv` filename.

For desktop use, copy the library and pass the Android CSV paths explicitly to
the Python commands documented in the [root guide](../README.md).
Desktop playlist regeneration replaces matching M3Us; use it deliberately.

## Build and installation

Requires JDK 17, Gradle 8.9 and Android SDK 35. From this directory:

```powershell
gradle :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
```

This runs offline Java units, creates a debug APK and checks Android lint.
The delivery copy is `audiopile-debug.apk`; Android 8.0/API 26 is the minimum.
APK/build outputs are Git-ignored. NewPipe Extractor is Java-based; the APK
contains no bundled Python or FFmpeg runtime.
Internet is needed for imports. Notification permission enables visible download
notifications; storage uses persisted SAF grants without broad file access.
The extractor version is pinned in the build. Service compatibility fixes arrive
through app updates. NewPipe Extractor is licensed under
[GPL-3.0-or-later](https://github.com/TeamNewPipe/NewPipeExtractor/blob/v0.27.1/LICENSE);
redistribution must meet its license obligations.

Public-page parsing depends on provider page structure and visibility. Select a
writable local provider supporting document rename for recoverable metadata
replacement.

## Documentation index

| Document | Dev guide | Purpose |
|---|---|---|
| [Audiopile project](../README.md) | [Project development](../dev.readme.md) | Desktop setup, commands and portable-library interchange |
| This guide | [Android development](../docs/android/dev.readme.md) | Playlist-first Android usage, providers, formats and player integration |
