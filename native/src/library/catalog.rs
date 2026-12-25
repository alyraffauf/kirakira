//! System profiles, Android player rules, then per-volume ES-DE overrides.
//! System paths are ROM-relative except for installed titles kept inside
//! the declaring ES-DE profile. Malformed layers are discarded as a unit.
use crate::library::{files, xml};
use anyhow::Result;
use indexmap::IndexMap;
use serde::Deserialize;
use std::{
    collections::{HashMap, HashSet},
    fs::File,
    io::Read,
    path::{Path, PathBuf},
    sync::{Arc, LazyLock},
};

const DEFAULTS: &str = include_str!("../../../assets/standalone.json");
const ICONS: &str = include_str!("../../../assets/systems/catalog.json");
const ALIASES: &str = include_str!("../../../assets/systems/aliases.json");
pub const ARTEMIS: &str = "%STREAM_ARTEMIS%";
pub const MOONLIGHT: &str = "%STREAM_MOONLIGHT%";
pub const GAMEHUB: &str = "%PC_GAMEHUB%";
pub const RETROARCH: &str = "%EMULATOR_RETROARCH%";
const CONFIG: [&str; 2] = ["es_systems.xml", "es_find_rules.xml"];

pub fn valid_id(id: &str) -> bool {
    !id.is_empty()
        && !id.starts_with('.')
        && id
            .bytes()
            .all(|c| c.is_ascii_alphanumeric() || b"_+.-".contains(&c))
}
pub(crate) fn hardware(id: &str) -> &str {
    match id {
        "sfc" | "snesna" => "snes",
        "famicom" => "nes",
        "sgb" => "gb",
        "megadrive" | "megadrivejp" => "genesis",
        "megacd" | "megacdjp" => "segacd",
        "sega32xjp" | "sega32xna" => "sega32x",
        "saturnjp" => "saturn",
        "neogeocdjp" => "neogeocd",
        _ => id,
    }
}

#[derive(Clone, Debug)]
pub struct Command {
    pub label: String,
    pub launcher: String,
    pub args: Vec<String>,
    pub source: Option<String>,
}
impl Command {
    pub fn parse(label: &str, template: &str) -> Self {
        let mut words = words(template).into_iter();
        let launcher = words.next().unwrap_or_default();
        let args: Vec<_> = words.collect();
        let source = match launcher.as_str() {
            ARTEMIS => Some("ARTEMIS"),
            MOONLIGHT => Some("MOONLIGHT"),
            GAMEHUB => Some("GAMEHUB"),
            _ if args.iter().any(|a| a == "%EXTRA_shortcut_path%=%ROM%") => Some("DESKTOP"),
            _ => args
                .iter()
                .find_map(|a| a.strip_prefix("%EXTRA_game_source%="))
                .filter(|v| !v.is_empty()),
        }
        .map(str::to_owned);
        Self {
            label: label.to_owned(),
            launcher,
            args,
            source,
        }
    }
    pub fn display(&self) -> String {
        if self.launcher == RETROARCH {
            format!("RetroArch  ·  {}", self.label)
        } else {
            self.label.trim_end_matches(" (Standalone)").to_owned()
        }
    }
    pub fn compatible(&self, ext: &str) -> bool {
        let Some(required) = &self.source else {
            return true;
        };
        let ext = shortcut_source(ext);
        ext == *required
            || matches!(
                (required.as_str(), ext.as_str()),
                ("ARTEMIS", "MOONLIGHT") | ("MOONLIGHT", "ARTEMIS") | ("GAMEHUB", "STEAM")
            )
    }
    pub fn emulator_key(&self) -> Option<&str> {
        match self.launcher.as_str() {
            ARTEMIS => Some("ARTEMIS"),
            MOONLIGHT => Some("MOONLIGHT"),
            GAMEHUB => Some("GAMEHUB"),
            launch => launch.strip_prefix("%EMULATOR_")?.strip_suffix('%'),
        }
    }
}
pub fn shortcut_source(ext: &str) -> String {
    match ext.to_ascii_uppercase().as_str() {
        "STEAMAPPID" => "STEAM",
        "PCGAME" => "CUSTOM_GAME",
        s => s,
    }
    .into()
}
/// ES-DE quoting rules for intent arguments. This never invokes a shell.
pub fn words(line: &str) -> Vec<String> {
    let mut words = Vec::new();
    let mut current = String::new();
    let mut quoted = None;
    let mut started = false;
    let mut chars = line.chars().peekable();
    while let Some(ch) = chars.next() {
        if let Some(q) = quoted {
            if ch == q {
                quoted = None;
            } else if q == '"' && ch == '\\' && matches!(chars.peek(), Some('"' | '\\')) {
                current.push(chars.next().unwrap());
            } else {
                current.push(ch);
            }
        } else if matches!(ch, '\'' | '"') {
            quoted = Some(ch);
            started = true;
        } else if ch.is_whitespace() {
            if started {
                words.push(std::mem::take(&mut current));
                started = false;
            }
        } else {
            current.push(ch);
            started = true;
        }
    }
    if started {
        words.push(current);
    }
    words
}

