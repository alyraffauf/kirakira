use crate::android::{runtime::Runtime, *};
use crate::launcher::companion::Overlay;
use crate::{
    input::{Axes, Key, Step},
    ui::*,
};
use jni::JValue::Int;

const KEY_DOWN: i32 = 0;
const AXIS_X: i32 = 0;
const AXIS_Y: i32 = 1;
const AXIS_VSCROLL: i32 = 9;
const AXIS_Z: i32 = 11;
const AXIS_RX: i32 = 12;
const AXIS_RY: i32 = 13;
const AXIS_RZ: i32 = 14;
const AXIS_HAT_X: i32 = 15;
const AXIS_HAT_Y: i32 = 16;
const AXIS_LTRIGGER: i32 = 17;
const AXIS_RTRIGGER: i32 = 18;
const AXIS_GAS: i32 = 22;
const AXIS_BRAKE: i32 = 23;
const ACTION_DOWN: i32 = 0;
const ACTION_UP: i32 = 1;
const ACTION_MOVE: i32 = 2;
const ACTION_CANCEL: i32 = 3;
const ACTION_POINTER_DOWN: i32 = 5;
const ACTION_POINTER_UP: i32 = 6;
const ACTION_SCROLL: i32 = 8;
const SOURCE_JOYSTICK: i32 = 0x01000010;
const SOURCE_GAMEPAD: i32 = 0x401;
const KEYCODE_VOLUME_UP: i32 = 24;
const KEYCODE_VOLUME_DOWN: i32 = 25;
const KEYCODE_VOLUME_MUTE: i32 = 164;

#[derive(Default, Clone, Copy, PartialEq, Eq)]
enum DragState {
    #[default]
    Pending,
    Horizontal,
    Vertical,
    Held,
}

