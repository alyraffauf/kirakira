use super::*;
use crate::library::{files, prefs::Prefs, scan::Scan, storage};
use std::{
    collections::{BTreeSet, HashMap},
    fs,
    path::Path,
};

#[derive(Clone, Copy, Debug, PartialEq)]
enum State {
    Missing,
    Hidden,
    Normal,
    Starred,
}
use State::*;
const STATES: [State; 4] = [Missing, Hidden, Normal, Starred];
const TITLE: &str = "Game & Co. (2)";
fn row(ext: &str, state: State) -> String {
    if state == Missing {
        return String::new();
    }
    format!(
        "<game><path>./Game &amp; Co. (2).{ext}</path><name>Label &amp; {ext}</name><hidden>{}</hidden><favorite>{}</favorite></game>",
        state == Hidden,
        state == Starred
    )
}
/// Exhaust all 96 combinations of same-stem records, XML order and media type.
#[test]
fn distinct_metadata_and_file_only_artwork() {
    let temp = tempfile::tempdir().unwrap();
    let root = temp.path();
    let roms = root.join("roms/gba");
    for ext in ["gba", "zip", "sav", "srm"] {
        files::replace(&roms.join(format!("{TITLE}.{ext}")), b"").unwrap();
    }
    fs::create_dir(roms.join("Empty.gba")).unwrap();
    fs::write(roms.join(".partial.gba"), []).unwrap();
    let gamelist = root.join("ES-DE/gamelists/gba/gamelist.xml");
    let media = root.join("ES-DE/downloaded_media/gba");
    let preferred = media.join(format!("covers/{TITLE}.PNG"));
    let fallback = media.join(format!("miximages/{TITLE}.jpg"));
    files::replace(&fallback, b"").unwrap();
    for kind in 0..3 {
        match kind {
            1 => fs::create_dir_all(&preferred).unwrap(),
            2 => {
                fs::remove_dir(&preferred).unwrap();
                files::replace(&preferred, b"").unwrap();
            }
            _ => {}
        }
        for raw in STATES {
            for zip in STATES {
                for reverse in [true, false] {
                    let rows = row("gba", raw) + &row("zip", zip);
                    let other = row("sav", Hidden) + &row("gba", Hidden).replace("./", "./nested/");
                    let body = if reverse {
                        other + &rows
                    } else {
                        rows + &other
                    };
                    files::replace(
                        &gamelist,
                        format!("<alternativeEmulator/><gameList>{body}</gameList>").as_bytes(),
                    )
                    .unwrap();
                    let s = Scan::read(
                        vec![root.join("roms")],
                        vec![root.into()],
                        Default::default(),
                        &Default::default(),
                        &root.join("private"),
                    );
                    assert!(s.warnings.is_empty(), "{:?}", s.warnings);
                    let mut expected =
                        std::collections::BTreeMap::from([("gba", raw), ("zip", zip)]);
                    expected.retain(|_, state| *state != Hidden);
                    assert_eq!(s.systems.len(), usize::from(!expected.is_empty()));
                    for e in s.games {
                        let ext = e.key.rsplit_once('.').unwrap().1;
                        let state = expected
                            .remove(ext)
                            .expect("Unexpected or duplicated title");
                        assert_eq!(e.key, format!("gba/{TITLE}.{ext}"));
                        assert_eq!(
                            e.title,
                            if state == Missing {
                                TITLE.into()
                            } else {
                                format!("Label & {ext}")
                            }
                        );
                        assert_eq!(e.favorite, state == Starred);
                        assert_eq!(
                            e.art.cover.path.as_ref(),
                            Some(if kind == 2 { &preferred } else { &fallback })
                        );
                    }
                    assert!(expected.is_empty(), "{expected:?}");
                }
            }
        }
    }
}

const ROMS: [&str; 3] = ["Twin.gba", "Twin.zip", "Japan/Twin.gba"];

#[derive(Debug)]
struct Profile {
    // None means no file. Missing means a file without an ES-DE record.
    files: [Option<State>; 3],
    player: &'static str,
    inline: bool,
}

fn profile() -> impl Strategy<Value = Profile> {
    (
        prop::array::uniform3(prop::option::of(prop::sample::select(&STATES))),
        prop::sample::select(&["", "mGBA", "VBA-M"]),
        any::<bool>(),
    )
        .prop_map(|(files, player, inline)| Profile {
            files,
            player,
            inline,
        })
}

