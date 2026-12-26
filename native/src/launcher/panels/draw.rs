//! Modal geometry is shared between Android hit testing and accessibility.
//! Keep the underlying screen drawn, but never expose it under a dialog.
use crate::launcher::{
    home::Home,
    panels::{
        quick::{self, Controls},
        search::{KEYS, Search},
        *,
    },
};
use crate::ui::*;
mod details;
mod preferences;
impl Sheets {
    pub fn draw(&mut self, h: &Home, d: &mut Draw, slot: usize) {
        let target = self.slot(h);
        let Some(s) = self.current_mut() else {
            return;
        };
        d.tree = Tree::default();
        if slot != target {
            return;
        }
        d.fill(d.panel.screen(), 0x94030712);
        match &mut s.body {
            Body::List | Body::Activity | Body::Sessions => {
                // The active display can change while a child sheet is open.
                s.focus(d.panel, s.list.index);
                list(d, s, h);
            }
            Body::Quick(q) => {
                q.sync(h);
                controls(d, h, q);
            }
            Body::Search(f) => {
                // The result pane can shrink while the keyboard stays open.
                f.sync(h, d.panel);
                search_sheet(d, h, f);
            }
            Body::Viewer(v) => viewer(d, h, &s.title, v),
            Body::Details { .. } => details::show(d, h, s),
            Body::Article { .. } => article(d, h, s),
            Body::Message | Body::Form(..) => prompt(d, h, s),
        }
    }
}
fn heading(d: &mut Draw, r: Rect, title: &str) {
    let text = Rect::new(r.l + 42., r.t + 15., r.r - 42., r.t + 98.);
    let title_ink = d.ellipsis(title, text.w(), 47., Weight::Heavy);
    d.label(
        &title_ink,
        (text.l, text.y() + 16.),
        TextStyle::new(47., d.p.ink, Weight::Heavy, Align::Left),
    );
    d.node(Node::new(Hit::None, text, title).kind(NodeKind::Text));
}
fn option(d: &mut Draw, r: Rect, o: &Choice, h: &Home, selected: bool) {
    let p = d.p;
    let y = r.y();
    let art = o.artwork.as_deref().and_then(|key| h.b.entry(key));
    let x = r.l + if art.is_some() { 66. } else { 54. };
    if let Some(entry) = art {
        d.face(entry, Rect::square(x, y, (r.h() - 18.).min(90.)));
    } else if !o.icon.is_empty() {
        d.glyph(
            o.icon,
            x,
            y,
            47.,
            d.foreground(
                selected,
                if o.muted {
                    p.muted
                } else {
                    widgets::tone(p, o.icon)
                },
            ),
        );
    }
    let start = if art.is_some() {
        x + 65.
    } else if o.icon.is_empty() {
        r.l + 32.
    } else {
        x + 50.
    };
    let width = r.r - start - if o.active { 96. } else { 30. };
    let desc = !o.detail.is_empty();
    d.fit(
        &o.name,
        (start, y + if desc { -3. } else { 13. }),
        TextStyle::bold(
            if desc { 36. } else { 39. },
            d.foreground(selected, if o.muted { p.muted } else { p.ink }),
            Align::Left,
        ),
        width,
    );
    if desc {
        d.fit(
            &o.detail,
            (start, y + 32.),
            TextStyle::bold(27., d.foreground(selected, p.muted), Align::Left),
            width,
        );
    }
    if o.active {
        d.radio(r.r - 53., y, true, selected);
    }
}
fn list(d: &mut Draw, s: &Sheet, h: &Home) {
    let p = d.p;
    let rows = s.rows(d.panel);
    let r = rows.rect;
    d.sheet(r);
    let len = s.options.len();
    let area = rows.area;
    let sessions = matches!(s.body, Body::Sessions);
    if sessions {
        d.session_count(r.r - 70., r.t + 56., 35., len);
    }
    heading(d, r, &s.title);
    if matches!(s.body, Body::Activity) {
        let stats = Rect::new(area.l + 16., r.t + 94., area.r - 24., r.t + 146.);
        d.fit(
            &s.message,
            (stats.l, stats.y() + 10.),
            TextStyle::bold(31., p.muted, Align::Left),
            stats.w(),
        );
        d.node(Node::new(Hit::None, stats, &s.message).kind(NodeKind::Text));
        let section = if s
            .options
            .get(s.list.index)
            .is_some_and(|o| o.icon == "timer-duotone")
        {
            "Most played"
        } else {
            "Recent sessions"
        };
        let label = Rect::new(stats.l, stats.b, stats.r, area.t);
        d.fit(
            section,
            (label.l, label.y() + 11.),
            TextStyle::bold(33., p.accent, Align::Left),
            label.w(),
        );
        d.node(Node::new(Hit::None, label, section).kind(NodeKind::Text));
    }
    let action = if sessions { "Resume" } else { "Select" };
    ChoiceList {
        title: &s.title,
        rows,
        len,
        list: s.list,
        sessions,
        back: "Back",
        action,
        spoken: action,
    }
    .draw(d, h, |d, i, mut row, parent| {
        let item = &s.options[i];
        let selected = i == s.list.index;
        if sessions {
            let close = Rect::new(row.r - 92., row.t, row.r, row.b).intersection(area);
            row.r -= 95.;
            if close.h() > 20. {
                let (hit, icon, action) = if h.info.access == crate::launcher::pages::Access::Ready
                {
                    (Hit::CloseSession(i), "x-bold", "Close")
                } else {
                    (
                        Hit::SessionOptions(i),
                        "dots-three-bold",
                        "Session options for",
                    )
                };
                d.circle(close.x(), row.y(), 30., d.p.hairline);
                d.glyph(icon, close.x(), row.y(), 30., d.p.muted);
                d.node(
                    Node::new(hit, close, format!("{action} {}", item.name))
                        .key(item.artwork.as_deref().unwrap_or_default())
                        .parent(parent),
                );
            }
        }
        option(d, row, item, h, d.row_highlighted(row, selected));
        let name = if item.detail.is_empty() {
            item.name.clone()
        } else {
            format!("{}, {}", item.name, item.detail)
        };
        let mut n = Node::new(Hit::Option(i), row.intersection(area), &name)
            .kind(NodeKind::Option {
                active: item.active,
            })
            .key(format!("{}|{}|{}", s.key, s.title, name))
            .selected(selected)
            .parent(parent)
            .preview();
        if matches!(s.body, Body::Sessions) {
            n = n.hold("Session options");
        }
        d.node(n);
    });
}

