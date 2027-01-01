# Android user guide

[Back to Audiopile](../README.md) | [Development guide](dev.readme.md)

Audiopile imports public playlists into a portable music library and edits
local M3U playlists. See the [quick start](../README.md) to
build the app and import your first playlist.

## Import playlists and audio

Open **Downloads** with the arrow icon at the top of the Playlists screen, tap
**+** and paste a link, or share a link to Audiopile. The icon blinks green while
a download is queued or running. Multiple
distinct links in one share create separate jobs. Jobs wait for folder access
and network connectivity; downloads run one at a time.

A playlist link imports the whole playlist. An audio link downloads that one
audio, or reuses it when it is already in the library, and adds it to
**Favourites**. An audio link downloads even if that audio is blacklisted.

| Provider | Supported public links and availability |
|---|---|
| Amazon Music | Direct `music.amazon` playlist, user-playlist and track links on supported regional hosts, including album links that name a track. |
| Apple Music | `music.apple.com/<storefront>/playlist/...` links, song links, and album links that name a song. Known incomplete lists fail before downloads. |
| Spotify | `open.spotify.com/playlist/<id>` and `/track/<id>` links, including locale and embed links. Public pages may expose only a preview; available tracks and the reported total are retained. |
| YouTube / YouTube Music | A link with a `list` parameter imports that playlist, including a video link opened from a playlist. A video link without one, or from an automatic mix, Watch Later or Liked list, imports that one audio. Unavailable videos are skipped. |

| Downloads action | Behavior |
|---|---|
| Retry failed songs | Swipe an eligible failed tile right. Retry keeps the tile and starts a fresh three-attempt budget. |
| Remove a finished job | Swipe left; Undo restores it. Audio and playlists remain. |
| Review source totals | Partial or unverified lists are identified on the tile. |

Audiopile reuses audio by source ID, or by title and artist when no ID is
available. YouTube playlist videos use their original video first; other sources
initially use the top search result. Check the recording if accuracy matters.

## Search online

Open **Search** (the globe in the bottom navigation), type a song name and press
the keyboard's search key. The five best YouTube matches appear. Live versions,
remixes, covers and uploads longer than 15 minutes are listed after the others
unless you type that word, for example `yellow live`.

| Action on a result | Behavior |
|---|---|
| Tap it | Streams the full song through the mini-player and Now Playing, with seeking, the equalizer and background playback. Nothing is saved. |
| Download | Saves the song and adds it to **Favourites**. |
| Add to playlist | Saves the song and adds it to the local playlist you choose. |

Streaming needs a connection and uses mobile data when Wi-Fi is off. Now Playing
shows **Download** in place of **Share** for a streamed song. The row shows when
a song is downloading, failed or already in your library; a failed song can be
retried in Downloads.

## Find songs

Open **All Songs** to browse the Music folder. Search matches names and paths
without regard to case. Tap a song to play it in Audiopile.

Use the **Artists**, **Albums** and **Genres** buttons above All Songs search to
open a dedicated browser. Choose a group to play or manage its songs; Back
returns to the group list, then All Songs. Search filters group names or the
selected group's songs. Albums with matching names remain separate by album
artist. Missing tags appear under Unknown artist, Unknown album or Unknown genre.

Open **Folders** to browse the selected library's indexed Music directories.
Each level shows child folders followed by its songs. Search filters this level;
Back moves to the parent, then leaves Folders at the Music root. Song menus offer
the same queue, playlist and file actions as All Songs. In landscape, the folder
path, mini-player and navigation stay left while results scroll on the right.

Song rows show embedded artwork or the Audiopile icon. Bottom navigation stays
pinned on playlist, folder and song-picker screens.
The Audiopile header and menu appear on the Playlists home screen;
All Songs, Folders and Search use that space for their content.
The header contains Downloads, Settings and About; bottom navigation switches
between Playlists, All Songs, Folders and Search.

## Play music

