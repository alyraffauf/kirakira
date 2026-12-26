use super::*;
#[derive(Clone, PartialEq, Eq)]
struct CaptionKey {
    theme: &'static str,
    title: String,
    favorite: Option<bool>,
    anchor_px: i32,
    scale_bits: u32,
    width: u32,
    height: u32,
    /// Ensures a caption cached while the heart glyph is still decoding
    /// refreshes once the decode completes.
    images_gen: u64,
}

pub(super) struct CachedCaption {
    key: CaptionKey,
    pub(super) pixmap: Pixmap,
    pub(super) x: i32,
    pub(super) y: i32,
    cy_px: f32,
}

#[derive(Default)]
pub(super) struct CaptionCache {
    pub(super) entries: Vec<CachedCaption>,
    band: Option<Pixmap>,
}
impl CaptionCache {
    pub(super) fn draw_or_blit_caption(
        &mut self,
        ctx: &mut FrameCtx<'_>,
        fg: &mut Pixmap,
        mut layout: Layout,
        row_top: f32,
        settled: bool,
    ) -> ClipRect {
        let h = &*ctx.h;
        let full = ClipRect::full(fg.width(), fg.height());
        let cache = &mut self.entries;
        const MAX_CAPTIONS: usize = 8;
        if h.focus.upper_status.is_some() || !row_top.is_finite() {
            return ClipRect::EMPTY;
        }
        let Some(item) = h.b.selected() else {
            return ClipRect::EMPTY;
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
            images_gen: ctx.images.generation(),
        };
        let pos = cache.iter().position(|c| {
            let delta = cy_px - c.cy_px;
            c.key == key && (!settled || (delta - delta.round()).abs() < 0.05)
        });

        if let Some(i) = pos {
            // Move hit to the back so eviction removes the least recently used entry.
            let entry = cache.remove(i);
            cache.push(entry);
        } else {
            cache.retain(|c| c.key != key);

            let Some(entry) = render_caption(&mut self.band, ctx, layout, row_top, cy_px, key)
            else {
                return ClipRect::EMPTY;
            };
            if cache.len() >= MAX_CAPTIONS {
                cache.remove(0);
            }
            cache.push(entry);
        }
        let c = cache.last().unwrap();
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

        rect
    }
}

fn render_caption(
    band_slot: &mut Option<Pixmap>,
    ctx: &mut FrameCtx<'_>,
    layout: Layout,
    row_top: f32,
    cy_px: f32,
    key: CaptionKey,
) -> Option<CachedCaption> {
    let (h, glyphs, images, time) = (&mut *ctx.h, &mut *ctx.glyphs, &mut *ctx.images, ctx.time);
    let panel = h.panels[0];
    let palette = h.palette();
    // Render the bubble once into a reusable horizontal band, then crop tightly.
    let cy_i = cy_px.round() as i32;
    let pad = (120. * panel.scale).ceil() as i32;
    let band_t = (cy_i - pad).max(0);
    let band_b = (cy_i + pad).min(key.height as i32);
    let band_h = (band_b - band_t).max(0) as u32;

    if band_h == 0 {
        return None;
    }
    let band = ensure_pixmap(band_slot, key.width, band_h)?;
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
    let dirty =
        bounds_of(&canvas.take_dirty()).intersect(ClipRect::full(band.width(), band.height()));

    if dirty.empty() {
        return None;
    }
    let mut cropped = Pixmap::new((dirty.r - dirty.l) as u32, (dirty.b - dirty.t) as u32)?;
    let cw = cropped.width() as usize * 4;
    let bw = band.width() as usize * 4;
    for y in 0..cropped.height() as usize {
        let src_off = (dirty.t as usize + y) * bw + dirty.l as usize * 4;
        cropped.data_mut()[y * cw..(y + 1) * cw]
            .copy_from_slice(&band.data()[src_off..src_off + cw]);
    }

    Some(CachedCaption {
        key,
        pixmap: cropped,
        x: dirty.l,
        y: band_t + dirty.t,
        cy_px,
    })
}
