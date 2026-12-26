//! Optional, user-facing Android game management. Never provide an interface
//! to run an arbitrary command. The same typed operations, current-profile
//! checks and package validation apply regardless of the Android provider.
use super::*;
use crate::{
    launcher::pages::Access,
    sessions::{
        now::{self, Session},
        tracking::{self, Snapshot},
    },
};
use std::{collections::HashSet, path::PathBuf, time::Duration};
mod process;
pub mod service;
pub mod tasks;
mod vendor;

const MAX_OUTPUT: usize = 512 * 1024;
#[derive(Clone)]
struct App {
    uid: i32,
    package: String,
    apk: String,
    cache: PathBuf,
}
impl App {
    fn read(env: &mut Env, ctx: &JObject) -> Result<Self> {
        let uid = static_call!(env, "android/os/Process", "myUid", "()I")?.i()?;
        let apk = call!(env, ctx, "getPackageCodePath", "()Ljava/lang/String;")?.l()?;
        let cache = call!(env, ctx, "getCacheDir", "()Ljava/io/File;")?.l()?;
        Ok(Self {
            uid,
            package: app_id(env, ctx)?,
            apk: string(env, apk)?,
            cache: PathBuf::from(text(env, &cache)?),
        })
    }
    fn user(&self) -> u32 {
        self.uid.max(0) as u32 / 100000
    }
}
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Quick {
    Screenshot,
    Sleep,
}

enum Operation<'a> {
    Processes,
    Tasks,
    Focus(&'a Session),
    Stop(&'a str),
    Quick(Quick),
}
impl Operation<'_> {
    fn timeout(&self) -> Duration {
        Duration::from_millis(if matches!(self, Self::Tasks | Self::Focus(_)) {
            4500
        } else {
            3500
        })
    }
    fn arguments(&self, app: &App) -> Option<Vec<String>> {
        let safe = |pkg: &str| {
            now::package(pkg) && pkg != now::SELF && pkg != app.package && pkg != service::MANAGER
        };
        if app.uid < 0 {
            return None;
        }
        let user = app.user().to_string();
        let args = match self {
            Self::Quick(key) => vec![
                "/system/bin/input",
                "keyevent",
                if *key == Quick::Screenshot {
                    "120"
                } else {
                    "223"
                },
            ],
            Self::Processes => vec!["/system/bin/ps", "-A", "-o", "UID,ARGS"],
            Self::Stop(pkg) if safe(pkg) => {
                vec!["/system/bin/am", "force-stop", "--user", &user, pkg]
            }
            Self::Stop(_) => return None,
            Self::Tasks | Self::Focus(_) => {
                if !app.apk.starts_with('/') || !app.apk.ends_with(".apk") {
                    return None;
                }
                let mut helper = vec![
                    "/system/bin/app_process".into(),
                    format!("-Djava.class.path={}", app.apk),
                    "/system/bin".into(),
                    "town.aly.kirakira.TaskSnapshotHelper".into(),
                    user,
                ];
                if let Self::Focus(s) = self {
                    let id = s.task_id()?;
                    if !safe(&s.pkg) {
                        return None;
                    }
                    helper.extend([id.to_string(), s.pkg.clone()]);
                }
                return Some(helper);
            }
        };
        Some(args.into_iter().map(str::to_owned).collect())
    }
}

