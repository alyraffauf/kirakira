//! Transport for the optional Shizuku grant. The only inputs are the
//! fixed game-management actions constructed in this module's parent.
use super::{service::*, *};
use jni::JValue::Long;
use std::{
    sync::{Arc, mpsc},
    thread,
    time::{Duration, Instant},
};

const NEW_PROCESS: i32 = 8;
const OUTPUT: i32 = 2;
const ERROR: i32 = 3;
const EXIT: i32 = 5;
const DESTROY: i32 = 6;
const ALIVE: i32 = 7;
const WAIT: i32 = 8;

fn stream(env: &mut Env, process: &JObject, op: i32) -> Option<Binder> {
    ipc(
        env,
        process,
        PROCESS,
        op,
        |_, _| Ok(()),
        |env, reply| {
            if read_int(env, reply)? == 0 {
                return Ok(None);
            }
            let creator = constant!(
                env,
                "android/os/ParcelFileDescriptor",
                "CREATOR",
                "Landroid/os/Parcelable$Creator;"
            )?
            .l()?;
            let fd = call!(
                env,
                &creator,
                "createFromParcel",
                "(Landroid/os/Parcel;)Ljava/lang/Object;",
                obj(reply)
            )?
            .l()?;
            let input = new!(
                env,
                "android/os/ParcelFileDescriptor$AutoCloseInputStream",
                "(Landroid/os/ParcelFileDescriptor;)V",
                obj(&fd)
            )?;
            Ok(Some(Arc::new(env.new_global_ref(input)?)))
        },
    )
    .flatten()
}
// Consume stderr to EOF even when it exceeds the stdout budget. Retain no bytes.
fn discard_stderr(env: &mut Env, input: &JObject) -> Result<()> {
    let buffer = env.new_byte_array(32 * 1024)?;
    while call!(env, input, "read", "([B)I", obj(&buffer))?.i()? > 0 {}
    Ok(())
}

fn drain<T: Send + 'static>(
    env: &mut Env,
    input: &Binder,
    permit: Arc<jobs::Permit>,
    read: impl FnOnce(&mut Env, &JObject) -> Option<T> + Send + 'static,
) -> Option<mpsc::Receiver<Option<T>>> {
    let (tx, rx) = mpsc::sync_channel(1);
    let vm = env.get_java_vm().ok()?;
    let source = input.clone();
    thread::Builder::new()
        .name("game-status".into())
        .spawn(move || {
            let result = vm
                .attach_current_thread(|env| -> Result<_> {
                    let data = read(env, &source);
                    clear(env);
                    Ok(data)
                })
                .ok()
                .flatten();
            drop(permit);
            let _ = tx.send(result);
        })
        .ok()?;
    Some(rx)
}
fn wait(env: &mut Env, process: &JObject, timeout: Duration) -> bool {
    let deadline = Instant::now() + timeout;
    if let Some(done) = ipc(
        env,
        process,
        PROCESS,
        WAIT,
        |env, p| {
            call!(
                env,
                p,
                "writeLong",
                "(J)V",
                Long(timeout.as_millis() as i64)
            )?;
            write_string(env, p, "MILLISECONDS")
        },
        read_int,
    ) {
        return done != 0;
    }
    while Instant::now() < deadline {
        match ipc(env, process, PROCESS, ALIVE, |_, _| Ok(()), read_int) {
            Some(0) => return true,
            Some(_) => thread::sleep(Duration::from_millis(35)),
            None => return false,
        }
    }
    false
}
pub(super) fn execute(
    env: &mut Env,
    remote: &JObject,
    op: &Operation<'_>,
    app: &App,
) -> Option<String> {
    let args = op.arguments(app)?;
    if !granted(env, remote) {
        return None;
    }
    // At most two commands with two readers each. A blocked read keeps
    // its command's permit even after the caller destroys the process.
    static READERS: jobs::TimedCalls = jobs::TimedCalls::with_capacity("game-status", 2);
    let readers = Arc::new(READERS.acquire()?);
    let proc = ipc(
        env,
        remote,
        SERVICE,
        NEW_PROCESS,
        |env, data| {
            let command = launch::strings(env, &args)?;
            call!(
                env,
                data,
                "writeStringArray",
                "([Ljava/lang/String;)V",
                obj(&command)
            )?;
            let nil = JObject::null();
            call!(
                env,
                data,
                "writeStringArray",
                "([Ljava/lang/String;)V",
                obj(&nil)
            )?;
            call!(env, data, "writeString", "(Ljava/lang/String;)V", obj(&nil))?;
            Ok(())
        },
        read_binder,
    )??;
    let out = stream(env, &proc, OUTPUT);
    let err = stream(env, &proc, ERROR);
    let text = (|| {
        let (out, err) = (out.as_ref()?, err.as_ref()?);
        let stdout = drain(env, out, readers.clone(), |env, stream| {
            io::read(env, stream, MAX_OUTPUT).ok()
        })?;
        let stderr = drain(env, err, readers.clone(), |env, stream| {
            discard_stderr(env, stream).ok()
        })?;
        if !wait(env, &proc, op.timeout()) {
            return None;
        }
        let status = ipc(env, &proc, PROCESS, EXIT, |_, _| Ok(()), read_int)?;
        if status != 0 {
            return None;
        }
        let data = stdout.recv_timeout(Duration::from_millis(600)).ok()??;
        let _ = stderr.recv_timeout(Duration::from_millis(600));
        Some(String::from_utf8_lossy(&data).into_owned())
    })();
    if text.is_none() {
        ipc(env, &proc, PROCESS, DESTROY, |_, _| Ok(()), |_, _| Ok(()));
    }
    for input in [out, err].into_iter().flatten() {
        maybe(env, |env| io::close(env, &input));
    }
    text
}
