//! Android lifecycle policy for launched games. Task inspection and storage
//! reads run off the UI thread. Only the current activity owns the model.

use crate::android::{runtime::Runtime, *};
use crate::library::browser::Edit;
#[cfg(test)]
use crate::library::browser::Navigate;
mod companion;
mod manager;
use crate::launcher::transition::Transition;
use crate::{
    launcher::{
        home::{Cue, Home},
        pages::{Access, Page},
        panels::{self, Body},
    },
    library::entry::{Component, Entry},
    players::intent::Intent,
    sessions::{
        history::Tracker,
        now::{CLOSE_APPS, Playing, Session},
    },
};
pub(super) use companion::finish;
use jni::JValue::Long;
use std::sync::{
    Arc,
    atomic::{AtomicU8, Ordering},
};

pub(super) enum CompanionCommand {
    Suspend,
    QuitCompanion,
    CompanionFavorite,
    PlayerInfo,
}
pub(super) enum SessionAction {
    Resume,
    Info,
    Remove,
    Options,
    Close,
}
pub(super) enum SessionCommand {
    LaunchAgain,
    Activity(String),
    Management,
    CloseGame,
    SessionMenu,
    CloseAll { confirm: bool, enhanced: bool },
    At(usize, SessionAction),
}
// Pause cancels a launch ticket, but a stop already sent to Android
// can still be running. A later launch must wait for that stop.
static LAUNCHES: jobs::Serial = jobs::Serial::new();

fn main_activity(env: &mut Env, ctx: &JObject, pkg: &str) -> Result<Option<Component>> {
    let intent = launch::intent(
        env,
        ctx,
        &Intent {
            package: pkg.into(),
            ..Default::default()
        },
    )?;
    if intent.is_null() {
        return Ok(None);
    }
    let target = call!(
        env,
        &intent,
        "getComponent",
        "()Landroid/content/ComponentName;"
    )?
    .l()?;
    if target.is_null() {
        return Ok(None);
    }
    let raw = call!(env, &target, "flattenToString", "()Ljava/lang/String;")?.l()?;
    Ok(Component::parse(&string(env, raw)?).filter(|c| c.package == pkg))
}
// A pause can be caused by the task we just focused. The worker and
// onPause must agree on whether the request left the queue.
#[derive(Default)]
struct Launch(AtomicU8);
impl Launch {
    const ACTIVE: u8 = 0;
    const QUEUED: u8 = 1;
    const CANCELLED: u8 = 2;
    fn active(&self) -> bool {
        self.0.load(Ordering::Acquire) == Self::ACTIVE
    }
    fn queue_focus(&self) {
        self.0.store(Self::QUEUED, Ordering::Release);
    }
    fn claim_focus(&self) -> bool {
        self.0
            .compare_exchange(
                Self::QUEUED,
                Self::ACTIVE,
                Ordering::AcqRel,
                Ordering::Acquire,
            )
            .is_ok()
    }
    fn cancel(&self) -> bool {
        self.0.swap(Self::CANCELLED, Ordering::AcqRel) == Self::QUEUED
    }
}

