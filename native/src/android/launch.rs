use super::*;
use crate::library::entry::Component;
use crate::players::intent::{Extra, Intent, MAIN, NEW_TASK, NO_ANIMATION};
use jni::{
    JValue::{Bool, Float, Int, Long},
    objects::{JObjectArray, Reference},
};

pub fn activity(package: &str, class: &str) -> Intent {
    Intent {
        component: Some(Component {
            package: package.into(),
            class: format!("town.aly.kirakira.{class}"),
        }),
        flags: NEW_TASK | NO_ANIMATION,
        ..Intent::action(MAIN)
    }
}

pub fn home(package: &str) -> Intent {
    let mut intent = activity(package, "Home");
    intent
        .categories
        .push("android.intent.category.HOME".into());
    intent
}

pub fn strings<'a>(env: &mut Env<'a>, items: &[String]) -> Result<JObjectArray<'a, JString<'a>>> {
    let array = env.new_object_type_array::<JString>(items.len(), JString::null())?;
    for (i, s) in items.iter().enumerate() {
        let value = env.new_string(s)?;
        array.set_element(env, i, &value)?;
        env.delete_local_ref(value);
    }
    Ok(array)
}
pub fn uri<'a>(env: &mut Env<'a>, s: &str) -> Result<JObject<'a>> {
    let url = env.new_string(s)?;
    static_call!(
        env,
        "android/net/Uri",
        "parse",
        "(Ljava/lang/String;)Landroid/net/Uri;",
        obj(&url)
    )?
    .l()
}
pub fn intent<'a>(env: &mut Env<'a>, ctx: &JObject, spec: &Intent) -> Result<JObject<'a>> {
    if spec.action.is_empty() && !spec.package.is_empty() {
        let pkg = env.new_string(&spec.package)?;
        let pm = package_manager(env, ctx)?;
        return call!(
            env,
            &pm,
            "getLaunchIntentForPackage",
            "(Ljava/lang/String;)Landroid/content/Intent;",
            obj(&pkg)
        )?
        .l();
    }
    let action = env.new_string(&spec.action)?;
    let intent = new!(
        env,
        "android/content/Intent",
        "(Ljava/lang/String;)V",
        obj(&action)
    )?;
    call!(
        env,
        &intent,
        "addFlags",
        "(I)Landroid/content/Intent;",
        Int(spec.flags)
    )?;
    set_target(env, &intent, spec)?;
    set_data(env, &intent, spec)?;
    set_clips(env, &intent, spec)?;
    set_extras(env, &intent, spec)?;
    Ok(intent)
}
fn set_target(env: &mut Env, intent: &JObject, spec: &Intent) -> Result<()> {
    if let Some(c) = &spec.component {
        let target = component(env, c)?;
        call!(
            env,
            intent,
            "setComponent",
            "(Landroid/content/ComponentName;)Landroid/content/Intent;",
            obj(&target)
        )?;
    } else if !spec.package.is_empty() {
        let pkg = env.new_string(&spec.package)?;
        call!(
            env,
            intent,
            "setPackage",
            "(Ljava/lang/String;)Landroid/content/Intent;",
            obj(&pkg)
        )?;
    }
    for category in &spec.categories {
        env.with_local_frame(4, |env| -> Result<()> {
            let category = env.new_string(category)?;
            call!(
                env,
                intent,
                "addCategory",
                "(Ljava/lang/String;)Landroid/content/Intent;",
                obj(&category)
            )?;
            Ok(())
        })?;
    }
    Ok(())
}
fn set_data(env: &mut Env, intent: &JObject, spec: &Intent) -> Result<()> {
    if !spec.data.is_empty() || !spec.mime.is_empty() {
        let data = if spec.data.is_empty() {
            JObject::null()
        } else {
            uri(env, &spec.data)?
        };
        let mime = if spec.mime.is_empty() {
            JString::null()
        } else {
            env.new_string(&spec.mime)?
        };
        call!(
            env,
            intent,
            "setDataAndType",
            "(Landroid/net/Uri;Ljava/lang/String;)Landroid/content/Intent;",
            obj(&data),
            obj(&mime)
        )?;
    }
    Ok(())
}
fn set_clips(env: &mut Env, intent: &JObject, spec: &Intent) -> Result<()> {
    for (i, path) in spec.clips.iter().enumerate() {
        env.with_local_frame(8, |env| -> Result<()> {
            let src = uri(env, path)?;
            if i == 0 {
                let label = env.new_string("rom")?;
                let clip = static_call!(
                    env,
                    "android/content/ClipData",
                    "newRawUri",
                    "(Ljava/lang/CharSequence;Landroid/net/Uri;)Landroid/content/ClipData;",
                    obj(&label),
                    obj(&src)
                )?
                .l()?;
                call!(
                    env,
                    intent,
                    "setClipData",
                    "(Landroid/content/ClipData;)V",
                    obj(&clip)
                )?;
            } else {
                let clip =
                    call!(env, intent, "getClipData", "()Landroid/content/ClipData;")?.l()?;
                let item = new!(
                    env,
                    "android/content/ClipData$Item",
                    "(Landroid/net/Uri;)V",
                    obj(&src)
                )?;
                call!(
                    env,
                    &clip,
                    "addItem",
                    "(Landroid/content/ClipData$Item;)V",
                    obj(&item)
                )?;
            }
            Ok(())
        })?;
    }
    Ok(())
}
fn set_extras(env: &mut Env, intent: &JObject, spec: &Intent) -> Result<()> {
    for (name, value) in &spec.extras {
        env.with_local_frame(12, |env| -> Result<()> {
            let k = env.new_string(name)?;
            macro_rules! put {
                ($sig:literal,$v:expr) => {
                    call!(env, intent, "putExtra", $sig, obj(&k), $v)?
                };
            }
            match value {
                Extra::String(s) => {
                    let s = env.new_string(s)?;
                    put!(
                        "(Ljava/lang/String;Ljava/lang/String;)Landroid/content/Intent;",
                        obj(&s)
                    );
                }
                Extra::Int(n) => {
                    put!("(Ljava/lang/String;I)Landroid/content/Intent;", Int(*n));
                }
                Extra::Boolean(b) => {
                    put!("(Ljava/lang/String;Z)Landroid/content/Intent;", Bool(*b));
                }
                Extra::Float(v) => {
                    put!("(Ljava/lang/String;F)Landroid/content/Intent;", Float(*v));
                }
                Extra::Long(n) => {
                    put!("(Ljava/lang/String;J)Landroid/content/Intent;", Long(*n));
                }
                Extra::Strings(items) => {
                    let values = strings(env, items)?;
                    put!(
                        "(Ljava/lang/String;[Ljava/lang/String;)Landroid/content/Intent;",
                        obj(&values)
                    );
                }
            }
            Ok(())
        })?;
    }
    Ok(())
}

