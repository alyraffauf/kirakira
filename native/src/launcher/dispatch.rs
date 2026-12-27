//! Resolve input against the topmost launcher surface. Only the final effect
//! needs a platform runtime.
use super::{
    home::{Home, Route},
    interaction::{Gesture, Hit},
    pages::{Link, Output, Page, Pages},
    panels::{self, Account, Command, ResultAction, Sheets},
};
use crate::input::{Key, Pad};

pub enum Input {
    Key(Key, bool),
    Touch(Hit, Gesture, bool),
    Scroll(i32),
    Action(ResultAction),
    Output(Option<Output>),
    Route(Option<Route>),
}

pub enum CompanionAction {
    Favorite(String),
    Suspend,
    Quit,
    PlayerInfo,
}

pub enum SessionAction {
    Management,
    ConfirmCloseAll(panels::CloseAllMode),
    CloseAll(panels::CloseAllMode),
    Current(String, SessionOp),
    At(usize, SessionOp),
}

pub enum SessionOp {
    Resume,
    Options,
    Close,
    Remove,
    Info,
}

pub enum DocumentAction {
    Pick(panels::Document),
    Clear(panels::ClearTarget),
    ResetArt(String),
    ResetWallpapers,
    ScreenPath,
    CloseExtra(std::path::PathBuf),
    Root(std::path::PathBuf),
    GrantAccess,
    ResetRoot,
    Screenshots(std::path::PathBuf),
    Restore(std::sync::Arc<crate::library::prefs::Backup>),
}

pub enum HostEffect {
    Changed,
    QuickOpened,
    Finish,
    Swap,
    Density,
    Access,
    Choose,
    Scan,
    AppInfo(String),
    Launch(String),
    Playing,
    ActivityLog,
    MissingTitle,
    Manage,
    Displays,
    Backup(panels::Document),
    SystemSettings,
    HomeSettings,
    Profile(Account),
    ConfirmDisconnect(Account),
    Sync,
    Update,
    RefreshSound,
    Scrape,
    Quick(panels::quick::Action),
    Submit,
    RefreshArt(String),
    Disconnect(Account),
    Connect(Account),
    Badges(String),
    Web(String),
    Companion(CompanionAction),
    Session(SessionAction),
    LaunchAgain(String),
    Document(DocumentAction),
    Edit(usize),
    Notice(String),
}

