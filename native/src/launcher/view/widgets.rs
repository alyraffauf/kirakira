//! Shared settings, prompt and sheet primitives.
use super::*;
use crate::launcher::{home::Home, pages};
use Point::*;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Button {
    Confirm,
    Cancel,
    X,
    Y,
    L,
    R,
    Start,
    Select,
    Stick,
    R3,
}
#[derive(Clone, Copy, PartialEq, Eq)]
pub(super) enum PromptStyle {
    Nintendo,
    Xbox,
    PlayStation,
}
pub struct ButtonStyle {
    pub(super) kind: PromptStyle,
    pub swapped: bool,
}
impl ButtonStyle {
    pub fn read(h: &Home) -> Self {
        Self {
            kind: match pages::style(h) {
                1 => PromptStyle::Xbox,
                2 => PromptStyle::PlayStation,
                _ => PromptStyle::Nintendo,
            },
            swapped: h.prefs.flag("swapAB", false),
        }
    }
    fn mapped(&self, b: Button) -> Button {
        match b {
            Button::Confirm if self.swapped => Button::Cancel,
            Button::Cancel if self.swapped => Button::Confirm,
            _ => b,
        }
    }
    pub fn name(&self, b: Button) -> &'static str {
        use Button::*;
        let [nintendo, xbox, playstation] = match self.mapped(b) {
            Confirm => ["A", "A", "Cross"],
            Cancel => ["B", "B", "Circle"],
            X => ["X", "X", "Square"],
            Y => ["Y", "Y", "Triangle"],
            L => ["L", "LB", "L1"],
            R => ["R", "RB", "R1"],
            Start => ["Start", "Menu", "Options"],
            Select => ["Select", "View", "Share"],
            Stick => ["Right stick"; 3],
            R3 => ["R3", "Right stick click", "R3"],
        };
        match self.kind {
            PromptStyle::Nintendo => nintendo,
            PromptStyle::Xbox => xbox,
            PromptStyle::PlayStation => playstation,
        }
    }
    fn text(&self, b: Button) -> &'static str {
        match b {
            Button::Stick => "R-Stick",
            Button::R3 if self.kind == PromptStyle::Xbox => "RS",
            _ => self.name(b),
        }
    }
    pub fn width(&self, d: &mut Draw, b: Button, r: f32) -> f32 {
        if matches!(b, Button::Confirm | Button::Cancel | Button::X | Button::Y) {
            r * 2.
        } else {
            (d.width(self.text(b), r * 1.12) + r * 1.36).max(r * 2.45)
        }
    }
    pub fn cap(&self, d: &mut Draw, b: Button, left: f32, y: f32, r: f32) -> f32 {
        let p = d.p;
        let width = self.width(d, b, r);
        let mapped = self.mapped(b);
        let base = match (self.kind, mapped) {
            (PromptStyle::Xbox, Button::Confirm) => 0xff2ea043,
            (PromptStyle::Xbox, Button::Cancel) => 0xffd94343,
            (PromptStyle::Xbox, Button::X) => 0xff2b7de9,
            (PromptStyle::Xbox, Button::Y) => 0xffd99b1e,
            _ => p.pick(0xff566d8a, 0xff31425b),
        };
        let area = Rect::centered(left + width * 0.5, y, width, r * 2.);
        d.round(area.offset(0., r * 0.12), r, alpha(BLACK, 48));
        d.gradient(
            area,
            r,
            &[mix(base, WHITE, 0.12), base, mix(base, BLACK, 0.14)],
        );
        d.edge(area, r, alpha(WHITE, 103), 1.5);
        self.symbol(d, b, area.x(), y, r, None);
        width
    }
    pub(super) fn symbol(
        &self,
        d: &mut Draw,
        b: Button,
        x: f32,
        y: f32,
        r: f32,
        ink: Option<Color>,
    ) {
        let mapped = self.mapped(b);
        let s = r * 0.50;
        let w = r * 0.15;
        match (self.kind, mapped) {
            (PromptStyle::PlayStation, Button::Confirm) => {
                d.line(x - s, y - s, x + s, y + s, ink.unwrap_or(0xff7aa2ff), w);
                d.line(x + s, y - s, x - s, y + s, ink.unwrap_or(0xff7aa2ff), w);
            }
            (PromptStyle::PlayStation, Button::Cancel) => {
                d.ring(x, y, s * 1.22, ink.unwrap_or(0xffff6b7a), w)
            }
            (PromptStyle::PlayStation, Button::X) => {
                d.edge(Rect::square(x, y, 2. * s), 1., ink.unwrap_or(0xffe07be0), w)
            }
            (PromptStyle::PlayStation, Button::Y) => d.path(
                &[
                    Move(x, y - s * 1.3),
                    Line(x + s * 1.3, y + s),
                    Line(x - s * 1.3, y + s),
                    Close,
                ],
                Ink::Stroke(ink.unwrap_or(0xff4cd6a8), w),
            ),
            _ => {
                let size = if ink.is_some() { 1.32 } else { 1.12 } * r;
                d.center(self.text(b), x, y + size * 0.35, size, ink.unwrap_or(WHITE));
            }
        }
    }
    pub fn prompt(&self, d: &mut Draw, b: Button, text: &str, x: f32, y: f32, r: f32) -> f32 {
        let width = self.cap(d, b, x, y, r);
        let size = r * 1.4;
        let at = x + width + r * 0.8;
        d.label(
            text,
            (at, y + size * 0.345),
            TextStyle::bold(size, d.p.ink, Align::Left),
        );
        at + d.width(text, size)
    }
}
pub fn tone(p: &Palette, glyph: &str) -> Color {
    match glyph {
        "sparkle-duotone" | "music-notes-duotone" | "key-bold" | "timer-duotone" => p.accent,
        "monitor-play-duotone"
        | "moon-stars-duotone"
        | "vibrate-duotone"
        | "squares-four"
        | "squares-four-fill"
        | "swap" => p.toolbar[5],
        "folder-open"
        | "folder-open-fill"
        | "folder-simple-plus"
        | "music-note-bold"
        | "download-simple-bold"
        | "arrows-clockwise"
        | "magnifying-glass"
        | "magnifying-glass-bold"
        | "wifi-high-bold"
        | "link-bold"
        | "image-square-bold" => p.toolbar[4],
        "trophy"
        | "trophy-fill"
        | "sun-duotone"
        | "speaker-high-duotone"
        | "clock-counter-clockwise-bold" => p.toolbar[2],
        "arrows-out-simple-bold" => p.toolbar[6],
        "game-controller" | "game-controller-fill" | "grid-four-fill" | "house-simple" => {
            p.toolbar[3]
        }
        "heart" | "heart-fill" | "minus-circle" | "trash" | "x-bold" => p.toolbar[1],
        _ => p.muted,
    }
}
pub(super) fn progress_spoken(progress: &str) -> String {
    progress.replace(" / ", " of ")
}

