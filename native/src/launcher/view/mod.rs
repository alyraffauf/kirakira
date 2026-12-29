//! Screens compose the same `Draw` primitives. Keep measurements in `Panel`
//! and `Layout`, colors in `Palette`, and publish touch and accessibility
//! targets from the bounds used to draw each control.

pub use crate::launcher::{
    controls::{self, Controls},
    interaction::{Gesture, Hit},
    layout::*,
    palette::*,
};
pub mod scene;
pub use scene::*;
pub mod backdrop;
pub mod catalog_style;
mod chrome;
pub use chrome::{ACTION_BAR_HEIGHT, ActionBar, ActionKey, KeyState, KeyTone};
mod dock;
pub mod hero;
pub mod home;
pub(crate) mod info;
pub mod preload;
mod status;
pub mod tiles;
use tiles::TileState;
pub mod widgets;
pub use widgets::{Button, ButtonStyle};
pub mod companion;
mod preferences;
