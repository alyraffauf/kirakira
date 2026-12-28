use super::*;
fn tool_name(h: &Home, i: HeaderTool) -> String {
    match i {
        HeaderTool::Primary if !h.b.home() => "Back to Home".into(),
        HeaderTool::Sort => match h.b.order() {
            browser::Order::Title => "Sort by title",
            browser::Order::Recent => "Recently played",
            browser::Order::Playtime => "Most played",
        }
        .into(),
        HeaderTool::Grid => format!("Grid size: {}", h.density.label()),
        HeaderTool::Primary => "Menu".into(),
        HeaderTool::Quick => "Quick controls".into(),
    }
}

fn tool_focused(h: &Home, i: HeaderTool) -> bool {
    h.focus.upper_status.is_none() && h.b.surface() == SurfaceFocus::Tool(i)
}

fn control(d: &mut Draw, h: &Home, i: HeaderTool, r: Rect) {
    let selected = tool_focused(h, i);
    let node = || Node::new(Hit::Tool(i), r, tool_name(h, i)).selected(selected);
    let size = d.panel.pick(66., 61.);
    match i {
        HeaderTool::Quick => d.quick_status(Hit::Tool(i), r, &h.hw, selected),
        HeaderTool::Sort => {
            let node = node();
            let face = Rect::centered(r.x(), r.y(), r.w() - 6., 67.);
            d.pearl_key(
                face,
                &node.label,
                35.,
                KeyState {
                    pressed: h.focus.pressed == node.hit,
                    selected,
                    tone: KeyTone::Neutral,
                },
            );
            d.node(node);
        }
        HeaderTool::Grid => {
            let ink = d.header_action(node(), h.focus.pressed);
            d.glyph("arrows-out-simple-bold", r.x(), r.y(), size * 0.95, ink);
        }
        HeaderTool::Primary => {
            let mut node = node().key(h.b.tab().as_key());
            if !h.b.home() {
                node = node.extra("Menu");
            }
            let ink = d.header_action(node.extra("Quick controls"), h.focus.pressed);
            if h.b.home() {
                let width = size * 0.81;
                for offset in [-0.268, 0., 0.268] {
                    d.round(
                        Rect::centered(r.x(), r.y() + size * offset, width, size * 0.11),
                        size * 0.055,
                        ink,
                    );
                }
            } else {
                d.glyph("arrow-left-bold", r.x(), r.y(), size, ink);
            }
        }
    }
}

fn header_controls(d: &mut Draw, h: &Home, rects: &[Rect; controls::COUNT]) {
    let panel = d.panel;
    if h.b.moving() {
        if h.dragging() && !h.b.home() {
            let back = rects[HeaderTool::Primary];
            if h.focus
                .drag
                .as_ref()
                .is_some_and(|drag| matches!(drag.hover, Some((Hit::Tool(HeaderTool::Primary), _))))
            {
                d.circle(back.x(), back.y(), back.h() * 0.46, d.p.selection);
                d.ring(back.x(), back.y(), back.h() * 0.46, d.p.accent, 5.);
            }
            d.glyph(
                "arrow-left-bold",
                back.x(),
                back.y(),
                panel.pick(66., 61.),
                d.p.ink,
            );
        }
        return;
    }
    control(d, h, HeaderTool::Primary, rects[HeaderTool::Primary]);
    control(d, h, HeaderTool::Grid, rects[HeaderTool::Grid]);
    let right = if rects[HeaderTool::Sort].valid() {
        control(d, h, HeaderTool::Sort, rects[HeaderTool::Sort]);
        rects[HeaderTool::Sort].l
    } else {
        rects[HeaderTool::Grid].l
    };
    if !h.b.home() && (panel.single || h.b.game_folder()) {
        d.heading(
            &h.b.title(),
            Rect::new(
                rects[HeaderTool::Primary].r,
                rects[HeaderTool::Primary].t,
                right,
                rects[HeaderTool::Primary].b,
            ),
        );
    }
    if panel.single {
        control(d, h, HeaderTool::Quick, rects[HeaderTool::Quick]);
    }
}

pub(super) fn header(
    d: &mut Draw,
    h: &Home,
    layout: Layout,
    rects: &[Rect; controls::COUNT],
    opacity: u8,
) {
    let panel = d.panel;
    header_controls(d, h, rects);
    if h.b.moving() {
        return;
    }
    if opacity == 0
        || h.focus.upper_status.is_some()
        || h.focus.jump.is_some_and(|(_, until)| until > d.now)
    {
        return;
    }
    if opacity < 255 {
        d.layer(
            Rect::centered(panel.w * 0.5, layout.caption_y, panel.w, 160.),
            opacity,
        );
    }
    caption(d, h, layout);
    if opacity < 255 {
        d.restore();
    }
}

