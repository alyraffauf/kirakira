use super::*;
use crate::library::browser::Edit;
use crate::library::browser::Navigate;
use crate::{
    library::{
        browser::{Browser, Order, SEARCH},
        prefs::Prefs,
        scan::Scan,
        search::Filter,
        shelf::HOME,
    },
    testing::example,
};
use proptest::sample::Index;
use std::cmp::Reverse;

fn library(app_matches: bool) -> Scan {
    let mut data = example(2, 2, 1);
    let fields = [
        ("Blue Écho", "1 Blue", "Action, RPG/Action", "1-4"),
        ("Zulu Echo", "", "Sports", "1"),
        ("Alpha Echo", "", "Action; Sports", "10"),
        ("Arcade Echo", "", "Rpg", "1-1"),
    ];
    for (game, (title, sort, genre, players)) in data.games.iter_mut().zip(fields) {
        game.title = title.into();
        game.game_mut().unwrap().fields = [
            ("sortname".into(), sort.into()),
            ("genre".into(), genre.into()),
            ("players".into(), players.into()),
        ]
        .into();
    }
    data.apps[0].title = if app_matches { "Clock Echo" } else { "Clock" }.into();
    data
}

fn filter() -> impl Strategy<Value = Filter> {
    let chip = prop::bool::weighted(0.2);
    (chip, chip, chip, chip, chip, prop::bool::weighted(0.35)).prop_map(
        |(system, genre, multiplayer, unplayed, favorites, achievements)| Filter {
            query: "  eChO  ".into(),
            system: system.then(|| "sys1".into()),
            genre: genre.then(|| "RPG".into()),
            multiplayer,
            unplayed,
            favorites,
            achievements,
        },
    )
}

#[derive(Clone, Debug)]
enum Change {
    Search(Filter),
    Focus(Index),
    Match([bool; 4]),
    Favorite(usize),
    Play(usize, i64),
    Sort(Order),
    UpdateApp,
    Rescan,
}

fn change() -> impl Strategy<Value = Change> {
    prop_oneof![
        filter().prop_map(Change::Search),
        any::<Index>().prop_map(Change::Focus),
        any::<[bool; 4]>().prop_map(Change::Match),
        (0usize..5).prop_map(Change::Favorite),
        (0usize..4, 1i64..=3).prop_map(|(i, seconds)| Change::Play(i, seconds * 1000)),
        prop::sample::select(&Order::ALL).prop_map(Change::Sort),
        Just(Change::UpdateApp),
        Just(Change::Rescan),
    ]
}

#[derive(Default)]
struct Library {
    app_renamed: bool,
    stars: [bool; 6],
    matched: [bool; 4],
    last_played: [i64; 6],
    playtime_ms: [i64; 6],
    plays: [i64; 6],
    played: [bool; 4],
    order: Order,
}

impl Library {
    fn results(&self, filter: &Filter) -> Vec<usize> {
        let mut hits = vec![0, 1, 2, 3, 4, 5];
        if self.app_renamed {
            hits.retain(|&i| i != 4);
        }
        if filter.system.is_some() {
            hits.retain(|i| [2, 3].contains(i));
        }
        if filter.genre.is_some() {
            hits.retain(|i| [0, 3].contains(i));
        }
        if filter.multiplayer {
            hits.retain(|i| [0, 2].contains(i));
        }
        if filter.achievements {
            hits.retain(|&i| i < 4 && self.matched[i]);
        }
        if filter.unplayed {
            hits.retain(|&i| i < 4 && !self.played[i]);
        }
        if filter.favorites {
            hits.retain(|&i| self.stars[i]);
        }
        hits
    }

    fn sort(&self, hits: &mut [usize]) {
        hits.sort_by_key(|&i| [0, 5, 1, 2, 3, 4][i]);
        if self.order != Order::Title {
            hits.sort_by_key(|&i| Reverse(self.last_played[i]));
        }
        if self.order == Order::Playtime {
            hits.sort_by_key(|&i| Reverse((self.playtime_ms[i], self.plays[i])));
        }
    }
}