impl Draw<'_> {
    pub(super) fn progress_bar(
        &mut self,
        track: Rect,
        width: f32,
        base: Color,
        color: Color,
        glow: Option<Color>,
    ) {
        let radius = track.h() * 0.5;
        self.round(track, radius, base);
        if width > 0. {
            let fill = Rect {
                r: track.l + width.min(track.w()),
                ..track
            };
            if let Some(glow) = glow {
                self.round(fill.inset(-4.), radius + 4., glow);
            }
            self.round(fill, radius, color);
        }
    }

    pub fn page_dots(&mut self, x: f32, y: f32, page: usize, count: usize) {
        if count < 2 {
            return;
        }
        let n = count.min(7);
        let start = page.saturating_sub(3).min(count - n);
        let pitch = 36.;
        for i in 0..n {
            let dx = (i as f32 - (n as f32 - 1.) * 0.5) * pitch;
            let current = start + i == page;
            let tiny = i == 0 && start > 0 || i == n - 1 && start + n < count;
            self.circle(
                x + dx,
                y,
                if tiny { 6. } else { 11. },
                if current {
                    self.p.accent
                } else {
                    alpha(self.p.ink, 44)
                },
            );
        }
        self.tree.pages = Some((true, true));
        for (dir, text) in [(-1, "Previous"), (1, "Next")] {
            let r = Rect::centered(x + dir as f32 * 59.5, y, 119., 72.);
            self.node(Node::new(
                Hit::Page(dir),
                r,
                format!("{text} page, page {} of {count}", page + 1),
            ));
        }
    }
    pub fn divider(&mut self, x: f32, y: f32, h: f32) {
        self.round(Rect::centered(x, y, 3., h), 1.5, alpha(self.p.ink, 87));
    }
    /// Draw and publish the same range and bounds for touch and screen readers.
    pub fn slider(&mut self, node: Node, value: Slider, color: Color, thumb: (f32, Color)) {
        let focused = node.selected && self.show_focus;
        let zone = node.rect;
        let x = zone.l + zone.w() * value.fraction();
        let track = Rect::centered(zone.x(), zone.y(), zone.w(), 16.);
        let base = if focused {
            alpha(WHITE, 80)
        } else {
            self.p.hairline
        };
        let fill = if focused { WHITE } else { color };
        self.progress_bar(track, x - zone.l, base, fill, None);
        let (radius, center) = thumb;
        let center = if focused { self.p.focus } else { center };
        self.circle(x, zone.y(), radius, fill);
        self.circle(x, zone.y(), radius - 9., center);
        self.node(node.kind(NodeKind::Slider(value)));
    }
    pub fn toggle_switch(&mut self, right: f32, y: f32, enabled: bool, selected: bool) {
        self.toggle_switch_scaled(right, y, enabled, selected, 1.);
    }
    pub fn toggle_switch_scaled(
        &mut self,
        right: f32,
        y: f32,
        enabled: bool,
        selected: bool,
        scale: f32,
    ) {
        let p = self.p;
        let focused = selected && self.show_focus;
        self.local(right, y, scale);
        self.round(
            Rect::new(-140., -35., 0., 35.),
            35.,
            match (enabled, focused) {
                (true, true) => WHITE,
                (true, false) => p.accent,
                (false, true) => alpha(BLACK, 86),
                (false, false) => alpha(p.muted, 126),
            },
        );
        self.circle(
            if enabled { -36. } else { -104. },
            0.,
            29.,
            if enabled && focused { p.focus } else { WHITE },
        );
        self.restore();
    }
    /// Shared trailing value and disclosure chevron for Settings and list sheets.
    pub fn list_row_trailing(
        &mut self,
        right: f32,
        y: f32,
        value: &str,
        disclosure: bool,
        selected: bool,
        max_width: f32,
    ) -> f32 {
        let mut stop = right;
        if disclosure {
            self.glyph(
                "caret-right-bold",
                right - 16.,
                y,
                32.,
                self.foreground(selected, self.p.muted),
            );
            stop -= 56.;
        }
        if !value.is_empty() {
            let max = self.width(value, 36.).min(max_width);
            self.fit(
                value,
                (stop, y + 12.),
                TextStyle::bold(36., self.foreground(selected, self.p.muted), Align::Right),
                max,
            );
            stop -= max + 22.;
        }
        stop
    }
    pub fn radio(&mut self, x: f32, y: f32, on: bool, selected: bool) {
        self.ring(
            x,
            y,
            20.,
            self.foreground(selected, if on { self.p.accent_ink } else { self.p.muted }),
            4.,
        );
        if on {
            self.circle(x, y, 12., self.foreground(selected, self.p.accent));
        }
    }
    pub fn swatch(&mut self, theme: &Palette, right: f32, y: f32, r: f32) {
        for (i, c) in [theme.tile, theme.accent_soft, theme.swatch]
            .iter()
            .enumerate()
        {
            let x = right - (2 - i) as f32 * r * 2.43 - r;
            self.circle(x, y, r, *c);
            self.ring(x, y, r, alpha(self.p.ink, 177), 2.);
        }
    }
}

