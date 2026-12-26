use crate::library::files::{self, extension, name};
use indexmap::IndexMap;
use std::{
    collections::HashSet,
    fs::Metadata,
    path::{Path, PathBuf},
};
fn cue_track(line: &str) -> Option<&str> {
    if !line.get(..4)?.eq_ignore_ascii_case("file") || !line[4..].starts_with(char::is_whitespace) {
        return None;
    }
    let s = line[4..].trim();
    if let Some(q) = s.strip_prefix('"') {
        q.split_once('"').map(|(track, _)| track.trim())
    } else {
        s.split_whitespace().next()
    }
}
fn parse_playlist_targets<'a>(
    owner: &'a Path,
    root: &'a Path,
    text: &'a str,
    cue: bool,
) -> impl Iterator<Item = PathBuf> + 'a {
    text.split(['\r', '\n']).filter_map(move |line| {
        let line = line.trim_start_matches('\u{feff}').trim();
        let target = if cue { cue_track(line)? } else { line };
        if target.is_empty() || (!cue && target.starts_with('#')) || target.contains('\0') {
            return None;
        }
        let path = files::normalize(&owner.with_file_name(target.replace('\\', "/")));
        path.starts_with(root).then_some(path)
    })
}
/// Drops the files that a playlist or cue sheet under `root` stands in for.
pub(crate) fn unreferenced(
    mut candidates: IndexMap<PathBuf, Metadata>,
    root: &Path,
    warnings: &mut Vec<String>,
) -> IndexMap<PathBuf, Metadata> {
    let mut hidden = HashSet::new();
    for (owner, info) in &candidates {
        let cue = extension(owner).eq_ignore_ascii_case("cue");
        if (!cue && !extension(owner).eq_ignore_ascii_case("m3u"))
            || !info.is_file()
            || info.len() > 1_048_576
        {
            continue;
        }
        let Ok(bytes) = files::read(owner, 1_048_576) else {
            warnings.push(format!("Could not read {}", name(owner)));
            continue;
        };
        // Legacy comments may contain non-UTF-8 bytes even when all paths are ASCII.
        let text = String::from_utf8_lossy(&bytes);
        for path in parse_playlist_targets(owner, root, &text, cue) {
            if let Ok(other) = path.metadata()
                && files::identity(info) != files::identity(&other)
            {
                hidden.insert(files::identity(&other));
            }
        }
    }
    candidates.retain(|_, meta| !hidden.contains(&files::identity(meta)));
    candidates
}

#[test]
fn targets_resolve_relative_to_the_playlist_and_stay_under_root() {
    let root = Path::new("/roms");
    let owner = root.join("game/list.m3u");
    assert_eq!(
        parse_playlist_targets(
            &owner,
            root,
            "\u{feff}# comment\r..\\disc.bin\n../../escape\ninvalid\0",
            false
        )
        .collect::<Vec<_>>(),
        [root.join("disc.bin")]
    );
    assert_eq!(
        parse_playlist_targets(
            &owner,
            root,
            "FILE \"track one.bin\" BINARY\nTRACK 01 AUDIO",
            true
        )
        .collect::<Vec<_>>(),
        [root.join("game/track one.bin")]
    );
}
