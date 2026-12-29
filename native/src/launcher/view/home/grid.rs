use super::*;
use crate::launcher::interaction::{StatusButton, SurfaceFocus};
use crate::library::entry::Entry;

/// Inputs to the page behind the moving focus. Cursor changes within a
/// settled row only matter when they change the dock or a pressed sprite.
#[derive(Clone, PartialEq, Eq)]
pub struct GridPageSignature {
    theme: &'static str,
    version: u64,
    tab: crate::library::browser::Tab,
    page: usize,
    density: Density,
    dual: bool,
    swapped: bool,
    buttons: (usize, bool),
    surface: SurfaceFocus,
    upper_status: Option<StatusButton>,
    pressed: Hit,
    cues: super::dock::DockCues,
    hw: crate::device::Hardware,
    suspended: std::collections::HashSet<String>,
    rows: [u32; crate::input::grid::MAX_ROWS],
}

impl GridPageSignature {
    pub fn new(h: &Home, layout: Layout) -> Self {
        let mut rows = [0; crate::input::grid::MAX_ROWS];
        for (r, y) in rows.iter_mut().enumerate().take(layout.grid.rows as usize) {
            *y = layout.center(r * layout.grid.columns as usize).1.to_bits();
        }
        Self {
            theme: h.palette().id,
            version: h.b.version(),
            tab: h.b.tab().clone(),
            page: h.b.page_index(),
            density: h.density,
            dual: h.dual,
            swapped: h.swapped(),
            buttons: (
                crate::launcher::pages::style(h),
                h.prefs.flag("swapAB", false),
            ),
            surface: h.b.surface(),
            upper_status: h.focus.upper_status,
            pressed: page_press(h),
            cues: super::dock::cues(h),
            hw: h.hw.clone(),
            suspended: h.running.suspended.clone(),
            rows,
        }
    }
}

fn page_press(h: &Home) -> Hit {
    if h.grid_focus() && h.focus.pressed == Hit::Tile(h.b.cursor()) {
        Hit::None
    } else {
        h.focus.pressed
    }
}

// Only the pointed tip must clear the selected case. Taller neighbors
// need clearance for the body of the caption.
fn caption_row_top(frame_top: f32, active: bool) -> f32 {
    if active {
        frame_top
    } else {
        frame_top + Panel::CAPTION_TIP
    }
}

/// Cached tops are page-relative and already include caption tip clearance.
pub fn neighbor_row_top(h: &Home, layout: Layout, tops: impl Iterator<Item = f32>) -> f32 {
    let cols = layout.grid.columns as usize;
    let cursor = h.b.cursor() % layout.capacity();
    tops.enumerate()
        .filter(|(i, top)| *i != cursor && i / cols == cursor / cols && top.is_finite())
        .map(|(_, top)| top)
        .fold(f32::INFINITY, f32::min)
}

