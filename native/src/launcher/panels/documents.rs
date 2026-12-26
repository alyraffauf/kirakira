//! Stable request codes allow the picker to survive activity recreation.
use super::*;
use crate::{
    library::{files, prefs::CUSTOM_LABEL, storage},
    players::intent::{Intent, READ_URI},
};
use std::path::Path;
impl Document {
    pub fn takes_art_key(request: i32) -> bool {
        matches!(request, 1006 | 1007)
    }
    pub fn code(&self) -> i32 {
        match self {
            Self::Export => 1001,
            Self::Import => 1002,
            Self::Screenshots => 1003,
            Self::Image(Custom::Wallpaper { upper: false }) => 1004,
            Self::Image(Custom::Wallpaper { upper: true }) => 1005,
            Self::Image(Custom::Cover(_)) => 1006,
            Self::Image(Custom::Hero(_)) => 1007,
            Self::Root => 1008,
            Self::Extra => 1009,
            Self::Track => 1010,
        }
    }
    pub fn request(n: i32, key: Option<String>) -> Option<Self> {
        Some(match n {
            1001 => Self::Export,
            1002 => Self::Import,
            1003 => Self::Screenshots,
            1004 | 1005 => Self::Image(Custom::Wallpaper { upper: n == 1005 }),
            1006 => Self::Image(Custom::Cover(key?)),
            1007 => Self::Image(Custom::Hero(key?)),
            1008 => Self::Root,
            1009 => Self::Extra,
            1010 => Self::Track,
            _ => return None,
        })
    }
    pub fn intent(&self) -> Intent {
        let mut i = Intent::action(if self == &Self::Export {
            "android.intent.action.CREATE_DOCUMENT"
        } else {
            "android.intent.action.OPEN_DOCUMENT"
        });
        i.mime = match self {
            Self::Image(_) => "image/*",
            Self::Track => "audio/*",
            Self::Import => "application/json",
            Self::Export => {
                i.string("android.intent.extra.TITLE", "kirakira-backup.json");
                "application/json"
            }
            _ => {
                let mut tree = Intent::action("android.intent.action.OPEN_DOCUMENT_TREE");
                tree.flags = READ_URI;
                return tree;
            }
        }
        .into();
        i.categories.push("android.intent.category.OPENABLE".into());
        i
    }
}
fn label(path: &Path) -> String {
    let leaf = files::name(path);
    let parent = path.parent().map_or("", files::name);
    if parent.is_empty() || leaf.is_empty() {
        path.display().to_string()
    } else {
        format!("{parent}/{leaf}")
    }
}
pub fn roots(h: &Home, candidates: Vec<(String, PathBuf)>) -> Sheet {
    use Command::*;
    let main = h.prefs.string("romRoot");
    let extras = storage::extras(&h.prefs);
    let title = if main.is_empty() {
        "Auto-detect".into()
    } else {
        label(Path::new(main))
    };
    let mut choices = vec![
        Choice::new(
            "folder-open-fill",
            format!("Primary ROM folder: {title}"),
            Pick(Document::Root),
        )
        .checked(true),
    ];
    if !main.is_empty() {
        choices.push(Choice::new(
            "arrows-clockwise",
            "Reset primary to Auto-detect",
            ResetRoot,
        ));
    }
    choices.push(Choice::new(
        "folder-simple-plus",
        "Add extra ROM folder (SD / internal)",
        Pick(Document::Extra),
    ));
    for dir in &extras {
        choices.push(Choice::new(
            "minus-circle",
            format!("Remove extra: {}", label(dir)),
            CloseExtra(dir.clone()),
        ));
    }
    for (name, path) in candidates {
        if (!main.is_empty() && files::same(&path, Path::new(main)))
            || extras.iter().any(|d| files::same(&path, d))
        {
            continue;
        }
        choices.push(Choice::new(
            "folder-open",
            format!("Use detected: {name}"),
            Root(path),
        ));
    }
    choices.push(Choice::new(
        "arrows-clockwise",
        "Rescan library",
        Route(crate::launcher::home::Route::Scan),
    ));
    Sheet::list("ROM folders", choices)
}
pub fn pictures(h: &Home) -> PathBuf {
    h.storage
        .primary()
        .unwrap_or(Path::new("/storage/emulated/0"))
        .join("Pictures/Screenshots")
}
pub fn screenshots(h: &Home) -> Sheet {
    let key = h.prefs.string("screenshotDir");
    let dir = pictures(h);
    let mut options = vec![
        Choice::new(
            "folder-open",
            "Choose folder…",
            Command::Pick(Document::Screenshots),
        ),
        Choice::new("pencil-simple", "Enter folder path…", Command::ScreenPath),
    ];
    if !key.eq_ignore_ascii_case(&dir.to_string_lossy()) {
        options.push(Choice::new(
            "squares-four",
            "Use Pictures/Screenshots",
            Command::Screenshots(dir),
        ));
    }
    if !key.is_empty() {
        options.push(Choice::new(
            "trash",
            "Clear screenshots folder",
            Command::Clear(ClearTarget::Screenshots),
        ));
    }
    let name = if key.is_empty() {
        "Screenshots folder".into()
    } else {
        format!("Screenshots: {}", label(Path::new(key)))
    };
    Sheet::list(name, options)
}
pub fn path(h: &Home) -> Sheet {
    let pref = h.prefs.string("screenshotDir");
    let initial = if pref.is_empty() {
        pictures(h).display().to_string()
    } else {
        pref.into()
    };
    Sheet::form(
        "Screenshots folder path",
        Form::FolderPath,
        vec![Field::new("Folder path", initial)],
        "Save",
    )
}
pub fn track(h: &Home) -> Sheet {
    let label = h.prefs.string(CUSTOM_LABEL);
    Sheet::list(
        if label.is_empty() {
            "Music track".into()
        } else {
            format!("Music track  ·  {label}")
        },
        vec![
            Choice::new(
                "folder-open",
                "Choose audio file",
                Command::Pick(Document::Track),
            ),
            Choice::new(
                "music-notes-duotone",
                "Use theme music",
                Command::Clear(ClearTarget::Track),
            ),
        ],
    )
}
pub fn wallpaper(h: &Home, upper: bool) -> Sheet {
    let title = crate::launcher::pages::wallpaper_title(h.dual, upper);
    let doc = Document::Image(Custom::Wallpaper { upper });
    Sheet::list(
        title,
        vec![
            Choice::new("folder-open", "Choose image", Command::Pick(doc)),
            Choice::new(
                "trash",
                "Clear wallpaper",
                Command::Clear(ClearTarget::Wallpaper { upper }),
            ),
        ],
    )
}
pub fn reset_wallpapers() -> Sheet {
    Sheet::prompt(
        "Reset wallpapers?",
        "Both screens will return to the current theme’s background.",
        "Reset wallpapers",
        Command::ResetWallpapers,
    )
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn picker_requests_round_trip_without_saving_a_uri() {
        for code in 1001..=1010 {
            let d = Document::request(code, Some("game-id".into())).unwrap();
            assert_eq!(d.code(), code);
            let intent = d.intent();
            assert!(intent.clips.is_empty() && intent.data.is_empty());
            assert_eq!(intent.mime.is_empty(), intent.action.ends_with("_TREE"));
        }
        assert!(Document::request(1006, None).is_none());
        assert!(Document::request(1007, None).is_none());
        assert!(Document::request(0, Some("x".into())).is_none());
    }
}
