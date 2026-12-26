//! Resolve intent templates as data. A configured but missing choice stays
//! visible in the picker and never silently launches a different emulator.
pub mod intent;
pub mod stream;
mod template;
use template::{shortcut, template};

use crate::{
    library::storage::Storage,
    library::{
        catalog::{self, ARTEMIS, Catalog, Command, GAMEHUB, MOONLIGHT, Platform},
        entry::{Component, Entry},
    },
    library::{files, prefs::Prefs},
    players::intent::Intent,
};
use std::collections::HashSet;
#[derive(Debug, thiserror::Error)]
pub enum LaunchError {
    #[error("Select a game or app")]
    NoSelection,
    #[error("Check the SD card and rescan the library")]
    MissingGame,
    #[error("Choose an emulator in Options")]
    NoEmulator,
    #[error("Invalid app shortcut")]
    InvalidAppShortcut,
    #[error("Install {0} or choose another emulator in Options")]
    NotInstalled(String),
    #[error("Invalid game shortcut")]
    InvalidShortcut,
    #[error("Unsupported ES-DE argument for {0}")]
    UnsupportedArgument(String),
    #[error("Storage unavailable")]
    StorageUnavailable,
    #[error("Invalid {kind} argument for {label}")]
    InvalidArgument { kind: &'static str, label: String },
    #[error("Invalid numeric game ID")]
    InvalidGameId,
    #[error("Unsupported ES-DE command for {0}")]
    UnsupportedCommand(String),
    #[error("Select a game")]
    NoGame,
    #[error("Invalid ROM path")]
    InvalidPath,
    #[error("Invalid Vita shortcut")]
    InvalidVitaShortcut,
    #[error("Invalid Vita title ID")]
    InvalidTitleId,
    #[error(transparent)]
    StreamingShortcut(#[from] stream::ShortcutError),
}
pub const INJECT: &str = "%ANDROIDAPP%=%FILEINJECT%";
pub fn preference(item: &Entry) -> String {
    if item.folder() {
        format!("player/system/{}", item.system_id())
    } else {
        format!("player/game/{}", item.key)
    }
}
pub fn choose(prefs: &mut Prefs, item: &Entry, label: Option<&str>) {
    let k = preference(item);
    if let Some(label) = label.filter(|s| !s.trim().is_empty()) {
        prefs.set(k, label);
    } else {
        prefs.remove(&k);
    }
}
pub fn resolve<'a>(
    entry: &'a Entry,
    prefs: &Prefs,
    skip_override: bool,
    installed: impl Fn(&Command) -> bool,
) -> Option<&'a Command> {
    let system = entry.system()?;
    let file = entry.rom();
    let ext = file.map_or("", files::extension);
    let compatible = |c: &&Command| file.is_none() || c.compatible(ext);
    if !skip_override
        && let Some(cmd) = system
            .command(prefs.string(&preference(entry)))
            .filter(compatible)
    {
        return Some(cmd);
    }
    if file.is_some() {
        let system_pref = prefs.string(&format!("player/system/{}", system.id));
        if let Some(cmd) = system.command(system_pref).filter(compatible) {
            return Some(cmd);
        }
        let alt = entry.field("altemulator");
        if !alt.trim().is_empty() {
            return system.command(alt);
        }
    }
    let preferred = entry
        .data()
        .and_then(|g| g.player.as_deref())
        .or_else(|| entry.system().and_then(|s| s.preferred.as_deref()))
        .filter(|p| !p.trim().is_empty());
    let explicit = if let Some(p) = preferred {
        Some(system.command(p)?)
    } else {
        None
    };
    if file.is_none() {
        return explicit
            .or_else(|| system.commands().find(|c| installed(c)))
            .or_else(|| system.commands().next());
    }
    let source = catalog::shortcut_source(ext);
    let exact = |c: &&Command| c.source.as_ref() == Some(&source);
    if system.commands().any(|c| exact(&c)) {
        return explicit
            .filter(|c| c.source.is_none() || exact(c))
            .or_else(|| system.commands().filter(exact).find(|c| installed(c)))
            .or_else(|| system.commands().find(exact));
    }
    explicit
        .filter(compatible)
        .or_else(|| system.commands().filter(compatible).find(|c| installed(c)))
        .or_else(|| system.commands().find(compatible))
}
pub fn targets<'a>(
    cat: &'a Catalog,
    system: &Platform,
    cmd: &Command,
) -> impl Iterator<Item = Component> + 'a {
    cmd.emulator_key()
        .map(|k| system.launchers(cat, k))
        .unwrap_or_default()
        .into_iter()
        .filter_map(Component::parse)
}
pub fn packages(cat: &Catalog, system: &Platform) -> HashSet<String> {
    system
        .commands()
        .flat_map(|cmd| targets(cat, system, cmd))
        .map(|c| c.package)
        .collect()
}
#[derive(Default, Debug, Clone)]
pub struct Installed(pub HashSet<Component>);
#[derive(Debug)]
pub struct Choice {
    pub id: Option<String>,
    pub title: String,
    pub active: bool,
    pub installed: bool,
}
impl Installed {
    pub fn target(&self, catalog: &Catalog, s: &Platform, c: &Command) -> Option<Component> {
        targets(catalog, s, c).find(|target| self.0.contains(target))
    }
    fn available(&self, catalog: &Catalog, s: &Platform, c: &Command) -> bool {
        c.launcher == INJECT || self.target(catalog, s, c).is_some()
    }
    pub fn player<'a>(
        &self,
        catalog: &Catalog,
        prefs: &Prefs,
        e: &'a Entry,
    ) -> Option<&'a Command> {
        let s = e.system()?;
        resolve(e, prefs, false, |c| self.available(catalog, s, c))
    }
    pub fn name(&self, catalog: &Catalog, prefs: &Prefs, e: &Entry) -> String {
        let Some(s) = e.system() else {
            return String::new();
        };
        if !s.configured() {
            return "No emulator configured".into();
        }
        self.player(catalog, prefs, e)
            .map_or_else(|| "Choose an emulator".into(), Command::display)
    }
    pub fn options(&self, catalog: &Catalog, prefs: &Prefs, e: &Entry) -> Vec<Choice> {
        let Some(s) = e.system() else { return vec![] };
        let available = |c: &Command| self.available(catalog, s, c);
        let default = resolve(e, prefs, true, available);
        let active = prefs.string(&preference(e)).trim();
        let mut options = vec![];
        for c in s
            .commands()
            .filter(|c| e.rom().is_none_or(|p| c.compatible(files::extension(p))))
        {
            let installed = available(c);
            let mut title = c.display();
            if !installed {
                title.push_str(" (not installed)");
            }
            options.push(Choice {
                id: Some(c.label.clone()),
                title,
                active: active == c.label,
                installed,
            });
        }
        options.sort_by_key(|option| !option.installed);
        options.insert(
            0,
            Choice {
                id: None,
                title: if e.folder() {
                    "Default (ES-DE / Auto)"
                } else {
                    "Default (System)"
                }
                .into(),
                active: !options.iter().any(|o| o.active),
                installed: default.is_some_and(available),
            },
        );
        options
    }
    pub fn intent(
        &self,
        catalog: &Catalog,
        prefs: &Prefs,
        e: &Entry,
        storage: &Storage,
        application: &str,
    ) -> Result<Intent, LaunchError> {
        if let Some(app) = e.app() {
            return Ok(Intent::main(app.clone()));
        }
        let g = e.data().ok_or(LaunchError::NoSelection)?;
        let file = &g.rom;
        if !(file.is_file() || file.is_dir() && g.system.playable(files::name(file))) {
            return Err(LaunchError::MissingGame);
        }
        let c = self
            .player(catalog, prefs, e)
            .ok_or(LaunchError::NoEmulator)?;
        if c.launcher == INJECT {
            let text = shortcut(file, 4096)?;
            if text.contains('/') {
                return Ok(Intent::main(
                    Component::parse(&text).ok_or(LaunchError::InvalidAppShortcut)?,
                ));
            }
            if !crate::library::entry::valid_package(&text) {
                return Err(LaunchError::InvalidAppShortcut);
            }
            return Ok(Intent {
                package: text,
                flags: intent::NEW_TASK,
                ..Default::default()
            });
        }
        let target = self
            .target(catalog, &g.system, c)
            .ok_or_else(|| LaunchError::NotInstalled(c.display()))?;
        let mut launch = Intent::view(target);
        match c.launcher.as_str() {
            MOONLIGHT | ARTEMIS => {
                stream::moonlight(&mut launch, &shortcut(file, 8192)?, &e.title)?
            }
            GAMEHUB => stream::gamehub(&mut launch, &shortcut(file, 8192)?, &e.title)?,
            _ => template(&mut launch, c, e, storage, application, shortcut)?,
        }
        Ok(launch)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use super::{
        intent::Extra,
        template::{expand, extra},
    };
    use crate::{library::entry::Fields, library::storage::Volume};
    use std::path::Path;
    fn game(path: &Path, rel: &str, commands: &[(&str, &str)]) -> Entry {
        let mut s = Platform::new("pc", "PC", "pc", ".steam .desktop");
        for (label, text) in commands {
            s.add_command(Command::parse(label, text));
        }
        Entry::game(s.into(), path.to_path_buf(), rel, Fields::new())
    }
    #[test]
    fn system_overrides_do_not_hijack_other_sources() {
        let mut e = game(
            Path::new("game.steamappid"),
            "game.steamappid",
            &[
                ("Artemis", ARTEMIS),
                ("Hub", GAMEHUB),
                ("Store", "%EMULATOR_WIN% %EXTRA_game_source%=STEAM"),
                ("Other", "%EMULATOR_WIN%"),
            ],
        );
        let mut p = Prefs::default();
        p.set("player/system/pc", "Artemis");
        assert_eq!(resolve(&e, &p, false, |_| true).unwrap().label, "Store");
        choose(&mut p, &e, Some("Hub"));
        assert_eq!(resolve(&e, &p, false, |_| false).unwrap().label, "Hub");
        choose(&mut p, &e, None);
        e.game_mut().unwrap().player = Some("Other".into());
        assert_eq!(resolve(&e, &p, false, |_| false).unwrap().label, "Other");
        e.game_mut()
            .unwrap()
            .fields
            .insert("altemulator".into(), "Missing".into());
        assert!(resolve(&e, &p, false, |_| true).is_none());
        choose(&mut p, &e, Some("Store"));
        assert_eq!(resolve(&e, &p, false, |_| false).unwrap().label, "Store");
    }
    #[test]
    fn nested_saf_provider_and_typed_extras() {
        let dir = tempfile::tempdir().unwrap();
        let p = dir.path();
        let storage = Storage {
            volumes: vec![Volume {
                path: p.into(),
                id: "1234-ABCD".into(),
                removable: true,
            }],
            ..Default::default()
        };
        let file = p.join("ROMs/pc/sub/One, 100% #1.bin");
        files::replace(&file, b"data").unwrap();
        let e = game(
            &file,
            "sub/One, 100% #1.bin",
            &[(
                "Test",
                "%EMULATOR_TEST% %DATA%=%ROMSAF% %EXTRA_item%=%ROMPROVIDER% %EXTRABOOL_fast%=1 %EXTRASTRINGARRAY_list%=%ROM% %EXTRA_name%=%BASENAME% %ACTIVITY_CLEAR_TASK%",
            )],
        );
        let mut cat = Catalog::default();
        cat.packages
            .insert("TEST".into(), vec!["org.test/.Launch".into()]);
        let installed = Installed(HashSet::from([
            Component::parse("org.test/.Launch").unwrap()
        ]));
        let launch = installed
            .intent(&cat, &Prefs::default(), &e, &storage, "town.aly.kirakira")
            .unwrap();
        assert_eq!(
            launch.data,
            "content://com.android.externalstorage.documents/tree/1234-ABCD%3AROMs%2Fpc/document/1234-ABCD%3AROMs%2Fpc%2Fsub%2FOne%2C%20100%25%20%231.bin"
        );
        assert_eq!(
            launch.extras["list"],
            Extra::Strings(vec![file.to_str().unwrap().into()])
        );
        assert_eq!(launch.extras["fast"], Extra::Boolean(true));
        assert_eq!(launch.extras["name"], Extra::String("One, 100% #1".into()));
        assert_eq!(
            launch.flags,
            intent::READ_URI | intent::CLEAR_TOP | intent::NEW_TASK
        );
        assert!(launch.clips[0].starts_with("content://town.aly.kirakira.rom/"));
        std::fs::remove_file(&file).unwrap();
        assert!(matches!(
            installed.intent(&cat, &Prefs::default(), &e, &storage, "test"),
            Err(LaunchError::MissingGame)
        ));
    }
    #[test]
    fn vita_launch_reads_only_the_selected_shortcut() {
        let file = std::path::PathBuf::from("Game, Part One.psvita");
        let entry = game(&file, "Game, Part One.psvita", &[]);
        let parse = |value: &str, contents: &str| {
            let command = Command::parse(
                "Vita3K",
                &format!("%EMULATOR_VITA3K% %EXTRAARRAY_AppStartParameters%={value}"),
            );
            let mut intent = Intent::default();
            template(
                &mut intent,
                &command,
                &entry,
                &Storage::default(),
                "test",
                |path, max| {
                    assert_eq!(path, file);
                    assert_eq!(max, 64);
                    Ok(contents.into())
                },
            )?;
            Ok::<_, LaunchError>(intent.extras)
        };
        let valid = "-r,%INJECT%=%BASENAME%.psvita";
        assert_eq!(
            parse(valid, "PCSE00001").unwrap()["AppStartParameters"],
            Extra::Strings(vec!["-r".into(), "PCSE00001".into()])
        );
        assert!(matches!(
            parse("-r,%INJECT%=../other.psvita", "PCSE00001"),
            Err(LaunchError::UnsupportedArgument(_))
        ));
        assert!(matches!(
            parse("-r,%INJECT%=%BASENAME%.zip", "PCSE00001"),
            Err(LaunchError::UnsupportedArgument(_))
        ));

        assert!(matches!(
            parse(valid, "PCSE00001,-x"),
            Err(LaunchError::InvalidTitleId)
        ));
    }
    #[test]
    fn typed_values_reject_overflow_and_bad_paths() {
        for (kind, v) in [
            ("EXTRALONG", "9223372036854775808"),
            ("EXTRAFLOAT", "NaN"),
            ("EXTRAINTEGER", "-2147483649"),
            ("EXTRABOOL", "sure"),
        ] {
            assert!(matches!(
                extra(kind, v, v.into(), "A"),
                Err(LaunchError::InvalidArgument { .. } | LaunchError::InvalidGameId)
            ));
        }
        for v in [
            "%ROMSAF%/nested",
            "%FOO%",
            "%BASENAME%/../other",
            "../%ROM%",
        ] {
            assert!(matches!(
                expand(
                    v,
                    "pkg",
                    &Storage::default(),
                    Path::new("/ROMs/one.bin"),
                    "A"
                ),
                Err(LaunchError::UnsupportedArgument(_))
            ));
        }
        assert_eq!(
            extra("EXTRASTRINGARRAY", "a,b,", "a,b,".into(), "A").unwrap(),
            Extra::Strings(vec!["a".into(), "b".into(), "".into()])
        );
    }
    #[test]
    fn bundled_emulators_have_parseable_launch_parameters() {
        let root = Path::new("/storage/test");
        let storage = Storage {
            volumes: vec![Volume {
                path: root.into(),
                id: "primary".into(),
                removable: false,
            }],
            ..Default::default()
        };
        let file = root.join("roms/pc/Test.bin");

        let cat = Catalog::default();
        for s in cat.systems.values() {
            let e = Entry::game(s.clone(), file.clone(), "Test.bin", Fields::new());
            for c in s.commands() {
                if matches!(c.launcher.as_str(), INJECT | MOONLIGHT | ARTEMIS | GAMEHUB) {
                    continue;
                }
                let mut i = Intent::view(
                    targets(&cat, s, c)
                        .next()
                        .unwrap_or_else(|| panic!("{} {}", s.id, c.label)),
                );
                template(&mut i, c, &e, &storage, "town.aly.kirakira", |_, _| {
                    Ok("10".into())
                })
                .unwrap_or_else(|error| panic!("{} {} {error}", s.id, c.label));
            }
        }
    }
}
