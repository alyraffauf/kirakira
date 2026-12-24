//! Emit Android components as Smali for the DEX assembler. The generator shares
//! JNI signatures with the launcher, but never links into the APK.
#[path = "../../src/android/bridge/callbacks.rs"]
mod callbacks;
mod classes;
#[path = "../../../tests/device/reader/callbacks.rs"]
mod reader;
mod sdk;
mod smali;
#[cfg(test)]
mod tests;

use anyhow::{Context, Result, bail, ensure};
use patchit_classfile::AccessFlags as A;
use smali::Class;
use std::{env, fs, path::Path};

fn adapters(test: bool) -> Result<Vec<Class>> {
    let mut classes = classes::shared();
    macro_rules! declare {
        (@method $class:ident $name:literal $desc:ident static) => {
            $class.add_method(A::PUBLIC | A::STATIC | A::NATIVE, $name, $desc, "")
        };
        (@method $class:ident $name:literal $desc:ident) => {
            $class.native($name, $desc)
        };
        ($($class:literal { $($($modifier:ident)? $name:literal $args:tt $(-> $ret:tt)? => $callback:path;)* })*) => {
            $(
                let name = $class.replace('.', "/");
                let adapter = classes.iter_mut().find(|c| c.name == name.as_str())
                    .with_context(|| format!("no adapter for {name}"))?;
                $(
                    let desc = jni::jni_sig_str!($args $(-> $ret)?);
                    ensure!(
                        adapter.method($name, desc).is_none(),
                        "duplicate method {name}.{}",
                        $name
                    );
                    declare!(@method adapter $name desc $($modifier)?);
                )*
            )*
        };
    }
    callbacks::common!(declare);
    if test {
        classes.push(classes::reader());
        reader::instrumentation!(declare);
    } else {
        classes.extend(classes::launcher());
        callbacks::launcher!(declare);
    }
    Ok(classes)
}

fn write(path: &Path, classes: &[Class]) -> Result<()> {
    fs::create_dir(path)?;
    for class in classes {
        let name = class.name.replace('/', ".");
        fs::write(path.join(format!("{name}.smali")), class.to_string())?;
    }
    Ok(())
}

fn main() -> Result<()> {
    let args = env::args_os().skip(1).collect::<Vec<_>>();
    let [sdk, kind, output] = args.as_slice() else {
        bail!("expected android.jar, launcher or reader, and a new output directory");
    };
    ensure!(
        kind == "launcher" || kind == "reader",
        "unknown package {kind:?}"
    );
    let classes = adapters(kind == "reader")?;
    sdk::check(Path::new(sdk), &classes)?;
    write(Path::new(output), &classes)
}