| Input | Playback behavior | Result |
|---|---|---|
| Song in All Songs | Starts the tapped song and queues the displayed search results in order. | Background audio and a mini-player above bottom navigation |
| Song in a local playlist | Starts at the tapped occurrence, retaining duplicate songs and the current playlist order. | A separate playback queue; queue edits leave the M3U unchanged |
| Search result | Streams the tapped song without saving it. | A queue with that one song |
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
in landscape, album art stays fixed on the left while controls and shortcuts
occupy an independently scrollable right pane. Portrait keeps its stacked layout.
Android's system navigation bar remains visible. Its
bottom shortcuts are **Share**, **Queue**, **Options** and **Equalizer**, with
spacing between groups and below the playback controls.
Song and playlist names stay on one line and scroll horizontally when they
exceed the available width, including list rows, headers and the mini-player.
Options offers **Add to queue**, **Add to playlist** and **Delete**. Queue additions append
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

### Playlist recommendations

Open **Local Playlists**, choose a playlist and scroll below its songs to
**Recommended for this playlist**. Remote playlists do not show this section.
It uses YouTube through NewPipe; no separate recommendation service is configured.
Matching excludes songs identified in the playlist or library by video ID or
title/artist metadata, but incomplete tags can hide duplicates.
Recommendations are on by default. **Settings > Recommendations** controls
whether they appear and how many songs are shown: **3–8, default 5**.

| Input | Step and responsibility | Output |
|---|---|---|
| Opening a local playlist with titled songs that has no saved list yet | Search up to six playlist seeds; collect related videos, adding a radio mix when results are sparse. Rank using playlist and library artist signals. | Up to the configured count of saved suggestions |
| Reopen or recreate the screen | Restore this library and playlist's ordered list locally, pruning dismissed or newly library-owned songs. | Retained suggestions without an automatic provider refresh |
| **Refresh** | Show unseen recordings; after exhaustion, rotate playlist seeds. A failed request keeps the prior list. | Another saved batch on success, possibly fewer than the selected count or empty |
| Displayed suggestions | Prepare only this list's full recordings in the background, sharing retained or already-downloading audio. | Temporary audio for previews; no library publication |
| Tap a suggestion | Reuse prepared audio or wait for preparation, then play up to 30 seconds locally, starting one-third in, capped at 60 seconds. Tap again to stop. | Temporary preview audio, not a library addition |
| **+** | Reuse existing library audio or compatible retained preview bytes; download if needed, then append to the current local playlist. | Permanent library audio and a playlist entry on success |
| **Add to another playlist** icon immediately after **+** | Choose a different writable local playlist in the picker. Cancel or Back changes nothing; if none are available, create one from Local Playlists first. | The same add operation, targeting only the selected playlist |
| Swipe a suggestion left, or use its accessibility **Dismiss recommendation** action | Remember the dismissal for this playlist and stop that song's preview. Normal song rows and the section header cannot be dismissed this way. | Suggestion removed; no audio/cache deletion or cancellation of queued adds |

Previews pause normal playback and do not resume it automatically. Leaving the
screen, refreshing, adding a song or starting normal playback stops the preview.
An unavailable preview can be retried by tapping again. Preparation downloads
the entire song. If tapped before it is ready, preview preparation allows up to
120 seconds before timing out, even though playback is limited to 30 seconds.
Audio format, bitrate preference and artwork
follow Settings; mobile data and storage usage reflect full recordings, including
background preparation before tapping. Preparing other displayed songs can
continue during replay.

The app retains up to 20 temporary songs in private cache storage. Stop/replay
reuses complete retained bytes. Background preparation is bounded and limited
to the displayed recommendation list, not the whole candidate pool or library.
At capacity, the least recently played temporary song is evicted, protecting recordings in
use for playback or publication. If every slot is in use, wait or stop a preview
and retry. Recency survives app restart, but Android may clear cached files.
Temporary songs do not count as library-owned and eviction never removes
permanent library audio. Either add action reuses compatible cached bytes;
temporary cleanup follows successful audio publication and playlist append,
once no playback/publication still holds the file.

