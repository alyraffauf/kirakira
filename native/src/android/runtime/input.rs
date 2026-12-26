use crate::android::{runtime::Runtime, *};
use crate::launcher::companion::Overlay;
use crate::{
    input::{Axes, Key, Step},
    ui::*,
};
use jni::JValue::Int;

#[derive(Default)]
pub struct Pointer {
    pub(super) slot: usize,
    node_id: i32,
    hit: Hit,
    start: i64,
    x: f32,
    y: f32,
    last_x: f32,
    last_y: f32,
    time: i64,
    velocity: f32,
    horizontal: bool,
    vertical: bool,
    held: bool,
    pub(super) down: bool,
}
impl Pointer {
    fn row_delta(&mut self, y: f32, height: f32) -> isize {
        let delta = ((self.y - y) / height) as isize;
        self.y -= height * delta as f32;
        delta
    }

    fn drag_sheet(
        &mut self,
        s: &mut crate::launcher::panels::Sheet,
        panel: Panel,
        tree: &Tree,
        editing: bool,
        x: f32,
        y: f32,
    ) {
        use crate::launcher::panels::Body;
        match &mut s.body {
            Body::Viewer(v) if v.zoom > 1. => {
                let w = 0.5 * panel.w * (v.zoom - 1.);
                let h = 0.5 * panel.h * (v.zoom - 1.);
                v.x = (v.x + x - self.last_x).clamp(-w, w);
                v.y = (v.y + y - self.last_y).clamp(-h, h);
            }
            Body::Details { strip } if self.horizontal && matches!(self.hit, Hit::Gallery(_)) => {
                *strip = (*strip + self.last_x - x).max(0.);
            }
            Body::Details { .. } | Body::Article { .. } if self.vertical => {
                s.offset = (s.offset + self.last_y - y).max(0.)
            }
            _ if self.vertical => {
                let Some(list) = tree.nodes.iter().find(|n| n.hit == Hit::List) else {
                    return;
                };
                let count = match &s.body {
                    Body::Search(f) if !editing => f.visible(panel),
                    Body::Search(_) => 6,
                    _ => s.rows(panel).count,
                };
                let delta = self.row_delta(y, list.rect.h() / count as f32);
                s.pan_rows(self.hit, count, delta);
            }
            _ => {}
        }
    }
}

