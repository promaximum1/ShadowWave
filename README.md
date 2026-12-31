# ShadowWave — Android music app

An original Spotify-*like* music app for Android (charcoal + gold + emerald,
serif display type, generated gradient artwork). No Spotify branding, assets,
code, or music is used.

- Package: `com.shadowwave.music`
- minSdk 26, targetSdk 35, compileSdk 35, JDK 17
- Kotlin 2.0.21, AGP 8.7.3, Gradle 8.9 (wrapper included), Compose BOM
  2024.12.01, Media3 1.5.1, Room 2.6.1, WorkManager 2.10.0,
  Navigation Compose 2.8.5, Coil 2.7.0

## What it does

- **YouTube Music (official):** Google OAuth + YouTube Data API v3 — search
  music videos, list/create your playlists, add tracks by videoId, import
  playlist songs, "create playlist + add first match", open in YouTube Music.
- **iTunes:** keyless metadata, artwork and 30-second previews. First launch
  shows iTunes previews so the app is never empty.
- **In-app playback is preview audio.** The YouTube Data API provides no
  audio stream, so a YouTube track plays only when a *verified* iTunes
  preview match is found (title + artist must agree); otherwise use
  "Open in YouTube Music" for the full song. Previews are labelled in the UI.
- **Library:** liked songs, your playlists, imported songs (Room), lyrics
  via LRCLIB, mini-player + Now Playing with shuffle/repeat/seek,
  notification and lock-screen controls via Media3.
- **Offline downloads** (WorkManager, Range resume, blocker state machine,
  lease expiry) are built but only accept licensed-catalog tracks.
  YouTube tracks and iTunes previews are refused: downloading them would
  break the providers' terms.

Unofficial full-song providers that were briefly integrated have been
removed, along with the in-APK MassiveMusic/7digital secret. Full-track
playback/downloads require a licensed catalog whose requests are signed on
a backend server — never put an API secret in the APK or this repo.

## How to open and run

1. Install **Android Studio** (Ladybug or newer) with JDK 17 and the
   Android SDK 35 platform.
2. **File → Open** → select this project root (contains
   `settings.gradle.kts`). Let Gradle sync finish.
3. Connect a phone with USB debugging (or an emulator, API 26+; Google
   OAuth needs a device/emulator with Google Play services).
4. Press **Run ▶** (the `app` configuration). Grant the notification
   permission when asked so playback controls appear.
5. Unit tests: `./gradlew test`

Debug builds use the standard per-machine Android debug keystore; no
keystore is committed and none is needed to build.

## YouTube / Google OAuth setup (owner step)

"Connect YouTube" will fail until this is configured in Google Cloud:

1. Create/select a Google Cloud project and enable **YouTube Data API v3**.
2. Configure the OAuth consent screen. While it is in *Testing*, add your
   Google account as a test user. The app requests the
   `https://www.googleapis.com/auth/youtube` scope, which Google treats as
   sensitive — public release needs Google verification.
3. Create an **Android OAuth client** with package `com.shadowwave.music`
   and the SHA-1 of your signing keystore. For debug builds that is the
   debug keystore on your machine:
   `keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey`
   (default password `android`). A release build needs its own client
   entry with the release keystore SHA-1.
4. No API key, `google-services.json`, or secret goes in the app or repo.
   The OAuth access token is kept in memory only and expires after about
   an hour; reconnect when prompted.

Quota note: each `search.list` call costs 100 units against the default
10,000 units/day project quota, so heavy searching can exhaust it.

## Architecture

```
app/src/main/java/com/shadowwave/music/
  MainActivity.kt          single-activity hub
  ShadowWaveApp.kt         Application class
  data/    Catalog.kt      track/playlist models + in-memory registry
           Db.kt           Room: downloads, liked, playlists, imported tracks
           RemoteMusicRepository.kt   iTunes previews + verified matching + lyrics
           YouTubeMusicRepository.kt  YouTube Data API v3 (OAuth, in-memory token)
  domain/  Mobius.kt       Event/Model/Effect, pure update, blocker, lease
  player/  PlaybackService.kt, PlayerController.kt   (Media3; controllers
           restricted to the app + system)
  download/ DownloadEngine.kt, DownloadWorker.kt, Storage.kt
  ui/      Theme.kt, Components.kt, Screens.kt, ShadowWaveApp.kt,
           AppViewModel.kt, YouTubeMusicComponents.kt

app/src/test/.../MobiusTest.kt   JVM unit tests for update/blocker/lease
```

Patterns: Mobius state loops, downloads as contexts → items → progress,
blocker state machine, offline-realm-first playback, realm-partitioned
storage (locked offline vs prunable cache), lease-based expiry, settings
as engine inputs.

## Verification — what was and wasn't checked

The pure-Kotlin domain layer and its 7 JUnit tests were verified with a
standalone Kotlin compiler when the app was first built. The Android app
itself has **not** been Gradle-compiled or device-run by the assistant
(no Android SDK in that environment) — treat the first Android Studio
sync/run on your machine as the real build check and report any errors.

Known limits: no accounts/backend/recommendations/DRM; download quality is
a stored label until a licensed catalog provides per-quality URLs; lease
revalidation is a local stub; YouTube playlists/search are not paginated
(25 playlists / 50 items / 25 results); UI strings are English-only.
