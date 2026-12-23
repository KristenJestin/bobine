//! Playing a film or an episode of the core's fake Jellyfin server from the phone (#148): what the
//! player opens, and what the server is told, by the core's rules.

use std::collections::HashMap;
use std::sync::{Arc, Mutex};

use bobine_core::downloads::Disk;
use bobine_core::jellyfin::fake::{
    EPISODE, FILM, FakeServer, IMAGE, LATER_SEASON_EPISODE, PASSWORD, SERIES, SOURCE, Seen, TILE,
    TOKEN, TRAILER, TRANSCODE_SESSION, USER,
};
use bobine_mobile::{
    Core, Downloader, FirstTracks, Marked, MobileError, NextEpisode, PlayerTick, Playing, RunEnd,
    RunStop, Step, Stretch, Thumbnails, TokenVault,
};
use tempfile::TempDir;

#[derive(Default)]
struct MemoryVault {
    tokens: Mutex<HashMap<String, Vec<u8>>>,
}

impl TokenVault for MemoryVault {
    fn keep(&self, account: String, token: Vec<u8>) -> Result<(), MobileError> {
        self.tokens.lock().unwrap().insert(account, token);
        Ok(())
    }

    fn read(&self, account: String) -> Result<Option<Vec<u8>>, MobileError> {
        Ok(self.tokens.lock().unwrap().get(&account).cloned())
    }

    fn forget(&self, account: String) -> Result<(), MobileError> {
        self.tokens.lock().unwrap().remove(&account);
        Ok(())
    }
}

struct Phone {
    fake: FakeServer,
    _folder: TempDir,
    core: Arc<Core>,
}

impl Phone {
    /// A phone signed in to the fake server.
    fn new() -> Phone {
        let fake = FakeServer::start();
        let folder = tempfile::tempdir().unwrap();
        let core = Core::new(
            folder.path().to_string_lossy().into_owned(),
            "Invented Phone".into(),
            Arc::new(MemoryVault::default()),
        )
        .unwrap();
        core.sign_in(fake.url.clone(), USER.into(), PASSWORD.into())
            .unwrap();
        Phone {
            fake,
            _folder: folder,
            core,
        }
    }

    fn play(&self, item: &str) -> Arc<Playing> {
        self.play_at(item, None)
    }

    /// `item` at the quality `cap`, in bits per second: none for Original.
    fn play_at(&self, item: &str, cap: Option<u64>) -> Arc<Playing> {
        self.core.play(item.into(), None, cap).unwrap()
    }

    /// The bodies of the server's PlaybackInfo asked for the film, in order.
    fn asked_playback(&self) -> Vec<serde_json::Value> {
        self.fake
            .seen()
            .into_iter()
            .filter(|seen| seen.path == format!("/Items/{FILM}/PlaybackInfo"))
            .map(|seen| seen.json())
            .collect()
    }

    /// The reports the server was sent, in order.
    fn reports(&self) -> Vec<Seen> {
        self.fake
            .seen()
            .into_iter()
            .filter(|seen| seen.method == "POST" && seen.path.starts_with("/Sessions/Playing"))
            .collect()
    }

    fn paths(&self) -> Vec<String> {
        self.reports().into_iter().map(|seen| seen.path).collect()
    }
}

/// The player at `position` of a film of 110 minutes, loaded and showing its picture.
fn at(position: f64) -> PlayerTick {
    PlayerTick {
        loaded: true,
        position: Some(position),
        paused: false,
        seeks: 0,
        duration: 6600.,
        ended: false,
        failed: false,
        picture: true,
        tracks_known: false,
        audio: None,
        subtitle: None,
        external_subtitle: None,
    }
}

fn ticks(seconds: f64) -> i64 {
    (seconds * 10_000_000.).round() as i64
}

#[test]
fn playing_a_film_reports_start_progress_and_stop() {
    let phone = Phone::new();
    let playing = phone.play(FILM);
    playing.begin(0.);
    playing.update(PlayerTick {
        loaded: false,
        position: None,
        ..at(0.)
    });
    assert_eq!(phone.paths(), Vec::<String>::new(), "told before it loaded");

    playing.update(at(1.));
    playing.update(PlayerTick {
        paused: true,
        ..at(12.)
    });
    assert!(playing.finish(PlayerTick {
        paused: true,
        ..at(30.)
    }));

    assert_eq!(
        phone.paths(),
        [
            "/Sessions/Playing",
            "/Sessions/Playing/Progress",
            "/Sessions/Playing/Stopped"
        ]
    );
    let reports = phone.reports();
    assert_eq!(reports[1].json()["IsPaused"], true);
    assert_eq!(reports[2].json()["PositionTicks"], ticks(30.));
    assert_eq!(reports[2].json()["ItemId"], FILM);
}

