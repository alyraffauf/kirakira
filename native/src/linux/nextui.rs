//! NextUI's SD card layout. Each `Roms/<Name> (TAG)` folder is a system
//! when an emulator pak for TAG exists, and box art sits in `.media`.
use crate::{
    library::{
        catalog::{Command, Platform, valid_id},
        entry::{Entry, Fields, Picture},
        files,
        scan::{self, Scan},
    },
    players,
};
use indexmap::IndexMap;
use std::{
    collections::{HashMap, HashSet},
    path::{Path, PathBuf},
    sync::Arc,
};

/// KiraKira systems by NextUI pak tag. The first tag is the system's own;
/// the others are alternate emulators that keep a system of their own.
const SYSTEMS: &[(&str, &[&str])] = &[
    ("gb", &["GB", "SGB"]),
    ("gbc", &["GBC"]),
    ("gba", &["GBA", "MGBA"]),
    ("nes", &["FC", "NES"]),
    ("fds", &["FDS"]),
    ("snes", &["SFC", "SUPA", "SNES"]),
    ("genesis", &["MD", "GEN"]),
    ("mastersystem", &["SMS"]),
    ("gamegear", &["GG"]),
    ("segacd", &["SEGACD", "MDCD"]),
    ("sega32x", &["32X"]),
    ("saturn", &["SATURN"]),
    ("dreamcast", &["DC"]),
    ("psx", &["PS", "PSX"]),
    ("psp", &["PSP"]),
    ("n64", &["N64"]),
    ("nds", &["NDS"]),
    ("pcengine", &["PCE", "TG16"]),
    ("pcenginecd", &["PCECD"]),
    ("pcfx", &["PCFX"]),
    ("pokemini", &["PKM"]),
    ("virtualboy", &["VB"]),
    ("gameandwatch", &["GW"]),
    ("ngp", &["NGP"]),
    ("ngpc", &["NGPC"]),
    ("wonderswan", &["WS"]),
    ("wonderswancolor", &["WSC"]),
    ("atarilynx", &["LYNX"]),
    ("atari2600", &["A2600"]),
    ("atari5200", &["A5200"]),
    ("atari7800", &["A7800"]),
    ("atari800", &["A800"]),
    ("atarijaguar", &["JAGUAR"]),
    ("colecovision", &["COLECO"]),
    ("intellivision", &["INTV"]),
    ("vectrex", &["VECTREX"]),
    ("odyssey2", &["ODYSSEY", "O2"]),
    ("supervision", &["SUPERVISION"]),
    ("pico8", &["P8", "PICO", "PICO8"]),
    ("tic80", &["TIC"]),
    ("msx", &["MSX"]),
    ("c64", &["C64"]),
    ("amiga", &["AMIGA"]),
    ("amstradcpc", &["CPC"]),
    ("zxspectrum", &["ZXS", "ZX"]),
    ("x68000", &["X68000"]),
    ("dos", &["DOS"]),
    ("scummvm", &["SCUMMVM"]),
    ("ports", &["PORTS"]),
    ("3do", &["3DO"]),
    ("neogeo", &["NEOGEO"]),
    ("neogeocd", &["NEOCD"]),
    ("cps", &["CPS1", "CPS2", "CPS3"]),
    ("arcade", &["FBN", "FBNEO", "MAME", "ARCADE"]),
];
/// The system a tag shows as, and the id it keeps. An id depends only on its
/// tag, so play history stays put when folders are added or renamed.
fn system(tag: &str) -> (Option<&'static str>, String) {
    let tag = tag.to_ascii_uppercase();
    let Some((base, tags)) = SYSTEMS
        .iter()
        .find(|(_, tags)| tags.contains(&tag.as_str()))
    else {
        return (None, tag.to_ascii_lowercase());
    };
    if tags[0] == tag {
        return (Some(base), (*base).to_owned());
    }
    let id = tag.to_ascii_lowercase();
    let taken = SYSTEMS.iter().any(|(other, _)| *other == id);
    (Some(base), if taken { format!("{id}.pak") } else { id })
}
/// `01) Game Boy Advance (GBA)` is shown as `Game Boy Advance`, tag `GBA`.
pub fn parse(folder: &str) -> Option<(String, &str)> {
    let open = folder.rfind('(')?;
    let tag = folder[open + 1..].strip_suffix(')')?.trim();
    if tag.is_empty() {
        return None;
    }
    let mut title = folder[..open].trim();
    if let Some((number, rest)) = title.split_once(") ")
        && !number.is_empty()
        && number.bytes().all(|b| b.is_ascii_digit())
    {
        title = rest.trim();
    }
    Some((if title.is_empty() { tag } else { title }.to_owned(), tag))
}

