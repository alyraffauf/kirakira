//! Manual update checks. The store only contains public release information.
//! A download is always an explicit hand-off to a browser.
use crate::services::net::{self, Client, ENDPOINT, Error, Provider, Request};
use regex::Regex;
use semver::{BuildMetadata, Version};
use serde_json::Value;
use std::{cmp::Ordering, sync::LazyLock};

const REPO: &str = "alyraffauf/kirakira/releases/";
const APK: &str = "kirakira.apk";
const ARM64_APK: &str = "kirakira-arm64-v8a.apk";
const ARM64: bool = cfg!(target_arch = "aarch64");
const NOTES_LIMIT: usize = 16_384;

#[derive(Clone, Debug)]
pub struct Release {
    pub version: Version,
    pub page: String,
    pub download: Option<String>,
    pub notes: String,
}
pub struct Check {
    pub message: String,
    pub available: Option<Release>,
}
pub fn version(raw: &str) -> Option<Version> {
    let s = raw.trim();
    let mut v = Version::parse(s.strip_prefix(['V', 'v']).unwrap_or(s)).ok()?;
    if [v.major, v.minor, v.patch]
        .into_iter()
        .any(|n| n > i32::MAX as u64)
    {
        return None;
    }
    v.build = BuildMetadata::EMPTY;
    Some(v)
}
pub fn trusted(url: &str, tag: Option<&str>, download: bool) -> bool {
    if download {
        return release_url(url, tag, Some(APK))
            || (ARM64 && release_url(url, tag, Some(ARM64_APK)));
    }
    release_url(url, tag, None)
}
fn release_url(url: &str, tag: Option<&str>, asset: Option<&str>) -> bool {
    let Some((host, path)) = net::https(url.trim()) else {
        return false;
    };
    if !host.eq_ignore_ascii_case("github.com") {
        return false;
    }
    let Some(relative) = path.strip_prefix(REPO) else {
        return false;
    };
    let segment = if let Some(asset) = asset {
        relative
            .strip_prefix("download/")
            .and_then(|s| s.rsplit_once('/'))
            .and_then(|(version, file)| (file == asset).then_some(version))
    } else {
        relative.strip_prefix("tag/")
    };
    segment.is_some_and(|s| tag.is_none_or(|expected| s == expected) && version(s).is_some())
}
fn value<'a>(json: &'a Value, key: &str) -> &'a str {
    json.get(key)
        .and_then(Value::as_str)
        .unwrap_or_default()
        .trim()
}
pub fn release(json: &Value) -> net::Result<Release> {
    release_for(json, ARM64)
}
fn release_for(json: &Value, arm64: bool) -> net::Result<Release> {
    let tag = value(json, "tag_name");
    let version = version(tag).ok_or(Error::Invalid)?;
    let page = value(json, "html_url");
    if json["draft"] == true || json["draft"] == "true" || !trusted(page, Some(tag), false) {
        return Err(Error::Invalid);
    }
    let asset = |name: &str| {
        json["assets"]
            .as_array()?
            .iter()
            .filter(|v| v["name"] == name)
            .map(|v| value(v, "browser_download_url"))
            .find(|url| release_url(url, Some(tag), Some(name)))
            .map(str::to_owned)
    };
    let download = if arm64 { asset(ARM64_APK) } else { None }.or_else(|| asset(APK));
    Ok(Release {
        version,
        page: page.into(),
        download,
        notes: notes(value(json, "body"), NOTES_LIMIT),
    })
}

