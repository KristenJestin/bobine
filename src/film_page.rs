//! What the film page shows and what its buttons start, apart from the window: the labels, the
//! version and tracks chosen with its chips, and the plan the player gets from them.

use std::time::Duration;

use bobine::provider::{
    AudioTrack, Film, FilmDetail, ItemId, MediaServer, MediaSource, MediaSourceId, Playback,
    ProviderError, SubtitleTrack, TranscodeRequest, VideoRange, kept_version,
};

use crate::player::{self, FirstSubtitle, Media, Stream, Track, TrackKind, tracks};

/// The version and the tracks the chips show. Tracks are named by their index in the file, as
/// the server names them.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Choices {
    pub version: usize,
    pub audio: Option<i32>,
    /// `None`: no subtitles.
    pub subtitle: Option<i32>,
    carried: Carried,
    /// The languages of the tracks the server starts the first version with, which are the
    /// tracks the viewer last had when its "remember" settings are on: another version where
    /// they are missing starts in the same languages.
    remembered: Carried,
    /// The version was picked on the chip: it plays, even when another one is downloaded.
    pub version_picked: bool,
}

/// The languages picked by hand on the chips, which the next episode of a series starts with
/// when it has a track in them. Our own convenience, not Jellyfin's: its "remember" settings keep
/// a choice per item, not from one episode to the next.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Carried {
    audio: Option<String>,
    /// The language, and whether the track was a forced one.
    subtitle: Option<(String, bool)>,
    /// The version playing: the next episode starts in its counterpart (`kept_version`).
    version: Option<MediaSource>,
}

impl Carried {
    /// The languages of the tracks the server starts `source` with.
    fn of_defaults(source: &MediaSource) -> Self {
        Self::of(
            source,
            source.default_audio,
            source.default_subtitle.flatten(),
        )
    }

    /// The languages of the tracks `audio` and `subtitle` of `source`.
    fn of(source: &MediaSource, audio: Option<i32>, subtitle: Option<i32>) -> Self {
        let audio = audio.and_then(|index| source.audio.iter().find(|t| t.index == index));
        let subtitle =
            subtitle.and_then(|index| source.subtitles.iter().find(|t| t.index == index));
        Self {
            audio: audio.and_then(|t| t.language.clone()),
            subtitle: subtitle.and_then(|t| Some((t.language.clone()?, t.forced))),
            version: None,
        }
    }
}

impl Choices {
    /// The first version, with the tracks the server starts it with.
    pub fn new(versions: &[MediaSource]) -> Self {
        Self::carrying(versions, Carried::default())
    }

    /// The version that goes on with the one of the episode before (its name, else its
    /// definition, else the first), with the languages `carried` from it where it has them, else
    /// the tracks the server starts it with.
    pub fn carrying(versions: &[MediaSource], carried: Carried) -> Self {
        let version = carried
            .version
            .as_ref()
            .and_then(|playing| kept_version(playing, versions))
            .and_then(|kept| versions.iter().position(|v| v.id == kept.id))
            .unwrap_or(0);
        let mut choices = Self {
            version: 0,
            audio: None,
            subtitle: None,
            carried,
            remembered: versions
                .first()
                .map(Carried::of_defaults)
                .unwrap_or_default(),
            version_picked: false,
        };
        choices.set_version(versions, version);
        choices
    }

    /// The same choices for the versions `to` of the same title, starting with `version`: the
    /// tracks themselves in the same version, else their languages. Off stays off.
    pub fn onto(&self, from: &[MediaSource], to: &[MediaSource], version: usize) -> Self {
        let chosen = self.source(from);
        let mut onto = Self {
            version,
            audio: None,
            subtitle: None,
            carried: self.carried.clone(),
            remembered: chosen
                .map(|source| Carried::of(source, self.audio, self.subtitle))
                .unwrap_or_default(),
            version_picked: self.version_picked,
        };
        onto.set_version(to, version);
        let Some(target) = to.get(version) else {
            return onto;
        };
        if chosen.is_some_and(|chosen| chosen.id == target.id) {
            if let Some(audio) = self
                .audio
                .filter(|a| target.audio.iter().any(|t| t.index == *a))
            {
                onto.audio = Some(audio);
            }
            if let Some(subtitle) = self
                .subtitle
                .filter(|s| target.subtitles.iter().any(|t| t.index == *s))
            {
                onto.subtitle = Some(subtitle);
            }
        }
        if self.subtitle.is_none() {
            onto.subtitle = None;
        }
        onto
    }

