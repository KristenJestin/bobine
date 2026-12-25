//! Bobine's mark as the desktop's loading (#361): its poses and its drawing, still to come.

#![allow(dead_code, reason = "a stub for the tests")]

use std::time::{Duration, Instant};

use gpui_kit::Rgba;

#[derive(Clone, Debug, PartialEq)]
pub struct Pose {
    pub start: f32,
    pub sweep: f32,
    pub ball: Option<f32>,
    pub ball_size: f32,
    pub holes_turn: f32,
    pub holes: [f32; 3],
    pub holes_alpha: [f32; 3],
    pub ring: f32,
    pub alpha: f32,
}

impl Default for Pose {
    fn default() -> Self {
        Self {
            start: 0.,
            sweep: 0.,
            ball: None,
            ball_size: 0.,
            holes_turn: 0.,
            holes: [0.; 3],
            holes_alpha: [0.; 3],
            ring: 0.,
            alpha: 0.,
        }
    }
}

pub const MARK_ARC: f32 = 250.;
pub const LOST_STILL_S: f32 = 3.5;
const CLIMB_S: f32 = 0.5;
pub const MARK_AFTER: Duration = Duration::from_millis(400);
pub const OPENING_STEPS: usize = 3;
pub const OPENING_END: Duration = Duration::from_millis(850);
pub const HOLE_SHARE: f32 = 58. / 96.;

pub struct Notch {
    pub turn: f32,
    pub swell: f32,
}

pub fn notch(_seconds: f32) -> Notch {
    Notch {
        turn: 0.,
        swell: 0.,
    }
}

pub fn waiting_pose(_seconds: f32) -> Pose {
    Pose::default()
}

pub fn progress_pose(_seconds: f32, _progress: f32) -> Pose {
    Pose::default()
}

pub fn filling_pose(_seconds: f32, _progress: f32) -> Pose {
    Pose::default()
}

pub fn filled_pose(_progress: f32) -> Pose {
    Pose::default()
}

pub fn lit(_progress: f32) -> [f32; 3] {
    [0.; 3]
}

pub fn lost_pose(_seconds: f32, _sweep: f32) -> Pose {
    Pose::default()
}

pub fn settled(_seconds: f32) -> bool {
    false
}

pub fn back_pose(_seconds: f32) -> Pose {
    Pose::default()
}

pub fn unreachable_pose(_asking: bool, _seconds: Option<f32>) -> Pose {
    Pose::default()
}

pub fn unreachable_moves(_asking: bool, _seconds: f32) -> bool {
    false
}

pub fn opening_progress(_seconds: f32, _done: &[Option<f32>; OPENING_STEPS]) -> f32 {
    0.
}

pub fn smooth_opening(_seconds: f32, _done: &[Option<f32>; OPENING_STEPS]) -> f32 {
    0.
}

pub fn opening_pose(_seconds: f32, _done: &[Option<f32>; OPENING_STEPS]) -> Pose {
    Pose::default()
}

pub fn opening_still(_steps: usize) -> Pose {
    Pose::default()
}

pub struct OpeningEnd {
    pub pose: Pose,
    pub open: f32,
    pub going: f32,
}

pub fn opening_end(
    _seconds: f32,
    _since_ready: f32,
    _done: &[Option<f32>; OPENING_STEPS],
) -> OpeningEnd {
    OpeningEnd {
        pose: Pose::default(),
        open: 0.,
        going: 0.,
    }
}

pub fn opening_mark_radius(_open: f32, _mark: f32, _reach: f32) -> f32 {
    0.
}

pub struct Reeling;

impl Reeling {
    pub fn new(_reduced: bool) -> Self {
        Self
    }

    pub fn reduced(&self) -> bool {
        false
    }

    pub fn new_frame(&mut self) {}

    pub fn seconds(&mut self, _key: &str, _now: Instant) -> Option<f32> {
        None
    }
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Round {
    pub x: f32,
    pub y: f32,
    pub radius: f32,
    pub width: Option<f32>,
    pub color: Rgba,
}

pub fn rounds(_pose: &Pose, _side: f32) -> Vec<Round> {
    Vec::new()
}

#[cfg(test)]
mod tests {
    use super::*;

    const NONE: [Option<f32>; OPENING_STEPS] = [None; OPENING_STEPS];

    fn near(found: f32, wanted: f32, within: f32, what: &str) {
        assert!(
            (found - wanted).abs() <= within,
            "{what}: {found}, not {wanted}"
        );
    }

