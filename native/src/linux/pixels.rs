//! Low-level RGBA8888 pixel blending, clipping rects, and texture spans for
//! the Linux software renderer.
use crate::ui::{Color, Image, Rect, Size};
use std::rc::Rc;
use tiny_skia::{FilterQuality, Pixmap, PixmapPaint, Transform};

/// Integer device-pixel clipping rectangle (`[l, r) x [t, b)`).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct ClipRect {
    pub l: i32,
    pub t: i32,
    pub r: i32,
    pub b: i32,
}
impl ClipRect {
    pub(super) fn enclosing(bounds: Rect) -> Self {
        Self {
            l: bounds.l.floor() as i32,
            t: bounds.t.floor() as i32,
            r: bounds.r.ceil() as i32,
            b: bounds.b.ceil() as i32,
        }
    }

    pub const EMPTY: Self = Self {
        l: 0,
        t: 0,
        r: 0,
        b: 0,
    };
    pub fn from_xywh(x: i32, y: i32, w: i32, h: i32) -> Self {
        Self {
            l: x,
            t: y,
            r: x.saturating_add(w),
            b: y.saturating_add(h),
        }
    }
    pub fn full(w: u32, h: u32) -> Self {
        Self {
            l: 0,
            t: 0,
            r: w as i32,
            b: h as i32,
        }
    }
    pub fn empty(self) -> bool {
        self.l >= self.r || self.t >= self.b
    }
    pub fn intersect(self, other: Self) -> Self {
        Self {
            l: self.l.max(other.l),
            t: self.t.max(other.t),
            r: self.r.min(other.r),
            b: self.b.min(other.b),
        }
    }
    pub fn union(self, other: Self) -> Self {
        if self.empty() {
            return other;
        }
        if other.empty() {
            return self;
        }
        Self {
            l: self.l.min(other.l),
            t: self.t.min(other.t),
            r: self.r.max(other.r),
            b: self.b.max(other.b),
        }
    }
    pub fn contains_bounds(self, l: f32, t: f32, r: f32, b: f32) -> bool {
        l >= self.l as f32 && t >= self.t as f32 && r <= self.r as f32 && b <= self.b as f32
    }
    pub fn intersects_bounds(self, l: f32, t: f32, r: f32, b: f32) -> bool {
        r > self.l as f32 && b > self.t as f32 && l < self.r as f32 && t < self.b as f32
    }
}

/// Per-row non-zero and opaque horizontal spans for fast image compositing.
#[derive(Clone, Copy)]
pub struct Span {
    pub nz0: u16,
    pub op0: u16,
    pub op1: u16,
    pub nz1: u16,
}

/// Decoded artwork. A mask holds white premultiplied by coverage and takes
/// its color from the tint, like an Android ALPHA_8 bitmap.
pub struct Texture {
    pub pixmap: Pixmap,
    pub size: Size,
    pub mask: bool,
    pub opaque: bool,
    pub alpha: Vec<u8>,
    pub spans: Vec<Span>,
}
impl Texture {
    pub fn new(pixmap: Pixmap, size: Size, mask: bool) -> Self {
        let w = pixmap.width() as usize;
        let h = pixmap.height() as usize;
        let pixels = pixmap.pixels();
        let opaque = !mask && pixels.iter().all(|p| p.alpha() == 255);
        let alpha = if mask {
            pixels.iter().map(|p| p.alpha()).collect()
        } else {
            Vec::new()
        };
        let spans = if opaque || w > usize::from(u16::MAX) {
            Vec::new()
        } else {
            let mut rows = Vec::with_capacity(h);
            for y in 0..h {
                let row = &pixels[y * w..(y + 1) * w];
                let nz0 = row.iter().position(|p| p.alpha() > 0).unwrap_or(w);
                let nz1 = if nz0 < w {
                    row.iter()
                        .rposition(|p| p.alpha() > 0)
                        .map_or(nz0, |i| i + 1)
                } else {
                    nz0
                };
                // Find the longest contiguous opaque run so translucent tiles
                // can memcpy their interior instead of blending every pixel.
                let (mut best_s, mut best_e) = (nz0, nz0);
                if !mask && nz0 < nz1 {
                    let mut x = nz0;
                    while x < nz1 {
                        if row[x].alpha() == 255 {
                            let s = x;
                            while x < nz1 && row[x].alpha() == 255 {
                                x += 1;
                            }
                            if x - s > best_e - best_s {
                                best_s = s;
                                best_e = x;
                            }
                        } else {
                            x += 1;
                        }
                    }
                }
                rows.push(Span {
                    nz0: nz0 as u16,
                    op0: best_s as u16,
                    op1: best_e as u16,
                    nz1: nz1 as u16,
                });
            }
            rows
        };
        Self {
            pixmap,
            size,
            mask,
            opaque,
            alpha,
            spans,
        }
    }
    pub fn bytes(&self) -> usize {
        self.pixmap.data().len() + self.alpha.len() + self.spans.len() * std::mem::size_of::<Span>()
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
        Some(Self::new(out, self.size, self.mask))
    }
}

