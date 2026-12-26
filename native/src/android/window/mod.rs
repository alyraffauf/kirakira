mod access;
use super::*;
use crate::android::graphics::{Paint, RenderNode};
use crate::device::Hardware;
use crate::launcher::interaction::DockButton;
use crate::ui::{Density, Hit, Image, Layout, Metrics, Node, ScreenId};
use access::Surface;
use jni::{
    JValue::{Bool, Int},
    objects::{Global, JObjectArray, Reference},
};
use std::{collections::HashSet, path::PathBuf, sync::Arc};

#[derive(PartialEq, Eq)]
pub struct ContentKey {
    pub width: i32,
    pub height: i32,
    pub upper: bool,
    pub screen: ScreenId,
    pub theme: &'static str,
    pub wallpaper: Option<PathBuf>,
    pub b_version: u64,
    pub b_cursor: usize,
    pub b_tab: crate::library::browser::Tab,
    pub b_tray: Option<usize>,
    pub b_moving: bool,
    pub density: Density,
    pub dual: bool,
    pub swapped: bool,
    pub button_style: (usize, bool),
    pub focus_tool: Option<usize>,
    pub focus_dock: Option<DockButton>,
    pub focus_status: Option<usize>,
    pub focus_pressed: Hit,
    pub has_jump: bool,
    pub hw: Hardware,
    pub running_title: String,
    pub suspended: HashSet<String>,
    pub progress: String,
    pub reading: bool,
    pub image_epoch: u64,
}

#[derive(PartialEq, Eq)]
pub struct SideHeroKey {
    pub width: i32,
    pub height: i32,
    pub theme: &'static str,
    pub item_key: String,
    pub hide_logo: bool,
    pub b_version: u64,
}

#[derive(PartialEq, Eq)]
pub struct GridPageKey {
    pub width: i32,
    pub height: i32,
    pub theme: &'static str,
    pub wallpaper: Option<PathBuf>,
    pub b_version: u64,
    pub page_index: usize,
    pub b_tab: crate::library::browser::Tab,
    pub b_tray: Option<usize>,
    pub density: Density,
    pub dual: bool,
    pub swapped: bool,
    pub button_style: (usize, bool),
    pub focus_tool: Option<usize>,
    pub focus_dock: Option<DockButton>,
    pub focus_status: Option<usize>,
    pub focus_pressed: Hit,
    pub has_x_cue: bool,
    pub has_y_cue: bool,
    pub grid_focus: bool,
    pub add_target_key: Option<String>,
    pub hw: Hardware,
    pub suspended: HashSet<String>,
    pub row_tops_bits: [u32; 4],
}

#[derive(PartialEq, Eq)]
pub struct CaptionKey {
    pub width: i32,
    pub height: i32,
    pub theme: &'static str,
    pub b_version: u64,
    pub b_cursor: usize,
    pub b_tab: crate::library::browser::Tab,
    pub b_tray: Option<usize>,
    pub density: Density,
    pub focus_tool: Option<usize>,
    pub focus_dock: Option<DockButton>,
    pub focus_status: Option<usize>,
    pub grid_focus: bool,
}

fn make_node(env: &mut Env, name: &str) -> Result<Global<RenderNode<'static>>> {
    let label = env.new_string(name)?;
    let node = RenderNode::new(env, &label)?;
    env.delete_local_ref(label);
    env.new_global_ref(node)
}

pub fn set_compositing_layer(
    env: &mut Env,
    node: &RenderNode,
    enabled: bool,
    paint: Option<&Paint>,
) {
    maybe(env, |env| match (enabled, paint) {
        (true, Some(p)) => node.set_use_compositing_layer(env, true, p),
        (true, None) => node.set_use_compositing_layer(env, true, Paint::null()),
        (false, _) => node.set_use_compositing_layer(env, false, Paint::null()),
    });
}

fn discard_node(env: &mut Env, node: &RenderNode) {
    maybe(env, |env| {
        node.set_use_compositing_layer(env, false, Paint::null())
    });
    maybe(env, |env| node.discard_display_list(env));
}

