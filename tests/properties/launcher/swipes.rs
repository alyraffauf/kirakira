use super::*;
use crate::{input::pager::Pager, launcher::interaction::Drawer};

// With an odd width no integer displacement is equidistant from two pages.
// Exact ties and flicks use an even width below.
const WIDTH: i32 = 1279;

fn at_edges(drawer: &Drawer, pages: usize) -> [usize; 2] {
    [0., WIDTH as f32 - 1.].map(|edge| {
        let mut hits = drawer
            .swipe
            .visible(drawer.page, pages, WIDTH as f32)
            .filter(|&(_, left)| left <= edge && edge < left + WIDTH as f32);
        let (page, _) = hits.next().expect("Uncovered screen edge");
        assert!(hits.next().is_none(), "Two pages cover one edge");
        page
    })
}

proptest! {
    #![proptest_config(cases())]

    #[test]
    fn wrapped_swipes_translate_the_strip_and_settle_on_the_nearest_page(
        pages in 2..=18usize,
        start in any::<prop::sample::Index>(),
        deltas in prop::collection::vec(-WIDTH..=WIDTH, 3..=8),
        cancelled in any::<bool>(),
        motion in any::<bool>()
    ) {
        let first = start.index(pages);
        let mut drawer = Drawer { page: first, ..Default::default() };
        let relative = |step: i32| (first as i32 + step).rem_euclid(pages as i32) as usize;
        let mut distance = 0;
        for delta in deltas {
            drawer.swipe.drag(WIDTH as f32, delta as f32);
            distance += delta;
            let visible = [0, WIDTH-1].map(|x| relative((x-distance).div_euclid(WIDTH)));
            prop_assert_eq!(at_edges(&drawer, pages), visible);
        }
        let before = at_edges(&drawer, pages);
        let step = if cancelled {0} else {(-distance as f32 / WIDTH as f32).round() as i32};
        drawer.finish_swipe(crate::launcher::interaction::SwipeRelease { width: WIDTH as f32, count: pages, velocity: (!cancelled).then_some(0.), now_ms: 1, motion });
        if motion {
            prop_assert_eq!(at_edges(&drawer, pages), before);
        }
        prop_assert_eq!(drawer.page, relative(step));
        prop_assert!(!drawer.swipe.tick(WIDTH as f32, 10_000));
        prop_assert_eq!(at_edges(&drawer, pages), [relative(step);2]);
    }
}

#[test]
fn release_distinguishes_stationary_and_reversed_flicks_at_the_thresholds() {
    for (dx, stationary, forward, reversed) in [
        (31, 0, 0, 0),
        (32, 0, 1, 0),
        (33, 0, 1, 0),
        (639, 0, 1, 0),
        (640, 1, 1, 0),
        (641, 1, 1, 0),
    ] {
        for dir in [-1, 1] {
            for (speed, expected) in [
                (-900, reversed),
                (-899, stationary),
                (0, stationary),
                (899, stationary),
                (900, forward),
            ] {
                let mut pager = Pager {
                    selected: 2,
                    ..Default::default()
                };
                pager.drag(1280., (-dir * dx) as f32);
                pager.release(5, 1280., (-dir * speed) as f32);
                assert_eq!(pager.selected, 2 + dir * expected);
            }
        }
    }
}

#[test]
fn halfway_back_after_crossing_an_edge_returns_to_the_start() {
    let mut pager = Pager::default();
    pager.drag(1280., -1280.);
    pager.drag(1280., 640.);
    pager.release(3, 1280., 0.);
    assert_eq!(pager.selected, 0);
}