pub trait Textures {
    /// Enqueue a decode on the first miss.
    fn request_texture(&mut self, image: &Image) -> Option<&Rc<Texture>>;
    fn request_size(&mut self, image: &Image) -> Option<Size> {
        self.request_texture(image).map(|texture| texture.size)
    }
    /// The texture resampled to exactly `w` by `h` device pixels.
    /// When `immediate` is true (static layers), resample on the first miss
    /// instead of waiting for two consecutive frames at the same size.
    fn request_scaled(
        &mut self,
        image: &Image,
        w: u32,
        h: u32,
        immediate: bool,
    ) -> Option<Rc<Texture>>;
    fn failed(&self, image: &Image) -> bool;
}

/// Offscreen layers such as backdrops draw no artwork or text.
pub struct NoTextures;
impl Textures for NoTextures {
    fn request_scaled(&mut self, _: &Image, _: u32, _: u32, _: bool) -> Option<Rc<Texture>> {
        None
    }
    fn request_texture(&mut self, _: &Image) -> Option<&Rc<Texture>> {
        None
    }
    fn failed(&self, _: &Image) -> bool {
        true
    }
}

/// Rounded division by 255, exact for `(x + 127) / 255` over `0..=65025`.
#[inline(always)]
pub fn div255(x: u32) -> u32 {
    let t = x + 128;
    (t + (t >> 8)) >> 8
}

/// Scale all four byte lanes of an RGBA pixel by `factor / 255` with rounding.
#[inline(always)]
pub fn scale_u32(px: u32, factor: u32) -> u32 {
    let rb = (px & 0x00ff_00ff) * factor + 0x0080_0080;
    let rb = ((rb + ((rb >> 8) & 0x00ff_00ff)) >> 8) & 0x00ff_00ff;
    let ag = ((px >> 8) & 0x00ff_00ff) * factor + 0x0080_0080;
    let ag = ((ag + ((ag >> 8) & 0x00ff_00ff)) >> 8) & 0x00ff_00ff;
    rb | (ag << 8)
}

/// Premultiplied source-over in RGBA8888 (little-endian `[r, g, b, a]`).
#[inline(always)]
pub fn blend_over_u32(dst: u32, src: u32) -> u32 {
    let sa = src >> 24;
    if sa == 0 {
        return dst;
    }
    if sa == 255 {
        return src;
    }
    src + scale_u32(dst, 255 - sa)
}

#[inline(always)]
pub fn premul_u32(c: Color) -> u32 {
    let [a, r, g, b] = c.to_be_bytes();
    let a32 = u32::from(a);
    let pr = div255(u32::from(r) * a32) as u8;
    let pg = div255(u32::from(g) * a32) as u8;
    let pb = div255(u32::from(b) * a32) as u8;
    u32::from_le_bytes([pr, pg, pb, a])
}

#[inline(always)]
pub fn read_px(bytes: &[u8]) -> u32 {
    u32::from_le_bytes([bytes[0], bytes[1], bytes[2], bytes[3]])
}

#[inline(always)]
pub fn write_px(bytes: &mut [u8], px: u32) {
    bytes.copy_from_slice(&px.to_le_bytes());
}

