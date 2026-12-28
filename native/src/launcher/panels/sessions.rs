//! Stable snapshots for controller and touch actions. The caller verifies
//! a session's generation before applying an action to a running game.
use super::*;
use crate::launcher::pages::Access;
use crate::library::entry::Entry;
use crate::sessions::{history, now::Session, playtime, stats};

pub fn resume(rom: bool) -> &'static str {
    if rom { "Resume" } else { "Return to app" }
}

fn close(rom: bool, action: Command) -> Choice {
    Choice::new(
        "x-bold",
        if rom { "Quit game" } else { "Close app" },
        action,
    )
}

pub fn item_action(h: &Home, e: &Entry) -> Choice {
    if h.info.access == Access::Ready {
        close(e.rom().is_some(), Command::CloseGame)
    } else {
        Choice::new("dots-three-bold", "Session options", Command::SessionMenu)
    }
}

fn app_info(action: Command) -> Choice {
    Choice::new("sliders-horizontal", "App info", action).detail("Force stop in Android settings")
}

pub fn companion(h: &Home, e: &Entry) -> Sheet {
    let action = if h.info.access == Access::Ready {
        close(e.rom().is_some(), Command::QuitCompanion)
    } else {
        app_info(Command::PlayerInfo)
    };
    Sheet::new(
        "Session options",
        Body::Message,
        vec![
            Choice::new("", "Cancel", Command::Back),
            Choice::new("", "Suspend", Command::Suspend),
            action,
        ],
    )
    .key(&e.key)
}

pub fn list(sessions: &[Session], selected: usize, wall: i64) -> Sheet {
    let rows = sessions
        .iter()
        .enumerate()
        .map(|(i, s)| {
            Choice::new(
                if s.rom {
                    "game-controller"
                } else {
                    "squares-four-fill"
                },
                &s.title,
                Command::Session(i),
            )
            .artwork(&s.key)
            .detail(s.subtitle(wall))
        })
        .collect();
    let mut out = Sheet::new("Now playing", Body::Sessions, rows);
    out.list.index = selected.min(sessions.len().saturating_sub(1));
    out
}
pub struct SessionOptions {
    pub enhanced: bool,
    pub live: bool,
    pub count: usize,
}

pub fn options(
    s: &Session,
    i: usize,
    SessionOptions {
        enhanced,
        live,
        count,
    }: SessionOptions,
) -> Sheet {
    use Command::*;
    let mut choices = vec![Choice::new("game-controller", resume(s.rom), Session(i))];
    if live && s.rom {
        choices.push(Choice::new("arrows-clockwise", "Launch again", LaunchAgain));
    }
    if enhanced {
        choices.push(close(s.rom, CloseSession(i)));
    } else {
        choices.push(app_info(SessionInfo(i)));
        choices.push(
            Choice::new("minus-circle", "Dismiss from Now playing", RemoveSession(i))
                .detail("Leaves the app running"),
        );
    }
    choices.push(Choice::new("key-bold", "Game management", Management));
    if count > 1 {
        choices.push(Choice::new(
            "trash",
            if enhanced { "Close all" } else { "Clear all" },
            ConfirmCloseAll(if enhanced {
                CloseAllMode::Close
            } else {
                CloseAllMode::Dismiss
            }),
        ));
    }
    Sheet::list(&s.title, choices).key(&s.key)
}
pub struct CloseOptions {
    pub mode: CloseAllMode,
    pub apps: bool,
}