fn sample(env: &mut Env, event: &JObject, device: i32, historical: Option<i32>) -> Result<Axes> {
    let time = if let Some(i) = historical {
        call!(env, event, "getHistoricalEventTime", "(I)J", Int(i))?.j()?
    } else {
        call!(env, event, "getEventTime", "()J")?.j()?
    };
    let mut axis = |id| -> Result<f32> {
        if let Some(i) = historical {
            call!(
                env,
                event,
                "getHistoricalAxisValue",
                "(II)F",
                Int(id),
                Int(i)
            )?
            .f()
        } else {
            call!(env, event, "getAxisValue", "(I)F", Int(id))?.f()
        }
    };
    let z = axis(11)?;
    let rz = axis(14)?;
    Ok(Axes {
        hat: (axis(15)?, axis(16)?),
        left: (axis(0)?, axis(1)?),
        right: if z.abs() >= 0.05 || rz.abs() >= 0.05 {
            (z, rz)
        } else {
            (axis(12)?, axis(13)?)
        },
        triggers: (axis(17)?.max(axis(23)?), axis(18)?.max(axis(22)?)),
        device,
        time,
    })
}
impl Runtime {
    pub fn key(&mut self, env: &mut Env, event: &JObject) -> Result<bool> {
        let code = call!(env, event, "getKeyCode", "()I")?.i()?;
        if matches!(code, 24 | 25 | 164) {
            let down = call!(env, event, "getAction", "()I")?.i()? == 0;
            return self.volume_key(env, code, down);
        }
        let k = Key::from_code(code, self.h.prefs.flag("swapAB", false));
        if self.forms.editor.is_some() {
            let down = call!(env, event, "getAction", "()I")?.i()? == 0;
            if k == Key::Confirm && call!(env, event, "getRepeatCount", "()I")?.i()? > 0 {
                return Ok(true);
            }
            return self.editing_key(env, k, down);
        }
        if matches!(k, Key::Other(_)) {
            return Ok(false);
        }
        if call!(env, event, "getAction", "()I")?.i()? != 0 {
            return Ok(true);
        }
        let repeat = call!(env, event, "getRepeatCount", "()I")?.i()? > 0;
        let device = call!(env, event, "getDeviceId", "()I")?.i()?;
        let time = call!(env, event, "getEventTime", "()J")?.j()?;
        if self.input.pad.key(k, device, time, repeat) {
            self.dispatch_key(env, k, repeat)?;
        }
        Ok(true)
    }
    fn accepts_pointer(&self, slot: usize) -> bool {
        if self.forms.sheets.open() {
            slot == self.forms.sheets.slot(&self.h)
        } else {
            !self.pages.open() || slot == self.h.grid_slot()
        }
    }
    pub fn motion(&mut self, env: &mut Env, slot: usize, event: &JObject) -> Result<bool> {
        let source = call!(env, event, "getSource", "()I")?.i()?;
        let action = call!(env, event, "getActionMasked", "()I")?.i()?;
        if action == 8 {
            if !self.accepts_pointer(slot) {
                return Ok(true);
            }
            let v = call!(env, event, "getAxisValue", "(I)F", Int(9))?.f()?;
            if v != 0. {
                self.activate(
                    env,
                    slot,
                    Hit::List,
                    Gesture::Page(if v > 0. { -1 } else { 1 }),
                    false,
                )?;
            }
            return Ok(true);
        }
        if source & 0x01000010 != 0x01000010 && source & 0x401 != 0x401 {
            return Ok(false);
        }
        if action != 2 {
            self.input.pad.reset();
            return Ok(true);
        }
        let n = call!(env, event, "getHistorySize", "()I")?.i()?;
        let device = call!(env, event, "getDeviceId", "()I")?.i()?;
        let mut steps = vec![];
        for i in 0..=n {
            self.input.pad.axes(
                sample(env, event, device, (i < n).then_some(i))?,
                &mut steps,
            );
        }
        self.steps(env, steps)?;
        Ok(true)
    }
    fn steps(&mut self, env: &mut Env, steps: Vec<Step>) -> Result<()> {
        for step in steps {
            match step {
                Step::Key(k, repeat) => self.dispatch_key(env, k, repeat)?,
                Step::Jump(delta, _) => self.right_stick(env, delta)?,
            }
            self.input.pad.dispatched(step, now(env)?);
        }
        if let Some(at) = self.input.pad.next()
            && self.input.pad_due != Some(at)
        {
            let id = self.host.id;
            self.input.pad_due = Some(at);
            let ms = (at - now(env)?).max(1);
            self.host.main.delay(env, ms, move |env| {
                Runtime::with(env, id, (), |env, rt| {
                    if rt.input.pad_due != Some(at) {
                        return Ok(());
                    }
                    rt.input.pad_due = None;
                    let time = now(env)?;
                    // A controller removed while held may never send a release.
                    if rt.input.pad.next().is_some_and(|due| due <= time)
                        && let Some(ids) = maybe(env, hardware::input_device_ids)
                    {
                        rt.input.pad.retain_devices(&ids);
                    }
                    let mut out = vec![];
                    rt.input.pad.tick(time, &mut out);
                    rt.steps(env, out)
                })
            })?;
        }
        Ok(())
    }
}

