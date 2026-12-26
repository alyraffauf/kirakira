//! Runs in the existing, permission-gated task helper. Only the caller's
//! Android profile is included and task identity is rechecked before focus.
use super::*;
use crate::sessions::tracking::{LIMIT, Task};
use jni::{
    JValue::{Bool, Int},
    objects::{JClass, JObjectArray},
};

fn name(env: &mut Env, c: &JObject) -> Result<String> {
    if c.is_null() {
        return Ok(String::new());
    }
    let raw = call!(env, c, "flattenToShortString", "()Ljava/lang/String;")?.l()?;
    string(env, raw)
}
fn label(env: &mut Env, item: &JObject) -> Result<String> {
    let desc = field!(
        env,
        item,
        "taskDescription",
        "Landroid/app/ActivityManager$TaskDescription;"
    )?
    .l()?;
    if desc.is_null() {
        return Ok(String::new());
    }
    let label = call!(env, &desc, "getLabel", "()Ljava/lang/String;")?.l()?;
    string(env, label)
}
fn row(env: &mut Env, item: &JObject, user: i32) -> Result<Option<Task>> {
    if field!(env, item, "userId", "I")?.i()? != user
        || !field!(env, item, "isRunning", "Z")?.z()?
    {
        return Ok(None);
    }
    let top = field!(env, item, "topActivity", "Landroid/content/ComponentName;")?.l()?;
    let base = field!(env, item, "baseActivity", "Landroid/content/ComponentName;")?.l()?;
    let intent = field!(env, item, "baseIntent", "Landroid/content/Intent;")?.l()?;
    let top = name(env, &top)?;
    let mut base = name(env, &base)?;
    let (mut action, mut data, mut pkg) = (String::new(), String::new(), String::new());
    if !intent.is_null() {
        if base.is_empty() {
            let c = call!(
                env,
                &intent,
                "getComponent",
                "()Landroid/content/ComponentName;"
            )?
            .l()?;
            base = name(env, &c)?;
        }
        let part = call!(env, &intent, "getPackage", "()Ljava/lang/String;")?.l()?;
        pkg = string(env, part)?;
        let part = call!(env, &intent, "getAction", "()Ljava/lang/String;")?.l()?;
        action = string(env, part)?.chars().take(256).collect();
        let part = call!(env, &intent, "getDataString", "()Ljava/lang/String;")?.l()?;
        data = string(env, part)?.chars().take(4096).collect();
    }
    if let Some((p, _)) = top.split_once('/').or_else(|| base.split_once('/')) {
        pkg = p.to_owned();
    }
    Ok(Some(Task {
        id: field!(env, item, "taskId", "I")?.i()?,
        display: field!(env, item, "displayId", "I")?.i()?,
        focused: maybe(env, |env| field!(env, item, "isFocused", "Z")?.z()).unwrap_or(false),
        visible: maybe(env, |env| field!(env, item, "isVisible", "Z")?.z()).unwrap_or(false),
        pkg,
        top,
        base,
        action,
        data,
        label: maybe(env, |env| label(env, item))
            .unwrap_or_default()
            .chars()
            .take(256)
            .collect(),
        last_active_ms: maybe(env, |env| field!(env, item, "lastActiveTime", "J")?.j())
            .unwrap_or(0),
    }))
}
fn execute(env: &mut Env, args: JObject) -> Result<Option<String>> {
    let args = env.cast_local::<JObjectArray>(args)?;
    let n = args.len(env)?;
    if !matches!(n, 1 | 3) {
        return Ok(None);
    }
    let arg = args.get_element(env, 0)?;
    let Ok(user) = string(env, arg)?.parse::<i32>() else {
        return Ok(None);
    };
    let focus = if n == 3 {
        let arg = args.get_element(env, 1)?;
        let Ok(task) = string(env, arg)?.parse::<i32>() else {
            return Ok(None);
        };
        let target = args.get_element(env, 2)?;
        let pkg = string(env, target)?;
        if task <= 0 || !now::package(&pkg) || pkg == now::SELF {
            return Ok(None);
        }
        Some((task, pkg))
    } else {
        None
    };
    let manager = static_call!(
        env,
        "android/app/ActivityTaskManager",
        "getService",
        "()Landroid/app/IActivityTaskManager;"
    )?
    .l()?;
    if manager.is_null() {
        return Ok(None);
    }
    let list = match call!(
        env,
        &manager,
        "getTasks",
        "(IZZI)Ljava/util/List;",
        Int(LIMIT as i32),
        Bool(false),
        Bool(false),
        Int(-1)
    ) {
        Ok(v) => v.l()?,
        Err(_) => {
            clear(env);
            call!(
                env,
                &manager,
                "getTasks",
                "(IZZ)Ljava/util/List;",
                Int(LIMIT as i32),
                Bool(false),
                Bool(false)
            )?
            .l()?
        }
    };
    if list.is_null() {
        return Ok(None);
    }
    let count = call!(env, &list, "size", "()I")?.i()? as usize;
    let mut snapshot = Snapshot {
        elapsed_ms: elapsed(env)?,
        complete: count < LIMIT,
        tasks: Vec::new(),
    };
    for i in 0..count.min(LIMIT) {
        let task = maybe(env, |env| {
            env.with_local_frame(30, |env| -> Result<_> {
                let item = call!(env, &list, "get", "(I)Ljava/lang/Object;", Int(i as i32))?.l()?;
                row(env, &item, user)
            })
        });
        match task {
            Some(None) => (),
            Some(Some(t)) if now::package(&t.pkg) => {
                if let Some((id, expected)) = &focus {
                    if t.id == *id && t.pkg == *expected {
                        call!(env, &manager, "setFocusedTask", "(I)V", Int(*id))?;
                        return Ok(Some(String::new()));
                    }
                } else {
                    snapshot.tasks.push(t);
                }
            }
            _ => snapshot.complete = false,
        }
    }
    if focus.is_some() {
        return Ok(None);
    }
    Ok(serde_json::to_string(&snapshot).ok())
}
pub fn main(env: &mut Env, _: JClass, args: JObjectArray<JString>) -> Result<()> {
    if let Some(raw) = maybe(env, |env| execute(env, args.into())).flatten() {
        let out = constant!(env, "java/lang/System", "out", "Ljava/io/PrintStream;")?.l()?;
        let message = env.new_string(raw)?;
        call!(env, &out, "println", "(Ljava/lang/String;)V", obj(&message))?;
    } else {
        static_call!(env, "java/lang/System", "exit", "(I)V", Int(1))?;
    }
    Ok(())
}
