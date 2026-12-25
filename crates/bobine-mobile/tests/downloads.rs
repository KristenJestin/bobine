//! The phone's downloads against the core's fake Jellyfin server and temporary folders: a film
//! comes whole with its extras, resumes after the app was killed, is refused without room, and
//! the plays made offline reach the server once it answers again, with the desktop's rules.

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use bobine_core::downloads::Disk;
use bobine_core::jellyfin::fake::{
    EPISODE, FILM, FakeServer, MEDIA, MEDIA_ETAG, PASSWORD, SEASON, SERIES, SERVER_ID, SOURCE,
    SUBTITLE, TILE, TOKEN, USER, USER_ID,
};
use bobine_mobile::{
    Core, DownloadState, Downloader, Leaving, MobileError, PlayerTick, RunEnd, RunStop, Step,
    TokenVault,
};
use tempfile::TempDir;

#[derive(Default)]
struct MemoryVault(Mutex<HashMap<String, Vec<u8>>>);

impl TokenVault for MemoryVault {
    fn keep(&self, account: String, token: Vec<u8>) -> Result<(), MobileError> {
        self.0.lock().unwrap().insert(account, token);
        Ok(())
    }

    fn read(&self, account: String) -> Result<Option<Vec<u8>>, MobileError> {
        Ok(self.0.lock().unwrap().get(&account).cloned())
    }

    fn forget(&self, account: String) -> Result<(), MobileError> {
        self.0.lock().unwrap().remove(&account);
        Ok(())
    }
}

/// A disk with as many bytes free as a test says.
struct FakeDisk(u64);

impl Disk for FakeDisk {
    fn free(&self, _path: &Path) -> std::io::Result<u64> {
        Ok(self.0)
    }
}

const ROOMY: u64 = 1 << 40;

/// A phone signed in to the fake server, its downloads in a folder of their own.
struct Phone {
    fake: FakeServer,
    core: Arc<Core>,
    vault: Arc<MemoryVault>,
    files: TempDir,
    downloads: TempDir,
    downloader: Arc<Downloader>,
}

fn core(files: &Path, vault: &Arc<MemoryVault>) -> Arc<Core> {
    Core::new(
        files.to_string_lossy().into_owned(),
        "Invented Phone".into(),
        vault.clone(),
    )
    .unwrap()
}

fn phone(free: u64) -> Phone {
    let fake = FakeServer::start();
    let vault = Arc::new(MemoryVault::default());
    let files = tempfile::tempdir().unwrap();
    let downloads = tempfile::tempdir().unwrap();
    let core = core(files.path(), &vault);
    core.sign_in(fake.url.clone(), USER.into(), PASSWORD.into())
        .unwrap();
    let downloader = Downloader::on_disk(
        core.clone(),
        downloads.path().to_path_buf(),
        Arc::new(FakeDisk(free)),
    );
    Phone {
        fake,
        core,
        vault,
        files,
        downloads,
        downloader,
    }
}

/// The folder of one item's download.
fn folder(downloads: &Path, item: &str) -> PathBuf {
    downloads.join(SERVER_ID).join(USER_ID).join(item)
}

fn downloaded_film() -> Phone {
    let phone = phone(ROOMY);
    phone.downloader.download_film(FILM.into(), None).unwrap();
    assert_eq!(
        phone.downloader.run(RunStop::new()).unwrap(),
        RunEnd::Finished
    );
    phone
}

fn copy_dir(from: &Path, to: &Path) {
    std::fs::create_dir_all(to).unwrap();
    for entry in std::fs::read_dir(from).unwrap() {
        let entry = entry.unwrap();
        let target = to.join(entry.file_name());
        if entry.file_type().unwrap().is_dir() {
            copy_dir(&entry.path(), &target);
        } else {
            std::fs::copy(entry.path(), target).unwrap();
        }
    }
}

fn files_under(dir: &Path) -> Vec<String> {
    let mut found = Vec::new();
    for entry in std::fs::read_dir(dir).unwrap() {
        let path = entry.unwrap().path();
        if path.is_dir() {
            found.extend(files_under(&path));
        } else {
            found.push(
                path.strip_prefix(dir)
                    .unwrap()
                    .to_string_lossy()
                    .into_owned(),
            );
        }
    }
    found
}

