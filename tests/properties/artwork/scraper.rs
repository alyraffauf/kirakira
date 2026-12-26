use super::*;
use crate::{
    library::files,
    library::{
        catalog::Platform,
        entry::{Entry, Fields},
        media::{self, Slot, SystemMedia},
    },
    services::{
        account::Screen,
        net::{Cancel, Client, Error, Provider, Request, Result},
        scraper::{self, Accounts, Service},
    },
};
use serde_json::json;
use std::path::{Path, PathBuf};

const REL: &str = "USA/Hero.gba";
const IMAGE: &[u8] = b"\xff\xd8abcdefghij\xff\xd9";
fn game() -> Entry {
    Entry::game(
        Platform::new("gba", "Game Boy Advance", "gba", "gba").into(),
        "Hero.gba".into(),
        REL,
        Fields::from([("desc".into(), "Curated".into())]),
    )
}
proptest! {
    #![proptest_config(super::cases())]

    #[test]
    fn asset_hosts_belong_to_the_selected_provider(
        subdomain in "[a-zA-Z0-9]{1,12}",
        tls in any::<bool>(),
        port in prop::sample::select(vec!["", ":443", ":9443"]),
        suffix in prop::sample::select(vec!["", ".example", "@host", "%00", "\\other"]),
        provider in prop::sample::select(vec![Provider::Steam, Provider::Screen, Provider::Retro])
    ) {
        for (owner, domain) in [
            (Provider::Screen, "screenscraper.fr"),
            (Provider::Steam, "steamgriddb.com"),
        ] {
            let scheme = if tls { "HTTPS" } else { "http" };
            let url = format!("{scheme}://{subdomain}.{domain}{suffix}{port}/file.jpg");
            let valid = tls && owner == provider && port != ":9443" && suffix.is_empty();
            prop_assert_eq!(provider.permits(&url, true), valid);
            prop_assert!(!provider.permits(&url, false));
        }
    }
}

fn art(root: &Path, dir: &str, tier: i32) -> Option<PathBuf> {
    let path = root.join(dir).join(match tier {
        1 => "Hero.png",
        2 => "USA/Hero.png",
        _ => return None,
    });
    files::replace(&path, b"local").unwrap();
    Some(path)
}

