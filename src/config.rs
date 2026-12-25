//! Where Bobine keeps the account file (device id, server address, user name: nothing secret),
//! and the viewer's settings beside it.

use std::collections::BTreeMap;
use std::ffi::OsString;
use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};

pub use bobine_core::episodes::EpisodesSeen;

use crate::home_layout::HomeLayout;
use crate::library_tools::Sort;

/// `$XDG_CONFIG_HOME/bobine/account.toml`, else `~/.config/bobine/account.toml`. A relative
/// `XDG_CONFIG_HOME` is ignored, as the XDG specification says.
pub fn account_path(xdg_config_home: Option<OsString>, home: Option<OsString>) -> Option<PathBuf> {
    let config = xdg_config_home
        .map(PathBuf::from)
        .filter(|path| path.is_absolute())
        .or_else(|| home.map(|home| PathBuf::from(home).join(".config")))?;
    Some(config.join("bobine").join("account.toml"))
}

/// `settings.toml`, beside the account file.
pub fn settings_path(xdg_config_home: Option<OsString>, home: Option<OsString>) -> Option<PathBuf> {
    Some(account_path(xdg_config_home, home)?.with_file_name("settings.toml"))
}

/// `$XDG_DATA_HOME/bobine/downloads`, else `~/.local/share/bobine/downloads`: data, not cache,
/// which the system may clear. A relative `XDG_DATA_HOME` is ignored, as the XDG specification
/// says.
#[cfg_attr(not(test), allow(dead_code))]
pub fn downloads_path(xdg_data_home: Option<OsString>, home: Option<OsString>) -> Option<PathBuf> {
    let data = xdg_data_home
        .map(PathBuf::from)
        .filter(|path| path.is_absolute())
        .or_else(|| home.map(|home| PathBuf::from(home).join(".local/share")))?;
    Some(data.join("bobine").join("downloads"))
}

/// What the viewer chose, kept between two starts. A setting the file lacks keeps its default.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default)]
pub struct Settings {
    /// "Black out other screens": the other monitors turn black while a film plays fullscreen.
    pub black_out_other_monitors: bool,
    /// What the player asks of the server for a film that is converted: the file as it is, or
    /// a cap on the bitrate. The player's quality menu reads it; nothing does yet.
    pub default_quality: Quality,
    /// Where the request server (Seerr) answers. Its API key is in the keyring, never here.
    pub seerr_address: Option<String>,
    /// The desktop is told when a series the viewer follows gains an episode.
    pub notify_new_episodes: bool,
    /// For each account (`<server id>/<user id>`), what the last check of new episodes saw. Not
    /// `episodes_seen`, which held a plain number before and would make the whole file unread.
    /// Last: a table goes after the plain values.
    pub new_episodes_seen: BTreeMap<String, EpisodesSeen>,
    /// For each account (`<server id>/<user id>`), the Home's rows as the viewer chose them
    /// (#375); an account that never chose has none. A table too.
    #[serde(deserialize_with = "readable_layouts")]
    pub home_layouts: BTreeMap<String, HomeLayout>,
    /// For each account (`<server id>/<user id>`), each library's sort by the library's id
    /// (#398); a library never sorted, or put back to the default, has none. A table too.
    #[serde(serialize_with = "sort_words", deserialize_with = "readable_sorts")]
    pub library_sorts: BTreeMap<String, BTreeMap<String, Sort>>,
}

/// The Home layouts the file holds, each account's read alone: one that cannot be read is left
/// out, and the rest of the file still counts.
fn readable_layouts<'de, D: serde::Deserializer<'de>>(
    deserializer: D,
) -> Result<BTreeMap<String, HomeLayout>, D::Error> {
    let toml::Value::Table(table) = toml::Value::deserialize(deserializer)? else {
        return Ok(BTreeMap::new());
    };
    Ok(table
        .into_iter()
        .filter_map(|(account, layout)| Some((account, HomeLayout::deserialize(layout).ok()?)))
        .collect())
}

/// The word a sort is kept by: its own, not the label the viewer reads, which may change.
fn sort_word(sort: Sort) -> &'static str {
    match sort {
        Sort::Added => "added",
        Sort::Title => "title",
        Sort::Year => "year",
        Sort::Rating => "rating",
    }
}

