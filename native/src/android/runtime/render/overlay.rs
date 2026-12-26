use super::*;
use window::OverlayState;

pub(super) struct ActiveTile {
    pub(super) focus: Option<FocusSlide>,
    pub(super) next: Option<u32>,
    pub(super) caption: Vec<Node>,
}

impl Runtime {
    pub(in crate::android::runtime) fn draw_overlay<'a>(
        &mut self,
        env: &mut Env<'a>,
        slot: usize,
        canvas: JObject<'a>,
        time: i64,
    ) -> Result<()> {
        let Some(d) = self.visible_display(slot) else {
            return Ok(());
        };
        d.surface.ensure_overlay_layout(env)?;
        let Some((ox, oy)) = d.surface.overlay_origin() else {
            return Ok(());
        };
        let Some((mut renderer, d)) = self.renderer(slot, time) else {
            return Ok(());
        };
        let Some(layers) = d.layers.as_mut() else {
            return Ok(());
        };
        let out = Output {
            layers,
            surface: &mut d.surface,
            focus: &mut d.focus,
        };
        let Some(state) = &out.layers.overlay else {
            return Ok(());
        };
        renderer.h.now = time;
        renderer
            .images
            .begin_overlay(slot, &out.layers.overlay_images);
        let canvas = env.cast_local::<Canvas>(canvas)?;
        canvas.translate(env, -(ox as f32), -(oy as f32))?;
        let previous = out.previous_focus(state.screen);
        let mut used = Vec::new();
        let result = renderer.draw_active_tile(env, &canvas, state, previous, Some(&mut used));
        *out.focus = result.focus;
        out.layers.overlay_images = used;
        if result.next == Some(0) {
            out.surface.invalidate_overlay(env)?;
        }
        Ok(())
    }
}
impl Renderer<'_> {
    pub(super) fn draw_active_tile<'a>(
        &mut self,
        env: &mut Env<'a>,
        canvas: &Canvas<'a>,
        state: &OverlayState,
        previous: Option<FocusSlide>,
        used: Option<&mut Vec<Image>>,
    ) -> ActiveTile {
        let OverlayState {
            layout,
            active,
            neighbor_top,
            ..
        } = *state;
        let panel = layout.panel;
        let time = self.target.time;
        let motion = self.h.hw.motion;
        let mut frame = Frame::new(env, canvas, self.pens, self.images, used);
        let mut draw = Draw::new(&mut frame, panel, self.h.palette(), time, motion);
        draw.previous_focus = previous;
        draw.local(0., 0., panel.scale);
        let top = home::draw_grid_tile(&mut draw, self.h, layout, active, true);
        // Keep the source artwork above the sliding focus backing until it settles.
        if motion
            && let Some(slide) = draw.slide
            && let Some(Hit::Tile(prev)) = slide.source()
            && prev != active
            && !slide.settled_on(Hit::Tile(active), time)
            && grid::page_range(self.h, layout).contains(&prev)
        {
            home::draw_grid_tile(&mut draw, self.h, layout, prev, false);
        }
        draw.restore();
        let mut result = ActiveTile {
            focus: draw.slide,
            next: draw.next_frame,
            caption: Vec::new(),
        };
        let row_top = top.min(neighbor_top);
        if self.h.focus.status.is_none() && row_top.is_finite() {
            let mut draw = Draw::new(&mut frame, panel, self.h.palette(), time, motion);
            draw.local(0., 0., panel.scale);
            home::draw_grid_caption(&mut draw, self.h, layout, row_top);
            draw.restore();
            result.caption = draw.tree.nodes;
        }
        result
    }
    pub(super) fn show_overlay(
        &mut self,
        env: &mut Env,
        out: &mut Output,
        state: OverlayState,
        changed: bool,
    ) -> Result<Vec<Node>> {
        let previous = out.previous_focus(state.screen);
        let (bounds, row_top) = self.compute_overlay_bounds(env, &state, previous);
        let layout = state.layout;
        out.layers.overlay = Some(state);
        out.surface.show_overlay(env, bounds)?;
        if !changed {
            return Ok(Vec::new());
        }
        let mut frame = Frame::measure_only(env, self.pens, self.images);
        let mut draw = Draw::new(
            &mut frame,
            layout.panel,
            self.h.palette(),
            self.target.time,
            self.h.hw.motion,
        );
        draw.local(0., 0., layout.panel.scale);
        home::draw_grid_caption(&mut draw, self.h, layout, row_top);
        draw.restore();
        Ok(draw.tree.nodes)
    }
    fn compute_overlay_bounds(
        &mut self,
        env: &mut Env,
        state: &OverlayState,
        previous_focus: Option<FocusSlide>,
    ) -> ([i32; 4], f32) {
        let OverlayState {
            layout,
            active: i,
            neighbor_top,
            ..
        } = *state;
        let RenderTarget {
            width: w,
            height: h,
            time,
            ..
        } = self.target;
        let panel = layout.panel;
        let motion = self.h.hw.motion;
        let scale = panel.scale;
        let (_, peak_slot) = home::grid_tile_slot(self.h, layout, i, true, 1.);
        let pad = (peak_slot.w().max(peak_slot.h()) * 0.24).max(36.);
        // Measure at rest so the favorite hit target matches the settled caption.
        let mut frame = Frame::measure_only(env, self.pens, self.images);
        let mut draw = Draw::new(&mut frame, panel, self.h.palette(), time, false);
        draw.local(0., 0., scale);
        let top = home::draw_grid_tile(&mut draw, self.h, layout, i, true);
        draw.restore();
        let row_top_est = neighbor_top.min(if top.is_finite() { top } else { peak_slot.t });
        let cap = home::active_caption_bounds(&mut draw, self.h, layout, i, row_top_est);
        let active_rect = Rect::new(
            (peak_slot.l - pad).min(cap.l),
            (peak_slot.t - pad).min(cap.t),
            (peak_slot.r + pad).max(cap.r),
            (peak_slot.b + pad).max(cap.b),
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
}
