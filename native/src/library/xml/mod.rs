//! Small streaming visitor shared by ES-DE configuration, game lists and
//! ScreenScraper responses. Keep one path, never a full document tree.
pub(super) mod command;
use quick_xml::{Reader, XmlVersion, escape::resolve_predefined_entity, events::Event};
use std::io::{self, BufReader, Read};

pub struct Element {
    pub name: String,
    attrs: Vec<(String, String)>,
    pub text: String,
    start_bytes: usize,
}
impl Element {
    pub fn attr(&self, name: &str) -> Option<&str> {
        self.attrs
            .iter()
            .find(|(k, _)| k == name)
            .map(|(_, v)| v.as_str())
    }
}
#[derive(Clone, Copy)]
pub struct XmlLimits {
    pub max_input_bytes: u64,
    pub max_depth: usize,
    pub max_attrs_per_element: usize,
    pub max_attr_bytes: usize,
    pub max_text_bytes: usize,
    pub max_total_buffered_bytes: usize,
}

pub const CONFIG: XmlLimits = XmlLimits {
    max_input_bytes: 16 * 1024 * 1024,
    max_depth: 96,
    max_attrs_per_element: 64,
    max_attr_bytes: 64 * 1024,
    max_text_bytes: 4 * 1024 * 1024,
    max_total_buffered_bytes: 8 * 1024 * 1024,
};
pub const GAME_LIST: XmlLimits = XmlLimits {
    max_input_bytes: 64 * 1024 * 1024,
    ..CONFIG
};