#[test]
fn a_film_downloads_with_its_subtitles_and_images() {
    let phone = downloaded_film();
    let film = folder(phone.downloads.path(), FILM);
    assert_eq!(std::fs::read(film.join("media.mkv")).unwrap(), MEDIA);
    assert_eq!(
        std::fs::read(film.join("subtitles/5.srt")).unwrap(),
        SUBTITLE
    );
    assert!(film.join("subtitles/6.ass").is_file());
    let images = std::fs::read_dir(film.join("images")).unwrap().count();
    assert!(images > 0, "no image kept in {:?}", files_under(&film));

    let page = phone.downloader.page().unwrap();
    assert_eq!(page.rows.len(), 1);
    let row = &page.rows[0];
    assert_eq!(row.id, FILM);
    assert_eq!(row.state, DownloadState::Done);
    assert_eq!(row.received, MEDIA.len() as u64);
    assert_eq!(row.size, Some(MEDIA.len() as u64));
    assert_eq!(page.used, MEDIA.len() as u64);
    assert_eq!(page.free, ROOMY);
    // The poster is a file of the download, read with no server.
    let poster = row.poster.as_deref().expect("a poster kept with the film");
    assert!(Path::new(poster).starts_with(&film), "{poster}");
    // No record of the page names the server or carries the token.
    let said = format!("{page:?}");
    assert!(!said.contains(TOKEN));
    assert!(!said.contains(&phone.fake.url));
    // The file was asked with the token in a header only.
    let asked = phone.fake.last("GET", &format!("/Items/{SOURCE}/Download"));
    assert!(asked.query.iter().all(|(_, value)| value != TOKEN));
    assert!(asked.authorization.unwrap_or_default().contains(TOKEN));
    assert_eq!(
        phone.downloader.status(FILM.into()).unwrap().unwrap().state,
        DownloadState::Done
    );
}

#[test]
fn a_row_says_which_version_it_holds() {
    let phone = downloaded_film();
    let row = phone.downloader.status(FILM.into()).unwrap().unwrap();
    assert_eq!(row.version_name.as_deref(), Some("4K HDR10"));
    assert_eq!(row.size, Some(MEDIA.len() as u64));
}

#[test]
fn a_download_resumes_after_the_app_was_killed() {
    let phone = phone(ROOMY);
    phone.fake.state.lock().unwrap().stall_body = true;
    phone.downloader.download_film(FILM.into(), None).unwrap();
    let running = {
        let downloader = phone.downloader.clone();
        std::thread::spawn(move || downloader.run(RunStop::new()))
    };
    // Half of the file came, then nothing: the app is killed there. What it leaves on the disk
    // is the copy of the downloads at that moment.
    let part = folder(phone.downloads.path(), FILM).join("media.part");
    let half = (MEDIA.len() / 2) as u64;
    let until = Instant::now() + Duration::from_secs(10);
    while std::fs::metadata(&part).map_or(0, |part| part.len()) < half {
        assert!(Instant::now() < until, "half of the file never came");
        std::thread::sleep(Duration::from_millis(10));
    }
    let killed = tempfile::tempdir().unwrap();
    copy_dir(phone.downloads.path(), killed.path());
    phone.fake.state.lock().unwrap().stall_body = false;

    // The app starts again: the core finds its session, the downloads their queue.
    let again = core(phone.files.path(), &phone.vault);
    again
        .restore()
        .unwrap()
        .expect("the session of the last start");
    let downloader = Downloader::on_disk(
        again,
        killed.path().to_path_buf(),
        Arc::new(FakeDisk(ROOMY)),
    );
    let row = downloader.status(FILM.into()).unwrap().unwrap();
    assert_eq!(row.state, DownloadState::Queued);
    assert_eq!(row.received, half);

    assert_eq!(downloader.run(RunStop::new()).unwrap(), RunEnd::Finished);
    let film = folder(killed.path(), FILM);
    assert_eq!(std::fs::read(film.join("media.mkv")).unwrap(), MEDIA);
    // It went on from the bytes it had, not from zero.
    let asked = phone.fake.last("GET", &format!("/Items/{SOURCE}/Download"));
    assert_eq!(asked.range, Some(format!("bytes={half}-")));
    assert_eq!(asked.if_range.as_deref(), Some(MEDIA_ETAG));
    let _ = running.join();
}

#[test]
fn not_enough_space_refuses_the_download() {
    let phone = phone(1 << 30);
    let refused = phone.downloader.download_film(FILM.into(), None);
    let Err(MobileError::Refused { why }) = refused else {
        panic!("not refused: {refused:?}");
    };
    assert!(why.starts_with("Not enough space: "), "{why}");
    assert!(why.ends_with("1.1 GB free."), "{why}");
    assert!(phone.downloader.page().unwrap().rows.is_empty());
    assert!(phone.downloader.status(FILM.into()).unwrap().is_none());
}

