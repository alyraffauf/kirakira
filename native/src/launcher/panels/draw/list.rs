use super::*;
use crate::launcher::pages::Access;

struct RowContext<'a> {
    choice: &'a Choice,
    home: &'a Home,
    selected: bool,
    sessions: bool,
}

fn draw_live_dot(d: &mut Draw, x: f32, y: f32, highlighted: bool) {
    let (halo, core) = if highlighted {
        (alpha(0xff5ff0bc, 72), 0xff5ff0bc)
    } else {
        (alpha(0xff11a372, 56), d.p.pick(0xff11a372, 0xff4be0a5))
    };
    d.circle(x, y, 10., halo);
    d.circle(x, y, 6.2, core);
}

fn draw_resume_cue(d: &mut Draw, r: Rect) -> f32 {
    let label = "Resume";
    let text_w = d.width(label, 27.);
    let caret = 22.;
    let pad_x = 18.;
    let gap = 6.;
    let width = text_w + gap + caret + pad_x * 2.;
    let pill = Rect::new(r.r - 24. - width, r.y() - 24., r.r - 24., r.y() + 24.);
    d.round(pill, 24., alpha(WHITE, 48));
    d.label(
        label,
        (pill.l + pad_x, pill.y() + 9.5),
        TextStyle::bold(27., WHITE, Align::Left),
    );
    d.glyph(
        "caret-right-bold",
        pill.r - pad_x - caret * 0.45,
        pill.y(),
        caret,
        WHITE,
    );
    width + 18.
}

fn option(d: &mut Draw, r: Rect, ctx: RowContext<'_>) {
    let p = d.p;
    let y = r.y();
    let o = ctx.choice;
    let selected = ctx.selected;
    let highlighted = selected && d.show_focus;
    let art = o.artwork.as_deref().and_then(|key| ctx.home.b.entry(key));
    let start = if let Some(entry) = art {
        let icon_size = (r.h() - 36.).min(72.);
        let x = r.l + 22. + icon_size * 0.5;
        d.face(entry, Rect::square(x, y, icon_size));
        x + icon_size * 0.5 + 18.
    } else if !o.icon.is_empty() {
        let x = r.l + 54.;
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
        x + 50.
    } else {
        r.l + 32.
    };
    let cue_width = if ctx.sessions && highlighted {
        draw_resume_cue(d, r)
    } else {
        0.
    };
    let trailing = (if o.active { 96.0_f32 } else { 30.0_f32 }).max(cue_width + 24.);
    let desc = !o.detail.is_empty();
    let title_start = if ctx.sessions && !desc {
        draw_live_dot(d, start + 8., y, highlighted);
        start + 24.
    } else {
        start
    };
    let width = (r.r - title_start - trailing).max(40.);
    d.fit(
        &o.name,
        (title_start, y + if desc { -5. } else { 13. }),
        TextStyle::bold(
            if desc { 35. } else { 39. },
            d.foreground(selected, if o.muted { p.muted } else { p.ink }),
            Align::Left,
        ),
        width,
    );
    if desc {
        let detail_start = if ctx.sessions {
            draw_live_dot(d, start + 8., y + 18., highlighted);
            start + 24.
        } else {
            start
        };
        let detail_width = (r.r - detail_start - trailing).max(20.);
        d.fit(
            &o.detail,
            (detail_start, y + 27.),
            TextStyle::bold(26., d.foreground(selected, p.muted), Align::Left),
            detail_width,
        );
    }
    if o.active {
        d.radio(r.r - 53., y, true, selected);
    }
}

fn sessions_header(d: &mut Draw, h: &Home, s: &Sheet, r: Rect) {
    let p = d.p;
    let len = s.options.len();
    let header_y = r.t + 56.5;
    let mut right_limit = r.r - 42.;

    if len > 1 {
        let enhanced = h.info.access == Access::Ready;
        let (hit, label) = if enhanced {
            (Hit::CloseAllSessions, "Close all")
        } else {
            (Hit::ClearSessions, "Clear all")
        };
        let text_w = d.width(label, 28.);
        let pill_w = (text_w + 46.).max(144.);
        let pill = Rect::new(
            r.r - 42. - pill_w,
            header_y - 27.,
            r.r - 42.,
            header_y + 27.,
        );
        let pressed = h.focus.pressed == hit;
        let (fill, edge, ink) = if enhanced {
            (d.danger_fill(pressed), d.danger_edge(), d.danger_ink())
        } else {
            (
                if pressed {
                    p.pick(0x28465c79, 0x36ffffff)
                } else {
                    p.pick(0x17465c79, 0x20ffffff)
                },
                p.hairline,
                p.muted,
            )
        };
        d.round(pill, 27., fill);
        d.edge(pill, 27., edge, 1.8);
        d.fit(
            label,
            (pill.x(), pill.y() + 10.),
            TextStyle::bold(28., ink, Align::Center),
            pill.w() - 24.,
        );
        let zone = Rect::new(pill.l - 6., r.t + 16., pill.r + 6., r.t + 98.);
        d.node(Node::new(hit, zone, label).key(label));
        right_limit = zone.l - 16.;
    }

    let title = s.title.as_str();
    let title_w = d.measure(title, 47., Weight::Heavy);
    let title_rect = Rect::new(
        r.l + 42.,
        r.t + 15.,
        (r.l + 42. + title_w + 8.).min(right_limit),
        r.t + 98.,
    );
    let shown = d.ellipsis(title, title_rect.w(), 47., Weight::Heavy);
    d.label(
        &shown,
        (title_rect.l, title_rect.y() + 16.),
        TextStyle::new(47., p.ink, Weight::Heavy, Align::Left),
    );
    d.node(Node::new(Hit::None, title_rect, title).kind(NodeKind::Text));

    let count_l = title_rect.r + 14.;
    if right_limit - count_l >= 72. {
        let count = format!("{len} open");
        let count_rect = Rect::new(count_l, r.t + 26., right_limit, r.t + 92.);
        d.fit(
            &count,
            (count_rect.l, title_rect.y() + 14.),
            TextStyle::bold(30., p.muted, Align::Left),
            count_rect.w(),
        );
        d.node(Node::new(Hit::None, count_rect, &count).kind(NodeKind::Text));
    }
}

