//! Which version of the next episode goes on with the one playing: the desktop and the phone
//! start it by the same rule.

use super::MediaSource;

/// `4K`, `1080p`, `720p`, `SD`: the definition of a version's picture; none when the server did
/// not say its size.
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

/// The version of the next episode that goes on with `playing`, among its `versions`: the one of
/// the same name, else one of the same definition (`4K`, `1080p`), else the server's first.
pub fn kept_version<'a>(
    playing: &MediaSource,
    versions: &'a [MediaSource],
) -> Option<&'a MediaSource> {
    let definition = definition(playing);
    versions
        .iter()
        .find(|v| v.name == playing.name)
        .or_else(|| {
            definition.and_then(|d| versions.iter().find(|v| self::definition(v) == Some(d)))
        })
        .or(versions.first())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::provider::{MediaSourceId, VideoRange};

    /// A version `name` of a picture `width` by `height`, SDR.
    fn version(name: &str, width: u32, height: u32) -> MediaSource {
        let mut source = crate::fake::versions().remove(1);
        source.id = MediaSourceId(format!("{name} {width}x{height}"));
        source.name = name.into();
        let video = source.video.as_mut().unwrap();
        (video.width, video.height) = (Some(width), Some(height));
        source
    }

    #[test]
    fn the_next_episode_keeps_the_version_of_the_same_name() {
        let playing = version("2160p", 3840, 2160);
        let next = [version("Remux", 3840, 2160), version("2160p", 3840, 2160)];
        assert_eq!(
            kept_version(&playing, &next).map(|v| &v.name[..]),
            Some("2160p")
        );
    }

    #[test]
    fn without_its_name_the_next_episode_keeps_the_definition() {
        let mut playing = version("Tidewater S02E01 - 4K", 3840, 1600);
        playing.video.as_mut().unwrap().range = VideoRange::Hdr10;
        let next = [
            version("Tidewater S02E02 - 1080p", 1920, 1080),
            version("Tidewater S02E02 - 4K", 3840, 2160),
        ];
        assert_eq!(
            kept_version(&playing, &next).map(|v| &v.name[..]),
            Some("Tidewater S02E02 - 4K"),
            "the 4K playing is not followed by the 4K"
        );
    }

    #[test]
    fn with_neither_the_next_episode_plays_the_servers_first() {
        let playing = version("Tidewater S02E01 - 720p", 1280, 720);
        let next = [version("1080p", 1920, 1080), version("2160p", 3840, 2160)];
        assert_eq!(
            kept_version(&playing, &next).map(|v| &v.name[..]),
            Some("1080p")
        );
        assert_eq!(kept_version(&playing, &[]), None);
    }

    #[test]
    fn a_picture_of_no_known_size_has_no_definition() {
        let mut source = version("Unknown", 0, 0);
        assert_eq!(definition(&source), None);
        source.video = None;
        assert_eq!(definition(&source), None);
        assert_eq!(definition(&version("Old", 720, 576)), Some("SD"));
    }
}