#[derive(Debug, thiserror::Error)]
pub enum XmlError {
    #[error(transparent)]
    Io(#[from] io::Error),
    #[error("Malformed XML")]
    Malformed,
    #[error("XML file too large")]
    InputTooLarge,
    #[error("Excessive XML nesting")]
    TooDeep,
    #[error("Too many XML attributes")]
    TooManyAttributes,
    #[error("XML attributes too large")]
    AttributesTooLarge,
    #[error("XML value too large")]
    TextTooLarge,
    #[error("Too much buffered XML")]
    BufferFull,
}

impl From<quick_xml::Error> for XmlError {
    fn from(error: quick_xml::Error) -> Self {
        match error {
            quick_xml::Error::Io(e) => Self::Io(io::Error::new(e.kind(), e)),
            _ => Self::Malformed,
        }
    }
}

impl XmlError {
    pub fn warning(&self, source: impl std::fmt::Display) -> String {
        match self {
            Self::Io(_) => format!("Could not read {source}"),
            Self::Malformed => format!("Check XML in {source}"),
            _ => format!("{self} in {source}"),
        }
    }
}

pub fn visit(
    reader: impl Read,
    limits: XmlLimits,
    mut close: impl FnMut(&[Element], Element),
) -> Result<(), XmlError> {
    let input = reader.take(limits.max_input_bytes.saturating_add(1));
    let mut xml = Reader::from_reader(BufReader::with_capacity(64 * 1024, input));
    xml.config_mut().expand_empty_elements = true;
    // Charge open elements for their names, raw attributes and decoded text.
    // The parser's single event buffer is separately bounded by the input cap.
    let mut buffered = 0;
    let mut stack = Vec::<Element>::new();
    let mut buf = Vec::new();
    loop {
        buf.clear();
        let event = xml.read_event_into(&mut buf);
        // Check the sentinel even when a truncated token caused a syntax error.
        if xml.get_ref().get_ref().limit() == 0 {
            return Err(XmlError::InputTooLarge);
        }
        match event? {
            Event::Start(s) => {
                if stack.len() >= limits.max_depth {
                    return Err(XmlError::TooDeep);
                }
                let attr_bytes = s.attributes_raw().len();
                if attr_bytes > limits.max_attr_bytes {
                    return Err(XmlError::AttributesTooLarge);
                }
                let start_bytes = s.name().0.len() + attr_bytes;
                if start_bytes > limits.max_total_buffered_bytes - buffered {
                    return Err(XmlError::BufferFull);
                }
                buffered += start_bytes;
                let mut attrs = Vec::new();
                for attr in s.attributes() {
                    if attrs.len() >= limits.max_attrs_per_element {
                        return Err(XmlError::TooManyAttributes);
                    }
                    let attr = attr.map_err(|_| XmlError::Malformed)?;
                    attrs.push((
                        attr.key.0.to_owned(),
                        attr.normalized_value(XmlVersion::Implicit1_0)?.into_owned(),
                    ));
                }
                stack.push(Element {
                    name: s.name().0.into(),
                    text: String::new(),
                    attrs,
                    start_bytes,
                });
            }
            Event::End(_) => {
                let current = stack.pop().ok_or(XmlError::Malformed)?;
                buffered -= current.start_bytes + current.text.len();
                close(&stack, current);
            }
            Event::DocType(_) => return Err(XmlError::Malformed),
            Event::Eof => break,
            event => {
                let Some(node) = stack.last_mut() else {
                    continue;
                };
                let mut utf8 = [0; 4];
                let text: &str = match &event {
                    Event::Text(s) if !s.trim().is_empty() || !node.text.is_empty() => s,
                    Event::CData(s) => s,
                    Event::GeneralRef(entity) => match entity.resolve_char_ref()? {
                        Some(c) => c.encode_utf8(&mut utf8),
                        None => resolve_predefined_entity(entity).ok_or(XmlError::Malformed)?,
                    },
                    _ => continue,
                };
                if text.len() > limits.max_text_bytes - node.text.len() {
                    return Err(XmlError::TextTooLarge);
                }
                if text.len() > limits.max_total_buffered_bytes - buffered {
                    return Err(XmlError::BufferFull);
                }
                buffered += text.len();
                node.text.push_str(text);
            }
        }
    }
    if !stack.is_empty() {
        return Err(XmlError::Malformed);
    }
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
            CONFIG,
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
            assert!(matches!(
                visit(raw.as_bytes(), CONFIG, |_, _| {}),
                Err(XmlError::Malformed)
            ));
        }
    }

    #[test]
    fn input_limit_detects_truncated_tokens_and_accepts_exact_fit() {
        let limits = XmlLimits {
            max_input_bytes: 4,
            ..CONFIG
        };
        visit(&b"<a/>"[..], limits, |_, _| {}).unwrap();
        for raw in ["<a/> ", "<a x='unfinished", "<a>long text"] {
            assert!(matches!(
                visit(raw.as_bytes(), limits, |_, _| {}),
                Err(XmlError::InputTooLarge)
            ));
        }
        let mut stream = io::repeat(b'x').take(100);
        assert!(matches!(
            visit(&mut stream, limits, |_, _| {}),
            Err(XmlError::InputTooLarge)
        ));
        assert_eq!(stream.limit(), 95);
    }
    #[test]
    fn read_failure_is_not_a_syntax_error() {
        struct Broken;
        impl Read for Broken {
            fn read(&mut self, _: &mut [u8]) -> io::Result<usize> {
                Err(io::ErrorKind::PermissionDenied.into())
            }
        }
        assert!(
            matches!(visit(Broken, CONFIG, |_, _| {}), Err(XmlError::Io(error)) if error.kind() == io::ErrorKind::PermissionDenied)
        );
    }
    #[test]
    fn bounds_attributes_depth_and_decoded_values() {
        let parse = |s: &str| {
            visit(
                s.as_bytes(),
                XmlLimits {
                    max_attrs_per_element: 1,
                    max_attr_bytes: 12,
                    max_depth: 1,
                    max_text_bytes: 3,
                    ..CONFIG
                },
                |_, _| {},
            )
        };
        assert!(matches!(
            parse("<a x='1' y='2'/>"),
            Err(XmlError::TooManyAttributes)
        ));
        assert!(matches!(
            parse("<a x='123456789'/>"),
            Err(XmlError::AttributesTooLarge)
        ));
        assert!(matches!(parse("<a><b/></a>"), Err(XmlError::TooDeep)));
        for s in [
            "<a>1234</a>",
            "<a>123&amp;</a>",
            "<a>12<![CDATA[34]]></a>",
            "<a>12&#233;</a>",
        ] {
            assert!(matches!(parse(s), Err(XmlError::TextTooLarge)));
        }
    }
    #[test]
    fn stack_budget_is_released_only_on_close() {
        let limits = XmlLimits {
            max_total_buffered_bytes: 96,
            ..CONFIG
        };
        let nested = "<a>abc".repeat(24);
        let ends = "</a>".repeat(24);
        visit(
            format!("{nested}{ends}{nested}{ends}").as_bytes(),
            limits,
            |_, _| {},
        )
        .unwrap();
        assert!(matches!(
            visit(
                format!("{nested}&amp;{ends}").as_bytes(),
                limits,
                |_, _| panic!()
            ),
            Err(XmlError::BufferFull)
        ));
    }
}
