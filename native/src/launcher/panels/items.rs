use super::*;
use crate::sessions::{MODE_KEYS, mode};
use crate::{
    library::entry::Entry,
    library::shelf::{HOME, SETTINGS, TRAY},
    players,
};
const MODES: [&str; 3] = ["Auto", "Companion", "Both screens"];
fn pin(pinned: bool, tray: bool) -> Choice {
    let label = match (pinned, tray) {
        (true, true) => "Unpin from tray",
        (true, false) => "Unpin from Home",
        (false, true) => "Pin to tray",
        (false, false) => "Pin to Home",
    };
    Choice::new(
        if pinned { "push-pin-slash" } else { "push-pin" },
        label,
        if tray {
            Command::ToggleTray
        } else {
            Command::ToggleHome
        },
    )
}
pub fn organize(h: &Home, e: &Entry) -> Sheet {
    use Command::*;
    let b = &h.b;
    let shelf = &b.shelf;
    let focused = b.highlighted().is_some_and(|item| item.key == e.key);
    let mut items = vec![];
    let tray = pin(b.pinned(TRAY, &e.key), true);
    if !e.folder() {
        if h.running.suspended.contains(&e.key) {
            items.push(Choice::new(
                "game-controller",
                sessions::resume(e.rom().is_some()),
                Route(crate::launcher::home::Route::Launch(e.key.clone())),
            ));
            if e.rom().is_some() {
                items.push(Choice::new("arrows-clockwise", "Launch again", LaunchAgain));
            }
            items.push(sessions::item_action(h, e));
        }
        items.push(Choice::new(
            if e.favorite { "heart-fill" } else { "heart" },
            if e.favorite {
                "Remove from favorites"
            } else {
                "Add to favorites"
            },
            ToggleFavorite,
        ));
    }
    let player = || {
        Choice::new(
            "game-controller",
            format!("Emulator: {}", h.installed.name(&b.catalog(), &h.prefs, e)),
            Emulator,
        )
    };
    let playable = e.system().is_some_and(|s| s.configured());
    if focused && b.tray_focused() {
        items.push(tray);
        if b.tray_keys().len() > 1 {
            items.extend([
                Choice::new("arrow-left-bold", "Move left", MoveTray(-1)),
                Choice::new("arrow-right-bold", "Move right", MoveTray(1)),
            ]);
        }
    } else {
        if focused && b.sortable() && b.items_count() > 1 {
            items.push(Choice::new("arrows-out-cardinal", "Move", Move));
        }
        if e.key == SETTINGS {
            items.extend([
                pin(b.pinned(HOME, SETTINGS), false),
                tray,
                Choice::new("pencil-simple", "Rename folder", Rename),
            ]);
        } else if e.setting().is_some() {
            items.push(pin(b.pinned(HOME, &e.key), false));
            items.push(tray);
            if b.tab != SETTINGS && b.folder() && shelf.contains(&b.tab, &e.key) {
                items.push(Choice::new(
                    "minus-circle",
                    "Remove from this folder",
                    Remove,
                ));
            }
            items.push(Choice::new("folder-open", "Add to folder", AddFolder));
        } else if e.folder() {
            if playable {
                items.push(player());
            }
            items.extend([
                tray,
                Choice::new("pencil-simple", "Rename folder", Rename),
                Choice::new("folder-simple-plus", "New folder", NewFolder(false)),
            ]);
            if e.system().is_some() {
                items.push(Choice::new("push-pin-slash", "Hide from Home", Hide));
            }
            if shelf.custom(&e.key) {
                items.push(Choice::new("trash", "Delete folder", DeleteFolder(false)));
            }
        } else {
            items.push(pin(b.pinned(HOME, &e.key), false));
            items.push(tray);
            if b.folder() && shelf.contains(&b.tab, &e.key) {
                items.push(Choice::new(
                    "minus-circle",
                    "Remove from this folder",
                    Remove,
                ));
            }
            items.push(Choice::new("folder-open", "Add to folder", AddFolder));
            if playable {
                items.push(player());
            }
            if h.dual {
                items.push(Choice::new(
                    "monitor-play-duotone",
                    format!("Second screen: {}", MODES[mode(&h.prefs, e)]),
                    Mode,
                ));
            }
            if e.data().is_some() {
                let downloaded = crate::services::scraper::has_downloads(e, &h.storage.private);
                items.push(Choice::new(
                    "download-simple-bold",
                    if downloaded {
                        "Refresh artwork"
                    } else {
                        "Download artwork"
                    },
                    RefreshArt,
                ));
                if b.folder() && e.art.wash().exists() {
                    items.push(Choice::new("squares-four", "Folder artwork", FolderArt));
                }
            }
            items.push(Choice::new(
                "image-square-bold",
                "Custom artwork",
                CustomArt,
            ));
        }
    }
    // Narrow screens have no artwork panel to tap. The same action is
    // available by holding the tile, including when it is in the tray.
    if e.rom().is_some() || e.app().is_some() {
        use crate::launcher::home::Route::{AppInfo, Details};
        let (label, target) = if e.app().is_some() {
            // Activity can open this list without moving the grid cursor.
            ("App info", AppInfo(e.key.clone()))
        } else {
            ("Game details", Details)
        };
        items.insert(
            2.min(items.len()),
            Choice::new("magnifying-glass", label, Route(target)),
        );
    }
    Sheet::list(&e.title, items).key(&e.key)
}
pub fn details(h: &Home, e: &Entry) -> Sheet {
    let suspended = h.running.suspended.contains(&e.key);
    let mut options = vec![Choice::new(
        "game-controller-fill",
        if suspended { "Resume" } else { "Play" },
        Command::Route(Route::Launch(e.key.clone())),
    )];
    if !e.art.screenshots.is_empty() {
        options.push(Choice::new(
            "image-square-bold",
            "Screenshots",
            Command::Gallery(0),
        ));
    }
    if suspended || h.b.has_achievements(&e.key) {
        options.push(Choice::new(
            "sliders-horizontal",
            "Options",
            Command::Options,
        ));
    } else if e.system().is_some_and(|s| s.configured()) {
        options.push(Choice::new(
            "game-controller",
            "Emulator",
            Command::Emulator,
        ));
    }
    options.push(Choice::new("", "Back", Command::Back));
    Sheet::new(&e.title, Body::Details { strip: 0. }, options).key(&e.key)
}
pub fn name(folder: Option<&Entry>, first: Option<String>) -> Sheet {
    let edit = folder.is_some();
    Sheet::form(
        if edit { "Rename folder" } else { "New folder" },
        Form::Folder {
            rename: folder.map(|e| e.key.clone()),
            first,
        },
        vec![Field::new("Folder name", folder.map_or("", |e| &e.title))],
        if edit { "Save" } else { "Create" },
    )
}
pub fn folder(h: &mut Home, form: Form, value: &str) -> ResultAction {
    let Form::Folder { rename, first } = form else {
        return ResultAction::Ignored;
    };
    let title = value.trim();
    if title.is_empty() {
        return ResultAction::Notice("Enter a name".into());
    }
    let id = if let Some(id) = rename {
        if !h.b.entry(&id).is_some_and(Entry::folder) {
            return ResultAction::Notice("This folder is no longer available.".into());
        }
        h.b.shelf.rename(&id, title);
        id
    } else {
        h.b.shelf.create(title)
    };
    if let Some(key) = first {
        h.b.shelf.add(&id, &key);
        h.b.rebuild();
        h.b.focus(&key);
    } else {
        h.b.rebuild();
        h.tab(HOME);
        h.b.focus(&id);
    }
    h.b.save_shelf(&mut h.prefs);
    h.refresh_layout();
    ResultAction::Changed
}
fn emulator(h: &Home, e: &Entry) -> Sheet {
    let options = h
        .installed
        .options(&h.b.catalog(), &h.prefs, e)
        .into_iter()
        .map(|v| {
            let icon = if v.active {
                "check-fat-duotone"
            } else if v.id.is_none() {
                "sliders-horizontal"
            } else {
                "game-controller"
            };
            let muted = v.id.is_some() && !v.installed;
            Choice::new(icon, v.title, Command::Player(v.id))
                .checked(v.active)
                .muted(muted)
        })
        .collect();
    let title = if e.folder() {
        format!("{} emulator", e.platform())
    } else {
        "Emulator".into()
    };
    Sheet::list(title, options).key(&e.key)
}
fn choose_folder(h: &Home, e: &Entry) -> Sheet {
    let mut choices = vec![Choice::new(
        "folder-simple-plus",
        "New folder",
        Command::NewFolder(true),
    )];
    choices.extend(
        h.b.folders()
            .filter(|id| {
                id.as_str() != SETTINGS && h.b.shelf.custom(id) && !h.b.shelf.contains(id, &e.key)
            })
            .filter_map(|k| h.b.entry(k))
            .map(|f| Choice::new("folder-open", &f.title, Command::AddTo(f.key.clone()))),
    );
    Sheet::list("Add to folder", choices).key(&e.key)
}
fn choose_art(h: &Home, e: &Entry) -> Sheet {
    let mut options = vec![
        Choice::new(
            "squares-four",
            "Use as folder tile",
            Command::SetArt(Some(false)),
        ),
        Choice::new(
            "game-controller",
            "Use as folder banner",
            Command::SetArt(Some(true)),
        ),
    ];
    if h.b.shelf.cover(&h.b.tab).is_some() || h.b.shelf.banner(&h.b.tab).is_some() {
        options.push(Choice::new(
            "arrows-clockwise",
            "Restore original artwork",
            Command::SetArt(None),
        ));
    }
    Sheet::list("Folder artwork", options).key(&e.key)
}
fn custom(h: &Home, e: &Entry) -> Sheet {
    let cover = Custom::Cover(e.key.clone());
    let hero = Custom::Hero(e.key.clone());
    let set = h.prefs.has(&cover.key()) || h.prefs.has(&hero.key());
    let mut options = vec![
        Choice::new(
            "squares-four",
            "Set custom cover",
            Command::Pick(Document::Image(cover)),
        ),
        Choice::new(
            "monitor-play-duotone",
            "Set game background",
            Command::Pick(Document::Image(hero)),
        ),
    ];
    if set {
        options.push(Choice::new(
            "arrows-clockwise",
            "Restore original artwork",
            Command::ResetArt,
        ));
    }
    Sheet::list("Custom artwork", options).key(&e.key)
}
fn screen_modes(h: &Home, e: &Entry) -> Sheet {
    let current = mode(&h.prefs, e);
    let options = MODES
        .into_iter()
        .enumerate()
        .map(|(index, name)| {
            let icon = if current == index {
                "check-fat-duotone"
            } else {
                "monitor-play-duotone"
            };
            Choice::new(icon, name, Command::SetMode(index)).checked(index == current)
        })
        .collect();
    Sheet::list("Second screen", options).key(&e.key)
}
fn confirm_delete(e: &Entry) -> Sheet {
    Sheet::prompt(
        format!("Delete {}?", e.title),
        concat!(
            "Only the folder and its shortcuts will be removed. ",
            "Games, apps and saves stay where they are."
        ),
        "Delete folder",
        Command::DeleteFolder(true),
    )
    .key(&e.key)
}
pub fn edit(s: &mut Sheets, h: &mut Home, cmd: Command, key: &str) -> ResultAction {
    use Command::*;
    let Some(e) = h.b.entry(key) else {
        s.clear();
        return ResultAction::Notice("Library refreshed. Choose the item again.".into());
    };
    if matches!(cmd, Move | MoveTray(_))
        && (h.b.tray_focused() != matches!(cmd, MoveTray(_))
            || h.b.highlighted().is_none_or(|item| item.key != key))
    {
        s.clear();
        return ResultAction::Notice("Selection changed. Choose the item again.".into());
    }
    let sheet = match &cmd {
        Mode => Some(screen_modes(h, e)),
        AddFolder => Some(choose_folder(h, e)),
        Rename => Some(name(Some(e), None).key(key)),
        NewFolder(add) => Some(name(None, add.then(|| key.into())).key(key)),
        DeleteFolder(false) => Some(confirm_delete(e)),
        ToggleTray if !h.b.pinned(TRAY, key) && h.b.tray_full() => {
            let options =
                h.b.shelf
                    .row(TRAY)
                    .iter()
                    .map(|id| {
                        let item = h.b.entry(id);
                        Choice::new(
                            "swap",
                            item.map_or("Unavailable shortcut", |e| &e.title),
                            ReplacePin(id.clone()),
                        )
                        .artwork(id)
                        .detail(item.map_or("", Entry::platform))
                    })
                    .collect();
            Some(Sheet::list("Replace a tray shortcut", options).key(key))
        }
        FolderArt => Some(choose_art(h, e)),
        CustomArt => Some(custom(h, e)),
        Emulator => Some(emulator(h, e)),
        Options => {
            let mut options = vec![];
            if h.b.has_achievements(&e.key) {
                options.push(Choice::new("trophy", "Achievements", Badges));
            }
            if e.system().is_some_and(|s| s.configured()) {
                options.push(Choice::new("game-controller", "Change emulator", Emulator));
            }
            if h.running.suspended.contains(&e.key) {
                options.push(sessions::item_action(h, e));
            }
            Some(Sheet::list(&e.title, options).key(key))
        }
        Gallery(i) if *i < e.art.screenshots.len() => Some(
            Sheet::new(
                &e.title,
                Body::Viewer(Viewer {
                    files: e.art.screenshots.clone(),
                    page: *i,
                    zoom: 1.,
                    x: 0.,
                    y: 0.,
                }),
                vec![],
            )
            .key(key),
        ),
        _ => None,
    };
    if let Some(sheet) = sheet {
        s.push(h, sheet);
        return ResultAction::Changed;
    }
    let mut result = ResultAction::Changed;
    let mut save = false;
    match cmd {
        Move => {
            s.clear();
            h.b.begin_move();
            return result;
        }
        ToggleFavorite => h.favorite(key),
        ToggleTray | ToggleHome => {
            let tab = if cmd == ToggleTray { TRAY } else { HOME };
            h.b.set_pin(&mut h.prefs, tab, key, !h.b.pinned(tab, key));
            h.refresh_layout();
        }
        MoveTray(delta) => {
            h.b.shift_tray(delta);
            save = true;
        }
        ReplacePin(old) => {
            h.b.shelf.replace_pin(&old, key);
            save = true;
        }
        Hide => {
            h.b.shelf.show(key, false);
            save = true;
            result = ResultAction::Notice(
                "Hidden from Home. Restore in Settings → Library → System folders.".into(),
            );
        }
        AddTo(id) => {
            if h.b.shelf.custom(&id) && h.b.shelf.add(&id, key) {
                save = true;
            }
        }
        Remove => {
            h.b.shelf.remove(&h.b.tab, key);
            save = true;
        }
        DeleteFolder(true) => {
            save = h.b.shelf.delete(key);
        }
        SetArt(banner) => {
            let id = h.b.tab.clone();
            match banner {
                Some(true) => {
                    h.b.shelf.set_banner(&id, key);
                }
                Some(false) => {
                    h.b.shelf.set_cover(&id, key);
                }
                None => h.b.shelf.clear_art(&id),
            }
            save = true;
            h.tab(HOME);
            h.b.focus(&id);
        }
        SetMode(i) if i < MODES.len() => {
            h.prefs.set(format!("dualMode/{key}"), MODE_KEYS[i]);
            if i == 2 {
                h.prefs.set(format!("dual/{key}"), true);
            } else {
                h.prefs.remove(&format!("dual/{key}"));
            }
            if let Some(app) = e.app() {
                h.prefs.remove(&format!("dual/{}", app.legacy()));
            }
            result = ResultAction::Notice(format!("Second screen: {}", MODES[i]));
        }
        Player(id) => {
            players::choose(&mut h.prefs, e, id.as_deref());
            result = ResultAction::Notice(format!(
                "Emulator: {}",
                h.installed.name(&h.b.catalog(), &h.prefs, e)
            ));
        }
        _ => return ResultAction::Ignored,
    }
    s.complete();
    if save {
        h.b.save_shelf(&mut h.prefs);
        h.b.rebuild();
        h.refresh_layout();
    }
    h.sound(Cue::Confirm, 0);
    result
}
