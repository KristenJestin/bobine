//! What the server is told, and what it tells the downloads, once it answers (design #131,
//! section 3).
//!
//! `Downloads::sync` is the one entry point: at a start online, when the server answers again
//! after it could not be reached, and every `SYNC_EVERY` while the app runs. One runs at a time:
//! a second waits for the first, and so does an update started meanwhile (`start_update`).
//!
//! **Clocks**: the journal's dates are the machine's, the server's are its own. Each answer's
//! `Date` says how far apart they are (`ClockOffset`); the offset seen at a sync is kept beside the
//! journal (`clock.json`), and the next sync reads the offline plays' dates on the server's clock
//! with it. Before any was kept, this sync's own is used; none known (no date, or one more than a
//! day off), the dates stay as they are.
//!
//! **Offline plays**, oldest first: the server's state of the item is read; when it was played
//! there since the offline play (its last play is as late or later), the server's state stands and
//! the play is dropped. A last play at the very second of the offline play is that play, told
//! before a crash cut the sync short: it is not told twice. Otherwise the play is written with its
//! own date, its position, watched or not, and the server's count of plays raised by the plays that
//! ended watched. A play leaves the journal only once the server took it.
//!
//! **Exactly once**: before a play is written, the journal keeps what is sent (`Sending`). When
//! the answer is lost, or Bobine stops before it, the next sync reads the server's last play: as
//! late as what was sent, the server took it, and its plays leave the journal's count, so a play
//! made since is counted alone.
//!
//! **Each finished download** is checked with what planned it: gone from the server, it is kept
//! and marked `gone`; its file replaced, it is marked `update`; its title, images, segments,
//! thumbnails and subtitles are refreshed, and with them its watched state and resume point. A
//! download whose file is complete but whose extras failed after it (an update's, most often) is
//! checked too: the check brings them, and it is finished.

use std::io;
use std::path::Path;
use std::sync::PoisonError;
use std::sync::atomic::Ordering;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use crate::provider::{
    ClockOffset, DownloadKind, DownloadPlan, Film, ItemId, MediaSource, ProviderError, Title,
    UserData,
};

use super::{
    DownloadError, Downloads, Journal, Manifest, Memory, Next, OfflinePlay, Sending, Snapshot,
    State, SubtitleFile, image_name, journal_lock, offline, subtitle_name, subtitles_of, tile_name,
    write_file,
};

/// How often the downloads are checked while the app runs.
pub const SYNC_EVERY: Duration = Duration::from_secs(6 * 60 * 60);

/// A time to the second: what is written to the server, and what is compared with what it holds.
fn second(time: SystemTime) -> u64 {
    time.duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_secs()
}

/// A time of the machine's clock as the server's reads it, when its offset is known.
fn server_time(clock: Option<ClockOffset>, time: SystemTime) -> SystemTime {
    clock.map_or(time, |clock| clock.server_time(time))
}

fn storage(error: io::Error) -> ProviderError {
    ProviderError::Storage(error.kind().to_string())
}

/// The server cannot be reached: the sync stops there, what is left waits for the next one.
fn halts(result: Result<(), ProviderError>) -> Result<(), ProviderError> {
    match result {
        Err(error @ ProviderError::Unreachable(_)) => Err(error),
        // Refused or not understood: this one waits for the next sync, the others go on.
        _ => Ok(()),
    }
}

impl Snapshot {
    /// The title as the user's state on the server has it.
    fn follow(&mut self, data: &UserData) {
        let film = self.film_mut();
        film.watched = data.played;
        film.resume = (!data.position.is_zero()).then_some(data.position);
        if data.last_played.is_some() {
            film.last_played = data.last_played;
        }
    }

    pub(super) fn film(&self) -> &Film {
        match self {
            Snapshot::Film(film) => &film.film,
            Snapshot::Episode(episode, _) => &episode.item,
        }
    }

    pub(super) fn film_mut(&mut self) -> &mut Film {
        match self {
            Snapshot::Film(film) => &mut film.film,
            Snapshot::Episode(episode, _) => &mut episode.item,
        }
    }

    fn versions(&self) -> &[MediaSource] {
        match self {
            Snapshot::Film(film) => &film.versions,
            Snapshot::Episode(episode, _) => &episode.versions,
        }
    }
}

impl Journal {
    /// The server took `sent`: it leaves the journal. Played again meanwhile, the item stays,
    /// without the plays already counted.
    pub fn told(&self, sent: &OfflinePlay) -> io::Result<()> {
        self.change(&sent.item, |plays, at| {
            if plays[at] == *sent {
                plays.remove(at);
            } else {
                plays[at].play_count = plays[at].play_count.saturating_sub(sent.play_count);
                plays[at].sending = None;
            }
        })
        .map(drop)
    }

    /// The play of `item` once what was sent before its answer came is settled: `taken` says,
    /// from what the server holds, whether it took it; taken, its plays are no longer counted.
    fn settle(
        &self,
        item: &ItemId,
        taken: impl FnOnce(&Sending) -> bool,
    ) -> io::Result<Option<OfflinePlay>> {
        self.change(item, |plays, at| {
            let play = &mut plays[at];
            if let Some(sent) = play.sending.take()
                && taken(&sent)
            {
                play.play_count = play.play_count.saturating_sub(sent.play_count);
            }
        })
    }

    /// The play of `item`, kept as being sent, dated by the server's clock, before it is written
    /// to the server.
    fn sending(
        &self,
        item: &ItemId,
        clock: Option<ClockOffset>,
    ) -> io::Result<Option<OfflinePlay>> {
        self.change(item, |plays, at| {
            let play = &mut plays[at];
            play.sending = Some(Sending {
                at: second(server_time(clock, play.at)),
                play_count: play.play_count,
            });
        })
    }

