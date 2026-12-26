use super::*;
use crate::library::browser::Navigate;
use crate::{
    input::grid::Grid,
    library::browser::{Browser, Tab},
    library::{prefs::Prefs, shelf::HOME},
    testing::{example, screen},
    ui::{Density, Layout, Panel},
};

fn horizontal(from: usize, count: usize, cols: usize, capacity: usize, direction: i32) -> usize {
    let pages: Vec<_> = (0..count).collect();
    let pages: Vec<_> = pages.chunks(capacity).collect();
    let page = from / capacity;
    let row = (from % capacity) / cols;
    let next = from.wrapping_add_signed(direction as isize);
    if next < count && next / cols == from / cols {
        return next;
    }
    let target = (page as i32 + direction).rem_euclid(pages.len() as i32) as usize;
    let rows = pages[target].chunks(cols);
    let dst = rows.clone().nth(row).or_else(|| rows.last()).unwrap();
    if direction < 0 {
        *dst.last().unwrap()
    } else {
        dst[0]
    }
}
fn vertical(from: usize, count: usize, cols: usize, direction: i32) -> usize {
    let row = from / cols;
    let wanted = row.wrapping_add_signed(direction as isize);
    if wanted >= count.div_ceil(cols) {
        return from;
    }
    (wanted * cols + from % cols).min(count - 1)
}
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Op {
    Left,
    Right,
    Up,
    Down,
    Previous,
    Next,
    Begin,
    Commit,
    Resize,
    Density,
    Cancel,
    Reload,
}

fn operation() -> impl Strategy<Value = Op> {
    prop_oneof![
        Just(Op::Left),
        Just(Op::Right),
        Just(Op::Up),
        Just(Op::Down),
        Just(Op::Previous),
        Just(Op::Next),
        Just(Op::Begin),
        Just(Op::Commit),
        Just(Op::Resize),
        Just(Op::Density),
        Just(Op::Cancel),
        Just(Op::Reload),
    ]
}

