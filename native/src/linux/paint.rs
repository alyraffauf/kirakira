//! Replay display operations on a tiny-skia pixmap with Android Canvas
//! semantics: baseline text, tinted alpha glyphs and alpha save layers.
use super::text::Glyphs;
use crate::ui::{Align, Color, Image, Ink, Op, Painter, Point, Rect, Shape, Size, Weight};
use std::rc::Rc;
use tiny_skia::{
    FillRule, FilterQuality, GradientStop, LineCap, LineJoin, LinearGradient, Mask, Paint, Path,
    PathBuilder, Pattern, Pixmap, PixmapMut, PixmapPaint, RadialGradient, Shader, SpreadMode,
    Stroke, Transform,
};

/// Decoded artwork. A mask holds white premultiplied by coverage and takes
/// its color from the tint, like an Android ALPHA_8 bitmap.
pub struct Texture {
    pub pixmap: Pixmap,
    pub size: Size,
    pub mask: bool,
    opaque: bool,
}
impl Texture {
    pub fn new(pixmap: Pixmap, size: Size, mask: bool) -> Self {
        let opaque = !mask && pixmap.pixels().iter().all(|p| p.alpha() == 255);
        Self {
            pixmap,
            size,
            mask,
            opaque,
        }
    }
    pub fn bytes(&self) -> usize {
        self.pixmap.data().len()
    }
    /// Resample once for a device size, so later frames copy pixels 1:1.
    pub fn resized(&self, w: u32, h: u32) -> Option<Self> {
        let mut out = Pixmap::new(w, h)?;
        let paint = PixmapPaint {
            quality: FilterQuality::Bicubic,
            ..PixmapPaint::default()
        };
        let sx = w as f32 / self.pixmap.width() as f32;
        let sy = h as f32 / self.pixmap.height() as f32;
        out.draw_pixmap(
            0,
            0,
            self.pixmap.as_ref(),
            &paint,
            Transform::from_scale(sx, sy),
            None,
        );
        Some(Self {
            pixmap: out,
            size: self.size,
            mask: self.mask,
            opaque: self.opaque,
        })
    }
}
pub trait Textures {
    /// Enqueue a decode on the first miss.
    fn size(&mut self, image: &Image) -> Option<Size>;
    fn get(&mut self, image: &Image) -> Option<Rc<Texture>>;
    /// The texture resampled to exactly `w` by `h` device pixels.
    fn scaled(&mut self, image: &Image, w: u32, h: u32) -> Option<Rc<Texture>>;
    fn failed(&self, image: &Image) -> bool;
}
/// Offscreen layers such as backdrops draw no artwork or text.
pub struct NoTextures;
impl Textures for NoTextures {
    fn scaled(&mut self, _: &Image, _: u32, _: u32) -> Option<Rc<Texture>> {
        None
    }
    fn size(&mut self, _: &Image) -> Option<Size> {
        None
    }
    fn get(&mut self, _: &Image) -> Option<Rc<Texture>> {
        None
    }
    fn failed(&self, _: &Image) -> bool {
        true
    }
}

