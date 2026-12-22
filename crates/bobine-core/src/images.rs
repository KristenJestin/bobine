//! The widths images are asked at, whatever the window's size, so one image serves every size:
//! the screens ask them, and the downloads keep them for the screens to find offline.

pub const POSTER: u32 = 300;
pub const PHOTO: u32 = 200;
pub const CARD: u32 = 720;
pub const BACKDROP: u32 = 1920;
/// A title drawn as an image, in the header of the Home.
pub const LOGO: u32 = 600;