    /// Another version has its own tracks: those the server chose for the user from their
    /// settings, else the file's default audio track (or the first) and its default subtitle.
    pub fn set_version(&mut self, versions: &[MediaSource], version: usize) {
        let Some(source) = versions.get(version) else {
            return;
        };
        self.version = version;
        self.carried.version = Some(source.clone());
        let audio = |index| source.audio.iter().find(|track| track.index == index);
        let subtitle = |index| source.subtitles.iter().find(|track| track.index == index);
        self.audio = source
            .default_audio
            .and_then(audio)
            .or_else(|| source.audio.iter().find(|track| track.default))
            .or(source.audio.first())
            .map(|track| track.index);
        self.subtitle = match source.default_subtitle {
            Some(None) => None,
            Some(Some(index)) if subtitle(index).is_some() => Some(index),
            _ => source
                .subtitles
                .iter()
                .find(|track| track.default)
                .map(|track| track.index),
        };
        let speaks = |track: Option<&str>, language: &str| {
            track.is_some_and(|track| track.eq_ignore_ascii_case(language))
        };
        // The server starts a version that lacks the viewer's last tracks with its own choice:
        // the same languages win over it.
        if let Some(language) = &self.remembered.audio
            && !self
                .audio
                .and_then(audio)
                .is_some_and(|t| speaks(t.language.as_deref(), language))
            && let Some(track) = source
                .audio
                .iter()
                .find(|t| speaks(t.language.as_deref(), language))
        {
            self.audio = Some(track.index);
        }
        if let Some((language, forced)) = &self.remembered.subtitle
            && !self
                .subtitle
                .and_then(subtitle)
                .is_some_and(|t| t.forced == *forced && speaks(t.language.as_deref(), language))
            && let Some(track) = source
                .subtitles
                .iter()
                .find(|t| t.forced == *forced && speaks(t.language.as_deref(), language))
        {
            self.subtitle = Some(track.index);
        }
        if let Some(language) = &self.carried.audio
            && let Some(track) = source
                .audio
                .iter()
                .find(|t| speaks(t.language.as_deref(), language))
        {
            self.audio = Some(track.index);
        }
        if let Some((language, forced)) = &self.carried.subtitle
            && let Some(track) = source
                .subtitles
                .iter()
                .find(|t| t.forced == *forced && speaks(t.language.as_deref(), language))
        {
            self.subtitle = Some(track.index);
        }
    }

    /// A version picked on the chip: it plays, even when another one is downloaded.
    pub fn choose_version(&mut self, versions: &[MediaSource], version: usize) {
        self.set_version(versions, version);
        self.version_picked = true;
    }

    /// An audio track picked on the chip: it wins for this playback, and its language is
    /// carried to the next episode.
    pub fn choose_audio(&mut self, versions: &[MediaSource], track: Option<i32>) {
        self.audio = track;
        let picked = self
            .source(versions)
            .and_then(|source| source.audio.iter().find(|t| Some(t.index) == track));
        if let Some(language) = picked.and_then(|t| t.language.clone()) {
            self.carried.audio = Some(language);
        }
    }

    /// A subtitle track picked on the chip, or none: then the next episode takes the server's.
    pub fn choose_subtitle(&mut self, versions: &[MediaSource], track: Option<i32>) {
        self.subtitle = track;
        let picked = self
            .source(versions)
            .and_then(|source| source.subtitles.iter().find(|t| Some(t.index) == track));
        self.carried.subtitle = picked.and_then(|t| Some((t.language.clone()?, t.forced)));
    }

    /// What the next episode of the series starts with.
    pub fn carried(&self) -> Carried {
        self.carried.clone()
    }

    pub fn source<'a>(&self, versions: &'a [MediaSource]) -> Option<&'a MediaSource> {
        versions.get(self.version)
    }
}

/// Where the film starts.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum From {
    /// Where the viewer stopped, or the beginning when they never started it.
    Resume,
    Beginning,
}

/// The subtitle the player shows first, as mpv knows it.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum FirstShown {
    Off,
    /// mpv numbers the embedded tracks of each kind from 1, in the order of the file.
    Embedded(i64),
    /// An external file, by the server's index.
    External(i32),
}

