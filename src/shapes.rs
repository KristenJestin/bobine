//! A page's shape while it waits for its content: nothing for a short moment, so that a page
//! ready soon flashes nothing; then its shape in grey, fading in and breathing slowly; and when
//! the content comes, the shape goes and the content fades in, in place. One breath for the
//! whole window, read from one clock; once the page is here nothing asks for frames.
//!
//! The time is given, never read here, so that the tests do not wait.

use std::f32::consts::TAU;
use std::time::{Duration, Instant};

use crate::motion;
use crate::navigation::Screen;

/// A page and how deep it is: another film page over a film page is another page.
pub type Page = (Screen, usize);

/// How long a page waits before its shape shows: one ready sooner shows none.
pub const AFTER: Duration = Duration::from_millis(150);
/// One way of the breath, out or in (the phone's, `Pieces.kt`).
const BREATH: Duration = Duration::from_millis(800);
/// How much the shape shows at the bottom and the top of its breath.
const LOW: f32 = 0.35;
const HIGH: f32 = 0.8;
/// How much it shows when the animations are reduced: still, halfway.
const STILL: f32 = (LOW + HIGH) / 2.;

pub struct Shapes {
    /// The animations are reduced: the shapes do not breathe.
    still: bool,
    /// The page drawn in this frame, and whether it waited.
    page: Page,
    asked: bool,
    /// The page waiting for its content, since when.
    waiting: Option<(Page, Instant)>,
    /// The page whose shape gave way to its content, and when: the content fades in from there.
    arrived: Option<(Page, Instant)>,
    /// The harness photographs the shapes: every page draws its own, whatever it holds.
    #[cfg(any(test, feature = "harness"))]
    held: bool,
}

impl Shapes {
    pub fn new(still: bool) -> Self {
        Self {
            still,
            page: (Screen::Login, 0),
            asked: false,
            waiting: None,
            arrived: None,
            #[cfg(any(test, feature = "harness"))]
            held: false,
        }
    }

    /// The page `page` is about to be drawn.
    pub fn begin(&mut self, page: Page) {
        self.page = page;
        self.asked = false;
    }

    /// The page drawn waits for its content: how much its shape shows at `now`, or `None`
    /// while it is too early to show one.
    pub fn wait(&mut self, now: Instant) -> Option<f32> {
        self.asked = true;
        let since = match self.waiting {
            Some((page, since)) if page == self.page => since,
            _ => {
                self.waiting = Some((self.page, now));
                self.arrived = None;
                now
            }
        };
        let shown = now.saturating_duration_since(since).checked_sub(AFTER)?;
        let fade = motion::ease_out(shown.as_secs_f32() / motion::quick().as_secs_f32());
        Some(fade * self.breath(shown))
    }

    /// How much the shape shows `shown` after it came: from low to high and back.
    fn breath(&self, shown: Duration) -> f32 {
        if self.still {
            return STILL;
        }
        let turn = shown.as_secs_f32() / (2. * BREATH.as_secs_f32());
        LOW + (HIGH - LOW) * (0.5 - 0.5 * (TAU * turn).cos())
    }

    /// The page drawn: how much of it shows at `now`. Its content fades in when it takes the
    /// place of a shape that was seen, and shows at once otherwise.
    pub fn end(&mut self, now: Instant) -> f32 {
        if self.asked {
            return 1.;
        }
        if let Some((page, since)) = self.waiting.take()
            && page == self.page
            && now.saturating_duration_since(since) >= AFTER
        {
            self.arrived = Some((page, now));
        }
        match self.arrived {
            Some((page, at)) if page == self.page => {
                let t =
                    now.saturating_duration_since(at).as_secs_f32() / motion::page().as_secs_f32();
                if t >= 1. {
                    self.arrived = None;
                }
                motion::ease_out(t)
            }
            _ => {
                self.arrived = None;
                1.
            }
        }
    }

    /// The window needs another frame: a shape waits to show, fades in or breathes, or a
    /// content fades in.
    pub fn moving(&self, now: Instant) -> bool {
        let waiting = self.waiting.is_some_and(|(_, since)| {
            !self.still || now.saturating_duration_since(since) < AFTER + motion::quick()
        });
        let arriving = self
            .arrived
            .is_some_and(|(_, at)| now.saturating_duration_since(at) < motion::page());
        waiting || arriving
    }

    /// Every page draws its shape (the harness's `--shapes`).
    pub fn held(&self) -> bool {
        #[cfg(any(test, feature = "harness"))]
        return self.held;
        #[cfg(not(any(test, feature = "harness")))]
        false
    }

