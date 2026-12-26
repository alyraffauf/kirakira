//! Layered software compositor and dirty-rect tracking for the Linux frontend.
//!
//! Splits the library screen into cached backdrop, seasonal particles, static
//! chrome (header and dock), per-tile unselected sprites, a cached caption
//! bubble, and a merged foreground pixmap. Idle sparkle frames, cursor moves,
//! and focus-slide animations only re-composite the small dirty rectangles
//! that changed instead of redrawing the whole display.
use super::{
    images::Images,
    paint::{self, Canvas, ClipRect, Textures},
    text::Glyphs,
};
use crate::{
    device::Hardware,
    launcher::{home::Home, pages},
    ui::{Density, Draw, FocusSlide, Hit, Image, Layout, Panel, ScreenId, backdrop, home},
};
use std::path::PathBuf;
use tiny_skia::Pixmap;

#[derive(Clone, PartialEq, Eq)]
struct BackdropKey {
    size: (u32, u32),
    theme: &'static str,
    wallpaper: Option<PathBuf>,
    backdrop_ready: bool,
    wallpaper_ready: bool,
}

pub struct FrameResult {
    pub next_frame: Option<u32>,
    pub slide: Option<FocusSlide>,
    pub dirty: Vec<ClipRect>,
    /// False when nothing changed and presentation can be skipped.
    pub present: bool,
}

mod caption;
mod grid;
#[cfg(test)]
mod tests;

use grid::StationaryGridCache;

pub(super) struct FrameCtx<'a> {
    pub h: &'a mut Home,
    pub glyphs: &'a mut Glyphs,
    pub images: &'a mut Images,
    pub time: i64,
    pub screen: ScreenId,
    pub previous_focus: Option<FocusSlide>,
}

#[derive(Default)]
struct BackdropCache {
    pixmap: Option<Pixmap>,
    key: Option<BackdropKey>,
}

#[derive(Default)]
struct ParticleLayer {
    pixmap: Option<Pixmap>,
    rects: Vec<ClipRect>,
}

struct ParticleUpdate {
    visible: bool,
    old_rects: Vec<ClipRect>,
    next: Option<u32>,
}

#[derive(Default)]
enum ForegroundState {
    #[default]
    Invalid,
    Ready {
        screen: ScreenId,
        animating: bool,
    },
}

#[derive(Default)]
struct Foreground {
    pixmap: Option<Pixmap>,
    state: ForegroundState,
}

#[derive(Default)]
pub struct Layers {
    backdrop: BackdropCache,
    particles: ParticleLayer,
    foreground: Foreground,
    grid: StationaryGridCache,
    /// Input invalidates the foreground, but the previous screen can still
    /// supply unchanged pixels for an incremental grid update.
    synced_screen: Option<ScreenId>,
}
fn ensure_pixmap(slot: &mut Option<Pixmap>, w: u32, h: u32) -> Option<&mut Pixmap> {
    let matches = slot
        .as_ref()
        .is_some_and(|p| p.width() == w && p.height() == h);
    if !matches {
        *slot = Pixmap::new(w, h);
    }
    slot.as_mut()
}

fn min_next(a: Option<u32>, b: Option<u32>) -> Option<u32> {
    match (a, b) {
        (Some(x), Some(y)) => Some(x.min(y)),
        (Some(x), None) | (None, Some(x)) => Some(x),
        (None, None) => None,
    }
}

fn merge_dirty(mut rects: Vec<ClipRect>) -> Vec<ClipRect> {
    let mut out: Vec<ClipRect> = Vec::with_capacity(rects.len());
    for mut r in rects.drain(..) {
        if r.empty() {
            continue;
        }
        // Merge with any already-accepted rect that overlaps or touches it.
        let mut i = 0;
        while i < out.len() {
            let o = out[i];
            if r.l <= o.r && r.r >= o.l && r.t <= o.b && r.b >= o.t {
                r = r.union(o);
                out.swap_remove(i);
                // Re-check earlier entries since the union grew.
                i = 0;
            } else {
                i += 1;
            }
        }
        out.push(r);
    }
    out
}

fn bounds_of(rects: &[ClipRect]) -> ClipRect {
    rects.iter().copied().fold(ClipRect::EMPTY, ClipRect::union)
}

fn rect_to_clip(r: crate::ui::Rect, scale: f32, pad: i32) -> ClipRect {
    ClipRect {
        l: (r.l * scale).floor() as i32 - pad,
        t: (r.t * scale).floor() as i32 - pad,
        r: (r.r * scale).ceil() as i32 + pad,
        b: (r.b * scale).ceil() as i32 + pad,
    }
}

