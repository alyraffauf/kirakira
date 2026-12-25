use super::*;

impl Driver<'_, '_> {
    pub fn item_menu(&mut self) -> Check<()> {
        let item = self
            .wait_for("selected tile", |n| n.selected && n.long)?
            .label;
        self.key(Y)?;
        let list = self.wait_for("item options", |n| n.list() && n.children >= 2)?;
        let rows = self.children(&list);
        ensure!(rows.len() >= 2, "Expected two visible options");
        let first = &rows[0].label;
        let second = &rows[1].label;
        self.selected(first)?;
        self.key(DOWN)?;
        self.selected(second)?;
        self.key(UP)?;
        self.selected(first)?;
        // Stick input must restore selection even when the menu is in touch mode.
        self.touch_mode()?;
        self.stick(list.display, 0., -1., 0)?;
        self.selected(first)?;
        self.stick(list.display, 0., 1., 0)?;
        self.selected(second)?;
        self.key(BACK)?;
        self.selected(&item)?;
        Ok(())
    }
    fn game(&mut self) -> Check<Node> {
        self.wait_for("selected game", |n| {
            n.selected && n.named("Game details").is_some()
        })
    }
    fn option(&mut self, row: &Node) -> Check<Node> {
        // Use bounds from the same frame while the list is opening.
        self.wait_with("full selected option", |n, nodes| {
            if n.label != row.label || !n.selected {
                return false;
            }
            let Some(parent) = n.parent else {
                return false;
            };
            let Some(second) = nodes.iter().filter(|s| s.parent == Some(parent)).nth(1) else {
                return false;
            };
            nodes[parent].bounds.contains(n.bounds)
                && n.bounds.height() >= second.bounds.height() - 1
        })
    }
    pub fn options(&mut self) -> Check<()> {
        let game = self.game()?;
        self.key(Y)?;
        let list = self.wait_for("scrollable game options", |n| {
            n.list() && n.scrollable && n.children >= 4
        })?;
        let rows = self.children(&list);
        ensure!(rows.len() >= 4);
        let edge = rows.last().context("No options")?;
        ensure!(
            rows.iter().all(|row| list.bounds.contains(row.bounds)
                && (row.bounds.height() - rows[0].bounds.height()).abs() <= 1),
            "The menu exposed a clipped option"
        );
        self.option(&rows[0])?;
        self.key(UP)?;
        self.option(&rows[0])?;
        self.repeat(DOWN, rows.len() - 1)?;
        let focused = self.option(edge)?;
        let visible = self.children(&self.nodes[focused.parent.context("No list")?]);
        ensure!(
            visible
                .iter()
                .map(|n| &n.label)
                .eq(rows.iter().map(|n| &n.label)),
            "Scrolled before reaching the last full row"
        );
        self.key(DOWN)?;
        let next = self.wait_for("first option beyond the page", |n| {
            n.selected && n.parent.is_some() && !rows.iter().any(|row| row.label == n.label)
        })?;
        let focused = self.option(&next)?;
        let visible = self.children(&self.nodes[focused.parent.context("No list")?]);
        ensure!(
            visible.iter().map(|n| &n.label).eq(rows
                .iter()
                .skip(1)
                .chain([&next])
                .map(|n| &n.label)),
            "The options menu should scroll by exactly one row"
        );
        self.repeat(UP, 2)?;
        self.option(&rows[rows.len() - 2])?;
        self.stick(list.display, 0., 1., 430)?;
        self.option(&next)?;
        self.key(BACK)?;
        self.selected(&game.label)?;
        Ok(())
    }
    pub fn details(&mut self) -> Check<()> {
        let game = self.game()?;
        self.key(X)?;
        let action = self.wait_for("focused game action", |n| {
            n.focused && matches!(n.label.as_str(), "Play" | "Resume")
        })?;
        let display = action.display;
        self.key(DOWN)?;
        self.focused(&action.label)?;
        self.key(UP)?;
        self.stick(display, 1., 0., 0)?;
        if let Some(shot) = self
            .nodes
            .iter()
            .find(|n| n.clickable && n.label.starts_with("Screenshots,"))
            .cloned()
        {
            self.focused(&shot.label)?;
            self.key(ENTER)?;
            self.find("Close screenshot viewer")?;
            let total = shot
                .label
                .split_whitespace()
                .nth(1)
                .context("Screenshot count")?
                .parse::<usize>()?;
            let first = format!("Screenshot 1 of {total}");
            self.find(&first)?;
            let prefix = format!("{first} for ");
            let image = self.wait_for("gallery image", |n| n.label.starts_with(&prefix))?;
            ensure!(
                image.bounds.height() > image.win_bounds.height() / 2,
                "Gallery swipe area too small"
            );
            if total > 1 {
                self.key(RIGHT)?;
                self.find(&format!("Screenshot 2 of {total}"))?;
                self.key(LEFT)?;
                self.find(&first)?;
            }
            self.key(BACK)?;
            self.focused(&shot.label)?;
            self.stick(display, 1., 0., 0)?;
        }
        if let Some(action) = self
            .nodes
            .iter()
            .find(|n| n.clickable && matches!(n.label.as_str(), "Options" | "Emulator"))
            .map(|n| n.label.clone())
        {
            self.focused(&action)?;
            self.key(ENTER)?;
            self.wait_for("game options", |n| n.focused && n.label != action)?;
            self.key(BACK)?;
            self.focused(&action)?;
            self.stick(display, 1., 0., 0)?;
        }
        self.focused("Back")?;
        self.key(LEFT)?;
        self.key(RIGHT)?;
        self.focused("Back")?;
        self.key(ENTER)?;
        ensure!(
            game.label == self.game()?.label,
            "Back changed the selected game"
        );
        Ok(())
    }
}

