use super::*;
impl Driver<'_, '_> {
    /// Exercise the no-permission path without granting access on a real device.
    pub fn first_run(&mut self) -> Check<()> {
        self.find("Open your library")?;
        self.focused("Later")?;
        self.click("Later")?;
        self.selected("Add games")?;
        self.click("Apps")?;
        self.find("Back to Home")?;
        self.click("Back to Home")?;
        let button = self.selected("Add games")?;
        self.act(&button, CLICK)?;
        self.find("Open your library")?;
        self.click("Allow file access")?;
        self.wait_windows(
            "All files access on the primary display",
            Duration::from_secs(6),
            |windows| {
                windows
                    .iter()
                    .any(|w| w.display == 0 && w.package == "com.android.settings")
                    .then_some(())
            },
        )?;
        self.key(BACK)?;
        // Accessibility can mix the moving window bounds with a child's
        // final bounds during the Android Settings exit animation.
        call!(
            self.env,
            &*self.ui,
            "waitForIdle",
            "(JJ)V",
            Long(450),
            Long(5000)
        )?;
        self.selected("Add games")?;
        Ok(())
    }
    pub fn browse(&mut self, name: &str) -> Check<()> {
        self.click("Menu")?;
        self.click("Browse")?;
        self.click(name)?;
        self.find("Back to Home")?;
        Ok(())
    }
    fn dock(&mut self) -> Check<Node> {
        self.wait_for("quick access dock", |n| {
            n.clickable && (n.label.starts_with("Tray, ") || n.label.starts_with("Move "))
        })
    }
    pub fn gestures(&mut self) -> Check<()> {
        let grid = self.find("Menu")?;
        let art = self.find("Open settings")?;
        self.browse("Apps")?;
        let first = self.on_display(grid.display)?.label;
        self.swipe(&art, (0.86, 0.47), (0.14, 0.47))?;
        let next = self.wait_for("swiped to next app", |n| {
            n.display == grid.display && n.selected && n.label != first && n.label.contains(", app")
        })?;
        self.find(&format!("App info for {}", next.label))?;
        self.swipe(&grid, (0.48, 0.76), (0.48, 0.23))?;
        self.selected("Quick controls")?;
        self.key(BACK)?;
        self.find("Back to Home")?;
        self.swipe(&grid, (0.48, 0.23), (0.48, 0.76))?;
        self.find("Menu")?;
        Ok(())
    }
    pub fn home(&mut self) -> Check<()> {
        let grid = self.find("Menu")?.display;
        let art = self.find("Home")?.display;
        let network = self.wait_for("network and clock", |n| {
            n.label.starts_with("Quick controls, ")
        })?;
        ensure!(
            network.display == art,
            "Network status left the artwork screen"
        );
        ensure!(grid != art, "Expected separate grid and artwork displays");
        let settings = self.find("Menu")?;
        self.named(&settings, "Quick controls")?;
        self.wait_for("volume control", |n| n.label.starts_with("Volume, "))?
            .check_slider()?;
        self.key(BACK)?;
        self.find("Menu")?;
        self.home_density(grid, art)?;
        self.menu()?;
        self.settings_folder(grid, art)
    }

    fn home_density(&mut self, grid: i32, art: i32) -> Check<()> {
        let resize = self.wait_for("grid size", |n| n.label.starts_with("Grid size: "))?;
        let original = resize.label;
        let apps = self.find("Apps")?;
        let dock = self.dock()?;
        ensure!(apps.display == grid && apps.clickable && !apps.long);
        ensure!(resize.bounds.b < apps.bounds.t && apps.bounds.r < dock.bounds.l);
        ensure!(
            !self.nodes.iter().any(|n| matches!(
                n.label.as_str(),
                "Favorites" | "Recently played" | "All games" | "Search" | "Details" | "Open"
            )),
            "Unexpected toolbar action on Home"
        );
        let mut density = original.clone();
        for _ in 0..3 {
            self.click(&density)?;
            density = self
                .wait_for("next grid size", |n| {
                    n.label.starts_with("Grid size: ") && n.label != density
                })?
                .label;
            self.find("Menu")?;
            // The virtual device has too few apps for a second page on
            // a wide screen at medium density. Exercise paging at Large.
            if density == "Grid size: Large" {
                self.app_pages(grid, art)?;
            }
        }
        ensure!(density == original);
        Ok(())
    }