fn sort_words<S: serde::Serializer>(
    sorts: &BTreeMap<String, BTreeMap<String, Sort>>,
    serializer: S,
) -> Result<S::Ok, S::Error> {
    let words: BTreeMap<&str, BTreeMap<&str, &str>> = sorts
        .iter()
        .map(|(account, libraries)| {
            let libraries = (libraries.iter())
                .map(|(library, sort)| (library.as_str(), sort_word(*sort)))
                .collect();
            (account.as_str(), libraries)
        })
        .collect();
    words.serialize(serializer)
}

/// The sorts the file holds, each library's read alone: one that cannot be read is left out,
/// and the rest of the file still counts.
fn readable_sorts<'de, D: serde::Deserializer<'de>>(
    deserializer: D,
) -> Result<BTreeMap<String, BTreeMap<String, Sort>>, D::Error> {
    let toml::Value::Table(accounts) = toml::Value::deserialize(deserializer)? else {
        return Ok(BTreeMap::new());
    };
    Ok(accounts
        .into_iter()
        .filter_map(|(account, libraries)| {
            let toml::Value::Table(libraries) = libraries else {
                return None;
            };
            let sorts = (libraries.into_iter())
                .filter_map(|(library, word)| {
                    let sort = (Sort::ALL.into_iter())
                        .find(|sort| word.as_str() == Some(sort_word(*sort)))?;
                    Some((library, sort))
                })
                .collect();
            Some((account, sorts))
        })
        .collect())
}

impl Default for Settings {
    fn default() -> Self {
        Self {
            black_out_other_monitors: false,
            default_quality: Quality::default(),
            seerr_address: None,
            notify_new_episodes: true,
            new_episodes_seen: BTreeMap::new(),
            home_layouts: BTreeMap::new(),
            library_sorts: BTreeMap::new(),
        }
    }
}

/// How much of the picture the viewer wants when the server converts a film.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize)]
#[serde(into = "String")]
pub enum Quality {
    /// The file as it is, whatever its bitrate.
    #[default]
    Original,
    /// At most this many megabits a second.
    Cap(u32),
}

impl Quality {
    /// What the settings offer, the original first, then the caps from the highest down.
    pub const CHOICES: [Quality; 6] = [
        Quality::Original,
        Quality::Cap(40),
        Quality::Cap(20),
        Quality::Cap(10),
        Quality::Cap(4),
        Quality::Cap(2),
    ];

    /// The same choice, as the player's quality menu holds it (bits a second).
    pub fn for_player(self) -> crate::player::settings::Quality {
        use crate::player::settings::Quality as Player;
        match self {
            Quality::Original => Player::Original,
            Quality::Cap(mbps) => Player::Cap(u64::from(mbps) * 1_000_000),
        }
    }

    pub fn label(self) -> String {
        match self {
            Quality::Original => "Original".to_string(),
            Quality::Cap(mbps) => format!("{mbps} Mbps"),
        }
    }
}

impl From<Quality> for String {
    fn from(quality: Quality) -> String {
        match quality {
            Quality::Original => "original".to_string(),
            Quality::Cap(mbps) => format!("{mbps}mbps"),
        }
    }
}

/// A value the file holds that is not a quality, a number as much as an unknown word, is the
/// original: the rest of the file still counts.
impl<'de> Deserialize<'de> for Quality {
    fn deserialize<D: serde::Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
        Ok(match toml::Value::deserialize(deserializer)? {
            toml::Value::String(text) => Quality::from(text),
            _ => Quality::Original,
        })
    }
}

impl From<String> for Quality {
    fn from(text: String) -> Quality {
        text.strip_suffix("mbps")
            .and_then(|mbps| mbps.parse().ok())
            .filter(|mbps| *mbps > 0)
            .map_or(Quality::Original, Quality::Cap)
    }
}

impl Settings {
    /// The settings kept at `path`; the defaults when there are none, or none that can be read.
    pub fn read(path: &Path) -> Settings {
        let text = std::fs::read_to_string(path).unwrap_or_default();
        toml::from_str(&text).unwrap_or_default()
    }

