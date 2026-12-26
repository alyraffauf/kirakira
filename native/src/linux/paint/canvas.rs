use super::*;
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

struct TextStyle {
    size: f32,
    color: Color,
    weight: Weight,
    align: Align,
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
            surface: SurfaceState {
                base,
                state: State {
                    transform: Transform::identity(),
                    clip_rect,
                    clip_mask: None,
                    layer: false,
                },
                saved: Vec::new(),
                layers: Vec::new(),
                dirty: None,
            },
            glyphs,
            textures,
            cache_scaled_immediately,
        }
    }
    /// Record bounding boxes of all base draws (used for dirty-rect compositing).
    pub fn track_dirty(&mut self) {
        self.surface.dirty = Some(Vec::new());
    }
    pub fn take_dirty(&mut self) -> Vec<ClipRect> {
        self.surface.dirty.take().unwrap_or_default()
    }
    pub fn balanced(&self) -> bool {
        self.surface.saved.is_empty() && self.surface.layers.is_empty()
    }

    fn text(&mut self, s: &str, (x, y): (f32, f32), style: TextStyle) {
        let TextStyle {
            size,
            color: c,
            weight,
            align: a,
        } = style;
        let surface = &mut self.surface;
        if surface.state.clip_rect.empty() {
            return;
        }
        let Some(glyphs) = self.glyphs.as_deref_mut() else {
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
        let t = surface.state.transform;
        let fast = surface.axis_aligned() && (t.sx - t.sy).abs() <= 1e-4;
        let mut pen = 0.0f32;
        let dev_size = size * t.sx;
        let dev_y = (y * t.sy + t.ty).round() as i32;
        let scale = glyphs.scale(size, weight);
        let mut fallback_paint: Option<Paint> = None;
        for ch in s.chars() {
            let (glyph, adv) = glyphs.step(ch, size, weight);
            let pen_before = pen;
            pen += adv;
            if fast && let Some(bmp) = glyphs.bitmap(weight, dev_size, glyph) {
                let dev_x = ((start_x + pen_before) * t.sx + t.tx).round() as i32;
                surface.blend_alpha_mask(
                    &bmp.alpha,
                    BlitRect {
                        x: dev_x + bmp.x,
                        y: dev_y + bmp.y,
                        w: bmp.width as i32,
                        h: bmp.height as i32,
                    },
                    c,
                );
            } else if let Some(path) = glyphs.outline(weight, glyph) {
                let paint = fallback_paint.get_or_insert_with(|| {
                    let mut p = Paint::default();
                    p.set_color(color(c));
                    p
                });
                surface.state.transform = t
                    .pre_translate(start_x + pen_before, y)
                    .pre_scale(scale, -scale);
                surface.fill(path, paint, None);
                surface.state.transform = t;
            }
        }
    }
}
impl SurfaceState<'_> {
    pub(super) fn note_dirty(&mut self, rect: ClipRect) {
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
    pub(super) fn origin(&self) -> (i32, i32) {
        self.layers.last().map_or((0, 0), |l| (l.x, l.y))
    }
    pub(super) fn target_size(&self) -> (u32, u32) {
        match self.layers.last() {
            Some(Layer {
                pixmap: Some(p), ..
            }) => (p.width(), p.height()),
            Some(_) => (0, 0),
            None => (self.base.width(), self.base.height()),
        }
    }
    pub(super) fn target(&mut self) -> Option<PixmapMut<'_>> {
        match self.layers.last_mut() {
            Some(Layer { pixmap, .. }) => pixmap.as_mut().map(Pixmap::as_mut),
            None => Some(self.base.as_mut()),
        }
    }
    pub(super) fn axis_aligned(&self) -> bool {
        let t = self.state.transform;
        t.kx == 0. && t.ky == 0. && t.sx > 0. && t.sy > 0.
    }
    pub(super) fn device_bounds(&self, l: f32, t: f32, r: f32, b: f32) -> (f32, f32, f32, f32) {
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
        let bounds = path.bounds();
        let (l, t, r, b) =
            self.device_bounds(bounds.left(), bounds.top(), bounds.right(), bounds.bottom());
        self.state.clip_rect = self
            .state
            .clip_rect
            .intersect(ClipRect::enclosing(Rect::new(l, t, r, b)));
        if self.state.clip_rect.empty() {
            self.state.clip_mask = None;
            return;
        }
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
}
impl Painter for Canvas<'_> {
    fn draw(&mut self, op: Op<'_>) {
        match op {
            Op::Save => {
                self.surface.saved.push(self.surface.state.clone());
                self.surface.state.layer = false;
            }
            Op::Layer(bounds, alpha) => self.surface.push_layer(bounds, alpha),
            Op::Restore => self.surface.restore(),
            Op::Translate(x, y) => {
                self.surface.state.transform = self.surface.state.transform.pre_translate(x, y)
            }
            Op::Scale(x, y) => {
                self.surface.state.transform = self.surface.state.transform.pre_scale(x, y)
            }
            Op::Rotate(degrees) => {
                self.surface.state.transform = self
                    .surface
                    .state
                    .transform
                    .pre_concat(Transform::from_rotate(degrees))
            }
            Op::Clip(shape) => self.surface.clip(shape),
            Op::Draw(shape, ink) => self.surface.draw_shape(shape, ink),
            Op::Text(s, x, y, size, c, weight, align) => self.text(
                s,
                (x, y),
                TextStyle {
                    size,
                    color: c,
                    weight,
                    align,
                },
            ),
            Op::Image(image, r, tint) => {
                let Some(texture) = self.textures.request_texture(image).cloned() else {
                    return;
                };
                if self.aligned(
                    ImageSource {
                        image,
                        texture: &texture,
                    },
                    r,
                    tint,
                ) {
                    return;
                }
                if texture.mask {
                    if let Some(pixmap) = Self::tinted(&texture, tint) {
                        self.surface.image(&pixmap, r, 1.);
                    }
                } else {
                    // A full color bitmap only takes the paint's alpha.
                    let opacity = f32::from((tint >> 24) as u8) / 255.;
                    self.surface.image(&texture.pixmap, r, opacity);
                }
            }
            Op::ClippedImage(image, r, shape) => {
                let Some(texture) = self.textures.request_texture(image).cloned() else {
                    return;
                };
                if let Shape::Box(clip_box, radius) = shape
                    && self.clipped_box_image(
                        ImageSource {
                            image,
                            texture: &texture,
                        },
                        r,
                        RoundedClip {
                            bounds: clip_box,
                            radius,
                        },
                    )
                {
                    return;
                }
                self.surface.clipped_image(&texture, r, shape);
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
        self.textures.request_size(image)
    }
    fn failed(&self, image: &Image) -> bool {
        self.textures.failed(image)
    }
}
