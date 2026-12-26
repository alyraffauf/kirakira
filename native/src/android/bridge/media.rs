//! Decoder callbacks and surface listeners. Each listener keeps the token
//! of its own video so late frames cannot attach to a replacement.
use super::*;
use runtime::VideoEvent;

pub(super) fn header(
    env: &mut Env,
    this: JObject,
    decoder: JObject,
    info: JObject,
    _: JObject,
) -> Result<()> {
    let width = field!(env, &this, "width", "I")?.i()?;
    let height = field!(env, &this, "height", "I")?.i()?;
    let flags = field!(env, &this, "flags", "I")?.i()?;
    set_field!(
        env,
        &this,
        "info",
        "Landroid/graphics/ImageDecoder$ImageInfo;",
        obj(&info)
    )?;
    let size = call!(env, &info, "getSize", "()Landroid/util/Size;")?.l()?;
    let w = call!(env, &size, "getWidth", "()I")?.i()?;
    let h = call!(env, &size, "getHeight", "()I")?.i()?;
    bitmap::configure(
        env,
        &decoder,
        bitmap::DecodeSpec {
            w,
            h,
            limit: width,
            crop_height: height,
            flags,
        },
    )
}

pub(super) fn outline(env: &mut Env, this: JObject, view: JObject, outline: JObject) -> Result<()> {
    let radius = field!(env, &this, "radius", "F")?.f()?;
    let w = call!(env, &view, "getWidth", "()I")?.i()?;
    let h = call!(env, &view, "getHeight", "()I")?.i()?;
    call!(
        env,
        &outline,
        "setRoundRect",
        "(IIIIF)V",
        Int(0),
        Int(0),
        Int(w),
        Int(h),
        JValue::Float(radius)
    )?;
    Ok(())
}

fn send_video(env: &mut Env, this: JObject, event: VideoEvent<'_>) -> Result<()> {
    let id = host(env, &this)?;
    let token = field!(env, &this, "token", "J")?.j()?;
    Runtime::with(env, id, (), |env, rt| rt.snap_event(env, token, event))
}

pub(super) fn available(
    env: &mut Env,
    this: JObject,
    surface: JObject,
    _: i32,
    _: i32,
) -> Result<()> {
    send_video(env, this, VideoEvent::Available(&surface))
}
pub(super) fn size(env: &mut Env, this: JObject, _: JObject, _: i32, _: i32) -> Result<()> {
    send_video(env, this, VideoEvent::Resized)
}
pub(super) fn destroyed(env: &mut Env, this: JObject, _: JObject) -> Result<bool> {
    send_video(env, this, VideoEvent::Destroyed)?;
    Ok(true)
}
pub(super) fn video_size(env: &mut Env, this: JObject, _: JObject, w: i32, h: i32) -> Result<()> {
    send_video(env, this, VideoEvent::VideoSize(w, h))
}
pub(super) fn info(env: &mut Env, this: JObject, _: JObject, what: i32, _: i32) -> Result<bool> {
    send_video(env, this, VideoEvent::Info(what))?;
    Ok(false)
}
pub(super) fn error(env: &mut Env, this: JObject, _: JObject, _: i32, _: i32) -> Result<bool> {
    send_video(env, this, VideoEvent::Error)?;
    Ok(true)
}
