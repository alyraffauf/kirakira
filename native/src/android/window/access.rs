//! One accessibility hierarchy per display. Android can hold an old node
//! across page changes, so identities are never reused for a different item.
use super::*;
use crate::ui::{Gesture, Hit, Node, Rect, Tree};
use jni::{
    JValue::{Bool, Float, Int},
    objects::{Global, Reference},
};

const CLICK: i32 = 16;
const LONG_CLICK: i32 = 32;
const SELECT: i32 = 4;
const WINDOW_CONTENT_CHANGED: i32 = 0x800;
const ACCESSIBILITY_FOCUS_CLEARED: i32 = 0x10000;
const ACCESSIBILITY_FOCUSED: i32 = 0x8000;
const HOVER_ENTER: i32 = 128;
const HOVER_EXIT: i32 = 256;
const ACTION_HOVER_EXIT: i32 = 10;
const VIEW_SELECTED: i32 = 4;
const PREVIEW: i32 = 0x7f010002;
const EXTRA: i32 = 0x7f010010;
const GAIN: i32 = 64;
const LOSE: i32 = 128;
const FORWARD: i32 = 4096;
const BACK: i32 = 8192;
const HOST: i32 = -1;
const SET_PROGRESS: i32 = 0x102003d;

use crate::android::graphics::{AccessibilityManager, View};

