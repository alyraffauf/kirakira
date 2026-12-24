use super::*;
use crate::{
    library::prefs::Prefs,
    services::{
        account::{Account, Login, Retro},
        achievements::{self, Book, Library, Sync, cache},
        net::{self, Error},
    },
};

impl Online {
    pub fn stop_sync(&mut self) {
        if let Some((request, _)) = self.syncing.take() {
            request.cancel();
        }
        if let Some(request) = self.badges.take() {
            request.cancel();
        }
        self.sync_again = None;
    }
    fn prioritize_badges(&mut self) {
        if let Some((ticket, manual)) = self.syncing.take() {
            ticket.cancel();
            self.sync_again = Some(manual || self.sync_again == Some(true));
        }
        if let Some(ticket) = self.badges.take() {
            ticket.cancel();
        }
    }
}
fn account(env: &mut Env, ctx: &JObject) -> net::Result<Retro> {
    if let Some(Login::Retro(r)) = keystore::read(env, ctx, Account::Retro)? {
        Ok(r)
    } else {
        Err(Error::Credentials)
    }
}
fn saved(env: &mut Env, ctx: &JObject, name: &str) -> net::Result<Prefs> {
    maybe(env, |env| system::prefs(env, ctx, name)).ok_or(Error::Storage)
}

