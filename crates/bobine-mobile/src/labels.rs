//! How the phone names a version and its tracks, the way the desktop does (`src/film_page.rs`,
//! `src/player/tracks.rs`): `4K HDR10`, `English · TrueHD 7.1`, `French · SRT · forced`. The
//! desktop's functions live in its own crate, over mpv's tracks; these are the few the phone needs.
//! A track is named among the others of its list: two that would read the same carry a number.

use bobine_core::provider::{AudioTrack, MediaSource, SubtitleTrack, VideoRange, definition};
use bobine_core::upcoming::Day;

/// When an episode to come airs, from the viewer's `today`: `Today`, `Tomorrow`, the weekday
/// within the next six days (`Monday`), `14 January` further on, `14 January 2028` in another
/// year.
pub fn day_said(day: Day, today: Day) -> String {
    const WEEKDAYS: [&str; 7] = [
        "Monday",
        "Tuesday",
        "Wednesday",
        "Thursday",
        "Friday",
        "Saturday",
        "Sunday",
    ];
    const MONTHS: [&str; 12] = [
        "January",
        "February",
        "March",
        "April",
        "May",
        "June",
        "July",
        "August",
        "September",
        "October",
        "November",
        "December",
    ];
    let month = MONTHS[day.month as usize - 1];
    match day.number() - today.number() {
        0 => "Today".into(),
        1 => "Tomorrow".into(),
        2..=6 => WEEKDAYS[day.weekday()].into(),
        _ if day.year == today.year => format!("{} {month}", day.day),
        _ => format!("{} {month} {}", day.day, day.year),
    }
}

/// `4K HDR10`, `1080p`: what tells two versions apart; the file's name when the picture's size
/// is unknown.
pub fn version(source: &MediaSource) -> String {
    let (Some(video), Some(resolution)) = (&source.video, definition(source)) else {
        return source.name.clone();
    };
    let range = match video.range {
        VideoRange::Hdr10 => " HDR10",
        VideoRange::Hdr10Plus => " HDR10+",
        VideoRange::Hlg => " HLG",
        VideoRange::DolbyVision => " Dolby Vision",
        VideoRange::Sdr | VideoRange::Unknown => "",
    };
    format!("{resolution}{range}")
}

/// The names of a version's audio tracks, in its order: what the film's page lists and the player
/// offers.
pub fn audios(tracks: &[AudioTrack]) -> Vec<String> {
    told_apart(
        tracks
            .iter()
            .map(|track| audio(track).join(" · "))
            .collect(),
    )
}

/// The names of a version's subtitles, in its order, the files beside it included.
pub fn subtitles(tracks: &[SubtitleTrack]) -> Vec<String> {
    told_apart(
        tracks
            .iter()
            .map(|track| subtitle(track).join(" · "))
            .collect(),
    )
}

/// The same names in two parts, for the film's sheet (#283): the language with its number on the
/// left (`Unknown language #2`), the format on the right (`PGS`).
pub fn audio_parts(tracks: &[AudioTrack]) -> Vec<TrackLabel> {
    in_parts(tracks.iter().map(audio).collect())
}

/// The subtitles' names in two parts, as [`audio_parts`].
pub fn subtitle_parts(tracks: &[SubtitleTrack]) -> Vec<TrackLabel> {
    in_parts(tracks.iter().map(subtitle).collect())
}

/// A track's name cut in two: its language, numbered when another reads the same, and the rest.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct TrackLabel {
    pub language: String,
    pub format: String,
}

fn in_parts(tracks: Vec<Vec<String>>) -> Vec<TrackLabel> {
    let names: Vec<String> = tracks.iter().map(|parts| parts.join(" · ")).collect();
    tracks
        .into_iter()
        .zip(numbers(&names))
        .map(|(parts, number)| {
            let language = parts[0].clone();
            TrackLabel {
                language: match number {
                    Some(number) => format!("{language} #{number}"),
                    None => language,
                },
                format: parts[1..].join(" · "),
            }
        })
        .collect()
}

