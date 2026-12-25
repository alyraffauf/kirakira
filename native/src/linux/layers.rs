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
    ui::{Density, Draw, FocusSlide, Hit, Image, Layout, Panel, ScreenId, home, tiles},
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

#[derive(Clone, PartialEq, Eq)]
struct PageKey {
    size: (u32, u32),
    theme: &'static str,
    tab: String,
    version: u64,
    page: usize,
    density: Density,
    hw: Hardware,
    pressed: Hit,
    suspended: usize,
    swap_ab: bool,
    button_style: usize,
    dock_cues: (bool, bool),
    images_gen: u64,
}

#[derive(Clone, PartialEq, Eq)]
struct CaptionKey {
    theme: &'static str,
    title: String,
    favorite: Option<bool>,
    anchor_px: i32,
    scale_bits: u32,
    width: u32,
    height: u32,
}

struct Sprite {
    pixmap: Pixmap,
    x: i32,
    y: i32,
    top: f32,
}
impl Sprite {
    fn bounds(&self) -> ClipRect {
        ClipRect {
            l: self.x,
            t: self.y,
            r: self.x + self.pixmap.width() as i32,
            b: self.y + self.pixmap.height() as i32,
        }
    }
}

struct CachedCaption {
    key: CaptionKey,
    pixmap: Pixmap,
    x: i32,
    y: i32,
    cy_px: f32,
}

pub struct FrameResult {
    pub next_frame: Option<u32>,
    pub slide: Option<FocusSlide>,
    pub dirty: Vec<ClipRect>,
    /// False when nothing changed and presentation can be skipped.
    pub present: bool,
}

#[derive(Default)]
pub struct Layers {
    backdrop: Option<Pixmap>,
    backdrop_key: Option<BackdropKey>,
    particles: Option<Pixmap>,
    particle_rects: Vec<ClipRect>,
    foreground: Option<Pixmap>,
    fg_valid: bool,
    fg_animating: bool,
    fg_screen: Option<ScreenId>,
    /// Cached header + dock (no tiles) for the current stationary page.
    chrome: Option<Pixmap>,
    page_key: Option<PageKey>,
    /// Per-tile unselected sprites for `start..end` on the current stationary page.
    tile_sprites: Vec<Option<Sprite>>,
    /// Cached caption bubble sprites (LRU up to 8 entries).
    captions: Vec<CachedCaption>,
    /// Reusable horizontal scratch band for rendering new caption bubbles.
    caption_band: Option<Pixmap>,
    /// Bounding box of the previous active tile + focus + caption in `foreground`.
    overlay_box: Option<ClipRect>,
    frame_synced: bool,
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
    rects.iter().copied().fold(
        ClipRect {
            l: 0,
            t: 0,
            r: 0,
            b: 0,
        },
        ClipRect::union,
    )
}

fn rect_to_clip(r: crate::ui::Rect, scale: f32, pad: i32) -> ClipRect {
    ClipRect {
        l: (r.l * scale).floor() as i32 - pad,
        t: (r.t * scale).floor() as i32 - pad,
        r: (r.r * scale).ceil() as i32 + pad,
        b: (r.b * scale).ceil() as i32 + pad,
    }
}

fn render_tile_sprite(
    h: &Home,
    layout: Layout,
    i: usize,
    glyphs: &mut Glyphs,
    images: &mut Images,
    time: i64,
    full: ClipRect,
) -> Option<Sprite> {
    let panel = h.panels[0];
    let palette = h.palette();
    let motion = h.hw.motion;
    let (_, slot) = home::grid_tile_slot(h, layout, i, false, 0.0);
    // Cover the 1.25x Surface plate shadow plus any badge overflow.
    let area = rect_to_clip(slot.enlarge(1.35), panel.scale, 8).intersect(full);
    if area.empty() {
        return None;
    }
    let mut pixmap = Pixmap::new((area.r - area.l) as u32, (area.b - area.t) as u32)?;
    let mut canvas = Canvas::new_static(&mut pixmap, Some(glyphs), images);
    let mut d = Draw::new(&mut canvas, panel, palette, time, motion);
    d.show_focus = true;
    d.local(-area.l as f32, -area.t as f32, panel.scale);
    let top = home::draw_grid_tile(&mut d, h, layout, i, false);
    d.restore();
    drop(d);
    debug_assert!(canvas.balanced());
    Some(Sprite {
        pixmap,
        x: area.l,
        y: area.t,
        top,
    })
}

