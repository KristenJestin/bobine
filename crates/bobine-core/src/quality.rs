//! The quality a film of the server plays at (#244): the file as it is ("Original"), or the
//! server's conversion of it under a cap, in bits per second. What the phone's player offers and
//! asks the server.

/// The caps offered under "Original", in bits per second: the desktop's menu
/// (`src/player/settings.rs`), and 8 Mb/s, what the phone plays at over mobile data by default.
pub const CAPS: [u64; 8] = [
    40_000_000, 20_000_000, 10_000_000, 8_000_000, 6_000_000, 4_000_000, 2_000_000, 1_000_000,
];

/// The cap the server converts a version of `bitrate` under, for the quality `cap` (none:
/// Original); none when the file itself plays. A file already under the cap is not converted for
/// nothing; one whose bitrate the server did not say is, the cap being what the viewer can take.
pub fn conversion_cap(cap: Option<u64>, bitrate: Option<u64>) -> Option<u64> {
    let cap = cap?;
    match bitrate {
        Some(bits) if bits <= cap => None,
        _ => Some(cap),
    }
}

/// `Original`, `8 Mb/s`: every cap offered is whole megabits.
pub fn label(cap: Option<u64>) -> String {
    match cap {
        None => "Original".into(),
        Some(bits) => format!("{} Mb/s", bits / 1_000_000),
    }
}
