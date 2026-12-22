//! How the phone names a version and its tracks, the way the desktop does (`src/film_page.rs`,
//! `src/player/tracks.rs`): `4K HDR10`, `English · TrueHD 7.1`, `French · SRT · forced`. The
//! desktop's functions live in its own crate, over mpv's tracks; these are the few the phone needs.

use bobine_core::provider::{AudioTrack, MediaSource, SubtitleTrack, VideoRange};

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

/// `4K`, `1080p`, `720p`, `SD`: none when the picture's size is unknown.
pub fn definition(source: &MediaSource) -> Option<&'static str> {
    let video = source.video.as_ref()?;
    Some(
        match (video.width.unwrap_or(0), video.height.unwrap_or(0)) {
            (0, 0) => return None,
            (w, h) if w >= 3200 || h >= 2000 => "4K",
            (w, h) if w >= 1800 || h >= 1000 => "1080p",
            (w, h) if w >= 1200 || h >= 700 => "720p",
            _ => "SD",
        },
    )
}

pub fn audio(track: &AudioTrack) -> String {
    let mut parts: Vec<String> = Vec::new();
    parts.extend(track.language.as_deref().and_then(language));
    if let Some(codec) = &track.codec {
        let codec = codec_name(codec);
        parts.push(match track.channels.and_then(layout) {
            Some(layout) => format!("{codec} {layout}"),
            None => codec,
        });
    }
    parts.extend(own_title(track.title.as_deref()));
    joined(parts, track.index)
}

pub fn subtitle(track: &SubtitleTrack) -> String {
    let mut parts: Vec<String> = Vec::new();
    parts.extend(track.language.as_deref().and_then(language));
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
    joined(parts, track.index)
}

/// A track's own title (`English Atmos`), not the description Jellyfin makes up when it has none
/// (`French - Dolby Digital - 5.1`), which repeats what the label already says.
fn own_title(title: Option<&str>) -> Option<String> {
    title
        .filter(|title| !title.is_empty() && !title.contains(" - "))
        .map(str::to_owned)
}

fn joined(parts: Vec<String>, index: i32) -> String {
    if parts.is_empty() {
        return format!("Track {index}");
    }
    parts.join(" · ")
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
