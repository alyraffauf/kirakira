//! Touch gestures for the game grid, artwork and companion app drawer.
use super::{
    home::{Cue, Home, Route},
    interaction::TileDrag,
};

const EDGE_WAIT: i64 = 450;

impl Home {
    pub fn finish_artwork(&mut self, width: f32, velocity: Option<f32>) {
        let count = self.b.highlighted_row().0.len();
        let step = self
            .focus
            .artwork
            .release(width, count, velocity, self.now, self.hw.motion);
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
            self.b.focus_tray(Some(target));
        } else {
            self.b.go(target);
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
        if self.b.moving()
            || !self.b.sortable()
            || self.b.items_count() <= 1
            || index >= self.b.items_count()
        {
            return false;
        }
        let (cx, cy) = self.layout().center(index, self.b.items_count());
        self.clear_focus();
        self.focus.cancel_turn();
        self.b.go(index);
        self.b.begin_move();
        self.focus.drag = Some(TileDrag {
            start: (x, y),
            offset: (cx - x, cy - y),
            finger: (x, y),
            moved: false,
            edge: None,
        });
        self.sound(Cue::Focus, 0);
        true
    }
    fn drag_target(&self, x: f32, y: f32) -> Option<usize> {
        let layout = self.layout();
        let len = self.b.items_count();
        let start = self.b.start();
        (start..(start + layout.capacity()).min(len)).find(|&i| {
            let (cx, cy) = layout.center(i, len);
            (x - cx).abs().max((y - cy).abs()) <= layout.size * 0.57
        })
    }
    fn drag_edge(&self, x: f32) -> i32 {
        let layout = self.layout();
        let w = layout.panel.w;
        let left = if layout.side() {
            layout.panel.art_edge()
        } else {
            0.
        };
        // A full row bounds every shorter, centered row. Leave the middle
        // of each outer tile available for dropping, even on dense grids.
        let last = layout.grid.columns as usize - 1;
        let first_x = layout.center(0, layout.capacity()).0;
        let last_x = layout.center(last, layout.capacity()).0;
        let zone = ((w - left) * 0.09).min(150.);
        let page = self.b.page_index();
        if x < (left + zone).min(first_x - layout.size * 0.25) && page > 0 {
            -1
        } else if x > (w - zone).max(last_x + layout.size * 0.25) && page + 1 < self.b.pages() {
            1
        } else {
            0
        }
    }
    /// Return a new timer deadline only on entering a page edge.
    pub fn drag_to(&mut self, x: f32, y: f32) -> Option<i64> {
        if !self.b.moving() {
            self.focus.drag = None;
            return None;
        }
        // Entering Move changes row spacing under a stationary finger.
        if self.focus.drag.as_ref()?.stationary(x, y) {
            self.focus.drag.as_mut()?.edge = None;
            return None;
        }
        let target = self.drag_target(x, y);
        let direction = self.drag_edge(x);
        let drag = self.focus.drag.as_mut()?;
        drag.finger = (x, y);
        let delta = target.map_or(0, |i| i as i32 - self.b.cursor as i32);
        if let Some(i) = target
            && delta != 0
        {
            drag.moved = true;
            self.b.go(i);
        }
        let mut arm = None;
        if direction == 0 {
            drag.edge = None;
        } else if drag.edge.is_none_or(|(dir, _)| dir != direction) {
            let due = self.now.saturating_add(EDGE_WAIT);
            drag.edge = Some((direction, due));
            arm = Some(due);
        }
        if delta != 0 {
            self.sound(Cue::Focus, delta);
        }
        arm
    }
    pub fn drag_turn(&mut self, due: i64) -> Option<i64> {
        let drag = self.focus.drag.as_ref()?;
        let (dir, deadline) = drag.edge?;
        let (x, y) = drag.finger;
        if deadline != due || !self.b.moving() || dir != self.drag_edge(x) {
            return None;
        }
        let drag = self.focus.drag.as_mut()?;
        drag.edge = None;
        drag.moved = true;
        self.page(dir);
        self.drag_to(x, y)
    }
    pub fn end_drag(&mut self, x: f32, y: f32) -> Option<Route> {
        self.drag_to(x, y);
        let drag = self.focus.drag.take()?;
        let still = drag.stationary(x, y);
        self.drop_item(!still && (drag.moved || self.drag_target(x, y).is_some()));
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
        h.layout().center(i, h.b.items_count())
    }

