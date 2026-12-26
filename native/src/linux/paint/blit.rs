use super::*;

impl Canvas<'_> {
    fn image_rect(&self, r: Rect) -> Option<BlitRect> {
        if !self.surface.axis_aligned() {
            return None;
        }
        let t = self.surface.state.transform;
        let (w, h) = ((r.w() * t.sx).round(), (r.h() * t.sy).round());
        if !(1.0..=4096.).contains(&w) || !(1.0..=4096.).contains(&h) {
            return None;
        }
        Some(BlitRect {
            x: (r.l * t.sx + t.tx).round() as i32,
            y: (r.t * t.sy + t.ty).round() as i32,
            w: w as i32,
            h: h as i32,
        })
    }
    fn request_scaled(&mut self, source: &ImageSource<'_>, rect: &BlitRect) -> Option<Rc<Texture>> {
        let (w, h) = (rect.w as u32, rect.h as u32);
        if (w, h)
            == (
                source.texture.pixmap.width(),
                source.texture.pixmap.height(),
            )
        {
            Some(source.texture.clone())
        } else {
            self.textures
                .request_scaled(source.image, w, h, self.cache_scaled_immediately)
        }
    }
    pub(super) fn aligned(&mut self, source: ImageSource<'_>, r: Rect, tint: Color) -> bool {
        let Some(rect) = self.image_rect(r) else {
            return false;
        };
        let Some(texture) = self.request_scaled(&source, &rect) else {
            if self.surface.state.clip_mask.is_some() {
                return false;
            }
            self.surface.blit_scaled_direct(source.texture, rect, tint);
            return true;
        };
        if texture.mask {
            self.surface.blend_alpha_mask(&texture.alpha, rect, tint);
        } else {
            self.surface
                .blend_texture(&texture, rect.x, rect.y, tint >> 24);
        }
        true
    }
    pub(super) fn clipped_box_image(
        &mut self,
        source: ImageSource<'_>,
        r: Rect,
        clip: RoundedClip,
    ) -> bool {
        if self.surface.state.clip_mask.is_some() || source.texture.mask {
            return false;
        }
        let Some(rect) = self.image_rect(r) else {
            return false;
        };
        let t = self.surface.state.transform;
        let RoundedClip { bounds: b, radius } = clip;
        let rad = radius.min(b.w() * 0.5).min(b.h() * 0.5).max(0.);
        if rad > 0. && (t.sx - t.sy).abs() > 1e-4 {
            return false;
        }
        let bounds = Rect::new(
            b.l * t.sx + t.tx,
            b.t * t.sy + t.ty,
            b.r * t.sx + t.tx,
            b.b * t.sy + t.ty,
        );
        let texture = self.request_scaled(&source, &rect);
        self.surface.blit_clipped(
            texture.as_deref().unwrap_or(source.texture),
            rect,
            bounds,
            rad * t.sx,
        );
        true
    }
}

/// 16.16 texel centers. Clipped images pad outside the source with edge pixels.
struct Axis {
    origin: i32,
    step: u64,
    max: usize,
}
impl Axis {
    fn new(origin: i32, len: i32, src: u32) -> Self {
        Self {
            origin,
            step: ((src as u64) << 16) / len as u64,
            max: src as usize - 1,
        }
    }
    fn start(&self, x: i32) -> u64 {
        (x - self.origin) as u64 * self.step + (self.step >> 1)
    }
    fn index(&self, u: u64) -> usize {
        ((u >> 16) as usize).min(self.max)
    }
    fn padded(&self, x: i32) -> usize {
        if x <= self.origin {
            0
        } else {
            self.index(self.start(x))
        }
    }
}
fn blit_row_scaled(dst: &mut [u8], axis: &Axis, x: i32, mut paint: impl FnMut(&mut [u8], usize)) {
    let mut u = axis.start(x);
    for d in dst.chunks_exact_mut(4) {
        paint(d, axis.index(u));
        u += axis.step;
    }
}

struct ScaledImage<'a> {
    texture: &'a Texture,
    x: Axis,
    y: Axis,
    exact: bool,
}
impl<'a> ScaledImage<'a> {
    fn new(texture: &'a Texture, r: &BlitRect) -> Self {
        let (w, h) = (texture.pixmap.width(), texture.pixmap.height());
        Self {
            texture,
            x: Axis::new(r.x, r.w, w),
            y: Axis::new(r.y, r.h, h),
            exact: w as i32 == r.w && h as i32 == r.h,
        }
    }
    fn row(&self, sy: usize) -> &[u8] {
        let stride = self.texture.pixmap.width() as usize * 4;
        &self.texture.pixmap.data()[sy * stride..][..stride]
    }
    fn blit_direct_row(&self, dst: &mut [u8], x: i32, y: i32, tint: Color) {
        let sy = self.y.index(self.y.start(y));
        let alpha = tint >> 24;
        if self.texture.mask {
            let tint_px = premul_u32(tint);
            let row = &self.texture.alpha[sy * self.texture.pixmap.width() as usize..];
            blit_row_scaled(dst, &self.x, x, |d, i| {
                let a = row[i];
                if a == 255 && alpha == 255 {
                    write_px(d, tint_px)
                } else if a != 0 {
                    write_px(
                        d,
                        blend_over_u32(read_px(d), scale_u32(tint_px, u32::from(a))),
                    );
                }
            });
        } else {
            self.blit_color(dst, self.row(sy), x, alpha)
        }
    }
    fn padded_row(&self, y: i32) -> &[u8] {
        self.row(self.y.padded(y))
    }
    fn padded_pixel(&self, row: &[u8], x: i32) -> u32 {
        let sx = self.x.padded(x) * 4;
        read_px(&row[sx..sx + 4])
    }
    fn blit_color(&self, dst: &mut [u8], src: &[u8], x: i32, alpha: u32) {
        if self.exact && alpha == 255 {
            let src = &src[(x - self.x.origin) as usize * 4..][..dst.len()];
            if self.texture.opaque {
                dst.copy_from_slice(src)
            } else {
                blend_row_over(dst, src)
            }
        } else if self.texture.opaque && alpha == 255 {
            blit_row_scaled(dst, &self.x, x, |d, i| {
                d.copy_from_slice(&src[i * 4..i * 4 + 4])
            });
        } else {
            blit_row_scaled(dst, &self.x, x, |d, i| {
                let px = read_px(&src[i * 4..i * 4 + 4]);
                let px = if alpha == 255 {
                    px
                } else {
                    scale_u32(px, alpha)
                };
                write_px(d, blend_over_u32(read_px(d), px));
            });
        }
    }
}

