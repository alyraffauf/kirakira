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
        read_px, rrect_sdf, scale_u32, write_px,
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

fn intersect_mask_with_rect(mask: &mut Mask, rect: ClipRect, ox: i32, oy: i32) {
    let w = mask.width() as i32;
    let h = mask.height() as i32;
    let local = ClipRect {
        l: (rect.l - ox).clamp(0, w),
        t: (rect.t - oy).clamp(0, h),
        r: (rect.r - ox).clamp(0, w),
        b: (rect.b - oy).clamp(0, h),
    };
    let stride = w as usize;
    let data = mask.data_mut();
    if local.empty() {
        data.fill(0);
        return;
    }
    if local.t > 0 {
        data[..local.t as usize * stride].fill(0);
    }
    for y in local.t..local.b {
        let row = y as usize * stride;
        if local.l > 0 {
            data[row..row + local.l as usize].fill(0);
        }
        if local.r < w {
            data[row + local.r as usize..row + stride].fill(0);
        }
    }
    if local.b < h {
        data[local.b as usize * stride..].fill(0);
    }
}

/// Shared row geometry for axis-aligned rounded rectangles (`fill_rrect` and `clipped_box_image`).
struct RRectGeom {
    dl: f32,
    dt: f32,
    dr: f32,
    db: f32,
    cx: f32,
    cy: f32,
    hx: f32,
    hy: f32,
    rad: f32,
    inner_hx: f32,
    inner_hy: f32,
    r_out_sq: f32,
    r_in_sq: f32,
}
impl RRectGeom {
    fn new(dl: f32, dt: f32, dr: f32, db: f32, rad: f32) -> Self {
        let hx = (dr - dl) * 0.5;
        let hy = (db - dt) * 0.5;
        let rad = rad.min(hx).min(hy).max(0.0);
        let r_in = (rad - 0.5).max(0.0);
        Self {
            dl,
            dt,
            dr,
            db,
            cx: (dl + dr) * 0.5,
            cy: (dt + db) * 0.5,
            hx,
            hy,
            rad,
            inner_hx: hx - rad,
            inner_hy: hy - rad,
            r_out_sq: (rad + 0.5) * (rad + 0.5),
            r_in_sq: r_in * r_in,
        }
    }
    /// Returns `(xl, xr, fl, fr, v_cov)` with normalized `xl <= fl <= fr <= xr`
    /// so `(xl..fl).chain(fr..xr)` never visits a pixel twice.
    #[inline]
    fn row_spans(&self, py: f32, clip: ClipRect) -> Option<(i32, i32, i32, i32, f32)> {
        let qy = (py - self.cy).abs() - self.inner_hy;
        if self.rad <= 0.0 || qy <= -0.5 {
            let v_cov = if self.rad <= 0.0 {
                ((py - self.dt + 0.5).min(self.db - py + 0.5)).clamp(0.0, 1.0)
            } else {
                1.0
            };
            if v_cov <= 0.0 {
                return None;
            }
            let fl = ((self.dl + 0.5).ceil() as i32).clamp(clip.l, clip.r);
            let fr = ((self.dr - 0.5).floor() as i32).clamp(clip.l, clip.r);
            let (fl, fr) = if fl < fr { (fl, fr) } else { (clip.l, clip.l) };
            return Some((clip.l, clip.r, fl, fr, v_cov));
        }
        let dy = qy.max(0.0);
        let dy_sq = dy * dy;
        if dy_sq >= self.r_out_sq {
            return None;
        }
        let outer_dx = (self.r_out_sq - dy_sq).sqrt();
        let xl = ((self.cx - self.inner_hx - outer_dx).floor() as i32).max(clip.l);
        let xr = ((self.cx + self.inner_hx + outer_dx).ceil() as i32).min(clip.r);
        if xl >= xr {
            return None;
        }
        let v_cov = (0.5 - (qy - self.rad)).clamp(0.0, 1.0);
        if v_cov <= 0.0 {
            return None;
        }
        if dy_sq < self.r_in_sq {
            let inner_dx = (self.r_in_sq - dy_sq).sqrt();
            let fl = ((self.cx - self.inner_hx - inner_dx).ceil() as i32).clamp(xl, xr);
            let fr = ((self.cx + self.inner_hx + inner_dx).floor() as i32).clamp(xl, xr);
            let (fl, fr) = if fl < fr { (fl, fr) } else { (xl, xl) };
            Some((xl, xr, fl, fr, v_cov))
        } else {
            Some((xl, xr, xl, xl, v_cov))
        }
    }
}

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
pub struct Canvas<'a> {
    base: &'a mut Pixmap,
    state: State,
    saved: Vec<State>,
    layers: Vec<Layer>,
    glyphs: Option<&'a mut Glyphs>,
    textures: &'a mut dyn Textures,
    /// Optional list of bounding boxes of every draw made on the base pixmap.
    dirty: Option<Vec<ClipRect>>,
    /// Resample textures into the scaled cache on the first miss (for static layers).
    cache_scaled_immediately: bool,
}
impl<'a> Canvas<'a> {
    pub fn new(
        base: &'a mut Pixmap,
        glyphs: Option<&'a mut Glyphs>,
        textures: &'a mut dyn Textures,
    ) -> Self {
        Self::with_scaling(base, glyphs, textures, false)
    }
    /// Create a canvas for a static cached layer whose textures should be
    /// resampled into the scaled cache on the first draw.
    pub fn new_static(
        base: &'a mut Pixmap,
        glyphs: Option<&'a mut Glyphs>,
        textures: &'a mut dyn Textures,
    ) -> Self {
        Self::with_scaling(base, glyphs, textures, true)
    }
    fn with_scaling(
        base: &'a mut Pixmap,
        glyphs: Option<&'a mut Glyphs>,
        textures: &'a mut dyn Textures,
        cache_scaled_immediately: bool,
    ) -> Self {
        let clip_rect = ClipRect::full(base.width(), base.height());
        Self {
            base,
            state: State {
                transform: Transform::identity(),
                clip_rect,
                clip_mask: None,
                layer: false,
            },
            saved: Vec::new(),
            layers: Vec::new(),
            glyphs,
            textures,
            dirty: None,
            cache_scaled_immediately,
        }
    }
    /// Record bounding boxes of all base draws (used for dirty-rect compositing).
    pub fn track_dirty(&mut self) {
        self.dirty = Some(Vec::new());
    }
    pub fn take_dirty(&mut self) -> Vec<ClipRect> {
        self.dirty.take().unwrap_or_default()
    }
    pub fn balanced(&self) -> bool {
        self.saved.is_empty() && self.layers.is_empty()
    }
    fn note_dirty(&mut self, rect: ClipRect) {
        if self.layers.is_empty()
            && let Some(dirty) = &mut self.dirty
        {
            let clipped = rect.intersect(self.state.clip_rect);
            if clipped.empty() {
                return;
            }
            // Drop rects already contained in the previous entry (e.g., star + center dot).
            if let Some(last) = dirty.last_mut() {
                if clipped.l >= last.l
                    && clipped.t >= last.t
                    && clipped.r <= last.r
                    && clipped.b <= last.b
                {
                    return;
                }
                if last.l >= clipped.l
                    && last.t >= clipped.t
                    && last.r <= clipped.r
                    && last.b <= clipped.b
                {
                    *last = clipped;
                    return;
                }
            }
            dirty.push(clipped);
        }
    }
    fn origin(&self) -> (i32, i32) {
        self.layers.last().map_or((0, 0), |l| (l.x, l.y))
    }
    fn target_size(&self) -> (u32, u32) {
        match self.layers.last() {
            Some(Layer {
                pixmap: Some(p), ..
            }) => (p.width(), p.height()),
            Some(_) => (0, 0),
            None => (self.base.width(), self.base.height()),
        }
    }
    fn target(&mut self) -> Option<PixmapMut<'_>> {
        match self.layers.last_mut() {
            Some(Layer { pixmap, .. }) => pixmap.as_mut().map(Pixmap::as_mut),
            None => Some(self.base.as_mut()),
        }
    }
    fn axis_aligned(&self) -> bool {
        let t = self.state.transform;
        t.kx == 0. && t.ky == 0. && t.sx > 0. && t.sy > 0.
    }
    fn device_bounds(&self, l: f32, t: f32, r: f32, b: f32) -> (f32, f32, f32, f32) {
        let mut pts = [
            tiny_skia::Point::from_xy(l, t),
            tiny_skia::Point::from_xy(r, t),
            tiny_skia::Point::from_xy(l, b),
            tiny_skia::Point::from_xy(r, b),
        ];
        self.state.transform.map_points(&mut pts);
        let dl = pts.iter().map(|p| p.x).fold(f32::INFINITY, f32::min);
        let dt = pts.iter().map(|p| p.y).fold(f32::INFINITY, f32::min);
        let dr = pts.iter().map(|p| p.x).fold(f32::NEG_INFINITY, f32::max);
        let db = pts.iter().map(|p| p.y).fold(f32::NEG_INFINITY, f32::max);
        (dl, dt, dr, db)
    }
    /// Return a mask for a general tiny-skia draw without mutating `state.clip_mask`,
    /// so subsequent fast-path draws in the same save scope stay accelerated.
    fn mask_for_bounds(&self, dev_l: f32, dev_t: f32, dev_r: f32, dev_b: f32) -> Option<Rc<Mask>> {
        if let Some(mask) = &self.state.clip_mask {
            return Some(mask.clone());
        }
        let cr = self.state.clip_rect;
        if cr.contains_bounds(dev_l, dev_t, dev_r, dev_b) {
            return None;
        }
        let (ox, oy) = self.origin();
        let (tw, th) = self.target_size();
        if tw == 0 || th == 0 {
            return None;
        }
        let mut mask = Mask::new(tw, th)?;
        let local = ClipRect {
            l: (cr.l - ox).clamp(0, tw as i32),
            t: (cr.t - oy).clamp(0, th as i32),
            r: (cr.r - ox).clamp(0, tw as i32),
            b: (cr.b - oy).clamp(0, th as i32),
        };
        if !local.empty() {
            let data = mask.data_mut();
            let stride = tw as usize;
            let row_len = (local.r - local.l) as usize;
            for y in local.t..local.b {
                let start = y as usize * stride + local.l as usize;
                data[start..start + row_len].fill(255);
            }
        }
        Some(Rc::new(mask))
    }
    fn fill(&mut self, path: &Path, paint: &Paint, line: Option<&Stroke>) {
        if self.state.clip_rect.empty() {
            return;
        }
        let b = path.bounds();
        let pad = line.map_or(1.0, |s| s.width * 0.5 + 1.5);
        let (dl, dt, dr, db) = self.device_bounds(
            b.left() - pad,
            b.top() - pad,
            b.right() + pad,
            b.bottom() + pad,
        );
        if !self.state.clip_rect.intersects_bounds(dl, dt, dr, db) {
            return;
        }
        let bounds = ClipRect {
            l: dl.floor() as i32,
            t: dt.floor() as i32,
            r: dr.ceil() as i32,
            b: db.ceil() as i32,
        };
        let clipped = bounds.intersect(self.state.clip_rect);
        if clipped.empty() {
            return;
        }
        self.note_dirty(clipped);
        // When a path straddles a rectangular clip without a complex mask,
        // rasterize into a tight temporary pixmap instead of allocating a
        // full-screen clip mask.
        if self.state.clip_mask.is_none() && !self.state.clip_rect.contains_bounds(dl, dt, dr, db) {
            let bw = (clipped.r - clipped.l) as u32;
            let bh = (clipped.b - clipped.t) as u32;
            if let Some(mut scratch) = Pixmap::new(bw, bh) {
                let transform = self
                    .state
                    .transform
                    .post_translate(-clipped.l as f32, -clipped.t as f32);
                match line {
                    Some(s) => scratch.stroke_path(path, paint, s, transform, None),
                    None => scratch.fill_path(path, paint, FillRule::Winding, transform, None),
                }
                self.blend_pixmap_raw(&scratch, clipped.l, clipped.t, 255);
                return;
            }
        }
        let clip = self.mask_for_bounds(dl, dt, dr, db);
        let (ox, oy) = self.origin();
        let transform = self.state.transform.post_translate(-ox as f32, -oy as f32);
        let Some(mut target) = self.target() else {
            return;
        };
        match line {
            Some(s) => target.stroke_path(path, paint, s, transform, clip.as_deref()),
            None => target.fill_path(path, paint, FillRule::Winding, transform, clip.as_deref()),
        }
    }
    fn image(&mut self, pixmap: &Pixmap, r: Rect, opacity: f32) {
        if self.state.clip_rect.empty() {
            return;
        }
        let (w, h) = (pixmap.width() as f32, pixmap.height() as f32);
        let (dl, dt, dr, db) = self.device_bounds(r.l, r.t, r.r, r.b);
        if !self.state.clip_rect.intersects_bounds(dl, dt, dr, db) {
            return;
        }
        self.note_dirty(ClipRect {
            l: dl.floor() as i32,
            t: dt.floor() as i32,
            r: dr.ceil() as i32,
            b: db.ceil() as i32,
        });
        let clip = self.mask_for_bounds(dl, dt, dr, db);
        let (ox, oy) = self.origin();
        let transform = self
            .state
            .transform
            .pre_translate(r.l, r.t)
            .pre_scale(r.w() / w, r.h() / h)
            .post_translate(-ox as f32, -oy as f32);
        let paint = PixmapPaint {
            opacity,
            quality: FilterQuality::Bilinear,
            ..PixmapPaint::default()
        };
        let Some(mut target) = self.target() else {
            return;
        };
        target.draw_pixmap(0, 0, pixmap.as_ref(), &paint, transform, clip.as_deref());
    }
    /// Fast axis-aligned solid or vertical-gradient rounded rectangle fill.
    fn fast_box(&mut self, r: Rect, radius: f32, ink: Ink<'_>) -> bool {
        if !self.axis_aligned() || self.state.clip_mask.is_some() {
            return false;
        }
        let t = self.state.transform;
        let dl = r.l * t.sx + t.tx;
        let dt = r.t * t.sy + t.ty;
        let dr = r.r * t.sx + t.tx;
        let db = r.b * t.sy + t.ty;
        if dr <= dl || db <= dt {
            return true;
        }
        let uniform = (t.sx - t.sy).abs() <= 1e-4;
        let rad = radius.min(r.w() * 0.5).min(r.h() * 0.5).max(0.0);
        if rad > 0.0 && !uniform {
            return false;
        }
        let dev_rad = rad * t.sx;
        match ink {
            Ink::Solid(c) => {
                self.fill_rrect(dl, dt, dr, db, dev_rad, |_| premul_u32(c));
                true
            }
            Ink::Linear(x0, y0, x1, y1, colors) if (x0 - x1).abs() <= 1e-4 && colors.len() >= 2 => {
                let dy0 = y0 * t.sy + t.ty;
                let dy1 = y1 * t.sy + t.ty;
                let span = dy1 - dy0;
                if span.abs() <= 1e-4 {
                    let c = premul_u32(colors[0]);
                    self.fill_rrect(dl, dt, dr, db, dev_rad, |_| c);
                } else {
                    self.fill_rrect(dl, dt, dr, db, dev_rad, |py| {
                        eval_gradient(colors, (py - dy0) / span)
                    });
                }
                true
            }
            Ink::Stroke(c, w) if uniform && w > 0.0 => {
                self.stroke_rrect(dl, dt, dr, db, dev_rad, w * t.sx, premul_u32(c));
                true
            }
            _ => false,
        }
    }
    fn fill_rrect(
        &mut self,
        dl: f32,
        dt: f32,
        dr: f32,
        db: f32,
        rad: f32,
        row_color: impl Fn(f32) -> u32,
    ) {
        let clip = self.state.clip_rect.intersect(ClipRect {
            l: dl.floor() as i32,
            t: dt.floor() as i32,
            r: dr.ceil() as i32,
            b: db.ceil() as i32,
        });
        if clip.empty() {
            return;
        }
        self.note_dirty(clip);
        let (ox, oy) = self.origin();
        let Some(mut target) = self.target() else {
            return;
        };
        let tw = target.width() as i32;
        let data = target.data_mut();
        let g = RRectGeom::new(dl, dt, dr, db, rad);

        for y in clip.t..clip.b {
            let py = y as f32 + 0.5;
            let src = row_color(py);
            if src >> 24 == 0 {
                continue;
            }
            let Some((xl, xr, fl, fr, v_cov)) = g.row_spans(py, clip) else {
                continue;
            };
            let row_off = ((y - oy) * tw - ox) as isize;
            if fl < fr {
                let row_px = if v_cov >= 1.0 {
                    src
                } else {
                    scale_u32(src, (v_cov * 255.0).round() as u32)
                };
                let s = ((row_off + fl as isize) as usize) * 4;
                let e = ((row_off + fr as isize) as usize) * 4;
                fill_row_premul(&mut data[s..e], row_px);
            }
            for x in (xl..fl).chain(fr..xr) {
                let px = x as f32 + 0.5;
                let cov = if g.rad <= 0.0 {
                    let h_cov = ((px - g.dl + 0.5).min(g.dr - px + 0.5)).clamp(0.0, 1.0);
                    (h_cov * v_cov * 255.0).round() as u32
                } else {
                    let dist = rrect_sdf(px, py, g.cx, g.cy, g.hx, g.hy, g.rad);
                    ((0.5 - dist).clamp(0.0, 1.0) * 255.0).round() as u32
                };
                if cov > 0 {
                    let o = ((row_off + x as isize) as usize) * 4;
                    let px_out = blend_over_u32(read_px(&data[o..o + 4]), scale_u32(src, cov));
                    write_px(&mut data[o..o + 4], px_out);
                }
            }
        }
    }
    #[allow(clippy::too_many_arguments)]
    fn stroke_rrect(&mut self, dl: f32, dt: f32, dr: f32, db: f32, rad: f32, width: f32, src: u32) {
        if src >> 24 == 0 {
            return;
        }
        let half = width * 0.5;
        let ol = dl - half;
        let ot = dt - half;
        let or = dr + half;
        let ob = db + half;
        let clip = self.state.clip_rect.intersect(ClipRect {
            l: ol.floor() as i32,
            t: ot.floor() as i32,
            r: or.ceil() as i32,
            b: ob.ceil() as i32,
        });
        if clip.empty() {
            return;
        }
        self.note_dirty(clip);
        let (ox, oy) = self.origin();
        let Some(mut target) = self.target() else {
            return;
        };
        let tw = target.width() as i32;
        let data = target.data_mut();
        let cx = (dl + dr) * 0.5;
        let cy = (dt + db) * 0.5;
        let hx_o = (or - ol) * 0.5;
        let hy_o = (ob - ot) * 0.5;
        let rad_o = if rad > 0.0 {
            (rad + half).min(hx_o).min(hy_o)
        } else {
            0.0
        };
        let hx_i = ((dr - dl) * 0.5 - half).max(0.0);
        let hy_i = ((db - dt) * 0.5 - half).max(0.0);
        let rad_i = (rad - half).max(0.0).min(hx_i).min(hy_i);
        let has_hole = hx_i > 0.5 && hy_i > 0.5;
        let inner_hx_o = hx_o - rad_o;
        let inner_hy_o = hy_o - rad_o;
        let inner_hx_i = hx_i - rad_i;
        let inner_hy_i = hy_i - rad_i;
        let r_o_sq = (rad_o + 0.5) * (rad_o + 0.5);
        let r_i_in = (rad_i - 0.5).max(0.0);
        let r_i_in_sq = r_i_in * r_i_in;

        for y in clip.t..clip.b {
            let py = y as f32 + 0.5;
            let row_off = ((y - oy) * tw - ox) as isize;
            // Compute outer x bounds for this row.
            let qy_o = (py - cy).abs() - inner_hy_o;
            let (xl, xr) = if qy_o <= 0.0 {
                (clip.l, clip.r)
            } else {
                let dy_sq = qy_o * qy_o;
                if dy_sq >= r_o_sq {
                    continue;
                }
                let dx = (r_o_sq - dy_sq).sqrt();
                (
                    ((cx - inner_hx_o - dx).floor() as i32).max(clip.l),
                    ((cx + inner_hx_o + dx).ceil() as i32).min(clip.r),
                )
            };
            if xl >= xr {
                continue;
            }
            // Compute inner completely-hollow x span to skip the empty center.
            let mut hole = None;
            if has_hole {
                let ay = (py - cy).abs();
                if ay <= hy_i - 0.5 {
                    let qy_i = ay - inner_hy_i;
                    if qy_i <= 0.0 {
                        let hl = ((cx - hx_i + 0.5).ceil() as i32).clamp(xl, xr);
                        let hr = ((cx + hx_i - 0.5).floor() as i32).clamp(xl, xr);
                        if hl < hr {
                            hole = Some((hl, hr));
                        }
                    } else if qy_i * qy_i < r_i_in_sq {
                        let dx = (r_i_in_sq - qy_i * qy_i).sqrt();
                        let hl = ((cx - inner_hx_i - dx).ceil() as i32).clamp(xl, xr);
                        let hr = ((cx + inner_hx_i + dx).floor() as i32).clamp(xl, xr);
                        if hl < hr {
                            hole = Some((hl, hr));
                        }
                    }
                }
            }
            let paint_px = |data: &mut [u8], x: i32| {
                let px = x as f32 + 0.5;
                let d_out = rrect_sdf(px, py, cx, cy, hx_o, hy_o, rad_o);
                let c_out = (0.5 - d_out).clamp(0.0, 1.0);
                if c_out <= 0.0 {
                    return;
                }
                let c_in = if has_hole {
                    (0.5 - rrect_sdf(px, py, cx, cy, hx_i, hy_i, rad_i)).clamp(0.0, 1.0)
                } else {
                    0.0
                };
                let cov = ((c_out - c_in).max(0.0) * 255.0).round() as u32;
                if cov > 0 {
                    let o = ((row_off + x as isize) as usize) * 4;
                    let out = blend_over_u32(read_px(&data[o..o + 4]), scale_u32(src, cov));
                    write_px(&mut data[o..o + 4], out);
                }
            };
            if let Some((hl, hr)) = hole {
                for x in xl..hl {
                    paint_px(data, x);
                }
                for x in hr..xr {
                    paint_px(data, x);
                }
            } else {
                // Top or bottom edge band: flat horizontal middle can fill in one run.
                let flat_hx = if has_hole {
                    inner_hx_o.min(inner_hx_i)
                } else {
                    inner_hx_o
                };
                let fl = ((cx - flat_hx).ceil() as i32).clamp(xl, xr);
                let fr = ((cx + flat_hx).floor() as i32).clamp(xl, xr);
                let (flat_l, flat_r) = if fl < fr { (fl, fr) } else { (xl, xl) };
                for x in xl..flat_l {
                    paint_px(data, x);
                }
                if flat_l < flat_r {
                    let d_out = rrect_sdf(cx, py, cx, cy, hx_o, hy_o, rad_o);
                    let c_out = (0.5 - d_out).clamp(0.0, 1.0);
                    let c_in = if has_hole {
                        (0.5 - rrect_sdf(cx, py, cx, cy, hx_i, hy_i, rad_i)).clamp(0.0, 1.0)
                    } else {
                        0.0
                    };
                    let cov = ((c_out - c_in).max(0.0) * 255.0).round() as u32;
                    if cov > 0 {
                        let s = ((row_off + flat_l as isize) as usize) * 4;
                        let e = ((row_off + flat_r as isize) as usize) * 4;
                        fill_row_premul(&mut data[s..e], scale_u32(src, cov));
                    }
                }
                for x in flat_r..xr {
                    paint_px(data, x);
                }
            }
        }
    }
    fn draw_shape(&mut self, shape: Shape<'_>, ink: Ink<'_>) {
        if let Shape::Box(r, radius) = shape
            && self.fast_box(r, radius, ink)
        {
            return;
        }
        if let (Shape::Circle(cx, cy, r), Ink::Solid(c)) = (shape, ink)
            && self.axis_aligned()
            && self.state.clip_mask.is_none()
            && (self.state.transform.sx - self.state.transform.sy).abs() <= 1e-4
        {
            let t = self.state.transform;
            let dcx = cx * t.sx + t.tx;
            let dcy = cy * t.sy + t.ty;
            let dr = r * t.sx;
            if dr > 0.0 {
                self.fill_rrect(dcx - dr, dcy - dr, dcx + dr, dcy + dr, dr, |_| {
                    premul_u32(c)
                });
            }
            return;
        }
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
        if let Shape::Box(r, radius) = shape
            && radius <= 0.
            && self.axis_aligned()
        {
            let t = self.state.transform;
            let dev = ClipRect {
                l: (r.l * t.sx + t.tx).round() as i32,
                t: (r.t * t.sy + t.ty).round() as i32,
                r: (r.r * t.sx + t.tx).round() as i32,
                b: (r.b * t.sy + t.ty).round() as i32,
            };
            self.state.clip_rect = self.state.clip_rect.intersect(dev);
            if let Some(old) = self.state.clip_mask.take() {
                let (ox, oy) = self.origin();
                let mut mask = Rc::unwrap_or_clone(old);
                intersect_mask_with_rect(&mut mask, self.state.clip_rect, ox, oy);
                self.state.clip_mask = Some(Rc::new(mask));
            }
            return;
        }
        let (tw, th) = self.target_size();
        if tw == 0 || th == 0 {
            self.state.clip_rect = ClipRect::EMPTY;
            return;
        }
        let Some(path) = outline(shape) else {
            // Nothing survives an empty clip.
            self.state.clip_rect = ClipRect::EMPTY;
            self.state.clip_mask = Mask::new(tw, th).map(Rc::new);
            return;
        };
        let (ox, oy) = self.origin();
        let transform = self.state.transform.post_translate(-ox as f32, -oy as f32);
        let mask = match self.state.clip_mask.take() {
            Some(old) => {
                let mut mask = Rc::unwrap_or_clone(old);
                mask.intersect_path(&path, FillRule::Winding, true, transform);
                Some(mask)
            }
            None => Mask::new(tw, th).map(|mut mask| {
                mask.fill_path(&path, FillRule::Winding, true, transform);
                intersect_mask_with_rect(&mut mask, self.state.clip_rect, ox, oy);
                mask
            }),
        };
        self.state.clip_mask = mask.map(Rc::new);
    }
    fn push_layer(&mut self, bounds: Rect, alpha: u8) {
        self.saved.push(self.state.clone());
        let (dl, dt, dr, db) = self.device_bounds(bounds.l, bounds.t, bounds.r, bounds.b);
        let dev = self.state.clip_rect.intersect(ClipRect {
            l: dl.floor() as i32,
            t: dt.floor() as i32,
            r: dr.ceil() as i32,
            b: db.ceil() as i32,
        });
        let rotated = !self.axis_aligned();
        self.state.layer = true;
        self.state.clip_rect = dev;
        // Parent clip mask applies when restoring the layer back onto its parent.
        self.state.clip_mask = None;
        let pixmap = if !dev.empty() {
            Pixmap::new((dev.r - dev.l) as u32, (dev.b - dev.t) as u32)
        } else {
            None
        };
        self.layers.push(Layer {
            pixmap,
            x: dev.l,
            y: dev.t,
            opacity: alpha,
        });
        // Preserve rotated layer bounds inside the tight axis-aligned allocation.
        if rotated && !dev.empty() {
            self.clip(Shape::Box(bounds, 0.));
        }
    }
    fn restore(&mut self) {
        let Some(previous) = self.saved.pop() else {
            return;
        };
        let closing = std::mem::replace(&mut self.state, previous);
        if closing.layer
            && let Some(layer) = self.layers.pop()
            && let Some(pixmap) = layer.pixmap
        {
            self.blend_pixmap_raw(&pixmap, layer.x, layer.y, u32::from(layer.opacity));
        }
    }
    fn blend_alpha_mask(&mut self, alpha: &[u8], w: i32, h: i32, x: i32, y: i32, tint: Color) {
        let src = premul_u32(tint);
        if src >> 24 == 0 {
            return;
        }
        let clip = self.state.clip_rect.intersect(ClipRect {
            l: x,
            t: y,
            r: x + w,
            b: y + h,
        });
        if clip.empty() {
            return;
        }
        self.note_dirty(clip);
        let (ox, oy) = self.origin();
        let clip_mask = self.state.clip_mask.clone();
        let Some(mut target) = self.target() else {
            return;
        };
        let tw = target.width() as i32;
        let data = target.data_mut();
        let coverage = clip_mask.as_deref().map(Mask::data);
        let src_opaque = src >> 24 == 255;

        for ty in clip.t..clip.b {
            let sy = ty - y;
            let s_row = &alpha[(sy * w + (clip.l - x)) as usize..][..(clip.r - clip.l) as usize];
            let dst_start = ((ty - oy) * tw + (clip.l - ox)) as usize;
            let d_row = &mut data[dst_start * 4..(dst_start + s_row.len()) * 4];
            if let Some(m) = coverage {
                let m_row = &m[dst_start..dst_start + s_row.len()];
                for ((d, &a), &mc) in d_row.chunks_exact_mut(4).zip(s_row).zip(m_row) {
                    let cov = div255(u32::from(a) * u32::from(mc));
                    if cov == 0 {
                        continue;
                    }
                    if cov == 255 && src_opaque {
                        write_px(d, src);
                    } else {
                        let out = blend_over_u32(read_px(d), scale_u32(src, cov));
                        write_px(d, out);
                    }
                }
            } else {
                for (d, &a) in d_row.chunks_exact_mut(4).zip(s_row) {
                    if a == 0 {
                        continue;
                    }
                    if a == 255 && src_opaque {
                        write_px(d, src);
                    } else {
                        let out = blend_over_u32(read_px(d), scale_u32(src, u32::from(a)));
                        write_px(d, out);
                    }
                }
            }
        }
    }
    #[allow(clippy::too_many_arguments)]
    fn text(&mut self, s: &str, x: f32, y: f32, size: f32, c: Color, weight: Weight, a: Align) {
        if self.state.clip_rect.empty() {
            return;
        }
        let Some(glyphs) = self.glyphs.take() else {
            return;
        };
        let width = match a {
            Align::Left => 0.,
            Align::Center | Align::Right => glyphs.measure(s, size, weight),
        };
        let start_x = match a {
            Align::Left => x,
            Align::Center => x - width / 2.,
            Align::Right => x - width,
        };
        let t = self.state.transform;
        let fast = self.axis_aligned() && (t.sx - t.sy).abs() <= 1e-4;
        let mut pen = 0.0f32;
        if fast {
            let dev_size = size * t.sx;
            let dev_y = (y * t.sy + t.ty).round() as i32;
            let scale = glyphs.scale(size, weight);
            let mut fallback_paint: Option<Paint> = None;
            for ch in s.chars() {
                let (glyph, adv) = glyphs.step(ch, size, weight);
                let pen_before = pen;
                let dev_x = ((start_x + pen_before) * t.sx + t.tx).round() as i32;
                pen += adv;
                if let Some(bmp) = glyphs.bitmap(weight, dev_size, glyph) {
                    let (bx, by, bw, bh) = (
                        dev_x + bmp.x,
                        dev_y + bmp.y,
                        bmp.width as i32,
                        bmp.height as i32,
                    );
                    self.blend_alpha_mask(bmp.alpha.as_slice(), bw, bh, bx, by, c);
                } else if let Some(path) = glyphs.outline(weight, glyph) {
                    let paint = fallback_paint.get_or_insert_with(|| {
                        let mut p = Paint::default();
                        p.set_color(color(c));
                        p
                    });
                    self.state.transform = t
                        .pre_translate(start_x + pen_before, y)
                        .pre_scale(scale, -scale);
                    self.fill(path, paint, None);
                    self.state.transform = t;
                }
            }
            self.glyphs = Some(glyphs);
            return;
        }
        let scale = glyphs.scale(size, weight);
        let mut paint = Paint::default();
        paint.set_color(color(c));
        let base = self.state.transform;
        for ch in s.chars() {
            let (glyph, adv) = glyphs.step(ch, size, weight);
            if let Some(path) = glyphs.outline(weight, glyph) {
                self.state.transform = base
                    .pre_translate(start_x + pen, y)
                    .pre_scale(scale, -scale);
                self.fill(path, &paint, None);
            }
            pen += adv;
        }
        self.state.transform = base;
        self.glyphs = Some(glyphs);
    }
    /// Draw an axis-aligned image at whole device pixels from a cached texture.
    fn aligned(&mut self, image: &Image, texture: &Rc<Texture>, r: Rect, tint: Color) -> bool {
        if !self.axis_aligned() {
            return false;
        }
        let t = self.state.transform;
        let (x, y) = ((r.l * t.sx + t.tx).round(), (r.t * t.sy + t.ty).round());
        let (w, h) = ((r.w() * t.sx).round(), (r.h() * t.sy).round());
        if !(1.0..=4096.).contains(&w) || !(1.0..=4096.).contains(&h) {
            return false;
        }
        let (w, h) = (w as u32, h as u32);
        let scaled = if (w, h) == (texture.pixmap.width(), texture.pixmap.height()) {
            Some(texture.clone())
        } else {
            self.textures
                .scaled(image, w, h, self.cache_scaled_immediately)
        };
        let Some(texture) = scaled else {
            // Animating size: resample directly without allocating a cached
            // copy or invoking tiny-skia's slow general shader.
            if self.state.clip_mask.is_none() {
                self.blit_scaled_direct(texture, x as i32, y as i32, w as i32, h as i32, tint);
                return true;
            }
            return false;
        };
        if texture.mask {
            self.blend_alpha_mask(
                &texture.alpha,
                texture.pixmap.width() as i32,
                texture.pixmap.height() as i32,
                x as i32,
                y as i32,
                tint,
            );
            return true;
        }
        let alpha = u32::from((tint >> 24) as u8);
        self.blend_texture(&texture, x as i32, y as i32, alpha);
        true
    }
    /// Direct fixed-point scaled blit for transient animated image sizes.
    fn blit_scaled_direct(
        &mut self,
        texture: &Texture,
        x: i32,
        y: i32,
        dw: i32,
        dh: i32,
        tint: Color,
    ) {
        let clip = self.state.clip_rect.intersect(ClipRect {
            l: x,
            t: y,
            r: x + dw,
            b: y + dh,
        });
        if clip.empty() {
            return;
        }
        let sw = texture.pixmap.width() as i32;
        let sh = texture.pixmap.height() as i32;
        if sw <= 0 || sh <= 0 {
            return;
        }
        let tint_px = premul_u32(tint);
        let alpha = u32::from((tint >> 24) as u8);
        if (texture.mask && tint_px >> 24 == 0) || (!texture.mask && alpha == 0) {
            return;
        }
        self.note_dirty(clip);
        let (ox, oy) = self.origin();
        let Some(mut target) = self.target() else {
            return;
        };
        let tw = target.width() as i32;
        let ddata = target.data_mut();
        let step_x = ((sw as u64) << 16) / dw as u64;
        let step_y = ((sh as u64) << 16) / dh as u64;
        let start_u = ((clip.l - x) as u64 * step_x) + (step_x >> 1);
        let max_sx = (sw - 1) as usize;
        let max_sy = (sh - 1) as usize;

        if texture.mask {
            let src_alpha = &texture.alpha;
            let opaque_tint = tint_px >> 24 == 255;
            for ty in clip.t..clip.b {
                let sy = ((((ty - y) as u64 * step_y + (step_y >> 1)) >> 16) as usize).min(max_sy);
                let s_row = &src_alpha[sy * sw as usize..][..sw as usize];
                let d_off = ((ty - oy) * tw + (clip.l - ox)) as usize * 4;
                let d_row = &mut ddata[d_off..d_off + (clip.r - clip.l) as usize * 4];
                let mut u = start_u;
                for d in d_row.chunks_exact_mut(4) {
                    let sx = ((u >> 16) as usize).min(max_sx);
                    u += step_x;
                    let a = s_row[sx];
                    if a == 0 {
                        continue;
                    }
                    if a == 255 && opaque_tint {
                        write_px(d, tint_px);
                    } else {
                        let out = blend_over_u32(read_px(d), scale_u32(tint_px, u32::from(a)));
                        write_px(d, out);
                    }
                }
            }
            return;
        }

        let sdata = texture.pixmap.data();
        let opaque = texture.opaque && alpha == 255;
        for ty in clip.t..clip.b {
            let sy = ((((ty - y) as u64 * step_y + (step_y >> 1)) >> 16) as usize).min(max_sy);
            let s_row = &sdata[sy * sw as usize * 4..][..sw as usize * 4];
            let d_off = ((ty - oy) * tw + (clip.l - ox)) as usize * 4;
            let d_row = &mut ddata[d_off..d_off + (clip.r - clip.l) as usize * 4];
            let mut u = start_u;
            if opaque {
                for d in d_row.chunks_exact_mut(4) {
                    let sx = ((u >> 16) as usize).min(max_sx) * 4;
                    u += step_x;
                    d.copy_from_slice(&s_row[sx..sx + 4]);
                }
            } else if alpha == 255 {
                for d in d_row.chunks_exact_mut(4) {
                    let sx = ((u >> 16) as usize).min(max_sx) * 4;
                    u += step_x;
                    let sp = read_px(&s_row[sx..sx + 4]);
                    let sa = sp >> 24;
                    if sa == 0 {
                        continue;
                    }
                    if sa == 255 {
                        write_px(d, sp);
                    } else {
                        write_px(d, sp + scale_u32(read_px(d), 255 - sa));
                    }
                }
            } else {
                for d in d_row.chunks_exact_mut(4) {
                    let sx = ((u >> 16) as usize).min(max_sx) * 4;
                    u += step_x;
                    let sp = scale_u32(read_px(&s_row[sx..sx + 4]), alpha);
                    write_px(d, blend_over_u32(read_px(d), sp));
                }
            }
        }
    }
    /// Fast axis-aligned rounded-rect clipped image using the scaled texture cache.
    fn clipped_box_image(
        &mut self,
        image: &Image,
        texture: &Rc<Texture>,
        r: Rect,
        clip_box: Rect,
        radius: f32,
    ) -> bool {
        if !self.axis_aligned() || self.state.clip_mask.is_some() || texture.mask {
            return false;
        }
        let t = self.state.transform;
        let uniform = (t.sx - t.sy).abs() <= 1e-4;
        let rad = radius
            .min(clip_box.w() * 0.5)
            .min(clip_box.h() * 0.5)
            .max(0.0);
        if rad > 0.0 && !uniform {
            return false;
        }
        let (ix, iy) = ((r.l * t.sx + t.tx).round(), (r.t * t.sy + t.ty).round());
        let (iw, ih) = ((r.w() * t.sx).round(), (r.h() * t.sy).round());
        if !(1.0..=4096.).contains(&iw) || !(1.0..=4096.).contains(&ih) {
            return false;
        }
        let (iw, ih) = (iw as u32, ih as u32);
        let scaled = if (iw, ih) == (texture.pixmap.width(), texture.pixmap.height()) {
            Some(texture.clone())
        } else {
            self.textures
                .scaled(image, iw, ih, self.cache_scaled_immediately)
        };
        let texture = match scaled {
            Some(t) => t,
            None => texture.clone(),
        };
        let dl = clip_box.l * t.sx + t.tx;
        let dt = clip_box.t * t.sy + t.ty;
        let dr = clip_box.r * t.sx + t.tx;
        let db = clip_box.b * t.sy + t.ty;
        let ix = ix as i32;
        let iy = iy as i32;
        let dw = iw as i32;
        let dh = ih as i32;
        let sw = texture.pixmap.width() as i32;
        let sh = texture.pixmap.height() as i32;
        let exact_1to1 = sw == dw && sh == dh;
        let clip = self.state.clip_rect.intersect(ClipRect {
            l: dl.floor() as i32,
            t: dt.floor() as i32,
            r: dr.ceil() as i32,
            b: db.ceil() as i32,
        });
        if clip.empty() {
            return true;
        }
        self.note_dirty(clip);
        let (ox, oy) = self.origin();
        let Some(mut target) = self.target() else {
            return true;
        };
        let tw = target.width() as i32;
        let ddata = target.data_mut();
        let sdata = texture.pixmap.data();
        let g = RRectGeom::new(dl, dt, dr, db, rad * t.sx);
        let step_x = ((sw as u64) << 16) / dw as u64;
        let step_y = ((sh as u64) << 16) / dh as u64;
        let max_sx = (sw - 1) as usize;
        let max_sy = (sh - 1) as usize;

        for y in clip.t..clip.b {
            let py = y as f32 + 0.5;
            let Some((xl, xr, raw_fl, raw_fr, v_cov)) = g.row_spans(py, clip) else {
                continue;
            };
            let sy = if exact_1to1 {
                (y - iy).clamp(0, sh - 1) as usize
            } else if y <= iy {
                0
            } else {
                ((((y - iy) as u64 * step_y + (step_y >> 1)) >> 16) as usize).min(max_sy)
            };
            let dst_base = ((y - oy) * tw - ox) as isize;
            let src_row_off = sy * sw as usize * 4;

            // Only run the unmasked interior copy when vertically 100% covered
            // and inside the unpadded source x range `[ix, ix + dw)`.
            let (fl, fr) = if v_cov >= 1.0 && raw_fl < raw_fr {
                let bl = raw_fl.clamp(ix, ix + dw).clamp(xl, xr);
                let br = raw_fr.clamp(ix, ix + dw).clamp(xl, xr);
                if bl < br { (bl, br) } else { (xl, xl) }
            } else {
                (xl, xl)
            };
            if fl < fr {
                let ds = ((dst_base + fl as isize) as usize) * 4;
                if exact_1to1 {
                    let ss = src_row_off + (fl - ix) as usize * 4;
                    let len = (fr - fl) as usize * 4;
                    if texture.opaque {
                        ddata[ds..ds + len].copy_from_slice(&sdata[ss..ss + len]);
                    } else {
                        blend_row_over(&mut ddata[ds..ds + len], &sdata[ss..ss + len]);
                    }
                } else {
                    let s_row = &sdata[src_row_off..src_row_off + sw as usize * 4];
                    let d_row = &mut ddata[ds..ds + (fr - fl) as usize * 4];
                    let mut u = ((fl - ix) as u64 * step_x) + (step_x >> 1);
                    if texture.opaque {
                        for d in d_row.chunks_exact_mut(4) {
                            let sx = ((u >> 16) as usize).min(max_sx) * 4;
                            u += step_x;
                            d.copy_from_slice(&s_row[sx..sx + 4]);
                        }
                    } else {
                        for d in d_row.chunks_exact_mut(4) {
                            let sx = ((u >> 16) as usize).min(max_sx) * 4;
                            u += step_x;
                            write_px(d, blend_over_u32(read_px(d), read_px(&s_row[sx..sx + 4])));
                        }
                    }
                }
            }
            for x in (xl..fl).chain(fr..xr) {
                let px = x as f32 + 0.5;
                let cov = if g.rad <= 0.0 {
                    (((px - g.dl + 0.5).min(g.dr - px + 0.5)).clamp(0.0, 1.0) * v_cov * 255.0)
                        .round() as u32
                } else {
                    ((0.5 - rrect_sdf(px, py, g.cx, g.cy, g.hx, g.hy, g.rad)).clamp(0.0, 1.0)
                        * 255.0)
                        .round() as u32
                };
                if cov == 0 {
                    continue;
                }
                let sx = if exact_1to1 {
                    (x - ix).clamp(0, sw - 1) as usize
                } else if x <= ix {
                    0
                } else {
                    ((((x - ix) as u64 * step_x + (step_x >> 1)) >> 16) as usize).min(max_sx)
                };
                let so = src_row_off + sx * 4;
                let doff = ((dst_base + x as isize) as usize) * 4;
                let sp = read_px(&sdata[so..so + 4]);
                let out = if cov == 255 {
                    blend_over_u32(read_px(&ddata[doff..doff + 4]), sp)
                } else {
                    blend_over_u32(read_px(&ddata[doff..doff + 4]), scale_u32(sp, cov))
                };
                write_px(&mut ddata[doff..doff + 4], out);
            }
        }
        true
    }
    /// Source-over at whole pixels using precomputed per-row opaque spans.
    fn blend_texture(&mut self, texture: &Texture, x: i32, y: i32, alpha: u32) {
        if alpha == 0 {
            return;
        }
        let sw = texture.pixmap.width() as i32;
        let sh = texture.pixmap.height() as i32;
        let clip = self.state.clip_rect.intersect(ClipRect {
            l: x,
            t: y,
            r: x + sw,
            b: y + sh,
        });
        if clip.empty() {
            return;
        }
        self.note_dirty(clip);
        let (ox, oy) = self.origin();
        let clip_mask = self.state.clip_mask.clone();
        let Some(mut target) = self.target() else {
            return;
        };
        let tw = target.width() as i32;
        let ddata = target.data_mut();
        let sdata = texture.pixmap.data();
        let fast_opaque = texture.opaque && alpha == 255 && clip_mask.is_none();
        let fast_over = alpha == 255 && clip_mask.is_none();
        let coverage = clip_mask.as_deref().map(Mask::data);

        for ty in clip.t..clip.b {
            let sy = ty - y;
            let (mut xl, mut xr) = (clip.l, clip.r);
            let mut op_span = None;
            if let Some(span) = texture.spans.get(sy as usize) {
                xl = xl.max(x + i32::from(span.nz0));
                xr = xr.min(x + i32::from(span.nz1));
                if xl >= xr {
                    continue;
                }
                if fast_over && span.op0 < span.op1 {
                    let ol = (x + i32::from(span.op0)).clamp(xl, xr);
                    let or = (x + i32::from(span.op1)).clamp(xl, xr);
                    if ol < or {
                        op_span = Some((ol, or));
                    }
                }
            }
            let src_row = (sy * sw - x) as isize;
            let dst_row = ((ty - oy) * tw - ox) as isize;
            if fast_opaque {
                let s = ((src_row + xl as isize) as usize) * 4;
                let d = ((dst_row + xl as isize) as usize) * 4;
                let len = (xr - xl) as usize * 4;
                ddata[d..d + len].copy_from_slice(&sdata[s..s + len]);
                continue;
            }
            if fast_over {
                if let Some((ol, or)) = op_span {
                    if xl < ol {
                        let s = ((src_row + xl as isize) as usize) * 4;
                        let d = ((dst_row + xl as isize) as usize) * 4;
                        let len = (ol - xl) as usize * 4;
                        blend_row_over(&mut ddata[d..d + len], &sdata[s..s + len]);
                    }
                    let s = ((src_row + ol as isize) as usize) * 4;
                    let d = ((dst_row + ol as isize) as usize) * 4;
                    let len = (or - ol) as usize * 4;
                    ddata[d..d + len].copy_from_slice(&sdata[s..s + len]);
                    if or < xr {
                        let s = ((src_row + or as isize) as usize) * 4;
                        let d = ((dst_row + or as isize) as usize) * 4;
                        let len = (xr - or) as usize * 4;
                        blend_row_over(&mut ddata[d..d + len], &sdata[s..s + len]);
                    }
                } else {
                    let s = ((src_row + xl as isize) as usize) * 4;
                    let d = ((dst_row + xl as isize) as usize) * 4;
                    let len = (xr - xl) as usize * 4;
                    blend_row_over(&mut ddata[d..d + len], &sdata[s..s + len]);
                }
                continue;
            }
            let count = (xr - xl) as usize;
            let s_off = ((src_row + xl as isize) as usize) * 4;
            let d_off = ((dst_row + xl as isize) as usize) * 4;
            let src = &sdata[s_off..s_off + count * 4];
            let dst = &mut ddata[d_off..d_off + count * 4];
            if let Some(m) = coverage {
                let m_start = (dst_row + xl as isize) as usize;
                let m_row = &m[m_start..m_start + count];
                for ((d, s), &mc) in dst.chunks_exact_mut(4).zip(src.chunks_exact(4)).zip(m_row) {
                    let a = div255(alpha * u32::from(mc));
                    if a == 0 {
                        continue;
                    }
                    let sp = scale_u32(read_px(s), a);
                    write_px(d, blend_over_u32(read_px(d), sp));
                }
            } else {
                for (d, s) in dst.chunks_exact_mut(4).zip(src.chunks_exact(4)) {
                    let sp = scale_u32(read_px(s), alpha);
                    write_px(d, blend_over_u32(read_px(d), sp));
                }
            }
        }
    }
    fn blend_pixmap_raw(&mut self, source: &Pixmap, x: i32, y: i32, alpha: u32) {
        if alpha == 0 {
            return;
        }
        let sw = source.width() as i32;
        let sh = source.height() as i32;
        let clip = self.state.clip_rect.intersect(ClipRect {
            l: x,
            t: y,
            r: x + sw,
            b: y + sh,
        });
        if clip.empty() {
            return;
        }
        self.note_dirty(clip);
        let (ox, oy) = self.origin();
        let clip_mask = self.state.clip_mask.clone();
        let Some(mut target) = self.target() else {
            return;
        };
        let tw = target.width() as i32;
        let ddata = target.data_mut();
        let sdata = source.data();
        let coverage = clip_mask.as_deref().map(Mask::data);

        for ty in clip.t..clip.b {
            let sy = ty - y;
            let count = (clip.r - clip.l) as usize;
            let s_off = (sy * sw + (clip.l - x)) as usize * 4;
            let d_off = ((ty - oy) * tw + (clip.l - ox)) as usize * 4;
            let src = &sdata[s_off..s_off + count * 4];
            let dst = &mut ddata[d_off..d_off + count * 4];
            if alpha == 255 && coverage.is_none() {
                blend_row_over(dst, src);
            } else if let Some(m) = coverage {
                let m_start = ((ty - oy) * tw + (clip.l - ox)) as usize;
                let m_row = &m[m_start..m_start + count];
                for ((d, s), &mc) in dst.chunks_exact_mut(4).zip(src.chunks_exact(4)).zip(m_row) {
                    let a = div255(alpha * u32::from(mc));
                    if a == 0 {
                        continue;
                    }
                    write_px(d, blend_over_u32(read_px(d), scale_u32(read_px(s), a)));
                }
            } else {
                for (d, s) in dst.chunks_exact_mut(4).zip(src.chunks_exact(4)) {
                    write_px(d, blend_over_u32(read_px(d), scale_u32(read_px(s), alpha)));
                }
            }
        }
    }
    fn tinted(texture: &Texture, tint: Color) -> Option<Pixmap> {
        let mut out = texture.pixmap.clone();
        let tint = color(tint).premultiply().to_color_u8();
        for (px, src) in out.pixels_mut().iter_mut().zip(texture.pixmap.pixels()) {
            let a = u32::from(src.alpha());
            let scale = |v: u8| div255(u32::from(v) * a) as u8;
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
            Op::Layer(bounds, alpha) => self.push_layer(bounds, alpha),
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
                if let Shape::Box(clip_box, radius) = shape
                    && self.clipped_box_image(image, &texture, r, clip_box, radius)
                {
                    return;
                }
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
            fn size(&mut self, _: &Image) -> Option<Size> {
                Some(self.0.size)
            }
            fn get(&mut self, _: &Image) -> Option<Rc<Texture>> {
                Some(self.0.clone())
            }
            fn scaled(&mut self, _: &Image, _: u32, _: u32, _: bool) -> Option<Rc<Texture>> {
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