fn audio(track: &AudioTrack) -> Vec<String> {
    let mut parts = vec![spoken(track.language.as_deref())];
    if let Some(codec) = &track.codec {
        let codec = codec_name(codec);
        parts.push(match track.channels.and_then(layout) {
            Some(layout) => format!("{codec} {layout}"),
            None => codec,
        });
    }
    parts.extend(own_title(track.title.as_deref()));
    parts
}

fn subtitle(track: &SubtitleTrack) -> Vec<String> {
    let mut parts = vec![spoken(track.language.as_deref())];
    parts.extend(track.codec.as_deref().map(codec_name));
    // An external file's title can be made from its address: it is left out.
    if !track.external {
        parts.extend(
            own_title(track.title.as_deref()).filter(|t| !t.eq_ignore_ascii_case("forced")),
        );
    }
    if track.forced {
        parts.push("forced".into());
    }
    if track.external {
        parts.push("external file".into());
    }
    parts
}

/// The language's name; said unknown when the file gives none, so the track does not pass for
/// one that has none to say.
fn spoken(code: Option<&str>) -> String {
    code.and_then(language)
        .unwrap_or_else(|| "Unknown language".into())
}

/// `names`, each that reads as another one followed by its number among them: `· #2`. A name
/// already alone keeps it.
fn told_apart(names: Vec<String>) -> Vec<String> {
    numbers(&names)
        .into_iter()
        .zip(&names)
        .map(|(number, name)| match number {
            Some(number) => format!("{name} · #{number}"),
            None => name.clone(),
        })
        .collect()
}

/// Each name's number among those that read the same; none for a name already alone.
fn numbers(names: &[String]) -> Vec<Option<usize>> {
    names
        .iter()
        .enumerate()
        .map(|(at, name)| {
            let same = names.iter().filter(|other| *other == name).count();
            (same >= 2).then(|| names[..at].iter().filter(|other| *other == name).count() + 1)
        })
        .collect()
}

/// A track's own title (`English Atmos`), not the description Jellyfin makes up when it has none
/// (`French - Dolby Digital - 5.1`), which repeats what the label already says.
fn own_title(title: Option<&str>) -> Option<String> {
    title
        .filter(|title| !title.is_empty() && !title.contains(" - "))
        .map(str::to_owned)
}

/// English names of the common languages from their ISO 639 codes; others keep their code.
fn language(code: &str) -> Option<String> {
    let name = match code.to_ascii_lowercase().as_str() {
        "und" | "" => return None,
        "fr" | "fre" | "fra" => "French",
        "en" | "eng" => "English",
        "de" | "ger" | "deu" => "German",
        "es" | "spa" => "Spanish",
        "it" | "ita" => "Italian",
        "pt" | "por" => "Portuguese",
        "nl" | "dut" | "nld" => "Dutch",
        "ja" | "jpn" => "Japanese",
        "ko" | "kor" => "Korean",
        "zh" | "chi" | "zho" => "Chinese",
        "ru" | "rus" => "Russian",
        _ => return Some(code.to_string()),
    };
    Some(name.to_string())
}

fn codec_name(codec: &str) -> String {
    match codec {
        "eac3" => "E-AC-3",
        "ac3" => "AC-3",
        "aac" => "AAC",
        "truehd" => "TrueHD",
        "dts" => "DTS",
        "flac" => "FLAC",
        "opus" => "Opus",
        "mp3" => "MP3",
        "ass" | "ssa" => "ASS",
        "subrip" | "srt" => "SRT",
        "webvtt" => "WebVTT",
        "hdmv_pgs_subtitle" | "pgssub" | "PGSSUB" => "PGS",
        "dvd_subtitle" => "VobSub",
        other => return other.to_uppercase(),
    }
    .to_string()
}