#[test]
fn an_offline_play_is_sent_when_the_network_comes_back() {
    let phone = downloaded_film();
    phone
        .downloader
        .record_play(FILM.into(), 600_000, false)
        .unwrap();
    assert!(phone.downloader.sync().unwrap());
    let sent = phone
        .fake
        .last("POST", &format!("/UserItems/{FILM}/UserData"))
        .json();
    assert_eq!(sent["PlaybackPositionTicks"], 6_000_000_000_i64);
    assert_eq!(sent["Played"], false);
    // Told once: a second sync sends nothing more.
    let posts = || {
        phone
            .fake
            .seen()
            .iter()
            .filter(|seen| seen.method == "POST" && seen.path.ends_with("/UserData"))
            .count()
    };
    let before = posts();
    assert!(phone.downloader.sync().unwrap());
    assert_eq!(posts(), before);
}

#[test]
fn a_film_watched_offline_is_marked_watched_once_online() {
    let phone = downloaded_film();
    phone
        .downloader
        .record_play(FILM.into(), 5_400_000, true)
        .unwrap();
    assert!(phone.downloader.sync().unwrap());
    let sent = phone
        .fake
        .last("POST", &format!("/UserItems/{FILM}/UserData"))
        .json();
    assert_eq!(sent["Played"], true);
    assert_eq!(sent["PlayCount"], 1);
    assert_eq!(sent["PlaybackPositionTicks"], 0);
}

#[test]
fn progress_made_elsewhere_wins_over_the_offline_play() {
    let phone = downloaded_film();
    phone
        .downloader
        .record_play(FILM.into(), 600_000, false)
        .unwrap();
    // Played on another device after the offline play.
    phone.fake.state.lock().unwrap().user_data = Some(serde_json::json!({
        "PlaybackPositionTicks": 12_000_000_000_i64,
        "PlayCount": 2,
        "Played": false,
        "LastPlayedDate": "2099-01-01T00:00:00.0000000Z",
    }));
    assert!(phone.downloader.sync().unwrap());
    let written = phone
        .fake
        .seen()
        .iter()
        .any(|seen| seen.method == "POST" && seen.path.ends_with("/UserData"));
    assert!(!written, "the offline play was written over the server's");
}

#[test]
fn with_no_network_the_downloads_list_and_the_sync_waits() {
    let phone = downloaded_film();
    let Phone {
        fake,
        downloader,
        downloads: _downloads,
        files: _files,
        ..
    } = phone;
    drop(fake);
    assert!(!downloader.server_answers());
    let page = downloader.page().unwrap();
    assert_eq!(page.rows[0].state, DownloadState::Done);
    downloader.record_play(FILM.into(), 600_000, false).unwrap();
    // The play waits in the journal for the server.
    assert!(!downloader.sync().unwrap());
}

#[test]
fn a_film_watched_offline_says_watched_before_the_sync() {
    let phone = downloaded_film();
    let Phone {
        fake,
        downloader,
        downloads: _downloads,
        files: _files,
        ..
    } = phone;
    drop(fake);
    assert!(!downloader.page().unwrap().rows[0].watched);
    // Stopped partway: the row keeps its state.
    downloader.record_play(FILM.into(), 600_000, false).unwrap();
    assert!(!downloader.page().unwrap().rows[0].watched);
    assert!(!downloader.title(FILM.into()).unwrap().unwrap().watched);
    // Played to its end, no server to tell: the row and the title's page say it at once.
    downloader
        .record_play(FILM.into(), 5_400_000, true)
        .unwrap();
    assert!(downloader.page().unwrap().rows[0].watched);
    assert!(downloader.status(FILM.into()).unwrap().unwrap().watched);
    assert!(downloader.title(FILM.into()).unwrap().unwrap().watched);
}

#[test]
fn the_pages_say_whether_a_title_can_be_downloaded() {
    let phone = phone(ROOMY);
    let core = core(phone.files.path(), &phone.vault);
    core.restore().unwrap().expect("signed in");
    let episode = |core: &Core| {
        core.episodes(SERIES.into(), SEASON.into())
            .unwrap()
            .into_iter()
            .find(|row| row.id == EPISODE)
            .expect("the episode in its season")
    };
    assert!(core.film(FILM.into()).unwrap().downloadable);
    assert!(episode(&core).downloadable);

    phone.fake.state.lock().unwrap().not_downloadable = true;
    assert!(!core.film(FILM.into()).unwrap().downloadable);
    assert!(!episode(&core).downloadable);
}

