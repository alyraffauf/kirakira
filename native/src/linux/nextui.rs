//! NextUI's SD card layout. Each `Roms/<Name> (TAG)` folder is a system
//! when an emulator pak for TAG exists, and box art sits in `.media`.
use crate::library::{
    catalog::{Platform, valid_id},
    entry::{Entry, Fields, Picture},
    files,
    scan::Scan,
};
use std::{
    collections::{HashMap, HashSet},
    path::{Path, PathBuf},
    sync::Arc,
};

/// The KiraKira system whose icon and profile match a NextUI pak tag.
fn system(tag: &str) -> Option<&'static str> {
    Some(match tag.to_ascii_uppercase().as_str() {
        "GB" | "SGB" => "gb",
        "GBC" => "gbc",
        "GBA" | "MGBA" => "gba",
        "FC" | "NES" => "nes",
        "FDS" => "fds",
        "SFC" | "SUPA" | "SNES" => "snes",
        "MD" | "GEN" => "genesis",
        "SMS" => "mastersystem",
        "GG" => "gamegear",
        "SEGACD" | "MDCD" => "segacd",
        "32X" => "sega32x",
        "SATURN" => "saturn",
        "DC" => "dreamcast",
        "PS" | "PSX" => "psx",
        "PSP" => "psp",
        "N64" => "n64",
        "NDS" => "nds",
        "PCE" | "TG16" => "pcengine",
        "PCECD" => "pcenginecd",
        "PCFX" => "pcfx",
        "PKM" => "pokemini",
        "VB" => "virtualboy",
        "GW" => "gameandwatch",
        "NGP" => "ngp",
        "NGPC" => "ngpc",
        "WS" => "wonderswan",
        "WSC" => "wonderswancolor",
        "LYNX" => "atarilynx",
        "A2600" => "atari2600",
        "A5200" => "atari5200",
        "A7800" => "atari7800",
        "A800" => "atari800",
        "JAGUAR" => "atarijaguar",
        "COLECO" => "colecovision",
        "INTV" => "intellivision",
        "VECTREX" => "vectrex",
        "ODYSSEY" | "O2" => "odyssey2",
        "SUPERVISION" => "supervision",
        "PICO" | "P8" | "PICO8" => "pico8",
        "TIC" => "tic80",
        "MSX" => "msx",
        "C64" => "c64",
        "AMIGA" => "amiga",
        "CPC" => "amstradcpc",
        "ZXS" | "ZX" => "zxspectrum",
        "X68000" => "x68000",
        "DOS" => "dos",
        "SCUMMVM" => "scummvm",
        "PORTS" => "ports",
        "3DO" => "3do",
        "NEOGEO" => "neogeo",
        "NEOCD" => "neogeocd",
        "CPS1" | "CPS2" | "CPS3" => "cps",
        "FBN" | "FBNEO" | "MAME" | "ARCADE" => "arcade",
        _ => return None,
    })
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
        let mut emulators = HashMap::new();
        let mut folders: Vec<_> = std::fs::read_dir(self.roms())
            .into_iter()
            .flatten()
            .flatten()
            .filter(|e| e.path().is_dir())
            .map(|e| e.file_name().to_string_lossy().into_owned())
            .filter(|n| !n.starts_with('.'))
            .collect();
        folders.sort_by_key(|n| n.to_lowercase());
        let mut taken = HashSet::new();
        for folder in folders {
            let Some((title, tag)) = parse(&folder) else {
                continue;
            };
            let Some(launch) = self.emulator(tag) else {
                continue;
            };
            let dir = self.roms().join(&folder);
            let roms = roms(&dir);
            if roms.is_empty() {
                continue;
            }
            let known = system(tag).filter(|id| !taken.contains(*id));
            let id = known.map_or_else(|| tag.to_ascii_lowercase(), str::to_owned);
            if !valid_id(&id) || !taken.insert(id.clone()) {
                continue;
            }
            let formats: HashSet<_> = roms
                .iter()
                .map(|r| files::extension(r).to_ascii_lowercase())
                .collect();
            let mut platform = Platform::new(
                &id,
                &title,
                &folder,
                &formats.into_iter().collect::<Vec<_>>().join(" "),
            );
            if known.is_none()
                && let Some(base) = system(tag)
            {
                platform.borrow_art(base);
            }
            let platform = Arc::new(platform);
            let names = names(&dir);
            for rom in roms {
                let relative = rom
                    .strip_prefix(&dir)
                    .unwrap_or(&rom)
                    .to_string_lossy()
                    .into_owned();
                let mut fields = Fields::new();
                if let Some(name) = names.get(&relative) {
                    fields.insert("name".into(), name.clone());
                }
                let mut entry = Entry::game(platform.clone(), rom.clone(), &relative, fields);
                entry.art.cover = Picture::file(art(&rom));
                scan.games.push(entry);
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
fn roms(dir: &Path) -> Vec<PathBuf> {
    let mut out = Vec::new();
    let mut pending = vec![dir.to_owned()];
    while let Some(dir) = pending.pop() {
        let mut found: Vec<PathBuf> = std::fs::read_dir(&dir)
            .into_iter()
            .flatten()
            .flatten()
            .map(|e| e.path())
            .filter(|p| !files::name(p).starts_with('.'))
            .collect();
        found.sort();
        let has = |ext: &str| {
            found
                .iter()
                .any(|p| p.is_file() && files::extension(p).eq_ignore_ascii_case(ext))
        };
        let (m3u, cue) = (has("m3u"), has("cue"));
        for path in found {
            if path.is_dir() {
                pending.push(path);
                continue;
            }
            let ext = files::extension(&path).to_ascii_lowercase();
            let skip = files::name(&path).eq_ignore_ascii_case("map.txt")
                || m3u && ext != "m3u"
                || cue && ext == "bin";
            if !skip {
                out.push(path);
            }
        }
    }
    out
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
        write("Roms/PlayStation (PS)/Game/Game.m3u");
        write("Roms/PlayStation (PS)/Game/Game (Disc 1).cue");
        write("Roms/PlayStation (PS)/Other.cue");
        write("Roms/PlayStation (PS)/Other.bin");
        write("Roms/Game Gear (GG)/Sonic.gg");
        let card = Card {
            root: root.into(),
            platform: "tg5040".into(),
        };
        let lib = card.scan();
        let ids: Vec<_> = lib.scan.systems.iter().map(|s| s.id.as_str()).collect();
        assert_eq!(ids, ["gb", "psx", "sgb"], "Game Gear has no emulator");
        let titles: Vec<_> = lib.scan.games.iter().map(|g| g.title.as_str()).collect();
        assert_eq!(titles, ["Tetris DX", "Other", "Game", "Tetris"]);
        assert_eq!(lib.scan.games[3].key, "sgb/Tetris.gb");
        assert!(lib.scan.games[0].art.cover.exists());
        assert_eq!(lib.scan.games[0].key, "gb/Tetris.gb");
        assert!(lib.emulators["psx"].ends_with("Emus/tg5040/PS.pak/launch.sh"));
        assert_eq!(lib.scan.systems[0].portrait.as_deref(), Some("gb"));
        assert_eq!(lib.scan.systems[2].portrait, lib.scan.systems[0].portrait);
    }
}
