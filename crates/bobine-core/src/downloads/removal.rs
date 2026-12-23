//! Watched downloads that remove themselves (#299).
//!
//! A finished download goes once it is watched and was not played again for the delay the viewer
//! chose. Its last play is the latest the phone knows of: the server's (`Film::last_played`, as the
//! last sync heard it, a play on another device of the account or a title marked watched by hand
//! included), the offline journal's, and the moment the phone first saw it watched
//! (`Manifest::watched_at`: queued already watched, or watched with no play known). The dates are
//! days apart: the server's clock and the phone's are not told apart.
//!
//! In doubt it stays: never one playing, one coming (its file or its update), one not watched, or
//! one started again and not finished, however long ago; nothing is asked of the server, what the
//! phone knows is what counts. A removal is `Downloads::remove`: the item's folder, under the
//! account's, and nothing else.

use std::io;
use std::sync::{Arc, PoisonError};
use std::time::{Duration, SystemTime};

use crate::provider::ItemId;

use super::{Downloads, Manifest, OfflinePlay, State, left};

/// `manifest` changed, its title `watched` and last played `last` before: seen going from not
/// watched to watched with no later play, it was marked by hand, which Jellyfin dates with the
/// last play it held, or its play is not known: it counts from `now`. A play seen by its date
/// moving forward counts from its date.
pub(super) fn saw(
    manifest: &mut Manifest,
    watched: bool,
    last: Option<SystemTime>,
    now: SystemTime,
) {
    let film = manifest.title.film();
    let played_since =
        matches!((last, film.last_played), (Some(before), Some(after)) if after > before);
    if !watched && film.watched && !played_since {
        manifest.watched_at = Some(now);
    }
}

/// When `manifest`'s download goes by itself, `after` its last play, `play` being its offline
/// journal's: none while it stays whatever the time.
pub fn leaves(
    manifest: &Manifest,
    play: Option<&OfflinePlay>,
    after: Duration,
) -> Option<SystemTime> {
    if manifest.state != State::Done || manifest.next.is_some() {
        return None;
    }
    let mut film = manifest.title.film().clone();
    left(&mut film, play);
    // Started again and not finished: its place would be lost to the viewer.
    if !film.watched || film.resume.is_some() {
        return None;
    }
    let last = [
        film.last_played,
        play.map(|play| play.at),
        manifest.watched_at,
    ]
    .into_iter()
    .flatten()
    .max()?;
    last.checked_add(after)
}

/// A play of a download: while it lives, the download is not removed by itself.
pub struct Held {
    downloads: Arc<Downloads>,
    item: String,
}

impl Drop for Held {
    fn drop(&mut self) {
        let mut playing = self
            .downloads
            .playing
            .lock()
            .unwrap_or_else(PoisonError::into_inner);
        if let Some(plays) = playing.get_mut(&self.item) {
            *plays -= 1;
            if *plays == 0 {
                playing.remove(&self.item);
            }
        }
    }
}

impl Downloads {
    /// Holds `item` as playing until the hold is dropped.
    pub fn hold(self: &Arc<Self>, item: &ItemId) -> Held {
        *self
            .playing
            .lock()
            .unwrap_or_else(PoisonError::into_inner)
            .entry(item.0.clone())
            .or_default() += 1;
        Held {
            downloads: self.clone(),
            item: item.0.clone(),
        }
    }

    fn is_playing(&self, item: &ItemId) -> bool {
        self.playing
            .lock()
            .unwrap_or_else(PoisonError::into_inner)
            .contains_key(&item.0)
    }

    /// Each watched download that goes by itself `after` its last play, with when: what the
    /// Downloads page says of them. Reads only; one whose last play is unknown is not listed
    /// until `remove_watched` saw it.
    pub fn leaving(&self, after: Duration) -> Vec<(ItemId, SystemTime)> {
        // A journal that cannot be read may hold a play: nothing is decided without it.
        let Ok(plays) = self.journal().plays() else {
            return Vec::new();
        };
        let manifests: Vec<Manifest> = self.table().items.values().cloned().collect();
        manifests
            .iter()
            .filter(|manifest| !self.is_playing(manifest.item()))
            .filter_map(|manifest| {
                let play = plays.iter().find(|play| play.item == *manifest.item());
                Some((manifest.item().clone(), leaves(manifest, play, after)?))
            })
            .collect()
    }

