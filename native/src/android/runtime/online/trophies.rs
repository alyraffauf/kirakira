use super::*;
use crate::{
    library::prefs::Prefs,
    services::{
        account::{Account, Login, Retro},
        achievements::{self, Book, Library, Sync, SyncScope, cache},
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
fn superseded_hash_progress_is_additive_even_after_pruning() {
    let mut hashes = Prefs::default();
    hashes.set("old stamp", "hash");
    hashes.flush(|_| Ok::<_, ()>(())).unwrap();
    hashes.set("new stamp", "computed");
    hashes.remove("old stamp");
    hashes.discard_removals();
    hashes
        .flush(|changes| {
            assert_eq!(changes.len(), 1);
            assert_eq!(changes[0].0, "new stamp");
            assert_eq!(changes[0].1, "computed");
            Ok::<_, ()>(())
        })
        .unwrap();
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
fn sync_worker(
    env: &mut Env,
    worker: WorkerContext,
    ticket: Cancel,
    library: Library,
    fingerprint: String,
    manual: bool,
    now: i64,
) -> Result<()> {
    let WorkerContext {
        id,
        main,
        context,
        root,
        version,
    } = worker;

    let mut next = None;
    let result = (|| -> net::Result<Option<String>> {
        let book = Book {
            sets: saved(env, &context, "sets")?,
            earned: saved(env, &context, "earned")?,
        };
        let scope = book.plan(manual, now, &fingerprint);
        if scope == SyncScope::None {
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
            scope,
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
    let completion = SyncCompletion {
        id,
        context,
        ticket,
        fingerprint,
        manual,
        next,
        result,
    };
    main.post(env, move |env| completion.publish(env))
}
struct SyncCompletion {
    id: i32,
    context: window::Context,
    ticket: Cancel,
    fingerprint: String,
    manual: bool,
    next: Option<(Book, Prefs)>,
    result: net::Result<Option<String>>,
}
impl SyncCompletion {
    fn publish(self, env: &mut Env) -> Result<()> {
        let Self {
            id,
            context,
            ticket,
            fingerprint,
            manual,
            mut next,
            result,
        } = self;
        // ROM stamps include file identity, size and modification time.
        // These results are reusable even if the account or scan changed.
        if ticket.cancelled() {
            if let Some((_, mut hashes)) = next {
                hashes.discard_removals();
                system::write(env, &context, "hashes", &mut hashes)?;
            }
            return Ok(());
        }
        Runtime::with(env, id, (), |env, rt| {
            rt.online.syncing = None;
            let stale = fingerprint != rt.h.b.fingerprint();
            if let Some((_, hashes)) = next.as_mut() {
                if stale {
                    hashes.discard_removals();
                }
                system::write(env, &rt.host.context, "hashes", hashes)?;
            }
            if stale {
                let again = rt.online.sync_again.take().unwrap_or(false);
                rt.h.info.achievement_status =
                    format!("RetroAchievements  ·  {}", rt.h.info.account);
                rt.sync_trophies(env, manual || again)?;
                return rt.changed(env);
            }
            if let Some((mut book, _)) = next {
                system::write(env, &rt.host.context, "sets", &mut book.sets)?;
                system::write(env, &rt.host.context, "earned", &mut book.earned)?;
                rt.h.book = book;
                rt.update_matches();
            }
            let status = match result {
                Err(e) => achievements::failure(e).into(),
                Ok(None) => format!("RetroAchievements  ·  {}", rt.h.info.account),
                Ok(Some(message)) => message,
            };
            if manual && rt.life.visible() {
                rt.message(env, &status)?;
            }
            rt.h.info.achievement_status = status;
            rt.continue_sync(env)
        })
    }
}
impl Runtime {
    pub fn update_score(&mut self) {
        if self.host.role != 0 {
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
        if self.h.info.account.is_empty() || !self.h.b.loaded() {
            return Ok(());
        }
        if self.online.syncing.is_some() || self.online.badges.is_some() {
            self.online.sync_again = Some(manual || self.online.sync_again == Some(true));
            return Ok(());
        }
        let now = wall();
        let fingerprint = self.h.b.fingerprint().to_owned();
        if self.h.book.plan(manual, now, &fingerprint) == SyncScope::None {
            return Ok(());
        }
        let library = Library::snapshot(&self.h.b);
        let worker = WorkerContext::new(self);
        let ticket = request(&self.online.network(env)?, env, move |env, ticket| {
            sync_worker(env, worker, ticket, library, fingerprint, manual, now)
        })?;
        self.online.syncing = Some((ticket, manual));
        self.h.info.achievement_status = "Syncing RetroAchievements…".into();
        Ok(())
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
        self.forms.sheets.push(
            &mut self.h,
            Sheet::info("Achievements", "Loading achievements…"),
        );
        if let Err(error) = self.fetch_badges(env, key, game, Some(self.forms.sheets.serial)) {
            self.forms.sheets.pop();
            return Err(error);
        }
        self.changed(env)
    }
    pub fn refresh_companion_score(&mut self, env: &mut Env, clock: i64) -> Result<()> {
        let Some(c) = self.session.companion.as_mut() else {
            return Ok(());
        };
        if self.online.badges.is_some()
            || self.h.info.account.is_empty()
            || self.h.hw.network.access != crate::device::Access::Online
        {
            return Ok(());
        }
        let Some(game) = self.h.book.id(&c.key) else {
            return Ok(());
        };
        c.last_score = clock;
        let key = c.key.clone();
        self.fetch_badges(env, &key, game, None)
    }
    fn publish_score(
        &mut self,
        env: &mut Env,
        game: i32,
        score: achievements::progress::Score,
    ) -> Result<()> {
        let Some(c) = &mut self.session.companion else {
            return self.save_score(env, game, &score);
        };
        let b = &mut self.h.book;
        score.update(game, &mut b.sets, &mut b.earned);
        c.last_score = now(env)?;
        let key = c.key.clone();
        let user = self.h.info.account.clone();
        // The companion holds a single game. Only the matching launcher
        // has the full account total, and a library refresh owns its writes.
        self.post_home(env, move |env, home| {
            if home.h.info.account == user
                && home.h.book.id(&key) == Some(game)
                && home.online.syncing.is_none()
                && home.online.badges.is_none()
            {
                home.save_score(env, game, &score)?;
                home.update_score();
            }
            Ok(())
        })
    }
    fn save_score(
        &mut self,
        env: &mut Env,
        game: i32,
        score: &achievements::progress::Score,
    ) -> Result<()> {
        let b = &mut self.h.book;
        score.update(game, &mut b.sets, &mut b.earned);
        system::write(env, &self.host.context, "earned", &mut b.earned)?;
        system::write(env, &self.host.context, "sets", &mut b.sets)
    }
    fn fetch_badges(
        &mut self,
        env: &mut Env,
        key: &str,
        game: i32,
        serial: Option<u64>,
    ) -> Result<()> {
        let key = key.to_owned();
        let user = self.h.info.account.clone();
        let (main, id, ctx) = (
            self.host.main.clone(),
            self.host.id,
            self.host.context.clone(),
        );
        let (version, root) = (self.h.version.clone(), self.h.storage.private.clone());
        let ticket = request(&self.online.network(env)?, env, move |env, ticket| {
            let result = account(env, &ctx).and_then(|profile| {
                if !profile.user.eq_ignore_ascii_case(&user) {
                    return Err(Error::Credentials);
                }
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
                                rt.publish_score(env, game, data.score)?;
                            }
                            if data.text.trim().is_empty() {
                                "No achievements listed for this game.".into()
                            } else {
                                data.text
                            }
                        }
                        Err(e) => achievements::failure(e).into(),
                    };
                    if serial == Some(rt.forms.sheets.serial) {
                        let title =
                            rt.h.b
                                .entry(&key)
                                .map_or("Game", |e| e.title.as_str())
                                .to_owned();
                        rt.forms.sheets.replace(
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
        // Give the requested title priority over a library refresh. Both
        // writers own the same saved score, so never publish them concurrently.
        if self.online.syncing.is_some() {
            self.h.info.achievement_status =
                format!("RetroAchievements  ·  {}", self.h.info.account);
        }
        self.online.prioritize_badges();
        self.online.badges = Some(ticket);
        Ok(())
    }
}
