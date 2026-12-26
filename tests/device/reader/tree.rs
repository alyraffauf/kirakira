use super::*;

pub const CLICK: i32 = 16;
pub const LONG_CLICK: i32 = 32;
pub const SELECT: i32 = 4;
pub const FOCUS: i32 = 64;
pub const SCROLL_FORWARD: i32 = 4096;
pub const SCROLL_BACK: i32 = 8192;
pub const PROGRESS: i32 = 0x102003d;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Bounds {
    pub l: i32,
    pub t: i32,
    pub r: i32,
    pub b: i32,
}
impl Bounds {
    fn read(env: &mut Env, target: &JObject) -> Result<Self> {
        let rect = new!(env, "android/graphics/Rect", "()V")?;
        call!(
            env,
            target,
            "getBoundsInScreen",
            "(Landroid/graphics/Rect;)V",
            obj(&rect)
        )?;
        Ok(Self {
            l: field!(env, &rect, "left", "I")?.i()?,
            t: field!(env, &rect, "top", "I")?.i()?,
            r: field!(env, &rect, "right", "I")?.i()?,
            b: field!(env, &rect, "bottom", "I")?.i()?,
        })
    }
    pub fn width(self) -> i32 {
        self.r - self.l
    }
    pub fn height(self) -> i32 {
        self.b - self.t
    }
    pub fn valid(self) -> bool {
        self.width() > 0 && self.height() > 0
    }
    pub fn contains(self, child: Self) -> bool {
        self.l <= child.l && self.t <= child.t && self.r >= child.r && self.b >= child.b
    }
    pub fn intersects(self, b: Self) -> bool {
        self.r > b.l && b.r > self.l && self.b > b.t && b.b > self.t
    }
}

pub struct Window {
    pub display: i32,
    pub focused: bool,
    pub package: String,
    pub bounds: Bounds,
    root: Handle,
}
fn windows(env: &mut Env, ui: &JObject) -> Check<Vec<Window>> {
    let displays = call!(
        env,
        ui,
        "getWindowsOnAllDisplays",
        "()Landroid/util/SparseArray;"
    )?
    .l()?;
    let mut windows = vec![];
    for i in 0..call!(env, &displays, "size", "()I")?.i()? {
        let list = call!(env, &displays, "valueAt", "(I)Ljava/lang/Object;", Int(i))?.l()?;
        for j in 0..call!(env, &list, "size", "()I")?.i()? {
            let window = call!(env, &list, "get", "(I)Ljava/lang/Object;", Int(j))?.l()?;
            let node = call!(
                env,
                &window,
                "getRoot",
                "()Landroid/view/accessibility/AccessibilityNodeInfo;"
            )?
            .l()?;
            if node.is_null() {
                continue;
            }
            let package = call!(env, &node, "getPackageName", "()Ljava/lang/CharSequence;")?.l()?;
            windows.push(Window {
                package: text(env, &package)?,
                display: call!(env, &window, "getDisplayId", "()I")?.i()?,
                focused: call!(env, &window, "isFocused", "()Z")?.z()?,
                bounds: Bounds::read(env, &window)?,
                root: env.new_global_ref(node)?,
            });
        }
    }
    Ok(windows)
}

