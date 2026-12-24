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
        atomic::{AtomicU64, AtomicUsize, Ordering},
        mpsc,
    },
    thread,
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
struct Files(PathBuf);
impl Drop for Files {
    fn drop(&mut self) {
        for name in ["request", "output", "error", "status"] {
            let _ = fs::remove_file(self.0.join(name));
        }
        let _ = fs::remove_dir(&self.0);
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
// A command timeout cannot unblock a wedged Binder transaction. Keep
// the caller's deadline and bound the number of potentially stuck calls.
static CALLS: AtomicUsize = AtomicUsize::new(0);

struct Permit;
impl Drop for Permit {
    fn drop(&mut self) {
        CALLS.fetch_sub(1, Ordering::Release);
    }
}
fn bounded(timeout: Duration, call: impl FnOnce() -> Option<()> + Send + 'static) -> Option<()> {
    CALLS
        .fetch_update(Ordering::AcqRel, Ordering::Acquire, |n| {
            (n < 2).then_some(n + 1)
        })
        .ok()?;
    let guard = Permit;
    let (tx, rx) = mpsc::sync_channel(1);
    thread::Builder::new()
        .name("game-service".into())
        .spawn(move || {
            let result = call();
            drop(guard);
            let _ = tx.send(result);
        })
        .ok()?;
    rx.recv_timeout(timeout).ok()?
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
    let vm = env.get_java_vm().ok()?;
    let binder = binder.clone();
    bounded(op.timeout() + Duration::from_secs(2), move || {
        vm.attach_current_thread(|env| -> Result<_> {
            let result = service::ipc(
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
            );
            clear(env);
            Ok(result)
        })
        .ok()
        .flatten()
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
    fn stalled_replies_cannot_hold_the_launcher_or_spawn_unbounded_threads() {
        let (release, wait) = mpsc::channel();
        let (other, second) = mpsc::channel();
        let short = Duration::from_millis(20);
        assert_eq!(bounded(short, move || wait.recv().ok()), None);
        assert_eq!(bounded(short, move || second.recv().ok()), None);
        assert_eq!(bounded(short, || Some(())), None);
        assert_eq!(CALLS.load(Ordering::Acquire), 2);
        release.send(()).unwrap();
        other.send(()).unwrap();
    }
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
}
