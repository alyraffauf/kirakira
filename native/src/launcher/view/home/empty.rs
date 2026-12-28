use super::*;
use browser::Tab;
fn collection_icon(tab: &Tab) -> &'static str {
    match tab {
        Tab::Search => "magnifying-glass-bold",
        Tab::Favorites => "heart-fill",
        Tab::Recent => "clock-counter-clockwise-bold",
        Tab::Apps => "squares-four-fill",
        Tab::Folder(_) | Tab::Home | Tab::All => "folder-open-fill",
    }
}

pub(super) fn empty(d: &mut Draw, h: &Home, layout: Layout) {
    let b = &h.b;
    let p = d.p;
    let panel = d.panel;
    let empty = b.empty(h.hw.file_access, h.reading);
    let x = panel.w * 0.5 + layout.shift;
    let y = panel.h * 0.40;
    let size = panel.pick(196., 156.);
    let symbol = collection_icon(b.tab());
    d.glass(Rect::square(x, y, size), false);
    d.glyph(symbol, x, y, size * 0.61, p.accent_soft);
    let text = match (empty, b.tab()) {
        (Some(Empty::Scanning), _) => "Scanning library…",
        (Some(Empty::Customize), _) => "Customize your Home screen",
        (Some(_), _) => "Add your games",
        (None, Tab::Favorites) => "No favorites yet",
        (None, Tab::Apps) => "No apps available",
        (None, Tab::Recent) => "Nothing played yet",
        (None, Tab::Search) => "No matching games",
        (None, Tab::Home | Tab::All | Tab::Folder(_)) => "Empty folder",
    };
    let hint = match empty {
        Some(v) => v.hint(),
        None => match b.tab() {
            Tab::Favorites => "Hold a game, app or shortcut to add it to favorites.",
            Tab::Recent => "Games you open will appear here.",
            Tab::Search => "Change your filters or try another title.",
            Tab::Apps => "",
            Tab::Folder(_) | Tab::Home | Tab::All => "Open a game or app’s options to add it here.",
        },
    };
    let max = panel.w - 2. * layout.shift - 180.;
    d.fit(
        text,
        (x, y + size * 0.92),
        TextStyle::bold(54., p.ink, Align::Center),
        max,
    );
    d.fit(
        hint,
        (x, y + size * 0.92 + 59.),
        TextStyle::bold(36., p.muted, Align::Center),
        max,
    );
    d.node(
        Node::new(
            Hit::None,
            Rect::centered(x, y + 95., max, size + 250.),
            format!("{text} {hint}").trim_end(),
        )
        .kind(NodeKind::Text),
    );
    if empty != Some(Empty::Scanning) {
        let label = empty.map_or(
            match b.tab() {
                Tab::Search => "Change filters",
                Tab::Apps => "Back to Home",
                Tab::Home | Tab::All | Tab::Folder(_) | Tab::Recent | Tab::Favorites => {
                    "Browse games"
                }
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
                tone: KeyTone::Neutral,
            },
        );
        d.node(
            Node::new(Hit::Empty, area, label)
                .key(b.tab().as_key())
                .selected(h.grid_focus()),
        );
    }
}

pub(super) fn artwork(d: &mut Draw, h: &Home) {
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
            node.label.push_str(&widgets::progress_spoken(&h.progress));
        }
        if count > 1 {
            d.tree.pages = Some((true, true));
        }
    } else {
        // The grid owns the instructions and action. Keep the folder here.
        hero::collection(
            d,
            &b.title(),
            b.entry(b.tab().as_key()),
            collection_icon(b.tab()),
        );
    }
    if over_photo && d.show_focus && !h.running.suspended.is_empty() {
        hero::Stage::shade_header(d);
    }
    d.upper_status(h, None, over_photo);
}
