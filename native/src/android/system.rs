//! Read and edit the same private preference files as installed releases.
//! Writes include only dirty keys, so an asynchronous result cannot replace
//! unrelated options changed while a worker was running.
use super::*;
use crate::{
    library::storage::{Storage, Volume},
    library::{catalog::Catalog, entry::Component, scan::Launchable},
    library::{files, prefs::Prefs},
    players::Installed,
};
use jni::{
    JValue::{Bool, Int, Long},
    objects::{JList, JObjectArray, Reference},
};
use serde_json::Value;
use std::{collections::HashSet, path::PathBuf};
/// Both launcher activities control media volume. Only the local --strict
/// package opts the main thread into Android's diagnostic logging.
pub fn configure(env: &mut Env, activity: &JObject) -> Result<()> {
    let music = constant!(env, "android/media/AudioManager", "STREAM_MUSIC", "I")?.i()?;
    call!(env, activity, "setVolumeControlStream", "(I)V", Int(music))?;
    let info = call!(
        env,
        activity,
        "getApplicationInfo",
        "()Landroid/content/pm/ApplicationInfo;"
    )?
    .l()?;
    let debug = constant!(
        env,
        "android/content/pm/ApplicationInfo",
        "FLAG_DEBUGGABLE",
        "I"
    )?
    .i()?;
    if field!(env, &info, "flags", "I")?.i()? & debug == 0 {
        return Ok(());
    }
    let builder = new!(env, "android/os/StrictMode$ThreadPolicy$Builder", "()V")?;
    call!(
        env,
        &builder,
        "detectDiskReads",
        "()Landroid/os/StrictMode$ThreadPolicy$Builder;"
    )?;
    call!(
        env,
        &builder,
        "detectDiskWrites",
        "()Landroid/os/StrictMode$ThreadPolicy$Builder;"
    )?;
    call!(
        env,
        &builder,
        "detectNetwork",
        "()Landroid/os/StrictMode$ThreadPolicy$Builder;"
    )?;
    call!(
        env,
        &builder,
        "penaltyLog",
        "()Landroid/os/StrictMode$ThreadPolicy$Builder;"
    )?;
    let policy = call!(
        env,
        &builder,
        "build",
        "()Landroid/os/StrictMode$ThreadPolicy;"
    )?
    .l()?;
    static_call!(
        env,
        "android/os/StrictMode",
        "setThreadPolicy",
        "(Landroid/os/StrictMode$ThreadPolicy;)V",
        obj(&policy)
    )?;
    Ok(())
}

fn file<'a>(env: &mut Env<'a>, ctx: &JObject, name: &str) -> Result<JObject<'a>> {
    let key = env.new_string(name)?;
    call!(
        env,
        ctx,
        "getSharedPreferences",
        "(Ljava/lang/String;I)Landroid/content/SharedPreferences;",
        obj(&key),
        Int(0)
    )?
    .l()
}
pub fn prefs(env: &mut Env, ctx: &JObject, name: &str) -> Result<Prefs> {
    let prefs = file(env, ctx, name)?;
    let values = call!(env, &prefs, "getAll", "()Ljava/util/Map;")?.l()?;
    let json = new!(
        env,
        "org/json/JSONObject",
        "(Ljava/util/Map;)V",
        obj(&values)
    )?;
    let raw = text(env, &json)?;
    // A failed read must never look like an empty set of saved artwork.
    let data = serde_json::from_str(&raw)
        .map_err(|_| jni::errors::Error::ParseFailed("launcher preferences".into()))?;
    Ok(Prefs::new(data))
}
fn editor<'a>(
    env: &mut Env<'a>,
    ctx: &JObject,
    name: &str,
    changes: &[(&str, &Value)],
) -> Result<JObject<'a>> {
    let target = file(env, ctx, name)?;
    let edit = call!(
        env,
        &target,
        "edit",
        "()Landroid/content/SharedPreferences$Editor;"
    )?
    .l()?;
    for &(key, value) in changes {
        env.with_local_frame(8, |env| put(env, &edit, name, key, value))?;
    }
    Ok(edit)
}
pub fn write(env: &mut Env, ctx: &JObject, name: &str, prefs: &mut Prefs) -> Result<()> {
    prefs.flush(|changes| {
        let edit = editor(env, ctx, name, changes)?;
        call!(env, &edit, "apply", "()V")?;
        Ok(())
    })
}
// Only used on the document worker. Never retire the preceding copy
// while the preferences that point to its replacement are still queued.
pub fn commit(env: &mut Env, ctx: &JObject, name: &str, prefs: &mut Prefs) -> anyhow::Result<()> {
    prefs.flush(|changes| {
        let edit = editor(env, ctx, name, changes)?;
        anyhow::ensure!(
            call!(env, &edit, "commit", "()Z")?.z()?,
            "Could not save media preferences"
        );
        Ok(())
    })
}