pub fn close_all(snapshot: &[Session], CloseOptions { mode, apps }: CloseOptions) -> Sheet {
    let enhanced = mode == CloseAllMode::Close;
    let action = if enhanced { "Close all" } else { "Clear all" };
    let mut warning = String::from(if enhanced {
        "Unsaved progress may be lost."
    } else {
        "Apps will keep running."
    });
    if enhanced && apps {
        let count = snapshot
            .iter()
            .flat_map(|s| &s.companion_pkgs)
            .collect::<std::collections::HashSet<_>>()
            .len();
        if count > 0 {
            warning += &format!(" Includes companion apps ({count}).");
        }
    }
    Sheet::prompt(
        format!("{action} {} sessions?", snapshot.len()),
        warning,
        action,
        Command::CloseAll(mode),
    )
}
pub fn activity(h: &Home, mut local: impl FnMut(i64) -> i32) -> Sheet {
    let summary = history::Summary::new(&h.prefs, |key| h.b.entry(key));
    if summary.games.is_empty() && summary.recent.is_empty() {
        return Sheet::info(
            "Activity log",
            "No play sessions recorded yet. Launch any game or app to start tracking your playtime.",
        );
    }
    let mut items = vec![];
    for (i, s) in summary.games.iter().take(15).enumerate() {
        let detail = [s.system.clone(), stats(s.ms, s.count)]
            .into_iter()
            .filter(|s| !s.is_empty())
            .collect::<Vec<_>>()
            .join("  ·  ");
        items.push(
            Choice::new(
                "timer-duotone",
                format!("{}. {}", i + 1, s.title),
                Command::Activity(s.key.clone()),
            )
            .detail(detail),
        );
    }
    for row in summary.recent.iter() {
        let date = history::when(row.started_at, h.wall_time, local(row.started_at));
        let detail = [row.system.clone(), date, playtime(row.duration_ms)]
            .into_iter()
            .filter(|s| !s.is_empty())
            .collect::<Vec<_>>()
            .join("  ·  ");
        items.push(
            Choice::new(
                "clock-counter-clockwise-bold",
                &row.title,
                Command::Activity(row.key.clone()),
            )
            .detail(detail),
        );
    }
    let mut sheet = Sheet::new("Activity log", Body::Activity, items);
    sheet.message = format!(
        "{} total  ·  {} game{}  ·  {} session{}",
        if summary.total == 0 {
            "0m".into()
        } else {
            playtime(summary.total)
        },
        summary.games.len(),
        if summary.games.len() == 1 { "" } else { "s" },
        summary.sessions,
        if summary.sessions == 1 { "" } else { "s" }
    );
    sheet
}
#[cfg(test)]
mod tests {
    use super::*;
    use crate::{sessions::now::Session, testing::home};
    #[test]
    fn closing_requires_management_on_every_surface() {
        let mut h = home(true);
        for (tab, rom, label) in [
            (crate::library::browser::ALL, true, "Quit game"),
            (crate::library::browser::APPS, false, "Close app"),
        ] {
            h.tab(tab);
            let e = h.b.highlighted().unwrap();
            let session = Session {
                rom,
                key: e.key.clone(),
                ..Default::default()
            };
            h.info.access = Access::NotInstalled;
            assert_eq!(item_action(&h, e).command, Command::SessionMenu);
            assert_eq!(
                companion(&h, e).options.last().unwrap().command,
                Command::PlayerInfo
            );
            let menu = options(
                &session,
                0,
                SessionOptions {
                    enhanced: false,
                    live: true,
                    count: 1,
                },
            );
            assert!(
                menu.options
                    .iter()
                    .any(|o| o.command == Command::RemoveSession(0))
            );
            assert!(
                !menu
                    .options
                    .iter()
                    .any(|o| matches!(o.command, Command::CloseSession(_)))
            );

            h.info.access = Access::Ready;
            assert_eq!(item_action(&h, e).name, label);
            assert_eq!(companion(&h, e).options.last().unwrap().name, label);
            let menu = options(
                &session,
                0,
                SessionOptions {
                    enhanced: true,
                    live: true,
                    count: 1,
                },
            );
            assert!(
                menu.options
                    .iter()
                    .any(|o| o.name == label && o.command == Command::CloseSession(0))
            );
        }
    }
    #[test]
    fn y_opens_options_and_back_keeps_the_same_game() {
        let mut h = home(true);
        let mut sheets = Sheets::default();
        let snapshot: Vec<_> = (0..4)
            .map(|i| Session {
                key: i.to_string(),
                title: format!("Title {i}"),
                ..Default::default()
            })
            .collect();
        sheets.push(&mut h, list(&snapshot, 2, 300));
        assert_eq!(
            sheets.key(&mut h, Key::Options),
            ResultAction::Command(Command::SessionOption(2), String::new())
        );
        sheets.push(
            &mut h,
            options(
                &snapshot[2],
                2,
                SessionOptions {
                    enhanced: false,
                    live: true,
                    count: snapshot.len(),
                },
            ),
        );
        assert!(
            sheets
                .current()
                .unwrap()
                .options
                .iter()
                .any(|o| o.command == Command::Management)
        );
        sheets.key(&mut h, Key::Cancel);
        assert_eq!(sheets.current().unwrap().list.index, 2);
        assert_eq!(
            sheets.hit(&mut h, Hit::CloseSession(2), Gesture::Tap),
            ResultAction::Command(Command::CloseSession(2), String::new())
        );
        assert_eq!(
            sheets.hit(&mut h, Hit::CloseSession(1), Gesture::Tap),
            ResultAction::Changed
        );
        assert_eq!(
            sheets.hit(&mut h, Hit::ClearSessions, Gesture::Tap),
            ResultAction::Command(
                Command::ConfirmCloseAll(CloseAllMode::Dismiss),
                String::new()
            )
        );
        assert_eq!(
            sheets.hit(&mut h, Hit::CloseAllSessions, Gesture::Tap),
            ResultAction::Command(Command::ConfirmCloseAll(CloseAllMode::Close), String::new())
        );
    }
}
