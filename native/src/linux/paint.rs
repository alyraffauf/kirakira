//! Replay display operations on a pixmap with Android Canvas semantics:
//! baseline text, tinted alpha glyphs, clips, and alpha save layers.
//! Axis-aligned images, rounded boxes, borders, and cached glyphs use direct
//! pixel loops; rotated, skewed, or arbitrary paths fall back to tiny-skia.
pub use super::pixels::{
    ClipRect, NoTextures, Texture, Textures, clear_rect, composite_at, composite_rect, copy_rect,
};
use super::{
    pixels::{
        blend_over_u32, blend_row_over, div255, eval_gradient, fill_row_premul, premul_u32,
        read_px, scale_u32, write_px,
    },
    text::Glyphs,
};
use crate::ui::{Align, Color, Image, Ink, Op, Painter, Point, Rect, Shape, Size, Weight};
use std::rc::Rc;
use tiny_skia::{
    FillRule, FilterQuality, GradientStop, LineCap, LineJoin, LinearGradient, Mask, Paint, Path,
    PathBuilder, Pattern, Pixmap, PixmapMut, PixmapPaint, RadialGradient, Shader, SpreadMode,
    Stroke, Transform,
};

mod blit;
mod canvas;
mod rrect;
mod skia;
use rrect::RRectGeom;
use skia::{color, outline};
#[derive(Clone)]
struct State {
    transform: Transform,
    clip_rect: ClipRect,
    clip_mask: Option<Rc<Mask>>,
    layer: bool,
}
struct Layer {
    pixmap: Option<Pixmap>,
    x: i32,
    y: i32,
    opacity: u8,
}
struct SurfaceState<'a> {
    base: &'a mut Pixmap,
    state: State,
    saved: Vec<State>,
    layers: Vec<Layer>,
    /// Optional list of bounding boxes of every draw made on the base pixmap.
    dirty: Option<Vec<ClipRect>>,
}
pub struct Canvas<'a> {
    surface: SurfaceState<'a>,
    glyphs: Option<&'a mut Glyphs>,
    textures: &'a mut dyn Textures,
    /// Resample textures into the scaled cache on the first miss (for static layers).
    cache_scaled_immediately: bool,
}

struct RoundedClip {
    bounds: Rect,
    radius: f32,
}
struct ImageSource<'a> {
    image: &'a Image,
    texture: &'a Rc<Texture>,
}

