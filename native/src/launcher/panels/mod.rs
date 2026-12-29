//! Stack of transient panels. Each layer keeps its own selection, so
//! dismissing a confirmation or viewer restores the control that opened it.
use crate::{
    input::Key,
    launcher::home::{Cue, Home, Route},
    launcher::{
        interaction::{Gesture, Hit},
        layout::{ListCursor, Panel, Rows, wrap_step},
    },
    library::{media::Custom, search::Filter},
};
use std::path::PathBuf;
pub mod accounts;
pub mod documents;
pub(crate) mod draw;
mod forms;
pub use forms::Submission;
pub mod items;
pub mod quick;
pub mod search;
pub mod sessions;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ClearTarget {
    Wallpaper { upper: bool },
    Track,
    Screenshots,
}
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Document {
    Root,
    Extra,
    Screenshots,
    Track,
    Image(Custom),
    Export,
    Import,
}
pub use crate::services::account::Account;
#[derive(Debug, Clone, Eq, PartialEq)]
pub enum Form {
    Folder {
        rename: Option<String>,
        first: Option<String>,
    },
    FolderPath,
    Login(Account),
}
#[derive(Clone)]
pub struct Field {
    pub name: &'static str,
    pub value: String,
    pub secret: bool,
}
impl std::fmt::Debug for Field {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("Field")
            .field("name", &self.name)
            .field("secret", &self.secret)
            .finish_non_exhaustive()
    }
}
impl Field {
    pub(crate) const FORM_LIMIT: usize = 4096;
    pub const SIZE: f32 = 36.;
    pub const PADDING: f32 = 32.;

    fn apply_key(&mut self, key: Key, max_chars: usize, collapse_spaces: bool) -> bool {
        let c = match key {
            Key::Backspace => return self.value.pop().is_some(),
            Key::Space => ' ',
            Key::Character(c) if !c.is_control() => c,
            _ => return false,
        };
        if collapse_spaces && c == ' ' && (self.value.is_empty() || self.value.ends_with(' ')) {
            return false;
        }
        if self.value.chars().count() >= max_chars {
            return false;
        }
        self.value.push(c);
        true
    }

    // Reject an invalid paste as a unit. Truncation can silently change a password.
    pub(crate) fn replace_text(&mut self, value: String, max_chars: usize) -> bool {
        if value.chars().nth(max_chars).is_some() || value.chars().any(char::is_control) {
            return false;
        }
        self.value = value;
        true
    }

