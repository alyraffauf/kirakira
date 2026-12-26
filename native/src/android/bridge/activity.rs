//! Activity callbacks must call the framework in lifecycle order. In
//! particular, save and stop our own work before Android tears down a view.
use super::*;

pub(super) fn create<'a>(env: &mut Env<'a>, this: JObject<'a>, saved: JObject) -> Result<()> {
    parent!(
        env,
        &this,
        "android/app/Activity",
        "onCreate",
        "(Landroid/os/Bundle;)V",
        obj(&saved)
    )?;
    let role = field!(env, &this, "role", "I")?.i()?;
    let id = runtime::create(env, &this, role, &saved)?;
    set_field!(env, &this, "host", "I", Int(id))
}

pub(super) fn start<'a>(env: &mut Env<'a>, this: JObject<'a>) -> Result<()> {
    parent!(env, &this, "android/app/Activity", "onStart", "()V")?;
    send(env, &this, Event::Start)
}
pub(super) fn resume<'a>(env: &mut Env<'a>, this: JObject<'a>) -> Result<()> {
    parent!(env, &this, "android/app/Activity", "onResume", "()V")?;
    send(env, &this, Event::Resume)
}
pub(super) fn entered<'a>(env: &mut Env<'a>, this: JObject<'a>) -> Result<()> {
    parent!(
        env,
        &this,
        "android/app/Activity",
        "onEnterAnimationComplete",
        "()V"
    )?;
    send(env, &this, Event::Entered)
}
fn send_before_parent<'a>(
    env: &mut Env<'a>,
    this: &JObject<'a>,
    event: Event<'_>,
    call_parent: impl FnOnce(&mut Env<'a>, &JObject<'a>) -> Result<()>,
) -> Result<()> {
    let send_result = send(env, this, event);
    let thrown = take_exception(env);
    if let Err(parent_err) = call_parent(env, this) {
        if let Err(send_err) = send_result {
            preserving_exception(env, |env| {
                report(env, &format!("Activity lifecycle before super: {send_err}"));
            });
        }
        return Err(parent_err);
    }
    if let Some(exc) = thrown {
        return env.throw(exc);
    }
    send_result
}
pub(super) fn pause<'a>(env: &mut Env<'a>, this: JObject<'a>) -> Result<()> {
    send_before_parent(env, &this, Event::Pause, |env, this| {
        parent!(env, this, "android/app/Activity", "onPause", "()V").map(drop)
    })
}
pub(super) fn stop<'a>(env: &mut Env<'a>, this: JObject<'a>) -> Result<()> {
    send_before_parent(env, &this, Event::Stop, |env, this| {
        parent!(env, this, "android/app/Activity", "onStop", "()V").map(drop)
    })
}
pub(super) fn destroy<'a>(env: &mut Env<'a>, this: JObject<'a>) -> Result<()> {
    send_before_parent(env, &this, Event::Destroy, |env, this| {
        parent!(env, this, "android/app/Activity", "onDestroy", "()V").map(drop)
    })
}
pub(super) fn focus<'a>(env: &mut Env<'a>, this: JObject<'a>, active: bool) -> Result<()> {
    parent!(
        env,
        &this,
        "android/app/Activity",
        "onWindowFocusChanged",
        "(Z)V",
        Bool(active)
    )?;
    send(env, &this, Event::WindowFocus(active))
}
pub(super) fn configuration<'a>(env: &mut Env<'a>, this: JObject<'a>, data: JObject) -> Result<()> {
    parent!(
        env,
        &this,
        "android/app/Activity",
        "onConfigurationChanged",
        "(Landroid/content/res/Configuration;)V",
        obj(&data)
    )?;
    send(env, &this, Event::Configuration)
}
pub(super) fn intent<'a>(env: &mut Env<'a>, this: JObject<'a>, intent: JObject) -> Result<()> {
    parent!(
        env,
        &this,
        "android/app/Activity",
        "onNewIntent",
        "(Landroid/content/Intent;)V",
        obj(&intent)
    )?;
    call!(
        env,
        &this,
        "setIntent",
        "(Landroid/content/Intent;)V",
        obj(&intent)
    )?;
    send(env, &this, Event::Intent(&intent))
}
pub(super) fn back<'a>(env: &mut Env<'a>, this: JObject<'a>) -> Result<()> {
    send(env, &this, Event::Back)
}
pub(super) fn save<'a>(env: &mut Env<'a>, this: JObject<'a>, out: JObject) -> Result<()> {
    parent!(
        env,
        &this,
        "android/app/Activity",
        "onSaveInstanceState",
        "(Landroid/os/Bundle;)V",
        obj(&out)
    )?;
    send(env, &this, Event::Save(&out))
}
pub(super) fn result<'a>(
    env: &mut Env<'a>,
    this: JObject<'a>,
    request: i32,
    code: i32,
    data: JObject,
) -> Result<()> {
    parent!(
        env,
        &this,
        "android/app/Activity",
        "onActivityResult",
        "(IILandroid/content/Intent;)V",
        Int(request),
        Int(code),
        obj(&data)
    )?;
    let id = host(env, &this)?;
    runtime::activity_result(env, id, request, code, &data)
}
pub(super) fn trim<'a>(env: &mut Env<'a>, this: JObject<'a>, level: i32) -> Result<()> {
    parent!(
        env,
        &this,
        "android/app/Activity",
        "onTrimMemory",
        "(I)V",
        Int(level)
    )?;
    send(env, &this, Event::Trim)
}