#[derive(Clone, Copy, Default)]
pub struct LaunchOptions {
    pub display: Option<i32>,
    pub request: Option<i32>,
    pub fade: bool,
}
impl LaunchOptions {
    pub fn on_display(id: i32) -> Self {
        Self {
            display: Some(id),
            ..Self::default()
        }
    }
}
fn launch_bundle<'a>(
    env: &mut Env<'a>,
    ctx: &JObject,
    spec: &Intent,
    options: LaunchOptions,
) -> Result<JObject<'a>> {
    let LaunchOptions { display, fade, .. } = options;
    let Some(id) = display else {
        return Ok(JObject::null());
    };
    let instant = spec.flags & NO_ANIMATION != 0;
    let activity_options = if instant || (id == 0 && fade) {
        let (enter, exit) = if instant {
            (0, 0)
        } else {
            (
                constant!(env, "android/R$anim", "fade_in", "I")?.i()?,
                constant!(env, "android/R$anim", "fade_out", "I")?.i()?,
            )
        };
        static_call!(
            env,
            "android/app/ActivityOptions",
            "makeCustomAnimation",
            "(Landroid/content/Context;II)Landroid/app/ActivityOptions;",
            obj(ctx),
            Int(enter),
            Int(exit)
        )?
        .l()?
    } else {
        static_call!(
            env,
            "android/app/ActivityOptions",
            "makeBasic",
            "()Landroid/app/ActivityOptions;"
        )?
        .l()?
    };
    call!(
        env,
        &activity_options,
        "setLaunchDisplayId",
        "(I)Landroid/app/ActivityOptions;",
        Int(id)
    )?;
    call!(env, &activity_options, "toBundle", "()Landroid/os/Bundle;")?.l()
}
pub fn start(env: &mut Env, ctx: &JObject, spec: &Intent, options: LaunchOptions) -> Result<bool> {
    let i = intent(env, ctx, spec)?;
    if i.is_null() {
        return Ok(false);
    }
    let bundle = launch_bundle(env, ctx, spec, options)?;
    if let Some(code) = options.request {
        call!(
            env,
            ctx,
            "startActivityForResult",
            "(Landroid/content/Intent;ILandroid/os/Bundle;)V",
            obj(&i),
            Int(code),
            obj(&bundle)
        )?;
    } else {
        call!(
            env,
            ctx,
            "startActivity",
            "(Landroid/content/Intent;Landroid/os/Bundle;)V",
            obj(&i),
            obj(&bundle)
        )?;
    }
    Ok(true)
}
pub fn toast(env: &mut Env, ctx: &JObject, s: &str) -> Result<()> {
    let message = env.new_string(s)?;
    let toast = static_call!(
        env,
        "android/widget/Toast",
        "makeText",
        "(Landroid/content/Context;Ljava/lang/CharSequence;I)Landroid/widget/Toast;",
        obj(ctx),
        obj(&message),
        Int(0)
    )?
    .l()?;
    call!(env, &toast, "show", "()V")?;
    Ok(())
}