#[derive(Default, Clone, Debug)]
pub struct Platform {
    pub id: String,
    pub title: String,
    pub dir: String,
    pub label: String,
    pub portrait: Option<String>,
    pub dual: bool,
    pub console: i32,
    pub banner: String,
    pub preferred: Option<String>,
    commands: IndexMap<String, Command>,
    pub extensions: HashSet<String>,
    compound: Vec<String>,
}
impl Platform {
    pub fn new(id: &str, title: &str, folder: &str, formats: &str) -> Self {
        let extensions: HashSet<_> = formats
            .split_whitespace()
            .map(|s| s.trim_start_matches('.').to_ascii_lowercase())
            .filter(|s| !s.is_empty())
            .collect();
        let compound = extensions
            .iter()
            .filter(|s| s.contains('.'))
            .map(|s| format!(".{s}"))
            .collect();
        let icon = PROFILES.icons.get(id);
        let profile = PROFILES
            .systems
            .get(id)
            .or_else(|| PROFILES.systems.get(hardware(id)));
        Self {
            id: id.into(),
            title: if title.is_empty() { id } else { title }.into(),
            dir: folder.into(),
            label: icon
                .map(|i| i.label.clone())
                .unwrap_or_else(|| id.to_uppercase()),
            portrait: icon.map(|i| i.id.clone()),
            dual: profile.is_some_and(|p| p.dual),
            console: profile.map_or(0, |p| p.achievements),
            banner: profile.map(|p| p.banner.clone()).unwrap_or_default(),
            preferred: None,
            commands: IndexMap::new(),
            extensions,
            compound,
        }
    }
    /// A system launched by an outside program. A second system for the
    /// same hardware keeps that hardware's (`art`) label and artwork.
    #[cfg(not(target_os = "android"))]
    pub(crate) fn external(
        id: &str,
        title: &str,
        folder: &str,
        formats: &str,
        art: &str,
        command: Command,
    ) -> Self {
        let mut system = Self::new(id, title, folder, formats);
        if art != id {
            let art = Self::new(art, "", art, "");
            system.label = art.label;
            system.portrait = art.portrait;
            system.banner = art.banner;
        }
        system.commands.insert(command.label.clone(), command);
        system
    }
    pub fn configured(&self) -> bool {
        !self.commands.is_empty()
    }
    pub fn commands(&self) -> impl Iterator<Item = &Command> {
        self.commands.values()
    }
    pub fn command(&self, label: &str) -> Option<&Command> {
        self.commands.get(label.trim())
    }
    #[cfg(test)]
    pub fn add_command(&mut self, command: Command) {
        self.commands.insert(command.label.clone(), command);
    }
    pub fn normalized_id(&self) -> String {
        self.id.to_ascii_lowercase()
    }
    pub fn playable(&self, name: &str) -> bool {
        if name.starts_with('.') {
            return false;
        }
        let Some((_, ext)) = name.rsplit_once('.') else {
            return false;
        };
        self.extensions.contains(&ext.to_ascii_lowercase())
            || self.compound.iter().any(|s| {
                name.len() > s.len()
                    && name
                        .get(name.len() - s.len()..)
                        .is_some_and(|suffix| suffix.eq_ignore_ascii_case(s))
            })
    }
    pub fn top(&self) -> &str {
        self.dir.split('/').next().unwrap_or_default()
    }
    pub fn launchers<'a>(&self, catalog: &'a Catalog, key: &str) -> Vec<&'a str> {
        let mut names: Vec<_> = catalog
            .packages
            .get(key)
            .into_iter()
            .flatten()
            .map(String::as_str)
            .collect();
        let other = match key {
            "AZAHAR" => "AZAHAR-RF",
            "AZAHAR-RF" => "AZAHAR",
            _ => return names,
        };
        if !self
            .commands
            .values()
            .any(|c| c.emulator_key() == Some(other))
        {
            names.extend(
                catalog
                    .packages
                    .get(other)
                    .into_iter()
                    .flatten()
                    .map(String::as_str),
            );
        }
        names
    }
    fn streaming_fallback(&mut self, original: &Platform) {
        for ext in ["artemis", "moonlight", "gamehub"] {
            if original.extensions.contains(ext) {
                self.extensions.insert(ext.into());
            }
        }
        for (label, cmd) in &original.commands {
            if matches!(cmd.launcher.as_str(), ARTEMIS | MOONLIGHT | GAMEHUB)
                && !self.commands.values().any(|c| c.launcher == cmd.launcher)
            {
                self.commands
                    .entry(label.clone())
                    .or_insert_with(|| cmd.clone());
            }
        }
    }
}