fn replay(count: usize, history: Vec<Op>) {
    let mut p = Prefs::default();
    let mut b = Browser::new(&mut p);
    let data = example(1, count, 0);
    let mut committed = data.games.iter().map(|e| e.key.clone()).collect::<Vec<_>>();
    b.edit_shelf(|s| {
        for key in &committed {
            s.add(HOME, key);
        }
    });
    // This fixture has only loose game shortcuts. Keep the automatic folder hidden.
    if b.shelf().show_new() {
        b.edit_shelf(|s| s.toggle_auto_add());
    }
    b.install(data, &mut p, false);
    assert!(b.edit_shelf(|s| s.remove(HOME, crate::library::shelf::SETTINGS)));
    let mut cursor = 0usize;
    let mut origin = None;
    let mut shape = 0;
    let mut density = Density::Medium;
    let mut key = None;
    for op in history {
        if op == Op::Resize {
            shape = (shape + 1) % 3;
        }
        if op == Op::Density {
            density = density.next(1);
        }
        let (width, height) = match shape {
            0 => (1280, 960),
            1 => (1920, 1080),
            _ => (2560, 1440),
        };
        let panel = Panel::new(screen(width, height), false);
        b.navigate(Navigate::Resize(Layout::library(panel, &b, density).grid));
        let cols = b.grid().columns as usize;
        let capacity = cols * b.grid().rows as usize;
        let dir = if matches!(op, Op::Left | Op::Up | Op::Previous) {
            -1
        } else {
            1
        };
        match op {
            Op::Left | Op::Right | Op::Up | Op::Down => {
                let delta = if matches!(op, Op::Left | Op::Right) {
                    dir
                } else {
                    dir * cols as i32
                };
                let grid = b.grid();
                let predicted = b.predict(delta, |_| grid).unwrap().key.clone();
                cursor = if matches!(op, Op::Left | Op::Right) {
                    horizontal(cursor, count, cols, capacity, dir)
                } else {
                    vertical(cursor, count, cols, dir)
                };
                b.step(delta, |_| grid);
                assert_eq!(b.selected().unwrap().key, predicted);
            }
            Op::Previous | Op::Next => {
                cursor = (((cursor / capacity) as i32 + dir)
                    .rem_euclid(count.div_ceil(capacity) as i32)
                    as usize
                    * capacity
                    + cursor % capacity)
                    .min(count - 1);
                b.navigate(Navigate::Page(dir));
            }
            Op::Begin if origin.is_none() => {
                b.navigate(Navigate::Reorder);
                origin = Some(cursor);
                key = Some(committed[cursor].clone());
            }
            Op::Commit | Op::Cancel if origin.is_some() => {
                let from = origin.take().unwrap();
                if op == Op::Commit {
                    let e = committed.remove(from);
                    committed.insert(cursor, e);
                } else {
                    cursor = from;
                }
                b.navigate(Navigate::Finish(op == Op::Commit));
                key = None;
            }
            Op::Reload if origin.is_none() => {
                p.save_shelf(b.shelf());
                b = Browser::new(&mut p);
                b.install(example(1, count, 0), &mut p, false);
                b.navigate(Navigate::Key(&committed[cursor]));
                b.navigate(Navigate::Resize(Layout::library(panel, &b, density).grid));
            }
            _ => {}
        }
        let mut visible = committed.clone();
        if let Some(from) = origin {
            visible.remove(from);
            visible.insert(cursor, key.clone().unwrap());
        }
        assert_eq!(b.items(), visible);
        assert_eq!(b.moving(), origin.is_some());
        assert_eq!(b.cursor(), cursor);
        assert_eq!(b.start(), cursor / capacity * capacity);
        assert_eq!(b.pages(), count.div_ceil(capacity));
        assert_eq!(
            b.bottom_row(),
            cursor / cols == (count.min(b.start() + capacity) - 1) / cols
        );
        assert_eq!(
            b.shelf()
                .row(HOME)
                .iter()
                .filter(|s| **s != "sys0")
                .collect::<Vec<_>>(),
            committed.iter().collect::<Vec<_>>()
        );
    }
}
proptest! {
    #![proptest_config(super::cases())]

    #[test]
    fn navigation_never_loses_an_item(actions in prop::collection::vec(-5i32..=5, 1..80)) {
        let mut prefs = Prefs::default();
        let mut b = Browser::new(&mut prefs);
        b.install(example(3, 3, 1), &mut prefs, false);
        b.navigate(Navigate::Open(Tab::All));
        b.navigate(Navigate::Resize(Grid {
            columns: 3,
            rows: 2,
        }));
        for i in actions {
            if i.abs() > 3 {
                b.navigate(Navigate::Page(i));
            } else {
                let grid = b.grid();
                b.step(i, |_| grid);
            }
            prop_assert!(
                b.selected().is_some()
                    && b.cursor() >= b.start()
                    && b.cursor() < b.start() + b.capacity()
            );
        }
    }

    #[test]
    fn focus_and_move_history(
        count in 1usize..82,
        history in prop::collection::vec(operation(), 1..=55)
    ) {
        replay(count, history);
    }

    #[test]
    fn artwork_prediction_and_navigation_follow_visible_systems_in_home_order(
        sizes in prop::array::uniform3(0usize..=16),
        art in 0u8..8,
        hidden in 0u8..8,
        row in 0usize..3,
        forward in any::<bool>(),
    ) {
        let mut scan = example(4, 16, 0);
        let mut folders: [Vec<String>; 4] = Default::default();
        // sys0 fills one 3 x 3 page. The other folders may span multiple pages.
        let counts = [9, sizes[0], sizes[1], sizes[2]];
        for (i, mut e) in std::mem::take(&mut scan.games).into_iter().enumerate() {
            let id = i / 16;
            if i % 16 >= counts[id] {
                continue;
            }
            if id > 0 && art & (1 << (id - 1)) != 0 {
                e.art.hero.path = Some("banner.jpg".into());
            }
            folders[id].push(e.key.clone());
            scan.games.push(e);
        }
        let mut prefs = Prefs::default();
        let mut b = Browser::new(&mut prefs);
        b.install(scan, &mut prefs, false);
        let pin = folders[0][0].clone();
        b.edit_shelf(|s| s.add(HOME, &pin));
        b.edit_shelf(|s| s.reorder(HOME, &["sys0".into(), pin, "sys2".into(), "sys1".into(), "sys3".into()]));
        for id in 1..=3 {
            b.edit_shelf(|s| s.show(&format!("sys{id}"), hidden & (1 << (id - 1)) == 0));
        }
        b.navigate(Navigate::Open(Tab::Folder("sys0".into())));
        b.navigate(Navigate::Resize(Grid { columns: 3, rows: 3 }));
        b.navigate(Navigate::Tile(row * 3 + if forward { 2 } else { 0 }));

        let order = if forward { [2, 1, 3] } else { [3, 1, 2] };
        let target = order.into_iter().find(|&id| {
            !folders[id].is_empty() && hidden & (1 << (id - 1)) == 0
        }).unwrap_or(0);
        let illustrated = target > 0 && art & (1 << (target - 1)) != 0;
        let (cols, rows) = if target == 0 { (3, 3) } else if illustrated { (2, 2) } else { (4, 3) };
        let mut pages = folders[target].chunks(cols * rows);
        let page = if forward { pages.next() } else { pages.next_back() }.unwrap();
        let line = page.chunks(cols).take(row + 1).next_back().unwrap();
        let expected = if forward { line.first() } else { line.last() }.unwrap();
        let dir = if forward { 1 } else { -1 };
        let arriving = |has_art| if has_art {
            Grid { columns: 2, rows: 2 }
        } else {
            Grid { columns: 4, rows: 3 }
        };
        prop_assert_eq!(&b.predict(dir, arriving).unwrap().key, expected);
        b.step(dir, arriving);
        prop_assert_eq!(&b.selected().unwrap().key, expected);
    }

    #[test]
    fn pages_keep_the_nearest_occupied_row(
        count in 1usize..240,
        cols in 2usize..13,
        rows in 1usize..6,
        start in 0usize..240,
        forward in any::<bool>()
    ) {
        let from = start % count;
        let grid = Grid {
            columns: cols as i32,
            rows: rows as i32,
        };
        let dir = if forward { 1 } else { -1 };
        let actual = grid.destination(from as i32, count as i32, dir, count as i32);
        prop_assert_eq!(
            actual,
            Some(horizontal(from, count, cols, cols * rows, dir) as i32)
        );
    }
}