    #[test]
    fn upper_paging_transfers_focus_and_cannot_reorder_the_grid() {
        use crate::launcher::interaction::status;
        let mut h = home(true);
        h.focus.status = Some(status::QUICK);
        h.step_artwork(1);
        assert_eq!(h.b.cursor, 1);
        assert!(h.grid_focus());
        h.b.begin_move();
        h.step_artwork(1);
        assert_eq!(h.b.cursor, 1);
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
                    h.b.has_art = art;
                    let layout = h.layout();
                    h.b.resize(layout.grid);
                    h.b.go(layout.capacity());
                    h.b.begin_move();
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
                    h.b.finish_move(false);
                }
            }
        }
    }

    #[test]
    fn a_hold_on_the_edge_of_a_raised_row_cannot_reorder_it() {
        let mut h = home(true);
        h.density = crate::ui::Density::Compact;
        h.install(example(12, 1, 0), Default::default());
        h.b.go(12);
        h.now += 1000;
        let before = h.b.items.clone();
        let (x, y) = point(&h, 6);
        let y = y - h.layout().size * 0.36;
        assert!(h.begin_drag(6, x, y));
        assert_eq!(h.drag_to(x + 1., y - 2.), None);
        assert_eq!(h.end_drag(x, y), Some(Route::Organize));
        assert_eq!(h.b.items, before);
        assert_eq!(h.b.cursor, 6);
    }

    #[test]
    fn drag_commits_but_cancel_and_holding_still_do_not() {
        for dual in [false, true] {
            let mut h = home(dual);
            let (x, y) = point(&h, 0);
            let (u, v) = point(&h, 1);
            let before = h.b.items.clone();
            assert!(h.begin_drag(0, x, y));
            assert_eq!(h.end_drag(x + 4., y - 3.), Some(Route::Organize));
            assert_eq!(h.b.items, before);
            assert!(!h.b.moving());
            assert!(h.begin_drag(0, x, y));
            h.drag_to(u, v);
            assert_eq!(h.b.cursor, 1);
            h.cancel_drag();
            assert_eq!(h.b.items, before);
            assert!(h.begin_drag(0, x + 10., y));
            h.drag_to(u + 10., v);
            assert_eq!(h.focus.drag.as_ref().unwrap().center(), (u, v));
            assert_eq!(h.end_drag(u + 10., v), None);
            let mut after = before;
            after.swap(0, 1);
            assert_eq!(h.b.items, after);
            assert_eq!(h.prefs.shelf().row(HOME), after);
            assert!(!h.b.moving());
            assert!(!h.dragging());
        }
    }
    #[test]
    fn dwelling_at_an_edge_turns_once_and_leaving_disarms_the_timer() {
        let mut h = home(false);
        h.install(example(46, 1, 0), Default::default());
        let first = h.b.items.clone();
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
        assert_eq!(h.b.items[h.b.cursor], first[0]);
        h.cancel_drag();
        assert!(h.drag_turn(scheduled + 450).is_none());
        assert_eq!(h.b.items, first);
        assert_eq!(h.b.page_index(), 0);
    }
    #[test]
    fn swiping_artwork_wraps_in_the_current_folder_and_cancel_preserves_selection() {
        let mut h = home(true);
        h.tab("sys0");
        let top = 1 - h.grid_slot();
        let width = h.panels[top].w;
        let count = h.b.items_count();
        h.b.go(count - 1);
        h.focus.artwork.drag(width, -0.6 * width);
        let tree = crate::testing::tree(&mut h, top);
        assert_eq!(
            tree.nodes.iter().filter(|n| n.hit == Hit::Artwork).count(),
            1
        );
        h.finish_artwork(width, None);
        assert_eq!(h.b.cursor, count - 1);
        h.now += 500;
        let _ = crate::testing::tree(&mut h, top);
        h.focus.artwork.drag(width, -0.6 * width);
        h.finish_artwork(width, Some(0.));
        assert_eq!(h.b.tab, "sys0");
        assert_eq!(h.b.cursor, 0);
        h.now += 500;
        let _ = crate::testing::tree(&mut h, top);
        h.focus.artwork.drag(width, 0.1 * width);
        h.finish_artwork(width, Some(1200.));
        assert_eq!(h.b.cursor, count - 1);
    }

    #[test]
    fn pulling_down_backs_out_but_never_closes_home() {
        let mut h = home(true);
        assert_eq!(h.pull_grid(300.), None);
        assert_eq!(h.pull_grid(-67.), None);
        assert_eq!(h.pull_grid(-200.), Some(Route::Menu));
        assert_eq!(
            h.activate(Hit::Tool(0), Gesture::Extra(1), true),
            Some(Route::Quick)
        );
        h.tab("sys0");
        assert!(!h.begin_drag(0, 0., 0.));
        assert_eq!(h.pull_grid(300.), None);
        assert!(h.b.home());
    }
}
