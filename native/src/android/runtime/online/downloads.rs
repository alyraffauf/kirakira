//! Per-title artwork and cancellable library scans share a file writer.
//! Only user-initiated requests consult the stored provider accounts.
use super::*;
use crate::{
    library::{entry::Entry, media::relative_stem},
    services::{
        account::{Account, Login},
        scraper::{self, Accounts, Service},
    },
};
use std::{collections::HashMap, path::PathBuf};

fn decode(env: &mut Env, bytes: &[u8]) -> Result<Option<String>> {
    let input = env.byte_array_from_slice(bytes)?;
    let buffer = static_call!(
        env,
        "java/nio/ByteBuffer",
        "wrap",
        "([B)Ljava/nio/ByteBuffer;",
        obj(&input)
    )?
    .l()?;
    let source = static_call!(
        env,
        "android/graphics/ImageDecoder",
        "createSource",
        "(Ljava/nio/ByteBuffer;)Landroid/graphics/ImageDecoder$Source;",
        obj(&buffer)
    )?
    .l()?;
    let header = bitmap::header_listener(env, 256, 0, 0)?;
    let image = bitmap::decode_source(env, &source, &header)?;
    call!(env, &image, "recycle", "()V")?;
    let info = field!(
        env,
        &header,
        "info",
        "Landroid/graphics/ImageDecoder$ImageInfo;"
    )?
    .l()?;
    let size = call!(env, &info, "getSize", "()Landroid/util/Size;")?.l()?;
    let w = call!(env, &size, "getWidth", "()I")?.i()?;
    let h = call!(env, &size, "getHeight", "()I")?.i()?;
    if !(1..=16384).contains(&w)
        || !(1..=16384).contains(&h)
        || call!(env, &info, "isAnimated", "()Z")?.z()?
    {
        return Ok(None);
    }
    let mime = call!(env, &info, "getMimeType", "()Ljava/lang/String;")?.l()?;
    Ok(Some(string(env, mime)?))
}
impl Service for Http<'_, '_> {
    fn decoded_mime(&mut self, bytes: &[u8]) -> Option<String> {
        if !(12..=8 * 1024 * 1024).contains(&bytes.len()) {
            return None;
        }
        maybe(self.env, |env| {
            env.with_local_frame(20, |e| decode(e, bytes))
        })
        .flatten()
    }
}

