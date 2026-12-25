//! Boundaries for Android's read-only ROM provider and the Shizuku
//! Parcelable. Keep storage checks in system::rom for both entry points.
use super::*;
use jni::objects::JObjectArray;

fn context<'a>(env: &mut Env<'a>, this: &JObject) -> Result<JObject<'a>> {
    call!(env, this, "getContext", "()Landroid/content/Context;")?.l()
}

fn path<'a>(env: &mut Env<'a>, uri: &JObject) -> Result<JString<'a>> {
    let value = call!(env, uri, "getPath", "()Ljava/lang/String;")?.l()?;
    env.cast_local::<JString>(value)
}

pub(super) fn mime<'a>(env: &mut Env<'a>, _: JObject, _: JObject) -> Result<JString<'a>> {
    env.new_string("application/octet-stream")
}

pub(super) fn query<'a>(
    env: &mut Env<'a>,
    this: JObject,
    uri: JObject,
    columns: JObjectArray<JString>,
    _: JString,
    _: JObjectArray<JString>,
    _: JString,
) -> Result<JObject<'a>> {
    let ctx = context(env, &this)?;
    let path = path(env, &uri)?;
    system::rom(env, &ctx, path, JString::null(), columns.into())
}

pub(super) fn open<'a>(
    env: &mut Env<'a>,
    this: JObject,
    uri: JObject,
    mode: JString,
) -> Result<JObject<'a>> {
    let ctx = context(env, &this)?;
    let path = path(env, &uri)?;
    let file = system::rom(env, &ctx, path, mode, JObject::null())?;
    if file.is_null() {
        env.throw_new(
            jni::jni_str!("java/io/FileNotFoundException"),
            jni::jni_str!("ROM unavailable"),
        )?;
    }
    Ok(file)
}

pub(super) fn binder<'a>(
    env: &mut Env<'a>,
    this: JObject,
    method: JString,
    _: JString,
    extras: JObject,
) -> Result<JObject<'a>> {
    let ctx = context(env, &this)?;
    management::service::provider(env, &ctx, method, extras)
}

pub(super) fn grant<'a>(
    env: &mut Env<'a>,
    this: JObject<'a>,
    code: i32,
    data: JObject,
    reply: JObject,
    flags: i32,
) -> Result<bool> {
    if management::service::callback(env, code, &data, &reply)? {
        return Ok(true);
    }
    parent!(
        env,
        &this,
        "android/os/Binder",
        "onTransact",
        "(ILandroid/os/Parcel;Landroid/os/Parcel;I)Z",
        Int(code),
        obj(&data),
        obj(&reply),
        Int(flags)
    )?
    .z()
}

pub(super) fn write<'a>(env: &mut Env<'a>, this: JObject<'a>, dest: JObject, _: i32) -> Result<()> {
    let binder = field!(env, &this, "binder", "Landroid/os/IBinder;")?.l()?;
    call!(
        env,
        &dest,
        "writeStrongBinder",
        "(Landroid/os/IBinder;)V",
        obj(&binder)
    )?;
    Ok(())
}

pub(super) fn read<'a>(env: &mut Env<'a>, _: JObject, source: JObject) -> Result<JObject<'a>> {
    let binder = call!(env, &source, "readStrongBinder", "()Landroid/os/IBinder;")?.l()?;
    new!(
        env,
        "moe/shizuku/api/BinderContainer",
        "(Landroid/os/IBinder;)V",
        obj(&binder)
    )
}

pub(super) fn array<'a>(env: &mut Env<'a>, _: JObject, size: i32) -> Result<JObjectArray<'a>> {
    env.new_object_array(
        size,
        jni::jni_str!("moe/shizuku/api/BinderContainer"),
        JObject::null(),
    )
}
