//! The reports of a playback as the player's session drives them: the rules are the core's
//! (`bobine_core::reports`), what the film does is the session's.

use std::sync::Arc;
use std::thread::JoinHandle;
use std::time::{Duration, Instant, SystemTime};

use bobine::provider::{MediaServer, PlaybackReport};
use bobine_core::reports::{Reporting, To, last_reports, wait};

use crate::fake::{FILM, FakeServer, Report};
use crate::player::PlayerEvent;
use crate::player::fake::FakePlayer;
use crate::player::session::Session;
use crate::video::fake::FakeDisplay;
use bobine::provider::{ItemId, MediaSourceId, PlaySessionId};

struct Fixture {
    server: FakeServer,
    session: Session,
    player: FakePlayer,
    reporting: Reporting,
    now: Instant,
}

impl Fixture {
    fn new() -> Self {
        Self::starting_at(0)
    }

    /// A playback planned to start `start` seconds in, as a resume does.
    fn starting_at(start: u64) -> Self {
        let server = FakeServer::new(3, true);
        let player = FakePlayer::default();
        let session = Session::new(
            Box::new(FakePlayer {
                calls: player.calls.clone(),
                queued: player.queued.clone(),
                info: player.info.clone(),
                ..Default::default()
            }),
            Box::new(FakeDisplay::default()),
            "Le Dernier Hiver".into(),
            None,
        );
        let reporting = Reporting::start(Arc::new(server.clone()), report(start));
        Self {
            server,
            session,
            player,
            reporting,
            now: Instant::now(),
        }
    }

    /// The player says `events`, `seconds` later.
    fn after(&mut self, seconds: u64, events: Vec<PlayerEvent>) {
        self.now += Duration::from_secs(seconds);
        self.player.queued.borrow_mut().extend(events);
        let ended = self.session.update(self.now);
        self.reporting.tick(self.now, &self.session, ended);
    }

    fn finish(self) -> Vec<Report> {
        self.reporting.finish(&self.session).join().unwrap();
        self.server.reports()
    }
}

/// The report of a playback planned to start `start` seconds in.
fn report(start: u64) -> PlaybackReport {
    PlaybackReport {
        session: PlaySessionId("session-1".into()),
        film: ItemId(FILM.into()),
        source: MediaSourceId("source-4k".into()),
        position: Duration::from_secs(start),
        paused: false,
        audio_track: Some(2),
        subtitle_track: Some(4),
        method: bobine::provider::PlayMethod::DirectPlay,
    }
}

#[test]
fn a_report_the_server_does_not_take_mid_film_goes_to_the_journal() {
    let mut f = Fixture::new();
    let dir = tempfile::tempdir().unwrap();
    let downloads = crate::downloads::Downloads::open(
        dir.path(),
        Arc::new(f.server.clone()),
        crate::fake::FakeDisk::with(1 << 40),
    )
    .unwrap();
    let journal = downloads.journal();
    f.reporting = Reporting::to(
        To::ServerOrJournal(Arc::new(f.server.clone()), downloads.journal()),
        report(0),
    );
    f.after(0, vec![PlayerEvent::Loaded, PlayerEvent::Position(60.)]);
    // The server drops in the middle of the film, once it heard the start.
    for _ in 0..200 {
        if !f.server.reports().is_empty() {
            break;
        }
        std::thread::sleep(Duration::from_millis(10));
    }
    f.server.state.lock().unwrap().down = true;
    f.after(1, vec![PlayerEvent::Position(1200.)]);
    let reports = f.finish();
    assert!(
        matches!(reports.as_slice(), [Report::Started(_)]),
        "only the start reached the server: {reports:?}"
    );
    let plays = journal.plays().unwrap();
    assert_eq!(plays.len(), 1, "{plays:?}");
    assert_eq!(plays[0].item, ItemId(FILM.into()));
    assert_eq!(plays[0].position, Duration::from_secs(1200));
}

/// `f` reports to its server, and to the journal of downloads under `dir` for what the
/// server does not take.
fn journaled(f: &mut Fixture, dir: &std::path::Path) -> crate::downloads::Downloads {
    let downloads = crate::downloads::Downloads::open(
        dir,
        Arc::new(f.server.clone()),
        crate::fake::FakeDisk::with(1 << 40),
    )
    .unwrap();
    f.reporting = Reporting::to(
        To::ServerOrJournal(Arc::new(f.server.clone()), downloads.journal()),
        report(0),
    );
    downloads
}

