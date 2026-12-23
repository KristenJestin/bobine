//! What the server is told of a playback: "playing" once the film is loaded, where the viewer is
//! every `PROGRESS_EVERY` and on each pause and seek, "stopped" when they leave or the film ends.
//! The calls block: one worker thread per playback sends them, in order, off the window's thread.
//! While the server cannot be reached, a download's playback writes them to the journal instead.
//! A playback that has a journal and meets a server that does not take a report goes on to the
//! journal for the rest of it: the server dated the play at its start, and the journal's last
//! state, newer, is what the next sync tells it.

use std::sync::mpsc::{Sender, channel};
use std::sync::{Arc, Mutex, PoisonError};
use std::thread::JoinHandle;
use std::time::{Duration, Instant, SystemTime};

use crate::provider::{MediaServer, PROGRESS_EVERY, PlaybackReport, ProviderError};

use crate::downloads::{Journal, OfflinePlay};

/// What the reports read of a playback: the player's session on the desktop.
pub trait Playhead {
    /// The film is loaded: the server may be told it plays.
    fn loaded(&self) -> bool;
    /// Where the viewer is, in seconds, once the player said.
    fn position(&self) -> Option<f64>;
    fn paused(&self) -> bool;
    /// How many seeks the viewer asked for: each is told to the server.
    fn seeks(&self) -> u64;
    /// The film's length in seconds, 0 until the player knows it.
    fn duration(&self) -> f64;
}

/// An end this close to the duration is the end of the episode; further, the stream was cut.
const END_WITHIN: f64 = 10.;

