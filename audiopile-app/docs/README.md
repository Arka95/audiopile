# Android user guide

[Back to Audiopile](../README.md) | [Development guide](dev.readme.md)

Audiopile imports public playlists into a portable music library and edits
local M3U playlists. See the [quick start](../README.md) to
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

| Downloads action | Behavior |
|---|---|
| Retry failed songs | Swipe an eligible failed tile right. Retry keeps the tile and starts a fresh three-attempt budget. |
| Remove a finished job | Swipe left; Undo restores it. Audio and playlists remain. |
| Review source totals | Partial or unverified lists are identified on the tile. |

Audiopile reuses audio by source ID, or by title and artist when no ID is
available. YouTube playlist videos use their original video first; other sources
initially use the top search result. Check the recording if accuracy matters.

## Find songs

Open **All Songs** to browse the Music folder. Search matches names and paths
without regard to case. Tap a song to play it in Audiopile.

Song rows show embedded artwork or the Audiopile icon. Bottom navigation stays
pinned on playlist, song-picker and Settings screens.
The Audiopile header and drawer button appear on the Playlists home screen;
All Songs and Downloads use that space for their content.
The drawer contains Settings and About; bottom navigation switches between
Playlists, All Songs and Downloads.

## Play music

| Input | Playback behavior | Result |
|---|---|---|
| Song in All Songs | Starts the tapped song and queues the displayed search results in order. | Background audio and a mini-player above bottom navigation |
| Song in a local playlist | Starts at the tapped occurrence, retaining duplicate songs and the current playlist order. | A separate playback queue; queue edits leave the M3U unchanged |
| Mini-player | Previous, play/pause or next; tap its artwork or song details to expand. | Full-screen Now Playing with square artwork, seek, previous/next, shuffle and repeat |
| Play queue | Hold and drag to rearrange with shuffle off; swipe left to remove. Tap a song to jump to it with a light haptic response. TalkBack exposes equivalent accessibility actions. | The active service queue updates immediately |
| Notification, lock screen or headset | Uses Android media-session controls without reopening a song in another app. | Playback continues while browsing or with the screen locked |

Repeat cycles through off, all songs and the current song. Unplugging headphones pauses audio;
Android audio focus handles interruptions from calls and other media apps.
Missing or unsupported files display a playback error and can be skipped.
Use **Now Playing > menu > Open in another player** for formats requiring a
different player, such as WMA, APE or DSF.
The queue survives activity navigation and recreation while the service is alive;
it is not restored after force-stop or process termination.

Expanded Now Playing uses a dedicated activity without the app's bottom navigation;
Android's system navigation bar remains visible. Its
bottom actions share the current audio file, open the queue, or offer
**Options > Add to Queue** and **Add to playlist**. Queue additions append
without interrupting the current song. Choose an existing local playlist to
append it; playback continues, and existing membership is not duplicated.
Swipe left over the artwork for the previous song, or right for the next. The
cover follows your finger, ticks when a release would skip, then slides out and
the next cover slides in; a short drag springs back. If no song exists in that
direction you feel a double pulse and the cover springs back.
Drag upward or downward over the artwork to adjust device media volume; Android shows its
standard volume panel. One visible artwork-height of travel spans the volume range;
shorter drags change individual system-volume steps. The first drag direction
locks the gesture to either skipping or volume; the seek bar remains independent.
The mini-player has equally sized previous, play/pause and next controls with a
thin green progress line along its top edge. Android draws the lock-screen and
notification-shade player, including its button sizes and timeline width.

Inside a local playlist, **Add songs** opens the same searchable library with
checkboxes. Selected songs stay selected when hidden by another search. Use
**Add selected** to add the complete selection, or Back to cancel.

## Manage playlists

Choose **Local Playlists** or **Remote Playlists** from the home dropdown.
Local M3Us can be edited; remote catalog playlists are read-only and include
undownloaded songs.

Hold a song tile, then drag it to reorder a local playlist.

### Touch feedback

Audiopile vibrates directly, so feedback works even with Android touch feedback off.

| Action | Feedback |
|---|---|
| Tap a song, play/pause, previous/next, queue song | Click |
| Volume step, seek start/end, shuffle/repeat, drag reorder step, skip threshold | Light tick |
| Hold to start a drag, swipe to remove or retry | Heavy click |
| Swipe skip with no song in that direction | Double pulse |

| Song action | Result |
|---|---|
| Tap | Starts native playback. |
| Share or open folder | Opens the corresponding Android share or folder action. |
| Remove from playlist | Removes the selected occurrence only. |
| Delete | After confirmation, deletes the audio and removes all occurrences from local playlists. Checkpoints are cleared; a remote sync can download it again. |