    fn settings_folder(&mut self, grid: i32, art: i32) -> Check<()> {
        self.open("Settings, folder, ")?;
        let appearance = self.find("Appearance")?;
        ensure!(appearance.display == grid);
        let dock = self.dock()?;
        ensure!(
            dock.display == grid && dock.bounds.t >= appearance.bounds.b,
            "Settings must keep Home's dock below the section tiles"
        );
        // Like every folder, Settings reopens on the last selected item.
        let selected = self.on_display(grid)?;
        let preview = format!("Open {}", selected.label);
        self.wait_for("upper display preview", |n| {
            n.display == art && n.label == preview
        })?;
        self.act(&appearance, CLICK)?;
        self.wait_for("native settings list", Node::list)?;
        ensure!(
            !self.nodes.iter().any(|n| n.label.starts_with("Tray, ")
                || n.label.starts_with("Move ")
                || n.label == "System"),
            "Controls behind the Appearance sheet are still exposed"
        );
        self.wait_for("selected mode", |n| {
            n.class == "android.widget.RadioButton" && n.checked
        })?;
        let light = self.wait_for("light theme row", |n| {
            n.display == grid && n.clickable && n.label.starts_with("Light theme, ")
        })?;
        self.act(&light, CLICK)?;
        self.click("Back to Appearance")?;
        self.click("Back to Settings")?;
        self.click("Companion")?;
        let toggle = self.find("Dim when idle")?;
        ensure!(toggle.class == "android.widget.Switch" && toggle.checkable);
        self.key(DOWN)?;
        self.selected(&toggle.label)?;
        self.key(DOWN)?;
        let link = self.selected("Link brightness")?;
        ensure!(link.class == "android.widget.Switch" && link.checkable);
        self.click("Back to Settings")?;
        self.click("Back to Home")?;
        let selected = self.on_display(grid)?;
        ensure!(
            selected.label.starts_with("Settings, folder, "),
            "Back lost the Settings folder"
        );
        self.key(ENTER)?;
        self.selected("Companion")?;
        self.key(BACK)?;
        self.selected(&selected.label)?;
        Ok(())
    }
    fn app_pages(&mut self, grid: i32, art: i32) -> Check<()> {
        self.browse("Apps")?;
        let app = self.wait_for("app tile", |n| {
            n.long && !n.selected && n.label.contains(", app") && !n.label.starts_with("Tray, ")
        })?;
        let tile = app.bounds;
        ensure!(
            tile.width() > 0 && (tile.width() - tile.height()).abs() <= 1,
            "Distorted app tile {tile:?} on {grid}"
        );
        self.act(&app, FOCUS)?;
        self.wait_for("accessibility focus", |n| n.same(&app) && n.accessibility)?;
        self.named(&app, "Preview")?;
        self.wait_for("selected app", |n| n.same(&app) && n.selected)?;
        let preview = format!("App info for {}", app.label);
        self.wait_for("matching app info", |n| {
            n.display == art && n.label == preview
        })?;
        self.paging(Some(&app))?;
        self.click("Back to Home")?;
        Ok(())
    }
    pub fn paging(&mut self, old: Option<&Node>) -> Check<()> {
        let next = self.wait_for("multiple app pages", |n| n.label.starts_with("Next page,"))?;
        self.act(&next, CLICK)?;
        let turned = self.wait_for("page change", |n| {
            n.label.starts_with("Next page,") && n.label != next.label
        })?;
        if let Some(old) = old {
            ensure!(
                !self.perform(old, SELECT)?,
                "Stale app survived a page turn"
            );
        }
        let pager = self.nodes[turned.parent.context("Missing pager parent")?].clone();
        ensure!(pager.scrollable, "Missing page scroll action");
        self.act(&pager, SCROLL_BACK)?;
        self.find(&next.label)?;
        Ok(())
    }
    fn menu(&mut self) -> Check<()> {
        self.click("Menu")?;
        self.find("New folder")?;
        let settings = self.find("Settings")?;
        for n in &self.nodes {
            if n.same(&settings) || !n.clickable || n.window != settings.window {
                continue;
            }
            ensure!(
                !n.bounds.intersects(settings.bounds),
                "Settings overlaps {}",
                n.label
            );
        }
        self.click("Back to Home")?;
        self.find("Menu")?;
        Ok(())
    }
    /// Walk a populated tray without launching any of the user's shortcuts.
    pub fn tray(&mut self) -> Check<()> {
        let grid = self.find("Menu")?.display;
        let initial = self.on_display(grid)?;
        let mut buttons: Vec<_> = self
            .nodes
            .iter()
            .filter(|n| n.display == grid && (n.label.starts_with("Tray, ") || n.label == "Apps"))
            .cloned()
            .collect();
        ensure!(
            buttons.len() >= 3,
            "Move at least two shortcuts before running this check"
        );
        buttons.sort_by_key(|n| n.bounds.l);
        ensure!(buttons[0].label == "Apps" && buttons[0].clickable);
        for pair in buttons.windows(2) {
            let (l, r) = (pair[0].bounds, pair[1].bounds);
            ensure!(
                l.r <= r.l && (l.t + l.b - r.t - r.b).abs() <= 2,
                "Dock targets overlap or change rows"
            );
        }
        let last = self.bottom(grid)?;
        let at = buttons
            .iter()
            .position(|pin| self.nodes.iter().any(|n| n.same(pin) && n.selected))
            .context("No focus in the dock")?;
        for i in 1..=buttons.len() {
            self.key(RIGHT)?;
            let pin = &buttons[(at + i) % buttons.len()];
            let current = self.selected(&pin.label)?;
            ensure!(
                current.bounds == pin.bounds,
                "The dock moved when focus changed"
            );
        }
        if at == 0 {
            self.key(RIGHT)?;
            self.selected(&buttons[1].label)?;
        }
        self.key(Y)?;
        self.find("Move")?;
        self.key(BACK)?;
        self.selected(&buttons[at.max(1)].label)?;
        self.key(UP)?;
        self.selected(&last)?;
        let original = self.find(&initial.label)?;
        self.act(&original, SELECT)?;
        self.selected(&initial.label)?;
        Ok(())
    }
    pub fn full_tray(&mut self) -> Check<()> {
        use crate::library::shelf::TRAY_SIZE;
        ensure!(
            self.dock()?.label.starts_with("Move "),
            "Expected an empty tray"
        );
        self.click("Apps")?;
        let grid = self.find("Back to Home")?.display;
        let apps: Vec<_> = self
            .nodes
            .iter()
            .filter(|n| n.display == grid && n.long && n.label.contains(", app"))
            .take(TRAY_SIZE)
            .map(|n| n.label.clone())
            .collect();
        ensure!(apps.len() == TRAY_SIZE, "Need eight apps on the first page");
        for label in apps {
            let app = self.find(&label)?;
            self.named(&app, "Preview")?;
            self.selected(&label)?;
            self.key(Y)?;
            self.click("Move")?;
            self.click("Tray")?;
            self.find(&format!("Tray, {label}"))?;
            ensure!(!self.nodes.iter().any(|n| n.label == "Apps"));
        }
        ensure!(
            self.nodes
                .iter()
                .filter(|n| n.display == grid && n.label.starts_with("Tray, "))
                .count()
                == TRAY_SIZE,
            "Expected all eight shortcuts to remain visible"
        );
        self.click("Back to Home")?;
        self.tray()
    }
    pub fn empty_tray(&mut self) -> Check<()> {
        self.click("Apps")?;
        self.find("Back to Home")?;
        let app = self.wait_for("selected app", |n| {
            n.long && n.selected && n.label.contains(", app")
        })?;
        let first = self.dock()?;
        ensure!(first.label.starts_with("Move "), "Expected an empty dock");
        // A second press past the dock crosses displays on a swapped device.
        self.bottom(app.display)?;
        let focused = self.dock()?;
        ensure!(focused.selected);
        self.act(&app, SELECT)?;
        self.wait_for("original app", |n| n.same(&app) && n.selected)?;
        // The add button names its current target. Moving across the grid
        // retires the old accessibility node so it cannot move the wrong app.
        self.click(&first.label)?;
        self.click("Tray")?;
        let key = format!("Tray, {}", app.label);
        let shortcut = self.find(&key)?;
        ensure!(shortcut.long && shortcut.clickable);
        ensure!(!self.nodes.iter().any(|n| n.label == first.label));
        self.click("Back to Home")?;
        self.find("Menu")?;
        let last = self.bottom(shortcut.display)?;
        if self.on_display(shortcut.display)?.label == key {
            self.key(LEFT)?;
        }
        self.selected("Apps")?;
        self.key(ENTER)?;
        self.find("Back to Home")?;
        self.selected(&app.label)?;
        self.key(BACK)?;
        self.selected(&last)?;
        self.key(DOWN)?;
        if self.on_display(shortcut.display)?.label == "Apps" {
            self.key(RIGHT)?;
        }
        self.selected(&key)?;
        self.key(UP)?;
        self.selected(&last)?;
        self.key(DOWN)?;
        if self.on_display(shortcut.display)?.label == "Apps" {
            self.key(RIGHT)?;
        }
        self.selected(&key)?;
        self.key(Y)?;
        self.click("Move")?;
        self.click("Remove shortcut")?;
        let plus = self.dock()?;
        ensure!(plus.label.starts_with("Move "));
        self.selected(&last)?;
        Ok(())
    }
    fn open_quick(&mut self) -> Check<()> {
        self.key(ENTER)?;
        self.wait_for("volume control", |n| n.label.starts_with("Volume, "))?;
        self.key(BACK)
    }
    /// Start on the first grid row, with an empty tray and no sessions.
    pub fn status(&mut self) -> Check<()> {
        let grid = self.find("Menu")?.display;
        let art = self.find("Open settings")?.display;
        let tile = self.on_display(grid)?.label;
        if self.sdk >= 34 || self.windows()?.iter().any(|w| w.display == 0 && w.focused) {
            self.stick(grid, 0., -1., 650)?;
        } else {
            self.key(UP)?;
        }
        let tool = self
            .wait_for("header focus", |n| {
                n.display == grid && n.selected && n.label != tile
            })?
            .label;
        self.key(UP)?;
        let mut current = self.on_display(art)?;
        for _ in 0..3 {
            if current.label.starts_with("Quick controls,") {
                break;
            }
            self.key(RIGHT)?;
            current = self.on_display(art)?;
        }
        ensure!(current.label.starts_with("Quick controls,"));
        self.open_quick()?;
        ensure!(self.on_display(art)?.label.starts_with("Quick controls,"));
        self.key(RIGHT)?;
        self.selected("Open settings")?;
        self.key(RIGHT)?;
        ensure!(self.on_display(art)?.label == "Home");
        self.key(DOWN)?;
        self.selected(&tool)?;
        self.key(UP)?;
        self.on_display(art)?;
        self.key(BACK)?;
        self.selected(&tile)?;
        self.status_density(grid, &tool, &tile)?;
        self.status_shortcuts(grid, art)
    }

