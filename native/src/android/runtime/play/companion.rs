//! The lower activity is independent from the launcher presentation. A
//! checked owner / tracker pair is the only link between the two windows.
use crate::android::{runtime::Runtime, *};
use crate::library::browser::Edit;
use crate::{
    input::Key,
    launcher::{
        companion::{
            Action, Companion, Overlay,
            light::{self, Light},
        },
        dispatch::CompanionAction,
        panels::{self, Command, Sheet},
    },
    library::entry::Entry,
    players::intent::{Extra, Intent},
    sessions::{self, Destination},
    ui::{Gesture, Hit},
};
use jni::JValue::{Int, Long};

fn value(env: &mut Env, ctx: &JObject, key: &str) -> Result<i32> {
    let res = hardware::resolver(env, ctx)?;
    let name = env.new_string(key)?;
    static_call!(
        env,
        "android/provider/Settings$System",
        "getInt",
        "(Landroid/content/ContentResolver;Ljava/lang/String;I)I",
        obj(&res),
        obj(&name),
        Int(-1)
    )?
    .i()
}
fn levels(env: &mut Env, ctx: &JObject) -> (f32, Option<f32>) {
    let top = maybe(env, |e| value(e, ctx, "screen_brightness"))
        .filter(|n| *n >= 0)
        .unwrap_or(120);
    let bottom = light::secondary(|name| maybe(env, |e| value(e, ctx, name)));
    (light::primary(top), bottom)
}
fn number(env: &mut Env, intent: &JObject, key: &str) -> Result<i64> {
    let name = env.new_string(key)?;
    call!(
        env,
        intent,
        "getLongExtra",
        "(Ljava/lang/String;J)J",
        obj(&name),
        Long(0)
    )?
    .j()
}
pub fn finish(env: &mut Env, activity: &JObject) -> Result<()> {
    call!(env, activity, "finishAndRemoveTask", "()V")?;
    Ok(())
}
impl Runtime {
    pub fn start_companion(&mut self, env: &mut Env, e: &Entry, id: u64) -> bool {
        if !self.h.dual
            || !self.h.prefs.flag("companion", true)
            || sessions::uses_both(&self.h.prefs, e)
        {
            return false;
        }
        let Some(display) = self.rig.displays[1]
            .as_ref()
            .map(|d| d.id)
            .filter(|&v| v != 0)
        else {
            return false;
        };
        let mut intent = launch::activity(&self.h.application, "Companion");
        intent.flags |= 0x8000;
        intent
            .extras
            .insert("owner".into(), Extra::Long(self.host.id.into()));
        intent
            .extras
            .insert("trackerId".into(), Extra::Long(id as i64));
        let started = maybe(env, |env| {
            launch::start(
                env,
                &self.host.activity,
                &intent,
                launch::LaunchOptions::on_display(display),
            )
        })
        .unwrap_or(false);
        if started {
            self.rig.close_secondary(env);
            self.session.games.lower_open = true;
        }
        started
    }
    pub fn stop_companion(&mut self, env: &mut Env, reattach: bool) -> Result<()> {
        if let Some((_, other)) = self.session.games.lower.take() {
            maybe(env, |e| finish(e, &other));
        }
        if std::mem::take(&mut self.session.games.lower_open) && reattach && self.life.visible() {
            self.attach(env)?;
        }
        Ok(())
    }
    pub fn unbind_companion(&mut self, env: &mut Env) {
        let Some(c) = self.session.companion.take() else {
            return;
        };
        let id = self.host.id;
        let _ = Runtime::with(env, c.owner, (), |_env, home| {
            if home
                .session
                .games
                .lower
                .as_ref()
                .is_some_and(|(lower_id, _)| *lower_id == id)
            {
                home.session.games.lower = None;
            }
            Ok(())
        });
    }
    pub fn bind_companion(&mut self, env: &mut Env) -> Result<bool> {
        if window::display_id(env, &self.host.activity)? == 0 {
            return Ok(false);
        }
        let intent = call!(
            env,
            &*self.host.activity,
            "getIntent",
            "()Landroid/content/Intent;"
        )?
        .l()?;
        let owner = number(env, &intent, "owner")? as i32;
        let tracker = number(env, &intent, "trackerId")? as u64;
        if owner <= 0 || tracker == 0 {
            return Ok(false);
        }
        let (top, bottom) = levels(env, &self.host.activity);
        Runtime::with(env, owner, false, |env, home| {
            if !home.session.games.lower_open {
                return Ok(false);
            }
            let Some((key, start)) = home.session.games.tracker.companion(tracker) else {
                return Ok(false);
            };
            let Some(session) = home.session.games.playing.find(key) else {
                return Ok(false);
            };
            if !self.h.b.bind_companion(&home.h.b, key) {
                return Ok(false);
            }
            if self.h.b.has_achievements(key) {
                self.h.info.account.clone_from(&home.h.info.account);
                self.h.book = home.h.book.for_game(key);
            }
            self.h.installed.clone_from(&home.h.installed);
            self.h.reading = false;
            self.h.info.access = home.h.info.access;
            self.h.info.provider = home.h.info.provider;
            self.session.games.management.connection =
                home.session.games.management.connection.clone();
            let lower = env.new_global_ref(&*self.host.activity)?;
            let win = window::window(env, &self.host.activity)?;
            call!(env, &win, "addFlags", "(I)V", Int(8))?;
            self.session.companion = Some(Companion {
                owner,
                tracker,
                start,
                key: key.clone(),
                running: session.pkg.clone(),
                light: Light::new(top, bottom, self.h.linked_brightness()),
                ..Default::default()
            });
            home.session.games.lower = Some((self.host.id, lower));
            Ok(true)
        })
    }
    pub(in crate::android::runtime) fn post_home(
        &self,
        env: &mut Env,
        run: impl FnOnce(&mut Env, &mut Runtime) -> Result<()> + Send + 'static,
    ) -> Result<()> {
        let Some(c) = &self.session.companion else {
            return Ok(());
        };
        let (owner, id) = (c.owner, c.tracker);
        self.host.main.post(env, move |env| {
            Runtime::with(env, owner, (), |env, home| {
                if home.session.games.tracker.companion(id).is_some() {
                    run(env, home)?;
                }
                Ok(())
            })
        })
    }
    pub fn lower_tick(&mut self, env: &mut Env) -> Result<()> {
        let Some(c) = self.session.companion.as_mut() else {
            return Ok(());
        };
        let clock = now(env)?;
        let (top, bottom) = levels(env, &self.host.activity);
        if c.light.follow(top, bottom, self.h.linked_brightness()) {
            c.light.wake(clock);
            hardware::set_window(env, &self.host.activity, c.light.window(self.life.active()))?;
        }
        self.h.hw.brightness = c.light.percent();
        let refresh = c.score_due(clock, self.forms.sheets.open());
        if clock - c.last_flushed >= 30_000 {
            c.last_flushed = clock;
            self.flush_play(env, false)?;
        }
        if refresh && self.life.visible() {
            self.refresh_companion_score(env, clock)?;
        }
        Ok(())
    }
    pub fn lower_state(&mut self, env: &mut Env, resumed: bool) -> Result<()> {
        let Some(c) = self.session.companion.as_mut() else {
            return Ok(());
        };
        hardware::set_window(env, &self.host.activity, c.light.window(resumed))?;
        if resumed && std::mem::take(&mut c.opening_app) {
            let i = launch::activity(&self.h.application, "Companion$ReturnFocus");
            maybe(env, |e| {
                launch::start(
                    e,
                    &self.host.activity,
                    &i,
                    launch::LaunchOptions::on_display(0),
                )
            });
        }
        Ok(())
    }
    pub fn flush_play(&self, env: &mut Env, finishing: bool) -> Result<()> {
        let Some(c) = self.session.companion.as_ref() else {
            return Ok(());
        };
        let tracker = c.tracker;
        let time = now(env)?;
        self.post_home(env, move |env, home| {
            let clock = crate::sessions::history::Clock {
                uptime_ms: time,
                wall_ms: wall(),
                boot_count: home.session.games.boot,
            };
            if finishing {
                if let Some(row) = home.session.games.tracker.finish(
                    &mut home.h.prefs,
                    Some(tracker),
                    clock,
                    false,
                ) {
                    home.refresh_stats(&row.key);
                    home.session.games.playing.suspend(&row.key, wall());
                    home.session.games.sync(&mut home.h);
                }
            } else {
                home.session
                    .games
                    .tracker
                    .flush(&mut home.h.prefs, tracker, clock);
            }
            home.persist(env)
        })
    }
    pub fn remember_manual(&mut self, env: &mut Env) -> Result<()> {
        if let Some(c) = &mut self.session.companion
            && c.overlay == Overlay::Manual
            && !c.blank
            && let Some((key, page)) = c.manual.remember(&mut self.h.prefs, &c.key)
        {
            self.persist(env)?;
            self.post_home(env, move |env, home| {
                home.h.prefs.set(key, page);
                home.persist(env)
            })?;
        }
        Ok(())
    }
    pub fn begin_manual(&mut self, env: &mut Env) -> Result<()> {
        let Some(c) = self.session.companion.as_mut() else {
            return Ok(());
        };
        let Some(file) = self.h.b.entry(&c.key).and_then(|e| e.art.manual.clone()) else {
            return Ok(());
        };
        if self.session.games.manual_loading.active() || c.manual.total > 0 {
            return Ok(());
        }
        let loading = self.session.games.manual_loading.start();
        let id = self.host.id;
        let main = self.host.main.clone();
        self.host.images_worker.post(env, move |env| {
            let count = if file
                .extension()
                .is_some_and(|s| s.eq_ignore_ascii_case("pdf"))
            {
                maybe(env, |e| bitmap::page_count(e, &file))
                    .unwrap_or(0)
                    .max(0) as usize
            } else {
                usize::from(file.is_file())
            };
            main.post(env, move |env| {
                Runtime::with(env, id, (), |env, rt| {
                    if let Some(c) = &mut rt.session.companion {
                        drop(loading);
                        c.manual.open(&rt.h.prefs, &c.key, count);
                    }
                    rt.redraw(env)
                })
            })
        })
    }
    fn back_to_library(&mut self, env: &mut Env, target: Option<String>, quit: bool) -> Result<()> {
        let mut intent = launch::home(&self.h.application);
        if let Some(key) = target {
            intent.string("focusKey", &key);
        }
        let start = move |env: &mut Env, activity: &JObject| {
            maybe(env, |e| {
                launch::start(e, activity, &intent, launch::LaunchOptions::on_display(0))
            })
            .unwrap_or(false)
        };
        if quit && let Some(c) = &self.session.companion {
            let key = c.key.clone();
            // Publish the quit request in the same main-thread callback as
            // the successful launch, before Home can handle Resume.
            return self.post_home(env, move |env, home| {
                if home
                    .session
                    .games
                    .lower
                    .as_ref()
                    .is_some_and(|(_, lower)| start(env, lower))
                {
                    home.session.games.quit_on_return = Some(key);
                } else {
                    home.message(env, "Could not return to Home.")?;
                }
                Ok(())
            });
        }
        if !start(env, &self.host.activity) {
            self.message(env, "Could not return to Home.")?;
        }
        Ok(())
    }
    pub fn receive_home(&mut self, env: &mut Env, data: &JObject) -> Result<()> {
        let name = env.new_string("focusKey")?;
        let raw = call!(
            env,
            data,
            "getStringExtra",
            "(Ljava/lang/String;)Ljava/lang/String;",
            obj(&name)
        )?
        .l()?;
        // Returning from a session preserves its folder, page and tray focus.
        // Only an explicit shortcut should redirect that return.
        if raw.is_null() && self.session.games.tracker.active_id().is_some() {
            return Ok(());
        }
        self.h.clear_focus();
        self.pages.close();
        self.forms.sheets.clear();
        let key = if raw.is_null() {
            String::new()
        } else {
            string(env, raw)?
        };
        self.h.select_shortcut(&key);
        Ok(())
    }
    fn shortcut(&mut self, env: &mut Env, key: String) -> Result<()> {
        let Some(e) = self.h.b.entry(&key) else {
            return Ok(());
        };
        let Some(c) = &mut self.session.companion else {
            return Ok(());
        };
        let app = e.app();
        let pkg = app.map_or("", |c| &*c.package);
        match sessions::shortcut(&c.running, pkg, sessions::uses_both(&self.h.prefs, e)) {
            Destination::Library => self.back_to_library(env, Some(key), false),
            Destination::AlreadyRunning => self.message(env, "Already on the top screen"),
            Destination::Lower => {
                let Some(app) = app else {
                    return Ok(());
                };
                let spec = Intent::main(app.clone());
                let display = window::display_id(env, &self.host.activity)?;
                if maybe(env, |e| {
                    launch::start(
                        e,
                        &self.host.activity,
                        &spec,
                        launch::LaunchOptions::on_display(display),
                    )
                })
                .unwrap_or(false)
                {
                    c.opening_app = true;
                    let key = c.key.clone();
                    let pkg = pkg.to_owned();
                    self.post_home(env, move |env, home| {
                        home.session.games.playing.record_app(&key, &pkg);
                        home.session.games.sync(&mut home.h);
                        home.persist(env)
                    })
                } else {
                    self.message(env, "Could not open this shortcut here")
                }
            }
        }
    }
}

