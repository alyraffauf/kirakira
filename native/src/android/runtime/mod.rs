//! Android lifetime and display management. Each activity has its own state
//! on its UI thread. Worker responses look the activity up again by id.
mod commands;
mod input;
mod media;
pub(super) use media::VideoEvent;
mod observe;
mod online;
mod play;
mod startup;
pub(super) use startup::{activity_result, create, lifecycle_event};
mod volume;
use crate::android::{
    graphics::Cache,
    graphics::{Canvas, Frame, Pens},
    jobs::Queue,
    window::{Context, Display},
    *,
};
use crate::{
    input::{Key, Pad},
    launcher::{home::Home, transition},
    library::{scan::Scan, search::Filter},
    ui::*,
};
use jni::objects::Global;
use std::{
    cell::RefCell,
    collections::HashMap,
    sync::{
        Arc,
        atomic::{AtomicI32, Ordering},
    },
};

thread_local! {
    static HOSTS: RefCell<HashMap<i32, Runtime>> = RefCell::new(HashMap::new());
}
static NEXT: AtomicI32 = AtomicI32::new(1);
pub const PREFS: &str = "kirakira";

/// Borrowed Android objects expire when the callback returns. Only events
/// retained by startup are promoted to global references.
#[derive(Clone, Copy, Debug)]
pub(super) enum Event<'a> {
    Start,
    Resume,
    Pause,
    Stop,
    Destroy,
    Entered,
    WindowFocus(bool),
    Configuration,
    Intent(&'a JObject<'a>),
    Back,
    Save(&'a JObject<'a>),
    Trim,
    Displays,
    Layout(i32),
    AudioFocus(i32),
    Playback,
    Brightness,
    Broadcast(&'a JObject<'a>),
    Network,
}

impl Runtime {
    pub fn with<'a, T>(
        env: &mut Env<'a>,
        id: i32,
        default: T,
        work: impl FnOnce(&mut Env<'a>, &mut Runtime) -> Result<T>,
    ) -> Result<T> {
        if id == 0 {
            return Ok(default);
        }
        HOSTS.with(|map| {
            let Ok(mut hosts) = map.try_borrow_mut() else {
                return Ok(default);
            };
            let Some(run) = hosts.get_mut(&id) else {
                return Ok(default);
            };
            match work(env, run) {
                Ok(v) => Ok(v),
                Err(error) => {
                    report(env, &format!("Window {id}: {error}"));
                    Ok(default)
                }
            }
        })
    }

    fn media_saved(env: &mut Env, owner: i32, saved: commands::SavedMedia) -> Result<()> {
        startup::retain_media(&saved);
        let homes = HOSTS.with(|hosts| {
            hosts
                .borrow()
                .values()
                .filter(|rt| rt.role == 0)
                .map(|rt| rt.id)
                .collect::<Vec<_>>()
        });
        for id in homes {
            Runtime::with(env, id, (), |env, rt| {
                rt.accept_media(env, saved.clone(), id == owner)
            })?;
        }
        Ok(())
    }

    pub fn destroy(env: &mut Env, id: i32) -> Result<()> {
        if let Some(mut rt) = HOSTS.with(|map| map.borrow_mut().remove(&id)) {
            rt.active = false;
            rt.games.cancel_launch();
            rt.online.close(env);
            rt.stop_companion(env, false)?;
            rt.video.close(env);
            rt.sound.close(env);
            rt.observers.close(env, &rt.activity);
            for display in rt.displays.iter().flatten() {
                display.close(env);
            }
            rt.worker.close(env);
            rt.images_worker.close(env);
            window::unmonitor(env, &rt.activity, &rt.listener)?;
            rt.persist(env)?;
        }
        Ok(())
    }
}
// Android may save the activity again while the first library scan is pending.
// Serde also accepts the previous three-element array, without a filter.
#[derive(serde::Serialize, serde::Deserialize)]
struct SavedView {
    tab: String,
    item: String,
    pages: String,
    #[serde(default)]
    filter: Filter,
}
impl SavedView {
    fn capture(home: &Home, pages: &crate::launcher::pages::Pages) -> Self {
        Self {
            tab: home.b.tab.clone(),
            item: home.b.selected().map(|e| e.key.clone()).unwrap_or_default(),
            pages: pages.save(),
            filter: home.b.filter.clone(),
        }
    }
    fn apply(self, home: &mut Home, pages: &mut crate::launcher::pages::Pages) {
        home.clear_focus();
        home.b.restore(&self.tab, &self.item, self.filter);
        home.refresh_layout();
        pages.load(home, &self.pages);
    }
}

