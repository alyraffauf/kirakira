//! Sign-in and disconnection sheets. Never prefill a password or API key.
use super::*;
use crate::launcher::pages::Info;

pub fn login(a: Account, info: &Info, developer: &str) -> Sheet {
    let fields = match a {
        Account::Retro => vec![
            Field::new("Username", &info.account),
            Field::password("Web API key"),
        ],
        Account::SteamGrid => vec![Field::password("SteamGridDB API key")],
        Account::ScreenScraper => vec![
            Field::new("Username", &info.scraper_user),
            Field::password("Password"),
            Field::new("Developer ID", developer),
            Field::password("Developer password"),
        ],
    };
    let i = fields.iter().position(|f| f.value.is_empty()).unwrap_or(0);
    let mut sheet = Sheet::form(a.name(), Form::Login(a), fields, "Connect");
    sheet.list.index = i;
    sheet
}
pub fn provider(a: Account) -> Sheet {
    Sheet::list(
        a.name(),
        vec![
            Choice::new(
                "pencil-simple",
                if a == Account::SteamGrid {
                    "Change API key"
                } else {
                    "Change account"
                },
                Command::Connect(a),
            ),
            Choice::new(
                "minus-circle",
                format!("Disconnect {}", a.name()),
                Command::ConfirmDisconnect(a),
            ),
        ],
    )
}
pub fn disconnect(a: Account) -> Sheet {
    let name = a.name();
    let text = if a == Account::Retro {
        "Remove this account and its saved progress from this device. Your RetroAchievements account will stay intact.".to_string()
    } else {
        format!("Remove the {name} credentials from this device.")
    };
    Sheet::prompt(
        format!("Disconnect {name}?"),
        text,
        "Disconnect",
        Command::Disconnect(a),
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn secrets_are_not_restored_to_the_editor() {
        let info = Info {
            account: "user".into(),
            scraper_user: "scraper".into(),
            ..Default::default()
        };
        for a in [Account::Retro, Account::SteamGrid, Account::ScreenScraper] {
            let mut s = login(a, &info, "dev");
            assert!(s.secure());
            let f = s.field_mut(s.list.index).unwrap();
            assert!(f.secret && f.value.is_empty());
            f.value = "test-value".into();
            assert!(!format!("{s:?}").contains("test-value"));
            let prompt = disconnect(a);
            assert_eq!(prompt.options[prompt.list.index].command, Command::Back);
        }
    }
}