#[test]
fn reaching_the_end_marks_the_film_watched() {
    let phone = Phone::new();
    let playing = phone.play(FILM);
    playing.begin(0.);
    playing.update(at(6500.));
    playing.update(PlayerTick {
        ended: true,
        ..at(6598.)
    });
    assert!(playing.finish(at(6598.)));

    let reports = phone.reports();
    let stopped: Vec<_> = reports
        .iter()
        .filter(|seen| seen.path == "/Sessions/Playing/Stopped")
        .collect();
    assert_eq!(stopped.len(), 1, "{reports:?}");
    // Past Jellyfin's `MaxResumePct` of the runtime: the server marks it played.
    assert_eq!(stopped[0].json()["PositionTicks"], ticks(6598.));
}

#[test]
fn a_film_started_elsewhere_offers_to_resume() {
    let phone = Phone::new();
    let playing = phone.play(FILM);
    assert_eq!(playing.resume_at(), Some(1200.));

    playing.begin(1200.);
    // Loaded, before mpv says where it is: the resume point is not wiped.
    playing.update(PlayerTick {
        position: None,
        ..at(0.)
    });
    assert!(playing.finish(PlayerTick {
        position: None,
        ..at(0.)
    }));
    let reports = phone.reports();
    assert_eq!(reports[0].path, "/Sessions/Playing");
    assert_eq!(reports[0].json()["PositionTicks"], ticks(1200.));
}

#[test]
fn an_external_subtitle_from_the_server_can_be_chosen() {
    let phone = Phone::new();
    let playing = phone.play(FILM);
    let subtitles = playing.subtitles();
    let found: Vec<(i32, Option<String>)> = subtitles
        .iter()
        .map(|s| (s.index, s.language.clone()))
        .collect();
    assert_eq!(
        found,
        [(5, Some("spa".to_string())), (6, Some("ger".to_string()))]
    );
    assert_eq!(subtitles[0].title, "Spanish - SUBRIP - External");

    let url = playing.subtitle_url(5).unwrap();
    assert!(url.starts_with(&phone.fake.url), "{url}");
    assert!(url.contains("/Subtitles/5/"), "{url}");
    assert!(
        !url.contains(TOKEN),
        "the token is in the subtitle's address"
    );
    assert_eq!(
        playing.subtitle_url(3),
        None,
        "an embedded track is no file"
    );
}

#[test]
fn the_page_and_the_player_name_a_track_the_same_way() {
    let phone = Phone::new();
    let page = phone.core.film(FILM.into()).unwrap();
    let version = &page.versions[0];
    let playing = phone.play(FILM);
    let names = playing.track_names();
    // The page gives each track in its two parts (#283): put together, they read as the player's.
    let whole = |tracks: &[bobine_mobile::TrackLabel]| -> Vec<String> {
        tracks
            .iter()
            .map(|track| match track.format.as_str() {
                "" => track.language.clone(),
                format => format!("{} · {format}", track.language),
            })
            .collect()
    };
    assert_eq!(names.audio, whole(&version.audio));
    // The file's own subtitles first, then the files beside it, as the page lists them.
    let beside: Vec<String> = playing.subtitles().into_iter().map(|s| s.name).collect();
    assert_eq!(
        names
            .subtitles
            .iter()
            .chain(&beside)
            .cloned()
            .collect::<Vec<_>>(),
        whole(&version.subtitles)
    );
    assert_eq!(
        beside,
        [
            "Spanish · SRT · external file",
            "German · ASS · forced · external file"
        ]
    );

    // A conversion holds other tracks: the player keeps its own names for them.
    let converted = phone.play_at(FILM, Some(MOBILE_DATA));
    assert_eq!(converted.line(), "1998 · converted, 8 Mb/s");
    assert!(converted.track_names().audio.is_empty());
    assert!(converted.track_names().subtitles.is_empty());
}

#[test]
fn the_stream_url_never_reaches_a_log() {
    let phone = Phone::new();
    let playing = phone.play(FILM);
    let url = playing.url();
    assert!(url.starts_with(&phone.fake.url), "{url}");
    assert!(url.contains("static=true"), "{url}");
    assert!(!url.contains(TOKEN), "the token is in the stream's address");
    assert!(!url.to_lowercase().contains("apikey"), "{url}");
    assert_eq!(
        playing.header(),
        Some(format!("Authorization: MediaBrowser Token=\"{TOKEN}\""))
    );
}

#[test]
fn the_intro_can_be_skipped() {
    let phone = Phone::new();
    let marked = phone.play(FILM).marked();
    assert_eq!(
        marked,
        [
            Marked {
                kind: Stretch::Recap,
                start: 0.,
                end: 90.
            },
            Marked {
                kind: Stretch::Intro,
                start: 90.,
                end: 150.
            },
            Marked {
                kind: Stretch::Preview,
                start: 7080.,
                end: 7140.
            },
            Marked {
                kind: Stretch::Credits,
                start: 7140.,
                end: 7860.
            },
        ]
    );
}

#[test]
fn the_next_episode_is_offered_at_the_end() {
    let phone = Phone::new();
    let playing = phone.play(EPISODE);
    assert_eq!(playing.title(), "Tidewater · S2 · E1 · Low Water");
    assert_eq!(
        playing.next_episode(2875., 2880.),
        Some(NextEpisode {
            id: "e0000000000000000000000000000022".into(),
            label: "S2 · E2 · Bell Tower".into(),
            version: None,
        })
    );
    assert_eq!(phone.play(FILM).next_episode(6598., 6600.), None);
}

