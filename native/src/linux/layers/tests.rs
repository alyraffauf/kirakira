use super::*;
use crate::library::browser::Edit;
use crate::{
    device::{Access, Hardware, Network, Transport},
    input::Key,
    linux::{images::Sources, text::Fonts},
    testing,
    ui::{Hit, Metrics},
};

fn setup() -> (tempfile::TempDir, Home, Glyphs, Images) {
    let dir = tempfile::tempdir().unwrap();
    let cover_path = dir.path().join("cover.png");
    let mut cover = image::RgbaImage::new(300, 420);
    for (x, y, p) in cover.enumerate_pixels_mut() {
        *p = image::Rgba([(x % 255) as u8, (y % 255) as u8, 180, 255]);
    }
    cover.save(&cover_path).unwrap();

    let assets = PathBuf::from(concat!(env!("CARGO_MANIFEST_DIR"), "/../assets"));
    let font = std::fs::read(assets.join("nunito.ttf")).unwrap();
    let glyphs = Glyphs::new(Fonts::load(font).unwrap());
    let sources = Sources {
        assets,
        cache: dir.path().join("cache"),
    };
    let imgs = Images::new(sources, 2, || {});

    let mut h = testing::home(false);
    let mut scan = testing::example(8, 12, 0);
    for g in &mut scan.games {
        g.art.cover.path = Some(cover_path.clone());
    }
    h.install(scan, Default::default());
    h.hw = Hardware {
        file_access: true,
        motion: true,
        battery: Some(crate::device::BatteryStatus::Known {
            percent: 82,
            charging: false,
        }),
        time: "9:34 AM".into(),
        network: Network {
            access: Access::Online,
            transport: Transport::Wifi,
            ..Default::default()
        },
        ..Default::default()
    };
    let screen = Metrics {
        width: 1024,
        height: 768,
        ..Default::default()
    };
    h.attach([screen, Metrics::default()], false);
    (dir, h, glyphs, imgs)
}

fn max_diff_outside(a: &Pixmap, b: &Pixmap, skip: Option<ClipRect>) -> (u8, usize) {
    let w = a.width() as i32;
    let h = a.height() as i32;
    let mut max = 0u8;
    let mut bad = 0usize;
    for y in 0..h {
        for x in 0..w {
            if let Some(s) = skip
                && x >= s.l
                && x < s.r
                && y >= s.t
                && y < s.b
            {
                continue;
            }
            let o = ((y * w + x) * 4) as usize;
            for c in 0..4 {
                let d = a.data()[o + c].abs_diff(b.data()[o + c]);
                if d > max {
                    max = d;
                }
                if d > 5 {
                    bad += 1;
                }
            }
        }
    }
    (max, bad)
}

fn render_direct(
    frame: &mut Pixmap,
    h: &mut Home,
    glyphs: &mut Glyphs,
    imgs: &mut Images,
    time: i64,
    previous_focus: Option<FocusSlide>,
) {
    h.now = time;
    let panel = h.panels[0];
    let palette = h.palette();
    let motion = h.hw.motion;
    let mut canvas = Canvas::new(frame, Some(glyphs), imgs);
    let mut d = Draw::new(&mut canvas, panel, palette, time, motion);
    d.show_focus = true;
    d.previous_focus = previous_focus;
    d.local(0., 0., panel.scale);
    home::library_screen(&mut d, h, 0);
    d.restore();
}

fn warm(
    layers: &mut Layers,
    frame: &mut Pixmap,
    h: &mut Home,
    glyphs: &mut Glyphs,
    imgs: &mut Images,
    start_t: i64,
    screen: ScreenId,
) -> Option<FocusSlide> {
    let mut focus = None;
    for i in 0..4 {
        let t = start_t + i * 48;
        h.now = t;
        let res = layers.render_library(
            frame,
            FrameCtx {
                h,
                glyphs,
                images: imgs,
                time: t,
                screen,
                previous_focus: focus,
            },
        );
        focus = res.slide;
        imgs.finish_frame();
        if imgs.drain_pending() {
            layers.mark_foreground_dirty();
        }
    }
    focus
}

#[test]
fn layered_compositor_matches_direct_render_across_sparkles_and_focus_slides() {
    let (_dir, mut h, mut glyphs, mut imgs) = setup();
    let mut layers = Layers::default();
    let mut layered = Pixmap::new(1024, 768).unwrap();
    let mut direct = Pixmap::new(1024, 768).unwrap();
    let screen = ScreenId::default();

    let mut focus = warm(
        &mut layers,
        &mut layered,
        &mut h,
        &mut glyphs,
        &mut imgs,
        20_000,
        screen,
    );

    // 1. Sparkle-only idle frames.
    for step in 0..3 {
        let t = 22_000 + step * 48;
        h.now = t;
        let res = layers.render_library(
            &mut layered,
            FrameCtx {
                h: &mut h,
                glyphs: &mut glyphs,
                images: &mut imgs,
                time: t,
                screen,
                previous_focus: focus,
            },
        );
        assert!(
            !res.dirty.is_empty(),
            "sparkle frame should emit dirty rects"
        );
        render_direct(&mut direct, &mut h, &mut glyphs, &mut imgs, t, focus);
        let (max, bad) = max_diff_outside(&layered, &direct, None);
        assert!(
            max <= 5,
            "sparkle step {step}: max diff {max} ({bad} channels > 5)"
        );
        focus = res.slide;
        imgs.finish_frame();
    }

    // 2. Move focus right and left across the 120 ms focus-slide animation.
    for (base_t, key) in [(23_000, Key::Right), (24_000, Key::Left)] {
        h.now = base_t;
        h.key(key, false);
        layers.mark_foreground_dirty();
        for dt in [0, 30, 60, 100, 140, 190] {
            let t = base_t + dt;
            h.now = t;
            let prev = focus;
            let res = layers.render_library(
                &mut layered,
                FrameCtx {
                    h: &mut h,
                    glyphs: &mut glyphs,
                    images: &mut imgs,
                    time: t,
                    screen,
                    previous_focus: prev,
                },
            );
            render_direct(&mut direct, &mut h, &mut glyphs, &mut imgs, t, prev);
            // On mid-slide frames, check everything outside the caption band
            // (where integer-snapped caption blitting can differ by <0.5 px).
            let skip = (dt < 140).then(|| {
                layers
                    .grid
                    .captions
                    .entries
                    .last()
                    .map_or(ClipRect::EMPTY, |c| ClipRect {
                        l: c.x - 2,
                        t: c.y - 16,
                        r: c.x + c.pixmap.width() as i32 + 2,
                        b: c.y + c.pixmap.height() as i32 + 16,
                    })
            });
            let (max, bad) = max_diff_outside(&layered, &direct, skip);
            assert!(
                max <= 5,
                "{key:?} dt={dt}: max diff {max} ({bad} channels > 5)"
            );
            focus = res.slide;
            imgs.finish_frame();
        }
    }
}