/// Waits, up to two seconds, for the server to have been asked `call`.
fn asked(server: &FakeServer, call: &str) {
    for _ in 0..200 {
        if server.asked().contains(&call) {
            return;
        }
        std::thread::sleep(Duration::from_millis(10));
    }
    panic!("{call} was never asked");
}

/// The film started an hour ago, as the server dated its start.
fn started_an_hour_ago(server: &FakeServer) {
    asked(server, "report_started");
    let mut state = server.state.lock().unwrap();
    let (_, data) = state
        .user_data
        .iter_mut()
        .find(|(id, _)| id.0 == FILM)
        .expect("the start dated the play");
    data.last_played = Some(SystemTime::now() - Duration::from_secs(3600));
}

#[test]
fn a_blip_then_the_server_back_leaves_the_film_watched_with_no_resume_point() {
    let mut f = Fixture::new();
    let dir = tempfile::tempdir().unwrap();
    let downloads = journaled(&mut f, dir.path());
    f.after(
        0,
        vec![
            PlayerEvent::Loaded,
            PlayerEvent::Duration(7860.),
            PlayerEvent::Position(60.),
        ],
    );
    started_an_hour_ago(&f.server);
    // One report the server does not take, then it answers again.
    f.server.state.lock().unwrap().down = true;
    f.after(10, vec![PlayerEvent::Position(1200.)]);
    asked(&f.server, "report_progress");
    f.server.state.lock().unwrap().down = false;
    f.after(1, vec![PlayerEvent::Position(7855.)]);
    f.after(1, vec![PlayerEvent::EndOfFile]);
    let server = f.server.clone();
    f.finish();
    downloads.sync().unwrap();
    let data = server.user_data(&ItemId(FILM.into())).unwrap();
    assert!(data.played, "{data:?}");
    assert_eq!(data.position, Duration::ZERO, "no resume point: {data:?}");
    assert_eq!(data.play_count, 1, "counted once, at its start: {data:?}");
}

#[test]
fn a_film_ended_while_the_server_is_down_is_counted_once() {
    let mut f = Fixture::new();
    let dir = tempfile::tempdir().unwrap();
    let downloads = journaled(&mut f, dir.path());
    f.after(
        0,
        vec![
            PlayerEvent::Loaded,
            PlayerEvent::Duration(7860.),
            PlayerEvent::Position(7800.),
        ],
    );
    started_an_hour_ago(&f.server);
    f.server.state.lock().unwrap().down = true;
    f.after(1, vec![PlayerEvent::EndOfFile]);
    let server = f.server.clone();
    f.finish();
    server.state.lock().unwrap().down = false;
    downloads.sync().unwrap();
    let data = server.user_data(&ItemId(FILM.into())).unwrap();
    assert!(data.played, "{data:?}");
    assert_eq!(data.play_count, 1, "its start counted it: {data:?}");
}

#[test]
fn closing_while_a_report_hangs_keeps_where_the_viewer_left_in_the_journal() {
    let mut f = Fixture::new();
    let dir = tempfile::tempdir().unwrap();
    let downloads = journaled(&mut f, dir.path());
    f.after(0, vec![PlayerEvent::Loaded, PlayerEvent::Position(60.)]);
    asked(&f.server, "report_started");
    // The server stops answering: each report waits for its time-out.
    {
        let mut state = f.server.state.lock().unwrap();
        state.progress_delay = Duration::from_secs(1);
        state.down = true;
    }
    f.after(10, vec![PlayerEvent::Position(1200.)]);
    f.after(1, vec![PlayerEvent::Position(1260.)]);
    let unsent = f.reporting.unsent();
    let worker = f.reporting.finish(&f.session);
    assert!(!wait(worker, Duration::from_millis(100)), "still hanging");
    unsent.keep();
    let plays = downloads.journal().plays().unwrap();
    assert_eq!(plays.len(), 1, "{plays:?}");
    assert_eq!(plays[0].position, Duration::from_secs(1260));
}

