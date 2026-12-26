use super::caption::CaptionCache;
use super::*;
use std::ops::Range;
#[derive(Clone, PartialEq, Eq)]
struct PageKey {
    size: (u32, u32),
    theme: &'static str,
    tab: crate::library::browser::Tab,
    version: u64,
    page: usize,
    density: Density,
    /// Selected row affects row lifts (immediately when `motion` is false).
    active_row: usize,
    hw: Hardware,
    /// Excludes `Hit::Tile(active_idx)` so pressing A on the focused tile does
    /// not rebuild chrome or unselected tile sprites.
    pressed: Hit,
    suspended: usize,
    swap_ab: bool,
    button_style: usize,
    dock_cues: (bool, bool),
    images_gen: u64,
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

#[derive(Default)]
pub(super) struct StationaryGridCache {
    chrome: Option<Pixmap>,
    page_key: Option<PageKey>,
    tile_sprites: Vec<Option<Sprite>>,
    pub(super) captions: CaptionCache,
    overlay_box: Option<ClipRect>,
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
    pub(super) fn render_stationary_grid(
        &mut self,
        frame: &mut Pixmap,
        ctx: &mut FrameCtx<'_>,
        layout: Layout,
        tiles: Range<usize>,
        particles: ParticleUpdate,
    ) -> FrameResult {
        let (w, h_px) = (frame.width(), frame.height());
        let full = ClipRect::full(w, h_px);
        let rebuilt = self.grid.sync_page_cache(ctx, layout, tiles.clone(), full);
        let incremental = !rebuilt
            && self.synced_screen == Some(ctx.screen)
            && self
                .foreground
                .pixmap
                .as_ref()
                .is_some_and(|p| p.width() == w && p.height() == h_px);
        let area = if incremental {
            self.grid.compute_clear_box(ctx, layout, full)
        } else {
            full
        };
        let (next, slide, overlay) =
            if let Some(fg) = ensure_pixmap(&mut self.foreground.pixmap, w, h_px) {
                if incremental {
                    paint::clear_rect(fg, area)
                } else {
                    fg.data_mut().fill(0)
                }
                self.grid
                    .draw_active_and_composite(ctx, fg, layout, tiles, area)
            } else {
                (None, None, ClipRect::EMPTY)
            };
        let dirty = incremental.then(|| area.union(overlay));
        self.finish_compose(frame, ctx.screen, particles, next, slide, dirty)
    }
}

impl StationaryGridCache {
    pub(super) fn invalidate(&mut self) {
        self.page_key = None;
        self.tile_sprites.clear();
        self.overlay_box = None;
    }

    fn sync_page_cache(
        &mut self,
        ctx: &mut FrameCtx<'_>,
        layout: Layout,
        tiles: Range<usize>,
        full: ClipRect,
    ) -> bool {
        let (w, h_px) = (full.r as u32, full.b as u32);
        let start = tiles.start;
        let (h, glyphs, images, time) = (&mut *ctx.h, &mut *ctx.glyphs, &mut *ctx.images, ctx.time);
        let panel = h.panels[0];
        let palette = h.palette();
        let motion = h.hw.motion;
        let active_idx = h.b.cursor();
        let cols = layout.grid.columns as usize;
        let dock_cues = h.b.highlighted().map_or((false, false), |item| {
            let show = !item.is_setup();
            (show, show && !item.folder() && item.setting().is_none())
        });
        let non_active_pressed = if h.focus.pressed == Hit::Tile(active_idx) {
            Hit::None
        } else {
            h.focus.pressed
        };
        let page_key = PageKey {
            size: (w, h_px),
            theme: palette.id,
            tab: h.b.tab().clone(),
            version: h.b.version(),
            page: h.b.page_index(),
            density: h.density,
            active_row: (active_idx - start) / cols,
            hw: h.hw.clone(),
            pressed: non_active_pressed,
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
                home::draw_folder_background(&mut d, h, layout);
                home::draw_grid_header(&mut d, h, layout);
                home::draw_grid_dock(&mut d, h, layout);
                d.restore();
                drop(d);
                debug_assert!(canvas.balanced());
            }
            self.tile_sprites.clear();
            self.page_key = Some(page_key);
        }
        self.tile_sprites.resize_with(tiles.len(), || None);
        // A formerly active tile needs its unselected sprite on the next cursor move.
        for i in tiles {
            if i != active_idx && self.tile_sprites[i - start].is_none() {
                self.tile_sprites[i - start] =
                    render_tile_sprite(h, layout, i, glyphs, images, time, full);
            }
        }