#[derive(Default)]
pub struct Games {
    pub tracker: Tracker,
    pub management: manager::State,
    manual_loading: jobs::InFlight,
    pub playing: Playing,
    pub snapshot: Vec<Session>,
    pub boot: i32,
    pub launching: bool,
    ticket: Arc<Launch>,
    pub transition: Option<Transition>,
    pub generation: u64,
    pub lower_open: bool,
    pub lower: Option<(i32, jni::objects::Global<JObject<'static>>)>,
    pub quit_on_return: Option<String>,
}
impl Games {
    pub fn outgoing(&self) -> bool {
        self.transition.as_ref().is_some_and(Transition::outgoing)
    }
    pub fn new(h: &mut Home) -> Self {
        let boot = h.hw.boot;
        let games = Self {
            boot,
            playing: Playing::load(&mut h.prefs, boot),
            tracker: Tracker::restore(&mut h.prefs, boot),
            ..Default::default()
        };
        games.sync(h);
        games
    }
    pub fn cancel_launch(&mut self) -> bool {
        self.launching = false;
        self.transition = None;
        self.ticket.cancel()
    }
    pub fn pause(&mut self, h: &mut Home) -> bool {
        let cancelled_focus = self.cancel_launch();
        if cancelled_focus {
            self.tracker.cancel(&mut h.prefs);
        } else {
            self.tracker.pause(&mut h.prefs);
        }
        cancelled_focus
    }
    pub fn sync(&self, h: &mut Home) {
        let running = self.playing.publish(&mut h.prefs);
        h.set_running(running);
    }
}
fn can_relaunch(h: &Home, session: &Session) -> bool {
    h.b.entry(&session.key)
        .is_some_and(|e| e.rom().is_some() || e.app().is_some_and(|a| a.package == session.pkg))
}
impl Runtime {
    pub fn launch_entry(&mut self, env: &mut Env, key: &str) -> Result<()> {
        if let Some(s) = self.games.playing.find(key).cloned() {
            return self.resume_session(env, s);
        }
        self.fresh(env, key)
    }
    fn preparing(&mut self, env: &mut Env, key: &str) -> Arc<Launch> {
        self.games.cancel_launch();
        self.games.transition = Some(Transition::new(key, self.h.now, false));
        self.games.ticket = Arc::default();
        self.games.launching = true;
        self.games.generation += 1;
        self.h.sound(Cue::Launch, 0);

        self.sync_audio(env);
        self.games.ticket.clone()
    }
    pub fn fresh(&mut self, env: &mut Env, key: &str) -> Result<()> {
        if self.games.launching || self.closing_sessions() {
            return Ok(());
        }
        let Some(entry) = self.h.b.entry(key).filter(|e| !e.folder()).cloned() else {
            return self.message(env, "This title is no longer available.");
        };
        let ticket = self.preparing(env, key);
        let (id, main, context) = (self.id, self.main.clone(), self.context.clone());
        let (players, cat, prefs, storage, app) = (
            self.h.installed.clone(),
            self.h.b.catalog(),
            self.h.prefs.clone(),
            self.h.storage.clone(),
            self.h.application.clone(),
        );
        let auto = self.games.management.connection.clone().filter(|_| {
            entry.rom().is_some() && prefs.flag(crate::sessions::now::AUTO_CLOSE, false)
        });
        let previous = self.games.playing.snapshot();
        LAUNCHES.post(env, move |env| {
            let result = players
                .intent(&cat, &prefs, &entry, &storage, &app)
                .map(|i| {
                    if i.component.is_none()
                        && let Some(target) =
                            maybe(env, |env| main_activity(env, &context, &i.package)).flatten()
                    {
                        Intent::main(target)
                    } else {
                        i
                    }
                })
                .map_err(|e| e.to_string())
                .and_then(|intent| {
                    let component = intent
                        .component
                        .as_ref()
                        .filter(|c| c.package != app)
                        .ok_or("Could not resolve the launch activity.")?
                        .legacy();
                    Ok((intent, component))
                });
            let closed = if let (Some(connection), Ok((i, _))) = (&auto, &result) {
                let old = previous
                    .iter()
                    .filter(|s| s.rom && s.pkg != i.package())
                    .cloned()
                    .collect::<Vec<_>>();
                crate::sessions::now::close(
                    &old,
                    &previous,
                    prefs.flag(CLOSE_APPS, true),
                    &[i.package()],
                    |pkg| ticket.active() && connection.stop(env, pkg),
                )
                .games
            } else {
                Vec::new()
            };
            let name = if entry.app().is_some() {
                entry.title.clone()
            } else {
                players.name(&cat, &prefs, &entry)
            };
            main.post(env, move |env| {
                Runtime::with(env, id, (), |env, rt| {
                    let current = ticket.active();
                    if current {
                        rt.games.launching = false;
                    }
                    for done in closed {
                        rt.games.playing.remove(&done);
                    }
                    rt.games.sync(&mut rt.h);
                    if !current {
                        rt.update_session_list();
                        return rt.changed(env);
                    }
                    if !rt.visible || !rt.active {
                        return Ok(());
                    }
                    match result {
                        Ok((i, component)) => {
                            let s = Session {
                                key: entry.key.clone(),
                                title: entry.title.clone(),
                                system: entry.label().to_owned(),
                                pkg: i.package().into(),
                                component,
                                player: name,
                                rom: entry.rom().is_some(),
                                ..Default::default()
                            };
                            rt.start_game(env, s, Some(entry), i, true)?;
                        }
                        Err(message) => rt.launch_failed(env, &message)?,
                    }
                    rt.changed(env)
                })
            })
        })
    }
    fn launch_failed(&mut self, env: &mut Env, msg: &str) -> Result<()> {
        self.games.cancel_launch();

        self.games.tracker.cancel(&mut self.h.prefs);
        self.message(env, msg)
    }
    fn resume_session(&mut self, env: &mut Env, s: Session) -> Result<()> {
        if self.games.launching
            || self.closing_sessions()
            || !self.games.playing.generation_matches(&s)
        {
            return Ok(());
        }
        let ticket = self.preparing(env, &s.key);
        let (id, main, ctx) = (self.id, self.main.clone(), self.context.clone());
        let connection = self.games.management.connection.clone();
        LAUNCHES.post(env, move |env| {
            let dead = connection
                .as_ref()
                .and_then(|p| p.alive(env, &std::collections::HashSet::from([s.pkg.clone()])))
                .is_some_and(|a| !a.contains(&s.pkg));
            let component = maybe(env, |env| main_activity(env, &ctx, &s.pkg)).flatten();
            let intent = if dead { None } else { s.resume(component) };
            main.post(env, move |env| {
                Runtime::with(env, id, (), |env, rt| {
                    if !ticket.active() {
                        return Ok(());
                    }
                    if !rt.visible || !rt.active || !rt.games.playing.generation_matches(&s) {
                        rt.games.cancel_launch();
                        return rt.changed(env);
                    }
                    rt.games.launching = false;
                    let entry = rt.h.b.entry(&s.key).cloned();
                    if let Some(intent) = intent {
                        rt.start_game(env, s, entry, intent, false)?;
                    } else {
                        rt.resume_failed(env, &s)?;
                    }
                    rt.changed(env)
                })
            })
        })
    }
    fn resume_failed(&mut self, env: &mut Env, s: &Session) -> Result<()> {
        self.games.cancel_launch();

        self.games.playing.remove(s);
        self.games.sync(&mut self.h);
        self.update_session_list();
        if can_relaunch(&self.h, s) {
            self.fresh(env, &s.key)
        } else {
            self.message(env, "Could not resume this session.")
        }
    }
    fn start_game(
        &mut self,
        env: &mut Env,
        mut s: Session,
        entry: Option<Entry>,
        intent: Intent,
        fresh: bool,
    ) -> Result<()> {
        let clock = now(env)?;
        let timestamp = wall();
        let mut companion = false;
        if let Some(e) = &entry {
            let id = self.games.tracker.begin(
                &mut self.h.prefs,
                e,
                crate::sessions::history::Clock {
                    uptime_ms: clock,
                    wall_ms: timestamp,
                    boot_count: self.games.boot,
                },
            );
            companion = self.start_companion(env, e, id);
        }
        if s.task_id().is_some()
            && !fresh
            && let Some(provider) = self.games.management.connection.clone()
        {
            let id = self.id;
            let main = self.main.clone();
            self.games.launching = true;
            let ticket = self.games.ticket.clone();
            ticket.queue_focus();
            self.games.playing.suspend(&s.key, timestamp);
            self.games.sync(&mut self.h);
            self.pages.close();
            self.sheets.clear();
            let queued = LAUNCHES.post(env, move |env| {
                if !ticket.claim_focus() {
                    return Ok(());
                }
                let focused = provider.focus(env, &s);
                main.post(env, move |env| {
                    Runtime::with(env, id, (), |env, rt| {
                        if !ticket.active() {
                            return Ok(());
                        }
                        rt.games.launching = false;
                        if !focused
                            && rt.active
                            && rt.visible
                            && rt.games.playing.generation_matches(&s)
                            && !rt.launch_target(env, &intent, &s)
                        {
                            rt.stop_companion(env, true)?;
                            rt.games.tracker.cancel(&mut rt.h.prefs);
                            rt.resume_failed(env, &s)?;
                        }
                        rt.changed(env)
                    })
                })
            });
            if queued.is_err() {
                self.stop_companion(env, true)?;
                return self.launch_failed(env, "Could not queue this game. Please try again.");
            }
            return Ok(());
        }
        let started = self.launch_target(env, &intent, &s);
        if !started {
            self.stop_companion(env, true)?;
            self.games.tracker.cancel(&mut self.h.prefs);
            if !fresh {
                return self.resume_failed(env, &s);
            }
            return self.launch_failed(
                env,
                &format!(
                    "Could not start {}. Check the app and folder permissions.",
                    s.player
                ),
            );
        }
        self.pages.close();
        self.sheets.clear();
        s.started_ms = timestamp;
        s.suspended_ms = timestamp;
        s.companion = companion;
        if fresh && s.rom {
            self.h.prefs.set(format!("play/{}", s.key), timestamp);
            self.refresh_stats(&s.key);
        }
        self.games.playing.launch(s, fresh);
        self.games.sync(&mut self.h);
        Ok(())
    }
    fn launch_target(&self, env: &mut Env, intent: &Intent, s: &Session) -> bool {
        let display = s.display_id().unwrap_or_default();
        let launch = |env: &mut Env, display| {
            maybe(env, |env| {
                launch::start(
                    env,
                    &self.activity,
                    intent,
                    launch::LaunchOptions {
                        display: Some(display),
                        request: None,
                        fade: s.rom && self.h.hw.motion,
                    },
                )
            })
            .unwrap_or(false)
        };
        launch(env, display) || display != 0 && launch(env, 0)
    }
    pub fn refresh_stats(&mut self, key: &str) {
        self.h.b.edit(&mut self.h.prefs, Edit::RefreshStats(key));
    }
    pub fn return_home(&mut self, env: &mut Env) -> Result<()> {
        self.stop_companion(env, true)?;
        let up = now(env)?;
        let time = wall();
        let quit = self.games.quit_on_return.take();
        let Some(key) = self.games.tracker.return_home(
            &mut self.h.prefs,
            crate::sessions::history::Clock {
                uptime_ms: up,
                wall_ms: time,
                boot_count: self.games.boot,
            },
        ) else {
            return Ok(());
        };
        self.games.transition = Some(Transition::new(&key, up, true));
        self.games.playing.suspend(&key, time);
        self.games.sync(&mut self.h);
        self.refresh_stats(&key);
        if quit.as_ref() == Some(&key) {
            self.session_action(env, SessionCommand::CloseGame, &key)?;
        }
        Ok(())
    }
    pub fn activity_log(&mut self, env: &mut Env) -> Result<()> {
        let zone = static_call!(
            env,
            "java/util/TimeZone",
            "getDefault",
            "()Ljava/util/TimeZone;"
        )?
        .l()?;
        let sheet = panels::sessions::activity(&self.h, |t| {
            maybe(env, |e| call!(e, &zone, "getOffset", "(J)I", Long(t))?.i()).unwrap_or(0) / 60000
        });
        self.sheets.push(&mut self.h, sheet);
        Ok(())
    }
    pub fn now_playing(&mut self, env: &mut Env, selected: usize) -> Result<()> {
        self.games.snapshot = self.games.playing.snapshot();
        if self.games.snapshot.is_empty() {
            return self.message(env, "No suspended games right now.");
        }
        let sheet = panels::sessions::list(&self.games.snapshot, selected, wall());
        self.sheets.push(&mut self.h, sheet);
        Ok(())
    }
    pub fn sessions_changed(&mut self, env: &mut Env, index: usize) -> Result<()> {
        self.games.sync(&mut self.h);
        let list = self
            .sheets
            .stack
            .iter()
            .any(|s| matches!(s.body, Body::Sessions));
        self.sheets.clear();
        if list && !self.games.playing.is_empty() {
            self.now_playing(env, index)?;
        }
        Ok(())
    }
    pub(super) fn session_action(
        &mut self,
        env: &mut Env,
        command: SessionCommand,
        key: &str,
    ) -> Result<()> {
        use SessionCommand::*;
        let enhanced = self.h.info.access == Access::Ready;
        match command {
            LaunchAgain => {
                self.sheets.clear();
                self.fresh(env, key)?;
            }
            Activity(key) => {
                if let Some(e) = self.h.b.entry(&key) {
                    let sheet = if e.rom().is_some() {
                        panels::items::details(&self.h, e)
                    } else {
                        panels::items::organize(&self.h, e)
                    };
                    self.sheets.push(&mut self.h, sheet);
                } else {
                    self.message(env, "This title is no longer in your library.")?;
                }
            }
            Management => {
                self.sheets.clear();
                self.pages.enter(&mut self.h, Page::Access);
            }
            CloseAll {
                confirm,
                enhanced: allowed,
            } => {
                if !confirm {
                    let sheet = panels::sessions::close_all(
                        &self.games.snapshot,
                        panels::sessions::CloseOptions {
                            enhanced: allowed,
                            apps: self.h.prefs.flag(CLOSE_APPS, true),
                        },
                    );
                    self.sheets.push(&mut self.h, sheet);
                } else if !allowed {
                    let t = elapsed(env)?;
                    for session in &self.games.snapshot {
                        self.games.playing.dismiss(session, t);
                    }
                    self.sessions_changed(env, 0)?;
                } else {
                    let snapshot = self.games.snapshot.clone();
                    return self.close_sessions(env, snapshot, 0);
                }
            }
            CloseGame | SessionMenu => {
                self.games.snapshot = self.games.playing.snapshot();
                if let Some(i) = self.games.snapshot.iter().position(|s| s.key == key) {
                    let action = if matches!(command, CloseGame) {
                        SessionAction::Close
                    } else {
                        SessionAction::Options
                    };
                    return self.session_action(env, At(i, action), key);
                }
                self.sheets.complete();
                self.message(env, "Session is no longer available.")?;
            }
            At(i, action) => {
                let Some(s) = self.games.snapshot.get(i).cloned() else {
                    return Ok(());
                };
                if !self.games.playing.generation_matches(&s) {
                    self.sessions_changed(env, i)?;
                } else {
                    match action {
                        SessionAction::Resume => self.resume_session(env, s)?,
                        SessionAction::Close if enhanced => {
                            return self.close_sessions(env, vec![s], i);
                        }
                        SessionAction::Options | SessionAction::Close => {
                            let sheet = panels::sessions::options(
                                &s,
                                i,
                                panels::sessions::SessionOptions {
                                    enhanced,
                                    live: self.h.b.entry(&s.key).is_some(),
                                    count: self.games.snapshot.len(),
                                },
                            );
                            self.sheets.push(&mut self.h, sheet);
                        }
                        SessionAction::Info => {
                            let settings = Intent::uri(
                                "android.settings.APPLICATION_DETAILS_SETTINGS",
                                format!("package:{}", s.pkg),
                            );
                            if !self.external(env, &settings, None)? {
                                self.message(env, "App settings are unavailable.")?;
                            }
                        }
                        SessionAction::Remove => {
                            self.games.playing.dismiss(&s, elapsed(env)?);
                            self.sessions_changed(env, i)?;
                        }
                    }
                }
            }
        }
        self.changed(env)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        input::Key,
        launcher::interaction::{Hit, status},
        testing::{home, tree},
    };