#[test]
fn the_next_episode_keeps_the_version() {
    let phone = Phone::new();
    phone.fake.state.lock().unwrap().episode_versions =
        vec![("1080p", 1920, 1080), ("2160p", 3840, 2160)];
    // The second version of the episode, as the series page's choice plays it.
    let playing = phone
        .core
        .play(
            EPISODE.into(),
            Some("5a000000000000000000000000002101".into()),
            None,
        )
        .unwrap();
    let next = playing
        .next_episode(2875., 2880.)
        .expect("the next one offered");
    assert_eq!(next.id, "e0000000000000000000000000000022");
    assert_eq!(
        next.version.as_deref(),
        Some("5a000000000000000000000000002201"),
        "the next episode does not keep the 2160p version playing"
    );
}

#[test]
fn a_cut_stream_offers_no_next_episode() {
    let phone = Phone::new();
    let playing = phone.play(EPISODE);
    assert_eq!(
        playing.next_episode(40. * 60., 48. * 60.),
        None,
        "an episode whose stream ended at 40 minutes of 48 offers the next"
    );
}

#[test]
fn a_film_that_plays_on_after_its_stream_ended_reports_where_it_stops() {
    let phone = Phone::new();
    let playing = phone.play(FILM);
    playing.begin(0.);
    playing.update(at(60.));
    // The network went: mpv played its cache out and said the end, at 40 minutes of 110.
    playing.update(PlayerTick {
        ended: true,
        ..at(2400.)
    });
    // The viewer seeks: the film plays on.
    playing.update(PlayerTick {
        seeks: 1,
        ..at(3000.)
    });
    assert!(playing.finish(PlayerTick {
        seeks: 1,
        ..at(3600.)
    }));

    let reports = phone.reports();
    let last = reports.last().unwrap();
    assert_eq!(last.path, "/Sessions/Playing/Stopped");
    assert_eq!(
        last.json()["PositionTicks"],
        ticks(3600.),
        "the server keeps where the stream ended, not where the viewer left"
    );
}

#[test]
fn nothing_is_converted_before_the_film_begins() {
    let phone = Phone::new();
    let playing = phone.play(FILM);
    // The start choice is still open: the player has opened nothing yet.
    let step = playing.update(PlayerTick {
        loaded: false,
        position: None,
        failed: true,
        picture: false,
        ..at(0.)
    });
    assert_eq!(step, Step::Plays);
    assert_eq!(phone.paths(), Vec::<String>::new(), "told before it began");
}

#[test]
fn the_server_default_tracks_are_played_first() {
    let phone = Phone::new();
    // The server's choice: the French audio (the second of the file), the French subtitle (the
    // second of the file's own).
    assert_eq!(
        phone.play(FILM).first_tracks(),
        FirstTracks {
            audio: Some(2),
            subtitle: Some(2),
            external: None,
            none: false,
        }
    );
}

#[test]
fn the_tracks_playing_are_the_ones_reported() {
    let phone = Phone::new();
    let playing = phone.play(FILM);
    playing.begin(0.);
    // The viewer picked the English audio and the German subtitle file of the server.
    let shown = PlayerTick {
        tracks_known: true,
        audio: Some(0),
        external_subtitle: Some(6),
        ..at(1.)
    };
    playing.update(shown.clone());
    assert!(playing.finish(PlayerTick {
        position: Some(30.),
        ..shown
    }));

    // The tracks ride in the reports of a playback (a stop names none).
    let reports = phone.reports();
    let started = &reports[0];
    assert_eq!(started.path, "/Sessions/Playing");
    assert_eq!(started.json()["AudioStreamIndex"], 1);
    assert_eq!(started.json()["SubtitleStreamIndex"], 6);
}

#[test]
fn a_file_that_does_not_play_is_converted_once() {
    let phone = Phone::new();
    let playing = phone.play(FILM);
    playing.begin(0.);
    let step = playing.update(PlayerTick {
        loaded: false,
        position: Some(42.),
        picture: false,
        failed: true,
        ..at(0.)
    });
    assert_eq!(step, Step::Reload { from: 42. });
    let url = playing.url();
    assert!(url.contains("master.m3u8"), "{url}");
    assert!(
        !url.contains(TOKEN),
        "the token is in the conversion's address"
    );

    let again = playing.update(PlayerTick {
        loaded: false,
        position: None,
        picture: false,
        failed: true,
        ..at(0.)
    });
    assert_eq!(again, Step::CannotPlay);
}

#[test]
fn the_player_names_a_film_by_its_year_its_version_and_how_it_plays() {
    let phone = Phone::new();
    let playing = phone.play(FILM);
    assert_eq!(playing.heading(), "The Quiet Harbour");
    assert_eq!(playing.line(), "1998 · 4K HDR10 · direct play");
    playing.begin(0.);
    let step = playing.update(PlayerTick {
        loaded: false,
        failed: true,
        picture: false,
        ..at(0.)
    });
    assert_eq!(step, Step::Reload { from: 0. });
    assert_eq!(playing.line(), "1998 · 4K HDR10 · converted by the server");
}

