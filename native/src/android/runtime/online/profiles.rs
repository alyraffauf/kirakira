use super::*;
use crate::{
    launcher::{home::Info, pages::Link, panels::accounts},
    library::prefs::Prefs,
    services::{
        account::{Account, DEVELOPER, Login, RETRO_USER, SCREEN_USER},
        achievements,
        net::{self, Error},
    },
};

impl Online {
    fn cancel_check(&mut self, account: Account) {
        if let Some((_, ticket)) = self.checking.take_if(|(a, _)| *a == account) {
            ticket.cancel();
        }
    }
    pub fn read_profiles(&mut self, env: &mut Env, context: &JObject, info: &mut Info) {
        for account in [Account::Retro, Account::SteamGrid] {
            self.read_profile(env, context, info, account);
        }
    }
    fn read_profile(
        &mut self,
        env: &mut Env,
        context: &JObject,
        info: &mut Info,
        account: Account,
    ) {
        let prefs =
            maybe(env, |env| system::prefs(env, context, account.file())).unwrap_or_default();
        self.apply_profile(info, account, &prefs);
    }
    fn apply_profile(&mut self, info: &mut Info, account: Account, p: &Prefs) {
        if account == Account::Retro {
            info.account = p.string(RETRO_USER).into();
            info.achievement_status = if info.account.is_empty() {
                "Connect RetroAchievements".into()
            } else {
                format!("RetroAchievements  ·  {}", info.account)
            };
        } else {
            info.steam = Account::SteamGrid.connected(p);
            info.scraper_user = p.string(SCREEN_USER).into();
            self.developer = p.string(DEVELOPER).into();
        }
    }
}
impl Runtime {
    fn load_profile(&mut self, env: &mut Env, a: Account) {
        self.online
            .read_profile(env, &self.host.context, &mut self.h.info, a);
    }
    pub fn profile_link(&mut self, env: &mut Env, link: Link) -> Result<()> {
        match link {
            Link::Disconnect => self
                .forms
                .sheets
                .push(&mut self.h, accounts::disconnect(Account::Retro)),
            Link::SteamGrid if self.h.info.steam => self
                .forms
                .sheets
                .push(&mut self.h, accounts::provider(Account::SteamGrid)),
            Link::ScreenScraper if !self.h.info.scraper_user.is_empty() => self
                .forms
                .sheets
                .push(&mut self.h, accounts::provider(Account::ScreenScraper)),
            Link::SteamGrid => return self.open_login(env, Account::SteamGrid),
            Link::ScreenScraper => return self.open_login(env, Account::ScreenScraper),
            Link::Retro => return self.open_login(env, Account::Retro),
            _ => {}
        }
        self.changed(env)
    }
    pub fn open_login(&mut self, env: &mut Env, a: Account) -> Result<()> {
        let sheet = accounts::login(a, &self.h.info, &self.online.developer);
        self.forms.sheets.push(&mut self.h, sheet);
        self.changed(env)
    }
    fn checking_status(&mut self, a: Account, status: String) {
        if a == Account::Retro {
            self.h.info.achievement_status = status;
        } else {
            self.h.info.scrape_status = status;
        }
    }
    pub fn verify_login(&mut self, env: &mut Env, login: Login) -> Result<()> {
        if self.online.checking.is_some() {
            return self.message(env, "Already checking an account.");
        }
        let a = login.account();
        let (main, id, version) = (self.host.main.clone(), self.host.id, self.h.version.clone());
        let ticket = request(&self.online.network(env)?, env, move |env, ticket| {
            let result = login
                .verify(&mut Http::new(env, &version, ticket.clone()))
                .and_then(|_| ticket.check())
                .and_then(|_| keystore::prepare(env, &login));
            if ticket.cancelled() {
                return Ok(());
            }
            main.post(env, move |env| {
                Runtime::with(env, id, (), |env, rt| {
                    if ticket.cancelled() {
                        return Ok(());
                    }
                    rt.online.checking = None;
                    let previous = rt.h.info.account.clone();
                    let status = result.and_then(|mut fields| {
                        maybe(env, |env| {
                            system::write(env, &rt.host.context, a.file(), &mut fields)
                        })
                        .ok_or(Error::Credentials)
                    });
                    if let Err(error) = status {
                        let notice = connection_error(a, error);
                        rt.checking_status(a, notice.clone());
                        rt.message(env, &notice)?;
                    } else {
                        if a != Account::Retro {
                            rt.stop_downloads();
                        }
                        rt.load_profile(env, a);
                        if a == Account::Retro {
                            rt.online.stop_sync();
                            if !previous.eq_ignore_ascii_case(&rt.h.info.account) {
                                rt.forget_progress(env, &previous)?;
                            }
                            rt.sync_trophies(env, true)?;
                        } else {
                            rt.checking_status(a, format!("{} connected", a.name()));
                        }
                        rt.message(env, &format!("{} connected", a.name()))?;
                    }
                    rt.changed(env)
                })
            })
        })?;
        self.online.checking = Some((a, ticket));
        self.forms.sheets.clear();
        self.checking_status(a, format!("Checking {}…", a.name()));
        self.changed(env)
    }
    pub fn disconnect(&mut self, env: &mut Env, a: Account) -> Result<()> {
        self.online.cancel_check(a);
        let previous = self.h.info.account.clone();
        if maybe(env, |env| {
            keystore::clear_account(env, &self.host.context, a)
        })
        .is_none()
        {
            return self.message(env, "Could not remove this account.");
        }
        if a != Account::Retro {
            self.stop_downloads();
        }
        self.forms.sheets.clear();
        self.load_profile(env, a);
        if a == Account::Retro {
            self.online.stop_sync();
            self.forget_progress(env, &previous)?;
        } else {
            self.checking_status(a, format!("{} disconnected", a.name()));
        }
        self.changed(env)
    }
    fn forget_progress(&mut self, env: &mut Env, user: &str) -> Result<()> {
        let mut earned = system::prefs(env, &self.host.context, "earned")?;
        achievements::clear(&mut earned);
        system::write(env, &self.host.context, "earned", &mut earned)?;
        self.h.book.earned = Default::default();
        self.update_matches();
        let (root, user) = (self.h.storage.private.clone(), user.to_string());
        self.online.network(env)?.post(env, move |_| {
            achievements::cache::clear_badges(&root, &user);
            Ok(())
        })
    }
}