#[derive(Default)]
pub(super) struct Downloads {
    queue: Option<jobs::Queue>,
    batch: Option<Cancel>,
    singles: Vec<Cancel>,
    pending: Vec<Download>,
    flush: bool,
}
struct Download {
    key: String,
    rom: PathBuf,
    changes: scraper::Changes,
}
impl Downloads {
    // A scan replaces the index and a move owns the visible row. Apply
    // completed downloads to the final rows, once per batch of results.
    fn ready(&self, home: &crate::launcher::home::Home) -> bool {
        !self.pending.is_empty()
            && !home.reading
            && !home.b.moving()
            && (self.flush || self.batch.is_none() || self.pending.len() >= 64)
    }
    fn publish(&mut self, home: &mut crate::launcher::home::Home, images: &mut graphics::Cache) {
        if !self.ready(home) {
            return;
        }
        let mut shared = HashMap::<&str, Vec<&Download>>::new();
        let mut replacements = HashMap::new();
        for download in &self.pending {
            if home.b.entry(&download.key).and_then(Entry::rom) != Some(download.rom.as_path()) {
                continue;
            }
            for (_, path) in &download.changes.images {
                images.forget(path);
                if let Some(file) = path.to_str() {
                    replacements.insert(relative_stem(file), path);
                }
            }
            shared
                .entry(relative_stem(&download.key))
                .or_default()
                .push(download);
        }
        // Different ROM extensions share one artwork file. Apply writes in
        // completion order, keeping metadata specific to the original game.
        let mut changed = Vec::new();
        for entry in home.b.games_mut() {
            let updates = shared.get(relative_stem(&entry.key));
            if let Some(updates) = updates {
                for update in updates {
                    if update.key == entry.key {
                        update.changes.apply(entry, &home.storage.private);
                    } else {
                        update.changes.apply_images(entry, &home.storage.private);
                    }
                }
            }
            // A nested ROM can borrow an existing file from a different folder.
            // Follow that exact path when save() replaces its image format.
            let mut refresh = updates.is_some();
            let art = &mut entry.art;
            for current in [
                &mut art.cover.path,
                &mut art.cover.fallback,
                &mut art.hero.path,
                &mut art.hero.fallback,
                &mut art.logo,
            ]
            .into_iter()
            .flatten()
            {
                if let Some(file) = current.to_str()
                    && let Some(&new) = replacements.get(relative_stem(file))
                    && new != current
                {
                    current.clone_from(new);
                    refresh = true;
                }
            }
            if refresh {
                changed.push(entry.key.clone());
            }
        }
        self.pending.clear();
        self.flush = false;
        if !changed.is_empty() {
            home.b.metadata_changed(&changed);
            home.refresh_layout();
        }
    }
    fn record(&mut self, manual: bool, ticket: &Cancel, entry: Entry, changes: scraper::Changes) {
        // Cancellation retires the progress UI. The worker may already have
        // replaced a file, so publish that change even after a disconnect.
        if changes.updated()
            && let Some(rom) = entry.rom()
        {
            self.flush |= manual || ticket.cancelled();
            self.pending.push(Download {
                rom: rom.to_owned(),
                key: entry.key,
                changes,
            });
        }
    }
    fn cancel_all(&mut self) {
        if let Some(c) = self.batch.take() {
            c.cancel();
        }
        for c in self.singles.drain(..) {
            c.cancel();
        }
    }
    pub(super) fn close(&mut self, env: &mut Env) {
        self.cancel_all();
        if let Some(q) = self.queue.take() {
            q.close(env);
        }
    }
    fn contains(&self, manual: bool, ticket: &Cancel) -> bool {
        if manual {
            self.singles.iter().any(|t| t.same(ticket))
        } else {
            self.batch.as_ref().is_some_and(|t| t.same(ticket))
        }
    }
}
fn credentials(env: &mut Env, context: &JObject) -> Accounts {
    let mut out = Accounts::default();
    for a in [Account::SteamGrid, Account::ScreenScraper] {
        match keystore::read(env, context, a) {
            Ok(Some(Login::Steam(k))) => out.steam = Some(k),
            Ok(Some(Login::Screen(s))) => out.screen = Some(s),
            Err(_) => out.warning = Some(format!("Reconnect {}.", a.name())),
            _ => {}
        }
    }
    out
}
#[derive(Default)]
struct Summary {
    processed: usize,
    updated: usize,
    failed: usize,
    problem: Option<String>,
}
impl Summary {
    fn message(self, manual: bool, ticket: &Cancel, total: usize) -> String {
        if ticket.cancelled() {
            return format!(
                "Cancelled  ·  {} of {} updated",
                self.updated, self.processed
            );
        }
        if manual {
            if self.updated > 0 {
                return "Artwork updated".into();
            }
            return self
                .problem
                .unwrap_or_else(|| "No new artwork found.".into());
        }
        let mut s = format!("Updated {} of {total}", self.updated);
        if let Some(warning) = self.problem {
            s.push_str("  ·  ");
            s.push_str(&warning);
        } else if self.failed > 0 {
            s.push_str(&format!("  ·  {} failed", self.failed));
        }
        s
    }
}

