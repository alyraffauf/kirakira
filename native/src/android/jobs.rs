//! Send only owned Rust data and global references between threads. Running
//! the closure from an Android Runnable supplies the application class loader.
use super::*;
use jni::{
    JValue::{Int, Long},
    objects::Global,
};
use std::{
    collections::HashMap,
    sync::{
        Arc, LazyLock, Mutex, OnceLock,
        atomic::{AtomicI64, AtomicUsize, Ordering},
        mpsc,
    },
    time::Duration,
};
type Task = Box<dyn FnOnce(&mut Env) -> Result<()> + Send>;
static NEXT: AtomicI64 = AtomicI64::new(1);
static JOBS: LazyLock<Mutex<HashMap<i64, Task>>> = LazyLock::new(Default::default);
fn discard(id: i64) -> Option<Task> {
    JOBS.lock().unwrap_or_else(|e| e.into_inner()).remove(&id)
}
fn submitted(id: i64, sent: Result<bool>) -> Result<()> {
    if matches!(sent, Ok(true)) {
        return Ok(());
    }
    discard(id);
    sent?;
    Err(jni::errors::Error::JniCall(jni::errors::JniError::Unknown))
}

/// Only the queued work owns the strong reference. Dropping a rejected
/// worker or main-thread callback releases the flag on either thread.
#[derive(Default)]
pub struct InFlight(std::sync::Weak<()>);
impl InFlight {
    pub fn active(&self) -> bool {
        self.0.strong_count() != 0
    }
    pub fn start(&mut self) -> Arc<()> {
        let ticket = Arc::new(());
        self.0 = Arc::downgrade(&ticket);
        ticket
    }
}

pub fn run(env: &mut Env, id: i64) {
    if let Some(task) = discard(id)
        && let Err(error) = task(env)
    {
        report(env, &format!("Job: {error}"));
    }
}
#[derive(Clone)]
pub struct Queue {
    target: Arc<Global<JObject<'static>>>,
    main: bool,
}
pub(super) fn main_handler<'a>(env: &mut Env<'a>) -> Result<JObject<'a>> {
    let looper = static_call!(
        env,
        "android/os/Looper",
        "getMainLooper",
        "()Landroid/os/Looper;"
    )?
    .l()?;
    new!(
        env,
        "android/os/Handler",
        "(Landroid/os/Looper;)V",
        obj(&looper)
    )
}

/// Keep related side effects in submission order even when Android
/// replaces the Activity that submitted them.
pub struct Serial(OnceLock<Queue>);
impl Serial {
    pub const fn new() -> Self {
        Self(OnceLock::new())
    }
    pub fn post(
        &'static self,
        env: &mut Env,
        task: impl FnOnce(&mut Env) -> Result<()> + Send + 'static,
    ) -> Result<()> {
        let queue = match self.0.get() {
            Some(queue) => queue,
            None => {
                let worker = Queue::worker(env, 1)?;
                if let Err(loser) = self.0.set(worker) {
                    loser.close(env);
                }
                self.0.get().expect("serial queue initialized")
            }
        };
        queue.post(env, task)
    }
}

/// A wedged Android service must not hold a serial worker indefinitely.
/// A timed-out call keeps its slot until it actually exits.
pub struct TimedCalls {
    name: &'static str,
    running: AtomicUsize,
    capacity: usize,
}
pub(super) struct Permit(&'static TimedCalls);

impl Drop for Permit {
    fn drop(&mut self) {
        self.0.running.fetch_sub(1, Ordering::Release);
    }
}

impl TimedCalls {
    pub const fn new(name: &'static str) -> Self {
        Self::with_capacity(name, 2)
    }

    pub const fn with_capacity(name: &'static str, capacity: usize) -> Self {
        Self {
            name,
            capacity,
            running: AtomicUsize::new(0),
        }
    }

    pub fn run<T: Send + 'static>(
        &'static self,
        env: &mut Env,
        limit: Duration,
        work: impl FnOnce(&mut Env) -> Option<T> + Send + 'static,
    ) -> Option<T> {
        let vm = env.get_java_vm().ok()?;
        self.wait(limit, move || {
            vm.attach_current_thread(|env| -> Result<_> {
                let result = work(env);
                clear(env);
                Ok(result)
            })
            .ok()
            .flatten()
        })
    }

    pub(super) fn acquire(&'static self) -> Option<Permit> {
        self.running
            .fetch_update(Ordering::AcqRel, Ordering::Acquire, |n| {
                (n < self.capacity).then_some(n + 1)
            })
            .ok()?;
        Some(Permit(self))
    }

    fn wait<T: Send + 'static>(
        &'static self,
        limit: Duration,
        work: impl FnOnce() -> Option<T> + Send + 'static,
    ) -> Option<T> {
        let start = std::time::Instant::now();
        let guard = self.acquire()?;
        let (tx, rx) = mpsc::sync_channel(1);
        std::thread::Builder::new()
            .name(self.name.into())
            .spawn(move || {
                let result = work();
                drop(guard);
                let _ = tx.send(result);
            })
            .ok()?;
        rx.recv_timeout(limit.saturating_sub(start.elapsed()))
            .ok()?
    }
}

