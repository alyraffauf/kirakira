//! Hardware-accelerated display drawing, RenderNode layer caching, and
//! tight grid-overlay updates for the Android runtime.
use super::*;

fn record_node<'a, T>(
    env: &mut Env<'a>,
    node: &graphics::RenderNode,
    draw: impl FnOnce(&mut Env<'a>, &Canvas<'a>) -> Result<T>,
) -> Result<T> {
    let rec = node.begin_recording(env)?;
    let result = env
        .cast_local::<Canvas>(rec)
        .and_then(|canvas| draw(env, &canvas));
    finish_with(env, result, |env| node.end_recording(env))
}

impl Runtime {
    fn is_interactive(&self) -> bool {
        self.touch.down
            || self.h.dragging()
            || self.h.focus.pager.offset != 0.
            || self.h.focus.pager.crossed != 0
            || !self.h.focus.artwork.settled()
    }

    pub(super) fn try_fast_grid_move(&mut self, env: &mut Env, slot: usize) -> Result<bool> {
        let time = self.h.now;
        if !self.visible
            || self.role != 0
            || self.companion.is_some()
            || self.pages.open()
            || self.sheets.open()
            || self.games.transition.is_some()
            || (slot == 0 && self.volume_until > time)
            || !self.displays[slot]
                .as_ref()
                .is_some_and(|d| d.surface.has_overlay())
        {
            return Ok(false);
        }
        let Some((w, h)) = self.displays[slot]
            .as_ref()
            .map(|d| (d.metrics.width, d.metrics.height))
            .filter(|&(w, h)| w > 0 && h > 0)
        else {
            return Ok(false);
        };
        let has_ready_page = self.displays[slot]
            .as_ref()
            .and_then(|d| d.layers.as_ref())
            .is_some_and(|l| {
                l.overlay.is_some() && l.grid_page.key.is_some() && !l.grid_page.missed_image
            });
        if !has_ready_page {
            return Ok(false);
        }
        let motion = self.h.hw.motion;
        let Some(layout) = home::prepare_stationary_grid(&mut self.h, slot, time, motion) else {
            return Ok(false);
        };
        if layout.side() || !self.h.grid_focus() {
            return Ok(false);
        }
        let start = self.h.b.page_index() * layout.capacity();
        let end = self.h.b.items_count().min(start + layout.capacity());
        if !(start..end).contains(&self.h.b.cursor()) {
            return Ok(false);
        }
        let active_idx = self.h.b.cursor();
        let page_key = self.grid_page_key(w, h, layout, start, end, Some(active_idx));
        let page_matches = {
            let Some(layers) = self.displays[slot].as_ref().and_then(|d| d.layers.as_ref()) else {
                return Ok(false);
            };
            layers.grid_page.key.as_ref() == Some(&page_key)
                && layers
                    .grid_page
                    .images
                    .iter()
                    .all(|img| self.images.resolved(img))
                && layers.grid_page.node.has_display_list(env)?
        };
        if !page_matches {
            return Ok(false);
        }
        let panel = self.h.panels[slot];
        let palette = self.h.palette();
        let scale = panel.scale;
        let screen = screen_id(&self.h, &self.sheets, &self.pages);
        let cols = layout.grid.columns as usize;
        let neighbor_top = {
            let tops = &self.displays[slot]
                .as_ref()
                .unwrap()
                .layers
                .as_ref()
                .unwrap()
                .grid_tile_tops;
            let mut top_min = f32::INFINITY;
            for i in start..end {
                if i != active_idx
                    && i / cols == active_idx / cols
                    && let Some(&top) = tops.get(i - start)
                    && top.is_finite()
                {
                    top_min = top_min.min(top + Panel::CAPTION_TIP);
                }
            }
            top_min
        };
        let previous_focus = self.displays[slot]
            .as_ref()
            .filter(|display| display.surface.tree.screen == screen)
            .and_then(|display| display.focus);
        let (overlay_bounds, row_top_est) = self.compute_overlay_bounds(
            env,
            panel,
            w,
            h,
            layout,
            active_idx,
            neighbor_top,
            previous_focus,
            time,
            motion,
        );
        let content_key = self.content_key(slot, w, h, screen);
        let need_tree = self.displays[slot]
            .as_ref()
            .and_then(|d| d.layers.as_ref())
            .is_none_or(|l| l.grid_tree_key.as_ref() != Some(&content_key));
        let mut new_tree = None;
        if need_tree {
            let caption_nodes = {
                let mut frame = Frame {
                    env,
                    canvas: None,
                    pens: &mut self.pens.shapes,
                    text: Some(&mut self.pens.text),
                    images: &mut self.images,
                    failed: false,
                    used_images: None,
                    missed_image: false,
                };
                let mut draw = Draw::new(&mut frame, panel, palette, time, motion);
                draw.local(0., 0., scale);
                home::draw_grid_caption(&mut draw, &self.h, layout, row_top_est);
                draw.restore();
                draw.tree.nodes
            };
            let n = self
                .h
                .b
                .items_count()
                .saturating_sub(self.h.b.start())
                .min(layout.capacity());
            let pages = self.displays[slot]
                .as_ref()
                .and_then(|d| d.layers.as_ref())
                .and_then(|l| l.grid_page.pages);
            let mut tree = Tree {
                screen,
                pages,
                modal: layout.folder,
                collection: Some((n.div_ceil(cols), cols)),
                ..Default::default()
            };
            let screen_rect = panel.screen();
            if let Some(mut node) = home::grid_tile_node(&self.h, layout, active_idx, true) {
                node.rect = node.rect.intersection(screen_rect);
                if node.rect.valid() {
                    tree.nodes.push(node);
                }
            }
            for i in start..end {
                if i == active_idx {
                    continue;
                }
                if let Some(mut node) = home::grid_tile_node(&self.h, layout, i, false) {
                    node.rect = node.rect.intersection(screen_rect);
                    if node.rect.valid() {
                        tree.nodes.push(node);
                    }
                }
            }
            if let Some(layers) = self.displays[slot].as_ref().and_then(|d| d.layers.as_ref()) {
                for node in &layers.grid_page.nodes {
                    let mut node = node.clone();
                    node.rect = node.rect.intersection(screen_rect);
                    if node.rect.valid() {
                        tree.nodes.push(node);
                    }
                }
            }
            for mut node in caption_nodes {
                node.rect = node.rect.intersection(screen_rect);
                if node.rect.valid() {
                    tree.nodes.push(node);
                }
            }
            new_tree = Some(tree);
        }
        if let Some(display) = self.display_mut(slot) {
            if let Some(layers) = display.layers.as_mut() {
                layers.overlay = Some(window::OverlayState {
                    layout,
                    active: active_idx,
                    neighbor_top,
                    screen,
                });
                if new_tree.is_some() {
                    layers.grid_tree_key = Some(content_key);
                }
            }
            display.surface.show_overlay(env, overlay_bounds)?;
            if let Some(tree) = new_tree {
                display.surface.update(env, tree, scale)?;
            }
        }
        let plan = preload::Plan::new(&self.h);
        self.images.prepare(plan, &self.h.b);
        Ok(true)
    }

