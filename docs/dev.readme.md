# Audiopile development

[Back to Audiopile](../README.md)

The Java code in `audiopile-core` defines how a library is read and written. The Android app and the command-line
program both use it.

## Project map

| Folder | Responsibility | Guide |
|---|---|---|
| `audiopile-core/core` | Import, download, tagging, CSV and M3U files, merge and rename rules | [Core development](audiopile-core/dev.readme.md) |
| `audiopile-core/core-cli` | Command-line program for ordinary folders | [Core development](audiopile-core/dev.readme.md) |
| `audiopile-app` | Android screens, playback, equalizer, background jobs and access to the library folder | [Android development](../audiopile-app/docs/dev.readme.md) |
| `src/recommender` | Python recommendation research; reads a library folder | [Recommender research](research/playlist-recommendations.md#python-research-code) |
| `docs/data` | Example CSV files from a real library | [The Audiopile folder and its data](audiopile-core/library-data.md) |
| `docs/todo` | Planned work | [Android follow-up](todo/android-recovery.md) |
| `data`, `models`, `agenttests` | Local library, downloaded models and test files; ignored by Git | |

`audiopile-app` depends on `audiopile-core`, which never depends on the app.

## Setup and tests

| Part | Needs | Run its tests |
|---|---|---|
| Core and command line | JDK 17, Gradle 8.9 | From `audiopile-core`: `gradle :core:test :core-cli:test :core:checkPlatformNeutral :core:checkPackageDependencies` |
| Android app | JDK 17, Gradle 8.9, Android SDK 35 | From `audiopile-app`: `gradle :app:testDebugUnitTest` |
| Recommender research | Python 3.10 or later and `requirements.txt` | From the repository root: `python -m unittest src.tests.test_recommender` |

These tests use no network and no device. GitHub runs the Java tests and builds the app; see
[GitHub builds and releases](../audiopile-app/docs/dev.readme.md#github-builds-and-releases).

When the format of a library file changes, update [the data guide](audiopile-core/library-data.md), and the example in
`docs/data` if its columns change.
