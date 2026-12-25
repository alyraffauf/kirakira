//! Nunito outlines at the three weights the Android typefaces use. Glyphs
//! are filled as paths, so text follows every canvas transform and clip.
use crate::ui::Weight;
use anyhow::{Context, Result};
use std::{collections::HashMap, sync::Arc};
use tiny_skia::{Path, PathBuilder};
use ttf_parser::{Face, GlyphId, OutlineBuilder, Tag};

/// Android draws with a letter spacing of -0.012 em.
const SPACING: f32 = -0.012;
const MAX_WIDTHS: usize = 4096;

pub struct Fonts {
    faces: [Face<'static>; 3],
}
impl Fonts {
    pub fn load(bytes: Vec<u8>) -> Result<Arc<Self>> {
        // One font lives for the whole process. Every face borrows it.
        let data: &'static [u8] = Box::leak(bytes.into_boxed_slice());
        let face = |weight: f32| -> Result<Face<'static>> {
            let mut face = Face::parse(data, 0).context("Unreadable font")?;
            face.set_variation(Tag::from_bytes(b"wght"), weight);
            Ok(face)
        };
        Ok(Arc::new(Self {
            faces: [face(560.)?, face(735.)?, face(830.)?],
        }))
    }
    fn face(&self, weight: Weight) -> &Face<'static> {
        &self.faces[weight as usize]
    }
}

struct Outline(PathBuilder);
impl OutlineBuilder for Outline {
    fn move_to(&mut self, x: f32, y: f32) {
        self.0.move_to(x, y);
    }
    fn line_to(&mut self, x: f32, y: f32) {
        self.0.line_to(x, y);
    }
    fn quad_to(&mut self, x1: f32, y1: f32, x: f32, y: f32) {
        self.0.quad_to(x1, y1, x, y);
    }
    fn curve_to(&mut self, x1: f32, y1: f32, x2: f32, y2: f32, x: f32, y: f32) {
        self.0.cubic_to(x1, y1, x2, y2, x, y);
    }
    fn close(&mut self) {
        self.0.close();
    }
}

/// A laid out glyph: its outline in font units and its pen offset in pixels.
pub struct Placed {
    pub glyph: GlyphId,
    pub x: f32,
}
pub struct Glyphs {
    fonts: Arc<Fonts>,
    outlines: HashMap<(Weight, u16), Option<Path>>,
    widths: HashMap<(Weight, u32, String), f32>,
}
impl Glyphs {
    pub fn new(fonts: Arc<Fonts>) -> Self {
        Self {
            fonts,
            outlines: HashMap::new(),
            widths: HashMap::new(),
        }
    }
    /// Font units to pixels at this size.
    pub fn scale(&self, size: f32, weight: Weight) -> f32 {
        size / f32::from(self.fonts.face(weight).units_per_em())
    }
    pub fn layout(&self, s: &str, size: f32, weight: Weight) -> (Vec<Placed>, f32) {
        let face = self.fonts.face(weight);
        let scale = self.scale(size, weight);
        let mut x = 0.;
        let mut placed = Vec::with_capacity(s.len());
        for c in s.chars() {
            let glyph = face.glyph_index(c).unwrap_or(GlyphId(0));
            placed.push(Placed { glyph, x });
            let advance = face.glyph_hor_advance(glyph).unwrap_or(0);
            x += f32::from(advance) * scale + SPACING * size;
        }
        (placed, x.max(0.))
    }
    pub fn measure(&mut self, s: &str, size: f32, weight: Weight) -> f32 {
        let key = (weight, size.to_bits(), s.to_owned());
        if let Some(&w) = self.widths.get(&key) {
            return w;
        }
        let (_, w) = self.layout(s, size, weight);
        if self.widths.len() >= MAX_WIDTHS {
            self.widths.clear();
        }
        self.widths.insert(key, w);
        w
    }
    pub fn outline(&mut self, weight: Weight, glyph: GlyphId) -> Option<&Path> {
        let fonts = &self.fonts;
        self.outlines
            .entry((weight, glyph.0))
            .or_insert_with(|| {
                let mut builder = Outline(PathBuilder::new());
                fonts.face(weight).outline_glyph(glyph, &mut builder)?;
                builder.0.finish()
            })
            .as_ref()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn glyphs() -> Glyphs {
        let font = std::fs::read(concat!(env!("CARGO_MANIFEST_DIR"), "/../assets/nunito.ttf"));
        Glyphs::new(Fonts::load(font.unwrap()).unwrap())
    }
    #[test]
    fn heavier_text_is_wider_and_width_scales_with_size() {
        let mut g = glyphs();
        let normal = g.measure("Super Mario Land", 40., Weight::Normal);
        let heavy = g.measure("Super Mario Land", 40., Weight::Heavy);
        assert!(normal > 200. && heavy > normal, "{normal} {heavy}");
        let double = g.measure("Super Mario Land", 80., Weight::Normal);
        assert!((double - normal * 2.).abs() < 0.01);
        assert_eq!(g.measure("", 40., Weight::Bold), 0.);
    }
    #[test]
    fn letters_have_outlines_and_spaces_do_not() {
        let mut g = glyphs();
        let (placed, _) = g.layout("A ", 20., Weight::Bold);
        assert!(g.outline(Weight::Bold, placed[0].glyph).is_some());
        assert!(g.outline(Weight::Bold, placed[1].glyph).is_none());
    }
}
