use super::*;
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
pub(super) fn outline(shape: Shape<'_>) -> Option<Path> {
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

impl SurfaceState<'_> {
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
    pub(super) fn fill(&mut self, path: &Path, paint: &Paint, line: Option<&Stroke>) {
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
    pub(super) fn image(&mut self, pixmap: &Pixmap, r: Rect, opacity: f32) {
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
    pub(super) fn draw_shape(&mut self, shape: Shape<'_>, ink: Ink<'_>) {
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
                self.fill_rrect(
                    Rect::new(dcx - dr, dcy - dr, dcx + dr, dcy + dr),
                    dr,
                    |_| premul_u32(c),
                );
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
}
impl Canvas<'_> {
    pub(super) fn tinted(texture: &Texture, tint: Color) -> Option<Pixmap> {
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

impl SurfaceState<'_> {
    pub(super) fn clipped_image(&mut self, texture: &Texture, r: Rect, shape: Shape<'_>) {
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
