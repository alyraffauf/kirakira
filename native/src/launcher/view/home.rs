//! The two displays share a selection. A narrow lower display and a
//! standalone widescreen use identical controls in different rectangles.
use super::*;
use crate::{
    launcher::{home::Home, interaction::DockButton},
    library::{
        browser::{self, Empty},
        search,
    },
};

const TOOL_NAMES: [&str; controls::COUNT] = ["Menu", "Grid size", "Quick controls", "Sort games"];

pub fn seasonal_effects(h: &Home) -> bool {
    h.prefs.flag("appearance.seasonalEffects", true)
}

pub fn particles_area(h: &Home, slot: usize) -> Rect {
    let panel = h.panels[slot];
    if slot != h.grid_slot() {
        panel.below_header()
    } else {
        let rects = Controls::library(h.layout()).rects;
        Rect::new(0., rects[0].b, panel.w, panel.dock() - 2.)
    }
}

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
        let label = match &h.focus.drag {
            Some(drag) if let Some(i) = drag.folder => {
                let title =
                    h.b.key_at(i, false)
                        .and_then(|key| h.b.entry(key))
                        .map_or("", |e| e.title.as_str());
                format!("Drop in {title}")
            }
            Some(_) if !h.b.home() => "Hold over Back for Home".into(),
            Some(_) if h.b.home() && h.b.selected().is_some_and(|e| !e.folder()) => {
                "Drop on Home or a folder".into()
            }
            _ => "Move".into(),
        };
        let folder = h.layout().folder;
        let left = if h.dragging() && !h.b.home() {
            rects[0].r
        } else {
            folder.map_or(0., |r| r.l)
        };
        let right = folder.map_or(panel.w, |r| r.r);
        d.fit(
            &label,
            (left + right) * 0.5,
            folder.map_or(88., |_| rects[0].y() + 16.),
            46.,
            right - left - 80.,
            d.p.ink,
            Align::Center,
        );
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

fn header(d: &mut Draw, h: &Home, layout: Layout, rects: &[Rect; controls::COUNT], opacity: u8) {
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

fn collection_icon(tab: &str) -> &'static str {
    match tab {
        browser::SEARCH => "magnifying-glass-bold",
        browser::FAVORITES => "heart-fill",
        browser::RECENT => "clock-counter-clockwise-bold",
        browser::APPS => "squares-four-fill",
        _ => "folder-open-fill",
    }
}

fn empty(d: &mut Draw, h: &Home, layout: Layout) {
    let b = &h.b;
    let p = d.p;
    let panel = d.panel;
    let empty = b.empty(h.hw.file_access, h.reading);
    let x = panel.w * 0.5 + layout.shift;
    let y = panel.h * 0.40;
    let size = panel.pick(196., 156.);
    let symbol = collection_icon(&b.tab);
    d.glass(Rect::square(x, y, size), false);
    d.glyph(symbol, x, y, size * 0.61, p.accent_soft);
    let text = match (empty, b.tab.as_str()) {
        (Some(Empty::Scanning), _) => "Scanning library…",
        (Some(Empty::Customize), _) => "Customize your Home screen",
        (Some(_), _) => "Add your games",
        (None, browser::FAVORITES) => "No favorites yet",
        (None, browser::APPS) => "No apps available",
        (None, browser::RECENT) => "Nothing played yet",
        (None, browser::SEARCH) => "No matching games",
        _ => "Empty folder",
    };
    let hint = match empty {
        Some(v) => v.hint(),
        None => match b.tab.as_str() {
            browser::FAVORITES => "Hold a game, app or shortcut to add it to favorites.",
            browser::RECENT => "Games you open will appear here.",
            browser::SEARCH => "Change your filters or try another title.",
            browser::APPS => "",
            _ => "Open a game or app’s options to add it here.",
        },
    };
    let max = panel.w - 2. * layout.shift - 180.;
    d.fit(text, x, y + size * 0.92, 54., max, p.ink, Align::Center);
    d.fit(
        hint,
        x,
        y + size * 0.92 + 59.,
        36.,
        max,
        p.muted,
        Align::Center,
    );
    d.node(
        Node::new(
            Hit::None,
            Rect::centered(x, y + 95., max, size + 250.),
            format!("{text} {hint}").trim_end(),
        )
        .role(Role::Text),
    );
    if empty != Some(Empty::Scanning) {
        let label = empty.map_or(
            match b.tab.as_str() {
                browser::SEARCH => "Change filters",
                browser::APPS => "Back to Home",
                _ => "Browse games",
            },
            Empty::label,
        );
        let area = Rect::centered(
            x,
            (y + size * 0.92 + 158.).min(panel.dock() - 115.),
            (d.width(label, 41.) + 146.).min(max),
            92.,
        );
        d.pearl_key(
            area,
            label,
            41.,
            KeyState {
                pressed: h.focus.pressed == Hit::Empty,
                selected: h.grid_focus(),
            },
        );
        d.node(
            Node::new(Hit::Empty, area, label)
                .key(&b.tab)
                .selected(h.grid_focus()),
        );
    }
}

