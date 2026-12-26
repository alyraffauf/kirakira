pub const ARTEMIS: &str = "%STREAM_ARTEMIS%";
pub const MOONLIGHT: &str = "%STREAM_MOONLIGHT%";
pub const GAMEHUB: &str = "%PC_GAMEHUB%";
pub const RETROARCH: &str = "%EMULATOR_RETROARCH%";
#[derive(Clone, Debug)]
pub struct Command {
    pub label: String,
    pub launcher: String,
    pub args: Vec<String>,
    pub source: Option<String>,
}
impl Command {
    pub fn parse(label: &str, template: &str) -> Self {
        let mut words = words(template).into_iter();
        let launcher = words.next().unwrap_or_default();
        let args: Vec<_> = words.collect();
        let source = match launcher.as_str() {
            ARTEMIS => Some("ARTEMIS"),
            MOONLIGHT => Some("MOONLIGHT"),
            GAMEHUB => Some("GAMEHUB"),
            _ if args.iter().any(|a| a == "%EXTRA_shortcut_path%=%ROM%") => Some("DESKTOP"),
            _ => args
                .iter()
                .find_map(|a| a.strip_prefix("%EXTRA_game_source%="))
                .filter(|v| !v.is_empty()),
        }
        .map(str::to_owned);
        Self {
            label: label.to_owned(),
            launcher,
            args,
            source,
        }
    }
    pub fn display(&self) -> String {
        if self.launcher == RETROARCH {
            format!("RetroArch  ·  {}", self.label)
        } else {
            self.label.trim_end_matches(" (Standalone)").to_owned()
        }
    }
    pub fn compatible(&self, ext: &str) -> bool {
        let Some(required) = &self.source else {
            return true;
        };
        let ext = shortcut_source(ext);
        ext == *required
            || matches!(
                (required.as_str(), ext.as_str()),
                ("ARTEMIS", "MOONLIGHT") | ("MOONLIGHT", "ARTEMIS") | ("GAMEHUB", "STEAM")
            )
    }
    pub fn emulator_key(&self) -> Option<&str> {
        match self.launcher.as_str() {
            ARTEMIS => Some("ARTEMIS"),
            MOONLIGHT => Some("MOONLIGHT"),
            GAMEHUB => Some("GAMEHUB"),
            launch => launch.strip_prefix("%EMULATOR_")?.strip_suffix('%'),
        }
    }
}
pub fn shortcut_source(ext: &str) -> String {
    match ext.to_ascii_uppercase().as_str() {
        "STEAMAPPID" => "STEAM",
        "PCGAME" => "CUSTOM_GAME",
        s => s,
    }
    .into()
}
/// ES-DE quoting rules for intent arguments. This never invokes a shell.
pub fn words(line: &str) -> Vec<String> {
    let mut words = Vec::new();
    let mut current = String::new();
    let mut quoted = None;
    let mut started = false;
    let mut chars = line.chars().peekable();
    while let Some(ch) = chars.next() {
        if let Some(q) = quoted {
            if ch == q {
                quoted = None;
            } else if q == '"' && ch == '\\' && matches!(chars.peek(), Some('"' | '\\')) {
                current.push(chars.next().unwrap());
            } else {
                current.push(ch);
            }
        } else if matches!(ch, '\'' | '"') {
            quoted = Some(ch);
            started = true;
        } else if ch.is_whitespace() {
            if started {
                words.push(std::mem::take(&mut current));
                started = false;
            }
        } else {
            current.push(ch);
            started = true;
        }
    }
    if started {
        words.push(current);
    }
    words
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn preserves_quotes_empty_extras_and_escapes() {
        assert_eq!(
            words(r#"%X% %EXTRA%="a b" '' "p\"q\\d" 'd:\games' !!"#),
            ["%X%", "%EXTRA%=a b", "", "p\"q\\d", "d:\\games", "!!"]
        );
    }
}