/// Waits until half of the film's file is in its part: its transfer stalls there.
fn half_came(downloads: &Path) {
    let part = folder(downloads, FILM).join("media.part");
    let half = (MEDIA.len() / 2) as u64;
    let until = Instant::now() + Duration::from_secs(10);
    while std::fs::metadata(&part).map_or(0, |part| part.len()) < half {
        assert!(Instant::now() < until, "half of the file never came");
        std::thread::sleep(Duration::from_millis(10));
    }
}

/// The requests for the film's file and its subtitles.
fn file_requests(fake: &FakeServer) -> (usize, usize) {
    let seen = fake.seen();
    let files = seen
        .iter()
        .filter(|seen| seen.path == format!("/Items/{SOURCE}/Download"))
        .count();
    let subtitles = seen
        .iter()
        .filter(|seen| seen.path.contains("/Subtitles/"))
        .count();
    (files, subtitles)
}

#[test]
fn a_download_cut_by_the_network_waits_for_it_then_ends() {
    let phone = phone(ROOMY);
    phone.downloader.download_film(FILM.into(), None).unwrap();
    // The Wi-Fi drops halfway through the file, and is back at once.
    phone.fake.state.lock().unwrap().cut_body = true;
    assert_eq!(
        phone.downloader.run(RunStop::new()).unwrap(),
        RunEnd::Waiting
    );
    let row = phone.downloader.status(FILM.into()).unwrap().unwrap();
    assert_eq!(row.state, DownloadState::Queued);
    assert_eq!(row.received, (MEDIA.len() / 2) as u64);

    phone.fake.state.lock().unwrap().cut_body = false;
    assert_eq!(
        phone.downloader.run(RunStop::new()).unwrap(),
        RunEnd::Finished
    );
    let film = folder(phone.downloads.path(), FILM);
    assert_eq!(std::fs::read(film.join("media.mkv")).unwrap(), MEDIA);
}

#[test]
fn a_server_failing_for_a_moment_keeps_the_download_queued() {
    let phone = phone(ROOMY);
    phone.downloader.download_film(FILM.into(), None).unwrap();
    // A proxy answers 503 while the server restarts behind it.
    let file = format!("/Items/{SOURCE}/Download");
    phone.fake.state.lock().unwrap().broken = vec![(file, 503)];
    assert_eq!(
        phone.downloader.run(RunStop::new()).unwrap(),
        RunEnd::Waiting
    );
    let row = phone.downloader.status(FILM.into()).unwrap().unwrap();
    assert_eq!(row.state, DownloadState::Queued);

    phone.fake.state.lock().unwrap().broken.clear();
    assert_eq!(
        phone.downloader.run(RunStop::new()).unwrap(),
        RunEnd::Finished
    );
    let row = phone.downloader.status(FILM.into()).unwrap().unwrap();
    assert_eq!(row.state, DownloadState::Done);
}

#[test]
fn a_stopped_run_leaves_the_download_queued_and_fetches_nothing_more() {
    let phone = phone(ROOMY);
    phone.fake.state.lock().unwrap().stall_body = true;
    phone.downloader.download_film(FILM.into(), None).unwrap();
    let stop = RunStop::new();
    let running = {
        let (downloader, stop) = (phone.downloader.clone(), stop.clone());
        std::thread::spawn(move || downloader.run(stop))
    };
    half_came(phone.downloads.path());
    // The system stops the work: the Wi-Fi is gone, or a time limit came.
    stop.stop();
    assert_eq!(running.join().unwrap().unwrap(), RunEnd::Stopped);

    let row = phone.downloader.status(FILM.into()).unwrap().unwrap();
    assert_eq!(row.state, DownloadState::Queued);
    assert_eq!(row.received, (MEDIA.len() / 2) as u64);
    assert_eq!(
        file_requests(&phone.fake),
        (1, 0),
        "something was fetched after the stop"
    );
}

