use super::*;

pub(super) fn article(d: &mut Draw, h: &Home, s: &mut Sheet) {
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
    let area = Rect::new(r.l + 48., r.t + 121., r.r - 52., r.b - 150.);
    if (*width - area.w()).abs() > 0.1 {
        *width = area.w();
        *lines = d.wrap(&s.message, *width - 20., 35., Weight::Normal, 16_384);
    }
    let height = lines.len() as f32 * 47.;
    let end = (height - area.h()).max(0.);
    s.offset = s.offset.clamp(0., end);
    draw_article(d, h, s, r, area, end);
}
fn draw_article(d: &mut Draw, h: &Home, s: &Sheet, r: Rect, area: Rect, end: f32) {
    let Body::Article { lines, .. } = &s.body else {
        return;
    };
    d.sheet(r);
    heading(d, r, &s.title);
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
            area.h() / (area.h() + end),
        );
        n = n.scroll(s.offset > 0., s.offset < end);
    }
    d.node(n);
    let width = (r.w() - 90.).min(s.options.len() as f32 * 410.);
    d.sheet_shelf(r, 145.);
    buttons(d, h, Rect::centered(r.x(), r.b - 73., width, 89.), s, 0);
}
pub(super) fn show(d: &mut Draw, h: &Home, s: &Sheet) {
    let p = d.p;
    let panel = d.panel;
    let w = panel.pick(1100f32, 1040.).min(panel.w - 64.);
    let lines = d.wrap(&s.message, w - 92., 35., Weight::Normal, 10);
    let fields: &[Field] = match &s.body {
        Body::Form(_, fields) => fields,
        _ => &[],
    };
    let line_h = 47.;
    let header = 122.;
    let total = (header
        + lines.len() as f32 * line_h
        + fields.len() as f32 * 123.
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

    for (i, f) in fields.iter().enumerate() {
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
