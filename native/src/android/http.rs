//! Bounded HTTPS through Android's networking stack. Request data (including
//! some providers' query arguments) must never escape into logs or toasts.
use super::*;
use crate::services::net::{self, Cancel, Client, Error, Provider, Request};
use jni::JValue::{Bool, Int};
use std::{
    sync::Mutex,
    time::{Duration, Instant},
};

pub struct Http<'a, 'b> {
    pub env: &'a mut Env<'b>,
    pub cancel: Cancel,
    version: String,
}
impl<'a, 'b> Http<'a, 'b> {
    pub fn new(env: &'a mut Env<'b>, version: &str, cancel: Cancel) -> Self {
        let clean: String = version
            .chars()
            .filter(char::is_ascii_graphic)
            .take(100)
            .collect();
        Self {
            env,
            cancel,
            version: if clean.is_empty() {
                "unknown".into()
            } else {
                clean
            },
        }
    }
}

#[derive(Default)]
struct Rate {
    next: Option<Instant>,
    limited: Option<Instant>,
}
fn rate_for(provider: Provider) -> &'static Mutex<Rate> {
    use std::sync::LazyLock;
    static RELEASES: LazyLock<Mutex<Rate>> = LazyLock::new(Default::default);
    static RETRO: LazyLock<Mutex<Rate>> = LazyLock::new(Default::default);
    static STEAM: LazyLock<Mutex<Rate>> = LazyLock::new(Default::default);
    static SCREEN: LazyLock<Mutex<Rate>> = LazyLock::new(Default::default);
    match provider {
        Provider::Releases => &RELEASES,
        Provider::Retro => &RETRO,
        Provider::Steam => &STEAM,
        Provider::Screen => &SCREEN,
    }
}
fn pace(service: Provider, cancel: &Cancel) -> net::Result<()> {
    loop {
        cancel.check()?;
        let delay = {
            let mut rate = rate_for(service).lock().unwrap_or_else(|e| e.into_inner());
            let now = Instant::now();
            if let Some(until) = rate.limited
                && until > now
            {
                return Err(Error::Limited((until - now).as_millis().max(1) as u64));
            }
            if let Some(next) = rate.next
                && next > now
            {
                next - now
            } else {
                rate.next = Some(now + service.spacing());
                return Ok(());
            }
        };
        cancel.wait(delay)?;
    }
}