    #[cfg(any(test, feature = "harness"))]
    pub fn hold(&mut self) {
        self.held = true;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const HOME: Page = (Screen::Home, 0);
    const FILM: Page = (Screen::FilmDetail, 1);

    fn ms(start: Instant, n: u64) -> Instant {
        start + Duration::from_millis(n)
    }

    /// One frame of the page `page`, waiting or not: how much its shape and its content show.
    fn frame(shapes: &mut Shapes, page: Page, waits: bool, now: Instant) -> (Option<f32>, f32) {
        shapes.begin(page);
        let shape = if waits { shapes.wait(now) } else { None };
        (shape, shapes.end(now))
    }

    #[test]
    fn a_page_ready_within_a_short_moment_shows_no_shape() {
        let t = Instant::now();
        let mut shapes = Shapes::new(false);
        for n in [0, 50, 100, 149] {
            assert_eq!(
                frame(&mut shapes, FILM, true, ms(t, n)).0,
                None,
                "at {n} ms"
            );
        }
        // It is here: it shows at once, no fade, and asks for nothing more.
        assert_eq!(frame(&mut shapes, FILM, false, ms(t, 149)), (None, 1.));
        assert!(!shapes.moving(ms(t, 149)));
    }

    #[test]
    fn a_page_late_shows_its_shape_fading_in_then_breathing() {
        let t = Instant::now();
        let mut shapes = Shapes::new(false);
        assert_eq!(frame(&mut shapes, HOME, true, t).0, None);
        let level = |shapes: &mut Shapes, n| frame(shapes, HOME, true, ms(t, n)).0.unwrap();
        let levels: Vec<f32> = [150, 200, 250, 310].map(|n| level(&mut shapes, n)).into();
        assert_eq!(levels[0], 0.);
        assert!(levels.windows(2).all(|w| w[0] < w[1]), "{levels:?}");
        // Faded in, it breathes: out at the top, back to the bottom, out again.
        let top = level(&mut shapes, 150 + 800);
        let bottom = level(&mut shapes, 150 + 1600);
        assert!((top - HIGH).abs() < 1e-3, "{top}");
        assert!((bottom - LOW).abs() < 1e-3, "{bottom}");
        assert!(level(&mut shapes, 150 + 2000) > bottom);
        assert!(shapes.moving(ms(t, 150 + 2000)));
    }

    #[test]
    fn nothing_moves_when_the_content_comes_it_fades_in_in_place() {
        let t = Instant::now();
        let mut shapes = Shapes::new(false);
        frame(&mut shapes, FILM, true, t);
        assert!(frame(&mut shapes, FILM, true, ms(t, 400)).0.is_some());
        // The content's first frame: the shape is gone, the content shows nothing yet.
        let (shape, content) = frame(&mut shapes, FILM, false, ms(t, 500));
        assert_eq!((shape, content), (None, 0.));
        let levels: Vec<f32> = [540, 600, 680, 720]
            .map(|n| frame(&mut shapes, FILM, false, ms(t, n)).1)
            .into();
        assert!(levels.windows(2).all(|w| w[0] <= w[1]), "{levels:?}");
        assert!(0. < levels[0] && levels[0] < 1., "{levels:?}");
        assert_eq!(levels[3], 1.);
    }

    #[test]
    fn no_frame_is_asked_once_the_page_is_here() {
        let t = Instant::now();
        let mut shapes = Shapes::new(false);
        frame(&mut shapes, HOME, true, t);
        assert!(shapes.moving(ms(t, 100)), "waiting to show its shape");
        frame(&mut shapes, HOME, true, ms(t, 400));
        assert!(shapes.moving(ms(t, 400)), "breathing");
        frame(&mut shapes, HOME, false, ms(t, 500));
        assert!(shapes.moving(ms(t, 600)), "the content fading in");
        frame(&mut shapes, HOME, false, ms(t, 720));
        assert!(!shapes.moving(ms(t, 720)));
        assert!(!shapes.moving(ms(t, 60_000)));
        // Another page drawn ready at once asks for nothing either.
        frame(&mut shapes, FILM, false, ms(t, 800));
        assert!(!shapes.moving(ms(t, 800)));
    }

    #[test]
    fn the_breath_stops_when_the_animations_are_reduced() {
        let t = Instant::now();
        let mut shapes = Shapes::new(true);
        frame(&mut shapes, HOME, true, t);
        let faded_in = 150 + motion::quick().as_millis() as u64;
        let levels: Vec<f32> = [faded_in, faded_in + 400, faded_in + 800, faded_in + 5000]
            .map(|n| frame(&mut shapes, HOME, true, ms(t, n)).0.unwrap())
            .into();
        assert!(levels.iter().all(|level| *level == STILL), "{levels:?}");
        assert!(
            !shapes.moving(ms(t, faded_in)),
            "a still shape asks no frame"
        );
    }

    #[test]
    fn one_breath_for_the_whole_window() {
        // Two pages of the window waiting one after the other: the second's shape waits its own
        // short moment, the clock that asks the frames is the window's one.
        let t = Instant::now();
        let mut shapes = Shapes::new(false);
        frame(&mut shapes, HOME, true, t);
        assert!(frame(&mut shapes, HOME, true, ms(t, 400)).0.is_some());
        assert_eq!(frame(&mut shapes, FILM, true, ms(t, 450)).0, None);
        assert!(frame(&mut shapes, FILM, true, ms(t, 600)).0.is_some());
        frame(&mut shapes, FILM, false, ms(t, 700));
        frame(&mut shapes, FILM, false, ms(t, 1000));
        assert!(!shapes.moving(ms(t, 1000)), "nothing left breathing");
    }

    #[test]
    fn a_page_ready_after_its_shape_showed_then_waiting_again_waits_its_short_moment() {
        let t = Instant::now();
        let mut shapes = Shapes::new(false);
        frame(&mut shapes, FILM, true, t);
        frame(&mut shapes, FILM, true, ms(t, 400));
        frame(&mut shapes, FILM, false, ms(t, 500));
        frame(&mut shapes, FILM, false, ms(t, 800));
        assert_eq!(frame(&mut shapes, FILM, true, ms(t, 900)).0, None);
    }
}