#[test]
fn the_player_names_an_episode_by_its_series_and_its_number() {
    let phone = Phone::new();
    let playing = phone.play(EPISODE);
    assert_eq!(playing.heading(), "Tidewater");
    assert_eq!(playing.line(), "S2 · E1 · Low Water · 1080p");
}

#[test]
fn the_thumbnails_come_from_the_core_as_bytes() {
    let phone = Phone::new();
    let playing = phone.play(FILM);
    assert_eq!(
        playing.thumbnails(),
        Some(Thumbnails {
            width: 320,
            height: 180,
            columns: 10,
            rows: 10,
            count: 660,
            interval: 10.,
        })
    );
    assert_eq!(playing.tile(3).unwrap(), TILE);
    let asked = phone
        .fake
        .last("GET", &format!("/Videos/{FILM}/Trickplay/320/3.jpg"));
    assert!(
        asked.query.iter().all(|(_, value)| !value.contains(TOKEN)),
        "the token is in a tile's address"
    );
    assert!(
        asked
            .authorization
            .is_some_and(|header| header.contains(TOKEN)),
        "a tile was asked without the token in its header"
    );
}

#[test]
fn the_poster_comes_from_the_core_as_bytes() {
    let phone = Phone::new();
    let playing = phone.play(FILM);
    assert_eq!(playing.poster().as_deref(), Some(IMAGE));
    let asked = phone
        .fake
        .last("GET", &format!("/Items/{FILM}/Images/Primary"));
    assert!(
        asked.query.iter().all(|(_, value)| !value.contains(TOKEN)),
        "the token is in the poster's address"
    );
}

#[test]
fn a_film_without_thumbnails_has_none() {
    let phone = Phone::new();
    phone.fake.state.lock().unwrap().no_trickplay = true;
    assert_eq!(phone.play(FILM).thumbnails(), None);
}

#[test]
fn a_converted_film_keeps_its_embedded_subtitle() {
    let phone = Phone::new();
    let playing = phone.play(FILM);
    playing.begin(0.);
    // The viewer shows the English subtitle of the file (its first own, the server's index 3).
    let shown = PlayerTick {
        tracks_known: true,
        subtitle: Some(0),
        ..at(1.)
    };
    playing.update(shown.clone());
    let step = playing.update(PlayerTick {
        picture: false,
        failed: true,
        loaded: false,
        ..shown
    });
    assert_eq!(step, Step::Reload { from: 1. });

    let asked = phone
        .fake
        .seen()
        .into_iter()
        .rfind(|seen| seen.path == format!("/Items/{FILM}/PlaybackInfo"))
        .unwrap();
    assert_eq!(
        asked.json()["SubtitleStreamIndex"],
        3,
        "the conversion was asked without the subtitle shown"
    );
    assert!(
        playing.subtitles().iter().any(|s| s.index == 3),
        "the subtitle the server extracted is not offered"
    );
    assert_eq!(
        playing.first_tracks(),
        FirstTracks {
            audio: None,
            subtitle: None,
            external: Some(3),
            none: false,
        },
        "the converted film does not start with its subtitle"
    );
}

#[test]
fn the_last_episode_of_a_season_offers_the_next_season() {
    let phone = Phone::new();
    phone.fake.state.lock().unwrap().later_season = true;
    let playing = phone.play(EPISODE);
    assert_eq!(
        playing.next_episode(2875., 2880.),
        Some(NextEpisode {
            id: LATER_SEASON_EPISODE.into(),
            label: "S3 · E1 · Slack Tide".into(),
            version: None,
        }),
        "the last episode of season 2 does not offer the first of season 3"
    );
}

/// mpv could not open the file: it ended before it loaded.
fn failed() -> PlayerTick {
    PlayerTick {
        loaded: false,
        position: None,
        picture: false,
        failed: true,
        ..at(0.)
    }
}

#[test]
fn a_server_out_of_reach_is_not_a_film_that_cannot_play() {
    let Phone {
        fake,
        _folder,
        core,
    } = Phone::new();
    let playing = core.play(FILM.into(), None, None).unwrap();
    playing.begin(0.);
    // The server goes away before mpv reads the film.
    drop(fake);
    assert_eq!(
        playing.update(failed()),
        Step::Unreachable,
        "a server out of reach is said to be a film that cannot play"
    );
}

#[test]
fn an_expired_session_leads_to_the_sign_in() {
    let phone = Phone::new();
    let playing = phone.play(FILM);
    playing.begin(0.);
    phone.fake.state.lock().unwrap().revoked = true;
    assert_eq!(
        playing.update(failed()),
        Step::SignedOut,
        "a session the server ended is said to be a film that cannot play"
    );
}

#[test]
fn a_server_out_of_reach_at_the_opening_says_so() {
    let Phone {
        fake,
        _folder,
        core,
    } = Phone::new();
    drop(fake);
    let opened = core.play(FILM.into(), None, None);
    assert!(
        matches!(opened, Err(MobileError::Unreachable { .. })),
        "a server out of reach is said as a refusal: {:?}",
        opened.err()
    );
}