#[derive(Clone, Copy)]
struct TouchEvent {
    slot: usize,
    action: i32,
    time: i64,
    x: f32,
    y: f32,
    hit: Hit,
    grid: bool,
    library: bool,
}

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
    drag: DragState,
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
            Body::Details { strip }
                if self.drag == DragState::Horizontal && matches!(self.hit, Hit::Gallery(_)) =>
            {
                *strip = (*strip + self.last_x - x).max(0.);
            }
            Body::Details { .. } | Body::Article { .. } if self.drag == DragState::Vertical => {
                s.offset = (s.offset + self.last_y - y).max(0.)
            }
            _ if self.drag == DragState::Vertical => {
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

fn touch_position(env: &mut Env, event: &JObject, scale: f32) -> Result<Option<(i64, f32, f32)>> {
    let time = call!(env, event, "getEventTime", "()J")?.j()?;
    let x = call!(env, event, "getX", "()F")?.f()? / scale;
    let y = call!(env, event, "getY", "()F")?.f()? / scale;
    if !x.is_finite() || !y.is_finite() {
        return Ok(None);
    }
    Ok(Some((time, x, y)))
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
    let z = axis(AXIS_Z)?;
    let rz = axis(AXIS_RZ)?;
    Ok(Axes {
        hat: (axis(AXIS_HAT_X)?, axis(AXIS_HAT_Y)?),
        left: (axis(AXIS_X)?, axis(AXIS_Y)?),
        right: if z.abs() >= 0.05 || rz.abs() >= 0.05 {
            (z, rz)
        } else {
            (axis(AXIS_RX)?, axis(AXIS_RY)?)
        },
        triggers: (
            axis(AXIS_LTRIGGER)?.max(axis(AXIS_BRAKE)?),
            axis(AXIS_RTRIGGER)?.max(axis(AXIS_GAS)?),
        ),
        device,
        time,
    })
}
impl Runtime {
    pub fn key(&mut self, env: &mut Env, event: &JObject) -> Result<bool> {
        let code = call!(env, event, "getKeyCode", "()I")?.i()?;
        let volume = match code {
            KEYCODE_VOLUME_UP => Some(hardware::Volume::Up),
            KEYCODE_VOLUME_DOWN => Some(hardware::Volume::Down),
            KEYCODE_VOLUME_MUTE => Some(hardware::Volume::ToggleMute),
            _ => None,
        };
        if let Some(level) = volume {
            let down = call!(env, event, "getAction", "()I")?.i()? == KEY_DOWN;
            return self.volume_key(env, level, down);
        }
        let k = Key::from_code(code, self.h.prefs.flag("swapAB", false));
        if self.forms.editor.is_some() {
            let down = call!(env, event, "getAction", "()I")?.i()? == KEY_DOWN;
            if k == Key::Confirm && call!(env, event, "getRepeatCount", "()I")?.i()? > 0 {
                return Ok(true);
            }
            return self.editing_key(env, k, down);
        }
        if matches!(k, Key::Other(_)) {
            return Ok(false);
        }
        if call!(env, event, "getAction", "()I")?.i()? != KEY_DOWN {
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
        if action == ACTION_SCROLL {
            if !self.accepts_pointer(slot) {
                return Ok(true);
            }
            let v = call!(env, event, "getAxisValue", "(I)F", Int(AXIS_VSCROLL))?.f()?;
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
        if source & SOURCE_JOYSTICK != SOURCE_JOYSTICK && source & SOURCE_GAMEPAD != SOURCE_GAMEPAD
        {
            return Ok(false);
        }
        if action != ACTION_MOVE {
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
        if !self.accepts_pointer(slot) {
            return Ok(true);
        }
        if action == ACTION_DOWN && self.input.touch.down {
            self.cancel_touch();
        }
        let Some(Some(display)) = self.rig.displays.get(slot) else {
            return Ok(false);
        };
        let surface = &display.surface;
        let Some((time, x, y)) = touch_position(env, event, surface.scale)? else {
            return Ok(false);
        };
        let screen = screen_id(&self.h, &self.forms.sheets, &self.pages);
        if surface.tree.screen != screen {
            self.cancel_touch();
            return Ok(true);
        }
        let (hit, node) = surface.tree.target(x, y);
        let library = self.host.role == 0 && !self.pages.open() && !self.forms.sheets.open();
        let grid = library && slot == self.h.grid_slot();

        let e = TouchEvent {
            slot,
            action,
            time,
            x,
            y,
            hit,
            grid,
            library,
        };
        let scale = surface.scale;
        let node_id = node.map_or(0, |n| n.id);
        let hold = node.is_some_and(|n| n.hold.is_some());
        if self.pointer_pinch(env, event, e, scale)? || self.pointer_slider(env, e)? {
            return Ok(true);
        }
        match action {
            ACTION_DOWN => self.pointer_down(env, e, node_id, hold),
            _ if !self.input.touch.down || self.input.touch.slot != slot => Ok(true),
            _ if self.h.dragging() => self.pointer_drag(env, e),
            ACTION_MOVE if self.input.touch.drag != DragState::Held => self.pointer_move(env, e),
            ACTION_UP | ACTION_CANCEL | ACTION_POINTER_DOWN => self.pointer_up(env, e),
            _ => Ok(true),
        }
    }
    fn pointer_pinch(
        &mut self,
        env: &mut Env,
        event: &JObject,
        e: TouchEvent,
        scale: f32,
    ) -> Result<bool> {
        let TouchEvent {
            action, x, y, time, ..
        } = e;
        let modal = self.forms.sheets.open();
        if let Some(c) = &mut self.session.companion {
            c.light.wake(time);
            if !modal
                && !c.blank
                && c.overlay == Overlay::Manual
                && matches!(
                    action,
                    ACTION_MOVE | ACTION_POINTER_DOWN | ACTION_POINTER_UP
                )
                && call!(env, event, "getPointerCount", "()I")?.i()? >= 2
            {
                let px = call!(env, event, "getX", "(I)F", Int(1))?.f()? / scale;
                let py = call!(env, event, "getY", "(I)F", Int(1))?.f()? / scale;
                let span = (px - x).hypot(py - y);
                let m = &mut c.manual;
                if action == ACTION_MOVE && m.pinch > 1. && span > 1. {
                    m.zoom_at(m.zoom * span / m.pinch, (x + px) / 2., (y + py) / 2.);
                }
                m.pinch = if action == ACTION_POINTER_UP {
                    0.
                } else {
                    span
                };
                self.input.touch.drag = DragState::Held;
                self.redraw(env)?;
                return Ok(true);
            }
        }

        Ok(false)
    }
    fn pointer_slider(&mut self, env: &mut Env, e: TouchEvent) -> Result<bool> {
        let TouchEvent {
            action,
            slot,
            x,
            hit,
            ..
        } = e;
        let Some(display) = &self.rig.displays[slot] else {
            return Ok(false);
        };
        let slider = if action == ACTION_DOWN {
            hit
        } else {
            self.input.touch.hit
        };
        if matches!(slider, Hit::Slider(_)) && (action == ACTION_DOWN || self.input.touch.down) {
            if let Some(n) = display.surface.tree.nodes.iter().find(|n| n.hit == slider)
                && let Some(level) = n.slider()
            {
                let value = level.at((x - n.rect.l) / n.rect.w());
                self.input.touch = Pointer {
                    down: matches!(action, ACTION_DOWN | ACTION_MOVE),
                    slot,
                    hit: slider,
                    ..Default::default()
                };
                if slider == Hit::Slider(1)
                    && let Some(c) = &mut self.session.companion
                {
                    c.light.dragging = self.input.touch.down;
                }
                if action != ACTION_CANCEL {
                    self.activate(env, slot, slider, Gesture::Set(value), false)?;
                }
                if self.host.role == 1 && slider == Hit::Slider(1) && !self.input.touch.down {
                    self.commit_light(env)?;
                }
            }
            return Ok(true);
        }

        Ok(false)
    }
    fn pointer_down(
        &mut self,
        env: &mut Env,
        e: TouchEvent,
        node_id: i32,
        hold: bool,
    ) -> Result<bool> {
        let TouchEvent {
            slot,
            x,
            y,
            time,
            hit,
            library,
            grid,
            ..
        } = e;
        self.input.touch = Pointer {
            slot,
            hit,
            node_id,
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

            self.host
                .main
                .delay(env, self.h.hw.long_press_ms, move |env| {
                    Runtime::with(env, id, (), |env, rt| {
                        let t = &mut rt.input.touch;
                        if t.down
                            && t.slot == slot
                            && t.start == time
                            && t.drag == DragState::Pending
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
                            t.drag = DragState::Held;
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
        Ok(true)
    }
    fn pointer_drag(&mut self, env: &mut Env, e: TouchEvent) -> Result<bool> {
        let TouchEvent {
            action,
            x,
            y,
            time,
            grid,
            ..
        } = e;
        self.h.now = time;
        if !grid || matches!(action, ACTION_CANCEL | ACTION_POINTER_DOWN) {
            self.cancel_touch();
        } else if action == ACTION_UP {
            self.input.touch = Pointer::default();
            let route = self.h.end_drag(x, y);
            return self.route(env, route).map(|()| true);
        } else if action == ACTION_MOVE
            && let Some(due) = self.h.drag_to(x, y)
        {
            self.schedule_drag_hover(env, due)?;
        }
        self.changed(env)?;
        Ok(true)
    }
    fn pointer_move(&mut self, env: &mut Env, e: TouchEvent) -> Result<bool> {
        let TouchEvent {
            slot,
            x,
            y,
            time,
            grid,
            library,
            ..
        } = e;
        let Some(display) = &self.rig.displays[slot] else {
            return Ok(false);
        };
        let surface = &display.surface;
        let modal = self.forms.sheets.open();
        let artwork = library && !grid && !self.h.b.moving();
        let panel = self.h.panels[slot];
        let grid = grid && self.input.touch.hit != Hit::Shade;
        let t = &mut self.input.touch;
        let (dx, dy) = (x - t.x, y - t.y);
        let drag = dx.abs().max(dy.abs()) >= 18.;
        if drag && t.drag == DragState::Pending {
            t.drag = if dx.abs() > dy.abs() {
                DragState::Horizontal
            } else {
                DragState::Vertical
            };
            self.h.focus.pressed = Hit::None;
            if t.drag == DragState::Horizontal && grid && self.h.b.pages() > 1 {
                self.h.focus.pager.grab(self.h.page_width());
            }
        }
        if t.drag == DragState::Horizontal && grid && self.h.b.pages() > 1 {
            self.h.focus.pager.drag(self.h.page_width(), x - t.last_x);
        }
        if t.drag == DragState::Horizontal && artwork && self.h.b.highlighted_row().0.len() > 1 {
            self.h.focus.artwork.drag(panel.w, x - t.last_x);
        }
        if !modal && let Some(c) = &mut self.session.companion {
            if c.overlay == Overlay::Drawer
                && t.drag == DragState::Horizontal
                && c.drawer_pages(&self.h) > 1
            {
                c.drawer.swipe.drag(panel.w, x - t.last_x);
            } else if !c.blank
                && t.drag == DragState::Vertical
                && matches!(c.overlay, Overlay::Playing | Overlay::Drawer)
            {
                c.drawer
                    .slide(c.overlay == Overlay::Drawer, t.y, dy, panel.h);
            } else if c.overlay == Overlay::Manual && t.hit == Hit::Manual && c.manual.zoom > 1.05 {
                c.manual.pan.0 += x - t.last_x;
                c.manual.pan.1 += y - t.last_y;
                c.manual.bound();
            } else if c.overlay == Overlay::Info && t.drag == DragState::Vertical {
                c.info_scroll = (c.info_scroll + t.last_y - y).clamp(0., c.info_max);
            }
        }
        let mut preview_changed = false;
        if let Some(s) = self.forms.sheets.current_mut() {
            use crate::launcher::panels::Body;
            t.drag_sheet(s, panel, &surface.tree, self.forms.editor.is_some(), x, y);
            preview_changed = t.drag == DragState::Vertical
                && matches!(s.body, Body::Sessions | Body::Activity | Body::Search(_));
        } else if t.drag == DragState::Vertical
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
            let step = if t.drag == DragState::Vertical {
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
        Ok(true)
    }
    fn pointer_up(&mut self, env: &mut Env, e: TouchEvent) -> Result<bool> {
        let TouchEvent {
            slot,
            action,
            x,
            y,
            time,
            hit,
            grid,
            library,
        } = e;
        let screen = screen_id(&self.h, &self.forms.sheets, &self.pages);
        let Some(display) = &self.rig.displays[slot] else {
            return Ok(false);
        };
        let surface = &display.surface;
        let modal = self.forms.sheets.open();
        let artwork = library && !grid && !self.h.b.moving();
        let panel = self.h.panels[slot];
        let grid = grid && self.input.touch.hit != Hit::Shade;
        let t = &mut self.input.touch;
        let (dx, dy) = (x - t.x, y - t.y);
        let cancel = action != ACTION_UP;
        let t = std::mem::take(&mut self.input.touch);
        let dragged = matches!(t.drag, DragState::Horizontal | DragState::Vertical);
        self.h.focus.pressed = Hit::None;
        self.h.now = time;
        let velocity = (!cancel).then_some(if time - t.time > 100 { 0. } else { t.velocity });
        if t.drag == DragState::Horizontal && grid && self.h.b.pages() > 1 {
            self.h.swipe(velocity.unwrap_or(0.), cancel);
        } else if t.drag == DragState::Horizontal && artwork {
            self.h.finish_artwork(panel.w, velocity);
        } else if !modal
            && let Some(c) = &mut self.session.companion
            && ((t.drag == DragState::Horizontal && c.overlay == Overlay::Drawer)
                || c.drawer.pull != 0.)
        {
            if t.drag == DragState::Horizontal {
                c.drawer
                    .finish_swipe(crate::launcher::interaction::SwipeRelease {
                        width: panel.w,
                        count: c.drawer_pages(&self.h),
                        velocity,
                        now_ms: self.h.now,
                        motion: self.h.hw.motion,
                    });
            } else if let Some(open) = c.drawer.finish_pull(panel.h, velocity) {
                use crate::launcher::companion::CompanionButton;
                let hit = Hit::Companion(if open {
                    CompanionButton::Apps
                } else {
                    CompanionButton::Close
                });
                return self.companion_hit(env, hit, Gesture::Tap).map(|()| true);
            }
        } else if !cancel
            && t.drag != DragState::Held
            && (dragged || surface.tree.accepts(t.node_id, &self.h.b, screen))
        {
            if modal && dragged {
                if let Some(crate::launcher::panels::Sheet {
                    body: crate::launcher::panels::Body::Viewer(v),
                    ..
                }) = self.forms.sheets.current_mut()
                    && v.zoom <= 1.
                    && t.drag == DragState::Horizontal
                    && dx.abs() > 70.
                {
                    v.step(if dx < 0. { 1 } else { -1 });
                }
            } else if !modal
                && let Some(c) = &mut self.session.companion
                && c.overlay == Overlay::Manual
                && t.hit == Hit::Manual
            {
                if dragged {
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
            } else if t.drag == DragState::Vertical && grid {
                let route = self.h.pull_grid(dy);
                return self.route(env, route).map(|()| true);
            } else if t.drag == DragState::Pending && hit == t.hit && hit != Hit::None {
                self.activate(env, slot, hit, Gesture::Tap, false)?;
            }
        }
        self.changed(env)?;
        Ok(true)
    }
}
