//! Package and volume changes can arrive with Home stopped. Coalesce
//! bursts, refresh only the affected packages, and let a full scan win
//! over any incremental work using an old catalog.
use crate::android::{runtime::Runtime, *};
use jni::{JValue::Int, objects::Global};
use std::collections::HashSet;
type Owned = Global<JObject<'static>>;
#[derive(Default)]
pub struct Observers {
    packages: Option<Owned>,
    network: Option<Owned>,
    brightness: Option<Owned>,
    receivers: Vec<Owned>,
    changed: HashSet<String>,
    scan: bool,
    due: bool,
    busy: bool,
}
fn receiver(env: &mut Env, ctx: &JObject, id: i32, actions: &[&str], files: bool) -> Result<Owned> {
    let receiver = new!(env, "town/aly/kirakira/Receiver", "(I)V", Int(id))?;
    let filter = new!(env, "android/content/IntentFilter", "()V")?;
    for action in actions {
        let name = env.new_string(action)?;
        call!(
            env,
            &filter,
            "addAction",
            "(Ljava/lang/String;)V",
            obj(&name)
        )?;
    }
    if files {
        let scheme = env.new_string("file")?;
        call!(
            env,
            &filter,
            "addDataScheme",
            "(Ljava/lang/String;)V",
            obj(&scheme)
        )?;
    }
    call!(
        env,
        ctx,
        "registerReceiver",
        "(Landroid/content/BroadcastReceiver;Landroid/content/IntentFilter;I)Landroid/content/Intent;",
        obj(&receiver),
        obj(&filter),
        Int(4)
    )?;
    env.new_global_ref(receiver)
}
impl Observers {
    /// Observe the platform slider and vendor lower-display keys. Ignore
    /// a vendor's inaccessible URI without losing the other notifications.
    pub fn companion(env: &mut Env, ctx: &JObject, id: i32) -> Self {
        let brightness = maybe(env, |env| {
            let res = hardware::resolver(env, ctx)?;
            let handler = jobs::main_handler(env)?;
            let cb = new!(
                env,
                "town/aly/kirakira/Brightness",
                "(Landroid/os/Handler;I)V",
                obj(&handler),
                Int(id)
            )?;
            let mut registered = false;
            for key in std::iter::once("screen_brightness").chain(
                crate::launcher::companion::light::SECONDARY
                    .into_iter()
                    .map(|(key, _)| key),
            ) {
                if maybe(env, |env| {
                    let name = env.new_string(key)?;
                    let uri = static_call!(
                        env,
                        "android/provider/Settings$System",
                        "getUriFor",
                        "(Ljava/lang/String;)Landroid/net/Uri;",
                        obj(&name)
                    )?
                    .l()?;
                    call!(
                        env,
                        &res,
                        "registerContentObserver",
                        "(Landroid/net/Uri;ZLandroid/database/ContentObserver;)V",
                        obj(&uri),
                        JValue::Bool(false),
                        obj(&cb)
                    )?;
                    Ok(())
                })
                .is_some()
                {
                    registered = true;
                }
            }
            if registered {
                Ok(Some(env.new_global_ref(cb)?))
            } else {
                Ok(None)
            }
        })
        .flatten();
        Self {
            brightness,
            ..Default::default()
        }
    }
    pub fn new(env: &mut Env, ctx: &JObject, id: i32) -> Self {
        let mut this = Self::default();
        let media = [
            "android.intent.action.MEDIA_MOUNTED",
            "android.intent.action.MEDIA_UNMOUNTED",
            "android.intent.action.MEDIA_EJECT",
            "android.intent.action.MEDIA_REMOVED",
        ];
        let status = [
            "android.intent.action.TIME_SET",
            "android.intent.action.TIMEZONE_CHANGED",
            "android.intent.action.DATE_CHANGED",
            "android.intent.action.SCREEN_ON",
            "android.intent.action.SCREEN_OFF",
            "android.intent.action.BATTERY_CHANGED",
            "android.media.RINGER_MODE_CHANGED",
            "android.media.VOLUME_CHANGED_ACTION",
            "android.media.STREAM_MUTE_CHANGED_ACTION",
            "android.intent.action.HEADSET_PLUG",
            "android.intent.action.LOCALE_CHANGED",
            "android.intent.action.USER_PRESENT",
        ];
        for (actions, files) in [(&media[..], true), (&status[..], false)] {
            if let Some(r) = maybe(env, |env| receiver(env, ctx, id, actions, files)) {
                this.receivers.push(r);
            }
        }
        this.packages = maybe(env, |env| {
            let apps = service(env, ctx, "launcherapps")?;
            let cb = new!(env, "town/aly/kirakira/Packages", "(I)V", Int(id))?;
            call!(
                env,
                &apps,
                "registerCallback",
                "(Landroid/content/pm/LauncherApps$Callback;)V",
                obj(&cb)
            )?;
            env.new_global_ref(cb)
        });
        this.network = maybe(env, |env| {
            let cm = service(env, ctx, "connectivity")?;
            let cb = new!(env, "town/aly/kirakira/Connectivity", "(I)V", Int(id))?;
            let looper = static_call!(
                env,
                "android/os/Looper",
                "getMainLooper",
                "()Landroid/os/Looper;"
            )?
            .l()?;
            let handler = new!(
                env,
                "android/os/Handler",
                "(Landroid/os/Looper;)V",
                obj(&looper)
            )?;
            call!(
                env,
                &cm,
                "registerDefaultNetworkCallback",
                "(Landroid/net/ConnectivityManager$NetworkCallback;Landroid/os/Handler;)V",
                obj(&cb),
                obj(&handler)
            )?;
            env.new_global_ref(cb)
        });
        this
    }
    pub fn close(&mut self, env: &mut Env, ctx: &JObject) {
        if let Some(cb) = self.brightness.take() {
            maybe(env, |env| {
                let res = hardware::resolver(env, ctx)?;
                call!(
                    env,
                    &res,
                    "unregisterContentObserver",
                    "(Landroid/database/ContentObserver;)V",
                    obj(&*cb)
                )?;
                Ok(())
            });
        }
        if let Some(cb) = self.packages.take() {
            maybe(env, |env| {
                let svc = service(env, ctx, "launcherapps")?;
                call!(
                    env,
                    &svc,
                    "unregisterCallback",
                    "(Landroid/content/pm/LauncherApps$Callback;)V",
                    obj(&*cb)
                )?;
                Ok(())
            });
        }
        if let Some(cb) = self.network.take() {
            maybe(env, |env| {
                let svc = service(env, ctx, "connectivity")?;
                call!(
                    env,
                    &svc,
                    "unregisterNetworkCallback",
                    "(Landroid/net/ConnectivityManager$NetworkCallback;)V",
                    obj(&*cb)
                )?;
                Ok(())
            });
        }
        for receiver in self.receivers.drain(..) {
            maybe(env, |env| {
                call!(
                    env,
                    ctx,
                    "unregisterReceiver",
                    "(Landroid/content/BroadcastReceiver;)V",
                    obj(&*receiver)
                )?;
                Ok(())
            });
        }
    }
}
enum Refresh {
    Library,
    Packages(HashSet<String>),
}
impl Observers {
    fn rescan(&mut self) {
        self.scan = true;
        self.changed.clear();
    }
    fn package(&mut self, name: String) {
        if self.scan {
            return;
        }
        if name == "org.es_de.frontend" {
            self.rescan();
            return;
        }
        self.changed.insert(name);
        if self.changed.len() > 24 {
            self.rescan();
        }
    }
    fn schedule(&mut self) -> bool {
        if self.due || self.busy || (!self.scan && self.changed.is_empty()) {
            return false;
        }
        self.due = true;
        true
    }
    fn begin(&mut self, ready: bool) -> Option<Refresh> {
        self.due = false;
        if !ready {
            return None;
        }
        if std::mem::take(&mut self.scan) {
            return Some(Refresh::Library);
        }
        if self.changed.is_empty() {
            return None;
        }
        self.busy = true;
        Some(Refresh::Packages(std::mem::take(&mut self.changed)))
    }
    fn complete(&mut self, current: bool, changed: &HashSet<String>) -> bool {
        self.busy = false;
        if !current {
            for name in changed {
                self.package(name.clone());
            }
        }
        current
    }
}