#[inline]
pub fn fill_row_premul(row: &mut [u8], src: u32) {
    let sa = src >> 24;
    if sa == 0 {
        return;
    }
    let bytes = src.to_le_bytes();
    if sa == 255 {
        for d in row.chunks_exact_mut(4) {
            d.copy_from_slice(&bytes);
        }
        return;
    }
    let keep = 255 - sa;
    for d in row.chunks_exact_mut(4) {
        write_px(d, src + scale_u32(read_px(d), keep));
    }
}

/// Branchless 4-pixel-unrolled premultiplied source-over with fast paths for
/// transparent and opaque quads (matching common UI layer sparsity).
#[inline]
pub fn blend_row_over(dst: &mut [u8], src: &[u8]) {
    let mut d_chunks = dst.chunks_exact_mut(16);
    let mut s_chunks = src.chunks_exact(16);
    for (dq, sq) in d_chunks.by_ref().zip(s_chunks.by_ref()) {
        let s0 = read_px(&sq[0..4]);
        let s1 = read_px(&sq[4..8]);
        let s2 = read_px(&sq[8..12]);
        let s3 = read_px(&sq[12..16]);
        if (s0 | s1 | s2 | s3) == 0 {
            continue;
        }
        if (s0 & s1 & s2 & s3) >= 0xff00_0000 {
            dq.copy_from_slice(sq);
            continue;
        }
        let d0 = read_px(&dq[0..4]);
        let d1 = read_px(&dq[4..8]);
        let d2 = read_px(&dq[8..12]);
        let d3 = read_px(&dq[12..16]);
        write_px(&mut dq[0..4], s0 + scale_u32(d0, 255 - (s0 >> 24)));
        write_px(&mut dq[4..8], s1 + scale_u32(d1, 255 - (s1 >> 24)));
        write_px(&mut dq[8..12], s2 + scale_u32(d2, 255 - (s2 >> 24)));
        write_px(&mut dq[12..16], s3 + scale_u32(d3, 255 - (s3 >> 24)));
    }
    for (d, s) in d_chunks
        .into_remainder()
        .chunks_exact_mut(4)
        .zip(s_chunks.remainder().chunks_exact(4))
    {
        let sp = read_px(s);
        let sa = sp >> 24;
        if sa == 0 {
            continue;
        }
        if sa == 255 {
            d.copy_from_slice(s);
        } else {
            write_px(d, sp + scale_u32(read_px(d), 255 - sa));
        }
    }
}

/// Clear a rectangular region of `dst` to transparent black.
pub fn clear_rect(dst: &mut Pixmap, area: ClipRect) {
    let w = dst.width() as i32;
    let clip = area.intersect(ClipRect::full(dst.width(), dst.height()));
    if clip.empty() {
        return;
    }
    let row_bytes = (clip.r - clip.l) as usize * 4;
    let ddata = dst.data_mut();
    for y in clip.t..clip.b {
        let off = (y * w + clip.l) as usize * 4;
        ddata[off..off + row_bytes].fill(0);
    }
}

/// Composite a sprite positioned at `(sx, sy)` over `dst`, clipped to `area`.
pub fn composite_at(dst: &mut Pixmap, src: &Pixmap, sx: i32, sy: i32, area: ClipRect) {
    let sw = src.width() as i32;
    let sh = src.height() as i32;
    let clip = area
        .intersect(ClipRect::full(dst.width(), dst.height()))
        .intersect(ClipRect::from_xywh(sx, sy, sw, sh));
    if clip.empty() {
        return;
    }
    let dw = dst.width() as i32;
    let row_bytes = (clip.r - clip.l) as usize * 4;
    let ddata = dst.data_mut();
    let sdata = src.data();
    for y in clip.t..clip.b {
        let doff = (y * dw + clip.l) as usize * 4;
        let soff = ((y - sy) * sw + (clip.l - sx)) as usize * 4;
        blend_row_over(
            &mut ddata[doff..doff + row_bytes],
            &sdata[soff..soff + row_bytes],
        );
    }
}