impl BackdropCache {
    /// Composite `backdrop -> particles -> foreground` onto `frame`, either over
    /// specific dirty rectangles or across the entire screen.
    fn compose(
        &self,
        frame: &mut Pixmap,
        particles: Option<&Pixmap>,
        particle_rects: &[ClipRect],
        fg: &Pixmap,
        dirty: Option<&[ClipRect]>,
    ) -> bool {
        let Some(bg) = self.pixmap.as_ref() else {
            return false;
        };
        match dirty {
            Some(rects) => {
                for &r in rects {
                    paint::copy_rect(frame, bg, r);
                    if let Some(pbuf) = particles {
                        paint::composite_rect(frame, pbuf, r);
                    }
                    paint::composite_rect(frame, fg, r);
                }
            }
            None => {
                let full = ClipRect::full(frame.width(), frame.height());
                frame.data_mut().copy_from_slice(bg.data());
                if let Some(pbuf) = particles {
                    for &r in particle_rects {
                        paint::composite_rect(frame, pbuf, r);
                    }
                }
                paint::composite_rect(frame, fg, full);
            }
        }
        true
    }
    fn refresh(&mut self, ctx: &mut FrameCtx<'_>, w: u32, h_px: u32) -> bool {
        let (h, glyphs, images, time) = (&mut *ctx.h, &mut *ctx.glyphs, &mut *ctx.images, ctx.time);
        let panel = h.panels[0];
        let palette = h.palette();
        let motion = h.hw.motion;
        let backdrop_img = backdrop::backdrop_image(panel, palette.id, false);
        let backdrop_ready = images.request_size(&backdrop_img).is_some();
        let wallpaper_ready = h.wallpapers[0]
            .as_ref()
            .is_none_or(|p| images.request_size(&Image::File(p.clone(), 2048)).is_some());
        let bg_key = BackdropKey {
            size: (w, h_px),
            theme: palette.id,
            wallpaper: h.wallpapers[0].clone(),
            backdrop_ready,
            wallpaper_ready,
        };
        if (self.key.as_ref() != Some(&bg_key) || self.pixmap.is_none())
            && let Some(bg) = ensure_pixmap(&mut self.pixmap, w, h_px)
        {
            let mut canvas = Canvas::new_static(bg, Some(glyphs), images);
            let mut d = Draw::new(&mut canvas, panel, palette, time, motion);
            d.local(0., 0., panel.scale);
            d.background(h, false);
            d.restore();
            debug_assert!(canvas.balanced());
            self.key = Some(bg_key);

            return true;
        }
        false
    }
}
impl ParticleLayer {
    fn update(&mut self, ctx: &mut FrameCtx<'_>, w: u32, h_px: u32) -> ParticleUpdate {
        let (h, images, time) = (&*ctx.h, &mut *ctx.images, ctx.time);
        let panel = h.panels[0];
        let palette = h.palette();
        let motion = h.hw.motion;
        let show_particles = home::seasonal_effects(h) && motion;
        let old_particle_rects = std::mem::take(&mut self.rects);
        let mut particle_next = None;
        if show_particles {
            let needs_init = self
                .pixmap
                .as_ref()
                .is_none_or(|p| p.width() != w || p.height() != h_px);
            if let Some(pbuf) = ensure_pixmap(&mut self.pixmap, w, h_px) {
                if !needs_init {
                    for &r in &old_particle_rects {
                        paint::clear_rect(pbuf, r);
                    }
                }
                let area = home::particles_area(h, 0);
                let mut canvas = Canvas::new(pbuf, None, images);
                canvas.track_dirty();
                let mut d = Draw::new(&mut canvas, panel, palette, time, motion);
                d.local(0., 0., panel.scale);
                d.particles(area, 18);
                d.restore();
                particle_next = d.next_frame;
                drop(d);
                debug_assert!(canvas.balanced());
                // Merge immediately so full redraws never double-blend overlapping particles.
                self.rects = merge_dirty(canvas.take_dirty());
            }
        } else if !old_particle_rects.is_empty()
            && let Some(pbuf) = self.pixmap.as_mut()
        {
            for &r in &old_particle_rects {
                paint::clear_rect(pbuf, r);
            }
        }

        ParticleUpdate {
            visible: show_particles,
            old_rects: old_particle_rects,
            next: particle_next,
        }
    }
}
impl Layers {
    /// Mark the foreground layer stale (input, status refresh, image decode).
    pub fn mark_foreground_dirty(&mut self) {
        self.foreground.state = ForegroundState::Invalid;
    }
    /// Mark the frame unsynced (a page or sheet drew directly onto `frame`).
    pub fn mark_frame_unsynced(&mut self) {
        self.synced_screen = None;
        self.mark_foreground_dirty();
        self.grid.invalidate();
    }
    /// Drop all cached offscreen pixmaps and scratch allocations (before
    /// launching an emulator or resizing).
    pub fn clear(&mut self) {
        *self = Self::default();
    }