pub fn scrollbar(d: &mut Draw, r: Rect, progress: f32, fraction: f32) {
    if fraction >= 1. {
        return;
    }
    let h = (r.h() * fraction).clamp(22., r.h().max(22.));
    let top = r.t + (r.h() - h) * progress.clamp(0., 1.);
    d.round(r, 4., d.p.hairline);
    d.round(Rect::new(r.l, top, r.r, top + h), 4., alpha(d.p.muted, 166));
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::Canvas;

    #[test]
    fn outline_and_filled_glyph_pairs_share_semantic_tone() {
        for theme in &THEMES {
            for (outline, filled) in [
                ("heart", "heart-fill"),
                ("game-controller", "game-controller-fill"),
                ("trophy", "trophy-fill"),
                ("squares-four", "squares-four-fill"),
                ("magnifying-glass", "magnifying-glass-bold"),
            ] {
                assert_eq!(
                    tone(theme, outline),
                    tone(theme, filled),
                    "{} {}",
                    theme.id,
                    outline
                );
            }
            assert_eq!(tone(theme, "x-bold"), tone(theme, "trash"));
            assert_ne!(tone(theme, "wifi-high-bold"), theme.muted);
            assert_ne!(tone(theme, "link-bold"), theme.muted);
            assert_ne!(tone(theme, "image-square-bold"), theme.muted);
        }
    }

    #[test]
    fn focused_slider_and_enabled_toggle_use_white_over_focus() {
        for theme in &THEMES {
            let mut canvas = Canvas::default();
            {
                let mut d = Draw::new(&mut canvas, Panel::default(), theme, 0, false);
                let node = Node::new(Hit::Slider(0), Rect::new(100., 100., 500., 160.), "Volume")
                    .selected(true);
                d.slider(
                    node,
                    Slider::new(0, 50),
                    theme.toolbar[1],
                    (18., theme.tile),
                );
            }
            assert!(
                canvas.fills.iter().any(|(_, color)| *color == WHITE),
                "{} focused slider should fill with WHITE",
                theme.id
            );
            assert!(
                !canvas
                    .fills
                    .iter()
                    .any(|(_, color)| *color == theme.toolbar[1]),
                "{} focused slider should not draw raw toolbar color on focus",
                theme.id
            );

            assert!(
                canvas.circles.contains(&WHITE) && canvas.circles.contains(&theme.focus),
                "{} focused slider should draw WHITE thumb with focus center",
                theme.id
            );

            canvas.fills.clear();
            canvas.circles.clear();
            {
                let mut d = Draw::new(&mut canvas, Panel::default(), theme, 0, false);
                d.toggle_switch(400., 200., true, true);
            }
            assert!(
                canvas.fills.iter().any(|(_, color)| *color == WHITE),
                "{} focused enabled toggle should invert track to WHITE",
                theme.id
            );
            assert!(
                canvas.circles.contains(&theme.focus),
                "{} focused enabled toggle should draw focus thumb on WHITE track",
                theme.id
            );
        }
    }
}