// Preserve the Java types used by installed releases. In particular a stored
// Long cannot be read back through SharedPreferences.getInt.
fn int_preference(file: &str, key: &str, value: i64) -> bool {
    if i32::try_from(value).is_err() {
        return false;
    }
    match file {
        "sets" => key != "matchTime",
        "earned" => !matches!(key, "progressTime" | "time"),
        _ => key.starts_with("manualPage/") || key == "nowPlaying.bootCount",
    }
}

fn put(env: &mut Env, edit: &JObject, file: &str, name: &str, value: &Value) -> Result<()> {
    let key = env.new_string(name)?;
    match value {
        Value::Bool(flag) => {
            call!(
                env,
                edit,
                "putBoolean",
                "(Ljava/lang/String;Z)Landroid/content/SharedPreferences$Editor;",
                obj(&key),
                Bool(*flag)
            )?;
        }
        Value::Number(n) => {
            let number = n.as_i64().unwrap_or_default();
            if int_preference(file, name, number) {
                call!(
                    env,
                    edit,
                    "putInt",
                    "(Ljava/lang/String;I)Landroid/content/SharedPreferences$Editor;",
                    obj(&key),
                    Int(number as i32)
                )?;
            } else {
                call!(
                    env,
                    edit,
                    "putLong",
                    "(Ljava/lang/String;J)Landroid/content/SharedPreferences$Editor;",
                    obj(&key),
                    Long(number)
                )?;
            }
        }
        Value::Null => {
            call!(
                env,
                edit,
                "remove",
                "(Ljava/lang/String;)Landroid/content/SharedPreferences$Editor;",
                obj(&key)
            )?;
        }
        other => {
            let text = match other {
                Value::String(raw) => env.new_string(raw)?,
                _ => env.new_string(other.to_string())?,
            };
            call!(
                env,
                edit,
                "putString",
                "(Ljava/lang/String;Ljava/lang/String;)Landroid/content/SharedPreferences$Editor;",
                obj(&key),
                obj(&text)
            )?;
        }
    }
    Ok(())
}