    fn status_density(&mut self, grid: i32, tool: &str, tile: &str) -> Check<()> {
        // Cycling the density must leave the next confirm on the tool.
        self.key(UP)?;
        if !tool.starts_with("Grid size: ") {
            self.key(RIGHT)?;
        }
        let original = self.on_display(grid)?.label;
        ensure!(original.starts_with("Grid size: "));
        let mut size = original.clone();
        for _ in 0..3 {
            self.key(ENTER)?;
            size = self
                .wait_for("selected grid size", |n| {
                    n.selected && n.label.starts_with("Grid size: ") && n.label != size
                })?
                .label;
        }
        ensure!(size == original);
        self.key(DOWN)?;
        self.selected(tile)?;
        Ok(())
    }

    fn status_shortcuts(&mut self, grid: i32, art: i32) -> Check<()> {
        self.click("Open settings")?;
        self.find("Appearance")?;
        self.key(BACK)?;
        let tile = self.on_display(grid)?.label;
        ensure!(
            tile.starts_with("Settings, folder, "),
            "The artwork shortcut must return to the Home folder"
        );
        self.key(START)?;
        let quick = self.selected("Quick controls")?;
        ensure!(quick.bounds.b < self.find("Settings")?.bounds.t);
        self.open_quick()?;
        self.selected("Quick controls")?;
        self.key(BACK)?;
        self.selected(&tile)?;
        self.key(SWAP)?;
        self.wait_for("swapped status", |n| {
            n.label == "Open settings" && n.display == grid
        })?;
        let last = self.bottom(art)?;
        if self.on_display(art)?.label == "Apps" {
            self.key(RIGHT)?;
        }
        let plus = self.dock()?;
        ensure!(plus.label.starts_with("Move "));
        self.selected(&plus.label)?;
        self.key(DOWN)?;
        self.on_display(grid)?;
        self.key(UP)?;
        self.selected(&plus.label)?;
        self.key(DOWN)?;
        self.on_display(grid)?;
        self.key(BACK)?;
        self.selected(&last)?;
        self.key(SWAP)?;
        self.wait_for("restored displays", |n| {
            n.label == "Open settings" && n.display == art
        })?;
        Ok(())
    }
    fn bottom(&mut self, display: i32) -> Check<String> {
        let mut current = self.on_display(display)?;
        let mut last = String::new();
        for _ in 0..5 {
            if !current.long || current.label.starts_with("Tray, ") {
                break;
            }
            last = current.label.clone();
            self.key(DOWN)?;
            current = self.wait_for("next grid row", |n| {
                n.display == display && n.selected && !n.same(&current)
            })?;
        }
        ensure!(!last.is_empty());
        ensure!(
            current.label == "Apps"
                || current.label.starts_with("Tray, ")
                || current.label.starts_with("Move "),
            "Expected Down to land in the dock, got {}",
            current.label
        );
        Ok(last)
    }
}