struct SessionFooterButton {
    button: Button,
    name: &'static str,
    hit: Hit,
    label: String,
    key: String,
    tone: KeyTone,
}

fn sessions_footer(d: &mut Draw, h: &Home, s: &Sheet, r: Rect) {
    let style = ButtonStyle::read(h);
    d.sheet_shelf(r, 130.);
    let y = r.b - 65.;
    let btn_h = 74.;
    let pad = 28.;
    let gap = 14.;

    let mut right = Vec::with_capacity(3);
    if h.info.access == Access::Ready
        && let Some(item) = s.options.get(s.list.index)
    {
        right.push(SessionFooterButton {
            button: Button::X,
            name: "Close",
            hit: Hit::CloseSession(s.list.index),
            label: format!("Close {}", item.name),
            key: item.artwork.clone().unwrap_or_default(),
            tone: KeyTone::Danger,
        });
    }
    right.push(SessionFooterButton {
        button: Button::Y,
        name: "Options",
        hit: Hit::Hint(2),
        label: "Session options".into(),
        key: String::new(),
        tone: KeyTone::Neutral,
    });
    right.push(SessionFooterButton {
        button: Button::Confirm,
        name: "Resume",
        hit: Hit::Hint(1),
        label: "Resume".into(),
        key: String::new(),
        tone: KeyTone::Primary,
    });

    let mut measure = |button: Button, name: &str| {
        let inset = style.key_inset(d, button, btn_h);
        let text_w = d.width(name, ButtonStyle::key_text_size(btn_h));
        (text_w + inset + 16.).max(162.)
    };
    let back_w = measure(Button::Cancel, "Back");
    let right_ws: Vec<f32> = right
        .iter()
        .map(|item| measure(item.button, item.name))
        .collect();
    let total_gaps = gap * right.len() as f32;
    let available = (r.w() - pad * 2. - total_gaps).max(1.);
    let raw_sum = back_w + right_ws.iter().sum::<f32>();
    let scale = (available / raw_sum).min(1.);

    let back_rect = Rect::centered(r.l + pad + back_w * scale * 0.5, y, back_w * scale, btn_h);
    let back_zone = Rect::centered(back_rect.x(), y, back_rect.w() + 12., 116.);
    style.key(
        d,
        Button::Cancel,
        "Back",
        back_rect,
        KeyState::touch(h.focus.pressed == Hit::Shade),
    );
    d.node(Node::new(Hit::Shade, back_zone, "Back"));

    let mut cursor_r = r.r - pad;
    for (item, raw_w) in right.iter().rev().zip(right_ws.iter().rev()) {
        let w = raw_w * scale;
        let rect = Rect::centered(cursor_r - w * 0.5, y, w, btn_h);
        let zone = Rect::centered(rect.x(), y, w + 10., 116.);
        style.key(
            d,
            item.button,
            item.name,
            rect,
            KeyState::tinted(h.focus.pressed == item.hit, item.tone),
        );
        let mut node = Node::new(item.hit, zone, &item.label);
        if !item.key.is_empty() {
            node = node.key(&item.key);
        }
        d.node(node);
        cursor_r = rect.l - gap;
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
        sessions_header(d, h, s, r);
    } else {
        heading(d, r, &s.title);
    }
    if matches!(s.body, Body::Activity) {
        activity_header(d, s, r, area);
    }
    let default_actions = standard_actions("Back", "Select", "Select");
    let footer_actions: &[FooterAction] = if sessions { &[] } else { &default_actions };
    ChoiceList {
        title: &s.title,
        rows,
        len,
        list: s.list,
        footer_actions,
    }
    .draw(d, h, |d, i, row, parent| {
        let item = &s.options[i];
        let selected = i == s.list.index;
        option(
            d,
            row,
            RowContext {
                choice: item,
                home: h,
                selected: d.row_highlighted(row, selected),
                sessions,
            },
        );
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
    if sessions {
        sessions_footer(d, h, s, r);
    }
}
