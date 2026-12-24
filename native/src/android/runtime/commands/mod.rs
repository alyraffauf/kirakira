//! Route touch, controller and accessibility events from the active surface.
mod documents;
mod editor;
mod sheets;
use crate::android::{runtime::Runtime, *};
use crate::{
    input::Key,
    launcher::{
        home::{Cue, Route},
        pages::{Link, Output, Page},
    },
    players::intent::Intent,
    ui::*,
};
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
        if self.sheets.open() {
            let result = self.sheets.key(&mut self.h, k);
            return self.handle(env, result);
        }
        if self.companion.is_some() {
            return self.companion_key(env, k);
        }
        if self.pages.open() {
            let output = self.pages.key(&mut self.h, k);
            return self.page_action(env, output);
        }
        let route = self.h.key(k, repeat);
        self.route(env, route)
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
            return self.page_action(env, output);
        }
        if slot != self.h.grid_slot()
            && let Hit::Page(dir) = hit
        {
            let b = &mut self.h.b;
            if b.tray_focused() {
                b.step_tray(dir);
            } else if b.items_count() != 0 {
                b.go((b.cursor as i32 + dir).rem_euclid(b.items_count() as i32) as usize);
            }
            self.h.focus.tool = None;
            self.h.focus.dock = None;
            self.h.sound(Cue::Focus, dir);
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
        if self.pages.open() {
            self.pages.scroll(&mut self.h, delta);
        } else {
            self.h.jump(None, delta);
        }
        self.changed(env)
    }
    pub fn route(&mut self, env: &mut Env, route: Option<Route>) -> Result<()> {
        if route == Some(Route::Quick) {
            self.volume_until = 0;
        }
        let route = route.and_then(|route| self.sheets.route(&mut self.h, route));
        if self.sheets.open() {
            self.pad.reset();
        }
        if let Some(route) = route {
            match route {
                Route::Finish => {
                    if !self.h.hw.home || !call!(env, &*self.activity, "isTaskRoot", "()Z")?.z()? {
                        window::finish(env, &self.activity)?;
                    } else {
                        self.h.sound(Cue::Bump, 0);
                    }
                }
                Route::Swap => {
                    if self.h.dual {
                        self.h.clear_focus();
                        self.h.prefs.set("swap", !self.h.swapped());
                        self.h.refresh_layout();
                        self.h.sound(Cue::Toggle, 0);
                    } else {
                        self.h.sound(Cue::Bump, 0);
                    }
                }
                Route::Density => {
                    let message =
                        env.new_string(format!("Grid size: {}", self.h.density.label()))?;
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
                Route::Access => self.request_access(),
                Route::Choose => return self.setup_folders(env),
                Route::Scan => self.scan(env)?,
                Route::AppInfo(key) => {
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
                Route::Launch(key) => self.launch_entry(env, &key)?,
                Route::Menu => self.enter(Page::Menu),
                Route::Preference(section) => self.enter(section.into()),
                Route::SystemFolders => self.enter(Page::Folders),
                Route::Quick | Route::Search | Route::Details | Route::Organize => {}
                Route::Playing => self.now_playing(env, 0)?,
            }
        }
        self.changed(env)
    }
    fn enter(&mut self, page: Page) {
        self.pad.reset();
        self.pages.enter(&mut self.h, page);
    }
    pub fn page_action(&mut self, env: &mut Env, out: Option<Output>) -> Result<()> {
        match out {
            Some(Output::Route(route)) => return self.route(env, Some(route)),
            Some(Output::Link(link)) => match link {
                Link::Activity => self.activity_log(env)?,
                Link::Manage => return self.setup_management(env),
                Link::Prompt(request) => self.sheets.prompt(&mut self.h, request),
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
                Link::RefreshImages => self.images.clear(),
                Link::Scrape => return self.scrape(env, None),
            },
            None => {}
        }
        self.changed(env)
    }
}

use crate::launcher::panels::{self, Command, ResultAction};
impl Runtime {
    pub fn handle(&mut self, env: &mut Env, action: ResultAction) -> Result<()> {
        use ResultAction as R;
        match action {
            R::Command(command, key) => {
                use Command::*;
                match command {
                    Back => self.sheets.back(&mut self.h),
                    Quick(a) => return self.quick_action(env, a),
                    Search(a) => {
                        let result = panels::search::apply(&mut self.sheets, &mut self.h, a);
                        if !self.sheets.open() {
                            self.pages.close();
                        }
                        return self.handle(env, result);
                    }
                    Route(route) => {
                        use crate::launcher::home::Route::{AppInfo, Details};
                        if !matches!(route, Details | AppInfo(_)) {
                            self.sheets.clear();
                            self.pages.close();
                        }
                        return self.route(env, Some(route));
                    }
                    Submit => return self.submit(env),
                    RefreshArt => return self.scrape(env, Some(&key)),
                    ConfirmDisconnect(account) => self
                        .sheets
                        .push(&mut self.h, panels::accounts::disconnect(account)),
                    Disconnect(account) => return self.disconnect(env, account),
                    Connect(account) => return self.open_login(env, account),
                    Badges => return self.view_badges(env, &key),
                    Web(url) => return self.open_release(env, &url),
                    Suspend | QuitCompanion | CompanionFavorite | PlayerInfo => {
                        return self.companion_command(env, command, &key);
                    }
                    LaunchAgain
                    | Activity(_)
                    | Management
                    | CloseGame
                    | SessionMenu
                    | CloseAll { .. }
                    | Session(_)
                    | SessionInfo(_)
                    | RemoveSession(_)
                    | SessionOption(_)
                    | CloseSession(_) => return self.session_action(env, command, &key),
                    Pick(_) | Clear(_) | ResetArt | ResetWallpapers | ScreenPath
                    | CloseExtra(_) | Root(_) | GrantAccess | ResetRoot | Screenshots(_)
                    | Restore(_) => return self.document_action(env, command, &key),
                    ToggleFavorite | ToggleHome | ToggleTray | ReplacePin(_) | MoveTray(_)
                    | Move | Hide | Rename | NewFolder(_) | DeleteFolder(_) | AddFolder
                    | AddTo(_) | Remove | CustomArt | FolderArt | SetArt(_) | Emulator
                    | Player(_) | Mode | SetMode(_) | Options | Gallery(_) => {
                        let result =
                            panels::items::edit(&mut self.sheets, &mut self.h, command, &key);
                        return self.handle(env, result);
                    }
                }
            }
            R::Edit(i) => return self.start_edit(env, i),
            R::Notice(text) => self.message(env, &text)?,
            R::Changed | R::Ignored => {}
        }
        self.changed(env)
    }
}
