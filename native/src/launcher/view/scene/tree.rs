use crate::launcher::{
    home::Home,
    interaction::{DockButton, HeaderTool, Hit},
    layout::Rect,
    pages::{Page, Pages},
    panels::Sheets,
};
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub enum NodeKind {
    #[default]
    Button,
    Text,
    Switch(bool),
    Radio(bool),
    Slider(Slider),
    Grid,
    List,
    Option {
        active: bool,
    },
    Input,
    Image,
}
impl NodeKind {
    pub fn class(self) -> &'static str {
        match self {
            Self::Button => "android.widget.Button",
            Self::Text | Self::Option { .. } => "android.widget.TextView",
            Self::Switch(_) => "android.widget.Switch",
            Self::Radio(_) => "android.widget.RadioButton",
            Self::Slider(_) => "android.widget.SeekBar",
            Self::List => "android.widget.ListView",
            Self::Grid => "android.widget.GridView",
            Self::Input => "android.widget.EditText",
            Self::Image => "android.widget.ImageView",
        }
    }
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct Slider {
    minimum: i32,
    percent: i32,
}
impl Slider {
    pub fn new(minimum: i32, percent: i32) -> Self {
        let minimum = minimum.clamp(0, 99);
        Self {
            minimum,
            percent: percent.clamp(minimum, 100),
        }
    }
    pub fn minimum(self) -> i32 {
        self.minimum
    }
    pub fn percent(self) -> i32 {
        self.percent
    }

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
    pub kind: NodeKind,
    pub label: String,
    pub selected: bool,
    pub enabled: bool,
    pub hold: Option<&'static str>,
    pub preview: bool,
    pub extra: Vec<&'static str>,
    pub parent: Option<usize>,
    scroll: Option<(bool, bool)>,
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
            kind: NodeKind::Button,
            selected: false,
            enabled: true,
            hold: None,
            preview: false,
            extra: vec![],
            parent: None,
            scroll: None,
            cell: None,
        }
    }
    pub fn key(mut self, key: impl Into<String>) -> Self {
        self.key = key.into();
        self
    }
    pub fn kind(mut self, kind: NodeKind) -> Self {
        self.kind = kind;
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
        self.kind = NodeKind::Switch(v);
        self
    }
    pub fn radio(mut self, v: bool) -> Self {
        self.kind = NodeKind::Radio(v);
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
    pub fn checked(&self) -> Option<bool> {
        match self.kind {
            NodeKind::Switch(v) | NodeKind::Radio(v) => Some(v),
            NodeKind::Option { active: true } => Some(true),
            _ => None,
        }
    }
    pub fn slider(&self) -> Option<Slider> {
        match self.kind {
            NodeKind::Slider(value) => Some(value),
            _ => None,
        }
    }
    pub fn scroll_actions(&self) -> Option<(bool, bool)> {
        self.slider()
            .map(|v| (v.percent > v.minimum, v.percent < 100))
            .or(self.scroll)
    }
    pub(in crate::launcher::view) fn center_x(&self) -> f32 {
        self.rect.x()
    }

    fn clipped(mut self, screen: Rect) -> Option<Self> {
        self.rect = self.rect.intersection(screen);
        self.rect.valid().then_some(self)
    }

    fn matches_browser(&self, browser: &crate::library::browser::Browser) -> bool {
        match self.hit {
            Hit::Tool(HeaderTool::Primary) => browser.tab().as_key() == self.key,
            Hit::Empty => browser.tab().as_key() == self.key && browser.items_count() == 0,
            Hit::Dock(DockButton::Add) => {
                browser.tray_keys().is_empty()
                    && browser.selected().is_some_and(|e| e.key == self.key)
            }
            Hit::Tile(i) => browser.items().get(i) == Some(&self.key),
            Hit::Tray(i) => browser.tray_keys().get(i) == Some(&self.key),
            Hit::App(i) => browser.app_keys().get(i) == Some(&self.key),
            Hit::Artwork | Hit::Favorite => {
                browser.highlighted().is_some_and(|e| e.key == self.key)
            }
            _ => true,
        }
    }

    fn ensure_key(&mut self, index: usize) {
        if self.key.is_empty() {
            match self.hit {
                Hit::Hint(_) => self.key.clone_from(&self.label),
                Hit::None => self.key = format!("text/{index}"),
                _ => {}
            }
        }
    }

    pub fn clickable(&self) -> bool {
        self.enabled
            && self.hit != Hit::None
            && !matches!(
                self.kind,
                NodeKind::List | NodeKind::Grid | NodeKind::Text | NodeKind::Slider(_)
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
    pub(super) fn insert(&mut self, node: Node, screen: Rect) -> usize {
        let index = self.nodes.len();
        if let Some(node) = node.clipped(screen) {
            self.nodes.push(node);
        }
        index
    }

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
        node.matches_browser(browser)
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
            item.ensure_key(i);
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

#[cfg(test)]
mod tests {
    use super::*;
    use crate::library::browser::Navigate;

    #[test]
    fn slider_bounds_always_leave_a_finite_range() {
        let level = Slider::new(100, i32::MIN);
        assert_eq!(level.fraction(), 0.);
        assert_eq!(level.at(1.), 100);
        let high = Slider::new(i32::MAX, i32::MAX);
        assert_eq!(high.fraction(), 1.);
        assert_eq!(high.at(0.), 99);
    }

    #[test]
    fn a_press_keeps_the_topmost_identity_and_cannot_follow_a_reordered_tile() {
        let mut home = crate::testing::home(true);
        let key = home.b.items().first().unwrap().clone();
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
        home.b.navigate(Navigate::Reorder);
        home.b.navigate(Navigate::Tile(1));
        assert_ne!(home.b.items().first(), Some(&key));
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
        let menu = tree
            .nodes
            .iter()
            .find(|n| n.hit == Hit::Tool(HeaderTool::Primary))
            .unwrap();
        assert!(tree.accepts(menu.id, &h.b, tree.screen));
        h.key(Key::Apps, false);
        assert!(!tree.accepts(menu.id, &h.b, tree.screen));
    }
}