    #[test]
    fn pausing_before_focus_dispatch_cannot_create_playtime() {
        for dispatched in [false, true] {
            let mut h = home(true);
            let mut games = Games::default();
            let entry = h.b.games().next().unwrap();
            games.tracker.begin(
                &mut h.prefs,
                entry,
                crate::sessions::history::Clock {
                    uptime_ms: 200,
                    wall_ms: 300,
                    boot_count: 3,
                },
            );
            games.ticket.queue_focus();
            if dispatched {
                assert!(games.ticket.claim_focus());
            }
            assert_eq!(games.pause(&mut h), !dispatched);
            assert!(!games.ticket.claim_focus());
            assert!(!games.ticket.active());
            let mut restored = Tracker::restore(&mut h.prefs, 3);
            assert_eq!(
                restored
                    .return_home(
                        &mut h.prefs,
                        crate::sessions::history::Clock {
                            uptime_ms: 12_000,
                            wall_ms: 12_100,
                            boot_count: 3
                        }
                    )
                    .is_some(),
                dispatched
            );
        }
    }

    #[test]
    fn a_dead_external_session_can_restart_only_a_known_game_or_app() {
        let h = home(false);
        let mut session = Session {
            key: h.b.games().next().unwrap().key.clone(),
            origin: crate::sessions::now::SessionOrigin::External {
                task_id: None,
                display_id: None,
                last_active_ms: 0,
            },
            rom: true,
            ..Default::default()
        };
        assert!(can_relaunch(&h, &session));
        session.key = "missing".into();
        assert!(!can_relaunch(&h, &session));
        session.key = h.b.app_keys()[0].clone();
        assert!(!can_relaunch(&h, &session));
        session.pkg =
            h.b.entry(&session.key)
                .unwrap()
                .app()
                .unwrap()
                .package
                .clone();
        assert!(can_relaunch(&h, &session));
    }

