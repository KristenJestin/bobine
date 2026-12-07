# Android app

A first Android app (#145): it plays a film picked on the phone with libmpv, full screen, and keeps
its subtitles whole and readable in every fit mode. No server, no Rust yet.

- `app/`: the one module, Kotlin and Jetpack Compose. `minSdk` 29, `targetSdk` 35, `compileSdk` 36
  (the libmpv AAR asks for it). A `core/` module (the Kotlin side of the Rust core) can sit beside
  it later, included in `settings.gradle.kts`.
  - `Mpv` is the player as the logic sees it; `LibMpv` is the real one, over the prebuilt AAR
    `dev.jdtech.mpv:libmpv` (THIRD-PARTY-NOTICES.md). The tests use a fake (`app/src/test`).
  - `MpvOptions`: every option the app sets on mpv, and why: the renderer and the hardware decoder,
    the subtitles kept on the screen, the fit modes, the fonts.
  - `Playback`: what the controls do, and the state they show. `PlayerScreen`: the player's screen.
- `gradle.sh <tasks…>`: Gradle without a wrapper (downloaded once into `~/.cache/bobine-android`,
  its sum checked), with a JDK 17 or 21 and the Android SDK (`ANDROID_HOME`).
  `apps/android/gradle.sh :app:testDebugUnitTest` runs the unit tests.
- `ci.sh`: CI's `android` job, from the repository's root: the unit tests (Robolectric, offline),
  then the debug APK, kept as the run's artifact `bobine-android.apk`.

Builds and tests run on CI, not on the maintainer's machine.
