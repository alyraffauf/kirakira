use super::*;
use crate::launcher::companion::manual::ManualPageState;
use crate::{
    launcher::companion::manual::{Manual, render_size},
    library::media::SystemMedia,
    library::{files, prefs::Prefs},
    testing::example,
    ui::Rect,
};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Op {
    Toggle,
    Step,
    Display,
    Remember,
}

fn operation() -> impl Strategy<Value = Op> {
    prop_oneof![
        1 => Just(Op::Toggle),
        2 => Just(Op::Step),
        1 => Just(Op::Display),
        1 => Just(Op::Remember),
    ]
}

proptest! {
    #![proptest_config(super::cases())]

    #[test]
    fn only_successful_frames_persist(
        count in 0usize..=1500,
        start in -100i32..=1800,
        steps in prop::collection::vec((-2i32..=2, operation()), 1..60)
    ) {
        let mut p = Prefs::default();
        p.set("manualPage/rom", start);
        let mut reader = Manual::default();
        reader.open(&p, "rom", count);
        let max = count.saturating_sub(1) as i32;
        let mut expected = start.clamp(0, max);
        let mut saved = start;
        let mut zoom = false;
        for (step, op) in steps {
            match op {
                Op::Toggle => {
                    reader.toggle();
                    zoom = !zoom;
                }
                Op::Step => {
                    reader.step(step);
                    let moved = (expected + step).clamp(0, max);
                    if moved != expected {
                        zoom = false;
                    }
                    expected = moved;
                }
                Op::Display if count > 0 => {
                    reader.state = ManualPageState::Displayed(reader.page);
                    saved = expected;
                    reader.remember(&mut p, "rom");
                }
                Op::Display | Op::Remember => {
                    prop_assert!(reader.remember(&mut p, "rom").is_none());
                }
            }
            prop_assert_eq!(reader.page, expected as usize);
            prop_assert_eq!(reader.zoom, if zoom { 2. } else { 1. });
            prop_assert_eq!(p.number("manualPage/rom"), i64::from(saved));
            prop_assert_eq!(reader.state == ManualPageState::Error, count == 0);
        }
    }

    #[test]
    fn pdf_dimensions_always_fit_the_cache(
        w in 1i32..=20000,
        h in 1i32..=20000,
        v in 1i32..=7680,
        z in -1f32..=4.
    ) {
        let (x, y) = render_size(w, h, v, z);
        prop_assert!(x >= 1 && y >= 1 && i64::from(x) * i64::from(y) <= 4_194_304);
        prop_assert!(((x as f64 * h as f64) - (y as f64 * w as f64)).abs() <= 2. * (w + h) as f64);
    }

    #[test]
    fn pan_is_bounded_and_swipe_is_symmetric(
        w in 100f32..3200.,
        h in 100f32..2000.,
        x in -3200f32..3200.,
        y in -2000f32..2000.,
        speed in -3000f32..3000.,
        zoom in 1f32..=2.5
    ) {
        let viewport = Rect::new(0., 0., w, h);
        let mut m = Manual {
            viewport,
            fitted: viewport,
            zoom,
            pan: (x, y),
            ..Default::default()
        };
        m.bound();
        let pan = m.pan;
        prop_assert!(pan.0.abs() <= (w * zoom - w) * 0.5 && pan.1.abs() <= (h * zoom - h) * 0.5);
        m.bound();
        prop_assert_eq!(m.pan, pan);
        let swipe = m.swipe(x, y, speed, 9.);
        prop_assert_eq!(swipe, -m.swipe(-x, y, -speed, 9.));
        if zoom > 1.05 {
            prop_assert_eq!(swipe, 0);
        }
    }
}

#[test]
fn pdf_then_image_in_frontend_order() {
    for flags in 0..16 {
        let temp = tempfile::tempdir().unwrap();
        let p = temp.path();
        let mut g = example(1, 1, 0).games.remove(0);
        let dirs = ["ES-DE", "Cocoon"].map(|app| p.join(app).join("downloaded_media/sys0/manuals"));
        let stem = g.rom().unwrap().file_stem().unwrap().to_string_lossy();
        files::replace(&dirs[0].join(format!(".{stem}.pdf")), b"").unwrap();
        files::replace(&dirs[0].join(format!("{stem}.txt")), b"").unwrap();
        let mut expected = None;
        for (index, (dir, ext)) in [(0, "pdf"), (1, "pdf"), (0, "png"), (1, "jpg")]
            .into_iter()
            .enumerate()
        {
            let path = dirs[dir].join(format!("{stem}.{ext}"));
            if flags & (1 << index) != 0 {
                files::replace(&path, b"").unwrap();
                expected.get_or_insert(path);
            } else if index == 0 {
                std::fs::create_dir_all(path).unwrap();
            }
        }
        SystemMedia::load("sys0", &[p.into()], p).apply(&mut g);
        assert_eq!(g.art.manual, expected, "{flags}");
    }
}