impl Profile {
    fn write(&self, volume: &Path) {
        let system = volume.join("ROMs/roms/gba");
        fs::create_dir_all(system.join("Japan")).unwrap();
        let mut xml = String::from("<gameList>");
        let name = volume.file_name().unwrap().to_str().unwrap();
        for (path, state) in ROMS.into_iter().zip(self.files) {
            let Some(state) = state else { continue };
            fs::write(system.join(path), []).unwrap();
            if state != Missing {
                xml.push_str(&format!(
                    "<game><path>.\\{}</path><name><![CDATA[{name} & {path}]]></name>\
                     <favorite>{}</favorite><hidden>{}</hidden></game>",
                    path.replace('/', "\\"),
                    state == Starred,
                    state == Hidden
                ));
            }
        }
        xml.push_str(&format!(
            "</gameList><alternativeEmulator><label>{}</label></alternativeEmulator>",
            self.player
        ));
        let list = volume.join("ES-DE/gamelists/gba/gamelist.xml");
        fs::create_dir_all(list.parent().unwrap()).unwrap();
        if self.inline {
            let old = "<alternativeEmulator><label>Old</label></alternativeEmulator>";
            fs::write(list, old).unwrap();
            fs::write(system.join("gamelist.xml"), xml).unwrap();
        } else {
            fs::write(list, xml).unwrap();
        }
    }
}

