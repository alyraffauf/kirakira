//! Small streaming visitor shared by ES-DE configuration, game lists and
//! ScreenScraper responses. Keep one path, never a full document tree.
use anyhow::{Result, bail, ensure};
use quick_xml::{Reader, XmlVersion, escape::resolve_predefined_entity, events::Event};
use std::io::{BufReader, Read};

pub struct Element {
    pub name: String,
    attrs: Vec<(String, String)>,
    pub text: String,
}
impl Element {
    pub fn attr(&self, name: &str) -> Option<&str> {
        self.attrs
            .iter()
            .find(|(k, _)| k == name)
            .map(|(_, v)| v.as_str())
    }
}
pub fn visit(reader: impl Read, mut close: impl FnMut(&[Element], Element)) -> Result<()> {
    let mut xml = Reader::from_reader(BufReader::with_capacity(64 * 1024, reader));
    xml.config_mut().expand_empty_elements = true;
    let mut stack = Vec::<Element>::new();
    let mut buf = Vec::new();
    loop {
        buf.clear();
        match xml.read_event_into(&mut buf)? {
            Event::Start(s) => {
                ensure!(stack.len() < 96, "Excessive XML nesting");
                let mut attrs = Vec::new();
                for attr in s.attributes() {
                    let attr = attr?;
                    attrs.push((
                        attr.key.0.to_owned(),
                        attr.normalized_value(XmlVersion::Implicit1_0)?.into_owned(),
                    ));
                }
                stack.push(Element {
                    name: s.name().0.into(),
                    text: String::new(),
                    attrs,
                });
            }
            Event::End(_) => {
                let Some(current) = stack.pop() else {
                    bail!("Unexpected XML closing tag")
                };
                close(&stack, current);
            }
            Event::DocType(_) => bail!("Unsupported document type"),
            Event::Eof => break,
            event => {
                if let Some(node) = stack.last_mut() {
                    match event {
                        Event::Text(s) if !s.trim().is_empty() || !node.text.is_empty() => {
                            node.text.push_str(&s)
                        }
                        Event::CData(s) => node.text.push_str(&s),
                        Event::GeneralRef(entity) => {
                            if let Some(c) = entity.resolve_char_ref()? {
                                node.text.push(c);
                            } else if let Some(s) = resolve_predefined_entity(&entity) {
                                node.text.push_str(s);
                            } else {
                                bail!("Unknown XML entity");
                            }
                        }
                        _ => {}
                    }
                    ensure!(node.text.len() <= 4 * 1024 * 1024, "XML value too large");
                }
            }
        }
    }
    ensure!(stack.is_empty(), "Incomplete XML");
    Ok(())
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn reads_multiple_sections_and_preserves_cdata() {
        let mut values = vec![];
        visit(
            r#"<a/> <b><c name="a&amp;b">one &amp; two &#x26; <![CDATA[<c>]]></c></b>"#.as_bytes(),
            |path, e| {
                if e.name == "c" {
                    assert_eq!(path[0].name, "b");
                    assert_eq!(e.attr("name"), Some("a&b"));
                    values.push(e.text);
                }
            },
        )
        .unwrap();
        assert_eq!(values, ["one & two & <c>"]);
        for raw in ["<a>", "<a></b>", "<a>&undefined;</a>", "<!DOCTYPE a><a/>"] {
            assert!(visit(raw.as_bytes(), |_, _| {}).is_err());
        }
    }
}
