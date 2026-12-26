//! KiraKira only contacts these services on the user's request. Requests can
//! carry credentials, so neither URLs nor raw transport errors are printable.
use std::{
    sync::{Arc, Condvar, Mutex},
    time::Duration,
};

pub const ENDPOINT: &str = "https://api.github.com/repos/alyraffauf/kirakira/releases/latest";

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Provider {
    Releases,
    Retro,
    Steam,
    Screen,
}

impl Provider {
    pub fn name(self) -> &'static str {
        match self {
            Self::Releases => "GitHub",
            Self::Retro => "RetroAchievements",
            Self::Steam => "SteamGridDB",
            Self::Screen => "ScreenScraper",
        }
    }
    pub fn spacing(self) -> Duration {
        Duration::from_millis(match self {
            Self::Releases => 0,
            Self::Retro => 1250,
            Self::Steam => 350,
            Self::Screen => 1200,
        })
    }
    pub fn permits(self, url: &str, media: bool) -> bool {
        let Some((host, path)) = https(url) else {
            return false;
        };
        if media {
            let domain = match self {
                Self::Steam => "steamgriddb.com",
                Self::Screen => "screenscraper.fr",
                _ => return false,
            };
            let host = host.to_ascii_lowercase();
            return host == domain || host.strip_suffix(domain).is_some_and(|s| s.ends_with('.'));
        }
        match self {
            Self::Releases => url == ENDPOINT,
            Self::Retro => host == "retroachievements.org" && path.starts_with("API/API_"),
            Self::Steam => host == "www.steamgriddb.com" && path.starts_with("api/v2/"),
            Self::Screen => host == "api.screenscraper.fr" && path.starts_with("api2/"),
        }
    }
}

/// Split an absolute, ASCII-host HTTPS endpoint before passing it to Android.
/// Avoid accepting userinfo, escaped authorities or implicit port changes.
pub fn https(url: &str) -> Option<(&str, &str)> {
    if url.contains(['\\', '#']) || url.chars().any(|c| c.is_whitespace() || c.is_control()) {
        return None;
    }
    let (scheme, body) = url.split_once("://")?;
    if !scheme.eq_ignore_ascii_case("https") {
        return None;
    }
    let (authority, path) = body.split_once('/').unwrap_or((body, ""));
    let host = authority.strip_suffix(":443").unwrap_or(authority);
    if host.is_empty()
        || host.len() > 253
        || host.split('.').any(|s| {
            s.is_empty()
                || s.len() > 63
                || s.starts_with('-')
                || s.ends_with('-')
                || !s.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-')
        })
    {
        return None;
    }
    Some((host, path))
}

#[derive(Default)]
struct Cancellation {
    cancelled: Mutex<bool>,
    wake: Condvar,
}
#[derive(Default, Clone)]
pub struct Cancel(Arc<Cancellation>);
impl Cancel {
    pub fn cancel(&self) {
        *self.0.cancelled.lock().unwrap() = true;
        self.0.wake.notify_all();
    }
    pub fn cancelled(&self) -> bool {
        *self.0.cancelled.lock().unwrap()
    }
    pub fn check(&self) -> Result<()> {
        if self.cancelled() {
            Err(Error::Cancelled)
        } else {
            Ok(())
        }
    }
    pub fn same(&self, other: &Self) -> bool {
        Arc::ptr_eq(&self.0, &other.0)
    }
    pub fn wait(&self, duration: Duration) -> Result<()> {
        let guard = self.0.cancelled.lock().unwrap();
        let (cancelled, _) = self
            .0
            .wake
            .wait_timeout_while(guard, duration, |flag| !*flag)
            .unwrap();
        if *cancelled {
            Err(Error::Cancelled)
        } else {
            Ok(())
        }
    }
}
pub(super) fn retry<T>(cancel: &Cancel, mut work: impl FnMut() -> Result<T>) -> Result<T> {
    let mut wait = 1500;
    for attempt in 0..3 {
        cancel.check()?;
        let result = work();
        if attempt == 2 {
            return result;
        }
        let delay = match result {
            Err(Error::Limited(n)) if n <= 10_000 => n,
            Err(Error::Unavailable(n)) if !(400..500).contains(&n) => {
                let ms = wait;
                wait *= 2;
                ms
            }
            _ => return result,
        };
        cancel.wait(Duration::from_millis(delay))?;
    }
    unreachable!()
}
pub struct Request<'a> {
    pub provider: Provider,
    pub url: &'a str,
    pub bearer: Option<&'a str>,
    pub media: bool,
}
impl<'a> Request<'a> {
    pub fn api(provider: Provider, url: &'a str) -> Self {
        Self {
            provider,
            url,
            bearer: None,
            media: false,
        }
    }
    pub fn media(provider: Provider, url: &'a str) -> Self {
        Self {
            media: true,
            ..Self::api(provider, url)
        }
    }
    pub fn valid(&self) -> bool {
        self.provider.permits(self.url, self.media)
            && self.bearer.is_none_or(|s| {
                self.provider == Provider::Steam
                    && !self.media
                    && !s.is_empty()
                    && s.bytes().all(|b| b.is_ascii_graphic())
            })
    }
    pub fn limit(&self) -> usize {
        if self.media {
            return 8 * 1024 * 1024;
        }
        match self.provider {
            Provider::Releases => 512 * 1024,
            Provider::Retro => 32 * 1024 * 1024,
            _ => 4 * 1024 * 1024,
        }
    }
}
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Error {
    Cancelled,
    Denied,
    NotFound,
    Unavailable(i32),
    Limited(u64),
    Timeout,
    Offline,
    Insecure,
    Invalid,
    TooLarge,
    Storage,
    Credentials,
}
pub type Result<T> = std::result::Result<T, Error>;

