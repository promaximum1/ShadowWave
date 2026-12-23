# ShadowWave — Android music app

An original Spotify-*like* music app for Android, built by applying the
architecture patterns found by statically reverse-engineering the Spotify
Android app (see `~/workspace/spotify-android-re/` reports). No Spotify
branding, assets, code, or music is used: the name, design (charcoal + gold +
emerald, serif display type), catalog (fictional artists/tracks), and artwork
(generated gradients) are all original.

- Package: `com.shadowwave.music`
- minSdk 26, targetSdk 35, compileSdk 35, JDK 17
- Kotlin 2.0.21, AGP 8.7.3, Gradle 8.9, Compose BOM 2024.12.01,
  Media3 1.5.1, Room 2.6.1, WorkManager 2.10.0, Navigation Compose 2.8.5

## How to open and run

1. Install **Android Studio** (Ladybug or newer) with JDK 17 and the
   Android SDK 35 platform.
2. Unzip `ShadowWave-Android.zip` (or open the `shadowwave-music/` folder).
3. In Android Studio: **File → Open** → select the project root folder
   (the one containing `settings.gradle.kts`).
4. Let Gradle sync finish. This project ships
   `gradle/wrapper/gradle-wrapper.properties` but **not** the wrapper jar;
   Android Studio will offer to generate/fetch the wrapper on first sync
   (or run `gradle wrapper --gradle-version 8.9` if you have Gradle).
5. Connect a phone with USB debugging (or start an emulator, API 26+).
6. Press **Run ▶** (the `app` configuration). Grant the notification
   permission when asked so playback controls appear.
7. Run the unit tests with `./gradlew test` (or right-click
   `MobiusTest.kt` → Run).

## Placeholder audio — replace me

The 24 fictional tracks stream from SoundHelix sample MP3s
(`https://www.soundhelix.com/examples/mp3/SoundHelix-Song-N.mp3`) purely so
playback and downloads work out of the box. To use your own catalog, edit
`app/src/main/java/com/shadowwave/music/data/Catalog.kt` (track titles,
artists, `streamUrl`s) or replace the `Catalog` object with a backend API
client. Downloads save whatever `streamUrl` returns into the offline realm.

## Architecture mapping (pattern → ShadowWave implementation)

| Traced pattern | ShadowWave |
|---|---|
| Single-activity hub (`SpotifyMainActivity`) | `MainActivity` + Compose Navigation (`ui/ShadowWaveApp.kt`): Home, Search, Library, Playlist detail, Now Playing, Settings |
| Mobius state loops (Event/Model/Effect) | `domain/Mobius.kt`: pure `update(model, event) -> Next(model, effects)`, executed by `ui/AppViewModel.kt`; JVM unit tests in `MobiusTest.kt` |
| Native playback engine + Media3 session surface | Media3 ExoPlayer in `player/PlaybackService.kt` (`MediaSessionService`, foreground `mediaPlayback`), UI handle in `player/PlayerController.kt`; queue, shuffle, repeat OFF/ALL/ONE, seek, mini-player, notification |
| Downloads as contexts → items → progress (`EsOffline`) | `download/DownloadEngine.kt`: download a whole playlist/album context; Room index in `data/Db.kt`; progress streamed as Flows, never polled |
| Blocker state machine (`DOWNLOAD_BLOCKER_*`) | `domain.evaluateBlocker(...)`: NO_CONNECTION, CELLULAR_RESTRICTED, WIFI_ONLY, STORAGE_FULL, PAUSED — computed in the engine, rendered verbatim as a banner |
| Segment streamer shared by streaming/offline; offline realm first | `PlayerController` resolver: downloaded file in the offline realm wins, otherwise stream |
| Realm-partitioned storage (locked offline vs prunable cache) | `download/Storage.kt`: `filesDir/offline` (locked) vs `cacheDir/streaming` (prunable, clearable in Settings) |
| Persisted download sessions + resume | WorkManager `download/DownloadWorker.kt`: unique work per item, network/storage constraints, exponential backoff, HTTP Range resume from `.part` files |
| License as a lease (`key-caching-max-offline-seconds`) | `downloadedAtMs + leaseDays` on each download; `DownloadEngine.revalidateLeases()` marks expired downloads (expiry removes playability, not files); lease length configurable in Settings |
| Settings as engine inputs (quality int, cellular policy) | Settings screen: download quality (Low/Normal/High label stored per download), Wi-Fi-only, cellular allowed, pause-all, lease days, storage usage |
| Download toggle + badge UI | Playlist screen download switch with context progress; per-track download badge (spinner/check/expired) |
| Encore design system | `ui/Theme.kt` + `ui/Components.kt`: original charcoal/gold/emerald system, generated gradient artwork |

Features: Home with playlist cards, Search over the catalog, Library
(Liked Songs, your playlists, ShadowWave playlists), create playlist,
add/remove tracks, like/unlike, playlist download toggle, Now Playing with
seek/shuffle/repeat, mini-player above the bottom nav.

## Project layout

```
app/src/main/java/com/shadowwave/music/
  MainActivity.kt          single-activity hub
  ShadowWaveApp.kt         Application class
  data/    Catalog.kt      fictional catalog (replace with your backend)
           Db.kt           Room: downloads, liked, user playlists
  domain/  Mobius.kt       Event/Model/Effect, pure update, blocker, lease
  player/  PlaybackService.kt, PlayerController.kt   (Media3)
  download/ DownloadEngine.kt, DownloadWorker.kt, Storage.kt
  ui/      Theme.kt, Components.kt, Screens.kt, ShadowWaveApp.kt, AppViewModel.kt
app/src/test/.../MobiusTest.kt   JVM unit tests for update/blocker/lease
```

## Verification — what was and wasn't checked

This project was authored on a machine **without the Android SDK**, so it
has **not** been compiled with Gradle/AGP and has not run on a device.
Do not treat it as build-verified until your first Android Studio sync.

What *was* verified:
- The pure-Kotlin domain layer (`domain/Mobius.kt`), the catalog
  (`data/Catalog.kt`), and the unit tests were compiled with a standalone
  Kotlin compiler and **all 7 JUnit tests pass** (play queue, toggle,
  repeat cycle, download context/progress, remove context, blocker
  precedence, lease expiry).
- A manual consistency pass: imports, manifest service/permissions,
  resource references (`@string/app_name`, `@style/Theme.ShadowWave`,
  `@drawable/ic_launcher`), version-catalog entries vs. dependencies used,
  and Compose/Media3/Room/WorkManager API usage against the pinned versions.

Known limits / next steps for a production version:
- No backend: catalog is local, no accounts, no recommendations, no
  realtime (dealer-style) sync, no DRM — downloads are plain MP3 files in
  app-private storage.
- Download quality is a stored label (SoundHelix serves one bitrate);
  wire it to per-quality URLs when you add a real catalog.
- Lease revalidation is a local stub; a real entitlement server would
  refresh leases in the background.
- First Gradle sync may surface small API/version nits; fix forward and
  keep the version catalog as the single source of truth.