#[derive(Clone)]
enum Provider {
    Shizuku,
    Handheld(&'static str),
}
#[derive(Clone)]
pub struct Connection {
    provider: Provider,
    binder: service::Binder,
    app: App,
}
impl Connection {
    pub fn name(&self) -> &'static str {
        match self.provider {
            Provider::Shizuku => "Shizuku",
            Provider::Handheld(vendor) => vendor,
        }
    }
    fn execute(&self, env: &mut Env, op: Operation<'_>) -> Option<String> {
        if !service::active(env, &self.binder) {
            return None;
        }
        match self.provider {
            Provider::Shizuku => process::execute(env, &self.binder, &op, &self.app),
            Provider::Handheld(_) => vendor::execute(env, &self.binder, &op, &self.app),
        }
    }
    pub fn alive(&self, env: &mut Env, packages: &HashSet<String>) -> Option<HashSet<String>> {
        if packages.is_empty() {
            return Some(HashSet::new());
        }
        let raw = self.execute(env, Operation::Processes)?;
        tracking::running(&raw, self.app.user(), packages)
    }
    pub fn stop(&self, env: &mut Env, pkg: &str) -> bool {
        self.execute(env, Operation::Stop(pkg)).is_some()
    }
    pub fn quick(&self, env: &mut Env, key: Quick) -> bool {
        self.execute(env, Operation::Quick(key)).is_some()
    }
    pub fn tasks(&self, env: &mut Env) -> Option<Snapshot> {
        Snapshot::parse(&self.execute(env, Operation::Tasks)?)
    }
    pub fn focus(&self, env: &mut Env, s: &Session) -> bool {
        self.execute(env, Operation::Focus(s)).is_some()
    }
}
fn manager_installed(env: &mut Env, ctx: &JObject) -> Result<bool> {
    let pm = call!(
        env,
        ctx,
        "getPackageManager",
        "()Landroid/content/pm/PackageManager;"
    )?
    .l()?;
    let name = env.new_string(service::MANAGER)?;
    let info = call!(
        env,
        &pm,
        "getApplicationInfo",
        "(Ljava/lang/String;I)Landroid/content/pm/ApplicationInfo;",
        obj(&name),
        jni::JValue::Int(0)
    )?
    .l()?;
    Ok(!info.is_null())
}
pub fn status(env: &mut Env, ctx: &JObject) -> (Access, Option<Connection>) {
    let Some(app) = maybe(env, |e| App::read(e, ctx)) else {
        return (Access::NotInstalled, None);
    };
    vendor::sweep_once(&app.cache);
    service::init_sui(env, ctx);
    let shizuku = service::current(env);
    let handheld = vendor::identify(env)
        .and_then(|name| service::lookup(env, "PServerBinder").map(|binder| (name, binder)));
    // Some granted services lack process support. Choose the transport
    // with a read-only probe when both exist, before any user action.
    if let Some(binder) = &shizuku
        && service::granted(env, binder)
        && (handheld.is_none()
            || process::execute(env, binder, &Operation::Processes, &app).is_some())
    {
        return (
            Access::Ready,
            Some(Connection {
                provider: Provider::Shizuku,
                binder: binder.clone(),
                app,
            }),
        );
    }
    if let Some((vendor, binder)) = handheld {
        return (
            Access::Ready,
            Some(Connection {
                provider: Provider::Handheld(vendor),
                binder,
                app,
            }),
        );
    }
    let state = if shizuku.is_some() {
        Access::Permission
    } else if maybe(env, |env| manager_installed(env, ctx)).unwrap_or_default() {
        Access::Stopped
    } else {
        Access::NotInstalled
    };
    (state, None)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn control_is_limited_to_the_current_user_and_valid_game_identifiers() {
        let mut app = App {
            uid: 1045123,
            package: "launcher.test".into(),
            apk: "/data/app/test/base.apk".into(),
            cache: PathBuf::new(),
        };
        for invalid in [
            now::SELF,
            "launcher.test",
            "",
            service::MANAGER,
            "android",
            "com.other;",
            "app.one --user all",
        ] {
            assert!(Operation::Stop(invalid).arguments(&app).is_none());
        }
        let args = Operation::Stop("org.game").arguments(&app).unwrap();
        assert_eq!(
            args,
            ["/system/bin/am", "force-stop", "--user", "10", "org.game"]
        );
        let mut s = Session {
            pkg: "org.game".into(),

            ..Default::default()
        };
        assert!(Operation::Focus(&s).arguments(&app).is_none());
        s.origin = crate::sessions::now::SessionOrigin::external(42, 0, 0);
        assert_eq!(
            &Operation::Focus(&s).arguments(&app).unwrap()[4..],
            ["10", "42", "org.game"]
        );
        app.uid = -1;
        assert!(Operation::Stop(&s.pkg).arguments(&app).is_none());
    }
}
