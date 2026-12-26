use crate::library::{entry::Fields, files, xml};

use indexmap::IndexMap;
use std::{
    io::Read,
    path::{Path, PathBuf},
};
#[derive(Default)]
pub(super) struct GameList {
    pub(super) records: IndexMap<PathBuf, Fields>,
    pub(super) preferred: Option<String>,
}
impl GameList {
    pub(super) fn parse(&mut self, reader: impl Read, base: &Path) -> Result<(), xml::XmlError> {
        let mut has_root = false;
        let mut fields = Fields::new();
        let mut path = None;
        xml::visit(reader, xml::GAME_LIST, |parents, e| {
            let v = e.text.trim();
            match parents {
                [] if matches!(e.name.as_str(), "gameList" | "alternativeEmulator") => {
                    has_root = true
                }
                [section] if section.name == "alternativeEmulator" && e.name == "label" => {
                    self.preferred = Some(v.into());
                }
                [section, game]
                    if section.name == "gameList" && game.name == "game" && !v.is_empty() =>
                {
                    match e.name.as_str() {
                        "path" if !v.contains('\0') => {
                            let p = files::normalize(&base.join(v.replace('\\', "/")));
                            if p.starts_with(base) {
                                path = Some(p);
                            }
                        }
                        "name" | "sortname" | "hidden" | "favorite" | "altemulator" | "genre"
                        | "players" | "rating" | "desc" | "developer" | "publisher"
                        | "releasedate" | "playcount" => {
                            fields.insert(e.name, v.into());
                        }
                        _ => {}
                    }
                }
                [section] if section.name == "gameList" && e.name == "game" => {
                    if let Some(p) = path.take() {
                        self.records.insert(p, std::mem::take(&mut fields));
                    }
                    fields.clear();
                }
                _ => {}
            }
        })?;
        if !has_root {
            return Err(xml::XmlError::Malformed);
        }
        Ok(())
    }
}