    /// The viewer left the download of `item` at `position`, or `watched`, at `at`: told to the
    /// server, it would come back only with the next sync, and a run without the server would
    /// decide on the play before.
    pub fn played(
        &self,
        item: &ItemId,
        position: Duration,
        watched: bool,
        at: SystemTime,
    ) -> io::Result<()> {
        self.update(&item.0, |kept| {
            let film = kept.title.film_mut();
            if watched {
                film.watched = true;
                film.resume = None;
            } else {
                // A partial play does not unwatch: started again, it stays.
                film.resume = Some(position).filter(|position| !position.is_zero());
            }
            film.last_played = film.last_played.max(Some(at));
        })
    }

    /// Removes the watched downloads not played for `after` at `now`: the ones removed. A
    /// watched one whose last play is unknown counts from `now`, the first time it is seen.
    pub fn remove_watched(&self, after: Duration, now: SystemTime) -> io::Result<Vec<ItemId>> {
        // No sync changes a download meanwhile, and no update starts.
        let _one = self.syncing.lock().unwrap_or_else(PoisonError::into_inner);
        let Ok(plays) = self.journal().plays() else {
            return Ok(Vec::new());
        };
        let unknown: Vec<String> = self
            .table()
            .items
            .values()
            .filter(|manifest| {
                let play = plays.iter().find(|play| play.item == *manifest.item());
                manifest.watched_at.is_none() && leaves(manifest, play, after).is_none() && {
                    let mut dated = Manifest::clone(manifest);
                    dated.watched_at = Some(now);
                    leaves(&dated, play, after).is_some()
                }
            })
            .map(|manifest| manifest.item().0.clone())
            .collect();
        for id in &unknown {
            self.update(id, |kept| kept.watched_at = Some(now))?;
        }
        let due: Vec<ItemId> = self
            .leaving(after)
            .into_iter()
            .filter(|(_, at)| *at <= now)
            .map(|(item, _)| item)
            .collect();
        for item in &due {
            self.remove(item)?;
        }
        Ok(due)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::downloads::Disk;
    use crate::fake::{FILM, FakeServer};
    use crate::provider::{MediaServer, MediaSourceId, UserData};
    use std::path::{Path, PathBuf};

    struct Roomy;

    impl Disk for Roomy {
        fn free(&self, _path: &Path) -> io::Result<u64> {
            Ok(1 << 40)
        }
    }

    const DAY: Duration = Duration::from_secs(24 * 60 * 60);
    /// The delay the viewer chose: the switch's first one.
    const WEEK: Duration = Duration::from_secs(7 * 24 * 60 * 60);

    fn film() -> ItemId {
        ItemId(FILM.into())
    }

    fn fake() -> FakeServer {
        FakeServer::new(10, true)
    }

    /// The film of the tests downloaded whole, not watched yet: `now` is when.
    fn downloaded(dir: &Path, server: &FakeServer) -> (Arc<Downloads>, SystemTime) {
        let downloads =
            Arc::new(Downloads::open(dir, Arc::new(server.clone()), Arc::new(Roomy)).unwrap());
        // The film of the tests is started: stopped at its start two months ago, it is neither
        // watched nor started, and its last play is known.
        watched_on_the_server(server, false, Some(SystemTime::now() - 60 * DAY));
        let film = server.film(&film()).unwrap();
        downloads
            .queue_film(&film, &MediaSourceId("source-4k".into()))
            .unwrap();
        downloads.run();
        assert_eq!(downloads.list()[0].manifest.state, State::Done);
        (downloads, SystemTime::now())
    }

    /// The server holds the film `watched` or not, last played `last`.
    fn watched_on_the_server(server: &FakeServer, watched: bool, last: Option<SystemTime>) {
        server
            .set_user_data(
                &film(),
                &UserData {
                    position: Duration::ZERO,
                    played: watched,
                    play_count: u32::from(watched),
                    last_played: last,
                },
            )
            .unwrap();
    }

    fn play(position: Duration, played: bool, at: SystemTime) -> OfflinePlay {
        OfflinePlay {
            item: film(),
            position,
            played,
            play_count: u32::from(played),
            at,
            sending: None,
        }
    }

    fn folder(dir: &Path) -> PathBuf {
        dir.join("server-1").join("user-1").join(FILM)
    }

    #[test]
    fn on_a_download_watched_and_not_played_for_that_long_is_removed() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let (downloads, now) = downloaded(dir.path(), &server);
        watched_on_the_server(&server, true, Some(now - 10 * DAY));
        downloads.sync().unwrap();

        assert_eq!(downloads.remove_watched(WEEK, now).unwrap(), [film()]);
        assert!(downloads.list().is_empty());
        assert!(!folder(dir.path()).exists());
    }

    #[test]
    fn one_watched_more_recently_stays() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let (downloads, now) = downloaded(dir.path(), &server);
        watched_on_the_server(&server, true, Some(now - 6 * DAY));
        downloads.sync().unwrap();

