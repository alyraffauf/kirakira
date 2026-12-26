//! Route touch, controller and accessibility events from the active surface.
mod documents;
mod editor;
mod sheets;
use crate::android::{runtime::Runtime, *};
use crate::{
    input::Key,
    launcher::{
        dispatch::{HostEffect as E, Input, dispatch},
        home::{Cue, Route},
        pages::Link,
        panels::{self, ResultAction},
    },
    players::intent::Intent,
    ui::*,
};
pub(super) use documents::SavedMedia;
pub(super) use editor::Editor;
impl Runtime {
    pub fn dispatch_key(&mut self, env: &mut Env, k: Key, repeat: bool) -> Result<()> {
        if self.editor.is_some() {
            self.editing_key(env, k, true)?;
            return Ok(());
        }
        self.h.now = now(env)?;
        self.h.focus.touch_at = None;
        if self.h.dragging() {
            self.cancel_touch();
            return self.changed(env);
        }
        if !self.sheets.open() && self.companion.is_some() {
            return self.companion_key(env, k);
        }
        self.dispatch(env, Input::Key(k, repeat))
    }
    pub fn activate(
        &mut self,
        env: &mut Env,
        slot: usize,
        hit: Hit,
        gesture: Gesture,
        accessibility: bool,
    ) -> Result<()> {
        self.h.now = now(env)?;
        if let Some(c) = self.companion.as_mut() {
            c.light.wake(self.h.now);
            if c.blank || !self.sheets.open() {
                return self.companion_hit(env, hit, gesture);
            }
        }
        if self.sheets.open() {
            if self.editor.is_some() {
                self.stop_edit(env)?;
            }
            let result = self.sheets.hit(&mut self.h, hit, gesture);
            return self.handle(env, result);
        }
        if self.pages.open() {
            let output = self.pages.hit(&mut self.h, hit, gesture);
            return self.dispatch(env, Input::Output(output));
        }
        if slot != self.h.grid_slot()
            && let Hit::Page(dir) = hit
        {
            self.h.step_artwork(dir);
            return self.changed(env);
        }
        let route = self.h.activate(hit, gesture, accessibility);
        self.route(env, route)
    }
    pub fn right_stick(&mut self, env: &mut Env, delta: i32) -> Result<()> {
        self.h.now = now(env)?;
        self.h.focus.touch_at = None;
        if self.h.dragging() {
            self.cancel_touch();
            return self.changed(env);
        }
        if self.sheets.open() {
            return self.dispatch_key(env, if delta > 0 { Key::Down } else { Key::Up }, false);
        }
        self.dispatch(env, Input::Scroll(delta))
    }
    pub fn route(&mut self, env: &mut Env, route: Option<Route>) -> Result<()> {
        self.dispatch(env, Input::Route(route))
    }
    pub fn handle(&mut self, env: &mut Env, action: ResultAction) -> Result<()> {
        self.dispatch(env, Input::Action(action))
    }
    fn dispatch(&mut self, env: &mut Env, input: Input) -> Result<()> {
        match dispatch(
            &mut self.h,
            &mut self.sheets,
            &mut self.pages,
            &mut self.pad,
            input,
        ) {
            E::Changed => {}
            E::QuickOpened => self.volume_until = 0,
            E::Finish => {
                if !self.h.hw.home || !call!(env, &*self.activity, "isTaskRoot", "()Z")?.z()? {
                    window::finish(env, &self.activity)?;
                } else {
                    self.h.sound(Cue::Bump, 0);
                }
            }
            E::Swap => {
                if self.h.dual {
                    self.h.clear_focus();
                    self.h.prefs.set("swap", !self.h.swapped());
                    self.h.refresh_layout();
                    self.h.sound(Cue::Toggle, 0);
                } else {
                    self.h.sound(Cue::Bump, 0);
                }
            }
            E::Density => {
                let message = env.new_string(format!("Grid size: {}", self.h.density.label()))?;
                if let Some(d) = self.displays[self.h.grid_slot()].as_ref() {
                    call!(
                        env,
                        &*d.surface.view,
                        "announceForAccessibility",
                        "(Ljava/lang/CharSequence;)V",
                        obj(&message)
                    )?;
                }
            }
            E::Access => self.request_access(),
            E::Choose => return self.setup_folders(env),
            E::Scan => self.scan(env)?,
            E::AppInfo(key) => {
                if let Some(app) = self.h.b.entry(&key).and_then(|e| e.app()) {
                    let intent = Intent::uri(
                        "android.settings.APPLICATION_DETAILS_SETTINGS",
                        format!("package:{}", app.package),
                    );
                    if !self.external(env, &intent, None)? {
                        self.message(env, "App settings are unavailable.")?;
                    }
                }
            }
            E::Launch(key) => self.launch_entry(env, &key)?,
            E::Playing => self.now_playing(env, 0)?,
            E::ActivityLog => self.activity_log(env)?,
            E::Link(link) => match link {
                Link::Activity | Link::Prompt(_) => unreachable!("handled by launcher dispatch"),
                Link::Manage => return self.setup_management(env),

                Link::Displays => self.attach(env)?,
                Link::Brightness => return self.quick_action(env, panels::quick::Action::Link),
                Link::Roots => return self.setup_folders(env),
                Link::Import | Link::Export => {
                    return self.document(
                        env,
                        if link == Link::Import {
                            crate::launcher::panels::Document::Import
                        } else {
                            crate::launcher::panels::Document::Export
                        },
                    );
                }
                Link::Android | Link::HomeApp => {
                    let action = if link == Link::Android {
                        "android.settings.SETTINGS"
                    } else {
                        "android.settings.HOME_SETTINGS"
                    };
                    if !self.external(env, &Intent::action(action), None)? {
                        self.message(env, "Android settings are unavailable.")?;
                    }
                }
                Link::Retro | Link::SteamGrid | Link::ScreenScraper | Link::Disconnect => {
                    return self.profile_link(env, link);
                }
                Link::Sync => {
                    self.sync_trophies(env, true)?;
                }
                Link::Update => return self.check_updates(env),
                Link::RefreshSound => self.sync_music(env),
                Link::Scrape => return self.scrape(env, None),
            },
            E::Quick(a) => return self.quick_action(env, a),
            E::Submit => return self.submit(env),
            E::RefreshArt(key) => return self.scrape(env, Some(&key)),
            E::Disconnect(account) => return self.disconnect(env, account),
            E::Connect(account) => return self.open_login(env, account),
            E::Badges(key) => return self.view_badges(env, &key),
            E::Web(url) => return self.open_release(env, &url),
            E::Companion(command, key) => return self.companion_command(env, command, &key),
            E::Session(command, key) => return self.session_action(env, command, &key),
            E::Document(command, key) => return self.document_action(env, command, &key),
            E::LaunchAgain(key) => {
                self.sheets.clear();
                self.fresh(env, &key)?;
            }
            E::MissingTitle => self.message(env, "This title is no longer in your library.")?,
            E::Edit(i) => return self.start_edit(env, i),
            E::Notice(text) => self.message(env, &text)?,
        }
        self.changed(env)
    }
}
