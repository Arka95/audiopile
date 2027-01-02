# Audiopile development

[Back to Audiopile](../README.md)

The Java code in `audiopile-core` defines how a library is read and written. The Android app and the command-line
program both use it.

## Project map

| Folder | Responsibility | Guide |
|---|---|---|
| `audiopile-core/core` | Import, download, tagging, CSV and M3U files, merge and rename rules | [Core development](audiopile-core/dev.readme.md) |
| `audiopile-core/core-cli` | Command-line program for ordinary folders | [Core development](audiopile-core/dev.readme.md) |
| `audiopile-app` | Android screens, playback, equalizer, background jobs and access to the library folder | [Android development](audiopile-app/dev.readme.md) |
| `src/recommender` | Python recommendation research; reads a library folder | [Recommender research](research/playlist-recommendations.md#python-research-code) |
| `docs/data` | Example CSV files from a real library | [The Audiopile folder and its data](audiopile-core/library-data.md) |
| `docs/todo` | Planned work | [Planned work](todo/planned-work.md) |
| `data`, `models`, `agenttests` | Local library, downloaded models and test files; ignored by Git | |

`audiopile-app` depends on `audiopile-core`, which never depends on the app.

## Build

Install JDK 17 and Gradle 8.9; the app also needs Android SDK 35. There is no Gradle wrapper, so `gradle` must be on
`PATH`. Set `JAVA_HOME` to the JDK, and `ANDROID_HOME` to the SDK or `sdk.dir` in `audiopile-app/local.properties`. The
first build downloads the libraries it needs.

| Goal | Run from | Command | Result |
|---|---|---|---|
| Core only | `audiopile-core` | `gradle :core:jar` | `core/build/libs/core.jar` |
| Command-line program, with core | `audiopile-core` | `gradle :core-cli:installDist` | `core-cli/build/install/core-cli/bin/core-cli` (`core-cli.bat` on Windows) |
| App, with core | `audiopile-app` | `gradle :app:assembleDebug` | `app/build/outputs/apk/debug/app-debug.apk` |

The app build compiles core first and packs it into the APK, so one command is enough after changing either part. The app
cannot be built without the `audiopile-core` folder beside it.

Install the APK on a phone connected with USB debugging enabled. `-r` updates the installed app and keeps its data:

```powershell
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

To use the results, see [first steps in the app](audiopile-app/README.md#first-steps) and the
[command-line program](audiopile-core/README.md#try-it-with-the-command-line).

### Use core in another project

Both ways need the Maven Central and JitPack repositories in the project's `settings.gradle`:

```groovy
dependencyResolutionManagement {
    repositories {
        mavenCentral()
        maven {
            url 'https://jitpack.io'
            content { includeGroup 'com.github.TeamNewPipe' }
        }
    }
}
```

**From source**, as the app does. Gradle rebuilds core when it changes. Add to `settings.gradle`:

```groovy
includeBuild('<path>/audiopile-core')
```

and to `build.gradle`:

```groovy
dependencies {
    implementation 'com.audiopile:core'
    implementation 'org.json:json:20240303'
}
```

**From the jar**, copied into the project's `libs` folder. The jar holds only core's own classes, so name NewPipe Extractor
as well:

```groovy
dependencies {
    implementation files('libs/core.jar')
    implementation 'com.github.TeamNewPipe:NewPipeExtractor:v0.27.1'
    implementation 'org.json:json:20240303'
}
```

Leave out `org.json` in an Android app, because Android includes it. [Use it from code](audiopile-core/README.md#use-it-from-code)
shows how to start an import.

## Tests

| Part | Needs | Run its tests |
|---|---|---|
| Core and command line | JDK 17, Gradle 8.9 | From `audiopile-core`: `gradle :core:test :core-cli:test :core:checkPlatformNeutral :core:checkPackageDependencies` |
| Android app | JDK 17, Gradle 8.9, Android SDK 35 | From `audiopile-app`: `gradle :app:testDebugUnitTest` |
| Recommender research | Python 3.10 or later and `requirements.txt` | From the repository root: `python -m unittest src.tests.test_recommender` |

These tests use no network and no device. GitHub runs the Java tests and builds the app; see
[Releases](#releases).

When the format of a library file changes, update [the data guide](audiopile-core/library-data.md), and the example in
`docs/data` if its columns change.

## Releases

GitHub builds the app with `.github/workflows/android.yml`. It runs the core, command-line and app tests first.

| Start | Result |
|---|---|
| Push to `main` that changes `audiopile-app`, `audiopile-core` or the workflow, or **Run workflow** under Actions | `Audiopile-<commit>.apk` on the run's page for 30 days |
| Push a tag starting with `v` | `Audiopile-<tag>.apk` on a GitHub release. It stops if the signing key is missing or the APK is signed with another key |

### Signing key

Android installs an update only when it is signed with the same key as the installed app. To let GitHub use the key of this
PC, copy it to the clipboard:

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes("$HOME\.android\debug.keystore")) | Set-Clipboard
```

On GitHub, open **Settings > Secrets and variables > Actions > New repository secret**, name it `AUDIOPILE_SIGNING_KEY` and
paste. Keep the key out of the repository. Without the secret, builds of `main` use a temporary key, and Audiopile must be
uninstalled before installing them.

### Publish a version

Raise `versionName` and `versionCode` in `audiopile-app/app/build.gradle` and commit. Then create a tag for the version and
push it, which starts the release:

```powershell
git tag v0.1.0
git push origin v0.1.0
```