    /// Changes the play of `item`, at its index, and writes the journal, the lock held: the
    /// play as it is after, if it is still there.
    fn change(
        &self,
        item: &ItemId,
        change: impl FnOnce(&mut Vec<OfflinePlay>, usize),
    ) -> io::Result<Option<OfflinePlay>> {
        let lock = journal_lock(&self.path);
        let _held = lock.lock().unwrap_or_else(PoisonError::into_inner);
        let mut plays = self.plays()?;
        let Some(at) = plays.iter().position(|kept| kept.item == *item) else {
            return Ok(None);
        };
        change(&mut plays, at);
        self.write(&plays)?;
        Ok(plays.into_iter().find(|kept| kept.item == *item))
    }
}

impl Downloads {
    /// Tells the server the offline plays, then checks each finished download against it. `Err`
    /// when the server cannot be reached: what was not told stays for the next call. A sync
    /// called while another runs waits for it.
    pub fn sync(&self) -> Result<(), ProviderError> {
        self.sync_with(true)
    }

    /// Tells the server the offline plays, and checks no download: what a page reloaded after a
    /// play waits for, where the whole check could take minutes.
    pub fn tell_plays(&self) -> Result<(), ProviderError> {
        self.sync_with(false)
    }

    fn sync_with(&self, check: bool) -> Result<(), ProviderError> {
        let _one = self.syncing.lock().unwrap_or_else(PoisonError::into_inner);
        if self.syncs_ended.load(Ordering::SeqCst) {
            return Ok(());
        }
        let journal = self.journal();
        // The offset of the last sync is the one closest to the plays made since.
        let kept = journal.clock();
        let synced = self.tell_and_check(kept, check);
        if let Some(clock) = self.server().clock_offset()
            && Some(clock) != kept
        {
            // Not kept, the plays to come are dated by the next sync's clock.
            let _ = journal.keep_clock(clock);
        }
        synced
    }

    fn tell_and_check(&self, clock: Option<ClockOffset>, check: bool) -> Result<(), ProviderError> {
        // A journal that cannot be read is set aside by the next play recorded: nothing to tell.
        let plays = self.journal().plays().unwrap_or_default();
        for play in &plays {
            halts(self.tell(&play.item, clock))?;
        }
        if !check {
            return Ok(());
        }
        let to_check: Vec<Manifest> = self
            .table()
            .items
            .values()
            .filter(|manifest| self.to_check(manifest))
            .cloned()
            .collect();
        for manifest in &to_check {
            halts(self.check(manifest))?;
        }
        Ok(())
    }

    /// A download is checked once its file is complete and no newer one comes: finished, or
    /// stopped after its file (what comes after it, failed, is fetched again by the check).
    fn to_check(&self, manifest: &Manifest) -> bool {
        match manifest.state {
            State::Done => true,
            State::Failed(_) | State::Paused(_) => {
                manifest.next.is_none()
                    && self
                        .folder(manifest.item())
                        .join(manifest.media_name())
                        .is_file()
            }
            State::Queued | State::Downloading => false,
        }
    }

    /// Tells the server the offline play of `item`, its date read on the server's clock when its
    /// offset is known (`clock`): a machine's clock running fast would overwrite progress made
    /// elsewhere since, one running slow would drop the play.
    fn tell(&self, item: &ItemId, clock: Option<ClockOffset>) -> Result<(), ProviderError> {
        let journal = self.journal();
        let held = match self.server().user_data(item) {
            Err(ProviderError::NotFound) => return self.gone(item),
            held => held?,
        };
        let last = held.last_played.map(second);
        // Sent before and its answer lost: a last play on the server as late is that play.
        let settled = journal.settle(item, |sent| last.is_some_and(|last| last >= sent.at));
        let Some(play) = settled.map_err(storage)? else {
            return Ok(());
        };
        // The server's offset, as known before the plays, or else as this sync found it.
        let clock = clock.or_else(|| self.server().clock_offset());
        if last.is_some_and(|last| last >= second(server_time(clock, play.at))) {
            self.follow(item, &held)?;
            return journal.told(&play).map_err(storage);
        }
        let Some(play) = journal.sending(item, clock).map_err(storage)? else {
            return Ok(());
        };
        let Some(sent) = play.sending else {
            return Ok(());
        };
        let data = UserData {
            position: play.position,
            // A partial play offline does not unwatch.
            played: play.played || held.played,
            play_count: held.play_count + play.play_count,
            last_played: Some(UNIX_EPOCH + Duration::from_secs(sent.at)),
        };
        self.server().set_user_data(item, &data)?;
        self.follow(item, &data)?;
        journal.told(&play).map_err(storage)
    }

    /// The server has no user data for `item`. Gone from the server, its play leaves the journal
    /// for its download, which keeps where the viewer stopped: there is nothing to tell the
    /// server, and the check marks the download. Still there (a server that does
    /// not answer for user data), they wait for the next sync.
    fn gone(&self, item: &ItemId) -> Result<(), ProviderError> {
        match self.server().title(item) {
            Err(ProviderError::NotFound) => {}
            other => return other.map(drop),
        }
        let journal = self.journal();
        let Some(play) = journal.settle(item, |_| false).map_err(storage)? else {
            return Ok(());
        };
        // The kept download is where the next play resumes from: it keeps the play.
        self.update(&item.0, |kept| {
            let data = UserData {
                position: play.position,
                // A partial play offline does not unwatch.
                played: play.played || kept.title.film().watched,
                play_count: 0,
                last_played: None,
            };
            kept.title.follow(&data);
        })
        .map_err(storage)?;
        journal.told(&play).map_err(storage)
    }

    /// The download of `item`, if any, takes the user's state on the server.
    fn follow(&self, item: &ItemId, data: &UserData) -> Result<(), ProviderError> {
        self.update(&item.0, |kept| kept.title.follow(data))
            .map_err(storage)
    }