impl Runtime {
    pub(in crate::android::runtime) fn publish_artwork(&mut self) {
        self.online
            .downloads
            .publish(&mut self.h, &mut self.rig.images);
    }
    pub fn stop_downloads(&mut self) {
        self.online.downloads.cancel_all();
        self.h.info.scraping = false;
        self.h.info.scrape_status.clear();
    }
    pub fn scrape(&mut self, env: &mut Env, key: Option<&str>) -> Result<()> {
        let manual = key.is_some();
        if !manual && let Some(c) = &self.online.downloads.batch {
            c.cancel();
            self.h.info.scrape_status = "Cancelling…".into();
            return self.changed(env);
        }
        if !self.h.info.steam && self.h.info.scraper_user.is_empty() {
            if manual {
                self.forms.sheets.clear();
                self.pages
                    .enter(&mut self.h, crate::launcher::pages::Page::Scraper);
            }
            self.h.info.scrape_status = "Connect SteamGridDB or ScreenScraper first.".into();
            self.message(env, &self.h.info.scrape_status)?;
            return self.changed(env);
        }
        let items: Vec<Entry> = if let Some(key) = key {
            let Some(e) = self.h.b.entry(key).filter(|e| e.rom().is_some()) else {
                return self.message(env, "Select a game to download artwork.");
            };
            vec![e.clone()]
        } else {
            self.h
                .b
                .games()
                .filter(|e| scraper::missing(e))
                .cloned()
                .collect()
        };
        let total = items.len();
        if total == 0 {
            let msg = if self.h.b.games().next().is_none() {
                "Add games to your library first."
            } else {
                "All games already have artwork."
            };
            self.h.info.scrape_status = msg.into();
            self.message(env, msg)?;
            return self.changed(env);
        }
        let title = manual.then(|| items[0].title.clone());
        let state = &mut self.online.downloads;
        if state.queue.is_none() {
            state.queue = Some(jobs::Queue::worker(env, 1)?);
        }
        let (id, main, context) = (
            self.host.id,
            self.host.main.clone(),
            self.host.context.clone(),
        );
        let (root, version) = (self.h.storage.private.clone(), self.h.version.clone());
        let queue = state.queue.as_ref().unwrap();
        let ticket = request(queue, env, move |env, ticket| {
            let mut accounts = credentials(env, &context);
            let mut summary = Summary::default();
            if accounts.empty() && accounts.warning.is_none() {
                summary.problem = Some("Reconnect your artwork accounts.".into());
            }
            for entry in items {
                if ticket.cancelled() || accounts.empty() {
                    break;
                }
                let changes = scraper::run(
                    &mut Http::new(env, &version, ticket.clone()),
                    &mut accounts,
                    scraper::Scrape {
                        dir: &root,
                        entry: &entry,
                        manual,
                        cancel: &ticket,
                    },
                );
                if changes.updated() {
                    summary.updated += 1;
                } else if changes.warning.is_some() {
                    summary.failed += 1;
                }
                if manual {
                    summary.problem = changes.warning.clone();
                }
                if !ticket.cancelled() || changes.updated() {
                    summary.processed += 1;
                }
                let label = format!(
                    "Checking {} / {total}  ·  {} updated",
                    summary.processed, summary.updated
                );
                let t = ticket.clone();
                main.post(env, move |env| {
                    Runtime::with(env, id, (), |env, rt| {
                        let downloads = &mut rt.online.downloads;
                        downloads.record(manual, &t, entry, changes);
                        if !manual && !t.cancelled() && downloads.contains(manual, &t) {
                            rt.h.info.scrape_status = label;
                        }
                        if downloads.ready(&rt.h) {
                            rt.changed(env)
                        } else {
                            rt.redraw(env)
                        }
                    })
                })?;
            }
            if summary.problem.is_none() {
                summary.problem = accounts.warning;
            }
            let msg = summary.message(manual, &ticket, total);
            main.post(env, move |env| {
                Runtime::with(env, id, (), |env, rt| {
                    let jobs = &mut rt.online.downloads;
                    if !jobs.contains(manual, &ticket) {
                        return Ok(());
                    }
                    if manual {
                        jobs.singles.retain(|t| !t.same(&ticket));
                    } else {
                        jobs.batch = None;
                        rt.h.info.scraping = false;
                        rt.h.info.scrape_status = msg.clone();
                    }
                    if rt.life.visible {
                        rt.message(env, &msg)?;
                    }
                    rt.changed(env)
                })
            })
        })?;
        if let Some(title) = title {
            state.singles.push(ticket);
            self.forms.sheets.clear();
            self.message(env, &format!("Downloading artwork for {title}…"))?;
        } else {
            state.batch = Some(ticket);
            self.h.info.scraping = true;
            self.h.info.scrape_status = format!("Checking 0 / {total}…");
        }
        self.changed(env)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        library::media::Slot,
        testing::{example, home},
    };

