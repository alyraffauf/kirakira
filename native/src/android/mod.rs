//! Android integration. Framework subclasses forward callbacks here. Only
//! references explicitly promoted to Global can outlive a JNI frame.
use jni::{
    Env, JValue,
    errors::Result,
    objects::{JObject, JString},
};
macro_rules! call {
    ($env:expr, $obj:expr, $name:literal, $sig:literal $(, $value:expr)* $(,)?) => {
        $env.call_method(
            $obj,
            jni::jni_str!($name),
            jni::jni_sig!($sig),
            &[$($value),*],
        )
    };
}
macro_rules! static_call {
    ($env:expr, $class:literal, $name:literal, $sig:literal $(, $value:expr)* $(,)?) => {
        $env.call_static_method(
            jni::jni_str!($class),
            jni::jni_str!($name),
            jni::jni_sig!($sig),
            &[$($value),*],
        )
    };
}
macro_rules! new {
    ($env:expr, $class:literal, $sig:literal $(, $value:expr)* $(,)?) => {
        $env.new_object(jni::jni_str!($class), jni::jni_sig!($sig), &[$($value),*])
    };
}
macro_rules! constant {
    ($env:expr, $class:literal, $name:literal, $sig:literal) => {
        $env.get_static_field(
            jni::jni_str!($class),
            jni::jni_str!($name),
            jni::jni_sig!($sig),
        )
    };
}
macro_rules! field {
    ($env:expr, $obj:expr, $name:literal, $sig:literal) => {
        $env.get_field($obj, jni::jni_str!($name), jni::jni_sig!($sig))
    };
}
macro_rules! set_field {
    ($env:expr, $obj:expr, $name:literal, $sig:literal, $value:expr) => {
        $env.set_field($obj, jni::jni_str!($name), jni::jni_sig!($sig), $value)
    };
}
const PREFS: &str = "kirakira";
fn obj<'a, 'b: 'a>(x: &'a impl AsRef<JObject<'b>>) -> JValue<'a> {
    JValue::Object(x.as_ref())
}
fn string(env: &mut Env, v: JObject) -> Result<String> {
    if v.is_null() {
        return Ok(String::new());
    }
    let s = env.cast_local::<JString>(v)?;
    let value = s.try_to_string(env);
    env.delete_local_ref(s);
    value
}
fn text(env: &mut Env, v: &JObject) -> Result<String> {
    if v.is_null() {
        return Ok(String::new());
    }
    let s = call!(env, v, "toString", "()Ljava/lang/String;")?.l()?;
    string(env, s)
}
fn clear(env: &Env) {
    if env.exception_check() {
        env.exception_clear();
    }
}
fn take_exception<'a>(env: &mut Env<'a>) -> Option<jni::objects::JThrowable<'a>> {
    if !env.exception_check() {
        return None;
    }
    let exc = env.exception_occurred();
    env.exception_clear();
    exc
}
fn preserving_exception<'a, R>(env: &mut Env<'a>, f: impl FnOnce(&mut Env<'a>) -> R) -> R {
    let thrown = take_exception(env);
    let out = f(env);
    clear(env);
    if let Some(exc) = thrown {
        let _ = env.throw(exc);
    }
    out
}
fn finish_with<'a, T>(
    env: &mut Env<'a>,
    result: Result<T>,
    cleanup: impl FnOnce(&mut Env<'a>) -> Result<()>,
) -> Result<T> {
    if result.is_err() {
        preserving_exception(env, |env| {
            if let Err(err) = cleanup(env) {
                report(env, &format!("Cleanup after error: {err}"));
            }
        });
        return result;
    }
    cleanup(env)?;
    result
}
fn report(env: &mut Env, reason: &str) {
    if env.exception_check() {
        env.exception_describe();
        env.exception_clear();
    }
    let log = || -> Result<()> {
        let tag = env.new_string("KiraKira")?;
        let message = env.new_string(reason)?;
        static_call!(
            env,
            "android/util/Log",
            "w",
            "(Ljava/lang/String;Ljava/lang/String;)I",
            obj(&tag),
            obj(&message)
        )?;
        Ok(())
    };
    let mut log = log;
    let _ = log();
    clear(env);
}
mod graphics;
use graphics::bitmap;

fn component<'a>(
    env: &mut Env<'a>,
    item: &crate::library::entry::Component,
) -> Result<JObject<'a>> {
    let pkg = env.new_string(&item.package)?;
    let name = env.new_string(&item.class)?;
    new!(
        env,
        "android/content/ComponentName",
        "(Ljava/lang/String;Ljava/lang/String;)V",
        obj(&pkg),
        obj(&name)
    )
}

fn service<'a>(env: &mut Env<'a>, ctx: &JObject, name: &str) -> Result<JObject<'a>> {
    let n = env.new_string(name)?;
    call!(
        env,
        ctx,
        "getSystemService",
        "(Ljava/lang/String;)Ljava/lang/Object;",
        obj(&n)
    )?
    .l()
}
fn app_id(env: &mut Env, ctx: &JObject) -> Result<String> {
    let name = call!(env, ctx, "getPackageName", "()Ljava/lang/String;")?.l()?;
    string(env, name)
}
fn maybe<T>(env: &mut Env, f: impl FnOnce(&mut Env) -> Result<T>) -> Option<T> {
    match f(env) {
        Ok(t) => Some(t),
        Err(_) => {
            clear(env);
            None
        }
    }
}
pub fn elapsed(env: &mut Env) -> Result<i64> {
    graphics::SystemClock::elapsed_realtime(env)
}
fn now(env: &mut Env) -> Result<i64> {
    graphics::SystemClock::uptime_millis(env)
}
pub fn purge_memory(aggressive: bool) {
    #[cfg(target_os = "android")]
    {
        unsafe extern "C" {
            fn mallopt(param: std::ffi::c_int, value: std::ffi::c_int) -> std::ffi::c_int;
        }
        const M_PURGE: std::ffi::c_int = -101;
        const M_PURGE_ALL: std::ffi::c_int = -104;
        // Android Bionic Scudo retains freed pages unless explicitly purged.
        // M_PURGE_ALL was added in API 34; fall back to M_PURGE on API 33.
        unsafe {
            if aggressive {
                if mallopt(M_PURGE_ALL, 0) == 0 {
                    let _ = mallopt(M_PURGE, 0);
                }
            } else {
                let _ = mallopt(M_PURGE, 0);
            }
        }
    }
    #[cfg(not(target_os = "android"))]
    let _ = aggressive;
}
fn wall() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis() as i64
}
mod bridge;
mod hardware;
mod http;
mod io;
mod jobs;
mod keystore;
mod launch;
mod management;
#[cfg(feature = "device-check")]
#[path = "../../../tests/device/reader/mod.rs"]
mod reader;
mod runtime;
mod sound;
mod system;
mod window;

fn package_manager<'a>(env: &mut Env<'a>, ctx: &JObject) -> Result<JObject<'a>> {
    call!(
        env,
        ctx,
        "getPackageManager",
        "()Landroid/content/pm/PackageManager;"
    )?
    .l()
}