enum Response {
    Bytes(Vec<u8>),
    Redirect(String),
}
impl Client for Http<'_, '_> {
    fn get(&mut self, request: Request<'_>) -> net::Result<Vec<u8>> {
        if !request.valid() {
            return Err(Error::Insecure);
        }
        let provider = request.provider;
        let agent = format!(
            "KiraKira/{}{}",
            self.version,
            if provider == Provider::Releases {
                ""
            } else {
                " (Android handheld frontend)"
            }
        );
        let mut url = request.url.to_string();
        for hop in 0..=3 {
            pace(provider, &self.cancel)?;
            let result = self
                .env
                .with_local_frame(48, |env| -> Result<_> {
                    Ok(exchange(env, &url, &agent, &request, &self.cancel))
                })
                .unwrap_or_else(|_| {
                    clear(self.env);
                    Err(Error::Offline)
                });
            self.cancel.check()?;
            match result {
                Ok(Response::Bytes(data)) => return Ok(data),
                Ok(Response::Redirect(next))
                    if hop < 3 && request.media && provider.permits(&next, true) =>
                {
                    url = next
                }
                Ok(Response::Redirect(_)) => return Err(Error::Insecure),
                Err(Error::Limited(ms)) => {
                    let mut rate = rate_for(provider).lock().unwrap_or_else(|e| e.into_inner());
                    rate.limited = rate
                        .limited
                        .max(Some(Instant::now() + Duration::from_millis(ms)));
                    return Err(Error::Limited(ms));
                }
                Err(e) => return Err(e),
            }
        }
        Err(Error::Invalid)
    }
}
fn failure(env: &mut Env) -> Error {
    if env.exception_check() {
        let thrown = env.exception_occurred();
        env.exception_clear();
        if let Some(exception) = thrown {
            if env
                .is_instance_of(&exception, jni::jni_str!("java/net/SocketTimeoutException"))
                .unwrap_or(false)
            {
                return Error::Timeout;
            }
            if env
                .is_instance_of(&exception, jni::jni_str!("javax/net/ssl/SSLException"))
                .unwrap_or(false)
            {
                return Error::Insecure;
            }
        }
        clear(env);
    }
    Error::Offline
}
fn header(env: &mut Env, connection: &JObject, name: &str) -> Result<String> {
    let key = env.new_string(name)?;
    let v = call!(
        env,
        connection,
        "getHeaderField",
        "(Ljava/lang/String;)Ljava/lang/String;",
        obj(&key)
    )?
    .l()?;
    string(env, v)
}
fn set(env: &mut Env, connection: &JObject, name: &str, value: &str) -> Result<()> {
    let (key, v) = (env.new_string(name)?, env.new_string(value)?);
    call!(
        env,
        connection,
        "setRequestProperty",
        "(Ljava/lang/String;Ljava/lang/String;)V",
        obj(&key),
        obj(&v)
    )?;
    Ok(())
}
fn open<'a>(env: &mut Env<'a>, url: &str) -> Result<(JObject<'a>, JObject<'a>)> {
    let s = env.new_string(url)?;
    let address = new!(env, "java/net/URL", "(Ljava/lang/String;)V", obj(&s))?;
    let conn = call!(
        env,
        &address,
        "openConnection",
        "()Ljava/net/URLConnection;"
    )?
    .l()?;
    Ok((address, conn))
}
fn exchange(
    env: &mut Env,
    url: &str,
    agent: &str,
    r: &Request,
    cancel: &Cancel,
) -> net::Result<Response> {
    let (address, conn) = open(env, url).map_err(|_| failure(env))?;
    let result = (|| -> Result<net::Result<Response>> {
        if !env.is_instance_of(&conn, jni::jni_str!("javax/net/ssl/HttpsURLConnection"))? {
            return Ok(Err(Error::Insecure));
        }
        call!(
            env,
            &conn,
            "setInstanceFollowRedirects",
            "(Z)V",
            Bool(false)
        )?;
        call!(env, &conn, "setUseCaches", "(Z)V", Bool(false))?;
        call!(env, &conn, "setConnectTimeout", "(I)V", Int(10_000))?;
        let read = if r.media || r.provider == Provider::Retro {
            20_000
        } else {
            15_000
        };
        call!(env, &conn, "setReadTimeout", "(I)V", Int(read))?;
        set(env, &conn, "User-Agent", agent)?;
        if r.provider == Provider::Releases {
            set(env, &conn, "Accept", "application/vnd.github+json")?;
            set(env, &conn, "X-GitHub-Api-Version", "2022-11-28")?;
        } else {
            set(env, &conn, "Accept", "application/json, image/*")?;
        }
        if let Some(key) = r.bearer {
            set(env, &conn, "Authorization", &format!("Bearer {key}"))?;
        }
        if cancel.cancelled() {
            return Ok(Err(Error::Cancelled));
        }
        let code = call!(env, &conn, "getResponseCode", "()I")?.i()?;
        if r.media && matches!(code, 301 | 302 | 303 | 307 | 308) {
            let loc = header(env, &conn, "Location")?;
            if loc.trim().is_empty() {
                return Ok(Err(Error::Invalid));
            }
            let value = env.new_string(loc.trim())?;
            let resolved = new!(
                env,
                "java/net/URL",
                "(Ljava/net/URL;Ljava/lang/String;)V",
                obj(&address),
                obj(&value)
            )?;
            return Ok(Ok(Response::Redirect(text(env, &resolved)?)));
        }
        if code != 200 {
            let retry = header(env, &conn, "Retry-After")?;
            let remaining = header(env, &conn, "X-RateLimit-Remaining")?;
            if let Err(e) = net::status(r.provider, code, &retry, &remaining, wall()) {
                return Ok(Err(e));
            }
        }
        if call!(env, &conn, "getContentLengthLong", "()J")?.j()? > r.limit() as i64 {
            return Ok(Err(Error::TooLarge));
        }
        let stream = call!(env, &conn, "getInputStream", "()Ljava/io/InputStream;")?.l()?;
        let data = io::read_while(env, &stream, r.limit(), || !cancel.cancelled())
            .map_err(|_| failure(env));
        let closed = io::close(env, &stream).map_err(|_| failure(env));
        Ok(match data {
            Ok(io::Read::Bytes(bytes)) => closed.map(|_| Response::Bytes(bytes)),
            Ok(io::Read::TooLarge) => Err(Error::TooLarge),
            Ok(io::Read::Cancelled) => Err(Error::Cancelled),
            Ok(io::Read::Invalid) => Err(Error::Invalid),
            Err(e) => Err(e),
        })
    })()
    .unwrap_or_else(|_| Err(failure(env)));
    maybe(env, |env| call!(env, &conn, "disconnect", "()V").map(drop));
    result
}