pub struct Runtime {
    pub id: i32,
    pub activity: Global<JObject<'static>>,
    pub context: Context,
    pub main: Queue,
    pub worker: Queue,
    pub images_worker: Queue,
    pub displays: [Option<Display>; 2],
    pub h: Home,
    pub games: play::Games,
    pub companion: Option<crate::launcher::companion::Companion>,
    pub sound: sound::Sound,
    pub video: media::Video,
    pub observers: observe::Observers,
    pub volume_until: i64,
    pub handled_volume: bool,
    pub brightness_override: Option<i32>,
    pub pages: crate::launcher::pages::Pages,
    pub sheets: crate::launcher::panels::Sheets,
    pub editor: Option<commands::Editor>,
    pub online: online::Online,
    pub protected: bool,
    pub pending_art: Option<String>,
    pub offered_access: bool,
    restore_position: Option<SavedView>,
    pub images: Cache,
    pens: Pens,
    listener: Global<JObject<'static>>,
    pub active: bool,
    pub visible: bool,
    pub pad: Pad,
    pub pad_due: Option<i64>,
    pub touch: input::Pointer,
    epoch: u64,
    pub scan_generation: u64,
    scan_access: bool,
    pub resume_at: i64,
    pub role: i32,
}
impl Runtime {
    fn cancel_touch(&mut self) {
        if let Some(c) = &mut self.companion {
            c.drawer.reset_motion();
            c.light.dragging = false;
        }
        self.h.focus.cancel_turn();
        self.h.cancel_drag();
        self.touch = Default::default();
        self.h.focus.pressed = Hit::None;
    }
    fn close_secondary(&mut self, env: &mut Env) {
        if let Some(old) = self.displays[1].take() {
            old.close(env);
        }
    }
    pub fn attach(&mut self, env: &mut Env) -> Result<()> {
        if !self.visible {
            return Ok(());
        }
        self.stop_video(env);
        self.stop_edit(env)?;
        self.close_secondary(env);
        self.h.info.physical = self.role == 0
            && maybe(env, |env| {
                window::choose(env, &self.activity).map(|v| v.is_some())
            })
            .unwrap_or(false);
        if self.role == 0 && !self.games.lower_open && !self.h.prefs.flag("singleScreen", false) {
            self.displays[1] = match Display::secondary(env, &self.activity, self.id) {
                Ok(v) => v,
                Err(e) => {
                    report(env, &format!("Second display unavailable: {e}"));
                    None
                }
            };
        }
        if self.displays[0]
            .as_ref()
            .is_some_and(|d| d.surface.entering)
            && let Some(d) = &mut self.displays[1]
        {
            d.surface.entering();
        }
        self.cancel_touch();
        self.pad.reset();
        self.relayout();
        if self.brightness_override.is_some() {
            self.window_level(env, self.brightness_override)?;
        }
        if self.sheets.secure() {
            self.protected = false;
            self.sync_editor(env)?;
        }
        self.redraw(env)
    }
    fn relayout(&mut self) {
        if self.displays[1].is_none() {
            self.images.begin_frame(1);
        }
        let metrics = std::array::from_fn(|i| {
            self.displays[i]
                .as_ref()
                .map(|d| d.metrics)
                .unwrap_or_default()
        });
        self.h.attach(metrics, self.displays[1].is_some());
        if self.pages.open() {
            self.pages.refresh(&self.h);
        }
    }
    fn restore(&mut self, env: &mut Env, saved: &JObject) -> Result<()> {
        if !saved.is_null() {
            let id = env.new_string("home.pendingArtKey")?;
            let item = call!(
                env,
                saved,
                "getString",
                "(Ljava/lang/String;)Ljava/lang/String;",
                obj(&id)
            )?
            .l()?;
            if !item.is_null() {
                self.pending_art = Some(string(env, item)?);
            }
            let key = env.new_string("launcher.rust.v1")?;
            let value = call!(
                env,
                saved,
                "getString",
                "(Ljava/lang/String;)Ljava/lang/String;",
                obj(&key)
            )?
            .l()?;
            let state = string(env, value)?;
            self.restore_position = serde_json::from_str(&state).ok();
        }
        Ok(())
    }
    fn restore_view(&mut self) {
        if self.visible
            && self.h.b.loaded
            && let Some(view) = self.restore_position.take()
        {
            view.apply(&mut self.h, &mut self.pages);
        }
    }
    fn save(&self, env: &mut Env, data: &JObject) -> Result<()> {
        if let Some(ref key) = self.pending_art {
            let name = env.new_string("home.pendingArtKey")?;
            let value = env.new_string(key)?;
            call!(
                env,
                data,
                "putString",
                "(Ljava/lang/String;Ljava/lang/String;)V",
                obj(&name),
                obj(&value)
            )?;
        }
        let key = env.new_string("launcher.rust.v1")?;
        let state = match &self.restore_position {
            Some(pending) => serde_json::to_string(pending),
            None => serde_json::to_string(&SavedView::capture(&self.h, &self.pages)),
        }
        .unwrap_or_default();
        let value = env.new_string(state)?;
        call!(
            env,
            data,
            "putString",
            "(Ljava/lang/String;Ljava/lang/String;)V",
            obj(&key),
            obj(&value)
        )?;
        Ok(())
    }
    pub fn display_mut(&mut self, slot: usize) -> Option<&mut Display> {
        self.displays.get_mut(slot)?.as_mut()
    }
    pub fn redraw(&self, env: &mut Env) -> Result<()> {
        for display in self.displays.iter().flatten() {
            display.surface.invalidate(env)?;
        }
        Ok(())
    }
    pub fn persist(&mut self, env: &mut Env) -> Result<()> {
        system::write(env, &self.context, PREFS, &mut self.h.prefs)
    }
    pub fn changed(&mut self, env: &mut Env) -> Result<()> {
        self.publish_artwork();
        self.sync_editor(env)?;
        self.sync_video(env);
        self.update_score();
        self.sync_audio(env);
        self.refresh_packages(env)?;
        if self.pages.open() {
            self.pages.refresh(&self.h);
        }
        if self.touch.down
            && self.displays[self.touch.slot]
                .as_ref()
                .is_none_or(|display| {
                    display.surface.tree.screen != screen_id(&self.h, &self.sheets, &self.pages)
                })
        {
            self.cancel_touch();
        }
        self.persist(env)?;
        self.redraw(env)
    }
    pub fn scan(&mut self, env: &mut Env) -> Result<()> {
        self.h.reading = true;
        self.scan_access = self.h.hw.file_access;
        self.scan_generation += 1;
        let generation = self.scan_generation;
        let prefs = self.h.prefs.clone();
        let id = self.id;
        let context = self.context.clone();
        let main = self.main.clone();
        self.worker.post(env, move |env| {
            let result = (|| -> Result<_> {
                let storage = system::storage(env, &context)?;
                let apps = system::apps(env, &context, None)?;
                let data = Scan::run(&storage, &prefs, apps);
                let installed = system::installed(env, &context, &data.catalog)?;
                Ok((storage, data, installed))
            })();
            let data = match result {
                Ok(v) => Some(v),
                Err(e) => {
                    report(env, &format!("Library scan failed: {e}"));
                    None
                }
            };
            main.post(env, move |env| {
                Runtime::with(env, id, (), |env, rt| {
                    if rt.scan_generation != generation {
                        return Ok(());
                    }
                    rt.h.now = now(env)?;
                    rt.h.reading = false;
                    if let Some((storage, data, installed)) = data {
                        rt.h.storage = storage;
                        rt.images.clear();
                        rt.h.install(data, installed);
                        rt.sheets.close_missing_items(&rt.h);
                        rt.update_matches();
                        rt.restore_view();
                        rt.sync_trophies(env, false)?;
                        rt.probe_games(env)?;
                        if rt.visible && rt.role == 0 && !rt.sheets.open() && !rt.pages.open() {
                            if !rt.h.hw.file_access && !rt.offered_access {
                                rt.offered_access = true;
                                rt.request_access();
                            } else if rt.h.hw.file_access
                                && rt.h.b.games().next().is_none()
                                && !rt.h.prefs.flag("library.setupSeen", false)
                            {
                                rt.h.prefs.set("library.setupSeen", true);
                                rt.setup_folders(env)?;
                            } else if let Some(msg) = rt.h.b.warnings.first() {
                                rt.message(env, msg)?;
                            }
                        }
                    } else {
                        rt.message(
                            env,
                            "Unable to read the library. Check file access and scan again.",
                        )?;
                    }
                    rt.changed(env)
                })
            })
        })
    }
    pub fn message(&self, env: &mut Env, s: &str) -> Result<()> {
        launch::toast(env, &self.activity, s)
    }
    fn status_tick(&self, env: &mut Env) -> Result<()> {
        let epoch = self.epoch;
        let id = self.id;
        // Clocks are minute-granular. The lower display schedules elapsed
        // time itself, and brightness changes have their own observer.
        let wait = (60000 - self.h.wall_time.rem_euclid(60000)).clamp(1000, 10000);
        self.main.delay(env, wait, move |env| {
            Runtime::with(env, id, (), |env, rt| {
                if !rt.visible || rt.epoch != epoch {
                    return Ok(());
                }
                rt.h.wall_time = wall();
                let mut hw = hardware::snapshot(env, &rt.activity);
                rt.audio_state(env);
                rt.sync_music(env);
                if let Some(c) = &rt.companion {
                    hw.brightness = c.light.percent();
                }
                if hw != rt.h.hw {
                    rt.h.hw = hw;
                    if rt.role == 0 && rt.active && rt.scan_access != rt.h.hw.file_access {
                        rt.scan(env)?;
                    }
                    rt.redraw(env)?;
                }
                if rt.access_changed() {
                    rt.check_management(env)?;
                }
                if rt.role == 1 {
                    rt.lower_tick(env)?;
                }
                rt.status_tick(env)
            })
        })
    }
    fn publish_after_enter(&self, env: &mut Env, wait: i64) -> Result<()> {
        let (id, epoch) = (self.id, self.epoch);
        self.main.delay(env, wait, move |env| {
            Runtime::with(env, id, (), |env, rt| {
                if rt.visible && epoch == rt.epoch {
                    for surface in rt.displays.iter_mut().flatten() {
                        surface.surface.entered(env)?;
                    }
                }
                Ok(())
            })
        })
    }
    fn lifecycle(&mut self, env: &mut Env, event: Event<'_>) -> Result<()> {
        use Event::*;
        self.h.now = now(env)?;
        self.h.wall_time = wall();
        match event {
            Start => {
                self.visible = true;
                if self.role == 0 {
                    self.attach(env)?;
                    if let Some(notice) = self.h.prefs.take_recovery_notice() {
                        self.message(env, notice)?;
                    }
                    self.restore_view();
                }
                self.audio_state(env);
                self.epoch += 1;
                self.status_tick(env)?;
                for d in self.displays.iter_mut().flatten() {
                    d.surface.entering();
                }
                // Some OEMs skip onEnterAnimationComplete for disabled transitions.
                self.publish_after_enter(env, 900)?;
            }
            Resume => {
                self.active = true;
                if self.role == 0 {
                    self.return_home(env)?;
                    if self.h.b.loaded {
                        self.sync_trophies(env, false)?;
                    }
                    self.check_management(env)?;
                }
                self.audio_state(env);
                self.resume_at = self.h.now;
                self.h.hw = hardware::snapshot(env, &self.activity);
                if self.role == 1 {
                    self.lower_tick(env)?;
                    self.lower_state(env, true)?;
                }
                if self.role == 0 && self.scan_access != self.h.hw.file_access {
                    self.scan(env)?;
                }
                window::immersive(env, &self.activity)?;
            }
            Pause => {
                self.active = false;
                if self.role == 1 {
                    self.commit_light(env)?;
                    self.lower_state(env, false)?;
                }
                if self.role == 0 {
                    self.h.b.remember_home(&mut self.h.prefs);
                    self.games.generation += 1;
                    if self.games.pause(&mut self.h) {
                        self.stop_companion(env, true)?;
                    }
                }
                self.cancel_touch();
                self.pad.reset();
            }
            Stop => {
                self.visible = false;
                // A Presentation outlives its owner unless dismissed. Leaving
                // it up can steal focus from the game or a new default Home.
                self.close_secondary(env);
                self.images.clear();
                self.images.prune(3 * 1024 * 1024);
                for d in self.displays.iter_mut().flatten() {
                    d.surface.entering();
                }
                if self.role == 1 {
                    let finishing = call!(env, &*self.activity, "isFinishing", "()Z")?.z()?;
                    self.flush_play(env, finishing)?;
                }
                self.sound.close(env);
                self.epoch += 1;
            }
            WindowFocus(active) => {
                if active {
                    window::immersive(env, &self.activity)?;
                } else {
                    self.pad.reset();
                }
            }
            Configuration => {
                self.h.hw = hardware::snapshot(env, &self.activity);
                if let Some(primary) = self.displays[0].as_mut() {
                    primary.metrics = window::metrics(env, &self.activity)?.0;
                }
                self.relayout();
            }
            Intent(data) if self.role == 0 => self.receive_home(env, data)?,
            Back => {
                if self.editor.is_some() {
                    self.stop_edit(env)?;
                } else {
                    self.dispatch_key(env, Key::Cancel, false)?;
                }
            }
            Displays if self.visible && self.role == 0 => {
                let selected = window::choose(env, &self.activity)?.map(|(_, id)| id);
                self.h.info.physical = selected.is_some();
                let expected = selected.filter(|_| {
                    !self.games.lower_open && !self.h.prefs.flag("singleScreen", false)
                });
                if expected != self.displays[1].as_ref().map(|d| d.id) {
                    self.attach(env)?;
                }
            }
            Displays => return Ok(()),
            Layout(id) => {
                let Some(display) = self.displays.iter_mut().flatten().find(|d| d.id == id) else {
                    return Ok(());
                };
                if !display.refresh_metrics(env)? {
                    return Ok(());
                }
                self.relayout();
            }
            AudioFocus(value) => {
                self.focus_change(env, value);
                return Ok(());
            }
            Playback => {
                self.audio_state(env);
                self.sync_music(env);
                return Ok(());
            }
            Entered => return self.publish_after_enter(env, 34),
            Brightness => {
                if self.visible {
                    self.lower_tick(env)?;
                    self.redraw(env)?;
                }
                return Ok(());
            }
            Broadcast(data) => return self.broadcast(env, data),
            Network => {
                if self.visible {
                    self.h.hw.network =
                        hardware::network(env, &self.activity).unwrap_or_else(|_| {
                            clear(env);
                            Default::default()
                        });
                    self.redraw(env)?;
                }
                return Ok(());
            }
            Save(data) => self.save(env, data)?,
            Trim => {
                self.images
                    .prune(if self.visible { 12 * 1024 * 1024 } else { 0 });
            }
            Intent(_) | Destroy => {}
        }
        self.changed(env)
    }
    pub fn draw<'a>(
        &mut self,
        env: &mut Env<'a>,
        slot: usize,
        canvas: JObject<'a>,
        w: i32,
        h: i32,
        time: i64,
    ) -> Result<()> {
        if !self.visible || w <= 0 || h <= 0 {
            return Ok(());
        }
        let Some(display) = self.display_mut(slot) else {
            return Ok(());
        };
        if display.metrics.width != w || display.metrics.height != h {
            display.metrics.width = w;
            display.metrics.height = h;
            self.relayout();
        }
        self.h.now = time;
        self.h.wall_time = wall();
        let canvas = env.cast_local::<Canvas>(canvas)?;
        if self
            .games
            .transition
            .as_ref()
            .is_some_and(|t| t.finished(time, self.h.hw.motion))
        {
            let outgoing = self.games.outgoing();
            self.games.transition = None;
            if outgoing {
                self.sync_audio(env);
                self.sync_video(env);
            }
        }
        if slot == self.h.grid_slot() {
            let plan = if self.visible
                && self.role == 0
                && !self.sheets.open()
                && !self.pages.open()
                && self.games.transition.is_none()
            {
                preload::Plan::new(&self.h)
            } else {
                None
            };
            self.images.prepare(plan, &self.h.b);
        }
        self.images.begin_frame(slot);
        self.frame(env, slot, Some(&canvas), time)?;
        self.images.finish_frame();
        self.remember_manual(env)?;
        self.fetch_images(env)
    }
    // Android can query the next focus target as soon as an accessibility
    // action returns, before the next vsync. Refresh both trees synchronously
    // for that case without submitting a second set of drawing operations.
    pub fn publish_controls(&mut self, env: &mut Env) -> Result<()> {
        let time = now(env)?;
        for slot in 0..2 {
            if self.displays[slot].is_some() {
                self.frame(env, slot, None, time)?;
            }
        }
        Ok(())
    }
    fn frame<'a>(
        &mut self,
        env: &mut Env<'a>,
        slot: usize,
        canvas: Option<&Canvas<'a>>,
        time: i64,
    ) -> Result<()> {
        let panel = self.h.panels[slot];
        let screen = screen_id(&self.h, &self.sheets, &self.pages);
        let mut frame = Frame {
            env,
            canvas,
            pens: &mut self.pens,
            images: &mut self.images,
            failed: false,
        };
        let mut draw = Draw::new(&mut frame, panel, self.h.palette(), time, self.h.hw.motion);
        draw.show_focus = !self.sheets.open();
        draw.previous_focus = self.displays[slot]
            .as_ref()
            .filter(|display| display.surface.tree.screen == screen)
            .and_then(|display| display.focus);
        draw.local(0., 0., panel.scale);
        if !self.sheets.covers_display(&self.h, slot)
            || self.companion.as_ref().is_some_and(|c| c.blank)
        {
            if let Some(c) = self.companion.as_mut() {
                crate::ui::companion::draw(&mut draw, &self.h, c, self.sheets.open());
            } else if self.sheets.open()
                && slot == self.sheets.slot(&self.h)
                && slot != self.h.grid_slot()
            {
                // Secure forms may be routed to the artwork display.
                draw.background(&self.h, true);
            } else if slot != self.h.grid_slot()
                && let Some(preview) =
                    transition::preview(&self.sheets, &self.games.snapshot, &self.h)
            {
                preview.draw(&mut draw, &self.h);
            } else if self.pages.open() {
                self.pages.draw(&mut self.h, &mut draw, slot);
            } else {
                home::library_screen(&mut draw, &mut self.h, slot);
                if !self.sheets.open()
                    && let Some(v) = &self.games.transition
                {
                    v.draw(&mut draw, &self.h, slot);
                }
            }
        }
        if let Some(n) = self.brightness_override {
            self.h.hw.brightness = n;
        }
        if !self.companion.as_ref().is_some_and(|c| c.blank) {
            draw.show_focus = true;
            draw.editing = self.editor.as_ref().map(|edit| edit.index);
            self.sheets.draw(&self.h, &mut draw, slot);
        }
        if slot == 0 && self.volume_until > time {
            draw.volume_hud(&self.h.hw);
        }
        // A launch can leave Home resumed on another display, with no
        // visible source tile and even with animations disabled.
        if let Some(t) = &self.games.transition {
            draw.after(t.remaining(time));
        }
        draw.restore();
        draw.tree.screen = screen;
        let (tree, next, focus) = (draw.tree, draw.next_frame, draw.slide);
        if canvas.is_some()
            && let (Some(editor), Some(field)) = (&mut self.editor, tree.editor)
        {
            editor.reposition(env, field, panel.scale)?;
        }
        let visible = self.visible;
        if let Some(display) = self.display_mut(slot) {
            if canvas.is_some() {
                display.focus = focus;
            }
            display.surface.update(env, tree, panel.scale)?;
            if let Some(ms) = next
                && visible
                && canvas.is_some()
            {
                display.surface.schedule(env, ms)?;
            }
        }
        Ok(())
    }
    fn fetch_images(&mut self, env: &mut Env) -> Result<()> {
        let id = self.id;
        while let Some((generation, request)) = self.images.next() {
            let context = self.context.clone();
            let main = self.main.clone();
            let cache = self.h.storage.cache.clone();
            let sent = self.images_worker.post(env, move |env| {
                let tex = match bitmap::load(env, &context, &cache, &request) {
                    Ok(t) => t,
                    Err(e) => {
                        if matches!(
                            request,
                            Image::Glyph(_) | Image::Surface { .. } | Image::Portrait(_)
                        ) {
                            report(env, &format!("Image {request:?}: {e}"));
                        } else {
                            clear(env);
                        }
                        None
                    }
                };
                main.post(env, move |env| {
                    Runtime::with(env, id, (), |env, rt| {
                        if let Some(redraw) = rt.images.put(generation, request, tex) {
                            for (display, needed) in rt.displays.iter().zip(redraw) {
                                if needed && let Some(display) = display {
                                    display.surface.invalidate(env)?;
                                }
                            }
                        }
                        rt.fetch_images(env)
                    })
                })
            });
            if let Err(error) = sent {
                self.images.rejected(generation);
                return Err(error);
            }
        }
        Ok(())
    }
}