pub fn status(provider: Provider, code: i32, retry: &str, remaining: &str, now: i64) -> Result<()> {
    let github = provider == Provider::Releases;
    let scraper = matches!(provider, Provider::Steam | Provider::Screen);
    match code {
        200 => Ok(()),
        404 if provider != Provider::Retro => Err(Error::NotFound),
        403 if github && (!retry.trim().is_empty() || remaining.trim() == "0") => {
            Err(Error::Limited(retry_ms(retry, now)))
        }
        401 | 403 if !github => Err(Error::Denied),
        429 => Err(Error::Limited(retry_ms(retry, now))),
        430 | 431 if scraper => Err(Error::Limited(retry_ms(retry, now))),
        n => Err(Error::Unavailable(n)),
    }
}
pub fn retry_ms(raw: &str, now: i64) -> u64 {
    let raw = raw.trim();
    let diff = raw
        .parse::<i64>()
        .map(|s| s.saturating_mul(1000))
        .ok()
        .or_else(|| {
            chrono::DateTime::parse_from_rfc2822(raw)
                .ok()
                .map(|t| t.timestamp_millis().saturating_sub(now))
        });
    diff.filter(|&n| n > 0)
        .map(|v| v.clamp(1_000, 3_600_000) as u64)
        .unwrap_or(60_000)
}
pub trait Client {
    fn get(&mut self, request: Request<'_>) -> Result<Vec<u8>>;
    fn json(&mut self, request: Request<'_>) -> Result<serde_json::Value> {
        let data = self.get(request)?;
        serde_json::from_slice(&data).map_err(|_| Error::Invalid)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn no_credentials_on_asset_requests_or_another_host() {
        let mut request = Request::media(Provider::Steam, "https://cdn.steamgriddb.com/hero.png");
        assert!(request.valid());
        request.bearer = Some("test");
        assert!(!request.valid());
        request.media = false;
        assert!(!request.valid());
        request.url = "https://www.steamgriddb.com/api/v2/games";
        assert!(request.valid());
        request.bearer = Some("line\nbreak");
        assert!(!request.valid());
    }
    #[test]
    fn every_redirect_must_stay_inside_the_provider() {
        for host in [
            "https://screenscraper.fr/title",
            "HTTPS://CDN.SCREENSCRAPER.FR:443/title",
        ] {
            assert!(Provider::Screen.permits(host, true));
            assert!(!Provider::Steam.permits(host, true));
        }
        for host in [
            "https://untrustedscreenscraper.fr/",
            "https://screenscraper.fr.e.test/",
            "http://screenscraper.fr/",
            "https://x@screenscraper.fr/",
            "https://screenscraper.fr:8080/",
            "https://a\\@screenscraper.fr/",
            "https://a%2escreenscraper.fr/",
            "https://screenscraper.fr/#x",
        ] {
            assert!(!Provider::Screen.permits(host, true));
        }
    }
    #[test]
    fn providers_disagree_on_rate_limit_statuses() {
        for n in [429, 430, 431] {
            assert_eq!(
                status(Provider::Steam, n, "5", "", 0),
                Err(Error::Limited(5000))
            );
        }
        assert_eq!(
            status(Provider::Retro, 431, "", "", 0),
            Err(Error::Unavailable(431))
        );
        assert_eq!(status(Provider::Retro, 403, "", "0", 0), Err(Error::Denied));
        assert_eq!(
            status(Provider::Releases, 403, "", "0", 0),
            Err(Error::Limited(60_000))
        );
        assert_eq!(
            status(Provider::Releases, 403, "", "", 0),
            Err(Error::Unavailable(403))
        );
        assert_eq!(retry_ms("Thu, 01 Jan 1970 00:00:57 GMT", 0), 57_000);
        assert_eq!(retry_ms("0", 0), 60_000);
        assert_eq!(retry_ms("9223372036854775807", 0), 3_600_000);
    }
    #[test]
    fn cancellation_follows_a_job_across_threads() {
        let c = Cancel::default();
        let worker = c.clone();
        assert!(worker.same(&c));
        c.cancel();
        assert_eq!(worker.wait(Duration::from_secs(10)), Err(Error::Cancelled));
        assert!(!Cancel::default().cancelled());
    }
    #[test]
    fn cancellation_wakes_a_blocked_waiter() {
        use std::sync::mpsc::{RecvTimeoutError, channel};
        // Keep the waiter pending before cancellation. Retry if the scheduler
        // preempts the woken thread during the sub-millisecond deadline.
        for _ in 0..5 {
            let cancel = Cancel::default();
            let worker = cancel.clone();
            let (tx, rx) = channel();
            let waiter = std::thread::spawn(move || {
                tx.send(Ok(())).unwrap();
                tx.send(worker.wait(Duration::from_secs(1))).unwrap();
            });
            assert_eq!(rx.recv(), Ok(Ok(())));
            assert_eq!(
                rx.recv_timeout(Duration::from_millis(2)),
                Err(RecvTimeoutError::Timeout)
            );
            cancel.cancel();
            let result = rx.recv_timeout(Duration::from_micros(999));
            waiter.join().unwrap();
            if result == Ok(Err(Error::Cancelled)) {
                return;
            }
        }
        panic!("cancellation failed to wake a waiter within 1 ms");
    }
}