    /// Render the library screen (`!pages.open() && !sheets.open()`) into `frame`,
    /// reusing cached layers and returning only the dirty rectangles that changed.
    pub fn render_library(&mut self, frame: &mut Pixmap, mut ctx: FrameCtx<'_>) -> FrameResult {
        let (w, h_px) = (frame.width(), frame.height());
        if self.backdrop.refresh(&mut ctx, w, h_px) {
            self.synced_screen = None
        }
        let particles = self.particles.update(&mut ctx, w, h_px);
        if let ForegroundState::Ready {
            screen,
            animating: false,
        } = self.foreground.state
            && screen == ctx.screen
            && self.synced_screen == Some(ctx.screen)
        {
            return self.finish_compose(
                frame,
                ctx.screen,
                particles,
                None,
                ctx.previous_focus,
                Some(ClipRect::EMPTY),
            );
        }

        let motion = ctx.h.hw.motion;
        let (h, time) = (&mut *ctx.h, ctx.time);
        if let Some(layout) = home::prepare_stationary_grid(h, 0, time, motion)
            && !layout.side()
            && h.grid_focus()
        {
            let start = h.b.page_index() * layout.capacity();
            let end = h.b.items_count().min(start + layout.capacity());
            if (start..end).contains(&h.b.cursor()) {
                return self.render_stationary_grid(frame, &mut ctx, layout, start..end, particles);
            }
        }
        // Page turns, row lifts, entering, empty and moving grids need a full redraw.
        self.grid.invalidate();
        let previous_focus = ctx.previous_focus;
        let (h, glyphs, images, time) = (&mut *ctx.h, &mut *ctx.glyphs, &mut *ctx.images, ctx.time);

        let panel = h.panels[0];
        let palette = h.palette();
        let (fg_next, slide) = if let Some(fg) = ensure_pixmap(&mut self.foreground.pixmap, w, h_px)
        {
            fg.data_mut().fill(0);
            let mut canvas = Canvas::new(fg, Some(glyphs), images);
            let mut d = Draw::new(&mut canvas, panel, palette, time, motion);
            d.show_focus = true;
            d.previous_focus = previous_focus;
            d.local(0., 0., panel.scale);
            home::library_foreground(&mut d, h, 0);
            d.restore();
            let out = (d.next_frame, d.slide);
            drop(d);
            debug_assert!(canvas.balanced());
            out
        } else {
            (None, None)
        };

        self.finish_compose(frame, ctx.screen, particles, fg_next, slide, None)
    }

    /// None means rebuild the entire frame. An empty overlay updates only particles.
    fn finish_compose(
        &mut self,
        frame: &mut Pixmap,
        screen: ScreenId,
        particles: ParticleUpdate,
        fg_next: Option<u32>,
        slide: Option<FocusSlide>,
        overlay: Option<ClipRect>,
    ) -> FrameResult {
        let dirty = overlay.map(|area| {
            let mut rects = particles.old_rects;
            if !area.empty() {
                rects.push(area)
            }
            rects.extend_from_slice(&self.particles.rects);
            merge_dirty(rects)
        });
        let present = dirty.as_ref().is_none_or(|r| !r.is_empty());
        if let Some(fg) = &self.foreground.pixmap
            && self.backdrop.compose(
                frame,
                particles
                    .visible
                    .then_some(self.particles.pixmap.as_ref())
                    .flatten(),
                &self.particles.rects,
                fg,
                dirty.as_deref(),
            )
        {
            self.foreground.state = ForegroundState::Ready {
                screen,
                animating: fg_next.is_some(),
            };
            self.synced_screen = Some(screen);
        } else {
            self.mark_frame_unsynced()
        }
        FrameResult {
            next_frame: min_next(fg_next, particles.next),
            slide,
            dirty: dirty.unwrap_or_default(),
            present,
        }
    }
}
