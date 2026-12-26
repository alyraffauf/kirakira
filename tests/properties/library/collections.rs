use super::*;
use crate::library::browser::Edit;
use crate::library::browser::Navigate;
use crate::{
    library::prefs::Prefs,
    library::{
        browser::{Browser, Tab},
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

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Op {
    Favorite,
    Play,
    Install,
    FocusTray,
    FocusGrid,
    Favorites,
    Recent,
}

fn operation() -> impl Strategy<Value = Op> {
    prop_oneof![
        2 => Just(Op::Favorite),
        2 => Just(Op::Play),
        1 => Just(Op::Install),
        1 => Just(Op::FocusTray),
        1 => Just(Op::FocusGrid),
        1 => Just(Op::Favorites),
        1 => Just(Op::Recent),
    ]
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
        steps in prop::collection::vec((operation(), 0usize..8), 1..=55)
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
            b.edit_shelf(|s| s.add(crate::library::shelf::TRAY, key));
        }
        b.install(data, &mut prefs, false);
        b.navigate(Navigate::Open(Tab::Favorites));
        let mut stars = [false; 8];
        stars[2] = true;
        let mut recent = Vec::new();
        for (t, (step, i)) in steps.into_iter().enumerate() {
            let old = b.selected().map(|e| e.key.clone());
            let quick = b.tray_index();
            match step {
                Op::Favorite => {
                    stars[i] = !stars[i];
                    b.edit(&mut prefs, Edit::Favorite(&keys[i]));
                }
                Op::Play => {
                    let key = &keys[i % 6];
                    recent.retain(|k| k != key);
                    recent.insert(0, key.clone());
                    prefs.set(format!("play/{key}"), t as i64 + 1);
                    b.edit(&mut prefs, Edit::RefreshStats(key));
                }
                Op::Install => b.install(fixture(), &mut prefs, false),
                Op::FocusTray => b.navigate(Navigate::Tray(Some(i))),
                Op::FocusGrid => {
                    b.navigate(Navigate::Tray(None));
                    if !b.items().is_empty() {
                        b.navigate(Navigate::Tile(i % b.items().len()));
                    }
                }
                Op::Favorites => b.navigate(Navigate::Open(Tab::Favorites)),
                Op::Recent => b.navigate(Navigate::Open(Tab::Recent)),
            }
            let hearts = (0..8)
                .rev()
                .filter(|&k| stars[k])
                .map(|k| keys[k].clone())
                .collect::<Vec<_>>();
            prop_assert_eq!(b.items(), if b.tab() == &Tab::Recent { &recent } else { &hearts });
            prop_assert_eq!(b.tray_keys(), &keys);
            prop_assert!(b.cursor() < b.items().len().max(1));
            if matches!(step, Op::Favorite | Op::Play | Op::Install) {
                prop_assert_eq!(b.tray_index(), quick);
                if let Some(key) = old
                    && b.items().contains(&key)
                {
                    prop_assert_eq!(b.selected().map(|e| &e.key), Some(&key));
                }
            }
        }
    }
}