pub(crate) fn notes(raw: &str, limit: usize) -> String {
    static LINK: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r"\[([^\[\]]+)\]\([^\s\[\)]+\)").unwrap());
    let mut out = String::new();
    let mut units = 0;
    let mut truncated = false;
    let mut blank = false;
    'notes: for line in raw.trim().lines().flat_map(|line| line.split('\r')) {
        let s = line.trim();
        if s.is_empty() {
            blank = true;
            continue;
        }
        let line = if let Some(rest) = s.strip_prefix("- ").or_else(|| s.strip_prefix("* ")) {
            format!("• {}", rest.trim())
        } else {
            s.trim_start_matches('#').trim().to_string()
        };
        let text = LINK
            .replace_all(&line, "$1")
            .replace('\x60', "")
            .replace("**", "")
            .replace("__", "");
        let text = text.trim();
        if text.is_empty() {
            continue;
        }
        let separator = if out.is_empty() {
            ""
        } else if blank {
            "\n\n"
        } else {
            "\n"
        };
        blank = false;
        for c in separator.chars().chain(text.chars()) {
            units += c.len_utf16();
            if units > limit.max(1) {
                truncated = true;
                break 'notes;
            }
            out.push(c);
        }
    }
    if out.trim().is_empty() {
        return "No release notes provided.".into();
    }
    if truncated {
        format!("{}…", out.trim_end())
    } else {
        out
    }
}
pub fn check(client: &mut impl Client, installed: &str) -> Check {
    let Some(current) = version(installed) else {
        return Check {
            message: "Could not read the installed version.".into(),
            available: None,
        };
    };
    let result = client
        .json(Request::api(Provider::Releases, ENDPOINT))
        .and_then(|v| release(&v));
    let mut available = None;
    let message = match result {
        Ok(release) => match current.cmp(&release.version) {
            Ordering::Less => {
                let text = format!("Update available: {current} → {}", release.version);
                available = Some(release);
                text
            }
            Ordering::Equal => format!("KiraKira {current} is up to date"),
            Ordering::Greater => {
                format!("Development build ({current}) is ahead of latest release")
            }
        },
        Err(Error::Limited(_)) => "GitHub rate limit reached. Try again later.".into(),
        Err(Error::Timeout) => "Update check timed out. Try again later.".into(),
        Err(Error::Insecure) => "Could not verify a secure connection to GitHub.".into(),
        Err(Error::TooLarge) => "Unexpected response size from GitHub.".into(),
        Err(Error::NotFound) => "No published releases were found on GitHub.".into(),
        Err(Error::Invalid) => "Could not read release information from GitHub.".into(),
        Err(Error::Unavailable(500..=599)) => {
            "GitHub is temporarily unavailable. Try again later.".into()
        }
        Err(Error::Unavailable(n)) => format!("Could not check for updates (HTTP {n})."),
        Err(_) => "Could not reach GitHub. Check your internet connection.".into(),
    };
    Check { message, available }
}
#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    const PAGE: &str = "https://github.com/alyraffauf/kirakira/releases/tag/v0.44.0";
    const DIRECT: &str =
        "https://github.com/alyraffauf/kirakira/releases/download/v0.44.0/kirakira.apk";
    fn data() -> Value {
        json!({"tag_name":"v0.44.0","html_url":PAGE,"assets":[{"name":"kirakira.apk","browser_download_url":DIRECT}]})
    }
    #[test]
    fn arm64_prefers_the_matching_asset_and_falls_back_to_universal() {
        let mut j = data();
        let arm = DIRECT.replace(APK, ARM64_APK);
        let choice = |j: &Value, arm64| release_for(j, arm64).unwrap().download.unwrap();
        assert_eq!(choice(&j, true), DIRECT);
        j["assets"]
            .as_array_mut()
            .unwrap()
            .push(json!({"name": ARM64_APK, "browser_download_url": arm}));
        assert_eq!(choice(&j, true), arm);
        assert_eq!(choice(&j, false), DIRECT);
        j["assets"][1]["browser_download_url"] = json!(arm.replace("v0.44.0", "v1.0.0"));
        assert_eq!(choice(&j, true), DIRECT);
        j["assets"][0]["browser_download_url"] = json!(arm);
        assert!(release_for(&j, true).unwrap().download.is_none());
    }
    struct Mock;
    impl Client for Mock {
        fn get(&mut self, request: Request) -> net::Result<Vec<u8>> {
            assert!(request.valid());
            Ok(data().to_string().into_bytes())
        }
    }
    #[test]
    fn compares_prereleases_and_ignores_build_metadata() {
        for bad in [
            "v",
            "1.0",
            "0.0.0-rc.01",
            "v01.0.1",
            "2147483648.0.0",
            "1.0.0+",
            "1.2.3/",
        ] {
            assert_eq!(version(bad), None);
        }
        assert!(version("1.0.0-rc.11") > version("1.0.0-rc.2"));
        assert!(check(&mut Mock, "V0.44.0-beta").available.is_some());
        assert!(
            check(&mut Mock, "0.44.0+store")
                .message
                .contains("up to date")
        );
        assert!(check(&mut Mock, "0.45.0").message.contains("ahead"));
    }
    #[test]
    fn only_official_links_bound_to_the_tag_are_actionable() {
        assert_eq!(release(&data()).unwrap().download.as_deref(), Some(DIRECT));
        for bad in [
            "https://github.com.example/",
            "https://github.com@evil/",
            "http://github.com/",
            "https://github.com:444/",
            "https://github.com/%2e/",
        ] {
            assert!(!trusted(
                &PAGE.replace("https://github.com/", bad),
                None,
                false
            ));
        }
        let mut j = data();
        j["assets"][0]["browser_download_url"] = json!(DIRECT.replace("v0.44.0", "v0.43.0"));
        assert!(release(&j).unwrap().download.is_none());
        j["html_url"] = json!(format!("{PAGE}?a"));
        assert!(release(&j).is_err());
        let mut draft = data();
        draft["draft"] = json!(true);
        assert!(release(&draft).is_err());
        assert!(trusted(
            &DIRECT.replace("github.com", "GITHUB.COM:443"),
            None,
            true
        ));
        assert!(!trusted(
            &DIRECT.replace("kirakira.apk", "patched.apk"),
            None,
            true
        ));
    }
    #[test]
    fn readable_notes_without_links_or_split_emoji() {
        assert_eq!(
            notes(
                "## New\r\n\r\n\r\n - [__Game__](https://test.invalid/) **art**",
                100
            ),
            "New\n\n• Game art"
        );
        assert_eq!(notes("a\rb", 10), "a\nb");
        assert_eq!(notes("X🌟XYZ", 2), "X…");
        assert_eq!(notes("## \n", 5), "No release notes provided.");
        let raw = "[".repeat(50000);
        assert_eq!(notes(&raw, 10), "[[[[[[[[[[…");
    }
}