/// What a play button starts: the version, where, and with which tracks.
#[derive(Clone, Debug, PartialEq)]
pub struct Plan {
    pub film: ItemId,
    pub title: String,
    pub source: MediaSourceId,
    pub start: Duration,
    /// The server's indexes, for its reports.
    pub audio_index: Option<i32>,
    pub subtitle_index: Option<i32>,
    audio: Option<i64>,
    subtitle: FirstShown,
    /// The subtitles of the version that may come as files: index, title, language. An embedded
    /// one does in a conversion.
    externals: Vec<(i32, String, Option<String>)>,
    /// The server's indexes of the version's audio tracks and embedded subtitles, in the order
    /// of the file: mpv numbers them so.
    audio_tracks: Vec<i32>,
    embedded: Vec<i32>,
}

/// The plan of a play button for a film or an episode and its versions, `None` when it has no
/// version to play.
pub fn plan(film: &Film, versions: &[MediaSource], choices: &Choices, from: From) -> Option<Plan> {
    let source = choices.source(versions)?;
    let audio = choices.audio.and_then(|index| {
        let position = source.audio.iter().position(|t| t.index == index)?;
        Some(position as i64 + 1)
    });
    let subtitle = match choices
        .subtitle
        .and_then(|index| source.subtitles.iter().find(|t| t.index == index))
    {
        None => FirstShown::Off,
        Some(track) if track.external => FirstShown::External(track.index),
        Some(track) => {
            let embedded = source.subtitles.iter().filter(|t| !t.external);
            let position = embedded.take_while(|t| t.index != track.index).count();
            FirstShown::Embedded(position as i64 + 1)
        }
    };
    let start = match from {
        From::Resume => film.resume.unwrap_or_default(),
        From::Beginning => Duration::ZERO,
    };
    Some(Plan {
        film: film.id.clone(),
        title: film.title.clone(),
        source: source.id.clone(),
        start,
        audio_index: choices.audio,
        subtitle_index: choices.subtitle,
        audio,
        subtitle,
        externals: source
            .subtitles
            .iter()
            .map(|t| (t.index, subtitle_label(Some(t)), t.language.clone()))
            .collect(),
        audio_tracks: source.audio.iter().map(|t| t.index).collect(),
        embedded: source
            .subtitles
            .iter()
            .filter(|t| !t.external)
            .map(|t| t.index)
            .collect(),
    })
}

impl Plan {
    /// The external subtitles the server gave, named from the version's tracks: their addresses
    /// carry the token and never name them.
    pub fn externals<'a>(&'a self, playback: &'a Playback) -> Vec<player::ExternalSubtitle<'a>> {
        playback
            .external_subtitles
            .iter()
            .map(|external| {
                let known = self.externals.iter().find(|(i, _, _)| *i == external.index);
                player::ExternalSubtitle {
                    url: external.url.expose_for_player(),
                    title: known.map_or("Subtitles", |(_, title, _)| title.as_str()),
                    language: known.and_then(|(_, _, language)| language.as_deref()),
                }
            })
            .collect()
    }

    /// What the server is asked to convert when the version does not play as it is: the tracks
    /// chosen, from `from`. An external subtitle stays a file the player adds.
    pub fn transcode_request(&self, from: Duration) -> TranscodeRequest {
        TranscodeRequest {
            film: self.film.clone(),
            source: self.source.clone(),
            start: from,
            audio_track: self.audio_index,
            subtitle_track: self
                .subtitle_index
                .filter(|_| matches!(self.subtitle, FirstShown::Embedded(_))),
            max_bitrate: None,
        }
    }

    /// The plan of the converted stream `opened`, from `from`: it holds only the audio track
    /// asked, so the player keeps its default. An embedded subtitle chosen is the file the
    /// server extracted, or else drawn into the picture.
    pub fn converted(&self, from: Duration, opened: &Playback) -> Plan {
        let subtitle = match (self.subtitle, self.subtitle_index) {
            (FirstShown::Embedded(_), Some(index))
                if opened.external_subtitles.iter().any(|e| e.index == index) =>
            {
                FirstShown::External(index)
            }
            (FirstShown::Embedded(_), _) => FirstShown::Off,
            (other, _) => other,
        };
        Plan {
            start: from,
            audio: None,
            subtitle,
            ..self.clone()
        }
    }