fn summary(reports: &[Report]) -> Vec<(&'static str, u64, bool)> {
    reports
        .iter()
        .map(|report| match report {
            Report::Started(r) => ("started", r.position.as_secs(), r.paused),
            Report::Progress(r) => ("progress", r.position.as_secs(), r.paused),
            Report::Stopped(r) => ("stopped", r.position.as_secs(), r.paused),
        })
        .collect()
}

#[test]
fn reports_sent_on_start_pause_seek_and_stop() {
    let mut f = Fixture::new();
    f.after(0, vec![PlayerEvent::Position(4320.)]);
    // Nothing before the film is loaded.
    f.after(0, vec![PlayerEvent::Loaded]);
    f.after(1, vec![PlayerEvent::Position(4321.)]);
    f.session.toggle_pause();
    f.after(1, vec![]);
    f.session.toggle_pause();
    f.session.skip(10.);
    f.after(1, vec![PlayerEvent::Position(4333.)]);
    f.after(1, vec![PlayerEvent::Position(4334.)]);
    let reports = f.finish();
    assert_eq!(
        summary(&reports),
        [
            ("started", 4320, false),
            ("progress", 4321, true),
            ("progress", 4333, false),
            ("stopped", 4334, false),
        ]
    );
    let Report::Started(started) = &reports[0] else {
        unreachable!()
    };
    assert_eq!(started.session, PlaySessionId("session-1".into()));
    assert_eq!(
        (started.audio_track, started.subtitle_track),
        (Some(2), Some(4))
    );
}

#[test]
fn a_drag_along_the_seek_bar_sends_one_progress_report_at_release() {
    let mut f = Fixture::new();
    f.session.duration = 6000.;
    f.after(0, vec![PlayerEvent::Loaded, PlayerEvent::Position(100.)]);
    // The pointer is dragged along the bar, a tick every 100 ms.
    for step in 1..=20 {
        f.session.scrub_to_fraction(step as f32 / 40.);
        f.now += Duration::from_millis(100);
        f.reporting.tick(f.now, &f.session, false);
    }
    // The button is let go: the exact seek is the one the server hears of.
    f.session.seek_to_fraction(0.5);
    f.after(0, vec![PlayerEvent::Position(3000.)]);
    assert_eq!(
        summary(&f.finish()),
        [
            ("started", 100, false),
            ("progress", 3000, false),
            ("stopped", 3000, false),
        ]
    );
}

#[test]
fn progress_is_reported_every_ten_seconds() {
    let mut f = Fixture::new();
    f.after(0, vec![PlayerEvent::Loaded, PlayerEvent::Position(0.)]);
    for second in 1..=25 {
        f.after(1, vec![PlayerEvent::Position(f64::from(second))]);
    }
    assert_eq!(
        summary(&f.finish()),
        [
            ("started", 0, false),
            ("progress", 10, false),
            ("progress", 20, false),
            ("stopped", 25, false),
        ]
    );
}

#[test]
fn the_end_is_reported_once_and_marks_the_film_watched() {
    let mut f = Fixture::new();
    f.after(
        0,
        vec![
            PlayerEvent::Loaded,
            PlayerEvent::Duration(7860.),
            PlayerEvent::Position(7855.),
        ],
    );
    f.after(1, vec![PlayerEvent::EndOfFile]);
    let server = f.server.clone();
    assert_eq!(
        summary(&f.finish()),
        [("started", 7855, false), ("stopped", 7855, false)]
    );
    let state = server.state.lock().unwrap();
    let film = state.films.iter().find(|f| f.id.0 == FILM).unwrap();
    assert!(film.watched);
    assert_eq!(film.resume, None);
}

#[test]
fn leaving_before_the_film_is_loaded_reports_nothing() {
    let mut f = Fixture::new();
    f.after(1, vec![PlayerEvent::Position(0.)]);
    assert_eq!(f.finish(), []);
}

#[test]
fn leaving_keeps_the_resume_position_on_the_server() {
    let mut f = Fixture::new();
    f.after(0, vec![PlayerEvent::Loaded, PlayerEvent::Position(600.)]);
    let server = f.server.clone();
    f.finish();
    let state = server.state.lock().unwrap();
    let film = state.films.iter().find(|f| f.id.0 == FILM).unwrap();
    assert_eq!(film.resume, Some(Duration::from_secs(600)));
}

