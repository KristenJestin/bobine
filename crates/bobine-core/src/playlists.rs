//! The rules of a playlist that hold for every app: what a refused change says, what a series put
//! in says, which posters a playlist's card shows, whether a playlist holds a title. The desktop's
//! Lists (#60) and the phone's (#237) use them as they are.

use crate::provider::{ImageRef, ItemId, PlaylistEntry, ProviderError};

/// What an app says when the server did not take a change of a playlist.
pub const FAILED: &str = "The playlist could not be changed.";
/// What it says when the server answers that this user may not change it.
pub const FORBIDDEN: &str = "You can't change this playlist.";

/// Why a change of a playlist did not take, for the viewer.
pub fn refusal(error: &ProviderError) -> &'static str {
    match error {
        ProviderError::Forbidden => FORBIDDEN,
        _ => FAILED,
    }
}

/// What the menu says once a series went in, as its episodes; nothing for a movie or an
/// episode, whatever the server counted.
pub fn added(series: bool, count: usize) -> Option<String> {
    (series && count > 1).then(|| format!("Added {count} episodes."))
}

/// How many posters a card's mosaic shows: two by two.
pub const MOSAIC: usize = 4;

/// The posters a card's mosaic shows: those of its first titles that have one, four at most.
pub fn mosaic<'a>(posters: impl IntoIterator<Item = Option<&'a ImageRef>>) -> Vec<ImageRef> {
    posters
        .into_iter()
        .flatten()
        .take(MOSAIC)
        .cloned()
        .collect()
}

/// The posters of a playlist's card: an episode shows its series' poster.
pub fn playlist_mosaic(entries: &[PlaylistEntry]) -> Vec<ImageRef> {
    mosaic(entries.iter().map(|entry| entry.poster.as_ref()))
}

/// Whether `entries` hold `item` itself. A series is never held: it goes in as its episodes,
/// and one of them in a playlist does not put the series there.
pub fn holds(entries: &[PlaylistEntry], item: &ItemId) -> bool {
    entries.iter().any(|entry| entry.title.id() == item)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::provider::ImageKind;

    #[test]
    fn a_refusal_says_you_cant_change_this_playlist_on_a_403() {
        assert_eq!(
            refusal(&ProviderError::Forbidden),
            "You can't change this playlist."
        );
        assert_eq!(refusal(&ProviderError::Server(500)), FAILED);
        assert_eq!(refusal(&ProviderError::NotFound), FAILED);
    }

    fn image(of: &str) -> ImageRef {
        ImageRef {
            item: ItemId(of.into()),
            kind: ImageKind::Primary,
            tag: "t".into(),
        }
    }

    #[test]
    fn the_mosaic_shows_the_first_four_posters_skipping_the_titles_without_one() {
        let posters = [
            Some(image("a")),
            None,
            Some(image("b")),
            Some(image("c")),
            Some(image("d")),
            Some(image("e")),
        ];
        let shown = mosaic(posters.iter().map(Option::as_ref));
        assert_eq!(shown, ["a", "b", "c", "d"].map(image));
        assert!(mosaic([None, None]).is_empty());
    }
}
