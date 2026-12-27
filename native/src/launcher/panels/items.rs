use super::*;
use crate::library::browser::{Edit, Navigate};
use crate::sessions::{DualMode, mode};
use crate::{
    library::entry::Entry,
    library::shelf::{HOME, SETTINGS, TRAY},
    players,
};

pub fn organize(h: &Home, e: &Entry) -> Sheet {
    use Command::*;
    let b = &h.b;
    let focused = b.highlighted().is_some_and(|item| item.key == e.key);
    let mut items = vec![];
    add_launch_actions(h, e, &mut items);
    if focused {
        items.push(Choice::new("arrows-out-cardinal", "Move", Move));
    }
    if !b.tray_focused() {
        add_item_actions(h, e, &mut items);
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
fn add_launch_actions(h: &Home, e: &Entry, items: &mut Vec<Choice>) {
    use Command::*;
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
}
fn add_item_actions(h: &Home, e: &Entry, items: &mut Vec<Choice>) {
    use Command::*;
    let b = &h.b;
    let shelf = b.shelf();
    let player = || {
        Choice::new(
            "game-controller",
            format!("Emulator: {}", h.installed.name(&b.catalog(), &h.prefs, e)),
            Emulator,
        )
    };
    let playable = e.system().is_some_and(|s| s.configured());
    if e.folder() {
        if playable {
            items.push(player());
        }
        items.push(Choice::new("pencil-simple", "Rename folder", Rename));
        if e.key != SETTINGS {
            items.push(Choice::new(
                "folder-simple-plus",
                "New folder",
                CreateFolder,
            ));
        }
        if e.system().is_some() {
            items.push(Choice::new("minus-circle", "Hide from Home", Hide));
        } else if e.key != SETTINGS && shelf.custom(&e.key) {
            items.push(Choice::new("trash", "Delete folder", ConfirmDeleteFolder));
        }
    } else if e.setting().is_none() {
        if playable {
            items.push(player());
        }
        if h.dual {
            items.push(Choice::new(
                "monitor-play-duotone",
                format!("Second screen: {}", mode(&h.prefs, e).label()),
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
    if let Some(key) = &first
        && h.b.entry(key).is_none_or(Entry::folder)
    {
        return ResultAction::Notice("This item is no longer available.".into());
    }
    let id = if let Some(id) = rename {
        if !h.b.entry(&id).is_some_and(Entry::folder) {
            return ResultAction::Notice("This folder is no longer available.".into());
        }
        h.b.edit_shelf(|s| s.rename(&id, title));
        id
    } else {
        h.b.edit_shelf(|s| s.create(title))
    };
    if let Some(key) = first {
        h.transfer(&key, &id);
        return ResultAction::Changed;
    }
    h.tab(HOME);
    h.b.navigate(Navigate::Key(&id));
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
pub(super) fn move_options(h: &Home, e: &Entry) -> Sheet {
    let b = &h.b;
    let from = if b.tray_focused() {
        TRAY
    } else {
        b.tab().as_key()
    };
    let mut choices = vec![];
    if from != HOME {
        choices.push(Choice::new(
            "house-simple",
            "Home",
            Command::MoveTo(HOME.into()),
        ));
    }
    if from != TRAY {
        choices.push(Choice::new(
            "plus-bold",
            "Tray",
            Command::MoveTo(TRAY.into()),
        ));
        if b.sortable() && b.items_count() > 1 {
            choices.push(Choice::new(
                "arrows-out-cardinal",
                "Reorder here",
                Command::Reorder,
            ));
        }
    } else if b.tray_keys().len() > 1 {
        choices.extend([
            Choice::new("arrow-left-bold", "Left", Command::MoveTray(-1)),
            Choice::new("arrow-right-bold", "Right", Command::MoveTray(1)),
        ]);
    }
    if !e.folder() {
        if e.rom().is_none() && from != SETTINGS && b.shelf().contains(from, &e.key) {
            choices.push(Choice::new(
                "minus-circle",
                "Remove shortcut",
                Command::Remove,
            ));
        }
        choices.push(Choice::new(
            "folder-simple-plus",
            "New folder",
            Command::MoveToNewFolder,
        ));
        choices.extend(
            b.folders()
                .filter(|id| *id != from && b.destination_folder(id))
                .filter_map(|id| b.entry(id))
                .map(|f| Choice::new("folder-open", &f.title, Command::MoveTo(f.key.clone()))),
        );
    }
    Sheet::list("Move", choices).key(&e.key)
}
fn choose_art(h: &Home, e: &Entry) -> Sheet {
    let mut options = vec![
        Choice::new(
            "squares-four",
            "Use as folder tile",
            Command::SetArt(FolderArtChoice::Cover),
        ),
        Choice::new(
            "game-controller",
            "Use as folder banner",
            Command::SetArt(FolderArtChoice::Banner),
        ),
    ];
    if h.b.shelf().cover(h.b.tab().as_key()).is_some()
        || h.b.shelf().banner(h.b.tab().as_key()).is_some()
    {
        options.push(Choice::new(
            "arrows-clockwise",
            "Restore original artwork",
            Command::SetArt(FolderArtChoice::Reset),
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
    let options = DualMode::ALL
        .into_iter()
        .map(|index| {
            let name = index.label();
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
        Command::DeleteFolder,
    )
    .key(&e.key)
}
pub fn edit(s: &mut Sheets, h: &mut Home, cmd: Command, key: &str) -> ResultAction {
    let e = match validate_edit_target(h, key, &cmd) {
        Ok(e) => e,
        Err(message) => {
            s.clear();
            return ResultAction::Notice(message.into());
        }
    };
    if let Some(sheet) = open_subsheet(h, e, &cmd) {
        s.push(h, sheet);
        return ResultAction::Changed;
    }
    if cmd == Command::Reorder {
        s.clear();
        h.b.navigate(Navigate::Reorder);
        return ResultAction::Changed;
    }
    let result = apply_edit(h, cmd, key);
    if !matches!(result, ResultAction::Ignored) {
        s.complete();
        h.sound(Cue::Confirm, 0);
    }
    result
}
fn validate_edit_target<'a>(
    h: &'a Home,
    key: &str,
    cmd: &Command,
) -> Result<&'a Entry, &'static str> {
    use Command::*;
    let e =
        h.b.entry(key)
            .ok_or("Library refreshed. Choose the item again.")?;
    if matches!(
        cmd,
        Move | MoveTo(_) | MoveToNewFolder | Reorder | MoveTray(_) | ReplaceTray(_) | Remove
    ) && (h.b.highlighted().is_none_or(|item| item.key != key)
        || matches!(cmd, MoveTray(_)) && !h.b.tray_focused()
        || *cmd == Reorder && h.b.tray_focused())
    {
        return Err("Selection changed. Choose the item again.");
    }
    Ok(e)
}
fn open_subsheet(h: &Home, e: &Entry, cmd: &Command) -> Option<Sheet> {
    use Command::*;
    let key = e.key.as_str();
    match cmd {
        Move => Some(move_options(h, e)),
        Mode => Some(screen_modes(h, e)),
        Rename => Some(name(Some(e), None).key(key)),
        CreateFolder => Some(name(None, None).key(key)),
        MoveToNewFolder => Some(name(None, Some(key.into())).key(key)),
        ConfirmDeleteFolder => Some(confirm_delete(e)),
        MoveTo(id) if id == TRAY && !h.b.shelf().contains(TRAY, key) && h.b.tray_full() => {
            let options =
                h.b.shelf()
                    .row(TRAY)
                    .iter()
                    .map(|id| {
                        let item = h.b.entry(id);
                        Choice::new(
                            "swap",
                            item.map_or("Unavailable shortcut", |e| &e.title),
                            ReplaceTray(id.clone()),
                        )
                        .artwork(id)
                        .detail(item.map_or("", Entry::platform))
                    })
                    .collect();
            Some(Sheet::list("Move to Home to free a tray slot", options).key(key))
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
    }
}
fn save_and_refresh(h: &mut Home) {
    h.b.save_shelf(&mut h.prefs);
    h.refresh_layout();
}
fn apply_edit(h: &mut Home, cmd: Command, key: &str) -> ResultAction {
    use Command::*;
    // Reborrow the validated entry now that we have mutable access to Home.
    let Some(e) = h.b.entry(key) else {
        return ResultAction::Ignored;
    };
    match cmd {
        MoveTo(id) if id == HOME || id == TRAY || (!e.folder() && h.b.destination_folder(&id)) => {
            h.transfer(key, &id);
        }
        ToggleFavorite => h.favorite(key),
        MoveTray(delta) => {
            h.b.navigate(Navigate::ShiftTray(delta));
            save_and_refresh(h);
        }
        ReplaceTray(old) => {
            h.b.edit(&mut h.prefs, Edit::ReplaceTray(&old, key));
            h.refresh_layout();
        }
        Hide => {
            h.b.edit_shelf(|s| s.show(key, false));
            save_and_refresh(h);
            return ResultAction::Notice(
                "Hidden from Home. Restore in Settings → Library → System folders.".into(),
            );
        }
        Remove => {
            let from = if h.b.tray_focused() {
                TRAY
            } else {
                h.b.tab().as_key()
            }
            .to_owned();
            if h.b.edit_shelf(|s| s.remove(&from, key)) {
                save_and_refresh(h);
            }
        }
        DeleteFolder => {
            if h.b.edit_shelf(|s| s.delete(key)) {
                save_and_refresh(h);
            }
        }
        SetArt(choice) => {
            let id = h.b.tab().as_key().to_owned();
            match choice {
                FolderArtChoice::Banner => {
                    h.b.edit_shelf(|s| s.set_banner(&id, key));
                }
                FolderArtChoice::Cover => {
                    h.b.edit_shelf(|s| s.set_cover(&id, key));
                }
                FolderArtChoice::Reset => h.b.edit_shelf(|s| s.clear_art(&id)),
            }
            h.tab(HOME);
            h.b.navigate(Navigate::Key(&id));
            save_and_refresh(h);
        }
        SetMode(i) => {
            h.prefs.set(format!("dualMode/{key}"), i.key());
            if i == DualMode::Both {
                h.prefs.set(format!("dual/{key}"), true);
            } else {
                h.prefs.remove(&format!("dual/{key}"));
            }
            if let Some(app) = e.app() {
                h.prefs.remove(&format!("dual/{}", app.legacy()));
            }
            return ResultAction::Notice(format!("Second screen: {}", i.label()));
        }
        Player(id) => {
            players::choose(&mut h.prefs, e, id.as_deref());
            return ResultAction::Notice(format!(
                "Emulator: {}",
                h.installed.name(&h.b.catalog(), &h.prefs, e)
            ));
        }
        _ => return ResultAction::Ignored,
    }
    ResultAction::Changed
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn hiding_a_system_saves_the_shelf_and_closes_its_menu() {
        let mut h = crate::testing::home(false);
        let key = h.b.systems().next().unwrap().key.clone();
        h.b.navigate(Navigate::Key(&key));
        let mut sheets = Sheets::default();
        sheets.route(&mut h, Route::Organize);
        assert!(
            sheets
                .current()
                .unwrap()
                .options
                .iter()
                .any(|o| o.command == Command::Hide)
        );
        edit(&mut sheets, &mut h, Command::Hide, &key);
        assert!(!sheets.open());
        assert!(!h.b.items().contains(&key));
        assert!(!h.prefs.load_or_recover_shelf().visible(&key));
    }
}