#[test]
fn a_redirect_within_the_server_lands_before_the_player_opens() {
    let phone = Phone::new();
    let fake = &phone.fake;
    fake.state.lock().unwrap().moved = vec![
        (
            format!("/Videos/{FILM}/stream"),
            "/proxied/stream?static=true".into(),
        ),
        (
            format!("/Videos/{FILM}/{SOURCE}/Subtitles/5/Stream.srt"),
            "/proxied/5.srt".into(),
        ),
        (
            format!("/videos/{FILM}/master.m3u8"),
            "/proxied/master.m3u8".into(),
        ),
    ];
    let playing = phone.play(FILM);
    // mpv follows no redirect: it opens where the server's own lead.
    assert_eq!(
        playing.url(),
        format!("{}/proxied/stream?static=true", fake.url)
    );
    assert_eq!(
        playing.subtitle_url(5),
        Some(format!("{}/proxied/5.srt", fake.url))
    );
    playing.begin(0.);
    let step = playing.update(PlayerTick {
        loaded: false,
        position: Some(42.),
        picture: false,
        failed: true,
        ..at(0.)
    });
    assert_eq!(step, Step::Reload { from: 42. });
    assert_eq!(playing.url(), format!("{}/proxied/master.m3u8", fake.url));
    let asked: Vec<Seen> = fake
        .seen()
        .into_iter()
        .filter(|seen| seen.method == "HEAD")
        .collect();
    assert!(
        asked.iter().all(|seen| seen.authorization.is_some()),
        "a step was asked without the token the player will send: {asked:?}"
    );
}

#[test]
fn a_server_that_does_not_answer_head_delays_the_opening_three_seconds_at_most() {
    let phone = Phone::new();
    phone.fake.state.lock().unwrap().stall_heads = std::time::Duration::from_secs(20);
    let asked = std::time::Instant::now();
    let playing = phone.play(FILM);
    let waited = asked.elapsed();
    assert!(
        waited < std::time::Duration::from_secs(6),
        "the opening waited {waited:?}"
    );
    assert!(
        playing
            .url()
            .starts_with(&format!("{}/Videos/{FILM}/stream?", phone.fake.url)),
        "{}",
        playing.url()
    );
    assert!(
        playing
            .subtitle_url(5)
            .is_some_and(|url| url.starts_with(&format!(
                "{}/Videos/{FILM}/{SOURCE}/Subtitles/5/",
                phone.fake.url
            ))),
        "{:?}",
        playing.subtitle_url(5)
    );
}

#[test]
fn a_redirect_to_another_host_is_left_to_the_player_which_follows_none() {
    let phone = Phone::new();
    let elsewhere = FakeServer::start();
    phone.fake.state.lock().unwrap().moved = vec![(
        format!("/Videos/{FILM}/stream"),
        format!("{}/elsewhere", elsewhere.url),
    )];
    let playing = phone.play(FILM);
    assert!(
        playing
            .url()
            .starts_with(&format!("{}/Videos/{FILM}/stream?", phone.fake.url)),
        "{}",
        playing.url()
    );
    assert!(elsewhere.seen().is_empty(), "another host was asked");
}

#[test]
fn a_remote_playlist_never_gets_the_token() {
    let phone = Phone::new();
    // A `.strm` that names an address: the server would pass on its body, a playlist whose own
    // addresses mpv would ask with the token's header.
    phone.fake.state.lock().unwrap().source_origin = Some(("Http", true));
    let playing = phone.play(FILM);
    let url = playing.url();
    assert!(
        url.starts_with(&format!("{}/videos/{FILM}/master.m3u8?", phone.fake.url)),
        "the server's own conversion plays: {url}"
    );
    assert!(!url.contains(TOKEN), "{url}");
    assert!(
        playing.header().is_some(),
        "the server's conversion is asked with the token"
    );
    assert!(
        !phone
            .fake
            .seen()
            .iter()
            .any(|seen| seen.path.starts_with(&format!("/Videos/{FILM}/stream"))),
        "the remote body was asked"
    );
}

#[test]
fn leaving_starts_no_conversion() {
    let phone = Phone::new();
    let playing = phone.play(FILM);
    playing.begin(0.);
    let failed = PlayerTick {
        loaded: false,
        position: Some(42.),
        picture: false,
        failed: true,
        ..at(0.)
    };
    playing.finish(failed.clone());
    // An update the screen sent before it left, answered after.
    let step = playing.update(failed);
    assert_ne!(step, Step::Reload { from: 42. });
    let converting = phone.fake.seen().into_iter().any(|seen| {
        seen.path.ends_with("/PlaybackInfo") && seen.json()["EnableTranscoding"] == true
    });
    assert!(!converting, "a conversion was asked after the viewer left");
}

/// Over mobile data, 8 Mb/s.
const MOBILE_DATA: u64 = 8_000_000;

