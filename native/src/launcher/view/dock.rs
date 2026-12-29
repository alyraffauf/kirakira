//! The Apps button and pinned tiles are interactive. Controller cues have no hit area.
use super::{controls::Dock, *};
use crate::launcher::{
    home::Home,
    interaction::{DockButton, DockTarget},
};

pub(super) fn footer(d: &mut Draw, h: &Home, layout: Layout) {
    let b = &h.b;
    let dock = Dock::new(layout, b);
    let mid = dock.frame.x();
    let cy = if b.folder() {
        layout.bounds().b - 64.
    } else {
        dock.frame.y()
    };
    if b.moving() {
        d.tree.pages = (b.pages() > 1).then_some((true, true));
        let style = ButtonStyle::read(h);
        for (i, (key, label)) in [(Button::Cancel, "Cancel"), (Button::Confirm, "Place")]
            .into_iter()
            .enumerate()
        {
            let r = Rect::centered(mid + (i as f32 - 0.5) * 285., cy, 255., 86.);
            style.key(
                d,
                key,
                label,
                r,
                KeyState::touch(h.focus.pressed == Hit::Action(i)),
            );
            d.node(Node::new(
                Hit::Action(i),
                r,
                if i == 0 {
                    "Cancel move".into()
                } else {
                    format!("Place {}", b.selected().map_or("", |e| &e.title))
                },
            ));
        }
        return;
    }
    if b.pages() > 1 && h.grid_focus() && h.focus.jump.is_none_or(|(_, until)| until <= d.now) {
        d.page_dots(mid, layout.page_dots_y(), b.page_index(), b.pages());
    }
    dock_cues(d, h, layout, cy);
    if b.folder() {
        return;
    }
    draw_tray(d, h, dock);
}
pub(super) enum TrayPin {
    Home { focused: bool },
    Companion,
}
pub(super) fn draw_tray_pin(
    d: &mut Draw,
    h: &Home,
    i: usize,
    visual: Rect,
    target: Rect,
    pin: TrayPin,
) {
    let Some(item) = h.b.tray_keys().get(i).and_then(|key| h.b.entry(key)) else {
        return;
    };
    let hit = Hit::Tray(i);
    let node = match pin {
        TrayPin::Home { focused } => {
            let live = h.running.suspended.contains(&item.key);
            d.tile(item, visual, focused, live);
            Node::tile(
                item,
                hit,
                target,
                TileState {
                    selected: focused,
                    live,
                    moving: false,
                },
            )
        }
        TrayPin::Companion => {
            d.tile(item, visual, h.focus.pressed == hit, false);
            let node = Node::tile_base(item, hit, target, false);
            if item.folder() {
                node
            } else {
                node.hold("Favorite options")
            }
        }
    };
    d.node(node);
}

pub(super) fn draw_tray(d: &mut Draw, h: &Home, dock: Dock) {
    let b = &h.b;
    if !dock.frame.valid() {
        return;
    }
    let face = d.key_base(dock.frame, false);
    if let Some(x) = dock.divider {
        d.divider(x, face.y(), d.panel.pick(64., 56.));
    }
    let current = DockTarget::from_surface(b.surface());
    for (target, r) in dock.items() {
        let hit = Hit::from(target);
        let focused = h.focus.upper_status.is_none() && current == Some(target);
        let pressed = h.focus.pressed == hit;
        match target {
            DockTarget::Button(button) => {
                let (icon, size, node) = match button {
                    DockButton::Apps => (
                        "dots-nine-bold",
                        d.panel.pick(80., 71.),
                        Node::new(hit, r, "Apps"),
                    ),
                    DockButton::Add => {
                        let Some(item) = (if b.folder() {
                            b.entry(b.tab().as_key())
                        } else {
                            b.selected()
                        }) else {
                            continue;
                        };
                        (
                            "plus-bold",
                            d.panel.pick(62., 55.),
                            Node::new(hit, r, format!("Move {}", item.title)).key(&item.key),
                        )
                    }
                };
                if focused {
                    let side = d.panel.pick(116_f32, 104.).min(r.w());
                    d.focus(Rect::square(r.x(), face.y(), side), side * 0.5);
                }
                let tint = d.foreground(focused, if pressed { d.p.accent } else { d.p.ink });
                d.glyph(
                    icon,
                    r.x(),
                    face.y(),
                    if pressed { size * 0.92 } else { size },
                    tint,
                );
                d.node(node.selected(focused));
            }
            DockTarget::Tray(i) => {
                let size = dock.pin_size * if pressed { 0.92 } else { 1. };
                let visual = Rect::square(r.x(), face.y(), size);
                draw_tray_pin(d, h, i, visual, r, TrayPin::Home { focused });
            }
        }
    }
}
#[derive(Clone, Copy, PartialEq, Eq)]
pub(super) enum DockCues {
    Hidden,
    Y,
    XY,
}

