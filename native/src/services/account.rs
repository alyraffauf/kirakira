//! Account contracts. Only the display name and the developer ID are
//! presented back to the UI. Never derive Debug for decrypted data.
use crate::{
    library::prefs::Prefs,
    players::intent::encode,
    services::net::{Client, Error, Provider, Request, Result},
};
use serde_json::Value;

#[derive(Clone, Copy)]
struct SecretKeys {
    iv: &'static str,
    ciphertext: &'static str,
}

pub(crate) const RETRO_USER: &str = "name";
const RETRO_KEY: SecretKeys = SecretKeys {
    iv: "iv",
    ciphertext: "key",
};
const STEAM_KEY: SecretKeys = SecretKeys {
    iv: "sgdb_iv",
    ciphertext: "sgdb_key",
};
pub(crate) const SCREEN_USER: &str = "ss_user";
const SCREEN_PASSWORD: SecretKeys = SecretKeys {
    iv: "ss_pass_iv",
    ciphertext: "ss_pass",
};
pub(crate) const DEVELOPER: &str = "ss_devid";
const DEV_PASSWORD: SecretKeys = SecretKeys {
    iv: "ss_devpass_iv",
    ciphertext: "ss_devpass",
};

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Account {
    SteamGrid,
    ScreenScraper,
    Retro,
}
impl Account {
    pub fn service(self) -> Provider {
        match self {
            Self::SteamGrid => Provider::Steam,
            Self::ScreenScraper => Provider::Screen,
            Self::Retro => Provider::Retro,
        }
    }
    pub fn name(self) -> &'static str {
        self.service().name()
    }
    pub fn file(self) -> &'static str {
        match self {
            Self::Retro => "account",
            _ => "scraper_account",
        }
    }
    pub fn alias(self) -> &'static str {
        match self {
            Self::Retro => "kirakira.retroachievements.v1",
            _ => "kirakira.scraper.v1",
        }
    }
    fn keys(self) -> &'static [&'static str] {
        match self {
            Self::Retro => &[RETRO_USER, RETRO_KEY.iv, RETRO_KEY.ciphertext],
            Self::SteamGrid => &[STEAM_KEY.iv, STEAM_KEY.ciphertext],
            Self::ScreenScraper => &[
                SCREEN_USER,
                SCREEN_PASSWORD.iv,
                SCREEN_PASSWORD.ciphertext,
                DEVELOPER,
                DEV_PASSWORD.iv,
                DEV_PASSWORD.ciphertext,
            ],
        }
    }
    pub fn connected(self, p: &Prefs) -> bool {
        self.keys().iter().all(|k| !p.string(k).is_empty())
    }
    pub fn clear(self, p: &mut Prefs) {
        for &key in self.keys() {
            p.remove(key);
        }
    }
    pub fn read(
        self,
        p: &Prefs,
        mut unlock: impl FnMut(&str, &str) -> Result<String>,
    ) -> Result<Option<Login>> {
        if self.keys().iter().all(|name| p.string(name).is_empty()) {
            return Ok(None);
        }
        if !self.connected(p) {
            return Err(Error::Credentials);
        }
        let mut decrypt = |keys: SecretKeys| unlock(p.string(keys.iv), p.string(keys.ciphertext));
        let login = match self {
            Self::SteamGrid => Login::Steam(decrypt(STEAM_KEY)?),
            Self::Retro => Login::Retro(Retro {
                user: p.string(RETRO_USER).into(),
                key: decrypt(RETRO_KEY)?,
            }),
            Self::ScreenScraper => Login::Screen(Screen {
                user: p.string(SCREEN_USER).into(),
                password: decrypt(SCREEN_PASSWORD)?,
                developer: p.string(DEVELOPER).into(),
                dev_password: decrypt(DEV_PASSWORD)?,
            }),
        };
        Ok(Some(login))
    }
}
#[derive(Clone)]
pub struct Retro {
    pub user: String,
    pub key: String,
}
impl Retro {
    pub fn fetch(&self, client: &mut impl Client, api: &str, args: &str) -> Result<Value> {
        serde_json::from_slice(&self.bytes(client, api, args)?).map_err(|_| Error::Invalid)
    }
    pub fn bytes(&self, client: &mut impl Client, api: &str, args: &str) -> Result<Vec<u8>> {
        let mut url = format!(
            "https://retroachievements.org/API/API_{api}.php?{args}&y={}",
            encode(&self.key)
        );
        if api != "GetGameList" {
            url.push_str("&u=");
            url.push_str(&encode(&self.user));
        }
        client.get(Request::api(Provider::Retro, &url))
    }
}
#[derive(Clone)]
pub struct Screen {
    pub user: String,
    pub password: String,
    pub developer: String,
    pub dev_password: String,
}
impl Screen {
    pub fn url(&self, endpoint: &str, args: &[(&str, &str)]) -> String {
        let mut out =
            format!("https://api.screenscraper.fr/api2/{endpoint}?softname=KiraKira&output=json");
        for &(k, v) in [
            ("devid", self.developer.as_str()),
            ("devpassword", &self.dev_password),
            ("ssid", &self.user),
            ("sspassword", &self.password),
        ]
        .iter()
        .chain(args)
        {
            if !v.is_empty() {
                out.push('&');
                out.push_str(k);
                out.push('=');
                out.push_str(&query_value(v));
            }
        }
        out
    }
}
pub fn query_value(s: &str) -> String {
    encode(s)
        .replace("%20", "+")
        .replace('!', "%21")
        .replace('~', "%7E")
        .replace('\'', "%27")
        .replace('(', "%28")
        .replace(')', "%29")
}
pub fn steam(client: &mut impl Client, key: &str, path: &str) -> Result<Value> {
    let url = format!("https://www.steamgriddb.com/api/v2/{path}");
    let mut request = Request::api(Provider::Steam, &url);
    request.bearer = Some(key);
    client.json(request)
}
pub enum Login {
    Steam(String),
    Retro(Retro),
    Screen(Screen),
}
impl Login {
    pub fn from_fields(account: Account, values: &[&str]) -> Option<Self> {
        if values
            .iter()
            .any(|v| v.trim().is_empty() || v.len() > 4096 || v.chars().any(char::is_control))
        {
            return None;
        }
        Some(match (account, values) {
            (Account::SteamGrid, [key]) => Self::Steam(key.trim().into()),
            (Account::Retro, [user, key]) => Self::Retro(Retro {
                user: user.trim().into(),
                key: key.trim().into(),
            }),
            (Account::ScreenScraper, [user, password, developer, dev_password]) => {
                Self::Screen(Screen {
                    user: user.trim().into(),
                    password: password.trim().into(),
                    developer: developer.trim().into(),
                    dev_password: dev_password.trim().into(),
                })
            }
            _ => return None,
        })
    }
    pub fn account(&self) -> Account {
        match self {
            Self::Retro(_) => Account::Retro,
            Self::Steam(_) => Account::SteamGrid,
            Self::Screen(_) => Account::ScreenScraper,
        }
    }
    pub fn verify(&self, client: &mut impl Client) -> Result<()> {
        let accepted = match self {
            Self::Steam(key) => steam(client, key, "search/autocomplete/mario")?["success"] == true,
            Self::Screen(profile) => {
                let url = profile.url("ssuserInfos.php", &[]);
                let json = client.json(Request::api(Provider::Screen, &url))?;
                let id = &json["response"]["ssuser"]["id"];
                id.as_str().is_some_and(|s| !s.trim().is_empty()) || id.as_u64().is_some()
            }
            Self::Retro(profile) => {
                let json = profile.fetch(client, "GetUserCompletionProgress", "c=1&o=0")?;
                let n = &json["Total"];
                n.as_u64()
                    .or_else(|| n.as_str()?.parse().ok())
                    .is_some_and(|n| n <= i32::MAX as u64)
                    && json["Results"].is_array()
            }
        };
        if accepted { Ok(()) } else { Err(Error::Denied) }
    }

