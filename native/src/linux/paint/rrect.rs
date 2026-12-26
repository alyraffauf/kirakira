use super::*;
/// Shared row geometry for axis-aligned rounded rectangles (`fill_rrect` and `clipped_box_image`).
pub(super) struct RRectGeom {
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
    pub(super) fn new(bounds: Rect, rad: f32) -> Self {
        Self::centered(
            bounds,
            (bounds.x(), bounds.y()),
            (bounds.w() * 0.5, bounds.h() * 0.5),
            rad,
        )
    }
    fn centered(bounds: Rect, (cx, cy): (f32, f32), (hx, hy): (f32, f32), rad: f32) -> Self {
        let rad = rad.min(hx).min(hy).max(0.0);
        let r_in = (rad - 0.5).max(0.0);
        Self {
            dl: bounds.l,
            dt: bounds.t,
            dr: bounds.r,
            db: bounds.b,
            cx,
            cy,
            hx,
            hy,
            rad,
            inner_hx: hx - rad,
            inner_hy: hy - rad,
            r_out_sq: (rad + 0.5) * (rad + 0.5),
            r_in_sq: r_in * r_in,
        }
    }

    fn sdf(&self, px: f32, py: f32) -> f32 {
        let qx = (px - self.cx).abs() - self.inner_hx;
        let qy = (py - self.cy).abs() - self.inner_hy;
        let outside = (qx.max(0.).powi(2) + qy.max(0.).powi(2)).sqrt();
        outside + qx.max(qy).min(0.) - self.rad
    }
    pub(super) fn edge_coverage(&self, px: f32, py: f32, v_cov: f32) -> u32 {
        let coverage = if self.rad <= 0. {
            (px - self.dl + 0.5).min(self.dr - px + 0.5).clamp(0., 1.) * v_cov
        } else {
            (0.5 - self.sdf(px, py)).clamp(0., 1.)
        };
        (coverage * 255.).round() as u32
    }
    fn outer_span(&self, py: f32, clip: ClipRect) -> Option<(i32, i32)> {
        let dy = ((py - self.cy).abs() - self.inner_hy).max(0.);
        if dy == 0. {
            return Some((clip.l, clip.r));
        }
        if dy * dy >= self.r_out_sq {
            return None;
        }
        let dx = (self.r_out_sq - dy * dy).sqrt();
        let l = ((self.cx - self.inner_hx - dx).floor() as i32).max(clip.l);
        let r = ((self.cx + self.inner_hx + dx).ceil() as i32).min(clip.r);
        (l < r).then_some((l, r))
    }
    fn hole_span(&self, py: f32, l: i32, r: i32) -> Option<(i32, i32)> {
        let ay = (py - self.cy).abs();
        if ay > self.hy - 0.5 {
            return None;
        }
        let qy = ay - self.inner_hy;
        let (left, right) = if qy <= 0. {
            (self.cx - self.hx + 0.5, self.cx + self.hx - 0.5)
        } else if qy * qy < self.r_in_sq {
            let dx = (self.r_in_sq - qy * qy).sqrt();
            (self.cx - self.inner_hx - dx, self.cx + self.inner_hx + dx)
        } else {
            return None;
        };
        let hl = (left.ceil() as i32).clamp(l, r);
        let hr = (right.floor() as i32).clamp(l, r);
        (hl < hr).then_some((hl, hr))
    }
    /// Returns `(xl, xr, fl, fr, v_cov)` with normalized `xl <= fl <= fr <= xr`
    /// so `(xl..fl).chain(fr..xr)` never visits a pixel twice.
    #[inline]
    pub(super) fn row_spans(&self, py: f32, clip: ClipRect) -> Option<(i32, i32, i32, i32, f32)> {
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

struct StrokeStyle {
    width: f32,
    src: u32,
}
impl SurfaceState<'_> {
    /// Fast axis-aligned solid or vertical-gradient rounded rectangle fill.
    pub(super) fn fast_box(&mut self, r: Rect, radius: f32, ink: Ink<'_>) -> bool {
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
        let bounds = Rect::new(dl, dt, dr, db);
        let dev_rad = rad * t.sx;
        match ink {
            Ink::Solid(c) => {
                self.fill_rrect(bounds, dev_rad, |_| premul_u32(c));
                true
            }
            Ink::Linear(x0, y0, x1, y1, colors) if (x0 - x1).abs() <= 1e-4 && colors.len() >= 2 => {
                let dy0 = y0 * t.sy + t.ty;
                let dy1 = y1 * t.sy + t.ty;
                let span = dy1 - dy0;
                if span.abs() <= 1e-4 {
                    let c = premul_u32(colors[0]);
                    self.fill_rrect(bounds, dev_rad, |_| c);
                } else {
                    self.fill_rrect(bounds, dev_rad, |py| {
                        eval_gradient(colors, (py - dy0) / span)
                    });
                }
                true
            }
            Ink::Stroke(c, w) if uniform && w > 0.0 => {
                self.stroke_rrect(
                    bounds,
                    dev_rad,
                    StrokeStyle {
                        width: w * t.sx,
                        src: premul_u32(c),
                    },
                );
                true
            }
            _ => false,
        }
    }

    pub(super) fn fill_rrect(&mut self, bounds: Rect, rad: f32, row_color: impl Fn(f32) -> u32) {
        let Rect {
            l: dl,
            t: dt,
            r: dr,
            b: db,
        } = bounds;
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
        let g = RRectGeom::new(bounds, rad);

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

                let cov = g.edge_coverage(px, py, v_cov);
                if cov > 0 {
                    let o = ((row_off + x as isize) as usize) * 4;
                    let px_out = blend_over_u32(read_px(&data[o..o + 4]), scale_u32(src, cov));
                    write_px(&mut data[o..o + 4], px_out);
                }
            }
        }
    }

    fn stroke_rrect(&mut self, bounds: Rect, rad: f32, style: StrokeStyle) {
        let StrokeStyle { width, src } = style;
        if src >> 24 == 0 {
            return;
        }
        let half = width * 0.5;
        let Rect {
            l: dl,
            t: dt,
            r: dr,
            b: db,
        } = bounds;
        let (ol, ot, or, ob) = (dl - half, dt - half, dr + half, db + half);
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

        let center = (bounds.x(), bounds.y());
        let outer = RRectGeom::centered(
            Rect::new(ol, ot, or, ob),
            center,
            ((or - ol) * 0.5, (ob - ot) * 0.5),
            if rad > 0. { rad + half } else { 0. },
        );
        let hx = bounds.w() * 0.5 - half;
        let hy = bounds.h() * 0.5 - half;
        let hole = (hx > 0.5 && hy > 0.5).then(|| {
            RRectGeom::centered(
                Rect::new(dl + half, dt + half, dr - half, db - half),
                center,
                (hx, hy),
                rad - half,
            )
        });
        let flat = hole
            .as_ref()
            .map_or(outer.inner_hx, |g| outer.inner_hx.min(g.inner_hx));
        for y in clip.t..clip.b {
            let py = y as f32 + 0.5;
            let Some((xl, xr)) = outer.outer_span(py, clip) else {
                continue;
            };
            let row_off = ((y - oy) * tw - ox) as isize;
            let coverage = |px| {
                let out = (0.5 - outer.sdf(px, py)).clamp(0., 1.);
                let inside = hole
                    .as_ref()
                    .map_or(0., |g| (0.5 - g.sdf(px, py)).clamp(0., 1.));
                ((out - inside).max(0.) * 255.).round() as u32
            };
            let (fl, fr) = if let Some(span) = hole.as_ref().and_then(|g| g.hole_span(py, xl, xr)) {
                span
            } else {
                let l = ((outer.cx - flat).ceil() as i32).clamp(xl, xr);
                let r = ((outer.cx + flat).floor() as i32).clamp(l, xr);
                if l < r {
                    let s = (row_off + l as isize) as usize * 4;
                    let e = (row_off + r as isize) as usize * 4;
                    fill_row_premul(&mut data[s..e], scale_u32(src, coverage(outer.cx)));
                }
                (l, r)
            };
            for x in (xl..fl).chain(fr..xr) {
                let cov = coverage(x as f32 + 0.5);
                if cov > 0 {
                    let offset = (row_off + x as isize) as usize * 4;
                    let dst = &mut data[offset..offset + 4];
                    write_px(dst, blend_over_u32(read_px(dst), scale_u32(src, cov)));
                }
            }
        }
    }
}