Use the header Sync button to refresh all supported remote playlists, or a
playlist's menu to sync it individually. Refresh appends source additions;
existing local edits and order are retained. A local playlist must be linked to
an imported source to sync. Finish or cancel downloads before editing or
deleting playlists.

| Deletion | Removed | Kept |
|---|---|---|
| Local playlist | Selected M3U/M3U8 file | Audio, tracker and remote catalog entry |
| Remote playlist | Catalog entry and its song occurrences | Local M3U, audio, tracker and source-service playlist |

## Equalizer

Open **Now playing → ⋮ → Equalizer**. Changes apply live to playback and are saved automatically.

| Control | What it does |
|---|---|
| Enable switch | Turns the whole sound chain on or off without interrupting playback |
| Curve | Shows the combined response; drag a node to change a band's frequency and gain |
| Presets | 16 graphic presets, 5 parametric fixes (bass shelf, rumble, sibilance, air, mud) and your saved presets (★) |
| Bands | Up to 32 bands; each has type (peak, shelf, pass, notch, band-pass), frequency, gain and Q |
| Gain staging | Auto preamp lowers level by the curve's peak boost; manual preamp; peak limiter prevents clipping |
| Tone | Bass and treble shelves, plus loudness compensation for quiet listening |
| Stereo | Balance, stereo width and headphone crossfeed |
| Per-output profiles | Separate settings for speaker, wired, Bluetooth and USB outputs, switched automatically |

Menu actions: save the current curve as a preset, delete a saved preset, import an
AutoEQ `ParametricEQ.txt` headphone correction, or reset to flat.

## Settings and formats

| Setting | Behavior |
|---|---|
| Library location | A writable folder with `Music`, `Playlists` and `data` subfolders. Finish or cancel queued jobs before changing an established root. |
| Catalog persistence | SQLite by default, or CSV. Switching migrates the catalog and is disabled during queued jobs; both export portable CSVs. |
| USB-C drive library | A root on a USB-C drive is marked in Settings with a red dot. Sync, and choosing the root in Settings, load changes from the drive or save this phone's newer playlists. Conflicting changes are kept on both devices until reconciled. SD cards behave like internal storage. |
| Max parallel downloads | 1-10, default 3. Applies to the next job; a free slot starts the next unique song. |
| Preferred download settings | M4A or WebM, with 96, 128, 160, 192, 256 or 320 kbps preferred. Default: M4A / 192 kbps. |
| Download album art | Off by default. When enabled, available source artwork is embedded in new M4A files and can fill missing covers in existing M4A/MP3 files on sync. |

The selected bitrate is the highest available at or below the preference, or
the lowest above it. An unavailable format is reported; existing audio is reused.

AAC is repackaged into M4A without re-encoding. WebM retains text tags without
embedded artwork. Missing artwork does not fail a song.

The song picker recognizes MP3, M4A, WebM, AAC, FLAC, WAV, OGG, OPUS, WMA,
ALAC, APE and DSF; native playback support depends on Media3 and device decoders. New imports use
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
Repeated playlist occurrences are retained while audio is reused. Edits retain
playlist directives, song directives and trailing comments. Directives before
the first song's `#EXTINF` are treated as playlist-level.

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

The Android tracker is `data/downloaded.json`; its paths are relative to
`Music`. Existing entries are trusted even if audio is missing. An absent
tracker triggers tag discovery; malformed trackers fail instead of downloading.

Legacy `Music/downloaded.json` is merged and migrated on import. Data-folder
entries win path conflicts.

For desktop use, copy the Android tracker to `Music/downloaded.json` and pass
the Android CSV paths to the Python commands in the
[project guide](../../README.md). Preserve the tracker for M4A/WebM audio:
desktop tag-only discovery is MP3-based.

Desktop playlist regeneration replaces matching M3Us, including Android edits.

If the USB catalog contains invalid CSV, repair it before syncing. If the phone
and drive catalogs both changed, Audiopile keeps both versions:

1. Move both catalog CSV files from the drive's `data` folder to a backup.
2. Reconnect the drive and reselect the library folder in Settings to export
   the phone catalog into `data`.
3. Compare the exported files with the backup, merge the desired records, and
   place the valid merged CSV files in `data`. Sync again after queued jobs finish.

## Troubleshooting

| Symptom | Check |
|---|---|
| Job remains queued | Grant access to the selected library and check network and Android battery restrictions. |
| Playlist is partial | The provider may expose only part of its public list, or some videos may be unavailable. |
| Tracks do not play in another player | Confirm the audio exists, M3U paths resolve, and the player has access to both folders. |
| A song fails | Review its Downloads tile and retry failed songs; the selected audio format may not be available. |

For build, storage and recovery details, see the [development guide](dev.readme.md).