    /// Checks a finished download against the server: still there, the same file, and what its
    /// page shows now.
    fn check(&self, manifest: &Manifest) -> Result<(), ProviderError> {
        let item = manifest.item();
        let id = &item.0;
        let title = match self.title(manifest) {
            Err(ProviderError::NotFound) => {
                return self.update(id, |kept| kept.gone = true).map_err(storage);
            }
            title => offline(title?),
        };
        let kept_version = title
            .versions()
            .iter()
            .any(|version| version.id == manifest.source);
        let plan = match kept_version {
            true => match self.server().download_plan(item, &manifest.source) {
                Ok(plan) => Some(plan),
                Err(ProviderError::NotFound) => None,
                Err(error) => return Err(error),
            },
            false => None,
        };
        // The version downloaded gone, or its file changed: another takes its place.
        let update = plan
            .as_ref()
            .is_none_or(|plan| plan.version != manifest.version);
        // A play not told yet is newer than what the server holds: the watched state and resume
        // point stay as the download has them.
        let untold = self
            .journal()
            .plays()
            .unwrap_or_default()
            .iter()
            .any(|play| play.item == *item);
        let segments = self.server().media_segments(item)?;
        let trickplay = self.server().trickplay(item, &manifest.source)?;
        let folder = self.folder(item);
        // The kept file's subtitles, fetched when they are not all there: an update's, when what
        // came after its file failed. A file replaced on the server keeps the ones it has. One
        // that fails waits for the next sync, and the rest of the check goes on. Whether the
        // replaced one has all of its own, nothing tells: it is not marked finished.
        let mut whole = !update;
        let subtitles = match plan.filter(|_| !update) {
            Some(plan) if subtitles_of(&plan) != manifest.subtitles => {
                match self.subtitles(&folder, &plan) {
                    Ok(()) => Some(subtitles_of(&plan)),
                    Err(error @ ProviderError::Unreachable(_)) => return Err(error),
                    Err(_) => {
                        whole = false;
                        None
                    }
                }
            }
            _ => None,
        };
        if trickplay != manifest.trickplay {
            for (layout, tile) in trickplay
                .iter()
                .flat_map(|layout| (0..layout.tiles()).map(move |tile| (layout, tile)))
            {
                let bytes = self
                    .server()
                    .trickplay_tile(item, &manifest.source, layout, tile)?;
                write_file(&folder.join(tile_name(layout, tile)), &bytes).map_err(storage)?;
            }
        }
        // An image is fetched again only when its tag says it changed.
        let before = manifest.title.images();
        for (image, width) in title.images() {
            let name = folder.join(image_name(&image, width));
            if before.contains(&(image.clone(), width)) && name.is_file() {
                continue;
            }
            let bytes = self.server().image(&image, width)?;
            write_file(&name, &bytes).map_err(storage)?;
        }
        self.update(id, |kept| {
            let mut title = title;
            if untold {
                let (local, now) = (kept.title.film(), title.film_mut());
                now.watched = local.watched;
                now.resume = local.resume;
            }
            kept.title = title;
            kept.gone = false;
            kept.update = update;
            kept.segments = segments;
            kept.trickplay = trickplay;
            if let Some(subtitles) = subtitles {
                kept.subtitles = subtitles;
            }
            // Everything is there now; one queued again meanwhile is the run's.
            if whole && matches!(kept.state, State::Failed(_) | State::Paused(_)) {
                kept.state = State::Done;
            }
        })
        .map_err(storage)
    }

    /// Fetches the subtitles `plan` lists into `folder`.
    fn subtitles(&self, folder: &Path, plan: &DownloadPlan) -> Result<(), ProviderError> {
        for file in &plan.files {
            let DownloadKind::Subtitle { index, format } = &file.kind else {
                continue;
            };
            let mut sink = Memory(Vec::new());
            self.server().fetch(file, 0, None, &mut sink)?;
            let name = subtitle_name(&SubtitleFile {
                index: *index,
                format: format.clone(),
            });
            write_file(&folder.join(name), &sink.0).map_err(storage)?;
        }
        Ok(())
    }

    /// The title of a download as the server shows it now.
    fn title(&self, manifest: &Manifest) -> Result<Snapshot, ProviderError> {
        match &manifest.title {
            Snapshot::Film(_) => Ok(Snapshot::Film(Box::new(
                self.server().film(manifest.item())?,
            ))),
            Snapshot::Episode(..) => {
                let Title::Episode(episode) = self.server().title(manifest.item())? else {
                    return Err(ProviderError::NotFound);
                };
                let series = self.server().series_detail(&episode.series)?;
                Ok(Snapshot::Episode(Box::new(episode), Box::new(series)))
            }
        }
    }