fn path(env: &mut Env, file: &JObject) -> Result<PathBuf> {
    let absolute = call!(env, file, "getAbsolutePath", "()Ljava/lang/String;")?.l()?;
    Ok(string(env, absolute)?.into())
}
pub fn file_access(env: &mut Env) -> bool {
    maybe(env, |env| {
        static_call!(
            env,
            "android/os/Environment",
            "isExternalStorageManager",
            "()Z"
        )?
        .z()
    })
    .unwrap_or(false)
}
pub fn storage(env: &mut Env, ctx: &JObject) -> Result<Storage> {
    let private = call!(env, ctx, "getFilesDir", "()Ljava/io/File;")?.l()?;
    let cache = call!(env, ctx, "getCacheDir", "()Ljava/io/File;")?.l()?;
    let mut storage = Storage {
        private: path(env, &private)?,
        cache: path(env, &cache)?,
        ..Default::default()
    };
    let svc = service(env, ctx, "storage")?;
    let list = call!(env, &svc, "getStorageVolumes", "()Ljava/util/List;")?.l()?;
    let list = env.cast_local::<JList>(list)?;
    for i in 0..list.size(env)? {
        if let Some(volume) = env.with_local_frame(8, |env| -> Result<Option<Volume>> {
            let v = list.get(env, i)?;
            let dir = call!(env, &v, "getDirectory", "()Ljava/io/File;")?.l()?;
            if dir.is_null() {
                return Ok(None);
            }
            let removable = !call!(env, &v, "isPrimary", "()Z")?.z()?;
            let uuid = call!(env, &v, "getUuid", "()Ljava/lang/String;")?.l()?;
            Ok(Some(Volume {
                path: path(env, &dir)?,
                removable,
                id: string(env, uuid)?,
            }))
        })? {
            storage.volumes.push(volume);
        }
    }
    storage.volumes.sort_by_key(|v| !v.removable);
    storage.frontend = maybe(env, |env| {
        let pkg = env.new_string("org.es_de.frontend")?;
        let pm = package_manager(env, ctx)?;
        let info = call!(
            env,
            &pm,
            "getApplicationInfo",
            "(Ljava/lang/String;I)Landroid/content/pm/ApplicationInfo;",
            obj(&pkg),
            Int(0)
        )?
        .l()?;
        let apk = field!(env, &info, "sourceDir", "Ljava/lang/String;")?.l()?;
        Ok(PathBuf::from(string(env, apk)?))
    });
    Ok(storage)
}
pub fn apps(env: &mut Env, ctx: &JObject, package: Option<&str>) -> Result<Vec<Launchable>> {
    let own = app_id(env, ctx)?;
    let pm = package_manager(env, ctx)?;
    let mut query = crate::players::intent::Intent::action(crate::players::intent::MAIN);
    query
        .categories
        .push("android.intent.category.LAUNCHER".into());
    query.package = package.unwrap_or_default().into();
    let query = super::launch::intent(env, ctx, &query)?;
    let list = call!(
        env,
        &pm,
        "queryIntentActivities",
        "(Landroid/content/Intent;I)Ljava/util/List;",
        obj(&query),
        Int(0)
    )?
    .l()?;
    let list = env.cast_local::<JList>(list)?;
    let mut apps = Vec::new();
    for i in 0..list.size(env)? {
        let entry = env.with_local_frame(16, |env| -> Result<Option<Launchable>> {
            let info = list.get(env, i)?;
            let activity = field!(
                env,
                &info,
                "activityInfo",
                "Landroid/content/pm/ActivityInfo;"
            )?
            .l()?;
            if activity.is_null() || !field!(env, &activity, "exported", "Z")?.z()? {
                return Ok(None);
            }
            let package = field!(env, &activity, "packageName", "Ljava/lang/String;")?.l()?;
            let package = string(env, package)?;
            if package == own {
                return Ok(None);
            }
            let name = field!(env, &activity, "name", "Ljava/lang/String;")?.l()?;
            let class = string(env, name)?;
            let label = call!(
                env,
                &info,
                "loadLabel",
                "(Landroid/content/pm/PackageManager;)Ljava/lang/CharSequence;",
                obj(&pm)
            )?
            .l()?;
            Ok(Some(Launchable {
                package,
                class,
                title: text(env, &label)?,
            }))
        });
        match entry {
            Ok(Some(e)) => apps.push(e),
            Ok(None) => {}
            Err(_) => clear(env),
        }
    }
    Ok(apps)
}
fn installed_packages(env: &mut Env, pm: &JObject) -> Option<HashSet<String>> {
    maybe(env, |env| {
        let list = call!(
            env,
            pm,
            "getInstalledPackages",
            "(I)Ljava/util/List;",
            Int(0)
        )?
        .l()?;
        let list = env.cast_local::<JList>(list)?;
        let count = list.size(env)?;
        let mut pkgs = HashSet::with_capacity(count.max(0) as usize);
        for i in 0..count {
            env.with_local_frame(8, |env| -> Result<()> {
                let info = list.get(env, i)?;
                let name = field!(env, &info, "packageName", "Ljava/lang/String;")?.l()?;
                let pkg = string(env, name)?;
                if !pkg.is_empty() {
                    pkgs.insert(pkg);
                }
                Ok(())
            })?;
        }
        Ok(pkgs)
    })
}
pub fn installed(env: &mut Env, ctx: &JObject, catalog: &Catalog) -> Result<Installed> {
    let pm = package_manager(env, ctx)?;
    let present = installed_packages(env, &pm);
    let mut found = Installed::default();
    let targets: HashSet<_> = catalog
        .packages
        .values()
        .flatten()
        .filter_map(|s| Component::parse(s))
        .filter(|target| {
            present
                .as_ref()
                .is_none_or(|pkgs| pkgs.contains(&target.package))
        })
        .collect();
    for target in targets {
        let available = env.with_local_frame(10, |env| -> Result<bool> {
            let c = component(env, &target)?;
            let info = call!(
                env,
                &pm,
                "getActivityInfo",
                "(Landroid/content/ComponentName;I)Landroid/content/pm/ActivityInfo;",
                obj(&c),
                Int(0)
            )?
            .l()?;
            Ok(field!(env, &info, "exported", "Z")?.z()?
                && field!(env, &info, "enabled", "Z")?.z()?)
        });
        match available {
            Ok(true) => {
                found.0.insert(target);
            }
            Err(_) => clear(env),
            _ => {}
        }
    }
    Ok(found)
}
fn resolve_rom(env: &mut Env, context: &JObject, path: JString) -> Result<Option<PathBuf>> {
    if path.is_null() {
        return Ok(None);
    }
    let path = PathBuf::from(path.try_to_string(env)?);
    let prefs = prefs(env, context, PREFS)?;
    Ok(storage(env, context)?.game_file(&prefs, &path))
}
pub fn rom_open<'a>(
    env: &mut Env<'a>,
    context: &JObject,
    path: JString,
    mode: JString,
) -> Result<JObject<'a>> {
    const MODE_READ_ONLY: i32 = 0x10000000;
    if mode.is_null() || mode.try_to_string(env)? != "r" {
        return Ok(JObject::null());
    }
    let Some(rom) = resolve_rom(env, context, path)? else {
        return Ok(JObject::null());
    };
    let path = env.new_string(rom.to_string_lossy())?;
    let file = new!(env, "java/io/File", "(Ljava/lang/String;)V", obj(&path))?;
    static_call!(
        env,
        "android/os/ParcelFileDescriptor",
        "open",
        "(Ljava/io/File;I)Landroid/os/ParcelFileDescriptor;",
        obj(&file),
        Int(MODE_READ_ONLY)
    )?
    .l()
}

