//! The episodes to come of a series, with their days (#354): what its page shows of them, asked
//! apart from the page, whose failure is silent. Jellyfin first, when its library holds the
//! episodes not aired yet as entries without a file (a metadata plugin makes them); Seerr when
//! Jellyfin knows none. The rules ([`cut`]) are pure, with the viewer's day given.

use crate::provider::{ItemId, MediaServer};
use crate::requests::RequestServer;

/// A day of the calendar, with no hour: neither source is trusted for one.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub struct Day {
    pub year: i32,
    pub month: u32,
    pub day: u32,
}

impl Day {
    /// The viewer's day, on the local clock.
    pub fn today() -> Day {
        Day {
            year: 1970,
            month: 1,
            day: 1,
        }
    }

    /// The day a date starts with: `2027-01-14` of Seerr's `2027-01-14` and of Jellyfin's
    /// `2027-01-14T00:00:00.0000000Z`. What follows the day is not read.
    pub fn parse(_text: &str) -> Option<Day> {
        None
    }

    /// How many days it is after 1 January 1970.
    pub fn number(self) -> i64 {
        0
    }

    /// Its day of the week, from 0 for Monday to 6 for Sunday.
    pub fn weekday(self) -> usize {
        0
    }
}

/// An episode a source dates, as it gives it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Dated {
    pub season: Option<u32>,
    pub number: Option<u32>,
    pub title: Option<String>,
    pub day: Option<Day>,
    /// The library holds its file.
    pub held: bool,
}

/// An episode to come, as a series' page lists it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Upcoming {
    pub season: u32,
    pub number: u32,
    /// None when the source does not know it yet.
    pub title: Option<String>,
    pub day: Day,
}

/// The episodes to come among those a source dates, in order: none the library holds (by its
/// season and number, whatever its date), none without a day or before `today`, no special; the
/// rest of the season under way and the first episode of the next one, at most.
pub fn cut(_dated: Vec<Dated>, _today: Day) -> Vec<Upcoming> {
    Vec::new()
}