pub fn dispatch(
    h: &mut Home,
    sheets: &mut Sheets,
    pages: &mut Pages,
    pad: &mut Pad,
    mut input: Input,
) -> HostEffect {
    use HostEffect as E;
    loop {
        input = match input {
            Input::Touch(hit, gesture, accessibility) => {
                if sheets.open() {
                    Input::Action(sheets.hit(h, hit, gesture))
                } else if pages.open() {
                    Input::Output(pages.hit(h, hit, gesture))
                } else {
                    Input::Route(h.activate(hit, gesture, accessibility))
                }
            }
            Input::Key(k, repeat) => {
                h.focus.touch_at = None;
                if sheets.open() {
                    Input::Action(sheets.key(h, k))
                } else if pages.open() {
                    Input::Output(pages.key(h, k))
                } else {
                    Input::Route(h.key(k, repeat))
                }
            }
            Input::Scroll(delta) => {
                h.focus.touch_at = None;
                if sheets.open() {
                    Input::Key(if delta > 0 { Key::Down } else { Key::Up }, false)
                } else {
                    if pages.open() {
                        pages.scroll(h, delta);
                    } else {
                        h.jump(None, delta);
                    }
                    return E::Changed;
                }
            }
            Input::Action(ResultAction::Edit(i)) => return E::Edit(i),
            Input::Action(ResultAction::Notice(text)) => return E::Notice(text),
            Input::Action(ResultAction::Changed | ResultAction::Ignored) => return E::Changed,
            Input::Action(ResultAction::Command(command, key)) => {
                use Command::*;
                use CompanionAction as C;
                use DocumentAction as D;
                use SessionAction as S;
                use SessionOp as Op;
                match command {
                    Back => {
                        sheets.back(h);
                        return E::Changed;
                    }
                    Search(a) => {
                        let result = panels::search::apply(sheets, h, a);
                        if !sheets.open() {
                            pages.close();
                        }
                        Input::Action(result)
                    }
                    Route(route) => {
                        use super::home::Route::{AppInfo, Details};
                        if !matches!(route, Details | AppInfo(_)) {
                            sheets.clear();
                            pages.close();
                        }
                        Input::Route(Some(route))
                    }
                    ToggleFavorite | MoveTo(_) | Reorder | ReplaceTray(_) | MoveTray(_) | Move
                    | Hide | Rename | CreateFolder | MoveToNewFolder | ConfirmDeleteFolder
                    | DeleteFolder | Remove | CustomArt | FolderArt | SetArt(_) | Emulator
                    | Player(_) | Mode | SetMode(_) | Options | Gallery(_) => {
                        Input::Action(panels::items::edit(sheets, h, command, &key))
                    }
                    Activity(key) => {
                        let Some(e) = h.b.entry(&key) else {
                            return E::MissingTitle;
                        };
                        let sheet = if e.rom().is_some() {
                            panels::items::details(h, e)
                        } else {
                            panels::items::organize(h, e)
                        };
                        sheets.push(h, sheet);
                        return E::Changed;
                    }
                    ConfirmDisconnect(account) => return E::ConfirmDisconnect(account),
                    Quick(a) => return E::Quick(a),
                    Submit => return E::Submit,
                    RefreshArt => return E::RefreshArt(key),
                    Disconnect(account) => return E::Disconnect(account),
                    Connect(account) => return E::Connect(account),
                    Badges => return E::Badges(key),
                    Web(url) => return E::Web(url),
                    CompanionFavorite => return E::Companion(C::Favorite(key)),
                    Suspend => return E::Companion(C::Suspend),
                    QuitCompanion => return E::Companion(C::Quit),
                    PlayerInfo => return E::Companion(C::PlayerInfo),
                    LaunchAgain => return E::LaunchAgain(key),
                    Management => return E::Session(S::Management),
                    ConfirmCloseAll(mode) => return E::Session(S::ConfirmCloseAll(mode)),
                    CloseAll(mode) => return E::Session(S::CloseAll(mode)),
                    CloseGame => return E::Session(S::Current(key, Op::Close)),
                    SessionMenu => return E::Session(S::Current(key, Op::Options)),
                    Session(i) => return E::Session(S::At(i, Op::Resume)),
                    SessionInfo(i) => return E::Session(S::At(i, Op::Info)),
                    SessionOption(i) => return E::Session(S::At(i, Op::Options)),
                    RemoveSession(i) => return E::Session(S::At(i, Op::Remove)),
                    CloseSession(i) => return E::Session(S::At(i, Op::Close)),
                    Pick(doc) => return E::Document(D::Pick(doc)),
                    Clear(doc) => return E::Document(D::Clear(doc)),
                    ResetArt => return E::Document(D::ResetArt(key)),
                    ResetWallpapers => return E::Document(D::ResetWallpapers),
                    ScreenPath => return E::Document(D::ScreenPath),
                    CloseExtra(dir) => return E::Document(D::CloseExtra(dir)),
                    Root(path) => return E::Document(D::Root(path)),
                    GrantAccess => return E::Document(D::GrantAccess),
                    ResetRoot => return E::Document(D::ResetRoot),
                    Screenshots(path) => return E::Document(D::Screenshots(path)),
                    Restore(backup) => return E::Document(D::Restore(backup)),
                }
            }
            Input::Output(out) => match out {
                Some(Output::Route(route)) => Input::Route(Some(route)),
                Some(Output::Link(link)) => {
                    return match link {
                        Link::Prompt(request) => {
                            sheets.prompt(h, request);
                            E::Changed
                        }
                        Link::Activity => E::ActivityLog,
                        Link::Manage => E::Manage,
                        Link::Displays => E::Displays,
                        Link::Brightness => E::Quick(panels::quick::Action::Link),
                        Link::Roots => E::Choose,
                        Link::Import => E::Backup(panels::Document::Import),
                        Link::Export => E::Backup(panels::Document::Export),
                        Link::Android => E::SystemSettings,
                        Link::HomeApp => E::HomeSettings,
                        Link::Retro => E::Profile(Account::Retro),
                        Link::SteamGrid => E::Profile(Account::SteamGrid),
                        Link::ScreenScraper => E::Profile(Account::ScreenScraper),
                        Link::Disconnect => E::ConfirmDisconnect(Account::Retro),
                        Link::Sync => E::Sync,
                        Link::Update => E::Update,
                        Link::RefreshSound => E::RefreshSound,
                        Link::Scrape => E::Scrape,
                    };
                }
                None => return E::Changed,
            },
            Input::Route(route) => {
                let quick = route == Some(Route::Quick);
                let route = route.and_then(|route| sheets.route(h, route));
                if sheets.open() {
                    pad.reset();
                }
                let Some(route) = route else {
                    return if quick { E::QuickOpened } else { E::Changed };
                };
                let page = match route {
                    Route::Menu => Page::Menu,
                    Route::Preference(section) => section.into(),
                    Route::SystemFolders => Page::Folders,
                    Route::Finish => return E::Finish,
                    Route::Swap => return E::Swap,
                    Route::Density => return E::Density,
                    Route::Access => return E::Access,
                    Route::Choose => return E::Choose,
                    Route::Scan => return E::Scan,
                    Route::AppInfo(key) => return E::AppInfo(key),
                    Route::Launch(key) => return E::Launch(key),
                    Route::Playing => return E::Playing,
                    Route::Quick
                    | Route::Search
                    | Route::Details
                    | Route::Organize
                    | Route::Move => return E::Changed,
                };
                pad.reset();
                pages.enter(h, page);
                return E::Changed;
            }
        };
    }
}