pub(super) fn cues(h: &Home) -> DockCues {
    let Some(item) = h.b.highlighted().filter(|item| !item.is_setup()) else {
        return DockCues::Hidden;
    };
    if !h.item_focus() {
        DockCues::Hidden
    } else if item.folder() || item.setting().is_some() {
        DockCues::Y
    } else {
        DockCues::XY
    }
}

fn dock_cues(d: &mut Draw, h: &Home, layout: Layout, y: f32) {
    let cues = cues(h);
    if cues == DockCues::Hidden {
        return;
    }
    let opacity = if let Some(start) = h.focus.touch_at {
        let t = (d.now - start).max(0) as f32 / 180.;
        if t >= 1. || !d.motion {
            return;
        }
        d.animate();
        (255. * (1. - t)) as u8
    } else {
        255
    };
    // Anchor to the library or folder sheet edges, independent of the tray's width and page count.
    let inset = d.panel.pick(53., 55.);
    let (left_x, right_x, cue_y) = if let Some(r) = layout.folder {
        (r.l + 58., r.r - 58., r.b - 52.)
    } else {
        (layout.shift * 2. + inset, d.panel.w - inset, y)
    };
    let buttons = ButtonStyle::read(h);
    if cues == DockCues::XY {
        buttons.dock_hint(d, Button::X, left_x, cue_y, opacity);
    }
    buttons.dock_hint(d, Button::Y, right_x, cue_y, opacity);
}