pub struct Surface {
    // The window manager transforms the entering activity between a root
    // query and its virtual children. Publish them when both use the same bounds.
    pub entering: bool,
    pub view: Global<View<'static>>,
    overlay: Option<Global<View<'static>>>,
    overlay_bounds: Option<[i32; 4]>,
    accessibility: Option<Global<AccessibilityManager<'static>>>,
    pub tree: Tree,
    pub scale: f32,
    wake_at: i64,
    next: i32,
    focused: i32,
    hovered: i32,
    package: String,
    sdk: i32,
}
fn bounds<'a>(env: &mut Env<'a>, rect: Rect) -> Result<JObject<'a>> {
    new!(
        env,
        "android/graphics/Rect",
        "(IIII)V",
        Int(rect.l.round() as i32),
        Int(rect.t.round() as i32),
        Int(rect.r.round() as i32),
        Int(rect.b.round() as i32)
    )
}
fn simple(env: &mut Env, info: &JObject, code: i32) -> Result<()> {
    call!(env, info, "addAction", "(I)V", Int(code))?;
    Ok(())
}
fn action(env: &mut Env, info: &JObject, id: i32, label: &str) -> Result<()> {
    let label = env.new_string(label)?;
    let action = new!(
        env,
        "android/view/accessibility/AccessibilityNodeInfo$AccessibilityAction",
        "(ILjava/lang/CharSequence;)V",
        Int(id),
        obj(&label)
    )?;
    call!(
        env,
        info,
        "addAction",
        "(Landroid/view/accessibility/AccessibilityNodeInfo$AccessibilityAction;)V",
        obj(&action)
    )?;
    Ok(())
}
fn scroll(env: &mut Env, info: &JObject, state: Option<(bool, bool)>) -> Result<()> {
    if let Some((b, f)) = state
        && (b || f)
    {
        call!(env, info, "setScrollable", "(Z)V", Bool(true))?;
        if b {
            simple(env, info, BACK)?;
        }
        if f {
            simple(env, info, FORWARD)?;
        }
    }
    Ok(())
}
impl Surface {
    pub fn new(env: &mut Env, ctx: &JObject, host: i32, slot: i32) -> Result<Self> {
        let access = new!(
            env,
            "town/aly/kirakira/Access",
            "(II)V",
            Int(host),
            Int(slot)
        )?;
        let view = new!(
            env,
            "town/aly/kirakira/Board",
            "(Landroid/content/Context;IILandroid/view/accessibility/AccessibilityNodeProvider;)V",
            obj(ctx),
            Int(host),
            Int(slot),
            obj(&access)
        )?;
        call!(env, &view, "setImportantForAccessibility", "(I)V", Int(1))?;
        call!(env, &view, "setFocusableInTouchMode", "(Z)V", Bool(true))?;
        let overlay = maybe(env, |env| {
            let v = new!(
                env,
                "town/aly/kirakira/Overlay",
                "(Landroid/content/Context;II)V",
                obj(ctx),
                Int(host),
                Int(slot)
            )?;
            call!(env, &v, "setImportantForAccessibility", "(I)V", Int(2))?;
            call!(env, &v, "setFocusable", "(Z)V", Bool(false))?;
            call!(env, &v, "setClickable", "(Z)V", Bool(false))?;
            // Keep this sibling in the parent's display list. Making it visible
            // during Board.onDraw leaves a frame without the tile and caption.
            // With no overlay_bounds its draw callback records nothing.
            env.new_cast_global_ref::<View>(&v)
        });
        let sdk = constant!(env, "android/os/Build$VERSION", "SDK_INT", "I")?.i()?;
        let accessibility = maybe(env, |env| {
            let mgr = service(env, ctx, "accessibility")?;
            env.new_cast_global_ref::<AccessibilityManager>(&mgr)
        });
        Ok(Self {
            entering: slot == 0,
            view: env.new_cast_global_ref::<View>(&view)?,
            overlay,
            overlay_bounds: None,
            accessibility,
            tree: Tree::default(),
            scale: 1.,
            wake_at: 0,
            next: 0,
            focused: HOST,
            hovered: HOST,
            package: app_id(env, ctx)?,
            sdk,
        })
    }
    fn accessibility_enabled(&self, env: &mut Env) -> bool {
        self.accessibility
            .as_ref()
            .and_then(|mgr| maybe(env, |env| mgr.is_enabled(env)))
            .unwrap_or(false)
    }
    pub(super) fn metrics(&self, env: &mut Env) -> Result<Metrics> {
        let ctx = call!(
            env,
            &*self.view,
            "getContext",
            "()Landroid/content/Context;"
        )?
        .l()?;
        Ok(metrics(env, &ctx)?.0)
    }
    pub fn has_overlay(&self) -> bool {
        self.overlay.is_some()
    }
    pub fn mount(&mut self, env: &mut Env, owner: &JObject) -> Result<()> {
        call!(
            env,
            owner,
            "setContentView",
            "(Landroid/view/View;)V",
            obj(&*self.view)
        )?;
        if let Some(overlay) = &self.overlay {
            let attached = maybe(env, |env| {
                let parent =
                    call!(env, &*self.view, "getParent", "()Landroid/view/ViewParent;")?.l()?;
                if parent.is_null() {
                    return Ok(false);
                }
                let lp = new!(
                    env,
                    "android/widget/FrameLayout$LayoutParams",
                    "(II)V",
                    Int(1),
                    Int(1)
                )?;
                call!(
                    env,
                    &parent,
                    "addView",
                    "(Landroid/view/View;Landroid/view/ViewGroup$LayoutParams;)V",
                    obj(&**overlay),
                    obj(&lp)
                )?;
                Ok(true)
            })
            .unwrap_or(false);
            if !attached {
                self.overlay = None;
            }
        }
        // A canvas has no native child to take initial focus. Without this
        // Android can consume the first D-pad press just leaving touch mode.
        call!(env, &*self.view, "requestFocus", "()Z")?;
        Ok(())
    }
    pub fn overlay_origin(&self) -> Option<(i32, i32)> {
        self.overlay_bounds.map(|b| (b[0], b[1]))
    }
    pub fn ensure_overlay_layout(&self, env: &mut Env) -> Result<()> {
        let (Some(view), Some([l, t, r, b])) = (&self.overlay, self.overlay_bounds) else {
            return Ok(());
        };
        let w = (r - l).max(1);
        let h = (b - t).max(1);
        if view.get_left(env)? != l
            || view.get_top(env)? != t
            || view.get_width(env)? != w
            || view.get_height(env)? != h
        {
            view.layout(env, l, t, l + w, t + h)?;
        }
        Ok(())
    }
    pub fn show_overlay(&mut self, env: &mut Env, bounds: [i32; 4]) -> Result<()> {
        let Some(overlay) = &self.overlay else {
            return Ok(());
        };
        self.overlay_bounds = Some(bounds);
        self.ensure_overlay_layout(env)?;
        // Record the selection in the same traversal that stops drawing it inline.
        overlay.invalidate(env)?;
        Ok(())
    }
    pub fn invalidate_overlay(&self, env: &mut Env) -> Result<()> {
        let (Some(overlay), Some(_)) = (&self.overlay, self.overlay_bounds) else {
            return Ok(());
        };
        overlay.post_invalidate_on_animation(env)?;
        Ok(())
    }
    pub fn hide_overlay(&mut self, env: &mut Env) {
        if self.overlay_bounds.take().is_some()
            && let Some(overlay) = &self.overlay
        {
            let _ = overlay.invalidate(env);
            clear(env);
        }
    }
    pub fn invalidate(&self, env: &mut Env) -> Result<()> {
        self.view.post_invalidate_on_animation(env)?;
        Ok(())
    }
    pub fn schedule(&mut self, env: &mut Env, delay: u32) -> Result<()> {
        if delay == 0 {
            return self.invalidate(env);
        }
        // Input and image completions can interrupt an idle frame. Android
        // keeps delayed invalidations queued, so let the earliest one wake us.
        let time = now(env)?;
        let due = time + i64::from(delay);
        if self.wake_at > time && self.wake_at <= due {
            return Ok(());
        }
        self.view.post_invalidate_delayed(env, i64::from(delay))?;
        self.wake_at = due;
        Ok(())
    }
    pub fn entering(&mut self) {
        self.entering = true;
        self.wake_at = 0;
    }
    pub fn entered(&mut self, env: &mut Env) -> Result<()> {
        if self.entering {
            self.entering = false;
            if !self.accessibility_enabled(env) {
                return Ok(());
            }
            // Window changes can leave the decor root cached at the scaled
            // launch size even though the virtual descendants are up to date.
            let root = call!(env, &*self.view, "getRootView", "()Landroid/view/View;")?.l()?;
            let event = new!(
                env,
                "android/view/accessibility/AccessibilityEvent",
                "(I)V",
                Int(WINDOW_CONTENT_CHANGED)
            )?;
            call!(env, &event, "setContentChangeTypes", "(I)V", Int(1))?;
            call!(
                env,
                &root,
                "sendAccessibilityEventUnchecked",
                "(Landroid/view/accessibility/AccessibilityEvent;)V",
                obj(&event)
            )?;
            self.event(env, HOST, WINDOW_CONTENT_CHANGED)?;
        }
        Ok(())
    }
    pub fn update(&mut self, env: &mut Env, mut tree: Tree, scale: f32) -> Result<()> {
        tree.assign(&self.tree, &mut self.next);
        if self.tree == tree && self.scale == scale {
            return Ok(());
        }
        let selected = tree.active();
        let announce =
            selected.map(|n| (n.id, &n.label)) != self.tree.active().map(|n| (n.id, &n.label));
        if self.focused != HOST && tree.find(self.focused).is_none() {
            self.event(env, self.focused, ACCESSIBILITY_FOCUS_CLEARED)?;
            self.focused = HOST;
        }
        if tree.find(self.hovered).is_none() {
            self.hovered = HOST;
        }
        self.tree = tree;
        self.scale = scale;
        self.event(env, HOST, WINDOW_CONTENT_CHANGED)?;
        if announce && let Some(n) = self.tree.active() {
            self.event(env, n.id, VIEW_SELECTED)?;
        }
        Ok(())
    }
    fn event(&self, env: &mut Env, id: i32, kind: i32) -> Result<()> {
        if !self.accessibility_enabled(env) {
            return Ok(());
        }
        let n = self.tree.find(id);
        if id != HOST && n.is_none() {
            return Ok(());
        }
        let view = &*self.view;
        let parent = call!(env, view, "getParent", "()Landroid/view/ViewParent;")?.l()?;
        if parent.is_null() {
            return Ok(());
        }
        let event = new!(
            env,
            "android/view/accessibility/AccessibilityEvent",
            "(I)V",
            Int(kind)
        )?;
        let pkg = env.new_string(&self.package)?;
        let class = env.new_string(n.map_or("android.view.View", |n| n.kind.class()))?;
        let label = env.new_string(n.map_or("", |n| n.label.as_str()))?;
        if kind == 0x800 {
            call!(env, &event, "setContentChangeTypes", "(I)V", Int(1))?;
        }
        call!(
            env,
            &event,
            "setSource",
            "(Landroid/view/View;I)V",
            obj(view),
            Int(id)
        )?;
        call!(
            env,
            &event,
            "setPackageName",
            "(Ljava/lang/CharSequence;)V",
            obj(&pkg)
        )?;
        call!(
            env,
            &event,
            "setClassName",
            "(Ljava/lang/CharSequence;)V",
            obj(&class)
        )?;
        call!(
            env,
            &event,
            "setContentDescription",
            "(Ljava/lang/CharSequence;)V",
            obj(&label)
        )?;
        call!(
            env,
            &event,
            "setEnabled",
            "(Z)V",
            Bool(n.is_none_or(|v| v.enabled))
        )?;
        call!(
            env,
            &parent,
            "requestSendAccessibilityEvent",
            "(Landroid/view/View;Landroid/view/accessibility/AccessibilityEvent;)Z",
            obj(view),
            obj(&event)
        )?;
        Ok(())
    }
    fn children(&self, env: &mut Env, info: &JObject, parent: Option<usize>) -> Result<()> {
        for child in self.tree.nodes.iter().filter(|n| n.parent == parent) {
            call!(
                env,
                info,
                "addChild",
                "(Landroid/view/View;I)V",
                obj(&*self.view),
                Int(child.id)
            )?;
        }
        Ok(())
    }
    fn place(&self, env: &mut Env, info: &JObject, n: &Node) -> Result<()> {
        let view = &*self.view;
        let px = n.rect.scale(self.scale);
        let relative = if let Some(parent) = n.parent.and_then(|i| self.tree.nodes.get(i)) {
            call!(
                env,
                info,
                "setParent",
                "(Landroid/view/View;I)V",
                obj(view),
                Int(parent.id)
            )?;
            px.offset(-parent.rect.l * self.scale, -parent.rect.t * self.scale)
        } else {
            call!(env, info, "setParent", "(Landroid/view/View;)V", obj(view))?;
            px
        };
        let rect = bounds(env, relative)?;
        call!(
            env,
            info,
            "setBoundsInParent",
            "(Landroid/graphics/Rect;)V",
            obj(&rect)
        )?;
        let origin = env.new_int_array(2)?;
        let mut xy = [0; 2];
        call!(env, view, "getLocationOnScreen", "([I)V", obj(&origin))?;
        origin.get_region(env, 0, &mut xy)?;
        let rect = bounds(env, px.offset(xy[0] as f32, xy[1] as f32))?;
        call!(
            env,
            info,
            "setBoundsInScreen",
            "(Landroid/graphics/Rect;)V",
            obj(&rect)
        )?;
        if self.sdk >= 34 {
            call!(env, view, "getLocationInWindow", "([I)V", obj(&origin))?;
            origin.get_region(env, 0, &mut xy)?;
            let rect = bounds(env, px.offset(xy[0] as f32, xy[1] as f32))?;
            call!(
                env,
                info,
                "setBoundsInWindow",
                "(Landroid/graphics/Rect;)V",
                obj(&rect)
            )?;
        }
        Ok(())
    }
    pub fn info<'a>(&self, env: &mut Env<'a>, id: i32) -> Result<JObject<'a>> {
        let view = &*self.view;
        if self.entering || !call!(env, view, "isShown", "()Z")?.z()? {
            return Ok(JObject::null());
        }
        if id == HOST {
            self.root_info(env)
        } else {
            self.node_info(env, id)
        }
    }
    fn root_info<'a>(&self, env: &mut Env<'a>) -> Result<JObject<'a>> {
        let view = &*self.view;
        let root = new!(
            env,
            "android/view/accessibility/AccessibilityNodeInfo",
            "(Landroid/view/View;)V",
            obj(view)
        )?;
        call!(
            env,
            view,
            "onInitializeAccessibilityNodeInfo",
            "(Landroid/view/accessibility/AccessibilityNodeInfo;)V",
            obj(&root)
        )?;
        self.children(env, &root, None)?;
        scroll(env, &root, self.tree.pages)?;
        if let Some((rows, cols)) = self.tree.collection {
            let collection = new!(
                env,
                "android/view/accessibility/AccessibilityNodeInfo$CollectionInfo",
                "(IIZI)V",
                Int(rows as i32),
                Int(cols as i32),
                Bool(false),
                Int(1)
            )?;
            call!(
                env,
                &root,
                "setCollectionInfo",
                "(Landroid/view/accessibility/AccessibilityNodeInfo$CollectionInfo;)V",
                obj(&collection)
            )?;
        }
        Ok(root)
    }
    fn node_info<'a>(&self, env: &mut Env<'a>, id: i32) -> Result<JObject<'a>> {
        let view = &*self.view;
        let Some((index, n)) = self.tree.nodes.iter().enumerate().find(|(_, n)| n.id == id) else {
            return Ok(JObject::null());
        };
        let info = new!(
            env,
            "android/view/accessibility/AccessibilityNodeInfo",
            "(Landroid/view/View;I)V",
            obj(view),
            Int(id)
        )?;
        let class = env.new_string(n.kind.class())?;
        let pkg = env.new_string(&self.package)?;
        let label = env.new_string(&n.label)?;
        call!(
            env,
            &info,
            "setClassName",
            "(Ljava/lang/CharSequence;)V",
            obj(&class)
        )?;
        call!(
            env,
            &info,
            "setPackageName",
            "(Ljava/lang/CharSequence;)V",
            obj(&pkg)
        )?;
        call!(
            env,
            &info,
            "setContentDescription",
            "(Ljava/lang/CharSequence;)V",
            obj(&label)
        )?;
        macro_rules! flag {
            ($name:literal,$on:expr) => {
                call!(env, &info, $name, "(Z)V", Bool($on))?
            };
        }
        flag!("setEnabled", n.enabled);
        flag!("setVisibleToUser", true);
        flag!("setScreenReaderFocusable", true);
        flag!("setImportantForAccessibility", true);
        flag!("setCheckable", n.checked().is_some());
        flag!("setChecked", n.checked().unwrap_or(false));
        flag!("setSelected", n.selected);
        flag!("setFocusable", n.enabled && n.hit != Hit::None);
        flag!("setFocused", n.selected);
        flag!("setAccessibilityFocused", self.focused == id);
        simple(env, &info, if self.focused == id { LOSE } else { GAIN })?;
        Self::collection_item(env, &info, n)?;
        Self::range(env, &info, n)?;
        self.place(env, &info, n)?;
        self.children(env, &info, Some(index))?;
        scroll(env, &info, n.scroll_actions())?;
        Self::actions(env, &info, n)?;
        Ok(info)
    }
    fn collection_item(env: &mut Env, info: &JObject, n: &Node) -> Result<()> {
        if let Some((row, col)) = n.cell {
            let cell = new!(
                env,
                "android/view/accessibility/AccessibilityNodeInfo$CollectionItemInfo",
                "(IIIIZZ)V",
                Int(row as i32),
                Int(1),
                Int(col as i32),
                Int(1),
                Bool(false),
                Bool(n.selected)
            )?;
            call!(
                env,
                info,
                "setCollectionItemInfo",
                "(Landroid/view/accessibility/AccessibilityNodeInfo$CollectionItemInfo;)V",
                obj(&cell)
            )?;
        }
        Ok(())
    }
    fn range(env: &mut Env, info: &JObject, n: &Node) -> Result<()> {
        if let Some(value) = n.slider() {
            let range = new!(
                env,
                "android/view/accessibility/AccessibilityNodeInfo$RangeInfo",
                "(IFFF)V",
                Int(0),
                Float(value.minimum() as f32),
                Float(100.),
                Float(value.percent() as f32)
            )?;
            call!(
                env,
                info,
                "setRangeInfo",
                "(Landroid/view/accessibility/AccessibilityNodeInfo$RangeInfo;)V",
                obj(&range)
            )?;
            action(env, info, SET_PROGRESS, "Set progress")?;
        }
        Ok(())
    }
    fn actions(env: &mut Env, info: &JObject, n: &Node) -> Result<()> {
        if n.enabled {
            if n.clickable() {
                call!(env, info, "setClickable", "(Z)V", Bool(true))?;
                simple(env, info, CLICK)?;
            }
            if let Some(label) = n.hold {
                call!(env, info, "setLongClickable", "(Z)V", Bool(true))?;
                action(env, info, LONG_CLICK, label)?;
            }
            if n.preview {
                simple(env, info, SELECT)?;
                action(env, info, PREVIEW, "Preview")?;
            }
            for (i, label) in n.extra.iter().enumerate() {
                action(env, info, EXTRA + i as i32, label)?;
            }
        }
        Ok(())
    }
    pub fn focus(&self, which: i32) -> i32 {
        if which == 1 {
            self.tree.active().map_or(HOST, |n| n.id)
        } else {
            self.focused
        }
    }
    pub fn hover(&mut self, env: &mut Env, event: &JObject) -> Result<bool> {
        let Some(manager) = &self.accessibility else {
            return Ok(false);
        };
        if !manager.is_touch_exploration_enabled(env)? {
            return Ok(false);
        }
        let action = call!(env, event, "getActionMasked", "()I")?.i()?;
        let x = call!(env, event, "getX", "()F")?.f()? / self.scale;
        let y = call!(env, event, "getY", "()F")?.f()? / self.scale;
        let next = if action == ACTION_HOVER_EXIT {
            HOST
        } else {
            self.tree
                .nodes
                .iter()
                .rev()
                .find(|n| n.rect.contains(x, y))
                .map_or(HOST, |n| n.id)
        };
        if self.hovered != next {
            if next != HOST {
                self.event(env, next, HOVER_ENTER)?;
            }
            if self.hovered != HOST {
                self.event(env, self.hovered, HOVER_EXIT)?;
            }
            self.hovered = next;
        }
        Ok(next != HOST || action == ACTION_HOVER_EXIT)
    }
    /// A None hit represents a focus change handled here.
    pub fn perform(
        &mut self,
        env: &mut Env,
        id: i32,
        code: i32,
        args: &JObject,
    ) -> Result<Option<(Hit, Gesture)>> {
        let n = self.tree.find(id);
        if id != HOST && n.is_none() {
            return Ok(None);
        }
        if matches!(code, GAIN | LOSE) && id != HOST {
            if (code == GAIN) == (self.focused == id) {
                return Ok(None);
            }
            if self.focused != HOST {
                self.event(env, self.focused, ACCESSIBILITY_FOCUS_CLEARED)?;
            }
            self.focused = if code == GAIN { id } else { HOST };
            if self.focused != HOST {
                self.event(env, self.focused, ACCESSIBILITY_FOCUSED)?;
            }
            return Ok(Some((Hit::None, Gesture::Tap)));
        }
        if matches!(code, FORWARD | BACK) {
            let flags = if id == HOST {
                self.tree.pages
            } else {
                n.and_then(|n| n.scroll_actions())
            };
            if !flags.is_some_and(|(back, next)| if code == BACK { back } else { next }) {
                return Ok(None);
            }
            let d = if code == BACK { -1 } else { 1 };
            if id == HOST {
                return Ok(Some((Hit::Page(d), Gesture::Tap)));
            }
            if let Some(n) = n {
                return Ok(Some((
                    n.hit,
                    if n.slider().is_some() {
                        Gesture::Adjust(d)
                    } else {
                        Gesture::Page(d)
                    },
                )));
            }
        }
        let Some(n) = n.filter(|n| n.enabled) else {
            return Ok(None);
        };
        let gesture = match code {
            CLICK if n.clickable() => Gesture::Tap,
            LONG_CLICK if n.hold.is_some() => Gesture::Hold,
            SELECT | PREVIEW if n.preview => Gesture::Preview,
            SET_PROGRESS if n.slider().is_some() && !args.is_null() => {
                let key =
                    env.new_string("android.view.accessibility.action.ARGUMENT_PROGRESS_VALUE")?;
                let value =
                    call!(env, args, "getFloat", "(Ljava/lang/String;)F", obj(&key))?.f()?;
                if !value.is_finite() {
                    return Ok(None);
                }
                Gesture::Set(value.round() as i32)
            }
            a if a >= EXTRA && ((a - EXTRA) as usize) < n.extra.len() => {
                Gesture::Extra((a - EXTRA) as usize)
            }
            _ => return Ok(None),
        };
        Ok(Some((n.hit, gesture)))
    }
}
