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
    collections::{BTreeSet, HashMap, HashSet},
    os::unix::fs::MetadataExt,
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
struct RomFolder {
    title: String,
    folder: String,
    dir: PathBuf,
    roms: Vec<PathBuf>,
}

impl RomFolder {
    fn games(self, platform: &Arc<Platform>) -> impl Iterator<Item = Entry> {
        let mut maps = HashMap::new();
        self.roms.into_iter().map(move |rom| {
            let relative = rom
                .strip_prefix(&self.dir)
                .unwrap_or(&rom)
                .to_string_lossy();
            // Keep keys stable when other folders with this tag change.
            let key = format!("{}/{relative}", self.folder);
            let (name, cover) = describe(&rom, &self.dir, &mut maps);
            let mut fields = Fields::new();
            if let Some(name) = name {
                fields.insert("name".into(), name);
            }
            let mut entry = Entry::game(platform.clone(), rom, &key, fields);
            entry.art.cover = Picture::file(cover);
            entry
        })
    }
}

fn formats<'a>(roms: impl Iterator<Item = &'a PathBuf>) -> String {
    roms.map(|rom| files::extension(rom).to_ascii_lowercase())
        .filter(|ext| !ext.is_empty())
        .collect::<BTreeSet<_>>()
        .into_iter()
        .collect::<Vec<_>>()
        .join(" ")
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
        let mut seen_dirs = HashSet::new();
        let mut folders: Vec<_> = std::fs::read_dir(self.roms())
            .into_iter()
            .flatten()
            .flatten()
            .filter_map(|e| {
                let path = e.path();
                let meta = path.metadata().ok()?;
                if !meta.is_dir() || !seen_dirs.insert((meta.dev(), meta.ino())) {
                    return None;
                }
                let name = e.file_name().to_string_lossy().into_owned();
                (!name.starts_with('.')).then_some(name)
            })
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
                .into_iter()
                .filter_map(|(title, folder)| {
                    let dir = self.roms().join(&folder);
                    let roms = roms(&dir, &mut scan.warnings);
                    (!roms.is_empty()).then_some(RomFolder {
                        title,
                        folder,
                        dir,
                        roms,
                    })
                })
                .collect();
            let Some(first) = found.first() else {
                continue;
            };
            let platform = Platform::external(
                &id,
                &first.title,
                &first.folder,
                &formats(found.iter().flat_map(|f| &f.roms)),
                base.unwrap_or(&id),
                Command::parse(&format!("{tag}.pak"), players::INJECT),
            );
            let platform = Arc::new(platform);
            scan.games
                .extend(found.into_iter().flat_map(|folder| folder.games(&platform)));
            emulators.insert(id, launch);
            scan.systems.push(platform);
        }
        Library { scan, emulators }
    }
}
/// Where minarch looks for the save state slot to resume.
const RESUME_SLOT: &str = "/tmp/resume_slot.txt";
/// Get a game ready the way NextUI does: a playlist starts at its first
/// disc, and minarch resumes from the hidden slot it saves on exit.
pub fn prepare(rom: &Path) -> PathBuf {
    let _ = std::fs::write(RESUME_SLOT, "8");
    first_disc(rom)
}
fn first_disc(rom: &Path) -> PathBuf {
    if !files::extension(rom).eq_ignore_ascii_case("m3u") {
        return rom.to_owned();
    }
    std::fs::read_to_string(rom)
        .ok()
        .and_then(|text| {
            let line = text
                .strip_prefix('\u{feff}')
                .unwrap_or(&text)
                .lines()
                .map(str::trim)
                .find(|l| !l.is_empty() && !l.starts_with('#'))?;
            let normalized = line.replace('\\', "/");
            Some(rom.with_file_name(normalized))
        })
        .filter(|disc| disc.is_file())
        .unwrap_or_else(|| rom.to_owned())
}
/// A game's display name and box art. NextUI shows a folder holding a
/// playlist or cue sheet of its own name as that one game, so such a game
/// uses the folder's name and art in the folder above.
fn describe(
    rom: &Path,
    top: &Path,
    maps: &mut HashMap<PathBuf, HashMap<String, String>>,
) -> (Option<String>, Option<PathBuf>) {
    let mut lookup = |dir: &Path, file: &str| {
        maps.entry(dir.to_owned())
            .or_insert_with(|| names(dir))
            .get(file)
            .cloned()
    };
    let Some(dir) = rom.parent() else {
        return (None, None);
    };
    let stem = files::stem(rom);
    let folder = files::name(dir);
    let (mut name, mut cover) = (None, None);
    if let Some(above) = dir.parent()
        && dir != top
        && stem == folder
    {
        (name, cover) = (lookup(above, folder), art(above, folder));
    }
    (
        name.or_else(|| lookup(dir, files::name(rom))),
        cover.or_else(|| art(dir, stem)),
    )
}
/// NextUI's optional `map.txt` renames a directory's files:
/// `file<TAB>Display name`.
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
fn art(dir: &Path, stem: &str) -> Option<PathBuf> {
    let path = dir.join(".media").join(format!("{stem}.png"));
    path.is_file().then_some(path)
}
/// Playlists stand in for their discs and cue sheets for their tracks.
fn roms(dir: &Path, warnings: &mut Vec<String>) -> Vec<PathBuf> {
    let mut found = IndexMap::new();
    let mut visited = HashSet::new();
    if let Ok(meta) = dir.metadata() {
        visited.insert((meta.dev(), meta.ino()));
    }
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
                if visited.insert((info.dev(), info.ino())) {
                    pending.push(path);
                }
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
    fn platform_formats_are_sorted_and_unique_across_folders() {
        let paths = [
            "Games/A.ZIP",
            "Games/B.gb",
            "Hacks/C.zip",
            "Hacks/D.GBC",
            "Games/README",
        ]
        .map(PathBuf::from);
        assert_eq!(formats(paths.iter()), "gb gbc zip");
        assert_eq!(formats(paths.iter().rev()), "gb gbc zip");
    }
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
        write("Roms/Empty (GB)/map.txt");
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
        text(
            "Roms/PlayStation (PS)/Game/Game.m3u",
            "\u{feff}#EXTM3U\nGame (Disc 1).cue\n",
        );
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
        write("Roms/PlayStation (PS)/.media/Game.png");
        text("Roms/PlayStation (PS)/map.txt", "Game\tGame Deluxe\n");
        write("Roms/Game Gear (GG)/Sonic.gg");
        let card = Card {
            root: root.into(),
            platform: "tg5040".into(),
        };
        let lib = card.scan();
        let ids: Vec<_> = lib.scan.systems.iter().map(|s| s.id.as_str()).collect();
        assert_eq!(ids, ["gb", "psx", "sgb"], "Game Gear has no emulator");
        assert_eq!(lib.scan.systems[0].title, "Game Boy");
        let keys: Vec<_> = lib.scan.games.iter().map(|g| g.key.as_str()).collect();
        assert_eq!(
            keys,
            [
                "gb/Game Boy (GB)/Tetris.gb",
                "gb/Game Boy Hacks (GB)/Hack.gb",
                "psx/PlayStation (PS)/Other.cue",
                "psx/PlayStation (PS)/Stray.bin",
                "psx/PlayStation (PS)/Game/Game.m3u",
                "psx/PlayStation (PS)/Game/Loose.chd",
                "sgb/Super Game Boy (SGB)/Tetris.gb",
            ],
        );
        assert_eq!(lib.scan.games[0].title, "Tetris DX");
        let game = &lib.scan.games[4];
        assert_eq!(
            game.title, "Game Deluxe",
            "a folder game uses the folder's name"
        );
        assert!(game.art.cover.exists());
        assert_eq!(
            first_disc(game.rom().unwrap()),
            root.join("Roms/PlayStation (PS)/Game/Game (Disc 1).cue")
        );
        assert_eq!(
            first_disc(lib.scan.games[2].rom().unwrap()),
            lib.scan.games[2].rom().unwrap()
        );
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
    #[test]
    fn first_disc_handles_bom_comments_and_backslashes_and_scan_skips_symlink_cycles() {
        let dir = tempfile::tempdir().unwrap();
        let root = dir.path();
        fs::create_dir_all(root.join("Emus/tg5040/PS.pak")).unwrap();
        fs::write(root.join("Emus/tg5040/PS.pak/launch.sh"), "#!/bin/sh\n").unwrap();
        let ps = root.join("Roms/PlayStation (PS)");
        fs::create_dir_all(ps.join("Discs")).unwrap();
        let disc = ps.join("Discs/Game (Disc 1).chd");
        fs::write(&disc, b"disc").unwrap();
        let m3u = ps.join("Game.m3u");
        fs::write(
            &m3u,
            "\u{feff}#EXTM3U\r\n  # comment\r\nDiscs\\Game (Disc 1).chd\r\n",
        )
        .unwrap();
        #[cfg(unix)]
        std::os::unix::fs::symlink(&ps, ps.join("Discs/loop")).unwrap();

        assert_eq!(first_disc(&m3u), disc);
        let card = Card {
            root: root.into(),
            platform: "tg5040".into(),
        };
        let lib = card.scan();
        let keys: Vec<_> = lib.scan.games.iter().map(|g| g.key.as_str()).collect();
        assert_eq!(keys, ["psx/PlayStation (PS)/Game.m3u"]);
    }
}