    fn grid_page_key(
        &self,
        w: i32,
        h: i32,
        layout: Layout,
        start: usize,
        end: usize,
        active_idx: Option<usize>,
    ) -> window::GridPageKey {
        let cols = layout.grid.columns as usize;
        let highlighted = self.h.b.highlighted();
        let has_y_cue = highlighted.is_some_and(|item| !item.is_setup())
            && self.h.focus.status.is_none()
            && self.h.focus.dock.is_none()
            && self.h.focus.tool.is_none();
        let has_x_cue =
            has_y_cue && highlighted.is_some_and(|item| !item.folder() && item.setting().is_none());
        let add_target_key = self
            .h
            .b
            .tray_keys()
            .is_empty()
            .then(|| self.h.b.selected().map(|e| e.key.clone()))
            .flatten();
        let non_active_pressed = match self.h.focus.pressed {
            Hit::Tile(i) if Some(i) == active_idx => Hit::None,
            other => other,
        };
        let mut row_tops_bits = [0u32; 4];
        for (r, slot_bits) in row_tops_bits
            .iter_mut()
            .enumerate()
            .take(layout.grid.rows.min(4) as usize)
        {
            let idx = start + r * cols;
            if idx < end {
                *slot_bits = layout.center(idx).1.to_bits();
            }
        }
        window::GridPageKey {
            width: w,
            height: h,
            theme: self.h.palette().id,
            wallpaper: self.h.wallpapers[0].clone(),
            b_version: self.h.b.version(),
            page_index: self.h.b.page_index(),
            b_tab: self.h.b.tab().clone(),
            b_tray: self.h.b.tray_index(),
            density: self.h.density,
            dual: self.h.dual,
            swapped: self.h.swapped(),
            button_style: (
                crate::launcher::pages::style(&self.h),
                self.h.prefs.flag("swapAB", false),
            ),
            focus_tool: self.h.focus.tool,
            focus_dock: self.h.focus.dock,
            focus_status: self.h.focus.status,
            focus_pressed: non_active_pressed,
            has_x_cue,
            has_y_cue,
            grid_focus: self.h.grid_focus(),
            add_target_key,
            hw: self.h.hw.clone(),
            suspended: self.h.running.suspended.clone(),
            row_tops_bits,
        }
    }