fn version(env: &mut Env, activity: &JObject) -> Result<String> {
    let pm = call!(
        env,
        activity,
        "getPackageManager",
        "()Landroid/content/pm/PackageManager;"
    )?
    .l()?;
    let pkg = call!(env, activity, "getPackageName", "()Ljava/lang/String;")?.l()?;
    let info = call!(
        env,
        &pm,
        "getPackageInfo",
        "(Ljava/lang/String;I)Landroid/content/pm/PackageInfo;",
        obj(&pkg),
        JValue::Int(0)
    )?
    .l()?;
    let name = field!(env, &info, "versionName", "Ljava/lang/String;")?.l()?;
    string(env, name)
}

use crate::players::intent::Intent;
impl Runtime {
    pub fn external(&self, env: &mut Env, i: &Intent, request: Option<i32>) -> Result<bool> {
        Ok(maybe(env, |env| {
            launch::start(env, &self.activity, i, None, request)
        })
        .unwrap_or(false))
    }
    pub fn open_first(&self, env: &mut Env, actions: &[&str]) -> Result<()> {
        for a in actions {
            if self.external(env, &Intent::action(a), None)? {
                return Ok(());
            }
        }
        self.message(env, "Android settings are unavailable.")
    }
}

impl Runtime {
    fn foreground(&self) -> sound::Foreground {
        use sound::Foreground;
        if self.role != 0 || !self.visible {
            Foreground::Hidden
        } else if !self.active {
            Foreground::Paused
        } else if self.games.outgoing() {
            Foreground::Launching
        } else {
            Foreground::Browsing
        }
    }

