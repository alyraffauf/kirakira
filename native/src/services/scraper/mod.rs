//! Private downloads sit below curated media and user overrides.
mod screen;
mod steam;
mod systems;
use crate::{library::media::Slot, services::net::Provider};
use serde_json::Value;

const SLOTS: [Slot; 3] = [Slot::Cover, Slot::Hero, Slot::Logo];
fn text(v: &Value) -> &str {
    v.as_str().unwrap_or_default().trim()
}
fn array(v: &Value) -> &[Value] {
    v.as_array().map(Vec::as_slice).unwrap_or(&[])
}
fn ext(value: &str) -> bool {
    matches!(
        value.to_ascii_lowercase().as_str(),
        "png" | "jpeg" | "jpg" | "webp"
    )
}
fn path_ext(url: &str) -> bool {
    url.split('?')
        .next()
        .unwrap_or_default()
        .rsplit_once('.')
        .is_some_and(|(_, suffix)| ext(suffix))
}
struct Candidate {
    url: String,
    provider: Provider,
}

use crate::{
    artwork::image,
    library::files,
    library::{
        entry::{Entry, Fields, Picture, SCRAPED_FIELDS},
        media,
    },
    services::{
        account::{self, Screen, query_value},
        net::{Cancel, Client, Error, Request, Result},
    },
};
use std::{
    path::{Path, PathBuf},
    time::Duration,
};

pub trait Service: Client {
    /// Obtain the actual static format from the platform decoder. A path or
    /// Content-Type supplied by a provider is only a candidate preference.
    fn decoded_mime(&mut self, bytes: &[u8]) -> Option<String>;
}

pub fn format(bytes: &[u8], mime: &str) -> Option<&'static str> {
    if !(12..=8 * 1024 * 1024).contains(&bytes.len()) {
        return None;
    }
    match mime {
        "image/png" if image::complete_png(bytes, 16384) => Some("png"),
        "image/jpeg" if bytes.starts_with(&[0xff, 0xd8]) && bytes.ends_with(&[0xff, 0xd9]) => {
            Some("jpg")
        }
        "image/webp" if &bytes[..4] == b"RIFF" && &bytes[8..12] == b"WEBP" => {
            let len = u32::from_le_bytes(bytes[4..8].try_into().ok()?) as usize;
            (12..=bytes.len() - 8).contains(&len).then_some("webp")
        }
        _ => None,
    }
}
fn current(e: &Entry, slot: Slot) -> Option<&Path> {
    match slot {
        Slot::Cover => e.art.cover.path.as_deref(),
        Slot::Hero => e.art.hero.path.as_deref(),
        Slot::Logo => e.art.logo.as_deref(),
    }
}
fn replaceable(path: Option<&Path>, private: &Path, manual: bool) -> bool {
    path.is_none_or(|p| manual && p.starts_with(private.join("scraped_media")))
}
pub fn missing(e: &Entry) -> bool {
    e.rom().is_some() && SLOTS.iter().any(|s| current(e, *s).is_none())
}
pub fn has_downloads(e: &Entry, private: &Path) -> bool {
    e.data().is_some_and(|g| !g.scraped.is_empty())
        || SLOTS
            .iter()
            .any(|s| current(e, *s).is_some_and(|p| p.starts_with(private.join("scraped_media"))))
}
#[derive(Default)]
pub struct Changes {
    pub images: Vec<(Slot, PathBuf)>,
    pub fields: Fields,
    pub warning: Option<String>,
}
impl Changes {
    pub fn updated(&self) -> bool {
        !self.images.is_empty() || !self.fields.is_empty()
    }
    pub fn apply(&self, e: &mut Entry, private: &Path) {
        self.apply_images(e, private);
        e.merge(self.fields.clone());
    }
    pub fn apply_images(&self, e: &mut Entry, private: &Path) {
        for (slot, path) in &self.images {
            let target = match slot {
                Slot::Cover => download_target(&mut e.art.cover, private),
                Slot::Hero => download_target(&mut e.art.hero, private),
                Slot::Logo => &mut e.art.logo,
            };
            if replaceable(target.as_deref(), private, true) {
                *target = Some(path.clone());
            }
        }
    }
}

// A custom image may have arrived during the request. Keep it visible and
// update the fallback if the download replaced the previous file format.
fn download_target<'a>(picture: &'a mut Picture, private: &Path) -> &'a mut Option<PathBuf> {
    if picture.custom(private) {
        &mut picture.fallback
    } else {
        &mut picture.path
    }
}