    fn rounded(values: [f32; 3]) -> [f32; 3] {
        values.map(|value| (value * 1000.).round() / 1000.)
    }

    /// Frames drawn 60 a second from 0: how many asked for the next one before one did not.
    fn frames_asked(moves: impl Fn(f32) -> bool) -> usize {
        (0..60 * 600)
            .take_while(|frame| moves(*frame as f32 / 60.))
            .count()
    }

    #[test]
    fn the_poses_are_the_phones() {
        // From the phone's own tests: `ReelTest.kt`, `ReelPosesTest.kt` and `PlayerReelTest.kt`
        // (apps/android/app/src/test/java/org/bobine/app/).
        near(notch(0.).turn, 0., 0.001, "a notch at 0");
        near(
            notch(0.85 * 0.55).turn,
            120.,
            0.01,
            "a notch reached at 55 % of 0.85 s",
        );
        assert!(notch(0.85 * 0.385).turn > 125., "a notch overshoots");
        near(notch(0.8).turn, 120., 0.01, "held to the next notch");
        near(notch(0.85 * 1.55).turn, 240., 0.01, "the second notch");
        near(notch(0.85 * 0.25).swell, 1., 0.001, "the holes swell");
        near(notch(0.85 * 0.5).swell, 0., 0.001, "then no longer");
        let first = waiting_pose(0.);
        near(first.start, -90., 0.001, "waiting starts at the top");
        near(first.sweep, 24., 0.001, "waiting at its shortest");
        let half = waiting_pose(0.75);
        near(half.sweep, 274., 0.001, "waiting at its longest");
        near(half.start, -90. + 0.75 * 70., 0.001, "70 degrees a second");
        near(progress_pose(0., 0.43).sweep, 154.8, 0.001, "a progress");
        assert_eq!(rounded(lit(0.)), [0.22; 3], "all dim at the start");
        assert_eq!(
            rounded(lit(0.4)),
            [1., 0.22, 0.22],
            "the first lit past a third"
        );
        assert_eq!(rounded(lit(0.75)), [1., 1., 0.22], "the second past two");
        let lost = lost_pose(0., MARK_ARC);
        near(lost.sweep, 250., 0.001, "lost, from the mark's arc");
        near(
            lost.ball.unwrap_or(0.),
            160.,
            0.001,
            "lost, the ball at its head",
        );
        assert_eq!(lost.holes_alpha, [0.25; 3], "lost, the holes dimmed");
        near(
            lost_pose(0.45, MARK_ARC).sweep,
            0.,
            0.001,
            "lost, empty after 0.45 s",
        );
        let climbed = back_pose(CLIMB_S - 0.0001);
        near(climbed.ball.unwrap_or(0.), -90., 0.1, "back, up at the top");
        near(climbed.holes_alpha[0], 1., 0.001, "back, lit again");
        let waits = back_pose(CLIMB_S);
        near(
            waits.start + waits.sweep,
            -90.,
            0.001,
            "back, the arc's head at the ball",
        );
        near(waits.sweep, 24., 0.001, "back, then it waits");
        let step = [Some(0.), None, None];
        near(
            opening_progress(60., &step),
            1. / 3. + 0.2,
            0.001,
            "the creep",
        );
        near(
            opening_progress(60., &NONE),
            0.2,
            0.001,
            "the creep before the server",
        );
        near(
            opening_pose(0., &step).sweep,
            120.,
            0.01,
            "a first step done at once",
        );
        let done = [Some(0.), Some(1.), Some(2.)];
        near(
            opening_end(2.55, 0.55, &done).open,
            0.5,
            0.01,
            "the circle half open",
        );
        near(
            opening_mark_radius(1., 28., 1000.) * HOLE_SHARE,
            1000.,
            0.01,
            "the hole reaches the corners",
        );
    }

    #[test]
    fn a_downloading_title_has_its_arc_follow_the_progress_a_hole_lit_at_each_third() {
        let coming = filling_pose(0.85 * 0.6, 0.75);
        near(coming.sweep, 270., 0.01, "the arc is the progress");
        assert_eq!(
            coming
                .holes_alpha
                .map(|alpha| (alpha * 100.).round() / 100.),
            [1., 1., 0.22],
            "two holes lit"
        );
        near(
            coming.holes_turn,
            notch(0.85 * 0.6).turn,
            0.001,
            "the holes notch",
        );
        let lighting = filling_pose(0.85 * 0.6, 1. / 3. + 0.05);
        assert!(
            lighting.holes[0] > 1.2,
            "a hole swells as it lights: {lighting:?}"
        );
        near(lighting.holes[1], 1., 0.001, "the others keep their size");
    }

