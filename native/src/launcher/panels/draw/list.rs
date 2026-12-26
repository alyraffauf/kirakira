use super::*;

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

fn activity_header(d: &mut Draw, s: &Sheet, r: Rect, area: Rect) {
    let p = d.p;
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
pub(super) fn show(d: &mut Draw, s: &Sheet, h: &Home) {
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
        activity_header(d, s, r, area);
    }
    let footer_actions: &[FooterAction] = if sessions {
        &[
            (Button::Cancel, "Back", Hit::Shade, "Back"),
            (Button::Y, "Options", Hit::Hint(2), "Session options"),
            (Button::Confirm, "Resume", Hit::Hint(1), "Resume"),
        ]
    } else {
        &standard_actions("Back", "Select", "Select")
    };
    let trailing_inset = if sessions { 95. } else { 0. };
    ChoiceList {
        title: &s.title,
        rows,
        len,
        list: s.list,
        trailing_inset,
        show_counter: !sessions,
        footer_actions,
    }
    .draw(d, h, |d, i, mut row, parent| {
        let item = &s.options[i];
        let selected = i == s.list.index;
        if sessions {
            let close = Rect::new(row.r - 92., row.t, row.r, row.b).intersection(area);
            row.r -= trailing_inset;
            session_action(d, h, item, i, close, row.y(), parent);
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
        if sessions {
            n = n.hold("Session options");
        }
        d.node(n);
    });
}

fn session_action(
    d: &mut Draw,
    h: &Home,
    item: &Choice,
    i: usize,
    close: Rect,
    y: f32,
    parent: usize,
) {
    if close.h() > 20. {
        let (hit, icon, action) = if h.info.access == crate::launcher::pages::Access::Ready {
            (Hit::CloseSession(i), "x-bold", "Close")
        } else {
            (
                Hit::SessionOptions(i),
                "dots-three-bold",
                "Session options for",
            )
        };
        d.circle(close.x(), y, 30., d.p.hairline);
        d.glyph(icon, close.x(), y, 30., d.p.muted);
        d.node(
            Node::new(hit, close, format!("{action} {}", item.name))
                .key(item.artwork.as_deref().unwrap_or_default())
                .parent(parent),
        );
    }
}