struct ChoiceList<'a> {
    title: &'a str,
    rows: Rows,
    len: usize,
    list: ListCursor,
    sessions: bool,
    back: &'a str,
    action: &'a str,
    spoken: &'a str,
}
impl ChoiceList<'_> {
    fn draw(&self, d: &mut Draw, h: &Home, mut paint: impl FnMut(&mut Draw, usize, Rect, usize)) {
        let rows = &self.rows;
        let r = rows.rect;
        let area = rows.area;
        let sessions = self.sessions;
        let len = self.len;
        let p = d.p;
        let ListCursor { first, index } = self.list;
        let end = (first + rows.count).min(len);
        let node = Node::new(Hit::List, area, self.title)
            .kind(NodeKind::List)
            .key(self.title);
        let parent = d.node(if len > rows.count {
            node.scroll(first > 0, end < len)
        } else {
            node
        });
        d.save();
        d.clip(area, 0.);
        let inner = |row: Rect| Rect {
            r: row.r - if sessions { 95. } else { 0. },
            ..row
        };
        if (first..end).contains(&index) {
            let target = inner(rows.row(index - first)).inset(9.);
            let face = d.slide_focus(Hit::Option(index), target);
            d.focus_row(face);
        }
        for i in first..end {
            let row = rows.row(i - first);
            let inner = inner(row);
            if index != i && i > first && i - 1 != index {
                d.line(
                    inner.l + 32.,
                    inner.t,
                    inner.r - 32.,
                    inner.t,
                    p.hairline,
                    1.5,
                );
            }
            paint(d, i, row, parent);
        }
        d.restore();
        if len > rows.count {
            widgets::scrollbar(
                d,
                Rect::new(area.r - 5., area.t + 7., area.r + 2., area.b - 7.),
                first as f32 / (len - rows.count) as f32,
                rows.count as f32 / len as f32,
            );
        }
        let style = ButtonStyle::read(h);
        d.sheet_shelf(r, 130.);
        let y = r.b - 65.;
        let actions = [
            (Button::Cancel, "Back", Hit::Shade, self.back),
            (Button::Y, "Options", Hit::Hint(2), "Session options"),
            (Button::Confirm, self.action, Hit::Hint(1), self.spoken),
        ];
        let width = if sessions {
            (r.w() - 48.) / 3.
        } else {
            (r.w() * 0.292).clamp(260., 330.)
        };
        for (i, (key, name, hit, label)) in actions
            .into_iter()
            .filter(|(key, ..)| sessions || *key != Button::Y)
            .enumerate()
        {
            let zone = Rect::centered(
                r.r - 24. - width * (1.5 + f32::from(sessions) - i as f32),
                y,
                width,
                116.,
            );
            let button = Rect::centered(zone.x(), y, width - 22., 85.);
            style.key(
                d,
                key,
                name,
                button,
                KeyState::touch(h.focus.pressed == hit),
            );
            d.node(Node::new(hit, zone, label));
        }
        if !sessions && len > rows.count {
            d.fit(
                &format!("{} / {len}", index + 1),
                (r.l + 51., y + 12.),
                TextStyle::bold(35., p.muted, Align::Left),
                r.w() - 610.,
            );
        }
    }
}
fn field(d: &mut Draw, r: Rect, f: &Field, i: usize, active: bool) {
    let p = d.p;
    d.round(r, 23., p.canvas);
    d.edge(r, 23., p.hairline, 3.);
    if active || d.editing == Some(i) {
        d.focus(r, 23.);
    }
    // Android's EditText supplies both the text and the only focusable node.
    if d.editing == Some(i) {
        d.tree.editor = Some(r);
        return;
    }
    let value = if f.value.is_empty() {
        f.placeholder().into()
    } else if f.secret {
        "•".repeat(f.value.chars().count().min(30))
    } else {
        f.value.clone()
    };
    d.fit(
        &value,
        (r.l + Field::PADDING, r.y() + 12.),
        TextStyle::bold(
            Field::SIZE,
            d.foreground(active, if f.value.is_empty() { p.muted } else { p.ink }),
            Align::Left,
        ),
        r.w() - 2. * Field::PADDING,
    );
    let label = if f.value.is_empty() || f.secret {
        f.name.into()
    } else {
        format!("{}, {}", f.name, value)
    };
    d.node(
        Node::new(Hit::Field(i), r, label)
            .kind(NodeKind::Input)
            .key(f.name)
            .selected(active),
    );
}
fn buttons(d: &mut Draw, h: &Home, r: Rect, s: &Sheet, screenshots: usize) {
    let buttons = ButtonStyle::read(h);
    let n = s.options.len();
    if n == 0 {
        return;
    }
    // Reserve a face button even on inactive actions. Focus changes the
    // label treatment, never the touch targets. Keep short rows symmetric.
    let gap = 22.;
    let size = ButtonStyle::key_text_size(r.h());
    let equal = (r.w() - (n - 1) as f32 * gap) / n as f32;
    let inset = buttons.key_inset(d, Button::Confirm, r.h()).min(equal);
    let labels: Vec<_> = s.options.iter().map(|o| d.width(&o.name, size)).collect();
    let total = labels.iter().sum::<f32>().max(1.);
    let room = (equal - inset) * n as f32;
    let weight = if labels.iter().all(|w| *w <= equal - inset) {
        0.
    } else {
        (room / total).min(1.)
    };
    let base = equal - weight * total / n as f32;
    // Back stays on the left, matching lists. The controller wraps in the
    // same order and retains the sheet's safe initial selection.
    let start = s
        .options
        .iter()
        .position(|o| o.command == Command::Back)
        .unwrap_or(0);
    let mut left = r.l;
    for i in (start..n).chain(0..start) {
        let o = &s.options[i];
        let active = d.controller && i + s.fields() == s.list.index;
        let key = Rect::new(left, r.t, left + base + weight * labels[i], r.b);
        left = key.r + gap;
        let shortcut = match o.command {
            _ if active => Some(Button::Confirm),
            Command::Back => Some(Button::Cancel),
            Command::Emulator | Command::Options => Some(Button::Y),
            _ => None,
        };
        let state = KeyState {
            pressed: h.focus.pressed == Hit::Action(i),
            selected: active,
        };
        if let Some(button) = shortcut {
            buttons.key(d, button, &o.name, key, state);
        } else {
            d.pearl_key(key, &o.name, size, state);
        }
        let label = if matches!(o.command, Command::Gallery(_)) {
            format!("Screenshots, {screenshots} available")
        } else {
            o.name.clone()
        };
        d.node(
            Node::new(Hit::Action(i), key, &label)
                .key(&label)
                .selected(active)
                .preview(),
        );
    }
}
fn article(d: &mut Draw, h: &Home, s: &mut Sheet) {
    let Body::Article { width, lines } = &mut s.body else {
        return;
    };
    let p = d.panel;
    let r = Rect::centered(
        p.w / 2.,
        p.h / 2.,
        p.pick(1380f32, 1110.).min(p.w - 84.),
        p.h - 136.,
    );
    d.sheet(r);
    heading(d, r, &s.title);
    let area = Rect::new(r.l + 48., r.t + 121., r.r - 52., r.b - 150.);
    if (*width - area.w()).abs() > 0.1 {
        *width = area.w();
        *lines = d.wrap(&s.message, *width - 20., 35., Weight::Normal, 16_384);
    }
    let height = lines.len() as f32 * 47.;
    let end = (height - area.h()).max(0.);
    s.offset = s.offset.clamp(0., end);
    d.save();
    d.clip(area, 0.);
    let start = (s.offset / 47.) as usize;
    let count = (area.h() / 47.).ceil() as usize + 1;
    for (i, line) in lines.iter().enumerate().skip(start).take(count) {
        d.label(
            line,
            (area.l, area.t + 35. + i as f32 * 47. - s.offset),
            TextStyle::new(35., d.p.ink, Weight::Normal, Align::Left),
        );
    }
    d.restore();
    let mut n = Node::new(Hit::Scroll, area, &s.message).kind(NodeKind::Text);
    if end > 0. {
        widgets::scrollbar(
            d,
            Rect::new(area.r + 8., area.t, area.r + 15., area.b),
            s.offset / end,
            area.h() / height,
        );
        n = n.scroll(s.offset > 0., s.offset < end);
    }
    d.node(n);
    let width = (r.w() - 90.).min(s.options.len() as f32 * 410.);
    d.sheet_shelf(r, 145.);
    buttons(d, h, Rect::centered(r.x(), r.b - 73., width, 89.), s, 0);
}
fn prompt(d: &mut Draw, h: &Home, s: &Sheet) {
    let p = d.p;
    let panel = d.panel;
    let w = panel.pick(1100f32, 1040.).min(panel.w - 64.);
    let lines = d.wrap(&s.message, w - 92., 35., Weight::Normal, 10);
    let fields = s.fields();
    let line_h = 47.;
    let header = 122.;
    let total = (header
        + lines.len() as f32 * line_h
        + fields as f32 * 123.
        + if s.error.is_empty() { 0. } else { 59. }
        + 154.)
        .min(panel.h - 70.);
    let r = Rect::centered(panel.w * 0.5, panel.h * 0.5, w, total);
    d.sheet(r);
    heading(d, r, &s.title);
    let mut y = r.t + header;
    if !lines.is_empty() {
        for line in &lines {
            d.label(
                line,
                (r.l + 46., y + 34.),
                TextStyle::new(35., p.ink, Weight::Normal, Align::Left),
            );
            y += line_h;
        }
        d.node(
            Node::new(
                Hit::None,
                Rect::new(r.l + 42., r.t + header, r.r - 42., y),
                &s.message,
            )
            .kind(NodeKind::Text),
        );
    }
    for i in 0..fields {
        let f = s.field(i).unwrap();
        let rect = Rect::new(r.l + 42., y + 8., r.r - 42., y + 106.);
        field(d, rect, f, i, i == s.list.index);
        y += 123.;
    }
    if !s.error.is_empty() {
        let err = Rect::new(r.l + 45., y, r.r - 45., y + 50.);
        d.fit(
            &s.error,
            (err.l, y + 36.),
            TextStyle::bold(32., p.accent_ink, Align::Left),
            err.w(),
        );
        d.node(Node::new(Hit::None, err, &s.error).kind(NodeKind::Text));
    }
    let width = (r.w() - 90.).min(s.options.len() as f32 * 404.);
    d.sheet_shelf(r, 145.);
    buttons(d, h, Rect::centered(r.x(), r.b - 73., width, 89.), s, 0);
}
fn controls(d: &mut Draw, h: &Home, q: &Controls) {
    let p = d.p;
    let hw = &h.hw;
    let height = 490. + q.rows() as f32 * 165.;
    let r = Rect::centered(
        d.panel.w * 0.5,
        d.panel.h * 0.5,
        d.panel.pick(1240., 1150.),
        height,
    );
    d.sheet(r);
    heading(d, Rect { r: r.r - 490., ..r }, "Quick controls");
    let close = Rect::centered(r.r - 151., r.t + 61., 245., 84.);
    let buttons = ButtonStyle::read(h);
    buttons.key(
        d,
        Button::Cancel,
        "Back",
        close,
        KeyState::touch(h.focus.pressed == Hit::Shade),
    );
    d.node(Node::new(Hit::Shade, close, "Back"));
    let mut status = format!("{}   {}", hw.date, hw.time);
    if let Some(percent) = hw.battery.and_then(|b| b.percent()) {
        status.push_str(&format!("   {percent}%"));
    }
    let summary = Rect::new(r.l + 403., r.t + 15., r.r - 318., r.t + 98.);
    let shown = if d.width(&status, 34.) > summary.w() {
        status
            .strip_prefix(&hw.date)
            .unwrap_or(&status)
            .trim_start()
    } else {
        &status
    };
    d.fit(
        shown,
        (summary.r, summary.y() + 12.),
        TextStyle::bold(34., p.muted, Align::Right),
        summary.w(),
    );
    d.node(Node::new(Hit::None, summary, status).kind(NodeKind::Text));
    let linked = (q.companion || h.dual) && h.linked_brightness();
    let scope = if linked {
        "Both screens"
    } else if q.companion {
        "Lower screen"
    } else if h.dual {
        "Main screen"
    } else {
        "Screen"
    };
    for i in 0..2 {
        let audio = i == 0;
        let percent = if audio {
            hw.volume_percent()
        } else {
            hw.brightness
        };
        let color = if audio { p.toolbar[2] } else { p.toolbar[1] };
        let y = r.t + 122. + i as f32 * 166.;
        let card = Rect::new(r.l + 33., y, r.r - 33., y + 147.);
        let selected = q.index == i;
        if selected {
            d.focus_row(card);
        } else {
            d.round(card, 30., p.tile);
            d.edge(card, 30., p.hairline, 2.);
        }
        let name = if audio {
            "Volume"
        } else if h.dual || q.companion {
            scope
        } else {
            "Brightness"
        };
        let value = if audio && hw.muted {
            "Muted".into()
        } else {
            format!("{percent}%")
        };
        let button = Rect::new(card.r - 319., y + 29., card.r - 25., card.b - 29.);
        let x = card.l + 48.;
        d.glyph(
            if audio {
                "speaker-high-duotone"
            } else {
                "sun-duotone"
            },
            x + 7.,
            y + 48.,
            44.,
            d.foreground(selected, color),
        );
        d.fit(
            name,
            (x + 47., y + 61.),
            TextStyle::bold(35., d.foreground(selected, p.ink), Align::Left),
            340.,
        );
        d.fit(
            &value,
            (button.l - 40., y + 61.),
            TextStyle::bold(35., d.foreground(selected, p.muted), Align::Right),
            216.,
        );
        let zone = Rect::new(x, y + 74., button.l - 40., y + 136.);
        let label = if !audio && name == scope {
            format!("{name} brightness, {value}")
        } else {
            format!("{name}, {value}")
        };
        let slider = Node::new(Hit::Slider(i), zone, label).selected(selected);
        let minimum = if audio {
            0
        } else {
            crate::device::Hardware::MIN_BRIGHTNESS
        };
        d.slider(slider, Slider::new(minimum, percent), color, (18., p.tile));
        let dual = h.dual || q.companion;
        let text = if audio {
            if hw.muted { "Unmute" } else { "Mute" }
        } else if !hw.write_settings {
            "Access"
        } else if dual {
            if linked { "Unlink" } else { "Link" }
        } else {
            "Display"
        };
        let state = KeyState::touch(h.focus.pressed == Hit::Action(i));
        if selected {
            buttons.key(d, Button::Confirm, text, button, state);
        } else {
            d.pearl_key(button, text, 37., state);
        }
        let action = if audio {
            text.to_string()
        } else if !hw.write_settings {
            "Brightness access".into()
        } else if !dual {
            "Display settings".into()
        } else {
            format!(
                "{scope}, {} brightness",
                if linked { "unlink" } else { "link" }
            )
        };
        let n = Node::new(Hit::Action(i), button, action);
        d.node(if audio {
            n.toggle(hw.muted)
        } else if dual && hw.write_settings {
            n.toggle(linked)
        } else {
            n
        });
    }
    let col = Controls::COLS;
    let w = (r.w() - 50.) / col as f32;
    for (i, &action) in q.actions.iter().enumerate() {
        let x = r.l + 25. + w * (i % col) as f32;
        let y = r.t + 451. + 165. * (i / col) as f32;
        let (glyph, title, info, on) = quick::tile(action, h);
        let tile = Rect::new(x + 7., y, x + w - 7., y + 150.);
        d.round(tile, 28., if on { p.selection } else { p.tile });
        let selected = q.index == i + 2;
        if selected {
            d.focus_row(tile);
        } else {
            d.edge(tile, 28., p.hairline, 2.);
        }
        d.emblem(
            glyph,
            Rect::square(x + 61., tile.y(), 69.),
            if on {
                p.toolbar[3]
            } else {
                widgets::tone(p, glyph)
            },
        );
        d.fit(
            title,
            (x + 106., tile.y() - 3.),
            TextStyle::bold(33., d.foreground(selected, p.ink), Align::Left),
            w - 128.,
        );
        d.fit(
            &info,
            (x + 106., tile.y() + 36.),
            TextStyle::bold(28., d.foreground(selected, p.muted), Align::Left),
            w - 128.,
        );
        d.node(
            Node::new(Hit::Action(i + 2), tile, format!("{title}, {info}"))
                .key(title)
                .selected(selected)
                .preview(),
        );
    }
}

