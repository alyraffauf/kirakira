//! Bounded HTTPS through Android's networking stack. Request data (including
//! some providers' query arguments) must never escape into logs or toasts.
use super::*;
use crate::services::net::{self, Cancel, Client, Error, Provider, Request};
use jni::JValue::{Bool, Int};
use std::{
    sync::Mutex,
    time::{Duration, Instant},
};

const CONNECT_TIMEOUT_MS: i32 = 10_000;
const READ_TIMEOUT_MS: i32 = 15_000;
const MEDIA_READ_TIMEOUT_MS: i32 = 20_000;
const TOTAL_REQUEST_TIMEOUT_MS: u64 = 30_000;
// Artwork and RetroAchievements responses can reach 8 and 32 MiB respectively.
const LARGE_REQUEST_TIMEOUT_MS: u64 = 60_000;

struct Deadline {
    cancel: Cancel,
    end: Instant,
}
impl Deadline {
    fn remaining(&self) -> net::Result<Duration> {
        check_budget(
            &self.cancel,
            self.end.saturating_duration_since(Instant::now()),
        )
    }
}

fn check_budget(cancel: &Cancel, left: Duration) -> net::Result<Duration> {
    cancel.check()?;
    if left.is_zero() {
        Err(Error::Timeout)
    } else {
        Ok(left)
    }
}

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

struct Rate {
    next: Option<Instant>,
    limited: Option<Instant>,
}
struct ProviderLimits {
    rate: Mutex<Rate>,
    calls: jobs::TimedCalls,
}

impl ProviderLimits {
    const fn new() -> Self {
        Self {
            rate: Mutex::new(Rate {
                next: None,
                limited: None,
            }),
            // A blocked JNI call can outlive its deadline. Leave room for one
            // such call alongside both online workers for this provider.
            calls: jobs::TimedCalls::with_capacity("https", 3),
        }
    }
}

fn limits_for(provider: Provider) -> &'static ProviderLimits {
    static RELEASES: ProviderLimits = ProviderLimits::new();
    static RETRO: ProviderLimits = ProviderLimits::new();
    static STEAM: ProviderLimits = ProviderLimits::new();
    static SCREEN: ProviderLimits = ProviderLimits::new();
    match provider {
        Provider::Releases => &RELEASES,
        Provider::Retro => &RETRO,
        Provider::Steam => &STEAM,
        Provider::Screen => &SCREEN,
    }
}
fn pace(service: Provider, deadline: &Deadline) -> net::Result<()> {
    loop {
        let remaining = deadline.remaining()?;
        let delay = {
            let mut rate = limits_for(service)
                .rate
                .lock()
                .unwrap_or_else(|e| e.into_inner());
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
        deadline.cancel.wait(delay.min(remaining))?;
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
        let total_ms = if request.media || request.provider == Provider::Retro {
            LARGE_REQUEST_TIMEOUT_MS
        } else {
            TOTAL_REQUEST_TIMEOUT_MS
        };
        let end = Instant::now() + Duration::from_millis(total_ms);
        let deadline = Deadline {
            cancel: self.cancel.clone(),
            end,
        };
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
        let url = request.url.to_owned();
        let bearer = request.bearer.map(str::to_owned);
        let media = request.media;
        let result = limits_for(provider)
            .calls
            .run(self.env, deadline.remaining()?, move |env| {
                let request = Request {
                    provider,
                    url: &url,
                    bearer: bearer.as_deref(),
                    media,
                };
                Some(fetch(env, request, &agent, &deadline))
            });
        check_budget(&self.cancel, end.saturating_duration_since(Instant::now()))?;
        result.unwrap_or(Err(Error::Offline))
    }
}

fn fetch(
    env: &mut Env,
    request: Request,
    agent: &str,
    deadline: &Deadline,
) -> net::Result<Vec<u8>> {
    let provider = request.provider;
    let mut url = std::borrow::Cow::Borrowed(request.url);
    for hop in 0..=3 {
        pace(provider, deadline)?;
        let result = env
            .with_local_frame(48, |env| -> Result<_> {
                Ok(exchange(env, &url, agent, &request, deadline))
            })
            .unwrap_or_else(|_| {
                clear(env);
                Err(Error::Offline)
            });
        deadline.remaining()?;
        match result {
            Ok(Response::Bytes(data)) => return Ok(data),
            Ok(Response::Redirect(next))
                if hop < 3 && request.media && provider.permits(&next, true) =>
            {
                url = next.into()
            }
            Ok(Response::Redirect(_)) => return Err(Error::Insecure),
            Err(Error::Limited(ms)) => {
                let mut rate = limits_for(provider)
                    .rate
                    .lock()
                    .unwrap_or_else(|e| e.into_inner());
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
    deadline: &Deadline,
) -> net::Result<Response> {
    // Android treats zero as infinite, including a sub-millisecond remainder.
    let remaining_ms = deadline.remaining()?.as_millis().clamp(1, i32::MAX as u128) as i32;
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
        call!(
            env,
            &conn,
            "setConnectTimeout",
            "(I)V",
            Int(CONNECT_TIMEOUT_MS.min(remaining_ms))
        )?;
        let read = if r.media || r.provider == Provider::Retro {
            MEDIA_READ_TIMEOUT_MS
        } else {
            READ_TIMEOUT_MS
        };
        call!(
            env,
            &conn,
            "setReadTimeout",
            "(I)V",
            Int(read.min(remaining_ms))
        )?;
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
        if let Err(error) = deadline.remaining() {
            return Ok(Err(error));
        }
        let code = call!(env, &conn, "getResponseCode", "()I")?.i()?;
        if let Err(error) = deadline.remaining() {
            return Ok(Err(error));
        }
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
        let data = io::read_while(env, &stream, r.limit(), || deadline.remaining().is_ok())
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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cancellation_takes_precedence_over_an_exhausted_request_budget() {
        let cancel = Cancel::default();
        let last = Duration::from_nanos(1);
        assert_eq!(check_budget(&cancel, last), Ok(last));
        assert_eq!(check_budget(&cancel, Duration::ZERO), Err(Error::Timeout));
        cancel.cancel();
        assert_eq!(check_budget(&cancel, Duration::ZERO), Err(Error::Cancelled));
    }
}
