//! Shared chrome for both displays. The shelf and its keys use the same
//! material as Home, including in sheets and on secondary pages.
use super::*;
use crate::library::entry::Entry;
use Point::*;

#[derive(Default, Clone, Copy, PartialEq, Eq)]
pub enum KeyTone {
    #[default]
    Neutral,
    Primary,
    Danger,
}

#[derive(Default, Clone, Copy)]
pub struct KeyState {
    pub pressed: bool,
    pub selected: bool,
    pub tone: KeyTone,
}
impl KeyState {
    pub fn touch(pressed: bool) -> Self {
        Self {
            pressed,
            selected: false,
            tone: KeyTone::Neutral,
        }
    }
    pub fn tinted(pressed: bool, tone: KeyTone) -> Self {
        Self {
            pressed,
            selected: false,
            tone,
        }
    }
}

// Use a continuous outline so the rim never crosses the pointer.
fn caption_shape(half: f32, r: f32, x: f32, tip: bool) -> Vec<Point> {
    let k = 0.5522848 * r;
    let edge = half - r;
    let mut path = Vec::with_capacity(11);
    path.extend([
        Move(-edge, -r),
        Line(edge, -r),
        Curve(edge + k, -r, half, -k, half, 0.),
        Curve(half, k, edge + k, r, edge, r),
    ]);
    if tip {
        path.extend([
            Line(x + 19., r),
            Line(x + 4., r + 21.),
            Quad(x, r + 26., x - 4., r + 21.),
            Line(x - 19., r),
        ]);
    }
    path.extend([
        Line(-edge, r),
        Curve(-edge - k, r, -half, k, -half, 0.),
        Curve(-half, -k, -edge - k, -r, -edge, -r),
        Close,
    ]);
    path
}

pub(super) struct Bubble {
    pub x: f32,
    pub half: f32,
    icon: f32,
    size: f32,
    max: f32,
    radius: f32,
}