    /// The server's indexes of the audio and the subtitle mpv shows in `tracks`, while this
    /// plan plays with the external subtitles `externals` (the server's indexes, in the order
    /// they were given): what the viewer chose in the panel.
    pub fn shown(
        &self,
        tracks: &[Track],
        externals: &[i32],
        converted: bool,
    ) -> (Option<i32>, Option<i32>) {
        // mpv numbers each kind from 1: the embedded tracks in the order of the file, then the
        // files added, in the order given.
        let place = |kind: TrackKind, external: bool| {
            let mut of_kind: Vec<&Track> = tracks
                .iter()
                .filter(|t| t.kind == kind && t.external == external)
                .collect();
            of_kind.sort_by_key(|t| t.id);
            of_kind.iter().position(|t| t.selected)
        };
        if tracks.is_empty() {
            return (self.audio_index, self.subtitle_index);
        }
        // A conversion holds only the audio track asked.
        let audio = match place(TrackKind::Audio, false) {
            Some(n) if !converted => self.audio_tracks.get(n).copied(),
            _ => None,
        }
        .or(self.audio_index);
        let subtitle = if let Some(n) = place(TrackKind::Subtitle, true) {
            externals.get(n).copied().or(self.subtitle_index)
        } else if let Some(n) = place(TrackKind::Subtitle, false) {
            match converted {
                false => self.embedded.get(n).copied().or(self.subtitle_index),
                true => self.subtitle_index,
            }
        } else if converted && self.subtitle == FirstShown::Off {
            // Drawn into the picture by the server, if any: mpv does not see it.
            self.subtitle_index
        } else {
            None
        };
        (audio, subtitle)
    }

    /// The same plan with the server's tracks `audio` and `subtitle`.
    pub fn with_tracks(&self, audio: Option<i32>, subtitle: Option<i32>) -> Plan {
        let place = audio.and_then(|index| self.audio_tracks.iter().position(|&i| i == index));
        let shown = match subtitle {
            None => FirstShown::Off,
            Some(index) => match self.embedded.iter().position(|&i| i == index) {
                Some(place) => FirstShown::Embedded(place as i64 + 1),
                None => FirstShown::External(index),
            },
        };
        Plan {
            audio_index: audio,
            subtitle_index: subtitle,
            audio: place.map(|place| place as i64 + 1),
            subtitle: shown,
            ..self.clone()
        }
    }

    /// What the player loads. `externals` comes from [`Plan::externals`] on the same playback.
    pub fn media<'a>(
        &self,
        playback: &'a Playback,
        externals: &'a [player::ExternalSubtitle<'a>],
    ) -> Media<'a> {
        let subtitle = match self.subtitle {
            FirstShown::Off => FirstSubtitle::Off,
            FirstShown::Embedded(id) => FirstSubtitle::Track(id),
            FirstShown::External(index) => playback
                .external_subtitles
                .iter()
                .position(|external| external.index == index)
                .map_or(FirstSubtitle::Off, FirstSubtitle::External),
        };
        Media {
            stream: Stream {
                url: playback.stream.expose_for_player(),
                headers: &[],
            },
            start: self.start.as_secs_f64(),
            audio: self.audio,
            subtitle,
            external_subtitles: externals,
        }
    }
}

/// "✓ Vu": marks the film watched on the server, or no longer watched. Blocks on the server;
/// gives the film as the page shows it now.
pub fn toggle_watched(server: &dyn MediaServer, film: &Film) -> Result<Film, ProviderError> {
    let watched = !film.watched;
    server.set_watched(&film.id, watched)?;
    let mut film = film.clone();
    film.watched = watched;
    if watched {
        // Like the server: a watched film has no resume point.
        film.resume = None;
    }
    Ok(film)
}

/// `2h 11m`, `47m`, `42s`: the short times of the pages.
pub fn short_duration(duration: Duration) -> String {
    let minutes = duration.as_secs() / 60;
    match (minutes / 60, minutes % 60) {
        (0, 0) => format!("{}s", duration.as_secs()),
        (0, minutes) => format!("{minutes}m"),
        (hours, 0) => format!("{hours}h"),
        (hours, minutes) => format!("{hours}h {minutes}m"),
    }
}

/// `Resume from 1h 12m` once started, else `Play`, after a play icon.
pub fn play_label(film: &Film) -> String {
    match film.resume {
        Some(resume) => format!("Resume from {}", short_duration(resume)),
        None => "Play".to_string(),
    }
}