/// Run only on the disposable dual-screen library, with an APK replacement
/// between the two calls. All state is changed through the visible launcher.
impl Driver<'_, '_> {
    fn example_favorite(&mut self) -> Check<Node> {
        self.wait_for("favorited Example game", |n| {
            n.label.starts_with("Example, ") && n.label.ends_with(", favorite")
        })
    }
    fn pin_upgrade_shortcut(&mut self) -> Check<()> {
        self.key(Y)?;
        let target = self.find("Pin to tray")?;
        if target.clickable {
            return self.act(&target, CLICK);
        }
        // Android's ListView exposes text separately from its selectable row.
        let list = self
            .nodes
            .iter()
            .find(|n| n.list() && n.bounds.contains(target.bounds))
            .context("Missing tray option list")?;
        let index = self
            .children(list)
            .iter()
            .position(|row| row.bounds.contains(target.bounds))
            .context("Missing tray option row")?;
        self.repeat(DOWN, index)?;
        self.key(ENTER)
    }
    pub fn prepare_upgrade(&mut self) -> Check<()> {
        let grid = self.find("Grid size: Medium")?;
        ensure!(grid.display != 0, "Expected a fresh, unswapped layout");
        self.act(&grid, CLICK)?;
        self.find("Grid size: Compact")?;
        self.pin_upgrade_shortcut()?;
        self.wait_for("pinned GBA folder", |n| n.label.starts_with("Tray, "))?;
        self.open("Open Game Boy Advance")?;
        // Both versions support the same controller path. The old Android
        // ListView puts option labels on non-clickable text children.
        self.wait_for("unstarred sample game", |n| {
            n.selected && n.label.starts_with("Example, ") && !n.label.ends_with(", favorite")
        })?;
        self.key(Y)?;
        self.find("Add to favorites")?;
        self.key(ENTER)?;
        self.example_favorite()?;
        self.pin_upgrade_shortcut()?;
        self.wait_for("pinned Example", |n| n.label.starts_with("Tray, Example,"))?;
        self.key(Y)?;
        self.find("Pin to Home")?;
        self.key(DOWN)?;
        self.key(ENTER)?;
        self.example_favorite()?;
        self.key(BACK)?;
        self.example_favorite()?;
        self.key(SWAP)?;
        self.wait_for("swapped compact grid", |n| {
            n.label == "Grid size: Compact" && n.display == 0
        })?;
        Ok(())
    }
    pub fn verify_upgrade(&mut self) -> Check<()> {
        ensure!(
            self.find("Grid size: Compact")?.display == 0,
            "Display order lost during upgrade"
        );
        self.find("Settings, folder, 6 sections")?;
        let folder = self.wait_for("restored system shortcut", |n| {
            n.label.starts_with("Tray, Game Boy Advance,")
        })?;
        let pin = self.wait_for("restored favorite shortcut", |n| {
            n.label.starts_with("Tray, Example,") && n.label.ends_with(", favorite")
        })?;
        ensure!(
            folder.display == 0 && pin.display == 0 && folder.bounds.r <= pin.bounds.l,
            "Shortcut order changed after upgrade"
        );
        self.act(&folder, CLICK)?;
        self.example_favorite()?;
        self.click("Back to Home")?;
        let game = self.example_favorite()?;
        self.act(&game, LONG_CLICK)?;
        self.find("Unpin from Home")?;
        self.key(BACK)?;
        self.browse("Favorites")?;
        self.example_favorite()?;
        Ok(())
    }
}
