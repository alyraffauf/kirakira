use crate::android::{
    management::{Connection, Quick, service, status},
    *,
};
use crate::{
    launcher::pages::Access,
    sessions::now::{self, Session},
};
use crate::{
    launcher::panels::{Body, Sheet},
    players::intent::Intent,
    sessions::tracking::Probe,
};
use runtime::Runtime;
use std::sync::{Arc, OnceLock, atomic::Ordering};

#[derive(Default)]
pub struct State {
    pub connection: Option<Connection>,
    closing: Option<Arc<OnceLock<now::Closed>>>,
    checking: jobs::InFlight,
    revision: u64,
    probing: jobs::InFlight,
    again: bool,
}
impl State {
    // The worker and its reply hold the second reference. If the reply is
    // rejected, the next action can still consume the provider's result.
    fn take_closed(&mut self, playing: &mut now::Playing) -> Option<now::Closed> {
        let result = Arc::get_mut(self.closing.as_mut()?)?.take();
        self.closing = None;
        let result = result?;
        for session in &result.games {
            playing.remove(session);
        }
        Some(result)
    }
}
impl Runtime {
    pub(super) fn closing_sessions(&mut self) -> bool {
        if self
            .session
            .games
            .management
            .take_closed(&mut self.session.games.playing)
            .is_some()
        {
            self.session.games.sync(&mut self.h);
            self.update_session_list();
        }
        self.session.games.management.closing.is_some()
    }

