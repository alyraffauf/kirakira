use super::*;

fn tile_transform(
    d: &mut Draw,
    h: &Home,
    layout: Layout,
    i: usize,
    base: Rect,
    active: bool,
) -> Rect {
    if h.focus
        .drag
        .as_ref()
        .is_some_and(|drag| drag.folder == Some(i))
    {
        d.round(base.enlarge(1.12), 40., d.p.accent_soft);
        d.edge(base.enlarge(1.12), 40., d.p.accent, 6.);
    }

    let t = focus_growth(d, h, active);
    let mut tile = focused_tile(base, t);
    let cols = layout.grid.columns as usize;
    let index = i % layout.capacity();
    if d.motion && h.focus.entered_at > 0 {
        let stagger = (index % cols + index / cols) as i64 * 15;
        let t = ((d.now - h.focus.entered_at - stagger) as f32 / 235.).clamp(0., 1.);
        let u = 1. - t;
        if t < 1. {
            d.animate();
            tile = tile.offset(0., u * u * 27.).enlarge(1. - 0.17 * u * u);
        }
    }
    tile = pressed_tile(h, i, tile);
    if active && let Some(drag) = h.focus.drag.as_ref() {
        if drag.folder.is_none() {
            d.round(base.enlarge(0.92), 34., alpha(d.p.accent, 38));
            d.edge(base.enlarge(0.92), 34., alpha(d.p.accent, 170), 4.);
        }
        // Keep the grab point under the finger even as rows shift.
        let (x, y) = drag.center();
        let scale = if drag.folder.is_some() { 0.72 } else { 1.06 };
        tile = Rect::square(x, y, layout.size * scale);
    }
    case_slot(layout, tile)
}

fn focused_tile(base: Rect, t: f32) -> Rect {
    if t > 0. {
        base.enlarge(1. + Layout::FOCUS_GROWTH * t)
    } else {
        base
    }
}

fn pressed_tile(h: &Home, i: usize, mut tile: Rect) -> Rect {
    if h.focus.pressed == Hit::Tile(i) {
        tile = tile.enlarge(0.954);
    }
    tile
}

fn case_slot(layout: Layout, tile: Rect) -> Rect {
    Rect::centered(
        tile.x(),
        tile.y(),
        tile.w(),
        tile.h() * layout.case_height / layout.size,
    )
}

fn focus_growth(d: &mut Draw, h: &Home, active: bool) -> f32 {
    if !active || !d.show_focus {
        return 0.;
    }
    if !d.motion {
        return 1.;
    }
    let t = FocusSlide::progress(d.now, h.focus.selected_at);
    if t < 1. {
        d.animate();
    }
    t
}

fn paint_order(h: &Home, start: usize, end: usize) -> impl Iterator<Item = usize> {
    let b = &h.b;
    // Paint the sliding backing before its neighbours. Only a dragged item
    // needs to cover other tiles.
    let current = (start..end).contains(&b.cursor()).then_some(b.cursor());
    let dragging = h.focus.drag.is_some();
    current
        .filter(|_| !dragging)
        .into_iter()
        .chain((start..end).filter(|&i| i != b.cursor()))
        .chain(current.filter(|_| dragging))
}

pub(super) fn draw_page(
    d: &mut Draw,
    h: &Home,
    layout: Layout,
    index: usize,
    dx: f32,
    interactive: bool,
) -> Option<f32> {
    let b = &h.b;
    let start = index * layout.capacity();
    let end = b.items_count().min(start + layout.capacity());
    let cols = layout.grid.columns as usize;
    let mut row_top = f32::INFINITY;
    let panel = d.panel;
    let sliding = h.focus.drag.is_some() || dx != 0. || b.moving();
    let boundary = if layout.side() {
        panel.art_edge() - 20.
    } else {
        0.
    };
    if (start..end).contains(&b.cursor()) {
        d.previous_focus = d
            .previous_focus
            .filter(|slide| slide.on_page(b.cursor(), layout.capacity()));
    }
    for i in paint_order(h, start, end) {
        let Some(item) = b.items().get(i).and_then(|key| b.entry(key)) else {
            continue;
        };
        let base = layout.tile(i).offset(dx, 0.);
        if base.r + layout.size * 0.25 < boundary || base.l - layout.size * 0.25 > panel.w {
            continue;
        }
        let active = h.grid_focus() && b.cursor() == i;
        let live = h.running.suspended.contains(&item.key);
        let slot = tile_transform(d, h, layout, i, base, active);
        let focus = active.then_some(if sliding { Hit::None } else { Hit::Tile(i) });
        let frame = d.tile_at(item, slot, focus, live, layout.cover_pixels());

        if i / cols == b.cursor() / cols {
            // Only the pointed tip needs to clear the selected case.
            // The rest of the title clears taller neighbors in mixed rows.
            let tip = f32::from(!active) * Panel::CAPTION_TIP;
            row_top = row_top.min(frame.t + tip);
        }
        if interactive {
            d.node(
                Node::tile(
                    item,
                    Hit::Tile(i),
                    base,
                    TileState {
                        selected: active,
                        live,
                        moving: b.moving(),
                    },
                )
                .cell((i - start) / cols, i % cols),
            );
        }
    }
    (interactive && row_top.is_finite()).then_some(row_top)
}

