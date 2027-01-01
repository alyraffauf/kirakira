//! Parse the appfilter.xml mapping used by many Android icon packs.
use crate::library::{entry::Component, xml};
use std::collections::HashMap;

pub fn parse(input: &[u8]) -> Result<HashMap<Component, String>, xml::XmlError> {
    let mut icons = HashMap::new();
    xml::visit(input, xml::CONFIG, |_, element| {
        if element.name != "item" {
            return;
        }
        let Some(component) = element
            .attr("component")
            .and_then(|s| s.strip_prefix("ComponentInfo{"))
            .and_then(|s| s.strip_suffix('}'))
            .and_then(Component::parse)
        else {
            return;
        };
        let Some(drawable) = element.attr("drawable") else {
            return;
        };
        if !drawable.is_empty()
            && drawable
                .bytes()
                .all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == b'_')
        {
            icons.insert(component, drawable.to_owned());
        }
    })?;
    Ok(icons)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn appfilter_maps_valid_components() {
        let xml = br#"<resources><item component="ComponentInfo{a.b/.Main}" drawable="icon_main"/><item component="bad" drawable="bad"/><item component="ComponentInfo{c.d/.Main}" drawable="../bad"/></resources>"#;
        let icons = parse(xml).unwrap();
        assert_eq!(icons.len(), 1);
        assert_eq!(icons[&Component::parse("a.b/.Main").unwrap()], "icon_main");
    }
}

use std::sync::{OnceLock, RwLock};
static PACKS: OnceLock<RwLock<Vec<(String, String)>>> = OnceLock::new();
pub fn packs() -> Vec<(String, String)> {
    PACKS.get_or_init(Default::default).read().unwrap().clone()
}
pub fn set_packs(packs: Vec<(String, String)>) {
    *PACKS.get_or_init(Default::default).write().unwrap() = packs;
}

static MAPPINGS: OnceLock<RwLock<HashMap<String, HashMap<Component, String>>>> = OnceLock::new();
pub fn cached(pack: &str) -> Option<HashMap<Component, String>> {
    MAPPINGS
        .get_or_init(Default::default)
        .read()
        .unwrap()
        .get(pack)
        .cloned()
}
pub fn remember(pack: &str, icons: HashMap<Component, String>) {
    MAPPINGS
        .get_or_init(Default::default)
        .write()
        .unwrap()
        .insert(pack.into(), icons);
}
pub fn invalidate() {
    MAPPINGS
        .get_or_init(Default::default)
        .write()
        .unwrap()
        .clear();
}