    pub fn placeholder(&self) -> &'static str {
        match self.name {
            "Search query" => "Search games, apps & folders…",
            name => name,
        }
    }

    pub fn new(name: &'static str, value: impl Into<String>) -> Self {
        Self {
            name,
            value: value.into(),
            secret: false,
        }
    }
    pub fn password(name: &'static str) -> Self {
        Self {
            secret: true,
            ..Self::new(name, "")
        }
    }
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum FolderArtChoice {
    Cover,
    Banner,
    Reset,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum CloseAllMode {
    Dismiss,
    Close,
}

#[derive(Debug, Clone, Eq, PartialEq)]
pub enum Command {
    Back,
    Submit,
    Route(Route),
    Pick(Document),
    Clear(ClearTarget),
    ToggleFavorite,
    MoveTo(String),
    Reorder,
    ReplaceTray(String),
    MoveTray(i32),
    Move,
    Hide,
    Rename,
    CreateFolder,
    MoveToNewFolder,
    ConfirmDeleteFolder,
    DeleteFolder,
    Remove,
    CustomArt,
    ResetArt,
    FolderArt,
    SetArt(FolderArtChoice),
    Emulator,
    Player(Option<String>),
    Mode,
    SetMode(crate::sessions::DualMode),
    RefreshArt,
    LaunchAgain,
    CloseGame,
    SessionMenu,
    Options,
    Gallery(usize),
    Badges,
    Quick(quick::Action),
    ResetWallpapers,
    Restore(std::sync::Arc<crate::library::prefs::Backup>),
    CloseExtra(PathBuf),
    Root(PathBuf),
    ResetRoot,
    ScreenPath,
    GrantAccess,
    Screenshots(PathBuf),
    ConfirmDisconnect(Account),
    Disconnect(Account),
    Connect(Account),
    Search(search::Action),
    Web(String),
    Activity(String),
    Session(usize),
    SessionOption(usize),
    SessionInfo(usize),
    Management,
    Suspend,
    QuitCompanion,
    CompanionFavorite,
    PlayerInfo,
    ConfirmCloseAll(CloseAllMode),
    CloseAll(CloseAllMode),
    RemoveSession(usize),
    CloseSession(usize),
}
#[derive(Debug, Clone)]
pub struct Choice {
    pub icon: &'static str,
    pub artwork: Option<String>,
    pub name: String,
    pub command: Command,
    pub active: bool,
    pub muted: bool,
    pub detail: String,
    pub value: String,
    pub disclosure: bool,
}
impl Choice {
    pub fn new(icon: &'static str, name: impl Into<String>, command: Command) -> Self {
        Self {
            icon,
            artwork: None,
            name: name.into(),
            command,
            active: false,
            muted: false,
            detail: String::new(),
            value: String::new(),
            disclosure: false,
        }
    }
    pub fn artwork(mut self, key: &str) -> Self {
        self.artwork = Some(key.into());
        self
    }
    pub fn checked(mut self, on: bool) -> Self {
        self.active = on;
        self
    }
    pub fn muted(mut self, on: bool) -> Self {
        self.muted = on;
        self
    }
    pub fn detail(mut self, s: impl Into<String>) -> Self {
        self.detail = s.into();
        self
    }
    pub fn value(mut self, s: impl Into<String>) -> Self {
        self.value = s.into();
        self
    }
    pub fn disclosure(mut self) -> Self {
        self.disclosure = true;
        self
    }
}
#[derive(Debug, Clone)]
pub struct Viewer {
    pub files: Vec<PathBuf>,
    pub page: usize,
    pub zoom: f32,
    pub x: f32,
    pub y: f32,
}
impl Viewer {
    pub fn step(&mut self, delta: i32) {
        self.page = wrap_step(self.page, delta, self.files.len());
        self.zoom = 1.;
        self.x = 0.;
        self.y = 0.;
    }
}
#[derive(Debug, Clone)]
pub enum Body {
    List,
    Message,
    Form(Form, Vec<Field>),
    Details { strip: f32 },
    Quick(quick::Controls),
    Search(search::Search),
    Viewer(Viewer),
    Article { width: f32, lines: Vec<String> },
    Activity,
    Sessions,
}
#[derive(Debug, Clone)]
pub struct Sheet {
    pub title: String,
    pub message: String,
    pub key: String,
    pub body: Body,
    pub options: Vec<Choice>,
    pub list: ListCursor,
    pub error: String,
    pub offset: f32,
}
impl Sheet {
    pub fn new(title: impl Into<String>, body: Body, options: Vec<Choice>) -> Self {
        let index = options.iter().position(|o| o.active).unwrap_or(0);
        Self {
            title: title.into(),
            message: String::new(),
            key: String::new(),
            body,
            options,
            list: ListCursor { index, first: 0 },
            error: String::new(),
            offset: 0.,
        }
    }
    pub fn list(title: impl Into<String>, options: Vec<Choice>) -> Self {
        Self::new(title, Body::List, options)
    }
    pub fn article(
        title: impl Into<String>,
        text: impl Into<String>,
        buttons: Vec<Choice>,
    ) -> Self {
        let mut sheet = Self::new(
            title,
            Body::Article {
                width: 0.,
                lines: Vec::new(),
            },
            buttons,
        );
        sheet.message = text.into();
        sheet
    }
    pub fn prompt(
        title: impl Into<String>,
        text: impl Into<String>,
        accept: &str,
        cmd: Command,
    ) -> Self {
        let mut s = Self::new(
            title,
            Body::Message,
            vec![
                Choice::new("", "Cancel", Command::Back),
                Choice::new("", accept, cmd),
            ],
        );
        s.message = text.into();
        s
    }
    pub fn info(title: impl Into<String>, text: impl Into<String>) -> Self {
        let mut s = Self::new(
            title,
            Body::Message,
            vec![Choice::new("", "Back", Command::Back)],
        );
        s.message = text.into();
        s
    }
    pub fn form(title: impl Into<String>, form: Form, fields: Vec<Field>, accept: &str) -> Self {
        Self::new(
            title,
            Body::Form(form, fields),
            vec![
                Choice::new("", "Cancel", Command::Back),
                Choice::new("", accept, Command::Submit),
            ],
        )
    }
    pub fn key(mut self, key: impl Into<String>) -> Self {
        self.key = key.into();
        self
    }
    pub fn fields(&self) -> usize {
        match &self.body {
            Body::Form(_, fields) => fields.len(),
            _ => 0,
        }
    }
    pub fn field(&self, index: usize) -> Option<&Field> {
        match &self.body {
            Body::Form(_, f) => f.get(index),
            Body::Search(s) if index == 0 => Some(&s.field),
            _ => None,
        }
    }
    pub fn field_mut(&mut self, index: usize) -> Option<&mut Field> {
        match &mut self.body {
            Body::Form(_, f) => f.get_mut(index),
            Body::Search(s) if index == 0 => Some(&mut s.field),
            _ => None,
        }
    }
    pub fn secure(&self) -> bool {
        matches!(self.body, Body::Form(Form::Login(_), _))
    }
    pub fn rows(&self, panel: Panel) -> Rows {
        Rows::choices(
            panel,
            self.options.len(),
            crate::launcher::layout::ChoiceLayout {
                width: if matches!(self.body, Body::Sessions) {
                    panel.pick(1000., 940.)
                } else {
                    panel.pick(970., 906.)
                },
                extra: if matches!(self.body, Body::Activity) {
                    86.
                } else {
                    0.
                },
                fields: false,
            },
        )
    }
    pub fn focus(&mut self, panel: Panel, index: usize) {
        let count = self.rows(panel).count;
        let len = self.options.len() + self.fields();
        self.list.reveal(index, len, count);
    }
    pub fn pan_rows(&mut self, hit: Hit, count: usize, delta: isize) {
        if !matches!(hit, Hit::List | Hit::Option(_)) {
            return;
        }
        if let Body::Search(s) = &mut self.body {
            s.list.pan(s.results.len(), count, delta);
        } else if self.list_body() {
            self.list.pan(self.options.len(), count, delta);
        }
    }
    pub fn list_body(&self) -> bool {
        matches!(self.body, Body::List | Body::Activity | Body::Sessions)
    }
}
#[derive(Debug, Clone, Eq, PartialEq)]
pub enum ResultAction {
    Command(Command, String),
    Edit(usize),
    Notice(String),
    Changed,
    Ignored,
}
#[derive(Default)]
pub struct Sheets {
    pub stack: Vec<Sheet>,
    pub serial: u64,
    pub secure_on_primary: bool,
}
impl Sheets {
    pub fn covers_display(&self, h: &Home, slot: usize) -> bool {
        slot == self.slot(h)
            && self
                .current()
                .is_some_and(|s| matches!(&s.body, Body::Viewer(v) if !v.files.is_empty()))
    }
    pub fn slot(&self, h: &Home) -> usize {
        if self.secure_on_primary && self.secure() {
            0
        } else {
            h.grid_slot()
        }
    }
    pub fn current(&self) -> Option<&Sheet> {
        self.stack.last()
    }
    pub fn current_mut(&mut self) -> Option<&mut Sheet> {
        self.stack.last_mut()
    }
    pub fn open(&self) -> bool {
        !self.stack.is_empty()
    }
    pub fn secure(&self) -> bool {
        self.stack.iter().any(Sheet::secure)
    }
    pub fn clear(&mut self) {
        self.stack.clear();
        self.serial += 1;
    }
    pub fn pop(&mut self) {
        self.stack.pop();
        self.serial += 1;
    }
    // A rescan can remove the item while Details or one of its children is open.
    pub fn close_missing_items(&mut self, h: &Home) {
        if let Some(i) = self
            .stack
            .iter()
            .position(|s| !s.key.is_empty() && h.b.entry(&s.key).is_none())
        {
            self.stack.truncate(i);
            self.serial += 1;
        }
    }
    // Back pops one level. Saving also retires the item's option lists,
    // whose labels may now be stale. Keep Details or Activity underneath.
    pub fn complete(&mut self) {
        let Some(done) = self.stack.pop() else { return };
        self.serial += 1;
        while !done.key.is_empty()
            && self
                .current()
                .is_some_and(|s| s.key == done.key && matches!(s.body, Body::List))
        {
            self.pop();
        }
    }
    pub fn replace(&mut self, h: &mut Home, s: Sheet) {
        self.pop();
        self.push(h, s);
    }
    pub fn push(&mut self, h: &mut Home, mut s: Sheet) {
        if s.list_body() {
            s.focus(h.panel(), s.list.index);
        }
        self.stack.push(s);
        self.serial += 1;
        h.sound(Cue::Confirm, 0);
    }
    pub fn back(&mut self, h: &mut Home) {
        self.pop();
        h.sound(Cue::Back, 0);
    }
    pub fn route(&mut self, h: &mut Home, route: Route) -> Option<Route> {
        let sheet = match route {
            Route::Move => items::move_options(h, h.b.selected()?),
            Route::Quick => quick::sheet(h, quick::Source::Home),
            Route::Search => search::sheet(h),
            Route::Organize | Route::Details if h.b.moving() => return None,
            Route::Organize
                if matches!(
                    h.b.surface(),
                    crate::launcher::interaction::SurfaceFocus::Tool(_)
                ) =>
            {
                return None;
            }
            Route::Organize | Route::Details => {
                let Some(e) = h.b.highlighted() else {
                    return Some(Route::Menu);
                };
                if e.is_setup() {
                    return if route == Route::Details {
                        h.launch()
                    } else {
                        Some(Route::Menu)
                    };
                }
                if route == Route::Details
                    && let Some(section) = e.setting()
                {
                    return Some(Route::Preference(section));
                }
                if e.folder() && route == Route::Details {
                    let item = e.key.clone();
                    h.open_folder(&item);
                    return None;
                }
                if route == Route::Organize {
                    items::organize(h, e)
                } else if e.app().is_some() {
                    return Some(Route::AppInfo(e.key.clone()));
                } else {
                    items::details(h, e)
                }
            }
            _ => return Some(route),
        };
        self.push(h, sheet);
        None
    }
    fn run_selected(&mut self, h: &mut Home) -> ResultAction {
        let Some(sheet) = self.current_mut() else {
            return ResultAction::Ignored;
        };
        if sheet.list.index < sheet.fields() {
            return ResultAction::Edit(sheet.list.index);
        }
        let Some(option) = sheet.options.get(sheet.list.index - sheet.fields()) else {
            return ResultAction::Ignored;
        };
        match &option.command {
            Command::Back => {
                self.back(h);
                ResultAction::Changed
            }
            cmd => ResultAction::Command(cmd.clone(), sheet.key.clone()),
        }
    }
    pub fn key(&mut self, h: &mut Home, k: Key) -> ResultAction {
        let panel = h.panel();
        let Some(sheet) = self.current_mut() else {
            return ResultAction::Ignored;
        };
        if k == Key::Cancel {
            self.back(h);
            return ResultAction::Changed;
        }
        let index = sheet.list.index;
        match &mut sheet.body {
            Body::Viewer(view) => {
                match k {
                    Key::Confirm => {
                        view.zoom = if view.zoom > 1. { 1. } else { 2. };
                        view.x = 0.;
                        view.y = 0.;
                    }
                    Key::Left | Key::Right | Key::Previous | Key::Next => view.step(k.delta()),
                    _ => {}
                }
                return ResultAction::Changed;
            }
            Body::Quick(q) => return q.key(h, k),
            Body::Search(_) => return search::key(sheet, h, k),
            Body::Details { .. } if k == Key::Details => {
                if let Some(action) = sheet
                    .options
                    .iter()
                    .find(|o| matches!(o.command, Command::Gallery(_)))
                {
                    return ResultAction::Command(action.command.clone(), sheet.key.clone());
                }
            }
            Body::Details { .. } if k == Key::Options => {
                if let Some(action) = sheet
                    .options
                    .iter()
                    .find(|o| matches!(o.command, Command::Emulator | Command::Options))
                {
                    return ResultAction::Command(action.command.clone(), sheet.key.clone());
                }
            }
            Body::Details { .. } | Body::Article { .. } if k.vertical() => {
                sheet.offset = (sheet.offset + k.delta() as f32 * 62.).max(0.);
                return ResultAction::Changed;
            }
            Body::Sessions if k == Key::Options => {
                return ResultAction::Command(Command::SessionOption(index), sheet.key.clone());
            }
            Body::Sessions if k == Key::Details => {
                return ResultAction::Command(Command::CloseSession(index), sheet.key.clone());
            }
            Body::Form(_, fields)
                if index < fields.len()
                    && matches!(k, Key::Character(_) | Key::Backspace | Key::Space) =>
            {
                return if fields[index].apply_key(k, Field::FORM_LIMIT, false) {
                    ResultAction::Changed
                } else {
                    ResultAction::Ignored
                };
            }
            _ => {}
        }
        if k == Key::Confirm {
            return self.run_selected(h);
        }
        let delta = k.delta();
        if sheet.list_body() {
            let step = if matches!(k, Key::Previous | Key::Next) {
                sheet.rows(panel).count
            } else if k.vertical() {
                1
            } else {
                0
            };
            sheet.focus(
                panel,
                index.saturating_add_signed(delta as isize * step as isize),
            );
        } else if k.arrow() {
            let fields = sheet.fields();
            if k.vertical() {
                if fields > 0 {
                    if delta > 0 {
                        if index + 1 < fields {
                            sheet.list.index += 1;
                        } else if index < fields {
                            let primary = sheet
                                .options
                                .iter()
                                .position(|o| o.command == Command::Submit)
                                .unwrap_or(0);
                            sheet.list.index = fields + primary;
                        }
                    } else {
                        sheet.list.index = index.min(fields).saturating_sub(1);
                    }
                }
            } else if index >= fields && !sheet.options.is_empty() {
                sheet.list.index = fields + wrap_step(index - fields, delta, sheet.options.len());
            }
        }
        if index != sheet.list.index {
            h.sound(Cue::Focus, delta);
        } else if k.arrow() {
            h.sound(Cue::Bump, 0);
        }
        ResultAction::Changed
    }
    pub fn hit(&mut self, h: &mut Home, hit: Hit, g: Gesture) -> ResultAction {
        let Some(sheet) = self.current_mut() else {
            return ResultAction::Ignored;
        };
        if let Body::Quick(q) = &mut sheet.body
            && hit != Hit::Shade
        {
            return q.hit(h, hit, g);
        }
        if matches!(sheet.body, Body::Search(_)) && hit != Hit::Shade {
            return search::hit(sheet, h, hit, g);
        }
        match hit {
            Hit::Shade => self.back(h),
            Hit::Hint(1) if sheet.list_body() => return self.run_selected(h),
            Hit::Hint(2) if matches!(sheet.body, Body::Sessions) => {
                return self.key(h, Key::Options);
            }
            Hit::Gallery(i) => {
                return ResultAction::Command(Command::Gallery(i), sheet.key.clone());
            }
            Hit::ClearSessions
                if matches!(sheet.body, Body::Sessions)
                    && sheet.options.len() > 1
                    && g != Gesture::Preview =>
            {
                return ResultAction::Command(
                    Command::ConfirmCloseAll(CloseAllMode::Dismiss),
                    sheet.key.clone(),
                );
            }
            Hit::CloseAllSessions
                if matches!(sheet.body, Body::Sessions)
                    && sheet.options.len() > 1
                    && g != Gesture::Preview =>
            {
                return ResultAction::Command(
                    Command::ConfirmCloseAll(CloseAllMode::Close),
                    sheet.key.clone(),
                );
            }
            Hit::CloseSession(i)
                if matches!(sheet.body, Body::Sessions)
                    && i == sheet.list.index
                    && i < sheet.options.len()
                    && g != Gesture::Preview =>
            {
                return ResultAction::Command(Command::CloseSession(i), sheet.key.clone());
            }
            Hit::Option(i) | Hit::Action(i) => {
                sheet.focus(h.panel(), i + sheet.fields());
                if matches!(sheet.body, Body::Sessions) && g == Gesture::Hold {
                    return ResultAction::Command(Command::SessionOption(i), sheet.key.clone());
                }
                if g != Gesture::Preview {
                    return self.run_selected(h);
                }
            }
            Hit::Field(i) => {
                sheet.list.index = i;
                return ResultAction::Edit(i);
            }
            Hit::List | Hit::Scroll => {
                if let Gesture::Page(delta) = g {
                    if matches!(sheet.body, Body::Details { .. } | Body::Article { .. }) {
                        sheet.offset = (sheet.offset + delta as f32 * 125.).max(0.);
                    } else if sheet.list_body() {
                        let count = sheet.rows(h.panel()).count;
                        sheet.pan_rows(hit, count, delta as isize * count as isize);
                    }
                }
            }
            Hit::Viewer | Hit::Hint(1) if matches!(sheet.body, Body::Viewer(_)) => {
                return self.key(h, Key::Confirm);
            }
            Hit::Page(delta) => {
                return self.key(h, if delta > 0 { Key::Next } else { Key::Previous });
            }
            _ => {}
        }
        ResultAction::Changed
    }
}
