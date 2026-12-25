# Android app

The Android app: it signs in to a Jellyfin server through Bobine's Rust core (#147), browses it
(the Home's rows, the libraries, a film's and a series' pages, the search: #194), and plays a film
picked on the phone with libmpv, full screen, its subtitles whole and readable in every fit mode
(#145).

- `core/`: the Kotlin side of the Rust core. Its Gradle build runs `cargo ndk` (pinned by
  `rust.sh`, API 29, the app's minSdk) to build `crates/bobine-mobile` for `arm64-v8a` and
  `x86_64`, aligned on 16 KB and stripped, and generates the UniFFI bindings
  (`org.bobine.core.ffi`) from the host's build of it. The screens never see the bindings: they
  use `BobineCore` (`RustCore` is the real one, the tests use a fake).
  - The token crosses from Rust once, as bytes handed to `SealedTokens`, which seals them at once
    with an AES-GCM key of the Android Keystore (`KeystoreSealer`) and keeps only the sealed form,
    in the preferences `tokens`. The password is a parameter of the sign-in call; the sign-in field
    is cleared once the server accepted it. Neither is ever logged, nor in a `toString`.
  - The requests are the core's (Rust, `ureq`), not Android's: the network security config does
    not apply to them, so `http://` addresses work as on the desktop, and the emulator's fake
    server on `127.0.0.1` needs no cleartext exception.
- `app/`: Kotlin and Jetpack Compose. `minSdk` 29, `targetSdk` 35, `compileSdk` 36 (the libmpv
  AAR asks for it).
  - `SignIn`: the sign-in (server address, user, password), the desktop's look. `MainActivity`'s
    `App`: a user signed in at the last start goes straight past it, to the browser.
  - `StartLogo` (#313): at a start from the icon (the launcher's intent, not an activity rebuilt,
    a notification, nor with the phone's animations off), the mark draws itself in the middle of
    the ground, turning, then flies to the page's own mark (the Home's, the sign-in's; measured
    where it is, and hidden until the flying one takes its place), the page loading under it,
    in 1.3 s; with no mark at 760 ms it fades with the ground. A tap or Back skips it. Its timeline
    is a plain function of the time (`logoFrame`), drawn by one `Canvas` that reads it in the
    drawing only. Android 12's own start screen is the ground alone. The emulator's tests turn it
    off (`EmulatorTest`), but for its own.
  - The Home at a start (#324): the core asks its rows together (`Core::home`), and the app asks it
    at once, beside whether the server answers (`HomeStart`). The last Home is kept by the core as
    each of its calls answers (`home.json` in the app's private folder, for that server and user
    only, ids, titles and image keys: no token, no address), shown at once under the logo, its
    pictures from the cache, then replaced as a refresh does; a sign-out or an ended session
    removes it. With no server, the downloads open once that is known.
  - `Browse`: the browser's pages on a back stack (the Home, a library's grid, a row's See all, a
    film, a series, the search), each sliding over the one it came from; `Models` holds what each
    page asks of the core and shows, tested against the fake core (`BrowseTest`). The core answers
    records (ids, titles, image keys), never the token or an address.
  - A page enters once (#300): it shows its placeholders, in the shape of what comes, only once it
    waited 400 ms, longer than its slide; its content then takes their place in a short
    cross-fade over them, nothing growing or sliding (`Arriving`, `Placeholders` in `Pieces`). A
    lazy list never holds another that scrolls the same way (a series' episodes on their way are rows
    of the page's own list), and a key the server gives twice gets one of its own (`keyedOnce`, #333). Each
    tap on Search in the bar focuses the field and opens the keyboard, the words typed selected
    (`Places.searches`), whatever the keyboard puts back as it opens, until the viewer acts (#317); Back from a title and a turn of the screen leave it closed.
  - The bottom bar (#238, `PlacesBar`, `Places`): Home, Search and Favorites, each place
    with its own back stack and scroll, kept in the saved state (`PlacesTest`). A second tap on the
    current place goes back to its first page, then to its top; Back from a place's first page goes
    to the Home, then out of the app. The Downloads are a page over the Home's (#294), opened from
    the Home's menu (Downloads, Open a file, Settings, Sign out) or a download's notification
    (`DownloadsTap`). With no server the app opens on Downloads, the Home under them, and the other
    pages say the server cannot be reached, with Try again and Downloads. The top of the Home (`FeaturedTop`,
    `Featuring`): the desktop's featured titles (`Core::featured`, five at most) on their backdrop,
    their logo or name, their facts, Play or Resume and More info, turning every 8 s with a
    cross-fade while seen, or with a sideways swipe (`HomeTopTest`).
  - The Home's order (#284, `HomeLayout`, `EditHome`): Continue watching first by default, in wide
    cards (the episode's still or the film's backdrop, the time left: `Card.wide`, `Card.left`
    from the core), whose round play button plays from where the viewer stopped without asking and whose picture and name open the title's page (#294); then Next up, Favorites, each library's Recently added and the
    playlists (#294: the ten made last, `Core::home_playlists`; See all lists them all with their sort). Edit Home, at
    the bottom of the Home and in the Settings, moves a row by its handle (or TalkBack's Move up and
    Move down) and hides it; the featured picture is one of the rows, hidden at first, on top when
    first, a card lower. The order is kept per account in the preferences `home`, by the rows'
    names (a library by its id): a new library comes at the end, one gone is forgotten
    (`HomeOrderTest`, `HomeOrderOnTheEmulatorTest`).
  - The watchlist (#338, `WatchlistModels`, `WatchlistScreens`): one of the viewer's playlists,
    chosen in the Settings (`Core::choose_watchlist`), its rules in the core (`Watchlist`). Its
    tile under Continue watching (a row of Edit Home, kept with the Home, read after the other
    rows and shown at the next Home rather than moving it), its page (what is left to watch, then
    the watched titles and when they leave, Keep), its button on a film's and a series' page and
    in a poster's long press. With none chosen, none of it shows (`WatchlistTest`,
    `WatchlistOnTheEmulatorTest`). Only `Core::watchlist` takes watched titles out, when the tile
    or the page is read from the server.
  - A library's grid (`GridScreens`, `LibraryModel`, #239): one line of tools (#301), the filters
    as chips at the left (Unwatched a switch, Genre and Decade lists, each choice with its cross),
    the order an icon at the right with its line under it, as on My list; each asked of the server
    over the whole library (`Core::library` takes one record), and
    the alphabet beside a grid by title, which jumps to a letter's first title, loaded or not: the
    grid keeps each poster at its place in the library. The choices are kept per library while the
    app lives, and in the saved state; each library's sort alone is kept on the phone too, in the
    preferences `library-sorts` (#397: the filters go when the app closes, and See all's and a
    genre's own orders are never written as the library's) (`LibraryTest`).
  - Marks (#236): Favorite (a heart, #294) and Watched under Play on a film's page, Favorite under a series' main
    button and Mark all watched beside its season's pill, and a long press on a poster or an episode opens its sheet of actions
    (`Actions`). `Marks` shows a press at once and asks the core (`setWatched`, `setFavourite`,
    `crates/bobine-mobile/src/marks.rs`); a refusal puts it back and says so at the bottom, a second
    press on its way asks nothing, and a list or a page read after the change has the last word, as
    the desktop's posters do (`MarksTest`).
  - Lists (#237): Favorites, a place of the bottom bar, shows one part at a time (#285): All, Films or
    Series (the favourites, the last added first, as Jellyfin dates no favourite: the last added to
    the server first). The library's sort sheet orders them by date added, title (the core's sort
    title, without its leading article) or newest year. The playlists (#294) are a row of the Home
    and a page of their own (`PlaylistsScreen`: each the mosaic of its first four posters, its name,
    its count), by the last made or by name. The part and the
    sorts are kept in the preferences `lists`. A playlist's page lists its titles in
    order; Play all plays them one after the other from the first not finished (`PlayRequest`'s
    `playlist`: the player's Next offers the title after, nothing after the last); a long press
    takes a title out at once, and the server is asked only once Undo has passed. "Add to a
    playlist", in a poster's and an episode's sheet, checks the playlists that hold the title and
    makes a new one. The words and rules are the desktop's (`bobine_core::playlists`,
    `crates/bobine-mobile/src/lists.rs`); `ListsTest` tests the screens' state.
  - People and collections (#240): a face of a cast, or a director's name, opens the person's page
    (`PersonScreen`: their films then their series, the newest first). A film of a collection
    shows the row "In this collection" under its tracks, asked beside the page and left out when
    it cannot be had (`FilmModel`); its heading opens the collection's page. The Home's library
    pills end with Collections when the server has some (`CollectionScreens`: each with its own
    poster, else its first film's, asked after the grid shows). Over
    `crates/bobine-mobile/src/people.rs` and `collections.rs`.
  - Trailer (#245) beside a film's and a series' other actions, when it has one (`Trailer`): the
    server's own file first, played in the app's player with nothing reported (`Core::trailer`), else
    an `https` page of YouTube or Vimeo, opened by the phone's app for it (`ACTION_VIEW`), never by
    mpv; nothing of the server goes with it.
  - The title pages, tidier (#258): a series' main button, first in its actions, plays the episode
    to watch (`Resume S2 · E1`, `Play S1 · E1`, its title under it), or its first again once each
    is watched (`Play again S1 · E1`, `SeriesPage.again` from the core); opened from a card of an
    episode or a notification, the page opens on that episode's season, at its top (#333).
  - The episodes to come (#355): under a season's episodes, Upcoming lists the season's own
    (`Core::upcoming_episodes`, #354: its number and title, the day in the core's words), and on
    the last season the server holds, the next season's first date (`upcomingLines`). Asked once
    the page shows, at each opening and refresh, kept through a change of season; nothing known,
    nothing shows. Once the page is scrolled, it waits while the cast under it is on the
    screen (`holdsUpcoming`), so that nothing the viewer reads moves.
  - The title pages laid out anew (#283): the large backdrop with the title, the facts ending with
    the rating and the genres (`TitleHeader`, also the Seerr request's and a downloaded title's top);
    the title's logo in place of its name when the server has one, or a downloaded film kept it
    (#373): as wide as on the Home and 88 dp high at most (`logoFit`), its room kept from the
    start so nothing moves when it comes, the name in text until then, without it, or when it
    fails, and still read by TalkBack as the heading (`TitleName`);
    Play the width of the page, the progress and the time left above it; the actions on one line of
    equal columns (`StackedAction`); the overview on three lines, unfolded by a tap; one line for
    the tracks, opening their sheet (`tracksLine`, the versions first, then each track's language
    and format). A series' season is one pill opening the list of seasons; each episode has its
    download mark (`EpisodeDownloadMark`); Download offers the next 3 episodes across the seasons
    (`Downloads.downloadNext`, the core's `queue_next`) and each season with its episodes' count
    (the server's `ChildCount`). The sheets share `ActionSheet`'s look (`Sheet`), the questions
    one dialog (`Question`, #309: its title 18 sp, its text 14 sp, a removal in red).
  - `Images`: an image's bytes are fetched by the core (`BobineCore.image`), the token in a header,
    so the app never holds an image address; they are kept decoded in memory and as files in the
    app's cache, by item, kind, tag and width. `Icons`: the app's few filled icons.
  - `Mpv` is the player as the logic sees it; `LibMpv` is the real one, over the prebuilt AAR
    `dev.jdtech.mpv:libmpv` (THIRD-PARTY-NOTICES.md). The tests use a fake (`app/src/test`).
    Every call to mpv waits for its core, which a stalled decoder can hold for ever (#260): the
    main thread's calls go in order to a thread of their own (`mpv-calls`), the tracks are read
    there, and the main thread waits only for mpv to let go of the surface, two seconds at most;
    past that the player is given up, the server told where the film stopped, and the film closes.
    A playing film with neither a picture nor a word of mpv for ten seconds, whose mpv then does
    not answer a question within two seconds (one waiting for a slow server answers at once), has a
    stalled decoder (#268): it goes on where it was, paused if the viewer paused it, with a new mpv
    on a new surface, decoding in software; a second
    stall says "This film stopped playing.", whose Try again starts over with the phone's decoder.
  - `MpvOptions`: every option the app sets on mpv, and why: the renderer and the hardware decoder,
    the scalers (bilinear: no table of weights, #226), the subtitles kept on the screen, the fit
    modes, the fonts.
  - `Playback`: what the controls do, and the state they show. `PlayerScreen`: the player's screen,
    the desktop's look made for a thumb (#205): the title and its line, −10 s, play, +10 s, the seek
    bar with the trickplay thumbnail above the finger (tiles fetched by the core as bytes), the
    audio and subtitles panel, the settings sheet (fit, speed, statistics); a double tap on either
    half skips 10 s, a drag up or down on the left half changes the brightness (the phone's comes
    back when the player closes), on the right half the volume. Until the first picture it shows
    the title over black, so nothing mpv draws while the phone turns is seen.
  - The player's mark (#345, `PlayerReel` for its poses, `PlayerMarks` for the screens, both over
    `Reel` and `ReelPoses`): a film opening past 400 ms shows the mark over black, a hole lit at
    each real step (the server's answer, the file loaded, the first picture), then a circle opens
    over the playing film; mpv waiting for its cache past 400 ms darkens the picture under the mark,
    its arc the cache's filling (in the middle button while the controls show); a change of quality
    shows it waiting; the server lost, its ball falling; the next episode's countdown, emptying.
    With the phone's animations off nothing turns, and each state still reads.
  - Downloads (#149): the desktop's engine through the core (`Downloads`, `RustDownloads` over
    `crates/bobine-mobile/src/downloads.rs`), one queue per process (`Phone`), in the app's own
    storage (`getExternalFilesDir`, data the system never clears). `Workers`: WorkManager runs the
    queue on an unmetered network only (Wi-Fi) unless the Settings say any network, with a notification of its progress, and sends the
    plays made offline once any network is there, even with the app closed. When the system stops
    the work (Wi-Fi gone, a time limit) or the user signs out, the transfer stops with it and the
    download stays queued; a cut or a failing server (5xx) queues it again, and the queue starts
    again at each signed-in start. `DownloadsScreen`: the
    Downloads page (each download's version and size, Play when it is whole, its progress while
    it comes, an update available started from it) and a downloaded title's page, with a film
    page's look; `DownloadButton`: Download under Play, then its progress, then Downloaded. A
    press on a download, the film's button or an episode's mark, opens what is on the phone (the
    version and its size) with Remove, Cancel while it comes, Resume or Try again (#298); a
    series' Download sheet removes a season's downloads after a confirmation. The title playing
    is never removed (`LocalPlaying`). A
    start whose server does not answer opens on the Downloads page (`Offline`), shown while the
    server is asked. With the phone's storage missing nothing downloads and the page says so
    (`NoStorage`): never the app's internal folder, where the downloads would look gone. Signing
    out says the downloads stay on the phone and offers to remove them with it (`SignOutModel`).
  - `NewEpisodes` (#243): the desktop's check of new episodes (`bobine_core::episodes`), run by
    WorkManager every three hours with the app closed (any network, battery not low) on the
    session of the last start, what it saw kept per account in `new-episodes.toml` in the app's
    private folder (`crates/bobine-mobile/src/episodes.rs`). One notification per series, grouped,
    in the "New episodes" channel: the series' name, what it gained, its poster (the core's bytes,
    scaled down). A tap opens the series on that season, for the account it was told to only.
    Signing out, or the server ending the session, cancels the checks. Android 13's permission to
    notify is asked once, at the first start signed in, unless the Download button asked it.
  - `PlayFromServer(player, PlayRequest(id, version))`: a film or an episode of the server, what a
    page's Play calls (an episode in several versions asks which one first, as a film's pills do). It starts where the server says the viewer stopped, never asked (#308), from the start for
    `PlayRequest.fromStart` (a film's Start over, the long press's Play from the start), then plays in
    `PlayerScreen`. The core (`RustPlayer`, `crates/bobine-mobile/src/play.rs`) opens the stream,
    direct play first and the server's conversion once when the file does not play (the embedded
    subtitle shown asked of it, as on the desktop), and decides every report from what the player
    hands it each second (`ServerPlay`). A server out of reach says so, with Try again; a session
    the server ended goes back to the sign-in. The token never rides
    in an address: the core takes it out and mpv sends it as an `Authorization` header
    (`http-header-fields`), since mpv logs the address it opens. FFmpeg would send that header
    again to whatever host a redirect names, so mpv follows none (`max_redirects=0`, which reaches
    a conversion's segments too); the core follows the server's own redirects itself, with the
    token in its header but only to the server's host, all at once and 3 s at most, and gives mpv
    where they lead (#221). Over https, mpv checks the
    server's certificate (`tls-verify`) against the authorities of the chain the phone itself
    verified for that server, written for it as a PEM file before the player opens (`Authorities`):
    never the whole store, which FFmpeg's mbedTLS refuses when one authority does not parse. The fit mode and the subtitles' size are kept from one film to
    the next (`PlayerPrefs`).
  - `Update` (#242): the app offers its next version. A release's or a beta's build, on a phone
    (never a debug build or an emulator), reads the public releases on GitHub at a start (at most
    once in six hours) or when asked (Check for updates, in the Settings' About), with its own `HttpsURLConnection` (no account, nothing of the
    server's client, redirects followed by hand to GitHub's hosts only). Its card on the Home
    downloads the APK into the cache, checks its package, its version code and its signers against
    the installed app's (`PackageManager`, SHA-256), then hands it to `PackageInstaller`, which asks.
    From Android 12 the session asks for no window (#328, `UPDATE_PACKAGES_WITHOUT_USER_ACTION`),
    Android closing the app; a film open waits to be closed first. The version handed over is
    marked before the commit, and the new one, told it was replaced (`Replaced`), posts "Bobine is
    up to date" once, when notifications are allowed (`UpdatedNotice`, channel Updates). A release
    is offered the releases, a beta the betas too; the Settings' Get the betas changes it (#387),
    kept in `UpdateMemory` and never touched on for a beta, which writes it at its start so that
    the release that replaces it still gets the next betas. Turned on, it looks at once; turned
    off, a beta found is no longer offered. Never a version below the one installed.
  - The phone around the film (#235): `MediaControls` is what a focus change, unplugged headphones
    or a key do to the player (tested over the fake mpv); `PlayerMedia` takes the audio focus as a
    film's, hears the headphones go, and keeps Android's own `MediaSession` (title, line, the
    poster's pixels from the core, length, position) with the notification that carries it to the
    lock screen and the shade; `SmallWindow` keeps a playing film in picture in picture when the
    app is left, and closing it leaves the film as Back does.
- `SettingsScreen` (#241): the Settings, opened from the Home's menu, cards as the desktop's.
  Playback: the picture and the subtitle size the next film starts with (`PlayerPrefs`, the
  player's own values), an intro skipped by itself (`ServerPlay.skipByItself`, the button's call,
  once per intro) and the next episode played by itself after ten seconds to refuse it (`UpNext`,
  as the desktop counts), in the small window too. Downloads: Only on
  Wi-Fi (`Downloading.setWifiOnly`: off starts a waiting queue, on stops a run, its part kept), the
  space, and the watched downloads removed (finished and watched, offline plays counted), now or
  by themselves (#299, `WatchedRemoval`): on, a download watched and not played again for 3, 7, 14
  or 30 days goes, by the core's rule (`bobine_core::downloads::removal`: the server's last play
  as the last sync heard it, the offline journal's, never one playing, coming, or started again),
  run by WorkManager once a day with the app closed and at each start; turning it on says how many
  go now and asks first, and the Downloads page says when each goes. About: the
  version, the server's name and version, the licences.
- The last crash (#334, `Crashes`): `BobineApp` sets, before anything else of the process, a handler
  that writes an uncaught exception (the date, the app's version, the phone, Android's version, the
  stack trace with its causes) to `files/crash/last-crash.txt`, the last one replacing the one
  before, then calls the handler that was there, which closes the app; a crash while writing it
  changes nothing. A native crash (the player's) or an "app not responding" is read at the next
  start from Android's record (`getHistoricalProcessExitReasons`, Android 11 and later), each once.
  Every message goes through `scrub` first (addresses, hosts, IP addresses, paths, ids, token-like
  runs, what follows a secret's name); the frames are code, kept as they are. The Settings' About
  shows "Last crash" and its date only when there is one; its sheet shares the file through
  Android's share sheet (`FileProvider`, over that folder only) or deletes it. Nothing leaves the
  phone without that press; signing out removes it (`afterSignOut`).
- Seerr (#246): the desktop's Discover and requests (`SeerrModels`, `SeerrScreens`, over
  `crates/bobine-mobile/src/requests.rs`, which holds the desktop's words; the rules are the core's).
  The Settings' Integrations card takes Seerr's address and API key, typed as the sign-in's address
  is (`http://` reaches a server of the home network, the core's own requests): Save tests them and
  keeps them only when Seerr accepts them. The key crosses into the core once, is sealed by the
  vault as the token is, under a name of its own (`seerr-api-key:<account>`), and never comes back
  to Kotlin: the field empties, then says a key is saved. Once set up, the Home's pills open
  Discover (its rows, then My requests); a title's page asks for a film, or a series by season; one
  the server holds opens its own page. When Seerr has a 4K Radarr (or Sonarr) and lets the viewer
  ask in 4K (`/settings/public`, the user's permissions), Request offers Standard or 4K in a sheet,
  and the 4K state shows in a pill of its own (`4K · Pending`), as Seerr keeps the two apart;
  without it, or when Seerr cannot say, nothing of 4K shows (#271); the search ends with "Not on your server". TMDb's pictures
  come from the core as bytes, without the key (`Images`, `tmdbPicture`). Signing out forgets the
  key and the address (`SeerrTest`, `SeerrOnTheEmulatorTest`, `crates/bobine-mobile/tests/requests.rs`).
- The debug APK is signed with `app/debug.keystore`, kept in the repository (debug only, public by
  nature, its password `android`): two debug builds of CI install over each other, downloads kept.
  It signs nothing that is released.
- Its version is the repository's (`tools/version.sh`), its `versionCode` from `version-code.sh`,
  given by CI; the release key signs the APK a beta or a release carries, in CI's `android-sign`
  job (docs/releases.md, "The Android app").
- Licences: every library the APK carries is named in `THIRD-PARTY-NOTICES.md` (the check
  `:app:every_bundled_library_is_in_the_notices`, run by `ci.sh`, fails on one it does not name),
  and the sources of the bundled libmpv are the release `sources-libmpv-<version>` of this
  repository (`libmpv-sources.sh`, docs/releases.md). The Settings page's About shows the notices,
  copied among the APK's assets by the task `noticesAsset`.
- `gradle.sh <tasks…>`: Gradle without a wrapper (downloaded once into `~/.cache/bobine-android`,
  its sum checked), with a JDK 17 or 21 and the Android SDK (`ANDROID_HOME`).
  `apps/android/gradle.sh :app:testDebugUnitTest` runs the unit tests.
- `ci.sh`: CI's `android` job, from the repository's root: the Rust core, the unit tests
  (Robolectric, offline), the debug APK, kept as the run's artifact `bobine-android.apk`, and the
  release APK, unsigned, for `android-sign`.

- `emulator.sh`: the workflow `android-emulator.yml`, on every pull request that touches the app.
  It generates the films the tests play with ffmpeg (invented, in `app/build/emulator-media`, the
  test APK's assets), boots an x86_64 emulator (API 34, `google_apis`, decoding in software), runs
  the instrumentation tests of `app/src/androidTest`, and keeps their screenshots as the run's
  artifacts (`screens/<test>-<step>.png`, with `instrument.txt` and `logcat.txt`). Two emulators
  run side by side, each with half of the suite (`HALF`): `android-screens-0` and `-1`.
  Up to three failed tests run again, each alone (`again.txt`): one that then passes is a flake, said
  in a warning on the run, and the job stays green.

Builds and tests run on CI, not on the maintainer's machine.

## An emulator test

A test extends `EmulatorTest` (`app/src/androidTest`), which holds the real `MainActivity`:

- `openFilm("<asset>")` opens a film of `app/build/emulator-media` as a picked one is, without the
  system picker; a new film is one more ffmpeg line in `emulator.sh`.
- `screenshot("<step>")` keeps the whole screen (mpv's `SurfaceView` included) as
  `screens/<test>-<step>.png`. A test takes one at each moment a reviewer should see. Every
  capture with the player on it fails when the picture is drawn under a black grid (`gridLines`,
  #226).
- `waitForSubtitle` and `assertSubtitleInside` find a subtitle by its colour (yellow SRT, magenta
  ASS, colours the films' pictures never use) and fail when it leaves the picture's area.
- `FakeServer(routes)` is a media server inside the test (JSON or a PNG per path, a route able to
  ask for query parameters too, invented titles): the
  screens that talk to a server (#147 to #149) point the app at its `address`
  (`SignInOnTheEmulatorTest`). The core reaches it in cleartext HTTP from Rust, which Android's
  network security config does not govern.

Test names say the scenario (`switching_subtitle_tracks_shows_the_new_one`), as everywhere.