pub struct CachedLayer<K> {
    pub node: Global<RenderNode<'static>>,
    pub key: Option<K>,
    pub images: Vec<Image>,
    pub nodes: Vec<Node>,
    pub pages: Option<(bool, bool)>,
    pub missed_image: bool,
    pub record_epoch: u64,
    pub pos: [i32; 4],
}
impl<K> CachedLayer<K> {
    pub fn new(env: &mut Env, name: &str) -> Result<Self> {
        Ok(Self {
            node: make_node(env, name)?,
            key: None,
            images: Vec::new(),
            nodes: Vec::new(),
            pages: None,
            missed_image: false,
            record_epoch: 0,
            pos: [0; 4],
        })
    }
    pub fn discard(&mut self, env: &mut Env) {
        discard_node(env, &self.node);
        self.key = None;
        self.images.clear();
        self.nodes.clear();
        self.pages = None;
        self.missed_image = false;
        self.pos = [0; 4];
    }
}

pub struct OverlayState {
    pub layout: Layout,
    pub active: usize,
    pub neighbor_top: f32,
    pub screen: ScreenId,
}

pub struct Layers {
    pub content: Global<RenderNode<'static>>,
    pub content_key: Option<ContentKey>,
    pub content_images: Vec<Image>,
    pub content_composited: bool,
    pub side_hero: CachedLayer<SideHeroKey>,
    pub grid_page: CachedLayer<GridPageKey>,
    pub grid_page_composited: bool,
    pub grid_tile_tops: Vec<f32>,
    pub grid_caption: CachedLayer<CaptionKey>,
    pub grid_tree_key: Option<ContentKey>,
    pub overlay: Option<OverlayState>,
    pub overlay_images: Vec<Image>,
}
impl Layers {
    pub fn new(env: &mut Env) -> Result<Self> {
        Ok(Self {
            content: make_node(env, "KiraKiraContent")?,
            content_key: None,
            content_images: Vec::new(),
            content_composited: false,
            side_hero: CachedLayer::new(env, "KiraKiraSideHero")?,
            grid_page: CachedLayer::new(env, "KiraKiraGridPage")?,
            grid_page_composited: false,
            grid_tile_tops: Vec::new(),
            grid_caption: CachedLayer::new(env, "KiraKiraCaption")?,
            grid_tree_key: None,
            overlay: None,
            overlay_images: Vec::new(),
        })
    }
    pub fn discard_content(&mut self, env: &mut Env) {
        discard_node(env, &self.content);
        self.content_key = None;
        self.content_images.clear();
        self.content_composited = false;
    }
    pub fn discard_grid(&mut self, env: &mut Env) {
        self.side_hero.discard(env);
        self.grid_page.discard(env);
        self.grid_page_composited = false;
        self.grid_tile_tops.clear();
        self.grid_caption.discard(env);
        self.grid_tree_key = None;
        self.overlay = None;
        self.overlay_images.clear();
    }
    pub fn discard_all(&mut self, env: &mut Env) {
        self.discard_content(env);
        self.discard_grid(env);
    }
}

