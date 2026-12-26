use super::*;
const TOOL_NAMES: [&str; controls::COUNT] = ["Menu", "Grid size", "Quick controls", "Sort games"];

fn tool_name(h: &Home, i: usize) -> String {
    match i {
        0 if !h.b.home() => "Back to Home".into(),
        controls::SORT => match h.b.order {
            browser::Order::Title => "Sort by title",
            browser::Order::Recent => "Recently played",
            browser::Order::Playtime => "Most played",
        }
        .into(),
        controls::GRID => format!("Grid size: {}", h.density.label()),
        _ => TOOL_NAMES[i].into(),
    }
}

fn tool_focused(h: &Home, i: usize) -> bool {
    h.focus.status.is_none() && h.focus.tool == Some(i)
}

fn control(d: &mut Draw, h: &Home, i: usize, r: Rect) {
    let name = tool_name(h, i);
    let selected = tool_focused(h, i);
    let mut node = Node::new(Hit::Tool(i), r, name).selected(selected);
    if i == 0 {
        node = node.key(&h.b.tab);
        if !h.b.home() {
            node = node.extra("Menu");
        }
        node = node.extra("Quick controls");
    }
    if i == controls::SORT {
        let face = Rect::centered(r.x(), r.y(), r.w() - 6., 67.);
        d.pearl_key(
            face,
            &node.label,
            35.,
            KeyState {
                pressed: h.focus.pressed == node.hit,
                selected,
            },
        );
        d.node(node);
        return;
    }
    let ink = d.header_action(node, h.focus.pressed);
    let panel = d.panel;
    let size = panel.pick(66., 61.);
    let (icon, size) = match i {
        0 if h.b.home() => {
            let width = size * 0.81;
            for offset in [-0.268, 0., 0.268] {
                d.round(
                    Rect::centered(r.x(), r.y() + size * offset, width, size * 0.11),
                    size * 0.055,
                    ink,
                );
            }
            return;
        }
        0 => ("arrow-left-bold", size),
        _ => ("arrows-out-simple-bold", size * 0.95),
    };
    d.glyph(icon, r.x(), r.y(), size, ink);
}

fn header_controls(d: &mut Draw, h: &Home, rects: &[Rect; controls::COUNT]) {
    let panel = d.panel;
    if h.b.moving() {
        if h.dragging() && !h.b.home() {
            let back = rects[0];
            if h.focus
                .drag
                .as_ref()
                .is_some_and(|drag| matches!(drag.hover, Some((Hit::Tool(0), _))))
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
    control(d, h, 0, rects[0]);
    control(d, h, controls::GRID, rects[controls::GRID]);
    let right = if rects[controls::SORT].valid() {
        control(d, h, controls::SORT, rects[controls::SORT]);
        rects[controls::SORT].l
    } else {
        rects[controls::GRID].l
    };
    if !h.b.home() && (panel.single || h.b.game_folder()) {
        d.heading(
            &h.b.title(),
            Rect::new(rects[0].r, rects[0].t, right, rects[0].b),
        );
    }
    if panel.single {
        d.quick_status(
            Hit::Tool(controls::QUICK),
            rects[controls::QUICK],
            &h.hw,
            tool_focused(h, controls::QUICK),
        );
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
        || h.focus.status.is_some()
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
        layout.caption_above(top, layout.tile(h.b.cursor));
    }
    true
}

fn caption(d: &mut Draw, h: &Home, layout: Layout) {
    let area = Controls::caption_area(layout);
    let middle = (area.x(), layout.caption_y);
    if let Some(i) = h.focus.tool {
        d.bubble(&tool_name(h, i), None, middle, area, false);
    } else if let Some(button) = h.focus.dock {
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
            layout.center(h.b.cursor).0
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
    if h.focus.status.is_none()
        && position_caption(h, &mut layout, row_top.is_finite().then_some(row_top))
    {
        caption(d, h, layout);
    }
}

impl Layout {
    /// Include the tip and shadow when clipping a caption to a drawing layer.
    pub fn caption_band(self) -> [f32; 2] {
        let r = self.panel.caption_radius();
        [
            self.caption_y - r - 32.,
            self.caption_y + r + Panel::CAPTION_TIP + 36.,
        ]
    }
}
pub fn active_caption_bounds(
    d: &mut Draw,
    h: &Home,
    mut layout: Layout,
    i: usize,
    row_top: f32,
) -> Rect {
    layout.caption_above(row_top, layout.tile(i));
    let [top, bottom] = layout.caption_band();
    let area = Controls::caption_area(layout);
    let anchor = if layout.header_caption {
        area.x()
    } else {
        layout.center(i).0
    };
    let (x, half) = if let Some(item) = h.b.selected() {
        let bubble = d.bubble_layout(
            &item.title,
            !item.folder() && !item.is_setup(),
            anchor,
            area,
        );
        (bubble.x, bubble.half)
    } else {
        let radius = d.panel.caption_radius();
        (
            crate::ui::chrome::bubble_center(anchor, area, radius),
            radius,
        )
    };
    Rect::new(x - half - 32., top, x + half + 32., bottom)
}
