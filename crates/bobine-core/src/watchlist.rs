//! The watchlist (#337): one of the user's playlists, chosen in Bobine's settings and shown as what
//! they want to watch. A title watched moves to "Watched", then leaves the playlist on the server a
//! few days later. The choice, and when each title was first seen watched, are kept in Bobine's
//! preferences on the server: the desktop and the phone share them, and these rules.
//!
//! The rules ([`settings`], [`sort`]) are pure, with the clock given; [`Watchlist`] applies them
//! to a session's server. A wrong rule takes titles out of the user's real playlist: when in
//! doubt, a title stays.

use std::collections::BTreeMap;
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use crate::provider::{
    EntryId, Film, ImageRef, ItemId, MediaServer, PlaylistEntry, Preferences, ProviderError, Title,
};

/// The id of the playlist chosen.
pub const PLAYLIST_KEY: &str = "watchlist.playlist";
/// How long a watched title stays: `1`, `7`, `30` (days) or `never`.
pub const DELAY_KEY: &str = "watchlist.leave";
/// When each title was first seen watched, as JSON: `{"<id>": <seconds since 1970>}`.
pub const WATCHED_KEY: &str = "watchlist.watched";
/// When each title was kept, in the same form.
pub const KEPT_KEY: &str = "watchlist.kept";

const DAY: u64 = 24 * 60 * 60;

/// How long a watched title stays in the playlist before it leaves.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum Delay {
    OneDay,
    #[default]
    SevenDays,
    ThirtyDays,
    Never,
}

impl Delay {
    /// Every delay, in the order the setting lists them.
    pub const ALL: [Delay; 4] = [
        Delay::OneDay,
        Delay::SevenDays,
        Delay::ThirtyDays,
        Delay::Never,
    ];

    fn days(self) -> Option<u64> {
        match self {
            Delay::OneDay => Some(1),
            Delay::SevenDays => Some(7),
            Delay::ThirtyDays => Some(30),
            Delay::Never => None,
        }
    }

    /// The text the preferences keep.
    fn text(self) -> &'static str {
        match self {
            Delay::OneDay => "1",
            Delay::SevenDays => "7",
            Delay::ThirtyDays => "30",
            Delay::Never => "never",
        }
    }

    /// The delay a kept text names: the default when there is none, and `Never` when it names
    /// none (damaged, or written by a later Bobine): nothing leaves on a doubt.
    fn read(text: Option<&str>) -> Delay {
        match text {
            None => Delay::default(),
            Some(text) => Delay::ALL
                .into_iter()
                .find(|delay| delay.text() == text)
                .unwrap_or(Delay::Never),
        }
    }

    /// What the setting says of it.
    pub fn label(self) -> &'static str {
        match self {
            Delay::OneDay => "After 1 day",
            Delay::SevenDays => "After 7 days",
            Delay::ThirtyDays => "After 30 days",
            Delay::Never => "Never",
        }
    }
}

/// The playlist chosen as the watchlist, and how long a watched title stays in it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Choice {
    pub playlist: ItemId,
    pub delay: Delay,
}

/// What Bobine remembers beside the choice, by the id of a film or of a series: seconds since
/// 1970, on the server's clock when the session knows it.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Memory {
    /// When Bobine first saw each title watched in the playlist: its days run from then.
    pub watched: BTreeMap<String, u64>,
    /// When each title was kept, or added again once watched: it counts as watched only once
    /// played after that.
    pub kept: BTreeMap<String, u64>,
}

/// The watchlist's settings, as Bobine's preferences hold them.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Settings {
    /// None: no watchlist, and nothing changes anywhere.
    pub choice: Option<Choice>,
    pub memory: Memory,
}

/// The settings `preferences` hold. Dates that cannot be read count as none: their titles are
/// seen watched anew, and leave later, never sooner.
pub fn settings(preferences: &Preferences) -> Settings {
    let choice = preferences
        .get(PLAYLIST_KEY)
        .filter(|playlist| !playlist.is_empty())
        .map(|playlist| Choice {
            playlist: ItemId(playlist.clone()),
            delay: Delay::read(preferences.get(DELAY_KEY).map(String::as_str)),
        });
    let dates = |key: &str| -> BTreeMap<String, u64> {
        preferences
            .get(key)
            .and_then(|text| serde_json::from_str(text).ok())
            .unwrap_or_default()
    };
    Settings {
        choice,
        memory: Memory {
            watched: dates(WATCHED_KEY),
            kept: dates(KEPT_KEY),
        },
    }
}

/// The preferences that keep `memory`.
fn memory_changes(memory: &Memory) -> [(&'static str, Option<String>); 2] {
    let text = |dates: &BTreeMap<String, u64>| serde_json::to_string(dates).ok();
    [
        (WATCHED_KEY, text(&memory.watched)),
        (KEPT_KEY, text(&memory.kept)),
    ]
}

/// A title of the watchlist: a film, or a series as its episodes in the playlist.
#[derive(Debug, Clone, PartialEq)]
pub struct Listed {
    /// The film's id, or the series'.
    pub id: ItemId,
    /// What plays: the film, or the series' first episode left to watch (its first in the
    /// playlist once all are watched).
    pub title: Title,
    pub poster: Option<ImageRef>,
    /// How many of the series' episodes the playlist holds; 0 for a film.
    pub episodes: usize,
    /// How many of them are left to watch; 0 for a film.
    pub left: usize,
    /// Each place it takes in the playlist, once.
    pub entries: Vec<EntryId>,
}

/// A watched title, and when it leaves the playlist: none when it never does.
#[derive(Debug, Clone, PartialEq)]
pub struct WatchedTitle {
    pub listed: Listed,
    pub leaves: Option<SystemTime>,
}

/// A playlist as the rules sort it.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct Sorted {
    /// Every title not watched, in the playlist's order, one in progress included.
    pub to_watch: Vec<Listed>,
    /// The watched titles, in the playlist's order, those past their day included.
    pub watched: Vec<WatchedTitle>,
    /// The watched titles past their day: to take out of the playlist.
    pub leaving: Vec<ItemId>,
    /// What to remember from now on: what the playlist no longer holds is forgotten.
    pub memory: Memory,
}

