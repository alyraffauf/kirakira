//! Game details share a scrollable content area and a fixed controller bar.
//! A game without metadata fits in a small dialog even on a wide display.
use super::*;
use crate::library::{entry::Entry, screenshots};

const INSET: f32 = 38.;
const FOOTER: f32 = ACTION_BAR_HEIGHT;
const SHOTS: usize = 24;

fn cover(d: &mut Draw, e: &Entry) -> (Option<Image>, f32, f32) {
    if let Some((image, size)) = d.cover_art(e, 640) {
        let aspect = size.w / size.h;
        let (w, h) = if aspect >= 1. {
            let w = (208. * aspect.powf(0.32)).min(256.);
            (w, w / aspect)
        } else {
            let h = (208. * aspect.recip().powf(0.28)).min(238.);
            (h * aspect, h)
        };
        (Some(image), w, h)
    } else {
        (None, 208., 208.)
    }
}

fn draw_game_header(
    d: &mut Draw,
    h: &Home,
    e: &Entry,
    r: Rect,
    inline_facts: Option<&str>,
) -> String {
    let p = d.p;
    let suspended = h.running.suspended.contains(&e.key);
    let player = h.installed.name(&h.b.catalog(), &h.prefs, e);
    let mut note = crate::sessions::stats(e.playtime, e.plays);
    if h.b.has_achievements(&e.key)
        && let Some(score) = h.book.score(&e.key)
    {
        if !note.is_empty() {
            note.push_str("   ·   ");
        }
        note.push_str(&score.label());
    }
    let y = r.y() - if note.is_empty() { 0. } else { 18. };
    let platform = e.platform();
    let width = (d.width(platform, 28.) + 40.).min(r.w() - if suspended { 268. } else { 0. });
    let pill = Rect::new(r.l, y - 92., r.l + width, y - 42.);
    let (fill, edge, text) = p.system_pill(e.system_id());
    d.round(pill, 25., fill);
    d.edge(pill, 25., edge, 2.);
    d.fit(
        platform,
        (pill.x(), pill.y() + 10.),
        TextStyle::bold(28., text, Align::Center),
        pill.w() - 24.,
    );
    let mut state = "";
    let mut pill_right = pill.r;
    if suspended {
        let sp = Rect::new(pill.r + 14., pill.t, pill.r + 252., pill.b);
        d.round(sp, 25., p.button_secondary);
        let tint = p.pick(0xff087862, 0xff7af0cd);
        d.edge(sp, 25., alpha(tint, 140), 2.);
        state = "Suspended";
        d.fit(
            "●  Suspended",
            (sp.x(), sp.y() + 10.),
            TextStyle::bold(28., tint, Align::Center),
            sp.w() - 28.,
        );
        pill_right = sp.r;
    }
    if let Some(facts) = inline_facts
        && !facts.is_empty()
    {
        let facts_l = pill_right + 18.;
        let avail = (r.r - facts_l).max(1.);
        d.fit(
            facts,
            (facts_l, pill.y() + 10.),
            TextStyle::bold(29., p.muted, Align::Left),
            avail,
        );
    }
    d.fit(
        &e.title,
        (r.l, y + 20.),
        TextStyle::bold(52., p.ink, Align::Left),
        r.w(),
    );
    d.fit(
        &player,
        (r.l, y + 76.),
        TextStyle::bold(33., p.muted, Align::Left),
        r.w(),
    );
    if !note.is_empty() {
        d.fit(
            &note,
            (r.l, y + 116.),
            TextStyle::bold(30., p.muted, Align::Left),
            r.w(),
        );
    }
    [
        e.title.as_str(),
        platform,
        state,
        inline_facts.unwrap_or(""),
        &player,
        &note,
    ]
    .into_iter()
    .filter(|v| !v.is_empty())
    .collect::<Vec<_>>()
    .join(", ")
}

fn thumbnails(
    d: &mut Draw,
    e: &Entry,
    area: Rect,
    top: f32,
    parent: usize,
    offset: f32,
    tiles: usize,
) {
    let files = &e.art.screenshots;
    let count = files.len().min(SHOTS);
    let more = files.len() - count;
    if top >= area.b || top + 133. <= area.t {
        return;
    }
    for i in 0..tiles {
        let x = area.l + 252. * i as f32 - offset;
        let tile = Rect::new(x, top, x + 236., top + 133.);
        let visible = tile.intersection(area);
        if !visible.valid() {
            continue;
        }
        d.round(tile, 18., d.p.button_secondary);
        let title = if i < count {
            let file = &files[i];
            d.cover(&Image::File(file.clone(), 360), tile, 18.);
            format!(
                "Open screenshot {} of {}, {}",
                i + 1,
                files.len(),
                screenshots::caption(file)
            )
        } else {
            d.fit(
                &format!("+{more} more"),
                (tile.x(), tile.y() + 12.),
                TextStyle::bold(34., d.p.ink, Align::Center),
                tile.w() - 24.,
            );
            format!("Open remaining {more} screenshots")
        };
        d.edge(tile, 18., d.p.hairline, 2.);
        d.node(
            Node::new(Hit::Gallery(i), visible, title)
                .parent(parent)
                .key(files[i].to_string_lossy()),
        );
    }
}