    fn video_target(&self) -> Option<(&std::path::Path, usize)> {
        let h = &self.h;
        if self.foreground() != sound::Foreground::Browsing
            || !h.dual
            || self.touch.down
            || h.b.moving()
            // The video surface would cover the focused control's caption.
            || h.focus.status.is_some()
            || self.pages.open()
            || self.sheets.open()
            || !h.prefs.flag("appearance.videoSnaps", false)
        {
            return None;
        }
        let slot = 1 - h.grid_slot();
        self.displays[slot].as_ref()?;
        let item = h.b.highlighted().filter(|e| !e.folder())?;
        let file = item.art.video.as_deref()?;
        file.is_absolute().then_some((file, slot))
    }
}

#[cfg(test)]
mod saved_view_tests {
    use super::*;
    use crate::{
        launcher::pages::{Page, Pages},
        testing::home,
    };

    #[test]
    fn recreation_restores_the_filtered_grid_and_settings_row() {
        let mut before = home(true);
        let mut pages = Pages::default();
        let filter = Filter {
            query: "game".into(),
            system: Some("sys3".into()),
            unplayed: true,
            ..Default::default()
        };
        before.b.apply(filter.clone(), None);
        before.b.go(9);
        pages.enter(&mut before, Page::Folders);
        pages.focus(&before, 4);
        let state = serde_json::to_string(&SavedView::capture(&before, &pages)).unwrap();
        let mut after = home(true);
        let mut restored = Pages::default();
        serde_json::from_str::<SavedView>(&state)
            .unwrap()
            .apply(&mut after, &mut restored);
        assert_eq!(after.b.filter, filter);
        assert_eq!(after.b.items, before.b.items);
        assert_eq!(after.b.cursor, 9);
        assert_eq!(restored.index(), 4);
        assert_eq!(
            restored.item().unwrap().action,
            pages.item().unwrap().action
        );
        let old = serde_json::from_str::<SavedView>(r#"[":home","sys1","[]"]"#).unwrap();
        old.apply(&mut after, &mut restored);
        assert_eq!(after.b.selected().unwrap().key, "sys1");
        assert_eq!(after.b.filter, Filter::default());
    }
}