/// The entries of one title: a film's, or a series' episodes.
struct Group<'a> {
    id: ItemId,
    entries: Vec<&'a PlaylistEntry>,
}

/// What can be watched in a title of a playlist: a film, an episode.
fn played(title: &Title) -> Option<&Film> {
    match title {
        Title::Film(film) => Some(film),
        Title::Episode(episode) => Some(&episode.item),
        Title::Series(_) => None,
    }
}

/// The titles of a playlist, in the order each first comes: an episode stands for its series.
/// A series itself never is in a playlist (it goes in as its episodes): one would be left out.
fn groups(entries: &[PlaylistEntry]) -> Vec<Group<'_>> {
    let mut groups: Vec<Group<'_>> = Vec::new();
    for entry in entries {
        let id = match &entry.title {
            Title::Film(film) => film.id.clone(),
            Title::Episode(episode) => episode.series.clone(),
            Title::Series(_) => continue,
        };
        match groups.iter_mut().find(|group| group.id == id) {
            Some(group) => group.entries.push(entry),
            None => groups.push(Group {
                id,
                entries: vec![entry],
            }),
        }
    }
    groups
}

fn seconds(time: SystemTime) -> u64 {
    time.duration_since(UNIX_EPOCH)
        .map_or(0, |since| since.as_secs())
}

fn time(seconds: u64) -> SystemTime {
    UNIX_EPOCH + Duration::from_secs(seconds)
}

/// Sorts a playlist's entries at `now`: what is left to watch, what is watched and when it
/// leaves, what leaves now, and what to remember.
///
/// A title is watched once each of its films or episodes is, and, when it was kept, played
/// after that. Its days run from when Bobine first saw it watched, remembered or now. It leaves
/// once they are past: never before, nor with a clock set back before that day.
pub fn sort(entries: &[PlaylistEntry], delay: Delay, memory: &Memory, now: SystemTime) -> Sorted {
    let now = seconds(now);
    let mut sorted = Sorted::default();
    for group in groups(entries) {
        let key = &group.id.0;
        let kept = memory.kept.get(key).copied();
        let counted = |film: &Film| {
            film.watched
                && kept.is_none_or(|kept| film.last_played.is_some_and(|at| seconds(at) > kept))
        };
        let mut titles: Vec<&PlaylistEntry> = Vec::new();
        let mut places: Vec<EntryId> = Vec::new();
        for entry in &group.entries {
            if !titles
                .iter()
                .any(|seen| seen.title.id() == entry.title.id())
            {
                titles.push(*entry);
            }
            if !places.contains(&entry.id) {
                places.push(entry.id.clone());
            }
        }
        let left: Vec<&PlaylistEntry> = titles
            .iter()
            .copied()
            .filter(|entry| !played(&entry.title).is_some_and(&counted))
            .collect();
        let first = left.first().unwrap_or(&titles[0]);
        let series = matches!(first.title, Title::Episode(_));
        let listed = Listed {
            id: group.id.clone(),
            title: first.title.clone(),
            poster: group.entries[0].poster.clone(),
            episodes: if series { titles.len() } else { 0 },
            left: if series { left.len() } else { 0 },
            entries: places,
        };
        if !left.is_empty() {
            if let Some(kept) = kept {
                sorted.memory.kept.insert(key.clone(), kept);
            }
            sorted.to_watch.push(listed);
            continue;
        }
        let since = memory.watched.get(key).copied().unwrap_or(now);
        sorted.memory.watched.insert(key.clone(), since);
        let leaves = delay.days().map(|days| since.saturating_add(days * DAY));
        if leaves.is_some_and(|leaves| leaves <= now) {
            sorted.leaving.push(group.id.clone());
        }
        sorted.watched.push(WatchedTitle {
            listed,
            leaves: leaves.map(time),
        });
    }
    sorted
}

/// Whether a playlist holds a film, or a series by any of its episodes: what the button on the
/// title's page shows.
pub fn holds(entries: &[PlaylistEntry], title: &ItemId) -> bool {
    groups(entries).iter().any(|group| &group.id == title)
}

/// The places of a film, or of a series' episodes, in a playlist, each once.
fn places(entries: &[PlaylistEntry], title: &ItemId) -> Vec<EntryId> {
    let mut places: Vec<EntryId> = Vec::new();
    let found = groups(entries).into_iter().find(|group| &group.id == title);
    for entry in found.iter().flat_map(|group| &group.entries) {
        if !places.contains(&entry.id) {
            places.push(entry.id.clone());
        }
    }
    places
}

/// What an app says when the server would not give Bobine's preferences: the watchlist is off.
pub fn off(error: &ProviderError) -> String {
    format!("The watchlist is off: {error}.")
}

/// When a watched title leaves the playlist, said the same way by every app: the days left
/// from `now`, rounded to the nearest. `Leaves today`, `Leaves tomorrow`, `Leaves in 5 days`.
pub fn leaves_said(leaves: SystemTime, now: SystemTime) -> String {
    let left = leaves.duration_since(now).unwrap_or_default().as_secs();
    match (left + DAY / 2) / DAY {
        0 => "Leaves today".into(),
        1 => "Leaves tomorrow".into(),
        days => format!("Leaves in {days} days"),
    }
}

/// The watchlist as a screen shows it.
#[derive(Debug, Clone, PartialEq)]
pub struct Shown {
    pub choice: Choice,
    pub to_watch: Vec<Listed>,
    pub watched: Vec<WatchedTitle>,
}

/// The watchlist of a session: the rules applied to its server. The settings are read once per
/// session, and again each time the watchlist itself is read.
pub struct Watchlist {
    server: Arc<dyn MediaServer>,
    settings: Mutex<Option<Settings>>,
}