fn layout(channels: u32) -> Option<&'static str> {
    match channels {
        1 => Some("mono"),
        2 => Some("2.0"),
        6 => Some("5.1"),
        8 => Some("7.1"),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const fn day(year: i32, month: u32, day: u32) -> Day {
        Day { year, month, day }
    }

    /// Thursday 14 January 2027.
    const TODAY: Day = day(2027, 1, 14);

    #[test]
    fn a_day_to_come_is_today_tomorrow_a_weekday_then_a_date() {
        let said = |d: Day| day_said(d, TODAY);
        assert_eq!(said(TODAY), "Today");
        assert_eq!(said(day(2027, 1, 15)), "Tomorrow");
        assert_eq!(said(day(2027, 1, 16)), "Saturday");
        assert_eq!(said(day(2027, 1, 18)), "Monday");
        assert_eq!(said(day(2027, 1, 20)), "Wednesday", "the sixth day on");
        assert_eq!(said(day(2027, 1, 21)), "21 January", "a week on");
        assert_eq!(said(day(2027, 12, 31)), "31 December");
        assert_eq!(said(day(2028, 1, 14)), "14 January 2028");
    }

    #[test]
    fn the_last_days_of_a_year_say_the_next_one_s_by_weekday() {
        let today = day(2027, 12, 30);
        assert_eq!(day_said(day(2027, 12, 31), today), "Tomorrow");
        assert_eq!(day_said(day(2028, 1, 1), today), "Saturday");
        assert_eq!(day_said(day(2028, 1, 6), today), "6 January 2028");
    }

    fn pgs(index: i32) -> SubtitleTrack {
        SubtitleTrack {
            index,
            language: None,
            codec: Some("hdmv_pgs_subtitle".into()),
            title: None,
            forced: false,
            default: false,
            external: false,
        }
    }

    #[test]
    fn tracks_without_a_language_are_told_apart() {
        let english = SubtitleTrack {
            language: Some("eng".into()),
            codec: Some("subrip".into()),
            ..pgs(2)
        };
        let names = subtitles(&[english, pgs(3), pgs(4), pgs(5), pgs(6)]);
        assert_eq!(
            names,
            [
                "English · SRT",
                "Unknown language · PGS · #1",
                "Unknown language · PGS · #2",
                "Unknown language · PGS · #3",
                "Unknown language · PGS · #4",
            ]
        );
    }

    #[test]
    fn a_track_already_unique_keeps_its_name() {
        let undetermined = SubtitleTrack {
            language: Some("und".into()),
            ..pgs(3)
        };
        assert_eq!(subtitles(&[undetermined]), ["Unknown language · PGS"]);
        let audio = |index: i32, language: Option<&str>| AudioTrack {
            index,
            language: language.map(Into::into),
            codec: Some("ac3".into()),
            channels: Some(6),
            title: None,
            default: false,
        };
        assert_eq!(
            audios(&[audio(1, Some("fre")), audio(2, None), audio(3, None)]),
            [
                "French · AC-3 5.1",
                "Unknown language · AC-3 5.1 · #1",
                "Unknown language · AC-3 5.1 · #2",
            ]
        );
    }

    #[test]
    fn a_track_is_cut_into_its_language_and_its_format() {
        let english = SubtitleTrack {
            language: Some("eng".into()),
            codec: Some("subrip".into()),
            forced: true,
            ..pgs(2)
        };
        let parts = |language: &str, format: &str| TrackLabel {
            language: language.into(),
            format: format.into(),
        };
        assert_eq!(
            subtitle_parts(&[english, pgs(3), pgs(4)]),
            [
                parts("English", "SRT · forced"),
                parts("Unknown language #1", "PGS"),
                parts("Unknown language #2", "PGS"),
            ]
        );
        let bare = AudioTrack {
            index: 1,
            language: Some("fre".into()),
            codec: None,
            channels: None,
            title: None,
            default: false,
        };
        assert_eq!(audio_parts(&[bare]), [parts("French", "")]);
    }
}
