//! Emit Android components as Smali for the DEX assembler. The generator shares
//! JNI signatures with the launcher, but never links into the APK.
#![forbid(unsafe_code)]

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

#[derive(Clone, Copy, PartialEq, Eq)]
enum Target {
    Launcher,
    Reader,
}

fn adapters(target: Target) -> Result<Vec<Class>> {
    let mut classes = classes::shared()?;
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
    if target == Target::Reader {
        classes.push(classes::reader()?);
        reader::instrumentation!(declare);
    } else {
        classes.extend(classes::launcher()?);
        callbacks::launcher!(declare);
    }
    Ok(classes)
}

fn write(path: &Path, classes: &[Class]) -> Result<()> {
    fs::create_dir(path).with_context(|| format!("create {}", path.display()))?;
    for class in classes {
        let name = class.name.replace('/', ".");
        let file = path.join(format!("{name}.smali"));
        fs::write(&file, class.render()?).with_context(|| format!("write {}", file.display()))?;
    }
    Ok(())
}

fn main() -> Result<()> {
    let args = env::args_os().skip(1).collect::<Vec<_>>();
    let [sdk, kind, output] = args.as_slice() else {
        bail!("expected android.jar, launcher or reader, and a new output directory");
    };
    let target = match kind.to_str() {
        Some("launcher") => Target::Launcher,
        Some("reader") => Target::Reader,
        _ => bail!("unknown package {kind:?}"),
    };
    let classes = adapters(target)?;
    sdk::check(Path::new(sdk), &classes)?;
    write(Path::new(output), &classes)
}
