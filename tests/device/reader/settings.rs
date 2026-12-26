use super::*;

impl Driver<'_, '_> {
    pub(super) fn in_settings(&mut self, section: &str) -> Check<()> {
        self.open("Settings, folder, ")?;
        self.click(section)
    }

    fn hint(&mut self, action: &str) -> Check<Node> {
        let a = format!("A, {action}");
        let b = format!("B, {action}");
        self.wait_for(action, |n| n.label == a || n.label == b)
    }
    pub fn swap(&mut self) -> Check<()> {
        let settings = self.find("Menu")?;
        self.in_settings("System")?;
        let swap = self.hint("Swap screens")?;
        self.act(&swap, CLICK)?;
        self.wait_for("swap hint on other screen", |n| {
            n.label == swap.label && n.display != settings.display
        })?;
        self.click("Back to Settings")?;
        self.click("Back to Home")?;
        ensure!(
            self.find("Menu")?.display != settings.display,
            "Grid did not follow swap"
        );
        Ok(())
    }
    pub(super) fn second_screen(&mut self, enabled: bool) -> Check<()> {
        self.in_settings("System")?;
        let toggle = self.find("Use second screen")?;
        ensure!(toggle.checked != enabled);
        self.act(&toggle, CLICK)?;
        self.wait_for("display switch retaining focus", |n| {
            n.label == "Use second screen" && n.selected && n.checked == enabled
        })?;
        self.click("Back to Settings")?;
        self.click("Back to Home")
    }
    /// Requires both displays. Return to the original grid and artwork screens.
    pub fn displays(&mut self) -> Check<()> {
        let grid = self.find("Menu")?.display;
        let art = self.find("Open settings")?.display;
        ensure!(grid != art);
        for enabled in [false, true] {
            self.second_screen(enabled)?;
            if !enabled {
                let quick = self.wait_with(
                    "single-screen status with battery percentage",
                    |n, nodes| {
                        n.display == 0
                            && n.label.starts_with("Quick controls, ")
                            && n.label.contains("Battery ")
                            && n.label.contains(" percent")
                            && nodes.iter().all(|node| node.display == 0)
                    },
                )?;
                let summary = &quick.label;
                ensure!(
                    [
                        "online",
                        "limited connectivity",
                        "offline",
                        "sign-in required"
                    ]
                    .iter()
                    .any(|status| summary.contains(status)),
                    "Missing network status"
                );
                ensure!(summary.split(", ").any(|s| s.contains(':')), "Missing time");
                let settings = self.find("Menu")?;
                ensure!(settings.display == 0 && !settings.bounds.intersects(quick.bounds));
                self.act(&quick, CLICK)?;
                self.wait_for("single-screen quick controls", |n| {
                    n.label.starts_with("Volume, ")
                })?;
                self.key(BACK)?;
            }
        }
        ensure!(self.find("Menu")?.display == grid);
        ensure!(self.find("Open settings")?.display == art);
        Ok(())
    }
    fn wallpapers(&mut self, dual: bool, value: &str) -> Check<()> {
        self.click("Appearance")?;
        self.wait_for("theme picker", |n| {
            n.label.ends_with(", Open Light theme") || n.label.ends_with(", Open Dark theme")
        })?;
        self.scroll_to(
            "Appearance",
            if value == "Custom" {
                "Reset wallpapers"
            } else if dual {
                "Upper screen wallpaper"
            } else {
                "Home wallpaper"
            },
        )?;
        if dual {
            self.find(&format!("Lower screen wallpaper, {value}"))?;
            self.find(&format!("Upper screen wallpaper, {value}"))?;
        } else {
            self.find(&format!("Home wallpaper, {value}"))?;
        }
        Ok(())
    }
    pub fn library(&mut self) -> Check<()> {
        self.in_settings("Library")?;
        let first = self.selected("Rescan library")?;
        let last = self.find("Download artwork")?;
        ensure!(first.display == last.display && first.bounds.b < last.bounds.t);
        self.key(DOWN)?;
        let sort = self.wait_for("selected sort order", |n| {
            n.selected && n.label.starts_with("Sort games, ")
        })?;
        self.key(LEFT)?;
        self.wait_for("previous order", |n| {
            n.selected && n.label.starts_with("Sort games, ") && n.label != sort.label
        })?;
        self.click("Next sort order")?;
        self.selected(&sort.label)?;
        self.scroll_to("Library", "Download artwork")?;
        self.selected("Download artwork")?;
        self.key(ENTER)?;
        self.click("Back to Library")?;
        self.selected("Download artwork")?;
        self.click("Back to Settings")?;
        self.click("Back to Home")
    }
    pub fn settings(&mut self, custom: bool) -> Check<()> {
        self.open("Settings, folder, ")?;
        let system = self.find("System")?;
        let dual = self.nodes.iter().any(|n| n.label == "Companion");
        self.act(&system, CLICK)?;
        self.wait_for("System settings", |n| n.list() && n.label == "System")?;
        let second = self.nodes.iter().any(|n| n.label == "Use second screen");
        self.hint(if dual {
            "Swap screens"
        } else if second {
            "Toggle Use second screen"
        } else {
            "Toggle Swap A / B buttons"
        })?;
        self.touch_mode()?;
        self.key(DOWN)?;
        if dual {
            let toggle = self.selected("Use second screen")?;
            if self.sdk >= 34 {
                let first = self.find("Swap screens")?.bounds;
                let window = toggle.win_bounds;
                let y = |px: i32| (px - window.t) as f32 / window.height() as f32;
                // Drag a little over one row. The toggle should move to the
                // first position and keep focus while it remains visible.
                let from = y(toggle.bounds.b - toggle.bounds.height() / 4);
                let to = y(first.t + first.height() / 2);
                self.swipe(&toggle, (0.5, from), (0.5, to))?;
                self.wait_for("selected toggle in the top row", |n| {
                    n.selected && n.label == toggle.label && (n.bounds.t - first.t).abs() <= 1
                })?;
            }
        }
        self.scroll_to("System", "Check for updates")?;
        self.hint("Check for updates")?;
        self.click("Back to Settings")?;
        self.wallpapers(dual, if custom { "Custom" } else { "Default" })?;
        if custom {
            let reset = self.hint("Reset wallpapers")?;
            self.act(&reset, CLICK)?;
            self.find("Reset wallpapers?")?;
            let cancel = self.focused("Cancel")?;
            self.act(&cancel, CLICK)?;
            self.hint("Reset wallpapers")?;
            self.click("Back to Settings")?;
            self.wallpapers(dual, "Custom")?;
            self.hint("Reset wallpapers")?;
        } else {
            ensure!(
                !self
                    .nodes
                    .iter()
                    .any(|n| n.label.starts_with("Reset wallpapers"))
            );
        }
        self.click("Back to Settings")?;
        self.click("Back to Home")
    }
    pub fn achievements(&mut self) -> Check<()> {
        self.in_settings("Achievements")?;
        self.open("RetroAchievements")?;
        self.wait_for("Web API key", |n| n.label.contains("Web API key"))?;
        self.click("Connect")?;
        self.find("Fill out each field")?;
        self.key(BACK)?;
        self.click("Back to Settings")?;
        self.click("Back to Home")
    }
    pub fn scraper(&mut self) -> Check<()> {
        self.in_settings("Library")?;
        self.scroll_to("Library", "Download artwork")?;
        self.open("Download artwork")?;
        self.click("Find missing artwork")?;
        self.wait_for("connect prompt", |n| {
            n.label
                .contains("Connect SteamGridDB or ScreenScraper first.")
        })?;
        self.click("Connect SteamGridDB")?;
        self.find("SteamGridDB API key")?;
        self.click("Cancel")?;
        self.click("Connect ScreenScraper")?;
        for field in ["Username", "Password", "Developer ID", "Developer password"] {
            self.find(field)?;
        }
        self.click("Connect")?;
        self.find("Fill out each field")?;
        self.key(BACK)?;
        self.click("Back to Library")?;
        self.click("Back to Settings")?;
        self.click("Back to Home")
    }
    pub fn video(&mut self) -> Check<()> {
        self.in_settings("Appearance")?;
        self.scroll_to("Appearance", "Video snaps")?;
        self.open("Video snaps")?;
        self.click("Back to Settings")?;
        self.click("Back to Home")?;
        self.open("Game Boy Advance, folder, ")?;
        self.wait_with("Example ROM and its caption", |game, nodes| {
            game.selected
                && game.label.starts_with("Example, ")
                && nodes.iter().any(|n| {
                    n.display == game.display
                        && matches!(
                            n.label.as_str(),
                            "Add to favorites" | "Remove from favorites"
                        )
                        && n.bounds.b <= game.bounds.t
                        && game.bounds.t - n.bounds.b < n.bounds.height()
                })
        })?;
        Ok(())
    }
    pub fn update(&mut self) -> Check<()> {
        self.in_settings("System")?;
        self.scroll_to("System", "Check for updates")?;
        self.open("Check for updates")?;
        self.wait_with_timeout("update result", Duration::from_secs(11), |n, _| {
            ["up to date", "GitHub", "ahead of latest", "→", "timed out"]
                .iter()
                .any(|s| n.label.contains(s))
        })?;
        Ok(())
    }
}