fn draw_page(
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
    // Paint the sliding backing before its neighbours. Only a dragged item
    // needs to cover other tiles.
    let current = (start..end).contains(&b.cursor).then_some(b.cursor);
    if let Some(i) = current {
        d.previous_focus = d
            .previous_focus
            .filter(|slide| slide.on_page(i, layout.capacity()));
    }
    let dragging = h.focus.drag.is_some();
    for i in current
        .filter(|_| !dragging)
        .into_iter()
        .chain((start..end).filter(|&i| i != b.cursor))
        .chain(current.filter(|_| dragging))
    {
        let Some(item) = b.key_at(i, false).and_then(|key| b.entry(key)) else {
            continue;
        };
        let base = layout.tile(i).offset(dx, 0.);
        if base.r + layout.size * 0.25 < boundary || base.l - layout.size * 0.25 > panel.w {
            continue;
        }
        let active = h.grid_focus() && b.cursor == i;
        let live = h.running.suspended.contains(&item.key);
        let mut tile = base;
        if h.focus
            .drag
            .as_ref()
            .is_some_and(|drag| drag.folder == Some(i))
        {
            d.round(base.enlarge(1.12), 40., d.p.accent_soft);
            d.edge(base.enlarge(1.12), 40., d.p.accent, 6.);
        }
        if active && d.show_focus {
            let t = if d.motion {
                FocusSlide::progress(d.now, h.focus.selected_at)
            } else {
                1.
            };
            if t < 1. {
                d.animate();
            }
            tile = tile.enlarge(1. + Layout::FOCUS_GROWTH * t);
        }
        if d.motion && h.focus.entered_at > 0 {
            let stagger = ((i - start) % cols + (i - start) / cols) as i64 * 15;
            let t = ((d.now - h.focus.entered_at - stagger) as f32 / 235.).clamp(0., 1.);
            let u = 1. - t;
            if t < 1. {
                d.animate();
                tile = tile.offset(0., u * u * 27.).enlarge(1. - 0.17 * u * u);
            }
        }
        if h.focus.pressed == Hit::Tile(i) {
            tile = tile.enlarge(0.954);
        }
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
        let slot = Rect::centered(
            tile.x(),
            tile.y(),
            tile.w(),
            tile.h() * layout.case_height / layout.size,
        );
        let focus = active.then_some(if dragging || dx != 0. || b.moving() {
            Hit::None
        } else {
            Hit::Tile(i)
        });
        let frame = d.tile_at(item, slot, focus, live, layout.cover_pixels());
        if i / cols == b.cursor / cols {
            // Only the pointed tip needs to clear the selected case.
            // The rest of the title clears taller neighbors in mixed rows.
            row_top = row_top.min(if active {
                frame.t
            } else {
                frame.t + Panel::CAPTION_TIP
            });
        }
        if interactive {
            d.node(
                Node::tile(item, Hit::Tile(i), base, active, live, b.moving())
                    .cell((i - start) / cols, i % cols),
            );
        }
    }
    (interactive && row_top.is_finite()).then_some(row_top)
}