    #[test]
    fn a_film_opening_lights_a_hole_at_each_real_step() {
        // The server answered at once, the file loaded at 1.5 s, the picture ready at 2.6 s.
        let done = [Some(0.), Some(1.5), Some(2.6)];
        let first = opening_pose(1.4, &done);
        assert!(first.holes_alpha[0] > 0.9, "the server answered: {first:?}");
        assert!(
            first.holes_alpha[1] < 0.3,
            "the file is not loaded yet: {first:?}"
        );
        let second = opening_pose(2.5, &done);
        assert!(second.holes_alpha[1] > 0.9, "the file loaded: {second:?}");
        assert!(second.holes_alpha[2] < 0.3, "no picture yet: {second:?}");
        near(
            opening_pose(3.2, &done).sweep,
            360.,
            0.5,
            "the picture is ready",
        );
        // Between two steps the arc creeps, but never reaches the next.
        let one = [Some(0.), None, None];
        assert!(opening_progress(1., &one) > opening_progress(0.5, &one));
        assert!(
            opening_progress(60., &one) < 2. / 3.,
            "it lies about a step"
        );
        let glide = [Some(0.), Some(1.), None];
        assert!(
            smooth_opening(1.03, &glide) < opening_progress(1.03, &glide) - 0.05,
            "a step jumps"
        );
    }

    #[test]
    fn the_circle_opens_on_the_film_once_its_picture_is_ready() {
        let done = [Some(0.), Some(1.), Some(2.)];
        let start = opening_end(2., 0., &done);
        assert_eq!(start.open, 0., "open before its time");
        assert_eq!(start.going, 1.);
        near(
            opening_end(2.2, 0.2, &done).pose.sweep,
            360.,
            0.001,
            "the arc fills",
        );
        let gone = opening_end(2.3, 0.3, &done);
        assert_eq!(gone.pose.holes, [0.; 3], "the holes go");
        assert_eq!(gone.pose.ball_size, 0., "the ball goes");
        assert_eq!(gone.going, 0.);
        let whole = opening_end(2.85, OPENING_END.as_secs_f32(), &done);
        assert_eq!(whole.open, 1., "open whole at the end");
        near(
            opening_mark_radius(0., 28., 1000.),
            28.,
            0.01,
            "from the mark's size",
        );
    }

    #[test]
    fn the_server_lost_empties_the_arc_and_the_ball_swings_less_and_less_then_is_still() {
        // The bottom is 90 degrees: the ball passes it one way, then the other, less each time.
        let swings: Vec<f32> = (0..=350)
            .map(|at| {
                lost_pose(0.25 + at as f32 / 100., MARK_ARC)
                    .ball
                    .unwrap_or(0.)
                    - 90.
            })
            .collect();
        let peaks: Vec<f32> = swings
            .windows(3)
            .filter(|w| w[1].abs() >= w[0].abs() && w[1].abs() > w[2].abs())
            .map(|w| w[1].abs())
            .collect();
        assert!(peaks.len() > 2, "it swings more than twice: {peaks:?}");
        assert!(
            peaks.windows(2).all(|p| p[1] < p[0]),
            "less and less: {peaks:?}"
        );
        assert!(swings.iter().any(|s| *s < 0.) && swings.iter().any(|s| *s > 0.));
        assert_eq!(
            lost_pose(LOST_STILL_S, MARK_ARC).ball,
            Some(90.),
            "still at the bottom"
        );
        assert_eq!(lost_pose(LOST_STILL_S, MARK_ARC), lost_pose(60., MARK_ARC));
        assert!(!settled(LOST_STILL_S - 0.01));
        assert!(settled(LOST_STILL_S));
        assert_eq!(unreachable_pose(false, Some(0.)), lost_pose(0., MARK_ARC));
    }

