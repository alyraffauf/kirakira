use super::*;
use crate::{
    library::prefs::Prefs,
    library::{
        browser::{Browser, FAVORITES, RECENT},
        scan::Scan,
    },
    testing::example,
};

fn fixture() -> Scan {
    let mut s = example(1, 6, 2);
    for (i, e) in s.games.iter_mut().chain(&mut s.apps).enumerate() {
        e.title = format!("Title {}", 7 - i);
    }
    s.games[2]
        .game_mut()
        .unwrap()
        .fields
        .insert("favorite".into(), "true".into());
    s
}

proptest! {
    #![proptest_config(super::cases())]

    #[test]
    fn quick_jump_in_bounds(text in ".{0,64}") {
        use crate::library::search::{bucket, fold};
        prop_assert!(bucket(&text) <= 26);
        prop_assert_eq!(fold(&fold(&text)), fold(&text));
    }

    #[test]
    fn collection_filters_and_selection_survive_rescans(
        steps in prop::collection::vec((0u8..9, 0usize..8), 1..=55)
    ) {
        let mut prefs = Prefs::default();
        let mut b = Browser::new(&mut prefs);
        let data = fixture();
        let keys = data
            .games
            .iter()
            .chain(&data.apps)
            .map(|e| e.key.clone())
            .collect::<Vec<_>>();
        for key in &keys {
            b.shelf.add(crate::library::shelf::TRAY, key);
        }
        b.install(data, &mut prefs, false);
        b.open(FAVORITES);
        let mut stars = [false; 8];
        stars[2] = true;
        let mut recent = Vec::new();
        for (t, (step, i)) in steps.into_iter().enumerate() {
            let old = b.selected().map(|e| e.key.clone());
            let quick = b.tray_index();
            match step {
                0 | 1 => {
                    stars[i] = !stars[i];
                    b.favorite(&mut prefs, &keys[i]);
                }
                2 | 3 => {
                    let key = &keys[i % 6];
                    recent.retain(|k| k != key);
                    recent.insert(0, key.clone());
                    prefs.set(format!("play/{key}"), t as i64 + 1);
                    b.index.get_mut(key).unwrap().refresh_stats(&prefs);
                    b.metadata_changed(&[key]);
                }
                4 => b.install(fixture(), &mut prefs, false),
                5 => b.focus_tray(Some(i)),
                6 => {
                    b.focus_tray(None);
                    if !b.items.is_empty() {
                        b.go(i % b.items.len());
                    }
                }
                7 => b.open(FAVORITES),
                _ => b.open(RECENT),
            }
            let hearts = (0..8)
                .rev()
                .filter(|&k| stars[k])
                .map(|k| keys[k].clone())
                .collect::<Vec<_>>();
            prop_assert_eq!(&b.items, if b.tab == RECENT { &recent } else { &hearts });
            prop_assert_eq!(&b.tray, &keys);
            prop_assert!(b.cursor < b.items.len().max(1));
            if step <= 4 {
                prop_assert_eq!(b.tray_index(), quick);
                if let Some(key) = old
                    && b.items.contains(&key)
                {
                    prop_assert_eq!(b.selected().map(|e| &e.key), Some(&key));
                }
            }
        }
    }
}