/// Paint Home behind the sheet without exposing its controls to touch or TalkBack.
pub fn draw_folder_background(d: &mut Draw, h: &Home, layout: Layout) {
    let Some(r) = layout.folder else { return };
    let home = Layout::home(d.panel, h.density, true);
    for (i, key) in h.b.home_backdrop(home.capacity()).iter().enumerate() {
        if let Some(item) = h.b.entry(key) {
            d.tile(item, home.tile(i), false, h.running.suspended.contains(key));
        }
    }
    super::dock::draw_tray(d, h, controls::Dock::new(home, &h.b));
    d.tree.nodes.clear();
    d.fill(d.panel.screen(), d.p.pick(0x66303a49, 0x99000000));
    d.sheet(r);
}

fn library(d: &mut Draw, h: &Home, mut layout: Layout, mut opacity: u8) {
    let panel = d.panel;
    let b = &h.b;
    let rects = Controls::library(layout).rects;
    draw_folder_background(d, h, layout);
    if layout.side()
        && let Some(item) = b.highlighted()
    {
        hero::title_art(d, item);
        if b.moving() {
            d.tree.nodes.clear();
        }
    }
    if b.items_count() == 0 && d.show_focus {
        empty(d, h, layout);
    } else if b.items_count() != 0 {
        let turn = &h.focus.pager;
        let index = b.page_index() as i32;
        let pages = b.pages() as i32;
        let width = panel.w - layout.shift * 2.;
        let page = (index + turn.crossed).rem_euclid(pages);
        let dx = turn.offset;
        let move_page = dx != 0. || turn.crossed != 0;
        let cols = layout.grid.columns as usize;
        let n = b
            .items_count()
            .saturating_sub(b.start())
            .min(layout.capacity());
        d.tree.collection = Some((n.div_ceil(cols), cols));
        if move_page {
            d.save();
            // Home fills the page up to the header. Keep the focus outline
            // visible as the first row and column slide into place.
            let mut clip = Rect::new(0., rects[0].b, panel.w, panel.dock());
            if b.home() {
                clip.l = layout.shift * 2.;
                clip.t -= Layout::MAX_FOCUS_BORDER;
            } else if layout.side() {
                clip.l = rects[0].l - 16.;
            }
            if let Some(r) = layout.folder {
                clip = Rect::new(r.l + 3., rects[0].b, r.r - 3., r.b - 75.);
            }
            d.clip(clip, 0.);
            if turn.duration > 0 {
                d.animate();
            }
        }
        let row_top = draw_page(d, h, layout, page as usize, dx, !move_page || page == index);
        if h.grid_focus() && b.selected().is_some() {
            if let Some(top) = row_top.filter(|_| !move_page) {
                layout.caption_above(top, layout.tile(b.cursor));
            } else {
                opacity = 0;
            }
        }
        if move_page {
            let sign = if dx > 0. { -1 } else { 1 };
            let next = (page + sign).rem_euclid(pages);
            if pages > 1 {
                draw_page(
                    d,
                    h,
                    layout,
                    next as usize,
                    dx + sign as f32 * width,
                    next == index && next != page,
                );
            }
            d.restore();
        }
    }
    if !d.show_focus {
        return;
    }
    header(d, h, layout, &rects, opacity);
    super::dock::footer(d, h, layout);
    if let Some((bucket, until)) = h.focus.jump
        && until > d.now
        && let Some(jumps) = b.jumps()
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

fn artwork(d: &mut Draw, h: &Home) {
    let b = &h.b;
    let (row, current) = b.highlighted_row();
    let count = row.len();
    let mut over_photo = false;
    if current < count {
        d.sliding_pages(&h.focus.artwork, current, count, |d, i| {
            if let Some(item) = row.get(i).and_then(|k| b.entry(k)) {
                over_photo |= hero::title_art(d, item);
            }
        });
        if let Some(node) = d.tree.nodes.iter_mut().find(|n| n.hit == Hit::Artwork)
            && h.progress.contains(" / ")
        {
            node.label.push_str(", ");
            node.label.push_str(&h.progress.replace(" / ", " of "));
        }
        if count > 1 {
            d.tree.pages = Some((true, true));
        }
    } else {
        // The grid owns the instructions and action. Keep the folder here.
        hero::collection(d, &b.title(), b.entry(&b.tab), collection_icon(&b.tab));
    }
    if over_photo && d.show_focus && !h.running.suspended.is_empty() {
        hero::Stage::shade_header(d);
    }
    d.upper_status(h, None, over_photo);
}

impl Draw<'_> {
    pub fn background(&mut self, h: &Home, upper: bool) {
        self.backdrop(upper);
        if let Some(file) = &h.wallpapers[usize::from(upper)] {
            let screen = self.panel.screen();
            if self.cover(&Image::File(file.clone(), 2048), screen, 0.) {
                self.fill(
                    screen,
                    alpha(self.p.canvas, if self.p.dark { 91 } else { 54 }),
                );
            }
        }
    }
}