#[test]
fn over_mobile_data_a_film_above_the_cap_is_converted_at_the_cap() {
    let phone = Phone::new();
    // The film's 4K version runs at 18 Mb/s.
    let playing = phone.play_at(FILM, Some(MOBILE_DATA));
    let url = playing.url();
    assert!(url.contains("master.m3u8"), "{url}");
    assert!(
        !url.contains(TOKEN),
        "the token is in the conversion's address"
    );
    assert!(!url.to_lowercase().contains("apikey"), "{url}");
    assert_eq!(
        playing.header(),
        Some(format!("Authorization: MediaBrowser Token=\"{TOKEN}\""))
    );
    // Asked once, converted: the file itself was never opened.
    let asked = phone.asked_playback();
    assert_eq!(asked.len(), 1, "{asked:?}");
    assert_eq!(asked[0]["EnableDirectPlay"], false);
    assert_eq!(asked[0]["MaxStreamingBitrate"], MOBILE_DATA);
    assert_eq!(playing.quality(), Some(MOBILE_DATA));
    assert_eq!(playing.line(), "1998 · converted, 8 Mb/s");
}

#[test]
fn on_wifi_the_file_itself_plays() {
    let phone = Phone::new();
    let playing = phone.play_at(FILM, None);
    assert!(playing.url().contains("static=true"), "{}", playing.url());
    assert_eq!(playing.quality(), None);
    assert_eq!(playing.line(), "1998 · 4K HDR10 · direct play");
    // What the settings offer under Original.
    assert_eq!(
        playing.qualities(),
        [
            40_000_000, 20_000_000, 10_000_000, 8_000_000, 6_000_000, 4_000_000, 2_000_000,
            1_000_000
        ]
    );
}

#[test]
fn a_cap_above_the_files_bitrate_plays_the_file_itself() {
    let phone = Phone::new();
    let playing = phone.play_at(FILM, Some(20_000_000));
    assert!(playing.url().contains("static=true"), "{}", playing.url());
    assert!(
        phone
            .asked_playback()
            .iter()
            .all(|body| body["EnableTranscoding"] != true),
        "a conversion was asked"
    );
    assert_eq!(playing.quality(), Some(20_000_000));
    assert_eq!(playing.line(), "1998 · 4K HDR10 · direct play");

    // 40 Mb/s is above the file too: nothing to ask, nothing to tell the server.
    playing.begin(0.);
    let asked = phone.asked_playback().len();
    assert_eq!(
        playing.choose_quality(Some(40_000_000), at(6.)),
        Step::Plays
    );
    assert_eq!(playing.quality(), Some(40_000_000));
    assert_eq!(phone.asked_playback().len(), asked, "the server was asked");
    assert_eq!(playing.line(), "1998 · 4K HDR10 · direct play");
}

#[test]
fn changing_the_quality_goes_on_from_the_same_place_with_the_same_tracks() {
    let phone = Phone::new();
    let playing = phone.play(FILM);
    playing.begin(0.);
    // The viewer shows the English audio and the English subtitle of the file (their first own:
    // the server's 1 and 3).
    let shown = PlayerTick {
        tracks_known: true,
        audio: Some(0),
        subtitle: Some(0),
        ..at(600.)
    };
    playing.update(shown.clone());
    assert_eq!(
        playing.choose_quality(Some(4_000_000), shown),
        Step::Reload { from: 600. }
    );
    let asked = phone.asked_playback().pop().unwrap();
    assert_eq!(asked["MaxStreamingBitrate"], 4_000_000);
    assert_eq!(asked["StartTimeTicks"], ticks(600.));
    assert_eq!(asked["AudioStreamIndex"], 1);
    assert_eq!(asked["SubtitleStreamIndex"], 3);
    let url = playing.url();
    assert!(url.contains("master.m3u8"), "{url}");
    assert!(
        !url.contains(TOKEN),
        "the token is in the conversion's address"
    );
    assert_eq!(playing.quality(), Some(4_000_000));
    assert_eq!(playing.line(), "1998 · converted, 4 Mb/s");
    // The conversion holds the audio asked, and the subtitle as the file the server extracted.
    assert_eq!(
        playing.first_tracks(),
        FirstTracks {
            audio: None,
            subtitle: None,
            external: Some(3),
            none: false,
        }
    );

    // Back to the file itself, from where the conversion is, with the same tracks.
    let converted = PlayerTick {
        tracks_known: true,
        audio: Some(0),
        external_subtitle: Some(3),
        ..at(700.)
    };
    playing.update(converted.clone());
    assert_eq!(
        playing.choose_quality(None, converted),
        Step::Reload { from: 700. }
    );
    assert!(playing.url().contains("static=true"), "{}", playing.url());
    assert_eq!(playing.quality(), None);
    assert_eq!(playing.line(), "1998 · 4K HDR10 · direct play");
    assert_eq!(
        playing.first_tracks(),
        FirstTracks {
            audio: Some(1),
            subtitle: Some(1),
            external: None,
            none: false,
        }
    );
}