    /// Writes the whole file anew, through a temporary file so a crash leaves the old one.
    pub fn save(&self, path: &Path) -> Result<(), String> {
        if let Some(dir) = path.parent() {
            std::fs::create_dir_all(dir).map_err(|e| e.to_string())?;
        }
        let text = toml::to_string(self).map_err(|e| e.to_string())?;
        let mut tmp = PathBuf::from(path);
        tmp.as_mut_os_string().push(".tmp");
        std::fs::write(&tmp, text).map_err(|e| e.to_string())?;
        std::fs::rename(&tmp, path).map_err(|e| e.to_string())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_settings_go_beside_the_account_file() {
        assert_eq!(
            settings_path(Some("/tmp/conf".into()), Some("/home/ada".into())),
            Some(PathBuf::from("/tmp/conf/bobine/settings.toml"))
        );
    }

    #[test]
    fn black_out_other_monitors_is_off_by_default() {
        let dir = tempfile::tempdir().unwrap();
        let settings = Settings::read(&dir.path().join("bobine/settings.toml"));
        assert!(!settings.black_out_other_monitors);
    }

    #[test]
    fn black_out_other_monitors_is_remembered() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("bobine/settings.toml");
        let on = Settings {
            black_out_other_monitors: true,
            ..Settings::default()
        };
        on.save(&path).unwrap();
        assert_eq!(Settings::read(&path), on);
    }