pub(super) fn position_caption(h: &Home, layout: &mut Layout, row_top: Option<f32>) -> bool {
    if h.grid_focus() && h.b.selected().is_some() {
        let Some(top) = row_top else {
            return false;
        };
        layout.caption_above(top, layout.tile(h.b.cursor()));
    }
    true
}

fn caption(d: &mut Draw, h: &Home, layout: Layout) {
    let area = Controls::caption_area(layout);
    let middle = (area.x(), layout.caption_y);
    if let SurfaceFocus::Tool(i) = h.b.surface() {
        d.bubble(&tool_name(h, i), None, middle, area, false);
    } else if let SurfaceFocus::Dock(button) = h.b.surface() {
        let label = match button {
            DockButton::Apps => "Apps".to_owned(),
            DockButton::Add => {
                let Some(item) = h.b.selected() else {
                    return;
                };
                format!("Move {}", item.title)
            }
        };
        d.bubble(&label, None, middle, area, false);
    } else if let Some(item) = h.b.highlighted() {
        let in_grid = !h.b.tray_focused();
        let pointed = in_grid && !layout.header_caption;
        let anchor = if pointed {
            layout.center(h.b.cursor()).0
        } else {
            middle.0
        };
        let favorite = (in_grid && !item.folder() && !item.is_setup()).then_some(item);
        d.bubble(
            &item.title,
            favorite,
            (anchor, layout.caption_y),
            area,
            pointed,
        );
    }
}

pub(super) fn draw_quick_jump(d: &mut Draw, h: &Home, layout: Layout) {
    let panel = d.panel;
    if let Some((bucket, until)) = h.focus.jump
        && until > d.now
        && let Some(jumps) = h.b.jumps()
    {
        let letter = search::letter(bucket).to_string();
        let area = Rect::square(panel.w * 0.5 + layout.shift, panel.h * 0.5, 220.);
        d.round(area, 51., alpha(d.p.panel, 243));
        d.edge(area, 51., d.p.accent, 5.);
        d.center(&letter, area.x(), area.y() + 41., 139., d.p.ink);
        let bounds = layout.bounds();
        let y = layout.page_dots_y();
        let step = ((bounds.w() - 130.) / jumps.buckets.len().max(1) as f32).min(60.);
        for (i, jump) in jumps.buckets.iter().enumerate() {
            let x = bounds.x() + (i as f32 - (jumps.buckets.len() as f32 - 1.) * 0.5) * step;
            let r = Rect::square(x, y, step);
            d.round(
                r,
                step * 0.32,
                if bucket == jump.bucket {
                    d.p.selection
                } else {
                    d.p.panel
                },
            );
            let c = search::letter(jump.bucket).to_string();
            d.center(&c, x, r.y() + step * 0.21, step * 0.62, d.p.ink);
            d.node(Node::new(Hit::Jump(jump.bucket), r, format!("Jump to {c}")));
        }
        d.after((until - d.now) as u32);
    }
}

/// Paints only the header controls for a stationary grid page.
pub fn draw_grid_header(d: &mut Draw, h: &Home, layout: Layout) {
    let rects = Controls::library(layout).rects;
    header_controls(d, h, &rects);
}

/// Paints only the dock footer (page dots, controller cues, dock bar) for a stationary grid page.
pub fn draw_grid_dock(d: &mut Draw, h: &Home, layout: Layout) {
    super::dock::footer(d, h, layout);
}

/// Paints only the floating caption bubble for a stationary grid page.
pub fn draw_grid_caption(d: &mut Draw, h: &Home, mut layout: Layout, row_top: f32) {
    if h.focus.upper_status.is_none()
        && position_caption(h, &mut layout, row_top.is_finite().then_some(row_top))
    {
        caption(d, h, layout);
    }
}

pub fn caption_bounds(d: &mut Draw, h: &Home, mut layout: Layout, row_top: f32) -> Rect {
    layout.caption_above(row_top, layout.tile(h.b.cursor()));
    let area = Controls::caption_area(layout);
    let mut bounds = layout.caption_band();
    if let Some(item) = h.b.selected() {
        let anchor = if layout.header_caption {
            area.x()
        } else {
            layout.center(h.b.cursor()).0
        };
        let bubble = d.bubble_layout(
            &item.title,
            !item.folder() && !item.is_setup(),
            anchor,
            area,
        );
        bounds.l = bubble.x - bubble.half - 32.;
        bounds.r = bubble.x + bubble.half + 32.;
    }
    bounds
}