fn retry<T>(cancel: &Cancel, mut work: impl FnMut() -> Result<T>) -> Result<T> {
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
fn save(private: &Path, e: &Entry, slot: Slot, ext: &str, bytes: &[u8]) -> Result<PathBuf> {
    let target = media::downloaded(private, e.system_id(), slot, e.relative(), ext)
        .map_err(|_| Error::Storage)?;
    files::replace(&target, bytes).map_err(|_| Error::Storage)?;
    for alt in ["png", "jpg", "jpeg", "webp"] {
        if alt != ext {
            let _ = std::fs::remove_file(target.with_extension(alt));
        }
    }
    Ok(target)
}

fn lookup(
    client: &mut impl Service,
    e: &Entry,
    id: Option<&str>,
    key: &str,
    cancel: &Cancel,
) -> Result<Option<i64>> {
    if let Some(id) = id {
        match retry(cancel, || {
            account::steam(client, key, &format!("games/steam/{id}"))
        }) {
            Ok(data) => {
                if let Some(value) = steam::direct(&data) {
                    return Ok(Some(value));
                }
            }
            Err(Error::NotFound | Error::Invalid) => {}
            Err(e) => return Err(e),
        }
    }
    let query = steam::title(&e.title);
    if query.is_empty() {
        return Ok(None);
    }
    let path = format!(
        "search/autocomplete/{}",
        query_value(&query).replace('+', "%20")
    );
    Ok(steam::search(
        &retry(cancel, || account::steam(client, key, &path))?,
        &query,
    ))
}

#[derive(Default)]
pub struct Accounts {
    pub steam: Option<String>,
    pub screen: Option<Screen>,
    pub warning: Option<String>,
}
impl Accounts {
    pub fn empty(&self) -> bool {
        self.steam.is_none() && self.screen.is_none()
    }
    fn problem(&mut self, changes: &mut Changes, provider: Provider, error: Error) {
        let service = provider.name();
        let problem = match error {
            Error::Cancelled | Error::NotFound => return,
            Error::Denied => format!("{service} declined the credentials."),
            Error::Storage => "Could not save artwork or game details.".to_string(),
            Error::Limited(_) => format!("{service} rate limit reached. Try again later."),
            Error::Invalid | Error::TooLarge => {
                format!("Incomplete artwork or game data from {service}.")
            }
            _ => format!("Could not reach {service}."),
        };
        if matches!(error, Error::Denied | Error::Limited(10001..)) {
            self.warning.get_or_insert_with(|| problem.clone());
            if provider == Provider::Steam {
                self.steam = None
            } else {
                self.screen = None
            }
        }
        changes.warning.get_or_insert(problem);
    }
}
struct Work<'a, C> {
    service: &'a mut C,
    entry: &'a Entry,
    dir: &'a Path,
    cancel: &'a Cancel,
    need: Vec<Slot>,
    changes: Changes,
}
impl<C: Service> Work<'_, C> {
    fn download(&mut self, slot: Slot, media: Candidate) -> Result<()> {
        self.cancel.check()?;
        let outcome = retry(self.cancel, || {
            self.service.get(Request::media(media.provider, &media.url))
        });
        let bytes = match outcome {
            Ok(bytes) => bytes,
            Err(e @ (Error::Cancelled | Error::Limited(_))) => return Err(e),
            Err(_) => {
                self.changes.warning.get_or_insert_with(|| {
                    format!("Could not download artwork from {}.", media.provider.name())
                });
                return Ok(());
            }
        };
        self.cancel.check()?;
        let ext = self
            .service
            .decoded_mime(&bytes)
            .and_then(|mime| format(&bytes, &mime));
        let Some(ext) = ext else {
            self.changes.warning.get_or_insert_with(|| {
                format!(
                    "Downloaded artwork from {} was incomplete.",
                    media.provider.name()
                )
            });
            return Ok(());
        };
        self.cancel.check()?;
        let path = save(self.dir, self.entry, slot, ext, &bytes)?;
        self.changes.images.push((slot, path));
        self.need.retain(|&v| v != slot);
        Ok(())
    }
    fn steam(&mut self, id: Option<&str>, key: &str) -> Result<()> {
        if self.need.is_empty() {
            return Ok(());
        }
        let Some(game) = lookup(self.service, self.entry, id, key, self.cancel)? else {
            return Ok(());
        };
        for slot in self.need.clone() {
            let kind = match slot {
                Slot::Cover => "grids",
                Slot::Hero => "heroes",
                Slot::Logo => "logos",
            };
            let path = format!("{kind}/game/{game}?types=static");
            let data = match retry(self.cancel, || account::steam(self.service, key, &path)) {
                Err(Error::NotFound | Error::Invalid) => continue,
                result => result?,
            };
            if let Some(media) = steam::artwork(&data, slot) {
                self.download(slot, media)?;
            }
        }
        Ok(())
    }
    fn screen(&mut self, profile: &Screen) -> Result<()> {
        let e = self.entry;
        let rom = e.rom().ok_or(Error::Invalid)?;
        let id = systems::id(e.system_id());
        let len = rom
            .metadata()
            .ok()
            .filter(|m| m.is_file())
            .map_or(0, |m| m.len());
        let system_id = if id > 0 {
            id.to_string()
        } else {
            String::new()
        };
        let size = if len > 0 {
            len.to_string()
        } else {
            String::new()
        };
        let url = profile.url(
            "jeuInfos.php",
            &[
                ("systemeid", &system_id),
                ("romtype", "rom"),
                ("romnom", files::name(rom)),
                ("romtaille", &size),
            ],
        );
        let json = retry(self.cancel, || {
            self.service.json(Request::api(Provider::Screen, &url))
        })?;
        let game = &json["response"]["jeu"];
        if !game.is_object() {
            return Ok(());
        }
        self.cancel.check()?;
        let fields = screen::metadata(game);
        if !fields.is_empty() {
            if media::save_metadata(self.dir, e.system_id(), e.relative(), &fields).is_err() {
                self.changes
                    .warning
                    .get_or_insert_with(|| "Could not save game details.".into());
            } else if fields.iter().any(|(k, v)| {
                e.data()
                    .is_some_and(|g| g.fields.get(k).is_none_or(|s| s.trim().is_empty()))
                    && e.field(k) != v
            }) {
                self.changes.fields = fields;
            }
        }
        for slot in self.need.clone() {
            if let Some(media) = screen::artwork(game, slot) {
                self.download(slot, media)?;
            }
        }
        Ok(())
    }
}
pub struct Scrape<'a> {
    pub dir: &'a Path,
    pub entry: &'a Entry,
    pub manual: bool,
    pub cancel: &'a Cancel,
}