impl Runtime {
    pub fn broadcast(&mut self, env: &mut Env, data: &JObject) -> Result<()> {
        let action = call!(env, data, "getAction", "()Ljava/lang/String;")?.l()?;
        let action = string(env, action)?;
        if action.starts_with("android.intent.action.MEDIA_") {
            self.observers.rescan();
            return self.refresh_packages(env);
        }
        if !self.visible {
            return Ok(());
        }
        if matches!(
            action.as_str(),
            "android.media.VOLUME_CHANGED_ACTION" | "android.media.STREAM_MUTE_CHANGED_ACTION"
        ) {
            hardware::audio(env, &self.activity, &mut self.h.hw)?;
            self.audio_generation = self.audio_generation.wrapping_add(1);
            self.redraw(env)
        } else {
            self.audio_state(env);
            self.sync_music(env);
            self.refresh_hardware(env)
        }
    }
    pub fn packages(
        &mut self,
        env: &mut Env,
        names: impl IntoIterator<Item = String>,
    ) -> Result<()> {
        for name in names {
            self.observers.package(name);
        }
        self.refresh_packages(env)
    }
    pub fn refresh_packages(&mut self, env: &mut Env) -> Result<()> {
        if !self.visible || self.h.reading || self.h.b.moving() || !self.observers.schedule() {
            return Ok(());
        }
        let id = self.id;
        self.main.delay(env, 285, move |env| {
            Runtime::with(env, id, (), |env, rt| {
                let ready = rt.visible && !rt.h.reading && !rt.h.b.moving();
                let changed = match rt.observers.begin(ready) {
                    None => return Ok(()),
                    Some(Refresh::Library) => return rt.scan(env),
                    Some(Refresh::Packages(names)) => names,
                };
                let version = rt.scan_generation;
                let ctx = rt.context.clone();
                let main = rt.main.clone();
                let catalog = rt.h.b.catalog();
                let prefs = rt.h.prefs.clone();
                let private = rt.h.storage.private.clone();
                rt.worker.post(env, move |env| {
                    let results = maybe(env, |env| {
                        let mut replacements = Vec::new();
                        for package in &changed {
                            let items = env.with_local_frame(24, |env| {
                                system::apps(env, &ctx, Some(package))
                            })?;
                            replacements
                                .extend(items.into_iter().map(|e| e.entry(&prefs, &private)));
                        }
                        let installed = system::installed(env, &ctx, &catalog)?;
                        Ok((replacements, installed))
                    });
                    main.post(env, move |env| {
                        Runtime::with(env, id, (), |env, rt| {
                            let current = version == rt.scan_generation && !rt.h.b.moving();
                            if !rt.observers.complete(current, &changed) {
                                return rt.changed(env);
                            }
                            if let Some((mut entries, installed)) = results {
                                if !prefs.snapshot().ptr_eq(&rt.h.prefs.snapshot()) {
                                    for e in &mut entries {
                                        e.restore(&rt.h.prefs);
                                    }
                                }
                                rt.h.installed = installed;
                                if rt.h.b.replace_apps(&changed, entries, &mut rt.h.prefs) {
                                    rt.clear_images(env);
                                    rt.sheets.close_missing_items(&rt.h);
                                    rt.h.refresh_layout();
                                }
                            } else {
                                rt.observers.rescan();
                            }
                            rt.changed(env)
                        })
                    })
                })
            })
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn deferred_changes_survive_rescan_and_package_bursts() {
        let mut queue = Observers::default();
        queue.package("net.clock".into());
        assert!(queue.schedule());
        assert!(queue.begin(false).is_none());
        queue.package("net.clock".into());
        assert!(queue.schedule());
        let Some(Refresh::Packages(names)) = queue.begin(true) else {
            panic!()
        };
        assert_eq!(names.len(), 1);
        queue.package("net.second".into());
        assert!(!queue.schedule());
        assert!(!queue.complete(false, &names));
        assert!(queue.schedule());
        let Some(Refresh::Packages(names)) = queue.begin(true) else {
            panic!()
        };
        assert_eq!(names.len(), 2);
        assert!(queue.complete(true, &names));
        assert!(!queue.schedule());
        for i in 0..25 {
            queue.package(format!("net.item{i}"));
        }
        assert!(queue.schedule());
        assert!(matches!(queue.begin(true), Some(Refresh::Library)));
        assert!(!queue.schedule());
        queue.package("org.es_de.frontend".into());
        assert!(queue.schedule());
        assert!(matches!(queue.begin(true), Some(Refresh::Library)));
    }
}