    #[test]
    fn closing_the_last_session_restores_tray_focus_before_the_artwork_redraws() {
        let mut h = home(true);
        h.prefs.set("swap", true);
        h.refresh_layout();
        let mut games = Games::default();
        assert!(games.playing.launch(
            Session {
                key: h.b.app_keys()[0].clone(),
                title: "App 0".into(),
                pkg: "net.example.app0".into(),
                ..Session::default()
            },
            true
        ));
        games.sync(&mut h);
        h.b.navigate(Navigate::Tile(h.b.items_count() - 1));
        tree(&mut h, 1);
        h.key(Key::Down, false);
        let tray = tree(&mut h, 0).active().unwrap().hit;
        h.key(Key::Down, false);
        for _ in 0..4 {
            if h.focus.status == Some(status::PLAYING) {
                break;
            }
            h.key(Key::Right, false);
        }
        assert_eq!(
            tree(&mut h, 1).active().unwrap().hit,
            Hit::Status(status::PLAYING)
        );
        let session = games.playing.snapshot().pop().unwrap();
        assert!(games.playing.remove(&session));
        games.sync(&mut h);
        assert_eq!(tree(&mut h, 0).active().map(|n| n.hit), Some(tray));
        assert!(tree(&mut h, 1).active().is_none());
    }
}
