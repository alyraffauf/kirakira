use crate::launcher::{layout::Rect, palette::Color};
use crate::library::entry::Component;
use std::path::PathBuf;
pub const WHITE: Color = 0xffffffff;
pub const BLACK: Color = 0xff000000;

#[derive(Debug, Clone, Copy, Eq, PartialEq, Hash)]
pub enum Weight {
    Normal,
    Bold,
    Heavy,
}
#[derive(Debug, Clone, Copy, Eq, PartialEq)]
pub enum Align {
    Left,
    Center,
    Right,
}
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Point {
    Move(f32, f32),
    Line(f32, f32),
    Quad(f32, f32, f32, f32),
    Curve(f32, f32, f32, f32, f32, f32),
    Close,
}
#[derive(Clone, Copy)]
pub enum Shape<'a> {
    Box(Rect, f32),
    Circle(f32, f32, f32),
    Path(&'a [Point]),
    Line(f32, f32, f32, f32),
    Dots(&'a [f32]),
}
#[derive(Clone, Copy)]
pub enum Ink<'a> {
    Solid(Color),
    Stroke(Color, f32),
    Linear(f32, f32, f32, f32, &'a [Color]),
    Radial(f32, f32, f32, &'a [Color]),
}
#[derive(Clone, Debug, Hash, Eq, PartialEq)]
pub enum Image {
    Backdrop {
        width: i32,
        height: i32,
        theme: &'static str,
        top: bool,
    },
    Glyph(String),
    Portrait(String),
    Surface(crate::artwork::material::Surface),
    File(PathBuf, u16),
    Alpha(PathBuf, u16),
    Cover(PathBuf, u16),
    Icon(Component, String),
    EmbeddedCover(PathBuf, u16),
    EmbeddedHero(PathBuf),
    Pdf(PathBuf, usize, u16),
    Blur(PathBuf),
    BlurIcon(Component),
}
#[derive(Clone, Copy, Debug)]
pub struct Size {
    pub w: f32,
    pub h: f32,
    pub focus: f32,
}
impl Size {
    pub fn new(w: i32, h: i32) -> Self {
        Self {
            w: w as f32,
            h: h as f32,
            focus: 0.5,
        }
    }
}
#[derive(Clone, Copy)]
pub enum Op<'a> {
    Draw(Shape<'a>, Ink<'a>),
    Image(&'a Image, Rect, Color),
    ClippedImage(&'a Image, Rect, Shape<'a>),
    Text(&'a str, f32, f32, f32, Color, Weight, Align),
    Save,
    Layer(Rect, u8),
    Restore,
    Clip(Shape<'a>),
    Translate(f32, f32),
    Scale(f32, f32),
    Rotate(f32),
}
pub trait Painter {
    fn draw(&mut self, op: Op<'_>);
    fn measure(&mut self, text: &str, size: f32, weight: Weight) -> f32;
    /// Enqueue a decode on the first miss. The UI will redraw when ready.
    fn request(&mut self, image: &Image) -> Option<Size>;
    fn failed(&self, _image: &Image) -> bool {
        false
    }
}