impl Runtime {
    fn schedule_drag_hover(&self, env: &mut Env, due: i64) -> Result<()> {
        let (id, start) = (self.host.id, self.input.touch.start);
        let wait = (due - now(env)?).max(1);
        self.host.main.delay(env, wait, move |env| {
            Runtime::with(env, id, (), |env, rt| {
                if rt.input.touch.start != start || !rt.h.dragging() {
                    return Ok(());
                }
                rt.h.now = now(env)?;
                if let Some(next) = rt.h.drag_turn(due) {
                    rt.schedule_drag_hover(env, next)?;
                }
                rt.changed(env)
            })
        })
    }
    pub fn pointer(&mut self, env: &mut Env, slot: usize, event: &JObject) -> Result<bool> {
        let action = call!(env, event, "getActionMasked", "()I")?.i()?;
        let modal = self.forms.sheets.open();
        if !self.accepts_pointer(slot) {
            return Ok(true);
        }
        if action == 0 && self.input.touch.down {
            self.cancel_touch();
        }
        let Some(surface) = self
            .rig
            .displays
            .get(slot)
            .and_then(Option::as_ref)
            .map(|d| &d.surface)
        else {
            return Ok(false);
        };
        let time = call!(env, event, "getEventTime", "()J")?.j()?;
        let x = call!(env, event, "getX", "()F")?.f()? / surface.scale;
        let y = call!(env, event, "getY", "()F")?.f()? / surface.scale;
        if !x.is_finite() || !y.is_finite() {
            return Ok(false);
        }
        let screen = screen_id(&self.h, &self.forms.sheets, &self.pages);
        if surface.tree.screen != screen {
            self.cancel_touch();
            return Ok(true);
        }
        let (hit, node) = surface.tree.target(x, y);
        let library = self.host.role == 0 && !self.pages.open() && !modal;
        let grid = library && slot == self.h.grid_slot();
        let artwork = library && !grid && !self.h.b.moving();
        let panel = self.h.panels[slot];
        if let Some(c) = &mut self.session.companion {
            c.light.wake(time);
            if !modal
                && !c.blank
                && c.overlay == Overlay::Manual
                && matches!(action, 2 | 5 | 6)
                && call!(env, event, "getPointerCount", "()I")?.i()? >= 2
            {
                let px = call!(env, event, "getX", "(I)F", Int(1))?.f()? / surface.scale;
                let py = call!(env, event, "getY", "(I)F", Int(1))?.f()? / surface.scale;
                let span = (px - x).hypot(py - y);
                let m = &mut c.manual;
                if action == 2 && m.pinch > 1. && span > 1. {
                    m.zoom_at(m.zoom * span / m.pinch, (x + px) / 2., (y + py) / 2.);
                }
                m.pinch = if action == 6 { 0. } else { span };
                self.input.touch.held = true;
                self.redraw(env)?;
                return Ok(true);
            }
        }
        let slider = if action == 0 {
            hit
        } else {
            self.input.touch.hit
        };
        if matches!(slider, Hit::Slider(_)) && (action == 0 || self.input.touch.down) {
            if let Some(n) = surface.tree.nodes.iter().find(|n| n.hit == slider)
                && let Some(level) = n.slider()
            {
                let value = level.at((x - n.rect.l) / n.rect.w());
                self.input.touch = Pointer {
                    down: matches!(action, 0 | 2),
                    slot,
                    hit: slider,
                    ..Default::default()
                };
                if slider == Hit::Slider(1)
                    && let Some(c) = &mut self.session.companion
                {
                    c.light.dragging = self.input.touch.down;
                }
                if action != 3 {
                    self.activate(env, slot, slider, Gesture::Set(value), false)?;
                }
                if self.host.role == 1 && slider == Hit::Slider(1) && !self.input.touch.down {
                    self.commit_light(env)?;
                }
            }
            return Ok(true);
        }
        if action == 0 {
            let hold = node.is_some_and(|n| n.hold.is_some());
            self.input.touch = Pointer {
                slot,
                hit,
                node_id: node.map_or(0, |n| n.id),
                start: time,
                x,
                y,
                last_x: x,
                last_y: y,
                time,
                down: true,
                ..Default::default()
            };
            if library {
                self.h.focus.touch_at.get_or_insert(time);
            }
            self.h.focus.pressed = hit;
            self.sync_video(env);
            if hold && !(grid && self.h.b.moving()) {
                let id = self.host.id;
                let timeout = static_call!(
                    env,
                    "android/view/ViewConfiguration",
                    "getLongPressTimeout",
                    "()I"
                )?
                .i()?;
                self.host.main.delay(env, timeout as i64, move |env| {
                    Runtime::with(env, id, (), |env, rt| {
                        let t = &mut rt.input.touch;
                        if t.down
                            && t.slot == slot
                            && t.start == time
                            && !t.vertical
                            && !t.horizontal
                        {
                            if rt.rig.displays[slot].as_ref().is_none_or(|display| {
                                !display.surface.tree.accepts(
                                    t.node_id,
                                    &rt.h.b,
                                    screen_id(&rt.h, &rt.forms.sheets, &rt.pages),
                                )
                            }) {
                                rt.cancel_touch();
                                return rt.redraw(env);
                            }
                            t.held = true;
                            rt.h.focus.pressed = Hit::None;
                            rt.h.now = now(env)?;
                            rt.pulse(env, crate::audio::policy::Pulse::Hold);
                            if grid
                                && !rt.pages.open()
                                && !rt.forms.sheets.open()
                                && let Hit::Tile(index) = hit
                                && rt.h.begin_drag(index, x, y)
                            {
                                return rt.changed(env);
                            }
                            rt.activate(env, slot, hit, Gesture::Hold, false)?;
                        }
                        Ok(())
                    })
                })?;
            }
            self.redraw(env)?;
            return Ok(true);
        }
        if !self.input.touch.down || self.input.touch.slot != slot {
            return Ok(true);
        }
        if self.h.dragging() {
            self.h.now = time;
            if !grid || matches!(action, 3 | 5) {
                self.cancel_touch();
            } else if action == 1 {
                self.input.touch = Pointer::default();
                let route = self.h.end_drag(x, y);
                return self.route(env, route).map(|()| true);
            } else if action == 2
                && let Some(due) = self.h.drag_to(x, y)
            {
                self.schedule_drag_hover(env, due)?;
            }
            self.changed(env)?;
            return Ok(true);
        }
        let grid = grid && self.input.touch.hit != Hit::Shade;
        let t = &mut self.input.touch;
        let (dx, dy) = (x - t.x, y - t.y);
        if action == 2 && !t.held {
            let drag = dx.abs().max(dy.abs()) >= 18.;
            if drag && !t.vertical && !t.horizontal {
                t.horizontal = dx.abs() > dy.abs();
                t.vertical = !t.horizontal;
                self.h.focus.pressed = Hit::None;
                if t.horizontal && grid && self.h.b.pages() > 1 {
                    self.h.focus.pager.grab(self.h.page_width());
                }
            }
            if t.horizontal && grid && self.h.b.pages() > 1 {
                self.h.focus.pager.drag(self.h.page_width(), x - t.last_x);
            }
            if t.horizontal && artwork && self.h.b.highlighted_row().0.len() > 1 {
                self.h.focus.artwork.drag(panel.w, x - t.last_x);
            }
            if !modal && let Some(c) = &mut self.session.companion {
                if c.overlay == Overlay::Drawer && t.horizontal && c.drawer_pages(&self.h) > 1 {
                    c.drawer.swipe.drag(panel.w, x - t.last_x);
                } else if !c.blank
                    && t.vertical
                    && matches!(c.overlay, Overlay::Playing | Overlay::Drawer)
                {
                    c.drawer
                        .slide(c.overlay == Overlay::Drawer, t.y, dy, panel.h);
                } else if c.overlay == Overlay::Manual
                    && t.hit == Hit::Manual
                    && c.manual.zoom > 1.05
                {
                    c.manual.pan.0 += x - t.last_x;
                    c.manual.pan.1 += y - t.last_y;
                    c.manual.bound();
                } else if c.overlay == Overlay::Info && t.vertical {
                    c.info_scroll = (c.info_scroll + t.last_y - y).clamp(0., c.info_max);
                }
            }
            let mut preview_changed = false;
            if let Some(s) = self.forms.sheets.current_mut() {
                use crate::launcher::panels::Body;
                t.drag_sheet(s, panel, &surface.tree, self.forms.editor.is_some(), x, y);
                preview_changed = t.vertical
                    && matches!(s.body, Body::Sessions | Body::Activity | Body::Search(_));
            } else if t.vertical
                && self.pages.open()
                && matches!(
                    t.hit,
                    Hit::List | Hit::Settings(_) | Hit::Choice(..) | Hit::Cycle(..)
                )
            {
                let rows = self.pages.rows(&self.h);
                let before = self.pages.index();
                self.pages.pan_rows(rows.count, t.row_delta(y, rows.height));
                preview_changed = self.pages.index() != before;
            }
            if time > t.time {
                let step = if t.vertical {
                    y - t.last_y
                } else {
                    x - t.last_x
                };
                t.velocity = 1000. * step / (time - t.time) as f32;
            }
            t.last_x = x;
            t.last_y = y;
            t.time = time;
            if preview_changed {
                self.redraw(env)?;
            } else {
                surface.invalidate(env)?;
            }
        } else if matches!(action, 1 | 3 | 5) {
            let cancel = action != 1;
            let t = std::mem::take(&mut self.input.touch);
            self.h.focus.pressed = Hit::None;
            self.h.now = time;
            let velocity = (!cancel).then_some(if time - t.time > 100 { 0. } else { t.velocity });
            if t.horizontal && grid && self.h.b.pages() > 1 {
                self.h.swipe(velocity.unwrap_or(0.), cancel);
            } else if t.horizontal && artwork {
                self.h.finish_artwork(panel.w, velocity);
            } else if !modal
                && let Some(c) = &mut self.session.companion
                && ((t.horizontal && c.overlay == Overlay::Drawer) || c.drawer.pull != 0.)
            {
                if t.horizontal {
                    c.drawer
                        .finish_swipe(crate::launcher::interaction::SwipeRelease {
                            width: panel.w,
                            count: c.drawer_pages(&self.h),
                            velocity,
                            now_ms: self.h.now,
                            motion: self.h.hw.motion,
                        });
                } else if let Some(open) = c.drawer.finish_pull(panel.h, velocity) {
                    use crate::launcher::companion::{APPS, CLOSE};
                    let hit = Hit::Companion(if open { APPS } else { CLOSE });
                    return self.companion_hit(env, hit, Gesture::Tap).map(|()| true);
                }
            } else if !cancel
                && !t.held
                && (t.horizontal
                    || t.vertical
                    || surface.tree.accepts(t.node_id, &self.h.b, screen))
            {
                if modal && (t.horizontal || t.vertical) {
                    if let Some(crate::launcher::panels::Sheet {
                        body: crate::launcher::panels::Body::Viewer(v),
                        ..
                    }) = self.forms.sheets.current_mut()
                        && v.zoom <= 1.
                        && t.horizontal
                        && dx.abs() > 70.
                    {
                        v.step(if dx < 0. { 1 } else { -1 });
                    }
                } else if !modal
                    && let Some(c) = &mut self.session.companion
                    && c.overlay == Overlay::Manual
                    && t.hit == Hit::Manual
                {
                    if t.horizontal || t.vertical {
                        let step = c.manual.swipe(dx, dy, t.velocity, 16.);
                        if step != 0 {
                            c.step(&mut self.h, step);
                        }
                    } else if time - c.manual.last_tap < 320 {
                        let next = if c.manual.zoom > 1.05 { 1. } else { 2. };
                        c.manual.zoom_at(next, x, y);
                        c.manual.last_tap = 0;
                    } else {
                        c.manual.last_tap = time;
                    }
                } else if t.vertical && grid {
                    let route = self.h.pull_grid(dy);
                    return self.route(env, route).map(|()| true);
                } else if !t.horizontal && !t.vertical && hit == t.hit && hit != Hit::None {
                    self.activate(env, slot, hit, Gesture::Tap, false)?;
                }
            }
            self.changed(env)?;
        }
        Ok(true)
    }
}
