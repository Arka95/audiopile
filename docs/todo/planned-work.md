# Planned work

[Back to Audiopile](../../README.md) | [App guide](../audiopile-app/README.md) | [Project development](../dev.readme.md)

## Features

| Feature | Scope and acceptance |
|---|---|
| Release dates and lyrics | **Fill missing details** adds covers, genres, albums and album artists. Extend it with release dates from MusicBrainz, and find a licensed source for lyrics. |
| Remote playlist UI revamp | Show the last successful sync time and whether each song and playlist is downloaded, using a small download icon beside the item, similar to Amazon Music. Distinguish complete, partial, pending and failed states, and base availability on accessible local audio rather than catalog membership alone. |
| Full-screen visualizer | Add an eye icon to Now Playing, right after the equalizer icon, that opens a full-screen view moving with the music. Show the song, artist and playback controls on tap, then hide them again. Support portrait and landscape, keep the screen on while it is open, and stop drawing when it closes or the music pauses. Read the sound from the app's own player, so it needs no microphone permission. |
| Google Drive playlist upload and streaming | Add an upload-icon action to send a playlist to Google Drive and support streaming authorized audio from Drive. Define whether uploads include referenced audio or only the playlist, how playlist paths resolve, and how sign-in, access loss and interrupted transfers are handled. |
| Equalizer extensions | The proposed parts listed in [equalizer research](../research/equalizer.md), starting with ReplayGain. |

## Recovery

| Issue | Scope and acceptance |
|---|---|
| Missing downloaded audio | Catalog and tracker hits currently trust recorded paths, so a deleted file can be counted as reused. Design a confined existence check and recovery policy that distinguishes missing files from inaccessible providers, preserves checkpoints on transient errors, and tests both cases before changing reuse behavior. |