impl Queue {
    pub fn ensure_worker<'a>(
        slot: &'a mut Option<Self>,
        env: &mut Env,
        count: i32,
    ) -> Result<&'a Self> {
        Ok(match slot {
            Some(queue) => queue,
            None => slot.insert(Self::worker(env, count)?),
        })
    }

    pub fn main(env: &mut Env) -> Result<Self> {
        let handler = main_handler(env)?;
        Ok(Self {
            target: Arc::new(env.new_global_ref(handler)?),
            main: true,
        })
    }
    pub fn worker(env: &mut Env, count: i32) -> Result<Self> {
        // The default AbortPolicy throws on overflow or shutdown. delay then
        // removes the rejected closure and its global references from JOBS.
        const CAPACITY: i32 = 128;
        let queue = new!(
            env,
            "java/util/concurrent/ArrayBlockingQueue",
            "(I)V",
            Int(CAPACITY)
        )?;
        let unit = constant!(
            env,
            "java/util/concurrent/TimeUnit",
            "SECONDS",
            "Ljava/util/concurrent/TimeUnit;"
        )?
        .l()?;
        let executor = new!(
            env,
            "java/util/concurrent/ThreadPoolExecutor",
            "(IIJLjava/util/concurrent/TimeUnit;Ljava/util/concurrent/BlockingQueue;)V",
            Int(count),
            Int(count),
            Long(0),
            obj(&unit),
            obj(&queue)
        )?;
        Ok(Self {
            target: Arc::new(env.new_global_ref(executor)?),
            main: false,
        })
    }
    pub fn post(
        &self,
        env: &mut Env,
        f: impl FnOnce(&mut Env) -> Result<()> + Send + 'static,
    ) -> Result<()> {
        self.delay(env, 0, f)
    }
    pub fn delay(
        &self,
        env: &mut Env,
        delay: i64,
        f: impl FnOnce(&mut Env) -> Result<()> + Send + 'static,
    ) -> Result<()> {
        let id = NEXT.fetch_add(1, Ordering::Relaxed);
        let runnable = new!(env, "town/aly/kirakira/Job", "(J)V", Long(id))?;
        JOBS.lock()
            .unwrap_or_else(|e| e.into_inner())
            .insert(id, Box::new(f));
        let sent = if self.main {
            call!(
                env,
                &**self.target,
                "postDelayed",
                "(Ljava/lang/Runnable;J)Z",
                obj(&runnable),
                Long(delay)
            )
            .and_then(|r| r.z())
        } else {
            call!(
                env,
                &**self.target,
                "execute",
                "(Ljava/lang/Runnable;)V",
                obj(&runnable)
            )
            .map(|_| true)
        };
        if sent.is_err() {
            clear(env);
        }
        submitted(id, sent)
    }
    pub fn close(&self, env: &mut Env) {
        if !self.main {
            let _ = call!(env, &**self.target, "shutdown", "()V");
            clear(env);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn rejected_jobs_release_their_ticket_and_preserve_jni_errors() {
        let mut pending = InFlight::default();
        for sent in [Ok(false), Err(jni::errors::Error::JavaException), Ok(true)] {
            let id = NEXT.fetch_add(1, Ordering::Relaxed);
            let ticket = pending.start();
            JOBS.lock().unwrap().insert(
                id,
                Box::new(move |_| {
                    drop(ticket);
                    Ok(())
                }),
            );
            assert!(pending.active());
            let accepted = matches!(sent, Ok(true));
            let exception = sent.is_err();
            let result = submitted(id, sent);
            assert_eq!(result.is_ok(), accepted);
            assert_eq!(
                matches!(result, Err(jni::errors::Error::JavaException)),
                exception
            );
            assert_eq!(pending.active(), accepted);
            assert_eq!(discard(id).is_some(), accepted);
            assert!(!pending.active());
        }
    }

    #[test]
    fn stalled_replies_cannot_hold_the_launcher_or_spawn_unbounded_threads() {
        static CALLS: TimedCalls = TimedCalls::new("test");
        let (release, wait) = mpsc::channel();
        let (other, second) = mpsc::channel();
        let short = Duration::ZERO;
        assert_eq!(CALLS.wait(short, move || wait.recv().ok()), None);
        assert_eq!(CALLS.wait(short, move || second.recv().ok()), None);
        assert_eq!(CALLS.wait(short, || Some(())), None);
        assert_eq!(CALLS.running.load(Ordering::Acquire), 2);
        release.send(()).unwrap();
        other.send(()).unwrap();
    }
}