impl Draw<'_> {
    pub(super) fn bubble_layout(
        &mut self,
        label: &str,
        favorite: bool,
        anchor: f32,
        area: Rect,
    ) -> Bubble {
        let panel = self.panel;
        let icon = if favorite { 50. } else { 0. };
        let size = panel.pick(38., 35.);
        let max = (area.w() - 102. - icon).clamp(1., 810.);
        let width = self.width(label, size).min(max);
        let radius = panel.caption_radius();
        let half = ((width + icon) * 0.5 + 31.).max(radius);
        let x = anchor.max(area.l + 20. + half).min(area.r - half - 20.);
        Bubble {
            x,
            half,
            icon,
            size,
            max,
            radius,
        }
    }

    pub(super) fn bubble(
        &mut self,
        label: &str,
        game: Option<&Entry>,
        anchor: (f32, f32),
        area: Rect,
        tip: bool,
    ) {
        let (anchor, cy) = anchor;
        let Bubble {
            x,
            half,
            icon,
            size,
            max,
            radius,
        } = self.bubble_layout(label, game.is_some(), anchor, area);
        let reach = (half - radius - 19.).max(0.);
        let nib = (anchor - x).clamp(-reach, reach);
        let [top, shade] = self.pearl_colors();
        let bottom = mix(self.pearl(), shade, 0.38);
        let shadow = self.p.pick(self.chrome_shade(), BLACK);
        let outline = caption_shape(half, radius, nib, tip);
        self.save();
        self.translate(x, cy + 6.);
        for i in 1..=4 {
            self.path(
                &outline,
                Ink::Stroke(alpha(shadow, 24 / i), f32::from(i) * 5.),
            );
        }
        self.path(&outline, Ink::Solid(alpha(shadow, 42)));
        self.translate(0., -6.);
        self.path(
            &outline,
            Ink::Linear(0., -radius, 0., radius, &[top, bottom]),
        );
        self.path(&outline, Ink::Stroke(self.edge_color(), 2.));
        if let Some(item) = game {
            let heart = 51. - half;
            self.glyph(
                if item.favorite { "heart-fill" } else { "heart" },
                heart,
                0.,
                size * 1.13,
                self.p.accent,
            );
            self.node(
                Node::new(
                    Hit::Favorite,
                    Rect::new(
                        x + heart - 43.,
                        (cy - 42.).max(area.t),
                        x + heart + 43.,
                        cy + 42.,
                    ),
                    if item.favorite {
                        "Remove from favorites"
                    } else {
                        "Add to favorites"
                    },
                )
                .key(&item.key),
            );
        }
        self.fit(
            label,
            (icon * 0.5, size * 0.34),
            TextStyle::bold(size, self.p.ink, Align::Center),
            max,
        );
        self.restore();
    }

    pub fn star(&mut self, x: f32, y: f32, r: f32, color: Color) {
        let m = r * 0.16;
        self.path(
            &[
                Move(x, y - r),
                Quad(x + m, y - m, x + r, y),
                Quad(x + m, y + m, x, y + r),
                Quad(x - m, y + m, x - r, y),
                Quad(x - m, y - m, x, y - r),
                Close,
            ],
            Ink::Solid(color),
        );
        self.circle(x, y, r * 0.16, fade(WHITE, 0.62));
    }
    fn chrome_shade(&self) -> Color {
        mix(self.p.ink, self.p.accent, 0.18)
    }
    pub(super) fn pearl(&self) -> Color {
        mix(self.p.tile, self.p.accent, self.p.pick(0.025, 0.045))
    }
    pub(in crate::launcher) fn pearl_colors(&self) -> [Color; 2] {
        let p = self.p;
        let pearl = self.pearl();
        [
            p.pick(WHITE, mix(pearl, WHITE, 0.19)),
            mix(
                pearl,
                p.pick(self.chrome_shade(), BLACK),
                p.pick(0.105, 0.32),
            ),
        ]
    }
    pub(in crate::launcher) fn edge_color(&self) -> Color {
        self.p
            .pick(alpha(self.chrome_shade(), 0x4a), alpha(self.p.ink, 0x3d))
    }
    pub fn key_base(&mut self, r: Rect, pressed: bool) -> Rect {
        let p = self.p;
        let r = r.offset(0., if pressed { 0. } else { -2. });
        let radius = r.h() * 0.5;
        let shadow = p.pick(alpha(self.chrome_shade(), 0x47), alpha(BLACK, 0x98));
        for layer in (1..=4).rev() {
            let spread = layer as f32 * 3.;
            self.round(
                r.inset(-spread).offset(0., if pressed { 2. } else { 8. }),
                radius + spread,
                alpha(shadow, p.pick(20, 38) / layer),
            );
        }
        self.round(r.offset(0., 5.), radius, alpha(shadow, 65));
        self.gradient(r, radius, &self.pearl_colors());
        self.edge(
            r,
            radius,
            if pressed { p.accent } else { self.edge_color() },
            if pressed { 7. } else { 2.5 },
        );
        self.edge(r.inset(4.), radius, p.pick(0xf9ffffff, 0x22ffffff), 4.);
        r
    }
    pub fn pearl_key(&mut self, r: Rect, text: &str, size: f32, state: KeyState) {
        let ink = self.key_ink(state);
        let r = self.key_face(r, state);
        self.fit(
            text,
            (r.x(), r.y() + size * 0.34),
            TextStyle::bold(size, ink, Align::Center),
            r.w() - 36.,
        );
    }
    pub fn sheet(&mut self, r: Rect) {
        self.tree.modal = Some(r);
        let radius = self.panel.radius();
        let p = self.p;
        for i in 1..=6 {
            let spread = 3. * i as f32;
            self.round(r.offset(0., 9.).inset(-spread), radius + spread, 0x0e000000);
        }
        let [top, shade] = self.pearl_colors();
        self.gradient(
            r,
            radius,
            &[
                mix(top, p.tile, 0.36),
                self.pearl(),
                mix(self.pearl(), shade, 0.46),
            ],
        );
        self.edge(r, radius, self.edge_color(), 2.5);
        self.edge(r.inset(3.), radius - 3., p.pick(0xd0ffffff, 0x17ffffff), 3.);
    }
    pub fn sheet_shelf(&mut self, r: Rect, height: f32) {
        let y = r.b - height;
        let radius = self.panel.radius();
        let zone = Rect::new(r.l, y, r.r, r.b + radius);
        self.save();
        self.clip(r.inset(1.), radius);
        self.shelf_material(zone, radius * 0.75, r.b);
        self.restore();
    }
    pub fn shelf(&mut self) {
        let panel = self.panel;
        let r = panel.radius();
        let y = panel.dock();
        let rect = Rect::new(-12., y, panel.w + 12., panel.h + r);
        self.shelf_material(rect, r, panel.h);
    }
    fn shelf_material(&mut self, rect: Rect, r: f32, bottom: f32) {
        let [mut top, shade] = self.pearl_colors();
        if self.p.dark {
            top = mix(self.pearl(), WHITE, 0.092);
        }
        self.round(
            rect.inset(-4.),
            r + 4.,
            self.p
                .pick(alpha(self.chrome_shade(), 0x08), alpha(BLACK, 0x22)),
        );
        self.paint(
            Shape::Box(rect, r),
            Ink::Linear(0., rect.t, 0., bottom, &[top, shade]),
        );
        self.edge(rect.offset(0., 1.), r, self.edge_color(), 1.6);
    }
}