#[derive(Default, Deserialize)]
#[serde(default)]
struct Definition {
    label: String,
    core: Option<String>,
    command: Option<String>,
}
impl Definition {
    fn compiled(&self) -> Option<Command> {
        if self.label.trim().is_empty() {
            return None;
        }
        let text = match &self.core {
            Some(core) => format!(
                "%EMULATOR_RETROARCH% %EXTRA_CONFIGFILE%=%EXTERNALDATA%/Android/data/%ANDROIDPACKAGE%/files/retroarch.cfg %EXTRA_LIBRETRO%=%INTERNALDATA%/%ANDROIDPACKAGE%/cores/{core}_libretro_android.so %EXTRA_ROM%=%ROM%"
            ),
            None => self.command.clone()?,
        };
        Some(Command::parse(self.label.trim(), &text))
    }
}
#[derive(Default, Deserialize)]
#[serde(default)]
struct Profile {
    id: String,
    name: String,
    extensions: String,
    dual: bool,
    achievements: i32,
    banner: String,
    #[serde(flatten)]
    first: Definition,
    commands: Vec<Definition>,
}
#[derive(Deserialize, Clone)]
struct Icon {
    id: String,
    label: String,
}
struct Profiles {
    systems: IndexMap<String, Profile>,
    icons: HashMap<String, Icon>,
    packages: HashMap<String, Vec<String>>,
}
static PROFILES: LazyLock<Profiles> = LazyLock::new(|| {
    #[derive(Deserialize)]
    struct Defaults {
        systems: Vec<Profile>,
        emulators: HashMap<String, Vec<String>>,
    }
    let defaults: Defaults = serde_json::from_str(DEFAULTS).expect("standalone profiles");
    let systems = defaults
        .systems
        .into_iter()
        .map(|p| (p.id.clone(), p))
        .collect();
    let mut icons: HashMap<_, _> = serde_json::from_str::<Vec<Icon>>(ICONS)
        .expect("portrait catalog")
        .into_iter()
        .map(|i| (i.id.clone(), i))
        .collect();
    for (alias, original) in
        serde_json::from_str::<HashMap<String, String>>(ALIASES).expect("portrait aliases")
    {
        if let Some(icon) = icons.get(&original).cloned() {
            icons.insert(alias, icon);
        }
    }
    Profiles {
        systems,
        icons,
        packages: defaults.emulators,
    }
});