struct BlitRect {
    x: i32,
    y: i32,
    w: i32,
    h: i32,
}
impl BlitRect {
    fn clip(&self) -> ClipRect {
        ClipRect::from_xywh(self.x, self.y, self.w, self.h)
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    use crate::ui::WHITE;
    fn pixel(p: &Pixmap, x: u32, y: u32) -> [u8; 4] {
        let c = p.pixel(x, y).unwrap();
        [c.red(), c.green(), c.blue(), c.alpha()]
    }
    #[test]
    fn layers_fade_nested_saves_and_clips_bound_later_drawing() {
        let mut p = Pixmap::new(40, 20).unwrap();
        let mut none = NoTextures;
        let mut c = Canvas::new(&mut p, None, &mut none);
        c.draw(Op::Save);
        c.draw(Op::Clip(Shape::Box(Rect::new(0., 0., 20., 20.), 0.)));
        c.draw(Op::Draw(
            Shape::Box(Rect::new(0., 0., 40., 20.), 0.),
            Ink::Solid(WHITE),
        ));
        c.draw(Op::Restore);
        // The layer's bounds clip it, and a save inside the layer must not
        // end the layer when restored.
        c.draw(Op::Layer(Rect::new(20., 0., 40., 20.), 128));
        c.draw(Op::Save);
        c.draw(Op::Restore);
        c.draw(Op::Translate(20., 0.));
        c.draw(Op::Draw(
            Shape::Box(Rect::new(-20., 0., 20., 20.), 0.),
            Ink::Solid(0xffff0000),
        ));
        c.draw(Op::Restore);
        assert!(c.balanced());
        assert_eq!(pixel(&p, 5, 5), [255, 255, 255, 255]);
        assert_eq!(pixel(&p, 19, 5), [255, 255, 255, 255]);
        let [r, g, b, a] = pixel(&p, 30, 5);
        assert!(
            (127..=129).contains(&a) && r == a && g == 0 && b == 0,
            "{r} {g} {b} {a}"
        );
    }
    #[test]
    fn mask_textures_take_the_tint_color() {
        let mut pixmap = Pixmap::new(2, 2).unwrap();
        pixmap.fill(tiny_skia::Color::WHITE);
        let texture = Texture::new(pixmap, Size::new(2, 2), true);
        let tinted = Canvas::tinted(&texture, 0x80_00_ff_00).unwrap();
        let c = tinted.pixel(0, 0).unwrap();
        assert_eq!((c.red(), c.green(), c.blue()), (0, c.alpha(), 0));
        assert!((127..=129).contains(&c.alpha()));
    }
    #[test]
    fn fast_rounded_box_and_stroke_stay_inside_bounds_and_clip() {
        let mut p = Pixmap::new(40, 40).unwrap();
        let mut none = NoTextures;
        {
            let mut c = Canvas::new(&mut p, None, &mut none);
            c.draw(Op::Draw(
                Shape::Box(Rect::new(4., 4., 36., 36.), 8.),
                Ink::Solid(0xff204060),
            ));
        }
        // Corners outside the radius stay untouched; interior is filled.
        assert_eq!(pixel(&p, 4, 4), [0, 0, 0, 0]);
        assert_eq!(pixel(&p, 20, 20), [0x20, 0x40, 0x60, 255]);
        {
            let mut c = Canvas::new(&mut p, None, &mut none);
            c.draw(Op::Draw(
                Shape::Box(Rect::new(4., 4., 36., 36.), 8.),
                Ink::Stroke(WHITE, 2.),
            ));
        }
        assert_eq!(pixel(&p, 20, 4), [255, 255, 255, 255]);
        assert_eq!(pixel(&p, 20, 20), [0x20, 0x40, 0x60, 255]);
    }
    #[test]
    fn thin_strokes_preserve_partial_inner_coverage_on_both_axes() {
        for (rect, alpha) in [
            (Rect::new(3.25, 1., 5.75, 8.), 128),
            (Rect::new(1., 3.25, 8., 5.75), 128),
            (Rect::new(3.25, 3.25, 5.75, 5.75), 191),
            (Rect::new(3.5, 1., 5.5, 8.), 255),
        ] {
            let mut p = Pixmap::new(9, 9).unwrap();
            let mut none = NoTextures;
            let mut c = Canvas::new(&mut p, None, &mut none);
            c.draw(Op::Draw(Shape::Box(rect, 1.), Ink::Stroke(WHITE, 2.)));
            assert_eq!(pixel(&p, 4, 4), [alpha; 4]);
        }
    }
    #[test]
    fn rounded_clip_rounds_out_in_device_space_inside_a_layer() {
        let mut p = Pixmap::new(32, 32).unwrap();
        let mut none = NoTextures;
        let mut c = Canvas::new(&mut p, None, &mut none);
        c.draw(Op::Layer(Rect::new(4., 4., 20., 20.), 255));
        c.draw(Op::Translate(8., 6.));
        c.draw(Op::Clip(Shape::Box(
            Rect::new(0.25, 0.25, 16.75, 12.75),
            5.,
        )));
        assert_eq!(
            c.surface.state.clip_rect,
            ClipRect {
                l: 8,
                t: 6,
                r: 20,
                b: 19
            }
        );
        c.draw(Op::Draw(
            Shape::Box(Rect::new(-8., -6., 24., 26.), 0.),
            Ink::Solid(WHITE),
        ));
        c.draw(Op::Restore);
        assert_eq!(pixel(&p, 8, 6), [0; 4]);
        assert!((1..255).contains(&pixel(&p, 8, 12)[3]));
        assert_eq!(pixel(&p, 19, 12), [255; 4]);
        assert_eq!(pixel(&p, 20, 12), [0; 4]);
    }
    #[test]
    fn offscreen_rounded_clip_in_a_layer_discards_later_draws() {
        let mut p = Pixmap::new(20, 20).unwrap();
        let mut none = NoTextures;
        let mut c = Canvas::new(&mut p, None, &mut none);
        c.draw(Op::Layer(Rect::new(4., 4., 16., 16.), 255));
        c.draw(Op::Translate(-1.0e10, 0.));
        c.draw(Op::Clip(Shape::Box(Rect::new(0., 0., 10., 10.), 2.)));
        c.draw(Op::Translate(1.0e10, 0.));
        c.draw(Op::Draw(
            Shape::Box(Rect::new(0., 0., 20., 20.), 0.),
            Ink::Solid(WHITE),
        ));
        c.draw(Op::Restore);
        assert!(p.data().iter().all(|&byte| byte == 0));
    }
    #[test]
    fn extreme_image_offsets_leave_the_destination_untouched() {
        let mut dst = Pixmap::new(4, 4).unwrap();
        let mut src = Pixmap::new(2, 2).unwrap();
        src.fill(tiny_skia::Color::WHITE);
        let mut none = NoTextures;
        let mut c = Canvas::new(&mut dst, None, &mut none);
        c.draw(Op::Translate(1.0e10, 1.0e10));
        let image = Image::Glyph("x".into());
        let texture = Rc::new(Texture::new(src, Size::new(2, 2), false));
        for size in [2., 3.] {
            assert!(c.aligned(
                ImageSource {
                    image: &image,
                    texture: &texture
                },
                Rect::new(0., 0., size, size),
                WHITE,
            ));
        }
        c.surface
            .blend_pixmap_raw(&texture.pixmap, i32::MAX, i32::MAX, 255);
        assert!(dst.data().iter().all(|&byte| byte == 0));
    }
    #[test]
    fn mixed_rect_and_rounded_clips_intersect_in_either_order() {
        for rect_first in [true, false] {
            let mut p = Pixmap::new(40, 40).unwrap();
            let mut none = NoTextures;
            {
                let mut c = Canvas::new(&mut p, None, &mut none);
                if rect_first {
                    c.draw(Op::Clip(Shape::Box(Rect::new(0., 0., 20., 40.), 0.)));
                    c.draw(Op::Clip(Shape::Box(Rect::new(10., 0., 30., 40.), 6.)));
                } else {
                    c.draw(Op::Clip(Shape::Box(Rect::new(10., 0., 30., 40.), 6.)));
                    c.draw(Op::Clip(Shape::Box(Rect::new(0., 0., 20., 40.), 0.)));
                }
                c.draw(Op::Draw(Shape::Circle(20., 20., 18.), Ink::Solid(WHITE)));
            }
            assert_eq!(pixel(&p, 15, 20), [255, 255, 255, 255]);
            assert_eq!(pixel(&p, 5, 20), [0, 0, 0, 0]);
            assert_eq!(pixel(&p, 25, 20), [0, 0, 0, 0]);
        }
    }
    #[test]
    fn fractional_square_clipped_image_paints_top_and_bottom_centers() {
        struct Single(Rc<Texture>);
        impl Textures for Single {
            fn request_texture(&mut self, _: &Image) -> Option<&Rc<Texture>> {
                Some(&self.0)
            }
            fn request_scaled(
                &mut self,
                _: &Image,
                _: u32,
                _: u32,
                _: bool,
            ) -> Option<Rc<Texture>> {
                Some(self.0.clone())
            }
            fn failed(&self, _: &Image) -> bool {
                false
            }
        }
        let mut src = Pixmap::new(20, 20).unwrap();
        src.fill(tiny_skia::Color::WHITE);
        let mut tex = Single(Rc::new(Texture::new(src, Size::new(20, 20), false)));
        let mut dst = Pixmap::new(24, 24).unwrap();
        let img = Image::Glyph("x".into());
        {
            let mut c = Canvas::new(&mut dst, None, &mut tex);
            let r = Rect::new(2., 2.5, 22., 22.5);
            c.draw(Op::ClippedImage(&img, r, Shape::Box(r, 0.)));
        }
        // Fractional first scanline center (x=12, y=2) must be partially painted, not blank.
        assert!(
            pixel(&dst, 12, 2)[3] > 0,
            "missing center of fractional top row"
        );
        assert_eq!(pixel(&dst, 12, 10), [255, 255, 255, 255]);
    }
}
