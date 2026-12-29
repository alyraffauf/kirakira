use super::*;
pub(super) fn search_sheet(d: &mut Draw, h: &Home, s: &Search) {
    let panel = d.panel;
    let r = Rect::centered(
        panel.w * 0.5,
        panel.h * 0.5,
        panel.pick(1790., 1228.),
        panel.pick(978., 918.),
    );
    d.sheet(r);
    let wide = panel.wide;

    draw_query_bar(d, s, r);
    draw_filter_chips(d, h, s, r);
    let mut area = Rect::new(
        r.l + 31.,
        r.t + if wide { 255. } else { 295. },
        r.r - 31.,
        r.b - ACTION_BAR_HEIGHT - 6.,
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

        draw_keyboard(d, s, keyboard);
    }
    draw_results(d, h, s, area);
    draw_search_footer(d, h, s, r);
}
fn draw_query_bar(d: &mut Draw, s: &Search, r: Rect) {
    let p = d.p;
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
}
fn draw_filter_chips(d: &mut Draw, h: &Home, s: &Search, r: Rect) {
    let p = d.p;
    let wide = d.panel.wide;
    let chips = s.chips(h);
    let row = if wide { 6 } else { 3 };
    let step = if wide { 93. } else { 78. };
    for (i, (name, on)) in chips.iter().enumerate() {
        let w = (r.w() - 54.) / row as f32;
        let left = r.l + 27. + (i % row) as f32 * w;
        let top = r.t + 133. + (i / row) as f32 * step;
        let rect = Rect::new(left + 6., top, left + w - 6., top + step - 12.);
        let selected = d.editing.is_none() && s.section == SearchSection::Filters && s.chip == i;
        let rad = rect.h() / 2.;
        let label = if i == 5 {
            "Achievements"
        } else {
            name.as_str()
        };
        let picker = i < 2;
        d.active_surface(rect, rad, *on, selected);
        // Keep active filter state legible even after focus moves to the keyboard or results.
        let left_inset = if *on { 36. } else { 0. };
        let right_inset = if picker { 26. } else { 0. };
        if *on {
            d.glyph(
                "check-fat-duotone",
                rect.l + 29.,
                rect.y(),
                30.,
                d.foreground(selected, p.accent_ink),
            );
        }
        if picker {
            d.local(rect.r - 24., rect.y(), 1.);
            d.rotate(90.);
            d.glyph(
                "caret-right-bold",
                0.,
                0.,
                22.,
                d.foreground(selected, if *on { p.accent_ink } else { p.muted }),
            );
            d.restore();
        }
        let ink = if *on { p.accent_ink } else { p.ink };
        d.fit(
            label,
            (rect.x() + (left_inset - right_inset) * 0.5, rect.y() + 11.),
            TextStyle::bold(32., d.foreground(selected, ink), Align::Center),
            rect.w() - 22. - left_inset - right_inset,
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
}
fn draw_keyboard(d: &mut Draw, s: &Search, keyboard: Rect) {
    let p = d.p;
    let wide = d.panel.wide;
    let w = keyboard.w() / 10.;
    let height = keyboard.h() / 4.;
    for (i, cap) in KEYS.into_iter().enumerate() {
        let mut buf = [0; 4];
        let text = cap.label(&mut buf);
        let x = keyboard.l + w * (i % 10) as f32;
        let y = keyboard.t + height * (i / 10) as f32;
        let key = Rect::new(x + 4., y + 5., x + w - 4., y + height - 5.);
        let selected = s.section == SearchSection::Keyboard && s.cursor == i;
        let rad = if wide { 21. } else { 15. };
        d.round(key.offset(0., 4.), rad, p.hairline);
        if selected && d.show_focus {
            d.focus(key, rad);
        } else {
            d.round(key, rad, p.tile);
            d.edge(key, rad, p.hairline, 1.6);
        }
        let size = if cap == KeyCap::Space {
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
        let name = match cap {
            KeyCap::Char('-') => "Hyphen",
            KeyCap::Backspace => "Backspace",
            KeyCap::Char('.') => "Period",
            KeyCap::Char(_) | KeyCap::Space => text,
        };
        d.node(
            Node::new(Hit::Keyboard(i), key, name)
                .selected(selected)
                .preview(),
        );
    }
}

fn draw_empty_results(d: &mut Draw, h: &Home, s: &Search, area: Rect, list: usize) {
    let p = d.p;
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

fn draw_results(d: &mut Draw, h: &Home, s: &Search, area: Rect) {
    let p = d.p;
    let n = s.results.len();
    let rows = if d.editing.is_some() {
        6
    } else {
        s.visible(d.panel)
    };
    let hrow = area.h() / rows as f32;
    let start = s.list.first.min(n.saturating_sub(rows));
    let list = d.node(
        Node::new(Hit::List, area, "Search results")
            .kind(NodeKind::List)
            .scroll(start > 0, start + rows < n),
    );
    if n == 0 {
        return draw_empty_results(d, h, s, area, list);
    }
    let end = (start + rows).min(n);
    let focused = d.editing.is_none() && s.section == SearchSection::Results;
    let row_rect = |i: usize| {
        let y = area.t + (i - start) as f32 * hrow;
        Rect::new(area.l, y, area.r - 14., y + hrow).inset(2.)
    };
    d.save();
    d.clip(area, 0.);
    if focused && (start..end).contains(&s.list.index) {
        let face = d.slide_focus(Hit::Option(s.list.index), row_rect(s.list.index));
        d.focus_row(face);
    }
    for i in start..end {
        let Some(item) = h.b.entry(&s.results[i]) else {
            continue;
        };
        let rect = row_rect(i);
        let selected = focused && s.list.index == i;
        let highlighted = d.row_highlighted(rect, selected);
        let touches_focus = focused && (i == s.list.index || i == s.list.index + 1);
        if i > start && !touches_focus {
            d.line(
                rect.l + 32.,
                rect.t - 2.,
                rect.r - 32.,
                rect.t - 2.,
                p.hairline,
                1.5,
            );
        }
        let icon = Rect::square(rect.l + 56., rect.y(), (hrow - 18.).min(77.));
        d.thumbnail_well(item, icon);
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
            TextStyle::bold(33., d.foreground(highlighted, p.ink), Align::Left),
            width,
        );
        d.fit(
            secondary,
            (rect.l + 115., rect.y() + 28.),
            TextStyle::bold(25., d.foreground(highlighted, p.muted), Align::Left),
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
    d.restore();
    if n > rows {
        widgets::scrollbar(
            d,
            Rect::new(area.r - 7., area.t, area.r, area.b),
            start as f32 / (n - rows) as f32,
            rows as f32 / n as f32,
        );
    }
}
fn draw_search_footer(d: &mut Draw, h: &Home, s: &Search, r: Rect) {
    let style = ButtonStyle::read(h);
    if d.editing.is_some() {
        return;
    }
    let back = ActionKey::new(Some(Button::Cancel), "Back", Hit::Shade, "Close search")
        .state(KeyState::touch(h.focus.pressed == Hit::Shade));
    let keys_label = if s.keyboard { "Hide keys" } else { "Keyboard" };
    let keys_spoken = if s.keyboard {
        "Hide on-screen keyboard"
    } else {
        "Show on-screen keyboard"
    };
    let right = [
        ActionKey::new(Some(Button::X), "Reset", Hit::Hint(0), "Reset search")
            .state(KeyState::touch(h.focus.pressed == Hit::Hint(0))),
        ActionKey::new(Some(Button::Y), keys_label, Hit::Hint(1), keys_spoken)
            .state(KeyState::touch(h.focus.pressed == Hit::Hint(1))),
        ActionKey::new(
            Some(Button::Start),
            "View grid",
            Hit::Hint(2),
            "View search results in grid",
        )
        .state(KeyState::touch(h.focus.pressed == Hit::Hint(2))),
    ];
    ActionBar::new(Some(back), &right).draw(d, r, &style);
}
