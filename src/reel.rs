//! Bobine's mark as the desktop's loading (#361), moved as on the phone (`Reel.kt`,
//! `ReelPoses.kt`, `PlayerReel.kt` of `apps/android`): one description of the movement, the same
//! numbers. A pose is a plain function of the seconds and of the state: the time is given to it,
//! never read here. The mark is drawn with round quads alone (the ring, dots along the arc, the
//! ball and the holes), which both GPUIs draw.

use std::time::{Duration, Instant};

use gpui_kit::prelude::*;
use gpui_kit::{Div, Rgba, div, px, rgb};

/// The mark at one moment. Angles in degrees, clockwise from the right (the top is -90): the red
/// arc from `start`, `sweep` long; the ball at `ball` (none: the arc's head), `ball_size` its
/// size; the holes turned by `holes_turn` round the middle, each its size and opacity; the brown
/// ring's opacity, and the whole mark's.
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
    /// The plain mark, at rest.
    fn default() -> Self {
        Self {
            start: -90.,
            sweep: MARK_ARC,
            ball: None,
            ball_size: 1.,
            holes_turn: 0.,
            holes: [1.; 3],
            holes_alpha: [1.; 3],
            ring: 1.,
            alpha: 1.,
        }
    }
}

/// The mark's arc as it is drawn at rest, in degrees.
pub const MARK_ARC: f32 = 250.;
/// A notch of the holes, and a winding of the arc, in seconds.
const NOTCH_S: f32 = 0.85;
const WIND_S: f32 = 1.5;
/// A hole not lit yet, and a lost server's holes.
const DIM: f32 = 0.22;
const LOST: f32 = 0.25;
/// From then on, in seconds, the ball of a lost server hangs still.
pub const LOST_STILL_S: f32 = 3.5;
/// The ball's climb back, in seconds.
const CLIMB_S: f32 = 0.5;
/// The waiting arc's length as it starts, in degrees (`waiting_pose` at 0).
const WAIT_FIRST: f32 = 24.;

/// The holes at a moment: how far they turned, in degrees, and how much they swell, 0 to 1.
pub struct Notch {
    pub turn: f32,
    pub swell: f32,
}

/// One notch each 0.85 s: 120 degrees, eased with a back overshoot over the first 55 % of it, the
/// holes swelling by a quarter at most over its first half.
pub fn notch(seconds: f32) -> Notch {
    let n = (seconds / NOTCH_S).floor();
    let x = seconds / NOTCH_S - n;
    Notch {
        turn: 120. * (n + back(clamp(x / 0.55))),
        swell: bell(x / 0.5),
    }
}

/// Waiting with no known progress: the arc's head and tail each eased over half of 1.5 s, the arc
/// 24 to 274 degrees long and going round 70 degrees a second, the ball at its head; the holes by
/// `notch`.
pub fn waiting_pose(seconds: f32) -> Pose {
    let n = (seconds / WIND_S).floor();
    let x = seconds / WIND_S - n;
    let head = in_out(clamp(x * 2.));
    let tail = in_out(clamp(x * 2. - 1.));
    notched(
        seconds,
        Pose {
            start: -90. + seconds * 70. + 250. * (n + tail),
            sweep: 24. + 250. * (head - tail),
            ..Pose::default()
        },
    )
}

/// A known `progress`, 0 to 1: the arc from the top, the ball at its head; the holes by `notch`.
pub fn progress_pose(seconds: f32, progress: f32) -> Pose {
    notched(
        seconds,
        Pose {
            sweep: 360. * progress,
            ..Pose::default()
        },
    )
}

fn notched(seconds: f32, pose: Pose) -> Pose {
    let Notch { turn, swell } = notch(seconds);
    Pose {
        holes_turn: turn,
        holes: [1. + 0.25 * swell; 3],
        ..pose
    }
}

/// A known `progress` at `seconds`: `progress_pose`, each hole lit as its third is reached (dim
/// before) and swelling by half as it lights.
pub fn filling_pose(seconds: f32, progress: f32) -> Pose {
    let pose = progress_pose(seconds, progress.clamp(0., 1.));
    let pops = pops(progress);
    Pose {
        holes: std::array::from_fn(|i| pose.holes[i] * pops[i]),
        holes_alpha: lit(progress),
        ..pose
    }
}

/// `filling_pose` still, the animations reduced: the arc and the holes lit, nothing turned.
pub fn filled_pose(progress: f32) -> Pose {
    Pose {
        sweep: 360. * progress.clamp(0., 1.),
        holes_alpha: lit(progress),
        ..Pose::default()
    }
}

