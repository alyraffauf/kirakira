//! Hardware drawing. A renderer borrows the drawing resources separately from
//! the display, so its RenderNodes stay attached even if JNI returns an error.
mod grid;
mod overlay;
use super::*;
use window::{ContentKey, Layers, Surface};

#[derive(Clone, Copy)]
struct RenderTarget {
    slot: usize,
    width: i32,
    height: i32,
    time: i64,
    screen: ScreenId,
}

struct Renderer<'a> {
    h: &'a mut Home,
    pens: &'a mut Pens,
    images: &'a mut Cache,
    target: RenderTarget,
}
struct Output<'a> {
    layers: &'a mut Layers,
    surface: &'a mut Surface,
    focus: &'a mut Option<FocusSlide>,
}
impl Output<'_> {
    fn previous_focus(&self, screen: ScreenId) -> Option<FocusSlide> {
        self.focus.filter(|_| self.surface.tree.screen == screen)
    }
}
impl Runtime {
    fn plain_library(&self, slot: usize, time: i64) -> bool {
        self.life.visible()
            && self.host.role == 0
            && self.session.companion.is_none()
            && !self.pages.open()
            && !self.forms.sheets.open()
            && self.session.games.transition.is_none()
            && !(slot == 0 && self.input.volume_until > time)
    }
    fn renderer(&mut self, slot: usize, time: i64) -> Option<(Renderer<'_>, &mut Display)> {
        let display = self.rig.displays.get_mut(slot)?.as_mut()?;
        let metrics = display.metrics;
        if metrics.width <= 0 || metrics.height <= 0 {
            return None;
        }
        let target = RenderTarget {
            slot,
            width: metrics.width,
            height: metrics.height,
            time,
            screen: screen_id(&self.h, &self.forms.sheets, &self.pages),
        };
        Some((
            Renderer {
                h: &mut self.h,
                pens: &mut self.rig.pens,
                images: &mut self.rig.images,
                target,
            },
            display,
        ))
    }
    pub(super) fn try_fast_grid_move(&mut self, env: &mut Env, slot: usize) -> Result<bool> {
        if !self.plain_library(slot, self.h.now) {
            return Ok(false);
        }
        let Some((mut renderer, d)) = self.renderer(slot, self.h.now) else {
            return Ok(false);
        };
        let Some(layers) = d.layers.as_mut() else {
            return Ok(false);
        };
        renderer.move_focus(
            env,
            &mut Output {
                layers,
                surface: &mut d.surface,
                focus: &mut d.focus,
            },
        )
    }
    pub(super) fn draw_layered<'a>(
        &mut self,
        env: &mut Env<'a>,
        slot: usize,
        canvas: &Canvas<'a>,
        time: i64,
    ) -> Result<bool> {
        if !self.plain_library(slot, time) {
            if let Some(d) = self.display_mut(slot)
                && d.layers.is_some()
            {
                d.discard_layers(env)
            }
            return Ok(false);
        }
        let touch = self.input.touch.down;
        let Some((mut renderer, d)) = self.renderer(slot, time) else {
            return Ok(false);
        };
        let layers = match &mut d.layers {
            Some(l) => l,
            None => d.layers.insert(Layers::new(env)?),
        };
        renderer.render_layers(
            env,
            canvas,
            &mut Output {
                layers,
                surface: &mut d.surface,
                focus: &mut d.focus,
            },
            touch,
        )?;
        Ok(true)
    }
}