proptest! {
    #![proptest_config(disk_cases())]

    #[test]
    fn first_visible_copy_supplies_metadata_but_favorites_follow_keys(
        card in profile(), internal in profile(), internal_first in any::<bool>(),
        picks in any::<[prop::sample::Index; 2]>()
    ) {
        let temp = tempfile::tempdir().unwrap();
        let sd = temp.path().join("card");
        let phone = temp.path().join("internal");
        card.write(&sd);
        internal.write(&phone);
        let mut storage = storage::fixture(&phone);
        storage.volumes.insert(0, storage::Volume {
            path: sd.clone(), removable: true, id: "ABCD-1234".into(),
        });
        let mut prefs = Prefs::default();
        let mut sources = [(&sd, &card), (&phone, &internal)];
        if internal_first {
            sources.reverse();
            prefs.set("romRoot", phone.join("ROMs/roms").to_str().unwrap());
        }
        prop_assert!(storage::add_extra(&mut prefs, &sources[1].0.join("ROMs/roms")));
        let mut favorites = HashMap::new();
        let removed = temp.path().join("removed");
        for step in 0..3 {
            if step == 1 {
                fs::rename(&sd, &removed).unwrap();
            } else if step == 2 {
                fs::rename(&removed, &sd).unwrap();
            }
            let active: Vec<_> = sources.into_iter()
                .filter(|(volume, _)| step != 1 || *volume != &sd).collect();
            let mut scan = Scan::run(&storage, &Prefs::new(prefs.changes()), vec![]);
            prop_assert!(scan.warnings.is_empty(), "{:?}", scan.warnings);
            let roots: Vec<_> = active.iter().map(|(volume, _)| volume.join("ROMs/roms")).collect();
            prop_assert_eq!(scan.roots, roots);
            let mut expected = HashMap::new();
            let mut first_player = None;
            for (volume, profile) in active {
                for (path, state) in ROMS.into_iter().zip(profile.files) {
                    let Some(state) = state else { continue };
                    if state == Hidden || (path.contains('/') && state == Missing) {
                        continue;
                    }
                    first_player.get_or_insert(profile.player);
                    let key = format!("gba/{path}");
                    let title = if state == Missing {
                        "Twin".to_owned()
                    } else {
                        format!("{} & {path}", if volume == &sd { "card" } else { "internal" })
                    };
                    let favorite = favorites.get(&key).copied().unwrap_or(state == Starred);
                    expected.entry(key).or_insert((
                        volume.join("ROMs/roms/gba").join(path), title, favorite, profile.player
                    ));
                }
            }
            prop_assert_eq!(scan.systems.len(), usize::from(!expected.is_empty()));
            if let Some(folder) = scan.systems.first() {
                prop_assert_eq!(folder.preferred.as_deref(), first_player.filter(|label| !label.is_empty()));
            }
            prop_assert_eq!(scan.games.len(), expected.len());
            for game in &scan.games {
                let data = game.data().unwrap();
                let actual = (data.rom.clone(), game.title.clone(), game.favorite, data.player.as_deref().unwrap());
                prop_assert_eq!(expected.remove(&game.key), Some(actual), "{}", game.key);
            }
            if let Some(pick) = picks.get(step) && !scan.games.is_empty() {
                let index = pick.index(scan.games.len());
                let game = &mut scan.games[index];
                favorites.insert(game.key.clone(), !game.favorite);
                game.set_favorite(&mut prefs, !game.favorite);
            }
        }
    }

    #[test]
    fn playlists_and_cues_hide_only_their_members(
        discs in prop::collection::vec((any::<bool>(), any::<bool>(), any::<bool>()), 1..=6),
        newline in prop::sample::select(&["\n", "\r\n", "\r"]),
        separator in prop::sample::select(&["/", "\\"])
    ) {
        let temp = tempfile::tempdir().unwrap();
        let storage = storage::fixture(temp.path());
        let system = temp.path().join("ROMs/roms/psx");
        fs::create_dir_all(&system).unwrap();
        let mut playlist = vec!["\u{feff} #EXTM3U".to_owned(), "#Comment.bin".into(), "Pack.m3u".into()];
        fs::write(system.join("#Comment.bin"), []).unwrap();
        let mut expected = BTreeSet::from(["psx/Pack.m3u".to_owned(), "psx/#Comment.bin".into()]);
        let mut xml = String::from("<gameList>");
        for (index, (cue, in_playlist, hidden)) in discs.into_iter().enumerate() {
            let folder = format!("Disc {index}");
            let dir = system.join(&folder);
            fs::create_dir(&dir).unwrap();
            fs::write(dir.join("#Track.bin"), []).unwrap();
            let disc = if cue {
                fs::write(dir.join("Game.cue"), "\u{feff}  fILe \"#Track.bin\" BINARY").unwrap();
                xml.push_str(&format!("<game><path>{folder}/#Track.bin</path></game>"));
                "Game.cue"
            } else {
                "#Track.bin"
            };
            xml.push_str(&format!("<game><path>{folder}/{disc}</path><hidden>{hidden}</hidden></game>"));
            if in_playlist {
                playlist.push(format!("  .{separator}{folder}{separator}{disc} "));
            } else if !hidden {
                expected.insert(format!("psx/{folder}/{disc}"));
            }
        }
        fs::write(system.join("Pack.m3u"), playlist.join(newline)).unwrap();
        fs::write(system.join("gamelist.xml"), xml + "</gameList>").unwrap();
        let scan = Scan::run(&storage, &Prefs::default(), vec![]);
        prop_assert!(scan.warnings.is_empty(), "{:?}", scan.warnings);
        prop_assert_eq!(scan.games.len(), expected.len());
        let keys = scan.games.into_iter().map(|game| game.key).collect::<BTreeSet<_>>();
        prop_assert_eq!(keys, expected);
    }
}

#[test]
fn playlist_aliases_hide_discs_only_within_the_read_limit() {
    let temp = tempfile::tempdir().unwrap();
    let storage = storage::fixture(temp.path());
    let system = temp.path().join("ROMs/roms/psx");
    fs::create_dir_all(system.join("Disc")).unwrap();
    fs::write(system.join("Game.bin"), []).unwrap();
    fs::hard_link(system.join("Game.bin"), system.join("Disc/Track.bin")).unwrap();
    let mut playlist = b"Disc/Track.bin\n#".to_vec();
    for bytes in [1_048_575, 1_048_576, 1_048_577] {
        playlist.resize(bytes, b'x');
        fs::write(system.join("Pack.m3u"), &playlist).unwrap();
        let scan = Scan::run(&storage, &Prefs::default(), vec![]);
        assert!(scan.warnings.is_empty());
        let keys: Vec<_> = scan.games.iter().map(|game| game.key.as_str()).collect();
        if bytes <= 1_048_576 {
            assert_eq!(keys, ["psx/Pack.m3u"]);
        } else {
            assert_eq!(keys, ["psx/Game.bin", "psx/Pack.m3u"]);
        }
    }
}
