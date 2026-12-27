//! Touch gestures for the game grid, artwork and companion app drawer.
use super::{
    controls::Controls,
    home::{Cue, Home, Route},
    interaction::{Hit, TileDrag},
};
use crate::launcher::interaction::HeaderTool;
use crate::library::browser::Navigate;

const EDGE_WAIT: i64 = 450;

impl Home {
    pub fn finish_artwork(&mut self, width: f32, velocity: Option<f32>) {
        let count = self.b.highlighted_row().0.len();
        let step = self
            .focus
            .artwork
            .release(crate::launcher::interaction::SwipeRelease {
                width,
                count,
                velocity,
                now_ms: self.now,
                motion: self.hw.motion,
            });
        self.step_artwork(step);
    }
    pub fn step_artwork(&mut self, step: i32) {
        let (row, i) = self.b.highlighted_row();
        if step == 0 || self.b.moving() || row.len() < 2 {
            return;
        }
        let target = (i as i64 + i64::from(step)).rem_euclid(row.len() as i64) as usize;
        let tray = self.b.tray_focused();
        self.clear_focus();
        if tray {
            self.b.navigate(Navigate::Tray(Some(target)));
        } else {
            self.b.navigate(Navigate::Tile(target));
        }
        self.sound(Cue::Focus, step);
    }
    pub fn pull_grid(&mut self, dy: f32) -> Option<Route> {
        if dy < -115. && !self.b.moving() {
            return Some(Route::Menu);
        }
        if dy > 115. && (!self.grid_focus() || !self.b.home() || self.b.moving()) {
            return self.back();
        }
        None
    }
    pub fn begin_drag(&mut self, index: usize, x: f32, y: f32) -> bool {
        let Some(item) = self.b.items().get(index).and_then(|k| self.b.entry(k)) else {
            return false;
        };
        if self.b.moving() || !self.b.can_drag(item) {
            return false;
        }
        let (cx, cy) = self.layout().center(index);
        self.clear_focus();
        self.focus.cancel_turn();
        self.b.navigate(Navigate::Tile(index));
        self.b.navigate(Navigate::Lift);
        self.focus.drag = Some(TileDrag {
            source: self.b.tab().clone(),
            folder: None,
            start: (x, y),
            offset: (cx - x, cy - y),
            finger: (x, y),
            moved: false,
            hover: None,
        });
        self.sound(Cue::Focus, 0);
        true
    }
    fn drag_target(&self, x: f32, y: f32) -> Option<usize> {
        let layout = self.layout();
        if y < self.panel().header_height() || y >= self.panel().dock() {
            return None;
        }
        let len = self.b.items_count();
        let start = self.b.start();
        let end = start + layout.capacity();
        let slot = (start..end).find(|&i| {
            let (cx, cy) = layout.center(i);
            (x - cx).abs().max((y - cy).abs()) <= layout.size * 0.57
        })?;
        (slot < len || self.b.home()).then_some(slot)
    }
    fn drag_edge(&self, x: f32) -> i32 {
        let page = self.b.page_index();
        match self.layout().page_edge(x) {
            -1 if page > 0 => -1,
            1 if page + 1 < self.b.pages() => 1,
            _ => 0,
        }
    }
    fn drag_hover(&self, x: f32, y: f32) -> Option<Hit> {
        if !self.b.home()
            && Controls::library(self.layout())
                .back_button()
                .contains(x, y)
        {
            return Some(Hit::Tool(HeaderTool::Primary));
        }
        if !self.b.sortable() || y < self.panel().header_height() {
            return None;
        }
        let dir = self.drag_edge(x);
        (dir != 0).then_some(Hit::Page(dir))
    }
    /// Arm once per visit to Back or a page edge, even if the finger stops moving.
    pub fn drag_to(&mut self, x: f32, y: f32) -> Option<i64> {
        if !self.b.moving() {
            self.focus.drag = None;
            return None;
        }
        // Entering Move closes the caption gap under a stationary finger.
        if self.focus.drag.as_ref()?.stationary(x, y) {
            let drag = self.focus.drag.as_mut()?;
            drag.hover = None;
            drag.folder = None;
            drag.finger = (x, y);
            return None;
        }
        let hover = self.drag_hover(x, y);
        let mut target = if self.b.sortable() && hover != Some(Hit::Tool(HeaderTool::Primary)) {
            self.drag_target(x, y)
        } else {
            None
        };
        let folder = target.filter(|&i| {
            self.b.home()
                && self.b.selected().is_some_and(|e| !e.folder())
                && self
                    .b
                    .items()
                    .get(i)
                    .is_some_and(|key| self.b.destination_folder(key))
        });
        if let Some(i) = folder {
            // Only the left and right strips insert beside a folder. Keep it
            // still when the finger approaches its center from above or below.
            let rect = self.layout().tile(i);
            if (x - rect.x()).abs() <= rect.w() * 0.375 {
                target = None;
            } else {
                let after = usize::from(x > rect.x());
                target = Some(
                    (i + after - usize::from(self.b.cursor() < i)).min(self.b.items_count() - 1),
                );
            }
        }

        // Empty Home slots append to the end of the packed grid.
        let target = target.map(|i| i.min(self.b.items_count() - 1));
        let drag = self.focus.drag.as_mut()?;
        drag.finger = (x, y);
        drag.folder = folder.filter(|_| target.is_none());
        let delta = target.map_or(0, |i| i as i32 - self.b.cursor() as i32);
        if let Some(i) = target
            && delta != 0
        {
            drag.moved = true;
            self.b.navigate(Navigate::Tile(i));
        }
        let mut arm = None;
        if drag.hover.map(|(hit, _)| hit) != hover {
            drag.hover = hover.map(|hit| {
                let due = self.now.saturating_add(EDGE_WAIT);
                arm = Some(due);
                (hit, due)
            });
        }
        if delta != 0 {
            self.sound(Cue::Focus, delta);
        }
        arm
    }
    pub fn drag_turn(&mut self, due: i64) -> Option<i64> {
        let drag = self.focus.drag.as_ref()?;
        let (hit, deadline) = drag.hover?;
        let (x, y) = drag.finger;
        if deadline != due || !self.b.moving() || self.drag_hover(x, y) != Some(hit) {
            return None;
        }
        let drag = self.focus.drag.as_mut()?;
        drag.hover = None;
        drag.moved = true;
        match hit {
            Hit::Tool(HeaderTool::Primary) => {
                self.b.navigate(Navigate::PreviewHome);
                self.refresh_layout();
                self.sound(Cue::Folder, 0);
                return None;
            }
            Hit::Page(dir) => self.page(dir),
            _ => return None,
        }
        self.drag_to(x, y)
    }
    pub fn end_drag(&mut self, x: f32, y: f32) -> Option<Route> {
        self.drag_to(x, y);
        let drag = self.focus.drag.as_ref()?;
        let still = drag.stationary(x, y);
        if let Some(i) = drag.folder {
            let to = self.b.items().get(i)?.clone();
            let key = self.b.selected()?.key.clone();
            self.transfer(&key, &to);
            self.sound(Cue::Folder, 0);
            return None;
        }
        let at_edge = drag.moved
            && self.layout().page_edge(x) != 0
            && y >= self.panel().header_height()
            && y < self.panel().dock();
        let save = self.b.sortable() && !still && (at_edge || self.drag_target(x, y).is_some());
        self.drop_item(save);
        still.then_some(Route::Organize)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::launcher::interaction::{Gesture, Hit};
    use crate::library::shelf::HOME;
    use crate::testing::{example, home};

    fn point(h: &Home, i: usize) -> (f32, f32) {
        h.layout().center(i)
    }

    #[test]
    fn upper_paging_transfers_focus_and_cannot_reorder_the_grid() {
        use crate::launcher::interaction::StatusButton;
        let mut h = home(true);
        h.focus.upper_status = Some(StatusButton::Quick);
        h.step_artwork(1);
        assert_eq!(h.b.cursor(), 1);
        assert!(h.grid_focus());
        h.b.navigate(Navigate::Reorder);
        h.step_artwork(1);
        assert_eq!(h.b.cursor(), 1);
    }

    #[test]
    fn a_drag_turn_starts_at_the_grid_edge_and_never_at_a_tile_center() {
        use crate::{testing::screen, ui::Density};
        let mut h = home(false);
        h.install(example(100, 1, 0), Default::default());
        for (w, height) in [(640, 480), (1920, 1080), (2520, 1080), (1920, 720)] {
            h.attach([screen(w, height); 2], false);
            for density in Density::ALL {
                for art in [false, true] {
                    h.density = density;
                    h.b.layout_fixture(h.b.items_count(), art);
                    let layout = h.layout();
                    h.b.navigate(Navigate::Resize(layout.grid));
                    h.b.navigate(Navigate::Tile(layout.capacity()));
                    h.b.navigate(Navigate::Reorder);
                    assert!(h.b.pages() >= 3);
                    for i in 0..layout.capacity() {
                        assert_eq!(h.drag_edge(point(&h, i).0), 0, "{w} {density:?} {i}");
                    }
                    let left = if layout.side() {
                        h.panel().art_edge()
                    } else {
                        0.
                    };
                    assert_eq!(h.drag_edge(left + 1.), -1);
                    assert_eq!(h.drag_edge(h.panel().w - 1.), 1);
                    h.b.navigate(Navigate::Finish(false));
                }
            }
        }
    }

    #[test]
    fn a_hold_on_the_edge_of_a_raised_row_cannot_reorder_it() {
        let mut h = home(true);
        h.density = crate::ui::Density::Compact;
        h.install(example(12, 1, 0), Default::default());
        h.b.navigate(Navigate::Tile(12));
        h.now += 1000;
        let before = h.b.items().to_vec();
        let (x, y) = point(&h, 6);
        let y = y - h.layout().size * 0.36;
        assert!(h.begin_drag(6, x, y));
        assert_eq!(h.drag_to(x + 1., y - 2.), None);
        assert_eq!(h.end_drag(x, y), Some(Route::Organize));
        assert_eq!(h.b.items(), before);
        assert_eq!(h.b.cursor(), 6);
    }

    #[test]
    fn drag_commits_but_cancel_and_holding_still_do_not() {
        for dual in [false, true] {
            let mut h = home(dual);
            let (x, y) = point(&h, 0);
            let (u, v) = point(&h, 1);
            let before = h.b.items().to_vec();
            assert!(h.begin_drag(0, x, y));
            assert_eq!(h.end_drag(x + 4., y - 3.), Some(Route::Organize));
            assert_eq!(h.b.items(), before);
            assert!(!h.b.moving());
            assert!(h.begin_drag(0, x, y));
            assert_eq!([point(&h, 0), point(&h, 1)], [(x, y), (u, v)]);
            h.drag_to(u, v);
            assert_eq!(h.b.cursor(), 1);
            h.cancel_drag();
            assert_eq!(h.b.items(), before);
            assert!(h.begin_drag(0, x + 10., y));
            h.drag_to(u + 10., v);
            assert_eq!(h.focus.drag.as_ref().unwrap().center(), (u, v));
            assert_eq!(h.end_drag(u + 10., v), None);
            let mut after = before;
            after.swap(0, 1);
            assert_eq!(h.b.items(), after);
            assert_eq!(h.prefs.load_or_recover_shelf().row(HOME), after);
            assert!(!h.b.moving());
            assert!(!h.dragging());
        }
    }
    fn hover_back(h: &mut Home) {
        let back = Controls::library(h.layout()).back_button();
        let due = h.drag_to(back.x(), back.y()).unwrap();
        assert!(!h.b.home());
        h.now = due;
        h.drag_turn(due);
        assert!(h.b.home() && h.dragging());
    }

    #[test]
    fn only_dwelling_on_back_leaves_the_folder() {
        let mut h = home(true);
        h.tab("sys0");
        let original = h.b.items().to_vec();
        let (x, y) = point(&h, 0);
        let back = Controls::library(h.layout()).back_button();
        assert!(h.begin_drag(0, x, y));
        let (u, v) = point(&h, 1);
        h.drag_to(u, v);
        assert_eq!(h.b.items(), original);
        let due = h.drag_to(back.x(), back.y()).unwrap();
        h.drag_to(h.panel().w / 2., back.y());
        h.now = due;
        h.drag_turn(due);
        assert_eq!(h.b.tab().as_key(), "sys0");
        hover_back(&mut h);
        h.end_drag(back.x(), back.y());
        assert_eq!(h.b.tab().as_key(), "sys0");
        assert_eq!(h.b.items(), original);
        assert!(h.begin_drag(0, x, y));
        hover_back(&mut h);
        let (u, v) = point(&h, h.b.cursor());
        h.end_drag(u, v);
        assert_eq!(h.b.selected().unwrap().key, original[0]);
        assert_eq!(h.b.entry("sys0").unwrap().count, original.len() - 1);
    }

    #[test]
    fn drag_between_folders_persists_and_cancel_preserves_the_original_layout() {
        let mut h = home(true);
        h.install(example(1, 1, 0), Default::default());
        let folder = h.b.edit_shelf(|s| s.create("Weekend"));
        h.tab("sys0");
        let key = h.b.selected().unwrap().key.clone();
        h.b.set_pin(&mut h.prefs, crate::library::shelf::TRAY, &key, true);
        let before = h.b.shelf().clone();
        let (x, y) = point(&h, 0);
        assert!(h.begin_drag(0, x, y));
        hover_back(&mut h);
        assert!(h.b.home());
        h.cancel_drag();
        assert_eq!(h.b.tab().as_key(), "sys0");
        assert_eq!(h.b.shelf(), &before);

        assert!(h.begin_drag(0, x, y));
        hover_back(&mut h);
        let i = h.b.items().iter().position(|id| id == &folder).unwrap();
        let (u, v) = point(&h, i);
        h.end_drag(u, v);
        assert_eq!(h.b.tab().as_key(), folder);
        assert_eq!(h.b.selected().unwrap().key, key);
        assert!(!h.b.shelf().contains(HOME, &key));
        h.b = crate::library::browser::Browser::new(&mut h.prefs);
        h.install(example(1, 1, 0), Default::default());
        assert_eq!(h.b.entry("sys0").unwrap().count, 0);
        h.tab(&folder);
        let (x, y) = point(&h, 0);
        assert!(h.begin_drag(0, x, y));
        hover_back(&mut h);
        let (u, v) = point(&h, 0);
        h.drag_to(u, v + h.layout().size * 0.48);
        assert_eq!(h.b.items()[0], "sys0");
        h.end_drag(u, v);
        assert_eq!(h.b.tab().as_key(), "sys0");
        assert_eq!(h.b.selected().unwrap().key, key);
        assert!(h.b.shelf().row(&folder).is_empty());
        assert_eq!(h.b.shelf().row(HOME), before.row(HOME));
        assert!(h.b.tray_keys().is_empty());
    }

    #[test]
    fn releasing_after_a_page_turn_places_the_game_on_home() {
        let mut h = home(false);
        h.install(example(46, 1, 0), Default::default());
        h.tab("sys0");
        let key = h.b.items()[0].clone();
        let (x, y) = point(&h, 0);
        assert!(h.begin_drag(0, x, y));
        hover_back(&mut h);
        let edge = h.panel().w - 1.;
        let (_, y) = point(&h, h.b.cursor());
        let due = h.drag_to(edge, y).unwrap();
        h.now = due;
        h.drag_turn(due);
        assert_eq!(h.b.page_index(), 1);
        assert!(h.drag_target(edge, y).is_none());
        h.end_drag(edge, y);
        assert!(h.b.home());
        assert_eq!(h.b.page_index(), 1);
        assert_eq!(h.prefs.load_or_recover_shelf().row(HOME)[h.b.cursor()], key);
    }

    #[test]
    fn dwelling_at_an_edge_turns_once_and_leaving_disarms_the_timer() {
        let mut h = home(false);
        h.install(example(46, 1, 0), Default::default());
        let first = h.b.items().to_vec();
        let (x, y) = point(&h, 0);
        let edge = h.panel().w - 1.;
        assert!(h.begin_drag(0, x, y));
        let old = h.drag_to(edge, y).unwrap();
        assert_eq!(old - h.now, 450);
        assert!(h.drag_to(edge - 1., y).is_none());
        h.drag_to(x, y);
        assert!(h.drag_turn(old).is_none());
        assert_eq!(h.b.page_index(), 0);
        h.now += 100;
        let scheduled = h.drag_to(edge, y).unwrap();
        assert!(h.drag_turn(old).is_none());
        h.now = scheduled;
        h.drag_turn(scheduled);
        assert_eq!(h.b.page_index(), 1);
        assert_eq!(h.b.items()[h.b.cursor()], first[0]);
        h.cancel_drag();
        assert!(h.drag_turn(scheduled + 450).is_none());
        assert_eq!(h.b.items(), first);
        assert_eq!(h.b.page_index(), 0);

        assert!(h.begin_drag(0, x, y));
        let due = h.drag_to(edge, y).unwrap();
        h.now = due;
        h.drag_turn(due);
        h.end_drag(edge, y);
        assert_eq!(h.b.page_index(), 1);
        assert_eq!(
            h.prefs.load_or_recover_shelf().row(HOME)[h.b.cursor()],
            first[0]
        );
    }
    #[test]
    fn swiping_artwork_wraps_in_the_current_folder_and_cancel_preserves_selection() {
        let mut h = home(true);
        h.tab("sys0");
        let top = 1 - h.grid_slot();
        let width = h.panels[top].w;
        let count = h.b.items_count();
        h.b.navigate(Navigate::Tile(count - 1));
        h.focus.artwork.drag(width, -0.6 * width);
        let artwork_targets = |h: &mut Home| {
            crate::testing::tree(h, top)
                .nodes
                .into_iter()
                .filter(|n| n.hit == Hit::Artwork)
                .map(|n| n.key)
                .collect::<Vec<_>>()
        };
        // Neither of the two moving pictures is safe to activate.
        assert!(artwork_targets(&mut h).is_empty());
        h.finish_artwork(width, None);
        assert_eq!(h.b.cursor(), count - 1);
        h.now += 500;
        assert_eq!(artwork_targets(&mut h), [h.b.items()[count - 1].clone()]);
        h.focus.artwork.drag(width, -0.6 * width);
        h.finish_artwork(width, Some(0.));
        assert_eq!(h.b.tab().as_key(), "sys0");
        assert_eq!(h.b.cursor(), 0);
        h.now += 500;
        assert_eq!(artwork_targets(&mut h), [h.b.items()[0].clone()]);
        h.focus.artwork.drag(width, 0.1 * width);
        h.finish_artwork(width, Some(1200.));
        assert_eq!(h.b.cursor(), count - 1);
    }

    #[test]
    fn pulling_down_backs_out_but_never_closes_home() {
        let mut h = home(true);
        assert_eq!(h.pull_grid(300.), None);
        assert_eq!(h.pull_grid(-67.), None);
        assert_eq!(h.pull_grid(-200.), Some(Route::Menu));
        assert_eq!(
            h.activate(Hit::Tool(HeaderTool::Primary), Gesture::Extra(1), true),
            Some(Route::Quick)
        );
        h.tab("sys0");
        assert!(!h.begin_drag(h.b.items_count(), 0., 0.));
        assert_eq!(h.pull_grid(300.), None);
        assert!(h.b.home());
    }
}