/// Each hole's opacity at `progress`: dim until its third, lit just after it.
pub fn lit(progress: f32) -> [f32; 3] {
    std::array::from_fn(|i| {
        let third = (i + 1) as f32 / 3.;
        DIM + (1. - DIM) * out(seg(progress, third - 0.02, third + 0.06))
    })
}

/// Each hole's size at `progress`: half as big again for a moment as its third is reached.
fn pops(progress: f32) -> [f32; 3] {
    std::array::from_fn(|i| {
        let third = (i + 1) as f32 / 3.;
        1. + 0.5 * bell(seg(progress, third - 0.02, third + 0.16))
    })
}

/// The server lost, `seconds` after: the arc, `sweep` long from the top, empties in 0.45 s; the
/// ball leaves its head for the bottom in 0.25 s and swings there like a pendulum, less and less,
/// still from `LOST_STILL_S`; the holes dimmed, still.
pub fn lost_pose(seconds: f32, sweep: f32) -> Pose {
    let head = -90. + sweep;
    let x = (seconds - 0.15).max(0.);
    let swing = if settled(seconds) {
        90.
    } else {
        90. + (72. - 90.) * (-x * 1.3).exp() * (x * 6.).cos() * 2.6
    };
    Pose {
        sweep: sweep * (1. - in_out(seg(seconds, 0., 0.45))),
        ball: Some(mix(head, swing, seg(seconds, 0., 0.25))),
        holes_alpha: [LOST; 3],
        ..Pose::default()
    }
}

/// Whether `lost_pose` is still at `seconds`: nothing moves from then on.
pub fn settled(seconds: f32) -> bool {
    seconds >= LOST_STILL_S
}

/// The way back, `seconds` after Try again: the ball climbs from the bottom to the top in
/// `CLIMB_S`, the holes lighting again; then it waits (`waiting_pose`), its arc's head where the
/// ball arrived.
pub fn back_pose(seconds: f32) -> Pose {
    if seconds >= CLIMB_S {
        let waiting = waiting_pose(seconds - CLIMB_S);
        return Pose {
            start: waiting.start - WAIT_FIRST,
            ..waiting
        };
    }
    let x = seconds / CLIMB_S;
    Pose {
        sweep: 0.,
        ball: Some(mix(90., -90., in_out(x))),
        holes_alpha: [LOST + (1. - LOST) * x; 3],
        ..Pose::default()
    }
}

/// A page with no server, at `seconds` (none: drawn still): while the server is asked again the
/// ball climbs back and waits; lost, the arc empties and the ball swings, then hangs still.
pub fn unreachable_pose(asking: bool, seconds: Option<f32>) -> Pose {
    match (asking, seconds) {
        (true, Some(seconds)) => back_pose(seconds),
        (true, None) => Pose::default(),
        (false, seconds) => lost_pose(seconds.unwrap_or(LOST_STILL_S), MARK_ARC),
    }
}

/// Whether the mark of a page with no server asks for another frame at `seconds`: while it is
/// asked, always; lost, until the ball hangs still.
pub fn unreachable_moves(asking: bool, seconds: f32) -> bool {
    asking || !settled(seconds)
}

/// The mark's size over the player, as in the player on the phone: the way in, a wait, the
/// server lost.
pub const PLAYER_MARK: f32 = 56.;

/// How long a film opens before the mark shows: one ready sooner shows none.
pub const MARK_AFTER: Duration = Duration::from_millis(400);
/// The opening's three steps: the server gave the playback, the file is loaded, the first
/// picture is ready.
pub const OPENING_STEPS: usize = 3;
/// What the arc creeps a second between two steps, and the most it creeps: 60 % of a third.
const CREEP_RATE: f32 = 0.09;
const CREEP: f32 = 0.2;
/// The samples `smooth_opening` averages, and how far apart, in seconds.
const SMOOTH_SAMPLES: usize = 12;
const SMOOTH_STEP: f32 = 0.03;
/// Past a third, how far a still hole is taken as reached: lit whole.
const LIT_PAST: f32 = 0.06;

/// The opening's progress at `seconds`, 0 to 1, with `done` the second each step was done (none:
/// not yet): a third for each step done, and between two steps a creep of 0.09 a second, at most
/// 60 % of the way to the next, so it never looks stuck and never lies about a step.
pub fn opening_progress(seconds: f32, done: &[Option<f32>; OPENING_STEPS]) -> f32 {
    let mut progress = CREEP.min(seconds.max(0.) * CREEP_RATE);
    for (i, at) in done.iter().enumerate() {
        if let Some(at) = *at
            && seconds >= at
        {
            let creep = if i < OPENING_STEPS - 1 {
                CREEP.min((seconds - at) * CREEP_RATE)
            } else {
                0.
            };
            progress = (i + 1) as f32 / OPENING_STEPS as f32 + creep;
        }
    }
    progress
}