pub fn color(c: Color) -> tiny_skia::Color {
    let [a, r, g, b] = c.to_be_bytes();
    tiny_skia::Color::from_rgba8(r, g, b, a)
}
fn stops(colors: &[Color]) -> Vec<GradientStop> {
    let last = colors.len().saturating_sub(1).max(1) as f32;
    colors
        .iter()
        .enumerate()
        .map(|(i, &c)| GradientStop::new(i as f32 / last, color(c)))
        .collect()
}
fn rect(r: Rect) -> Option<tiny_skia::Rect> {
    tiny_skia::Rect::from_ltrb(r.l, r.t, r.r, r.b)
}
fn rounded(r: Rect, radius: f32) -> Option<Path> {
    let radius = radius.min(r.w() / 2.).min(r.h() / 2.);
    if radius <= 0. {
        return Some(PathBuilder::from_rect(rect(r)?));
    }
    // Cubic quarter circles, matching Skia's conic approximation closely.
    let k = radius * (1. - 0.552_284_8);
    let mut p = PathBuilder::new();
    p.move_to(r.l + radius, r.t);
    p.line_to(r.r - radius, r.t);
    p.cubic_to(r.r - k, r.t, r.r, r.t + k, r.r, r.t + radius);
    p.line_to(r.r, r.b - radius);
    p.cubic_to(r.r, r.b - k, r.r - k, r.b, r.r - radius, r.b);
    p.line_to(r.l + radius, r.b);
    p.cubic_to(r.l + k, r.b, r.l, r.b - k, r.l, r.b - radius);
    p.line_to(r.l, r.t + radius);
    p.cubic_to(r.l, r.t + k, r.l + k, r.t, r.l + radius, r.t);
    p.close();
    p.finish()
}
fn outline(shape: Shape<'_>) -> Option<Path> {
    match shape {
        Shape::Box(r, radius) => rounded(r, radius),
        Shape::Circle(x, y, r) => PathBuilder::from_circle(x, y, r),
        Shape::Line(x, y, u, v) => {
            let mut p = PathBuilder::new();
            p.move_to(x, y);
            p.line_to(u, v);
            p.finish()
        }
        Shape::Path(points) => {
            let mut p = PathBuilder::new();
            for &point in points {
                match point {
                    Point::Move(x, y) => p.move_to(x, y),
                    Point::Line(x, y) => p.line_to(x, y),
                    Point::Quad(x, y, u, v) => p.quad_to(x, y, u, v),
                    Point::Curve(x, y, u, v, a, b) => p.cubic_to(x, y, u, v, a, b),
                    Point::Close => p.close(),
                }
            }
            p.finish()
        }
        Shape::Dots(_) => None,
    }
}
fn shader(ink: Ink<'_>) -> Shader<'static> {
    let fallback =
        |colors: &[Color]| Shader::SolidColor(color(colors.first().copied().unwrap_or(0)));
    match ink {
        Ink::Solid(c) | Ink::Stroke(c, _) => Shader::SolidColor(color(c)),
        Ink::Linear(x, y, u, v, colors) => LinearGradient::new(
            tiny_skia::Point::from_xy(x, y),
            tiny_skia::Point::from_xy(u, v),
            stops(colors),
            SpreadMode::Pad,
            Transform::identity(),
        )
        .unwrap_or_else(|| fallback(colors)),
        Ink::Radial(x, y, r, colors) => RadialGradient::new(
            tiny_skia::Point::from_xy(x, y),
            tiny_skia::Point::from_xy(x, y),
            r,
            stops(colors),
            SpreadMode::Pad,
            Transform::identity(),
        )
        .unwrap_or_else(|| fallback(colors)),
    }
}
fn stroke(width: f32) -> Stroke {
    Stroke {
        width,
        line_cap: LineCap::Round,
        line_join: LineJoin::Round,
        ..Stroke::default()
    }
}

#[derive(Clone)]
struct State {
    transform: Transform,
    clip: Option<Rc<Mask>>,
    layer: bool,
}
pub struct Canvas<'a> {
    base: &'a mut Pixmap,
    state: State,
    saved: Vec<State>,
    layers: Vec<(Pixmap, f32)>,
    glyphs: Option<&'a mut Glyphs>,
    textures: &'a mut dyn Textures,
}
impl<'a> Canvas<'a> {
    pub fn new(
        base: &'a mut Pixmap,
        glyphs: Option<&'a mut Glyphs>,
        textures: &'a mut dyn Textures,
    ) -> Self {
        Self {
            base,
            state: State {
                transform: Transform::identity(),
                clip: None,
                layer: false,
            },
            saved: Vec::new(),
            layers: Vec::new(),
            glyphs,
            textures,
        }
    }
    pub fn balanced(&self) -> bool {
        self.saved.is_empty() && self.layers.is_empty()
    }
    fn size(&self) -> (u32, u32) {
        (self.base.width(), self.base.height())
    }
    fn target(&mut self) -> PixmapMut<'_> {
        match self.layers.last_mut() {
            Some((layer, _)) => layer.as_mut(),
            None => self.base.as_mut(),
        }
    }
    fn fill(&mut self, path: &Path, paint: &Paint, line: Option<&Stroke>) {
        let transform = self.state.transform;
        let clip = self.state.clip.clone();
        let mask = clip.as_deref();
        let mut target = self.target();
        match line {
            Some(s) => target.stroke_path(path, paint, s, transform, mask),
            None => target.fill_path(path, paint, FillRule::Winding, transform, mask),
        }
    }
    fn image(&mut self, pixmap: &Pixmap, r: Rect, opacity: f32) {
        let (w, h) = (pixmap.width() as f32, pixmap.height() as f32);
        let transform = self
            .state
            .transform
            .pre_translate(r.l, r.t)
            .pre_scale(r.w() / w, r.h() / h);
        let paint = PixmapPaint {
            opacity,
            quality: FilterQuality::Bilinear,
            ..PixmapPaint::default()
        };
        let clip = self.state.clip.clone();
        let mut target = self.target();
        target.draw_pixmap(0, 0, pixmap.as_ref(), &paint, transform, clip.as_deref());
    }
    fn draw_shape(&mut self, shape: Shape<'_>, ink: Ink<'_>) {
        let paint = Paint {
            shader: shader(ink),
            ..Paint::default()
        };
        let line = match ink {
            Ink::Stroke(_, w) => Some(stroke(w)),
            _ => None,
        };
        if let Shape::Dots(points) = shape {
            // Android draws each point as a round cap as wide as the stroke.
            let radius = line.map_or(0.5, |s| (s.width / 2.).max(0.5));
            let mut p = PathBuilder::new();
            for xy in points.chunks_exact(2) {
                p.push_circle(xy[0], xy[1], radius);
            }
            if let Some(path) = p.finish() {
                self.fill(&path, &paint, None);
            }
            return;
        }
        // An open line has no interior, so even Solid ink strokes it.
        let line = match (shape, line) {
            (Shape::Line(..), None) => Some(stroke(0.)),
            (_, line) => line,
        };
        if let Some(path) = outline(shape) {
            self.fill(&path, &paint, line.as_ref());
        }
    }
    fn clip(&mut self, shape: Shape<'_>) {
        let Some(path) = outline(shape) else {
            // Nothing survives an empty clip.
            let (w, h) = self.size();
            self.state.clip = Mask::new(w, h).map(Rc::new);
            return;
        };
        let transform = self.state.transform;
        let mask = match self.state.clip.take() {
            Some(old) => {
                let mut mask = Rc::unwrap_or_clone(old);
                mask.intersect_path(&path, FillRule::Winding, true, transform);
                Some(mask)
            }
            None => {
                let (w, h) = self.size();
                Mask::new(w, h).map(|mut mask| {
                    mask.fill_path(&path, FillRule::Winding, true, transform);
                    mask
                })
            }
        };
        self.state.clip = mask.map(Rc::new);
    }
    fn restore(&mut self) {
        let Some(previous) = self.saved.pop() else {
            return;
        };
        let closing = std::mem::replace(&mut self.state, previous);
        if closing.layer
            && let Some((layer, opacity)) = self.layers.pop()
        {
            let paint = PixmapPaint {
                opacity,
                ..PixmapPaint::default()
            };
            let clip = self.state.clip.clone();
            let mut target = self.target();
            target.draw_pixmap(
                0,
                0,
                layer.as_ref(),
                &paint,
                Transform::identity(),
                clip.as_deref(),
            );
        }
    }
    #[allow(clippy::too_many_arguments)]
    fn text(&mut self, s: &str, x: f32, y: f32, size: f32, c: Color, weight: Weight, a: Align) {
        let Some(glyphs) = self.glyphs.take() else {
            return;
        };
        let (placed, width) = glyphs.layout(s, size, weight);
        let x = match a {
            Align::Left => x,
            Align::Center => x - width / 2.,
            Align::Right => x - width,
        };
        let scale = glyphs.scale(size, weight);
        let mut paint = Paint::default();
        paint.set_color(color(c));
        let base = self.state.transform;
        for p in placed {
            if let Some(path) = glyphs.outline(weight, p.glyph) {
                self.state.transform = base.pre_translate(x + p.x, y).pre_scale(scale, -scale);
                self.fill(path, &paint, None);
            }
        }
        self.state.transform = base;
        self.glyphs = Some(glyphs);
    }
    /// Draw an axis aligned image at whole device pixels, from a texture
    /// already resampled to that size. Opaque art is copied row by row.
    fn aligned(&mut self, image: &Image, texture: &Rc<Texture>, r: Rect, tint: Color) -> bool {
        let t = self.state.transform;
        if t.kx != 0. || t.ky != 0. || t.sx <= 0. || t.sy <= 0. {
            return false;
        }
        let (x, y) = ((r.l * t.sx + t.tx).round(), (r.t * t.sy + t.ty).round());
        let (w, h) = ((r.w() * t.sx).round(), (r.h() * t.sy).round());
        if !(1.0..=4096.).contains(&w) || !(1.0..=4096.).contains(&h) {
            return false;
        }
        let (w, h) = (w as u32, h as u32);
        let texture = if (w, h) == (texture.pixmap.width(), texture.pixmap.height()) {
            texture.clone()
        } else {
            match self.textures.scaled(image, w, h) {
                Some(t) => t,
                None => return false,
            }
        };
        let opacity = if texture.mask {
            1.
        } else {
            f32::from((tint >> 24) as u8) / 255.
        };
        let tinted;
        let pixmap = if texture.mask {
            match Self::tinted(&texture, tint) {
                Some(p) => {
                    tinted = p;
                    &tinted
                }
                None => return true,
            }
        } else {
            &texture.pixmap
        };
        let alpha = (opacity * 255.).round() as u32;
        let clip = self.state.clip.clone();
        let opaque = texture.opaque && alpha == 255 && clip.is_none();
        self.blend(pixmap, x as i32, y as i32, alpha, opaque, clip.as_deref());
        true
    }
    /// Source-over at whole pixels. tiny-skia's general pipeline costs
    /// several times more for this, the most common draw in a frame.
    fn blend(
        &mut self,
        source: &Pixmap,
        x: i32,
        y: i32,
        alpha: u32,
        opaque: bool,
        clip: Option<&Mask>,
    ) {
        let mut target = self.target();
        let (tw, th) = (target.width() as i32, target.height() as i32);
        let (sw, sh) = (source.width() as i32, source.height() as i32);
        let (left, right) = (x.max(0), (x + sw).min(tw));
        if left >= right || alpha == 0 {
            return;
        }
        let row = (right - left) as usize * 4;
        let data = target.data_mut();
        let coverage = clip.map(Mask::data);
        for sy in 0..sh {
            let ty = y + sy;
            if !(0..th).contains(&ty) {
                continue;
            }
            let from = (sy * sw + (left - x)) as usize * 4;
            let to = (ty * tw + left) as usize * 4;
            let src = &source.data()[from..from + row];
            let dst = &mut data[to..to + row];
            if opaque {
                dst.copy_from_slice(src);
                continue;
            }
            let mask = coverage.map(|m| &m[(ty * tw + left) as usize..][..row / 4]);
            for (i, (d, s)) in dst.chunks_exact_mut(4).zip(src.chunks_exact(4)).enumerate() {
                let mut a = alpha;
                if let Some(m) = mask {
                    a = a * u32::from(m[i]) / 255;
                }
                let sa = u32::from(s[3]) * a / 255;
                if sa == 0 {
                    continue;
                }
                let keep = 255 - sa;
                for c in 0..4 {
                    let v = u32::from(s[c]) * a / 255 + (u32::from(d[c]) * keep + 127) / 255;
                    d[c] = v.min(255) as u8;
                }
            }
        }
    }
    fn tinted(texture: &Texture, tint: Color) -> Option<Pixmap> {
        let mut out = texture.pixmap.clone();
        let tint = color(tint).premultiply().to_color_u8();
        for (px, src) in out.pixels_mut().iter_mut().zip(texture.pixmap.pixels()) {
            let a = u16::from(src.alpha());
            let scale = |v: u8| ((u16::from(v) * a + 127) / 255) as u8;
            *px = tiny_skia::PremultipliedColorU8::from_rgba(
                scale(tint.red()),
                scale(tint.green()),
                scale(tint.blue()),
                scale(tint.alpha()),
            )?;
        }
        Some(out)
    }
}
impl Painter for Canvas<'_> {
    fn draw(&mut self, op: Op<'_>) {
        match op {
            Op::Save => {
                self.saved.push(self.state.clone());
                self.state.layer = false;
            }
            Op::Layer(bounds, alpha) => {
                self.saved.push(self.state.clone());
                let (w, h) = self.size();
                if let Some(layer) = Pixmap::new(w, h) {
                    self.state.layer = true;
                    self.layers.push((layer, f32::from(alpha) / 255.));
                }
                // As on Android, a layer only shows what lands in its bounds.
                self.clip(Shape::Box(bounds, 0.));
            }
            Op::Restore => self.restore(),
            Op::Translate(x, y) => self.state.transform = self.state.transform.pre_translate(x, y),
            Op::Scale(x, y) => self.state.transform = self.state.transform.pre_scale(x, y),
            Op::Rotate(degrees) => {
                self.state.transform = self
                    .state
                    .transform
                    .pre_concat(Transform::from_rotate(degrees))
            }
            Op::Clip(shape) => self.clip(shape),
            Op::Draw(shape, ink) => self.draw_shape(shape, ink),
            Op::Text(s, x, y, size, c, weight, align) => self.text(s, x, y, size, c, weight, align),
            Op::Image(image, r, tint) => {
                let Some(texture) = self.textures.get(image) else {
                    return;
                };
                if self.aligned(image, &texture, r, tint) {
                    return;
                }
                if texture.mask {
                    if let Some(pixmap) = Self::tinted(&texture, tint) {
                        self.image(&pixmap, r, 1.);
                    }
                } else {
                    // A full color bitmap only takes the paint's alpha.
                    let opacity = f32::from((tint >> 24) as u8) / 255.;
                    self.image(&texture.pixmap, r, opacity);
                }
            }
            Op::ClippedImage(image, r, shape) => {
                let Some(texture) = self.textures.get(image) else {
                    return;
                };
                let (w, h) = (
                    texture.pixmap.width() as f32,
                    texture.pixmap.height() as f32,
                );
                let Some(path) = outline(shape) else {
                    return;
                };
                let paint = Paint {
                    shader: Pattern::new(
                        texture.pixmap.as_ref(),
                        SpreadMode::Pad,
                        FilterQuality::Bilinear,
                        1.,
                        Transform::from_translate(r.l, r.t).pre_scale(r.w() / w, r.h() / h),
                    ),
                    ..Paint::default()
                };
                self.fill(&path, &paint, None);
            }
        }
    }
    fn measure(&mut self, s: &str, size: f32, weight: Weight) -> f32 {
        match &mut self.glyphs {
            Some(g) => g.measure(s, size, weight),
            None => s.chars().count() as f32 * size * 0.55,
        }
    }
    fn request(&mut self, image: &Image) -> Option<Size> {
        self.textures.size(image)
    }
    fn failed(&self, image: &Image) -> bool {
        self.textures.failed(image)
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
}
