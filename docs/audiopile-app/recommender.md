# Recommender

[App guide](README.md) | [Recommender research](../research/playlist-recommendations.md)

The recommender finds new songs for a local playlist. It searches YouTube for songs related to the playlist, then ranks them
on the phone using the artists in the playlist and the library.

## Use it

Open a local playlist with at least one song and scroll below its songs to **Recommended for this playlist**.

| To | Do this |
|---|---|
| Hear up to 30 seconds | Tap it. Your music pauses and does not resume by itself |
| Add it to another playlist | Tap the playlist icon beside **+** |
| Hide it from this playlist | Swipe it left |
| Change the number of songs, or turn it off | **Settings > Recommendations** |

Suggestions are saved for each playlist and stay until you refresh, add or dismiss them. Songs you already own are left out,
although songs with incomplete tags can be missed.

### Data and storage

Audiopile downloads the full recording of each suggestion on screen so that previews start quickly. This uses mobile data
when Wi-Fi is off. Up to 20 recordings are kept temporarily, outside your library, and adding a song reuses its recording.

### If something goes wrong

| Message or problem | What happens |
|---|---|
| Some sources are unavailable | The suggestions found are shown. **Refresh** tries the rest |
| Recommendations are unavailable | The previous list stays |
| Adding fails | Connection problems are retried twice. If the audio was saved but the playlist could not be changed, the song is in All Songs |

## How it works

### Find and rank songs

| Input | Step and responsibility | Output |
|---|---|---|
| Playlist songs | `OnlineRecommender.seeds` picks up to six songs spread across the playlist | Searches |
| Searches | `YouTubeRelatedTracks` takes the first match of each and reads its related videos. With fewer than ten, it also reads the radio mix | Possible songs |
| Possible songs, library index | `OnlineRecommender.rank` cleans titles, keeps songs of 1 to 15 minutes, removes owned songs and non-music, and scores the rest | Ranked songs |
| Ranked songs | `RecommendationBatches` leaves out seen and dismissed songs and prefers at most two per artist | The list on screen |

**Refresh** shows the next ranked songs. When none are left, it searches with other songs from the playlist.

The score adds four signals, each scaled to its highest value in the list:

| Signal | Weight | Meaning |
|---|---|---|
| Support | 1.0 | How many searches found the song |
| Library artist | 0.4 | How many songs by this artist you own |
| Playlist artist | 0.6 | The artist is already in the playlist |
| Position | 0.5 | How high YouTube listed it |

The weights were chosen by hand.
[The research page](../research/playlist-recommendations.md#implemented-discovery-and-ranking) gives the formula and the
reasons.

### Keep the list

`RecommendationSnapshots` saves each list in the app's private `recommendation-lists` folder, separately for each library and
playlist file.

- Opening a playlist restores its list without using the internet. A playlist without a list fetches its first one.
- A failed refresh keeps the previous list.
- Adding a song removes it from every saved list of that library.
- A file holds up to 256 ranked songs, and 2,048 seen and 2,048 dismissed songs.

### Prepare and play audio

`RecommendedAudio` gives previews and additions the same temporary file, stored by `TemporaryRecommendationAudio` in the app's
cache.

| Rule | Reason |
|---|---|
| `RecommendationPrefetch` prepares only the songs on screen | Limits data use |
| At most three transfers run, two of them in the background (`RecommendationTransferSlots`) | A tap never waits for background work |
| Files being played or added are protected; the least recently played is removed first | The limit of 20 never breaks a preview |
| Only complete files are reused | An interrupted download starts again |

A preview starts one third into the song, at most 60 seconds in, and waits up to 120 seconds for its file.

### Add a song

`RecommendedSongWorker` runs as a background job, so an addition continues after you leave the screen.

1. Reuse the library's audio or the temporary file, or download the song.
2. Save it through core's `ImportLibrary`.
3. Add it to the chosen playlist. Saving the audio and changing the playlist are separate steps.
4. Queue [filling missing details](../audiopile-core/metadata.md#fill-missing-details).

The job remembers the library and the playlist file. If either is gone it fails, so the song never goes to another playlist
with the same name.

### Test it

The tests in `app/src/test/java/com/audiopile/app/recommendations` cover ranking, owned songs, lists, saved files, shared
downloads and retries without using the internet. They run with the app's [unit tests](../dev.readme.md#tests).