impl Node {
    fn header_face(&self) -> Rect {
        self.rect.inset(10.)
    }
}

impl Draw<'_> {
    pub(super) fn header_action(&mut self, node: Node, pressed: Hit) -> Color {
        let face = node.header_face();
        let selected = node.selected;
        if node.hit == pressed {
            self.round(face, 35., self.p.selection);
        }
        if selected {
            self.focus(face, 35.);
        }
        self.node(node);
        self.foreground(selected, self.p.ink)
    }
    pub fn heading(&mut self, title: &str, r: Rect) {
        self.divider(r.l, r.y(), 40.);
        let size = self.panel.pick(50., 43.);
        self.fit(
            title,
            (r.l + 32., r.y() + size * 0.345),
            TextStyle::bold(size, self.p.ink, Align::Left),
            r.w() - 44.,
        );
    }
    /// The single selection surface goes behind the content, including fitted covers.
    pub fn focus(&mut self, r: Rect, radius: f32) {
        if self.show_focus {
            self.round(r, radius, self.p.focus);
            self.line(
                r.l + radius,
                r.t + 0.75,
                r.r - radius,
                r.t + 0.75,
                alpha(WHITE, 64),
                1.5,
            );
        }
    }
    pub fn focus_row(&mut self, rect: Rect) {
        self.focus(rect, rect.h() * 0.21);
    }
    pub fn row_highlighted(&self, r: Rect, selected: bool) -> bool {
        self.slide
            .map_or(selected, |s| s.shown().contains(r.x(), r.y()))
    }
    pub fn danger_ink(&self) -> Color {
        self.p.pick(0xffc92a4d, 0xffff8aa2)
    }
    pub fn danger_fill(&self, pressed: bool) -> Color {
        if pressed {
            self.p.pick(0x36cf3658, 0x4cff5c7c)
        } else {
            self.p.pick(0x1ccf3658, 0x30ff5c7c)
        }
    }
    pub fn danger_edge(&self) -> Color {
        self.p.pick(0x4acf3658, 0x70ff5c7c)
    }
    fn key_ink(&self, state: KeyState) -> Color {
        match state.tone {
            KeyTone::Primary => WHITE,
            KeyTone::Danger => self.danger_ink(),
            KeyTone::Neutral => self.foreground(state.selected, self.p.ink),
        }
    }
    pub(super) fn key_face(&mut self, r: Rect, state: KeyState) -> Rect {
        let p = self.p;
        match state.tone {
            KeyTone::Primary => {
                let face = r.offset(0., if state.pressed { 2. } else { 0. });
                let radius = face.h() * 0.5;
                if !state.pressed {
                    self.round(face.offset(0., 4.), radius, alpha(p.focus, 80));
                }
                let base = if state.pressed {
                    mix(p.focus, BLACK, 0.12)
                } else {
                    p.focus
                };
                self.gradient(
                    face,
                    radius,
                    &[mix(base, WHITE, 0.14), base, mix(base, BLACK, 0.12)],
                );
                self.edge(face, radius, alpha(BLACK, 45), 1.8);
                self.edge(face.inset(2.5), radius - 2.5, alpha(WHITE, 64), 2.);
                face
            }
            KeyTone::Danger => {
                let face = r.offset(0., if state.pressed { 2. } else { 0. });
                let radius = face.h() * 0.5;
                if !state.pressed {
                    self.round(face.offset(0., 3.), radius, p.pick(0x14cf3658, 0x26000000));
                }
                let [top, bottom] = if state.pressed {
                    [
                        p.pick(0xfffbe0e7, 0x45ff5c7c),
                        p.pick(0xfff7cfd9, 0x3aff5c7c),
                    ]
                } else {
                    [
                        p.pick(0xfffff7f9, 0x33ff5c7c),
                        p.pick(0xfffde8ee, 0x24ff5c7c),
                    ]
                };
                self.gradient(face, radius, &[top, bottom]);
                self.edge(face, radius, self.danger_edge(), 2.);
                face
            }
            KeyTone::Neutral if state.selected && self.show_focus => {
                let face = r.offset(0., if state.pressed { 0. } else { -2. });
                self.focus(face, face.h() * 0.5);
                face
            }
            KeyTone::Neutral => self.key_base(r, state.pressed),
        }
    }
    // Icons in the menu, the Settings directory and the active preview
    // are rendered from one source at the panel's actual scale.
    pub fn emblem(&mut self, icon: &str, rect: Rect, tint: Color) {
        let x = rect.x();
        let y = rect.y();
        let s = rect.w();
        let radius = s * 0.18;
        let base = mix(tint, BLACK, 0.04);
        self.gradient(
            rect,
            radius,
            &[mix(tint, WHITE, 0.23), tint, mix(base, BLACK, 0.10)],
        );
        self.edge(rect, radius, alpha(BLACK, 31), s * 0.009);
        self.edge(
            rect.inset(s * 0.016),
            radius * 0.905,
            alpha(WHITE, 90),
            s * 0.014,
        );
        self.glyph(icon, x, y + s * 0.019, s * 0.66, alpha(BLACK, 42));
        self.glyph(icon, x, y, s * 0.66, WHITE);
        if icon == "sparkle-duotone" {
            self.star(x + s * 0.259, y - s * 0.206, s * 0.087, self.p.star_gold);
            self.star(x - s * 0.26, y - s * 0.26, s * 0.061, WHITE);
        }
    }
}