fn blend_row_alpha(dst: &mut [u8], src: &[u8], alpha: u32, mask: Option<&[u8]>) {
    if alpha == 255 && mask.is_none() {
        return blend_row_over(dst, src);
    }
    for (i, (d, s)) in dst.chunks_exact_mut(4).zip(src.chunks_exact(4)).enumerate() {
        let a = mask.map_or(alpha, |m| div255(alpha * u32::from(m[i])));
        if a != 0 {
            write_px(d, blend_over_u32(read_px(d), scale_u32(read_px(s), a)));
        }
    }
}

impl SurfaceState<'_> {
    fn blit_scaled_direct(&mut self, texture: &Texture, rect: BlitRect, tint: Color) {
        let clip = self.state.clip_rect.intersect(rect.clip());
        let alpha = tint >> 24;
        if clip.empty() || alpha == 0 {
            return;
        }
        let image = ScaledImage::new(texture, &rect);

        self.note_dirty(clip);
        let (ox, oy) = self.origin();
        let Some(mut target) = self.target() else {
            return;
        };
        let tw = target.width() as i32;
        for y in clip.t..clip.b {
            let offset = ((y - oy) * tw + clip.l - ox) as usize * 4;
            let dst = &mut target.data_mut()[offset..][..(clip.r - clip.l) as usize * 4];
            image.blit_direct_row(dst, clip.l, y, tint);
        }
    }
    fn blit_clipped(&mut self, texture: &Texture, rect: BlitRect, bounds: Rect, radius: f32) {
        let clip = self.state.clip_rect.intersect(ClipRect::enclosing(bounds));
        if clip.empty() {
            return;
        }
        self.note_dirty(clip);
        let (ox, oy) = self.origin();
        let Some(mut target) = self.target() else {
            return;
        };
        let tw = target.width() as i32;
        let image = ScaledImage::new(texture, &rect);
        let g = RRectGeom::new(bounds, radius);
        for y in clip.t..clip.b {
            let py = y as f32 + 0.5;
            let Some((xl, xr, left, right, v_cov)) = g.row_spans(py, clip) else {
                continue;
            };
            let src = image.padded_row(y);
            let base = (y - oy) * tw - ox;
            let dst = target.data_mut();
            // Only copy fully covered pixels within the unpadded source.
            let (fl, fr) = if v_cov >= 1. && left.max(rect.x) < right.min(rect.x + rect.w) {
                (left.max(rect.x), right.min(rect.x + rect.w))
            } else {
                (xl, xl)
            };
            if fl < fr {
                image.blit_color(
                    &mut dst[(base + fl) as usize * 4..(base + fr) as usize * 4],
                    src,
                    fl,
                    255,
                );
            }
            for x in (xl..fl).chain(fr..xr) {
                let cov = g.edge_coverage(x as f32 + 0.5, py, v_cov);
                if cov == 0 {
                    continue;
                }
                let px = image.padded_pixel(src, x);
                let d = &mut dst[(base + x) as usize * 4..][..4];
                write_px(
                    d,
                    blend_over_u32(read_px(d), if cov == 255 { px } else { scale_u32(px, cov) }),
                );
            }
        }
    }
    pub(super) fn blend_alpha_mask(&mut self, alpha: &[u8], rect: BlitRect, tint: Color) {
        let BlitRect { x, y, w, .. } = rect;
        let src = premul_u32(tint);
        if src >> 24 == 0 {
            return;
        }
        let clip = self.state.clip_rect.intersect(rect.clip());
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

            let count = (xr - xl) as usize;
            let s = (src_row + xl as isize) as usize * 4;
            let d = (dst_row + xl as isize) as usize * 4;
            let src = &sdata[s..s + count * 4];
            let dst = &mut ddata[d..d + count * 4];
            if fast_opaque {
                dst.copy_from_slice(src)
            } else if let Some((ol, or)) = op_span {
                let l = (ol - xl) as usize * 4;
                let r = (or - xl) as usize * 4;
                blend_row_over(&mut dst[..l], &src[..l]);
                dst[l..r].copy_from_slice(&src[l..r]);
                blend_row_over(&mut dst[r..], &src[r..]);
            } else {
                blend_row_alpha(dst, src, alpha, coverage.map(|m| &m[d / 4..][..count]));
            }
        }
    }
    pub(super) fn blend_pixmap_raw(&mut self, source: &Pixmap, x: i32, y: i32, alpha: u32) {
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

            blend_row_alpha(dst, src, alpha, coverage.map(|m| &m[d_off / 4..][..count]));
        }
    }
}