Finding suggestions and preparing uncached audio need internet access and
readable library metadata; adding also needs writable folder access and is
queued until connected, even when audio is cached. An empty playlist needs songs first.
Partial results remain usable; **Refresh** retries failed seeds. If all seed
requests fail or the library cannot be read, an unavailable message offers retry.
If the first list could not be loaded, reopening the playlist or **Refresh** tries again.
Search matches and duplicate filtering are heuristic, not verified recording identities.
Lists, seen history and dismissals persist across navigation, rotation and app
restart, isolated by library root and exact playlist document. Saved lists do not
expire automatically; history is bounded. Successful adds prune saved suggestions
in that library even while the screen is closed. Queued adds also survive restart.
Turning recommendations off preserves saved lists, completed temporary audio
and permanent audio; queued adds continue. Turning them on restores the ordered
list. Changing the count retains its order and uses known candidates without
automatically refreshing the provider.

While adding, the row shows a preparation spinner, then a circular download
progress indicator. The notification also tracks download percentage and offers
**Cancel**. Download completion is followed by saving audio and appending the
playlist entry; a full progress indicator alone does not confirm the append.
Transport and rate-limit failures can retry twice (three worker attempts total);
storage, invalid-source and access-denied failures stop. Changing library root or
losing the target playlist fails the job rather than adding to a same-name replacement.
If saving audio succeeds but appending fails, the audio can remain in the library.

## Manage playlists

Choose **Local Playlists** or **Remote Playlists** from the home dropdown.
Local M3Us can be edited; remote catalog playlists display provider metadata and include
undownloaded songs.

**Favourites** is always the first local playlist, whichever way the list is sorted.

Hold a song tile, then drag it to reorder a local playlist.
The playing song uses the same primary-green outline and title as All Songs.
Starting a song brings its row into view; mini-player play/pause returns focus
to that row. The highlight follows playback changes, playlist reloads and drag
moves, including repeated song occurrences.

On **Local Playlists**, hold a playlist and drop it onto another to merge them.
The **Yes / No** confirmation names the source and destination. The destination
keeps its name, artwork and song order; new songs from the dragged playlist are
appended without adding duplicate paths. After saving, the dragged M3U is removed.
Audio files and remote catalog playlists are retained.

Local and remote playlists use matching square-cover rows and header styling,
with artwork on the left and a single-line title above the song count beside it;
long titles scroll horizontally. Back floats over the artwork corner without
reserving a navigation row. Local playlists receive a saved random cover on
first display; **Favourites** starts with the red pixel heart. Compact actions sit directly below the count, right-aligned beside
the artwork, using Downloads' green styling. Their 36dp faces retain 48dp touch
targets and 12dp visual gaps. Back uses a plain, unfilled arrow.
**Add songs (+)** and **Change artwork** locally; **Sync** and **Share** remotely.
The artwork button opens a black, green-outlined popup with a scrollable
three-column photo grid. Artwork fills each square tile; the selected cover has
a green border. Choose from the bundled covers, such as Carnival, Vinyl,
Royal opera and Pixel heart. The current choice is highlighted. Remote rows and
headers display square provider icons directly. Local playlist menus contain
**Rename playlist** immediately above **Delete playlist**. Renaming retains
artwork, song order and audio files; existing playlist names cannot be overwritten.
Both **Add to playlist** and recommendation destination pickers show the same
saved local covers, names and song counts as the home list. Playlists without a
saved cover receive a generated default cover.
**Fill missing details** in an open local playlist's menu does the same for all its
songs as for a single song. It runs in the background and takes a few seconds per song, longer when
MusicBrainz is busy. It shows its progress in a notification and can be cancelled there; songs
already filled keep their details. It needs an internet connection.
Remote playlist-screen menus contain **Delete playlist**.
Buttons, song/playlist rows and gallery tiles share a subtle press/release
animation. Playlist merging and song/queue reordering share the same drag lift
and settle timing.
The header stays collapsed while scrolling back through songs and returns when
the list reaches the top.