impl ButtonStyle {
    pub(crate) fn key_text_size(height: f32) -> f32 {
        (height * 0.45).min(42.)
    }
    fn key_radius(height: f32) -> f32 {
        (height * 0.305).min(29.)
    }
    pub(crate) fn key_inset(&self, d: &mut Draw, button: Button, height: f32) -> f32 {
        if !d.controller {
            return 36.;
        }
        let radius = Self::key_radius(height);
        self.width(d, button, radius) + radius * 1.82
    }
    fn tinted_cap(&self, d: &mut Draw, button: Button, left: f32, y: f32, r: f32, fill: Color) {
        let width = self.width(d, button, r);
        let area = Rect::centered(left + width * 0.5, y, width, r * 2.);
        d.round(area, r, fill);
        let ink = matches!(self.kind, widgets::PromptStyle::PlayStation).then_some(WHITE);
        self.symbol(d, button, area.x(), y, r, ink);
    }
    /// The glyph and title are one touch target. The same mapping
    /// drives the spoken label, the face cap and controller handling.
    pub fn key(&self, d: &mut Draw, button: Button, title: &str, rect: Rect, state: KeyState) {
        if !d.controller {
            d.pearl_key(rect, title, Self::key_text_size(rect.h()), state);
            return;
        }
        let ink = d.key_ink(state);
        let r = d.key_face(rect, state);
        let radius = Self::key_radius(r.h());
        let size = Self::key_text_size(r.h());
        let cap = self.width(d, button, radius);
        let gap = radius * 0.5;
        let space = (r.w() - self.key_inset(d, button, r.h())).max(1.);
        let title_w = d.width(title, size).min(space);
        let left = r.x() - (cap + gap + title_w) * 0.5;
        let cap_fill = if matches!(self.kind, widgets::PromptStyle::Xbox) {
            None
        } else {
            match state.tone {
                KeyTone::Primary => Some(alpha(WHITE, 64)),
                KeyTone::Danger => Some(d.p.pick(0xffcf3658, 0xffff5c7c)),
                KeyTone::Neutral => None,
            }
        };
        if let Some(fill) = cap_fill {
            self.tinted_cap(d, button, left, r.y(), radius, fill);
        } else {
            self.cap(d, button, left, r.y(), radius);
        }
        d.fit(
            title,
            (left + cap + gap + title_w * 0.5, r.y() + size * 0.345),
            TextStyle::bold(size, ink, Align::Center),
            space,
        );
    }
}