#[test]
fn cache_invalidates_on_late_caption_glyph_favorite_toggle_and_static_row_jump() {
    let (_dir, mut h, mut glyphs, mut imgs) = setup();
    let mut layers = Layers::default();
    let mut layered = Pixmap::new(1024, 768).unwrap();
    let mut direct = Pixmap::new(1024, 768).unwrap();
    let screen = ScreenId::default();

    // Enter a game folder so captions render the favorite heart glyph.
    h.now = 20_000;
    h.tab("sys0");
    h.hw.motion = false;
    // First render before heart glyph decodes: caption gets cached without heart.
    let t0 = 21_000;
    h.now = t0;
    layers.render_library(
        &mut layered,
        FrameCtx {
            h: &mut h,
            glyphs: &mut glyphs,
            images: &mut imgs,
            time: t0,
            screen,
            previous_focus: None,
        },
    );
    imgs.finish_frame();
    assert!(imgs.drain_pending(), "initial decodes should finish");
    layers.mark_foreground_dirty();

    // Next render after decode finishes must invalidate the heartless caption.
    let t1 = 21_200;
    h.now = t1;
    let focus = warm(
        &mut layers,
        &mut layered,
        &mut h,
        &mut glyphs,
        &mut imgs,
        t1,
        screen,
    );
    render_direct(&mut direct, &mut h, &mut glyphs, &mut imgs, t1 + 144, focus);
    let (max, bad) = max_diff_outside(&layered, &direct, None);
    assert!(max <= 5, "after late glyph decode: max={max} bad={bad}");

    // Pressing A on the active tile stays incremental (no page rebuild).
    h.focus.pressed = Hit::Tile(h.b.cursor());
    layers.mark_foreground_dirty();
    let t2 = 22_000;
    h.now = t2;
    let res = layers.render_library(
        &mut layered,
        FrameCtx {
            h: &mut h,
            glyphs: &mut glyphs,
            images: &mut imgs,
            time: t2,
            screen,
            previous_focus: focus,
        },
    );
    assert!(
        !res.dirty.is_empty(),
        "pressing active tile should update incrementally without rebuilding the page"
    );
    render_direct(&mut direct, &mut h, &mut glyphs, &mut imgs, t2, focus);
    let (max, bad) = max_diff_outside(&layered, &direct, None);
    assert!(max <= 5, "active tile pressed: max={max} bad={bad}");
    h.focus.pressed = Hit::None;

    // Vertical navigation with motion=false changes row lifts immediately.
    h.now = 23_000;
    h.key(Key::Down, false);
    layers.mark_foreground_dirty();
    let t3 = 23_000;
    h.now = t3;
    layers.render_library(
        &mut layered,
        FrameCtx {
            h: &mut h,
            glyphs: &mut glyphs,
            images: &mut imgs,
            time: t3,
            screen,
            previous_focus: focus,
        },
    );
    render_direct(&mut direct, &mut h, &mut glyphs, &mut imgs, t3, focus);
    let (max, bad) = max_diff_outside(&layered, &direct, None);
    assert!(max <= 5, "motion=false vertical jump: max={max} bad={bad}");

    // Toggling favorite updates the caption bubble heart.
    let key = h.b.selected().unwrap().key.clone();
    h.b.edit(&mut h.prefs, Edit::Favorite(&key));
    layers.mark_foreground_dirty();
    let t4 = 24_000;
    h.now = t4;
    layers.render_library(
        &mut layered,
        FrameCtx {
            h: &mut h,
            glyphs: &mut glyphs,
            images: &mut imgs,
            time: t4,
            screen,
            previous_focus: focus,
        },
    );
    imgs.drain_pending();
    layers.mark_foreground_dirty();
    let t5 = 24_100;
    h.now = t5;
    layers.render_library(
        &mut layered,
        FrameCtx {
            h: &mut h,
            glyphs: &mut glyphs,
            images: &mut imgs,
            time: t5,
            screen,
            previous_focus: focus,
        },
    );
    render_direct(&mut direct, &mut h, &mut glyphs, &mut imgs, t5, focus);
    let (max, bad) = max_diff_outside(&layered, &direct, None);
    assert!(max <= 5, "after favorite toggle: max={max} bad={bad}");
}