/// How far the viewer went, 0 to 1, when they started it.
pub fn progress(film: &Film) -> Option<f32> {
    let resume = film.resume?.as_secs_f32();
    let runtime = film.runtime?.as_secs_f32();
    (runtime > 0.).then(|| (resume / runtime).clamp(0., 1.))
}

/// `47m left`, for a film started.
pub fn time_left(film: &Film) -> Option<String> {
    let left = film.runtime?.checked_sub(film.resume?)?;
    Some(format!("{} left", short_duration(left)))
}

/// `★ 8.1`
pub fn rating(film: &Film) -> Option<String> {
    film.community_rating.map(|rating| format!("★ {rating:.1}"))
}

/// A fact of the line under a title: plain text, or the genres, each of them a link to the
/// library filtered on it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Fact {
    Text(String),
    Genres(Vec<String>),
}

impl Fact {
    /// The texts before the genres, the genres (when there are any), the texts after them.
    pub fn line(
        before: impl IntoIterator<Item = String>,
        genres: &[String],
        after: impl IntoIterator<Item = String>,
    ) -> Vec<Fact> {
        let mut facts: Vec<Fact> = before.into_iter().map(Fact::Text).collect();
        if !genres.is_empty() {
            facts.push(Fact::Genres(genres.to_vec()));
        }
        facts.extend(after.into_iter().map(Fact::Text));
        facts
    }
}

/// The line under the title: year, rating, runtime, genres, age rating.
pub fn meta(detail: &FilmDetail) -> Vec<Fact> {
    let film = &detail.film;
    let mut before: Vec<String> = Vec::new();
    before.extend(film.year.map(|year| year.to_string()));
    before.extend(rating(film));
    before.extend(film.runtime.map(short_duration));
    Fact::line(before, &detail.genres, detail.official_rating.clone())
}