    fn revised_title() -> scraper::Changes {
        scraper::Changes {
            fields: [("desc".into(), "Revised".into())].into(),
            ..Default::default()
        }
    }
    #[test]
    fn scrape_progress_publishes_only_full_batches_and_the_final_remainder() {
        let mut home = home(false);
        let entry = home.b.games().next().unwrap().clone();
        let ticket = Cancel::default();
        let mut jobs = Downloads {
            batch: Some(ticket.clone()),
            ..Default::default()
        };
        let mut images = graphics::Cache::new(1024);
        let mut published = Vec::new();
        for i in 1..=130 {
            jobs.record(false, &ticket, entry.clone(), revised_title());
            if jobs.ready(&home) {
                published.push(i);
                jobs.publish(&mut home, &mut images);
            }
        }
        assert_eq!(published, [64, 128]);
        assert_eq!(jobs.pending.len(), 2);
        jobs.batch = None;
        jobs.publish(&mut home, &mut images);
        assert!(jobs.pending.is_empty());
    }

    #[test]
    fn disconnect_does_not_hide_a_write_completed_before_cancellation() {
        let mut home = home(false);
        let entry = home.b.games().next().unwrap().clone();
        let key = entry.key.clone();
        let batch = Cancel::default();
        let mut jobs = Downloads {
            batch: Some(batch.clone()),
            ..Default::default()
        };
        jobs.cancel_all();
        jobs.record(false, &batch, entry, revised_title());
        jobs.publish(&mut home, &mut graphics::Cache::new(1024));
        assert!(!jobs.contains(false, &batch));
        assert_eq!(home.b.entry(&key).unwrap().field("desc"), "Revised");
    }
    #[test]
    fn a_manual_result_is_visible_even_if_a_batch_has_been_queued() {
        let mut home = home(false);
        let entry = home.b.games().next().unwrap().clone();
        let key = entry.key.clone();
        let ticket = Cancel::default();
        let batch = Cancel::default();
        let mut jobs = Downloads {
            singles: vec![ticket.clone()],
            batch: Some(batch.clone()),
            ..Default::default()
        };
        let mut images = graphics::Cache::new(1024);
        jobs.record(false, &batch, entry.clone(), revised_title());
        jobs.publish(&mut home, &mut images);
        assert_eq!(jobs.pending.len(), 1);
        jobs.record(true, &ticket, entry, revised_title());
        jobs.publish(&mut home, &mut images);
        assert_eq!(home.b.entry(&key).unwrap().field("desc"), "Revised");
        assert!(jobs.pending.is_empty());
        assert!(jobs.contains(false, &batch));
    }
    #[test]
    fn shared_covers_refresh_together_but_metadata_belongs_to_one_game() {
        let mut home = home(false);
        let mut games = example(2, 1, 0);
        games.games.push(Entry::game(
            games.systems[0].clone(),
            "A game 000.zip".into(),
            "A game 000.zip",
            Default::default(),
        ));
        home.install(games, Default::default());
        let cover = PathBuf::from("scraped_media/sys0/covers/A game 000.jpg");
        let mut downloads = Downloads::default();
        downloads.pending.push(Download {
            key: "sys0/A game 000.bin".into(),
            rom: "A game 000.bin".into(),
            changes: scraper::Changes {
                images: vec![(Slot::Cover, cover.clone())],
                fields: [("desc".into(), "Original".into())].into(),
                ..Default::default()
            },
        });
        downloads.publish(&mut home, &mut graphics::Cache::new(1024));
        let sibling = home.b.entry("sys0/A game 000.zip").unwrap();
        assert_eq!(sibling.art.cover.path, Some(cover));
        assert_eq!(sibling.field("desc"), "");
        assert_eq!(
            home.b.entry("sys0/A game 000.bin").unwrap().field("desc"),
            "Original"
        );
        assert!(
            !home
                .b
                .entry("sys1/A game 000.bin")
                .unwrap()
                .art
                .cover
                .exists()
        );
    }

