use super::*;
use crate::{
    launcher::panels::Viewer,
    library::files,
    library::storage::fixture,
    library::{
        catalog::Platform,
        entry::Entry,
        screenshots::{user, variant},
    },
};
use std::collections::HashSet;
proptest! {
    #![proptest_config(super::cases())]

    #[test]
    fn viewer_wraps_and_resets_pan_and_zoom(
        count in 0usize..=128,
        start in any::<usize>(),
        delta in any::<i32>()
    ) {
        let mut v = Viewer {
            files: vec![Default::default(); count],
            page: start,
            zoom: 2.,
            x: 41.,
            y: 12.,
        };
        v.step(delta);
        prop_assert_eq!(
            v.page,
            ((start as i128 + i128::from(delta)).rem_euclid(count.max(1) as i128)) as usize
        );
        prop_assert_eq!((v.zoom, v.x, v.y), (1., 0., 0.));
        v.step(-delta.signum());
        v.step(delta.signum());
        let position = v.page;
        for _ in 0..count {
            v.step(1);
        }
        prop_assert_eq!(v.page, position);
    }

    #[test]
    fn numeric_order_ignores_padding(
        title in "[A-Za-z0-9 ]{2,30}",
        n in 0u64..100000,
        s in prop::sample::select(vec!["_", "-"])
    ) {
        let name = format!("{title}{s}{n:05}");
        prop_assert_eq!(variant(&name), Some((title.as_str(), n)));
        let oversized = format!("{title}{s}0{n:05}");
        prop_assert!(variant(&oversized).is_none());
    }
}
#[test]
fn files_are_scoped_to_the_game_and_system() {
    let systems = ["gba".to_string(), "snes".to_string()];
    let names = ["Hero.png", "Hero-1.jpg", "Hero-2.png", "Hero-11.png"];
    for mask in 0..32 {
        let temp = tempfile::tempdir().unwrap();
        let p = temp.path();
        let mut games = vec![];
        for (i, id) in systems.iter().enumerate() {
            let system = std::sync::Arc::new(Platform::new(id, id, id, ".bin"));
            for title in ["Hero.bin", "Hero-1.bin"] {
                games.push(Entry::game(
                    system.clone(),
                    title.into(),
                    title,
                    Default::default(),
                ));
            }
            for (j, name) in names.iter().enumerate() {
                if mask & (1 << ((i + j) % 5)) != 0 {
                    files::replace(&p.join(id).join(name), b"shot").unwrap();
                }
            }
        }
        for name in names {
            files::replace(&p.join(name), b"unscoped").unwrap();
        }
        user(p, systems.iter(), &mut games);
        for e in games {
            let shots = &e.art.screenshots;
            assert_eq!(shots.iter().collect::<HashSet<_>>().len(), shots.len());
            let sys = p.join(e.system_id());
            let expected: Vec<_> = names
                .iter()
                .filter(|&&name| (name == "Hero-1.jpg") == e.title.ends_with("-1"))
                .map(|n| sys.join(n))
                .filter(|p| p.exists())
                .collect();
            assert_eq!(shots, &expected, "{} mask {mask}", e.key);
        }
    }
}
#[test]
fn directory_picker_cannot_cross_volume_roots() {
    let dir = tempfile::tempdir().unwrap();
    let s = fixture(dir.path());
    let root = dir.path().join("Pictures");
    std::fs::create_dir_all(&root).unwrap();
    assert_eq!(s.document("primary:Pictures", true).as_ref(), Some(&root));
    assert!(s.document("primary:Pictures", false).is_none());
    for part in [
        "../Pictures",
        r"..\Pictures",
        "./../Pictures",
        "Pictures/../Pictures",
        "Pictures/../..",
    ] {
        assert!(s.document(&format!("primary:{part}"), true).is_none());
    }
}
