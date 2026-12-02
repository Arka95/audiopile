# Android user guide

[Back to Audiopile](../../README.md) | [Android quick start](../../audiopile-app/README.md) | [Development guide](dev.readme.md)

Audiopile imports public playlists into a portable music library and edits
local M3U playlists. See the [quick start](../../audiopile-app/README.md) to
build the app and import your first playlist.

## Import playlists

Paste a link using **Downloads > +**, or share it to Audiopile. Multiple
distinct links in one share create separate jobs. Jobs wait for folder access
and network connectivity; playlist jobs run one at a time.

| Provider | Supported public links and availability |
|---|---|
| Amazon Music | Direct `music.amazon` playlist and user-playlist links on supported regional hosts. |
| Apple Music | `music.apple.com/<storefront>/playlist/...` links. Known incomplete lists fail before downloads. |
| Spotify | `open.spotify.com/playlist/<id>` links, including locale and embed links. Public pages may expose only a preview; available tracks and the reported total are retained. |
| YouTube / YouTube Music | Playlist links with a `list` parameter, including video links with playlist context. Unavailable videos are skipped. |

The Downloads screen shows partial or unverified source totals. Failed songs
can be retried on the same job tile; successful and cancelled jobs cannot.
Swipe an eligible failed tile right to retry, or swipe a finished tile left to
remove its record; Undo restores it. Removing a record does not delete library
files. Each song has at most three attempts per job; retry starts a fresh budget.

Audiopile reuses attributed audio by source ID, or by title and artist when no
source ID is available. YouTube playlist videos use their source video first;
other sources initially use the top YouTube search result. Matching is
heuristic, so check the selected recording if accuracy matters.

## Find songs

Open **All Songs** from the bottom navigation or drawer to browse local audio
in the library's Music folder. Search filters song names and file paths as you
type, ignoring case. Clear the query to show the full library. Tap a song to
open it in your Android music player.

Inside a local playlist, **Add songs** opens the same searchable library with
checkboxes. Selected songs stay selected when hidden by another search. Use
**Add selected** to add the complete selection, or Back to cancel.

## Manage playlists

Use the home dropdown to choose **Local Playlists** or **Remote Playlists**.
Local playlists are M3U/M3U8 files: open one to add, remove or reorder songs.
Tap a song to open it in a compatible player; its menu offers sharing and
opening its folder. Remote playlists show catalog occurrences, including
undownloaded songs, and are read-only.

Use the header Sync button to refresh all supported remote playlists, or a
playlist's menu to sync it individually. Refresh appends source additions;
existing local edits and order are retained. A local playlist must be linked to
an imported source to sync. Finish or cancel downloads before editing or
deleting playlists.

| Deletion | Removed | Kept |
|---|---|---|
| Local playlist | Selected M3U/M3U8 file | Audio, tracker and remote catalog entry |
| Remote playlist | Catalog entry and its song occurrences | Local M3U, audio, tracker and source-service playlist |

## Settings and formats

| Setting | Behavior |
|---|---|
| Library location | A writable folder with `Music`, `Playlists` and `data` subfolders. Finish or cancel queued jobs before changing an established root. |
| Catalog persistence | SQLite by default, or CSV. Switching migrates the catalog and is disabled during queued jobs; both export portable CSVs. |
| Max parallel downloads | 1-10, default 3. Applies to the next job; a free slot starts the next unique song. |
| Preferred download settings | M4A or WebM, with 96, 128, 160, 192, 256 or 320 kbps preferred. Default: M4A / 192 kbps. |
| Download album art | Off by default. When enabled, available source artwork is embedded in new M4A files and can fill missing covers in existing M4A/MP3 files on sync. |

The selected bitrate is the highest available at or below the preference, or
the lowest above it. An unavailable format is reported; existing audio is
reused. AAC is repackaged into M4A without re-encoding. WebM retains text tags
without embedded artwork. Missing artwork does not fail a song.

The song picker recognizes MP3, M4A, WebM, AAC, FLAC, WAV, OGG, OPUS, WMA,
ALAC, APE and DSF; playback depends on the selected player. New imports use
M4A or WebM with title, artist, album and source attribution. Existing MP3
ID3v2.3/v2.4 tags are readable.

## Portable library

Keep the entire library together when copying it between devices:

```text
Audiopile/
  Music/                 Audio, optionally in subfolders
  Playlists/             M3U/M3U8 files
  data/downloaded.json   Music-relative download tracker
  data/amazonmusic.playlists.csv
  data/all_songs.partial.csv
```

Place playlists directly in `Playlists`. Paths are relative to the playlist
file and use forward slashes:

```m3u
#EXTM3U
#EXTINF:185,Example Artist - Example Song
../Music/Example.mp3
```

Preserve filenames and directory casing. Imported entries also carry
`#AUDIOPILE-KEY` comments for recovery; other players can ignore them.
Repeated playlist occurrences are retained while audio is reused.

### Open in Musicolet

1. Allow Musicolet access to the Audiopile root and include its `Music` folder
   in the music scan.
2. Open **Playlists > External playlists**, browse to `Audiopile/Playlists`,
   and open the M3U/M3U8 file.
3. Refresh or reopen the external playlist after Audiopile updates it. A loaded
   playback queue may also need reopening.

Menu names can vary by version. If tracks are missing, check file paths,
permissions and scan exclusions.

### Desktop interchange and recovery

The Android tracker is `data/downloaded.json`; paths inside it are relative to
`Music`. Existing tracker entries are trusted even if their audio is missing.
Only an absent tracker triggers tag discovery; malformed trackers fail instead
of triggering downloads. Legacy `Music/downloaded.json` is merged and migrated
on import, with data-folder entries winning path conflicts.

For desktop use, copy the Android tracker to `Music/downloaded.json` and pass
the Android CSV paths to the Python commands in the
[project guide](../../README.md). Preserve the tracker for M4A/WebM audio:
desktop tag-only discovery is MP3-based. Desktop playlist regeneration replaces
matching M3Us, including Android edits.

## Troubleshooting

| Symptom | Check |
|---|---|
| Job remains queued | Grant access to the selected library and check network and Android battery restrictions. |
| Playlist is partial | The provider may expose only part of its public list, or some videos may be unavailable. |
| Tracks do not play in another player | Confirm the audio exists, M3U paths resolve, and the player has access to both folders. |
| A song fails | Review its Downloads tile and retry failed songs; the selected audio format may not be available. |

For build, storage and recovery details, see the [development guide](dev.readme.md).