#[derive(Clone, Debug)]
pub struct Catalog {
    pub systems: IndexMap<String, Arc<Platform>>,
    pub packages: HashMap<String, Vec<String>>,
    pub warnings: Vec<String>,
}
impl Default for Catalog {
    fn default() -> Self {
        let mut systems = IndexMap::new();
        for (id, p) in &PROFILES.systems {
            let mut sys = Platform::new(id, &p.name, id, &p.extensions);
            for cmd in std::iter::once(&p.first)
                .chain(&p.commands)
                .filter_map(Definition::compiled)
            {
                sys.commands.entry(cmd.label.clone()).or_insert(cmd);
            }
            systems.insert(id.clone(), Arc::new(sys));
        }
        Self {
            systems,
            packages: PROFILES.packages.clone(),
            warnings: Vec::new(),
        }
    }
}
impl Catalog {
    pub fn load(volumes: &[PathBuf], frontend: Option<&Path>) -> Self {
        let mut result = Self::default();
        if let Some(apk) = frontend
            && result.read_frontend(apk).is_err()
        {
            result
                .warnings
                .push("Could not read installed ES-DE defaults".into());
        }
        for volume in volumes.iter().rev() {
            let profile = volume.join("ES-DE");
            for name in CONFIG {
                let path = profile.join("custom_systems").join(name);
                if !path.is_file() {
                    continue;
                }
                let Ok(file) = File::open(&path) else {
                    result
                        .warnings
                        .push(format!("Could not read {}", path.display()));
                    continue;
                };
                if result.layer(file, Some(&profile)).is_err() {
                    result
                        .warnings
                        .push(format!("Check XML in {}", path.display()));
                }
            }
        }
        result
    }
    fn read_frontend(&mut self, path: &Path) -> Result<()> {
        let mut zip = zip::ZipArchive::new(File::open(path)?)?;
        for name in CONFIG {
            if let Ok(entry) = zip.by_name(&format!("assets/systems/android/{name}"))
                && files::limited(entry, 16 * 1024 * 1024)
                    .and_then(|data| self.layer(&data[..], None))
                    .is_err()
            {
                self.warnings.push(format!("Check XML in ES-DE {name}"));
            }
        }
        Ok(())
    }
    pub(super) fn layer(&mut self, reader: impl Read, profile: Option<&Path>) -> Result<()> {
        let mut systems = IndexMap::new();
        let mut packages = HashMap::new();
        let (mut id, mut title, mut path, mut formats) =
            (String::new(), String::new(), String::new(), String::new());
        let mut commands = IndexMap::new();
        let mut entries = Vec::new();
        xml::visit(reader, |stack, element| {
            let tag = element.name.as_str();
            let text = element.text.trim();
            let parent = stack.last().map(|p| p.name.as_str());
            if parent == Some("system") {
                match tag {
                    "name" => id = text.to_owned(),
                    "fullname" => title = text.to_owned(),
                    "path" => path = text.to_owned(),
                    "extension" => formats = text.to_owned(),
                    "command" if !text.is_empty() => {
                        let label = element
                            .attr("label")
                            .map(str::trim)
                            .filter(|label| !label.is_empty())
                            .unwrap_or("Default");
                        commands.insert(label.to_owned(), Command::parse(label, text));
                    }
                    _ => {}
                }
            } else if tag == "system" {
                let trimmed = path
                    .strip_prefix("%ROMPATH%/")
                    .unwrap_or(&path)
                    .trim_end_matches('/');
                let dir = if trimmed.is_empty() {
                    id.as_str()
                } else {
                    trimmed
                };
                let installed = profile.is_some_and(|es| {
                    let folder = Path::new(&path);
                    folder.is_absolute()
                        && folder.parent() == Some(es)
                        && files::name(folder)
                            .strip_prefix("installed-")
                            .is_some_and(valid_id)
                        && !folder.is_symlink()
                        && folder.is_dir()
                });
                if valid_id(&id) && (installed || dir.split('/').all(valid_id)) {
                    let mut sys = Platform::new(&id, &title, dir, &formats);
                    sys.commands = std::mem::take(&mut commands);
                    if profile.is_none()
                        && let Some(original) = self.systems.get(&id)
                    {
                        sys.streaming_fallback(original);
                    }
                    systems.insert(id.clone(), Arc::new(sys));
                }
                id.clear();
                title.clear();
                path.clear();
                formats.clear();
                commands.clear();
            } else if tag == "entry"
                && !text.is_empty()
                && let [.., emulator, rule] = stack
                && emulator.name == "emulator"
                && rule.name == "rule"
                && rule.attr("type") == Some("androidpackage")
            {
                entries.push(text.to_owned());
            } else if tag == "emulator" {
                if let Some(key) = element.attr("name")
                    && !entries.is_empty()
                {
                    packages.insert(key.to_owned(), std::mem::take(&mut entries));
                }
                entries.clear();
            }
        })?;
        self.systems.extend(systems);
        self.packages.extend(packages);
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn system_portraits_match_the_catalog_and_their_vector_sources() {
        let root = Path::new(env!("CARGO_MANIFEST_DIR")).join("..");
        let mut ids = HashSet::new();
        for Icon { id, .. } in serde_json::from_str::<Vec<Icon>>(ICONS).unwrap() {
            assert!(ids.insert(id.clone()), "duplicate portrait {id}");
            let path = root.join(format!("assets/systems/{id}.webp"));
            let mut header = [0; 25];
            File::open(&path).unwrap().read_exact(&mut header).unwrap();
            assert_eq!(&header[..4], b"RIFF", "{id}");
            assert_eq!(&header[8..16], b"WEBPVP8L", "{id}");
            assert_eq!(header[20], 0x2f, "{id}");
            let bits = u32::from_le_bytes(header[21..25].try_into().unwrap());
            assert_eq!(bits & 0x3fff, (bits >> 14) & 0x3fff, "non-square {id}");
        }
        for (dir, ext) in [
            ("art/systems", "svg"),
            ("assets/systems", "webp"),
            ("assets/glyphs", "webp"),
        ] {
            let mut names = HashSet::new();
            for file in root.join(dir).read_dir().unwrap() {
                let path = file.unwrap().path();
                let suffix = files::extension(&path);
                assert!(
                    !dir.starts_with("assets/") || suffix != "png",
                    "unexpected {}",
                    path.display()
                );
                if suffix == ext {
                    names.insert(files::stem(&path).to_owned());
                }
            }
            if dir != "assets/glyphs" {
                assert_eq!(names, ids, "{dir}");
            }
        }
    }
    #[test]
    fn loads_every_installed_profile() {
        let cat = Catalog::default();
        assert!(cat.systems.len() >= 10);
        for p in cat.systems.values() {
            assert!(valid_id(&p.id));
            assert!(!p.extensions.is_empty());
            for cmd in p.commands.values() {
                assert!(!cmd.launcher.is_empty());
            }
        }
        assert_eq!(cat.systems["nds"].console, 18);
        assert!(cat.systems["n3ds"].dual);
        assert_eq!(cat.systems["gba"].commands["mGBA"].launcher, RETROARCH);
        assert_eq!(
            Platform::new("sfc", "", "sfc", "").console,
            cat.systems["snes"].console
        );
        assert_eq!(
            Platform::new("sfc", "", "sfc", "").portrait.as_deref(),
            Some("snes")
        );
    }
    #[test]
    fn layers_are_atomic_rules_are_scoped_and_paths_are_relative() {
        let mut cat = Catalog::default();
        let rules = r#"<ruleList><emulator name="RETROARCH"><rule type="androidpackage"><entry> </entry></rule></emulator><emulator name="OTHER"><rule type="androidpackage"><entry>org.app/.Start</entry></rule><entry>wrong/.Start</entry></emulator></ruleList>"#;
        let orig = cat.packages["RETROARCH"].clone();
        cat.layer(rules.as_bytes(), Some(Path::new("ES-DE")))
            .unwrap();
        assert_eq!(cat.packages["OTHER"], ["org.app/.Start"]);
        assert_eq!(cat.packages["RETROARCH"], orig);
        let xml = r#"<systemList><system><name>escape</name><path>%ROMPATH%/../outside</path></system><system><name>future</name><path>%ROMPATH%/a/b/</path><extra><name>wrong</name></extra><extension>.disc .M3U .iso.gz</extension><command label="empty">  </command><command label="Real">%EMULATOR_OTHER%</command></system></systemList>"#;
        assert!(
            cat.layer(
                format!("{xml}<missing>").as_bytes(),
                Some(Path::new("ES-DE"))
            )
            .is_err()
        );
        assert!(!cat.systems.contains_key("future"));
        cat.layer(xml.as_bytes(), Some(Path::new("ES-DE"))).unwrap();
        assert!(!cat.systems.contains_key("escape") && !cat.systems.contains_key("wrong"));
        let sys = &cat.systems["future"];
        assert_eq!(sys.dir, "a/b");
        assert_eq!(sys.commands.len(), 1);
        assert!(
            sys.playable("a.ISO.gz") && sys.playable("Disc.disc") && !sys.playable(".hide.disc")
        );
    }
    #[test]
    fn blank_command_label_cannot_override_an_unset_player_preference() {
        use crate::{library::entry::Entry, library::prefs::Prefs, players};

        let mut catalog = Catalog::default();
        let xml = br#"<system><name>test</name>
            <command label="">%EMULATOR_MISSING%</command>
            <command label="Ready">%EMULATOR_READY%</command>
        </system>"#;
        catalog.layer(&xml[..], None).unwrap();
        let folder = Entry::system_folder(catalog.systems["test"].clone());
        let player = players::resolve(&folder, &Prefs::default(), false, |cmd| {
            cmd.label == "Ready"
        });
        assert_eq!(player.unwrap().label, "Ready");
    }
    #[test]
    fn padded_labels_resolve_for_game_lists_and_older_saved_choices() {
        use crate::{
            library::{files, prefs::Prefs, scan::Scan, storage},
            players::{self, Installed},
        };
        let dir = tempfile::tempdir().unwrap();
        let root = dir.path();
        files::replace(
            &root.join("ES-DE/custom_systems/es_systems.xml"),
            br#"<system><name>test</name><extension>.rom</extension>
            <command label="Other">%EMULATOR_FIRST%</command>
            <command label=" Solo ">%EMULATOR_SECOND%</command></system>"#,
        )
        .unwrap();
        files::replace(&root.join("ROMs/roms/test/Hero.rom"), b"").unwrap();
        files::replace(
            &root.join("ROMs/roms/test/gamelist.xml"),
            br#"<alternativeEmulator><label> Solo </label></alternativeEmulator>"#,
        )
        .unwrap();
        let mut prefs = Prefs::default();
        let scan = Scan::run(&storage::fixture(root), &prefs, vec![]);
        let game = &scan.games[0];
        let installed = Installed::default();
        let player = installed.player(&scan.catalog, &prefs, game).unwrap();
        assert_eq!(player.label, "Solo");
        prefs.set(players::preference(game), " Other ");
        let player = installed.player(&scan.catalog, &prefs, game).unwrap();
        assert_eq!(player.label, "Other");
        let choices = installed.options(&scan.catalog, &prefs, game);
        let active = choices.iter().find(|c| c.active).unwrap();
        assert_eq!(active.id.as_deref(), Some("Other"));
    }
    #[test]
    fn installed_paths_must_belong_to_their_own_profile() {
        let tmp = tempfile::tempdir().unwrap();
        let profile = tmp.path().join("ES-DE");
        let valid = profile.join("installed-vita");
        let other = tmp.path().join("installed-other");
        for dir in [&valid, &other, &profile.join("settings")] {
            std::fs::create_dir_all(dir).unwrap();
        }
        std::os::unix::fs::symlink(&other, profile.join("installed-link")).unwrap();
        let mut cat = Catalog::default();
        for path in [
            other,
            profile.join("settings"),
            profile.join("installed-link"),
            profile.join("../installed-other"),
        ] {
            let xml = format!(
                "<system><name>outside</name><path>{}</path></system>",
                path.display()
            );
            cat.layer(xml.as_bytes(), Some(&profile)).unwrap();
            assert!(!cat.systems.contains_key("outside"));
        }
        let xml = format!(
            "<system><name>local</name><path>{}</path></system>",
            valid.display()
        );
        cat.layer(xml.as_bytes(), None).unwrap();
        assert!(!cat.systems.contains_key("local"));
        cat.layer(xml.as_bytes(), Some(&profile)).unwrap();
        assert!(cat.systems.contains_key("local"));
    }
    #[test]
    fn frontend_augmented_but_custom_replaces() {
        let mut cat = Catalog::default();
        let xml = b"<system><name>steam</name><extension>.steam</extension></system>";
        cat.layer(&xml[..], None).unwrap();
        assert!(cat.systems["steam"].playable("Game.gamehub"));
        cat.layer(&xml[..], Some(Path::new("ES-DE"))).unwrap();
        assert!(!cat.systems["steam"].playable("Game.gamehub"));
    }
    #[test]
    fn preserves_quotes_empty_extras_and_escapes() {
        assert_eq!(
            words(r#"%X% %EXTRA%="a b" '' "p\"q\\d" 'd:\games' !!"#),
            ["%X%", "%EXTRA%=a b", "", "p\"q\\d", "d:\\games", "!!"]
        );
    }
}
