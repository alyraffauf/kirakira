//! Account contracts. Only the display name and the developer ID are
//! presented back to the UI. Never derive Debug for decrypted data.
use crate::{
    library::prefs::Prefs,
    players::intent::encode,
    services::net::{Client, Error, Provider, Request, Result},
};
use serde_json::Value;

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
            Self::Retro => &["name", "iv", "key"],
            Self::SteamGrid => &["sgdb_iv", "sgdb_key"],
            Self::ScreenScraper => &[
                "ss_user",
                "ss_pass_iv",
                "ss_pass",
                "ss_devid",
                "ss_devpass_iv",
                "ss_devpass",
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
        let k = self.keys();
        if k.iter().all(|name| p.string(name).is_empty()) {
            return Ok(None);
        }
        if !self.connected(p) {
            return Err(Error::Credentials);
        }
        let v = |i: usize| p.string(k[i]);
        let login = match self {
            Self::SteamGrid => Login::Steam(unlock(v(0), v(1))?),
            Self::Retro => Login::Retro(Retro {
                user: v(0).into(),
                key: unlock(v(1), v(2))?,
            }),
            Self::ScreenScraper => Login::Screen(Screen {
                user: v(0).into(),
                password: unlock(v(1), v(2))?,
                developer: v(3).into(),
                dev_password: unlock(v(4), v(5))?,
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
        let k = self.account().keys();
        let mut store = |i: usize, text: &str| -> Result<()> {
            let (iv, ciphertext) = lock(text)?;
            data.set(k[i], iv);
            data.set(k[i + 1], ciphertext);
            Ok(())
        };
        match self {
            Self::Steam(key) => store(0, key)?,
            Self::Retro(r) => {
                store(1, &r.key)?;
                data.set(k[0], r.user.as_str());
            }
            Self::Screen(s) => {
                store(1, &s.password)?;
                store(4, &s.dev_password)?;
                data.set(k[0], s.user.as_str());
                data.set(k[3], s.developer.as_str());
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
        let mut p = s.prepare(|_| Ok(("iv".into(), "encoded".into()))).unwrap();
        assert!(Account::ScreenScraper.connected(&p));
        assert_eq!(p.string("ss_user"), "A");
        assert_eq!(p.string("ss_devpass"), "encoded");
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
