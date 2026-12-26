//! Resolve input against the topmost launcher surface. Only the final effect
//! needs a platform runtime.
use super::{
    home::{Home, Route},
    pages::{Link, Output, Page, Pages},
    panels::{self, Account, Command, ResultAction, Sheets},
};
use crate::input::{Key, Pad};

pub enum Input {
    Key(Key, bool),
    Scroll(i32),
    Action(ResultAction),
    Output(Option<Output>),
    Route(Option<Route>),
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
    Link(Link),
    Quick(panels::quick::Action),
    Submit,
    RefreshArt(String),
    Disconnect(Account),
    Connect(Account),
    Badges(String),
    Web(String),
    Companion(Command, String),
    Session(Command, String),
    LaunchAgain(String),
    Document(Command, String),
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
            Input::Action(action) => match action {
                ResultAction::Edit(i) => return E::Edit(i),
                ResultAction::Notice(text) => return E::Notice(text),
                ResultAction::Changed | ResultAction::Ignored => return E::Changed,
                ResultAction::Command(command, key) => {
                    use Command::*;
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
                        ToggleFavorite | MoveTo(_) | Reorder | ReplaceTray(_) | MoveTray(_)
                        | Move | Hide | Rename | NewFolder(_) | DeleteFolder(_) | Remove
                        | CustomArt | FolderArt | SetArt(_) | Emulator | Player(_) | Mode
                        | SetMode(_) | Options | Gallery(_) => {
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
                        ConfirmDisconnect(account) => {
                            sheets.push(h, panels::accounts::disconnect(account));
                            return E::Changed;
                        }
                        Quick(a) => return E::Quick(a),
                        Submit => return E::Submit,
                        RefreshArt => return E::RefreshArt(key),
                        Disconnect(account) => return E::Disconnect(account),
                        Connect(account) => return E::Connect(account),
                        Badges => return E::Badges(key),
                        Web(url) => return E::Web(url),
                        Suspend | QuitCompanion | CompanionFavorite | PlayerInfo => {
                            return E::Companion(command, key);
                        }
                        LaunchAgain => return E::LaunchAgain(key),
                        Management
                        | CloseGame
                        | SessionMenu
                        | CloseAll { .. }
                        | Session(_)
                        | SessionInfo(_)
                        | RemoveSession(_)
                        | SessionOption(_)
                        | CloseSession(_) => return E::Session(command, key),
                        Pick(_) | Clear(_) | ResetArt | ResetWallpapers | ScreenPath
                        | CloseExtra(_) | Root(_) | GrantAccess | ResetRoot | Screenshots(_)
                        | Restore(_) => return E::Document(command, key),
                    }
                }
            },
            Input::Output(out) => match out {
                Some(Output::Route(route)) => Input::Route(Some(route)),
                Some(Output::Link(Link::Prompt(request))) => {
                    sheets.prompt(h, request);
                    return E::Changed;
                }
                Some(Output::Link(Link::Activity)) => return E::ActivityLog,
                Some(Output::Link(link)) => return E::Link(link),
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
