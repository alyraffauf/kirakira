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
        if (first..end).contains(&index) {
            let target = rows.row(index - first).inset(9.);
            let face = d.slide_focus(Hit::Option(index), target);
            d.focus_row(face);
        }
        for i in first..end {
            let row = rows.row(i - first);
            if index != i && i > first && i - 1 != index {
                d.line(row.l + 32., row.t, row.r - 32., row.t, p.hairline, 1.5);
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

        if !self.footer_actions.is_empty() {
            self.footer(d, h);
        }
    }
    fn footer(&self, d: &mut Draw, h: &Home) {
        let r = self.rows.rect;
        let style = ButtonStyle::read(h);
        let mut left = None;
        let mut right = Vec::with_capacity(self.footer_actions.len());
        for &(key, name, hit, label) in self.footer_actions {
            let item = ActionKey::new(Some(key), name, hit, label)
                .state(KeyState::touch(h.focus.pressed == hit));
            if key == Button::Cancel && left.is_none() {
                left = Some(item);
            } else {
                right.push(item);
            }
        }
        let counter =
            (self.len > self.rows.count).then(|| format!("{} / {}", self.list.index + 1, self.len));
        ActionBar::new(left, &right)
            .meta(counter.as_deref())
            .draw(d, r, &style);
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
fn buttons(d: &mut Draw, h: &Home, sheet: Rect, s: &Sheet, screenshots: usize) {
    let style = ButtonStyle::read(h);
    if s.options.is_empty() {
        return;
    }
    let mut left = None;
    let mut right = Vec::with_capacity(s.options.len());
    let mut primary = None;
    for (i, o) in s.options.iter().enumerate() {
        let active = d.controller && i + s.fields() == s.list.index;
        let shortcut = match o.command {
            Command::Back => Some(if active {
                Button::Confirm
            } else {
                Button::Cancel
            }),
            Command::Gallery(_) => Some(if active { Button::Confirm } else { Button::X }),
            Command::Emulator | Command::Options => {
                Some(if active { Button::Confirm } else { Button::Y })
            }
            _ => Some(Button::Confirm),
        };
        let label = if matches!(o.command, Command::Gallery(_)) {
            format!("Screenshots, {screenshots} available")
        } else {
            o.name.clone()
        };
        let state = KeyState {
            pressed: h.focus.pressed == Hit::Action(i),
            selected: active,
            tone: KeyTone::Neutral,
        };
        let mut item = ActionKey::new(shortcut, &o.name, Hit::Action(i), &label)
            .key_id(&label)
            .state(state)
            .preview();
        if matches!(o.command, Command::Gallery(_)) && screenshots > 0 {
            item = item.badge(screenshots);
        }
        if o.command == Command::Back && left.is_none() {
            left = Some(item);
        } else if matches!(
            o.command,
            Command::Route(Route::Launch(_)) | Command::Submit
        ) && primary.is_none()
        {
            primary = Some(item);
        } else {
            right.push(item);
        }
    }
    if let Some(item) = primary {
        right.push(item);
    }
    ActionBar::new(left, &right).draw(d, sheet, &style);
}