pub fn library_screen(d: &mut Draw, h: &mut Home, slot: usize) {
    let upper = slot != h.grid_slot();
    d.background(h, upper);
    if seasonal_effects(h) {
        d.particles(particles_area(h, slot), 18);
    }
    library_foreground(d, h, slot);
}

/// Paints the foreground of the library screen (everything above backdrop and particles).
pub fn library_foreground(d: &mut Draw, h: &mut Home, slot: usize) {
    let upper = slot != h.grid_slot();
    if upper {
        if h.focus.artwork.tick(d.panel.w, d.now) {
            d.animate();
        }
        artwork(d, h);
        if h.b.moving() {
            d.tree = Tree::default();
        }
        if !d.show_focus {
            return;
        }
        h.focus.targets.clear();
        for n in &d.tree.nodes {
            if let Hit::Status(i) = n.hit {
                h.focus.targets.push((i, n.rect.x() / d.panel.w));
            }
        }
        if h.focus
            .status
            .is_some_and(|k| !h.focus.targets.iter().any(|t| t.0 == k))
        {
            h.focus.status = None;
        }
    } else {
        let mut layout = h.layout();
        h.focus.sync(&h.b, d.panel.w - layout.shift * 2., d.now);
        let moving = h.focus.pager.offset != 0. || h.focus.pager.crossed != 0;
        let opacity = layout.animate_rows(&mut h.focus.rows, d.now, d.motion && !moving);
        if opacity < 255 {
            d.animate();
        }
        if let Some(delay) = preload::delay(h) {
            d.after(delay);
        }
        library(d, h, layout, opacity);
    }
}

/// Returns the settled page layout when the grid display is stationary (not
/// swiping pages, lifting rows, dragging, entering, or showing quick-jump).
/// Both active focus-slide frames and settled idle frames use this cached pipeline.
pub fn grid_stationary(h: &mut Home, slot: usize, time: i64, motion: bool) -> Option<Layout> {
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
    let mut tile = base;
    if active {
        tile = tile.enlarge(1. + Layout::FOCUS_GROWTH * t);
    }
    if h.focus.pressed == Hit::Tile(i) {
        tile = tile.enlarge(0.954);
    }
    let slot = Rect::centered(
        tile.x(),
        tile.y(),
        tile.w(),
        tile.h() * layout.case_height / layout.size,
    );
    (base, slot)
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
    let Some(item) = b.key_at(i, false).and_then(|key| b.entry(key)) else {
        return f32::INFINITY;
    };
    let live = h.running.suspended.contains(&item.key);
    let t = if active && d.show_focus {
        if d.motion {
            FocusSlide::progress(d.now, h.focus.selected_at)
        } else {
            1.
        }
    } else {
        0.
    };
    if active && d.show_focus && t < 1. {
        d.animate();
    }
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
        Node::tile(item, Hit::Tile(i), base, active, live, false)
            .cell((i - start) / cols, i % cols),
    );
    frame.t
}