    #[test]
    fn an_unreadable_settings_file_gives_the_defaults() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("settings.toml");
        std::fs::write(&path, "black_out_other_monitors = \"maybe\"").unwrap();
        assert_eq!(Settings::read(&path), Settings::default());
    }

    #[test]
    fn new_episodes_are_notified_by_default() {
        assert!(Settings::default().notify_new_episodes);
        let dir = tempfile::tempdir().unwrap();
        std::fs::write(
            dir.path().join("settings.toml"),
            "black_out_other_monitors = true\n",
        )
        .unwrap();
        assert!(Settings::read(&dir.path().join("settings.toml")).notify_new_episodes);
    }

    #[test]
    fn the_last_check_of_new_episodes_is_kept_for_each_account() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("bobine/settings.toml");
        let mut settings = Settings::default();
        let first = EpisodesSeen {
            mark: 17_578_386_051_234_567,
            added: [
                ("e1".to_string(), 17_578_386_051_234_567),
                ("e2".to_string(), 3),
            ]
            .into(),
        };
        let second = EpisodesSeen {
            mark: 12,
            added: BTreeMap::new(),
        };
        settings
            .new_episodes_seen
            .insert("server-1/user-1".into(), first.clone());
        settings
            .new_episodes_seen
            .insert("server-2/user-1".into(), second.clone());
        settings.save(&path).unwrap();
        let read = Settings::read(&path);
        assert_eq!(read.new_episodes_seen.get("server-1/user-1"), Some(&first));
        assert_eq!(read.new_episodes_seen.get("server-2/user-1"), Some(&second));
    }

    #[test]
    fn a_last_check_kept_the_old_way_leaves_the_other_settings_alone() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("settings.toml");
        std::fs::write(
            &path,
            "black_out_other_monitors = true\n\n[episodes_seen]\n\"server-1/user-1\" = 1757838605\n",
        )
        .unwrap();
        let read = Settings::read(&path);
        assert!(read.black_out_other_monitors);
        assert!(read.new_episodes_seen.is_empty());
    }

    #[test]
    fn a_last_check_kept_without_dates_leaves_the_other_settings_alone() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("settings.toml");
        std::fs::write(
            &path,
            "black_out_other_monitors = true\n\n[new_episodes_seen.\"server-1/user-1\"]\nmark = 7\nepisodes = [\"e1\"]\n",
        )
        .unwrap();
        let read = Settings::read(&path);
        assert!(read.black_out_other_monitors);
        assert_eq!(
            read.new_episodes_seen.get("server-1/user-1"),
            Some(&EpisodesSeen {
                mark: 7,
                added: BTreeMap::new(),
            })
        );
    }

    #[test]
    fn two_accounts_each_keep_their_own_home() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("bobine/settings.toml");
        let mut settings = Settings::default();
        let first = HomeLayout {
            order: vec![
                "featured".into(),
                "next-up".into(),
                "continue-watching".into(),
            ],
            hidden: ["library:films".to_string()].into(),
        };
        let second = HomeLayout {
            order: vec!["featured".into(), "library:films".into()],
            hidden: ["featured".to_string()].into(),
        };
        (settings.home_layouts).insert("server-1/user-1".into(), first.clone());
        (settings.home_layouts).insert("server-2/user-1".into(), second.clone());
        settings.save(&path).unwrap();
        let read = Settings::read(&path);
        assert_eq!(read.home_layouts.get("server-1/user-1"), Some(&first));
        assert_eq!(read.home_layouts.get("server-2/user-1"), Some(&second));
    }

    #[test]
    fn a_settings_file_of_before_still_reads_whole() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("settings.toml");
        std::fs::write(
            &path,
            "black_out_other_monitors = true\ndefault_quality = \"20mbps\"\nnotify_new_episodes = false\nseerr_address = \"https://seerr.example.org\"\n",
        )
        .unwrap();
        let read = Settings::read(&path);
        assert!(read.black_out_other_monitors);
        assert_eq!(read.default_quality, Quality::Cap(20));
        assert!(!read.notify_new_episodes);
        assert_eq!(
            read.seerr_address.as_deref(),
            Some("https://seerr.example.org")
        );
        assert!(read.home_layouts.is_empty(), "no account chose its Home");
    }

    #[test]
    fn a_home_layout_that_cannot_be_read_leaves_the_rest_alone() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("settings.toml");
        std::fs::write(
            &path,
            "black_out_other_monitors = true\n\n[home_layouts.\"server-1/user-1\"]\norder = 3\n\n[home_layouts.\"server-2/user-1\"]\norder = [\"featured\", \"next-up\"]\n",
        )
        .unwrap();
        let read = Settings::read(&path);
        assert!(
            read.black_out_other_monitors,
            "the rest of the file still counts"
        );
        assert_eq!(read.home_layouts.get("server-1/user-1"), None);
        assert_eq!(
            read.home_layouts.get("server-2/user-1"),
            Some(&HomeLayout {
                order: vec!["featured".into(), "next-up".into()],
                hidden: Default::default(),
            })
        );
    }

    #[test]
    fn each_account_keeps_each_librarys_sort_by_a_word_of_its_own() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("bobine/settings.toml");
        let mut settings = Settings::default();
        let first: BTreeMap<String, Sort> = [
            ("library-1".to_string(), Sort::Title),
            ("library-2".to_string(), Sort::Rating),
        ]
        .into();
        let second: BTreeMap<String, Sort> = [("library-1".to_string(), Sort::Year)].into();
        (settings.library_sorts).insert("server-1/user-1".into(), first.clone());
        (settings.library_sorts).insert("server-2/user-1".into(), second.clone());
        settings.save(&path).unwrap();
        let text = std::fs::read_to_string(&path).unwrap();
        assert!(
            text.contains("library-1 = \"title\""),
            "the sort is not kept by its word:\n{text}"
        );
        let read = Settings::read(&path);
        assert_eq!(read.library_sorts.get("server-1/user-1"), Some(&first));
        assert_eq!(read.library_sorts.get("server-2/user-1"), Some(&second));
    }

    #[test]
    fn a_kept_sort_that_cannot_be_read_leaves_the_rest_alone() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("settings.toml");
        std::fs::write(
            &path,
            "black_out_other_monitors = true\n\n[library_sorts]\n\"server-2/user-1\" = 4\n\n[library_sorts.\"server-1/user-1\"]\nlibrary-1 = \"sideways\"\nlibrary-2 = 2\nlibrary-3 = \"year\"\n",
        )
        .unwrap();
        let read = Settings::read(&path);
        assert!(
            read.black_out_other_monitors,
            "the rest of the file still counts"
        );
        assert_eq!(read.library_sorts.get("server-2/user-1"), None);
        assert_eq!(
            read.library_sorts.get("server-1/user-1"),
            Some(&[("library-3".to_string(), Sort::Year)].into()),
            "only the sort that can be read is kept"
        );
    }

    #[test]
    fn the_default_quality_is_the_original_file() {
        assert_eq!(Settings::default().default_quality, Quality::Original);
        let dir = tempfile::tempdir().unwrap();
        let settings = Settings::read(&dir.path().join("settings.toml"));
        assert_eq!(settings.default_quality, Quality::Original);
    }

    #[test]
    fn a_change_is_saved_and_read_back_at_the_next_start() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("bobine/settings.toml");
        let changed = Settings {
            black_out_other_monitors: true,
            default_quality: Quality::Cap(8),
            seerr_address: Some("https://seerr.example.org".into()),
            notify_new_episodes: false,
            new_episodes_seen: [(
                "server-1/user-1".to_string(),
                EpisodesSeen {
                    mark: 7,
                    added: [("e1".to_string(), 7)].into(),
                },
            )]
            .into(),
            home_layouts: [(
                "server-1/user-1".to_string(),
                HomeLayout {
                    order: vec!["featured".into(), "next-up".into()],
                    hidden: ["featured".to_string()].into(),
                },
            )]
            .into(),
            library_sorts: [(
                "server-1/user-1".to_string(),
                [("library-1".to_string(), Sort::Title)].into(),
            )]
            .into(),
        };
        changed.save(&path).unwrap();
        assert_eq!(Settings::read(&path), changed);
        assert!(!path.with_extension("toml.tmp").exists());
    }

    #[test]
    fn a_quality_the_file_does_not_know_falls_back_to_original_and_keeps_the_rest() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("settings.toml");
        std::fs::write(
            &path,
            "black_out_other_monitors = true\ndefault_quality = \"fast\"\n",
        )
        .unwrap();
        let settings = Settings::read(&path);
        assert_eq!(settings.default_quality, Quality::Original);
        assert!(settings.black_out_other_monitors);
    }

    #[test]
    fn a_quality_written_as_a_number_falls_back_to_original_and_keeps_the_rest() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("settings.toml");
        std::fs::write(
            &path,
            "black_out_other_monitors = true\ndefault_quality = 20\n",
        )
        .unwrap();
        let settings = Settings::read(&path);
        assert_eq!(settings.default_quality, Quality::Original);
        assert!(settings.black_out_other_monitors);
    }

    #[test]
    fn a_cap_is_written_as_a_number_of_megabits_a_second() {
        assert_eq!(String::from(Quality::Original), "original");
        assert_eq!(String::from(Quality::Cap(20)), "20mbps");
        assert_eq!(Quality::from("20mbps".to_string()), Quality::Cap(20));
        // A cap of nothing caps nothing sensible: the original.
        assert_eq!(Quality::from("0mbps".to_string()), Quality::Original);
    }

    #[test]
    fn a_quality_is_said_in_words() {
        assert_eq!(Quality::Original.label(), "Original");
        assert_eq!(Quality::Cap(8).label(), "8 Mbps");
    }

    #[test]
    fn downloads_go_under_xdg_data_home() {
        assert_eq!(
            downloads_path(Some("/data/ada".into()), Some("/home/ada".into())),
            Some(PathBuf::from("/data/ada/bobine/downloads"))
        );
    }

    #[test]
    fn downloads_go_under_the_data_dir_by_server_and_user_on_the_desktop() {
        use crate::downloads::{Downloads, Statvfs};
        use crate::fake::{FILM, FakeServer};
        use bobine::provider::{ItemId, MediaServer, MediaSourceId};
        use std::sync::Arc;

        let data = tempfile::tempdir().unwrap();
        // The root the desktop gives the core, then the core's own layout under it: the two
        // halves the core's and this file's other tests each check alone.
        let root = downloads_path(Some(data.path().into()), None).unwrap();
        let server = FakeServer::new(10, true);
        let downloads =
            Downloads::open(&root, Arc::new(server.clone()), Arc::new(Statvfs)).unwrap();
        let film = server.film(&ItemId(FILM.into())).unwrap();
        downloads
            .queue_film(&film, &MediaSourceId("source-4k".into()))
            .unwrap();
        assert!(
            data.path()
                .join("bobine/downloads/server-1/user-1")
                .join(FILM)
                .join("item.json")
                .is_file()
        );
    }

    #[test]
    fn a_relative_xdg_data_home_is_ignored() {
        assert_eq!(
            downloads_path(Some("relative".into()), Some("/home/ada".into())),
            Some(PathBuf::from("/home/ada/.local/share/bobine/downloads"))
        );
        assert_eq!(
            downloads_path(None, Some("/home/ada".into())),
            Some(PathBuf::from("/home/ada/.local/share/bobine/downloads"))
        );
    }

    #[test]
    fn the_account_file_goes_under_xdg_config_home() {
        assert_eq!(
            account_path(Some("/tmp/conf".into()), Some("/home/ada".into())),
            Some(PathBuf::from("/tmp/conf/bobine/account.toml"))
        );
    }

    #[test]
    fn without_xdg_config_home_the_account_file_goes_under_dot_config() {
        assert_eq!(
            account_path(None, Some("/home/ada".into())),
            Some(PathBuf::from("/home/ada/.config/bobine/account.toml"))
        );
        assert_eq!(
            account_path(Some("relative".into()), Some("/home/ada".into())),
            Some(PathBuf::from("/home/ada/.config/bobine/account.toml"))
        );
    }
}