impl Layers {
    /// Mark the foreground layer stale (input, status refresh, image decode).
    pub fn mark_foreground_dirty(&mut self) {
        self.fg_valid = false;
    }
    /// Mark the frame unsynced (a page or sheet drew directly onto `frame`).
    pub fn mark_frame_unsynced(&mut self) {
        self.frame_synced = false;
        self.fg_valid = false;
        self.page_key = None;
        self.tile_sprites.clear();
        self.overlay_box = None;
    }
    /// Drop all cached offscreen pixmaps (before launching an emulator or resizing).
    pub fn clear(&mut self) {
        self.backdrop = None;
        self.backdrop_key = None;
        self.particles = None;
        self.particle_rects.clear();
        self.foreground = None;
        self.fg_valid = false;
        self.fg_animating = false;
        self.fg_screen = None;
        self.chrome = None;
        self.page_key = None;
        self.tile_sprites.clear();
        self.captions.clear();
        self.caption_band = None;
        self.overlay_box = None;
        self.frame_synced = false;
    }

    /// Render the library screen (`!pages.open() && !sheets.open()`) into `frame`,
    /// reusing cached layers and returning only the dirty rectangles that changed.
    #[allow(clippy::too_many_arguments)]
    pub fn render_library(
        &mut self,
        frame: &mut Pixmap,
        h: &mut Home,
        glyphs: &mut Glyphs,
        images: &mut Images,
        time: i64,
        screen: ScreenId,
        previous_focus: Option<FocusSlide>,
    ) -> FrameResult {
        let (w, h_px) = (frame.width(), frame.height());
        let full = ClipRect::full(w, h_px);
        let panel = h.panels[0];
        let palette = h.palette();
        let motion = h.hw.motion;

        // 1. Backdrop layer (cached per theme, wallpaper, size, and decode state).
        let backdrop_img = tiles::backdrop_image(panel, palette.id, false);
        let backdrop_ready = images.size(&backdrop_img).is_some();
        let wallpaper_ready = h.wallpapers[0]
            .as_ref()
            .is_none_or(|p| images.size(&Image::File(p.clone(), 2048)).is_some());
        let bg_key = BackdropKey {
            size: (w, h_px),
            theme: palette.id,
            wallpaper: h.wallpapers[0].clone(),
            backdrop_ready,
            wallpaper_ready,
        };
        if (self.backdrop_key.as_ref() != Some(&bg_key) || self.backdrop.is_none())
            && let Some(bg) = ensure_pixmap(&mut self.backdrop, w, h_px)
        {
            let mut canvas = Canvas::new_static(bg, Some(glyphs), images);
            let mut d = Draw::new(&mut canvas, panel, palette, time, motion);
            d.local(0., 0., panel.scale);
            d.background(h, false);
            d.restore();
            debug_assert!(canvas.balanced());
            self.backdrop_key = Some(bg_key);
            self.frame_synced = false;
        }

        // 2. Seasonal particles layer (incremental dirty-rect update).
        let show_particles = home::seasonal_effects(h) && motion;
        let old_particle_rects = std::mem::take(&mut self.particle_rects);
        let mut particle_next = None;
        if show_particles {
            let needs_init = self
                .particles
                .as_ref()
                .is_none_or(|p| p.width() != w || p.height() != h_px);
            if let Some(pbuf) = ensure_pixmap(&mut self.particles, w, h_px) {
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
                self.particle_rects = canvas.take_dirty();
            }
        } else if !old_particle_rects.is_empty()
            && let Some(pbuf) = self.particles.as_mut()
        {
            for &r in &old_particle_rects {
                paint::clear_rect(pbuf, r);
            }
        }

        // 3. Sparkle-only fast path: foreground is already cached and settled.
        if self.fg_valid
            && !self.fg_animating
            && self.fg_screen == Some(screen)
            && self.frame_synced
            && let (Some(bg), Some(fg)) = (self.backdrop.as_ref(), self.foreground.as_ref())
        {
            let mut dirty =
                Vec::with_capacity(old_particle_rects.len() + self.particle_rects.len());
            dirty.extend_from_slice(&old_particle_rects);
            dirty.extend_from_slice(&self.particle_rects);
            let dirty = merge_dirty(dirty);
            if dirty.is_empty() {
                return FrameResult {
                    next_frame: particle_next,
                    slide: previous_focus,
                    dirty,
                    present: false,
                };
            }
            for &r in &dirty {
                paint::copy_rect(frame, bg, r);
                if show_particles && let Some(pbuf) = self.particles.as_ref() {
                    paint::composite_rect(frame, pbuf, r);
                }
                paint::composite_rect(frame, fg, r);
            }
            return FrameResult {
                next_frame: particle_next,
                slide: previous_focus,
                dirty,
                present: true,
            };
        }

        // 4. Stationary grid path: cache chrome (header + dock) and per-tile
        // unselected sprites so cursor moves and focus slides only redraw the
        // active tile and caption bubble inside a tight dirty box.
        if let Some(layout) = home::grid_stationary(h, 0, time, motion)
            && !layout.side()
            && h.grid_focus()
        {
            let start = h.b.page_index() * layout.capacity();
            let end = h.b.items_count().min(start + layout.capacity());
            if (start..end).contains(&h.b.cursor) {
                return self.render_stationary_grid(
                    frame,
                    h,
                    layout,
                    start,
                    end,
                    glyphs,
                    images,
                    time,
                    screen,
                    previous_focus,
                    show_particles,
                    old_particle_rects,
                    particle_next,
                );
            }
        }

        // 5. General library foreground fallback (page turns, row lifts, entering, empty, moving).
        self.page_key = None;
        self.tile_sprites.clear();
        self.overlay_box = None;
        let (fg_next, slide) = if let Some(fg) = ensure_pixmap(&mut self.foreground, w, h_px) {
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
        if let (Some(bg), Some(fg)) = (self.backdrop.as_ref(), self.foreground.as_ref()) {
            frame.data_mut().copy_from_slice(bg.data());
            if show_particles && let Some(pbuf) = self.particles.as_ref() {
                for &r in &self.particle_rects {
                    paint::composite_rect(frame, pbuf, r);
                }
            }
            paint::composite_rect(frame, fg, full);
        }
        self.fg_valid = true;
        self.fg_animating = fg_next.is_some();
        self.fg_screen = Some(screen);
        self.frame_synced = true;
        FrameResult {
            next_frame: min_next(fg_next, particle_next),
            slide,
            dirty: Vec::new(),
            present: true,
        }
    }

    #[allow(clippy::too_many_arguments)]
    fn render_stationary_grid(
        &mut self,
        frame: &mut Pixmap,
        h: &mut Home,
        layout: Layout,
        start: usize,
        end: usize,
        glyphs: &mut Glyphs,
        images: &mut Images,
        time: i64,
        screen: ScreenId,
        previous_focus: Option<FocusSlide>,
        show_particles: bool,
        old_particle_rects: Vec<ClipRect>,
        particle_next: Option<u32>,
    ) -> FrameResult {
        let (w, h_px) = (frame.width(), frame.height());
        let full = ClipRect::full(w, h_px);
        let panel = h.panels[0];
        let palette = h.palette();
        let motion = h.hw.motion;
        let active_idx = h.b.cursor;
        let dock_cues = h.b.highlighted().map_or((false, false), |item| {
            let show = !item.is_setup();
            (show, show && !item.folder() && item.setting().is_none())
        });
        let page_key = PageKey {
            size: (w, h_px),
            theme: palette.id,
            tab: h.b.tab.clone(),
            version: h.b.version,
            page: h.b.page_index(),
            density: h.density,
            hw: h.hw.clone(),
            pressed: h.focus.pressed,
            suspended: h.running.suspended.len(),
            swap_ab: h.prefs.flag("swapAB", false),
            button_style: pages::style(h),
            dock_cues,
            images_gen: images.generation(),
        };

        let page_rebuilt = self.page_key.as_ref() != Some(&page_key) || self.chrome.is_none();
        if page_rebuilt {
            if let Some(chrome) = ensure_pixmap(&mut self.chrome, w, h_px) {
                chrome.data_mut().fill(0);
                let mut canvas = Canvas::new_static(chrome, Some(glyphs), images);
                let mut d = Draw::new(&mut canvas, panel, palette, time, motion);
                d.show_focus = true;
                d.local(0., 0., panel.scale);
                home::draw_grid_header(&mut d, h, layout);
                home::draw_grid_dock(&mut d, h, layout);
                d.restore();
                drop(d);
                debug_assert!(canvas.balanced());
            }
            self.tile_sprites.clear();
            self.tile_sprites.resize_with(end - start, || None);
            for i in start..end {
                if i != active_idx {
                    self.tile_sprites[i - start] =
                        render_tile_sprite(h, layout, i, glyphs, images, time, full);
                }
            }
            self.page_key = Some(page_key);
        } else {
            // Ensure any tile that just ceased to be active has a cached sprite.
            if self.tile_sprites.len() != end - start {
                self.tile_sprites.resize_with(end - start, || None);
            }
            for i in start..end {
                if i != active_idx && self.tile_sprites[i - start].is_none() {
                    self.tile_sprites[i - start] =
                        render_tile_sprite(h, layout, i, glyphs, images, time, full);
                }
            }
        }

        let cols = layout.grid.columns as usize;
        let mut neighbor_top = f32::INFINITY;
        for i in start..end {
            if i != active_idx
                && i / cols == active_idx / cols
                && let Some(sprite) = &self.tile_sprites[i - start]
                && sprite.top.is_finite()
            {
                neighbor_top = neighbor_top.min(sprite.top + Panel::CAPTION_TIP);
            }
        }

        let incremental = !page_rebuilt
            && self.frame_synced
            && self.fg_screen == Some(screen)
            && self
                .foreground
                .as_ref()
                .is_some_and(|p| p.width() == w && p.height() == h_px);

        let old_overlay = self.overlay_box.take();
        let mut new_active_rects = Vec::new();
        let mut caption_rect = ClipRect {
            l: 0,
            t: 0,
            r: 0,
            b: 0,
        };
        let mut clear_box = full;

        let (fg_next, slide) = if let Some(fg) = ensure_pixmap(&mut self.foreground, w, h_px) {
            if incremental {
                let (_, active_slot) = home::grid_tile_slot(h, layout, active_idx, true, 1.0);
                clear_box = rect_to_clip(active_slot.enlarge(1.4), panel.scale, 16);
                if let Some(old) = old_overlay {
                    clear_box = clear_box.union(old);
                }
                if let Some(prev) = previous_focus {
                    clear_box = clear_box
                        .union(rect_to_clip(prev.shown(), panel.scale, 16))
                        .union(rect_to_clip(prev.origin(), panel.scale, 16));
                }
                clear_box = clear_box.intersect(full);
                paint::clear_rect(fg, clear_box);
            } else {
                fg.data_mut().fill(0);
            }

            let settled = !motion || time.saturating_sub(h.focus.selected_at) >= 120;
            // 1. Active tile + sliding focus backing (drawn beneath unselected tiles).
            let (active_top, active_next, slide) = {
                // Settled active tiles cache bicubic immediately; animating tiles use direct scaling.
                let mut canvas = if settled {
                    Canvas::new_static(fg, Some(glyphs), images)
                } else {
                    Canvas::new(fg, Some(glyphs), images)
                };
                canvas.track_dirty();
                let mut d = Draw::new(&mut canvas, panel, palette, time, motion);
                d.show_focus = true;
                d.previous_focus = previous_focus;
                d.local(0., 0., panel.scale);
                let top = home::draw_grid_tile(&mut d, h, layout, active_idx, true);
                d.restore();
                let out = (top, d.next_frame, d.slide);
                drop(d);
                debug_assert!(canvas.balanced());
                new_active_rects = canvas.take_dirty();
                out
            };

            // 2. Unselected tiles + header + dock on top of sliding backing.
            let comp_area = if incremental { clear_box } else { full };
            for i in start..end {
                if i != active_idx
                    && let Some(sprite) = &self.tile_sprites[i - start]
                    && !sprite.bounds().intersect(comp_area).empty()
                {
                    paint::composite_at(fg, &sprite.pixmap, sprite.x, sprite.y, comp_area);
                }
            }
            if let Some(chrome) = self.chrome.as_ref() {
                paint::composite_rect(fg, chrome, comp_area);
            }

            // 3. Caption bubble on top of everything (cached across focus-slide frames).
            let row_top = neighbor_top.min(active_top);
            caption_rect = draw_or_blit_caption(
                &mut self.captions,
                &mut self.caption_band,
                fg,
                h,
                layout,
                row_top,
                settled,
                glyphs,
                images,
                time,
                full,
            );

            (active_next, slide)
        } else {
            (None, None)
        };

        let new_overlay_box = bounds_of(&new_active_rects).union(caption_rect);
        self.overlay_box = (!new_overlay_box.empty()).then_some(new_overlay_box);

        let dirty = if incremental {
            let overlay_dirty = clear_box.union(new_overlay_box);
            let mut rects =
                Vec::with_capacity(1 + old_particle_rects.len() + self.particle_rects.len());
            if !overlay_dirty.empty() {
                rects.push(overlay_dirty);
            }
            rects.extend_from_slice(&old_particle_rects);
            rects.extend_from_slice(&self.particle_rects);
            let rects = merge_dirty(rects);
            if let (Some(bg), Some(fg)) = (self.backdrop.as_ref(), self.foreground.as_ref()) {
                for &r in &rects {
                    paint::copy_rect(frame, bg, r);
                    if show_particles && let Some(pbuf) = self.particles.as_ref() {
                        paint::composite_rect(frame, pbuf, r);
                    }
                    paint::composite_rect(frame, fg, r);
                }
            }
            rects
        } else {
            if let (Some(bg), Some(fg)) = (self.backdrop.as_ref(), self.foreground.as_ref()) {
                frame.data_mut().copy_from_slice(bg.data());
                if show_particles && let Some(pbuf) = self.particles.as_ref() {
                    for &r in &self.particle_rects {
                        paint::composite_rect(frame, pbuf, r);
                    }
                }
                paint::composite_rect(frame, fg, full);
            }
            Vec::new()
        };

        self.fg_valid = true;
        self.fg_animating = fg_next.is_some();
        self.fg_screen = Some(screen);
        self.frame_synced = true;

        FrameResult {
            next_frame: min_next(fg_next, particle_next),
            slide,
            dirty,
            present: true,
        }
    }
}

/// Draw or reuse a cached cropped sprite for the stationary grid's caption bubble.
#[allow(clippy::too_many_arguments)]
fn draw_or_blit_caption(
    cache: &mut Vec<CachedCaption>,
    band_slot: &mut Option<Pixmap>,
    fg: &mut Pixmap,
    h: &Home,
    mut layout: Layout,
    row_top: f32,
    settled: bool,
    glyphs: &mut Glyphs,
    images: &mut Images,
    time: i64,
    full: ClipRect,
) -> ClipRect {
    const MAX_CAPTIONS: usize = 8;
    if h.focus.status.is_some() || !row_top.is_finite() {
        return ClipRect {
            l: 0,
            t: 0,
            r: 0,
            b: 0,
        };
    }
    let Some(item) = h.b.selected() else {
        return ClipRect {
            l: 0,
            t: 0,
            r: 0,
            b: 0,
        };
    };
    layout.caption_above(row_top, layout.tile(h.b.cursor));
    let panel = h.panels[0];
    let palette = h.palette();
    let cy_px = layout.caption_y * panel.scale;
    let key = CaptionKey {
        theme: palette.id,
        title: item.title.clone(),
        favorite: (!item.folder() && !item.is_setup()).then_some(item.favorite),
        anchor_px: (layout.center(h.b.cursor).0 * panel.scale).round() as i32,
        scale_bits: panel.scale.to_bits(),
        width: fg.width(),
        height: fg.height(),
    };
    let pos = cache.iter().position(|c| {
        let delta = cy_px - c.cy_px;
        c.key == key && (!settled || (delta - delta.round()).abs() < 0.05)
    });
    if pos.is_none() {
        cache.retain(|c| c.key != key);
    }
    let idx = if let Some(i) = pos {
        Some(i)
    } else {
        // Render the bubble once into a reusable horizontal band, then crop tightly.
        let cy_i = cy_px.round() as i32;
        let pad = (120. * panel.scale).ceil() as i32;
        let band_t = (cy_i - pad).max(0);
        let band_b = (cy_i + pad).min(full.b);
        let band_h = (band_b - band_t).max(0) as u32;
        let mut inserted = None;
        if band_h > 0
            && let Some(band) = ensure_pixmap(band_slot, fg.width(), band_h)
        {
            band.data_mut().fill(0);
            let mut canvas = Canvas::new_static(band, Some(glyphs), images);
            canvas.track_dirty();
            let mut d = Draw::new(&mut canvas, panel, palette, time, h.hw.motion);
            d.show_focus = true;
            d.local(0., -band_t as f32, panel.scale);
            home::draw_grid_caption(&mut d, h, layout, row_top);
            d.restore();
            drop(d);
            debug_assert!(canvas.balanced());
            let dirty = bounds_of(&canvas.take_dirty())
                .intersect(ClipRect::full(band.width(), band.height()));
            if !dirty.empty()
                && let Some(mut cropped) =
                    Pixmap::new((dirty.r - dirty.l) as u32, (dirty.b - dirty.t) as u32)
            {
                let cw = cropped.width() as usize * 4;
                let bw = band.width() as usize * 4;
                for y in 0..cropped.height() as usize {
                    let src_off = (dirty.t as usize + y) * bw + dirty.l as usize * 4;
                    cropped.data_mut()[y * cw..(y + 1) * cw]
                        .copy_from_slice(&band.data()[src_off..src_off + cw]);
                }
                if cache.len() >= MAX_CAPTIONS {
                    cache.remove(0);
                }
                cache.push(CachedCaption {
                    key,
                    pixmap: cropped,
                    x: dirty.l,
                    y: band_t + dirty.t,
                    cy_px,
                });
                inserted = Some(cache.len() - 1);
            }
        }
        inserted
    };
    if let Some(c) = idx.and_then(|i| cache.get(i)) {
        let dy = (cy_px - c.cy_px).round() as i32;
        let y = c.y + dy;
        let rect = ClipRect {
            l: c.x,
            t: y,
            r: c.x + c.pixmap.width() as i32,
            b: y + c.pixmap.height() as i32,
        }
        .intersect(full);
        paint::composite_at(fg, &c.pixmap, c.x, y, full);
        return rect;
    }
    ClipRect {
        l: 0,
        t: 0,
        r: 0,
        b: 0,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        device::{Access, Hardware, Network, Transport},
        input::Key,
        linux::{images::Sources, text::Fonts},
        testing,
        ui::Metrics,
    };

    fn setup() -> (tempfile::TempDir, Home, Glyphs, Images) {
        let dir = tempfile::tempdir().unwrap();
        let cover_path = dir.path().join("cover.png");
        let mut cover = image::RgbaImage::new(300, 420);
        for (x, y, p) in cover.enumerate_pixels_mut() {
            *p = image::Rgba([(x % 255) as u8, (y % 255) as u8, 180, 255]);
        }
        cover.save(&cover_path).unwrap();

        let assets = PathBuf::from(concat!(env!("CARGO_MANIFEST_DIR"), "/../assets"));
        let font = std::fs::read(assets.join("nunito.ttf")).unwrap();
        let glyphs = Glyphs::new(Fonts::load(font).unwrap());
        let sources = Sources {
            assets,
            cache: dir.path().join("cache"),
        };
        let imgs = Images::new(sources, 2, || {});

        let mut h = testing::home(false);
        let mut scan = testing::example(8, 12, 0);
        for g in &mut scan.games {
            g.art.cover.path = Some(cover_path.clone());
        }
        h.install(scan, Default::default());
        h.hw = Hardware {
            file_access: true,
            motion: true,
            battery: 82,
            time: "9:34 AM".into(),
            network: Network {
                access: Access::Online,
                transport: Transport::Wifi,
                ..Default::default()
            },
            ..Default::default()
        };
        let screen = Metrics {
            width: 1024,
            height: 768,
            ..Default::default()
        };
        h.attach([screen, Metrics::default()], false);
        (dir, h, glyphs, imgs)
    }

    fn max_diff(a: &Pixmap, b: &Pixmap) -> (u8, usize) {
        let mut max = 0u8;
        let mut bad = 0usize;
        for (x, y) in a.data().iter().zip(b.data().iter()) {
            let d = x.abs_diff(*y);
            if d > max {
                max = d;
            }
            if d > 5 {
                bad += 1;
            }
        }
        (max, bad)
    }

    fn render_direct(
        frame: &mut Pixmap,
        h: &mut Home,
        glyphs: &mut Glyphs,
        imgs: &mut Images,
        time: i64,
        previous_focus: Option<FocusSlide>,
    ) {
        h.now = time;
        let panel = h.panels[0];
        let palette = h.palette();
        let motion = h.hw.motion;
        let mut canvas = Canvas::new(frame, Some(glyphs), imgs);
        let mut d = Draw::new(&mut canvas, panel, palette, time, motion);
        d.show_focus = true;
        d.previous_focus = previous_focus;
        d.local(0., 0., panel.scale);
        home::library_screen(&mut d, h, 0);
        d.restore();
    }

    #[test]
    fn layered_compositor_matches_direct_render_across_sparkles_and_focus_slides() {
        let (_dir, mut h, mut glyphs, mut imgs) = setup();
        let mut layers = Layers::default();
        let mut layered = Pixmap::new(1024, 768).unwrap();
        let mut direct = Pixmap::new(1024, 768).unwrap();
        let screen = ScreenId::default();

        // Warm image decodes and scaled caches deterministically (after testing::home's h.now=15800).
        let mut focus = None;
        for i in 0..4 {
            let t = 20_000 + i * 48;
            h.now = t;
            let res = layers.render_library(
                &mut layered,
                &mut h,
                &mut glyphs,
                &mut imgs,
                t,
                screen,
                focus,
            );
            focus = res.slide;
            imgs.finish_frame();
            if imgs.drain_pending() {
                layers.mark_foreground_dirty();
            }
        }

        // 1. Sparkle-only idle frames.
        for step in 0..3 {
            let t = 22_000 + step * 48;
            h.now = t;
            let res = layers.render_library(
                &mut layered,
                &mut h,
                &mut glyphs,
                &mut imgs,
                t,
                screen,
                focus,
            );
            assert!(
                !res.dirty.is_empty(),
                "sparkle frame should emit dirty rects"
            );
            render_direct(&mut direct, &mut h, &mut glyphs, &mut imgs, t, focus);
            let (max, bad) = max_diff(&layered, &direct);
            assert!(
                max <= 5,
                "sparkle step {step}: max diff {max} ({bad} channels > 5)"
            );
            focus = res.slide;
            imgs.finish_frame();
        }

        // 2. Move focus right and step through the 120 ms focus-slide animation, then move back.
        for (base_t, key) in [(23_000, Key::Right), (24_000, Key::Left)] {
            h.now = base_t;
            h.key(key, false);
            layers.mark_foreground_dirty();
            for dt in [0, 30, 60, 100, 140, 190] {
                let t = base_t + dt;
                h.now = t;
                let prev = focus;
                let res = layers.render_library(
                    &mut layered,
                    &mut h,
                    &mut glyphs,
                    &mut imgs,
                    t,
                    screen,
                    prev,
                );
                render_direct(&mut direct, &mut h, &mut glyphs, &mut imgs, t, prev);
                let (max, bad) = max_diff(&layered, &direct);
                // During intermediate growth frames, the cached caption sprite blits
                // at integer pixel y (within 0.5 px of direct draw, affecting at most
                // ~0.2% of pixels along crisp text edges); settled frames match within 5/255.
                if dt >= 140 {
                    assert!(
                        max <= 5,
                        "settled {key:?} dt={dt}: max diff {max} ({bad} channels > 5)"
                    );
                } else {
                    assert!(
                        bad < 8000,
                        "mid-slide {key:?} dt={dt}: too many differing channels ({bad}, max={max})"
                    );
                }
                focus = res.slide;
                imgs.finish_frame();
            }
        }
    }
}
