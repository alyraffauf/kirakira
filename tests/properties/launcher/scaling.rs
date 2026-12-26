use super::*;
use crate::library::browser::Navigate;
use crate::{
    library::browser::{Browser, Tab},
    library::prefs::Prefs,
    ui::{Controls, Density, Layout, Metrics, Panel},
};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Op {
    Normal,
    Dense,
    Damage,
    Remove,
    Next,
    Previous,
}

fn operation() -> impl Strategy<Value = Op> {
    prop_oneof![
        1 => Just(Op::Normal),
        1 => Just(Op::Dense),
        1 => Just(Op::Damage),
        1 => Just(Op::Remove),
        2 => Just(Op::Next),
        2 => Just(Op::Previous),
    ]
}

proptest! {
    #![proptest_config(super::cases())]

    #[test]
    fn profiles_and_shapes(
        w in 800..=7680,
        h in 480..=4320,
        dpi in 100..=700,
        xdpi in 0f32..1250.,
        ydpi in 0f32..1250.,
        television in any::<bool>(),
        external in any::<bool>(),
        single in any::<bool>(),
        home in any::<bool>(),
        art in any::<bool>(),
        count in 1usize..=100
    ) {
        let metrics = Metrics {
            width: w,
            height: h,
            dpi,
            xdpi,
            ydpi,
            television,
            external,
        };
        verify(metrics, Profile {single, home, art}, count);
    }

    #[test]
    fn migration_and_density_wrap(history in prop::collection::vec(operation(), 1..50)) {
        let mut p = Prefs::default();
        let mut key = None;
        let mut legacy = false;
        for op in history {
            let current = Density::read(&p);
            match op {
                Op::Normal | Op::Dense => {
                    legacy = op == Op::Dense;
                    p.set("dense", legacy);
                }
                Op::Damage => {
                    key = None;
                    p.set("gridDensity", "Damaged");
                }
                Op::Remove => {
                    key = None;
                    p.remove("gridDensity");
                }
                Op::Next | Op::Previous => {
                    let next = current.next(if op == Op::Next { 1 } else { -1 });
                    prop_assert_ne!(next, current);
                    prop_assert_eq!(next.next(1).next(1).next(1), next);
                    prop_assert_eq!(next.next(-1).next(1), next);
                    next.save(&mut p);
                    key = Some(next);
                    legacy = next == Density::Compact;
                }
            }
            prop_assert_eq!(
                Density::read(&p),
                key.unwrap_or(if legacy {
                    Density::Compact
                } else {
                    Density::Medium
                })
            );
        }
    }
}
struct Profile {
    single: bool,
    home: bool,
    art: bool,
}

fn verify(m: Metrics, Profile { single, home, art }: Profile, count: usize) {
    let p = Panel::new(m, single);
    if !p.wide || m.width < 1920 || m.height < 1080 {
        assert!(!p.docked);
    } else if m.television || m.external {
        assert!(p.docked);
    } else if [m.xdpi, m.ydpi].iter().all(|v| (50.0..=1000.).contains(v)) {
        let diagonal = (m.width as f32 / m.xdpi).hypot(m.height as f32 / m.ydpi);
        if (3.0..=8.5).contains(&diagonal) {
            assert!(!p.docked);
        }
        if (10.0..=120.).contains(&diagonal) {
            assert!(p.docked);
        }
    }
    let mut b = Browser::new(&mut Prefs::default());
    if !home {
        b.navigate(Navigate::Open(Tab::All));
    }
    b.layout_fixture(count, art);
    let mut previous = 0;
    for density in Density::ALL {
        let layout = Layout::library(p, &b, density);
        let cap = layout.capacity();
        assert!(cap >= previous);
        previous = cap;
        let cols = layout.grid.columns as usize;
        for i in 0..count {
            let tile = layout.tile(i);
            assert!(
                tile.valid() && tile.l >= 0. && tile.r <= p.w && tile.t >= 0. && tile.b <= p.dock(),
                "{layout:?} {i}/{count}: {tile:?}"
            );
            if !i.is_multiple_of(cols) {
                assert!(tile.l - layout.tile(i - 1).r >= 7.99);
            }
            if i % cap >= cols {
                assert!(tile.t - layout.tile(i - cols).b >= 7.99);
            }
        }
    }
}
#[test]
fn controls_have_one_touch_region_and_one_focus_stop() {
    for &(width, height) in &[
        (1920, 1080),
        (1280, 960),
        (2560, 1440),
        (2532, 1080),
        (1600, 1200),
    ] {
        for single in [false, true] {
            for art in [false, true] {
                let p = Panel::new(
                    Metrics {
                        width,
                        height,
                        ..Default::default()
                    },
                    single,
                );
                let controls = Controls::new(p, p.wide && single && art);
                let rects = &controls.rects;
                for (i, a) in rects.iter().enumerate().filter(|(_, r)| r.valid()) {
                    assert!(a.l >= 0. && a.t >= 0. && a.r <= p.w && a.b <= p.h);
                    assert!(a.w() >= 100. && a.h() >= 100.);
                    assert!(
                        !rects[..i]
                            .iter()
                            .any(|r| r.valid() && a.inset(0.01).intersects(*r))
                    );
                }

                use crate::launcher::interaction::HeaderTool::{Grid, Primary, Quick};
                let row = if single {
                    &[Primary, Grid, Quick][..]
                } else {
                    &[Primary, Grid][..]
                };
                assert_eq!(rects.iter().filter(|r| r.valid()).count(), row.len());
                for (i, &current) in row.iter().enumerate() {
                    let r = rects[current];
                    assert!(r.valid() && r.b <= p.header_height());
                    assert_eq!(controls.nearest(r.x()), current);
                    assert_eq!(controls.step(current, 1), row[(i + 1) % row.len()]);
                    assert_eq!(
                        controls.step(current, -1),
                        row[(i + row.len() - 1) % row.len()]
                    );
                }
            }
        }
    }
}
