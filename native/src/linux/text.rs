//! Nunito outlines and cached glyph alpha masks at the three weights the
//! Android typefaces use. Axis-aligned text blits cached coverage masks;
//! rotated or skewed text falls back to vector outlines.
use crate::ui::Weight;
use anyhow::{Context, Result};
use indexmap::IndexMap;
use std::{collections::HashMap, sync::Arc};
use tiny_skia::{FillRule, Mask, Path, PathBuilder, Transform};
use ttf_parser::{Face, GlyphId, OutlineBuilder, Tag};

/// Android draws with a letter spacing of -0.012 em.
const SPACING: f32 = -0.012;
const MAX_WIDTHS: usize = 4096;
const MAX_BITMAPS: usize = 2048;
/// Quantize rasterized glyph pixel sizes to quarter-pixel steps.
const SIZE_STEPS: f32 = 4.0;
const MAX_GLYPH_PX: u32 = 512;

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

/// Pre-rasterized 1-byte coverage bitmap for a single glyph at a device size.
pub struct RasterGlyph {
    pub x: i32,
    pub y: i32,
    pub width: u32,
    pub height: u32,
    pub alpha: Vec<u8>,
}

pub struct Glyphs {
    fonts: Arc<Fonts>,
    outlines: HashMap<(Weight, u16), Option<Path>>,
    bitmaps: IndexMap<(Weight, u32, u16), Option<RasterGlyph>>,
    widths: HashMap<(Weight, u32), HashMap<String, f32>>,
    width_count: usize,
}
impl Glyphs {
    pub fn new(fonts: Arc<Fonts>) -> Self {
        Self {
            fonts,
            outlines: HashMap::new(),
            bitmaps: IndexMap::new(),
            widths: HashMap::new(),
            width_count: 0,
        }
    }
    /// Font units to pixels at this size.
    pub fn scale(&self, size: f32, weight: Weight) -> f32 {
        size / f32::from(self.fonts.face(weight).units_per_em())
    }
    /// Advance of a single character in logical pixels, returning its glyph id.
    pub fn step(&self, c: char, size: f32, weight: Weight) -> (GlyphId, f32) {
        let face = self.fonts.face(weight);
        let glyph = face.glyph_index(c).unwrap_or(GlyphId(0));
        let advance = face.glyph_hor_advance(glyph).unwrap_or(0);
        (
            glyph,
            f32::from(advance) * self.scale(size, weight) + SPACING * size,
        )
    }
    pub fn measure(&mut self, s: &str, size: f32, weight: Weight) -> f32 {
        let key = (weight, size.to_bits());
        if let Some(&w) = self.widths.get(&key).and_then(|widths| widths.get(s)) {
            return w;
        }
        let mut x = 0.;
        for c in s.chars() {
            let (_, adv) = self.step(c, size, weight);
            x += adv;
        }
        let w = x.max(0.);
        if self.width_count >= MAX_WIDTHS {
            self.widths.clear();
            self.width_count = 0;
        }
        self.widths.entry(key).or_default().insert(s.to_owned(), w);
        self.width_count += 1;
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
    /// Return a cached coverage bitmap for `glyph` at `device_size` pixels.
    pub fn bitmap(
        &mut self,
        weight: Weight,
        device_size: f32,
        glyph: GlyphId,
    ) -> Option<&RasterGlyph> {
        if !(device_size.is_finite() && device_size > 0.5) {
            return None;
        }
        let size_key = (device_size * SIZE_STEPS).round().max(1.0) as u32;
        let key = (weight, size_key, glyph.0);
        if let Some(index) = self.bitmaps.get_index_of(&key) {
            return self.bitmaps[index].as_ref();
        }
        let snapped_size = size_key as f32 / SIZE_STEPS;
        let scale = self.scale(snapped_size, weight);
        let raster = self.outline(weight, glyph).and_then(|path| {
            let b = path.bounds();
            let left = (b.left() * scale).floor() as i32 - 1;
            let right = (b.right() * scale).ceil() as i32 + 1;
            let top = (-b.bottom() * scale).floor() as i32 - 1;
            let bottom = (-b.top() * scale).ceil() as i32 + 1;
            let width = u32::try_from(right - left).ok()?;
            let height = u32::try_from(bottom - top).ok()?;
            if width == 0 || height == 0 || width > MAX_GLYPH_PX || height > MAX_GLYPH_PX {
                return None;
            }
            let mut mask = Mask::new(width, height)?;
            let transform =
                Transform::from_translate(-left as f32, -top as f32).pre_scale(scale, -scale);
            mask.fill_path(path, FillRule::Winding, true, transform);
            Some(RasterGlyph {
                x: left,
                y: top,
                width,
                height,
                alpha: mask.data().to_vec(),
            })
        });
        if self.bitmaps.len() >= MAX_BITMAPS {
            self.bitmaps.clear();
        }
        self.bitmaps.entry(key).or_insert(raster).as_ref()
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
        let (a, _) = g.step('A', 20., Weight::Bold);
        let (sp, _) = g.step(' ', 20., Weight::Bold);
        assert!(g.outline(Weight::Bold, a).is_some());
        assert!(g.outline(Weight::Bold, sp).is_none());
        let bmp = g.bitmap(Weight::Bold, 20., a).unwrap();
        assert!(bmp.width > 4 && bmp.height > 8 && bmp.alpha.contains(&255));
        assert!(g.bitmap(Weight::Bold, 20., sp).is_none());
    }
}