    /// Downloads the server's new file of a download marked `update`, beside the kept one, which
    /// plays on until the new one is complete and takes its place. Queued like a new download,
    /// when the disk has room for the whole new file: `run` brings it. The version downloaded,
    /// or the title's first when it is gone.
    pub fn start_update(&self, item: &ItemId) -> Result<(), DownloadError> {
        // A sync running checks the download: the update starts from what it leaves.
        let _one = self.syncing.lock().unwrap_or_else(PoisonError::into_inner);
        let Some(manifest) = self.table().items.get(&item.0).cloned() else {
            return Ok(());
        };
        if !manifest.update || manifest.next.is_some() {
            return Ok(());
        }
        let versions = manifest.title.versions();
        let source = versions
            .iter()
            .find(|version| version.id == manifest.source)
            .or(versions.first())
            .map(|version| version.id.clone())
            .ok_or(DownloadError::Server(ProviderError::NotFound))?;
        let plan = self
            .server()
            .download_plan(item, &source)
            .map_err(DownloadError::Server)?;
        self.room(plan.size.unwrap_or(0))?;
        self.update(&item.0, |kept| {
            kept.next = Some(Next {
                source,
                size: plan.size,
                version: plan.version,
                container: plan.container,
                validator: None,
            });
            kept.state = State::Queued;
        })
        .map_err(|e| DownloadError::Disk(e.kind()))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::downloads::Disk;
    use crate::fake::{FILM, FakeServer, NOW, download_bytes};
    use crate::provider::{ClockOffset, MediaServer, MediaSourceId, Segment, SegmentKind};
    use std::path::{Path, PathBuf};
    use std::sync::{Arc, Mutex};

    struct Roomy;

    impl Disk for Roomy {
        fn free(&self, _path: &Path) -> io::Result<u64> {
            Ok(1 << 40)
        }
    }

    /// The tests' noon, as the machine's clock and the server's give it.
    const NOON: u64 = NOW as u64;

    fn at(seconds: u64) -> SystemTime {
        UNIX_EPOCH + Duration::from_secs(seconds)
    }

    fn item(id: &str) -> ItemId {
        ItemId(id.into())
    }

    fn fake() -> FakeServer {
        FakeServer::new(10, true)
    }

    fn folder(dir: &Path) -> PathBuf {
        dir.join("server-1").join("user-1").join(FILM)
    }

    /// The film of the tests, downloaded whole.
    fn downloaded(dir: &Path, server: &FakeServer) -> Downloads {
        let downloads = Downloads::open(dir, Arc::new(server.clone()), Arc::new(Roomy)).unwrap();
        let film = server.film(&item(FILM)).unwrap();
        downloads
            .queue_film(&film, &MediaSourceId("source-4k".into()))
            .unwrap();
        downloads.run();
        assert_eq!(downloads.list()[0].manifest.state, State::Done);
        downloads
    }

    fn play(position: u64, played: bool, when: SystemTime) -> OfflinePlay {
        OfflinePlay {
            item: item(FILM),
            position: Duration::from_secs(position),
            played,
            play_count: u32::from(played),
            at: when,
            sending: None,
        }
    }

    /// What the server was told, in order.
    fn told(server: &FakeServer) -> Vec<(ItemId, UserData)> {
        server.state.lock().unwrap().record.user_data_sets.clone()
    }

    /// The film was played on another device: the server holds `data`.
    fn played_elsewhere(server: &FakeServer, data: UserData) {
        server.set_user_data(&item(FILM), &data).unwrap();
        server.state.lock().unwrap().record.user_data_sets.clear();
    }

    /// The film as its download keeps it.
    fn kept(downloads: &Downloads) -> Manifest {
        downloads.list()[0].manifest.clone()
    }

    fn kept_film(downloads: &Downloads) -> crate::provider::Film {
        match kept(downloads).title {
            Snapshot::Film(film) => film.film,
            Snapshot::Episode(..) => panic!("a film"),
        }
    }

    #[test]
    fn no_sync_runs_once_the_removal_of_the_downloads_began() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = downloaded(dir.path(), &server);
        downloads
            .journal()
            .record(play(1_200, false, at(NOON - 3_600)))
            .unwrap();
        // A sign-out removing the downloads ended the syncs; a retry's comes after.
        downloads.end_syncs();
        let before = server.asked().len();
        downloads.sync().unwrap();
        assert_eq!(server.asked()[before..], [] as [&str; 0]);
        assert!(told(&server).is_empty());
    }

    #[test]
    fn an_offline_play_reaches_the_server_with_its_own_date() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = downloaded(dir.path(), &server);
        let journal = downloads.journal();
        let when = at(NOON - 3_600) + Duration::from_millis(400);
        journal.record(play(1_200, false, when)).unwrap();

