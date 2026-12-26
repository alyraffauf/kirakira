//! Scoped Android streams. Bound reads independently of provider-reported
//! lengths and close handles on both success and error.
use super::*;
use anyhow::{Result as IoResult, ensure};
use jni::JValue::Int;

pub fn close(env: &mut Env, stream: &JObject) -> Result<()> {
    if !stream.is_null() {
        call!(env, stream, "close", "()V")?;
    }
    Ok(())
}
fn finish_stream<T>(result: IoResult<T>, closed: Result<()>) -> IoResult<T> {
    let value = result?;
    closed?;
    Ok(value)
}
pub(super) fn use_stream<T>(
    env: &mut Env,
    stream: &JObject,
    work: impl FnOnce(&mut Env) -> IoResult<T>,
) -> IoResult<T> {
    ensure!(!stream.is_null(), "Unable to open stream");
    let result = work(env);
    let thrown = if result.is_err() && env.exception_check() {
        let thrown = env.exception_occurred();
        env.exception_clear();
        thrown
    } else {
        None
    };
    let closed = close(env, stream);
    if result.is_err() {
        clear(env);
        if let Some(exception) = thrown {
            let _ = env.throw(exception);
        }
    }
    finish_stream(result, closed)
}
pub fn read(env: &mut Env, stream: &JObject, limit: usize) -> IoResult<Vec<u8>> {
    use_stream(env, stream, |env| {
        match read_while(env, stream, limit, || true)? {
            Read::Bytes(bytes) => Ok(bytes),
            Read::TooLarge => anyhow::bail!("File too large"),
            _ => anyhow::bail!("Incomplete read"),
        }
    })
}
pub enum Read {
    Bytes(Vec<u8>),
    TooLarge,
    Cancelled,
    Invalid,
}
/// The caller owns the stream and can inspect a pending Java exception before closing it.
pub fn read_while(
    env: &mut Env,
    stream: &JObject,
    limit: usize,
    active: impl Fn() -> bool,
) -> Result<Read> {
    let mut chunk = vec![0i8; 32 * 1024];
    let buffer = env.new_byte_array(chunk.len())?;
    let mut bytes = Vec::new();
    loop {
        if !active() {
            return Ok(Read::Cancelled);
        }
        let n = call!(env, stream, "read", "([B)I", obj(&buffer))?.i()?;
        if n < 0 {
            break;
        }
        let n = n as usize;
        if n == 0 || n > chunk.len() {
            return Ok(Read::Invalid);
        }
        if n > limit.saturating_sub(bytes.len()) {
            return Ok(Read::TooLarge);
        }
        buffer.get_region(env, 0, &mut chunk[..n])?;
        bytes.extend(chunk[..n].iter().map(|&b| b as u8));
    }
    Ok(Read::Bytes(bytes))
}
pub fn write(env: &mut Env, stream: &JObject, bytes: &[u8]) -> IoResult<()> {
    use_stream(env, stream, |env| {
        let data = env.byte_array_from_slice(bytes)?;
        call!(env, stream, "write", "([B)V", obj(&data))?;
        Ok(())
    })
}
fn display_name(env: &mut Env, resolver: &JObject, uri: &JObject) -> Result<String> {
    let projection = launch::strings(env, &["_display_name".into()])?;
    let cursor = call!(
        env,
        resolver,
        "query",
        "(Landroid/net/Uri;[Ljava/lang/String;Ljava/lang/String;[Ljava/lang/String;Ljava/lang/String;)Landroid/database/Cursor;",
        obj(uri),
        obj(&projection),
        obj(&JObject::null()),
        obj(&JObject::null()),
        obj(&JObject::null())
    )?.l()?;
    if cursor.is_null() {
        return Ok(String::new());
    }
    let name = maybe(env, |env| {
        if !call!(env, &cursor, "moveToFirst", "()Z")?.z()? {
            return Ok(String::new());
        }
        let value = call!(env, &cursor, "getString", "(I)Ljava/lang/String;", Int(0))?.l()?;
        string(env, value)
    });
    close(env, &cursor)?;
    Ok(name.unwrap_or_default())
}
pub fn name(env: &mut Env, resolver: &JObject, uri: &JObject) -> String {
    if let Some(name) = maybe(env, |env| display_name(env, resolver, uri)).filter(|s| !s.is_empty())
    {
        return name;
    }
    maybe(env, |env| {
        let value = call!(env, uri, "getLastPathSegment", "()Ljava/lang/String;")?.l()?;
        string(env, value)
    })
    .unwrap_or_default()
}
pub fn path(
    env: &mut Env,
    uri: &JObject,
    storage: &crate::library::storage::Storage,
    folder: bool,
) -> Result<Option<std::path::PathBuf>> {
    let authority = call!(env, uri, "getAuthority", "()Ljava/lang/String;")?.l()?;
    if string(env, authority)? != "com.android.externalstorage.documents" {
        return Ok(None);
    }
    let doc = if folder {
        static_call!(
            env,
            "android/provider/DocumentsContract",
            "getTreeDocumentId",
            "(Landroid/net/Uri;)Ljava/lang/String;",
            obj(uri)
        )?
    } else {
        static_call!(
            env,
            "android/provider/DocumentsContract",
            "getDocumentId",
            "(Landroid/net/Uri;)Ljava/lang/String;",
            obj(uri)
        )?
    }
    .l()?;
    Ok(storage.document(&string(env, doc)?, folder))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn finish_stream_preserves_primary_error_when_close_also_fails() {
        let primary = finish_stream::<()>(
            Err(anyhow::anyhow!("read failed")),
            Err(jni::errors::Error::JavaException),
        );
        assert_eq!(primary.unwrap_err().to_string(), "read failed");

        let close_only = finish_stream(Ok(42), Err(jni::errors::Error::JavaException));
        assert!(matches!(
            close_only.unwrap_err().downcast_ref::<jni::errors::Error>(),
            Some(jni::errors::Error::JavaException)
        ));

        assert_eq!(finish_stream(Ok(42), Ok(())).unwrap(), 42);
    }
}