impl Watchlist {
    pub fn new(server: Arc<dyn MediaServer>) -> Self {
        Self {
            server,
            settings: Mutex::new(None),
        }
    }

    fn held(&self) -> MutexGuard<'_, Option<Settings>> {
        self.settings.lock().unwrap_or_else(PoisonError::into_inner)
    }

    /// The settings: read from the server the first time, then as last read or written.
    pub fn settings(&self) -> Result<Settings, ProviderError> {
        let held = self.held().clone();
        match held {
            Some(settings) => Ok(settings),
            None => self.reread(),
        }
    }

    fn reread(&self) -> Result<Settings, ProviderError> {
        let read = settings(&self.server.preferences()?);
        *self.held() = Some(read.clone());
        Ok(read)
    }

    /// `now` on the server's clock when the session knows how far it is: every device then
    /// dates alike.
    fn stamp(&self, now: SystemTime) -> u64 {
        let now = match self.server.clock_offset() {
            Some(offset) => offset.server_time(now),
            None => now,
        };
        seconds(now)
    }

    /// Reads the watchlist at `now`: the settings again, then the playlist, whose titles past
    /// their day leave it, on the server. None when no playlist is chosen, or when the one chosen
    /// is gone (deleted, or no longer shared): the choice is then dropped. An error when the
    /// server would not give the settings or the playlist: the watchlist is off ([`off`] says
    /// why), and nothing leaves.
    pub fn read(&self, now: SystemTime) -> Result<Option<Shown>, ProviderError> {
        let settings = self.reread()?;
        let Some(choice) = settings.choice.clone() else {
            return Ok(None);
        };
        let entries = match self.server.playlist_titles(&choice.playlist) {
            Ok(entries) => entries,
            Err(ProviderError::NotFound | ProviderError::Forbidden) => {
                // Not dropped now, it is at the next read.
                let _ = self.choose(None);
                return Ok(None);
            }
            Err(error) => return Err(error),
        };
        let now = time(self.stamp(now));
        let mut sorted = sort(&entries, choice.delay, &settings.memory, now);
        for title in std::mem::take(&mut sorted.leaving) {
            match self.take_out(&choice.playlist, &entries, &title) {
                Ok(()) => {
                    sorted.watched.retain(|watched| watched.listed.id != title);
                    sorted.memory.watched.remove(&title.0);
                }
                // A playlist the user may not change loses nothing, and says nothing.
                Err(ProviderError::Forbidden) => break,
                // It leaves at the next read.
                Err(_) => {}
            }
        }
        // Not written, the dates are taken again at the next read: later, never sooner.
        if sorted.memory != settings.memory
            && self
                .server
                .set_preferences(&memory_changes(&sorted.memory))
                .is_ok()
        {
            *self.held() = Some(Settings {
                choice: Some(choice.clone()),
                memory: sorted.memory,
            });
        }
        Ok(Some(Shown {
            choice,
            to_watch: sorted.to_watch,
            watched: sorted.watched,
        }))
    }

    /// Chooses the watchlist's playlist and delay, or none. Another playlist starts afresh: what
    /// was remembered of the last one's titles is dropped. The settings are read again first, so
    /// that what another device wrote since is not written over; nothing is written when that
    /// read fails.
    pub fn choose(&self, choice: Option<Choice>) -> Result<(), ProviderError> {
        let before = self.reread()?;
        let playlist = |choice: &Option<Choice>| choice.as_ref().map(|c| c.playlist.clone());
        let mut changes = vec![
            (PLAYLIST_KEY, playlist(&choice).map(|playlist| playlist.0)),
            (
                DELAY_KEY,
                choice.as_ref().map(|c| c.delay.text().to_string()),
            ),
        ];
        let memory = if playlist(&before.choice) == playlist(&choice) {
            before.memory
        } else {
            changes.push((WATCHED_KEY, None));
            changes.push((KEPT_KEY, None));
            Memory::default()
        };
        self.server.set_preferences(&changes)?;
        *self.held() = Some(Settings { choice, memory });
        Ok(())
    }

    /// Puts a watched film or series back to watch: it counts as watched again only once played
    /// after `now`. `NotFound` when no playlist is chosen. The dates are read again first, as
    /// for [`Watchlist::choose`]: a stale copy written back would drop another device's Keep, and
    /// its title would leave.
    pub fn keep(&self, title: &ItemId, now: SystemTime) -> Result<(), ProviderError> {
        let mut settings = self.reread()?;
        if settings.choice.is_none() {
            return Err(ProviderError::NotFound);
        }
        settings.memory.watched.remove(&title.0);
        settings
            .memory
            .kept
            .insert(title.0.clone(), self.stamp(now));
        self.server
            .set_preferences(&memory_changes(&settings.memory))?;
        *self.held() = Some(settings);
        Ok(())
    }

    /// Puts a film or a series at the end of the watchlist (a series as its episodes): how many
    /// entries went in. A title already `watched` is there to be watched again: it is kept first,
    /// as [`Watchlist::keep`] does. `NotFound` when no playlist is chosen.
    pub fn add(
        &self,
        title: &ItemId,
        watched: bool,
        now: SystemTime,
    ) -> Result<usize, ProviderError> {
        let choice = self.settings()?.choice.ok_or(ProviderError::NotFound)?;
        if watched {
            self.keep(title, now)?;
        }
        self.server.add_to_playlist(&choice.playlist, title)
    }

    /// Takes a film or a series out of the watchlist: each place it takes, a series' episodes
    /// all. `NotFound` when no playlist is chosen.
    pub fn remove(&self, title: &ItemId) -> Result<(), ProviderError> {
        let choice = self.settings()?.choice.ok_or(ProviderError::NotFound)?;
        let entries = self.server.playlist_titles(&choice.playlist)?;
        self.take_out(&choice.playlist, &entries, title)
    }

    /// Whether the watchlist holds a film or a series; false when no playlist is chosen.
    pub fn holds(&self, title: &ItemId) -> Result<bool, ProviderError> {
        let Some(choice) = self.settings()?.choice else {
            return Ok(false);
        };
        Ok(holds(
            &self.server.playlist_titles(&choice.playlist)?,
            title,
        ))
    }

    /// Takes each place of `title` out of the playlist, one after another, and stops at the first
    /// the server refuses. Out of the playlist only: never out of the library.
    fn take_out(
        &self,
        playlist: &ItemId,
        entries: &[PlaylistEntry],
        title: &ItemId,
    ) -> Result<(), ProviderError> {
        for entry in places(entries, title) {
            self.server.remove_from_playlist(playlist, &entry)?;
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::fake::{FakeServer, NOW, PlaylistCall};
    use crate::provider::{ClockOffset, Episode};

    const T: u64 = NOW as u64;

    fn at(seconds: u64) -> SystemTime {
        time(seconds)
    }

    #[test]
    fn a_watched_title_says_when_it_leaves_to_the_nearest_day() {
        let said = |left: u64| leaves_said(at(T + left), at(T));
        assert_eq!(said(5 * DAY), "Leaves in 5 days");
        assert_eq!(
            said(5 * DAY - DAY / 2 + 1),
            "Leaves in 5 days",
            "rounded up"
        );
        assert_eq!(
            said(5 * DAY + DAY / 2 - 1),
            "Leaves in 5 days",
            "rounded down"
        );
        assert_eq!(said(DAY), "Leaves tomorrow");
        assert_eq!(said(DAY / 2 - 1), "Leaves today");
        assert_eq!(leaves_said(at(T), at(T + DAY)), "Leaves today", "past it");
    }

    fn film(id: &str, watched: bool, last_played: Option<u64>) -> Film {
        Film {
            id: ItemId(id.into()),
            title: id.into(),
            year: None,
            community_rating: None,
            runtime: None,
            watched,
            resume: None,
            favourite: false,
            poster: None,
            backdrop: None,
            last_played: last_played.map(at),
        }
    }

    fn episode(id: &str, series: &str, watched: bool) -> Title {
        Title::Episode(Episode {
            item: film(id, watched, watched.then_some(T - 400 * DAY)),
            series: ItemId(series.into()),
            series_title: series.into(),
            series_poster: None,
            season: ItemId(format!("{series}-s1")),
            season_number: Some(1),
            number: None,
            overview: None,
            versions: Vec::new(),
            downloadable: false,
        })
    }

    /// An entry of `title`, whose id Jellyfin gives as the title's own.
    fn entry(title: Title) -> PlaylistEntry {
        PlaylistEntry {
            id: EntryId(title.id().0.clone()),
            title,
            poster: None,
        }
    }

    fn movie(id: &str, watched: bool) -> PlaylistEntry {
        entry(Title::Film(film(
            id,
            watched,
            watched.then_some(T - 400 * DAY),
        )))
    }

    fn ids(listed: &[Listed]) -> Vec<&str> {
        listed.iter().map(|listed| listed.id.0.as_str()).collect()
    }

    fn watched_ids(sorted: &Sorted) -> Vec<&str> {
        sorted
            .watched
            .iter()
            .map(|watched| watched.listed.id.0.as_str())
            .collect()
    }

    fn remembered(watched: &[(&str, u64)], kept: &[(&str, u64)]) -> Memory {
        let dates =
            |dates: &[(&str, u64)]| dates.iter().map(|(id, at)| (id.to_string(), *at)).collect();
        Memory {
            watched: dates(watched),
            kept: dates(kept),
        }
    }

    #[test]
    fn to_watch_is_every_title_not_watched_in_its_order_one_in_progress_included() {
        let mut started = film("started", false, Some(T - DAY));
        started.resume = Some(Duration::from_secs(600));
        let entries = [
            movie("first", false),
            movie("seen", true),
            entry(Title::Film(started)),
            movie("last", false),
        ];
        let sorted = sort(&entries, Delay::SevenDays, &Memory::default(), at(T));
        assert_eq!(ids(&sorted.to_watch), ["first", "started", "last"]);
        assert_eq!(watched_ids(&sorted), ["seen"]);
    }

    #[test]
    fn watched_says_when_it_leaves_counted_from_when_bobine_first_saw_it_watched() {
        let entries = [movie("seen", true)];
        let first = sort(&entries, Delay::SevenDays, &Memory::default(), at(T));
        assert_eq!(first.memory, remembered(&[("seen", T)], &[]));
        assert_eq!(first.watched[0].leaves, Some(at(T + 7 * DAY)));
        let later = sort(&entries, Delay::SevenDays, &first.memory, at(T + 3 * DAY));
        assert_eq!(later.memory, first.memory);
        assert_eq!(later.watched[0].leaves, Some(at(T + 7 * DAY)));
        assert!(later.leaving.is_empty());
    }

    #[test]
    fn a_film_watched_years_ago_does_not_leave_the_moment_the_playlist_is_chosen() {
        let entries = [entry(Title::Film(film("old", true, Some(T - 3000 * DAY))))];
        let sorted = sort(&entries, Delay::OneDay, &Memory::default(), at(T));
        assert!(sorted.leaving.is_empty());
        assert_eq!(watched_ids(&sorted), ["old"]);
        assert_eq!(sorted.watched[0].leaves, Some(at(T + DAY)));
    }

    #[test]
    fn leaving_a_watched_title_leaves_on_its_day_itself() {
        let entries = [movie("seen", true), movie("unseen", false)];
        let memory = remembered(&[("seen", T)], &[]);
        let sorted = sort(&entries, Delay::SevenDays, &memory, at(T + 7 * DAY));
        assert_eq!(sorted.leaving, [ItemId("seen".into())]);
        let leaves: Vec<_> = sorted.watched.iter().map(|w| w.leaves).collect();
        assert_eq!(leaves, [Some(at(T + 7 * DAY))]);
        let sorted = sort(&entries, Delay::ThirtyDays, &memory, at(T + 31 * DAY));
        assert_eq!(sorted.leaving, [ItemId("seen".into())]);
    }

    #[test]
    fn leaving_nothing_leaves_the_day_before() {
        let entries = [movie("seen", true)];
        let memory = remembered(&[("seen", T)], &[]);
        for now in [T + 6 * DAY, T + 7 * DAY - 1] {
            let sorted = sort(&entries, Delay::SevenDays, &memory, at(now));
            assert!(sorted.leaving.is_empty(), "left at {now}");
        }
        let sorted = sort(&entries, Delay::OneDay, &memory, at(T + DAY - 1));
        assert!(sorted.leaving.is_empty());
    }

    #[test]
    fn leaving_nothing_leaves_with_a_clock_set_back() {
        let entries = [movie("seen", true)];
        let memory = remembered(&[("seen", T)], &[]);
        let sorted = sort(&entries, Delay::OneDay, &memory, at(T - 30 * DAY));
        assert!(sorted.leaving.is_empty());
        assert_eq!(sorted.memory, memory, "the first day seen stays");
        let sorted = sort(&entries, Delay::OneDay, &memory, UNIX_EPOCH);
        assert!(sorted.leaving.is_empty());
    }

    #[test]
    fn leaving_with_never_nothing_leaves() {
        let entries = [movie("seen", true)];
        let memory = remembered(&[("seen", T - 3000 * DAY)], &[]);
        let sorted = sort(&entries, Delay::Never, &memory, at(T));
        assert!(sorted.leaving.is_empty());
        assert_eq!(sorted.watched[0].leaves, None);
    }

    #[test]
    fn leaving_nothing_leaves_when_the_preferences_are_damaged() {
        let preferences: Preferences = [
            (PLAYLIST_KEY, "playlist-1"),
            (DELAY_KEY, "a fortnight"),
            (WATCHED_KEY, "{\"seen\": \"yesterday\""),
            (KEPT_KEY, "[1, 2]"),
        ]
        .into_iter()
        .map(|(key, text)| (key.to_string(), text.to_string()))
        .collect();
        let read = settings(&preferences);
        let choice = read.choice.clone().unwrap();
        assert_eq!(choice.playlist, ItemId("playlist-1".into()));
        assert_eq!(choice.delay, Delay::Never);
        assert_eq!(read.memory, Memory::default());
        let entries = [movie("seen", true)];
        let sorted = sort(&entries, choice.delay, &read.memory, at(T + 3000 * DAY));
        assert!(sorted.leaving.is_empty());
        // Damaged dates alone: the titles are seen watched anew, and leave later.
        let sorted = sort(&entries, Delay::OneDay, &read.memory, at(T));
        assert!(sorted.leaving.is_empty());
        assert_eq!(sorted.watched[0].leaves, Some(at(T + DAY)));
    }

    #[test]
    fn the_choice_is_the_playlist_and_the_delay_seven_days_by_default() {
        assert_eq!(settings(&Preferences::new()), Settings::default());
        let preferences: Preferences = [(PLAYLIST_KEY.to_string(), "playlist-1".to_string())]
            .into_iter()
            .collect();
        let choice = settings(&preferences).choice.unwrap();
        assert_eq!(choice.delay, Delay::SevenDays);
        for delay in Delay::ALL {
            assert_eq!(Delay::read(Some(delay.text())), delay);
        }
        let labels = Delay::ALL.map(Delay::label);
        assert_eq!(
            labels,
            ["After 1 day", "After 7 days", "After 30 days", "Never"]
        );
    }

    #[test]
    fn keep_puts_the_title_back_to_watch_until_it_is_played_again() {
        let memory = remembered(&[], &[("seen", T)]);
        // Watched before it was kept, or marked by hand keeping its older date.
        let entries = [entry(Title::Film(film("seen", true, Some(T - DAY))))];
        let sorted = sort(&entries, Delay::OneDay, &memory, at(T + 10 * DAY));
        assert_eq!(ids(&sorted.to_watch), ["seen"]);
        assert!(sorted.watched.is_empty() && sorted.leaving.is_empty());
        assert_eq!(sorted.memory, memory);
        // Played again after it was kept: watched again, from now.
        let entries = [entry(Title::Film(film("seen", true, Some(T + DAY))))];
        let sorted = sort(&entries, Delay::OneDay, &memory, at(T + 2 * DAY));
        assert_eq!(watched_ids(&sorted), ["seen"]);
        assert_eq!(sorted.memory, remembered(&[("seen", T + 2 * DAY)], &[]));
        assert!(sorted.leaving.is_empty());
    }

    #[test]
    fn a_series_is_one_title_its_episodes_grouped_with_how_many_are_left() {
        let entries = [
            entry(episode("e1", "series", true)),
            movie("film", false),
            entry(episode("e2", "series", false)),
            entry(episode("e3", "series", false)),
        ];
        let sorted = sort(&entries, Delay::SevenDays, &Memory::default(), at(T));
        assert_eq!(ids(&sorted.to_watch), ["series", "film"]);
        let series = &sorted.to_watch[0];
        assert_eq!((series.episodes, series.left), (3, 2));
        assert_eq!(series.title.id(), &ItemId("e2".into()), "the next to watch");
        assert_eq!(
            series.entries,
            ["e1", "e2", "e3"].map(|id| EntryId(id.into()))
        );
        assert_eq!(
            (sorted.to_watch[1].episodes, sorted.to_watch[1].left),
            (0, 0)
        );
    }

    #[test]
    fn a_series_is_watched_and_leaves_once_each_of_its_episodes_is() {
        let entries = [
            entry(episode("e1", "series", true)),
            entry(episode("e2", "series", true)),
        ];
        let sorted = sort(&entries, Delay::SevenDays, &Memory::default(), at(T));
        assert_eq!(watched_ids(&sorted), ["series"]);
        assert_eq!(sorted.watched[0].listed.left, 0);
        let sorted = sort(&entries, Delay::SevenDays, &sorted.memory, at(T + 7 * DAY));
        assert_eq!(sorted.leaving, [ItemId("series".into())]);
    }

    #[test]
    fn a_title_twice_in_the_playlist_is_one_title_and_leaves_whole() {
        let entries = [
            movie("twice", true),
            movie("other", false),
            movie("twice", true),
        ];
        let memory = remembered(&[("twice", T)], &[]);
        let sorted = sort(&entries, Delay::OneDay, &memory, at(T + DAY));
        assert_eq!(watched_ids(&sorted), ["twice"]);
        assert_eq!(sorted.watched[0].listed.entries, [EntryId("twice".into())]);
        assert_eq!(sorted.leaving, [ItemId("twice".into())]);
    }

    #[test]
    fn what_left_the_playlist_is_forgotten() {
        let memory = remembered(&[("gone", T)], &[("gone too", T)]);
        let sorted = sort(&[movie("here", false)], Delay::OneDay, &memory, at(T));
        assert_eq!(sorted.memory, Memory::default());
    }

    // The rules applied to a server: the in-memory one.

    const WATCHLIST: &str = "playlist-watchlist";
    /// The first title of the fake's watchlist, and its place in it. The fake's watchlist also
    /// holds an episode of `series-1` not watched, the one episode of `series-2` it holds,
    /// watched, and `film-0`, in progress.
    const FIRST: &str = "film-1";
    const FIRST_ENTRY: &str = "playlist-watchlist-entry-0";

    fn session() -> (FakeServer, Watchlist) {
        let fake = FakeServer::new(10, true);
        let watchlist = Watchlist::new(Arc::new(fake.clone()));
        (fake, watchlist)
    }

    fn chosen(fake: &FakeServer, delay: &str, watched: &[(&str, u64)]) {
        let mut state = fake.state.lock().unwrap();
        let watched: BTreeMap<String, u64> = watched
            .iter()
            .map(|(id, at)| (id.to_string(), *at))
            .collect();
        let preferences = [
            (PLAYLIST_KEY, WATCHLIST.to_string()),
            (DELAY_KEY, delay.to_string()),
            (WATCHED_KEY, serde_json::to_string(&watched).unwrap()),
        ];
        for (key, text) in preferences {
            state.preferences.insert(key.to_string(), text);
        }
    }

    fn watch(fake: &FakeServer, id: &str, last_played: u64) {
        let mut state = fake.state.lock().unwrap();
        let film = state.films.iter_mut().find(|f| f.id.0 == id).unwrap();
        film.watched = true;
        film.last_played = Some(at(last_played));
    }

    fn holds_first(fake: &FakeServer) -> bool {
        let state = fake.state.lock().unwrap();
        let watchlist = state.playlists.iter().find(|p| p.id.0 == WATCHLIST);
        watchlist
            .unwrap()
            .entries
            .iter()
            .any(|(_, item)| item.0 == FIRST)
    }

    fn removals(fake: &FakeServer) -> Vec<PlaylistCall> {
        let state = fake.state.lock().unwrap();
        let calls = state.record.playlist_calls.iter();
        calls
            .filter(|call| matches!(call, PlaylistCall::Remove(..)))
            .cloned()
            .collect()
    }

    fn preference(fake: &FakeServer, key: &str) -> Option<String> {
        fake.state.lock().unwrap().preferences.get(key).cloned()
    }

    #[test]
    fn the_choice_is_kept_in_bobines_preferences_on_the_server() {
        let (fake, watchlist) = session();
        let choice = Choice {
            playlist: ItemId(WATCHLIST.into()),
            delay: Delay::ThirtyDays,
        };
        watchlist.choose(Some(choice.clone())).unwrap();
        assert_eq!(preference(&fake, PLAYLIST_KEY).as_deref(), Some(WATCHLIST));
        assert_eq!(preference(&fake, DELAY_KEY).as_deref(), Some("30"));
        // Another device, or the next start, finds it there.
        let elsewhere = Watchlist::new(Arc::new(fake.clone()));
        assert_eq!(elsewhere.settings().unwrap().choice, Some(choice));
        watchlist.choose(None).unwrap();
        assert_eq!(preference(&fake, PLAYLIST_KEY), None);
        assert_eq!(preference(&fake, DELAY_KEY), None);
    }

    #[test]
    fn the_choice_is_read_once_per_session_and_again_when_the_watchlist_is_asked() {
        let (fake, watchlist) = session();
        chosen(&fake, "7", &[]);
        let reads = || fake.asked().iter().filter(|a| **a == "preferences").count();
        watchlist.settings().unwrap();
        watchlist.holds(&ItemId(FIRST.into())).unwrap();
        watchlist.settings().unwrap();
        assert_eq!(reads(), 1);
        watchlist.read(at(T)).unwrap();
        assert_eq!(reads(), 2);
        watchlist.read(at(T)).unwrap();
        assert_eq!(reads(), 3);
    }

    #[test]
    fn no_choice_changes_nothing_anywhere() {
        let (fake, watchlist) = session();
        watch(&fake, FIRST, T - 400 * DAY);
        assert_eq!(watchlist.read(at(T + 3000 * DAY)), Ok(None));
        assert_eq!(fake.asked(), ["preferences"]);
        assert_eq!(watchlist.holds(&ItemId(FIRST.into())), Ok(false));
        let first = ItemId(FIRST.into());
        assert_eq!(watchlist.keep(&first, at(T)), Err(ProviderError::NotFound));
        assert_eq!(
            watchlist.add(&first, true, at(T)),
            Err(ProviderError::NotFound)
        );
        assert_eq!(watchlist.remove(&first), Err(ProviderError::NotFound));
        assert!(fake.state.lock().unwrap().preferences.is_empty());
        assert!(fake.state.lock().unwrap().record.playlist_calls.is_empty());
    }

    #[test]
    fn the_watchlist_reads_its_playlist_sorted() {
        let (fake, watchlist) = session();
        chosen(&fake, "7", &[]);
        watch(&fake, FIRST, T - 400 * DAY);
        let shown = watchlist.read(at(T)).unwrap().unwrap();
        assert_eq!(ids(&shown.to_watch), ["series-1", "film-0"]);
        let watched: Vec<&str> = shown
            .watched
            .iter()
            .map(|w| w.listed.id.0.as_str())
            .collect();
        assert_eq!(watched, [FIRST, "series-2"]);
        assert_eq!(shown.watched[0].leaves, Some(at(T + 7 * DAY)));
        assert!(fake.asked().contains(&"playlist_titles"));
        assert!(!fake.asked().contains(&"playlist"), "no versions asked");
        // When it was first seen watched is kept beside the choice.
        let memory = settings(&fake.state.lock().unwrap().preferences).memory;
        assert_eq!(memory, remembered(&[(FIRST, T), ("series-2", T)], &[]));
    }

    #[test]
    fn leaving_takes_a_title_past_its_day_out_of_the_playlist_never_out_of_the_library() {
        let (fake, watchlist) = session();
        chosen(&fake, "7", &[(FIRST, T - 7 * DAY)]);
        watch(&fake, FIRST, T - 400 * DAY);
        let shown = watchlist.read(at(T)).unwrap().unwrap();
        assert_eq!(shown.watched.len(), 1, "series-2 stays, seen watched now");
        assert_eq!(
            removals(&fake),
            [PlaylistCall::Remove(
                ItemId(WATCHLIST.into()),
                EntryId(FIRST_ENTRY.into())
            )]
        );
        assert!(!holds_first(&fake));
        let state = fake.state.lock().unwrap();
        assert!(
            state.films.iter().any(|f| f.id.0 == FIRST),
            "still in the library"
        );
        assert!(
            state.record.watched.is_empty(),
            "its watched state untouched"
        );
        let memory = settings(&state.preferences).memory;
        assert_eq!(memory, remembered(&[("series-2", T)], &[]));
    }

    #[test]
    fn leaving_nothing_leaves_the_day_before_on_the_server() {
        let (fake, watchlist) = session();
        chosen(&fake, "7", &[(FIRST, T - 7 * DAY + 1)]);
        watch(&fake, FIRST, T - 400 * DAY);
        let shown = watchlist.read(at(T)).unwrap().unwrap();
        assert_eq!(shown.watched.len(), 2);
        assert!(removals(&fake).is_empty());
        assert!(holds_first(&fake));
    }

    #[test]
    fn leaving_nothing_leaves_when_the_preferences_cannot_be_read() {
        let (fake, watchlist) = session();
        chosen(&fake, "1", &[(FIRST, T - 3000 * DAY)]);
        watch(&fake, FIRST, T - 400 * DAY);
        fake.state.lock().unwrap().preferences_refusal =
            Some(ProviderError::Unreachable("timed out".into()));
        assert!(watchlist.read(at(T)).is_err());
        assert!(removals(&fake).is_empty());
        assert!(holds_first(&fake));
    }

    #[test]
    fn leaving_nothing_leaves_when_the_preferences_are_damaged_on_the_server() {
        let (fake, watchlist) = session();
        chosen(&fake, "1", &[]);
        watch(&fake, FIRST, T - 400 * DAY);
        fake.state
            .lock()
            .unwrap()
            .preferences
            .insert(WATCHED_KEY.into(), "{\"film-1\": 1".into());
        let shown = watchlist.read(at(T)).unwrap().unwrap();
        assert!(removals(&fake).is_empty());
        assert!(holds_first(&fake));
        let leaves: Vec<_> = shown.watched.iter().map(|w| w.leaves).collect();
        assert_eq!(leaves, [Some(at(T + DAY)), Some(at(T + DAY))]);
    }

    #[test]
    fn a_server_that_refuses_the_preferences_leaves_the_watchlist_off_and_says_why() {
        let (fake, watchlist) = session();
        fake.state.lock().unwrap().preferences_refusal = Some(ProviderError::Forbidden);
        assert_eq!(
            watchlist.read(at(T)).map_err(|error| off(&error)),
            Err("The watchlist is off: the server refused access to this.".into())
        );
        assert_eq!(fake.asked(), ["preferences"]);
    }

    #[test]
    fn a_playlist_the_user_may_not_change_loses_nothing_and_says_nothing() {
        let (fake, watchlist) = session();
        chosen(&fake, "1", &[(FIRST, T - 30 * DAY)]);
        watch(&fake, FIRST, T - 400 * DAY);
        fake.state.lock().unwrap().refused_entries = vec![EntryId(FIRST_ENTRY.into())];
        let shown = watchlist.read(at(T)).unwrap().unwrap();
        let watched: Vec<&str> = shown
            .watched
            .iter()
            .map(|w| w.listed.id.0.as_str())
            .collect();
        assert_eq!(watched, [FIRST, "series-2"]);
        assert!(holds_first(&fake));
    }

    #[test]
    fn the_playlist_gone_leaves_no_watchlist_and_drops_the_choice() {
        for gone in [false, true] {
            let (fake, watchlist) = session();
            chosen(&fake, "7", &[(FIRST, T)]);
            let mut state = fake.state.lock().unwrap();
            if gone {
                state.playlists.retain(|p| p.id.0 != WATCHLIST);
            } else {
                // Shared, then no longer.
                state.unreadable_playlists = vec![ItemId(WATCHLIST.into())];
            }
            drop(state);
            assert_eq!(watchlist.read(at(T)), Ok(None));
            assert_eq!(
                settings(&fake.state.lock().unwrap().preferences),
                Settings::default()
            );
            assert_eq!(watchlist.settings().unwrap().choice, None);
        }
    }

    #[test]
    fn keep_is_remembered_and_the_title_goes_back_to_watch() {
        let (fake, watchlist) = session();
        chosen(&fake, "1", &[(FIRST, T - 30 * DAY)]);
        watch(&fake, FIRST, T - 400 * DAY);
        watchlist.keep(&ItemId(FIRST.into()), at(T)).unwrap();
        let memory = settings(&fake.state.lock().unwrap().preferences).memory;
        assert_eq!(memory, remembered(&[], &[(FIRST, T)]));
        let shown = watchlist.read(at(T + 3000 * DAY)).unwrap().unwrap();
        assert!(ids(&shown.to_watch).contains(&FIRST));
        assert!(removals(&fake).is_empty());
    }

    #[test]
    fn adding_a_title_already_watched_from_bobine_puts_it_to_watch() {
        let (fake, watchlist) = session();
        chosen(&fake, "1", &[]);
        watch(&fake, "film-3", T - 400 * DAY);
        assert_eq!(watchlist.add(&ItemId("film-3".into()), true, at(T)), Ok(1));
        watchlist
            .add(&ItemId("film-4".into()), false, at(T))
            .unwrap();
        let memory = settings(&fake.state.lock().unwrap().preferences).memory;
        assert_eq!(memory, remembered(&[], &[("film-3", T)]));
        let shown = watchlist.read(at(T + 3000 * DAY)).unwrap().unwrap();
        let to_watch = ids(&shown.to_watch);
        assert!(to_watch.contains(&"film-3") && to_watch.contains(&"film-4"));
        assert!(removals(&fake).is_empty());
    }

    #[test]
    fn adding_or_taking_out_a_series_is_all_of_its_episodes() {
        let (fake, watchlist) = session();
        chosen(&fake, "7", &[]);
        let series = ItemId("series-1".into());
        assert_eq!(watchlist.add(&series, false, at(T)), Ok(6));
        assert!(watchlist.holds(&series).unwrap());
        watchlist.remove(&series).unwrap();
        assert!(!watchlist.holds(&series).unwrap());
        // The one already there and the six put in: seven places, each taken out.
        assert_eq!(removals(&fake).len(), 7);
        assert!(holds_first(&fake));
    }

    /// Another title of the fake's watchlist: `film-0`, watched.
    const OTHER: &str = "film-0";

    #[test]
    fn two_devices_keeping_each_a_title_both_stay_to_watch() {
        let (fake, phone) = session();
        chosen(&fake, "7", &[(FIRST, T - 8 * DAY), (OTHER, T - 8 * DAY)]);
        watch(&fake, FIRST, T - 400 * DAY);
        watch(&fake, OTHER, T - 400 * DAY);
        phone.settings().unwrap();
        let desktop = Watchlist::new(Arc::new(fake.clone()));
        desktop.keep(&ItemId(FIRST.into()), at(T)).unwrap();
        phone.keep(&ItemId(OTHER.into()), at(T)).unwrap();
        let shown = phone.read(at(T + DAY)).unwrap().unwrap();
        let to_watch = ids(&shown.to_watch);
        assert!(
            to_watch.contains(&FIRST) && to_watch.contains(&OTHER),
            "{to_watch:?}"
        );
        assert!(removals(&fake).is_empty());
    }

    #[test]
    fn choosing_another_delay_keeps_what_another_device_kept() {
        let (fake, phone) = session();
        chosen(&fake, "7", &[(FIRST, T - 8 * DAY)]);
        watch(&fake, FIRST, T - 400 * DAY);
        phone.settings().unwrap();
        let desktop = Watchlist::new(Arc::new(fake.clone()));
        desktop.keep(&ItemId(FIRST.into()), at(T)).unwrap();
        let choice = Choice {
            playlist: ItemId(WATCHLIST.into()),
            delay: Delay::OneDay,
        };
        phone.choose(Some(choice)).unwrap();
        phone.keep(&ItemId(OTHER.into()), at(T)).unwrap();
        let memory = settings(&fake.state.lock().unwrap().preferences).memory;
        assert_eq!(memory.kept.get(FIRST), Some(&T));
        let shown = phone.read(at(T + DAY)).unwrap().unwrap();
        assert!(ids(&shown.to_watch).contains(&FIRST));
        assert!(removals(&fake).is_empty());
    }

    #[test]
    fn keep_or_choose_whose_read_fails_writes_nothing() {
        let (fake, watchlist) = session();
        chosen(&fake, "7", &[]);
        watchlist.settings().unwrap();
        let refusal = ProviderError::Unreachable("timed out".into());
        fake.state.lock().unwrap().preferences_refusal = Some(refusal.clone());
        let first = ItemId(FIRST.into());
        assert_eq!(watchlist.keep(&first, at(T)), Err(refusal.clone()));
        let choice = Choice {
            playlist: ItemId(WATCHLIST.into()),
            delay: Delay::OneDay,
        };
        assert_eq!(watchlist.choose(Some(choice)), Err(refusal.clone()));
        assert_eq!(watchlist.add(&first, true, at(T)), Err(refusal));
        let state = fake.state.lock().unwrap();
        assert!(state.record.preference_writes.is_empty());
        assert!(state.record.playlist_calls.is_empty());
    }

    #[test]
    fn the_dates_are_taken_on_the_servers_clock() {
        let (fake, watchlist) = session();
        chosen(&fake, "7", &[]);
        fake.state.lock().unwrap().clock_offset = Some(ClockOffset(3600));
        watchlist.keep(&ItemId(FIRST.into()), at(T)).unwrap();
        let memory = settings(&fake.state.lock().unwrap().preferences).memory;
        assert_eq!(memory.kept.get(FIRST), Some(&(T + 3600)));
    }
}
