//! Platform independent drawing and interaction. Nothing in a frame owns
//! a View or a bitmap. A renderer can replay these operations on any panel.

mod draw;
mod ir;
mod slide;
mod text;
mod tree;

pub use draw::{Draw, TextStyle};
pub use ir::*;
pub(crate) use slide::FocusSlide;
pub use tree::*;