    pub fn access_changed(&self) -> bool {
        self.session.games.management.revision != service::REVISION.load(Ordering::Relaxed)
    }
    pub fn check_management(&mut self, env: &mut Env) -> Result<()> {
        if self.host.role != 0 || self.session.games.management.checking.active() {
            return Ok(());
        }
        let checking = self.session.games.management.checking.start();
        let (main, ctx, id) = (
            self.host.main.clone(),
            self.host.context.clone(),
            self.host.id,
        );
        self.host.worker.post(env, move |env| {
            let (access, connection) = status(env, &ctx);
            let revision = service::REVISION.load(Ordering::Relaxed);
            main.post(env, move |env| {
                Runtime::with(env, id, (), |env, rt| {
                    let state = &mut rt.session.games.management;
                    drop(checking);
                    state.revision = revision;
                    rt.h.info.access = access;
                    rt.h.info.provider = connection.as_ref().map_or("Shizuku", Connection::name);
                    state.connection = connection;
                    rt.probe_games(env)?;
                    rt.changed(env)
                })
            })
        })
    }
    pub fn setup_management(&mut self, env: &mut Env) -> Result<()> {
        let id = self.host.id;
        match self.h.info.access {
            Access::NotInstalled | Access::Ready => {
                let s = Sheet::info(
                    "Game management",
                    "Resume works without setup. Game management lets you close games and find emulators opened outside KiraKira.\n\nCompatible AYN and Retroid handhelds connect automatically. On other devices, install and start Shizuku, then grant KiraKira permission.",
                );
                self.forms.sheets.push(&mut self.h, s);
            }
            Access::Stopped => {
                let i = Intent {
                    package: service::MANAGER.into(),
                    ..Default::default()
                };
                if !self.external(env, &i, None)? {
                    self.message(env, "Open Shizuku and start the service.")?;
                }
            }
            Access::Permission => {
                let main = self.host.main.clone();
                self.host.worker.post(env, move |env| {
                    let requested = service::request(env);
                    main.delay(env, 500, move |env| {
                        Runtime::with(env, id, (), |env, rt| {
                            if !requested {
                                rt.message(env, "Start Shizuku and grant access to KiraKira.")?;
                            }
                            rt.check_management(env)
                        })
                    })
                })?;
            }
        }
        self.changed(env)
    }
    pub fn system_key(&mut self, env: &mut Env, action: Quick) -> Result<()> {
        let Some(backend) = self.session.games.management.connection.clone() else {
            return self.message(env, "Connect game management first.");
        };
        self.forms.sheets.pop();
        let id = self.host.id;
        let main = self.host.main.clone();
        let worker = self.host.worker.clone();
        self.host.main.delay(
            env,
            if action == Quick::Screenshot { 330 } else { 0 },
            move |env| {
                Runtime::with(env, id, (), |env, rt| {
                    if !rt.life.visible {
                        return Ok(());
                    }
                    worker.post(env, move |env| {
                        if !backend.quick(env, action) {
                            main.post(env, move |env| {
                                Runtime::with(env, id, (), |env, rt| {
                                    rt.message(env, "Could not use this system control.")?;
                                    rt.check_management(env)
                                })
                            })?;
                        }
                        Ok(())
                    })
                })
            },
        )?;
        self.changed(env)
    }
    pub fn close_sessions(
        &mut self,
        env: &mut Env,
        requested: Vec<Session>,
        index: usize,
    ) -> Result<()> {
        if self.closing_sessions() || self.session.games.launching {
            return Ok(());
        }
        let Some(provider) = self.session.games.management.connection.clone() else {
            return self.message(env, "Game management is no longer connected.");
        };
        let all = self.session.games.playing.snapshot();
        let close_apps = self.h.prefs.flag(now::CLOSE_APPS, true);
        let closing = Arc::new(OnceLock::new());
        let reply = closing.clone();
        let (id, main, serial) = (
            self.host.id,
            self.host.main.clone(),
            self.forms.sheets.serial,
        );
        super::LAUNCHES.post(env, move |env| {
            reply.get_or_init(|| {
                now::close(&requested, &all, close_apps, &[], |pkg| {
                    provider.stop(env, pkg)
                })
            });
            main.post(env, move |env| {
                Runtime::with(env, id, (), |env, rt| {
                    drop(reply);
                    let Some(result) = rt
                        .session
                        .games
                        .management
                        .take_closed(&mut rt.session.games.playing)
                    else {
                        return Ok(());
                    };
                    rt.session.games.sync(&mut rt.h);
                    if rt.forms.sheets.serial == serial {
                        rt.sessions_changed(env, index)?;
                    } else {
                        rt.update_session_list();
                    }
                    if result.failed > 0 {
                        rt.message(
                            env,
                            if result.games.is_empty() {
                                "Could not close the session. Check game management."
                            } else {
                                "Some sessions could not be closed."
                            },
                        )?;
                        rt.check_management(env)?;
                    } else if !result.games.is_empty() {
                        rt.message(
                            env,
                            &match result.games.as_slice() {
                                [s] => format!("Closed {}", s.title),
                                games => format!("Closed {} sessions", games.len()),
                            },
                        )?;
                    }
                    rt.changed(env)
                })
            })
        })?;
        self.session.games.management.closing = Some(closing);
        self.session.games.generation += 1;
        Ok(())
    }
    pub(super) fn update_session_list(&mut self) {
        let Some(view) = self
            .forms
            .sheets
            .stack
            .iter()
            .position(|s| matches!(s.body, Body::Sessions))
        else {
            return;
        };
        let old = self.forms.sheets.stack[view].list.index;
        let Some(next) = self
            .session
            .games
            .playing
            .refresh_selection(&mut self.session.games.snapshot, old)
        else {
            return;
        };
        self.forms.sheets.stack.truncate(view);
        self.forms.sheets.serial += 1;
        if !self.session.games.snapshot.is_empty() {
            let mut s =
                crate::launcher::panels::sessions::list(&self.session.games.snapshot, next, wall());
            s.focus(self.h.panel(), s.list.index);
            self.forms.sheets.stack.push(s);
        }
    }
    fn probing(&mut self, generation: u64) -> bool {
        self.life.active
            && self.life.visible
            && self.session.games.generation == generation
            && !self.session.games.launching
            && !self.closing_sessions()
    }
    fn probe_done(&mut self, env: &mut Env) -> Result<()> {
        if std::mem::take(&mut self.session.games.management.again) {
            self.probe_games(env)?;
        }
        Ok(())
    }
    pub fn probe_games(&mut self, env: &mut Env) -> Result<()> {
        let gen_id = self.session.games.generation;
        if self.host.role != 0 || !self.probing(gen_id) || !self.h.b.loaded() {
            return Ok(());
        }
        let Some(provider) = self.session.games.management.connection.clone() else {
            return Ok(());
        };
        if self.session.games.management.probing.active() {
            self.session.games.management.again = true;
            return Ok(());
        }
        self.session.games.management.again = false;
        let probing = self.session.games.management.probing.start();
        let tracked = self.session.games.playing.snapshot();
        let (id, main, app) = (
            self.host.id,
            self.host.main.clone(),
            self.h.application.clone(),
        );
        self.host.worker.post(env, move |env| {
            let probe = Probe::capture(tracked, &app, || provider.tasks(env));
            let alive = provider.alive(env, &probe.packages());
            main.post(env, move |env| {
                Runtime::with(env, id, (), |env, rt| {
                    if !rt.probing(gen_id) {
                        drop(probing);
                        return rt.probe_done(env);
                    }
                    let Some(alive) = alive else {
                        drop(probing);
                        return rt.probe_done(env);
                    };
                    let discovery = probe.reconcile(&mut rt.session.games.playing, &rt.h.b, alive);
                    rt.session.games.sync(&mut rt.h);
                    rt.update_session_list();
                    rt.changed(env)?;
                    let Some(discovery) = discovery else {
                        drop(probing);
                        return rt.probe_done(env);
                    };
                    let main = rt.host.main.clone();
                    let posted = rt.host.worker.post(env, move |env| {
                        let results = discovery.resolve(wall());
                        main.post(env, move |env| {
                            Runtime::with(env, id, (), |env, rt| {
                                if rt.probing(gen_id) {
                                    for session in results.into_iter().rev() {
                                        rt.session.games.playing.adopt(session);
                                    }
                                    rt.session.games.sync(&mut rt.h);
                                    rt.update_session_list();
                                    rt.changed(env)?;
                                }
                                drop(probing);
                                rt.probe_done(env)
                            })
                        })
                    });
                    if posted.is_err() {
                        if rt.session.games.management.again {
                            clear(env);
                        }
                        if let Err(error) = rt.probe_done(env) {
                            report(env, &format!("Game probe retry failed: {error}"));
                        }
                    }
                    posted
                })
            })
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rejected_close_reply_invalidates_the_stopped_session_before_retry() {
        let mut playing = now::Playing::default();
        assert!(playing.launch(
            Session {
                key: "app:net.example.game".into(),
                pkg: "net.example.game".into(),
                title: "Game".into(),
                ..Default::default()
            },
            true
        ));
        let requested = playing.snapshot();
        let reply = Arc::new(OnceLock::new());
        let mut state = State {
            closing: Some(reply.clone()),
            ..Default::default()
        };
        reply
            .set(now::close(&requested, &requested, false, &[], |_| true))
            .unwrap();
        assert!(state.take_closed(&mut playing).is_none());
        drop(reply);
        assert!(state.take_closed(&mut playing).is_some());
        assert!(state.closing.is_none());
        assert!(playing.is_empty());
        now::close(&requested, &playing.snapshot(), false, &[], |_| {
            panic!("stale close")
        });
    }
}