    #[allow(clippy::too_many_arguments)]
    fn compute_overlay_bounds(
        &mut self,
        env: &mut Env,
        panel: Panel,
        w: i32,
        h: i32,
        layout: Layout,
        i: usize,
        neighbor_top: f32,
        previous_focus: Option<FocusSlide>,
        time: i64,
        motion: bool,
    ) -> ([i32; 4], f32) {
        let scale = panel.scale;
        let palette = self.h.palette();
        let (base, peak_slot) = home::grid_tile_slot(&self.h, layout, i, true, 1.);
        let pad = (peak_slot.w().max(peak_slot.h()) * 0.24).max(36.);
        let mut active_rect = Rect::new(
            peak_slot.l - pad,
            peak_slot.t - pad,
            peak_slot.r + pad,
            peak_slot.b + pad,
        );
        // Compute the settled (motion=false, t=1.0) fitted active frame top so
        // overlay bounds and Hit::Favorite match the final caption position.
        let fitted_top = {
            let mut frame = Frame {
                env,
                canvas: None,
                pens: &mut self.pens.shapes,
                text: Some(&mut self.pens.text),
                images: &mut self.images,
                failed: false,
                used_images: None,
                missed_image: false,
            };
            let mut draw = Draw::new(&mut frame, panel, palette, time, false);
            draw.local(0., 0., scale);
            let top = home::draw_grid_tile(&mut draw, &self.h, layout, i, true);
            draw.restore();
            top
        };
        let active_top = if fitted_top.is_finite() {
            fitted_top
        } else {
            peak_slot.t
        };
        let row_top_est = active_top.min(neighbor_top);
        let mut cap_layout = layout;
        cap_layout.caption_above(row_top_est, base);
        let cap_y = cap_layout.caption_y;
        let cap_r = panel.caption_radius();
        let cap_top = cap_y - cap_r - 32.;
        let cap_bottom = cap_y + cap_r + Panel::CAPTION_TIP + 36.;
        let area = crate::ui::Controls::caption_area(layout);
        let cap_half = if let Some(item) = self.h.b.selected() {
            let icon = if !item.folder() && !item.is_setup() {
                50.
            } else {
                0.
            };
            let size = panel.pick(38., 35.);
            let max = (area.w() - 102. - icon).clamp(1., 810.);
            let mut frame = Frame {
                env,
                canvas: None,
                pens: &mut self.pens.shapes,
                text: Some(&mut self.pens.text),
                images: &mut self.images,
                failed: false,
                used_images: None,
                missed_image: false,
            };
            let width = frame.measure(&item.title, size, Weight::Bold).min(max);
            ((width + icon) * 0.5 + 31.).max(cap_r)
        } else {
            cap_r
        };
        let anchor = if layout.header_caption {
            area.x()
        } else {
            layout.center(i).0
        };
        let cap_x = anchor
            .max(area.l + 20. + cap_half)
            .min(area.r - cap_half - 20.);
        let cap_rect = Rect::new(
            cap_x - cap_half - 32.,
            cap_top,
            cap_x + cap_half + 32.,
            cap_bottom,
        );
        active_rect = Rect::new(
            active_rect.l.min(cap_rect.l),
            active_rect.t.min(cap_rect.t),
            active_rect.r.max(cap_rect.r),
            active_rect.b.max(cap_rect.b),
        );
        let to_px = |r: Rect| {
            [
                (r.l * scale).floor().max(0.) as i32,
                (r.t * scale).floor().max(0.) as i32,
                (r.r * scale).ceil().min(w as f32) as i32,
                (r.b * scale).ceil().min(h as f32) as i32,
            ]
        };
        let slide_animating = motion
            && (FocusSlide::progress(time, self.h.focus.selected_at) < 1.
                || previous_focus.is_some_and(|prev| !prev.settled_on(Hit::Tile(i), time)));
        let bounds = if slide_animating && let Some(prev) = previous_focus {
            let p = prev.shown();
            let o = prev.origin();
            let union = Rect::new(
                active_rect.l.min(p.l.min(o.l) - pad),
                active_rect.t.min(p.t.min(o.t) - pad),
                active_rect.r.max(p.r.max(o.r) + pad),
                active_rect.b.max(p.b.max(o.b) + pad),
            );
            to_px(union)
        } else {
            to_px(active_rect)
        };
        (bounds, row_top_est)
    }

    fn content_key(&self, slot: usize, w: i32, h: i32, screen: ScreenId) -> window::ContentKey {
        let upper = slot != self.h.grid_slot();
        window::ContentKey {
            width: w,
            height: h,
            upper,
            screen,
            theme: self.h.palette().id,
            wallpaper: self.h.wallpapers[usize::from(upper)].clone(),
            b_version: self.h.b.version(),
            b_cursor: self.h.b.cursor(),
            b_tab: self.h.b.tab().clone(),
            b_tray: self.h.b.tray_index(),
            b_moving: self.h.b.moving(),
            density: self.h.density,
            dual: self.h.dual,
            swapped: self.h.swapped(),
            button_style: (
                crate::launcher::pages::style(&self.h),
                self.h.prefs.flag("swapAB", false),
            ),
            focus_tool: self.h.focus.tool,
            focus_dock: self.h.focus.dock,
            focus_status: self.h.focus.status,
            focus_pressed: self.h.focus.pressed,
            has_jump: self.h.focus.jump.is_some(),
            hw: self.h.hw.clone(),
            running_title: self.h.running.title.clone(),
            suspended: self.h.running.suspended.clone(),
            progress: self.h.progress.clone(),
            reading: self.h.reading,
            image_epoch: self.images.display_epoch(slot),
        }
    }