fn tile_transform(
    d: &mut Draw,
    h: &Home,
    layout: Layout,
    i: usize,
    dx: f32,
    active: bool,
) -> (Rect, Rect) {
    let t = focus_growth(d, h, active);
    let (base, slot) = grid_tile_slot(h, layout, i, active, t);
    let base = base.offset(dx, 0.);
    let mut slot = slot.offset(dx, 0.);
    if h.focus
        .drag
        .as_ref()
        .is_some_and(|drag| drag.folder == Some(i))
    {
        d.round(base.enlarge(1.12), 40., d.p.accent_soft);
        d.edge(base.enlarge(1.12), 40., d.p.accent, 6.);
    }

    let cols = layout.grid.columns as usize;
    let index = i % layout.capacity();
    if d.motion && h.focus.entered_at > 0 {
        let stagger = (index % cols + index / cols) as i64 * 15;
        let t = ((d.now - h.focus.entered_at - stagger) as f32 / 235.).clamp(0., 1.);
        let u = 1. - t;
        if t < 1. {
            d.animate();
            slot = slot.offset(0., u * u * 27.).enlarge(1. - 0.17 * u * u);
        }
    }
    if active && let Some(drag) = h.focus.drag.as_ref() {
        if drag.folder.is_none() {
            d.round(base.enlarge(0.92), 34., alpha(d.p.accent, 38));
            d.edge(base.enlarge(0.92), 34., alpha(d.p.accent, 170), 4.);
        }
        // Keep the grab point under the finger even as rows shift.
        let (x, y) = drag.center();
        let scale = if drag.folder.is_some() { 0.72 } else { 1.06 };
        slot = Rect::centered(x, y, layout.size * scale, layout.case_height * scale);
    }
    (base, slot)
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
    let boundary = if layout.side() {
        panel.art_edge() - 20.
    } else {
        0.
    };
    for i in paint_order(h, start, end) {
        let base = layout.tile(i).offset(dx, 0.);
        if base.r + layout.size * 0.25 < boundary || base.l - layout.size * 0.25 > panel.w {
            continue;
        }
        let active = h.grid_focus() && b.cursor() == i;
        let top = paint_grid_tile(d, h, layout, i, active, dx, interactive);
        if i / cols == b.cursor() / cols {
            row_top = row_top.min(top);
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
        if let Some(folder) = h.b.side_cover_folder(item) {
            hero::folder_game(d, folder, item);
        } else {
            hero::title_art(d, item);
        }
    }
}

/// Include plate shadows, badges and the focus backing throughout a slide.
pub fn active_overlay_bounds(h: &Home, layout: Layout, previous: Option<FocusSlide>) -> Rect {
    let (_, slot) = grid_tile_slot(h, layout, h.b.cursor(), true, 1.);
    let pad = (slot.w().max(slot.h()) * 0.24).max(36.);
    let bounds = if let Some(slide) = previous {
        slot.union(slide.shown()).union(slide.origin())
    } else {
        slot
    };
    bounds.inset(-pad)
}

/// Returns the caption clearance for this tile, including the tip offset.
pub fn draw_grid_tile(d: &mut Draw, h: &Home, layout: Layout, i: usize, active: bool) -> f32 {
    paint_grid_tile(d, h, layout, i, active, 0., true)
}

fn paint_grid_tile(
    d: &mut Draw,
    h: &Home,
    layout: Layout,
    i: usize,
    active: bool,
    dx: f32,
    interactive: bool,
) -> f32 {
    let b = &h.b;
    let Some(item) = b.items().get(i).and_then(|key| b.entry(key)) else {
        return f32::INFINITY;
    };
    let live = h.running.suspended.contains(&item.key);
    let (base, slot) = tile_transform(d, h, layout, i, dx, active);
    if active {
        d.previous_focus = d
            .previous_focus
            .filter(|slide| slide.on_page(i, layout.capacity()));
    }
    let focus = active.then_some(if h.focus.drag.is_some() || dx != 0. || b.moving() {
        Hit::None
    } else {
        Hit::Tile(i)
    });
    let frame = d.tile_at(item, slot, focus, live, layout.cover_pixels());
    if interactive {
        d.node(tile_node(h, layout, item, i, active, live, base));
    }
    caption_row_top(frame.t, active)
}

/// Build a target without painting when Android reuses a recorded page.
pub fn grid_tile_node(h: &Home, layout: Layout, i: usize, active: bool) -> Option<Node> {
    let item = h.b.entry(h.b.items().get(i)?)?;
    let live = h.running.suspended.contains(&item.key);
    Some(tile_node(h, layout, item, i, active, live, layout.tile(i)))
}

fn tile_node(
    h: &Home,
    layout: Layout,
    item: &Entry,
    i: usize,
    active: bool,
    live: bool,
    base: Rect,
) -> Node {
    let cols = layout.grid.columns as usize;
    Node::tile(
        item,
        Hit::Tile(i),
        base,
        TileState {
            selected: active,
            live,
            moving: h.b.moving(),
        },
    )
    .cell(i % layout.capacity() / cols, i % cols)
}