#[test]
fn frontends_win_over_private_downloads_even_when_their_file_is_flat() {
    for es in 0..3 {
        for co in 0..3 {
            let dir = tempfile::tempdir().unwrap();
            let root = dir.path();
            let private = root.join("files");
            let local = art(root, "ES-DE/downloaded_media/gba/covers", es);
            let alternate = art(root, "Cocoon/downloaded_media/gba/icon", co);
            let old = media::downloaded(&private, "gba", Slot::Cover, REL, "png").unwrap();
            files::replace(&old, b"downloaded").unwrap();
            let want = local.as_ref().or(alternate.as_ref()).unwrap_or(&old);
            let mut e = game();
            SystemMedia::load("gba", &[root.into()], &private).apply(&mut e);
            assert_eq!(e.art.cover.path.as_ref(), Some(want));
            let mut service = Fixture::new(Success, Miss);
            let changes = scraper::run(
                &mut service,
                &mut accounts(),
                scraper::Scrape {
                    dir: &private,
                    entry: &e,
                    manual: true,
                    cancel: &Cancel::default(),
                },
            );
            changes.apply(&mut e, &private);
            let new = old.with_extension("jpg");
            let replaced = want == &old;
            assert_eq!(old.exists(), !replaced);
            assert_eq!(new.exists(), replaced);
            let expected = if replaced { &new } else { want };
            assert_eq!(e.art.cover.path.as_ref(), Some(expected));
            for path in [local, alternate].into_iter().flatten() {
                assert_eq!(std::fs::read(path).unwrap(), b"local");
            }
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Outcome {
    Success,
    Miss,
    Denied,
    Limited,
    MediaLimited,
    Cancelled,
}
use Outcome::*;
const ALL: [Outcome; 6] = [Success, Miss, Denied, Limited, MediaLimited, Cancelled];
struct Fixture {
    steam: Outcome,
    screen: Outcome,
    cancel: Cancel,
}
impl Fixture {
    fn new(steam: Outcome, screen: Outcome) -> Self {
        Self {
            steam,
            screen,
            cancel: Cancel::default(),
        }
    }
}

fn accounts() -> Accounts {
    Accounts {
        steam: Some("test".into()),
        screen: Some(Screen {
            user: "demo".into(),
            password: "p".into(),
            developer: "a".into(),
            dev_password: "d".into(),
        }),
        warning: None,
    }
}

impl Client for Fixture {
    fn get(&mut self, request: Request<'_>) -> Result<Vec<u8>> {
        assert!(request.valid());
        let provider = request.provider;
        let outcome = if provider == Provider::Steam {
            self.steam
        } else {
            self.screen
        };
        match outcome {
            Denied => return Err(Error::Denied),
            Limited => return Err(Error::Limited(50000)),
            MediaLimited if request.media => return Err(Error::Limited(50000)),
            Miss => return Err(Error::NotFound),
            Cancelled => {
                self.cancel.cancel();
                return Err(Error::Cancelled);
            }
            _ => {}
        }
        if request.media {
            assert!(request.bearer.is_none());
            return Ok(IMAGE.to_vec());
        }
        let path = request.url.split('?').next().unwrap();
        let response = if provider == Provider::Screen {
            json!({"response":{"jeu":{
                "developpeur":{"text":"Square"},
                "synopsis":[{"langue":"en","text":"Remote"}],
                "medias":[
                    {"type":"box-2D","url":"https://media.screenscraper.fr/cover.png"},
                    {"type":"wheel","url":"https://media.screenscraper.fr/logo.png"}
                ]
            }}})
        } else if path.ends_with("/games/steam/107") {
            json!({"success":true,"data":{"id":5}})
        } else if path.ends_with("/autocomplete/Hero") {
            json!({"success":true,"data":[{"id":5,"name":"Hero"}]})
        } else if path.ends_with("/grids/game/5") || path.ends_with("/heroes/game/5") {
            json!({"success":true,"data":[{"url":"https://cdn.steamgriddb.com/image.jpg"}]})
        } else {
            return Err(Error::NotFound);
        };
        Ok(response.to_string().into_bytes())
    }
}
impl Service for Fixture {
    fn decoded_mime(&mut self, bytes: &[u8]) -> Option<String> {
        (bytes == IMAGE).then(|| "image/jpeg".into())
    }
}

#[test]
fn mixed_windows_folders_use_steam_ids_only_for_steam_shortcuts() {
    let system = Platform::new("windows", "Windows", "windows", "steam steamappid desktop");
    for (file, contents, matched) in [
        ("Unknown.steamappid", "Title\r107\rGame", true),
        ("Unknown.STEAM", "URL=steam://rungameid/107", true),
        ("107.steamappid", "", true),
        ("107.steam", "108", false),
        ("Unknown.desktop", "107", false),
    ] {
        let temp = tempfile::tempdir().unwrap();
        let path = temp.path().join(file);
        std::fs::write(&path, contents).unwrap();
        let mut entry = Entry::game(system.clone().into(), path, file, Fields::new());
        let changes = scraper::run(
            &mut Fixture::new(Success, Miss),
            &mut accounts(),
            scraper::Scrape {
                dir: temp.path(),
                entry: &entry,
                manual: true,
                cancel: &Cancel::default(),
            },
        );
        changes.apply(&mut entry, temp.path());
        assert_eq!(entry.art.cover.exists(), matched, "{file}");
        assert_eq!(entry.art.hero.exists(), matched, "{file}");
        assert!(entry.art.logo.is_none());
    }
}

#[test]
fn every_pair_of_provider_results_preserves_partial_success() {
    for steam in ALL {
        for screen in ALL {
            for curated in [false, true] {
                let mut api = Fixture::new(steam, screen);
                let mut accounts = accounts();
                let temp = tempfile::tempdir().unwrap();
                let mut e = game();
                let private = temp.path();
                if curated {
                    e.art.cover.path = Some("local.png".into());
                }
                let cancel = api.cancel.clone();
                let changes = scraper::run(
                    &mut api,
                    &mut accounts,
                    scraper::Scrape {
                        dir: private,
                        entry: &e,
                        manual: true,
                        cancel: &cancel,
                    },
                );
                let queried = steam != Cancelled;
                let saved = queried && matches!(screen, Success | MediaLimited);
                let fatal = |result| matches!(result, Limited | Denied | MediaLimited);
                let failed = fatal(steam) || queried && fatal(screen);
                assert_eq!(
                    cancel.cancelled(),
                    steam == Cancelled || screen == Cancelled
                );
                assert_eq!(accounts.steam.is_none(), fatal(steam));
                assert_eq!(accounts.screen.is_none(), queried && fatal(screen));
                assert_eq!(accounts.warning.is_some(), failed);
                assert_eq!(changes.warning.is_some(), failed);
                changes.apply(&mut e, private);
                assert_eq!(
                    e.art.hero.exists(),
                    steam == Success,
                    "{steam:?} / {screen:?}"
                );
                if curated {
                    assert_eq!(e.art.cover.path, Some("local.png".into()));
                }
                assert_eq!(e.field("desc"), "Curated");
                assert_eq!(e.field("developer") == "Square", saved);
                let mut reloaded = game();
                SystemMedia::load("gba", &[], private).apply(&mut reloaded);
                assert_eq!(reloaded.field("developer"), e.field("developer"));
                assert_eq!(reloaded.art.hero, e.art.hero);
            }
        }
    }
}
