use super::*;
use crate::{
    library::{catalog::Platform, embedded},
    services::achievements::cartridge,
};
use std::fs;

const MEMBERS: &[(&str, bool)] = &[
    ("Game.nds", true),
    ("Region/Game.nDs", true),
    ("._Game.nds", false),
    ("Region/.hidden.NDS", false),
    ("__MACOSX/Game.nds", false),
    ("__MACOSX/Region/Game.nds", false),
    ("Other.gba", false),
    ("Nested.ZIP", false),
    ("Folder.nds/", false),
];

fn cartridge_image() -> Vec<u8> {
    let mut rom = vec![0; 0x640];
    for (field, n) in [
        (0x20, 516u32),
        (0x30, 512),
        (0x2c, 4),
        (0x3c, 4),
        (0x68, 0x400),
    ] {
        rom[field..field + 4].copy_from_slice(&n.to_le_bytes());
    }
    rom[512..520].copy_from_slice(b"arm7arm9");
    rom[0x420] = 0x11;
    rom[0x622] = 31;
    rom
}

proptest! {
    #![proptest_config(disk_cases())]

    #[test]
    fn cover_and_achievement_match_the_only_visible_cartridge(
        members in prop::collection::vec((prop::sample::select(MEMBERS), any::<bool>()), 1..=8),
        wrapped in any::<bool>()
    ) {
        let temp = tempfile::tempdir().unwrap();
        let root = temp.path();
        let raw = root.join("Game.nds");
        let path = root.join("Game.ZiP");
        let rom = cartridge_image();
        let mut decoy = rom.clone();
        decoy[0x622] = 1;
        let rom = if wrapped { wrapped_ds(&rom) } else { rom };
        fs::write(&raw, &rom).unwrap();
        let count = members.iter().filter(|((_, visible), _)| *visible).count();
        let entries = members.into_iter().enumerate().map(|(i, ((leaf, visible), windows))| {
            let name = format!("{i}/{leaf}").replace('/', if windows { "\\" } else { "/" });
            let data = if visible { &rom } else { &decoy };
            (name, (!leaf.ends_with('/')).then_some(data.as_slice()))
        });
        write_archive(&path, zip::CompressionMethod::Deflated, entries);

        let system = Platform::new("nds", "Nintendo DS", "nds", "nds zip");
        let cover = |file: &std::path::Path| embedded::cached(file, root, false).map(|p| fs::read(p).unwrap());
        let expected = (count == 1).then(|| cartridge::compute(&system, &raw).unwrap());
        prop_assert_eq!(cartridge::compute(&system, &path).ok(), expected);
        let actual = cover(&path);
        prop_assert_eq!(actual.is_some(), count == 1);
        if let Some(png) = actual {
            prop_assert!(png == cover(&raw).unwrap());
        }
        prop_assert_eq!(embedded::cached(&path, root, true), None);
    }
}
