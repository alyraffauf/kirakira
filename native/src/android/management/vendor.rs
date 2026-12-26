//! The factory game service on supported AYN and Retroid devices accepts
//! a short invocation and returns no process streams. Stage only an app-
//! selected operation under the app's private cache, with bounded output.
use super::*;
use std::{
    fs::{self, File, OpenOptions},
    io::{Read, Write},
    os::unix::fs::OpenOptionsExt,
    path::Path,
    sync::{
        Once,
        atomic::{AtomicU64, Ordering},
    },
};

fn model(identity: &str) -> Option<&'static str> {
    let mut ayn = false;
    for name in identity.split(|c: char| !c.is_ascii_alphanumeric()) {
        if name.eq_ignore_ascii_case("retroid") {
            return Some("Retroid");
        }
        ayn |= name.eq_ignore_ascii_case("ayn");
    }
    ayn.then_some("AYN")
}
pub fn identify(env: &mut Env) -> Option<&'static str> {
    let names = maybe(env, |env| {
        let make = constant!(
            env,
            "android/os/Build",
            "MANUFACTURER",
            "Ljava/lang/String;"
        )?
        .l()?;
        let model = constant!(env, "android/os/Build", "MODEL", "Ljava/lang/String;")?.l()?;
        let brand = constant!(env, "android/os/Build", "BRAND", "Ljava/lang/String;")?.l()?;
        Ok(format!(
            "{} {} {}",
            string(env, make)?,
            string(env, model)?,
            string(env, brand)?
        ))
    })?;
    model(&names)
}
fn token(s: &str) -> bool {
    !s.is_empty()
        && s.bytes()
            .all(|b| b.is_ascii_alphanumeric() || b"@%_+=:,./-~".contains(&b))
}
const FILES: [&str; 4] = ["request", "output", "error", "status"];

fn remove_staging(dir: &Path) {
    for name in FILES {
        let _ = fs::remove_file(dir.join(name));
    }
    let _ = fs::remove_dir(dir);
}

fn is_staging_dir(name: &str) -> bool {
    let mut parts = name.split('-');
    let digits = |part: Option<&str>| {
        part.is_some_and(|p| !p.is_empty() && p.bytes().all(|b| b.is_ascii_digit()))
    };
    digits(parts.next()) && digits(parts.next()) && digits(parts.next()) && parts.next().is_none()
}

pub(super) fn sweep_once(cache: &Path) {
    static SWEPT: Once = Once::new();
    // Runs in `management::status` before any vendor `Connection` can exist,
    // so every staging directory found here is leftover from a prior process.
    SWEPT.call_once(|| sweep(cache));
}

fn sweep(cache: &Path) {
    let folder = cache.join("game-control");
    if !fs::symlink_metadata(&folder).is_ok_and(|meta| meta.is_dir()) {
        return;
    }
    let Ok(entries) = fs::read_dir(&folder) else {
        return;
    };
    for entry in entries.flatten() {
        if !entry.file_type().is_ok_and(|kind| kind.is_dir()) {
            continue;
        }
        let name = entry.file_name();
        if name.to_str().is_some_and(is_staging_dir) {
            remove_staging(&entry.path());
        }
    }
}