/// Builds the accessibility node for tile `i` on a stationary grid page.
pub fn grid_tile_node(h: &Home, layout: Layout, i: usize, active: bool) -> Option<Node> {
    let b = &h.b;
    let item = b.key_at(i, false).and_then(|key| b.entry(key))?;
    let base = layout.tile(i);
    let start = b.page_index() * layout.capacity();
    let cols = layout.grid.columns as usize;
    let live = h.running.suspended.contains(&item.key);
    Some(
        Node::tile(item, Hit::Tile(i), base, active, live, false)
            .cell((i - start) / cols, i % cols),
    )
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
    if h.focus.status.is_some() {
        return;
    }
    if h.grid_focus() && h.b.selected().is_some() {
        if !row_top.is_finite() {
            return;
        }
        layout.caption_above(row_top, layout.tile(h.b.cursor));
    }
    caption(d, h, layout);
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        artwork::material::Surface,
        launcher::interaction::status::QUICK,
        testing::{Canvas, example, home, screen, tree},
    };

    #[test]
    fn the_cursor_follows_focus_off_the_grid_and_onto_the_other_display() {
        for dual in [false, true] {
            let mut h = home(dual);
            let grid = h.grid_slot();
            for node in tree(&mut h, grid).nodes {
                h.focus.reset(h.now);
                match node.hit {
                    Hit::Tool(i) => h.focus.tool = Some(i),
                    Hit::Dock(button) => h.focus.dock = Some(button),
                    _ => continue,
                }
                assert_eq!(tree(&mut h, grid).active().unwrap().hit, node.hit);
            }
            if dual {
                h.focus.status = Some(QUICK);
                assert!(tree(&mut h, grid).active().is_none());
                assert_eq!(tree(&mut h, 0).active().unwrap().hit, Hit::Status(QUICK));
            }
        }
    }

    #[test]
    fn now_playing_keeps_its_target_until_the_last_session_leaves() {
        use crate::launcher::interaction::status::PLAYING;
        let mut h = home(true);
        h.tab(browser::APPS);
        h.running.suspended.insert(h.b.app_keys()[0].clone());
        h.running.title = "App 0".into();
        h.b.go(1);
        let mut idle = Canvas::default();
        let mut d = Draw::new(&mut idle, h.panels[0], h.palette(), h.now, false);
        library_screen(&mut d, &mut h, 0);
        let first = d.tree;
        assert!(idle.labels.contains(&h.running.title));
        assert!(!idle.labels.iter().any(|s| s == "Now playing"));
        let button = first
            .nodes
            .iter()
            .find(|n| n.hit == Hit::Status(PLAYING))
            .unwrap();
        h.focus.status = Some(PLAYING);
        h.running.suspended.insert(h.b.app_keys()[1].clone());
        h.running.title = "Second app (+1)".into();
        let mut canvas = Canvas::default();
        let mut d = Draw::new(&mut canvas, h.panels[0], h.palette(), h.now, false);
        library_screen(&mut d, &mut h, 0);
        let selected = d.tree.active().unwrap();
        assert_eq!(selected.rect.l, button.rect.l);
        assert_eq!(selected.hit, button.hit);
        assert_eq!(selected.label, "Now playing, Second app (+1)");
        assert!(canvas.labels.iter().any(|s| s == "View sessions"));
        assert!(canvas.labels.contains(&h.running.title));

        h.set_running(Default::default());
        assert!(h.focus.status.is_none());
        assert!(!h.focus.targets.iter().any(|t| t.0 == PLAYING));
        assert!(tree(&mut h, 1).active().is_some());
        assert!(!tree(&mut h, 0).nodes.iter().any(|n| n.hit == button.hit));
    }

    #[test]
    fn artwork_and_header_never_compete_for_the_same_press() {
        use crate::launcher::interaction::status::{HOME, PLAYING, SETTINGS};
        let mut h = home(true);
        h.running.suspended.insert(h.b.app_keys()[0].clone());
        h.running.title = "An unusually long suspended game title ".repeat(3);
        h.progress = "1234 / 5678 earned".into();
        for (width, height) in [(1920, 1080), (1280, 960), (640, 480)] {
            h.attach([screen(width, height); 2], true);
            for time in ["9:41", "11:59 PM"] {
                h.hw.time = time.into();
                let mut end = 0.;
                for i in [HOME, PLAYING, QUICK, SETTINGS] {
                    h.focus.status = Some(i);
                    let t = tree(&mut h, 0);
                    let target = t.active().unwrap();
                    let r = target.rect;
                    assert_eq!(target.hit, Hit::Status(i));
                    assert_eq!(t.hit(r.x(), r.y()), target.hit);
                    assert!(r.l >= end && r.w() >= 100. && r.h() >= 100.);
                    if i == PLAYING {
                        assert!(r.w() >= 108. + 100., "no room for the session title");
                    }
                    end = r.r;
                    let progress = t
                        .nodes
                        .iter()
                        .find(|n| n.label == "1234 of 5678 earned")
                        .unwrap();
                    assert!(!r.intersects(progress.rect));
                    let artwork = t.nodes.iter().find(|n| n.hit == Hit::Artwork).unwrap();
                    assert!(!r.intersects(artwork.rect));
                    assert_eq!(t.hit(artwork.rect.x(), artwork.rect.y()), Hit::Artwork);
                }
            }
        }
    }

    #[test]
    fn app_and_settings_hearts_clear_the_header_on_both_displays() {
        use crate::library::{browser::APPS, shelf::SETTINGS};
        for swap in [false, true] {
            let mut h = home(true);
            h.prefs.set("swap", swap);
            h.attach([screen(1280, 720), screen(1280, 960)], true);
            let slot = h.grid_slot();
            for tab in [APPS, SETTINGS] {
                h.tab(tab);
                for density in Density::ALL {
                    h.set_density(density);
                    for i in 0..h.b.items_count() {
                        h.b.go(i);
                        h.refresh_layout();
                        h.now += 1000;
                        let t = tree(&mut h, slot);
                        let heart = t.nodes.iter().find(|n| n.hit == Hit::Favorite).unwrap();
                        // The target can be clipped at the header. Tap the painted glyph.
                        let r = heart.rect;
                        assert_eq!(t.hit(r.x(), r.b - 42.), Hit::Favorite);
                        assert!(r.b <= t.active().unwrap().rect.t + 0.01);
                    }
                }
            }
        }
    }

    #[test]
    fn game_label_follows_the_case_without_covering_a_button() {
        for (dual, width, height, art) in [
            (false, 1920, 1080, true),
            (false, 1280, 720, false),
            (false, 640, 480, false),
            (false, 720, 720, false),
            (false, 1280, 800, true),
            (true, 1280, 960, true),
            (false, 2560, 1440, false),
            (false, 2560, 1440, true),
        ] {
            let mut h = home(dual);
            h.attach([screen(width, height); 2], dual);
            for count in [4, 17, 51] {
                let mut scan = example(1, count, 0);
                if art {
                    scan.games[0].art.hero.path = Some("hero.jpg".into());
                }
                for game in &mut scan.games {
                    game.art.cover.path = Some("case.png".into());
                }
                h.install(scan, Default::default());
                h.tab("sys0");
                for density in Density::ALL {
                    h.set_density(density);
                    let cols = h.layout().grid.columns as usize;
                    for i in (0..count).step_by(cols).chain([count - 1]) {
                        h.b.go(i);
                        for (w, height) in [(398, 680), (1000, 696), (1600, 900)] {
                            check_game_caption(&mut h, w, height);
                        }
                    }
                }
            }
        }
    }

    fn check_game_caption(h: &mut Home, w: i32, height: i32) {
        let slot = h.grid_slot();
        let layout = h.layout();
        let mut canvas = Canvas::default();
        canvas.cover_size = Some(Size::new(w, height));
        let mut d = Draw::new(&mut canvas, layout.panel, h.palette(), h.now, false);
        library_screen(&mut d, h, slot);
        let t = d.tree;
        let heart = t.nodes.iter().find(|n| n.hit == Hit::Favorite).unwrap();
        assert_eq!(heart.key, h.b.selected().unwrap().key);
        assert_eq!(t.hit(heart.rect.x(), heart.rect.y()), Hit::Favorite);
        for n in &t.nodes {
            if n.hit != Hit::Favorite {
                assert!(!n.rect.intersects(heart.rect), "{n:?} {heart:?}");
            }
            if let Hit::Tile(j) = n.hit {
                assert_eq!(n.rect, layout.tile(j));
                assert_eq!(t.hit(n.rect.x(), n.rect.y()), n.hit);
            }
        }
        let frame = canvas
            .images
            .iter()
            .find(|(image, _)| {
                matches!(
                    image,
                    Image::Surface {
                        kind: Surface::Case { active: true },
                        ..
                    }
                )
            })
            .unwrap()
            .1
            .enlarge(0.8);
        // Follow the art until the heart reaches the square tap target.
        let cell = t.active().unwrap().rect;
        let gap = frame.t - heart.rect.b;
        assert!(
            gap >= 22. && (gap <= 45. || (heart.rect.b - cell.t).abs() < 0.01),
            "{heart:?} {frame:?}"
        );
    }

    #[test]
    fn moving_sideways_from_a_folder_to_a_game_keeps_home_tiles_in_place() {
        let mut h = home(false);
        h.install(example(1, 1, 0), Default::default());
        let game = h.b.games().next().unwrap().key.clone();
        h.b.set_pin(&mut h.prefs, crate::library::shelf::HOME, &game, true);
        h.b.go(0);
        assert!(h.b.selected().unwrap().folder());
        let before = h.layout();
        h.b.focus(&game);
        assert_eq!(h.b.selected().unwrap().key, game);
        let t = tree(&mut h, 0);
        let heart = t
            .nodes
            .iter()
            .find(|n| n.hit == Hit::Favorite)
            .unwrap()
            .rect;
        assert!(heart.valid());
        assert_eq!(t.hit(heart.x(), heart.y()), Hit::Favorite);
        assert!(
            Controls::library(before)
                .rects
                .iter()
                .all(|r| !r.intersects(heart))
        );
        for i in 0..h.b.items_count() {
            assert_eq!(before.tile(i), h.layout().tile(i));
        }
    }

    #[test]
    fn jumping_two_rows_moves_them_together_and_eases_both_ends() {
        let mut h = home(true);
        h.install(example(1, 17, 0), Default::default());
        h.tab("sys0");
        h.set_density(Density::Compact);
        let slot = h.grid_slot();
        let positions = |t: Tree| {
            [0, 6, 12].map(|i| {
                t.nodes
                    .iter()
                    .find(|n| n.hit == Hit::Tile(i))
                    .unwrap()
                    .rect
                    .y()
            })
        };
        let at_rest = positions(tree(&mut h, slot));
        h.b.go(13);
        let start = h.now;
        let mut last = 0.;
        for ms in [0, 16, 64, 96, 128, 174, 190] {
            h.now = start + ms;
            let ys = positions(tree(&mut h, slot));
            let rise = at_rest[0] - ys[0];
            assert!(
                (rise - (at_rest[1] - ys[1])).abs() < 0.01,
                "rows split at {ms} ms"
            );
            assert_eq!(ys[2], at_rest[2]);
            assert!(rise >= last);
            if ms == 16 || ms == 190 {
                assert!(rise - last < 4., "abrupt move at {ms} ms");
            }
            last = rise;
        }
        assert!(last > 70.);
        let settled = positions(tree(&mut h, slot));
        h.key(crate::input::Key::Right, false);
        assert_eq!(h.b.cursor, 14);
        assert_eq!(positions(tree(&mut h, slot)), settled);
    }

    #[test]
    fn disabling_motion_settles_an_interrupted_slide_without_replaying_it() {
        let mut h = home(true);
        h.tab("sys0");
        let slot = h.grid_slot();
        let tile = |t: &Tree| t.nodes.iter().find(|n| n.hit == Hit::Tile(0)).unwrap().rect;
        let before = tile(&tree(&mut h, slot));
        h.key(crate::input::Key::Down, false);
        assert_eq!(tile(&tree(&mut h, slot)), before);
        h.now += 50;
        let mut canvas = Canvas::default();
        let mut d = Draw::new(&mut canvas, h.panel(), h.palette(), h.now, false);
        library_screen(&mut d, &mut h, slot);
        let after = h.layout().tile(0);
        assert!(after.t < before.t);
        assert_eq!(tile(&d.tree), after);
        assert!(d.tree.nodes.iter().any(|n| n.hit == Hit::Favorite));
        assert_eq!(tile(&tree(&mut h, slot)), after);
    }

    #[test]
    fn moving_the_gap_keeps_touch_and_focus_on_the_painted_rows() {
        let mut h = home(true);
        h.install(example(1, 17, 0), Default::default());
        h.tab("sys0");
        h.set_density(Density::Compact);
        let slot = h.grid_slot();
        let top = |t: &Tree| t.nodes.iter().find(|n| n.hit == Hit::Tile(0)).unwrap().rect;
        let at_rest = top(&tree(&mut h, slot));
        h.b.go(13);
        assert_eq!(top(&tree(&mut h, slot)), at_rest);
        h.now += 60;
        let moving = tree(&mut h, slot);
        assert!(!moving.nodes.iter().any(|n| n.hit == Hit::Favorite));
        let raised = top(&moving);
        assert!(raised.t < at_rest.t);
        let hit = moving.hit(raised.x(), raised.y());
        assert_eq!(hit, Hit::Tile(0));
        assert_eq!(h.activate(hit, Gesture::Tap, false), None);
        assert_eq!(h.b.cursor, 0);
        assert_eq!(top(&tree(&mut h, slot)), raised);
        h.now += 160;
        let settled = tree(&mut h, slot);
        assert_eq!(top(&settled), at_rest);
        assert!(settled.nodes.iter().any(|n| n.hit == Hit::Favorite));
    }

    #[test]
    fn layered_grid_helpers_match_library_screen_targets() {
        for dual in [false, true] {
            let mut h = home(dual);
            h.install(example(1, 14, 0), Default::default());
            h.tab("sys0");
            h.b.go(2);
            h.refresh_layout();
            h.now += 1000;
            let slot = h.grid_slot();

            let expected = tree(&mut h, slot);
            let now = h.now;
            let layout = grid_stationary(&mut h, slot, now, true).expect("stationary grid");
            let panel = h.panels[slot];
            let start = h.b.page_index() * layout.capacity();
            let end = h.b.items_count().min(start + layout.capacity());
            let active = h.b.cursor;

            let mut canvas = Canvas::default();
            let mut d = Draw::new(&mut canvas, panel, h.palette(), h.now, true);
            draw_grid_side_hero(&mut d, &h, layout);
            draw_grid_header(&mut d, &h, layout);
            let mut row_top = f32::INFINITY;
            let cols = layout.grid.columns as usize;
            let active_row = (active - start) / cols;
            for i in start..end {
                let top = draw_grid_tile(&mut d, &h, layout, i, i == active);
                if (i - start) / cols == active_row {
                    row_top = row_top.min(top);
                }
                let node = grid_tile_node(&h, layout, i, i == active).unwrap();
                let drawn = d.tree.nodes.iter().find(|n| n.hit == Hit::Tile(i)).unwrap();
                assert_eq!(node.hit, drawn.hit);
                assert_eq!(node.rect, drawn.rect);
                assert_eq!(node.selected, drawn.selected);
                assert_eq!(node.key, drawn.key);
            }
            draw_grid_dock(&mut d, &h, layout);
            draw_grid_caption(&mut d, &h, layout, row_top);

            assert_eq!(d.tree.pages, expected.pages);
            assert_eq!(d.tree.nodes.len(), expected.nodes.len());
            for want in &expected.nodes {
                let got = d
                    .tree
                    .nodes
                    .iter()
                    .find(|n| n.hit == want.hit)
                    .unwrap_or_else(|| panic!("missing hit {:?} (dual={dual})", want.hit));
                assert_eq!(got.rect, want.rect, "rect mismatch for {:?}", want.hit);
                assert_eq!(
                    got.selected, want.selected,
                    "selected mismatch for {:?}",
                    want.hit
                );
            }
        }
    }
}