#[derive(Clone)]
pub struct Node {
    raw: Arc<Handle>,
    pub bounds: Bounds,
    pub win_bounds: Bounds,
    pub display: i32,
    pub window: i32,
    pub label: String,
    pub class: String,
    pub children: i32,
    pub clickable: bool,
    pub long: bool,
    pub selected: bool,
    pub focused: bool,
    pub accessibility: bool,
    pub checked: bool,
    pub checkable: bool,
    pub scrollable: bool,
    pub range: bool,
    pub actions: Vec<(i32, String)>,
    pub parent: Option<usize>,
    id: i32,
}
impl Node {
    pub fn check_slider(&self) -> Check<()> {
        let has = |code| self.actions.iter().any(|(id, _)| *id == code);
        ensure!(
            self.class == "android.widget.SeekBar"
                && self.range
                && self.scrollable
                && has(PROGRESS)
                && (has(SCROLL_BACK) || has(SCROLL_FORWARD))
                && !self.clickable
                && !has(CLICK),
            "Expected an adjustable slider without a click action for {}. Got {:?}",
            self.label,
            self.actions
        );
        Ok(())
    }
    fn perform(&self, env: &mut Env, action: i32) -> Check<bool> {
        Ok(call!(env, &**self.raw, "performAction", "(I)Z", Int(action))?.z()?)
    }
    pub fn same(&self, other: &Self) -> bool {
        self.window == other.window && self.id == other.id
    }
    pub fn named(&self, s: &str) -> Option<i32> {
        self.actions
            .iter()
            .find(|(_, label)| label == s)
            .map(|(id, _)| *id)
    }
    pub fn list(&self) -> bool {
        self.class == "android.widget.ListView"
    }
    fn read(env: &mut Env, raw: &JObject, window: &Window, parent: Option<usize>) -> Check<Self> {
        let desc = call!(
            env,
            raw,
            "getContentDescription",
            "()Ljava/lang/CharSequence;"
        )?
        .l()?;
        let name = if desc.is_null() {
            call!(env, raw, "getText", "()Ljava/lang/CharSequence;")?.l()?
        } else {
            desc
        };
        let class = call!(env, raw, "getClassName", "()Ljava/lang/CharSequence;")?.l()?;
        let list = call!(env, raw, "getActionList", "()Ljava/util/List;")?.l()?;
        let mut actions = vec![];
        for i in 0..call!(env, &list, "size", "()I")?.i()? {
            let a = call!(env, &list, "get", "(I)Ljava/lang/Object;", Int(i))?.l()?;
            let id = call!(env, &a, "getId", "()I")?.i()?;
            let label = call!(env, &a, "getLabel", "()Ljava/lang/CharSequence;")?.l()?;
            actions.push((id, text(env, &label)?));
        }
        Ok(Self {
            bounds: Bounds::read(env, raw)?,
            win_bounds: window.bounds,
            display: window.display,
            window: call!(env, raw, "getWindowId", "()I")?.i()?,
            id: call!(env, raw, "hashCode", "()I")?.i()?,
            parent,
            label: text(env, &name)?,
            class: text(env, &class)?,
            children: call!(env, raw, "getChildCount", "()I")?.i()?,
            clickable: call!(env, raw, "isClickable", "()Z")?.z()?,
            long: call!(env, raw, "isLongClickable", "()Z")?.z()?,
            selected: call!(env, raw, "isSelected", "()Z")?.z()?,
            focused: call!(env, raw, "isFocused", "()Z")?.z()?,
            accessibility: call!(env, raw, "isAccessibilityFocused", "()Z")?.z()?,
            checked: call!(env, raw, "isChecked", "()Z")?.z()?,
            checkable: call!(env, raw, "isCheckable", "()Z")?.z()?,
            scrollable: call!(env, raw, "isScrollable", "()Z")?.z()?,
            range: !call!(
                env,
                raw,
                "getRangeInfo",
                "()Landroid/view/accessibility/AccessibilityNodeInfo$RangeInfo;"
            )?
            .l()?
            .is_null(),
            actions,
            raw: Arc::new(env.new_global_ref(raw)?),
        })
    }
}
struct Hierarchy<'a> {
    nodes: &'a mut Vec<Node>,
    window: &'a Window,
    root: Bounds,
}
impl Hierarchy<'_> {
    fn collect(
        &mut self,
        env: &mut Env,
        raw: &JObject,
        parent: Option<usize>,
        depth: usize,
    ) -> Check<()> {
        if raw.is_null() {
            return Ok(());
        }
        ensure!(
            depth < 80 && self.nodes.len() < 8192,
            "Accessibility hierarchy is too deep or large"
        );
        let package = call!(env, raw, "getPackageName", "()Ljava/lang/CharSequence;")?.l()?;
        if text(env, &package)? != PACKAGE {
            return Ok(());
        }
        let mut parent = parent;
        let count = call!(env, raw, "getChildCount", "()I")?.i()?;
        if call!(env, raw, "isVisibleToUser", "()Z")?.z()? {
            let node = Node::read(env, raw, self.window, parent)?;
            if call!(env, raw, "isScreenReaderFocusable", "()Z")?.z()? {
                ensure!(
                    node.bounds.valid() && self.root.contains(node.bounds),
                    "Control '{}' at {:?} outside {:?} on display {}",
                    node.label,
                    node.bounds,
                    self.root,
                    node.display
                );
                ensure!(
                    !node.label.trim().is_empty(),
                    "Missing control label at {:?}",
                    node.bounds
                );
            }
            parent = Some(self.nodes.len());
            self.nodes.push(node);
        }
        for i in 0..count {
            env.with_local_frame(48, |env| -> Check<()> {
                let child = call!(
                    env,
                    raw,
                    "getChild",
                    "(I)Landroid/view/accessibility/AccessibilityNodeInfo;",
                    Int(i)
                )?
                .l()?;
                self.collect(env, &child, parent, depth + 1)
            })?;
        }
        Ok(())
    }
}
impl Driver<'_, '_> {
    pub fn windows(&mut self) -> Check<Vec<Window>> {
        self.env.with_local_frame(64, |env| windows(env, &self.ui))
    }
    pub fn wait_windows<T>(
        &mut self,
        what: &str,
        timeout: Duration,
        find: impl Fn(&[Window]) -> Option<T>,
    ) -> Check<T> {
        let start = Instant::now();
        loop {
            if let Some(value) = find(&self.windows()?) {
                return Ok(value);
            }
            ensure!(start.elapsed() < timeout, "Timed out waiting for {what}");
            sleep(Duration::from_millis(75));
        }
    }
    fn refresh(&mut self) -> Check<()> {
        self.nodes.clear();
        for w in self.windows()?.into_iter().filter(|w| w.package == PACKAGE) {
            self.env.with_local_frame(48, |env| -> Check<()> {
                // A Presentation may publish children before its first layout.
                // Use the hierarchy's screen bounds even if a display clips one pixel.
                let root = Bounds::read(env, &w.root)?;
                if root.valid() {
                    Hierarchy {
                        nodes: &mut self.nodes,
                        window: &w,
                        root,
                    }
                    .collect(env, &w.root, None, 0)?;
                }
                Ok(())
            })?;
        }
        Ok(())
    }
    pub fn wait_for(&mut self, what: &str, f: impl Fn(&Node) -> bool) -> Check<Node> {
        self.wait_with(what, |n, _| f(n))
    }
    pub fn wait_with(&mut self, what: &str, f: impl Fn(&Node, &[Node]) -> bool) -> Check<Node> {
        self.wait_with_timeout(what, Duration::from_secs(4), f)
    }
    pub fn wait_with_timeout(
        &mut self,
        what: &str,
        timeout: Duration,
        f: impl Fn(&Node, &[Node]) -> bool,
    ) -> Check<Node> {
        let start = Instant::now();
        let mut cleared = false;
        loop {
            self.refresh()?;
            if let Some(node) = self.nodes.iter().find(|n| f(n, &self.nodes)) {
                return Ok(node.clone());
            }
            // Rapid back-to-back page changes can leave UiAutomation with
            // the previous list's child IDs even after a subtree event.
            // Retry once without the service cache, without repeating input.
            if !cleared && self.sdk >= 34 && start.elapsed() >= Duration::from_millis(300) {
                call!(self.env, &*self.ui, "clearCache", "()Z")?;
                cleared = true;
                continue;
            }
            if start.elapsed() >= timeout {
                // Avoid printing the UI text of account forms or private game titles.
                let focus = self
                    .nodes
                    .iter()
                    .find(|n| n.selected)
                    .or_else(|| self.nodes.iter().find(|n| n.focused))
                    .map(|n| (&n.class, n.display, n.bounds));
                bail!(
                    "Missing {what} among {} visible launcher nodes. Focus: {focus:?}",
                    self.nodes.len()
                );
            }
            sleep(Duration::from_millis(75));
        }
    }
    pub fn find(&mut self, name: &str) -> Check<Node> {
        self.wait_for(name, |n| n.label == name)
    }
    pub fn selected(&mut self, name: &str) -> Check<Node> {
        self.wait_for(name, |n| n.selected && n.label == name)
    }
    pub fn focused(&mut self, name: &str) -> Check<Node> {
        self.wait_for(name, |n| n.focused && n.label == name)
    }
    pub fn on_display(&mut self, id: i32) -> Check<Node> {
        self.wait_for("focus on display", |n| n.selected && n.display == id)
    }
    pub fn perform(&mut self, node: &Node, action: i32) -> Check<bool> {
        node.perform(self.env, action)
    }
    pub fn act(&mut self, node: &Node, action: i32) -> Check<()> {
        ensure!(
            self.perform(node, action)?,
            "Rejected action {action} on {} on display {}",
            node.class,
            node.display
        );
        Ok(())
    }
    pub fn click(&mut self, name: &str) -> Check<()> {
        let item = self.wait_for(name, |n| n.label == name && n.clickable)?;
        self.act(&item, CLICK)
    }
    pub fn open(&mut self, prefix: &str) -> Check<()> {
        let item = self.wait_for(prefix, |n| n.label.starts_with(prefix) && n.clickable)?;
        self.act(&item, CLICK)
    }
    pub fn named(&mut self, node: &Node, name: &str) -> Check<()> {
        self.act(
            node,
            node.named(name)
                .with_context(|| format!("No action named {name}"))?,
        )
    }
    pub fn children(&self, parent: &Node) -> Vec<Node> {
        self.nodes
            .iter()
            .filter(|n| n.parent.is_some_and(|i| self.nodes[i].same(parent)))
            .cloned()
            .collect()
    }
}