#[test]
fn changing_scrapers_preserves_achievement_progress() {
    let mut online = Online::default();
    let mut info = Info::default();
    let mut account = Prefs::default();
    account.set(RETRO_USER, "player");
    online.apply_profile(&mut info, Account::Retro, &account);
    info.achievement_status = "Syncing RetroAchievements…".into();
    for provider in [Account::SteamGrid, Account::ScreenScraper] {
        online.apply_profile(&mut info, provider, &Prefs::default());
        assert_eq!(info.account, "player");
        assert_eq!(info.achievement_status, "Syncing RetroAchievements…");
    }
    online.apply_profile(&mut info, Account::Retro, &Prefs::default());
    assert!(info.account.is_empty());
    assert_eq!(info.achievement_status, "Connect RetroAchievements");
}

#[test]
fn disconnect_only_cancels_verification_for_that_account() {
    let ticket = Cancel::default();
    let mut online = Online {
        checking: Some((Account::ScreenScraper, ticket.clone())),
        ..Default::default()
    };
    online.cancel_check(Account::SteamGrid);
    assert!(!ticket.cancelled() && online.checking.is_some());
    online.cancel_check(Account::ScreenScraper);
    assert!(ticket.cancelled() && online.checking.is_none());
}

fn connection_error(a: Account, e: net::Error) -> String {
    let name = a.name();
    match e {
        Error::Credentials => format!("Could not save {name} credentials securely on this device."),
        Error::Denied => {
            format!("{name} declined the credentials. Check the fields and try again.")
        }
        Error::Limited(_) => format!("{name} rate limit reached. Try again later."),
        Error::Insecure => format!("Could not verify a secure connection to {name}."),
        _ => format!("Could not reach {name}. Check your connection and try again."),
    }
}