pub fn rom_query<'a>(
    env: &mut Env<'a>,
    context: &JObject,
    path: JString,
    columns: JObjectArray<JString>,
) -> Result<JObject<'a>> {
    let Some(rom) = resolve_rom(env, context, path)? else {
        return Ok(JObject::null());
    };
    let mut keys = vec![];
    if !columns.is_null() {
        for i in 0..columns.len(env)? {
            let value = columns.get_element(env, i)?;
            let key = string(env, value.into())?;
            if matches!(key.as_str(), "_display_name" | "_size") {
                keys.push(key);
            }
        }
    } else {
        keys.extend(["_display_name".into(), "_size".into()]);
    }
    let names = super::launch::strings(env, &keys)?;
    let cursor = new!(
        env,
        "android/database/MatrixCursor",
        "([Ljava/lang/String;I)V",
        obj(&names),
        Int(1)
    )?;
    let row = call!(
        env,
        &cursor,
        "newRow",
        "()Landroid/database/MatrixCursor$RowBuilder;"
    )?
    .l()?;
    for key in keys {
        let value = if key == "_size" {
            let size = rom.metadata().map_or(0, |m| m.len() as i64);
            static_call!(
                env,
                "java/lang/Long",
                "valueOf",
                "(J)Ljava/lang/Long;",
                Long(size)
            )?
            .l()?
        } else {
            env.new_string(files::name(&rom))?.into()
        };
        call!(
            env,
            &row,
            "add",
            "(Ljava/lang/Object;)Landroid/database/MatrixCursor$RowBuilder;",
            obj(&value)
        )?;
    }
    Ok(cursor)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn preferences_keep_their_android_value_type_even_for_small_timestamps() {
        for (file, key) in [
            ("sets", "matchTime"),
            ("earned", "time"),
            ("earned", "progressTime"),
            ("kirakira", "plays/game"),
            ("kirakira", "play/game"),
        ] {
            assert!(!int_preference(file, key, 1));
        }
        for (file, key) in [
            ("sets", "rom:gba/Test.gba"),
            ("earned", "game/31"),
            ("earned", "total"),
            ("kirakira", "manualPage/game"),
            ("kirakira", "nowPlaying.bootCount"),
        ] {
            assert!(int_preference(file, key, 5));
            assert!(!int_preference(file, key, i64::MAX));
        }
    }
}

pub fn icon_packs(env: &mut Env, ctx: &JObject) -> Result<Vec<(String, String)>> {
    let pm = package_manager(env, ctx)?;
    let mut packs = Vec::new();
    for action in [
        "org.adw.launcher.THEMES",
        "com.novalauncher.THEME",
        "com.anddoes.launcher.THEME",
    ] {
        let query = crate::players::intent::Intent::action(action);
        let intent = super::launch::intent(env, ctx, &query)?;
        let list = call!(
            env,
            &pm,
            "queryIntentActivities",
            "(Landroid/content/Intent;I)Ljava/util/List;",
            obj(&intent),
            Int(0)
        )?
        .l()?;
        let list = env.cast_local::<JList>(list)?;
        for i in 0..list.size(env)? {
            let pack = env.with_local_frame(16, |env| -> Result<(String, String)> {
                let info = list.get(env, i)?;
                let activity = field!(
                    env,
                    &info,
                    "activityInfo",
                    "Landroid/content/pm/ActivityInfo;"
                )?
                .l()?;
                let pkg = field!(env, &activity, "packageName", "Ljava/lang/String;")?.l()?;
                let label = call!(
                    env,
                    &info,
                    "loadLabel",
                    "(Landroid/content/pm/PackageManager;)Ljava/lang/CharSequence;",
                    obj(&pm)
                )?
                .l()?;
                Ok((string(env, pkg)?, text(env, &label)?))
            });
            match pack {
                Ok(p) if !packs.iter().any(|(id, _)| id == &p.0) => packs.push(p),
                Err(_) => clear(env),
                _ => {}
            }
        }
    }
    packs.sort_by(|a, b| a.1.to_lowercase().cmp(&b.1.to_lowercase()));
    Ok(packs)
}
