use super::*;
use crate::{
    artwork::image,
    library::shelf::Shelf,
    library::{
        catalog::Platform,
        entry::{Entry, Picture},
        gallery,
    },
};
use std::{collections::HashSet, sync::Arc};

proptest! {
    #![proptest_config(super::cases())]

    #[test]
    fn center_crop_is_bounded_and_focus_only_moves_horizontally(
        sw in 1i32..=1_000_000,
        sh in 1i32..=1_000_000,
        tw in 1i32..=4096,
        th in 1i32..=4096,
        focus in -1f32..=1.
    ) {
        let [w, h, l, t, r, b] = image::cover(sw, sh, tw, th, focus);
        prop_assert!(
            w > 0 && w <= sw && h > 0 && h <= sh && i64::from(w) * i64::from(h) <= 4_194_304
        );
        prop_assert!(l >= 0 && l < r && r <= w && t >= 0 && t < b && b <= h);
        let [w2, h2, l2, t2, r2, b2] = image::cover(sw, sh, tw, th, focus + 0.3);
        prop_assert_eq!((w, h, t, b, r - l), (w2, h2, t2, b2, r2 - l2));
        prop_assert!(l <= l2 && r2 <= w);
    }

    #[test]
    fn folder_picks_survive_renaming_removal_and_reordering(
        masks in prop::collection::vec(any::<u8>(), 1..20),
        positions in prop::collection::vec(0usize..24, 1..10),
        tile in 0usize..21,
        banner in 0usize..21
    ) {
        check_history(masks, positions, tile, banner);
    }
}

fn check_history(masks: Vec<u8>, positions: Vec<usize>, tile: usize, banner: usize) {
    let mut sys = Platform::new("gba", "Game Boy Advance", "gba", ".gba .zip");
    sys.banner = "Moonrise".into();
    let sys = Arc::new(sys);
    let mut games = vec![];
    for (i, mask) in masks.into_iter().enumerate() {
        let title = if i == 1 {
            "Moonrise".to_string()
        } else {
            format!("Series {}: vol {i}", i % 5)
        };
        for ext in [".gba", ".zip"] {
            let name = format!("{title}{ext}");
            let mut e = Entry::game(sys.clone(), name.as_str().into(), &name, Default::default());
            if mask & 1 != 0 {
                e.art.cover.path = Some(format!("box/{i}.png").into());
            }
            if mask & 2 != 0 {
                e.art.hero.path = Some(format!("banner/{i}.png").into());
            }
            e.favorite = mask & 8 != 0;
            e.last_played = i64::from(mask >> 4);
            games.push(e);
            if mask & 4 == 0 {
                break;
            }
        }
    }
    let mut shelf = Shelf::default();
    let name = shelf.create("Weekend");
    let targets = [
        Entry::collection(&name, "Weekend"),
        Entry::system_folder(sys),
    ];
    for f in &targets {
        if let Some(e) = games.get(tile) {
            shelf.set_cover(&f.key, &e.key);
        }
        if let Some(e) = games.get(banner) {
            shelf.set_banner(&f.key, &e.key);
        }
    }
    let mut order = games.iter().collect::<Vec<_>>();
    for pos in positions {
        for folder in &targets {
            verify(folder, &order, &shelf);
        }
        if order.is_empty() {
            break;
        }
        let e = order.remove(pos % order.len());
        if pos % 3 != 0 {
            order.insert(0, e);
        }
    }
    for f in &targets {
        verify(f, &order, &shelf);
    }
}
fn verify(folder: &Entry, order: &[&Entry], shelf: &Shelf) {
    let media = gallery::select(folder, order, shelf);
    let candidates = order
        .iter()
        .copied()
        .filter(|e| e.art.box_art().exists())
        .collect::<Vec<_>>();
    let by_key = |name: Option<&String>| candidates.iter().copied().find(|e| Some(&e.key) == name);
    let tile = by_key(shelf.cover(&folder.key)).or_else(|| {
        if folder.system().is_none() {
            candidates.first().copied()
        } else {
            None
        }
    });
    let cover = tile.map(|e| e.art.box_art().clone()).unwrap_or_default();
    assert_eq!(media.cover, cover);
    let preferred = candidates
        .iter()
        .copied()
        .filter(|e| e.art.box_art().path != cover.path)
        .collect::<Vec<_>>();
    let newest = candidates.iter().map(|e| e.last_played).max().unwrap_or(0);
    let hero = by_key(shelf.banner(&folder.key))
        .or_else(|| {
            candidates
                .iter()
                .copied()
                .find(|e| newest > 0 && e.last_played == newest)
        })
        .or_else(|| candidates.iter().copied().find(|e| e.favorite))
        .or_else(|| {
            preferred
                .iter()
                .copied()
                .find(|e| folder.system().is_some() && e.title == "Moonrise")
        })
        .or_else(|| preferred.first().copied())
        .or_else(|| candidates.first().copied());
    assert_eq!(
        media.hero,
        hero.map(|e| e.art.box_art().clone()).unwrap_or_default()
    );
    assert_eq!(
        media.ambient,
        hero.map(|e| e.art.wash().clone()).unwrap_or_default()
    );
    let eligible = candidates
        .iter()
        .filter(|e| e.art.box_art() != &media.hero && e.art.hero != media.hero)
        .map(|e| &e.art.box_art().path)
        .collect::<HashSet<_>>();
    assert_eq!(media.previews.len(), eligible.len().min(4));
    let mut seen = HashSet::new();
    for Picture { path, .. } in &media.previews {
        assert!(eligible.contains(path) && seen.insert(path));
    }
    let series = |e: &Entry| e.title.split(": ").next().unwrap().to_owned();
    let pool = candidates
        .iter()
        .filter(|e| eligible.contains(&e.art.box_art().path))
        .map(|e| series(e))
        .collect::<HashSet<_>>();
    let mut available = pool;
    if let Some(h) = hero {
        available.remove(&series(h));
    }
    let unique = available.len().min(4);
    for p in media.previews.iter().take(unique) {
        let e = candidates.iter().find(|e| e.art.box_art() == p).unwrap();
        assert!(available.remove(&series(e)));
    }
}
