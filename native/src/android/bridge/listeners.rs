//! System listeners retain a numeric host id. A late callback must never
//! retain an activity or route a message to a replacement instance.
use super::*;
use jni::objects::{IntoAuto, JList, JObjectArray};

pub(super) fn job(env: &mut Env, this: JObject) -> Result<()> {
    let id = field!(env, &this, "id", "J")?.j()?;
    jobs::run(env, id);
    Ok(())
}

pub(super) fn displays(env: &mut Env, this: JObject, _: i32) -> Result<()> {
    send(env, &this, Event::Displays)
}
pub(super) fn layout(env: &mut Env, this: JObject, display: i32) -> Result<()> {
    send(env, &this, Event::Layout(display))
}
pub(super) fn package(env: &mut Env, this: JObject, name: JString, _: JObject) -> Result<()> {
    let id = host(env, &this)?;
    Runtime::with(env, id, (), |env, rt| {
        let name = name.try_to_string(env)?;
        rt.packages(env, [name])
    })
}
pub(super) fn packages(
    env: &mut Env,
    this: JObject,
    names: JObjectArray<JString>,
    _: JObject,
    _: bool,
) -> Result<()> {
    let id = host(env, &this)?;
    Runtime::with(env, id, (), |env, rt| {
        let names = (0..names.len(env)?)
            .map(|i| {
                let name = names.get_element(env, i)?.auto();
                name.try_to_string(env)
            })
            .collect::<Result<Vec<_>>>()?;
        rt.packages(env, names)
    })
}
pub(super) fn brightness(env: &mut Env, this: JObject, _: bool) -> Result<()> {
    send(env, &this, Event::Brightness)
}
pub(super) fn capabilities(env: &mut Env, this: JObject, _: JObject, _: JObject) -> Result<()> {
    send(env, &this, Event::Network)
}
pub(super) fn lost(env: &mut Env, this: JObject, _: JObject) -> Result<()> {
    send(env, &this, Event::Network)
}
pub(super) fn broadcast(env: &mut Env, this: JObject, _: JObject, intent: JObject) -> Result<()> {
    send(env, &this, Event::Broadcast(&intent))
}
pub(super) fn audio_focus(env: &mut Env, this: JObject, change: i32) -> Result<()> {
    send(env, &this, Event::AudioFocus(change))
}
pub(super) fn playback(env: &mut Env, this: JObject, _: JList) -> Result<()> {
    send(env, &this, Event::Playback)
}