impl ButtonStyle {
    fn dock_hint(&self, d: &mut Draw, button: Button, x: f32, y: f32, opacity: u8) {
        if opacity < 255 {
            d.layer(Rect::square(x, y, 80.), opacity);
        }
        let p = d.p;
        let inward = if button == Button::X { 1. } else { -1. };
        let key = Rect::square(x - 7. * inward, y - 5., 50.);
        d.circle(
            key.x(),
            key.y() + 3.,
            25.,
            p.pick(mix(p.ink, p.tile, 0.42), mix(p.canvas, BLACK, 0.5)),
        );
        d.gradient(key, 25., &d.pearl_colors());
        d.edge(key, 25., d.edge_color(), 2.);
        d.edge(key.inset(2.5), 22.5, alpha(WHITE, p.pick(220, 44)), 1.5);
        // Keep the lower corner of a square or triangle clear of the action badge.
        let (cx, cy, radius) = if self.kind == super::widgets::PromptStyle::PlayStation {
            (key.x() - inward * 4., key.y() - 3., 18.)
        } else {
            (key.x() - inward, key.y() - 2., 25.)
        };
        self.symbol(d, button, cx, cy, radius, Some(p.ink));

        let x = x + inward * 16.;
        let y = y + 14.;
        let ink = p.pick(WHITE, p.tile);
        d.circle(x, y, 18., ink);
        d.circle(x, y, 16., p.accent);
        if button == Button::X {
            // The info glyph's own outer ring forms the badge rim.
            d.glyph("info", x, y, 47., ink);
        } else {
            d.glyph("dots-three-bold", x, y, 33., ink);
        }
        if opacity < 255 {
            d.restore();
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        launcher::home::Home,
        library::{browser, shelf},
        testing::{Canvas, home, screen},
    };

    fn cue_positions(h: &mut Home) -> [Option<Rect>; 2] {
        let mut canvas = Canvas::default();
        let mut d = Draw::new(&mut canvas, h.panel(), h.palette(), h.now, true);
        let slot = h.grid_slot();
        home::library_screen(&mut d, h, slot);
        let tree = d.tree;
        ["info", "dots-three-bold"].map(|name| {
            let glyph = Image::Glyph(name.into());
            let (_, rect) = canvas.images.iter().find(|(image, _)| *image == glyph)?;
            assert_eq!(tree.hit(rect.x(), rect.y()), Hit::None);
            Some(*rect)
        })
    }
    fn cues(h: &mut Home) -> (bool, bool) {
        let [x, y] = cue_positions(h);
        (x.is_some(), y.is_some())
    }

    #[test]
    fn apps_and_shortcuts_share_one_face_but_keep_separate_targets() {
        for (w, height, dual) in [
            (640, 480, false),
            (640, 480, true),
            (1920, 1080, false),
            (1920, 1080, true),
        ] {
            let mut h = home(dual);
            h.attach([screen(w, height); 2], dual);
            for count in 0..=shelf::TRAY_SIZE {
                if count > 0 {
                    let key = h.b.app_keys()[count - 1].clone();
                    h.b.set_pin(&mut h.prefs, shelf::TRAY, &key, true);
                }
                let layout = h.layout();
                let dock = Dock::new(layout, &h.b);
                h.b.focus_surface(crate::launcher::interaction::SurfaceFocus::Dock(
                    DockButton::Apps,
                ));
                let mut canvas = Canvas::default();
                let mut d = Draw::new(&mut canvas, h.panel(), h.palette(), h.now, true);
                let slot = h.grid_slot();
                home::library_screen(&mut d, &mut h, slot);
                let tree = d.tree;
                let y = dock.frame.y();
                let split = dock.divider.unwrap();
                let (face, _) = canvas
                    .fills
                    .iter()
                    .find(|(_, color)| *color == h.palette().focus)
                    .unwrap();
                assert!(face.r < split - 1.5);
                assert_eq!(face.intersection(dock.frame), *face);
                assert_eq!(dock.frame.x(), h.panel().w * 0.5 + layout.shift);
                assert_eq!(tree.hit(split, y), Hit::None);
                let faces = canvas.gradients.iter().filter(|r| r.t < y && r.b > y);
                assert_eq!(faces.filter(|r| r.w() >= dock.frame.w()).count(), 1);
                assert_eq!(dock.items().count(), 1 + count.max(1));
                for (hit, rect) in dock.items() {
                    assert_eq!(rect.intersection(dock.frame), rect);
                    assert_eq!(tree.hit(rect.x(), y), Hit::from(hit));
                }
                if count == 0 {
                    assert_eq!(split, dock.frame.x());
                } else {
                    let apps = dock.items().next().unwrap().1;
                    let left_gap = split - apps.x() - h.panel().pick(28., 25.);
                    let right_gap = dock.slot(0).x() - dock.pin_size * 0.5 - split;
                    assert!((left_gap - right_gap).abs() < 0.1 && left_gap > 0.);
                }
                h.tab(browser::APPS);
                let drawer = Dock::new(h.layout(), &h.b);
                assert_eq!(drawer.divider, None);
                assert_eq!(drawer.items().count(), count.max(1));
                h.back();
            }
        }
    }

    #[test]
    fn controller_cues_stay_beside_the_dock_as_pins_change() {
        for dual in [false, true] {
            for (w, height) in [(640, 480), (1920, 1080), (1920, 1200)] {
                let mut h = home(dual);
                h.attach([screen(w, height); 2], dual);
                let app = h.b.app_keys()[0].clone();
                h.b.set_pin(&mut h.prefs, shelf::HOME, &app, true);
                h.b.focus(&app);
                let expected = cue_positions(&mut h);
                let [Some(x), Some(y)] = expected else {
                    panic!("missing cues")
                };
                let row = Dock::new(h.layout(), &h.b).frame.y();
                for r in [x, y] {
                    assert!((r.y() - row).abs() < 32.);
                }
                for i in 0..shelf::TRAY_SIZE {
                    let key = h.b.app_keys()[i].clone();
                    h.b.set_pin(&mut h.prefs, shelf::TRAY, &key, true);
                    assert_eq!(h.b.tray_keys().len(), i + 1);
                    for density in Density::ALL {
                        h.set_density(density);
                        assert_eq!(cue_positions(&mut h), expected);
                    }
                }
                let dock = Dock::new(h.layout(), &h.b);
                assert!(x.r < dock.frame.l && y.l > dock.frame.r);
            }
        }
    }

    #[test]
    fn controller_cues_follow_the_item_and_disappear_after_touch() {
        let mut h = home(false);
        assert!(h.b.selected().unwrap().folder());
        assert_eq!(cues(&mut h), (false, true));
        h.tab(browser::ALL);
        assert_eq!(cues(&mut h), (true, true));
        h.focus.touch_at = Some(h.now);
        h.now += 90;
        assert_eq!(cues(&mut h), (true, true));
        h.now += 100;
        assert_eq!(cues(&mut h), (false, false));
        h.focus.touch_at = None;
        assert_eq!(cues(&mut h), (true, true));
        h.b.focus_surface(crate::launcher::interaction::SurfaceFocus::Dock(
            DockButton::Apps,
        ));
        assert_eq!(cues(&mut h), (false, false));
    }
}