In landscape, an open playlist keeps its header, mini-player and navigation in
the left half, with songs scrolling independently on the right. All Songs places
the mini-player and navigation on the left and search with songs on the right.
Expanded Now Playing keeps album art on the left and controls/options on the
right. Rotating back restores the portrait layout.

Back is a small, unfilled overlay in playlists, Now Playing, Equalizer, Settings
and Select Songs. It retains a 48dp touch target without reserving a toolbar row.
Now Playing and Equalizer keep their menu actions in a compact overflow overlay.

### Refresh and Sync

Pull down at the top of either playlist list or an open playlist to refresh.
A confirmation explains the selected action before work starts. Refresh updates
metadata; **Sync playlist** and **Sync all remote playlists** download new or
missing songs. Cancel or Back closes the confirmation without starting work.
A standard pull indicator shows queued/running work; refresh continues in the
background when navigating away.

App dialogs, popup menus, selection sheets, dropdowns and status messages share
black surfaces, green outlines/accents and readable light text. Filled actions
use green with dark labels; buttons share press feedback. Main screens retain
their light/dark palettes, while expanded playback keeps its dark presentation.

| Input | Processing | Result |
|---|---|---|
| Pull down in Local Playlists or a local playlist | Rescan the selected library's Playlists and Music folders, reconcile the song index and reload visible content. | Updated local playlists and music metadata |
| Pull down in Remote Playlists or a remote playlist | Reload the CSV Store, discover newly added catalog playlists, then check every catalog source with its provider. | Updated names, song order and membership in the portable CSVs; no audio downloads |
| Remote Sync button | Run the existing import/download workflow for that source. | New or reused local audio and updated download checkpoints |

Remote refresh removes missing occurrences only when the provider supplies a
verified complete snapshot. Partial responses keep previously known songs;
unavailable sources remain unchanged. The result reports refreshed, incomplete
and failed source counts. Local M3Us, audio files and existing download records
are preserved. Downloads can run while providers are being read. A refresh that
starts during a download waits for it before reading or saving playlists.

### Touch feedback

Audiopile vibrates directly, so feedback works even with Android touch feedback off.

| Action | Feedback |
|---|---|
| Tap a song, play/pause, previous/next, queue song | Click |
| Volume step, seek start/end, shuffle/repeat, drag reorder step, skip threshold | Light tick |
| Hold to start a drag, swipe to remove or retry | Heavy click |
| Playlist/header/menu taps and artwork selection | Click |
| Playlist drag step/drop, merge-target entry and pull-to-refresh activation | Light tick |
| Swipe skip with no song in that direction | Double pulse |

| Song action | Result |
|---|---|
| Tap | Starts native playback. |
| Share | Opens the Android share sheet. |
| Fill missing details | Looks the song up on MusicBrainz and adds its cover, genre, album and album artist where they are blank. Existing details are kept, and nothing changes without a certain match. Recommended songs and single shared links are filled automatically after their download. |
| Remove from playlist | Removes the selected occurrence only. |
| Delete | Deletes the audio, removes its catalog records and all local playlist/play-queue occurrences, and drops it from the library index. **Prevent future downloads** is checked by default and saves the song in `data\blacklisted.csv`. Uncheck it to allow later downloads. |