/// `opening_progress` smoothed over its last 0.36 s, never before the opening began: a step comes
/// in a glide, not a jump.
pub fn smooth_opening(seconds: f32, done: &[Option<f32>; OPENING_STEPS]) -> f32 {
    let sum: f32 = (0..SMOOTH_SAMPLES)
        .map(|k| opening_progress((seconds - k as f32 * SMOOTH_STEP).max(0.), done))
        .sum();
    sum / SMOOTH_SAMPLES as f32
}

/// The mark while the film opens, at `seconds`: the arc the steps' progress, each step done a
/// hole lit.
pub fn opening_pose(seconds: f32, done: &[Option<f32>; OPENING_STEPS]) -> Pose {
    filling_pose(seconds, smooth_opening(seconds, done))
}

/// `opening_pose` still, the animations reduced: a third of the arc and a hole lit for each of the
/// `steps` done.
pub fn opening_still(steps: usize) -> Pose {
    let share = steps as f32 / OPENING_STEPS as f32;
    Pose {
        sweep: 360. * share,
        holes_alpha: lit(share + LIT_PAST),
        ..Pose::default()
    }
}

/// The opening's end: the mark, how far the circle opened on the film (0 to 1), and how much of
/// what goes with the mark (the holes, the ball, the picture of the way in) still shows.
pub struct OpeningEnd {
    pub pose: Pose,
    pub open: f32,
    pub going: f32,
}

/// The opening's end is over this long after the picture was ready: the film shows whole.
pub const OPENING_END: Duration = Duration::from_millis(850);
/// The circle starts opening this long after the picture was ready, in seconds.
const CIRCLE_FROM_S: f32 = 0.25;

/// The opening's end at `seconds` of the mark, `since_ready` after the first picture was ready:
/// the arc fills, the holes and the ball go, then the ring grows out of the window with the film
/// showing through it, over 600 ms.
pub fn opening_end(
    seconds: f32,
    since_ready: f32,
    done: &[Option<f32>; OPENING_STEPS],
) -> OpeningEnd {
    let progress = smooth_opening(seconds, done);
    let filling = filling_pose(seconds, progress);
    let going = 1. - seg(since_ready, 0.1, 0.3);
    let pose = Pose {
        sweep: 360. * progress.max(seg(since_ready, 0., 0.15)),
        ball_size: going,
        holes: filling.holes.map(|size| size * going),
        ..filling
    };
    OpeningEnd {
        pose,
        open: in_out(seg(since_ready, CIRCLE_FROM_S, OPENING_END.as_secs_f32())),
        going,
    }
}

/// The inside of the ring, as a share of the mark's half size: 58 of its 96 units.
pub const HOLE_SHARE: f32 = 58. / 96.;

/// The mark's half size at `open`: it grows with the circle from `mark`, its ring going out of a
/// window whose corners are `reach` from its middle.
pub fn opening_mark_radius(open: f32, mark: f32, reach: f32) -> f32 {
    mix(mark, reach / HOLE_SHARE, open)
}

/// The window's one clock for its marks: the first mark drawn in a frame moves, any other in the
/// same frame is drawn still, so two never move at once. A mark that takes the clock from another
/// starts from 0. The way into the player keeps its own time (`Curtain`): nothing else is drawn
/// while it covers the window.
pub struct Reeling {
    reduced: bool,
    moving: Option<(String, Instant)>,
    claimed: bool,
}

impl Reeling {
    /// `reduced`: the system asks for less movement, and every mark is drawn still.
    pub fn new(reduced: bool) -> Self {
        Self {
            reduced,
            moving: None,
            claimed: false,
        }
    }

    pub fn reduced(&self) -> bool {
        self.reduced
    }

    /// A new frame is drawn: its first mark may move.
    pub fn new_frame(&mut self) {
        self.claimed = false;
    }

    /// The seconds the mark `key` has moved at `now`, or none to draw it still: the animations are
    /// reduced, or another mark moves in this frame.
    pub fn seconds(&mut self, key: &str, now: Instant) -> Option<f32> {
        if self.reduced || self.claimed {
            return None;
        }
        self.claimed = true;
        let since = match &self.moving {
            Some((held, since)) if held == key => *since,
            _ => {
                self.moving = Some((key.to_string(), now));
                now
            }
        };
        Some(now.saturating_duration_since(since).as_secs_f32())
    }
}