    #[test]
    fn try_again_brings_the_ball_back_up_then_it_waits() {
        assert_eq!(
            unreachable_pose(true, Some(0.)).ball,
            Some(90.),
            "from the bottom"
        );
        assert_eq!(unreachable_pose(true, Some(0.)).sweep, 0.);
        near(
            unreachable_pose(true, Some(0.)).holes_alpha[0],
            0.25,
            0.001,
            "dimmed still",
        );
        near(
            unreachable_pose(true, Some(CLIMB_S + 1.)).sweep,
            waiting_pose(1.).sweep,
            0.001,
            "then it waits",
        );
        assert!(
            unreachable_moves(true, 60.),
            "it waits as long as it is asked"
        );
    }

    #[test]
    fn nothing_asks_for_a_frame_once_a_mark_is_still() {
        // Lost, the frames stop once the ball hangs still, and the drawing no longer changes.
        let asked = frames_asked(|seconds| unreachable_moves(false, seconds));
        assert_eq!(asked, (LOST_STILL_S * 60.).ceil() as usize, "frames asked");
        let still = lost_pose(asked as f32 / 60., MARK_ARC);
        assert_eq!(still, lost_pose(600., MARK_ARC), "a still mark changed");
    }

    #[test]
    fn two_marks_never_move_at_once_in_one_window() {
        let start = Instant::now();
        let later = start + Duration::from_millis(500);
        let mut clock = Reeling::new(false);
        clock.new_frame();
        assert_eq!(clock.seconds("download a", start), Some(0.));
        assert_eq!(
            clock.seconds("download b", start),
            None,
            "a second mark moved"
        );
        clock.new_frame();
        near(
            clock.seconds("download a", later).unwrap_or(0.),
            0.5,
            0.001,
            "the first went on",
        );
        clock.new_frame();
        assert_eq!(
            clock.seconds("download b", later),
            Some(0.),
            "a mark taking the clock starts from 0"
        );
    }

    #[test]
    fn with_animations_reduced_nothing_turns_and_each_state_still_reads() {
        let mut clock = Reeling::new(true);
        clock.new_frame();
        assert_eq!(
            clock.seconds("download a", Instant::now()),
            None,
            "a mark moved"
        );
        assert!(clock.reduced());
        let half = filled_pose(0.5);
        near(half.sweep, 180., 0.001, "the arc is the progress");
        assert_eq!(rounded(half.holes_alpha), [1., 0.22, 0.22], "the holes lit");
        assert_eq!(half.holes_turn, 0.);
        let opening = opening_still(1);
        near(opening.sweep, 120., 0.01, "a third for a step");
        near(opening.holes_alpha[0], 1., 0.001, "its hole lit whole");
        assert_eq!(
            unreachable_pose(false, None),
            lost_pose(LOST_STILL_S, MARK_ARC)
        );
        assert_eq!(
            unreachable_pose(true, None),
            Pose::default(),
            "asked, the plain mark"
        );
    }

    #[test]
    fn the_mark_is_drawn_from_the_phones_drawing() {
        // 192 pixels: a unit a pixel, the drawing's 4 at 0.
        let drawn = rounds(&Pose::default(), 192.);
        // The ring, the arc's dots, the ball and the three holes.
        assert!(
            drawn.len() > 5,
            "the mark is drawn with {} rounds",
            drawn.len()
        );
        let ring = drawn[0];
        assert_eq!(
            (ring.x, ring.y, ring.radius, ring.width),
            (96., 96., 72., Some(28.))
        );
        let arc = drawn[1];
        near(arc.x, 96., 0.001, "the arc starts at the top");
        near(arc.y, 24., 0.001, "the arc starts at the top");
        assert_eq!(arc.radius, 14., "the arc's half width");
        let ball = drawn[drawn.len() - 4];
        assert_eq!(ball.radius, 22.);
        near(
            ball.x,
            96. + 72. * 160f32.to_radians().cos(),
            0.001,
            "the ball at the head",
        );
        let hole = drawn[drawn.len() - 3];
        assert_eq!((hole.x, hole.y, hole.radius), (96., 70., 14.));
        // Turned by a notch, the top hole takes the place of the one at the right.
        let turned = rounds(
            &Pose {
                holes_turn: 120.,
                ..Pose::default()
            },
            192.,
        );
        let top = turned[turned.len() - 3];
        near(top.x, 118.5, 0.05, "the top hole turned");
        near(top.y, 109., 0.05, "the top hole turned");
        // Empty, there is no arc: the ring, the ball and the holes.
        assert_eq!(
            rounds(
                &Pose {
                    sweep: 0.,
                    ..Pose::default()
                },
                192.
            )
            .len(),
            5
        );
    }
}
