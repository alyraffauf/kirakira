mod access;
use super::*;
use crate::ui::Metrics;
use access::Surface;
use jni::{
    JValue::{Bool, Int},
    objects::{Global, JObjectArray, Reference},
};
use std::sync::Arc;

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
}
impl Display {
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
        let surface = Surface::new(env, activity, host, 0)?;
        let (mut metrics, _) = metrics(env, activity)?;
        metrics.external = id != 0;
        surface.mount(env, activity)?;
        immersive(env, activity)?;
        Ok(Self {
            id,
            surface,
            metrics,
            focus: None,
            peer: None,
        })
    }
    pub fn secondary(env: &mut Env, activity: &JObject, host: i32) -> Result<Option<Self>> {
        let Some((display, id)) = choose(env, activity)? else {
            return Ok(None);
        };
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
            obj(&display),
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
        let surface = Surface::new(env, &ctx, host, 1)?;
        surface.mount(env, &dialog)?;
        call!(env, &dialog, "show", "()V")?;
        immersive(env, &dialog)?;
        Ok(Some(Self {
            id,
            metrics,
            surface,
            focus: None,
            peer: Some(env.new_global_ref(dialog)?),
        }))
    }
    pub fn close(&self, env: &mut Env) {
        if let Some(other) = &self.peer {
            let _ = call!(env, &**other, "dismiss", "()V");
            clear(env);
        }
    }
}
