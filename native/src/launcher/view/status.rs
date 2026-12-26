use super::*;
use crate::device::{Access, Hardware};
use crate::launcher::{home::Home, interaction::status::*};
use Point::*;

const NAMES: [&str; 4] = ["Home", "View sessions", "Quick controls", "Settings"];

impl Draw<'_> {
    fn battery(&mut self, x: f32, y: f32, hw: &Hardware, focused: bool) {
        let p = self.p;
        let ink = self.foreground(focused, p.muted);
        let body = Rect::new(x, y - 19., x + 67., y + 19.);
        self.round(body, 13., alpha(p.ink, 19));
        self.edge(body, 13., ink, 3.4);
        self.round(Rect::new(x + 72., y - 7., x + 79., y + 7.), 3., ink);
        let Some(b) = hw.battery else {
            return;
        };
        if let Some(percent) = b.percent() {
            let charge = (percent as f32 * 0.53).max(6.);
            let tint = if b.charging() {
                p.pick(0xff00b36b, 0xff36e89b)
            } else if percent < 15 {
                0xffff5a72
            } else if percent < 30 {
                p.star_gold
            } else {
                p.pick(0xff0fc389, 0xff52dbad)
            };
            self.round(
                Rect::new(x + 7., y - 12., x + 7. + charge, y + 12.),
                7.,
                tint,
            );
            if charge > 14. && !b.charging() {
                self.round(
                    Rect::new(x + 11., y - 9., x + charge + 2., y - 4.),
                    3.,
                    0x88ffffff,
                );
            }
        }
        if b.charging() {
            self.local(x + 33.5, y, 1.);
            let bolt = [
                Move(5., -14.),
                Line(-9., 1.),
                Line(-1., 1.),
                Line(-5., 14.),
                Line(9., -2.),
                Line(1., -2.),
                Close,
            ];
            self.path(&bolt, Ink::Stroke(0xff0d2838, 5.));
            self.path(&bolt, Ink::Solid(WHITE));
            self.restore();
        }
    }
    fn network(&mut self, x: f32, y: f32, hw: &Hardware, focused: bool) {
        let n = hw.network;
        let p = self.p;
        let color = match n.access {
            Access::Offline => p.muted,
            Access::Online => p.accent,
            _ => p.star_gold,
        };
        let color = self.foreground(focused, color);
        if let Some(level) = n.signal {
            let bars = level as u8;
            if bars < 3 {
                self.glyph(
                    "wifi-high-bold",
                    x,
                    y,
                    52.,
                    alpha(self.foreground(focused, p.ink), 55),
                );
                self.save();
                let r = 5. + bars as f32 * 10.;
                self.clip(Rect::square(x, y + 15.5, r * 2.), r);
            }
            self.glyph("wifi-high-bold", x, y, 52., color);
            if bars < 3 {
                self.restore();
            }
        } else {
            self.glyph(
                if n.access == Access::Offline {
                    "link-break-bold"
                } else {
                    "link-bold"
                },
                x,
                y,
                52.,
                color,
            );
        }
    }
    // The clock is the flexible part of the readout. The signal and battery
    // always retain their aspect ratios, even with a long localized time.
    fn indicators(&mut self, hw: &Hardware, focused: bool, signal: f32, time: Rect, battery: f32) {
        let y = time.y();
        self.network(signal, y, hw, focused);
        self.fit(
            &hw.time,
            (time.x(), y + time.h() * 0.335),
            TextStyle::bold(
                time.h(),
                self.foreground(focused, self.p.ink),
                Align::Center,
            ),
            time.w(),
        );
        self.battery(battery, y, hw, focused);
    }
    pub(super) fn status_icons(&mut self, r: Rect, hw: &Hardware, focused: bool) {
        let battery = r.r - 83.;
        self.divider(r.l, r.y(), 34.);
        self.divider(battery - 28.5, r.y(), 34.);
        let time = Rect::centered(
            (r.l + 52. + battery) * 0.5,
            r.y(),
            battery - r.l - 138.,
            43.,
        );
        self.indicators(hw, focused, r.l + 54., time, battery);
    }
    pub(super) fn session_light(&mut self, x: f32, y: f32, radius: f32) {
        let p = self.p;
        self.circle(x, y, radius, p.pick(0xff058657, 0xff36d699));
        self.circle(
            x,
            y - radius * 0.10,
            radius * 0.78,
            p.pick(0xff14ba7a, 0xff5cecb0),
        );
        self.circle(
            x - radius * 0.22,
            y - radius * 0.40,
            radius * 0.25,
            0x99ffffff,
        );
    }
    pub fn session_count(&mut self, x: f32, y: f32, size: f32, count: usize) {
        let p = self.p;
        self.circle(x, y, size * 0.77, p.pick(0xff087c56, 0xff62e4af));
        self.center(
            &count.to_string(),
            x,
            y + size * 0.31,
            size * 0.94,
            p.pick(WHITE, 0xff103a2d),
        );
    }
    pub(super) fn quick_status(&mut self, hit: Hit, r: Rect, hw: &Hardware, focused: bool) {
        if focused {
            self.focus(r.inset(6.), 30.);
        }
        self.status_icons(r, hw, focused);
        self.node(Node::new(hit, r, hw.quick_label()).selected(focused));
    }

    /// Preview pages show the same readout but leave all input on the other screen.
    pub fn upper_status(&mut self, home: &Home, preview: Option<&str>, over_photo: bool) {
        let p = self.panel;
        let h = p.header_height();
        let y = h * 0.5;
        let edge = p.pick(92., 68.);
        let left = Rect::square(edge, y, h);
        let gear = Rect::square(p.w - edge, y, h);
        let scale = p.pick(1.04, 0.92);
        let signal = 50.;
        let battery = 79.;
        let gap = p.pick(26., 18.);
        let end = if preview.is_some() {
            gear.r - 12.
        } else {
            gear.x() - p.pick(106., 88.)
        };
        // Keep the whole readout on the dotted side when the displays swap.
        let fixed = signal + battery + 2. * gap;
        let available = (end - p.artwork_width() - 8.) / scale - fixed;
        let width = self.width(&home.hw.time, 40.).min(available.max(120.));
        let span = fixed + width;
        let quick = Rect::new(end - span * scale - 24., 0., end + 24., h);
        let focus = home.focus.status.filter(|_| preview.is_none());
        let interactive = preview.is_none() && self.show_focus;
        let score = home
            .progress
            .strip_suffix(" earned")
            .unwrap_or(&home.progress);
        let progress =
            (interactive && !score.is_empty()).then(|| self.width(score, 36.).min(210.) + 98.);
        let size = p.pick(40., 35.);
        let playing = (interactive && !home.running.suspended.is_empty()).then(|| {
            // Reserve the trophy and clock before fitting the session title.
            let end = (quick.l - 16. - progress.map_or(0., |w| w + 16.)).min(p.w * 0.5);
            let width = (self.width(&home.running.title, size) + 108.).min(end - left.r);
            Rect::new(left.r, 0., left.r + width, h)
        });
        if over_photo && playing.is_none() {
            let radius = preview.map_or(185., |title| self.width(title, 40.) + 90.);
            self.paint(
                Shape::Box(Rect::new(0., 0., 56. + radius, 22. + radius), 0.),
                Ink::Radial(56., 22., radius, &[0x88090510, 0x44090510, 0x00090510]),
            );
        }
        if let Some(title) = preview {
            self.fit(
                title,
                (left.l + 20., y + 14.),
                TextStyle::bold(
                    40.,
                    if over_photo { WHITE } else { self.p.ink },
                    Align::Left,
                ),
                quick.l - left.l - 72.,
            );
        } else if self.show_focus {
            let pressed = home.focus.pressed;
            let action =
                |i, r, label| Node::new(Hit::Status(i), r, label).selected(focus == Some(i));
            let ink = self.header_action(action(HOME, left, "Home".into()).extra("Menu"), pressed);
            self.glyph(
                "house-simple",
                left.x(),
                y,
                p.pick(68., 61.),
                if over_photo { WHITE } else { ink },
            );
            if let Some(r) = playing {
                let label = format!("Now playing, {}", home.running.title);
                let ink = self.header_action(action(PLAYING, r, label), pressed);
                self.session_light(r.l + 43., y, p.pick(12., 10.));
                self.fit(
                    &home.running.title,
                    (r.l + 72., y + size * 0.34),
                    TextStyle::bold(
                        size,
                        if over_photo && pressed != Hit::Status(PLAYING) {
                            WHITE
                        } else {
                            ink
                        },
                        Align::Left,
                    ),
                    r.w() - 108.,
                );
            }
            if let Some(width) = progress {
                let x = playing.unwrap_or(left).r + 16.;
                let face = self.key_base(Rect::new(x, y - 33., x + width, y + 37.), false);
                self.glyph("trophy-fill", x + 37., face.y(), 42., self.p.star_gold);
                self.fit(
                    score,
                    (x + 70., face.y() + 12.),
                    TextStyle::bold(36., self.p.ink, Align::Left),
                    width - 98.,
                );
                self.node(
                    Node::new(Hit::None, face, home.progress.replace(" / ", " of "))
                        .kind(NodeKind::Text),
                );
            }
            self.header_action(action(QUICK, quick, home.hw.quick_label()), pressed);
            let ink = self.header_action(action(SETTINGS, gear, "Open settings".into()), pressed);
            self.glyph("gear-six-fill", gear.x(), y, p.pick(61., 55.), ink);
            if self.show_focus
                && let Some(name) = focus.and_then(|i| NAMES.get(i))
                && let Some(n) = self.tree.active()
            {
                let center = (n.center_x(), h + p.caption_radius() + 6.);
                self.bubble(name, None, center, p.below_header(), false);
            }
        }
        self.local(end, y, scale);
        let clock = Rect::centered(-battery - gap - width * 0.5, 0., width + 2., 40.);
        self.indicators(
            &home.hw,
            focus == Some(QUICK),
            -span + signal * 0.5,
            clock,
            -battery,
        );
        self.restore();
    }

    pub fn volume_hud(&mut self, hw: &Hardware) {
        let r = Rect::centered(self.panel.w / 2., self.panel.pick(186., 174.), 510., 99.);
        self.key_base(r, false);
        let accent = if hw.muted {
            self.p.muted
        } else {
            self.p.toolbar[2]
        };
        self.glyph("speaker-high-duotone", r.l + 54., r.y(), 54., accent);
        let track = Rect::new(r.l + 98., r.y() - 8., r.r - 152., r.y() + 8.);
        self.round(track, 8., self.p.hairline);
        let percent = hw.volume_percent().clamp(0, 100);
        if !hw.muted && percent > 0 {
            let fill = Rect::new(
                track.l,
                track.t,
                track.l + (percent as f32 * track.w() / 100.).max(16.),
                track.b,
            );
            self.round(fill.inset(-4.), 12., self.p.accent_glow);
            self.round(fill, 8., self.p.accent);
        }
        let label = if hw.muted {
            "Muted".into()
        } else {
            format!("{percent}%")
        };
        self.fit(
            &label,
            (r.r - 29., r.y() + 12.),
            TextStyle::bold(34., self.p.ink, Align::Right),
            115.,
        );
    }
}
