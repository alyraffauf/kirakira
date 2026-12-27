//! UI ownership of network requests. Activity teardown cancels outstanding
//! work. Only a matching request can update a sheet or publish a result.
use crate::android::{http::Http, runtime::Runtime, *};
use crate::{
    launcher::panels::{Choice, Command, Sheet},
    players::intent::{Intent, VIEW},
    services::{account::Account, net::Cancel, update},
};

struct WorkerContext {
    id: i32,
    main: jobs::Queue,
    context: window::Context,
    version: String,
    root: std::path::PathBuf,
}
impl WorkerContext {
    fn new(rt: &Runtime) -> Self {
        Self {
            id: rt.host.id,
            main: rt.host.main.clone(),
            context: rt.host.context.clone(),
            version: rt.h.version.clone(),
            root: rt.h.storage.private.clone(),
        }
    }
}
mod downloads;
mod profiles;
mod trophies;
#[derive(Default)]
pub struct Online {
    update: Option<Cancel>,
    checking: Option<(Account, Cancel)>,
    syncing: Option<(Cancel, bool)>,
    badges: Option<Cancel>,
    sync_again: Option<bool>,
    developer: String,
    downloads: downloads::Downloads,
    network: Option<jobs::Queue>,
}
// Runs on the UI thread. A queue rejection leaves no active request or
// progress UI behind. Main-thread callbacks run after the caller returns.
fn request(
    queue: &jobs::Queue,
    env: &mut Env,
    work: impl FnOnce(&mut Env, Cancel) -> Result<()> + Send + 'static,
) -> Result<Cancel> {
    let token = Cancel::default();
    let worker = token.clone();
    queue.post(env, move |env| work(env, worker))?;
    Ok(token)
}

impl Online {
    fn network(&mut self, env: &mut Env) -> Result<jobs::Queue> {
        jobs::Queue::ensure_worker(&mut self.network, env, 2).cloned()
    }
    pub fn close(&mut self, env: &mut Env) {
        self.downloads.close(env);
        if let Some(q) = self.network.take() {
            q.close(env);
        }
        self.stop_sync();
        if let Some((_, t)) = self.checking.take() {
            t.cancel();
        }
        if let Some(t) = self.update.take() {
            t.cancel();
        }
    }
}
fn release_sheet(current: &str, release: update::Release) -> Sheet {
    let mut buttons = vec![];
    let mut notes = release.notes;
    if let Some(url) = release.download {
        buttons.push(Choice::new("", "Download APK", Command::Web(url)));
    } else {
        notes = format!("Open the release page to download this version.\n\n{notes}");
    }
    buttons.push(Choice::new("", "Release page", Command::Web(release.page)));
    buttons.push(Choice::new("", "Later", Command::Back));
    Sheet::article(
        format!("KiraKira {current}  →  {}", release.version),
        notes,
        buttons,
    )
}
impl Runtime {
    pub fn check_updates(&mut self, env: &mut Env) -> Result<()> {
        if self.online.update.is_some() {
            return self.message(env, "Checking for updates…");
        }
        let (main, id, version) = (self.host.main.clone(), self.host.id, self.h.version.clone());
        let ticket = request(&self.online.network(env)?, env, move |env, ticket| {
            let result = update::check(&mut Http::new(env, &version, ticket.clone()), &version);
            if ticket.cancelled() {
                return Ok(());
            }
            main.post(env, move |env| {
                Runtime::with(env, id, (), |env, rt| {
                    if rt.online.update.take_if(|t| t.same(&ticket)).is_none() {
                        return Ok(());
                    }
                    rt.h.info.update = result.message;
                    if let Some(release) = result.available
                        && rt.life.visible()
                        && !rt.forms.sheets.open()
                    {
                        rt.forms
                            .sheets
                            .push(&mut rt.h, release_sheet(&version, release));
                    } else if rt.life.visible() {
                        rt.message(env, &rt.h.info.update)?;
                    }
                    rt.changed(env)
                })
            })
        })?;
        self.online.update = Some(ticket);
        self.h.info.update = "Checking for updates…".into();
        self.changed(env)
    }
    pub fn open_release(&mut self, env: &mut Env, url: &str) -> Result<()> {
        if !update::trusted(url, None, false) && !update::trusted(url, None, true) {
            return self.message(env, "Blocked untrusted release link.");
        }
        if !self.external(env, &Intent::uri(VIEW, url), None)? {
            return self.message(env, "No browser is available.");
        }
        Ok(())
    }
}