pub type Context = Arc<Global<JObject<'static>>>;
pub fn window<'a>(env: &mut Env<'a>, host: &JObject) -> Result<JObject<'a>> {
    call!(env, host, "getWindow", "()Landroid/view/Window;")?.l()
}
pub fn immersive(env: &mut Env, host: &JObject) -> Result<()> {
    let w = window(env, host)?;
    if w.is_null() {
        return Ok(());
    }
    if constant!(env, "android/os/Build$VERSION", "SDK_INT", "I")?.i()? < 35 {
        call!(env, &w, "setDecorFitsSystemWindows", "(Z)V", Bool(false))?;
    }
    let decor = call!(env, &w, "getDecorView", "()Landroid/view/View;")?.l()?;
    let insets = call!(
        env,
        &decor,
        "getWindowInsetsController",
        "()Landroid/view/WindowInsetsController;"
    )?
    .l()?;
    if !insets.is_null() {
        call!(env, &insets, "setSystemBarsBehavior", "(I)V", Int(2))?;
        let bars = static_call!(env, "android/view/WindowInsets$Type", "systemBars", "()I")?.i()?;
        call!(env, &insets, "hide", "(I)V", Int(bars))?;
    }
    Ok(())
}
pub fn clear_window_background(env: &mut Env, host: &JObject) {
    maybe(env, |env| {
        let w = window(env, host)?;
        if !w.is_null() {
            call!(
                env,
                &w,
                "setBackgroundDrawable",
                "(Landroid/graphics/drawable/Drawable;)V",
                obj(&JObject::null())
            )?;
        }
        Ok(())
    });
}
pub fn finish(env: &mut Env, activity: &JObject) -> Result<()> {
    call!(env, activity, "finish", "()V")?;
    Ok(())
}
pub fn display_id(env: &mut Env, ctx: &JObject) -> Result<i32> {
    let display = call!(env, ctx, "getDisplay", "()Landroid/view/Display;")?.l()?;
    if display.is_null() {
        return Ok(0);
    }
    call!(env, &display, "getDisplayId", "()I")?.i()
}
pub fn secondary_host(env: &mut Env, activity: &JObject) -> Result<()> {
    let w = window(env, activity)?;
    // This is a backdrop for recents. The presentation or the game owns input.
    const NOT_FOCUSABLE: i32 = 8;
    const NOT_TOUCHABLE: i32 = 16;
    call!(
        env,
        &w,
        "addFlags",
        "(I)V",
        Int(NOT_FOCUSABLE | NOT_TOUCHABLE)
    )?;
    immersive(env, activity)
}
pub fn metrics(env: &mut Env, ctx: &JObject) -> Result<(Metrics, bool)> {
    let resources = call!(
        env,
        ctx,
        "getResources",
        "()Landroid/content/res/Resources;"
    )?
    .l()?;
    let dm = call!(
        env,
        &resources,
        "getDisplayMetrics",
        "()Landroid/util/DisplayMetrics;"
    )?
    .l()?;
    let config = call!(
        env,
        &resources,
        "getConfiguration",
        "()Landroid/content/res/Configuration;"
    )?
    .l()?;
    let mode = field!(env, &config, "uiMode", "I")?.i()?;
    let info = Metrics {
        width: field!(env, &dm, "widthPixels", "I")?.i()?,
        height: field!(env, &dm, "heightPixels", "I")?.i()?,
        dpi: field!(env, &dm, "densityDpi", "I")?.i()?,
        xdpi: field!(env, &dm, "xdpi", "F")?.f()?,
        ydpi: field!(env, &dm, "ydpi", "F")?.f()?,
        television: matches!(mode & 15, 2 | 4),
        external: false,
    };
    Ok((info, mode & 0x30 == 0x20))
}
pub fn choose<'a>(env: &mut Env<'a>, ctx: &JObject) -> Result<Option<(JObject<'a>, i32)>> {
    let service = service(env, ctx, "display")?;
    let category = env.new_string("android.hardware.display.category.PRESENTATION")?;
    let displays = call!(
        env,
        &service,
        "getDisplays",
        "(Ljava/lang/String;)[Landroid/view/Display;",
        obj(&category)
    )?
    .l()?;
    let displays = env.cast_local::<JObjectArray>(displays)?;
    let primary = display_id(env, ctx)?;
    let mut best = None;
    let mut area = i64::MAX;
    for i in 0..displays.len(env)? {
        let d = displays.get_element(env, i)?;
        let id = call!(env, &d, "getDisplayId", "()I")?.i()?;
        if id == primary || !call!(env, &d, "isValid", "()Z")?.z()? {
            continue;
        }
        let mode = call!(env, &d, "getMode", "()Landroid/view/Display$Mode;")?.l()?;
        let w = call!(env, &mode, "getPhysicalWidth", "()I")?.i()?;
        let h = call!(env, &mode, "getPhysicalHeight", "()I")?.i()?;
        let pixels = w as i64 * h as i64;
        if pixels > 0 && pixels < area {
            area = pixels;
            best = Some((d, id));
        }
    }
    Ok(best)
}
pub fn monitor(env: &mut Env, ctx: &JObject, host: i32) -> Result<Global<JObject<'static>>> {
    let manager = service(env, ctx, "display")?;
    let listener = new!(env, "town/aly/kirakira/Displays", "(I)V", Int(host))?;
    call!(
        env,
        &manager,
        "registerDisplayListener",
        "(Landroid/hardware/display/DisplayManager$DisplayListener;Landroid/os/Handler;)V",
        obj(&listener),
        obj(&JObject::null())
    )?;
    env.new_global_ref(listener)
}
pub fn unmonitor(env: &mut Env, ctx: &JObject, listener: &JObject) -> Result<()> {
    let manager = service(env, ctx, "display")?;
    call!(
        env,
        &manager,
        "unregisterDisplayListener",
        "(Landroid/hardware/display/DisplayManager$DisplayListener;)V",
        obj(listener)
    )?;
    Ok(())
}