impl Renderer<'_> {
    fn content_key(&self) -> ContentKey {
        let RenderTarget {
            slot,
            width: w,
            height: h,
            screen,
            ..
        } = self.target;
        let upper = slot != self.h.grid_slot();
        window::ContentKey {
            icon_pack: self.h.prefs.string("iconPack").into(),
            icon_shape: crate::launcher::pages::icon_shape(&self.h.prefs),
            width: w,
            height: h,
            upper,
            screen,
            theme: self.h.palette().id,
            wallpaper: self.h.wallpapers[usize::from(upper)].clone(),
            b_version: self.h.b.version(),
            b_cursor: self.h.b.cursor(),
            b_tab: self.h.b.tab().clone(),
            b_moving: self.h.b.moving(),
            density: self.h.density,
            dual: self.h.dual,
            swapped: self.h.swapped(),
            button_style: (
                crate::launcher::pages::style(self.h),
                self.h.prefs.flag("swapAB", false),
            ),
            surface: self.h.b.surface(),
            upper_status: self.h.focus.upper_status,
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
    fn render_layers<'a>(
        &mut self,
        env: &mut Env<'a>,
        canvas: &Canvas<'a>,
        out: &mut Output,
        touch: bool,
    ) -> Result<()> {
        let interactive = touch
            || self.h.dragging()
            || self.h.focus.pager.offset != 0.
            || self.h.focus.pager.crossed != 0
            || !self.h.focus.artwork.settled();
        let particles = self.background(env, canvas, interactive);
        let key = self.content_key();

        let next = if let Some(layout) = grid::GridPage::prepare(self.h, self.target) {
            out.layers.discard_content(env);
            self.render_grid_stationary(env, canvas, out, layout, key)?
        } else {
            out.surface.hide_overlay(env);
            out.layers.discard_grid(env);
            self.foreground(env, canvas, out, key, interactive)?
        };
        if let Some(ms) = particles.into_iter().chain(next).min() {
            out.surface.schedule(env, ms)?;
        }
        Ok(())
    }
    fn background<'a>(
        &mut self,
        env: &mut Env<'a>,
        canvas: &Canvas<'a>,
        interactive: bool,
    ) -> Option<u32> {
        let RenderTarget { slot, time, .. } = self.target;
        let panel = self.h.panels[slot];
        let mut frame = Frame::new(env, canvas, self.pens, self.images, None);
        let mut draw = Draw::new(&mut frame, panel, self.h.palette(), time, self.h.hw.motion);
        draw.language = crate::launcher::language::effective(&self.h.prefs);
        draw.icon_shape = crate::launcher::pages::icon_shape(&self.h.prefs);
        draw.icon_pack = self.h.prefs.string("iconPack").into();
        draw.local(0., 0., panel.scale);
        draw.background(self.h, slot != self.h.grid_slot());
        if home::seasonal_effects(self.h) && self.h.hw.motion {
            draw.particles(
                home::particles_area(self.h, slot),
                home::SEASONAL_PARTICLE_COUNT,
            );
        }
        draw.restore();
        let since = time.saturating_sub(self.h.focus.selected_at);
        draw.next_frame.map(|ms| {
            if ms > 0 && (since < 128 || interactive) {
                (128 - since).max(ms as i64) as u32
            } else {
                ms
            }
        })
    }

    // Moving content can only be reused once its focus and animations settle.
    fn foreground<'a>(
        &mut self,
        env: &mut Env<'a>,
        canvas: &Canvas<'a>,
        out: &mut Output,
        key: ContentKey,
        interactive: bool,
    ) -> Result<Option<u32>> {
        let RenderTarget {
            slot,
            width,
            height,
            screen,
            ..
        } = self.target;
        let upper = key.upper;
        let previous = out.previous_focus(screen);
        let layers = &mut *out.layers;
        if !interactive
            && layers.content_key.as_ref() == Some(&key)
            && layers.content.has_display_list(env)?
        {
            if upper && !layers.content_composited {
                window::set_compositing_layer(env, &layers.content, true, None);
                layers.content_composited = true;
            }
            self.images.touch(slot, &layers.content_images);
            canvas.draw_render_node(env, &layers.content)?;
            return Ok(if upper { None } else { preload::delay(self.h) });
        }
        layers.content_key = None;
        let Recording {
            mut tree,
            next,
            focus,
            failed,
            ..
        } = self.record_node(
            env,
            &layers.content,
            [0, 0, width, height],
            &mut layers.content_images,
            |draw, h| {
                draw.previous_focus = previous;
                home::library_foreground(draw, h, slot);
            },
        )?;
        tree.screen = screen;
        let settled =
            !interactive && !failed && next.is_none_or(|ms| ms > 0) && self.h.focus.jump.is_none();
        if (!upper || !settled) && layers.content_composited {
            window::set_compositing_layer(env, &layers.content, false, None);
            layers.content_composited = false;
        }
        canvas.draw_render_node(env, &layers.content)?;
        *out.focus = focus;
        out.surface.update(env, tree, self.h.panels[slot].scale)?;
        layers.content_key = settled.then_some(key);
        Ok(next)
    }
}

struct Recording {
    tree: Tree,
    next: Option<u32>,
    focus: Option<FocusSlide>,
    failed: bool,
    missed: bool,
}

impl Renderer<'_> {
    fn record_node(
        &mut self,
        env: &mut Env,
        node: &graphics::RenderNode,
        pos: [i32; 4],
        images: &mut Vec<Image>,
        paint: impl FnOnce(&mut Draw, &mut Home),
    ) -> Result<Recording> {
        let [left, top, right, bottom] = pos;
        node.set_position(env, left, top, right, bottom)?;
        images.clear();
        let rec = node.begin_recording(env)?;
        let result = (|| -> Result<Recording> {
            let canvas = env.cast_local::<Canvas>(rec)?;
            if top != 0 {
                canvas.translate(env, 0., -(top as f32))?;
            }
            let RenderTarget { slot, time, .. } = self.target;
            let panel = self.h.panels[slot];
            let mut frame = Frame::new(env, &canvas, self.pens, self.images, Some(images));
            let mut draw = Draw::new(&mut frame, panel, self.h.palette(), time, self.h.hw.motion);
            draw.language = crate::launcher::language::effective(&self.h.prefs);
            draw.icon_shape = crate::launcher::pages::icon_shape(&self.h.prefs);
            draw.icon_pack = self.h.prefs.string("iconPack").into();
            draw.local(0., 0., panel.scale);
            paint(&mut draw, self.h);
            draw.restore();
            Ok(Recording {
                tree: draw.tree,
                next: draw.next_frame,
                focus: draw.slide,
                failed: frame.failed,
                missed: frame.missed_image,
            })
        })();
        // A RenderNode cannot begin another recording until this one ends.
        finish_with(env, result, |env| node.end_recording(env))
    }
}