/// The square the mark fills, in units of its drawing (200 units, its middle at 100,100): the
/// ball's top (6) to the ring's bottom (186), 4 to 196.
const BOX: f32 = 192.;
const BOX_FROM: f32 = 4.;
/// The ring's and the arc's radius and width, the ball's and a hole's radius, in units.
const RADIUS: f32 = 72.;
const STROKE: f32 = 28.;
const BALL: f32 = 22.;
const HOLE: f32 = 14.;
const HOLES: [(f32, f32); 3] = [(100., 74.), (122.5, 113.), (77.5, 113.)];
/// The arc is dots this many degrees apart at most: their overlap leaves no visible scallop.
const ARC_STEP: f32 = 4.;

const BROWN: u32 = 0x502f16;
const RED: u32 = 0xf45246;
const CREAM: u32 = 0xece5d8;

/// One round of the mark, in pixels from its square's top left: a disc, or a ring `width` wide
/// centred on `radius`.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Round {
    pub x: f32,
    pub y: f32,
    pub radius: f32,
    pub width: Option<f32>,
    pub color: Rgba,
}

/// The rounds that draw `pose` in a square `side` wide, from the back to the front.
pub fn rounds(pose: &Pose, side: f32) -> Vec<Round> {
    let unit = side / BOX;
    let at = |x: f32, y: f32| ((x - BOX_FROM) * unit, (y - BOX_FROM) * unit);
    let (cx, cy) = at(100., 100.);
    let color = |hex: u32, alpha: f32| Rgba {
        a: alpha.clamp(0., 1.),
        ..rgb(hex)
    };
    let on_ring = |degrees: f32| {
        let angle = degrees.to_radians();
        (
            cx + RADIUS * unit * angle.cos(),
            cy + RADIUS * unit * angle.sin(),
        )
    };
    let mut rounds = vec![Round {
        x: cx,
        y: cy,
        radius: RADIUS * unit,
        width: Some(STROKE * unit),
        color: color(BROWN, pose.ring * pose.alpha),
    }];
    if pose.sweep > 1. {
        let sweep = pose.sweep.min(360.);
        let dots = (sweep / ARC_STEP).ceil().max(1.) as usize;
        rounds.extend((0..=dots).map(|k| {
            let (x, y) = on_ring(pose.start + sweep * k as f32 / dots as f32);
            Round {
                x,
                y,
                radius: STROKE / 2. * unit,
                width: None,
                color: color(RED, pose.alpha),
            }
        }));
    }
    let (x, y) = on_ring(pose.ball.unwrap_or(pose.start + pose.sweep));
    rounds.push(Round {
        x,
        y,
        radius: BALL * unit * pose.ball_size.max(0.),
        width: None,
        color: color(CREAM, pose.alpha),
    });
    let (sin, cos) = pose.holes_turn.to_radians().sin_cos();
    for (i, (hx, hy)) in HOLES.into_iter().enumerate() {
        let (dx, dy) = (hx - 100., hy - 100.);
        rounds.push(Round {
            x: cx + (dx * cos - dy * sin) * unit,
            y: cy + (dx * sin + dy * cos) * unit,
            radius: HOLE * unit * pose.holes[i].max(0.),
            width: None,
            color: color(CREAM, pose.alpha * pose.holes_alpha[i]),
        });
    }
    rounds.retain(|round| round.radius > 0.);
    rounds
}

/// The mark in a square `side` wide, as `pose` says. It is drawing only: a screen reader is told
/// what it stands for by the words beside it.
pub fn mark(pose: &Pose, side: f32) -> Div {
    div()
        .relative()
        .flex_none()
        .size(px(side))
        .children(rounds(pose, side).into_iter().map(|round| {
            let outer = round.radius + round.width.map_or(0., |width| width / 2.);
            let shape = div()
                .absolute()
                .left(px(round.x - outer))
                .top(px(round.y - outer))
                .size(px(2. * outer))
                .rounded_full();
            match round.width {
                Some(width) => shape.border(px(width)).border_color(round.color),
                None => shape.bg(round.color),
            }
        }))
}

fn clamp(x: f32) -> f32 {
    x.clamp(0., 1.)
}

fn seg(t: f32, a: f32, b: f32) -> f32 {
    ((t - a) / (b - a)).clamp(0., 1.)
}

fn mix(a: f32, b: f32, x: f32) -> f32 {
    a + (b - a) * x
}

fn out(x: f32) -> f32 {
    1. - (1. - x).powi(3)
}

fn in_out(x: f32) -> f32 {
    if x < 0.5 {
        4. * x * x * x
    } else {
        1. - (-2. * x + 2.).powi(3) / 2.
    }
}

/// Ease-out-back, overshooting by 1.9.
fn back(x: f32) -> f32 {
    let c = 1.9;
    1. + (c + 1.) * (x - 1.).powi(3) + c * (x - 1.).powi(2)
}

fn bell(x: f32) -> f32 {
    (std::f32::consts::PI * clamp(x)).sin()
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