#[test]
fn one_engine_serves_the_app_however_often_it_restores() {
    let phone = phone(ROOMY);
    phone.fake.state.lock().unwrap().stall_body = true;
    phone.downloader.download_film(FILM.into(), None).unwrap();
    let running = {
        let downloader = phone.downloader.clone();
        std::thread::spawn(move || downloader.run(RunStop::new()))
    };
    half_came(phone.downloads.path());
    // Paused while its transfer stalls: the run is still in it, no row is downloading.
    phone.downloader.pause(FILM.into()).unwrap();
    // The app is opened again: its core restores a new session, then the viewer resumes the
    // film and a worker runs the queue.
    phone.core.restore().unwrap().expect("signed in");
    phone.downloader.resume(FILM.into()).unwrap();
    phone.fake.state.lock().unwrap().stall_body = false;
    assert_eq!(
        phone.downloader.run(RunStop::new()).unwrap(),
        RunEnd::Finished
    );
    assert_eq!(running.join().unwrap().unwrap(), RunEnd::Finished);

    let film = folder(phone.downloads.path(), FILM);
    assert_eq!(std::fs::read(film.join("media.mkv")).unwrap(), MEDIA);
    // What the next start reads from the disk agrees.
    let again = core(phone.files.path(), &phone.vault);
    again.restore().unwrap().expect("signed in");
    let next = Downloader::on_disk(
        again,
        phone.downloads.path().to_path_buf(),
        Arc::new(FakeDisk(ROOMY)),
    );
    let row = next.status(FILM.into()).unwrap().unwrap();
    assert_eq!(row.state, DownloadState::Done);
}

#[test]
fn a_worker_started_before_the_app_restored_its_session_downloads() {
    let phone = phone(ROOMY);
    phone.downloader.download_film(FILM.into(), None).unwrap();
    // The process starts for the worker: a core is made, nothing restored its session yet.
    let fresh = core(phone.files.path(), &phone.vault);
    let worker = Downloader::on_disk(
        fresh,
        phone.downloads.path().to_path_buf(),
        Arc::new(FakeDisk(ROOMY)),
    );
    assert_eq!(worker.run(RunStop::new()), Ok(RunEnd::Finished));
    let row = worker.status(FILM.into()).unwrap().unwrap();
    assert_eq!(row.state, DownloadState::Done);
}

#[test]
fn a_revoked_token_stops_the_run_and_fails_nothing() {
    let phone = phone(ROOMY);
    phone.downloader.download_film(FILM.into(), None).unwrap();
    phone.fake.state.lock().unwrap().revoked = true;
    let ran = phone.downloader.run(RunStop::new());
    assert!(matches!(ran, Err(MobileError::SignedOut { .. })), "{ran:?}");
    let row = phone.downloader.status(FILM.into()).unwrap().unwrap();
    assert_eq!(row.state, DownloadState::Queued);
}

