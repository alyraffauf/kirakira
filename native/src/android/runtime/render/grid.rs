use super::*;
use std::ops::Range;
use window::{CachedLayer, GridPageKey, OverlayState};

pub(super) fn page_range(h: &Home, layout: Layout) -> Range<usize> {
    let start = h.b.page_index() * layout.capacity();
    start..h.b.items_count().min(start + layout.capacity())
}
pub(super) struct GridPage {
    layout: Layout,
    range: Range<usize>,
    active: Option<usize>,
}
impl GridPage {
    pub(super) fn prepare(h: &mut Home, target: RenderTarget) -> Option<Self> {
        let layout = home::prepare_stationary_grid(h, target.slot, target.time, h.hw.motion)?;
        let range = page_range(h, layout);
        let active = (h.grid_focus() && range.contains(&h.b.cursor())).then_some(h.b.cursor());
        Some(Self {
            layout,
            range,
            active,
        })
    }
    fn focus_overlay(&self, h: &Home, tops: &[f32], screen: ScreenId) -> Option<OverlayState> {
        // Side artwork depends on the newly focused item and needs a full redraw.
        if self.layout.side() {
            return None;
        }
        self.overlay(h, tops, screen)
    }
    fn overlay(&self, h: &Home, tops: &[f32], screen: ScreenId) -> Option<OverlayState> {
        let active = self.active?;
        let neighbor_top = home::neighbor_row_top(h, self.layout, tops.iter().copied());
        Some(OverlayState {
            layout: self.layout,
            active,
            neighbor_top,
            screen,
        })
    }
    fn paint(&self, draw: &mut Draw, h: &Home, tops: &mut Vec<f32>) {
        let layout = self.layout;
        let panel = layout.panel;
        let boundary = if layout.side() {
            panel.art_edge() - 20.
        } else {
            0.
        };
        tops.clear();
        home::draw_folder_background(draw, h, layout);
        for i in self.range.clone() {
            let base = layout.tile(i);
            let top = if base.r + layout.size * 0.25 < boundary
                || base.l - layout.size * 0.25 > panel.w
            {
                f32::INFINITY
            } else {
                home::draw_grid_tile(draw, h, layout, i, false)
            };
            tops.push(top);
        }
        draw.tree.nodes.clear();
        draw.tree.pages = None;
        home::draw_grid_header(draw, h, layout);
        home::draw_grid_dock(draw, h, layout);
    }
    fn build_grid_tree(
        &self,
        h: &Home,
        layers: &Layers,
        screen: ScreenId,
        caption: Vec<Node>,
    ) -> Tree {
        let layout = self.layout;
        let cols = layout.grid.columns as usize;
        let n =
            h.b.items_count()
                .saturating_sub(h.b.start())
                .min(layout.capacity());
        let mut tree = Tree {
            screen,
            pages: layers.grid_page.pages,
            modal: layout.folder,
            collection: Some((n.div_ceil(cols), cols)),
            ..Default::default()
        };
        if layout.side() {
            tree.nodes.extend_from_slice(&layers.side_hero.nodes);
        }
        let indices = self
            .active
            .into_iter()
            .chain(self.range.clone().filter(|i| Some(*i) != self.active));
        tree.nodes.extend(
            indices.filter_map(|i| home::grid_tile_node(h, layout, i, Some(i) == self.active)),
        );
        tree.nodes.extend_from_slice(&layers.grid_page.nodes);
        tree.nodes.extend(caption);
        tree.nodes.retain_mut(|node| {
            node.rect = node.rect.intersection(layout.panel.screen());
            node.rect.valid()
        });
        tree
    }
}
impl Renderer<'_> {
    fn grid_page_key(&self, page: &GridPage) -> GridPageKey {
        let RenderTarget {
            width: w,
            height: h,
            ..
        } = self.target;
        let add_target_key = self
            .h
            .b
            .tray_keys()
            .is_empty()
            .then(|| self.h.b.selected().map(|e| e.key.clone()))
            .flatten();
        window::GridPageKey {
            icon_pack: self.h.prefs.string("iconPack").into(),
            icon_shape: crate::launcher::pages::icon_shape(&self.h.prefs),
            width: w,
            height: h,
            signature: home::GridPageSignature::new(self.h, page.layout),
            wallpaper: self.h.wallpapers[0].clone(),
            add_target_key,
        }
    }

    fn reusable<K: PartialEq>(
        &self,
        env: &mut Env,
        layer: &CachedLayer<K>,
        key: &K,
    ) -> Result<bool> {
        Ok(layer.key.as_ref() == Some(key)
            && layer.images.iter().all(|img| self.images.resolved(img))
            && layer.node.has_display_list(env)?)
    }
    fn record_cached_layer<K: PartialEq>(
        &mut self,
        env: &mut Env,
        layer: &mut CachedLayer<K>,
        key: K,
        pos: [i32; 4],
        paint: impl FnOnce(&mut Draw, &Home),
    ) -> Result<bool> {
        let slot = self.target.slot;
        let epoch = self.images.display_epoch(slot);
        if layer.pos == pos
            && (!layer.missed_image || layer.record_epoch == epoch)
            && self.reusable(env, layer, &key)?
        {
            self.images.touch(slot, &layer.images);
            return Ok(false);
        }
        layer.key = None;
        let recording = self.record_node(env, &layer.node, pos, &mut layer.images, |draw, h| {
            paint(draw, h)
        })?;
        layer.pos = pos;
        layer.nodes = recording.tree.nodes;
        layer.pages = recording.tree.pages;
        layer.missed_image = recording.missed;
        layer.record_epoch = epoch;
        layer.key = (!recording.failed).then_some(key);
        Ok(true)
    }
    fn draw_page<'a>(
        &mut self,
        env: &mut Env<'a>,
        canvas: &Canvas<'a>,
        layers: &mut Layers,
        page: &GridPage,
    ) -> Result<()> {
        let RenderTarget { width, height, .. } = self.target;
        let layer = &mut layers.grid_page;
        let recorded = self.record_cached_layer(
            env,
            layer,
            self.grid_page_key(page),
            [0, 0, width, height],
            |draw, h| page.paint(draw, h, &mut layers.grid_tile_tops),
        )?;
        if !layers.grid_page_composited
            && (!recorded || (!layer.missed_image && layer.key.is_some()))
        {
            window::set_compositing_layer(env, &layer.node, true, None);
            layers.grid_page_composited = true;
        }
        canvas.draw_render_node(env, &layer.node)?;
        let layout = page.layout;
        if layout.side()
            && let Some(item) = self.h.b.highlighted()
        {
            let key = window::SideHeroKey {
                icon_pack: self.h.prefs.string("iconPack").into(),
                icon_shape: crate::launcher::pages::icon_shape(&self.h.prefs),
                width,
                height,
                theme: self.h.palette().id,
                item_key: item.key.clone(),
                hide_logo: item.hide_logo,
                b_version: self.h.b.version(),
            };
            let panel = layout.panel;
            let hero_w = ((panel.artwork_width() + 32.) * panel.scale)
                .ceil()
                .min(width as f32) as i32;
            self.record_cached_layer(
                env,
                &mut layers.side_hero,
                key,
                [0, 0, hero_w, height],
                |draw, h| home::draw_grid_side_hero(draw, h, layout),
            )?;
            canvas.draw_render_node(env, &layers.side_hero.node)?;
        } else {
            layers.side_hero.discard(env);
        }
        Ok(())
    }
    fn inactive_caption<'a>(
        &mut self,
        env: &mut Env<'a>,
        canvas: &Canvas<'a>,
        out: &mut Output,
        layout: Layout,
    ) -> Result<Vec<Node>> {
        out.layers.overlay = None;
        out.layers.overlay_images.clear();
        out.surface.hide_overlay(env);
        *out.focus = None;
        let layer = &mut out.layers.grid_caption;
        if self.h.focus.upper_status.is_some() {
            layer.discard(env);
            return Ok(Vec::new());
        }
        let RenderTarget {
            width: w,
            height: h,
            ..
        } = self.target;
        let palette = self.h.palette();
        let caption_key = window::CaptionKey {
            width: w,
            height: h,
            theme: palette.id,
            b_version: self.h.b.version(),
            b_cursor: self.h.b.cursor(),
            b_tab: self.h.b.tab().clone(),
            density: self.h.density,
            surface: self.h.b.surface(),
            upper_status: self.h.focus.upper_status,
        };
        let band = layout.caption_band();
        let scale = layout.panel.scale;
        let pos = [
            0,
            (band.t * scale).floor().max(0.) as i32,
            w,
            (band.b * scale).ceil().min(h as f32) as i32,
        ];
        self.record_cached_layer(env, layer, caption_key, pos, |draw, h| {
            home::draw_grid_caption(draw, h, layout, f32::INFINITY)
        })?;
        canvas.draw_render_node(env, &layer.node)?;
        Ok(layer.nodes.clone())
    }

    pub(super) fn move_focus(&mut self, env: &mut Env, out: &mut Output) -> Result<bool> {
        let layer = &out.layers.grid_page;
        if !out.surface.has_overlay()
            || out.layers.overlay.is_none()
            || layer.key.is_none()
            || layer.missed_image
        {
            return Ok(false);
        }
        let Some(page) = GridPage::prepare(self.h, self.target) else {
            return Ok(false);
        };
        let Some(state) =
            page.focus_overlay(self.h, &out.layers.grid_tile_tops, self.target.screen)
        else {
            return Ok(false);
        };
        if !self.reusable(env, layer, &self.grid_page_key(&page))? {
            return Ok(false);
        }
        let key = self.content_key();
        let changed = out.layers.grid_tree_key.as_ref() != Some(&key);
        let caption = self.show_overlay(env, out, state, changed)?;
        self.publish_tree(env, out, &page, key, caption)?;
        self.images.prepare(preload::Plan::new(self.h), &self.h.b);
        Ok(true)
    }
    pub(super) fn render_grid_stationary<'a>(
        &mut self,
        env: &mut Env<'a>,
        canvas: &Canvas<'a>,
        out: &mut Output,
        page: GridPage,
        key: ContentKey,
    ) -> Result<Option<u32>> {
        self.draw_page(env, canvas, out.layers, &page)?;
        let screen = self.target.screen;
        let changed = out.layers.grid_tree_key.as_ref() != Some(&key);
        let mut next = None;
        let caption = if let Some(state) = page.overlay(self.h, &out.layers.grid_tile_tops, screen)
        {
            out.layers.grid_caption.discard(env);
            if out.surface.has_overlay() {
                self.show_overlay(env, out, state, changed)?
            } else {
                out.layers.overlay = None;
                out.layers.overlay_images.clear();
                let result =
                    self.draw_active_tile(env, canvas, &state, out.previous_focus(screen), None);
                *out.focus = result.focus;
                next = result.next;
                result.caption
            }
        } else {
            self.inactive_caption(env, canvas, out, page.layout)?
        };
        self.publish_tree(env, out, &page, key, caption)?;
        Ok(next.into_iter().chain(preload::delay(self.h)).min())
    }
    fn publish_tree(
        &self,
        env: &mut Env,
        out: &mut Output,
        page: &GridPage,
        key: ContentKey,
        caption: Vec<Node>,
    ) -> Result<()> {
        if out.layers.grid_tree_key.as_ref() != Some(&key) {
            let tree = page.build_grid_tree(self.h, out.layers, self.target.screen, caption);
            // Notification can fail either before or after Surface installs the tree.
            out.layers.grid_tree_key = None;
            out.surface.update(env, tree, page.layout.panel.scale)?;
            out.layers.grid_tree_key = Some(key);
        }
        Ok(())
    }
}
