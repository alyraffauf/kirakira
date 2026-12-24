//! UI ownership of network requests. Activity teardown cancels outstanding
//! work. Only a matching request can update a sheet or publish a result.
use crate::android::{http::Http, runtime::Runtime, *};
use crate::{
    launcher::panels::{Choice, Command, Sheet},
    players::intent::{Intent, VIEW},
    services::{account::Account, net::Cancel, update},
};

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
impl Online {
    fn begin_update(&mut self) -> Option<Cancel> {
        if self.update.is_some() {
            return None;
        }
        let token = Cancel::default();
        self.update = Some(token.clone());
        Some(token)
    }
    fn finish_update(&mut self, token: &Cancel) -> bool {
        self.update.take_if(|c| c.same(token)).is_some()
    }
    fn network(&mut self, env: &mut Env) -> Result<jobs::Queue> {
        if self.network.is_none() {
            self.network = Some(jobs::Queue::worker(env, 2)?);
        }
        Ok(self.network.as_ref().unwrap().clone())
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
        let Some(ticket) = self.online.begin_update() else {
            return self.message(env, "Checking for updates…");
        };
        self.h.info.update = "Checking for updates…".into();
        let (main, id, version) = (self.main.clone(), self.id, self.h.version.clone());
        self.online.network(env)?.post(env, move |env| {
            let result = update::check(&mut Http::new(env, &version, ticket.clone()), &version);
            if ticket.cancelled() {
                return Ok(());
            }
            main.post(env, move |env| {
                Runtime::with(env, id, (), |env, rt| {
                    if !rt.online.finish_update(&ticket) {
                        return Ok(());
                    }
                    rt.h.info.update = result.message;
                    if let Some(release) = result.available
                        && rt.visible
                        && !rt.sheets.open()
                    {
                        rt.sheets.push(&mut rt.h, release_sheet(&version, release));
                    } else if rt.visible {
                        rt.message(env, &rt.h.info.update)?;
                    }
                    rt.changed(env)
                })
            })
        })?;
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