fn actions(d: &mut Draw, h: &Home, s: &Sheet, r: Rect, e: &Entry) {
    buttons(d, h, r, s, e.art.screenshots.len());
}

struct Layout {
    tiles: usize,
    strip: f32,
    r: Rect,
    area: Rect,
    header: f32,
    content: f32,
    max_scroll: f32,
    inline_facts: Option<String>,
    copy: info::GameInfo,
    cover: (Option<Image>, f32, f32),
}

pub(super) fn show(d: &mut Draw, h: &Home, s: &mut Sheet) {
    let Some(e) = h.b.entry(&s.key) else {
        return;
    };
    let Body::Details { strip } = &mut s.body else {
        return;
    };
    let facts = info::facts(e);
    let tiles = e.art.screenshots.len().min(SHOTS + 1);
    let panel = d.panel;
    let width = if facts.is_some() {
        panel.pick(1526., 1194.)
    } else {
        1080.
    };
    let (image, w, h_cover) = cover(d, e);
    let suspended = h.running.suspended.contains(&e.key);
    let header_w = (width - INSET * 2. - w - INSET).max(0.);
    let pill_w = (d.width(e.platform(), 28.) + 40.).min(header_w);
    let inline_avail = header_w - pill_w - 18.;
    let header_facts = facts
        .as_deref()
        .filter(|text| !suspended && !text.is_empty() && d.width(text, 29.) <= inline_avail)
        .map(str::to_owned);
    let body_facts = if header_facts.is_some() {
        Some("")
    } else {
        facts.as_deref()
    };
    let copy = info::GameInfo::build(
        d,
        e,
        width - INSET * 2.,
        body_facts,
        info::InfoContext::Details,
    );
    let header = h_cover.max(208.);
    let content = 28. + header + copy.height + if tiles > 0 { 154. } else { 0. } + 22.;
    let height = (content + FOOTER).min(panel.h - 88.);
    let r = Rect::centered(panel.w * 0.5, panel.h * 0.5, width, height);
    let area = Rect::new(r.l + INSET, r.t + 6., r.r - INSET, r.b - FOOTER - 6.);
    let max_scroll = (content - height + FOOTER).max(0.);
    s.offset = s.offset.clamp(0., max_scroll);
    if tiles > 0 {
        let width = tiles as f32 * 252. - 16.;
        *strip = strip.clamp(0., (width - area.w()).max(0.));
    }
    let layout = Layout {
        tiles,
        strip: *strip,
        r,
        area,
        header,
        content,
        max_scroll,
        inline_facts: header_facts,
        copy,
        cover: (image, w, h_cover),
    };
    draw_details(d, h, s, e, layout);
}

fn draw_details(d: &mut Draw, h: &Home, s: &Sheet, e: &Entry, layout: Layout) {
    let Layout {
        tiles,
        strip,
        r,
        area,
        header,
        content,
        max_scroll,
        inline_facts,
        copy,
        cover: (image, w, h_cover),
    } = layout;
    d.sheet(r);
    let top = r.t + 28. - s.offset;
    d.save();
    d.clip(area, 0.);
    let art = Rect::centered(area.l + w / 2., top + header / 2., w, h_cover);
    if let Some(img) = image {
        d.cover(&img, art, 22.);
        d.edge(art, 22., d.p.hairline, 2.);
    } else {
        d.draw_face(e, art, None);
    }
    let rect = Rect::new(art.r + INSET, top, area.r, top + header);
    let title = draw_game_header(d, h, e, rect, inline_facts.as_deref());
    let mut node =
        Node::new(Hit::Scroll, area, format!("{title}\n{}", copy.text)).kind(NodeKind::Text);
    if max_scroll > 0. {
        node = node.scroll(s.offset > 0., s.offset < max_scroll);
    }
    let parent = d.node(node);
    copy.draw(d, area, top + header);
    if tiles > 0 {
        thumbnails(
            d,
            e,
            area,
            top + header + copy.height + 18.,
            parent,
            strip,
            tiles,
        );
    }
    d.restore();
    if max_scroll > 0. {
        widgets::scrollbar(
            d,
            Rect::new(r.r - 20., area.t + 29., r.r - 12., area.b),
            s.offset / max_scroll,
            area.h() / content,
        );
    }
    actions(d, h, s, r, e);
}