pub struct Display {
    pub(crate) focus: Option<crate::ui::FocusSlide>,
    pub surface: Surface,
    pub metrics: Metrics,
    pub id: i32,
    pub peer: Option<Global<JObject<'static>>>,
    pub layers: Option<Layers>,
}
impl Display {
    pub fn discard_layers(&mut self, env: &mut Env) {
        self.surface.hide_overlay(env);
        if let Some(layers) = &mut self.layers {
            layers.discard_all(env);
        }
    }
    pub fn refresh_metrics(&mut self, env: &mut Env) -> Result<bool> {
        let mut next = self.surface.metrics(env)?;
        next.external = self.metrics.external;
        if self.metrics == next {
            return Ok(false);
        }
        self.metrics = next;
        Ok(true)
    }
    pub fn primary(env: &mut Env, activity: &JObject, host: i32) -> Result<Self> {
        let id = display_id(env, activity)?;
        let mut surface = Surface::new(env, activity, host, 0)?;
        let (mut metrics, _) = metrics(env, activity)?;
        metrics.external = id != 0;
        surface.mount(env, activity)?;
        clear_window_background(env, activity);
        immersive(env, activity)?;
        Ok(Self {
            id,
            surface,
            metrics,
            focus: None,
            peer: None,
            layers: None,
        })
    }
    pub fn secondary_on(
        env: &mut Env,
        activity: &JObject,
        host: i32,
        display: &JObject,
        id: i32,
    ) -> Result<Self> {
        let theme = constant!(
            env,
            "android/R$style",
            "Theme_Material_NoActionBar_Fullscreen",
            "I"
        )?
        .i()?;
        let dialog = new!(
            env,
            "town/aly/kirakira/Screen",
            "(Landroid/content/Context;Landroid/view/Display;II)V",
            obj(activity),
            obj(display),
            Int(theme),
            Int(host)
        )?;
        call!(env, &dialog, "setCancelable", "(Z)V", Bool(false))?;
        let w = window(env, &dialog)?;
        let title = env.new_string("town.aly.kirakira/Touch")?;
        call!(
            env,
            &w,
            "setTitle",
            "(Ljava/lang/CharSequence;)V",
            obj(&title)
        )?;
        call!(env, &w, "addFlags", "(I)V", Int(0x01000000))?;
        let ctx = call!(env, &dialog, "getContext", "()Landroid/content/Context;")?.l()?;
        let (metrics, _) = metrics(env, &ctx)?;
        let mut surface = Surface::new(env, &ctx, host, 1)?;
        surface.mount(env, &dialog)?;
        clear_window_background(env, &dialog);
        call!(env, &dialog, "show", "()V")?;
        immersive(env, &dialog)?;
        Ok(Self {
            id,
            metrics,
            surface,
            focus: None,
            peer: Some(env.new_global_ref(dialog)?),
            layers: None,
        })
    }
    pub fn close(&mut self, env: &mut Env) {
        self.discard_layers(env);
        if let Some(other) = &self.peer {
            maybe(env, |env| call!(env, &**other, "dismiss", "()V").map(drop));
        }
    }
}