    /// Stage a complete encrypted update. A failed second encryption or a
    /// superseded validation cannot partly replace a working account.
    pub fn prepare(&self, mut lock: impl FnMut(&str) -> Result<(String, String)>) -> Result<Prefs> {
        let mut data = Prefs::default();
        let mut store = |keys: SecretKeys, text: &str| -> Result<()> {
            let (iv, ciphertext) = lock(text)?;
            data.set(keys.iv, iv);
            data.set(keys.ciphertext, ciphertext);
            Ok(())
        };
        match self {
            Self::Steam(key) => store(STEAM_KEY, key)?,
            Self::Retro(r) => {
                store(RETRO_KEY, &r.key)?;
                data.set(RETRO_USER, r.user.as_str());
            }
            Self::Screen(s) => {
                store(SCREEN_PASSWORD, &s.password)?;
                store(DEV_PASSWORD, &s.dev_password)?;
                data.set(SCREEN_USER, s.user.as_str());
                data.set(DEVELOPER, s.developer.as_str());
            }
        }
        Ok(data)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    #[test]
    fn scraper_fields_remain_independent() {
        let s = Login::from_fields(Account::ScreenScraper, &["A", "B", "C", "D"]).unwrap();
        let mut p = s
            .prepare(|value| Ok((format!("iv-{value}"), format!("encoded-{value}"))))
            .unwrap();
        assert!(Account::ScreenScraper.connected(&p));
        assert_eq!(p.string("ss_user"), "A");
        assert_eq!(p.string("ss_pass_iv"), "iv-B");
        assert_eq!(p.string("ss_pass"), "encoded-B");
        assert_eq!(p.string("ss_devid"), "C");
        assert_eq!(p.string("ss_devpass_iv"), "iv-D");
        assert_eq!(p.string("ss_devpass"), "encoded-D");
        let login = Account::ScreenScraper
            .read(&p, |iv, ciphertext| Ok(format!("{iv}/{ciphertext}")))
            .unwrap();
        assert!(
            matches!(login, Some(Login::Screen(s)) if s.user == "A" && s.developer == "C"
            && s.password == "iv-B/encoded-B" && s.dev_password == "iv-D/encoded-D")
        );
        p.set("sgdb_iv", "iv");
        p.set("sgdb_key", "encoded");
        Account::SteamGrid.clear(&mut p);
        assert!(!Account::SteamGrid.connected(&p));
        assert!(Account::ScreenScraper.connected(&p));
        p.remove("ss_pass_iv");
        assert!(matches!(
            Account::ScreenScraper.read(&p, |_, _| unreachable!()),
            Err(Error::Credentials)
        ));
    }
    #[test]
    fn encrypted_changes_never_publish_a_partial_record() {
        let s = Login::from_fields(Account::ScreenScraper, &["A", "B", "C", "D"]).unwrap();
        assert!(
            s.prepare(|v| if v == "D" {
                Err(Error::Credentials)
            } else {
                Ok(("iv".into(), "encoded".into()))
            })
            .is_err()
        );
        assert!(Login::from_fields(Account::Retro, &["a", " "]).is_none());
        assert!(Login::from_fields(Account::SteamGrid, &["bad\nfield"]).is_none());
    }
    struct Fake(Value);
    impl Client for Fake {
        fn get(&mut self, r: Request) -> Result<Vec<u8>> {
            assert!(r.valid());
            assert!(!r.url.contains("unescaped value"));
            Ok(self.0.to_string().into_bytes())
        }
    }
    #[test]
    fn service_specific_probes_validate_before_save() {
        for (a, fields, reply) in [
            (
                Account::Retro,
                vec!["unescaped value", "test"],
                json!({"Total":0,"Results":[]}),
            ),
            (Account::SteamGrid, vec!["test"], json!({"success":true})),
            (
                Account::ScreenScraper,
                vec!["unescaped value", "test", "dev", "test"],
                json!({"response":{"ssuser":{"id":"account"}}}),
            ),
        ] {
            let login = Login::from_fields(a, &fields).unwrap();
            assert_eq!(login.verify(&mut Fake(reply)), Ok(()));
            assert_eq!(
                login.verify(&mut Fake(json!({"Total":3.2,"Results":[]}))),
                Err(Error::Denied)
            );
        }
    }
}
