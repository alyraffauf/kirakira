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
pub(super) fn pause<'a>(env: &mut Env<'a>, this: JObject<'a>) -> Result<()> {
    send(env, &this, Event::Pause)?;
    parent!(env, &this, "android/app/Activity", "onPause", "()V")?;
    Ok(())
}
pub(super) fn stop<'a>(env: &mut Env<'a>, this: JObject<'a>) -> Result<()> {
    send(env, &this, Event::Stop)?;
    parent!(env, &this, "android/app/Activity", "onStop", "()V")?;
    Ok(())
}
pub(super) fn destroy<'a>(env: &mut Env<'a>, this: JObject<'a>) -> Result<()> {
    send(env, &this, Event::Destroy)?;
    parent!(env, &this, "android/app/Activity", "onDestroy", "()V")?;
    Ok(())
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