/// Whether the player stopped at the end of the episode, and not on a stream cut short.
pub fn reached_the_end(position: f64, duration: f64) -> bool {
    duration > 0. && duration - position <= END_WITHIN
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Kind {
    Started,
    Progress,
    Stopped,
    /// Stopped at the film's real end, or past `WATCHED_FROM` of it: it is watched.
    Ended,
}

/// Where the reports of a playback go.
pub enum To {
    Server(Arc<dyn MediaServer>),
    /// The server, and the journal for what it does not take: a server that drops mid-film, or
    /// a session that expires, loses no play.
    ServerOrJournal(Arc<dyn MediaServer>, Journal),
    /// The server cannot be reached: the journal keeps the play until it is told.
    Journal(Journal),
}

/// What the worker and the window closing share: the last report until it is handled, and
/// whether the journal already took it.
#[derive(Default)]
struct Last {
    report: Option<(Kind, PlaybackReport)>,
    /// The window closing wrote the last report: the worker writes nothing after it.
    kept: bool,
    /// The server took the "playing": it counted the play already.
    started_told: bool,
    /// A report did not reach the server mid-playback: the journal holds the rest of it.
    switched: bool,
}

pub struct Reporting {
    /// The session, film, version and tracks: the position, the pause and the tracks shown change
    /// with each report.
    base: PlaybackReport,
    sender: Sender<(Kind, PlaybackReport)>,
    worker: JoinHandle<()>,
    /// The journal of the playback, if it has one.
    journal: Option<Journal>,
    ending: Arc<Mutex<Last>>,
    started: bool,
    stopped: bool,
    last: Option<Instant>,
    paused: bool,
    seeks: u64,
}

impl Reporting {
    #[cfg(any(test, feature = "test-support"))]
    pub fn start(server: Arc<dyn MediaServer>, base: PlaybackReport) -> Self {
        Self::start_after(server, base, None)
    }

    /// Reports a playback to `to`: the server, or the journal.
    pub fn to(to: To, base: PlaybackReport) -> Self {
        Self::start_to(to, base, None)
    }

    /// `to_after`, to the server alone.
    #[cfg(any(test, feature = "test-support"))]
    pub fn start_after(
        server: Arc<dyn MediaServer>,
        base: PlaybackReport,
        previous: Option<JoinHandle<()>>,
    ) -> Self {
        Self::to_after(To::Server(server), base, previous)
    }

    /// Reports another playback of the same film to `to`, once `previous` has sent all of its
    /// own: the "stopped" of an attempt that failed must not reach the server after the first
    /// report of the conversion that replaces it.
    pub fn to_after(to: To, base: PlaybackReport, previous: Option<JoinHandle<()>>) -> Self {
        Self::start_to(to, base, previous)
    }

    fn start_to(to: To, base: PlaybackReport, previous: Option<JoinHandle<()>>) -> Self {
        let (sender, receiver) = channel::<(Kind, PlaybackReport)>();
        let journal = match &to {
            To::Server(_) => None,
            To::ServerOrJournal(_, journal) | To::Journal(journal) => Some(journal.clone()),
        };
        let last = Arc::new(Mutex::new(Last::default()));
        let shared = last.clone();
        let worker = std::thread::spawn(move || {
            if let Some(previous) = previous {
                let _ = previous.join();
            }
            let (server, journal) = match to {
                To::Server(server) => (Some(server), None),
                To::ServerOrJournal(server, journal) => (Some(server), Some(journal)),
                To::Journal(journal) => (None, Some(journal)),
            };
            // Once a report did not reach the server, the rest of the playback goes to the
            // journal: a report the server takes later would not take the journal's away.
            let mut switched = server.is_none();
            for (kind, report) in receiver {
                let sent = match (&server, &journal) {
                    (Some(server), _) if !switched => match tell(&**server, kind, &report) {
                        Ok(()) => {
                            let mut last = lock(&shared);
                            last.started_told |= kind == Kind::Started;
                            if kind.ends() {
                                last.report = None;
                            }
                            Ok(())
                        }
                        Err(error) => match &journal {
                            Some(journal) => {
                                eprintln!(
                                    "bobine: the playback's reports go to the journal: {error}"
                                );
                                switched = true;
                                lock(&shared).switched = true;
                                journal_write(journal, &shared, kind, &report)
                            }
                            None => Err(error),
                        },
                    },
                    (_, Some(journal)) => journal_write(journal, &shared, kind, &report),
                    (_, None) => Ok(()),
                };
                // The film plays on: the next report says where the viewer is anyway.
                if let Err(error) = sent {
                    eprintln!("bobine: a playback report failed: {error}");
                }
            }
        });
        Self {
            base,
            sender,
            worker,
            journal,
            ending: last,
            started: false,
            stopped: false,
            last: None,
            paused: false,
            seeks: 0,
        }
    }

    fn send(&mut self, kind: Kind, position: f64, paused: bool, now: Instant) {
        let report = PlaybackReport {
            position: Duration::from_secs_f64(position.max(0.)),
            paused,
            ..self.base.clone()
        };
        if kind.ends() {
            lock(&self.ending).report = Some((kind, report.clone()));
        }
        // The worker only stops once this side is dropped.
        let _ = self.sender.send((kind, report));
        self.last = Some(now);
    }

    /// Where the viewer is: until mpv says, where the film was planned to start, so an early
    /// report never wipes the resume point.
    fn position(&self, session: &dyn Playhead) -> f64 {
        session
            .position()
            .unwrap_or(self.base.position.as_secs_f64())
    }

    /// The server's indexes of the tracks the player shows now: the next reports say them.
    pub fn shows(&mut self, audio: Option<i32>, subtitle: Option<i32>) {
        self.base.audio_track = audio;
        self.base.subtitle_track = subtitle;
    }

    /// Called after each update of the session; `ended` when the film reached its end.
    pub fn tick(&mut self, now: Instant, session: &dyn Playhead, ended: bool) {
        if self.stopped || !session.loaded() {
            return;
        }
        if !self.started {
            self.started = true;
            self.paused = session.paused();
            self.seeks = session.seeks();
            self.send(Kind::Started, self.position(session), session.paused(), now);
        }
        if ended {
            // Where it really ended: a dropped network stream also ends with EOF, and the server
            // marks the film watched by its own threshold.
            self.stopped = true;
            let position = self.position(session);
            let kind = match watched(position, session.duration()) {
                true => Kind::Ended,
                false => Kind::Stopped,
            };
            self.send(kind, position, false, now);
            return;
        }
        let changed = session.paused() != self.paused || session.seeks() != self.seeks;
        let due = self.last.is_none_or(|last| now - last >= PROGRESS_EVERY);
        if changed || due {
            self.paused = session.paused();
            self.seeks = session.seeks();
            self.send(
                Kind::Progress,
                self.position(session),
                session.paused(),
                now,
            );
        }
    }

    /// The viewer leaves: "stopped" where they are, if the film had started. The handle ends
    /// once every report has been sent.
    pub fn finish(mut self, session: &dyn Playhead) -> JoinHandle<()> {
        if self.started && !self.stopped {
            let position = self.position(session);
            let kind = match watched(position, session.duration()) {
                true => Kind::Ended,
                false => Kind::Stopped,
            };
            self.send(kind, position, false, Instant::now());
        }
        drop(self.sender);
        self.worker
    }
}

impl Kind {
    /// The playback's last report.
    fn ends(self) -> bool {
        matches!(self, Kind::Stopped | Kind::Ended)
    }
}

fn lock(last: &Mutex<Last>) -> std::sync::MutexGuard<'_, Last> {
    last.lock().unwrap_or_else(PoisonError::into_inner)
}