Use **Remote Playlists > Sync** to download from all supported remote playlists,
or the **Sync** header button in an open remote playlist for that source.
Syncing all remote playlists runs as one job in Downloads ("Syncing N
playlists"): songs shared by several playlists are downloaded once, a playlist
that cannot be read is skipped and counted, and cancelling still publishes the
playlists already imported.
Before downloading, Sync
reads `data\amazonmusic.playlists.csv` and `data\all_songs.partial.csv`,
retaining existing download records, and writes updates back to the same CSV files.

Import creates a local copy once. Local playlists have no Sync action; their
membership and order are independent of later remote syncs. Editing or deleting
a local playlist leaves the remote catalog unchanged. Finish or cancel downloads
before editing or deleting playlists.

After an interrupted import, retry reuses an existing same-name local playlist
and restores its catalog reference without changing its contents. An unreadable
drive stops publication instead of creating a numbered duplicate. Sync still
downloads new songs when the local playlist was deleted, and does not recreate it.

Blacklisted songs are excluded across remote playlists, including songs
rediscovered from edited CSVs or retried jobs. IDs identify recordings; entries
without an ID use title and artist. To allow downloading a song again, remove
its row from `data\blacklisted.csv` and sync its remote playlist. This does not
reinsert the song into an existing local playlist.

| Deletion | Removed | Kept |
|---|---|---|
| Local playlist | Selected M3U/M3U8 file | Audio, tracker and remote catalog entry |
| Remote playlist | Catalog entry and its song occurrences | Local M3U, audio, tracker and source-service playlist |

## Equalizer

Open the fourth bottom shortcut, **Now Playing > Equalizer**. Changes apply live
to playback and are saved automatically.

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
AutoEQ `ParametricEQ.txt` headphone correction, reset to flat, or open **Help**.
**Equalizer > menu > Help** pairs reference images of the actual controls with
short usage notes for every section, filter shape and menu action.

## Settings and formats

| Setting | Behavior |
|---|---|
| Library location | A writable folder with `Music`, `Playlists` and `data` subfolders. Finish or cancel queued jobs before changing an established root. |
| USB-C drive library | A root on a USB-C drive is marked in Settings with a red dot. Sync reads the library CSVs from the drive's `data` folder, just as for internal storage and SD cards. Malformed files stop the sync without replacing the catalog. |
| Max parallel downloads | 1-10, default 3. Applies to the next job; a free slot starts the next unique song. Sync all remote playlists processes that many playlists at once, each downloading its songs one after another. |
| Preferred download settings | M4A or WebM, with 96, 128, 160, 192, 256 or 320 kbps preferred. Default: M4A / 192 kbps. |
| Download album art | Off by default. When enabled, available source artwork is embedded in new M4A files and can fill missing covers in existing M4A/MP3 files on sync or when their link is shared. YouTube and Recommended audio use the video thumbnail. When it is off, automatic filling adds no covers; **Fill missing details** in a menu still does. |
| Recommendations | Enabled by default; **Recommended songs** accepts 3–8, default 5. Displayed songs prepare temporary audio in the background. Disabling preserves lists/audio and does not cancel queued adds. |
| Developer options | Both off by default and applied to the next **Sync all remote playlists**. **Use a temporary database while importing several playlists** keeps the job's working data in a temporary database. **Record import performance statistics** saves timings and failure traces for 7 days in a statistics database in the app's private storage; there is no viewer. |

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
  data/blacklisted.csv   Optional future-download exclusions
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
`Music`. Existing entries are trusted even if audio is missing. Each import also
adds audio in `Music` that the tracker does not list, using the song ID in its
tags, so files copied to the phone are reused instead of downloaded again.
Malformed trackers fail instead of downloading.

Legacy `Music/downloaded.json` is merged and migrated on import. Data-folder
entries win path conflicts.

For desktop use, copy the Android tracker to `Music/downloaded.json` and pass
the Android CSV paths to the Python commands in the
[project guide](../../README.md). Preserve the tracker for M4A/WebM audio:
desktop tag-only discovery is MP3-based.

Desktop playlist regeneration replaces matching M3Us, including Android edits.

If the USB catalog contains invalid CSV, Audiopile stops the sync and leaves the
files unchanged. Copy both catalog CSV files from the drive's `data` folder to a
backup, repair or restore the invalid file, and sync again after queued jobs finish.

## Troubleshooting

| Symptom | Check |
|---|---|
| Job remains queued | Grant access to the selected library and check network and Android battery restrictions. |
| Playlist is partial | The provider may expose only part of its public list, or some videos may be unavailable. |
| Tracks do not play in another player | Confirm the audio exists, M3U paths resolve, and the player has access to both folders. |
| A song fails | Review its Downloads tile and retry failed songs; the selected audio format may not be available. |

For build, storage and recovery details, see the [development guide](dev.readme.md).