/// Composite a region of `src` (same dimensions as `dst`) over `dst`.
pub fn composite_rect(dst: &mut Pixmap, src: &Pixmap, area: ClipRect) {
    let w = dst.width() as i32;
    let clip = area.intersect(ClipRect::full(dst.width(), dst.height()));
    if clip.empty() || src.width() != dst.width() || src.height() != dst.height() {
        return;
    }
    let row_bytes = (clip.r - clip.l) as usize * 4;
    let ddata = dst.data_mut();
    let sdata = src.data();
    for y in clip.t..clip.b {
        let off = (y * w + clip.l) as usize * 4;
        blend_row_over(
            &mut ddata[off..off + row_bytes],
            &sdata[off..off + row_bytes],
        );
    }
}

/// Copy a rectangular region from `src` into `dst` (same dimensions).
pub fn copy_rect(dst: &mut Pixmap, src: &Pixmap, area: ClipRect) {
    let w = dst.width() as i32;
    let clip = area.intersect(ClipRect::full(dst.width(), dst.height()));
    if clip.empty() || src.width() != dst.width() || src.height() != dst.height() {
        return;
    }
    let row_bytes = (clip.r - clip.l) as usize * 4;
    let ddata = dst.data_mut();
    let sdata = src.data();
    for y in clip.t..clip.b {
        let off = (y * w + clip.l) as usize * 4;
        ddata[off..off + row_bytes].copy_from_slice(&sdata[off..off + row_bytes]);
    }
}

/// Interpolate straight (unpremultiplied) RGBA stops and premultiply the
/// result, matching Skia and tiny-skia linear gradients.
#[inline(always)]
pub fn eval_gradient(colors: &[Color], t: f32) -> u32 {
    match colors {
        [] => return 0,
        [color] => return premul_u32(*color),
        _ => {}
    }
    let t = t.clamp(0.0, 1.0);
    let last = colors.len() - 1;
    let scaled = t * last as f32;
    let i = (scaled as usize).min(last - 1);
    let frac = scaled - i as f32;
    let c0 = colors[i].to_be_bytes();
    let c1 = colors[i + 1].to_be_bytes();
    let mix = |a: u8, b: u8| {
        (f32::from(a) + (f32::from(b) - f32::from(a)) * frac)
            .round()
            .clamp(0.0, 255.0) as u32
    };
    let a = mix(c0[0], c1[0]);
    let r = div255(mix(c0[1], c1[1]) * a) as u8;
    let g = div255(mix(c0[2], c1[2]) * a) as u8;
    let b = div255(mix(c0[3], c1[3]) * a) as u8;
    u32::from_le_bytes([r, g, b, a as u8])
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn empty_and_single_stop_gradients_are_constant() {
        for t in [-1., 0.5, 2.] {
            assert_eq!(eval_gradient(&[], t), 0);
            assert_eq!(
                eval_gradient(&[0x80ff0040], t).to_le_bytes(),
                [128, 0, 32, 128]
            );
        }
    }
    #[test]
    fn sprites_past_the_device_edge_are_clipped() {
        let mut dst = Pixmap::new(2, 2).unwrap();
        let mut src = dst.clone();
        src.fill(tiny_skia::Color::WHITE);
        composite_at(&mut dst, &src, i32::MAX, i32::MAX, ClipRect::full(2, 2));
        assert!(dst.data().iter().all(|&byte| byte == 0));
    }
    #[test]
    fn div255_and_swar_source_over_never_overflow() {
        for a in 0u32..=255 {
            assert_eq!(div255(a * 255), a);
            for d in [0u32, 1, 127, 128, 254, 255] {
                let expected = (d * (255 - a) + 127) / 255;
                assert_eq!(div255(d * (255 - a)), expected);
                let src = u32::from_le_bytes([a as u8, a as u8, a as u8, a as u8]);
                let dst = u32::from_le_bytes([d as u8, d as u8, d as u8, d as u8]);
                let out = blend_over_u32(dst, src).to_le_bytes();
                let want = (a + expected) as u8;
                assert_eq!(out, [want, want, want, want]);
            }
        }
    }
}