#[test]
fn the_resume_position_is_never_wiped_by_an_early_report() {
    let mut f = Fixture::starting_at(4320);
    // Loaded comes before mpv's first time-pos: the viewer is where the film resumes.
    f.after(0, vec![PlayerEvent::Loaded]);
    let server = f.server.clone();
    assert_eq!(
        summary(&f.finish()),
        [("started", 4320, false), ("stopped", 4320, false)]
    );
    let state = server.state.lock().unwrap();
    let film = state.films.iter().find(|f| f.id.0 == FILM).unwrap();
    assert_eq!(film.resume, Some(Duration::from_secs(72 * 60)));
}

#[test]
fn a_pause_before_the_first_position_reports_the_planned_start() {
    let mut f = Fixture::starting_at(4320);
    f.after(0, vec![PlayerEvent::Loaded]);
    f.session.toggle_pause();
    f.after(1, vec![]);
    assert_eq!(
        summary(&f.finish()),
        [
            ("started", 4320, false),
            ("progress", 4320, true),
            ("stopped", 4320, false)
        ]
    );
}

#[test]
fn a_film_cut_off_is_stopped_where_it_was_not_at_its_duration() {
    let mut f = Fixture::new();
    f.after(
        0,
        vec![
            PlayerEvent::Loaded,
            PlayerEvent::Duration(7860.),
            PlayerEvent::Position(2400.),
        ],
    );
    // A dropped network stream ends with the reason EOF, far from the end.
    f.after(1, vec![PlayerEvent::EndOfFile]);
    let server = f.server.clone();
    assert_eq!(
        summary(&f.finish()),
        [("started", 2400, false), ("stopped", 2400, false)]
    );
    let state = server.state.lock().unwrap();
    let film = state.films.iter().find(|f| f.id.0 == FILM).unwrap();
    assert!(!film.watched);
    assert_eq!(film.resume, Some(Duration::from_secs(2400)));
}

#[test]
fn closing_the_window_mid_film_sends_stopped_with_the_current_position() {
    let mut f = Fixture::starting_at(4320);
    f.after(0, vec![PlayerEvent::Loaded, PlayerEvent::Position(4400.)]);
    let server = f.server.clone();
    let worker = f.reporting.finish(&f.session);
    assert!(wait(worker, Duration::from_secs(2)));
    // Nothing joined the worker but `wait`: the report is there once it returned.
    assert_eq!(
        summary(&server.reports()),
        [("started", 4400, false), ("stopped", 4400, false)]
    );
}

#[test]
fn the_reports_of_a_conversion_follow_the_stopped_of_the_attempt_that_failed() {
    let mut f = Fixture::new();
    f.server.state.lock().unwrap().stop_delay = Duration::from_millis(200);
    f.after(0, vec![PlayerEvent::Loaded]);
    let stopping = f.reporting.finish(&f.session);
    let mut conversion = Reporting::start_after(
        Arc::new(f.server.clone()),
        PlaybackReport {
            session: PlaySessionId("session-2".into()),
            film: ItemId(FILM.into()),
            source: MediaSourceId("source-4k".into()),
            position: Duration::ZERO,
            paused: false,
            audio_track: None,
            subtitle_track: None,
            method: bobine::provider::PlayMethod::Transcode,
        },
        Some(stopping),
    );
    conversion.tick(f.now, &f.session, false);
    conversion.finish(&f.session).join().unwrap();
    assert_eq!(
        summary(&f.server.reports()),
        [
            ("started", 0, false),
            ("stopped", 0, false),
            ("started", 0, false),
            ("stopped", 0, false),
        ]
    );
    let sessions: Vec<_> = f
        .server
        .reports()
        .iter()
        .map(|report| match report {
            Report::Started(r) | Report::Progress(r) | Report::Stopped(r) => r.session.0.clone(),
        })
        .collect();
    assert_eq!(
        sessions,
        ["session-1", "session-1", "session-2", "session-2"]
    );
}

