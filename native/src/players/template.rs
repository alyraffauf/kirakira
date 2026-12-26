use super::{
    LaunchError,
    intent::{self, Extra, Intent},
};
use crate::library::{catalog::Command, entry::Entry, files, storage::Storage};
use regex::Regex;
use std::{path::Path, sync::LazyLock};
pub(super) fn shortcut(path: &Path, max: usize) -> Result<String, LaunchError> {
    if !path.is_file() {
        return Err(LaunchError::InvalidShortcut);
    }
    let text = files::text(path, max).map_err(|_| LaunchError::InvalidShortcut)?;
    let s = text.trim_start_matches('\u{feff}').trim();
    if s.is_empty() {
        return Err(LaunchError::InvalidShortcut);
    }
    Ok(s.into())
}
pub(super) fn expand(
    raw: &str,
    package: &str,
    storage: &Storage,
    file: &Path,
    label: &str,
) -> Result<String, LaunchError> {
    static TOKENS: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new("%(?:BASENAME|ROMRAW|ROM|GAMEDIRRAW|GAMEDIR|ROMNAME|FILENAME)%").unwrap()
    });
    let internal = storage
        .private
        .parent()
        .and_then(Path::parent)
        .and_then(Path::to_str)
        .unwrap_or("/data/user/0");
    let argument = raw
        .replace("%ANDROIDPACKAGE%", package)
        .replace("%INTERNALDATA%", internal)
        .replace(
            "%EXTERNALDATA%",
            storage.primary().and_then(Path::to_str).unwrap_or(""),
        );
    let plain = TOKENS.replace_all(&argument, "");
    if plain.contains('%') || plain.split('/').any(|p| p == "..") {
        return Err(LaunchError::UnsupportedArgument(label.into()));
    }
    Ok(TOKENS
        .replace_all(&argument, |c: &regex::Captures| match &c[0] {
            "%BASENAME%" => files::stem(file),
            "%ROM%" | "%ROMRAW%" => file.to_str().unwrap_or(""),
            "%GAMEDIR%" | "%GAMEDIRRAW%" => file.parent().and_then(Path::to_str).unwrap_or(""),
            _ => files::name(file),
        })
        .into_owned())
}
fn document(storage: &Storage, e: &Entry, file: &Path) -> Result<String, LaunchError> {
    let get = |p: &Path| {
        storage
            .document_id(p)
            .ok_or(LaunchError::StorageUnavailable)
    };
    let folder = file
        .ancestors()
        .nth(e.key.matches('/').count())
        .ok_or(LaunchError::StorageUnavailable)?;
    Ok(format!(
        "content://com.android.externalstorage.documents/tree/{}/document/{}",
        intent::encode(&get(folder)?),
        intent::encode(&get(file)?)
    ))
}
pub(super) fn extra(kind: &str, raw: &str, arg: String, label: &str) -> Result<Extra, LaunchError> {
    let invalid = |kind| LaunchError::InvalidArgument {
        kind,
        label: label.into(),
    };
    Ok(match kind {
        "EXTRA" => Extra::String(arg),
        "EXTRABOOL" => Extra::Boolean(match arg.trim().to_ascii_lowercase().as_str() {
            "true" | "1" => true,
            "false" | "0" => false,
            _ => return Err(invalid("boolean")),
        }),
        "EXTRAINTEGER" => Extra::Int(arg.parse().map_err(|_| LaunchError::InvalidGameId)?),
        "EXTRALONG" => Extra::Long(arg.trim().parse().map_err(|_| invalid("numeric"))?),
        "EXTRAFLOAT" => Extra::Float(
            arg.trim()
                .parse::<f32>()
                .ok()
                .filter(|v| v.is_finite())
                .ok_or_else(|| invalid("float"))?,
        ),
        "EXTRASTRINGARRAY" => Extra::Strings(match raw {
            "%ROM%" | "%ROMRAW%" | "%ROMSAF%" | "%ROMPROVIDER%" => vec![arg],
            _ if arg.is_empty() => vec![],
            _ => arg.split(',').map(str::to_string).collect(),
        }),
        _ => return Err(LaunchError::UnsupportedCommand(label.into())),
    })
}
pub(super) fn template(
    launch: &mut Intent,
    c: &Command,
    e: &Entry,
    storage: &Storage,
    application: &str,
    shortcut: impl Fn(&Path, usize) -> Result<String, LaunchError>,
) -> Result<(), LaunchError> {
    let file = e.rom().ok_or(LaunchError::NoGame)?;
    let rom = file.to_str().ok_or(LaunchError::InvalidPath)?;
    launch.flags |= intent::CLEAR_TOP;
    let unsupported = || LaunchError::UnsupportedCommand(c.label.clone());
    for word in &c.args {
        if matches!(
            word.as_str(),
            "%ACTIVITY_CLEAR_TOP%" | "%ACTIVITY_CLEAR_TASK%"
        ) {
            continue;
        }
        let (prefix, raw) = word.split_once('=').ok_or_else(unsupported)?;
        let key = prefix
            .strip_prefix('%')
            .and_then(|s| s.strip_suffix('%'))
            .filter(|s| !s.is_empty())
            .ok_or_else(unsupported)?;
        // ES-DE's Vita shortcut contains one title ID, not a path or a
        // comma-delimited command. Read only the selected .psvita file.
        if key == "EXTRAARRAY_AppStartParameters" && raw == "-r,%INJECT%=%BASENAME%.psvita" {
            if !files::extension(file).eq_ignore_ascii_case("psvita") {
                return Err(LaunchError::InvalidVitaShortcut);
            }
            let id = shortcut(file, 64)?;
            if id.len() != 9 || !id.bytes().all(|b| b.is_ascii_alphanumeric()) {
                return Err(LaunchError::InvalidTitleId);
            }
            launch.extras.insert(
                "AppStartParameters".into(),
                Extra::Strings(vec!["-r".into(), id]),
            );
            continue;
        }
        let arg = match raw {
            "%ROM%" | "%ROMRAW%" => rom.into(),
            "%ROMSAF%" => document(storage, e, file)?,
            "%ROMPROVIDER%" => {
                let uri = format!("content://{application}.rom{}", intent::path(rom));
                launch.flags |= intent::READ_URI;
                launch.clips.push(uri.clone());
                uri
            }
            "%INJECT%=%ROM%" => shortcut(file, 4096)?,
            _ => expand(raw, launch.package(), storage, file, &c.label)?,
        };
        match key {
            "ACTION" => launch.action = arg,
            "CATEGORY" => launch.categories.push(arg),
            "DATA" => {
                launch.data = if arg.starts_with('/') {
                    format!("file://{}", intent::path(&arg))
                } else if arg.starts_with("file:///")
                    && (raw.contains("%ROM%") || raw.contains("%ROMRAW%"))
                {
                    format!("file://{}", intent::path(&arg[7..]))
                } else {
                    arg
                }
            }
            "MIMETYPE" => launch.mime = arg,
            _ => {
                let (kind, name) = key
                    .split_once('_')
                    .filter(|(_, v)| !v.is_empty())
                    .ok_or_else(unsupported)?;
                launch
                    .extras
                    .insert(name.into(), extra(kind, raw, arg, &c.label)?);
            }
        }
    }
    Ok(())
}
