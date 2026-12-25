//! Seeded bursts on the disposable dual-screen fixture. Only navigation keys
//! are randomized. Entry points and exits are verified against Android's tree.
use super::*;

impl Driver<'_, '_> {
    pub fn fuzz(&mut self, seed: u32) -> Check<()> {
        let mut state = seed;
        let mut next = || {
            state ^= state << 13;
            state ^= state >> 17;
            state ^= state << 5;
            state
        };
        for round in 0..64 {
            let dual = !(16..48).contains(&round);
            if matches!(round, 16 | 48) {
                self.second_screen(dual)?;
            }
            let mode = if dual { next() % 10 } else { 1 + next() % 9 };
            let count = 8 + next() % 16;
            self.burst(dual, mode, count, &mut next).with_context(|| {
                format!("seed {seed}, round {round}, mode {mode}, {count} inputs")
            })?;
        }
        Ok(())
    }

    fn burst(
        &mut self,
        dual: bool,
        mode: u32,
        count: u32,
        next: &mut impl FnMut() -> u32,
    ) -> Check<()> {
        let grid = self.find("Menu")?;
        let art = if dual {
            self.find("Open settings")?
        } else {
            grid.clone()
        };
        ensure!(dual == (grid.display != art.display));
        match mode {
            0 => {
                self.key(SWAP)?;
                self.wait_for("grid after swap", |n| {
                    n.display == art.display && n.label == "Menu"
                })?;
            }
            1 => {
                let size = self.wait_for("grid size", |n| n.label.starts_with("Grid size: "))?;
                self.act(&size, CLICK)?;
                self.wait_for("new grid size", |n| {
                    n.label.starts_with("Grid size: ") && n.label != size.label
                })?;
            }
            2 | 3 => {
                self.click("Apps")?;
                self.find("Back to Home")?;
                let x = if next() & 1 == 0 { 0.82 } else { 0.18 };
                self.swipe(
                    if mode == 2 { &art } else { &grid },
                    (x, 0.48),
                    (1. - x, 0.48),
                )?;
            }
            4 => {
                self.key(START)?;
                self.wait_with("first Start menu action", |n, nodes| {
                    n.selected
                        && match n.label.as_str() {
                            "Now playing" => true,
                            "Quick controls" => !nodes.iter().any(|row| row.label == "Now playing"),
                            _ => false,
                        }
                })?;
            }
            5 => {
                self.key(107)?; // R3, open search
                self.wait_for("keyboard", |n| n.label.starts_with("Search query"))?;
            }
            6 => {
                self.named(&grid, "Quick controls")?;
                self.wait_with("quick controls for available displays", |n, nodes| {
                    n.label.starts_with("Volume, ")
                        && nodes.iter().any(|a| a.label.starts_with("Swap screens, ")) == dual
                })?;
            }
            7 | 8 => {
                self.browse("All games")?;
                self.wait_for("sample game", |n| {
                    n.selected && n.named("Game details").is_some()
                })?;
                if mode == 7 {
                    self.key(X)?;
                    self.focused("Play")?;
                } else {
                    self.key(Y)?;
                    self.wait_for("options list", |n| n.list() && n.children > 1)?;
                }
            }
            _ => {
                self.open("Settings, folder, ")?;
                self.click("Appearance")?;
                self.find("Back to Settings")?;
            }
        }
        for _ in 0..count {
            let code = next();
            if mode == 6 {
                // Exercise slider focus without changing system volume or brightness.
                self.key(if code & 1 == 0 { UP } else { DOWN })?;
            } else if code.is_multiple_of(12) {
                let dx = if code & 16 == 0 { -1. } else { 1. };
                self.stick(grid.display, dx, 0., if code & 32 == 0 { 0 } else { 360 })?;
            } else {
                self.key([LEFT, RIGHT, UP, DOWN, 102, 103][code as usize % 6])?;
            }
        }
        self.one_focus()?;
        if mode >= 4 {
            self.key(BACK)?;
        }
        if matches!(mode, 2 | 3 | 7..=9) {
            self.click("Back to Home")?;
        }
        self.find("Menu")?;
        self.one_focus()
    }
    fn one_focus(&mut self) -> Check<()> {
        self.wait_with("one active control across both displays", |n, nodes| {
            // Android also marks the owning window's root as focused.
            n.selected && n.focused && nodes.iter().filter(|n| n.selected).count() == 1
        })?;
        Ok(())
    }
}