proptest! {
    #![proptest_config(super::cases())]

    #[test]
    fn filtered_results_and_jump_targets_track_live_changes(
        history in prop::collection::vec(change(), 3..=8),
        initial in filter(),
    ) {
        let data = library(true);
        let mut keys: Vec<_> = data.games.iter().chain(&data.apps).map(|e| e.key.as_str()).collect();
        keys.push("folder:club");
        // Imported histories can contain only one of the three play statistics.
        let mut model = Library {
            last_played: [1, 0, 0, 0, 0, 0],
            playtime_ms: [0, 5000, 0, 0, 0, 0],
            plays: [0, 0, 1, 0, 0, 0],
            played: [true, true, true, false],
            ..Default::default()
        };
        let mut prefs = Prefs::default();
        prefs.set(format!("play/{}", keys[0]), 1);
        prefs.set(format!("playtime/{}", keys[1]), 5000);
        prefs.set(format!("plays/{}", keys[2]), 1);
        let mut browser = Browser::new(&mut prefs);
        browser.edit_shelf(|s| s.rename("folder:club", "Group Echo"));
        browser.edit_shelf(|s| s.add(HOME, "folder:club"));
        browser.install(library(true), &mut prefs, false);
        let mut filter = initial.clone();
        let mut cursor = 0usize;
        let mut grid = vec![];
        for (step, op) in std::iter::once(Change::Search(initial)).chain(history).enumerate() {
            let mut selected = grid.get(cursor).copied();
            match op {
                Change::Search(next) => {
                    browser.navigate(Navigate::Search(next.clone(), None));
                    filter = next;
                    selected = None;
                    cursor = 0;
                }
                Change::Focus(index) if !grid.is_empty() => {
                    cursor = index.index(grid.len());
                    selected = Some(grid[cursor]);
                    browser.navigate(Navigate::Tile(cursor));
                }
                Change::Match(matched) => {
                    model.matched = matched;
                    browser.update_matches(|key| (0..4).any(|i| keys[i] == key && matched[i]));
                }
                Change::Favorite(i) => {
                    model.stars[i] = !model.stars[i];
                    browser.edit(&mut prefs, Edit::Favorite(keys[i]));
                }
                Change::Play(i, duration_ms) => {
                    model.played[i] = true;
                    model.last_played[i] = step as i64 + 1;
                    model.playtime_ms[i] += duration_ms;
                    model.plays[i] += 1;
                    let key = keys[i];
                    prefs.set(format!("play/{key}"), model.last_played[i]);
                    prefs.set(format!("playtime/{key}"), model.playtime_ms[i]);
                    prefs.set(format!("plays/{key}"), model.plays[i]);
                    browser.edit(&mut prefs, Edit::RefreshStats(key));
                }
                Change::Sort(order) => {
                    model.order = order;
                    browser.edit(&mut prefs, Edit::Sort(order));
                }
                Change::UpdateApp => {
                    model.app_renamed = !model.app_renamed;
                    let mut replacements = library(!model.app_renamed).apps;
                    replacements[0].restore(&prefs);
                    prop_assert!(browser.replace_apps(
                        &["net.example.app0".to_owned()].into(), replacements, &mut prefs,
                    ));
                }
                Change::Rescan => browser.install(library(!model.app_renamed), &mut prefs, false),
                Change::Focus(_) => {}
            }

            grid = model.results(&filter);
            let key = |&i: &usize| keys[i];
            prop_assert_eq!(browser.results(&filter), grid.iter().map(key).collect::<Vec<_>>());
            model.sort(&mut grid);
            cursor = grid.iter().position(|&i| Some(i) == selected)
                .unwrap_or(cursor.min(grid.len().saturating_sub(1)));
            prop_assert_eq!(browser.tab().as_key(), SEARCH);
            prop_assert_eq!(browser.items(), &grid.iter().map(key).collect::<Vec<_>>());
            prop_assert_eq!(browser.cursor(), cursor);
            let jumps = browser.jumps();
            prop_assert_eq!(jumps.is_some(), grid.len() > 1);
            if let Some(jumps) = jumps {
                let letters: Vec<_> = grid.iter().map(|&i| [0, 26, 1, 1, 3, 7][i]).collect();
                let expected: Vec<_> = (0..=26).filter_map(|letter| {
                    let first = letters.iter().position(|&b| b == letter)?;
                    let count = letters.iter().filter(|&&b| b == letter).count();
                    Some((letter, first, count))
                }).collect();
                prop_assert_eq!(
                    jumps.buckets.iter().map(|jump| (jump.bucket, jump.index, jump.count)).collect::<Vec<_>>(),
                    expected
                );
            }
        }
    }
}
