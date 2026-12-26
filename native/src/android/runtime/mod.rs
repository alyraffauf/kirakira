//! Android lifetime and display management. Each activity has its own state
//! on its UI thread. Worker responses look the activity up again by id.
use crate::library::browser::Navigate;
mod commands;
mod input;
mod media;
pub(super) use media::VideoEvent;
mod observe;
mod online;
mod play;
mod render;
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

enum PostAction {
    None,
    Redraw,
    Changed,
}
thread_local! {
    static HOSTS: RefCell<HashMap<i32, Runtime>> = RefCell::new(HashMap::new());
}
static NEXT: AtomicI32 = AtomicI32::new(1);
pub(super) use super::PREFS;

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
                report(env, &format!("Window {id}: skipped re-entrant callback"));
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
                .filter(|rt| rt.host.role == 0)
                .map(|rt| rt.host.id)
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
            rt.life.active = false;
            rt.session.games.cancel_launch();
            rt.online.close(env);
            if let Err(e) = rt.stop_companion(env, false) {
                report(env, &format!("Destroy {id} stop_companion: {e}"));
            }
            rt.unbind_companion(env);
            rt.session.video.close(env);
            rt.session.sound.close(env);
            rt.host.observers.close(env, &rt.host.activity);
            for display in rt.rig.displays.iter_mut().flatten() {
                display.close(env);
            }
            rt.rig.images.clear_all(env);
            rt.rig.pens.trim_caches();
            rt.host.worker.close(env);
            rt.host.images_worker.close(env);
            if let Err(e) = window::unmonitor(env, &rt.host.activity, &rt.host.listener) {
                report(env, &format!("Destroy {id} unmonitor: {e}"));
            }
            if let Err(e) = rt.persist(env) {
                report(env, &format!("Destroy {id} persist: {e}"));
            }
            purge_memory(true);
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
            tab: home.b.tab().as_key().to_owned(),
            item: home.b.selected().map(|e| e.key.clone()).unwrap_or_default(),
            pages: pages.save(),
            filter: home.b.filter().clone(),
        }
    }
    fn apply(self, home: &mut Home, pages: &mut crate::launcher::pages::Pages) {
        home.clear_focus();
        home.b.navigate(Navigate::Restore(
            crate::library::browser::Tab::parse(&self.tab),
            &self.item,
            self.filter,
        ));
        home.refresh_layout();
        pages.load(home, &self.pages);
    }
}

pub struct Runtime {
    h: Home,
    pages: crate::launcher::pages::Pages,
    online: online::Online,
    host: ActivityHost,
    life: Lifecycle,
    rig: DisplayRig,
    input: InteractionState,
    session: Session,
    forms: Forms,
    library: LibraryState,
}

struct ActivityHost {
    id: i32,
    activity: Global<JObject<'static>>,
    context: Context,
    main: Queue,
    worker: Queue,
    images_worker: Queue,
    listener: Global<JObject<'static>>,
    role: i32,
    observers: observe::Observers,
}

#[derive(Default)]
struct Lifecycle {
    active: bool,
    visible: bool,
    epoch: u64,
    hw_generation: u64,
    audio_generation: u64,
    network_generation: u64,
    resume_at: i64,
}

impl Lifecycle {
    fn invalidate_hardware(&mut self) {
        self.hw_generation = self.hw_generation.wrapping_add(1);
    }
    fn visible_at(&self, epoch: u64) -> bool {
        self.visible && self.epoch == epoch
    }
}

struct DisplayRig {
    displays: [Option<Display>; 2],
    pens: Pens,
    images: Cache,
    brightness_override: Option<i32>,
}

impl DisplayRig {
    fn close_secondary(&mut self, env: &mut Env) {
        if let Some(mut old) = self.displays[1].take() {
            old.close(env);
        }
    }
    fn discard_layers(&mut self, env: &mut Env) {
        for display in self.displays.iter_mut().flatten() {
            display.discard_layers(env);
        }
    }
    fn clear_images(&mut self, env: &mut Env) {
        self.discard_layers(env);
        self.images.clear();
        self.images.recycle_retired(env);
    }
}

#[derive(Default)]
struct InteractionState {
    pad: Pad,
    pad_due: Option<i64>,
    touch: input::Pointer,
    handled_volume: bool,
    volume_until: i64,
}

