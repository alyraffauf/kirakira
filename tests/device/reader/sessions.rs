use super::*;
impl Driver<'_, '_> {
    pub fn sessions(&mut self) -> Check<()> {
        self.key(START)?;
        self.wait_for("Now playing menu row", |n| {
            n.label.starts_with("Now playing") && n.selected
        })?;
        let playing = self.find("Now playing")?.bounds;
        let quick = self.find("Quick controls")?.bounds;
        ensure!(playing.b <= quick.t);
        self.key(DOWN)?;
        self.selected("Quick controls")?;
        self.key(UP)?;
        self.selected("Now playing")?;
        self.key(ENTER)?;
        self.find("Session options")?;
        self.find("Resume")?;
        let count = self
            .nodes
            .iter()
            .filter(|n| n.clickable && n.long && n.named("Session options").is_some())
            .count();
        ensure!(count > 0, "No running session rows in Now playing");
        let has_bulk = self
            .nodes
            .iter()
            .any(|n| n.clickable && matches!(n.label.as_str(), "Clear all" | "Close all"));
        ensure!(
            has_bulk == (count > 1),
            "Bulk clear/close header button mismatch for {count} session(s)"
        );
        if count > 1 {
            self.key(DOWN)?;
        }
        self.key(Y)?;
        let first = self.wait_for("resume action", |n| {
            matches!(n.label.as_str(), "Resume" | "Return to app")
        })?;
        self.find("Game management")?;
        self.key(BACK)?;
        self.find("Session options")?;
        self.key(Y)?;
        self.find(&first.label)?;
        self.key(BACK)?;
        self.find("Session options")?;
        self.key(BACK)?;
        self.selected("Now playing")?;
        self.key(BACK)?;
        let grid = self.wait_for("library grid", |n| n.label.starts_with("Grid size: "))?;
        ensure!(
            !self
                .nodes
                .iter()
                .any(|n| n.display == grid.display && n.label.starts_with("Now playing,")),
            "The session switcher still takes a slot in the grid header"
        );
        // A visible suspended game must offer the same action from its tile.
        if let Some(tile) = self
            .nodes
            .iter()
            .find(|n| n.label.starts_with("Suspended, ") && n.named("Game details").is_some())
            .cloned()
        {
            self.act(&tile, SELECT)?;
            self.selected(&tile.label)?;
            self.key(Y)?;
            self.selected("Resume")?;
            self.key(BACK)?;
            self.selected(&tile.label)?;
        }
        Ok(())
    }
    pub fn companion(&mut self) -> Check<()> {
        let lower = self.find("Blank lower screen")?;
        if self.sdk >= 34 {
            self.swipe(&lower, (0.64, 0.82), (0.64, 0.16))?;
            self.find("Close apps")?;
            self.swipe(&lower, (0.64, 0.16), (0.64, 0.82))?;
            self.find("Blank lower screen")?;
        }
        self.click("Apps")?;
        self.find("Close apps")?;
        self.paging(None)?;
        let drawer = self.wait_for("drawer app", |n| n.long && !n.label.starts_with("Tray, "))?;
        self.act(&drawer, LONG_CLICK)?;
        let cancel = self.find("Cancel")?;
        ensure!(
            !self.nodes.iter().any(|n| n.label == "Close apps"),
            "Drawer behind dialog"
        );
        self.act(&cancel, CLICK)?;
        self.click("Close apps")?;
        let moon = self.find("Blank lower screen")?.bounds;
        self.click("Brightness")?;
        let level = self.wait_for("brightness slider", |n| {
            n.class == "android.widget.SeekBar"
                && n.range
                && n.selected
                && n.label.contains("brightness")
        })?;
        ensure!(
            self.nodes.iter().filter(|n| n.range).count() == 2
                && self
                    .nodes
                    .iter()
                    .any(|n| n.range && n.label.starts_with("Volume,")),
            "Expected one volume slider and one brightness slider"
        );
        level.check_slider()?;
        self.click("Back")?;
        ensure!(
            self.find("Blank lower screen")?.bounds == moon,
            "Moon moved"
        );
        self.click("Blank lower screen")?;
        let wake = self.find("Wake lower screen")?;
        ensure!(
            self.nodes.iter().filter(|n| n.clickable).count() == 1,
            "Controls behind blank screen"
        );
        self.act(&wake, CLICK)?;
        self.find("Apps")?;
        Ok(())
    }
    // Additional disposable-device checks launch a stock test app and navigate
    // back through the public Home entry point.
    pub fn play(&mut self, companion: bool) -> Check<()> {
        self.click("Apps")?;
        self.find("Back to Home")?;
        let clock = self.wait_for("Clock or Calculator app", |n| {
            n.long && (n.label.ends_with("Clock, app") || n.label.ends_with("Calculator, app"))
        })?;
        let name = clock
            .label
            .trim_start_matches("Suspended, ")
            .trim_end_matches(", app");
        self.act(&clock, CLICK)?;
        // Home and the launched app can both be visible during the Android
        // transition. Wait for the actual handoff before testing the companion.
        self.wait_windows(
            "handoff to Clock or Calculator",
            Duration::from_secs(6),
            |windows| {
                (windows.iter().any(|w| {
                    w.display == 0
                        && (w.package.contains("clock") || w.package.contains("calculator"))
                }) && !windows
                    .iter()
                    .any(|w| w.display == 0 && w.package == PACKAGE))
                .then_some(())
            },
        )?;
        let handed_off_at = Instant::now();
        if companion {
            self.companion()?;
        }
        sleep(Duration::from_secs(6).saturating_sub(handed_off_at.elapsed()));
        ensure!(
            self.windows()?.iter().any(|w| w.display == 0
                && (w.package.contains("clock") || w.package.contains("calculator"))),
            "Test app did not start"
        );
        let ctx = call!(
            self.env,
            &*self.reader,
            "getContext",
            "()Landroid/content/Context;"
        )?
        .l()?;
        let mut intent = crate::players::intent::Intent::action(crate::players::intent::MAIN);
        intent.component = Some(crate::library::entry::Component {
            package: PACKAGE.into(),
            class: format!("{PACKAGE}.Home"),
        });
        intent.flags = crate::players::intent::NEW_TASK;
        ensure!(launch::start(self.env, &ctx, &intent, Default::default())?);
        let tile = self.selected(&format!("Suspended, {name}, app"))?;
        if tile.display != 0 {
            // The stock app is in the first row of the disposable Apps grid.
            let header = format!("Now playing, {name}");
            let counted = format!("{header} (+");
            let playing = self.wait_for(&header, |n| {
                n.label == header || n.label.starts_with(&counted)
            })?;
            ensure!(playing.display != tile.display);
            self.repeat(UP, 2)?;
            self.selected(&playing.label)?;
            self.key(ENTER)?;
            self.find("Session options")?;
            self.key(BACK)?;
            self.selected(&playing.label)?;
            self.key(BACK)?;
            self.selected(&tile.label)?;
        }
        self.sessions()?;
        self.key(START)?;
        self.click("Activity log")?;
        self.find("Most played")?;
        let recorded = self.wait_for("recorded session", |n| {
            n.label.starts_with(&format!("1. {name}"))
        })?;
        self.act(&recorded, CLICK)?;
        self.selected("Return to app")?;
        self.find("App info")?;
        self.key(BACK)?;
        self.selected(&recorded.label)?;
        self.key(BACK)?;
        self.selected("Activity log")?;
        self.key(BACK)?;
        self.selected(&format!("Suspended, {name}, app"))?;
        self.click("Back to Home")?;
        self.find("Menu")?;
        Ok(())
    }
    pub fn management(&mut self) -> Check<()> {
        self.in_settings("System")?;
        self.scroll_to("System", "Game management")?;
        let game = self.wait_for("game management without a grant", |n| {
            n.selected
                && n.label.starts_with("Game management")
                && n.label.contains("Not installed")
        })?;
        self.act(&game, CLICK)?;
        self.open("How to connect")?;
        self.wait_for("setup instructions", |n| {
            n.label.contains("Resume works without setup")
        })?;
        self.key(BACK)?;
        self.click("Back to System")?;
        self.click("Back to Settings")?;
        self.click("Back to Home")?;
        self.wait_for("library grid", |n| n.label.starts_with("Grid size: "))?;
        self.key(START)?;
        let now = self.selected("Now playing")?;
        self.act(&now, CLICK)?;
        let options = self.find("Session options")?;
        self.act(&options, CLICK)?;
        self.find("App info, Force stop in Android settings")?;
        self.click("Dismiss from Now playing, Leaves the app running")?;
        self.find("Quick controls")?;
        ensure!(
            !self
                .nodes
                .iter()
                .any(|n| n.label.starts_with("Now playing"))
        );
        self.key(BACK)?;
        self.wait_for("library grid", |n| n.label.starts_with("Grid size: "))?;
        Ok(())
    }
}
