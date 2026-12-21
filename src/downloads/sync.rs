//! What the server is told, and what it tells the downloads, once it answers (design #131,
//! section 3).

use std::io;
use std::time::Duration;

use bobine::provider::{ItemId, ProviderError};

use super::{DownloadError, Downloads, Journal, OfflinePlay};

/// How often the downloads are checked while the app runs.
pub const SYNC_EVERY: Duration = Duration::from_secs(6 * 60 * 60);

impl Journal {
    pub fn told(&self, _sent: &OfflinePlay) -> io::Result<()> {
        todo!("#136")
    }
}

impl Downloads {
    pub fn sync(&self) -> Result<(), ProviderError> {
        todo!("#136")
    }

    pub fn start_update(&self, _item: &ItemId) -> Result<(), DownloadError> {
        todo!("#136")
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::downloads::Disk;
    use crate::fake::{FILM, FakeServer, NOW, download_bytes};
    use bobine::provider::{MediaServer, MediaSourceId};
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

    fn kept_film(downloads: &Downloads) -> bobine::provider::Film {
        match kept(downloads).title {
            Snapshot::Film(film) => film.film,
            Snapshot::Episode(..) => panic!("a film"),
        }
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

        // The server refuses it: kept for the next sync.
        server.state.lock().unwrap().user_data_refusal = Some(ProviderError::Server(500));
        downloads.sync().unwrap();
        assert_eq!(journal.plays().unwrap(), [watched.clone()]);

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
        assert_eq!(journal.plays().unwrap(), [watched.clone()]);
        assert!(told(&server).is_empty());

        // The server takes it, but its answer is lost: kept, as nothing says it arrived.
        {
            let mut state = server.state.lock().unwrap();
            state.unreachable = false;
            state.user_data_answer_lost = true;
        }
        assert!(downloads.sync().is_err());
        assert_eq!(journal.plays().unwrap(), [watched.clone()]);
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
}