/// The episodes to come of `series`: Jellyfin's, else, when Jellyfin knows none, those of
/// `seerr` (none when it is not set up), found by the series' TMDb id. Nothing when neither knows
/// any, or when they fail: never an error.
pub fn upcoming(
    _server: &dyn MediaServer,
    _seerr: Option<&dyn RequestServer>,
    _series: &ItemId,
    _today: Day,
) -> Vec<Upcoming> {
    Vec::new()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::jellyfin::JellyfinConnector;
    use crate::jellyfin::fake::{
        self as jellyfin, EPISODE, FakeServer, PASSWORD, SEASON, SERIES, UNAIRED, USER,
    };
    use crate::provider::{Connector, MemoryStore, Token};
    use crate::seerr::SeerrClient;
    use crate::seerr::fake::{FakeSeerr, KEY, NORTHERN_LINE, VIEWER_JELLYFIN_ID};
    use serde_json::{Value, json};
    use std::sync::Arc;
    use tempfile::TempDir;

    /// The viewer's day in these tests: Thursday 14 January 2027.
    const TODAY: Day = day(2027, 1, 14);

    const fn day(year: i32, month: u32, day: u32) -> Day {
        Day { year, month, day }
    }

    /// The fake Jellyfin server, signed in, and the fake Seerr server, Northern Line being the
    /// series' TMDb id there.
    struct Servers {
        jellyfin: FakeServer,
        seerr: FakeSeerr,
        _dir: TempDir,
        session: Arc<dyn MediaServer>,
    }

    impl Servers {
        fn new() -> Servers {
            let jellyfin = FakeServer::start();
            let dir = tempfile::tempdir().unwrap();
            let store = Arc::new(MemoryStore::default());
            let connector = JellyfinConnector::open(dir.path().join("jellyfin.toml"), store);
            let session = connector
                .unwrap()
                .login(&jellyfin.url, USER, PASSWORD)
                .unwrap();
            Servers {
                jellyfin,
                seerr: FakeSeerr::start(),
                _dir: dir,
                session,
            }
        }

        fn client(&self) -> SeerrClient {
            SeerrClient::new(&self.seerr.url, Token::new(KEY.into()), VIEWER_JELLYFIN_ID).unwrap()
        }

        /// What `/Shows/Upcoming` lists for the series.
        fn jellyfin_dates(&self, entries: Vec<Value>) {
            self.jellyfin.state.lock().unwrap().upcoming = entries;
        }

        /// What Seerr says of Northern Line: the next episode to air and the seasons' episodes.
        fn seerr_dates(&self, next: Option<Value>, seasons: Vec<(u64, Vec<Value>)>) {
            let mut state = self.seerr.state.lock().unwrap();
            state.next_to_air = next;
            state.season_episodes = seasons;
        }

        fn upcoming(&self, seerr: Option<&dyn RequestServer>) -> Vec<Upcoming> {
            upcoming(self.session.as_ref(), seerr, &ItemId(SERIES.into()), TODAY)
        }

        /// The upcoming episodes with Seerr set up.
        fn with_seerr(&self) -> Vec<Upcoming> {
            let client = self.client();
            self.upcoming(Some(&client))
        }

        fn seerr_asked(&self) -> Vec<String> {
            (self.seerr.seen().into_iter())
                .filter(|seen| seen.path.starts_with("/api/v1/tv/"))
                .map(|seen| seen.path)
                .collect()
        }
    }

    /// An entry of `/Shows/Upcoming`: an episode without a file unless `held`.
    fn listed(season: u32, number: u32, name: &str, date: Option<&str>, held: bool) -> Value {
        let mut entry = json!({
            "Id": format!("e00000000000000000000000000{season:02}{number:03}"),
            "Name": name,
            "Type": "Episode",
            "IndexNumber": number,
            "ParentIndexNumber": season,
            "SeriesId": SERIES,
            "SeriesName": "Tidewater",
            "LocationType": if held { "FileSystem" } else { "Virtual" },
        });
        if let Some(date) = date {
            entry["PremiereDate"] = json!(date);
        }
        entry
    }

    fn unaired(season: u32, number: u32, name: &str, date: &str) -> Value {
        listed(season, number, name, Some(date), false)
    }

    /// An episode as Seerr lists it, TMDb's.
    fn aired(season: u32, number: u32, name: &str, date: Option<&str>) -> Value {
        json!({
            "id": 7000 + season * 100 + number,
            "name": name,
            "airDate": date,
            "episodeNumber": number,
            "seasonNumber": season,
            "overview": "",
        })
    }

    fn to_come(season: u32, number: u32, title: Option<&str>, day: Day) -> Upcoming {
        Upcoming {
            season,
            number,
            title: title.map(Into::into),
            day,
        }
    }

    #[test]
    fn jellyfin_s_episodes_not_aired_yet_come_with_their_days_in_order() {
        let servers = Servers::new();
        servers.jellyfin_dates(vec![
            unaired(2, 4, "Neap Tide", "2027-01-21T00:00:00.0000000Z"),
            unaired(2, 3, "Spring Tide", "2027-01-15T00:00:00.0000000Z"),
        ]);
        assert_eq!(
            servers.upcoming(None),
            [
                to_come(2, 3, Some("Spring Tide"), day(2027, 1, 15)),
                to_come(2, 4, Some("Neap Tide"), day(2027, 1, 21)),
            ]
        );
        let asked = servers.jellyfin.last("GET", "/Shows/Upcoming");
        assert_eq!(asked.param("parentId"), Some(SERIES));
        assert_eq!(asked.param("userId"), Some(jellyfin::USER_ID));
    }

    #[test]
    fn dates_are_days_not_hours_and_today_is_the_viewer_s_own_day() {
        let servers = Servers::new();
        servers.jellyfin_dates(vec![
            // Late in the day by the server's clock, still the 14th: today.
            unaired(2, 3, "Spring Tide", "2027-01-14T23:30:00.0000000Z"),
            // Yesterday: no longer to come.
            unaired(2, 2, "Bell Tower", "2027-01-13T00:00:00.0000000Z"),
        ]);
        assert_eq!(
            servers.upcoming(None),
            [to_come(2, 3, Some("Spring Tide"), TODAY)]
        );
        let tomorrow = Dated {
            season: Some(2),
            number: Some(3),
            title: None,
            day: Some(day(2027, 1, 15)),
            held: false,
        };
        assert_eq!(
            cut(vec![tomorrow.clone()], day(2027, 1, 15)),
            [to_come(2, 3, None, day(2027, 1, 15))],
            "the day given is the viewer's: past their midnight, tomorrow is today"
        );
        assert_eq!(cut(vec![tomorrow], day(2027, 1, 16)), []);
    }

    #[test]
    fn an_episode_already_on_the_server_is_never_to_come_whatever_its_date() {
        let servers = Servers::new();
        servers.jellyfin_dates(vec![
            listed(
                2,
                3,
                "Spring Tide",
                Some("2027-01-15T00:00:00.0000000Z"),
                true,
            ),
            // The entry without a file the plugin has not taken away yet.
            unaired(2, 3, "Spring Tide", "2027-01-15T00:00:00.0000000Z"),
            unaired(2, 4, "Neap Tide", "2027-01-21T00:00:00.0000000Z"),
        ]);
        assert_eq!(
            servers.upcoming(None),
            [to_come(2, 4, Some("Neap Tide"), day(2027, 1, 21))]
        );
        // Seerr dates the second episode of season 2, which the library holds already.
        let servers = Servers::new();
        servers.seerr_dates(
            Some(aired(2, 2, "Bell Tower", Some("2027-01-15"))),
            vec![(
                2,
                vec![
                    aired(2, 1, "Low Water", Some("2027-01-08")),
                    aired(2, 2, "Bell Tower", Some("2027-01-15")),
                    aired(2, 3, "Spring Tide", Some("2027-01-22")),
                ],
            )],
        );
        assert_eq!(
            servers.with_seerr(),
            [to_come(2, 3, Some("Spring Tide"), day(2027, 1, 22))]
        );
    }

    #[test]
    fn an_episode_with_no_date_is_left_out() {
        let servers = Servers::new();
        servers.jellyfin_dates(vec![
            listed(2, 3, "Spring Tide", None, false),
            listed(2, 4, "Neap Tide", Some("soon"), false),
            unaired(2, 5, "Slack Water", "2027-01-28T00:00:00.0000000Z"),
        ]);
        assert_eq!(
            servers.upcoming(None),
            [to_come(2, 5, Some("Slack Water"), day(2027, 1, 28))]
        );
        let servers = Servers::new();
        servers.seerr_dates(
            Some(aired(2, 3, "Spring Tide", Some("2027-01-22"))),
            vec![(
                2,
                vec![
                    aired(2, 3, "Spring Tide", Some("2027-01-22")),
                    aired(2, 4, "Neap Tide", None),
                ],
            )],
        );
        assert_eq!(
            servers.with_seerr(),
            [to_come(2, 3, Some("Spring Tide"), day(2027, 1, 22))]
        );
    }

    #[test]
    fn at_most_the_rest_of_the_season_under_way_and_the_first_episode_of_the_next_one() {
        let servers = Servers::new();
        servers.jellyfin_dates(vec![
            unaired(0, 1, "Behind the Tide", "2027-01-16T00:00:00.0000000Z"),
            unaired(2, 3, "Spring Tide", "2027-01-15T00:00:00.0000000Z"),
            unaired(2, 4, "Neap Tide", "2027-01-22T00:00:00.0000000Z"),
            unaired(3, 1, "Slack Water", "2027-09-02T00:00:00.0000000Z"),
            unaired(3, 2, "High Water", "2027-09-09T00:00:00.0000000Z"),
            unaired(4, 1, "Low Water", "2028-09-07T00:00:00.0000000Z"),
        ]);
        assert_eq!(
            servers.upcoming(None),
            [
                to_come(2, 3, Some("Spring Tide"), day(2027, 1, 15)),
                to_come(2, 4, Some("Neap Tide"), day(2027, 1, 22)),
                to_come(3, 1, Some("Slack Water"), day(2027, 9, 2)),
            ]
        );
    }

    #[test]
    fn seerr_gives_the_rest_of_the_season_under_way_and_the_first_episode_of_the_next_one() {
        let servers = Servers::new();
        servers.seerr_dates(
            Some(aired(2, 3, "Spring Tide", Some("2027-01-22"))),
            vec![
                (
                    2,
                    vec![
                        aired(2, 1, "Low Water", Some("2027-01-08")),
                        aired(2, 2, "Bell Tower", Some("2027-01-15")),
                        aired(2, 3, "Spring Tide", Some("2027-01-22")),
                        aired(2, 4, "Neap Tide", Some("2027-01-29")),
                    ],
                ),
                (
                    3,
                    vec![
                        aired(3, 1, "Slack Water", Some("2027-09-02")),
                        aired(3, 2, "High Water", Some("2027-09-09")),
                    ],
                ),
            ],
        );
        assert_eq!(
            servers.with_seerr(),
            [
                to_come(2, 3, Some("Spring Tide"), day(2027, 1, 22)),
                to_come(2, 4, Some("Neap Tide"), day(2027, 1, 29)),
                to_come(3, 1, Some("Slack Water"), day(2027, 9, 2)),
            ]
        );
        let path = format!("/api/v1/tv/{NORTHERN_LINE}");
        assert_eq!(
            servers.seerr_asked(),
            [
                path.clone(),
                format!("{path}/season/2"),
                format!("{path}/season/3")
            ]
        );
    }

    #[test]
    fn jellyfin_first_then_seerr_when_jellyfin_knows_none() {
        let servers = Servers::new();
        servers.jellyfin_dates(vec![unaired(
            2,
            3,
            "Spring Tide",
            "2027-01-15T00:00:00.0000000Z",
        )]);
        servers.seerr_dates(
            Some(aired(2, 3, "Printemps", Some("2027-01-16"))),
            vec![(2, vec![aired(2, 3, "Printemps", Some("2027-01-16"))])],
        );
        assert_eq!(
            servers.with_seerr(),
            [to_come(2, 3, Some("Spring Tide"), day(2027, 1, 15))]
        );
        assert_eq!(
            servers.seerr_asked(),
            Vec::<String>::new(),
            "Seerr not asked"
        );
        // What Jellyfin dates is all held, or past: none to come there.
        servers.jellyfin_dates(vec![listed(
            2,
            2,
            "Bell Tower",
            Some("2027-01-14T00:00:00.0000000Z"),
            true,
        )]);
        assert_eq!(
            servers.with_seerr(),
            [to_come(2, 3, Some("Printemps"), day(2027, 1, 16))]
        );
    }

    #[test]
    fn neither_source_knowing_any_is_nothing_and_no_error() {
        let servers = Servers::new();
        assert_eq!(servers.with_seerr(), []);
        assert_eq!(
            servers.seerr_asked(),
            [format!("/api/v1/tv/{NORTHERN_LINE}")],
            "nothing to air: no season read"
        );
    }

    #[test]
    fn seerr_not_set_up_is_nothing() {
        let servers = Servers::new();
        servers.seerr_dates(
            Some(aired(2, 3, "Spring Tide", Some("2027-01-22"))),
            vec![(2, vec![aired(2, 3, "Spring Tide", Some("2027-01-22"))])],
        );
        assert_eq!(servers.upcoming(None), []);
        assert_eq!(servers.seerr_asked(), Vec::<String>::new());
    }

    #[test]
    fn seerr_refusing_is_nothing_and_no_error() {
        let servers = Servers::new();
        servers.seerr_dates(
            Some(aired(2, 3, "Spring Tide", Some("2027-01-22"))),
            vec![(2, vec![aired(2, 3, "Spring Tide", Some("2027-01-22"))])],
        );
        let path = format!("/api/v1/tv/{NORTHERN_LINE}/season/2");
        servers.seerr.state.lock().unwrap().failing_paths.push(path);
        assert_eq!(servers.with_seerr(), []);
        let wrong = SeerrClient::new(&servers.seerr.url, Token::new("wrong".into()), "x").unwrap();
        assert_eq!(servers.upcoming(Some(&wrong)), []);
    }

    #[test]
    fn a_series_with_no_tmdb_id_asks_seerr_nothing() {
        let servers = Servers::new();
        servers.jellyfin.state.lock().unwrap().no_tmdb = true;
        servers.seerr_dates(
            Some(aired(2, 3, "Spring Tide", Some("2027-01-22"))),
            vec![(2, vec![aired(2, 3, "Spring Tide", Some("2027-01-22"))])],
        );
        assert_eq!(servers.with_seerr(), []);
        assert_eq!(servers.seerr_asked(), Vec::<String>::new());
    }

    #[test]
    fn the_series_page_never_waits_for_this_its_failure_is_silent() {
        let servers = Servers::new();
        servers
            .jellyfin
            .state
            .lock()
            .unwrap()
            .broken
            .push(("/Shows/Upcoming".into(), 500));
        assert_eq!(servers.upcoming(None), []);
        // Jellyfin failing, Seerr still tells.
        servers.seerr_dates(
            Some(aired(2, 3, "Spring Tide", Some("2027-01-22"))),
            vec![(2, vec![aired(2, 3, "Spring Tide", Some("2027-01-22"))])],
        );
        assert_eq!(
            servers.with_seerr(),
            [to_come(2, 3, Some("Spring Tide"), day(2027, 1, 22))]
        );
        // And what the library holds cannot be read: nothing rather than an episode held.
        servers
            .jellyfin
            .state
            .lock()
            .unwrap()
            .broken
            .push((format!("/Shows/{SERIES}/Episodes"), 500));
        assert_eq!(servers.with_seerr(), []);
    }

    #[test]
    fn unaired_episodes_never_enter_the_episodes_next_up_the_counts_nor_the_downloads() {
        let servers = Servers::new();
        servers.jellyfin.state.lock().unwrap().unaired = true;
        let session = servers.session.as_ref();
        let series = ItemId(SERIES.into());
        let ids = |episodes: Vec<crate::provider::Episode>| -> Vec<String> {
            episodes.into_iter().map(|e| e.item.id.0).collect()
        };
        // The list of episodes, which "Mark all watched" and the downloads of a season read.
        let season = session.episodes(&series, &ItemId(SEASON.into())).unwrap();
        assert!(season.iter().all(|e| e.item.id.0 != UNAIRED));
        assert_eq!(season.len(), 2);
        assert_eq!(
            session.next_up(&series).unwrap().map(|e| e.item.id.0),
            Some(EPISODE.into())
        );
        assert!(!ids(session.next_episodes(20).unwrap()).contains(&UNAIRED.to_string()));
        let left: Vec<u32> = (session.seasons(&series).unwrap().iter())
            .map(|s| s.unwatched)
            .collect();
        assert_eq!(left, [0, 7], "the counts of episodes left");
        let asked = servers
            .jellyfin
            .last("GET", &format!("/Shows/{SERIES}/Episodes"));
        assert_eq!(asked.param("isMissing"), Some("false"));
    }

    #[test]
    fn a_day_is_read_from_either_source_s_date() {
        assert_eq!(Day::parse("2027-01-14"), Some(TODAY));
        assert_eq!(Day::parse("2027-01-14T23:59:59.9999999Z"), Some(TODAY));
        assert_eq!(Day::parse("2027-1-14"), None);
        assert_eq!(Day::parse("2027-13-01"), None);
        assert_eq!(Day::parse("2027-01-32"), None);
        assert_eq!(Day::parse(""), None);
    }

    #[test]
    fn a_day_knows_its_number_and_its_weekday() {
        assert_eq!(day(1970, 1, 1).number(), 0);
        assert_eq!(day(2000, 3, 1).number(), 11_017);
        assert_eq!(day(2027, 1, 14).number() - day(2026, 12, 31).number(), 14);
        assert_eq!(day(2028, 3, 1).number() - day(2028, 2, 28).number(), 2);
        // Thursday, Sunday, Monday.
        assert_eq!(day(1970, 1, 1).weekday(), 3);
        assert_eq!(day(2027, 1, 17).weekday(), 6);
        assert_eq!(day(2027, 1, 18).weekday(), 0);
    }
}