fn search_sheet(d: &mut Draw, h: &Home, s: &Search) {
    let p = d.p;
    let panel = d.panel;
    let r = Rect::centered(
        panel.w * 0.5,
        panel.h * 0.5,
        panel.pick(1790., 1228.),
        panel.pick(978., 918.),
    );
    d.sheet(r);
    let wide = panel.wide;
    let query = Rect::new(r.l + 36., r.t + 27., r.r - 301., r.t + 111.);
    field(d, query, &s.field, 0, false);
    let n = s.results.len();
    let count = if n == 1 {
        "1 result".into()
    } else {
        format!("{n} results")
    };
    let badge = Rect::new(query.r + 10., query.t, r.r - 32., query.b);
    d.fit(
        &count,
        (badge.x(), badge.y() + 12.),
        TextStyle::bold(34., p.muted, Align::Center),
        badge.w() - 10.,
    );
    d.node(Node::new(Hit::None, badge, count).kind(NodeKind::Text));
    let chips = s.chips(h);
    let row = if wide { 6 } else { 3 };
    let step = if wide { 93. } else { 78. };
    for (i, (name, on)) in chips.iter().enumerate() {
        let w = (r.w() - 54.) / row as f32;
        let left = r.l + 27. + (i % row) as f32 * w;
        let top = r.t + 133. + (i / row) as f32 * step;
        let rect = Rect::new(left + 6., top, left + w - 6., top + step - 12.);
        let selected = d.editing.is_none() && s.section == 0 && s.chip == i;
        let rad = rect.h() / 2.;
        let label = if i == 5 {
            "Achievements"
        } else {
            name.as_str()
        };
        let checked = *on && selected && d.show_focus;
        if selected && d.show_focus {
            d.focus(rect, rad);
        } else if *on {
            d.round(rect, rad, p.accent_ink);
        } else {
            d.round(rect, rad, p.tile);
            d.edge(rect, rad, p.hairline, 2.);
        }
        // Keep the filter state legible when focus replaces its normal fill.
        let inset = if checked { 36. } else { 0. };
        if checked {
            d.glyph("check-fat-duotone", rect.l + 29., rect.y(), 32., WHITE);
        }
        let ink = if *on {
            p.pick(WHITE, 0xff211934)
        } else {
            p.ink
        };
        d.fit(
            label,
            (rect.x() + inset * 0.5, rect.y() + 11.),
            TextStyle::bold(32., d.foreground(selected, ink), Align::Center),
            rect.w() - 22. - inset,
        );
        let label = match i {
            0 => name.replace("System: ", "System filter, "),
            1 => name.replace("Genre: ", "Genre filter, "),
            _ => format!("{name} filter, {}", if *on { "on" } else { "off" }),
        };
        d.node(
            Node::new(Hit::Action(i), rect, label)
                .selected(selected)
                .preview(),
        );
    }
    let mut area = Rect::new(
        r.l + 31.,
        r.t + if wide { 255. } else { 295. },
        r.r - 31.,
        r.b - 133.,
    );
    if s.keyboard && d.editing.is_none() {
        let keyboard = if wide {
            let left = area.l;
            area.l = area.x() + 64.;
            Rect::new(left, area.t + 32., area.l - 50., area.b - 32.)
        } else {
            let top = area.t;
            area.t += 267.;
            Rect::new(area.l, top, area.r, area.t - 10.)
        };
        let w = keyboard.w() / 10.;
        let height = keyboard.h() / 4.;
        for (i, text) in KEYS.iter().enumerate() {
            let x = keyboard.l + w * (i % 10) as f32;
            let y = keyboard.t + height * (i / 10) as f32;
            let key = Rect::new(x + 4., y + 5., x + w - 4., y + height - 5.);
            let selected = s.section == 1 && s.cursor == i;
            let rad = if wide { 21. } else { 15. };
            d.round(key.offset(0., 4.), rad, p.hairline);
            if selected && d.show_focus {
                d.focus(key, rad);
            } else {
                d.round(key, rad, p.tile);
                d.edge(key, rad, p.hairline, 1.6);
            }
            let size = if text.chars().count() > 1 {
                25.
            } else {
                if wide { 38. } else { 33. }
            };
            d.fit(
                text,
                (key.x(), key.y() + size * 0.34),
                TextStyle::bold(size, d.foreground(selected, p.ink), Align::Center),
                key.w() - 9.,
            );
            let name = match i {
                29 => "Hyphen",
                38 => "Backspace",
                39 => "Period",
                _ => *text,
            };
            d.node(
                Node::new(Hit::Keyboard(i), key, name)
                    .selected(selected)
                    .preview(),
            );
        }
    }
    let rows = if d.editing.is_some() {
        6
    } else {
        s.visible(panel)
    };
    let hrow = area.h() / rows as f32;
    let start = s.list.first.min(n.saturating_sub(rows));
    let list = d.node(
        Node::new(Hit::List, area, "Search results")
            .kind(NodeKind::List)
            .scroll(start > 0, start + rows < n),
    );
    if n == 0 {
        let message = if s.filter.achievements && !h.b.any_achievements() {
            "No matched RetroAchievements sets yet. Sync in Settings → Achievements."
        } else if s.filter.active() {
            "No matching titles"
        } else {
            "Type or pick a filter to search your library"
        };
        let lines = d.wrap(message, area.w() - 64., 32., Weight::Bold, 3);
        for (i, line) in lines.iter().enumerate() {
            d.fit(
                line,
                (
                    area.x(),
                    area.y() + 12. + (i as f32 - (lines.len() - 1) as f32 * 0.5) * 44.,
                ),
                TextStyle::bold(32., p.muted, Align::Center),
                area.w() - 63.,
            );
        }
        d.node(
            Node::new(Hit::None, area, message)
                .kind(NodeKind::Text)
                .parent(list),
        );
    }
    for i in start..(start + rows).min(n) {
        let Some(item) = h.b.entry(&s.results[i]) else {
            continue;
        };
        let y = area.t + (i - start) as f32 * hrow;
        let rect = Rect::new(area.l, y, area.r - 14., y + hrow).inset(2.);
        let selected = d.editing.is_none() && s.section == 2 && s.list.index == i;
        if selected {
            d.focus_row(rect);
        }
        let icon = Rect::square(rect.l + 56., rect.y(), (hrow - 18.).min(77.));
        d.face(item, icon);
        let secondary = if item.folder() {
            "Folder"
        } else if item.app().is_some() {
            "App"
        } else {
            item.platform()
        };
        let width = rect.w() - 146.;
        d.fit(
            &item.title,
            (rect.l + 115., rect.y() - 1.),
            TextStyle::bold(33., d.foreground(selected, p.ink), Align::Left),
            width,
        );
        d.fit(
            secondary,
            (rect.l + 115., rect.y() + 28.),
            TextStyle::bold(25., d.foreground(selected, p.muted), Align::Left),
            width,
        );
        d.node(
            Node::new(Hit::Option(i), rect, format!("{}, {secondary}", item.title))
                .key(&item.key)
                .selected(selected)
                .parent(list)
                .preview(),
        );
    }
    if n > rows {
        widgets::scrollbar(
            d,
            Rect::new(area.r - 7., area.t, area.r, area.b),
            start as f32 / (n - rows) as f32,
            rows as f32 / n as f32,
        );
    }
    let style = ButtonStyle::read(h);
    if d.editing.is_some() {
        return;
    }
    d.sheet_shelf(r, 122.);
    let actions = [
        (Button::X, "Reset", "Reset search", Hit::Hint(0), 0.207),
        (
            Button::Y,
            if s.keyboard { "Hide keys" } else { "Keyboard" },
            if s.keyboard {
                "Hide on-screen keyboard"
            } else {
                "Show on-screen keyboard"
            },
            Hit::Hint(1),
            0.265,
        ),
        (Button::Cancel, "Close", "Close search", Hit::Shade, 0.209),
        (
            Button::Start,
            "View grid",
            "View search results in grid",
            Hit::Hint(2),
            0.319,
        ),
    ];
    let mut x = r.l + 21.;
    for (button, title, spoken, hit, share) in actions {
        let w = (r.w() - 42.) * share;
        let area = Rect::centered(x + w / 2., r.b - 61., w, 116.);
        let rect = Rect::centered(area.x(), area.y(), w - 21., 82.);
        style.key(
            d,
            button,
            title,
            rect,
            KeyState::touch(h.focus.pressed == hit),
        );
        d.node(Node::new(hit, area, spoken));
        x += w;
    }
}
fn viewer(d: &mut Draw, h: &Home, title: &str, v: &Viewer) {
    let n = v.files.len();
    let Some(path) = v.files.get(v.page) else {
        return;
    };
    let panel = d.panel;
    let r = panel.screen();
    d.tree.modal = Some(r);
    d.fill(r, d.p.canvas);
    let label = format!("Screenshot {} of {n}", v.page + 1);
    let caption = crate::library::screenshots::caption(path);
    let title_zone = Rect::new(42., 0., r.r - 480., 106.);
    d.fit(
        &caption,
        (title_zone.l, 69.),
        TextStyle::bold(42., d.p.ink, Align::Left),
        title_zone.w() - 25.,
    );
    d.fit(
        &label,
        (r.r - 42., 68.),
        TextStyle::bold(37., d.p.muted, Align::Right),
        432.,
    );
    d.node(Node::new(Hit::None, Rect::new(0., 0., r.r, 106.), &label).kind(NodeKind::Text));
    let view = Rect::new(r.l, 106., r.r, panel.dock() + panel.radius());
    d.fill(view, BLACK);
    let image = Rect::new(0., view.t, r.r, panel.dock());
    d.save();
    d.clip(image, 0.);
    d.contain(
        &Image::File(path.clone(), 2560),
        image.enlarge(v.zoom).offset(v.x, v.y),
    );
    d.restore();
    d.node(
        Node::new(Hit::Viewer, image, format!("{label} for {title}"))
            .key(path.to_string_lossy())
            .kind(NodeKind::Image),
    );
    d.shelf();
    let buttons = ButtonStyle::read(h);
    let zoom = if v.zoom > 1. { "Fit" } else { "Zoom" };
    let count = if n > 1 { 4. } else { 2. };
    let step = ((panel.w - 54.) / count).min(360.);
    let mut x = r.x() - (count - 1.) * step * 0.5;
    for (hit, key, text, name) in [
        (
            Hit::Shade,
            Button::Cancel,
            "Back",
            "Close screenshot viewer",
        ),
        (Hit::Page(-1), Button::L, "Previous", "Previous screenshot"),
        (Hit::Hint(1), Button::Confirm, zoom, zoom),
        (Hit::Page(1), Button::R, "Next", "Next screenshot"),
    ] {
        if n == 1 && matches!(hit, Hit::Page(_)) {
            continue;
        }
        let zone = Rect::centered(x, (panel.dock() + r.b) * 0.5, step - 20., 88.);
        buttons.key(d, key, text, zone, KeyState::touch(h.focus.pressed == hit));
        d.node(Node::new(hit, zone, name));
        x += step;
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        input::Key,
        launcher::home::Route,
        library::browser::{ALL, SEARCH},
        testing::{home, render},
    };
    fn overlay(h: &Home, s: &mut Sheets) -> Tree {
        let grid = h.grid_slot();
        render(h.panel(), h.palette(), h.now, |d| s.draw(h, d, grid))
    }

    #[test]
    fn a_session_options_press_cannot_turn_into_close_when_access_changes() {
        use crate::{launcher::pages::Access, sessions::now::Session};
        let mut h = home(true);
        let mut sheets = Sheets::default();
        let session = Session {
            key: "game".into(),
            title: "Game".into(),
            ..Default::default()
        };
        sheets.push(&mut h, sessions::list(&[session], 0, 0));
        h.info.access = Access::NotInstalled;
        let mut next = 0;
        let mut before = overlay(&h, &mut sheets);
        before.assign(&Tree::default(), &mut next);
        let options = before
            .nodes
            .iter()
            .find(|n| n.hit == Hit::SessionOptions(0))
            .unwrap();
        h.info.access = Access::Ready;
        assert_eq!(
            sheets.hit(&mut h, options.hit, Gesture::Tap),
            ResultAction::Command(Command::SessionOption(0), String::new())
        );
        let mut after = overlay(&h, &mut sheets);
        after.assign(&before, &mut next);
        assert!(!after.accepts(options.id, &h.b, after.screen));
        let close = after.hit(options.rect.x(), options.rect.y());
        assert_eq!(
            sheets.hit(&mut h, close, Gesture::Tap),
            ResultAction::Command(Command::CloseSession(0), String::new())
        );
    }

    #[test]
    fn session_replacement_rejects_the_previous_close_button_even_before_redraw() {
        use crate::sessions::now::Session;
        let mut h = home(true);
        h.info.access = crate::launcher::pages::Access::Ready;
        let mut sheets = Sheets::default();
        let mut next = 0;
        let mut prior = Tree::default();
        for (key, generation) in [("a", 1), ("b", 2), ("b", 3)] {
            let session = Session {
                key: key.into(),
                title: "Same title".into(),
                generation,
                ..Default::default()
            };
            sheets.replace(&mut h, sessions::list(&[session], 0, 0));
            let screen = screen_id(&h, &sheets, &Default::default());
            let old = prior
                .nodes
                .iter()
                .find(|n| n.hit == Hit::CloseSession(0))
                .map(|n| n.id);
            let mut tree = overlay(&h, &mut sheets);
            tree.screen = screen;
            tree.assign(&prior, &mut next);
            if let Some(id) = old {
                assert!(!prior.accepts(id, &h.b, screen));
                assert!(!tree.accepts(id, &h.b, screen));
            }
            let close = tree
                .nodes
                .iter()
                .find(|n| n.hit == Hit::CloseSession(0))
                .unwrap();
            assert_eq!(close.key, key);
            assert!(tree.accepts(close.id, &h.b, screen));
            prior = tree;
        }
    }

    #[test]
    fn confirm_before_redraw_does_not_run_a_disconnected_display_action() {
        let mut h = home(true);
        h.info.physical = true;
        h.info.access = crate::launcher::pages::Access::Ready;
        let mut sheets = Sheets::default();
        sheets.route(&mut h, Route::Quick);
        let tree = overlay(&h, &mut sheets);
        let swap = tree.nodes.iter().find(|n| n.key == "Swap screens").unwrap();
        sheets.hit(&mut h, swap.hit, Gesture::Preview);
        h.info.physical = false;
        h.attach([crate::testing::screen(640, 480); 2], false);
        assert_eq!(sheets.key(&mut h, Key::Confirm), ResultAction::Changed);
    }

    #[test]
    fn quick_controls_follow_the_action_when_a_display_disconnects() {
        let mut h = home(true);
        h.info.physical = true;
        h.info.access = crate::launcher::pages::Access::Ready;
        let mut sheets = Sheets::default();
        sheets.route(&mut h, Route::Quick);
        let tree = overlay(&h, &mut sheets);
        let screenshot = tree.nodes.iter().find(|n| n.key == "Screenshot").unwrap();
        sheets.hit(&mut h, screenshot.hit, Gesture::Preview);
        h.info.physical = false;
        h.attach([crate::testing::screen(640, 480); 2], false);
        let tree = overlay(&h, &mut sheets);
        assert_eq!(tree.active().unwrap().key, "Screenshot");
        assert_eq!(
            sheets.key(&mut h, Key::Confirm),
            ResultAction::Command(
                Command::Quick(quick::Action::Tile(quick::TileAction::Screenshot)),
                String::new()
            )
        );
    }

    #[test]
    fn sliders_advertise_only_adjustments_they_can_make() {
        let mut h = home(true);
        h.hw.brightness = 2;
        h.hw.volume = 0;
        let mut sheets = Sheets::default();
        sheets.route(&mut h, Route::Quick);
        let t = overlay(&h, &mut sheets);
        for (i, minimum) in [0, 2].into_iter().enumerate() {
            let n = t.nodes.iter().find(|n| n.hit == Hit::Slider(i)).unwrap();
            assert_eq!(n.scroll_actions(), Some((false, true)));
            let value = n.slider().unwrap();
            assert_eq!(value.minimum(), minimum);
            assert_eq!(value.fraction(), 0.);
            for percent in minimum..=100 {
                let level = Slider::new(minimum, percent);
                assert_eq!(level.at(level.fraction()), percent);
            }
        }
    }

    #[test]
    fn quick_sliders_step_without_activating_the_button_in_the_same_row() {
        let mut h = home(true);
        h.hw.brightness = 50;
        h.hw.max_volume = 10;
        h.hw.volume = 5;
        let mut sheets = Sheets::default();
        sheets.route(&mut h, Route::Quick);
        let tree = overlay(&h, &mut sheets);
        for (index, action) in [quick::Action::Mute, quick::Action::Link]
            .into_iter()
            .enumerate()
        {
            let button = tree
                .nodes
                .iter()
                .find(|n| n.hit == Hit::Action(index))
                .unwrap();
            assert_eq!(
                sheets.hit(&mut h, button.hit, Gesture::Tap),
                ResultAction::Command(Command::Quick(action), String::new())
            );
            let hit = Hit::Slider(index);
            let slider = tree.nodes.iter().find(|n| n.hit == hit).unwrap();
            assert_eq!(slider.scroll_actions(), Some((true, true)));
            assert!(!slider.clickable());
            assert!(matches!(
                sheets.hit(&mut h, hit, Gesture::Tap),
                ResultAction::Changed
            ));
            assert!(matches!(
                sheets.hit(&mut h, hit, Gesture::Adjust(1)),
                ResultAction::Command(..)
            ));
        }
    }

    #[test]
    fn history_cannot_move_a_different_focused_entry() {
        let mut h = home(false);
        let apps = h.b.app_keys()[..3].to_vec();
        for app in &apps[..2] {
            h.b.set_pin(&mut h.prefs, crate::library::shelf::TRAY, app, true);
        }
        let mut sheets = Sheets::default();
        for tray in [None, Some(0)] {
            h.b.focus_tray(tray);
            let menu = items::organize(&h, h.b.entry(&apps[2]).unwrap());
            assert!(
                !menu
                    .options
                    .iter()
                    .any(|o| matches!(o.command, Command::Move | Command::MoveTray(_)))
            );
            sheets.push(&mut h, menu);
            let command = Command::Move;
            assert!(matches!(
                items::edit(&mut sheets, &mut h, command, &apps[2]),
                ResultAction::Notice(_)
            ));
            assert!(!h.b.moving());
            assert_eq!(h.b.tray_keys(), &apps[..2]);
        }
    }

    #[test]
    fn cancel_restores_the_item_row_and_saving_retires_stale_options() {
        let mut h = home(true);
        h.tab(ALL);
        let key = h.b.highlighted().unwrap().key.clone();
        let mut s = Sheets::default();
        s.route(&mut h, Route::Organize);
        let row = s
            .current()
            .unwrap()
            .options
            .iter()
            .position(|o| o.command == Command::Mode)
            .unwrap();
        s.current_mut().unwrap().focus(h.panel(), row);
        let parent = overlay(&h, &mut s).active().unwrap().label.clone();
        items::edit(&mut s, &mut h, Command::Mode, &key);
        assert!(!overlay(&h, &mut s).nodes.iter().any(|n| n.label == parent));
        s.key(&mut h, Key::Cancel);
        assert_eq!(overlay(&h, &mut s).active().unwrap().label, parent);
        items::edit(&mut s, &mut h, Command::Mode, &key);
        items::edit(
            &mut s,
            &mut h,
            Command::SetMode(crate::sessions::DualMode::Companion),
            &key,
        );
        assert!(!s.open());
        let entry = h.b.highlighted().unwrap();
        assert_eq!(entry.key, key);
        assert_eq!(
            crate::sessions::mode(&h.prefs, entry),
            crate::sessions::DualMode::Companion
        );
    }

    #[test]
    fn native_search_editor_replaces_the_drawn_input_and_keyboard() {
        let mut h = home(true);
        let mut s = Sheets::default();
        s.route(&mut h, Route::Search);
        let input = |n: &Node| matches!(n.hit, Hit::Field(_) | Hit::Keyboard(_));
        for h in [h, home(false)] {
            let editing = render(h.panel(), h.palette(), h.now, |d| {
                d.editing = Some(0);
                s.draw(&h, d, h.grid_slot());
            });
            assert!(!editing.nodes.iter().any(input));
            assert!(editing.active().is_none());
            let restored = overlay(&h, &mut s);
            let field = restored
                .nodes
                .iter()
                .find(|n| n.hit == Hit::Field(0))
                .unwrap();
            assert_eq!(editing.editor, Some(field.rect));
            assert!(restored.editor.is_none());
            assert_eq!(
                restored.nodes.iter().filter(|n| input(n)).count(),
                1 + KEYS.len()
            );
            assert_eq!(restored.active().unwrap().hit, Hit::Keyboard(10));
        }
    }
    #[test]
    fn rescan_retires_missing_game_details_and_its_options_together() {
        let mut h = home(false);
        h.tab(ALL);
        let mut s = Sheets::default();
        s.route(&mut h, Route::Organize);
        s.route(&mut h, Route::Details);
        let serial = s.serial;
        h.install(crate::testing::example(7, 16, 31), Default::default());
        s.close_missing_items(&h);
        assert_eq!(s.serial, serial);
        assert_eq!(overlay(&h, &mut s).active().unwrap().label, "Play");

        h.install(Default::default(), Default::default());
        s.close_missing_items(&h);
        assert!(!s.open());
        assert_ne!(s.serial, serial);
        assert_eq!(
            crate::testing::tree(&mut h, 0).active().unwrap().hit,
            Hit::Empty
        );
    }
    #[test]
    fn sparse_details_fit_the_game_and_preserve_controller_focus() {
        for dual in [false, true] {
            let mut h = home(dual);
            h.tab(ALL);
            let mut s = Sheets::default();
            let key = h.b.selected().unwrap().key.clone();
            assert!(s.route(&mut h, Route::Details).is_none());
            let tree = overlay(&h, &mut s);
            assert_eq!(tree.active().unwrap().label, "Play");
            let panel = tree.modal.unwrap();
            assert!(panel.h() < h.panel().h * 0.75);
            let content = tree.nodes.iter().find(|n| n.hit == Hit::Scroll).unwrap();
            assert!(content.label.contains("No game metadata found yet."));
            assert!(!content.label.contains(".bin"));
            assert!(content.scroll_actions().is_none());
            assert!(content.rect.b < tree.active().unwrap().rect.t);
            s.key(&mut h, Key::Down);
            assert_eq!(overlay(&h, &mut s).active().unwrap().label, "Play");
            s.key(&mut h, Key::Cancel);
            assert_eq!(h.b.selected().unwrap().key, key);
        }
    }

    #[test]
    fn details_scroll_metadata_above_the_fixed_gallery_action() {
        for dual in [false, true] {
            let mut h = home(dual);
            h.tab(ALL);
            let key = h.b.selected().unwrap().key.clone();
            let e = h.b.entry_mut(&key).unwrap();
            e.merge(
                [
                    ("releasedate".into(), "20260501".into()),
                    ("genre".into(), "Puzzle".into()),
                    ("rating".into(), "0.83".into()),
                    ("players".into(), "1".into()),
                    ("developer".into(), "Studio".into()),
                    ("publisher".into(), "Label".into()),
                    ("desc".into(), "A playable test. ".repeat(130)),
                ]
                .into(),
            );
            e.art.screenshots = (0..30)
                .map(|i| format!("some/game-{i}.png").into())
                .collect();
            h.running.suspended.insert(key);
            let mut s = Sheets::default();
            s.route(&mut h, Route::Details);
            let first = overlay(&h, &mut s);
            let summary = first.nodes.iter().find(|n| n.hit == Hit::Scroll).unwrap();
            for needle in [
                "Suspended",
                "2026",
                "Puzzle",
                "1 player",
                "★ 83%",
                "Developed by Studio",
                "Published by Label",
            ] {
                assert!(summary.label.contains(needle), "{needle}");
            }
            assert_eq!(summary.scroll_actions(), Some((false, true)));
            assert_eq!(first.active().unwrap().label, "Resume");
            let actions = |t: &Tree| {
                t.nodes
                    .iter()
                    .filter(|n| matches!(n.hit, Hit::Action(_)))
                    .map(|n| (n.hit, n.rect))
                    .collect::<Vec<_>>()
            };
            let targets = actions(&first);
            for _ in 0..targets.len() {
                s.key(&mut h, Key::Right);
                assert_eq!(actions(&overlay(&h, &mut s)), targets);
            }
            assert!(!first.nodes.iter().any(|n| matches!(n.hit, Hit::Gallery(_))));
            s.current_mut().unwrap().offset = f32::MAX;
            let last = overlay(&h, &mut s);
            assert_eq!(first.active().unwrap().rect, last.active().unwrap().rect);
            assert!(last.nodes.iter().any(|n| n.hit == Hit::Gallery(0)));
            let Body::Details { strip } = &mut s.current_mut().unwrap().body else {
                unreachable!()
            };
            *strip = f32::MAX;
            let strip = overlay(&h, &mut s);
            assert!(strip.nodes.iter().any(|n|n.hit==Hit::Gallery(24)&&n.label=="Open remaining 6 screenshots"));
            assert!(!strip.nodes.iter().any(|n| n.hit == Hit::Gallery(0)));
            s.key(&mut h, Key::Right);
            assert_eq!(
                overlay(&h, &mut s).active().unwrap().label,
                "Screenshots, 30 available"
            );
        }
    }

    #[test]
    fn selection_stays_on_visible_rows() {
        for dual in [false, true] {
            let mut h = home(dual);
            h.tab(ALL);
            let mut s = Sheets::default();
            let mut menu = items::organize(&h, h.b.highlighted().unwrap());
            for i in 0..10 {
                menu.options
                    .push(Choice::new("", format!("Item {i}"), Command::Back));
            }
            let count = menu.rows(h.panel()).count;
            s.push(&mut h, menu);
            let rows = overlay(&h, &mut s);
            let first = rows.active().unwrap();
            let height = first.rect.h();
            let parent = first.parent.unwrap();
            let children: Vec<_> = rows
                .nodes
                .iter()
                .filter(|n| n.parent == Some(parent))
                .collect();
            assert_eq!(children.len(), count);
            assert!(children.iter().all(|n| (n.rect.h() - height).abs() < 0.001));
            for i in 1..=count {
                s.key(&mut h, Key::Down);
                let tree = overlay(&h, &mut s);
                let active = tree.active().unwrap();
                assert_eq!(active.hit, Hit::Option(i));
                assert!((active.rect.h() - height).abs() < 0.001);
                assert_eq!(s.current().unwrap().list.first, usize::from(i == count));
            }
            let tree = overlay(&h, &mut s);
            assert_eq!(tree.hit(0., 0.), Hit::Shade);
            assert_eq!(tree.hit(first.rect.x(), first.rect.y()), Hit::Option(1));
        }
    }
    #[test]
    fn a_shorter_display_keeps_the_selected_option_visible() {
        use crate::testing::screen;
        let mut h = home(true);
        h.attach([screen(1920, 1080), screen(1280, 800)], true);
        h.tab(ALL);
        let mut sheets = Sheets::default();
        sheets.route(&mut h, Route::Move);
        for _ in 0..6 {
            sheets.key(&mut h, Key::Down);
        }
        assert_eq!(
            overlay(&h, &mut sheets).active().unwrap().hit,
            Hit::Option(6)
        );
        h.attach([screen(1920, 1080), Metrics::default()], false);
        assert_eq!(
            overlay(&h, &mut sheets).active().map(|n| n.hit),
            Some(Hit::Option(6))
        );
    }

    #[test]
    fn sheets_do_not_steal_or_leak_home_focus() {
        for dual in [false, true] {
            let mut h = home(dual);
            let key = h.b.highlighted().unwrap().key.clone();
            let mut s = Sheets::default();
            for route in [Route::Quick, Route::Search, Route::Organize] {
                assert_eq!(s.route(&mut h, route), None);
                let tree = overlay(&h, &mut s);
                assert_eq!(tree.nodes.iter().filter(|n| n.selected).count(), 1);
                if dual {
                    let upper = render(h.panels[0], h.palette(), h.now, |d| {
                        crate::ui::home::library_screen(d, &mut h, 0);
                        s.draw(&h, d, 0);
                    });
                    assert!(upper.nodes.is_empty());
                }
                assert!(s.open());
                s.key(&mut h, Key::Cancel);
                assert!(!s.open());
                assert_eq!(h.b.highlighted().unwrap().key, key);
            }
        }
    }
    #[test]
    fn a_single_row_drag_moves_the_viewport_and_keeps_visible_focus() {
        for n in [3, 12] {
            let mut sheet = Sheet::list(
                "Choose",
                (0..n)
                    .map(|i| Choice::new("", i.to_string(), Command::Back))
                    .collect(),
            );
            sheet.list.index = 2;
            sheet.pan_rows(Hit::Option(2), 5, 1);
            assert_eq!(sheet.list.first, usize::from(n > 5));
            assert_eq!(sheet.list.index, 2);
            sheet.pan_rows(Hit::List, 5, 40);
            assert_eq!(
                (sheet.list.first, sheet.list.index),
                if n > 5 { (7, 7) } else { (0, 2) }
            );
        }
    }

    #[test]
    fn the_search_list_does_not_consume_keyboard_and_filter_drags() {
        let h = home(true);
        let mut sheet = search::sheet(&h);
        for hit in [Hit::Keyboard(3), Hit::Action(1), Hit::Option(0)] {
            sheet.pan_rows(hit, 3, 1);
            let Body::Search(s) = &sheet.body else {
                unreachable!()
            };
            assert_eq!(s.section, 1);
            let first = usize::from(hit == Hit::Option(0));
            assert_eq!((s.list.first, s.list.index), (first, first));
        }
    }

    #[test]
    fn down_on_cancel_keeps_the_secondary_action_selected() {
        let mut h = home(false);
        for count in [1, 2] {
            let mut sheets = Sheets::default();
            sheets.push(
                &mut h,
                Sheet::form(
                    "Location",
                    Form::FolderPath,
                    vec![Field::new("Path", ""); count],
                    "Save",
                ),
            );
            sheets.current_mut().unwrap().list.index = count + 1;
            sheets.key(&mut h, Key::Down);
            assert_eq!(sheets.current().unwrap().list.index, count + 1);
            assert!(matches!(h.cue, Some((Cue::Bump, _))));
        }
    }

    #[test]
    fn search_cycles_one_cursor_between_keys_results_and_filters() {
        for dual in [false, true] {
            let mut h = home(dual);
            let mut sheets = Sheets::default();
            sheets.route(&mut h, Route::Search);
            for target in [Hit::Keyboard(10), Hit::Option(0), Hit::Action(0)] {
                let tree = overlay(&h, &mut sheets);
                assert_eq!(tree.active().unwrap().hit, target);
                sheets.key(&mut h, Key::Next);
            }
        }
    }
    #[test]
    fn search_keeps_focus_on_surviving_apps_and_replaces_missing_ones() {
        let mut h = home(true);
        let mut sheets = Sheets::default();
        sheets.route(&mut h, Route::Search);
        for ch in "app ".chars() {
            sheets.key(&mut h, Key::Character(ch));
        }
        sheets.key(&mut h, Key::Next);
        sheets.key(&mut h, Key::Down);
        let selected = |h: &Home, sheets: &mut Sheets| {
            let tree = overlay(h, sheets);
            tree.active().expect("lost selection").key.clone()
        };
        let first = h.b.app_keys()[0].clone();
        let second = h.b.app_keys()[1].clone();
        assert_eq!(selected(&h, &mut sheets), second);
        for key in [&first, &second] {
            let package = h.b.entry(key).unwrap().app().unwrap().package.clone();
            h.b.replace_apps(&[package].into(), vec![], &mut h.prefs);
            h.refresh_layout();
            let next = selected(&h, &mut sheets);
            if key == &first {
                assert_eq!(next, second);
            } else {
                assert_eq!(next, h.b.app_keys()[0]);
            }
        }
    }

    #[test]
    fn removing_the_last_search_result_keeps_one_visible_focus_target() {
        for keyboard in [false, true] {
            let mut h = home(true);
            let mut sheets = Sheets::default();
            sheets.route(&mut h, Route::Search);
            sheets.key(&mut h, Key::Next);
            assert_eq!(
                overlay(&h, &mut sheets).active().unwrap().hit,
                Hit::Option(0)
            );
            let Body::Search(draft) = &mut sheets.current_mut().unwrap().body else {
                unreachable!()
            };
            draft.keyboard = keyboard;
            draft.field.value = "no matching title in this library".into();
            draft.refresh(&h);
            assert!(draft.results.is_empty());
            // A wheel event over an empty results list must not move focus into it.
            sheets.hit(&mut h, Hit::List, Gesture::Page(1));
            let tree = overlay(&h, &mut sheets);
            assert_eq!(tree.nodes.iter().filter(|n| n.selected).count(), 1);
            assert_eq!(
                tree.active().unwrap().hit,
                if keyboard {
                    Hit::Keyboard(10)
                } else {
                    Hit::Action(0)
                }
            );
        }
    }
    #[test]
    fn the_active_option_stays_checked_as_focus_moves() {
        let mut h = home(true);
        let mut sheets = Sheets::default();
        sheets.push(
            &mut h,
            Sheet::list(
                "Choices",
                vec![
                    Choice::new("", "First", Command::Back).checked(true),
                    Choice::new("", "Second", Command::Back),
                ],
            ),
        );
        sheets.key(&mut h, Key::Down);
        let tree = overlay(&h, &mut sheets);
        assert_eq!(tree.active().unwrap().hit, Hit::Option(1));
        assert_eq!(
            tree.nodes
                .iter()
                .find(|n| n.checked() == Some(true))
                .unwrap()
                .hit,
            Hit::Option(0)
        );
    }
    #[test]
    fn search_draft_and_transfer_to_grid() {
        for dual in [false, true] {
            let mut h = home(dual);
            let mut s = Sheets::default();
            let start = h.b.tab.clone();
            s.route(&mut h, Route::Search);
            for c in "app 20".chars() {
                s.key(&mut h, Key::Character(c));
            }
            assert_eq!(h.b.tab, start);
            assert!(h.b.filter.query.is_empty());
            let tree = overlay(&h, &mut s);
            let row = tree.nodes.iter().find(|n| n.hit == Hit::Option(0)).unwrap();
            assert!(row.label.starts_with("App 20"));
            let ResultAction::Command(Command::Search(a), _) = s.hit(&mut h, row.hit, Gesture::Tap)
            else {
                panic!()
            };
            crate::launcher::panels::search::apply(&mut s, &mut h, a);
            assert_eq!(h.b.tab, SEARCH);
            assert_eq!(h.b.highlighted().unwrap().key, row.key);
            assert_eq!(h.b.filter.query, "app 20");
        }
    }
    #[test]
    fn secret_fields_mask_text_for_drawing_and_accessibility() {
        let mut h = home(true);
        let mut s = Sheets::default();
        let mut password = Field::password("Password");
        password.value = "test-value".into();
        s.push(
            &mut h,
            Sheet::form(
                "Connect",
                Form::Login(Account::ScreenScraper),
                vec![Field::new("Name", "Alice"), password],
                "Connect",
            ),
        );
        assert!(s.secure());
        assert!(!format!("{:?}", overlay(&h, &mut s)).contains("test-value"));
    }
}