        page_rebuilt
    }
    fn compute_clear_box(&self, ctx: &FrameCtx<'_>, layout: Layout, full: ClipRect) -> ClipRect {
        let h = &*ctx.h;
        let panel = h.panels[0];
        let (_, active_slot) = home::grid_tile_slot(h, layout, h.b.cursor(), true, 1.0);
        let mut clear_box = rect_to_clip(active_slot.enlarge(1.4), panel.scale, 16);
        if let Some(old) = self.overlay_box {
            clear_box = clear_box.union(old);
        }
        if let Some(prev) = ctx.previous_focus {
            clear_box = clear_box
                .union(rect_to_clip(prev.shown(), panel.scale, 16))
                .union(rect_to_clip(prev.origin(), panel.scale, 16));
        }

        clear_box.intersect(full)
    }

    fn composite_neighbors(
        &self,
        fg: &mut Pixmap,
        layout: Layout,
        tiles: Range<usize>,
        active_idx: usize,
        area: ClipRect,
    ) -> f32 {
        let cols = layout.grid.columns as usize;
        let mut neighbor_top = f32::INFINITY;
        for (i, sprite) in tiles.zip(&self.tile_sprites) {
            if i == active_idx {
                continue;
            }
            let Some(sprite) = sprite else { continue };
            if i / cols == active_idx / cols && sprite.top.is_finite() {
                neighbor_top = neighbor_top.min(sprite.top + Panel::CAPTION_TIP);
            }
            if !sprite.bounds().intersect(area).empty() {
                paint::composite_at(fg, &sprite.pixmap, sprite.x, sprite.y, area);
            }
        }
        if layout.folder.is_none()
            && let Some(chrome) = &self.chrome
        {
            paint::composite_rect(fg, chrome, area);
        }
        neighbor_top
    }

    fn draw_active_and_composite(
        &mut self,
        ctx: &mut FrameCtx<'_>,
        fg: &mut Pixmap,
        layout: Layout,
        tiles: Range<usize>,
        clear_box: ClipRect,
    ) -> (Option<u32>, Option<FocusSlide>, ClipRect) {
        let previous_focus = ctx.previous_focus;
        let (h, glyphs, images, time) = (&mut *ctx.h, &mut *ctx.glyphs, &mut *ctx.images, ctx.time);
        let panel = h.panels[0];
        let palette = h.palette();
        let motion = h.hw.motion;
        let active_idx = h.b.cursor();

        let new_active_rects;
        // Folder chrome includes the dimmed Home grid and the sheet behind the cases.
        if layout.folder.is_some()
            && let Some(chrome) = self.chrome.as_ref()
        {
            paint::composite_rect(fg, chrome, clear_box);
        }
        let settled = !motion || FocusSlide::progress(time, h.focus.selected_at) >= 1.;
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
        debug_assert!(
            new_active_rects
                .iter()
                .all(|r| r.intersect(clear_box) == *r),
            "active tile painted outside clear_box"
        );

        let neighbor_top = self.composite_neighbors(fg, layout, tiles, active_idx, clear_box);
        let caption_rect = self.captions.draw_or_blit_caption(
            ctx,
            fg,
            layout,
            neighbor_top.min(active_top),
            settled,
        );
        let new_overlay_box = bounds_of(&new_active_rects).union(caption_rect);
        self.overlay_box = (!new_overlay_box.empty()).then_some(new_overlay_box);

        (active_next, slide, new_overlay_box)
    }
}
