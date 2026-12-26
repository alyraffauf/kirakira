use crate::players::intent::{Extra, Intent, encode};
use serde_json::Value;
use std::collections::HashMap;

#[derive(Debug, PartialEq, Eq, thiserror::Error)]
pub enum ShortcutError {
    #[error("Invalid JSON shortcut")]
    InvalidJson,
    #[error("Empty streaming shortcut")]
    Empty,
    #[error("Streaming shortcut needs a host Name or UUID")]
    MissingHost,
    #[error("Invalid host UUID in streaming shortcut")]
    InvalidUuid,
    #[error("Invalid numeric AppId in streaming shortcut")]
    InvalidAppId,
    #[error("Empty GameHub shortcut")]
    EmptyGameHub,
    #[error("Invalid steamAppId in GameHub shortcut")]
    InvalidSteamId,
    #[error("Invalid control character in GameHub ID")]
    InvalidGameId,
    #[error("GameHub shortcut needs steamAppId, id, or localGameId")]
    MissingGame,
}

#[derive(Default)]
struct Shortcut(HashMap<String, String>);
impl Shortcut {
    fn parse(input: &str) -> Result<Self, ShortcutError> {
        let mut fields = HashMap::new();
        let mut put = |key: &str, value: &str| {
            if !key.trim().is_empty() && !value.trim().is_empty() {
                fields.insert(key.trim().to_ascii_lowercase(), value.to_owned());
            }
        };
        if input.starts_with('{') {
            // Apply case-insensitive names in document order, like the text format.
            let parsed = serde_json::from_str::<serde_json::Map<String, Value>>(input)
                .map_err(|_| ShortcutError::InvalidJson)?;
            for (k, v) in parsed {
                match v {
                    Value::String(s) => put(&k, &s),
                    Value::Number(_) | Value::Bool(_) => put(&k, &v.to_string()),
                    _ => {}
                }
            }
        } else {
            for line in input.split(['\r', '\n']).map(str::trim) {
                if line.starts_with([';', '#']) || line.starts_with('[') && line.ends_with(']') {
                    continue;
                }
                if let Some((k, v)) = line.split_once(['=', ':']) {
                    put(k, v);
                }
            }
        }
        Ok(Self(fields))
    }
    fn raw_field(&self, keys: &[&str]) -> &str {
        keys.iter()
            .find_map(|k| self.0.get(*k))
            .map_or("", String::as_str)
    }
    fn field(&self, keys: &[&str]) -> &str {
        self.raw_field(keys).trim()
    }
    fn gamehub_id(&self, keys: &[&str]) -> Result<&str, ShortcutError> {
        let id = self.raw_field(keys);
        if id.contains(char::is_control) {
            return Err(ShortcutError::InvalidGameId);
        }
        Ok(id.trim())
    }
    fn flag(&self, keys: &[&str], default: bool) -> bool {
        match self.field(keys).to_ascii_lowercase().as_str() {
            "" => default,
            "yes" | "true" | "1" => true,
            _ => false,
        }
    }
}
fn uuid(value: &str) -> bool {
    value.len() == 36
        && value.bytes().enumerate().all(|(i, c)| {
            if matches!(i, 8 | 13 | 18 | 23) {
                c == b'-'
            } else {
                c.is_ascii_hexdigit()
            }
        })
}
pub fn moonlight(intent: &mut Intent, input: &str, fallback: &str) -> Result<(), ShortcutError> {
    let s = input.trim_start_matches('\u{feff}').trim();
    if s.is_empty() {
        return Err(ShortcutError::Empty);
    }
    let shorthand = !s.starts_with('{')
        && !s.contains(['\r', '\n'])
        && s.find(['|', '=', ':'])
            .is_some_and(|i| s.as_bytes()[i] == b'|');
    let kv = if shorthand {
        Shortcut::default()
    } else {
        Shortcut::parse(s)?
    };
    let (host, id, mut app, app_id) = if kv.0.is_empty() && !s.starts_with('{') {
        let (first, second) = s
            .split_once('|')
            .map_or((s, ""), |(a, b)| (a.trim(), b.trim()));
        if uuid(first) {
            if second.parse::<i32>().is_ok() {
                ("", first, "", second)
            } else {
                ("", first, second, "")
            }
        } else {
            (first, "", second, "")
        }
    } else {
        (
            kv.field(&["name", "host", "pc"]),
            kv.field(&["uuid", "hostuuid", "host_uuid"]),
            kv.field(&["appname", "app_name", "app"]),
            kv.field(&["appid", "app_id", "id"]),
        )
    };
    if host.is_empty() && id.is_empty() {
        return Err(ShortcutError::MissingHost);
    }
    if !id.is_empty() && !uuid(id) {
        return Err(ShortcutError::InvalidUuid);
    }
    if !app_id.is_empty() && app_id.parse::<i32>().is_err() {
        return Err(ShortcutError::InvalidAppId);
    }
    if app.is_empty() && app_id.is_empty() {
        app = fallback.trim();
    }
    intent.string("UUID", id);
    intent.string("Name", host);
    intent.string("AppId", app_id);
    intent.string("AppName", app);
    if kv.flag(&["hdr"], false) {
        intent.extras.insert("HDR".into(), Extra::Boolean(true));
    }
    Ok(())
}
pub fn gamehub(intent: &mut Intent, input: &str, fallback: &str) -> Result<(), ShortcutError> {
    let s = input.trim_start_matches('\u{feff}').trim();
    if s.is_empty() {
        return Err(ShortcutError::EmptyGameHub);
    }
    let kv = Shortcut::parse(s)?;
    let steam = match kv.field(&["steamappid", "steam_app_id", "appid"]) {
        "" => s.parse::<i32>().ok().filter(|i| *i > 0),
        id => Some(
            id.parse::<i32>()
                .ok()
                .filter(|i| *i > 0)
                .ok_or(ShortcutError::InvalidSteamId)?,
        ),
    };
    let id = kv.gamehub_id(&["id", "gameid", "game_id"])?;
    let local = kv.gamehub_id(&["localgameid", "local_game_id"])?;
    if steam.is_none() && id.is_empty() && local.is_empty() {
        return Err(ShortcutError::MissingGame);
    }
    let name = kv.field(&["localappname", "local_app_name", "name"]);
    intent.string("id", id);
    intent.string("localGameId", local);
    intent.string(
        "localAppName",
        if name.is_empty() {
            fallback.trim()
        } else {
            name
        },
    );
    intent.extras.insert(
        "autoStartGame".into(),
        Extra::Boolean(kv.flag(&["autostartgame", "autostart"], true)),
    );
    if intent.package() == "gamehub.lite" {
        intent.action = "gamehub.lite.LAUNCH_GAME".into();
        if let Some(steam) = steam {
            intent.string("steamAppId", &steam.to_string());
        }
    } else {
        let game_type = kv
            .field(&["gametype", "game_type"])
            .parse()
            .unwrap_or_default();
        let kind = kv.field(&["type"]).parse().unwrap_or(1);
        intent
            .extras
            .insert("gameType".into(), Extra::Int(game_type));
        intent.extras.insert("type".into(), Extra::Int(kind));
        if let Some(steam) = steam {
            intent.extras.insert("steamAppId".into(), Extra::Int(steam));
        }
        if !id.is_empty() {
            intent.string("localPkg", &format!("xj.gamehub.game{id}"));
        }
        intent.string(
            "therouter_path",
            &format!(
                "/launcher/ui/gamedetail/GameDetailActivity?id={}&type={kind}&localGameId={}",
                encode(id),
                encode(local)
            ),
        );
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn a_colon_delimited_title_can_contain_an_equals_sign() {
        let mut intent = Intent::default();
        moonlight(&mut intent, "Name: Studio\nAppName: A=B", "Fallback").unwrap();
        assert_eq!(intent.extras["AppName"], Extra::String("A=B".into()));
    }
    #[test]
    fn json_shortcut_uses_the_last_matching_field_in_document_order() {
        let raw = r#"{"Name":"Studio","AppName":"First"," appname ":"Last"}"#;
        // Hash iteration order used to make the same shortcut open different games.
        for _ in 0..32 {
            let mut intent = Intent::default();
            moonlight(&mut intent, raw, "").unwrap();
            assert_eq!(intent.extras["AppName"], Extra::String("Last".into()));
        }
    }
    #[test]
    fn id_and_name_keep_their_types() {
        let mut intent = Intent::default();
        moonlight(&mut intent, "host|Game: Chapter 1 = Survival", "").unwrap();
        assert_eq!(
            intent.extras["AppName"],
            Extra::String("Game: Chapter 1 = Survival".into())
        );
        let mut intent = Intent::default();
        moonlight(
            &mut intent,
            "12345678-1234-1234-1234-123456789abc|42",
            "unused",
        )
        .unwrap();
        assert_eq!(intent.extras["AppId"], Extra::String("42".into()));
        assert!(!intent.extras.contains_key("AppName"));
        moonlight(
            &mut intent,
            r#"{"pc":"desktop","hdr":true,"app_id":32}"#,
            "unused",
        )
        .unwrap();
        assert_eq!(intent.extras["HDR"], Extra::Boolean(true));
        for (bad, error) in [
            ("", ShortcutError::Empty),
            ("uuid=hi", ShortcutError::InvalidUuid),
            ("{}", ShortcutError::MissingHost),
            (
                r#"{"name":"cpu","appid":"bad"}"#,
                ShortcutError::InvalidAppId,
            ),
            ("|no host", ShortcutError::MissingHost),
        ] {
            assert_eq!(moonlight(&mut intent, bad, ""), Err(error));
        }
    }
    #[test]
    fn carriage_returns_separate_streaming_shortcut_fields() {
        let mut intent = Intent::default();
        moonlight(&mut intent, "Name=Studio\rAppName=Portal", "Fallback").unwrap();
        assert_eq!(intent.extras["Name"], Extra::String("Studio".into()));
        assert_eq!(intent.extras["AppName"], Extra::String("Portal".into()));
    }
    #[test]
    fn gamehub_encodes_route_values_but_keeps_the_original_extras() {
        let mut intent = Intent::default();
        gamehub(&mut intent, "id=1&admin=1#x\nlocalGameId=a%26 b&c", "").unwrap();
        assert_eq!(intent.extras["therouter_path"], Extra::String(
            "/launcher/ui/gamedetail/GameDetailActivity?id=1%26admin%3D1%23x&type=1&localGameId=a%2526%20b%26c".into()
        ));
        assert_eq!(intent.extras["id"], Extra::String("1&admin=1#x".into()));
        assert_eq!(
            intent.extras["localGameId"],
            Extra::String("a%26 b&c".into())
        );
        for input in [
            r#"{"id":"1\u0000x"}"#,
            r#"{"localGameId":"a\nb"}"#,
            r#"{"id":"\t1"}"#,
            r#"{"localGameId":"a\n"}"#,
        ] {
            assert_eq!(
                gamehub(&mut Intent::default(), input, ""),
                Err(ShortcutError::InvalidGameId)
            );
        }
    }

    #[test]
    fn lite_expects_string_ids() {
        let mut i = Intent::default();
        gamehub(&mut i, "123", "PC").unwrap();
        assert_eq!(i.extras["steamAppId"], Extra::Int(123));
        let mut i = Intent {
            package: "gamehub.lite".into(),
            ..Default::default()
        };
        gamehub(&mut i, "steam_app_id=123\nid=10\nautoStart=no", "PC").unwrap();
        assert_eq!(i.extras["steamAppId"], Extra::String("123".into()));
        assert_eq!(i.extras["autoStartGame"], Extra::Boolean(false));
        assert!(!i.extras.contains_key("type"));
        for (bad, error) in [
            ("-1", ShortcutError::MissingGame),
            ("0", ShortcutError::MissingGame),
            ("id=\nsteamappid=bad", ShortcutError::InvalidSteamId),
            ("{", ShortcutError::InvalidJson),
            ("", ShortcutError::EmptyGameHub),
        ] {
            assert_eq!(gamehub(&mut i, bad, "title"), Err(error));
        }
    }
}