    #[test]
    fn borrowed_cover_follows_a_format_change_without_losing_a_custom_override() {
        use crate::library::{files, media::SystemMedia};
        let dir = tempfile::tempdir().unwrap();
        let mut home = home(false);
        home.storage.private = dir.path().to_owned();
        let old = dir.path().join("scraped_media/sys0/covers/A game 000.jpg");
        files::replace(&old, b"old").unwrap();
        let mut games = example(1, 1, 0);
        let mut media = SystemMedia::load("sys0", &[], dir.path());
        for region in ["US", "EU"] {
            let name = format!("{region}/A game 000.bin");
            let mut game = Entry::game(
                games.systems[0].clone(),
                name.as_str().into(),
                &name,
                Default::default(),
            );
            media.apply(&mut game);
            assert_eq!(game.art.cover.path.as_ref(), Some(&old));
            games.games.push(game);
        }
        home.install(games, Default::default());
        let custom = dir.path().join("custom-art/favorite.png");
        home.b
            .entry_mut("sys0/EU/A game 000.bin")
            .unwrap()
            .art
            .cover
            .override_with(Some(custom.clone()));
        let new = old.with_extension("png");
        std::fs::rename(&old, &new).unwrap();
        let mut downloads = Downloads::default();
        downloads.pending.push(Download {
            key: "sys0/A game 000.bin".into(),
            rom: "A game 000.bin".into(),
            changes: scraper::Changes {
                images: vec![(Slot::Cover, new)],
                ..Default::default()
            },
        });
        downloads.publish(&mut home, &mut graphics::Cache::new(1024));
        let mut rescan = SystemMedia::load("sys0", &[], dir.path());
        for game in home.b.games() {
            let mut fresh = game.clone();
            rescan.apply(&mut fresh);
            assert_eq!(
                game.art.cover.original(),
                fresh.art.cover.original(),
                "{}",
                game.key
            );
        }
        assert_eq!(
            home.b
                .entry("sys0/EU/A game 000.bin")
                .unwrap()
                .art
                .cover
                .path,
            Some(custom)
        );
    }

    #[test]
    fn downloads_wait_for_scans_and_moves_and_recompute_pagination() {
        let mut home = home(false);
        let mut images = graphics::Cache::new(1024);
        let mut downloads = Downloads::default();
        home.install(example(1, 15, 0), Default::default());
        home.tab(crate::library::browser::ALL);
        let entry = home.b.selected().unwrap();
        let key = entry.key.clone();
        let hero = PathBuf::from("/artwork/game.png");
        downloads.pending.push(Download {
            key: key.clone(),
            rom: entry.rom().unwrap().into(),
            changes: scraper::Changes {
                images: vec![(Slot::Hero, hero.clone())],
                ..Default::default()
            },
        });
        home.reading = true;
        downloads.publish(&mut home, &mut images);
        assert_eq!(home.b.pages(), 1);
        home.install(example(1, 15, 0), Default::default());
        downloads.publish(&mut home, &mut images);
        assert_eq!(home.b.selected().unwrap().art.hero.path, Some(hero));
        assert_eq!(home.b.capacity(), home.layout().capacity());
        assert_eq!(home.b.pages(), 2);
        home.tab(crate::library::shelf::HOME);
        home.b.begin_move();
        downloads.pending.push(Download {
            key: key.clone(),
            rom: "/other/library".into(),
            changes: scraper::Changes {
                fields: [("desc".into(), "Different game".into())].into(),
                ..Default::default()
            },
        });
        downloads.publish(&mut home, &mut images);
        assert!(home.b.moving());
        assert_eq!(downloads.pending.len(), 1);
        home.drop_item(false);
        downloads.publish(&mut home, &mut images);
        assert!(downloads.pending.is_empty());
        assert_eq!(home.b.entry(&key).unwrap().field("desc"), "");
    }
}