#[test]
fn showing_badges_preserves_manual_sync_priority() {
    for (manual, queued, expected) in [
        (true, None, true),
        (false, Some(true), true),
        (false, None, false),
    ] {
        let request = Cancel::default();
        let mut online = Online {
            syncing: Some((request.clone(), manual)),
            sync_again: queued,
            ..Default::default()
        };
        online.prioritize_badges();
        assert!(request.cancelled());
        assert_eq!(online.sync_again, Some(expected));
        online.stop_sync();
        assert!(online.sync_again.is_none());
    }
}
impl Runtime {
    pub fn update_score(&mut self) {
        if self.role != 0 {
            return;
        }
        self.h.progress = if self.h.info.account.is_empty() {
            String::new()
        } else {
            self.h
                .b
                .highlighted()
                .and_then(|e| self.h.book.score(&e.key))
                .map(|s| s.label())
                .or_else(|| {
                    self.h
                        .book
                        .count()
                        .filter(|&n| n > 0)
                        .map(|n| n.to_string())
                })
                .unwrap_or_default()
        };
    }
    pub fn update_matches(&mut self) {
        let connected = !self.h.info.account.is_empty();
        self.h
            .b
            .update_matches(|k| connected && self.h.book.id(k).is_some());
        self.update_score();
    }
    pub fn sync_trophies(&mut self, env: &mut Env, manual: bool) -> Result<()> {
        if self.h.info.account.is_empty() || !self.h.b.loaded {
            return Ok(());
        }
        if self.online.syncing.is_some() || self.online.badges.is_some() {
            self.online.sync_again = Some(manual || self.online.sync_again == Some(true));
            return Ok(());
        }
        let now = wall();
        let fingerprint = self.h.b.fingerprint.clone();
        if !self.h.book.plan(manual, now, &fingerprint).library {
            return Ok(());
        }
        let ticket = Cancel::default();
        self.online.syncing = Some((ticket.clone(), manual));
        self.h.info.achievement_status = "Syncing RetroAchievements…".into();
        let library = Library::snapshot(&self.h.b);
        let (main, id, context) = (self.main.clone(), self.id, self.context.clone());
        let (version, root) = (self.h.version.clone(), self.h.storage.private.clone());
        self.online.network(env)?.post(env, move |env| {
            let book = (|| -> net::Result<Book> {
                Ok(Book {
                    sets: saved(env, &context, "sets")?,
                    earned: saved(env, &context, "earned")?,
                })
            })();
            let mut next = None;
            let result = (|| -> net::Result<Option<String>> {
                let book = book?;
                let plan = book.plan(manual, now, &fingerprint);
                if !plan.library {
                    next = Some((book, Prefs::default()));
                    return Ok(None);
                }
                ticket.check()?;
                // Publish previously saved matches before waiting on the network.
                let previous = book.clone();
                let valid = ticket.clone();
                main.post(env, move |env| {
                    Runtime::with(env, id, (), |env, rt| {
                        if !valid.cancelled() {
                            rt.h.book = previous;
                            rt.update_matches();
                            rt.changed(env)?;
                        }
                        Ok(())
                    })
                })
                .map_err(|_| {
                    clear(env);
                    Error::Storage
                })?;
                let mut job = Sync {
                    book,
                    hashes: Prefs::default(),
                    library,
                    plan,
                    cancel: ticket.clone(),
                };
                let result = (|| {
                    job.hashes = saved(env, &context, "hashes")?;
                    let account = account(env, &context)?;
                    job.run(
                        &mut Http::new(env, &version, ticket.clone()),
                        &account,
                        &root,
                        now,
                    )
                })();
                next = Some((job.book, job.hashes));
                result.map(Some)
            })();
            if ticket.cancelled() {
                return Ok(());
            }
            main.post(env, move |env| {
                Runtime::with(env, id, (), |env, rt| {
                    if ticket.cancelled() {
                        return Ok(());
                    }
                    rt.online.syncing = None;
                    if fingerprint != rt.h.b.fingerprint {
                        let again = rt.online.sync_again.take().unwrap_or(false);
                        return rt.sync_trophies(env, manual || again);
                    }
                    if let Some((mut book, mut hashes)) = next {
                        system::write(env, &rt.context, "hashes", &mut hashes)?;
                        system::write(env, &rt.context, "sets", &mut book.sets)?;
                        system::write(env, &rt.context, "earned", &mut book.earned)?;
                        rt.h.book = book;
                        rt.update_matches();
                    }
                    let status = match result {
                        Err(e) => achievements::failure(e).into(),
                        Ok(None) => format!("RetroAchievements  ·  {}", rt.h.info.account),
                        Ok(Some(message)) => message,
                    };
                    if manual && rt.visible {
                        rt.message(env, &status)?;
                    }
                    rt.h.info.achievement_status = status;
                    rt.continue_sync(env)
                })
            })
        })
    }
    fn continue_sync(&mut self, env: &mut Env) -> Result<()> {
        if let Some(manual) = self.online.sync_again.take() {
            self.sync_trophies(env, manual)?;
        }
        self.changed(env)
    }
    pub fn view_badges(&mut self, env: &mut Env, key: &str) -> Result<()> {
        let Some(game) = self
            .h
            .book
            .id(key)
            .filter(|_| !self.h.info.account.is_empty())
        else {
            return self.message(env, "No matched achievements for this title.");
        };
        let title = self
            .h
            .b
            .entry(key)
            .map(|e| e.title.clone())
            .unwrap_or_else(|| "Achievements".into());
        self.sheets.push(
            &mut self.h,
            Sheet::info("Achievements", "Loading achievements…"),
        );
        let serial = self.sheets.serial;
        // Give the requested title priority over a library refresh. Both
        // writers own the same saved score, so never publish them concurrently.
        self.online.prioritize_badges();
        let ticket = Cancel::default();
        self.online.badges = Some(ticket.clone());
        let (main, id, ctx) = (self.main.clone(), self.id, self.context.clone());
        let (version, root) = (self.h.version.clone(), self.h.storage.private.clone());
        self.online.network(env)?.post(env, move |env| {
            let result = account(env, &ctx).and_then(|profile| {
                cache::badges(
                    &mut Http::new(env, &version, ticket.clone()),
                    &profile,
                    &root,
                    game,
                    &ticket,
                )
            });
            if ticket.cancelled() {
                return Ok(());
            }
            main.post(env, move |env| {
                Runtime::with(env, id, (), |env, rt| {
                    if ticket.cancelled() {
                        return Ok(());
                    }
                    rt.online.badges = None;
                    let text = match result {
                        Ok(data) => {
                            if !data.offline {
                                let b = &mut rt.h.book;
                                data.score.update(game, &mut b.sets, &mut b.earned);
                                system::write(env, &rt.context, "earned", &mut b.earned)?;
                                system::write(env, &rt.context, "sets", &mut b.sets)?;
                            }
                            if data.text.trim().is_empty() {
                                "No achievements listed for this game.".into()
                            } else {
                                data.text
                            }
                        }
                        Err(e) => achievements::failure(e).into(),
                    };
                    if rt.sheets.serial == serial {
                        rt.sheets.replace(
                            &mut rt.h,
                            Sheet::article(
                                format!("{title}  ·  Achievements"),
                                text,
                                vec![Choice::new("", "Back", Command::Back)],
                            ),
                        );
                    }
                    rt.continue_sync(env)
                })
            })
        })?;
        self.changed(env)
    }
}
