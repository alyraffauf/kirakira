use super::*;
use crate::launcher::panels::quick;

pub(super) fn controls(d: &mut Draw, h: &Home, q: &Controls) {
    let p = d.p;
    let hw = &h.hw;
    let row_step = 152.;
    let height = 436. + q.rows() as f32 * row_step + ACTION_BAR_HEIGHT;
    let r = Rect::centered(
        d.panel.w * 0.5,
        d.panel.h * 0.5,
        d.panel.pick(1240., 1150.),
        height,
    );
    d.sheet(r);
    let split = r.l + 0.45 * r.w();
    heading(d, Rect { r: split, ..r }, "Quick controls");
    let mut status = format!("{}   {}", hw.date, hw.time);
    if let Some(percent) = hw.battery.and_then(|b| b.percent()) {
        status.push_str(&format!("   {percent}%"));
    }
    let summary = Rect::new(split, r.t + 15., r.r - 42., r.t + 98.);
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

    let buttons = ButtonStyle::read(h);
    let cards = [
        SliderCard::volume(h, p.toolbar[2]),
        SliderCard::brightness(h, q, p.toolbar[1]),
    ];
    for (i, spec) in cards.into_iter().enumerate() {
        let y = r.t + 112. + i as f32 * 162.;
        let card = Rect::new(r.l + 33., y, r.r - 33., y + 147.);
        let selected = q.index == i;

        draw_slider_card(d, card, i, selected, spec, &buttons, h.focus.pressed);
    }
    draw_action_grid(d, h, q, r, row_step);
    let hint = d.controller.then_some(q.index).and_then(|i| match i {
        0 => Some("Left / Right  ·  Adjust volume"),
        1 => Some("Left / Right  ·  Adjust brightness"),
        _ => None,
    });
    let back = ActionKey::new(Some(Button::Cancel), "Back", Hit::Shade, "Back")
        .state(KeyState::touch(h.focus.pressed == Hit::Shade));
    ActionBar::new(Some(back), &[])
        .meta(hint)
        .draw(d, r, &buttons);
}
struct SliderCard {
    icon: &'static str,
    name: &'static str,
    value: String,
    label: String,
    slider: Slider,
    color: Color,
    text: &'static str,
    action: String,
    checked: Option<bool>,
}
impl SliderCard {
    fn volume(h: &Home, color: Color) -> Self {
        let hw = &h.hw;
        let percent = hw.volume_percent();
        let value = if hw.muted {
            "Muted".into()
        } else {
            format!("{percent}%")
        };
        let text = if hw.muted { "Unmute" } else { "Mute" };
        Self {
            icon: "speaker-high-duotone",
            name: "Volume",
            label: format!("Volume, {value}"),
            value,
            slider: Slider::new(0, percent),
            color,
            text,
            action: text.into(),
            checked: Some(hw.muted),
        }
    }
    fn brightness(h: &Home, q: &Controls, color: Color) -> Self {
        let hw = &h.hw;
        let dual = h.dual || q.companion;
        let linked = dual && h.linked_brightness();
        let scope = if linked {
            "Both screens"
        } else if q.companion {
            "Lower screen"
        } else if h.dual {
            "Main screen"
        } else {
            "Brightness"
        };

        let percent = hw.brightness;
        let value = format!("{percent}%");
        let label = if dual {
            format!("{scope} brightness, {value}")
        } else {
            format!("{scope}, {value}")
        };
        let (text, action, checked) = if !hw.write_settings {
            ("Access", "Brightness access".into(), None)
        } else if dual {
            let text = if linked { "Unlink" } else { "Link" };
            (
                text,
                format!("{scope}, {} brightness", text.to_lowercase()),
                Some(linked),
            )
        } else {
            ("Display", "Display settings".into(), None)
        };
        Self {
            icon: "sun-duotone",
            name: scope,
            value,
            label,
            slider: Slider::new(crate::device::Hardware::MIN_BRIGHTNESS, percent),
            color,
            text,
            action,
            checked,
        }
    }
}
fn draw_slider_card(
    d: &mut Draw,
    card: Rect,
    i: usize,
    selected: bool,
    spec: SliderCard,
    buttons: &ButtonStyle,
    pressed: Hit,
) {
    let p = d.p;
    let y = card.t;
    let SliderCard {
        icon,
        name,
        value,
        label,
        slider,
        color,
        text,
        action,
        checked,
    } = spec;
    if selected && d.show_focus {
        d.focus(card, 30.);
    } else {
        d.round(card, 30., p.tile);
        d.edge(card, 30., p.hairline, 2.);
    }
    let button = Rect::new(card.r - 319., y + 29., card.r - 25., card.b - 29.);
    let x = card.l + 48.;
    d.glyph(icon, x + 7., y + 48., 44., d.foreground(selected, color));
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

    let node = Node::new(Hit::Slider(i), zone, label).selected(selected);
    d.slider(node, slider, color, (18., p.tile));
    let state = KeyState::touch(pressed == Hit::Action(i));
    if selected {
        buttons.key(d, Button::Confirm, text, button, state);
    } else {
        d.pearl_key(button, text, 37., state);
    }

    let mut node = Node::new(Hit::Action(i), button, action);
    if let Some(on) = checked {
        node = node.toggle(on);
    }
    d.node(node);
}
fn draw_action_grid(d: &mut Draw, h: &Home, q: &Controls, r: Rect, row_step: f32) {
    let p = d.p;
    let col = q.cols();
    let w = (r.w() - 50.) / col as f32;
    for (i, &action) in q.actions.iter().enumerate() {
        let x = r.l + 25. + w * (i % col) as f32;
        let y = r.t + 436. + row_step * (i / col) as f32;
        let (glyph, title, info, on) = quick::tile(action, h);
        let tile = Rect::new(x + 8., y, x + w - 8., y + row_step - 16.);
        let selected = q.index == i + 2;
        if selected && d.show_focus {
            d.focus(tile, 28.);
        } else {
            d.round(tile, 28., p.tile);
            d.edge(tile, 28., p.hairline, 2.);
        }
        let compact = col >= 3;
        let emblem_size = if compact { 56. } else { 68. };
        let emblem_x = x + if compact { 48. } else { 62. };
        let text_x = x + if compact { 88. } else { 112. };
        d.emblem(
            glyph,
            Rect::square(emblem_x, tile.y(), emblem_size),
            widgets::tone(p, glyph),
        );
        let trailing = if quick::is_toggle(action) {
            let scale = if compact { 0.56 } else { 0.80 };
            let pad = if compact { 18. } else { 24. };
            d.toggle_switch_scaled(tile.r - pad, tile.y(), on, selected, scale);
            140. * scale + pad + 10.
        } else if quick::is_disclosure(action) {
            d.glyph(
                "caret-right-bold",
                tile.r - if compact { 28. } else { 36. },
                tile.y(),
                if compact { 26. } else { 30. },
                d.foreground(selected, p.muted),
            );
            if compact { 46. } else { 62. }
        } else {
            if compact { 18. } else { 24. }
        };
        let text_w = (tile.r - text_x - trailing).max(60.);
        d.fit(
            title,
            (text_x, tile.y() - 3.),
            TextStyle::bold(33., d.foreground(selected, p.ink), Align::Left),
            text_w,
        );
        d.fit(
            &info,
            (text_x, tile.y() + 35.),
            TextStyle::bold(28., d.foreground(selected, p.muted), Align::Left),
            text_w,
        );
        let mut node = Node::new(Hit::Action(i + 2), tile, format!("{title}, {info}"))
            .key(title)
            .selected(selected)
            .preview();
        if quick::is_toggle(action) {
            node = node.toggle(on);
        }
        d.node(node);
    }
}
