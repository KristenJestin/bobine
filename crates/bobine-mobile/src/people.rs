//! A person's page (#240): what a face of a cast, or a director's name, opens. Their films then
//! their series on this server, the newest first, as the desktop's person page lists them
//! (`bobine_core`'s `person_titles`). The name and the photo are the face's: the page does not ask
//! for them again.

use bobine_core::provider::ItemId;

use crate::browse::{card_of_film, card_of_series_hit};
use crate::{Card, Core, MobileError};

/// What a person took part in on this server, the newest first.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct PersonPage {
    pub films: Vec<Card>,
    pub series: Vec<Card>,
}

#[uniffi::export]
impl Core {
    /// The films and the series `person` took part in, the newest first.
    pub fn person(&self, person: String) -> Result<PersonPage, MobileError> {
        let found = self.signed_in()?.person_titles(&ItemId(person))?;
        Ok(PersonPage {
            films: found.films.iter().map(card_of_film).collect(),
            series: found.series.iter().map(card_of_series_hit).collect(),
        })
    }
}