        downloads.sync().unwrap();
        assert_eq!(
            told(&server),
            [(
                item(FILM),
                UserData {
                    position: Duration::from_secs(1_200),
                    played: false,
                    play_count: 0,
                    // The play's own date, not the time the server was told.
                    last_played: Some(at(NOON - 3_600)),
                }
            )]
        );
        assert!(journal.plays().unwrap().is_empty());
        let film = kept_film(&downloads);
        assert_eq!(film.resume, Some(Duration::from_secs(1_200)));
        assert!(!film.watched);
    }

    #[test]
    fn progress_made_elsewhere_since_wins_over_the_offline_play() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = downloaded(dir.path(), &server);
        let journal = downloads.journal();
        journal
            .record(play(1_200, false, at(NOON - 3_600)))
            .unwrap();
        // Later, on another device, the viewer went on to 50 minutes.
        played_elsewhere(
            &server,
            UserData {
                position: Duration::from_secs(3_000),
                played: false,
                play_count: 0,
                last_played: Some(at(NOON)),
            },
        );

        downloads.sync().unwrap();
        assert!(told(&server).is_empty());
        assert!(journal.plays().unwrap().is_empty());
        assert_eq!(
            server.user_data(&item(FILM)).unwrap().position,
            Duration::from_secs(3_000)
        );
        assert_eq!(
            kept_film(&downloads).resume,
            Some(Duration::from_secs(3_000))
        );
    }

    #[test]
    fn an_offline_watch_marks_the_title_watched_and_counts_the_play() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = downloaded(dir.path(), &server);
        // Watched once before, last week.
        played_elsewhere(
            &server,
            UserData {
                position: Duration::ZERO,
                played: true,
                play_count: 1,
                last_played: Some(at(NOON - 7 * 86_400)),
            },
        );
        let journal = downloads.journal();
        journal.record(play(0, true, at(NOON - 3_600))).unwrap();

        downloads.sync().unwrap();
        assert_eq!(
            told(&server),
            [(
                item(FILM),
                UserData {
                    position: Duration::ZERO,
                    played: true,
                    play_count: 2,
                    last_played: Some(at(NOON - 3_600)),
                }
            )]
        );
        assert!(journal.plays().unwrap().is_empty());
        let film = kept_film(&downloads);
        assert!(film.watched);
        assert_eq!(film.resume, None);
    }

    #[test]
    fn a_play_stays_in_the_journal_until_the_server_answered() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = downloaded(dir.path(), &server);
        let journal = downloads.journal();
        let watched = play(0, true, at(NOON - 3_600));
        journal.record(watched.clone()).unwrap();
        // Kept with what was written to the server, its answer not come.
        let sent = OfflinePlay {
            sending: Some(Sending {
                at: NOON - 3_600,
                play_count: 1,
            }),
            ..watched
        };

        // The server refuses it: kept for the next sync.
        server.state.lock().unwrap().user_data_refusal = Some(ProviderError::Server(500));
        downloads.sync().unwrap();
        assert_eq!(journal.plays().unwrap(), std::slice::from_ref(&sent));

        // The server cannot be reached: kept, and the sync says so.
        {
            let mut state = server.state.lock().unwrap();
            state.user_data_refusal = None;
            state.unreachable = true;
        }
        assert!(matches!(
            downloads.sync(),
            Err(ProviderError::Unreachable(_))
        ));
        assert_eq!(journal.plays().unwrap(), std::slice::from_ref(&sent));
        assert!(told(&server).is_empty());

        // The server takes it, but its answer is lost: kept, as nothing says it arrived.
        {
            let mut state = server.state.lock().unwrap();
            state.unreachable = false;
            state.user_data_answer_lost = true;
        }
        assert!(downloads.sync().is_err());
        assert_eq!(journal.plays().unwrap(), std::slice::from_ref(&sent));
        assert_eq!(told(&server).len(), 1);

        // The next sync finds it on the server, at its own date: it is not counted twice.
        downloads.sync().unwrap();
        assert_eq!(told(&server).len(), 1);
        assert_eq!(server.user_data(&item(FILM)).unwrap().play_count, 1);
        assert!(journal.plays().unwrap().is_empty());
    }

    #[test]
    fn a_play_recorded_while_the_server_is_told_stays_without_what_was_counted() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = downloaded(dir.path(), &server);
        let journal = downloads.journal();
        let first = play(0, true, at(NOON - 7_200));
        journal.record(first.clone()).unwrap();
        // Watched again before the first one is taken out.
        journal.record(play(0, true, at(NOON - 3_600))).unwrap();
        journal.told(&first).unwrap();
        let left = journal.plays().unwrap();
        assert_eq!(left.len(), 1);
        assert_eq!(left[0].at, at(NOON - 3_600));
        assert_eq!(left[0].play_count, 1);
    }

    #[test]
    fn a_title_deleted_on_the_server_is_kept_and_marked_gone() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = downloaded(dir.path(), &server);
        let journal = downloads.journal();
        journal
            .record(play(1_200, false, at(NOON - 3_600)))
            .unwrap();
        server
            .state
            .lock()
            .unwrap()
            .films
            .retain(|film| film.id.0 != FILM);

        downloads.sync().unwrap();
        assert!(kept(&downloads).gone);
        assert!(downloads.local(&item(FILM)).is_some(), "still plays");
        assert!(folder(dir.path()).join("media.mkv").is_file());
        // Nothing to tell a server that no longer has it.
        assert!(journal.plays().unwrap().is_empty());
        assert!(told(&server).is_empty());
        // Never removed: the same at the next start.
        let reopened = Downloads::open(dir.path(), Arc::new(server.clone()), Arc::new(Roomy));
        assert!(reopened.unwrap().list()[0].manifest.gone);
    }

    #[test]
    fn a_title_gone_from_the_server_keeps_its_resume_point() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = downloaded(dir.path(), &server);
        downloads
            .journal()
            .record(play(1_200, false, at(NOON - 3_600)))
            .unwrap();
        server
            .state
            .lock()
            .unwrap()
            .films
            .retain(|film| film.id.0 != FILM);

        downloads.sync().unwrap();
        assert!(downloads.journal().plays().unwrap().is_empty());
        // The play left the journal for the download, where the next one resumes from.
        let film = kept_film(&downloads);
        assert_eq!(film.resume, Some(Duration::from_secs(1_200)));
        assert!(!film.watched);
        // A play to the end marks it watched, and a partial one after it does not unwatch it.
        downloads
            .journal()
            .record(play(0, true, at(NOON - 1_800)))
            .unwrap();
        downloads.sync().unwrap();
        let film = kept_film(&downloads);
        assert!(film.watched);
        assert_eq!(film.resume, None);
        downloads
            .journal()
            .record(play(300, false, at(NOON - 600)))
            .unwrap();
        downloads.sync().unwrap();
        let film = kept_film(&downloads);
        assert!(film.watched, "a partial play unwatched it");
        assert_eq!(film.resume, Some(Duration::from_secs(300)));
    }

    #[test]
    fn a_changed_file_is_marked_update_available() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = downloaded(dir.path(), &server);
        downloads.sync().unwrap();
        assert!(!kept(&downloads).update, "the same file");

        server.state.lock().unwrap().download_version = "v2".into();
        downloads.sync().unwrap();
        let manifest = kept(&downloads);
        assert!(manifest.update);
        assert!(!manifest.gone);
        assert_eq!(manifest.version, "v1", "the kept file is still the first");
        assert!(downloads.local(&item(FILM)).is_some());
        assert_eq!(
            std::fs::read(folder(dir.path()).join("media.mkv")).unwrap(),
            download_bytes("film-0/source-4k", 64)
        );
    }

    #[test]
    fn an_update_keeps_the_old_file_until_the_new_one_is_complete() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = Arc::new(downloaded(dir.path(), &server));
        {
            let mut state = server.state.lock().unwrap();
            state.download_version = "v2".into();
            state.download_size = 80;
        }
        downloads.sync().unwrap();
        downloads.start_update(&item(FILM)).unwrap();
        assert!(kept(&downloads).next.is_some());

        // Halfway through the new file, the old one is whole and still plays.
        let seen = Arc::new(Mutex::new(None));
        {
            let (downloads, seen, folder) = (downloads.clone(), seen.clone(), folder(dir.path()));
            server.state.lock().unwrap().mid_download = Some((
                40,
                Box::new(move || {
                    *seen.lock().unwrap() = Some((
                        downloads.local(&item(FILM)).is_some(),
                        std::fs::read(folder.join("media.mkv")).unwrap(),
                        folder.join("update.part").is_file(),
                    ))
                }),
            ));
        }
        downloads.run();
        let (playable, old, beside) = seen.lock().unwrap().take().expect("halfway seen");
        assert!(playable);
        assert_eq!(old, download_bytes("film-0/source-4k", 64));
        assert!(beside);

        // Complete, it took the old one's place.
        let folder = folder(dir.path());
        assert_eq!(
            std::fs::read(folder.join("media.mkv")).unwrap(),
            download_bytes("film-0/source-4k", 80)
        );
        assert!(!folder.join("update.part").exists());
        let manifest = kept(&downloads);
        assert_eq!(manifest.state, State::Done);
        assert_eq!(manifest.version, "v2");
        assert_eq!(manifest.size, Some(80));
        assert!(!manifest.update);
        assert_eq!(manifest.next, None);
        assert!(downloads.local(&item(FILM)).is_some());
    }

    #[test]
    fn a_play_after_a_lost_answer_is_not_counted_twice() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = downloaded(dir.path(), &server);
        downloads
            .journal()
            .record(play(0, true, at(NOON - 7_200)))
            .unwrap();
        // The server takes the play, its answer is lost.
        server.state.lock().unwrap().user_data_answer_lost = true;
        assert!(downloads.sync().is_err());
        // Still offline, the film is watched again, and Bobine stops before the next sync.
        downloads
            .journal()
            .record(play(0, true, at(NOON - 3_600)))
            .unwrap();
        drop(downloads);

        let downloads =
            Downloads::open(dir.path(), Arc::new(server.clone()), Arc::new(Roomy)).unwrap();
        downloads.sync().unwrap();
        let held = server.user_data(&item(FILM)).unwrap();
        assert_eq!(held.play_count, 2, "each play counted once");
        assert!(held.played);
        assert_eq!(held.last_played, Some(at(NOON - 3_600)));
        assert!(downloads.journal().plays().unwrap().is_empty());
    }

    #[test]
    fn an_update_to_another_container_survives_a_crash_before_cleanup() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = downloaded(dir.path(), &server);
        {
            let mut state = server.state.lock().unwrap();
            state.download_version = "v2".into();
            state.download_container = Some("mp4".into());
        }
        downloads.sync().unwrap();
        downloads.start_update(&item(FILM)).unwrap();
        // Bobine stops as the new file takes its place: no manifest is written after that.
        let folder = folder(dir.path());
        {
            let folder = folder.clone();
            server.state.lock().unwrap().mid_download = Some((
                40,
                Box::new(move || std::fs::create_dir(folder.join("item.json.tmp")).unwrap()),
            ));
        }
        downloads.run();
        drop(downloads);
        std::fs::remove_dir(folder.join("item.json.tmp")).unwrap();

        let reopened =
            Downloads::open(dir.path(), Arc::new(server.clone()), Arc::new(Roomy)).unwrap();
        let local = reopened.local(&item(FILM));
        assert!(local.is_some(), "the film still plays after the crash");
        let local = local.unwrap();
        assert!(folder.join(local.manifest.media_name()).is_file());
    }

    #[test]
    fn a_title_that_played_stays_playable_when_its_update_extras_fail() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = downloaded(dir.path(), &server);
        {
            let mut state = server.state.lock().unwrap();
            state.download_version = "v2".into();
            state.download_size = 80;
        }
        downloads.sync().unwrap();
        downloads.start_update(&item(FILM)).unwrap();
        // The new file comes, its images do not.
        server.state.lock().unwrap().images_fail = true;
        downloads.run();

        assert_ne!(kept(&downloads).state, State::Done);
        let local = downloads.local(&item(FILM));
        assert!(
            local.is_some(),
            "it played before the update, it plays after"
        );
        let local = local.unwrap();
        let folder = folder(dir.path());
        assert_eq!(
            std::fs::read(folder.join(local.manifest.media_name())).unwrap(),
            download_bytes("film-0/source-4k", 80)
        );
        for subtitle in &local.manifest.subtitles {
            assert!(
                folder
                    .join(crate::downloads::subtitle_name(subtitle))
                    .is_file()
            );
        }
    }

    #[test]
    fn a_check_keeps_the_local_state_while_a_play_is_not_told() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = downloaded(dir.path(), &server);
        // Last week, on another device, the viewer stopped at 50 minutes.
        played_elsewhere(
            &server,
            UserData {
                position: Duration::from_secs(3_000),
                played: false,
                play_count: 0,
                last_played: Some(at(NOON - 7 * 86_400)),
            },
        );
        // Offline since, they went back to 20 minutes.
        downloads
            .update(FILM, |kept| {
                let Snapshot::Film(film) = &mut kept.title else {
                    panic!("a film");
                };
                film.film.resume = Some(Duration::from_secs(1_200));
                film.film.watched = false;
            })
            .unwrap();
        let journal = downloads.journal();
        journal
            .record(play(1_200, false, at(NOON - 3_600)))
            .unwrap();
        // The server refuses the play: it is not told yet.
        server.state.lock().unwrap().user_data_refusal = Some(ProviderError::Server(500));

        downloads.sync().unwrap();
        assert_eq!(journal.plays().unwrap().len(), 1);
        let film = kept_film(&downloads);
        assert_eq!(film.resume, Some(Duration::from_secs(1_200)));
        assert!(!film.watched);
    }

    #[test]
    fn a_partial_offline_play_never_unwatches() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = downloaded(dir.path(), &server);
        played_elsewhere(
            &server,
            UserData {
                position: Duration::ZERO,
                played: true,
                play_count: 1,
                last_played: Some(at(NOON - 7 * 86_400)),
            },
        );
        // Offline, ten minutes of it again.
        downloads
            .journal()
            .record(play(600, false, at(NOON - 3_600)))
            .unwrap();

        downloads.sync().unwrap();
        assert_eq!(
            told(&server),
            [(
                item(FILM),
                UserData {
                    position: Duration::from_secs(600),
                    played: true,
                    play_count: 1,
                    last_played: Some(at(NOON - 3_600)),
                }
            )]
        );
        assert!(kept_film(&downloads).watched);
    }

    #[test]
    fn a_play_waits_when_the_server_does_not_know_its_user_data() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = downloaded(dir.path(), &server);
        let journal = downloads.journal();
        journal
            .record(play(1_200, false, at(NOON - 3_600)))
            .unwrap();
        // The film is there, its user data is not found.
        server.state.lock().unwrap().user_data_unknown = true;

        downloads.sync().unwrap();
        assert_eq!(journal.plays().unwrap().len(), 1, "kept for the next sync");
        assert!(!kept(&downloads).gone);

        server.state.lock().unwrap().user_data_unknown = false;
        downloads.sync().unwrap();
        assert_eq!(told(&server).len(), 1);
        assert!(journal.plays().unwrap().is_empty());
    }

    #[test]
    fn a_second_sync_waits_for_the_first() {
        use std::sync::Barrier;
        use std::sync::atomic::{AtomicUsize, Ordering};
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = Arc::new(downloaded(dir.path(), &server));
        // How many syncs are checking the film at once, and the most seen.
        let (inside, most) = (Arc::new(AtomicUsize::new(0)), Arc::new(AtomicUsize::new(0)));
        {
            let (inside, most) = (inside.clone(), most.clone());
            server.state.lock().unwrap().asking_segments = Some(Arc::new(move || {
                let now = inside.fetch_add(1, Ordering::SeqCst) + 1;
                most.fetch_max(now, Ordering::SeqCst);
                std::thread::sleep(Duration::from_millis(200));
                inside.fetch_sub(1, Ordering::SeqCst);
            }));
        }
        let start = Arc::new(Barrier::new(2));
        let syncs: Vec<_> = (0..2)
            .map(|_| {
                let (downloads, start) = (downloads.clone(), start.clone());
                std::thread::spawn(move || {
                    start.wait();
                    downloads.sync()
                })
            })
            .collect();
        for sync in syncs {
            sync.join().unwrap().unwrap();
        }
        server.state.lock().unwrap().asking_segments = None;
        assert_eq!(most.load(Ordering::SeqCst), 1, "one sync at a time");
    }

    #[test]
    fn an_update_waits_for_a_running_sync() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = Arc::new(downloaded(dir.path(), &server));
        server.state.lock().unwrap().download_version = "v2".into();
        downloads.sync().unwrap();
        assert!(kept(&downloads).update);
        // While the next sync checks the film, the viewer starts the update.
        let during = Arc::new(Mutex::new(None));
        {
            let (downloads, during) = (downloads.clone(), during.clone());
            server.state.lock().unwrap().asking_segments = Some(Arc::new(move || {
                let started = {
                    let downloads = downloads.clone();
                    std::thread::spawn(move || downloads.start_update(&item(FILM)).unwrap())
                };
                std::thread::sleep(Duration::from_millis(300));
                let queued = kept(&downloads).next.is_some();
                *during.lock().unwrap() = Some((queued, started));
            }));
        }
        downloads.sync().unwrap();
        server.state.lock().unwrap().asking_segments = None;
        let (queued, started) = during.lock().unwrap().take().expect("the sync checked it");
        started.join().unwrap();
        assert!(!queued, "the update waited for the sync");
        assert!(kept(&downloads).next.is_some(), "then it started");
    }

    #[test]
    fn offline_dates_are_corrected_by_the_last_known_clock_offset() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        // The machine's clock runs two hours slow, as the server's answers tell.
        server.state.lock().unwrap().clock_offset = Some(ClockOffset(7_200));
        let downloads = downloaded(dir.path(), &server);
        downloads.sync().unwrap();
        // Bobine starts again, away from the server: this run has not heard its clock.
        server.state.lock().unwrap().clock_offset = None;
        drop(downloads);
        let downloads =
            Downloads::open(dir.path(), Arc::new(server.clone()), Arc::new(Roomy)).unwrap();
        // Played at 11:00, which the machine reads as 09:00.
        downloads
            .journal()
            .record(play(1_200, false, at(NOON - 3_600 - 7_200)))
            .unwrap();
        // At 10:30, on another device, the viewer stopped at 50 minutes.
        played_elsewhere(
            &server,
            UserData {
                position: Duration::from_secs(3_000),
                played: false,
                play_count: 0,
                last_played: Some(at(NOON - 5_400)),
            },
        );

        downloads.sync().unwrap();
        assert_eq!(
            told(&server),
            [(
                item(FILM),
                UserData {
                    position: Duration::from_secs(1_200),
                    played: false,
                    play_count: 0,
                    last_played: Some(at(NOON - 3_600)),
                }
            )]
        );
        assert!(downloads.journal().plays().unwrap().is_empty());
        assert_eq!(
            kept_film(&downloads).resume,
            Some(Duration::from_secs(1_200))
        );
    }

    #[test]
    fn an_update_whose_extras_failed_gets_them_at_the_next_sync() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = downloaded(dir.path(), &server);
        assert!(kept(&downloads).segments.is_empty());
        // The new file has its intro marked.
        let intro = Segment {
            kind: SegmentKind::Intro,
            start: Duration::from_secs(10),
            end: Duration::from_secs(70),
        };
        {
            let mut state = server.state.lock().unwrap();
            state.download_version = "v2".into();
            state.download_size = 80;
        }
        downloads.sync().unwrap();
        downloads.start_update(&item(FILM)).unwrap();
        // The new file comes, its extras do not.
        {
            let mut state = server.state.lock().unwrap();
            state.segments = vec![intro];
            state.images_fail = true;
        }
        downloads.run();
        assert_ne!(kept(&downloads).state, State::Done);
        assert_ne!(kept(&downloads).segments, [intro], "not fetched yet");

        server.state.lock().unwrap().images_fail = false;
        downloads.sync().unwrap();
        let manifest = kept(&downloads);
        assert_eq!(manifest.segments, [intro]);
        assert_eq!(manifest.state, State::Done);
        let folder = folder(dir.path());
        for (image, width) in manifest.title.images() {
            assert!(folder.join(image_name(&image, width)).is_file());
        }
    }

    #[test]
    fn a_swap_interrupted_before_the_manifest_does_not_download_again() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = downloaded(dir.path(), &server);
        {
            let mut state = server.state.lock().unwrap();
            state.download_version = "v2".into();
            state.download_size = 80;
        }
        downloads.sync().unwrap();
        downloads.start_update(&item(FILM)).unwrap();
        // Bobine stops as the new file takes its place: no manifest is written after that.
        let folder = folder(dir.path());
        {
            let folder = folder.clone();
            server.state.lock().unwrap().mid_download = Some((
                40,
                Box::new(move || std::fs::create_dir(folder.join("item.json.tmp")).unwrap()),
            ));
        }
        downloads.run();
        drop(downloads);
        std::fs::remove_dir(folder.join("item.json.tmp")).unwrap();
        let new = download_bytes("film-0/source-4k", 80);
        assert_eq!(std::fs::read(folder.join("media.mkv")).unwrap(), new);
        let media = |server: &FakeServer| {
            let state = server.state.lock().unwrap();
            let fetches = state.record.fetches.iter();
            fetches
                .filter(|(file, ..)| file.kind == crate::provider::DownloadKind::Media)
                .count()
        };
        let before = media(&server);

        let reopened =
            Downloads::open(dir.path(), Arc::new(server.clone()), Arc::new(Roomy)).unwrap();
        reopened.run();
        assert_eq!(
            media(&server),
            before,
            "the new file is not downloaded again"
        );
        let manifest = kept(&reopened);
        assert_eq!(manifest.version, "v2");
        assert_eq!(manifest.next, None);
        assert_eq!(manifest.state, State::Done);
        assert_eq!(std::fs::read(folder.join("media.mkv")).unwrap(), new);
    }

    #[test]
    fn an_update_whose_part_is_lost_comes_again_when_its_size_is_unknown() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = downloaded(dir.path(), &server);
        {
            let mut state = server.state.lock().unwrap();
            state.download_version = "v2".into();
            state.download_size = 80;
            state.download_size_unknown = true;
        }
        downloads.sync().unwrap();
        downloads.start_update(&item(FILM)).unwrap();
        // The disk fills halfway: the new file's part is kept, and its validator with it.
        server.state.lock().unwrap().disk_full_after = Some(40);
        downloads.run();
        assert!(matches!(kept(&downloads).state, State::Paused(_)));
        let folder = folder(dir.path());
        std::fs::remove_file(folder.join("update.part")).unwrap();

        downloads.resume(&item(FILM)).unwrap();
        downloads.run();
        assert_eq!(
            std::fs::read(folder.join("media.mkv")).unwrap(),
            download_bytes("film-0/source-4k", 80),
            "the old file is not taken for the new one"
        );
    }

    /// The film of the tests, its file downloaded and its subtitle failed.
    fn without_subtitles(dir: &Path, server: &FakeServer) -> Downloads {
        server.state.lock().unwrap().subtitles_fail = true;
        let downloads = Downloads::open(dir, Arc::new(server.clone()), Arc::new(Roomy)).unwrap();
        let film = server.film(&item(FILM)).unwrap();
        downloads
            .queue_film(&film, &MediaSourceId("source-4k".into()))
            .unwrap();
        downloads.run();
        let manifest = kept(&downloads);
        assert!(matches!(manifest.state, State::Failed(_)));
        assert!(manifest.subtitles.is_empty());
        downloads
    }

    #[test]
    fn a_subtitle_that_keeps_failing_does_not_stop_the_check() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = without_subtitles(dir.path(), &server);
        played_elsewhere(
            &server,
            UserData {
                position: Duration::from_secs(3_000),
                played: false,
                play_count: 0,
                last_played: None,
            },
        );
        let _ = downloads.sync();
        assert_eq!(
            kept_film(&downloads).resume,
            Some(Duration::from_secs(3_000)),
            "the rest of the check is done"
        );
        assert!(
            matches!(kept(&downloads).state, State::Failed(_)),
            "not done without its subtitle"
        );
    }

    #[test]
    fn a_download_whose_file_changed_is_not_done_without_its_subtitles() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = without_subtitles(dir.path(), &server);
        {
            let mut state = server.state.lock().unwrap();
            state.subtitles_fail = false;
            state.download_version = "v2".into();
        }
        downloads.sync().unwrap();
        let manifest = kept(&downloads);
        assert!(manifest.update);
        assert_ne!(manifest.state, State::Done, "its subtitles are missing");
    }
}
