//! Playing a film or an episode of the core's fake Jellyfin server from the phone (#148): what the
//! player opens, and what the server is told, by the core's rules.

use std::collections::HashMap;
use std::sync::{Arc, Mutex};

use bobine_core::jellyfin::fake::{EPISODE, FILM, FakeServer, PASSWORD, Seen, TOKEN, USER};
use bobine_mobile::{
    Core, Marked, MobileError, NextEpisode, PlayerTick, Playing, Step, Stretch, TokenVault,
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
        self.core.play(item.into(), None).unwrap()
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
        format!("Authorization: MediaBrowser Token=\"{TOKEN}\"")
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
        playing.next_episode(),
        Some(NextEpisode {
            id: "e0000000000000000000000000000022".into(),
            label: "S2 · E2 · Bell Tower".into(),
        })
    );
    assert_eq!(phone.play(FILM).next_episode(), None);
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