pub struct Card {
    pub root: PathBuf,
    pub platform: String,
}
pub struct Library {
    pub scan: Scan,
    /// Each system's emulator `launch.sh`, by system id.
    pub emulators: HashMap<String, PathBuf>,
}
impl Card {
    pub fn roms(&self) -> PathBuf {
        self.root.join("Roms")
    }
    /// User paks win over the paks NextUI ships, as in NextUI.
    pub fn emulator(&self, tag: &str) -> Option<PathBuf> {
        let pak = format!("{tag}.pak");
        [
            self.root.join("Emus").join(&self.platform).join(&pak),
            self.root
                .join(".system")
                .join(&self.platform)
                .join("paks/Emus")
                .join(&pak),
        ]
        .into_iter()
        .map(|p| p.join("launch.sh"))
        .find(|p| p.is_file())
    }
    pub fn scan(&self) -> Library {
        let mut scan = Scan {
            roots: vec![self.roms()],
            ..Default::default()
        };
        let mut folders: Vec<_> = std::fs::read_dir(self.roms())
            .into_iter()
            .flatten()
            .flatten()
            .filter(|e| e.path().is_dir())
            .map(|e| e.file_name().to_string_lossy().into_owned())
            .filter(|n| !n.starts_with('.'))
            .collect();
        folders.sort_by_key(|n| n.to_lowercase());
        // Folders that share a tag share an emulator, so they form one system.
        let mut tags: IndexMap<String, Vec<(String, String)>> = IndexMap::new();
        for folder in folders {
            if let Some((title, tag)) = parse(&folder) {
                let tag = tag.to_ascii_uppercase();
                tags.entry(tag).or_default().push((title, folder));
            }
        }
        let mut emulators = HashMap::new();
        for (tag, folders) in tags {
            let (base, id) = system(&tag);
            let Some(launch) = self.emulator(&tag) else {
                continue;
            };
            if !valid_id(&id) {
                continue;
            }
            let found: Vec<_> = folders
                .iter()
                .map(|(_, folder)| {
                    let dir = self.roms().join(folder);
                    let roms = roms(&dir, &mut scan.warnings);
                    (folder, dir, roms)
                })
                .filter(|(_, _, roms)| !roms.is_empty())
                .collect();
            let Some((first, _, _)) = found.first() else {
                continue;
            };
            let formats: HashSet<_> = found
                .iter()
                .flat_map(|(_, _, roms)| roms)
                .map(|r| files::extension(r).to_ascii_lowercase())
                .collect();
            let title = &folders.iter().find(|(_, f)| f == *first).unwrap().0;
            let platform = Platform::external(
                &id,
                title,
                first,
                &formats.into_iter().collect::<Vec<_>>().join(" "),
                base.unwrap_or(&id),
                Command::parse(&format!("{tag}.pak"), players::INJECT),
            );
            let platform = Arc::new(platform);
            for (n, (folder, dir, roms)) in found.iter().enumerate() {
                let names = names(dir);
                for rom in roms {
                    let relative = rom
                        .strip_prefix(dir)
                        .unwrap_or(rom)
                        .to_string_lossy()
                        .into_owned();
                    let mut fields = Fields::new();
                    if let Some(name) = names.get(&relative) {
                        fields.insert("name".into(), name.clone());
                    }
                    // The first folder keeps plain keys; later ones are kept apart.
                    let key = if n == 0 {
                        relative
                    } else {
                        format!("{folder}/{relative}")
                    };
                    let mut entry = Entry::game(platform.clone(), rom.clone(), &key, fields);
                    entry.art.cover = Picture::file(art(rom));
                    scan.games.push(entry);
                }
            }
            emulators.insert(id, launch);
            scan.systems.push(platform);
        }
        Library { scan, emulators }
    }
}
/// NextUI's optional `map.txt` renames files: `file<TAB>Display name`.
fn names(dir: &Path) -> HashMap<String, String> {
    let Ok(text) = std::fs::read_to_string(dir.join("map.txt")) else {
        return HashMap::new();
    };
    text.lines()
        .filter_map(|l| l.split_once('\t'))
        .map(|(file, name)| (file.trim().to_owned(), name.trim().to_owned()))
        .filter(|(file, name)| !file.is_empty() && !name.is_empty())
        .collect()
}
fn art(rom: &Path) -> Option<PathBuf> {
    let stem = files::stem(rom);
    let path = rom.parent()?.join(".media").join(format!("{stem}.png"));
    path.is_file().then_some(path)
}
/// Playlists stand in for their discs and cue sheets for their tracks.
fn roms(dir: &Path, warnings: &mut Vec<String>) -> Vec<PathBuf> {
    let mut found = IndexMap::new();
    let mut pending = vec![dir.to_owned()];
    while let Some(dir) = pending.pop() {
        let mut paths: Vec<PathBuf> = std::fs::read_dir(&dir)
            .into_iter()
            .flatten()
            .flatten()
            .map(|e| e.path())
            .filter(|p| !files::name(p).starts_with('.'))
            .collect();
        paths.sort();
        for path in paths {
            let Ok(info) = path.metadata() else { continue };
            if info.is_dir() {
                pending.push(path);
            } else if info.is_file() && !files::name(&path).eq_ignore_ascii_case("map.txt") {
                found.insert(path, info);
            }
        }
    }
    scan::unreferenced(found, dir, warnings)
        .into_keys()
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs;
    #[test]
    fn folder_names_give_title_and_tag() {
        assert_eq!(parse("Game Boy (GB)"), Some(("Game Boy".into(), "GB")));
        assert_eq!(
            parse("01) Super Nintendo (SFC)"),
            Some(("Super Nintendo".into(), "SFC"))
        );
        assert_eq!(parse("(PS)"), Some(("PS".into(), "PS")));
        assert_eq!(parse("Homebrew"), None);
        assert_eq!(parse("Bad ()"), None);
    }
    #[test]
    fn scan_keeps_systems_with_emulators_and_their_art() {
        let card = tempfile::tempdir().unwrap();
        let root = card.path();
        let write = |p: &str| {
            let p = root.join(p);
            fs::create_dir_all(p.parent().unwrap()).unwrap();
            fs::write(p, b"x").unwrap();
        };
        write(".system/tg5040/paks/Emus/GB.pak/launch.sh");
        write("Emus/tg5040/PS.pak/launch.sh");
        write("Emus/tg5040/SGB.pak/launch.sh");
        write("Roms/Super Game Boy (SGB)/Tetris.gb");
        write("Roms/Game Boy (GB)/Tetris.gb");
        write("Roms/Game Boy (GB)/.media/Tetris.png");
        write("Roms/Game Boy (GB)/map.txt");
        fs::write(
            root.join("Roms/Game Boy (GB)/map.txt"),
            "Tetris.gb\tTetris DX\n",
        )
        .unwrap();
        write("Roms/Game Boy Hacks (GB)/Hack.gb");
        let text = |p: &str, body: &str| fs::write(root.join(p), body).unwrap();
        write("Roms/PlayStation (PS)/Game/Game.m3u");
        write("Roms/PlayStation (PS)/Game/Game (Disc 1).cue");
        write("Roms/PlayStation (PS)/Game/Game (Disc 1).bin");
        write("Roms/PlayStation (PS)/Game/Loose.chd");
        text("Roms/PlayStation (PS)/Game/Game.m3u", "Game (Disc 1).cue\n");
        text(
            "Roms/PlayStation (PS)/Game/Game (Disc 1).cue",
            "FILE \"Game (Disc 1).bin\" BINARY\n",
        );
        write("Roms/PlayStation (PS)/Other.cue");
        text(
            "Roms/PlayStation (PS)/Other.cue",
            "FILE \"Other.bin\" BINARY\n",
        );
        write("Roms/PlayStation (PS)/Other.bin");
        write("Roms/PlayStation (PS)/Stray.bin");
        write("Roms/Game Gear (GG)/Sonic.gg");
        let card = Card {
            root: root.into(),
            platform: "tg5040".into(),
        };
        let lib = card.scan();
        let ids: Vec<_> = lib.scan.systems.iter().map(|s| s.id.as_str()).collect();
        assert_eq!(ids, ["gb", "psx", "sgb"], "Game Gear has no emulator");
        let keys: Vec<_> = lib.scan.games.iter().map(|g| g.key.as_str()).collect();
        assert_eq!(
            keys,
            [
                "gb/Tetris.gb",
                "gb/Game Boy Hacks (GB)/Hack.gb",
                "psx/Other.cue",
                "psx/Stray.bin",
                "psx/Game/Game.m3u",
                "psx/Game/Loose.chd",
                "sgb/Tetris.gb",
            ],
        );
        assert_eq!(lib.scan.games[0].title, "Tetris DX");
        assert!(lib.scan.games[0].art.cover.exists());
        assert!(lib.emulators["psx"].ends_with("Emus/tg5040/PS.pak/launch.sh"));
        assert_eq!(lib.scan.systems[0].portrait.as_deref(), Some("gb"));
        assert_eq!(lib.scan.systems[2].portrait, lib.scan.systems[0].portrait);
        let pak: Vec<_> = lib.scan.systems[2]
            .commands()
            .map(|c| c.display())
            .collect();
        assert_eq!(pak, ["SGB.pak"]);
    }
    #[test]
    fn alternate_tags_keep_their_own_ids() {
        assert_eq!(system("gb"), (Some("gb"), "gb".into()));
        assert_eq!(system("SGB"), (Some("gb"), "sgb".into()));
        assert_eq!(system("NES"), (Some("nes"), "nes.pak".into()));
        assert_eq!(system("HOMEBREW"), (None, "homebrew".into()));
    }
}
