# Audiopile for Android

[Back to Audiopile](../README.md)

This folder holds the Android app. It uses `audiopile-core`, which must stay beside it.

| Guide | Covers |
|---|---|
| [Using the app](../docs/audiopile-app/README.md) | Installing, importing, playing and settings |
| [Recommender](../docs/audiopile-app/recommender.md) | Song suggestions for a playlist, and how they are chosen |
| [Equalizer](../docs/audiopile-app/equalizer.md) | Sound controls and presets, and how the sound is processed |
| [App development](../docs/audiopile-app/dev.readme.md) | Packages, screens, playback, background jobs and tests |

With the [build tools](../docs/dev.readme.md#build) installed, this builds core and the app and creates
`app/build/outputs/apk/debug/app-debug.apk`:

```powershell
gradle :app:assembleDebug
```
