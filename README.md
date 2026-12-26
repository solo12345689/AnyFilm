# MovieHouse

<p align="center">
  <strong>Your cinema, your way.</strong>
</p>

<p align="center">
  <a href="https://github.com/maxido254/moviehouse-android/actions/workflows/android-apk.yml?query=branch%3Dmoviehouse-playback-fix"><img src="https://github.com/maxido254/moviehouse-android/actions/workflows/android-apk.yml/badge.svg?branch=moviehouse-playback-fix" alt="Android build"/></a>
  <a href="https://github.com/maxido254/moviehouse-android/releases/latest"><img src="https://img.shields.io/github/v/release/maxido254/moviehouse-android?label=Latest%20release" alt="Latest release"/></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-yellow.svg" alt="MIT license"/></a>
</p>

MovieHouse is an Android movie and series app built with Kotlin, Jetpack Compose, Material 3, and AndroidX Media3. The app uses the MovieBox API for its catalogue, search, playback and download stream resolution.

## Features

- A simple home feed with featured titles, trending movies and series, and category rows.
- MovieBox-powered search and title details.
- Video playback with quality selection, subtitles, playback history and episode navigation.
- Offline downloads with progress, pause/resume, direct-file and HLS support.
- A local downloads library and offline video player.
- Cached catalogue data and artwork for quicker repeat browsing.
- In-app update checks through MovieHouse GitHub Releases.

## Build

Requirements: Android Studio with JDK 17 and the Android SDK required by the Gradle project.

On Windows PowerShell:

```powershell
git clone https://github.com/maxido254/moviehouse-android.git
cd moviehouse-android
git checkout moviehouse-playback-fix
.\gradlew.bat assembleDebug
```

On macOS or Linux:

```bash
git clone https://github.com/maxido254/moviehouse-android.git
cd moviehouse-android
git checkout moviehouse-playback-fix
./gradlew assembleDebug
```

The debug APK is written to:

```text
app/build/outputs/apk/debug/app-debug.apk
```

## Releases

Debug builds are published as GitHub Actions artifacts. Signed release APKs are published to [MovieHouse Releases](https://github.com/maxido254/moviehouse-android/releases) when repository signing is configured.

See [docs/RELEASING.md](docs/RELEASING.md) for release-signing setup. Keep the release keystore and passwords private and backed up. Android updates must use the same signing certificate as the installed build.

## License and attribution

This repository is distributed under the MIT License; see [LICENSE](LICENSE). MovieHouse is based on the original upstream project [AnyFilm by solo12345689](https://github.com/solo12345689/AnyFilm). The original license and copyright attribution are retained as required by the MIT License.