impl Runtime {
    pub fn companion_hit(&mut self, env: &mut Env, hit: Hit, g: Gesture) -> Result<()> {
        let Some(c) = self.session.companion.as_mut() else {
            return Ok(());
        };
        let action = c.hit(&mut self.h, hit, g);
        match action {
            Action::None => (),
            Action::Home => self.back_to_library(env, None, false)?,
            Action::Favorite(key) => {
                if let Some(e) = self.h.b.entry(&key) {
                    let caption = if e.favorite {
                        "Remove from favorites"
                    } else {
                        "Add to favorites"
                    };
                    let sheet =
                        Sheet::prompt(&e.title, "", caption, Command::CompanionFavorite).key(&key);
                    self.forms.sheets.push(&mut self.h, sheet);
                }
            }
            Action::Session => {
                if let Some(e) = self.h.b.entry(&c.key) {
                    let sheet = panels::sessions::companion(&self.h, e);
                    self.forms.sheets.push(&mut self.h, sheet);
                }
            }
            Action::Quick(source) => {
                self.h.hw.brightness = c.light.percent();
                let sheet = panels::quick::sheet(&self.h, source);
                self.forms.sheets.push(&mut self.h, sheet);
            }
            Action::Shortcut(key) => self.shortcut(env, key)?,
            Action::Manual => self.begin_manual(env)?,
            Action::Badges => {
                let key = c.key.clone();
                return self.view_badges(env, &key);
            }
        }
        self.changed(env)
    }
    pub(in crate::android::runtime) fn companion_command(
        &mut self,
        env: &mut Env,
        cmd: CompanionAction,
    ) -> Result<()> {
        if let Some(c) = &self.session.companion {
            self.forms.sheets.pop();
            match cmd {
                CompanionAction::Favorite(key) => {
                    if let Some(enable) = self.h.b.toggle_companion_favorite(&key) {
                        self.post_home(env, move |env, home| {
                            if home.h.b.entry(&key).is_some_and(|e| e.favorite != enable) {
                                home.h.b.edit(&mut home.h.prefs, Edit::Favorite(&key));
                                home.h.refresh_layout();
                            }
                            home.changed(env)
                        })?;
                    }
                }
                CompanionAction::Suspend => self.back_to_library(env, None, false)?,
                CompanionAction::Quit => self.back_to_library(env, None, true)?,
                CompanionAction::PlayerInfo => {
                    let i = Intent::uri(
                        "android.settings.APPLICATION_DETAILS_SETTINGS",
                        format!("package:{}", c.running),
                    );
                    if !self.external(env, &i, None)? {
                        self.message(env, "App settings are unavailable.")?;
                    }
                }
            }
        }
        self.changed(env)
    }
    pub fn companion_key(&mut self, env: &mut Env, k: Key) -> Result<()> {
        if let Some(c) = self.session.companion.as_mut() {
            c.light.wake(self.h.now);
            if c.blank {
                c.blank = false;
            } else {
                match k {
                    Key::Cancel if c.overlay != Overlay::Playing => c.close(),
                    Key::Cancel => self.back_to_library(env, None, false)?,
                    Key::Previous | Key::Next | Key::Left | Key::Right | Key::Down | Key::Up => {
                        c.step(&mut self.h, k.delta())
                    }
                    Key::Confirm if c.overlay == Overlay::Manual => c.manual.toggle(),
                    _ => (),
                }
            }
        }
        self.changed(env)
    }
    fn linked_setting(&mut self, env: &mut Env, linked: bool) -> Result<()> {
        self.h.prefs.set("linkBrightness", linked);
        self.post_home(env, move |env, home| {
            home.h.prefs.set("linkBrightness", linked);
            home.persist(env)
        })
    }
    pub fn link_light(&mut self, env: &mut Env) -> Result<()> {
        if !self.h.hw.write_settings {
            return self.message(
                env,
                "Enable linked brightness in KiraKira Settings → Companion.",
            );
        }
        if let Some(c) = &mut self.session.companion {
            let linked = !c.light.linked;
            c.light.pending_raw_level = None;
            c.light.dragging = false;
            let (top, bottom) = levels(env, &self.host.activity);
            c.light.follow(top, bottom, linked);
            hardware::set_window(env, &self.host.activity, c.light.window(self.life.active()))?;
            self.h.hw.brightness = c.light.percent();
            self.linked_setting(env, linked)?;
        }
        Ok(())
    }
    pub fn slide_light(&mut self, env: &mut Env, n: i32) -> Result<()> {
        let Some(c) = self.session.companion.as_mut() else {
            return Ok(());
        };
        let posted = c.light.pending_raw_level.is_some();
        c.light.slide(n, self.h.now);
        self.h.hw.brightness = c.light.percent();
        hardware::set_window(env, &self.host.activity, c.light.window(self.life.active()))?;
        if c.light.pending_raw_level.is_some() && !posted {
            let id = self.host.id;
            self.host.main.delay(env, 60, move |env| {
                Runtime::with(env, id, (), |env, rt| rt.commit_light(env))
            })?;
        }
        Ok(())
    }
    pub fn commit_light(&mut self, env: &mut Env) -> Result<()> {
        let Some(c) = self.session.companion.as_mut() else {
            return Ok(());
        };
        let Some(raw) = c.light.pending_raw_level.take().filter(|_| c.light.linked) else {
            return Ok(());
        };
        if !maybe(env, |e| {
            hardware::brightness_raw(e, &self.host.activity, raw)
        })
        .unwrap_or(false)
        {
            c.light.linked = false;
            self.linked_setting(env, false)?;
            self.message(env, "Only the lower screen could be adjusted.")?;
            self.changed(env)?;
        }
        Ok(())
    }
}
