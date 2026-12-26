//! Preferences are choices over the current Home directory. They use
//! the same list, focus, paging and command row as item and session menus.
use super::*;
use crate::launcher::pages::{self, Action, Page, Pages};
use crate::library::browser::Order;

struct RowSlot<'a> {
    home: &'a Home,
    page: Page,
    index: usize,
    bounds: Rect,
    area: Rect,
    parent: usize,
}

impl Pages {
    pub(crate) fn choices(&self, h: &Home, d: &mut Draw, page: Page) {
        d.tree = Tree::default();
        d.fill(d.panel.screen(), 0x94030712);
        if page == Page::Controls {
            self.guide(h, d);
            return;
        }
        let rows = self.rows(h);
        let r = rows.rect;
        let area = rows.area;
        d.sheet(r);
        if page == Page::Library {
            let split = r.l + 0.4 * r.w();
            heading(d, Rect { r: split, ..r }, page.title());
            let summary = h.library_summary();
            let zone = Rect::new(split, r.t + 15., r.r - 42., r.t + 98.);
            d.fit(
                &summary,
                zone.r,
                zone.y() + 11.,
                32.,
                zone.w(),
                d.p.muted,
                Align::Right,
            );
            d.node(Node::new(Hit::None, zone, summary).role(Role::Text));
        } else {
            heading(d, r, page.title());
        }
        let caption = self.caption(h);
        if !caption.is_empty() {
            let zone = Rect::new(area.l + 17., r.t + 101., area.r - 18., area.t - 6.);
            d.fit(
                &caption,
                zone.l,
                zone.y() + 11.,
                32.,
                zone.w(),
                d.p.muted,
                Align::Left,
            );
            d.node(Node::new(Hit::None, zone, caption).role(Role::Text));
        }
        let (action, spoken) = self
            .item()
            .map_or(("Done", "Done".into()), |item| (item.verb, item.prompt()));
        let buttons = ButtonStyle::read(h);
        let spoken = format!("{}, {spoken}", buttons.name(Button::Confirm));
        let back = format!("Back to {}", self.parent(h));
        ChoiceList {
            title: page.title(),
            rows,
            len: self.items.len(),
            list: ListCursor {
                first: self.first(),
                index: self.index(),
            },
            sessions: false,
            action,
            spoken: &spoken,
            back: &back,
        }
        .draw(d, h, |d, i, bounds, parent| {
            self.row(
                d,
                RowSlot {
                    home: h,
                    page,
                    index: i,
                    bounds,
                    area,
                    parent,
                },
            )
        });
    }
    fn row(&self, d: &mut Draw, slot: RowSlot) {
        let RowSlot {
            home: h,
            page,
            index: i,
            bounds,
            area,
            parent,
        } = slot;
        let item = &self.items[i];
        let r = bounds.inset(9.);
        let (left, right, y) = (r.l + 32., r.r - 32., r.y());
        let p = d.p;
        let selected = i == self.index();
        let highlighted = d.row_highlighted(bounds, selected);
        let tint = match &item.action {
            Action::Show(key) => h.b.entry(key).map_or(p.blue, tiles::tint),
            Action::Section(Page::Scraper) => p.toolbar[5],
            _ => widgets::tone(p, item.icon),
        };
        d.glyph(
            item.icon,
            left + 16.,
            y,
            50.,
            d.foreground(highlighted, tint),
        );
        let target = bounds.intersection(area);
        let mut n = Node::new(Hit::Settings(i), target, item.spoken())
            .selected(selected)
            .parent(parent)
            .key(format!("{}:{}", page.title(), item.name))
            .preview();
        if let Some(value) = item.checked {
            n = n.toggle(value);
        }
        if page.palette() {
            n = n.radio(item.theme.is_some_and(|ix| {
                THEMES[ix].id == Palette::saved(&h.prefs, page == Page::Dark).id
            }));
        }
        let id = d.node(n);
        let mut stop = right;
        if matches!(item.action, Action::Mode | Action::Density) {
            let names = if item.action == Action::Mode {
                pages::MODE_NAMES
            } else {
                Density::ALL.map(Density::label)
            };
            let value = if item.action == Action::Mode {
                pages::mode(h)
            } else {
                h.density as usize
            };
            let w = (r.w() * 0.52).min(576.);
            let field = Rect::centered(right - w / 2., y, w, 88.);
            d.round(field, 44., p.button_secondary);
            for (j, name) in names.iter().enumerate() {
                let rect = Rect::centered(field.l + w * (j as f32 + 0.5) / 3., y, w / 3., 88.);
                let checked = j == value;
                if checked {
                    d.round(rect, 44., p.accent_ink);
                }
                d.fit(
                    name,
                    rect.x(),
                    y + 11.,
                    32.,
                    rect.w() - 12.,
                    if checked {
                        if p.dark { 0xff271827 } else { WHITE }
                    } else {
                        p.ink
                    },
                    Align::Center,
                );
                if target.valid() {
                    d.node(
                        Node::new(
                            Hit::Tab(i * 3 + j),
                            rect.intersection(area),
                            format!("{}, {name}", item.name),
                        )
                        .radio(checked)
                        .key(name.to_string())
                        .parent(id),
                    );
                }
            }
            stop = field.l - 20.;
        } else if item.action == Action::Sort {
            // Keep the targets still when the order changes under a finger.
            let width = Order::ALL
                .into_iter()
                .map(|order| d.width(order.label(), 38.))
                .fold(0., f32::max);
            let next = right - 16.;
            let prev = next - width - 88.;
            d.center(
                &item.value,
                (prev + next) * 0.5,
                y + 13.,
                38.,
                d.foreground(highlighted, p.muted),
            );
            for (x, delta, icon, label) in [
                (prev, -1, "caret-left-bold", "Previous sort order"),
                (next, 1, "caret-right-bold", "Next sort order"),
            ] {
                d.glyph(icon, x, y, 32., d.foreground(highlighted, p.muted));
                let zone = Rect::centered(x, y, 88., target.h()).intersection(target);
                d.node(Node::new(Hit::Cycle(i, delta), zone, label).parent(id));
            }
            stop = prev - 50.;
        } else if let Some(on) = item.checked {
            d.toggle_switch(right, y, on, highlighted);
            stop = right - 169.;
        } else {
            if page.palette() {
                d.radio(
                    right - 24.,
                    y,
                    item.theme.is_some_and(|ix| {
                        THEMES[ix].id == Palette::saved(&h.prefs, page == Page::Dark).id
                    }),
                    highlighted,
                );
                stop -= 73.;
            } else if matches!(
                item.action,
                Action::Section(_)
                    | Action::OpenFolder(_)
                    | Action::Link(
                        pages::Link::Android
                            | pages::Link::HomeApp
                            | pages::Link::Roots
                            | pages::Link::Prompt(pages::Prompt::Screenshots)
                    )
            ) {
                d.glyph(
                    "caret-right-bold",
                    right - 16.,
                    y,
                    32.,
                    d.foreground(highlighted, p.muted),
                );
                stop -= 56.;
            }
            if !item.value.is_empty() {
                let value = item
                    .theme
                    .map(|j| THEMES[j].short())
                    .unwrap_or_else(|| item.value.clone());
                let max = d.width(&value, 38.).min(r.w() * 0.36);
                d.fit(
                    &value,
                    stop,
                    y + 13.,
                    38.,
                    max,
                    d.foreground(highlighted, p.muted),
                    Align::Right,
                );
                stop -= max + 22.;
            }
            if let Some(ix) = item.theme {
                d.swatch(&THEMES[ix], stop, y, 22.);
                stop -= 185.;
            }
        }
        d.fit(
            &item.name,
            left + 66.,
            y + 14.,
            41.,
            stop - left - 75.,
            d.foreground(highlighted, p.ink),
            Align::Left,
        );
    }
    fn guide(&self, h: &Home, d: &mut Draw) {
        use Button::*;
        let buttons = ButtonStyle::read(h);
        let panel = d.panel;
        let r = Rect::centered(
            panel.w * 0.5,
            panel.h * 0.5,
            panel.pick(1350., 1186.),
            panel.pick(906., 853.),
        );
        d.sheet(r);
        heading(d, r, "Controls");
        let area = Rect::new(r.l + 30., r.t + 109., r.r - 30., r.b - 142.);
        let mut rows = vec![
            (Confirm, "Open"),
            (Cancel, "Back"),
            (X, "Details"),
            (Y, "Options"),
            (L, "Previous page"),
            (R, "Next page"),
            (Stick, "Quick A–Z jump"),
            (R3, "Search & filter"),
        ];
        if h.dual {
            rows.push((Select, "Swap screens"));
        }
        rows.push((Start, "Menu"));
        let mut text = vec![];
        for (i, (button, label)) in rows.into_iter().enumerate() {
            let x = if i % 2 == 0 { area.l } else { area.x() };
            let step = (area.h() - 92.) / 5.;
            let y = area.t + step * (0.5 + (i / 2) as f32);
            buttons.prompt(d, button, label, x + 27., y, 27.);
            text.push(format!("{}, {label}", buttons.name(button)));
        }
        let tip = "Tap to select, tap again to open. Hold for options. Swipe to turn the page.";
        d.fit(
            tip,
            area.x(),
            area.b - 12.,
            36.,
            area.w(),
            d.p.muted,
            Align::Center,
        );
        d.node(Node::new(Hit::None, area, format!("{}. {tip}", text.join(". "))).role(Role::Text));
        d.sheet_shelf(r, 130.);
        let back = Rect::centered(r.x(), r.b - 65., 287., 86.);
        buttons.key(d, Button::Cancel, "Back", back, KeyState::default());
        d.node(Node::new(
            Hit::Shade,
            back,
            format!("Back to {}", self.parent(h)),
        ));
    }
}