#[test]
fn a_play_the_server_refused_for_now_is_tried_again() {
    let phone = downloaded_film();
    phone
        .downloader
        .record_play(FILM.into(), 600_000, false)
        .unwrap();
    let user_data = format!("/UserItems/{FILM}/UserData");
    phone.fake.state.lock().unwrap().broken = vec![(user_data.clone(), 503)];
    assert!(
        !phone.downloader.sync().unwrap(),
        "said told while the play is left"
    );

    phone.fake.state.lock().unwrap().broken.clear();
    assert!(phone.downloader.sync().unwrap());
    let sent = phone.fake.last("POST", &user_data).json();
    assert_eq!(sent["PlaybackPositionTicks"], 6_000_000_000_i64);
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

/// The paths of the requests the server was sent from the `from`th on.
fn asked_since(phone: &Phone, from: usize) -> Vec<String> {
    phone.fake.seen()[from..]
        .iter()
        .map(|seen| seen.path.clone())
        .collect()
}

#[test]
fn a_downloaded_film_plays_from_its_file_when_online() {
    let phone = downloaded_film();
    let film = folder(phone.downloads.path(), FILM);
    let before = phone.fake.seen().len();
    let playing = phone.downloader.play(FILM.into(), false).unwrap();
    assert_eq!(playing.url(), film.join("media.mkv").to_string_lossy());
    assert_eq!(
        playing.header(),
        None,
        "a file on the phone needs no header"
    );
    // The external subtitles are the downloaded ones.
    let subtitles = playing.subtitles();
    let indexes: Vec<i32> = subtitles.iter().map(|subtitle| subtitle.index).collect();
    assert_eq!(indexes, [5, 6]);
    let subtitle = playing.subtitle_url(5).unwrap();
    assert!(subtitle.starts_with(&*film.to_string_lossy()), "{subtitle}");
    assert_eq!(std::fs::read(&subtitle).unwrap(), SUBTITLE);

    playing.begin(0.);
    playing.update(at(1.));
    assert!(playing.finish(PlayerTick {
        paused: true,
        ..at(30.)
    }));
    // A normal session of the server, its reports as for any direct play.
    let reports: Vec<_> = phone.fake.seen()[before..]
        .iter()
        .filter(|seen| seen.method == "POST" && seen.path.starts_with("/Sessions/Playing"))
        .cloned()
        .collect();
    let paths: Vec<&str> = reports.iter().map(|seen| seen.path.as_str()).collect();
    assert_eq!(paths, ["/Sessions/Playing", "/Sessions/Playing/Stopped"]);
    assert_eq!(reports[1].json()["PositionTicks"], ticks(30.));
    assert_eq!(reports[0].json()["PlayMethod"], "DirectPlay");
    let streamed = asked_since(&phone, before)
        .into_iter()
        .filter(|path| path.starts_with("/Videos/") || path.ends_with("/Download"))
        .collect::<Vec<_>>();
    assert!(
        streamed.is_empty(),
        "the file came from the server: {streamed:?}"
    );
}

#[test]
fn an_offline_play_writes_the_journal_and_asks_nothing_of_the_server() {
    let phone = downloaded_film();
    let before = phone.fake.seen().len();
    let playing = phone.downloader.play(FILM.into(), true).unwrap();
    playing.begin(0.);
    playing.update(at(1.));
    assert!(playing.finish(PlayerTick {
        paused: true,
        ..at(600.)
    }));
    assert_eq!(asked_since(&phone, before), Vec::<String>::new());
    assert_eq!(playing.next_episode(6599., 6600.), None);

    // Once the network is back, the sync tells the server where the viewer stopped.
    assert!(phone.downloader.sync().unwrap());
    let sent = phone
        .fake
        .last("POST", &format!("/UserItems/{FILM}/UserData"))
        .json();
    assert_eq!(sent["PlaybackPositionTicks"], ticks(600.));
    assert_eq!(sent["Played"], false);
}

#[test]
fn a_download_that_does_not_play_asks_for_no_conversion() {
    let phone = downloaded_film();
    let file = folder(phone.downloads.path(), FILM).join("media.mkv");
    let before = phone.fake.seen().len();
    let playing = phone.downloader.play(FILM.into(), false).unwrap();
    playing.begin(0.);
    let step = playing.update(PlayerTick {
        loaded: false,
        position: Some(42.),
        picture: false,
        failed: true,
        ..at(0.)
    });
    assert_eq!(step, Step::CannotPlay);
    let asked = asked_since(&phone, before);
    let infos = asked.iter().filter(|path| path.ends_with("/PlaybackInfo"));
    assert_eq!(infos.count(), 1, "a conversion was asked: {asked:?}");
    assert_eq!(playing.url(), file.to_string_lossy());
}

#[test]
fn a_server_lost_in_the_middle_of_a_film_keeps_the_play_for_later() {
    let Phone {
        fake,
        downloader,
        downloads,
        files: _files,
        ..
    } = downloaded_film();
    let playing = downloader.play(FILM.into(), false).unwrap();
    playing.begin(0.);
    playing.update(at(1.));
    drop(fake);
    // The film plays on; where the viewer stops waits in the journal.
    assert_eq!(playing.update(at(300.)), Step::Plays);
    playing.finish(PlayerTick {
        paused: true,
        ..at(900.)
    });
    let journal = downloads
        .path()
        .join(SERVER_ID)
        .join(USER_ID)
        .join("plays.json");
    let plays = std::fs::read_to_string(journal).unwrap_or_default();
    assert!(plays.contains(FILM), "the play was lost: {plays}");
    assert_eq!(journaled(downloads.path()), Some(900), "{plays}");
}

#[test]
fn a_download_removed_while_it_plays_plays_on_and_leaves_no_file() {
    let phone = downloaded_film();
    let film = folder(phone.downloads.path(), FILM);
    let playing = phone.downloader.play(FILM.into(), true).unwrap();
    playing.begin(0.);
    playing.update(at(1.));
    phone.downloader.remove(FILM.into()).unwrap();
    assert_eq!(playing.update(at(60.)), Step::Plays);
    assert!(playing.finish(at(120.)));
    assert!(!film.exists(), "the removed download came back: {film:?}");
    assert!(phone.downloader.status(FILM.into()).unwrap().is_none());
    // Its play is kept all the same, for the server.
    let journal = phone.downloads.path().join(SERVER_ID).join(USER_ID);
    let plays = std::fs::read_to_string(journal.join("plays.json")).unwrap_or_default();
    assert!(plays.contains(FILM), "the play was lost: {plays}");
}

#[test]
fn a_downloaded_title_opens_its_page_with_no_network() {
    let Phone {
        fake,
        downloader,
        downloads: _downloads,
        files: _files,
        ..
    } = downloaded_film();
    drop(fake);
    let page = downloader.title(FILM.into()).unwrap();
    assert!(page.is_some(), "no page for the download");
    let page = page.unwrap();
    assert_eq!(page.id, FILM);
    assert!(!page.title.is_empty());
    assert!(page.overview.is_some(), "{page:?}");
    let backdrop = page.backdrop.expect("the backdrop kept");
    assert!(Path::new(&backdrop).is_file(), "{backdrop}");
    assert!(downloader.title(EPISODE.into()).unwrap().is_none());
}

#[test]
fn a_downloaded_film_keeps_its_logo_for_its_page() {
    let Phone {
        fake,
        downloader,
        downloads: _downloads,
        files: _files,
        ..
    } = downloaded_film();
    drop(fake);
    let page = downloader
        .title(FILM.into())
        .unwrap()
        .expect("no page for the download");
    let logo = page.logo.expect("the logo was not kept with the film");
    assert!(Path::new(&logo).is_file(), "{logo}");
}

#[test]
fn a_download_plays_with_its_line_thumbnails_and_segments_from_the_phone() {
    let phone = downloaded_film();
    let before = phone.fake.seen().len();
    let playing = phone.downloader.play(FILM.into(), true).unwrap();
    assert_eq!(playing.heading(), "The Quiet Harbour");
    assert_eq!(playing.line(), "1998 · 4K HDR10 · downloaded");
    let thumbnails = playing.thumbnails().expect("the thumbnails kept");
    assert!(thumbnails.count > 0, "{thumbnails:?}");
    assert_eq!(playing.tile(0).unwrap(), TILE);
    assert!(!playing.marked().is_empty(), "the segments kept");
    assert_eq!(asked_since(&phone, before), Vec::<String>::new());
}

/// Where the journal says the viewer stopped in the film, in seconds.
fn journaled(downloads: &Path) -> Option<u64> {
    let journal = downloads.join(SERVER_ID).join(USER_ID).join("plays.json");
    let plays: serde_json::Value = serde_json::from_slice(&std::fs::read(journal).ok()?).ok()?;
    fn find(value: &serde_json::Value) -> Option<u64> {
        match value {
            serde_json::Value::Object(map)
                if map.get("item").and_then(|i| i.as_str()) == Some(FILM) =>
            {
                map.get("position")?.get("secs")?.as_u64()
            }
            serde_json::Value::Object(map) => map.values().find_map(find),
            serde_json::Value::Array(items) => items.iter().find_map(find),
            _ => None,
        }
    }
    find(&plays)
}

/// The film played offline from the start to `seconds`, then left: the journal holds it.
fn played_offline_to(phone: &Phone, seconds: f64) {
    let playing = phone.downloader.play(FILM.into(), true).unwrap();
    playing.begin(0.);
    playing.update(at(1.));
    assert!(playing.finish(PlayerTick {
        paused: true,
        ..at(seconds)
    }));
}

#[test]
fn an_offline_play_resumes_where_the_last_one_stopped() {
    let phone = downloaded_film();
    played_offline_to(&phone, 600.);
    let again = phone.downloader.play(FILM.into(), true).unwrap();
    assert_eq!(again.resume_at(), Some(600.));
}

#[test]
fn an_untold_offline_play_is_told_before_an_online_play_and_resumes_there() {
    let phone = downloaded_film();
    played_offline_to(&phone, 600.);
    let before = phone.fake.seen().len();
    let playing = phone.downloader.play(FILM.into(), false).unwrap();
    assert_eq!(playing.resume_at(), Some(600.));
    playing.begin(600.);
    playing.update(at(601.));
    playing.finish(at(610.));
    let asked: Vec<String> = phone.fake.seen()[before..]
        .iter()
        .filter(|seen| seen.method == "POST")
        .map(|seen| seen.path.clone())
        .collect();
    let told = asked
        .iter()
        .position(|path| path == &format!("/UserItems/{FILM}/UserData"));
    let started = asked.iter().position(|path| path == "/Sessions/Playing");
    assert!(told.is_some() && started.is_some(), "{asked:?}");
    assert!(
        told < started,
        "the play started before the offline one was told: {asked:?}"
    );
    let sent = phone
        .fake
        .last("POST", &format!("/UserItems/{FILM}/UserData"))
        .json();
    assert_eq!(sent["PlaybackPositionTicks"], ticks(600.));
}

#[test]
fn an_untold_offline_play_the_server_refuses_stays_in_the_journal() {
    let phone = downloaded_film();
    played_offline_to(&phone, 600.);
    let user_data = format!("/UserItems/{FILM}/UserData");
    phone
        .fake
        .state
        .lock()
        .unwrap()
        .broken
        .push((user_data, 503));
    let before = phone.fake.seen().len();
    let playing = phone.downloader.play(FILM.into(), false).unwrap();
    assert_eq!(playing.resume_at(), Some(600.));
    playing.begin(600.);
    playing.update(at(601.));
    assert!(playing.finish(PlayerTick {
        paused: true,
        ..at(700.)
    }));
    let started = phone.fake.seen()[before..]
        .iter()
        .any(|seen| seen.path.starts_with("/Sessions/Playing"));
    assert!(
        !started,
        "the server was told of a play after the one it holds not"
    );
    assert_eq!(journaled(phone.downloads.path()), Some(700));
}

#[test]
fn a_downloaded_film_starts_at_once_when_the_server_does_not_answer() {
    let phone = downloaded_film();
    played_offline_to(&phone, 600.);
    phone.fake.state.lock().unwrap().stall_answers = Duration::from_secs(10);
    let asked = Instant::now();
    let playing = phone.downloader.play(FILM.into(), false).unwrap();
    let waited = asked.elapsed();
    assert!(
        waited < Duration::from_millis(4_500),
        "waited {waited:?} for the server"
    );
    let film = folder(phone.downloads.path(), FILM);
    assert_eq!(playing.url(), film.join("media.mkv").to_string_lossy());
    assert_eq!(playing.resume_at(), Some(600.));
}

#[test]
fn a_film_whose_extras_failed_still_plays_from_its_file() {
    let phone = phone(ROOMY);
    let tile = format!("/Videos/{FILM}/Trickplay/320/0.jpg");
    phone.fake.state.lock().unwrap().broken.push((tile, 500));
    phone.downloader.download_film(FILM.into(), None).unwrap();
    assert_eq!(
        phone.downloader.run(RunStop::new()).unwrap(),
        RunEnd::Finished
    );
    let row = phone.downloader.status(FILM.into()).unwrap().unwrap();
    assert!(matches!(row.state, DownloadState::Failed { .. }), "{row:?}");
    assert!(row.playable, "a whole file is not offered to play: {row:?}");
    let playing = phone.downloader.play(FILM.into(), true).unwrap();
    let film = folder(phone.downloads.path(), FILM);
    assert_eq!(playing.url(), film.join("media.mkv").to_string_lossy());
}

#[test]
fn a_failed_download_says_why_in_plain_words() {
    let phone = phone(ROOMY);
    let tile = format!("/Videos/{FILM}/Trickplay/320/0.jpg");
    phone.fake.state.lock().unwrap().broken.push((tile, 500));
    phone.downloader.download_film(FILM.into(), None).unwrap();
    phone.downloader.run(RunStop::new()).unwrap();
    let row = phone.downloader.status(FILM.into()).unwrap().unwrap();
    assert_eq!(
        row.state,
        DownloadState::Failed {
            why: "The server had a problem (500). Try again in a moment.".into()
        }
    );
}

const DAY: Duration = Duration::from_secs(24 * 60 * 60);

#[test]
fn a_film_watched_on_the_phone_removes_itself_after_the_days_chosen() {
    let phone = downloaded_film();
    let Phone {
        fake,
        downloader,
        downloads,
        files: _files,
        ..
    } = phone;
    // Watched to its end with no server.
    drop(fake);
    downloader
        .record_play(FILM.into(), 5_400_000, true)
        .unwrap();
    let leaving = |days| Leaving {
        id: FILM.into(),
        days,
    };
    assert_eq!(downloader.leaving(7).unwrap(), [leaving(7)]);

    downloader.turn_clock(6 * DAY);
    assert_eq!(downloader.leaving(7).unwrap(), [leaving(1)], "tomorrow");
    assert_eq!(downloader.remove_watched(7).unwrap(), 0);
    assert!(folder(downloads.path(), FILM).exists());

    downloader.turn_clock(8 * DAY);
    assert_eq!(downloader.leaving(7).unwrap(), [leaving(0)]);
    assert_eq!(downloader.remove_watched(7).unwrap(), 1);
    assert!(downloader.page().unwrap().rows.is_empty());
    assert!(!folder(downloads.path(), FILM).exists());
}

#[test]
fn signed_out_nothing_removes_itself() {
    let phone = downloaded_film();
    phone
        .downloader
        .record_play(FILM.into(), 5_400_000, true)
        .unwrap();
    phone.core.sign_out().unwrap();
    phone.downloader.turn_clock(365 * DAY);

    assert_eq!(phone.downloader.remove_watched(7).unwrap_or(0), 0);
    assert!(phone.downloader.leaving(7).unwrap_or_default().is_empty());
    assert!(folder(phone.downloads.path(), FILM).exists());
}