struct Files(PathBuf);
impl Drop for Files {
    fn drop(&mut self) {
        remove_staging(&self.0);
    }
}
impl Files {
    fn new(cache: &Path) -> Option<Self> {
        static SEQUENCE: AtomicU64 = AtomicU64::new(0);
        let folder = cache.join("game-control");
        fs::create_dir_all(&folder).ok()?;
        // Android may alias the app's cache directory. The child must still
        // be a real directory inside that cache.
        if !fs::symlink_metadata(&folder).ok()?.is_dir() {
            return None;
        }
        let unique = format!(
            "{}-{}-{}",
            std::process::id(),
            wall(),
            SEQUENCE.fetch_add(1, Ordering::Relaxed)
        );
        let dir = folder.join(unique);
        fs::create_dir(&dir).ok()?;
        let files = Self(dir);
        for name in ["output", "error", "status"] {
            files.create(name)?;
        }
        Some(files)
    }
    fn create(&self, name: &str) -> Option<File> {
        OpenOptions::new()
            .write(true)
            .create_new(true)
            .mode(0o600)
            .open(self.0.join(name))
            .ok()
    }
    fn read(&self, name: &str, limit: usize) -> Option<String> {
        let mut data = vec![];
        File::open(self.0.join(name))
            .ok()?
            .take(limit as u64 + 1)
            .read_to_end(&mut data)
            .ok()?;
        (data.len() <= limit).then(|| String::from_utf8_lossy(&data).into_owned())
    }
}
pub(super) fn execute(
    env: &mut Env,
    binder: &service::Binder,
    op: &Operation<'_>,
    app: &App,
) -> Option<String> {
    let arguments = op.arguments(app)?;
    if !arguments.iter().all(|arg| token(arg)) {
        return None;
    }
    let files = Files::new(&app.cache)?;
    let path = files.0.to_str()?;
    let request = format!("/system/bin/sh {path}/request");
    if !token(path) || request.len() > 279 {
        return None;
    }
    let mut file = files.create("request")?;
    writeln!(file, "cd {path} || exit 1").ok()?;
    writeln!(
        file,
        "/system/bin/timeout {} {} >output 2>error",
        op.timeout().as_secs() + 1,
        arguments.join(" ")
    )
    .ok()?;
    writeln!(file, "echo $? >status").ok()?;
    drop(file);
    // A command timeout cannot unblock a wedged Binder transaction.
    static SERVICE: jobs::TimedCalls = jobs::TimedCalls::new("game-service");
    let binder = binder.clone();
    SERVICE.run(env, op.timeout() + Duration::from_secs(2), move |env| {
        service::ipc(
            env,
            &binder,
            "",
            0,
            |env, data| {
                let args = launch::strings(env, &[request, "0".into()])?;
                call!(
                    env,
                    data,
                    "writeStringArray",
                    "([Ljava/lang/String;)V",
                    obj(&args)
                )?;
                Ok(())
            },
            |_, _| Ok(()),
        )
    })?;
    if files.read("status", 8)?.trim() != "0" {
        return None;
    }
    files.read("output", MAX_OUTPUT)
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn require_explicit_vendor_identity_and_plain_arguments() {
        assert_eq!(model("AYN Odin-2"), Some("AYN"));
        assert_eq!(model("Retroid_Pocket 5"), Some("Retroid"));
        assert_eq!(model("PAYNE Retroidclone"), None);
        for arg in [
            "",
            "test game",
            "a;b",
            "a|b",
            "a'b",
            "$(test)",
            "a\nb",
            "../\x60test\x60",
        ] {
            assert!(!token(arg));
        }
        assert!(token("-Djava.class.path=/data/app/~~abc/base.apk"));
    }
    #[test]
    fn accepts_an_aliased_cache_but_not_a_redirected_game_control_directory() {
        use std::os::unix::fs::symlink;
        let temp = tempfile::tempdir().unwrap();
        let cache = temp.path().join("cache");
        let alias = temp.path().join("alias");
        fs::create_dir(&cache).unwrap();
        symlink(&cache, &alias).unwrap();
        assert!(Files::new(&alias).is_some());
        let folder = cache.join("game-control");
        fs::remove_dir(&folder).unwrap();
        symlink(temp.path(), folder).unwrap();
        assert!(Files::new(&alias).is_none());
    }
    #[test]
    fn each_call_has_its_own_bounded_and_cleaned_results() {
        let temp = tempfile::tempdir().unwrap();
        let root = temp.path().canonicalize().unwrap();
        let a = Files::new(&root).unwrap();
        let b = Files::new(&root).unwrap();
        assert_ne!(a.0, b.0);
        fs::write(a.0.join("output"), b"abcdef").unwrap();
        assert!(a.read("output", 4).is_none());
        assert_eq!(a.read("output", 6).as_deref(), Some("abcdef"));
        let folder = a.0.clone();
        drop(a);
        assert!(!folder.exists());
        assert!(b.0.is_dir());
    }
    #[test]
    fn sweep_removes_only_stale_staging_directories() {
        use std::os::unix::fs::symlink;
        let temp = tempfile::tempdir().unwrap();
        let root = temp.path().canonicalize().unwrap();
        let folder = root.join("game-control");
        fs::create_dir(&folder).unwrap();

        let stale = folder.join("99999-1700000000-0");
        fs::create_dir(&stale).unwrap();
        for name in FILES {
            fs::write(stale.join(name), b"x").unwrap();
        }
        let unrelated = folder.join("keep-me");
        fs::create_dir(&unrelated).unwrap();
        let outside = temp.path().join("outside");
        let outside_nested = outside.join("77777-1700000003-0");
        fs::create_dir_all(&outside_nested).unwrap();
        fs::write(outside.join("status"), b"keep").unwrap();
        fs::write(outside_nested.join("status"), b"keep").unwrap();
        let link = folder.join("88888-1700000002-0");
        symlink(&outside, &link).unwrap();

        sweep(&root);
        assert!(!stale.exists());
        assert!(unrelated.is_dir());
        assert!(outside.join("status").is_file());
        assert!(outside_nested.join("status").is_file());
        assert!(fs::symlink_metadata(&link).is_ok());

        let redirected = temp.path().join("redirected");
        fs::create_dir(&redirected).unwrap();
        symlink(&outside, redirected.join("game-control")).unwrap();
        sweep(&redirected);
        assert!(outside_nested.join("status").is_file());
    }
}
