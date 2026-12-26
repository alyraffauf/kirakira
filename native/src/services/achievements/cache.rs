//! Validated, bounded response caches. Catalogs are public per system. Badge
//! results are per player and are never served after a rejected login.
use super::progress::{self, Badges};
use crate::{
    library::files,
    services::{
        account::Retro,
        net::{Cancel, Client, Error, Result},
    },
};
use serde_json::Value;
use sha2::{Digest, Sha256};
use std::{
    collections::HashMap,
    fs,
    path::{Path, PathBuf},
};
const WEEK: i64 = 7 * 86_400_000;
const LIMIT: usize = 32 * 1024 * 1024;
// Serialize only local publication and account removal. Network requests
// and parsing stay independent, including simultaneous badge refreshes.
static BADGE_WRITES: std::sync::Mutex<()> = std::sync::Mutex::new(());

type Catalog = HashMap<String, (i32, i32)>;
fn parse(data: &[u8]) -> Result<Catalog> {
    let json: Value = serde_json::from_slice(data).map_err(|_| Error::Invalid)?;
    let mut catalog = HashMap::new();
    for row in json.as_array().ok_or(Error::Invalid)? {
        let id = progress::game_id(&row["ID"])?;
        if row["Hashes"].is_null() {
            continue;
        }
        let total = progress::optional_count(&row["NumAchievements"])?;
        for hash in row["Hashes"].as_array().ok_or(Error::Invalid)? {
            let hash = hash
                .as_str()
                .map(str::trim)
                .filter(|v| !v.is_empty())
                .ok_or(Error::Invalid)?;
            catalog
                .entry(hash.to_ascii_lowercase())
                .or_insert((id, total));
        }
    }
    if catalog.is_empty() {
        return Err(Error::Invalid);
    }
    Ok(catalog)
}
fn fallback(err: Error) -> bool {
    !matches!(
        err,
        Error::Denied | Error::Credentials | Error::Cancelled | Error::Insecure
    )
}
fn cached_catalog(path: &Path) -> Option<Catalog> {
    parse(&files::read(path, LIMIT).ok()?).ok()
}
pub fn catalog(
    root: &Path,
    id: i32,
    now: i64,
    load: impl FnOnce() -> Result<Vec<u8>>,
) -> Result<Catalog> {
    let path = root.join(format!("catalog-{id}.json"));
    if let Ok(meta) = path.metadata()
        && (0..WEEK).contains(&now.saturating_sub(files::timestamp(&meta)))
        && let Some(saved) = cached_catalog(&path)
    {
        return Ok(saved);
    }
    match load().and_then(|raw| Ok((parse(&raw)?, raw))) {
        Ok((catalog, raw)) => {
            let _ = files::replace(&path, &raw);
            Ok(catalog)
        }
        Err(e) if fallback(e) => cached_catalog(&path).ok_or(e),
        Err(e) => Err(e),
    }
}
fn prefix(user: &str) -> String {
    let hash = format!("{:x}", Sha256::digest(user.to_lowercase().as_bytes()));
    format!("{}-", &hash[..16])
}
fn badge_file(root: &Path, user: &str, id: i32) -> PathBuf {
    root.join("badges")
        .join(format!("{}{id}.json", prefix(user)))
}
pub fn clear_badges(root: &Path, user: &str) {
    if user.is_empty() {
        return;
    }
    let prefix = prefix(user);
    let _guard = BADGE_WRITES.lock().unwrap_or_else(|e| e.into_inner());
    if let Ok(entries) = root.join("badges").read_dir() {
        for file in entries.flatten() {
            let path = file.path();
            if files::name(&path).starts_with(&prefix) && files::extension(&path) == "json" {
                let _ = fs::remove_file(path);
            }
        }
    }
}
fn decode(bytes: &[u8], id: i32, cached: bool) -> Result<Badges> {
    let response: Value = serde_json::from_slice(bytes).map_err(|_| Error::Invalid)?;
    // Older local responses sometimes omitted ID. Their filename identifies
    // the title, and offline scores never update account progress.
    if (!cached || response.get("ID").is_some()) && progress::game_id(&response["ID"])? != id {
        return Err(Error::Invalid);
    }
    progress::badges(&response)
}
pub fn badges(
    client: &mut impl Client,
    profile: &Retro,
    root: &Path,
    id: i32,
    cancel: &Cancel,
) -> Result<Badges> {
    let path = badge_file(root, &profile.user, id);
    let result = profile
        .bytes(client, "GetGameInfoAndUserProgress", &format!("g={id}"))
        .and_then(|raw| Ok((decode(&raw, id, false)?, raw)));
    cancel.check()?;
    match result {
        Ok((badges, raw)) => {
            use std::io::Write;
            let _guard = BADGE_WRITES.lock().unwrap_or_else(|e| e.into_inner());
            cancel.check()?;
            let _ = files::checked(
                &path,
                |file| file.write_all(&raw),
                |_| {
                    cancel
                        .check()
                        .map_err(|_| std::io::Error::from(std::io::ErrorKind::Interrupted))
                },
            );
            cancel.check()?;
            Ok(badges)
        }
        Err(e) if fallback(e) => {
            let mut b = files::read(&path, LIMIT)
                .ok()
                .and_then(|v| decode(&v, id, true).ok())
                .ok_or(e)?;
            b.offline = true;
            b.text = format!("Showing cached achievements (offline)\n\n{}", b.text);
            Ok(b)
        }
        Err(e) => Err(e),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::services::net::Request;
    #[test]
    fn validates_catalog_before_replacing_stale_data() {
        let d = tempfile::tempdir().unwrap();
        let now = 1_900_000_000_000;
        let first = catalog(d.path(), 3, now, || {
            Ok(br#"[{"ID":1,"Hashes":["A"],"NumAchievements":3}]"#.to_vec())
        })
        .unwrap();
        assert_eq!(first["a"], (1, 3));
        let previous = files::timestamp(&d.path().join("catalog-3.json").metadata().unwrap());
        assert_eq!(
            catalog(d.path(), 3, previous + 1, || unreachable!()).unwrap(),
            first
        );
        assert_eq!(
            catalog(d.path(), 3, previous + WEEK, || Ok(b"[]".to_vec())).unwrap(),
            first
        );
        assert_eq!(
            catalog(d.path(), 3, previous + WEEK, || Err(Error::Denied)),
            Err(Error::Denied)
        );
        assert!(parse(br#"[{"ID":0,"Hashes":["a"]}]"#).is_err());
        assert!(parse(br#"[{"ID":2,"Hashes":[""]}]"#).is_err());
    }
    struct Api(Result<Vec<u8>>);
    impl Client for Api {
        fn get(&mut self, _: Request) -> Result<Vec<u8>> {
            self.0.clone()
        }
    }
    #[test]
    fn cached_badges_do_not_cross_users_or_override_denials() {
        let d = tempfile::tempdir().unwrap();
        let me = Retro {
            user: "Alice".into(),
            key: "test".into(),
        };
        let other = Retro {
            user: "other".into(),
            key: "test".into(),
        };
        let c = Cancel::default();
        let query = |user: &Retro, api| badges(&mut Api(api), user, d.path(), 56, &c);
        assert!(
            !query(
                &me,
                Ok(br#"{"ID":56,"NumAchievements":0,"Achievements":[]}"#.to_vec())
            )
            .unwrap()
            .offline
        );
        assert!(query(&me, Err(Error::Offline)).unwrap().offline);
        for invalid in [
            r#"{}"#,
            r#"{"ID":57,"Achievements":[]}"#,
            r#"{"ID":56,"NumAchievements":5,"Achievements":[]}"#,
            r#"{"ID":56,"Achievements":null}"#,
            r#"{"ID":56,"Achievements":[],"NumAwardedToUser":-1}"#,
        ] {
            assert!(query(&me, Ok(invalid.as_bytes().to_vec())).unwrap().offline);
        }
        assert!(query(&me, Err(Error::Insecure)).is_err());
        assert!(query(&other, Err(Error::Offline)).is_err());
        assert!(query(&me, Err(Error::Denied)).is_err());
        clear_badges(d.path(), "alice");
        assert!(query(&me, Err(Error::Offline)).is_err());
    }
}
