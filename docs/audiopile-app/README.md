# Audiopile for Android

[Back to Audiopile](../../README.md) | [App development](dev.readme.md) | [Recommender](recommender.md) |
[Equalizer](equalizer.md)

Audiopile imports public playlists into a folder of ordinary music files and plays them.

## Install

Requires Android 8.0 or later. Use one of these:

| Source | Steps |
|---|---|
| Release | Open [Releases](https://github.com/Arka95/audiopile/releases) on the phone and download the APK |
| Newest build of `main` | Sign in to GitHub, open the latest run under [Actions](https://github.com/Arka95/audiopile/actions/workflows/android.yml) and download `Audiopile-<commit>.apk` from **Artifacts**. It is kept for 30 days |
| Your own build | Follow the [build instructions](../dev.readme.md#build) |

## First steps

1. Open **Settings > Library location**, tap **Choose** and select or create a folder such as
   `Internal storage/Audiopile`.
2. Share a playlist link to Audiopile from a music app, or open **Downloads** (the arrow icon at the top of Playlists),
   tap **+** and paste it.
3. When it finishes, play it from **Playlists**.

## Import and sync

| Link | Result |
|---|---|
| Playlist | Imports the whole playlist |
| Single song | Downloads the song, or reuses it if you have it, and adds it to **Favourites** |

| Provider | Supported public links |
|---|---|
| Amazon Music | Playlists, user playlists and tracks, including album links that name a track |
| Apple Music | Playlists, songs, and album links that name a song |
| Spotify | Playlists and tracks. Spotify may show only the first part of a long playlist |
| YouTube and YouTube Music | Playlists, and single videos. Automatic mixes, Watch Later and Liked lists import only the linked video |

The audio comes from YouTube. For songs from other providers Audiopile uses a search result, so check the recording when the
exact version matters.

| To | Do this |
|---|---|
| Download new songs | Open a remote playlist and tap **Sync**, or use **Sync all remote playlists** |
| Update the song lists without downloading | Pull down on the remote playlists, and follow it in **Downloads**. This also removes songs the provider removed, and updates titles and order, which **Sync** does not |
| Retry failed songs | Swipe the row right in Downloads |

Sync adds songs to the end of the local playlist and keeps your changes. The
[playlist rules](../audiopile-core/metadata.md#what-sync-does-to-a-local-playlist) explain renamed, merged and deleted
playlists.

## Edit playlists

Finish or cancel downloads before you rename, merge or delete.

| To | Do this |
|---|---|
| Merge | Hold a playlist, drop it onto another and confirm. The one you dropped onto keeps its name, cover and order |
| Add missing covers, genres and albums | Song or playlist menu > **Fill missing details** |
| Get new songs | Scroll below the songs to the [recommender](recommender.md) |

| Delete | Removed | Kept |
|---|---|---|
| Song, from the playlist | Its place in this playlist | The audio |
| Song, completely | The audio, and its place in every local playlist | Remote playlists |
| Local playlist | The playlist file | Songs and the remote playlist. Sync creates the local playlist again |
| Remote playlist | Its entry in Audiopile | Songs and the local playlist |

Deleting a song also blocks it from future downloads unless you clear **Prevent future downloads**. To allow it again, remove
its row from [`blacklisted.csv`](../audiopile-core/library-data.md#blocked-songs-blacklistedcsv) and sync.

## Find and play songs

**All Songs** groups your music by artist, album or genre, and **Folders** shows the folders inside `Music`. **Search** finds
songs online: tap one to play it without saving, or download it to Favourites or another playlist.

Online songs use mobile data when Wi-Fi is off. Live versions and remixes come last in Search unless you type that word.

Tapping a song queues the list it is in. In **Now Playing**:

| To | Do this |
|---|---|
| Play the previous or next song | Swipe the cover left for previous or right for next |
| Change the volume | Drag up or down on the cover |
| Edit the queue | Open **Queue**. Swipe left to remove a song, or hold and drag it with shuffle off |
| Play a format Android cannot, such as WMA or APE | Menu > **Open in another player** |

## Settings

| Setting | Default | What it does |
|---|---|---|
| Library location | None | The folder that holds your library. It can be on internal storage, an SD card or a USB-C drive |
| Max parallel downloads | 3 | Songs downloaded at once, from 1 to 10. **Sync all** uses it as the number of playlists handled at once |
| Preferred format | M4A | M4A or WebM for new downloads |
| Preferred bitrate | 192 kbps | The best quality up to this value, or the lowest above it |
| Download album art | Off | Saves covers in M4A files, and adds missing covers when a song is synced or shared again |
| Recommendations | On, 5 songs | Shows 3 to 8 [recommended songs](recommender.md) |
| Developer options | Off | [Databases](../audiopile-core/importing.md#developer-databases) for large syncs and timings |

To use a library from a USB (OTG) drive or another phone, choose its `Audiopile` folder in **Library location**. Any folder
with [the same layout](../audiopile-core/library-data.md#plug-and-play-from-any-storage) works.

## Troubleshooting

| Problem | What to check |
|---|---|
| A download stays queued | The library folder permission, the internet connection, and Android's battery limits for Audiopile |
| A song in a playlist does not play | Its file may have been deleted or moved. See [if a file is lost](../audiopile-core/library-data.md#if-a-file-is-lost) |
| Another player does not find the songs | Give it access to both `Music` and `Playlists`, then open the playlist file again |
| Sync says the library data is damaged | Audiopile changed nothing. Back up `data`, repair or restore the CSV file, and sync again |
| An update does not install | It was signed with another key. See [releases](../dev.readme.md#releases) |
