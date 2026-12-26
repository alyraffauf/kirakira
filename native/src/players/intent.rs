//! Serializable description of Android Intent fields. Keep the Java boundary
//! independent of launch policy and retain Android's exact extra types.
use crate::library::entry::Component;
use percent_encoding::{AsciiSet, NON_ALPHANUMERIC, utf8_percent_encode};
use serde::Serialize;
use std::collections::BTreeMap;

pub const NO_ANIMATION: i32 = 0x10000;
pub const NEW_TASK: i32 = 0x10000000;
pub const CLEAR_TOP: i32 = 0x04000000;
pub const READ_URI: i32 = 1;
pub const VIEW: &str = "android.intent.action.VIEW";
pub const MAIN: &str = "android.intent.action.MAIN";
const ANDROID: &AsciiSet = &NON_ALPHANUMERIC
    .remove(b'_')
    .remove(b'-')
    .remove(b'!')
    .remove(b'~')
    .remove(b'\'')
    .remove(b'(')
    .remove(b')')
    .remove(b'*')
    .remove(b'.');
pub fn encode(text: &str) -> String {
    utf8_percent_encode(text, ANDROID).to_string()
}
pub fn path(text: &str) -> String {
    const PATH: &AsciiSet = &ANDROID.remove(b'/');
    utf8_percent_encode(text, PATH).to_string()
}
#[derive(Debug, Clone, Serialize, PartialEq)]
#[serde(rename_all = "camelCase", tag = "type", content = "value")]
pub enum Extra {
    String(String),
    Boolean(bool),
    Int(i32),
    Long(i64),
    Float(f32),
    Strings(Vec<String>),
}
#[derive(Debug, Clone, Serialize, Default)]
pub struct Intent {
    pub component: Option<Component>,
    pub package: String,
    pub action: String,
    pub flags: i32,
    pub categories: Vec<String>,
    pub data: String,
    pub mime: String,
    pub clips: Vec<String>,
    pub extras: BTreeMap<String, Extra>,
}
impl Intent {
    pub fn action(action: &str) -> Self {
        Self {
            action: action.into(),
            ..Self::default()
        }
    }
    pub fn view(target: Component) -> Self {
        Self {
            component: Some(target),
            flags: NEW_TASK,
            ..Self::action(VIEW)
        }
    }
    pub fn main(target: Component) -> Self {
        Self {
            component: Some(target),
            flags: NEW_TASK,
            categories: vec!["android.intent.category.LAUNCHER".into()],
            ..Self::action(MAIN)
        }
    }
    pub fn uri(action: &str, data: impl Into<String>) -> Self {
        Self {
            data: data.into(),
            ..Self::action(action)
        }
    }
    pub fn string(&mut self, key: &str, value: &str) {
        if !value.is_empty() {
            self.extras.insert(key.into(), Extra::String(value.into()));
        }
    }
    pub fn package(&self) -> &str {
        self.component
            .as_ref()
            .map_or(&self.package, |c| &c.package)
    }
}