pub fn run(
    service: &mut impl Service,
    accounts: &mut Accounts,
    Scrape {
        dir,
        entry,
        manual,
        cancel,
    }: Scrape<'_>,
) -> Changes {
    let need = SLOTS
        .into_iter()
        .filter(|&s| replaceable(current(entry, s), dir, manual))
        .collect();
    let mut work = Work {
        service,
        entry,
        dir,
        cancel,
        need,
        changes: Default::default(),
    };
    if entry.rom().is_none() || cancel.cancelled() {
        return work.changes;
    }
    let steam = steam::app_id(entry);
    if let Some(key) = &accounts.steam
        && let Err(e) = work.steam(steam.as_deref(), key)
    {
        accounts.problem(&mut work.changes, Provider::Steam, e);
    }
    let pc = steam.is_some()
        || matches!(
            entry.system_id(),
            "steam" | "windows" | "windows3x" | "windows9x" | "ports"
        );
    let meta = SCRAPED_FIELDS
        .iter()
        .any(|k| entry.field(k).trim().is_empty());
    if !cancel.cancelled()
        && (!work.need.is_empty() || meta && (!pc || manual))
        && let Some(user) = &accounts.screen
        && let Err(e) = work.screen(user)
    {
        accounts.problem(&mut work.changes, Provider::Screen, e);
    }
    work.changes
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::library::catalog::Platform;
    use serde_json::json;
    const IMAGE: &[u8] = b"\xff\xd8datadatadatadata\xff\xd9";
    #[derive(Default)]
    struct Mock {
        denied: bool,
        broken: bool,
        count: usize,
        media: usize,
    }
    impl Client for Mock {
        fn get(&mut self, r: Request) -> Result<Vec<u8>> {
            assert!(r.valid());
            self.count += 1;
            if r.media {
                assert!(r.bearer.is_none());
                self.media += 1;
                return Ok(if self.broken {
                    IMAGE[..IMAGE.len() - 2].to_vec()
                } else {
                    IMAGE.to_vec()
                });
            }
            if r.provider == Provider::Steam {
                assert!(r.bearer.is_some());
                if self.denied {
                    return Err(Error::Denied);
                }
                if r.url.contains("search/autocomplete/") {
                    return Ok(json!({"success":true,"data":[{"id":123,"name":"Test"}]})
                        .to_string()
                        .into_bytes());
                }
                if r.url.contains("grids/game/123") {
                    return Ok(json!({"success":true,"data":[{"url":"https://cdn.steamgriddb.com/test.png"}]}).to_string().into_bytes());
                }
                return Err(Error::NotFound);
            }
            assert!(r.url.contains("systemeid=12&romtype=rom&romnom=Test.gba"));
            Ok(json!({"response":{"jeu":{
                "synopsis":[{"langue":"en","text":"Downloaded"}],
                "developpeur":{"text":"Team"},
                "medias":[
                    {"type":"box-2D","url":"https://api.screenscraper.fr/box.jpg"},
                    {"type":"fanart","url":"https://api.screenscraper.fr/title.png"},
                    {"type":"wheel","url":"https://api.screenscraper.fr/logo.png"}
                ]
            }}})
            .to_string()
            .into_bytes())
        }
    }
    impl Service for Mock {
        fn decoded_mime(&mut self, _: &[u8]) -> Option<String> {
            Some("image/jpeg".into())
        }
    }
    fn credentials() -> Accounts {
        Accounts {
            steam: Some("test".into()),
            screen: Some(Screen {
                user: "u".into(),
                password: "p".into(),
                developer: "a".into(),
                dev_password: "d".into(),
            }),
            ..Default::default()
        }
    }
    fn entry() -> Entry {
        let p = Platform::new("gba", "Handheld", "gba", "gba");
        Entry::game(
            p.into(),
            "Test.gba".into(),
            "folder/Test.gba",
            Fields::from([("desc".into(), "Curated".into())]),
        )
    }
    #[test]
    fn merges_providers_and_respects_local_overrides_across_a_refresh() {
        let root = tempfile::tempdir().unwrap();
        let mut game = entry();
        game.art.hero.path = Some("local.jpg".into());
        let mut api = Mock::default();
        let mut accounts = credentials();
        let data = run(
            &mut api,
            &mut accounts,
            Scrape {
                dir: root.path(),
                entry: &game,
                manual: false,
                cancel: &Cancel::default(),
            },
        );
        assert!(data.updated());
        assert_eq!(api.media, 2);
        data.apply(&mut game, root.path());
        assert!(!missing(&game));
        assert_eq!(game.field("desc"), "Curated");
        assert_eq!(game.field("developer"), "Team");
        let cover = game.art.cover.path.clone().unwrap();
        assert!(cover.ends_with("covers/folder/Test.jpg"));
        assert_eq!(files::read(&cover, 100).unwrap(), IMAGE);
        let stale = cover.with_extension("png");
        std::fs::rename(&cover, &stale).unwrap();
        game.art.cover.path = Some(stale.clone());
        let refresh = run(
            &mut api,
            &mut accounts,
            Scrape {
                dir: root.path(),
                entry: &game,
                manual: true,
                cancel: &Cancel::default(),
            },
        );
        assert_eq!(api.media, 4);
        assert!(!stale.exists());
        let custom = root.path().join("custom-art/cover.png");
        game.art.cover.override_with(Some(custom.clone()));
        refresh.apply(&mut game, root.path());
        assert_eq!(game.art.cover.path, Some(custom));
        assert_eq!(game.art.cover.fallback, Some(cover));
        assert_eq!(game.art.hero.path.as_deref(), Some(Path::new("local.jpg")));
    }
    #[test]
    fn provider_failure_does_not_discard_the_other_service() {
        let root = tempfile::tempdir().unwrap();
        let mut api = Mock {
            denied: true,
            ..Default::default()
        };
        let mut accounts = credentials();
        let data = run(
            &mut api,
            &mut accounts,
            Scrape {
                dir: root.path(),
                entry: &entry(),
                manual: false,
                cancel: &Cancel::default(),
            },
        );
        assert!(data.updated() && accounts.steam.is_none());
        assert_eq!(api.media, 3);
        let cancel = Cancel::default();
        cancel.cancel();
        assert!(
            !run(
                &mut api,
                &mut accounts,
                Scrape {
                    dir: root.path(),
                    entry: &entry(),
                    manual: true,
                    cancel: &cancel
                }
            )
            .updated()
        );
        assert_eq!(api.media, 3);
    }
    #[test]
    fn rejects_incomplete_files_and_does_not_retry_auth_failures() {
        let root = tempfile::tempdir().unwrap();
        let mut api = Mock {
            broken: true,
            ..Default::default()
        };
        let data = run(
            &mut api,
            &mut credentials(),
            Scrape {
                dir: root.path(),
                entry: &entry(),
                manual: false,
                cancel: &Cancel::default(),
            },
        );
        assert!(data.images.is_empty());
        assert!(data.warning.unwrap().contains("incomplete"));
        assert!(format(IMAGE, "image/png").is_none());
        assert!(format(b"RIFF\x20\x00\x00\x00WEBPtoo-short", "image/webp").is_none());
        let mut n = 0;
        assert_eq!(
            retry::<()>(&Cancel::default(), || {
                n += 1;
                Err(Error::Denied)
            }),
            Err(Error::Denied)
        );
        assert_eq!(n, 1);
        assert_eq!(
            retry::<()>(&Cancel::default(), || Err(Error::Limited(60_000))),
            Err(Error::Limited(60_000))
        );
    }
}
