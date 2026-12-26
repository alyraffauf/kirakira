//! Permission-checked Shizuku client. The exported provider is protected by
//! INTERACT_ACROSS_USERS_FULL. Recheck the service's decision on every use,
//! including after an asynchronous grant callback.
use super::*;
use jni::{JValue::Int, objects::Global};
use std::sync::{
    Arc, Mutex,
    atomic::{AtomicU64, Ordering},
};

pub type Binder = Arc<Global<JObject<'static>>>;
pub const MANAGER: &str = "moe.shizuku.privileged.api";
const KEY: &str = "moe.shizuku.privileged.api.intent.extra.BINDER";
const CLIENT: &str = "moe.shizuku.server.IShizukuApplication";
pub const SERVICE: &str = "moe.shizuku.server.IShizukuService";
pub const PROCESS: &str = "moe.shizuku.server.IRemoteProcess";
const ATTACH_13: i32 = 18;
const ATTACH_11: i32 = 14;
const CHECK_PERMISSION: i32 = 16;
const REQUEST: i32 = 15;
const PERMISSION_ID: i32 = 4201;
static SHIZUKU: Mutex<Option<Binder>> = Mutex::new(None);
pub static REVISION: AtomicU64 = AtomicU64::new(0);

fn parcel<'a>(env: &mut Env<'a>) -> Result<JObject<'a>> {
    static_call!(env, "android/os/Parcel", "obtain", "()Landroid/os/Parcel;")?.l()
}
pub fn write_string(env: &mut Env, data: &JObject, value: &str) -> Result<()> {
    let arg = env.new_string(value)?;
    call!(env, data, "writeString", "(Ljava/lang/String;)V", obj(&arg))?;
    Ok(())
}
pub fn write_int(env: &mut Env, data: &JObject, value: i32) -> Result<()> {
    call!(env, data, "writeInt", "(I)V", Int(value))?;
    Ok(())
}
pub fn read_int(env: &mut Env, data: &JObject) -> Result<i32> {
    call!(env, data, "readInt", "()I")?.i()
}
pub fn read_binder(env: &mut Env, data: &JObject) -> Result<Option<Binder>> {
    let service = call!(env, data, "readStrongBinder", "()Landroid/os/IBinder;")?.l()?;
    if service.is_null() {
        return Ok(None);
    }
    Ok(Some(Arc::new(env.new_global_ref(service)?)))
}
/// Both parcels are local to one transaction. Do not pass handles into a
/// recycled parcel to a reader or to the UI thread.
pub fn ipc<T>(
    env: &mut Env,
    remote: &JObject,
    token: &str,
    code: i32,
    send: impl FnOnce(&mut Env, &JObject) -> Result<()>,
    receive: impl FnOnce(&mut Env, &JObject) -> Result<T>,
) -> Option<T> {
    maybe(env, |env| {
        env.with_local_frame(40, |env| -> Result<Option<T>> {
            let data = parcel(env)?;
            let reply = parcel(env)?;
            let value = maybe(env, |env| {
                if !token.is_empty() {
                    let descriptor = env.new_string(token)?;
                    call!(
                        env,
                        &data,
                        "writeInterfaceToken",
                        "(Ljava/lang/String;)V",
                        obj(&descriptor)
                    )?;
                }
                send(env, &data)?;
                let success = call!(
                    env,
                    remote,
                    "transact",
                    "(ILandroid/os/Parcel;Landroid/os/Parcel;I)Z",
                    Int(code),
                    obj(&data),
                    obj(&reply),
                    Int(0)
                )?
                .z()?;
                if !success {
                    return Ok(None);
                }
                if !token.is_empty() {
                    call!(env, &reply, "readException", "()V")?;
                }
                receive(env, &reply).map(Some)
            })
            .flatten();
            call!(env, &data, "recycle", "()V")?;
            call!(env, &reply, "recycle", "()V")?;
            Ok(value)
        })
    })
    .flatten()
}
pub fn active(env: &mut Env, target: &JObject) -> bool {
    maybe(env, |env| call!(env, target, "isBinderAlive", "()Z")?.z()).unwrap_or(false)
}
pub fn current(env: &mut Env) -> Option<Binder> {
    let service = SHIZUKU.lock().unwrap_or_else(|e| e.into_inner()).clone()?;
    active(env, &service).then_some(service)
}
pub fn granted(env: &mut Env, target: &JObject) -> bool {
    ipc(
        env,
        target,
        SERVICE,
        CHECK_PERMISSION,
        |_, _| Ok(()),
        read_int,
    )
    .is_some_and(|v| v != 0)
}
pub fn request(env: &mut Env) -> bool {
    let Some(binder) = current(env) else {
        return false;
    };
    ipc(
        env,
        &binder,
        SERVICE,
        REQUEST,
        |env, p| write_int(env, p, PERMISSION_ID),
        |_, _| Ok(()),
    )
    .is_some()
}
pub fn callback(env: &mut Env, code: i32, data: &JObject, reply: &JObject) -> Result<bool> {
    if code == 0x5f4e5446 {
        if !reply.is_null() {
            write_string(env, reply, CLIENT)?;
        }
        return Ok(true);
    }
    if !matches!(code, 2 | 3) {
        return Ok(false);
    }
    let token = env.new_string(CLIENT)?;
    call!(
        env,
        data,
        "enforceInterface",
        "(Ljava/lang/String;)V",
        obj(&token)
    )?;
    if code == 3 && read_int(env, data)? != PERMISSION_ID {
        return Ok(false);
    }
    // Never trust a callback to grant access. Wake the foreground refresh
    // and ask the live service on the worker queue.
    REVISION.fetch_add(1, Ordering::Relaxed);
    Ok(true)
}
fn connect(env: &mut Env, ctx: &JObject, remote: Binder) -> Result<()> {
    if !active(env, &remote) {
        return Ok(());
    }
    let package = app_id(env, ctx)?;
    let pkg = env.new_string(package)?;
    let client = new!(env, "town/aly/kirakira/Grant", "()V")?;
    let attached = [ATTACH_13, ATTACH_11].into_iter().any(|tx| {
        ipc(
            env,
            &remote,
            SERVICE,
            tx,
            |env, data| {
                call!(
                    env,
                    data,
                    "writeStrongBinder",
                    "(Landroid/os/IBinder;)V",
                    obj(&client)
                )?;
                if tx == ATTACH_13 {
                    let args = new!(env, "android/os/Bundle", "()V")?;
                    let version = env.new_string("shizuku:attach-api-version")?;
                    let name = env.new_string("shizuku:attach-package-name")?;
                    call!(
                        env,
                        &args,
                        "putInt",
                        "(Ljava/lang/String;I)V",
                        obj(&version),
                        Int(13)
                    )?;
                    call!(
                        env,
                        &args,
                        "putString",
                        "(Ljava/lang/String;Ljava/lang/String;)V",
                        obj(&name),
                        obj(&pkg)
                    )?;
                    write_int(env, data, 1)?;
                    call!(
                        env,
                        &args,
                        "writeToParcel",
                        "(Landroid/os/Parcel;I)V",
                        obj(data),
                        Int(0)
                    )?;
                } else {
                    call!(env, data, "writeString", "(Ljava/lang/String;)V", obj(&pkg))?;
                }
                Ok(())
            },
            |_, _| Ok(()),
        )
        .is_some()
    });
    if !attached {
        return Ok(());
    }
    let mut state = SHIZUKU.lock().unwrap_or_else(|e| e.into_inner());
    if state.as_ref().is_some_and(|existing| active(env, existing)) || !active(env, &remote) {
        return Ok(());
    }
    *state = Some(remote);
    drop(state);
    REVISION.fetch_add(1, Ordering::Relaxed);
    Ok(())
}
pub fn provider<'a>(
    env: &mut Env<'a>,
    ctx: &JObject,
    method: JString,
    extras: JObject,
) -> Result<JObject<'a>> {
    if method.is_null() || extras.is_null() {
        return Ok(JObject::null());
    }
    let name = method.try_to_string(env)?;
    let key = env.new_string(KEY)?;
    let reply = new!(env, "android/os/Bundle", "()V")?;
    match name.as_str() {
        "sendBinder" => {
            if current(env).is_none() {
                let cls = env.find_class(jni::jni_str!("moe/shizuku/api/BinderContainer"))?;
                let loader =
                    call!(env, &cls, "getClassLoader", "()Ljava/lang/ClassLoader;")?.l()?;
                call!(
                    env,
                    &extras,
                    "setClassLoader",
                    "(Ljava/lang/ClassLoader;)V",
                    obj(&loader)
                )?;
                let item = call!(
                    env,
                    &extras,
                    "getParcelable",
                    "(Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/Object;",
                    obj(&key),
                    obj(&cls)
                )?
                .l()?;
                if !item.is_null() {
                    let service = field!(env, &item, "binder", "Landroid/os/IBinder;")?.l()?;
                    if !service.is_null() {
                        let global = Arc::new(env.new_global_ref(service)?);
                        connect(env, ctx, global)?;
                    }
                }
            }
        }
        "getBinder" => {
            let Some(known) = current(env) else {
                return Ok(JObject::null());
            };
            let item = new!(
                env,
                "moe/shizuku/api/BinderContainer",
                "(Landroid/os/IBinder;)V",
                obj(&**known)
            )?;
            call!(
                env,
                &reply,
                "putParcelable",
                "(Ljava/lang/String;Landroid/os/Parcelable;)V",
                obj(&key),
                obj(&item)
            )?;
        }
        _ => return Ok(JObject::null()),
    }
    Ok(reply)
}
pub fn lookup(env: &mut Env, name: &str) -> Option<Binder> {
    maybe(env, |env| {
        let key = env.new_string(name)?;
        let remote = static_call!(
            env,
            "android/os/ServiceManager",
            "checkService",
            "(Ljava/lang/String;)Landroid/os/IBinder;",
            obj(&key)
        )?
        .l()?;
        if remote.is_null() || !active(env, &remote) {
            return Ok(None);
        }
        Ok(Some(Arc::new(env.new_global_ref(remote)?)))
    })
    .flatten()
}
pub fn init_sui(env: &mut Env, ctx: &JObject) {
    if current(env).is_some() {
        return;
    }
    let Some(am) = lookup(env, "activity") else {
        return;
    };
    if let Some(s) = ipc(
        env,
        &am,
        "android.app.IActivityManager",
        0x5f535549,
        |env, p| write_int(env, p, 2),
        read_binder,
    )
    .flatten()
    {
        maybe(env, |env| connect(env, ctx, s));
    }
}