/// Returns the settled page layout when the grid display is stationary (not
/// swiping pages, lifting rows, dragging, entering, or showing quick-jump).
/// Both active focus-slide frames and settled idle frames use this cached pipeline.
pub fn prepare_stationary_grid(
    h: &mut Home,
    slot: usize,
    time: i64,
    motion: bool,
) -> Option<Layout> {
    if slot != h.grid_slot()
        || h.b.items_count() == 0
        || h.b.moving()
        || h.focus.drag.is_some()
        || h.focus.jump.is_some()
        || h.focus.touch_at.is_some()
    {
        return None;
    }
    let mut layout = h.layout();
    h.focus.sync(&h.b, layout.panel.w - layout.shift * 2., time);
    if h.focus.pager.offset != 0. || h.focus.pager.crossed != 0 {
        return None;
    }
    if motion && h.focus.entered_at > 0 && time.saturating_sub(h.focus.entered_at) < 460 {
        return None;
    }
    let opacity = layout.animate_rows(&mut h.focus.rows, time, motion);
    if opacity < 255 {
        return None;
    }
    Some(layout)
}

/// Logical slot rectangle for tile `i` on a stationary grid page.
pub fn grid_tile_slot(h: &Home, layout: Layout, i: usize, active: bool, t: f32) -> (Rect, Rect) {
    let base = layout.tile(i);
    let tile = focused_tile(base, if active { t } else { 0. });
    (base, case_slot(layout, pressed_tile(h, i, tile)))
}
/// Paints the side hero artwork on single-screen wide layouts.
pub fn draw_grid_side_hero(d: &mut Draw, h: &Home, layout: Layout) {
    if layout.side()
        && let Some(item) = h.b.highlighted()
    {
        hero::title_art(d, item);
    }
}

/// Paints one grid tile at `slot`, returning its painted frame top edge.
pub fn draw_grid_tile(d: &mut Draw, h: &Home, layout: Layout, i: usize, active: bool) -> f32 {
    let b = &h.b;
    let Some(item) = b.items().get(i).and_then(|key| b.entry(key)) else {
        return f32::INFINITY;
    };
    let live = h.running.suspended.contains(&item.key);
    let t = focus_growth(d, h, active);
    let (base, slot) = grid_tile_slot(h, layout, i, active && d.show_focus, t);
    if active {
        d.previous_focus = d
            .previous_focus
            .filter(|slide| slide.on_page(i, layout.capacity()));
    }
    let focus = active.then_some(Hit::Tile(i));
    let frame = d.tile_at(item, slot, focus, live, layout.cover_pixels());
    let start = b.page_index() * layout.capacity();
    let cols = layout.grid.columns as usize;
    d.node(
        Node::tile(
            item,
            Hit::Tile(i),
            base,
            TileState {
                selected: active,
                live,
                moving: false,
            },
        )
        .cell((i - start) / cols, i % cols),
    );
    frame.t
}

/// Builds the accessibility node for tile `i` on a stationary grid page.
pub fn grid_tile_node(h: &Home, layout: Layout, i: usize, active: bool) -> Option<Node> {
    let b = &h.b;
    let item = b.items().get(i).and_then(|key| b.entry(key))?;
    let base = layout.tile(i);
    let start = b.page_index() * layout.capacity();
    let cols = layout.grid.columns as usize;
    let live = h.running.suspended.contains(&item.key);
    Some(
        Node::tile(
            item,
            Hit::Tile(i),
            base,
            TileState {
                selected: active,
                live,
                moving: false,
            },
        )
        .cell((i - start) / cols, i % cols),
    )
}