/// A report written to the journal, unless the window closing wrote the last one already: what
/// comes after it would be older. The last one written, the window closing has nothing to keep.
fn journal_write(
    journal: &Journal,
    last: &Mutex<Last>,
    kind: Kind,
    report: &PlaybackReport,
) -> Result<(), ProviderError> {
    let mut last = lock(last);
    if last.kept {
        return Ok(());
    }
    if kind.ends() {
        last.report = None;
    }
    write(journal, kind, report, last.started_told)
}

/// The last report of a playback, until its worker handles it: the window closing while the
/// server is too slow to take it writes it to the journal instead.
#[derive(Clone)]
pub struct Unsent {
    journal: Option<Journal>,
    last: Arc<Mutex<Last>>,
}

impl Unsent {
    /// The worker did not get to the last report in time: the journal keeps it, and the worker
    /// writes nothing more.
    pub fn keep(self) {
        let Some(journal) = self.journal else {
            return;
        };
        let mut last = lock(&self.last);
        let Some((kind, report)) = last.report.take() else {
            return;
        };
        last.kept = true;
        if let Err(error) = write(&journal, kind, &report, last.started_told) {
            eprintln!("bobine: the last playback report was lost: {error}");
        }
    }

    /// The worker handled the last report, or there is none: nothing is left to keep.
    pub fn handled(&self) -> bool {
        lock(&self.last).report.is_none()
    }

    /// The server stopped taking the reports mid-playback: the journal holds its end.
    pub fn switched(&self) -> bool {
        lock(&self.last).switched
    }
}

impl Reporting {
    /// What `keep` writes if the worker does not get to the last report.
    pub fn unsent(&self) -> Unsent {
        Unsent {
            journal: self.journal.clone(),
            last: self.ending.clone(),
        }
    }
}

/// As Jellyfin's default `MaxResumePct`: a film stopped from this far on is watched.
const WATCHED_FROM: f64 = 0.9;

/// Whether stopping at `position` of `duration` makes the film watched: at its real end, or in
/// its credits.
pub fn watched(position: f64, duration: f64) -> bool {
    reached_the_end(position, duration) || duration > 0. && position >= duration * WATCHED_FROM
}

/// A report sent to the server.
fn tell(
    server: &dyn MediaServer,
    kind: Kind,
    report: &PlaybackReport,
) -> Result<(), ProviderError> {
    match kind {
        Kind::Started => server.report_started(report),
        Kind::Progress => server.report_progress(report),
        Kind::Stopped | Kind::Ended => server.report_stopped(report),
    }
}

/// A report as the journal keeps it: the item's last position, or watched when it ended at its
/// end. `started_told`: the server counted the play at its start, so its end does not again.
fn write(
    journal: &Journal,
    kind: Kind,
    report: &PlaybackReport,
    started_told: bool,
) -> Result<(), ProviderError> {
    let played = kind == Kind::Ended;
    journal
        .record(OfflinePlay {
            item: report.film.clone(),
            // As the server keeps it: a film watched has no resume point.
            position: if played {
                Duration::ZERO
            } else {
                report.position
            },
            played,
            play_count: u32::from(played && !started_told),
            at: SystemTime::now(),
            sending: None,
        })
        .map_err(|error| ProviderError::Write(error.kind()))
}

/// What ends the reports of a playback the viewer leaves: the handle of its own reports, or,
/// when the conversion has not answered yet and so reports nothing, the one of the attempt that
/// failed, whose "stopped" is still on its way. A conversion's reports follow that one already.
pub fn last_reports(
    reporting: Option<Reporting>,
    stopping: Option<JoinHandle<()>>,
    session: &dyn Playhead,
) -> Option<JoinHandle<()>> {
    reporting
        .map(|reporting| reporting.finish(session))
        .or(stopping)
}

/// Waits for the reports still to be sent, no longer than `bound`: a slow server must not keep
/// the window open. Whether they all went.
pub fn wait(worker: JoinHandle<()>, bound: Duration) -> bool {
    let end = Instant::now() + bound;
    while !worker.is_finished() {
        if Instant::now() >= end {
            return false;
        }
        std::thread::sleep(Duration::from_millis(10));
    }
    let _ = worker.join();
    true
}
