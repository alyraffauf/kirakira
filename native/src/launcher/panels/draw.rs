//! Modal geometry is shared between Android hit testing and accessibility.
//! Keep the underlying screen drawn, but never expose it under a dialog.
use crate::launcher::{
    home::Home,
    panels::{
        quick::Controls,
        search::{KEYS, KeyCap, Search, SearchSection},
        *,
    },
};
use crate::ui::*;
mod details;
mod list;
mod preferences;
mod prompt;
mod quick;
mod search;
#[cfg(test)]
mod tests;
mod viewer;

impl Sheets {
    fn prepare(&mut self, h: &Home, panel: Panel) {
        let Some(s) = self.current_mut() else {
            return;
        };
        match &mut s.body {
            Body::List | Body::Activity | Body::Sessions => s.focus(panel, s.list.index),
            Body::Quick(q) => q.sync(h),
            Body::Search(f) => f.sync(h, panel),
            _ => {}
        }
    }
    pub fn draw(&mut self, h: &Home, d: &mut Draw, slot: usize) {
        if !self.open() {
            return;
        }
        d.tree = Tree::default();
        if slot != self.slot(h) {
            return;
        }

        self.prepare(h, d.panel);
        let Some(s) = self.current_mut() else {
            return;
        };
        d.fill(d.panel.screen(), 0x94030712);
        match &s.body {
            Body::List | Body::Activity | Body::Sessions => list::show(d, s, h),
            Body::Quick(q) => quick::controls(d, h, q),
            Body::Search(f) => search::search_sheet(d, h, f),
            Body::Viewer(v) => viewer::viewer(d, h, &s.title, v),
            Body::Details { .. } => details::show(d, h, s),
            Body::Article { .. } => prompt::article(d, h, s),
            Body::Message | Body::Form(..) => prompt::show(d, h, s),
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
type FooterAction<'a> = (Button, &'a str, Hit, &'a str);
fn standard_actions<'a>(back: &'a str, action: &'a str, spoken: &'a str) -> [FooterAction<'a>; 2] {
    [
        (Button::Cancel, "Back", Hit::Shade, back),
        (Button::Confirm, action, Hit::Hint(1), spoken),
    ]
}
struct ChoiceList<'a> {
    title: &'a str,
    rows: Rows,
    len: usize,
    list: ListCursor,

    trailing_inset: f32,
    show_counter: bool,
    footer_actions: &'a [FooterAction<'a>],
}
impl ChoiceList<'_> {
    fn draw(&self, d: &mut Draw, h: &Home, mut paint: impl FnMut(&mut Draw, usize, Rect, usize)) {
        let rows = &self.rows;
        let area = rows.area;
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
            r: row.r - self.trailing_inset,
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

        self.footer(d, h);
    }
    fn footer(&self, d: &mut Draw, h: &Home) {
        let r = self.rows.rect;
        let count = self.footer_actions.len() as f32;
        let style = ButtonStyle::read(h);
        d.sheet_shelf(r, 130.);
        let y = r.b - 65.;

        let width = if self.show_counter {
            (r.w() * 0.292).clamp(260., 330.)
        } else {
            (r.w() - 48.) / count
        };
        for (i, &(key, name, hit, label)) in self.footer_actions.iter().enumerate() {
            let zone = Rect::centered(r.r - 24. - width * (count - 0.5 - i as f32), y, width, 116.);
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

        let len = self.len;
        if self.show_counter && len > self.rows.count {
            d.fit(
                &format!("{} / {len}", self.list.index + 1),
                (r.l + 51., y + 12.),
                TextStyle::bold(35., d.p.muted, Align::Left),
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
