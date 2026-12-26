//! The tile, the banner and the background may each have a different source.
//! Keep the unmodified image as a fallback if a custom image fails to decode.
use crate::{
    library::entry::{Entry, Media},
    library::{files, shelf::Shelf},
};
use std::cmp::Reverse;
use std::collections::HashSet;

fn series(title: &str) -> String {
    let end = [" - ", ": ", " ("]
        .iter()
        .filter_map(|s| title.find(s))
        .filter(|&i| i >= 2)
        .min()
        .unwrap_or(title.len());
    title[..end].trim().to_lowercase()
}
pub fn select(folder: &Entry, entries: &[&Entry], shelf: &Shelf) -> Media {
    let mut media = Media::default();
    let mut pool: Vec<_> = entries
        .iter()
        .copied()
        .filter(|e| e.art.box_art().exists())
        .collect();
    let Some(&first) = pool.first() else {
        return media;
    };
    let find =
        |key: Option<&String>| key.and_then(|key| pool.iter().copied().find(|e| e.key == *key));
    if let Some(tile) =
        find(shelf.cover(&folder.key)).or_else(|| folder.system().is_none().then_some(first))
    {
        media.cover = tile.art.box_art().clone();
    }
    // The user can still explicitly choose a shortcut for the banner.
    let banner = find(shelf.banner(&folder.key));
    pool.retain(|e| !e.app_shortcut());
    let Some(lead) = banner.or_else(|| select_lead(folder, &pool, &media)) else {
        return media;
    };
    media.hero = lead.art.box_art().clone();
    media.ambient = lead.art.wash().clone();
    let candidates = spread_candidates(folder, pool, &media);
    pick_previews(&mut media, lead, &candidates);
    media
}
#[derive(PartialEq, Eq, PartialOrd, Ord)]
enum BannerRank {
    Played(Reverse<i64>),
    Favorite,
    Suggested,
    Other,
    Cover,
}
fn select_lead<'a>(folder: &Entry, pool: &[&'a Entry], media: &Media) -> Option<&'a Entry> {
    let hint = folder.system().map_or("", |s| &s.banner).to_lowercase();
    let ranked = |e: &&Entry| {
        let same = e.art.box_art().path == media.cover.path;
        let suggested = !hint.is_empty()
            && e.rom()
                .is_some_and(|p| files::name(p).to_lowercase().contains(&hint));
        if e.last_played > 0 {
            BannerRank::Played(Reverse(e.last_played))
        } else if e.favorite {
            BannerRank::Favorite
        } else if same {
            BannerRank::Cover
        } else if suggested {
            BannerRank::Suggested
        } else {
            BannerRank::Other
        }
    };
    pool.iter().copied().min_by_key(ranked)
}
fn spread_candidates<'a>(folder: &Entry, pool: Vec<&'a Entry>, media: &Media) -> Vec<&'a Entry> {
    let mut top = vec![];
    let mut rest = vec![];
    for e in pool {
        if e.art.box_art().path == media.hero.path || e.art.hero.path == media.hero.path {
            continue;
        }
        if e.last_played > 0 || e.favorite {
            top.push(e);
        } else {
            rest.push(e);
        }
    }
    top.sort_by_key(|e| Reverse(e.last_played));
    let n = rest.len();
    if folder.system().is_some() && n > 4 {
        let mut used = vec![false; n];
        for offset in 0..n.div_ceil(4) {
            for start in 0..4 {
                let i = start * n / 4 + offset;
                if i < n && !used[i] {
                    used[i] = true;
                    top.push(rest[i]);
                }
            }
        }
    } else {
        top.extend(rest);
    }
    top
}
fn pick_previews(media: &mut Media, lead: &Entry, top: &[&Entry]) {
    let mut seen = HashSet::from([series(&lead.title)]);
    for unique in [true, false] {
        for game in top {
            let pic = game.art.box_art();
            if media.previews.iter().any(|p| p.path == pic.path) {
                continue;
            }
            if unique {
                let series = series(&game.title);
                if !series.is_empty() && !seen.insert(series) {
                    continue;
                }
            }
            media.previews.push(pic.clone());
            if media.previews.len() == 4 {
                return;
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::library::{
        catalog::Platform,
        entry::{Fields, Picture},
    };
    #[test]
    fn shortcut_icons_stay_on_tiles_unless_chosen_as_banners() {
        let system =
            std::sync::Arc::new(Platform::new("androidapps", "Android Apps", "apps", ".app"));
        let folder = Entry::system_folder(system.clone());
        let mut app = Entry::game(system, "Browser.app".into(), "Browser.app", Fields::new());
        app.art.screenshots.push("screenshots/Browser.png".into());
        crate::library::media::SystemMedia::default().apply(&mut app);
        assert_eq!(app.art.cover.path.as_ref(), app.art.screenshots.first());
        assert!(!app.art.hero.exists());
        app.art.cover = Picture::file(Some("miximages/Browser.png".into()));
        let mut shelf = Shelf::default();
        shelf.set_cover(&folder.key, &app.key);
        let media = select(&folder, &[&app], &shelf);
        assert_eq!(media.cover, app.art.cover);
        assert!(!media.hero.exists() && !media.ambient.exists() && media.previews.is_empty());
        shelf.set_banner(&folder.key, &app.key);
        assert_eq!(select(&folder, &[&app], &shelf).hero, app.art.cover);
    }

    #[test]
    fn hardware_portrait_stays_until_changed_and_flanks_vary() {
        let folder = Entry::system_folder(Platform::new("gba", "Advance", "gba", "gba").into());
        let mut games = ["Twin: Red", "Twin: Green", "Cat", "Dog", "Turtle", "Ape"].map(|s| {
            let mut e = Entry::game(
                Platform::new("gba", "Advance", "gba", "gba").into(),
                s.into(),
                s,
                Fields::new(),
            );
            e.art.cover = Picture::file(Some(s.into()));
            e
        });
        games[0].last_played = 12;
        games[0].art.hero.path = Some("art".into());
        games[1].favorite = true;
        let mut shelf = Shelf::default();
        let entries = games.iter().collect::<Vec<_>>();
        let m = select(&folder, &entries, &shelf);
        assert!(!m.cover.exists());
        assert_eq!(m.hero.path, games[0].art.cover.path);
        assert_eq!(m.ambient.path, games[0].art.hero.path);
        assert_eq!(m.previews.len(), 4);
        assert!(!m.previews.contains(&games[1].art.cover));
        shelf.set_cover(&folder.key, &games[2].key);
        shelf.set_banner(&folder.key, &games[3].key);
        let m = select(&folder, &entries, &shelf);
        assert_eq!(m.cover, games[2].art.cover);
        assert_eq!(m.hero, games[3].art.cover);
    }
}
