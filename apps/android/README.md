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
- Licences: every library the APK carries is named in `THIRD-PARTY-NOTICES.md` (the check
  `:app:every_bundled_library_is_in_the_notices`, run by `ci.sh`, fails on one it does not name),
  and the sources of the bundled libmpv are the release `sources-libmpv-<version>` of this
  repository (`libmpv-sources.sh`, docs/releases.md). The app has no About screen yet: the
  settings screen (#149) will say both.
- `gradle.sh <tasks…>`: Gradle without a wrapper (downloaded once into `~/.cache/bobine-android`,
  its sum checked), with a JDK 17 or 21 and the Android SDK (`ANDROID_HOME`).
  `apps/android/gradle.sh :app:testDebugUnitTest` runs the unit tests.
- `ci.sh`: CI's `android` job, from the repository's root: the unit tests (Robolectric, offline),
  then the debug APK, kept as the run's artifact `bobine-android.apk`.

- `emulator.sh`: the workflow `android-emulator.yml`, on every pull request that touches the app.
  It generates the films the tests play with ffmpeg (invented, in `app/build/emulator-media`, the
  test APK's assets), boots an x86_64 emulator (API 34, `google_apis`, decoding in software), runs
  the instrumentation tests of `app/src/androidTest`, and keeps their screenshots as the run's
  artifact `android-screens` (`screens/<test>-<step>.png`, with `instrument.txt` and `logcat.txt`).

Builds and tests run on CI, not on the maintainer's machine.

## An emulator test

A test extends `EmulatorTest` (`app/src/androidTest`), which holds the real `MainActivity`:

- `openFilm("<asset>")` opens a film of `app/build/emulator-media` as a picked one is, without the
  system picker; a new film is one more ffmpeg line in `emulator.sh`.
- `screenshot("<step>")` keeps the whole screen (mpv's `SurfaceView` included) as
  `screens/<test>-<step>.png`. A test takes one at each moment a reviewer should see.
- `waitForSubtitle` and `assertSubtitleInside` find a subtitle by its colour (yellow SRT, magenta
  ASS, colours the films' pictures never use) and fail when it leaves the picture's area.
- `FakeServer(routes)` is a media server inside the test (JSON per path, invented titles): the
  screens that talk to a server (#147 to #149) point the app at its `address`. The app's requests
  to it are cleartext HTTP to `127.0.0.1`, which a debug network security config has to allow.

Test names say the scenario (`switching_subtitle_tracks_shows_the_new_one`), as everywhere.
