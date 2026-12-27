//! Android calls the Rust implementation of each override directly. The
//! signatures also build the class declarations that Android instantiates.
use super::{
    runtime::{Event, Runtime},
    *,
};
use jni::JValue::{Bool, Int};

macro_rules! export {
    ($($class:literal { $($($modifier:ident)? $name:literal $args:tt $(-> $ret:tt)? => $callback:path;)* })*) => {
        $($(
            #[allow(unsafe_code, reason = "jni::native_method! expands to unsafe")]
            const _: jni::NativeMethod = jni::native_method! {
                java_type = $class,
                name = $name,
                sig = $args $(-> $ret)?,
                fn = $callback,
                $($modifier = true,)?
                export = true,
            };
        )*)*
    };
}

// Calling through the normal virtual dispatch would re-enter the override.
macro_rules! parent {
    ($env:expr, $this:expr, $class:literal, $name:literal, $sig:literal $(, $arg:expr)* $(,)?) => {
        $env.call_nonvirtual_method(
            $this, jstr!($class), jstr!($name), jni::jni_sig!($sig), &[$($arg),*],
        )
    };
}

mod activity;
mod callbacks;
mod listeners;
mod media;
mod providers;
mod view;

callbacks::common!(export);
callbacks::launcher!(export);
#[cfg(feature = "device-check")]
reader::callbacks::instrumentation!(export);

fn host(env: &mut Env, this: &JObject) -> Result<i32> {
    field!(env, this, "host", "I")?.i()
}

fn send(env: &mut Env, this: &JObject, event: Event<'_>) -> Result<()> {
    let id = host(env, this)?;
    runtime::lifecycle_event(env, id, event)
}