        assert!(downloads.remove_watched(WEEK, now).unwrap().is_empty());
        assert_eq!(downloads.list().len(), 1);
        // A day later, its week has passed.
        assert_eq!(
            downloads.remove_watched(WEEK, now + 2 * DAY).unwrap(),
            [film()]
        );
    }

    #[test]
    fn played_again_here_offline_it_stays() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let (downloads, now) = downloaded(dir.path(), &server);
        watched_on_the_server(&server, true, Some(now - 30 * DAY));
        downloads.sync().unwrap();
        // Watched again to its end on the phone, two days ago, with no server.
        downloads
            .journal()
            .record(play(Duration::ZERO, true, now - 2 * DAY))
            .unwrap();

        assert!(downloads.remove_watched(WEEK, now).unwrap().is_empty());
        assert_eq!(
            downloads.leaving(WEEK),
            [(film(), now - 2 * DAY + WEEK)],
            "the delay counts from the play on the phone"
        );
    }

    #[test]
    fn played_again_on_another_device_it_stays() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let (downloads, now) = downloaded(dir.path(), &server);
        watched_on_the_server(&server, true, Some(now - 30 * DAY));
        downloads.sync().unwrap();
        // Played again elsewhere yesterday: the next sync hears it.
        watched_on_the_server(&server, true, Some(now - DAY));
        downloads.sync().unwrap();

        assert!(downloads.remove_watched(WEEK, now).unwrap().is_empty());
        assert_eq!(downloads.leaving(WEEK), [(film(), now - DAY + WEEK)]);
    }

    #[test]
    fn started_again_and_not_finished_it_stays_however_long_ago() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let (downloads, now) = downloaded(dir.path(), &server);
        // Watched, then started again a year ago and left at 20 minutes.
        server
            .set_user_data(
                &film(),
                &UserData {
                    position: Duration::from_secs(20 * 60),
                    played: true,
                    play_count: 1,
                    last_played: Some(now - 365 * DAY),
                },
            )
            .unwrap();
        downloads.sync().unwrap();

        assert!(downloads.remove_watched(WEEK, now).unwrap().is_empty());
        assert!(downloads.leaving(WEEK).is_empty());
    }

    #[test]
    fn started_again_on_the_phone_offline_and_not_finished_it_stays() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let (downloads, now) = downloaded(dir.path(), &server);
        watched_on_the_server(&server, true, Some(now - 60 * DAY));
        downloads.sync().unwrap();
        // Started again a month ago with no server, left at 10 minutes.
        downloads
            .journal()
            .record(play(Duration::from_secs(600), false, now - 30 * DAY))
            .unwrap();

        assert!(downloads.remove_watched(WEEK, now).unwrap().is_empty());
        assert_eq!(downloads.list().len(), 1);
    }

    #[test]
    fn left_midway_on_the_phone_online_it_stays_on_a_run_without_the_server() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let (downloads, now) = downloaded(dir.path(), &server);
        watched_on_the_server(&server, true, Some(now - 30 * DAY));
        downloads.sync().unwrap();
        // Started again from its file last night, the server there, left at 20 minutes.
        downloads
            .played(&film(), Duration::from_secs(20 * 60), false, now - DAY / 2)
            .unwrap();
        server.state.lock().unwrap().unreachable = true;

        assert!(
            downloads
                .remove_watched(WEEK, now + 30 * DAY)
                .unwrap()
                .is_empty()
        );
        assert_eq!(downloads.list().len(), 1);
    }

    #[test]
    fn marked_watched_by_hand_counts_from_that_moment() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let (downloads, _) = downloaded(dir.path(), &server);
        // Played a month ago, not to its end, as the phone heard; marked watched now. Jellyfin
        // keeps the month-old date of a title marked played.
        watched_on_the_server(&server, false, Some(SystemTime::now() - 30 * DAY));
        downloads.sync().unwrap();
        server.set_watched(&film(), true).unwrap();
        let marked = SystemTime::now();
        downloads.sync().unwrap();

        assert!(downloads.remove_watched(WEEK, marked).unwrap().is_empty());
        assert!(
            downloads
                .remove_watched(WEEK, marked + 6 * DAY)
                .unwrap()
                .is_empty()
        );
        assert_eq!(
            downloads.remove_watched(WEEK, marked + 8 * DAY).unwrap(),
            [film()]
        );
    }

    #[test]
    fn one_whose_last_play_is_unknown_counts_from_when_the_phone_first_saw_it_watched() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let (downloads, now) = downloaded(dir.path(), &server);
        // Watched, the server says not when, in a download kept by a version that did not date
        // what it saw.
        watched_on_the_server(&server, true, None);
        downloads.sync().unwrap();
        downloads
            .update(FILM, |kept| kept.watched_at = None)
            .unwrap();
        // Not listed before the phone saw it: never a date from the past.
        assert!(downloads.leaving(WEEK).is_empty());

        let seen = now + 30 * DAY;
        assert!(downloads.remove_watched(WEEK, seen).unwrap().is_empty());
        assert_eq!(downloads.leaving(WEEK), [(film(), seen + WEEK)]);
        assert!(
            downloads
                .remove_watched(WEEK, seen + 6 * DAY)
                .unwrap()
                .is_empty()
        );
        assert_eq!(
            downloads.remove_watched(WEEK, seen + 8 * DAY).unwrap(),
            [film()]
        );
    }

    #[test]
    fn one_queued_already_watched_counts_from_its_download() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = Arc::new(
            Downloads::open(dir.path(), Arc::new(server.clone()), Arc::new(Roomy)).unwrap(),
        );
        // Watched a year ago, downloaded to be watched again.
        watched_on_the_server(&server, true, Some(SystemTime::now() - 365 * DAY));
        let detail = server.film(&film()).unwrap();
        downloads
            .queue_film(&detail, &MediaSourceId("source-4k".into()))
            .unwrap();
        let queued = SystemTime::now();
        downloads.run();

        assert!(downloads.remove_watched(WEEK, queued).unwrap().is_empty());
        assert_eq!(
            downloads.remove_watched(WEEK, queued + 8 * DAY).unwrap(),
            [film()]
        );
    }

    #[test]
    fn a_title_playing_is_never_removed() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let (downloads, now) = downloaded(dir.path(), &server);
        watched_on_the_server(&server, true, Some(now - 30 * DAY));
        downloads.sync().unwrap();

        let held = downloads.hold(&film());
        assert!(downloads.remove_watched(WEEK, now).unwrap().is_empty());
        assert!(downloads.leaving(WEEK).is_empty());
        drop(held);
        assert_eq!(downloads.remove_watched(WEEK, now).unwrap(), [film()]);
    }

    #[test]
    fn a_download_under_way_is_never_removed() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = Arc::new(
            Downloads::open(dir.path(), Arc::new(server.clone()), Arc::new(Roomy)).unwrap(),
        );
        watched_on_the_server(&server, true, Some(SystemTime::now() - 365 * DAY));
        let detail = server.film(&film()).unwrap();
        downloads
            .queue_film(&detail, &MediaSourceId("source-4k".into()))
            .unwrap();

        let later = SystemTime::now() + 365 * DAY;
        assert!(downloads.remove_watched(WEEK, later).unwrap().is_empty());
        assert_eq!(downloads.list()[0].manifest.state, State::Queued);
    }

    #[test]
    fn one_not_watched_is_never_removed() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let (downloads, now) = downloaded(dir.path(), &server);
        watched_on_the_server(&server, false, Some(now - 365 * DAY));
        downloads.sync().unwrap();

        assert!(
            downloads
                .remove_watched(WEEK, now + 365 * DAY)
                .unwrap()
                .is_empty()
        );
        assert_eq!(downloads.list().len(), 1);
    }

    #[test]
    fn a_server_that_does_not_answer_is_asked_nothing_and_the_phone_decides() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let (downloads, now) = downloaded(dir.path(), &server);
        watched_on_the_server(&server, true, Some(now - 30 * DAY));
        downloads.sync().unwrap();
        server.state.lock().unwrap().unreachable = true;
        let asked = server.asked().len();

        assert_eq!(downloads.remove_watched(WEEK, now).unwrap(), [film()]);
        assert_eq!(server.asked().len(), asked);
    }

    #[test]
    fn the_same_title_is_not_removed_twice() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let (downloads, now) = downloaded(dir.path(), &server);
        watched_on_the_server(&server, true, Some(now - 30 * DAY));
        downloads.sync().unwrap();

        assert_eq!(downloads.remove_watched(WEEK, now).unwrap(), [film()]);
        assert!(downloads.remove_watched(WEEK, now).unwrap().is_empty());
    }

    #[test]
    fn nothing_outside_the_download_folder_is_removed() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let (downloads, now) = downloaded(dir.path(), &server);
        watched_on_the_server(&server, true, Some(now - 30 * DAY));
        downloads.sync().unwrap();
        let account = dir.path().join("server-1").join("user-1");
        std::fs::write(account.join("beside.txt"), b"kept").unwrap();
        std::fs::write(dir.path().join("above.txt"), b"kept").unwrap();

        assert_eq!(downloads.remove_watched(WEEK, now).unwrap(), [film()]);
        assert!(account.join("beside.txt").is_file());
        assert!(dir.path().join("above.txt").is_file());
    }
}
