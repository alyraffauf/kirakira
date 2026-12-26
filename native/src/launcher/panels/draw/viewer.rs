use super::*;
pub(super) fn viewer(d: &mut Draw, h: &Home, title: &str, v: &Viewer) {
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