    pub(super) fn draw_layered<'a>(
        &mut self,
        env: &mut Env<'a>,
        slot: usize,
        canvas: &Canvas<'a>,
        w: i32,
        h: i32,
        time: i64,
    ) -> Result<bool> {
        let plain_library = self.role == 0
            && self.companion.is_none()
            && !self.pages.open()
            && !self.sheets.open()
            && self.games.transition.is_none()
            && !(slot == 0 && self.volume_until > time);
        if !plain_library {
            if let Some(display) = self.display_mut(slot)
                && display.layers.is_some()
            {
                display.discard_layers(env);
            }
            return Ok(false);
        }
        let mut layers = match self.display_mut(slot).and_then(|d| d.layers.take()) {
            Some(layers) => layers,
            None => window::Layers::new(env)?,
        };
        let result = self.render_layers(env, slot, canvas, w, h, time, &mut layers);
        if let Some(display) = self.display_mut(slot) {
            display.layers = Some(layers);
        }
        result.map(|()| true)
    }

    #[allow(clippy::too_many_arguments)]
    fn render_layers<'a>(
        &mut self,
        env: &mut Env<'a>,
        slot: usize,
        canvas: &Canvas<'a>,
        w: i32,
        h: i32,
        time: i64,
        layers: &mut window::Layers,
    ) -> Result<()> {
        let panel = self.h.panels[slot];
        let palette = self.h.palette();
        let motion = self.h.hw.motion;
        let upper = slot != self.h.grid_slot();
        let screen = screen_id(&self.h, &self.sheets, &self.pages);
        let interactive = self.is_interactive();

        let mut next_frame: Option<u32> = None;

        // Layer 1: Backdrop + wallpaper and seasonal ambient particles, always
        // painted behind foreground artwork, tiles, header, and dock.
        {
            let area = home::particles_area(&self.h, slot);
            let mut frame = Frame {
                env,
                canvas: Some(canvas),
                pens: &mut self.pens.shapes,
                text: Some(&mut self.pens.text),
                images: &mut self.images,
                failed: false,
                used_images: None,
                missed_image: false,
            };
            let mut draw = Draw::new(&mut frame, panel, palette, time, motion);
            draw.local(0., 0., panel.scale);
            draw.background(&self.h, upper);
            if home::seasonal_effects(&self.h) && motion {
                draw.particles(area, 18);
            }
            draw.restore();
            let mut particle_next = draw.next_frame;
            let since_move = time.saturating_sub(self.h.focus.selected_at);
            if let Some(ms) = particle_next
                && ms > 0
                && (since_move < 128 || interactive)
            {
                let remaining = (128 - since_move).max(ms as i64);
                particle_next = Some(remaining as u32);
            }
            if let Some(ms) = particle_next {
                next_frame = Some(next_frame.map_or(ms, |t| t.min(ms)));
            }
        }

        // Layer 2: Cached foreground RenderNodes painted over backdrop & particles.
        let content_key = self.content_key(slot, w, h, screen);
        if let Some(layout) = home::prepare_stationary_grid(&mut self.h, slot, time, motion) {
            layers.discard_content(env);
            let grid_next = self.render_grid_stationary(
                env,
                slot,
                canvas,
                w,
                h,
                time,
                screen,
                layout,
                content_key,
                layers,
            )?;
            if let Some(ms) = grid_next {
                next_frame = Some(next_frame.map_or(ms, |t| t.min(ms)));
            }
        } else {
            if let Some(display) = self.display_mut(slot) {
                display.surface.hide_overlay(env);
            }
            layers.discard_grid(env);
            if !interactive
                && layers.content_key.as_ref() == Some(&content_key)
                && layers.content.has_display_list(env)?
            {
                if upper && !layers.content_composited {
                    window::set_compositing_layer(env, &layers.content, true, None);
                    layers.content_composited = true;
                }
                self.images.touch(slot, &layers.content_images);
                canvas.draw_render_node(env, &layers.content)?;
                if slot == self.h.grid_slot()
                    && let Some(delay) = preload::delay(&self.h)
                {
                    next_frame = Some(next_frame.map_or(delay, |t| t.min(delay)));
                }
            } else {
                layers.content_key = None;
                layers.content.set_position(env, 0, 0, w, h)?;
                layers.content_images.clear();
                let previous_focus = self.displays[slot]
                    .as_ref()
                    .filter(|display| display.surface.tree.screen == screen)
                    .and_then(|display| display.focus);
                let (mut tree, content_next, focus, failed) =
                    record_node(env, &layers.content, |env, rec_canvas| {
                        let mut frame = Frame {
                            env,
                            canvas: Some(rec_canvas),
                            pens: &mut self.pens.shapes,
                            text: Some(&mut self.pens.text),
                            images: &mut self.images,
                            failed: false,
                            used_images: Some(&mut layers.content_images),
                            missed_image: false,
                        };
                        let mut draw = Draw::new(&mut frame, panel, palette, time, motion);
                        draw.previous_focus = previous_focus;
                        draw.local(0., 0., panel.scale);
                        home::library_foreground(&mut draw, &mut self.h, slot);
                        draw.restore();
                        Ok((draw.tree, draw.next_frame, draw.slide, frame.failed))
                    })?;
                let settled = !interactive
                    && !failed
                    && content_next.is_none_or(|ms| ms > 0)
                    && self.h.focus.jump.is_none();
                if (!upper || !settled) && layers.content_composited {
                    window::set_compositing_layer(env, &layers.content, false, None);
                    layers.content_composited = false;
                }
                canvas.draw_render_node(env, &layers.content)?;
                tree.screen = screen;
                if let Some(ms) = content_next {
                    next_frame = Some(next_frame.map_or(ms, |t| t.min(ms)));
                }
                layers.content_key = settled.then_some(content_key);
                if let Some(display) = self.display_mut(slot) {
                    display.focus = focus;
                    display.surface.update(env, tree, panel.scale)?;
                }
            }
        }

        if let Some(ms) = next_frame
            && self.visible
            && let Some(display) = self.display_mut(slot)
        {
            display.surface.schedule(env, ms)?;
        }
        Ok(())
    }

    pub fn draw_overlay<'a>(
        &mut self,
        env: &mut Env<'a>,
        slot: usize,
        canvas: JObject<'a>,
        time: i64,
    ) -> Result<()> {
        if !self.visible {
            return Ok(());
        }
        if let Some(display) = self.displays[slot].as_ref() {
            display.surface.ensure_overlay_layout(env)?;
        }
        let Some((ox, oy)) = self.displays[slot]
            .as_ref()
            .and_then(|d| d.surface.overlay_origin())
        else {
            return Ok(());
        };
        let Some((layout, active_idx, neighbor_top, screen)) = self.displays[slot]
            .as_ref()
            .and_then(|d| d.layers.as_ref())
            .and_then(|l| l.overlay.as_ref())
            .map(|o| (o.layout, o.active, o.neighbor_top, o.screen))
        else {
            return Ok(());
        };
        let panel = self.h.panels[slot];
        let palette = self.h.palette();
        let motion = self.h.hw.motion;
        self.h.now = time;
        if let Some(layers) = self.displays[slot].as_ref().and_then(|d| d.layers.as_ref()) {
            self.images.begin_overlay(slot, &layers.overlay_images);
        } else {
            self.images.begin_overlay(slot, &[]);
        }
        let canvas = env.cast_local::<Canvas>(canvas)?;
        canvas.translate(env, -(ox as f32), -(oy as f32))?;
        let previous_focus = self.displays[slot]
            .as_ref()
            .filter(|display| display.surface.tree.screen == screen)
            .and_then(|display| display.focus);
        let mut used = Vec::new();
        let (active_top, slide, active_next) = {
            let mut frame = Frame {
                env,
                canvas: Some(&canvas),
                pens: &mut self.pens.shapes,
                text: Some(&mut self.pens.text),
                images: &mut self.images,
                failed: false,
                used_images: Some(&mut used),
                missed_image: false,
            };
            let mut draw = Draw::new(&mut frame, panel, palette, time, motion);
            draw.previous_focus = previous_focus;
            draw.local(0., 0., panel.scale);
            let top = home::draw_grid_tile(&mut draw, &self.h, layout, active_idx, true);
            // Keep the previous tile's artwork visible above the sliding focus
            // backing across every animation frame until the slide settles.
            if motion
                && let Some(slide) = draw.slide
                && let Some(Hit::Tile(prev_idx)) = slide.source()
                && prev_idx != active_idx
                && !slide.settled_on(Hit::Tile(active_idx), time)
            {
                let start = self.h.b.page_index() * layout.capacity();
                let end = self.h.b.items_count().min(start + layout.capacity());
                if (start..end).contains(&prev_idx) {
                    let _ = home::draw_grid_tile(&mut draw, &self.h, layout, prev_idx, false);
                }
            }
            draw.restore();
            (top, draw.slide, draw.next_frame)
        };
        let row_top = active_top.min(neighbor_top);
        if self.h.focus.status.is_none() && row_top.is_finite() {
            let mut frame = Frame {
                env,
                canvas: Some(&canvas),
                pens: &mut self.pens.shapes,
                text: Some(&mut self.pens.text),
                images: &mut self.images,
                failed: false,
                used_images: Some(&mut used),
                missed_image: false,
            };
            let mut draw = Draw::new(&mut frame, panel, palette, time, motion);
            draw.local(0., 0., panel.scale);
            home::draw_grid_caption(&mut draw, &self.h, layout, row_top);
            draw.restore();
        }
        if let Some(display) = self.display_mut(slot) {
            display.focus = slide;
            if let Some(layers) = display.layers.as_mut() {
                layers.overlay_images = used;
            }
            if active_next == Some(0) {
                display.surface.invalidate_overlay(env)?;
            }
        }
        Ok(())
    }

    #[allow(clippy::too_many_arguments)]
    fn render_grid_stationary<'a>(
        &mut self,
        env: &mut Env<'a>,
        slot: usize,
        canvas: &Canvas<'a>,
        w: i32,
        h: i32,
        time: i64,
        screen: ScreenId,
        layout: Layout,
        content_key: window::ContentKey,
        layers: &mut window::Layers,
    ) -> Result<Option<u32>> {
        let panel = self.h.panels[slot];
        let palette = self.h.palette();
        let motion = self.h.hw.motion;
        let scale = panel.scale;
        let image_epoch = self.images.display_epoch(slot);
        let mut next_frame: Option<u32> = None;

        let start = self.h.b.page_index() * layout.capacity();
        let end = self.h.b.items_count().min(start + layout.capacity());
        let cols = layout.grid.columns as usize;
        let boundary = if layout.side() {
            panel.art_edge() - 20.
        } else {
            0.
        };
        let active_idx = (self.h.grid_focus() && (start..end).contains(&self.h.b.cursor()))
            .then_some(self.h.b.cursor());
        let use_overlay = active_idx.is_some()
            && self.displays[slot]
                .as_ref()
                .is_some_and(|d| d.surface.has_overlay());

        // 1. Single compositing layer for the static page (all unfocused tiles +
        // header + dock, keyed without b_cursor). Drawn over backdrop + particles
        // so seasonal effects always stay behind tiles and chrome.
        let page_key = self.grid_page_key(w, h, layout, start, end, active_idx);
        let page_valid = layers.grid_page.key.as_ref() == Some(&page_key)
            && (!layers.grid_page.missed_image || layers.grid_page.record_epoch == image_epoch)
            && layers
                .grid_page
                .images
                .iter()
                .all(|img| self.images.resolved(img))
            && layers.grid_page.node.has_display_list(env)?;
        if page_valid {
            if !layers.grid_page_composited {
                window::set_compositing_layer(env, &layers.grid_page.node, true, None);
                layers.grid_page_composited = true;
            }
            self.images.touch(slot, &layers.grid_page.images);
        } else {
            layers.grid_page.key = None;
            layers.grid_page.node.set_position(env, 0, 0, w, h)?;
            layers.grid_page.images.clear();
            layers.grid_tile_tops.clear();
            let (chrome_nodes, pages, missed, failed) =
                record_node(env, &layers.grid_page.node, |env, rec_canvas| {
                    let mut frame = Frame {
                        env,
                        canvas: Some(rec_canvas),
                        pens: &mut self.pens.shapes,
                        text: Some(&mut self.pens.text),
                        images: &mut self.images,
                        failed: false,
                        used_images: Some(&mut layers.grid_page.images),
                        missed_image: false,
                    };
                    let mut draw = Draw::new(&mut frame, panel, palette, time, motion);
                    draw.local(0., 0., scale);
                    home::draw_folder_background(&mut draw, &self.h, layout);
                    for i in start..end {
                        let base = layout.tile(i);
                        if base.r + layout.size * 0.25 < boundary
                            || base.l - layout.size * 0.25 > panel.w
                        {
                            layers.grid_tile_tops.push(f32::INFINITY);
                            continue;
                        }
                        let top = home::draw_grid_tile(&mut draw, &self.h, layout, i, false);
                        layers.grid_tile_tops.push(top);
                    }
                    draw.tree.nodes.clear();
                    draw.tree.pages = None;
                    home::draw_grid_header(&mut draw, &self.h, layout);
                    home::draw_grid_dock(&mut draw, &self.h, layout);
                    draw.restore();
                    Ok((
                        draw.tree.nodes,
                        draw.tree.pages,
                        frame.missed_image,
                        frame.failed,
                    ))
                })?;
            if !missed && !failed && !layers.grid_page_composited {
                window::set_compositing_layer(env, &layers.grid_page.node, true, None);
                layers.grid_page_composited = true;
            }
            layers.grid_page.nodes = chrome_nodes;
            layers.grid_page.pages = pages;
            layers.grid_page.missed_image = missed;
            layers.grid_page.record_epoch = image_epoch;
            layers.grid_page.key = (!failed).then_some(page_key);
        }
        canvas.draw_render_node(env, &layers.grid_page.node)?;

        // 2. Side hero (single-screen wide layout with art only), drawn over the left edge.
        if layout.side()
            && let Some(item) = self.h.b.highlighted()
        {
            let hero_key = window::SideHeroKey {
                width: w,
                height: h,
                theme: palette.id,
                item_key: item.key.clone(),
                hide_logo: item.hide_logo,
                b_version: self.h.b.version(),
            };
            let hero_valid = layers.side_hero.key.as_ref() == Some(&hero_key)
                && (!layers.side_hero.missed_image || layers.side_hero.record_epoch == image_epoch)
                && layers
                    .side_hero
                    .images
                    .iter()
                    .all(|img| self.images.resolved(img))
                && layers.side_hero.node.has_display_list(env)?;
            if hero_valid {
                self.images.touch(slot, &layers.side_hero.images);
            } else {
                layers.side_hero.key = None;
                let hero_w = ((panel.artwork_width() + 32.) * scale).ceil().min(w as f32) as i32;
                layers.side_hero.node.set_position(env, 0, 0, hero_w, h)?;
                layers.side_hero.images.clear();
                let (nodes, missed, failed) =
                    record_node(env, &layers.side_hero.node, |env, rec_canvas| {
                        let mut frame = Frame {
                            env,
                            canvas: Some(rec_canvas),
                            pens: &mut self.pens.shapes,
                            text: Some(&mut self.pens.text),
                            images: &mut self.images,
                            failed: false,
                            used_images: Some(&mut layers.side_hero.images),
                            missed_image: false,
                        };
                        let mut draw = Draw::new(&mut frame, panel, palette, time, motion);
                        draw.local(0., 0., scale);
                        home::draw_grid_side_hero(&mut draw, &self.h, layout);
                        draw.restore();
                        Ok((draw.tree.nodes, frame.missed_image, frame.failed))
                    })?;
                layers.side_hero.nodes = nodes;
                layers.side_hero.missed_image = missed;
                layers.side_hero.record_epoch = image_epoch;
                layers.side_hero.key = (!failed).then_some(hero_key);
            }
            canvas.draw_render_node(env, &layers.side_hero.node)?;
        } else {
            layers.side_hero.discard(env);
        }

        let mut neighbor_top = f32::INFINITY;
        for i in start..end {
            if Some(i) != active_idx
                && i / cols == self.h.b.cursor() / cols
                && let Some(&top) = layers.grid_tile_tops.get(i - start)
                && top.is_finite()
            {
                neighbor_top = neighbor_top.min(top + Panel::CAPTION_TIP);
            }
        }

        // 3. Active tile + caption: delegate to the tight Overlay View when a grid
        // tile is focused and the overlay attached; otherwise paint inline.
        let mut caption_nodes_for_tree = Vec::new();
        if let Some(i) = active_idx {
            layers.grid_caption.discard(env);
            let previous_focus = self.displays[slot]
                .as_ref()
                .filter(|display| display.surface.tree.screen == screen)
                .and_then(|display| display.focus);
            if use_overlay {
                let (overlay_bounds, row_top_est) = self.compute_overlay_bounds(
                    env,
                    panel,
                    w,
                    h,
                    layout,
                    i,
                    neighbor_top,
                    previous_focus,
                    time,
                    motion,
                );
                layers.overlay = Some(window::OverlayState {
                    layout,
                    active: i,
                    neighbor_top,
                    screen,
                });
                if let Some(display) = self.display_mut(slot) {
                    display.surface.show_overlay(env, overlay_bounds)?;
                }
                if layers.grid_tree_key.as_ref() != Some(&content_key) {
                    let mut frame = Frame {
                        env,
                        canvas: None,
                        pens: &mut self.pens.shapes,
                        text: Some(&mut self.pens.text),
                        images: &mut self.images,
                        failed: false,
                        used_images: None,
                        missed_image: false,
                    };
                    let mut draw = Draw::new(&mut frame, panel, palette, time, motion);
                    draw.local(0., 0., scale);
                    home::draw_grid_caption(&mut draw, &self.h, layout, row_top_est);
                    draw.restore();
                    caption_nodes_for_tree = draw.tree.nodes;
                }
            } else {
                layers.overlay = None;
                layers.overlay_images.clear();
                let (active_top, slide, active_next) = {
                    let mut frame = Frame {
                        env,
                        canvas: Some(canvas),
                        pens: &mut self.pens.shapes,
                        text: Some(&mut self.pens.text),
                        images: &mut self.images,
                        failed: false,
                        used_images: None,
                        missed_image: false,
                    };
                    let mut draw = Draw::new(&mut frame, panel, palette, time, motion);
                    draw.previous_focus = previous_focus;
                    draw.local(0., 0., scale);
                    let top = home::draw_grid_tile(&mut draw, &self.h, layout, i, true);
                    if motion
                        && let Some(slide) = draw.slide
                        && let Some(Hit::Tile(prev_idx)) = slide.source()
                        && prev_idx != i
                        && !slide.settled_on(Hit::Tile(i), time)
                        && (start..end).contains(&prev_idx)
                    {
                        let _ = home::draw_grid_tile(&mut draw, &self.h, layout, prev_idx, false);
                    }
                    draw.restore();
                    (top, draw.slide, draw.next_frame)
                };
                let row_top = active_top.min(neighbor_top);
                if self.h.focus.status.is_none() && row_top.is_finite() {
                    let mut frame = Frame {
                        env,
                        canvas: Some(canvas),
                        pens: &mut self.pens.shapes,
                        text: Some(&mut self.pens.text),
                        images: &mut self.images,
                        failed: false,
                        used_images: None,
                        missed_image: false,
                    };
                    let mut draw = Draw::new(&mut frame, panel, palette, time, motion);
                    draw.local(0., 0., scale);
                    home::draw_grid_caption(&mut draw, &self.h, layout, row_top);
                    draw.restore();
                    caption_nodes_for_tree = draw.tree.nodes;
                }
                if let Some(display) = self.display_mut(slot) {
                    display.focus = slide;
                }
                if let Some(ms) = active_next {
                    next_frame = Some(next_frame.map_or(ms, |t| t.min(ms)));
                }
            }
        } else {
            layers.overlay = None;
            layers.overlay_images.clear();
            if let Some(display) = self.display_mut(slot) {
                display.surface.hide_overlay(env);
                display.focus = None;
            }
            let show_caption = self.h.focus.status.is_none();
            if show_caption {
                let cap_y = layout.caption_y;
                let caption_key = window::CaptionKey {
                    width: w,
                    height: h,
                    theme: palette.id,
                    b_version: self.h.b.version(),
                    b_cursor: self.h.b.cursor(),
                    b_tab: self.h.b.tab().clone(),
                    b_tray: self.h.b.tray_index(),
                    density: self.h.density,
                    focus_tool: self.h.focus.tool,
                    focus_dock: self.h.focus.dock,
                    focus_status: self.h.focus.status,
                    grid_focus: false,
                };
                let cap_top_px = ((cap_y - panel.caption_radius() - 32.) * scale)
                    .floor()
                    .max(0.) as i32;
                let cap_bottom_px = ((cap_y + panel.caption_radius() + Panel::CAPTION_TIP + 36.)
                    * scale)
                    .ceil()
                    .min(h as f32) as i32;
                let cap_pos = [0, cap_top_px, w, cap_bottom_px];
                let cap_valid = layers.grid_caption.key.as_ref() == Some(&caption_key)
                    && layers.grid_caption.pos == cap_pos
                    && (!layers.grid_caption.missed_image
                        || layers.grid_caption.record_epoch == image_epoch)
                    && layers
                        .grid_caption
                        .images
                        .iter()
                        .all(|img| self.images.resolved(img))
                    && layers.grid_caption.node.has_display_list(env)?;
                if cap_valid {
                    self.images.touch(slot, &layers.grid_caption.images);
                } else {
                    layers.grid_caption.key = None;
                    layers
                        .grid_caption
                        .node
                        .set_position(env, 0, cap_top_px, w, cap_bottom_px)?;
                    layers.grid_caption.pos = cap_pos;
                    layers.grid_caption.images.clear();
                    let (nodes, missed, failed) =
                        record_node(env, &layers.grid_caption.node, |env, rec_canvas| {
                            rec_canvas.translate(env, 0., -(cap_top_px as f32))?;
                            let mut frame = Frame {
                                env,
                                canvas: Some(rec_canvas),
                                pens: &mut self.pens.shapes,
                                text: Some(&mut self.pens.text),
                                images: &mut self.images,
                                failed: false,
                                used_images: Some(&mut layers.grid_caption.images),
                                missed_image: false,
                            };
                            let mut draw = Draw::new(&mut frame, panel, palette, time, motion);
                            draw.local(0., 0., scale);
                            home::draw_grid_caption(&mut draw, &self.h, layout, f32::INFINITY);
                            draw.restore();
                            Ok((draw.tree.nodes, frame.missed_image, frame.failed))
                        })?;
                    layers.grid_caption.nodes = nodes;
                    layers.grid_caption.missed_image = missed;
                    layers.grid_caption.record_epoch = image_epoch;
                    layers.grid_caption.key = (!failed).then_some(caption_key);
                }
                canvas.draw_render_node(env, &layers.grid_caption.node)?;
                caption_nodes_for_tree = layers.grid_caption.nodes.clone();
            } else {
                layers.grid_caption.discard(env);
            }
        }

        if let Some(delay) = preload::delay(&self.h) {
            next_frame = Some(next_frame.map_or(delay, |t| t.min(delay)));
        }

        // 4. Publish accessibility tree only when logical state changes.
        if layers.grid_tree_key.as_ref() != Some(&content_key) {
            let n = self
                .h
                .b
                .items_count()
                .saturating_sub(self.h.b.start())
                .min(layout.capacity());
            let mut tree = Tree {
                screen,
                pages: layers.grid_page.pages,
                modal: layout.folder,
                collection: Some((n.div_ceil(cols), cols)),
                ..Default::default()
            };
            let screen_rect = panel.screen();
            let push_nodes = |target: &mut Vec<Node>, src: &[Node]| {
                for node in src {
                    let mut node = node.clone();
                    node.rect = node.rect.intersection(screen_rect);
                    if node.rect.valid() {
                        target.push(node);
                    }
                }
            };
            if layout.side() {
                push_nodes(&mut tree.nodes, &layers.side_hero.nodes);
            }
            if let Some(i) = active_idx
                && let Some(mut node) = home::grid_tile_node(&self.h, layout, i, true)
            {
                node.rect = node.rect.intersection(screen_rect);
                if node.rect.valid() {
                    tree.nodes.push(node);
                }
            }
            for i in start..end {
                if Some(i) == active_idx {
                    continue;
                }
                if let Some(mut node) = home::grid_tile_node(&self.h, layout, i, false) {
                    node.rect = node.rect.intersection(screen_rect);
                    if node.rect.valid() {
                        tree.nodes.push(node);
                    }
                }
            }
            push_nodes(&mut tree.nodes, &layers.grid_page.nodes);
            push_nodes(&mut tree.nodes, &caption_nodes_for_tree);
            layers.grid_tree_key = Some(content_key);
            if let Some(display) = self.display_mut(slot) {
                display.surface.update(env, tree, scale)?;
            }
        }
        Ok(next_frame)
    }
}