/// `4K HDR10`, `1080p`: what tells two versions apart.
pub fn version_label(source: &MediaSource) -> String {
    let Some(video) = &source.video else {
        return source.name.clone();
    };
    let width = video.width.unwrap_or(0);
    let height = video.height.unwrap_or(0);
    let resolution = match (width, height) {
        (w, h) if w >= 3200 || h >= 2000 => "4K",
        (w, h) if w >= 1800 || h >= 1000 => "1080p",
        (w, h) if w >= 1200 || h >= 700 => "720p",
        (0, 0) => return source.name.clone(),
        _ => "SD",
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

/// `French · E-AC-3 5.1`, as the player's panel names it.
pub fn audio_label(track: &AudioTrack) -> String {
    tracks::label(&Track {
        id: i64::from(track.index),
        kind: TrackKind::Audio,
        title: track.title.clone(),
        language: track.language.clone(),
        codec: track.codec.clone(),
        channels: track.channels,
        forced: false,
        external: false,
        selected: false,
    })
}

/// `None`, `French · SRT · forced`, `English · SRT · external file`.
pub fn subtitle_label(track: Option<&SubtitleTrack>) -> String {
    let Some(track) = track else {
        return "None".to_string();
    };
    tracks::label(&Track {
        id: i64::from(track.index),
        kind: TrackKind::Subtitle,
        title: track.title.clone(),
        language: track.language.clone(),
        codec: track.codec.clone(),
        channels: None,
        forced: track.forced,
        external: track.external,
        selected: false,
    })
}

/// What a person's disc shows without a photo: the first letter of the first and the last
/// word of the name, `PM` for Paul Mercier.
pub fn initials(name: &str) -> String {
    let mut words = name.split_whitespace();
    let first = words.next();
    let last = words.next_back();
    first
        .into_iter()
        .chain(last)
        .filter_map(|word| word.chars().next())
        .flat_map(char::to_uppercase)
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::fake::{self, FILM, FakeServer, PLAY_SESSION};
    use crate::fallback::played::{panel, played};
    use crate::player::Player;
    use crate::player::fake::{Call, FakePlayer};

    fn detail() -> FilmDetail {
        FakeServer::new(3, false)
            .film(&ItemId(FILM.into()))
            .unwrap()
    }

    fn load(plan: &Plan) -> Call {
        let server = FakeServer::new(3, false);
        let playback = server.play(&plan.film, &plan.source).unwrap();
        assert_eq!(playback.session.0, PLAY_SESSION);
        let externals = plan.externals(&playback);
        let mut player = FakePlayer::default();
        player.load(plan.media(&playback, &externals)).unwrap();
        player.calls.borrow()[0].clone()
    }

    #[test]
    fn resume_starts_where_the_viewer_stopped() {
        let detail = detail();
        let plan = plan(
            &detail.film,
            &detail.versions,
            &Choices::new(&detail.versions),
            From::Resume,
        )
        .unwrap();
        assert_eq!(plan.start, Duration::from_secs(72 * 60));
        let Call::Load { start, .. } = load(&plan) else {
            panic!("not a load");
        };
        assert_eq!(start, 72. * 60.);
    }

    #[test]
    fn from_the_beginning_starts_at_zero() {
        let detail = detail();
        let plan = plan(
            &detail.film,
            &detail.versions,
            &Choices::new(&detail.versions),
            From::Beginning,
        )
        .unwrap();
        let Call::Load { start, .. } = load(&plan) else {
            panic!("not a load");
        };
        assert_eq!(start, 0.);
    }

    #[test]
    fn a_film_never_started_resumes_at_the_beginning() {
        let mut detail = detail();
        detail.film.resume = None;
        let plan = plan(
            &detail.film,
            &detail.versions,
            &Choices::new(&detail.versions),
            From::Resume,
        )
        .unwrap();
        assert_eq!(plan.start, Duration::ZERO);
    }

    fn shown(choices: &Choices) -> (usize, Option<i32>, Option<i32>) {
        (choices.version, choices.audio, choices.subtitle)
    }

    #[test]
    fn the_servers_indexes_are_used() {
        let detail = detail();
        // The fake server starts the first version with English audio and the full French
        // subtitles.
        assert_eq!(
            shown(&Choices::new(&detail.versions)),
            (0, Some(2), Some(4))
        );
    }

    #[test]
    fn a_version_change_takes_its_own_indexes() {
        let detail = detail();
        let mut choices = Choices::new(&detail.versions);
        choices.set_version(&detail.versions, 1);
        assert_eq!(shown(&choices), (1, Some(1), Some(2)));
    }

    #[test]
    fn a_missing_index_falls_back_to_the_default_audio_and_no_subtitles() {
        let mut detail = detail();
        detail.versions[0].default_audio = None;
        detail.versions[0].default_subtitle = None;
        assert_eq!(shown(&Choices::new(&detail.versions)), (0, Some(1), None));
    }

    #[test]
    fn a_wrong_index_falls_back_to_the_default_audio_and_no_subtitles() {
        let mut detail = detail();
        detail.versions[0].default_audio = Some(9);
        detail.versions[0].default_subtitle = Some(Some(9));
        assert_eq!(shown(&Choices::new(&detail.versions)), (0, Some(1), None));
    }

    #[test]
    fn no_subtitles_from_the_server_turns_them_off() {
        let mut detail = detail();
        detail.versions[0].default_subtitle = Some(None);
        assert_eq!(shown(&Choices::new(&detail.versions)), (0, Some(2), None));
    }

    #[test]
    fn resuming_from_the_film_page_keeps_the_last_subtitle() {
        let server = std::sync::Arc::new(FakeServer::new(3, false));
        let film = ItemId(FILM.into());
        let detail = server.film(&film).unwrap();
        let first = plan(
            &detail.film,
            &detail.versions,
            &Choices::new(&detail.versions),
            From::Resume,
        )
        .unwrap();
        assert_eq!(first.subtitle_index, Some(4), "the server's choice");
        // The forced French subtitles, mpv's first embedded one, picked in the panel.
        played(&server, &first, 600., panel(Some(1)));

        let detail = server.film(&film).unwrap();
        let again = plan(
            &detail.film,
            &detail.versions,
            &Choices::new(&detail.versions),
            From::Resume,
        )
        .unwrap();
        assert_eq!(again.start, Duration::from_secs(600));
        assert_eq!(
            (again.audio_index, again.subtitle_index),
            (Some(2), Some(3))
        );
    }

    #[test]
    fn a_missing_last_track_falls_back_to_its_language() {
        let mut detail = detail();
        // Last played with English audio and the forced French subtitles, which the 1080p
        // version does not have under the same indexes: there the server falls back to its own
        // choice, French audio and English subtitles.
        detail.versions[0].default_subtitle = Some(Some(3));
        let other = &mut detail.versions[1];
        other.audio = vec![
            fake::audio(1, "fre", "aac", 2, true),
            fake::audio(6, "eng", "aac", 2, false),
        ];
        other.subtitles = vec![
            fake::subtitle(2, "eng", "subrip", false, false),
            fake::subtitle(7, "fre", "subrip", false, false),
            fake::subtitle(8, "fre", "subrip", true, false),
        ];
        other.default_audio = Some(1);
        other.default_subtitle = Some(Some(2));
        let mut choices = Choices::new(&detail.versions);
        assert_eq!(shown(&choices), (0, Some(2), Some(3)));
        choices.set_version(&detail.versions, 1);
        assert_eq!(
            shown(&choices),
            (1, Some(6), Some(8)),
            "the same languages, forced"
        );
    }

    #[test]
    fn a_chip_choice_wins() {
        let detail = detail();
        let mut choices = Choices::new(&detail.versions);
        choices.choose_audio(&detail.versions, Some(1));
        choices.choose_subtitle(&detail.versions, Some(3));
        let plan = plan(&detail.film, &detail.versions, &choices, From::Resume).unwrap();
        assert_eq!((plan.audio_index, plan.subtitle_index), (Some(1), Some(3)));
    }

    #[test]
    fn tracks_chosen_on_the_detail_page_reach_the_player() {
        let detail = detail();
        let mut choices = Choices::new(&detail.versions);
        // The English TrueHD track, the second audio track of the file; the full French ASS,
        // the second embedded subtitle.
        choices.audio = Some(2);
        choices.subtitle = Some(4);
        let plan = plan(&detail.film, &detail.versions, &choices, From::Resume).unwrap();
        let Call::Load {
            audio,
            subtitle,
            externals,
            ..
        } = load(&plan)
        else {
            panic!("not a load");
        };
        assert_eq!(audio, Some(2));
        assert_eq!(subtitle, FirstSubtitle::Track(2));
        assert_eq!(
            externals,
            [(
                "English · SRT · external file".to_string(),
                Some("eng".to_string())
            )]
        );
        assert_eq!((plan.audio_index, plan.subtitle_index), (Some(2), Some(4)));
    }

    #[test]
    fn an_external_subtitle_chosen_on_the_detail_page_is_shown_first() {
        let detail = detail();
        let mut choices = Choices::new(&detail.versions);
        choices.subtitle = Some(5);
        let plan = plan(&detail.film, &detail.versions, &choices, From::Resume).unwrap();
        let Call::Load { subtitle, .. } = load(&plan) else {
            panic!("not a load");
        };
        assert_eq!(subtitle, FirstSubtitle::External(0));
    }

    #[test]
    fn the_conversion_keeps_the_tracks_chosen_for_the_server_and_the_external_file_for_the_player()
    {
        let server = FakeServer::new(3, false);
        let detail = server.film(&ItemId(FILM.into())).unwrap();
        let mut choices = Choices::new(&detail.versions);
        choices.audio = Some(2);
        choices.subtitle = Some(4);
        let embedded = plan(&detail.film, &detail.versions, &choices, From::Resume).unwrap();
        let from = Duration::from_secs(4321);
        let request = embedded.transcode_request(from);
        assert_eq!(
            request,
            TranscodeRequest {
                film: embedded.film.clone(),
                source: embedded.source.clone(),
                start: from,
                audio_track: Some(2),
                subtitle_track: Some(4),
                max_bitrate: None,
            }
        );
        let opened = server.transcode(&request).unwrap();
        let converted = embedded.converted(from, &opened);
        assert_eq!(converted.start, from);
        assert_eq!(converted.audio, None);
        assert_eq!(converted.audio_index, Some(2), "still reported");
        // The server extracted the chosen subtitle into a file: the player adds it and shows it.
        assert_eq!(converted.subtitle, FirstShown::External(4));
        let externals = converted.externals(&opened);
        let media = converted.media(&opened, &externals);
        let shown = opened
            .external_subtitles
            .iter()
            .position(|e| e.index == 4)
            .unwrap();
        assert_eq!(media.subtitle, FirstSubtitle::External(shown));
        assert_eq!(externals[shown].language, Some("fre"));

        // Drawn into the picture by the server: nothing for the player to show.
        let drawn = Playback {
            external_subtitles: Vec::new(),
            ..opened
        };
        assert_eq!(embedded.converted(from, &drawn).subtitle, FirstShown::Off);

        choices.subtitle = Some(5);
        let external = plan(&detail.film, &detail.versions, &choices, From::Resume).unwrap();
        let request = external.transcode_request(from);
        assert_eq!(request.subtitle_track, None);
        let opened = server.transcode(&request).unwrap();
        assert_eq!(
            external.converted(from, &opened).subtitle,
            FirstShown::External(5)
        );
    }

    #[test]
    fn no_subtitles_chosen_turns_them_off() {
        let detail = detail();
        let mut choices = Choices::new(&detail.versions);
        choices.choose_subtitle(&detail.versions, None);
        let plan = plan(&detail.film, &detail.versions, &choices, From::Resume).unwrap();
        let Call::Load { subtitle, .. } = load(&plan) else {
            panic!("not a load");
        };
        assert_eq!(subtitle, FirstSubtitle::Off);
    }

    #[test]
    fn the_version_chosen_is_the_one_played_with_its_own_tracks() {
        let detail = detail();
        let mut choices = Choices::new(&detail.versions);
        choices.subtitle = Some(5);
        choices.set_version(&detail.versions, 1);
        assert_eq!((choices.audio, choices.subtitle), (Some(1), Some(2)));
        let plan = plan(&detail.film, &detail.versions, &choices, From::Resume).unwrap();
        assert_eq!(plan.source, MediaSourceId("source-1080".into()));
    }

    #[test]
    fn the_watched_toggle_marks_and_unmarks_the_film_on_the_server() {
        let server = FakeServer::new(3, false);
        let film = server.film(&ItemId(FILM.into())).unwrap().film;
        let watched = toggle_watched(&server, &film).unwrap();
        assert!(watched.watched);
        assert_eq!(watched.resume, None);
        assert_eq!(play_label(&watched), "Play");
        let unwatched = toggle_watched(&server, &watched).unwrap();
        assert!(!unwatched.watched);
        assert_eq!(
            server.state.lock().unwrap().record.watched,
            [(film.id.clone(), true), (film.id.clone(), false)]
        );
    }

    #[test]
    fn the_play_button_says_where_it_resumes() {
        let detail = detail();
        assert_eq!(play_label(&detail.film), "Resume from 1h 12m");
        let mut film = detail.film.clone();
        film.resume = None;
        assert_eq!(play_label(&film), "Play");
        film.resume = Some(Duration::from_secs(42));
        assert_eq!(play_label(&film), "Resume from 42s");
    }

    #[test]
    fn a_short_duration_drops_the_minutes_of_a_whole_hour() {
        let secs = |seconds| short_duration(Duration::from_secs(seconds));
        assert_eq!(secs(42), "42s");
        assert_eq!(secs(47 * 60), "47m");
        assert_eq!(secs(2 * 3600), "2h");
        assert_eq!(secs(2 * 3600 + 11 * 60), "2h 11m");
    }

    #[test]
    fn the_page_says_year_rating_runtime_genres_and_age() {
        let text = |text: &str| Fact::Text(text.into());
        assert_eq!(
            meta(&detail()),
            [
                text("2025"),
                text("★ 6.0"),
                text("2h 11m"),
                Fact::Genres(vec!["Drame".into(), "Aventure".into()]),
                text("12+")
            ]
        );
    }

    #[test]
    fn the_chips_name_the_version_and_the_tracks() {
        let versions = crate::fake::versions();
        assert_eq!(version_label(&versions[0]), "4K HDR10");
        assert_eq!(version_label(&versions[1]), "1080p");
        assert_eq!(audio_label(&versions[0].audio[0]), "French · E-AC-3 5.1");
        assert_eq!(subtitle_label(None), "None");
        assert_eq!(
            subtitle_label(Some(&versions[0].subtitles[0])),
            "French · SRT · forced"
        );
    }

    #[test]
    fn a_started_film_says_what_is_left_and_how_far() {
        let film = detail().film;
        assert_eq!(time_left(&film).as_deref(), Some("59m left"));
        let progress = progress(&film).unwrap();
        assert!((progress - 72. / 131.).abs() < 1e-4, "{progress}");
    }

    #[test]
    fn a_person_without_a_photo_shows_their_initials() {
        assert_eq!(initials("Paul Mercier"), "PM");
        assert_eq!(initials("Zoé"), "Z");
        assert_eq!(initials("élise de la Fabre"), "ÉF");
        assert_eq!(initials("  "), "");
    }
}