/// The attempt that failed is being told stopped, the server taking 200 ms to answer.
fn failed_attempt_stopping(f: &mut Fixture) -> JoinHandle<()> {
    f.server.state.lock().unwrap().stop_delay = Duration::from_millis(200);
    f.after(0, vec![PlayerEvent::Loaded]);
    let base = report(0);
    let reporting = std::mem::replace(
        &mut f.reporting,
        Reporting::start(Arc::new(f.server.clone()), base),
    );
    reporting.finish(&f.session)
}

#[test]
fn a_converted_stream_journals_what_the_server_does_not_take() {
    let mut f = Fixture::new();
    let dir = tempfile::tempdir().unwrap();
    let downloads = journaled(&mut f, dir.path());
    let stopping = failed_attempt_stopping(&mut f);
    // The conversion's reports go where `Shell::converted` sends them: `reports_to`.
    let mut conversion = Reporting::to_after(
        To::ServerOrJournal(Arc::new(f.server.clone()), downloads.journal()),
        report(0),
        Some(stopping),
    );
    conversion.tick(f.now, &f.session, false);
    // The server drops during the conversion.
    f.server.state.lock().unwrap().down = true;
    f.player
        .queued
        .borrow_mut()
        .push(PlayerEvent::Position(1200.));
    f.session.update(f.now);
    conversion.finish(&f.session).join().unwrap();
    let plays = downloads.journal().plays().unwrap();
    assert_eq!(plays.len(), 1, "{plays:?}");
    assert_eq!(plays[0].position, Duration::from_secs(1200));
}

#[test]
fn leaving_before_the_conversion_answers_still_waits_for_the_stopped_of_the_failed_attempt() {
    let mut f = Fixture::new();
    let stopping = failed_attempt_stopping(&mut f);
    let ends = last_reports(None, Some(stopping), &f.session).expect("a handle to wait for");
    assert!(wait(ends, Duration::from_secs(5)));
    assert_eq!(
        summary(&f.server.reports()),
        [("started", 0, false), ("stopped", 0, false)]
    );
}

#[test]
fn leaving_during_a_conversion_ends_with_its_own_reports() {
    let mut f = Fixture::new();
    let stopping = failed_attempt_stopping(&mut f);
    let mut conversion =
        Reporting::start_after(Arc::new(f.server.clone()), report(0), Some(stopping));
    conversion.tick(f.now, &f.session, false);
    let ends = last_reports(Some(conversion), None, &f.session).unwrap();
    assert!(wait(ends, Duration::from_secs(5)));
    assert_eq!(f.server.reports().len(), 4);
}

#[test]
fn leaving_with_nothing_to_report_has_nothing_to_wait_for() {
    let f = Fixture::new();
    assert!(last_reports(None, None, &f.session).is_none());
}

#[test]
fn waiting_for_the_reports_is_bounded() {
    let slow = std::thread::spawn(|| std::thread::sleep(Duration::from_secs(5)));
    let begun = Instant::now();
    assert!(!wait(slow, Duration::from_millis(100)));
    assert!(begun.elapsed() < Duration::from_secs(2));
}

#[test]
fn waiting_for_reports_already_sent_returns_at_once() {
    let done = std::thread::spawn(|| {});
    assert!(wait(done, Duration::from_secs(2)));
}

#[test]
fn skipping_the_credits_ends_the_film_at_its_end_and_marks_it_watched() {
    use bobine::provider::{Segment, SegmentKind};
    let mut f = Fixture::new();
    f.session.set_segments(vec![Segment {
        kind: SegmentKind::Outro,
        start: Duration::from_secs(7140),
        end: Duration::from_secs(7860),
    }]);
    f.after(
        0,
        vec![
            PlayerEvent::Loaded,
            PlayerEvent::Duration(7860.),
            PlayerEvent::Position(7200.),
        ],
    );
    assert!(f.session.press_skip().is_some());
    f.after(1, vec![PlayerEvent::Position(7201.)]);
    assert!(crate::series_page::reached_the_end(
        f.session.position,
        f.session.duration
    ));
    let server = f.server.clone();
    assert_eq!(
        summary(&f.finish()),
        [("started", 7200, false), ("stopped", 7860, false)]
    );
    let state = server.state.lock().unwrap();
    let film = state.films.iter().find(|f| f.id.0 == FILM).unwrap();
    assert!(film.watched);
    assert_eq!(film.resume, None);
}