struct Session {
    games: play::Games,
    companion: Option<crate::launcher::companion::Companion>,
    sound: sound::Sound,
    video: media::Video,
}

#[derive(Default)]
struct Forms {
    sheets: crate::launcher::panels::Sheets,
    editor: Option<commands::Editor>,
    protected: bool,
}

#[derive(Default)]
struct LibraryState {
    pending_art: Option<String>,
    offered_access: bool,
    restore_position: Option<SavedView>,
    scan_generation: u64,
    scan_access: bool,
}
impl Runtime {
    pub(super) fn visible_display(&self, slot: usize) -> Option<&Display> {
        if !self.life.visible {
            return None;
        }
        self.rig.displays.get(slot)?.as_ref()
    }
    pub(super) fn accessibility_action(
        &mut self,
        env: &mut Env,
        slot: usize,
        node: i32,
        code: i32,
        args: &JObject,
    ) -> Result<bool> {
        let Some(display) = self.rig.displays.get_mut(slot).and_then(Option::as_mut) else {
            return Ok(false);
        };
        if !self.life.visible
            || !display.surface.tree.accepts(
                node,
                &self.h.b,
                crate::ui::screen_id(&self.h, &self.forms.sheets, &self.pages),
            )
        {
            return Ok(false);
        }
        let Some((hit, gesture)) = display.surface.perform(env, node, code, args)? else {
            return Ok(false);
        };
        if hit != crate::ui::Hit::None {
            self.activate(env, slot, hit, gesture, true)?;
            self.publish_controls(env)?;
        }
        Ok(true)
    }
}
impl Runtime {
    fn cancel_touch(&mut self) {
        if let Some(c) = &mut self.session.companion {
            c.drawer.reset_motion();
            c.light.dragging = false;
        }
        self.h.focus.cancel_turn();
        self.h.cancel_drag();
        self.input.touch = Default::default();
        self.h.focus.pressed = Hit::None;
    }
    pub fn attach(&mut self, env: &mut Env) -> Result<()> {
        self.attach_with_redraw(env, true)
    }
    fn attach_with_redraw(&mut self, env: &mut Env, redraw: bool) -> Result<()> {
        if !self.life.visible {
            return Ok(());
        }
        self.stop_video(env);
        self.stop_edit(env)?;
        self.rig.close_secondary(env);
        let secondary_target = if self.host.role == 0 {
            match window::choose(env, &self.host.activity) {
                Ok(v) => v,
                Err(_) => {
                    clear(env);
                    None
                }
            }
        } else {
            None
        };
        self.h.info.physical = secondary_target.is_some();
        if let Some((display, id)) = secondary_target
            && !self.session.games.lower_open
            && !self.h.prefs.flag("singleScreen", false)
        {
            self.rig.displays[1] =
                match Display::secondary_on(env, &self.host.activity, self.host.id, &display, id) {
                    Ok(v) => Some(v),
                    Err(e) => {
                        report(env, &format!("Second display unavailable: {e}"));
                        None
                    }
                };
        }
        if self.rig.displays[0]
            .as_ref()
            .is_some_and(|d| d.surface.entering)
            && let Some(d) = &mut self.rig.displays[1]
        {
            d.surface.entering();
        }
        self.cancel_touch();
        self.input.pad.reset();
        self.relayout();
        if self.rig.brightness_override.is_some() {
            self.window_level(env, self.rig.brightness_override)?;
        }
        if self.forms.sheets.secure() {
            self.forms.protected = false;
            self.sync_editor(env)?;
        }
        if redraw {
            self.redraw(env)?;
        }
        Ok(())
    }
    fn relayout(&mut self) {
        if self.rig.displays[1].is_none() {
            self.rig.images.begin_frame(1);
        }
        let metrics = std::array::from_fn(|i| {
            self.rig.displays[i]
                .as_ref()
                .map(|d| d.metrics)
                .unwrap_or_default()
        });
        self.h.attach(metrics, self.rig.displays[1].is_some());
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
                self.library.pending_art = Some(string(env, item)?);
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
            self.library.restore_position = serde_json::from_str(&state).ok();
        }
        Ok(())
    }
    fn restore_view(&mut self) {
        if self.life.visible
            && self.h.b.loaded()
            && let Some(view) = self.library.restore_position.take()
        {
            view.apply(&mut self.h, &mut self.pages);
        }
    }
    fn save(&self, env: &mut Env, data: &JObject) -> Result<()> {
        if let Some(ref key) = self.library.pending_art {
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
        let state = match &self.library.restore_position {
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
    pub(super) fn hover(&mut self, env: &mut Env, slot: usize, event: &JObject) -> Result<bool> {
        let Some(display) = self.display_mut(slot) else {
            return Ok(false);
        };
        display.surface.hover(env, event)
    }
    fn display_mut(&mut self, slot: usize) -> Option<&mut Display> {
        self.rig.displays.get_mut(slot)?.as_mut()
    }
    pub fn redraw(&mut self, env: &mut Env) -> Result<()> {
        let grid_slot = self.h.grid_slot();
        let fast_grid = self.try_fast_grid_move(env, grid_slot)?;
        if fast_grid {
            self.fetch_images(env)?;
        }
        let settle_upper = fast_grid
            && self.h.dual
            && self.h.hw.motion
            && self.h.now.saturating_sub(self.h.focus.selected_at) < 40;
        for (slot, display) in self.rig.displays.iter_mut().enumerate() {
            let Some(display) = display else { continue };
            if fast_grid && slot == grid_slot {
                continue;
            }
            if settle_upper && slot != grid_slot {
                // Sync the upper artwork display right as the 120 ms focus slide
                // lands so both windows never contend on the single RenderThread.
                display.surface.schedule(env, 128)?;
            } else {
                display.surface.invalidate(env)?;
            }
        }
        Ok(())
    }
    pub fn persist(&mut self, env: &mut Env) -> Result<()> {
        system::write(env, &self.host.context, PREFS, &mut self.h.prefs)
    }
    pub fn changed(&mut self, env: &mut Env) -> Result<()> {
        self.publish_artwork();
        if self.rig.images.has_retired() {
            self.rig.discard_layers(env);
            self.rig.images.recycle_retired(env);
        }
        self.sync_editor(env)?;
        self.sync_video(env);
        self.update_score();
        self.sync_audio(env);
        self.refresh_packages(env)?;
        if self.pages.open() {
            self.pages.refresh(&self.h);
        }
        if self.input.touch.down
            && self.rig.displays[self.input.touch.slot]
                .as_ref()
                .is_none_or(|display| {
                    display.surface.tree.screen
                        != screen_id(&self.h, &self.forms.sheets, &self.pages)
                })
        {
            self.cancel_touch();
        }
        self.persist(env)?;
        self.redraw(env)
    }
    pub fn scan(&mut self, env: &mut Env) -> Result<()> {
        self.scan_with(env, None)
    }
    fn finish_scan(
        &mut self,
        env: &mut Env,
        generation: u64,
        data: Option<(
            crate::library::storage::Storage,
            Scan,
            crate::players::Installed,
        )>,
    ) -> Result<()> {
        if self.library.scan_generation != generation {
            return Ok(());
        }
        self.h.now = now(env)?;
        self.h.reading = false;
        if let Some((storage, data, installed)) = data {
            self.h.storage = storage;
            self.rig.clear_images(env);
            self.h.install(data, installed);
            self.forms.sheets.close_missing_items(&self.h);
            self.update_matches();
            self.restore_view();
            self.sync_trophies(env, false)?;
            self.probe_games(env)?;
            if self.life.visible
                && self.host.role == 0
                && !self.forms.sheets.open()
                && !self.pages.open()
            {
                if !self.h.hw.file_access && !self.library.offered_access {
                    self.library.offered_access = true;
                    self.request_access();
                } else if self.h.hw.file_access
                    && self.h.b.games().next().is_none()
                    && !self.h.prefs.flag("library.setupSeen", false)
                {
                    self.h.prefs.set("library.setupSeen", true);
                    self.setup_folders(env)?;
                } else if let Some(msg) = self.h.b.first_warning() {
                    self.message(env, msg)?;
                }
            }
        } else {
            self.message(
                env,
                "Unable to read the library. Check file access and scan again.",
            )?;
        }
        self.changed(env)
    }
    pub(super) fn scan_with(
        &mut self,
        env: &mut Env,
        early: Option<startup::EarlyScan>,
    ) -> Result<()> {
        self.h.reading = true;
        self.library.scan_access = self.h.hw.file_access;
        self.library.scan_generation += 1;
        let generation = self.library.scan_generation;
        let prefs = self.h.prefs.clone();
        let id = self.host.id;
        let context = self.host.context.clone();
        let main = self.host.main.clone();
        self.host.worker.post(env, move |env| {
            let result = (|| -> Result<_> {
                let (storage, mut data, apps) = if let Some(rx) = early {
                    // Overlap PackageManager app queries with the already-running filesystem scan.
                    let apps = system::apps(env, &context, None)?;
                    match rx.recv() {
                        Ok((storage, data)) => (storage, data, apps),
                        Err(_) => {
                            let storage = system::storage(env, &context)?;
                            let data = Scan::read_storage(&storage, &prefs);
                            (storage, data, apps)
                        }
                    }
                } else {
                    let storage = system::storage(env, &context)?;
                    let (data, apps) = std::thread::scope(|scope| {
                        let scan_storage = &storage;
                        let scan_prefs = &prefs;
                        let disk =
                            scope.spawn(move || Scan::read_storage(scan_storage, scan_prefs));
                        let apps = system::apps(env, &context, None);
                        let data = disk.join().unwrap_or_else(|_| Scan {
                            warnings: vec!["Could not read the library.".into()],
                            ..Default::default()
                        });
                        (data, apps)
                    });
                    (storage, data, apps?)
                };
                data.set_apps(apps, &prefs, &storage.private);
                let installed = system::installed(env, &context, &data.catalog)?;
                Ok((storage, data, installed))
            })();
            purge_memory(false);
            let data = match result {
                Ok(v) => Some(v),
                Err(e) => {
                    report(env, &format!("Library scan failed: {e}"));
                    None
                }
            };
            main.post(env, move |env| {
                Runtime::with(env, id, (), |env, rt| rt.finish_scan(env, generation, data))
            })
        })
    }
    pub fn message(&self, env: &mut Env, s: &str) -> Result<()> {
        launch::toast(env, &self.host.activity, s)
    }
    fn refresh_hardware(&mut self, env: &mut Env) -> Result<()> {
        let epoch = self.life.epoch;
        self.life.invalidate_hardware();
        let generation = self.life.hw_generation;
        let audio_generation = self.life.audio_generation;
        let network_generation = self.life.network_generation;
        let id = self.host.id;
        let context = self.host.context.clone();
        let main = self.host.main.clone();
        self.host.worker.post(env, move |env| {
            let hw = hardware::snapshot(env, &context);
            main.post(env, move |env| {
                Runtime::with(env, id, (), |env, rt| {
                    if !rt.life.visible_at(epoch) || rt.life.hw_generation != generation {
                        return Ok(());
                    }
                    let mut hw = hw;
                    // A network callback supersedes only the network reading. Dropping the
                    // whole startup snapshot leaves battery and controller status unknown.
                    if rt.life.network_generation != network_generation {
                        hw.network = rt.h.hw.network;
                    }
                    if rt.life.audio_generation != audio_generation {
                        // Preserve fresher volume/mute state from an intervening audio broadcast
                        // without discarding unrelated battery, network, or permission updates.
                        hw.volume = rt.h.hw.volume;
                        hw.muted = rt.h.hw.muted;
                    }
                    if let Some(c) = &rt.session.companion {
                        hw.brightness = c.light.percent();
                    }
                    let write_changed = rt.h.hw.write_settings != hw.write_settings;
                    let changed = hw != rt.h.hw;
                    if changed {
                        rt.h.hw = hw;
                    }
                    if rt.host.role == 0
                        && rt.life.active
                        && rt.library.scan_access != rt.h.hw.file_access
                    {
                        rt.scan(env)?;
                    }
                    if changed {
                        if rt.pages.open() {
                            rt.pages.refresh(&rt.h);
                        }
                        if write_changed && rt.host.role == 1 {
                            rt.lower_state(env, rt.life.active)?;
                        }
                        rt.redraw(env)?;
                    }
                    Ok(())
                })
            })
        })
    }
    fn status_tick(&self, env: &mut Env) -> Result<()> {
        let epoch = self.life.epoch;
        let id = self.host.id;
        // Clocks are minute-granular. The lower display schedules elapsed
        // time itself, and brightness changes have their own observer.
        let wait = (60000 - self.h.wall_time.rem_euclid(60000)).clamp(1000, 10000);
        self.host.main.delay(env, wait, move |env| {
            Runtime::with(env, id, (), |env, rt| {
                if !rt.life.visible_at(epoch) {
                    return Ok(());
                }
                rt.h.wall_time = wall();
                rt.audio_state(env);
                rt.sync_music(env);
                rt.refresh_hardware(env)?;
                if rt.access_changed() {
                    rt.check_management(env)?;
                }
                if rt.host.role == 1 {
                    rt.lower_tick(env)?;
                }
                rt.status_tick(env)
            })
        })
    }
    fn publish_after_enter(&self, env: &mut Env, wait: i64) -> Result<()> {
        let (id, epoch) = (self.host.id, self.life.epoch);
        self.host.main.delay(env, wait, move |env| {
            Runtime::with(env, id, (), |env, rt| {
                if rt.life.visible_at(epoch) {
                    for surface in rt.rig.displays.iter_mut().flatten() {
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
        let post = match event {
            Start => self.on_start(env)?,
            Resume => self.on_resume(env)?,
            Pause => self.on_pause(env)?,
            Stop => self.on_stop(env)?,
            WindowFocus(active) => {
                if active {
                    window::immersive(env, &self.host.activity)?;
                } else {
                    self.input.pad.reset();
                }
                PostAction::Changed
            }
            Configuration => {
                self.h.hw = hardware::snapshot(env, &self.host.activity);
                self.life.invalidate_hardware();
                if let Some(primary) = self.rig.displays[0].as_mut() {
                    primary.metrics = window::metrics(env, &self.host.activity)?.0;
                }
                self.relayout();
                PostAction::Changed
            }
            Intent(data) if self.host.role == 0 => {
                self.receive_home(env, data)?;
                PostAction::Changed
            }
            Back => {
                if self.forms.editor.is_some() {
                    self.stop_edit(env)?;
                } else {
                    self.dispatch_key(env, Key::Cancel, false)?;
                }
                PostAction::Changed
            }
            Displays if self.life.visible && self.host.role == 0 => self.on_displays(env)?,
            Displays => PostAction::None,
            Layout(id) => self.on_layout(env, id)?,
            AudioFocus(value) => {
                self.focus_change(env, value);
                PostAction::None
            }
            Playback => {
                self.audio_state(env);
                self.sync_music(env);
                PostAction::None
            }
            Entered => {
                self.publish_after_enter(env, 34)?;
                PostAction::None
            }
            Brightness => {
                if self.life.visible {
                    self.lower_tick(env)?;
                    PostAction::Redraw
                } else {
                    PostAction::None
                }
            }
            Broadcast(data) => {
                self.broadcast(env, data)?;
                PostAction::None
            }
            Network => {
                if self.life.visible {
                    self.h.hw.network =
                        hardware::network(env, &self.host.activity).unwrap_or_else(|_| {
                            clear(env);
                            Default::default()
                        });
                    self.life.network_generation = self.life.network_generation.wrapping_add(1);
                    PostAction::Redraw
                } else {
                    PostAction::None
                }
            }
            Save(data) => {
                self.save(env, data)?;
                PostAction::Changed
            }
            Trim => self.on_trim(env)?,
            Intent(_) | Destroy => PostAction::Changed,
        };
        match post {
            PostAction::None => Ok(()),
            PostAction::Redraw => self.redraw(env),
            PostAction::Changed => self.changed(env),
        }
    }
    fn on_start(&mut self, env: &mut Env) -> Result<PostAction> {
        self.life.visible = true;
        if self.host.role == 0 {
            self.attach_with_redraw(env, false)?;
            if let Some(notice) = self.h.prefs.take_recovery_notice() {
                self.message(env, notice)?;
            }
            self.restore_view();
        }
        self.life.epoch += 1;
        self.status_tick(env)?;
        for d in self.rig.displays.iter_mut().flatten() {
            d.surface.entering();
        }
        // Some OEMs skip onEnterAnimationComplete for disabled transitions.
        self.publish_after_enter(env, 900)?;
        self.publish_artwork();
        Ok(PostAction::Redraw)
    }
    fn on_resume(&mut self, env: &mut Env) -> Result<PostAction> {
        self.life.active = true;
        if self.host.role == 0 {
            self.return_home(env)?;
            if self.h.b.loaded() {
                self.sync_trophies(env, false)?;
            }
            self.check_management(env)?;
        }
        self.life.resume_at = self.h.now;
        self.refresh_hardware(env)?;
        if self.host.role == 1 {
            self.lower_tick(env)?;
            self.lower_state(env, true)?;
        }
        // Defer AudioManager IPC and SoundPool warmup until after the first
        // frame renders so hot returns stay off the critical path.
        let id = self.host.id;
        let epoch = self.life.epoch;
        if let Err(e) = self.host.main.delay(env, 16, move |env| {
            Runtime::with(env, id, (), |env, rt| {
                if rt.life.visible_at(epoch) && rt.life.active {
                    rt.audio_state(env);
                    rt.sync_audio(env);
                }
                Ok(())
            })
        }) {
            report(env, &format!("Audio warmup schedule: {e}"));
        }
        self.publish_artwork();
        self.sync_editor(env)?;
        self.sync_video(env);
        self.update_score();
        self.refresh_packages(env)?;
        if self.pages.open() {
            self.pages.refresh(&self.h);
        }
        self.persist(env)?;
        Ok(PostAction::Redraw)
    }
    fn on_pause(&mut self, env: &mut Env) -> Result<PostAction> {
        self.life.active = false;
        if self.host.role == 1 {
            self.commit_light(env)?;
            self.lower_state(env, false)?;
        }
        if self.host.role == 0 {
            self.h.b.remember_home(&mut self.h.prefs);
            self.session.games.generation += 1;
            if self.session.games.pause(&mut self.h) {
                self.stop_companion(env, true)?;
            }
        }
        self.cancel_touch();
        self.input.pad.reset();
        Ok(PostAction::Changed)
    }
    fn on_stop(&mut self, env: &mut Env) -> Result<PostAction> {
        self.life.visible = false;
        // A Presentation outlives its owner unless dismissed. Leaving
        // it up can steal focus from the game or a new default Home.
        self.rig.close_secondary(env);
        self.rig.discard_layers(env);
        // Keep a tiny working set for fast hot returns (< 5 s), then
        // release everything else once truly settled in the background.
        self.rig
            .images
            .release_background(graphics::cache::BACKGROUND_BYTES);
        self.rig.images.recycle_retired(env);
        for d in self.rig.displays.iter_mut().flatten() {
            d.surface.entering();
        }
        if self.host.role == 1 {
            let finishing = call!(env, &*self.host.activity, "isFinishing", "()Z")?.z()?;
            self.flush_play(env, finishing)?;
        }
        self.sync_music(env);
        self.life.epoch += 1;
        purge_memory(false);
        let id = self.host.id;
        let epoch = self.life.epoch;
        if let Err(e) = self.host.main.delay(env, 5000, move |env| {
            Runtime::with(env, id, (), |env, rt| {
                if !rt.life.visible && rt.life.epoch == epoch {
                    rt.rig.discard_layers(env);
                    rt.rig.images.clear_background();
                    rt.rig.images.recycle_retired(env);
                    rt.rig.pens.trim_caches();
                    rt.session.sound.close(env);
                    purge_memory(true);
                }
                Ok(())
            })
        }) {
            report(env, &format!("Background trim schedule: {e}"));
        }
        Ok(PostAction::Changed)
    }
    fn on_displays(&mut self, env: &mut Env) -> Result<PostAction> {
        let selected = window::choose(env, &self.host.activity)?.map(|(_, id)| id);
        self.h.info.physical = selected.is_some();
        let expected = selected.filter(|_| {
            !self.session.games.lower_open && !self.h.prefs.flag("singleScreen", false)
        });
        if expected != self.rig.displays[1].as_ref().map(|d| d.id) {
            self.attach(env)?;
        }
        Ok(PostAction::Changed)
    }
    fn on_trim(&mut self, env: &mut Env) -> Result<PostAction> {
        if self.life.visible {
            self.rig.images.prune(graphics::cache::TRIM_BYTES);
            self.rig.images.recycle_retired(env);
            self.rig.pens.trim_caches();
            purge_memory(false);
        } else {
            self.rig.discard_layers(env);
            self.rig.images.clear_background_aggressive();
            self.rig.images.recycle_retired(env);
            self.rig.pens.trim_caches();
            purge_memory(true);
        }
        Ok(PostAction::Changed)
    }
    fn on_layout(&mut self, env: &mut Env, id: i32) -> Result<PostAction> {
        let Some(display) = self.rig.displays.iter_mut().flatten().find(|d| d.id == id) else {
            return Ok(PostAction::None);
        };
        if !display.refresh_metrics(env)? {
            return Ok(PostAction::None);
        }
        self.relayout();
        Ok(PostAction::Changed)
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
        if !self.life.visible || w <= 0 || h <= 0 {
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
            .session
            .games
            .transition
            .as_ref()
            .is_some_and(|t| t.finished(time, self.h.hw.motion))
        {
            let outgoing = self.session.games.outgoing();
            self.session.games.transition = None;
            if outgoing {
                self.sync_audio(env);
                self.sync_video(env);
            }
        }
        if slot == self.h.grid_slot() {
            let plan = if self.life.visible
                && self.host.role == 0
                && !self.forms.sheets.open()
                && !self.pages.open()
                && self.session.games.transition.is_none()
            {
                preload::Plan::new(&self.h)
            } else {
                None
            };
            self.rig.images.prepare(plan, &self.h.b);
        }
        self.rig.images.begin_frame(slot);
        let hardware = maybe(env, |env| canvas.is_hardware_accelerated(env)).unwrap_or(false);
        if !hardware || !self.draw_layered(env, slot, &canvas, time)? {
            self.frame(env, slot, Some(&canvas), time)?;
        }
        // Keep active overlay textures pinned until the overlay redraws or hides.
        if let Some(layers) = self.rig.displays[slot]
            .as_ref()
            .and_then(|d| d.layers.as_ref())
            && !layers.overlay_images.is_empty()
        {
            self.rig.images.touch(slot, &layers.overlay_images);
        }
        self.rig.images.finish_frame();
        self.rig.images.recycle_retired(env);
        self.remember_manual(env)?;
        self.fetch_images(env)
    }
    pub fn draw_overlay_view<'a>(
        &mut self,
        env: &mut Env<'a>,
        slot: usize,
        canvas: JObject<'a>,
        time: i64,
    ) -> Result<()> {
        self.draw_overlay(env, slot, canvas, time)?;
        self.fetch_images(env)
    }
    // Android can query the next focus target as soon as an accessibility
    // action returns, before the next vsync. Refresh both trees synchronously
    // for that case without submitting a second set of drawing operations.
    pub fn publish_controls(&mut self, env: &mut Env) -> Result<()> {
        let time = now(env)?;
        for slot in 0..2 {
            if self.rig.displays[slot].is_some() {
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
        let screen = screen_id(&self.h, &self.forms.sheets, &self.pages);
        let mut frame = match canvas {
            Some(c) => Frame::new(env, c, &mut self.rig.pens, &mut self.rig.images, None),
            None => Frame::measure_only(env, &mut self.rig.pens, &mut self.rig.images),
        };
        let mut draw = Draw::new(&mut frame, panel, self.h.palette(), time, self.h.hw.motion);
        draw.show_focus = !self.forms.sheets.open();
        draw.previous_focus = self.rig.displays[slot]
            .as_ref()
            .filter(|display| display.surface.tree.screen == screen)
            .and_then(|display| display.focus);
        draw.local(0., 0., panel.scale);
        if !self.forms.sheets.covers_display(&self.h, slot)
            || self.session.companion.as_ref().is_some_and(|c| c.blank)
        {
            if let Some(c) = self.session.companion.as_mut() {
                crate::ui::companion::draw(&mut draw, &self.h, c, self.forms.sheets.open());
            } else if self.forms.sheets.open()
                && slot == self.forms.sheets.slot(&self.h)
                && slot != self.h.grid_slot()
            {
                // Secure forms may be routed to the artwork display.
                draw.background(&self.h, true);
            } else if slot != self.h.grid_slot()
                && let Some(preview) =
                    transition::preview(&self.forms.sheets, &self.session.games.snapshot, &self.h)
            {
                preview.draw(&mut draw, &self.h);
            } else if self.pages.open() {
                self.pages.draw(&mut self.h, &mut draw, slot);
            } else {
                home::library_screen(&mut draw, &mut self.h, slot);
                if !self.forms.sheets.open()
                    && let Some(v) = &self.session.games.transition
                {
                    v.draw(&mut draw, &self.h, slot);
                }
            }
        }
        if let Some(n) = self.rig.brightness_override {
            self.h.hw.brightness = n;
        }
        if !self.session.companion.as_ref().is_some_and(|c| c.blank) {
            draw.show_focus = true;
            draw.editing = self.forms.editor.as_ref().map(|edit| edit.index);
            self.forms.sheets.draw(&self.h, &mut draw, slot);
        }
        if slot == 0 && self.input.volume_until > time {
            draw.volume_hud(&self.h.hw);
        }
        // A launch can leave Home resumed on another display, with no
        // visible source tile and even with animations disabled.
        if let Some(t) = &self.session.games.transition {
            draw.after(t.remaining(time));
        }
        draw.restore();
        draw.tree.screen = screen;
        let (tree, next, focus) = (draw.tree, draw.next_frame, draw.slide);
        if canvas.is_some()
            && let (Some(editor), Some(field)) = (&mut self.forms.editor, tree.editor)
        {
            editor.reposition(env, field, panel.scale)?;
        }
        let visible = self.life.visible;
        if let Some(display) = self.display_mut(slot) {
            if canvas.is_some() {
                display.focus = focus;
            }
            // Software frames and synchronous control queries replace the layered tree.
            if let Some(layers) = &mut display.layers {
                layers.grid_tree_key = None;
                layers.content_key = None;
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
        let id = self.host.id;
        while let Some((generation, request)) = self.rig.images.next() {
            let context = self.host.context.clone();
            let main = self.host.main.clone();
            let cache = self.h.storage.cache.clone();
            let sent = self.host.images_worker.post(env, move |env| {
                let tex = match bitmap::load(env, &context, &cache, &request) {
                    Ok(t) => t,
                    Err(e) => {
                        if matches!(
                            request,
                            Image::Glyph(_) | Image::Surface(_) | Image::Portrait(_)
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
                        if let Some(redraw) = rt.rig.images.put(generation, request, tex) {
                            for (display, needed) in rt.rig.displays.iter().zip(redraw) {
                                if needed && let Some(display) = display {
                                    display.surface.invalidate(env)?;
                                    display.surface.invalidate_overlay(env)?;
                                }
                            }
                        }
                        rt.rig.images.recycle_retired(env);
                        rt.fetch_images(env)
                    })
                })
            });
            if let Err(error) = sent {
                self.rig.images.rejected(generation);
                return Err(error);
            }
        }
        Ok(())
    }
}

fn version(env: &mut Env, activity: &JObject) -> Result<String> {
    let pm = package_manager(env, activity)?;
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
            launch::start(
                env,
                &self.host.activity,
                i,
                launch::LaunchOptions {
                    request,
                    ..Default::default()
                },
            )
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
        if self.host.role != 0 || !self.life.visible {
            Foreground::Hidden
        } else if !self.life.active {
            Foreground::Paused
        } else if self.session.games.outgoing() {
            Foreground::Launching
        } else {
            Foreground::Browsing
        }
    }

    fn video_target(&self) -> Option<(&std::path::Path, usize)> {
        let h = &self.h;
        if self.foreground() != sound::Foreground::Browsing
            || !h.dual
            || self.input.touch.down
            || h.b.moving()
            // The video surface would cover the focused control's caption.
            || h.focus.upper_status.is_some()
            || self.pages.open()
            || self.forms.sheets.open()
            || !h.prefs.flag("appearance.videoSnaps", false)
        {
            return None;
        }
        let slot = 1 - h.grid_slot();
        self.rig.displays[slot].as_ref()?;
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
        before.b.navigate(Navigate::Search(filter.clone(), None));
        before.b.navigate(Navigate::Tile(9));
        pages.enter(&mut before, Page::Folders);
        pages.focus(&before, 4);
        let state = serde_json::to_string(&SavedView::capture(&before, &pages)).unwrap();
        let mut after = home(true);
        let mut restored = Pages::default();
        serde_json::from_str::<SavedView>(&state)
            .unwrap()
            .apply(&mut after, &mut restored);
        assert_eq!(after.b.filter(), &filter);
        assert_eq!(after.b.items(), before.b.items());
        assert_eq!(after.b.cursor(), 9);
        assert_eq!(restored.index(), 4);
        assert_eq!(
            restored.item().unwrap().action,
            pages.item().unwrap().action
        );
        let old = serde_json::from_str::<SavedView>(r#"[":home","sys1","[]"]"#).unwrap();
        old.apply(&mut after, &mut restored);
        assert_eq!(after.b.selected().unwrap().key, "sys1");
        assert_eq!(after.b.filter(), &Filter::default());
    }
}
