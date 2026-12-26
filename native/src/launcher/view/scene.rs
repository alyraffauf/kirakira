//! Platform independent drawing and interaction. Nothing in a frame owns
//! a View or a bitmap. A renderer can replay these operations on any panel.
use super::Hit;
use crate::launcher::{
    home::Home,
    interaction::DockButton,
    layout::*,
    pages::{Page, Pages},
    palette::*,
    panels::Sheets,
};
use crate::library::entry::Component;
use std::{borrow::Cow, path::PathBuf};
pub const WHITE: Color = 0xffffffff;
pub const BLACK: Color = 0xff000000;

#[derive(Debug, Clone, Copy, Eq, PartialEq, Hash)]
pub enum Weight {
    Normal,
    Bold,
    Heavy,
}
#[derive(Debug, Clone, Copy, Eq, PartialEq)]
pub enum Align {
    Left,
    Center,
    Right,
}
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Point {
    Move(f32, f32),
    Line(f32, f32),
    Quad(f32, f32, f32, f32),
    Curve(f32, f32, f32, f32, f32, f32),
    Close,
}
#[derive(Clone, Copy)]
pub enum Shape<'a> {
    Box(Rect, f32),
    Circle(f32, f32, f32),
    Path(&'a [Point]),
    Line(f32, f32, f32, f32),
    Dots(&'a [f32]),
}
#[derive(Clone, Copy)]
pub enum Ink<'a> {
    Solid(Color),
    Stroke(Color, f32),
    Linear(f32, f32, f32, f32, &'a [Color]),
    Radial(f32, f32, f32, &'a [Color]),
}
#[derive(Clone, Debug, Hash, Eq, PartialEq)]
pub enum Image {
    Backdrop {
        width: i32,
        height: i32,
        theme: &'static str,
        top: bool,
    },
    Glyph(String),
    Portrait(String),
    Surface(crate::artwork::material::Surface),
    File(PathBuf, u16),
    Cover(PathBuf, u16),
    Icon(Component),
    EmbeddedCover(PathBuf, u16),
    EmbeddedHero(PathBuf),
    Pdf(PathBuf, usize, u16),
    Blur(PathBuf),
    BlurIcon(Component),
}
#[derive(Clone, Copy, Debug)]
pub struct Size {
    pub w: f32,
    pub h: f32,
    pub focus: f32,
}
impl Size {
    pub fn new(w: i32, h: i32) -> Self {
        Self {
            w: w as f32,
            h: h as f32,
            focus: 0.5,
        }
    }
}
#[derive(Clone, Copy)]
pub enum Op<'a> {
    Draw(Shape<'a>, Ink<'a>),
    Image(&'a Image, Rect, Color),
    ClippedImage(&'a Image, Rect, Shape<'a>),
    Text(&'a str, f32, f32, f32, Color, Weight, Align),
    Save,
    Layer(Rect, u8),
    Restore,
    Clip(Shape<'a>),
    Translate(f32, f32),
    Scale(f32, f32),
    Rotate(f32),
}
pub trait Painter {
    fn draw(&mut self, op: Op<'_>);
    fn measure(&mut self, text: &str, size: f32, weight: Weight) -> f32;
    /// Enqueue a decode on the first miss. The UI will redraw when ready.
    fn request(&mut self, image: &Image) -> Option<Size>;
    fn failed(&self, _image: &Image) -> bool {
        false
    }
}
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub enum Role {
    #[default]
    Button,
    Text,
    Switch,
    Radio,
    Slider,
    Grid,
    List,
    Option,
    Input,
    Image,
}
impl Role {
    pub fn class(self) -> &'static str {
        match self {
            Self::Button => "android.widget.Button",
            Self::Text | Self::Option => "android.widget.TextView",
            Self::Switch => "android.widget.Switch",
            Self::Radio => "android.widget.RadioButton",
            Self::Slider => "android.widget.SeekBar",
            Self::List => "android.widget.ListView",
            Self::Grid => "android.widget.GridView",
            Self::Input => "android.widget.EditText",
            Self::Image => "android.widget.ImageView",
        }
    }
}
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Slider {
    pub minimum: i32,
    pub percent: i32,
}
impl Slider {
    pub fn fraction(self) -> f32 {
        (self.percent - self.minimum) as f32 / (100 - self.minimum) as f32
    }
    pub fn at(self, fraction: f32) -> i32 {
        self.minimum + (fraction.clamp(0., 1.) * (100 - self.minimum) as f32).round() as i32
    }
}
#[derive(Clone, Debug, PartialEq)]
pub struct Node {
    pub id: i32,
    pub key: String,
    pub rect: Rect,
    pub hit: Hit,
    pub role: Role,
    pub label: String,
    pub selected: bool,
    pub checked: Option<bool>,
    pub enabled: bool,
    pub hold: Option<&'static str>,
    pub preview: bool,
    pub extra: Vec<&'static str>,
    pub parent: Option<usize>,
    pub scroll: Option<(bool, bool)>,
    pub value: Option<Slider>,
    pub cell: Option<(usize, usize)>,
}
impl Node {
    pub fn new(hit: Hit, rect: Rect, label: impl Into<String>) -> Self {
        Self {
            id: 0,
            key: String::new(),
            rect,
            hit,
            label: label.into(),
            role: Role::Button,
            selected: false,
            checked: None,
            enabled: true,
            hold: None,
            preview: false,
            extra: vec![],
            parent: None,
            scroll: None,
            value: None,
            cell: None,
        }
    }
    pub fn key(mut self, key: impl Into<String>) -> Self {
        self.key = key.into();
        self
    }
    pub fn role(mut self, r: Role) -> Self {
        self.role = r;
        self
    }
    pub fn selected(mut self, s: bool) -> Self {
        self.selected = s;
        self
    }
    pub fn enabled(mut self, on: bool) -> Self {
        self.enabled = on;
        self
    }
    pub fn toggle(mut self, v: bool) -> Self {
        self.checked = Some(v);
        self.role = Role::Switch;
        self
    }
    pub fn radio(mut self, v: bool) -> Self {
        self.checked = Some(v);
        self.role = Role::Radio;
        self
    }
    pub fn hold(mut self, s: &'static str) -> Self {
        self.hold = Some(s);
        self
    }
    pub fn preview(mut self) -> Self {
        self.preview = true;
        self
    }
    pub fn extra(mut self, s: &'static str) -> Self {
        self.extra.push(s);
        self
    }
    pub fn scroll(mut self, back: bool, forward: bool) -> Self {
        self.scroll = Some((back, forward));
        self
    }
    pub fn parent(mut self, index: usize) -> Self {
        self.parent = Some(index);
        self
    }
    pub fn cell(mut self, row: usize, col: usize) -> Self {
        self.cell = Some((row, col));
        self
    }
    pub fn slider(mut self, value: Slider) -> Self {
        self.value = Some(value);
        self.role = Role::Slider;
        self.scroll(value.percent > value.minimum, value.percent < 100)
    }
    pub fn clickable(&self) -> bool {
        self.enabled
            && self.hit != Hit::None
            && !matches!(
                self.role,
                Role::List | Role::Grid | Role::Text | Role::Slider
            )
    }
}
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct ScreenId {
    serial: u64,
    page: Option<(Page, u64)>,
    grid_display: Option<usize>,
}

pub fn screen_id(h: &Home, sheets: &Sheets, pages: &Pages) -> ScreenId {
    // A sheet owns the controls while it covers a page.
    let page = if sheets.open() {
        None
    } else {
        pages.identity()
    };
    ScreenId {
        serial: sheets.serial,
        page,
        grid_display: h.dual.then(|| h.grid_slot()),
    }
}

#[derive(Clone, Debug, Default, PartialEq)]
pub struct Tree {
    pub screen: ScreenId,
    pub modal: Option<Rect>,
    pub editor: Option<Rect>,
    pub nodes: Vec<Node>,
    pub pages: Option<(bool, bool)>,
    pub collection: Option<(usize, usize)>,
}
impl Tree {
    #[cfg(test)]
    pub fn hit(&self, x: f32, y: f32) -> Hit {
        self.target(x, y).0
    }
    pub fn target(&self, x: f32, y: f32) -> (Hit, Option<&Node>) {
        let node = self
            .nodes
            .iter()
            .rev()
            .find(|n| n.enabled && n.hit != Hit::None && n.rect.contains(x, y));
        match node {
            Some(n) => (n.hit, node),
            None if self.modal.is_some_and(|r| !r.contains(x, y)) => (Hit::Shade, None),
            None => (Hit::None, None),
        }
    }
    pub fn find(&self, id: i32) -> Option<&Node> {
        self.nodes.iter().find(|n| n.id == id)
    }
    // The library or a session list can change before Android paints the next frame.
    pub fn accepts(
        &self,
        id: i32,
        browser: &crate::library::browser::Browser,
        screen: ScreenId,
    ) -> bool {
        if self.screen != screen {
            return false;
        }
        let Some(node) = self.find(id) else {
            return id <= 0;
        };
        match node.hit {
            Hit::Tool(0) => browser.tab == node.key,
            Hit::Empty => browser.tab == node.key && browser.items_count() == 0,
            Hit::Dock(DockButton::Add) => {
                browser.tray_keys().is_empty()
                    && browser.selected().is_some_and(|e| e.key == node.key)
            }
            Hit::Tile(i) => browser.key_at(i, false) == Some(&node.key),
            Hit::Tray(i) => browser.key_at(i, true) == Some(&node.key),
            Hit::App(i) => browser.app_keys().get(i) == Some(&node.key),
            Hit::Artwork | Hit::Favorite => {
                browser.highlighted().is_some_and(|e| e.key == node.key)
            }
            _ => true,
        }
    }
    pub fn active(&self) -> Option<&Node> {
        self.nodes.iter().find(|n| n.selected)
    }
    pub fn assign(&mut self, previous: &Tree, next: &mut i32) {
        let reusable = if self.screen == previous.screen {
            &previous.nodes[..]
        } else {
            &[]
        };
        let lookup = (reusable.len() > 16).then(|| {
            let mut map = std::collections::HashMap::with_capacity(reusable.len());
            for n in reusable {
                map.entry((n.hit, n.key.as_str())).or_insert(n.id);
            }
            map
        });
        for (i, item) in self.nodes.iter_mut().enumerate() {
            if matches!(item.hit, Hit::Hint(_)) && item.key.is_empty() {
                item.key = item.label.clone();
            }
            if item.hit == Hit::None && item.key.is_empty() {
                item.key = format!("text/{i}");
            }
            let reused = if let Some(map) = &lookup {
                map.get(&(item.hit, item.key.as_str())).copied()
            } else {
                reusable
                    .iter()
                    .find(|n| n.hit == item.hit && n.key == item.key)
                    .map(|n| n.id)
            };
            item.id = reused.unwrap_or_else(|| {
                *next = next.wrapping_add(1).max(1);
                *next
            });
        }
    }
}

/// Paint positions stay local to one display. Hit testing always uses the destination.
#[derive(Clone, Copy)]
pub(crate) struct FocusSlide {
    hit: Hit,
    source: Option<Hit>,
    from: Rect,
    shown: Rect,
    destination: (f32, f32),
    since: i64,
}
impl FocusSlide {
    const MS: i64 = 120;

    pub(crate) fn on_page(self, index: usize, capacity: usize) -> bool {
        matches!(self.hit, Hit::Tile(previous) if previous / capacity == index / capacity)
    }
    pub(crate) fn source(self) -> Option<Hit> {
        self.source
    }
    pub(crate) fn origin(self) -> Rect {
        self.from
    }
    pub(crate) fn shown(self) -> Rect {
        self.shown
    }
    pub(crate) fn progress(now: i64, since: i64) -> f32 {
        let t = (now.saturating_sub(since) as f32 / Self::MS as f32).clamp(0., 1.);
        1. - (1. - t).powi(3)
    }
    pub(crate) fn settled_on(self, hit: Hit, now: i64) -> bool {
        self.hit == hit && Self::progress(now, self.since) >= 1.
    }

    fn next(previous: Option<Self>, hit: Hit, target: Rect, now: i64) -> Self {
        let mut slide = Self {
            hit,
            source: None,
            from: target,
            shown: target,
            destination: (target.x(), target.y()),
            since: now.saturating_sub(Self::MS),
        };
        let Some(last) = previous else { return slide };
        // A second key press can arrive before the outline reaches the first tile.
        // Compare tile destinations, but resume the animation from the visible outline.
        let nearby = match (last.hit, hit) {
            (Hit::Tile(_), Hit::Tile(_)) => {
                (target.x() - last.destination.0).abs() <= Layout::SLIDE_X
                    && (target.y() - last.destination.1).abs() <= Layout::SLIDE_Y
            }
            (Hit::Option(_), Hit::Option(_)) => {
                (target.x() - last.shown.x()).abs() < 1.
                    && (target.y() - last.shown.y()).abs() <= target.h() * 2.5
            }
            _ => false,
        };
        if !nearby {
            return slide;
        }
        if hit == last.hit {
            slide.source = last.source;
            slide.from = last.from;
            slide.since = last.since;
        } else {
            slide.source = Some(last.hit);
            slide.from = last.shown;
            slide.since = now;
        }
        let ease = Self::progress(now, slide.since);
        if ease < 1. {
            let f = slide.from;
            let mix = |a: f32, b: f32| a + (b - a) * ease;
            slide.shown = Rect::new(
                mix(f.l, target.l),
                mix(f.t, target.t),
                mix(f.r, target.r),
                mix(f.b, target.b),
            );
        } else {
            slide.source = None;
        }
        slide
    }
}

pub struct Draw<'a> {
    pub panel: Panel,
    pub p: &'static Palette,
    pub tree: Tree,
    pub next_frame: Option<u32>,
    pub now: i64,
    pub motion: bool,
    /// A covered layer keeps its selection for Back, but has no visible cursor.
    pub(crate) show_focus: bool,
    pub(crate) controller: bool,
    pub(crate) editing: Option<usize>,
    pub(crate) previous_focus: Option<FocusSlide>,
    pub(crate) slide: Option<FocusSlide>,
    pub painter: &'a mut dyn Painter,
}
impl<'a> Draw<'a> {
    pub fn new(
        painter: &'a mut dyn Painter,
        panel: Panel,
        p: &'static Palette,
        now: i64,
        motion: bool,
    ) -> Self {
        Self {
            panel,
            p,
            tree: Tree::default(),
            next_frame: None,
            now,
            motion,
            show_focus: true,
            controller: true,
            editing: None,
            previous_focus: None,
            slide: None,
            painter,
        }
    }
    pub fn foreground(&self, selected: bool, normal: Color) -> Color {
        if selected && self.show_focus {
            WHITE
        } else {
            normal
        }
    }
    pub(crate) fn slide_focus(&mut self, hit: Hit, target: Rect) -> Rect {
        if !self.motion || !self.show_focus {
            return target;
        }
        let slide = FocusSlide::next(self.previous_focus, hit, target, self.now);
        if slide.shown != target {
            self.animate();
        }
        self.slide = Some(slide);
        slide.shown
    }
    pub fn animate(&mut self) {
        if self.motion {
            self.after(0);
        }
    }
    pub fn after(&mut self, ms: u32) {
        self.next_frame = Some(self.next_frame.map_or(ms, |t| t.min(ms)));
    }
    pub fn node(&mut self, mut node: Node) -> usize {
        node.rect = node.rect.intersection(self.panel.screen());
        let index = self.tree.nodes.len();
        if node.rect.valid() {
            self.tree.nodes.push(node);
        }
        index
    }
    pub fn paint(&mut self, s: Shape, ink: Ink) {
        self.painter.draw(Op::Draw(s, ink));
    }
    pub fn fill(&mut self, rect: Rect, color: Color) {
        self.round(rect, 0., color);
    }
    pub fn round(&mut self, rect: Rect, r: f32, color: Color) {
        self.paint(Shape::Box(rect, r), Ink::Solid(color));
    }
    pub fn edge(&mut self, rect: Rect, r: f32, color: Color, width: f32) {
        self.paint(Shape::Box(rect, r), Ink::Stroke(color, width));
    }
    pub fn line(&mut self, x: f32, y: f32, x2: f32, y2: f32, color: Color, width: f32) {
        self.paint(Shape::Line(x, y, x2, y2), Ink::Stroke(color, width));
    }
    pub fn gradient(&mut self, rect: Rect, r: f32, colors: &[Color]) {
        self.paint(
            Shape::Box(rect, r),
            Ink::Linear(0., rect.t, 0., rect.b, colors),
        );
    }
    pub fn circle(&mut self, x: f32, y: f32, r: f32, color: Color) {
        self.paint(Shape::Circle(x, y, r), Ink::Solid(color));
    }
    pub fn ring(&mut self, x: f32, y: f32, r: f32, color: Color, width: f32) {
        self.paint(Shape::Circle(x, y, r), Ink::Stroke(color, width));
    }
    pub fn glow(&mut self, x: f32, y: f32, r: f32, color: Color) {
        self.paint(
            Shape::Circle(x, y, r),
            Ink::Radial(x, y, r, &[color, alpha(color, 0)]),
        );
    }
    pub fn path(&mut self, points: &[Point], ink: Ink) {
        self.paint(Shape::Path(points), ink);
    }
    pub fn clip(&mut self, r: Rect, radius: f32) {
        self.painter.draw(Op::Clip(Shape::Box(r, radius)));
    }
    pub fn save(&mut self) {
        self.painter.draw(Op::Save);
    }
    pub fn layer(&mut self, r: Rect, a: u8) {
        self.painter.draw(Op::Layer(r, a));
    }
    pub fn restore(&mut self) {
        self.painter.draw(Op::Restore);
    }
    /// Only a stationary page publishes touch and accessibility targets.
    pub fn sliding_pages(
        &mut self,
        swipe: &crate::launcher::interaction::Swipe,
        current: usize,
        count: usize,
        mut paint: impl FnMut(&mut Self, usize),
    ) {
        for (i, x) in swipe.visible(current, count, self.panel.w) {
            let nodes = self.tree.nodes.len();
            self.save();
            self.translate(x, 0.);
            paint(self, i);
            self.restore();
            // The paint transform does not move virtual controls. A tap
            // that starts mid-turn must not activate the destination page.
            if i != current || !swipe.settled() {
                self.tree.nodes.truncate(nodes);
            }
        }
    }
    pub fn translate(&mut self, x: f32, y: f32) {
        self.painter.draw(Op::Translate(x, y));
    }
    pub fn scale(&mut self, s: f32) {
        self.painter.draw(Op::Scale(s, s));
    }
    pub fn rotate(&mut self, a: f32) {
        self.painter.draw(Op::Rotate(a));
    }
    pub fn local(&mut self, x: f32, y: f32, s: f32) {
        self.save();
        self.translate(x, y);
        self.scale(s);
    }
    pub fn image(&mut self, img: &Image, rect: Rect, tint: Color) {
        self.painter.draw(Op::Image(img, rect, tint));
    }
    pub fn clipped_image(&mut self, img: &Image, rect: Rect, shape: Shape) {
        self.painter.draw(Op::ClippedImage(img, rect, shape));
    }
    pub fn glyph(&mut self, name: &str, x: f32, y: f32, size: f32, tint: Color) {
        if !name.is_empty() {
            self.image(&Image::Glyph(name.into()), Rect::square(x, y, size), tint);
        }
    }
    pub(super) fn with_palette(&mut self, palette: &'static Palette, draw: impl FnOnce(&mut Self)) {
        let original = std::mem::replace(&mut self.p, palette);
        draw(self);
        self.p = original;
    }
    pub fn request_image(&mut self, img: &Image) -> Option<Size> {
        self.painter.request(img)
    }
    // A pending decode is not a failure. Request the next source only if
    // the preceding one actually failed, including embedded and fallback art.
    pub(super) fn first_image(
        &mut self,
        sources: impl IntoIterator<Item = Image>,
    ) -> Option<(Image, Size)> {
        for image in sources {
            if let Some(size) = self.request_image(&image) {
                return Some((image, size));
            }
            if !self.painter.failed(&image) {
                break;
            }
        }
        None
    }
    pub fn contain(&mut self, img: &Image, rect: Rect) -> bool {
        if let Some(size) = self.request_image(img) {
            self.image(img, rect.fit(size.w, size.h), WHITE);
            true
        } else {
            false
        }
    }
    pub fn cover(&mut self, img: &Image, rect: Rect, radius: f32) -> bool {
        if let Some(s) = self.request_image(img) {
            let dst = rect.cover(s.w, s.h, s.focus);
            if radius > 0. {
                self.clipped_image(img, dst, Shape::Box(rect, radius));
            } else {
                self.save();
                self.clip(rect, 0.);
                self.image(img, dst, WHITE);
                self.restore();
            }
            true
        } else {
            false
        }
    }
    pub fn measure(&mut self, s: &str, size: f32, weight: Weight) -> f32 {
        self.painter.measure(s, size, weight)
    }
    pub fn width(&mut self, s: &str, size: f32) -> f32 {
        self.measure(s, size, Weight::Bold)
    }
    #[allow(clippy::too_many_arguments)]
    pub fn label(
        &mut self,
        s: &str,
        x: f32,
        y: f32,
        size: f32,
        color: Color,
        weight: Weight,
        align: Align,
    ) {
        if size > 0. && !s.is_empty() {
            self.painter
                .draw(Op::Text(s, x, y, size, color, weight, align));
        }
    }
    pub fn center(&mut self, s: &str, x: f32, y: f32, size: f32, color: Color) {
        self.label(s, x, y, size, color, Weight::Bold, Align::Center);
    }
    pub fn ellipsis<'s>(
        &mut self,
        s: &'s str,
        width: f32,
        size: f32,
        weight: Weight,
    ) -> Cow<'s, str> {
        if self.measure(s, size, weight) <= width {
            return Cow::Borrowed(s);
        }
        let end = self.measure("…", size, weight);
        if end > width {
            return Cow::Borrowed("");
        }
        let mut lo = 0;
        let mut hi = s.len();
        while lo < hi {
            let i = s.floor_char_boundary((lo + hi) / 2);
            let j = s.ceil_char_boundary(i + 1);
            if self.measure(&s[..j], size, weight) + end <= width {
                lo = j;
            } else {
                hi = i;
            }
        }
        Cow::Owned(format!("{}…", s[..lo].trim_end()))
    }
    #[allow(clippy::too_many_arguments)]
    pub fn fit(
        &mut self,
        s: &str,
        x: f32,
        y: f32,
        size: f32,
        max: f32,
        color: Color,
        align: Align,
    ) {
        let minimum = size * 0.72;
        let mut fitted = size;
        while fitted > minimum {
            let width = self.width(s, fitted);
            if width <= max {
                return self.label(s, x, y, fitted, color, Weight::Bold, align);
            }
            // Recheck after scaling. Rounded glyph widths can still overshoot the edge.
            fitted = (fitted * max.floor() / width).min(fitted - 1.).max(minimum);
        }
        let s = self.ellipsis(s, max, minimum, Weight::Bold);
        self.label(&s, x, y, minimum, color, Weight::Bold, align);
    }
    pub fn wrap(
        &mut self,
        s: &str,
        width: f32,
        size: f32,
        weight: Weight,
        lines: usize,
    ) -> Vec<String> {
        let mut out = vec![];
        let mut line = String::new();
        for part in s.split_inclusive(char::is_whitespace) {
            let old = line.len();
            line.push_str(part);
            if self.measure(line.trim_end(), size, weight) > width {
                let next = line.split_off(old);
                if !line.trim().is_empty() {
                    out.push(line.trim_end().to_owned());
                }
                line = next;
                while !line.is_empty()
                    && self.measure(line.trim_end(), size, weight) > width
                    && out.len() < lines
                {
                    let cut = self
                        .ellipsis(&line, width, size, weight)
                        .trim_end_matches('…')
                        .len()
                        .max(line.ceil_char_boundary(1));
                    out.push(line[..cut].to_owned());
                    line.drain(..cut);
                }
            }
            if part.ends_with('\n') {
                out.push(line.trim_end().to_string());
                line.clear();
            }
            if out.len() >= lines {
                break;
            }
        }
        if !line.trim().is_empty() {
            out.push(line.trim_end().to_owned());
        }
        if out.len() > lines {
            out.truncate(lines);
            if let Some(last) = out.last_mut() {
                *last = self
                    .ellipsis(&format!("{last}…"), width, size, weight)
                    .into_owned();
            }
        }
        out
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::Canvas;

    #[test]
    fn a_press_keeps_the_topmost_identity_and_cannot_follow_a_reordered_tile() {
        let mut home = crate::testing::home(true);
        let key = home.b.key_at(0, false).unwrap().clone();
        let bounds = Rect::square(100., 100., 60.);
        let mut tree = Tree::default();
        tree.nodes
            .push(Node::new(Hit::Tile(0), bounds, "under").key("under"));
        tree.nodes
            .push(Node::new(Hit::Tile(0), bounds, "top").key(&key));
        tree.assign(&Tree::default(), &mut 0);
        let (hit, node) = tree.target(100., 100.);
        assert_eq!(hit, Hit::Tile(0));
        let id = node.unwrap().id;
        assert!(tree.accepts(id, &home.b, tree.screen));
        home.b.begin_move();
        home.b.go(1);
        assert_ne!(home.b.key_at(0, false), Some(&key));
        assert!(!tree.accepts(id, &home.b, tree.screen));
    }
    #[test]
    fn swapping_the_grid_invalidates_its_controls_before_the_next_frame() {
        let mut h = crate::testing::home(true);
        let sheets = Sheets::default();
        let pages = Pages::default();
        for swap in [true, false] {
            let slot = h.grid_slot();
            let mut tree = crate::testing::tree(&mut h, slot);
            tree.screen = screen_id(&h, &sheets, &pages);
            tree.assign(&Tree::default(), &mut 0);
            let id = tree.active().unwrap().id;
            assert!(tree.accepts(id, &h.b, tree.screen));
            h.prefs.set("swap", swap);
            h.refresh_layout();
            assert!(!tree.accepts(id, &h.b, screen_id(&h, &sheets, &pages)));
        }
    }
    #[test]
    fn pin_to_tray_rejects_the_previous_tile_before_redraw() {
        use crate::{input::Key, launcher::interaction::DockButton, testing};
        let mut home = testing::home(false);
        let mut tree = testing::tree(&mut home, 0);
        tree.assign(&Tree::default(), &mut 0);
        let add = tree
            .nodes
            .iter()
            .find(|n| n.hit == Hit::Dock(DockButton::Add))
            .unwrap();
        assert!(tree.accepts(add.id, &home.b, tree.screen));
        home.key(Key::Right, false);
        assert_ne!(add.key, home.b.selected().unwrap().key);
        assert!(!tree.accepts(add.id, &home.b, tree.screen));
    }

    #[test]
    fn empty_apps_back_button_cannot_launch_a_newly_installed_app() {
        use crate::{library::browser::APPS, testing};
        let mut h = testing::home(false);
        h.install(testing::example(1, 1, 0), Default::default());
        h.tab(APPS);
        let mut tree = testing::tree(&mut h, 0);
        tree.assign(&Tree::default(), &mut 0);
        let back = tree.active().unwrap();
        assert_eq!(back.hit, Hit::Empty);
        assert!(tree.accepts(back.id, &h.b, tree.screen));
        let apps = testing::example(0, 0, 1).apps;
        h.b.replace_apps(&Default::default(), apps, &mut h.prefs);
        assert!(h.b.selected().is_some());
        assert!(!tree.accepts(back.id, &h.b, tree.screen));
    }

    #[test]
    fn a_pressed_menu_does_not_become_back_when_apps_opens() {
        use crate::{input::Key, testing};
        let mut h = testing::home(false);
        let mut tree = testing::tree(&mut h, 0);
        tree.assign(&Tree::default(), &mut 0);
        let menu = tree.nodes.iter().find(|n| n.hit == Hit::Tool(0)).unwrap();
        assert!(tree.accepts(menu.id, &h.b, tree.screen));
        h.key(Key::Apps, false);
        assert!(!tree.accepts(menu.id, &h.b, tree.screen));
    }

    #[test]
    fn focus_can_reverse_mid_slide_and_settles_without_requesting_another_frame() {
        let a = Rect::square(160., 160., 130.);
        let b = Rect::centered(370., 160., 105., 155.);
        let draw = |now, previous, hit, target, motion| {
            let mut canvas = Canvas::default();
            let mut d = Draw::new(&mut canvas, Panel::default(), &THEMES[0], now, motion);
            d.previous_focus = previous;
            let shown = d.slide_focus(hit, target);
            (shown, d.slide, d.next_frame)
        };
        let (_, start, _) = draw(0, None, Hit::Tile(0), a, true);
        let (shown, next, frame) = draw(20, start, Hit::Tile(1), b, true);
        assert_eq!((shown, frame), (a, Some(0)));
        assert_eq!(next.unwrap().source(), Some(Hit::Tile(0)));
        assert_eq!(next.unwrap().origin(), a);
        let (mid, moved, _) = draw(80, next, Hit::Tile(1), b, true);
        assert!(a.x() < mid.x() && mid.x() < b.x());
        assert!(a.h() < mid.h() && mid.h() < b.h());
        assert_eq!(moved.unwrap().source(), Some(Hit::Tile(0)));
        assert_eq!(moved.unwrap().origin(), a);
        let (shown, back, _) = draw(80, moved, Hit::Tile(0), a, true);
        assert_eq!(shown, mid);
        assert_eq!(back.unwrap().source(), Some(Hit::Tile(1)));
        let (shown, settled, frame) = draw(200, back, Hit::Tile(0), a, true);
        assert_eq!((shown, frame), (a, None));
        assert_eq!(settled.unwrap().source(), None);
        let (shown, state, frame) = draw(90, back, Hit::Tile(0), a, false);
        assert_eq!((shown, frame), (a, None));
        assert!(state.is_none());
    }

    #[test]
    fn consecutive_tile_moves_continue_from_the_visible_outline() {
        let first = Rect::square(200., 200., 320.);
        let second = first.offset(Layout::SLIDE_X, 0.);
        let third = second.offset(Layout::SLIDE_X, 0.);
        let start = FocusSlide::next(None, Hit::Tile(0), first, 0);
        let moving = FocusSlide::next(Some(start), Hit::Tile(1), second, 100);
        let mid = FocusSlide::next(Some(moving), Hit::Tile(1), second, 190);
        let next = FocusSlide::next(Some(mid), Hit::Tile(2), third, 190);
        assert_eq!(next.shown, mid.shown);
        assert!(next.on_page(3, 4));
        assert!(!next.on_page(4, 4));
        assert_eq!(
            FocusSlide::next(Some(next), Hit::Tile(2), third, 310).shown,
            third
        );
    }

    #[test]
    fn focus_only_slides_within_a_nearby_group() {
        let a = Rect::centered(600., 150., 700., 80.);
        let b = a.offset(0., 95.);
        let first = FocusSlide::next(None, Hit::Option(0), a, 0);
        let next = FocusSlide::next(Some(first), Hit::Option(1), b, 10);
        assert_eq!(next.shown, a);
        let tile = Rect::square(615., 180., 102.);
        let grid = FocusSlide::next(Some(next), Hit::Tile(0), tile, 20);
        assert_eq!(grid.shown, tile);
        let last = tile.offset(760., 0.);
        assert_eq!(
            FocusSlide::next(Some(grid), Hit::Tile(7), last, 30).shown,
            last
        );
    }
}