#[test]
fn the_server_is_told_where_the_film_is_once_not_twice_across_a_change() {
    let phone = Phone::new();
    let playing = phone.play(FILM);
    playing.begin(0.);
    playing.update(at(1.));
    playing.update(at(600.));
    assert_eq!(
        playing.choose_quality(Some(MOBILE_DATA), at(600.)),
        Step::Reload { from: 600. }
    );
    // A tick of the conversion before it loaded tells nothing; then it plays from there.
    playing.update(PlayerTick {
        loaded: false,
        position: None,
        picture: false,
        ..at(0.)
    });
    playing.update(at(600.));
    assert!(playing.finish(at(610.)));

    assert_eq!(
        phone.paths(),
        [
            "/Sessions/Playing",
            "/Sessions/Playing/Stopped",
            "/Sessions/Playing",
            "/Sessions/Playing/Stopped"
        ]
    );
    let reports = phone.reports();
    assert_eq!(reports[1].json()["PositionTicks"], ticks(600.));
    assert_eq!(reports[2].json()["PositionTicks"], ticks(600.));
    assert_eq!(reports[2].json()["PlaySessionId"], TRANSCODE_SESSION);
    assert_eq!(reports[2].json()["PlayMethod"], "Transcode");
    assert_eq!(reports[3].json()["PositionTicks"], ticks(610.));
}

/// A disk with room for every download.
struct Roomy;

impl Disk for Roomy {
    fn free(&self, _path: &std::path::Path) -> std::io::Result<u64> {
        Ok(1 << 40)
    }
}

#[test]
fn a_downloaded_film_ignores_the_quality() {
    let phone = Phone::new();
    let downloads = tempfile::tempdir().unwrap();
    let downloader = Downloader::on_disk(
        phone.core.clone(),
        downloads.path().to_path_buf(),
        Arc::new(Roomy),
    );
    downloader.download_film(FILM.into(), None).unwrap();
    assert_eq!(downloader.run(RunStop::new()).unwrap(), RunEnd::Finished);

    let playing = downloader.play(FILM.into(), true).unwrap();
    assert!(
        playing.qualities().is_empty(),
        "a download offers qualities"
    );
    let url = playing.url();
    playing.begin(0.);
    let asked = phone.fake.seen().len();
    assert_eq!(
        playing.choose_quality(Some(1_000_000), at(60.)),
        Step::Plays
    );
    assert_eq!(playing.url(), url, "the download's file was left");
    assert_eq!(playing.quality(), None);
    assert_eq!(phone.fake.seen().len(), asked, "the server was asked");
}

#[test]
fn a_subtitle_the_server_draws_stays_shown_across_a_change() {
    let phone = Phone::new();
    // The server's choice: the French picture subtitle (PGS, the server's 4), which a conversion
    // draws into the picture.
    let playing = phone.play_at(FILM, Some(MOBILE_DATA));
    assert_eq!(phone.asked_playback()[0]["SubtitleStreamIndex"], 4);
    playing.begin(0.);
    // mpv lists no subtitle: it is in the picture.
    let drawn = PlayerTick {
        tracks_known: true,
        audio: Some(0),
        ..at(600.)
    };
    playing.update(drawn.clone());
    assert_eq!(
        playing.choose_quality(Some(4_000_000), drawn),
        Step::Reload { from: 600. }
    );
    assert_eq!(
        phone.asked_playback().pop().unwrap()["SubtitleStreamIndex"],
        4
    );
    let again = PlayerTick {
        tracks_known: true,
        audio: Some(0),
        ..at(700.)
    };
    playing.update(again.clone());
    // Back to the file itself, the subtitle is the file's own second.
    assert_eq!(
        playing.choose_quality(None, again),
        Step::Reload { from: 700. }
    );
    assert_eq!(playing.first_tracks().subtitle, Some(2));
    assert!(playing.finish(at(710.)));
    let started: Vec<Seen> = phone
        .reports()
        .into_iter()
        .filter(|seen| seen.path == "/Sessions/Playing")
        .collect();
    assert_eq!(started.len(), 2);
    for report in started {
        assert_eq!(report.json()["SubtitleStreamIndex"], 4, "told none");
    }
}

#[test]
fn subtitles_turned_off_stay_off_across_a_change() {
    let phone = Phone::new();
    let playing = phone.play(FILM);
    playing.begin(0.);
    // The viewer turned the subtitles off, the French audio on (the file's second).
    let off = PlayerTick {
        tracks_known: true,
        audio: Some(1),
        ..at(600.)
    };
    playing.update(off.clone());
    assert_eq!(
        playing.choose_quality(Some(MOBILE_DATA), off),
        Step::Reload { from: 600. }
    );
    assert!(phone.asked_playback().pop().unwrap()["SubtitleStreamIndex"].is_null());
    let converted = PlayerTick {
        tracks_known: true,
        audio: Some(0),
        ..at(700.)
    };
    playing.update(converted.clone());
    assert_eq!(
        playing.choose_quality(None, converted),
        Step::Reload { from: 700. }
    );
    assert_eq!(
        playing.first_tracks(),
        FirstTracks {
            audio: Some(2),
            subtitle: None,
            external: None,
            none: true,
        }
    );
}

#[test]
fn a_quality_whose_conversion_does_not_play_falls_back_on_the_file() {
    let phone = Phone::new();
    let playing = phone.play_at(FILM, Some(MOBILE_DATA));
    playing.begin(0.);
    assert_eq!(
        playing.update(PlayerTick {
            position: Some(42.),
            ..failed()
        }),
        Step::Reload { from: 42. }
    );
    assert!(playing.url().contains("static=true"), "{}", playing.url());
    assert_eq!(playing.quality(), None);
    assert_eq!(playing.line(), "1998 · 4K HDR10 · direct play");
    // The file does not play either: nothing more is tried.
    assert_eq!(playing.update(failed()), Step::CannotPlay);
}

#[test]
fn a_quality_that_fails_after_another_failed_falls_back_on_the_file_again() {
    let phone = Phone::new();
    let playing = phone.play_at(FILM, Some(MOBILE_DATA));
    playing.begin(0.);
    assert_eq!(
        playing.update(PlayerTick {
            position: Some(42.),
            ..failed()
        }),
        Step::Reload { from: 42. }
    );
    // The file plays; another quality is chosen, whose conversion does not play either.
    playing.update(at(50.));
    assert_eq!(
        playing.choose_quality(Some(MOBILE_DATA), at(60.)),
        Step::Reload { from: 60. }
    );
    assert_eq!(
        playing.update(PlayerTick {
            position: Some(70.),
            ..failed()
        }),
        Step::Reload { from: 70. }
    );
    assert!(playing.url().contains("static=true"), "{}", playing.url());
    assert_eq!(playing.quality(), None);
}

#[test]
fn a_file_that_did_not_play_is_converted_under_a_cap_above_its_bitrate() {
    let phone = Phone::new();
    // 20 Mb/s is above the file's 18: the file itself plays, then does not.
    let playing = phone.play_at(FILM, Some(20_000_000));
    playing.begin(0.);
    assert_eq!(
        playing.update(PlayerTick {
            position: Some(42.),
            ..failed()
        }),
        Step::Reload { from: 42. }
    );
    assert_eq!(
        phone.asked_playback().pop().unwrap()["MaxStreamingBitrate"],
        20_000_000
    );
    playing.update(at(50.));
    assert_eq!(
        playing.choose_quality(Some(40_000_000), at(60.)),
        Step::Reload { from: 60. }
    );
    assert_eq!(
        phone.asked_playback().pop().unwrap()["MaxStreamingBitrate"],
        40_000_000
    );
    assert_eq!(playing.line(), "1998 · converted, 40 Mb/s");
}

/// The phone signed in to a server that holds a trailer file for the film and the series.
fn with_a_trailer() -> Phone {
    let phone = Phone::new();
    phone.fake.state.lock().unwrap().local_trailer = true;
    phone
}

#[test]
fn a_trailer_on_the_server_plays_and_reports_nothing() {
    let phone = with_a_trailer();
    let playing = phone.core.trailer(FILM.into()).unwrap();
    let url = playing.url();
    assert!(url.contains(&format!("/Videos/{TRAILER}/stream")), "{url}");
    assert!(
        !url.contains(TOKEN),
        "the token is in the trailer's address"
    );
    assert!(!url.to_lowercase().contains("apikey"), "{url}");
    assert_eq!(
        playing.header(),
        Some(format!("Authorization: MediaBrowser Token=\"{TOKEN}\""))
    );
    assert_eq!(playing.resume_at(), None, "a trailer offers no resume");
    assert_eq!(
        playing.marked(),
        Vec::<Marked>::new(),
        "a trailer has no stretch"
    );
    assert_eq!(playing.thumbnails(), None);
    assert_eq!(
        (playing.heading(), playing.line()),
        ("The Quiet Harbour".to_string(), "Trailer".to_string())
    );

    playing.begin(0.);
    playing.update(at(1.));
    playing.update(PlayerTick {
        paused: true,
        ..at(12.)
    });
    playing.update(PlayerTick {
        ended: true,
        ..at(6598.)
    });
    assert_eq!(playing.next_episode(6598., 6600.), None);
    assert!(playing.finish(at(6598.)));

    assert_eq!(
        phone.paths(),
        Vec::<String>::new(),
        "a trailer was reported"
    );
    let asked: Vec<String> = phone
        .fake
        .seen()
        .into_iter()
        .map(|seen| seen.path)
        .collect();
    assert!(
        !asked.iter().any(|path| path.contains("PlaybackInfo")),
        "a trailer opened a playback session: {asked:?}"
    );
}

#[test]
fn a_series_trailer_plays_too() {
    let phone = with_a_trailer();
    let playing = phone.core.trailer(SERIES.into());
    assert!(
        playing
            .as_ref()
            .is_ok_and(|p| p.url().contains(&format!("/Videos/{TRAILER}/stream"))),
        "{:?}",
        playing.err()
    );
}

#[test]
fn a_trailer_that_does_not_play_is_not_converted() {
    let phone = with_a_trailer();
    let playing = phone.core.trailer(FILM.into()).unwrap();
    playing.begin(0.);
    assert_eq!(playing.update(failed()), Step::CannotPlay);
    let asked: Vec<String> = phone
        .fake
        .seen()
        .into_iter()
        .map(|seen| seen.path)
        .collect();
    assert!(
        !asked
            .iter()
            .any(|path| path.contains("master.m3u8") || path.contains("PlaybackInfo")),
        "the server was asked to convert a trailer: {asked:?}"
    );
}
