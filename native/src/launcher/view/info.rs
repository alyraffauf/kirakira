//! Details and the companion lay out and speak the same game metadata.
use super::*;
use crate::{launcher::home::Home, library::entry::Entry, sessions};

pub(crate) fn facts(e: &Entry) -> Option<String> {
    let mut parts = vec![];
    for word in [e.year(), e.field("genre")] {
        if !word.is_empty() {
            parts.push(word.to_owned());
        }
    }
    let players = e.field("players");
    if !players.is_empty() {
        parts.push(format!(
            "{players} player{}",
            if players == "1" { "" } else { "s" }
        ));
    }
    if let Ok(score) = e.field("rating").parse::<f32>()
        && score > 0.
        && score <= 1.
    {
        parts.push(format!("★ {}%", (score * 100.).round() as u32));
    }
    let rich = !parts.is_empty()
        || !e.art.screenshots.is_empty()
        || ["desc", "developer", "publisher"]
            .iter()
            .any(|key| !e.field(key).is_empty());
    rich.then(|| parts.join("    ·    "))
}

struct Paragraph {
    lines: Vec<String>,
    size: f32,
    weight: Weight,
    color: Color,
    y: f32,
}
#[derive(Default)]
pub(crate) struct GameInfo {
    pub text: String,
    lines: Vec<Paragraph>,
    pub height: f32,
}
pub(crate) enum InfoContext<'a> {
    Details,
    Companion { home: &'a Home, elapsed: i64 },
}
impl GameInfo {
    pub fn build(
        d: &mut Draw,
        e: &Entry,
        width: f32,
        facts: Option<&str>,
        context: InfoContext<'_>,
    ) -> Self {
        let mut copy = Self::default();
        let p = d.p;
        let mut add = |text: &str, top: f32, size: f32, weight: Weight, color: Color| {
            if text.is_empty() {
                return;
            }
            if !copy.text.is_empty() {
                copy.text.push('\n');
            }
            copy.text.push_str(text);
            let lines = d.wrap(text, width - 14., size, weight, 256);
            copy.height += top;
            let y = copy.height;
            copy.height += size * 1.5 * lines.len() as f32;
            copy.lines.push(Paragraph {
                lines,
                size,
                weight,
                color,
                y,
            });
        };
        if let InfoContext::Companion { home: h, elapsed } = context {
            let platform = if e.rom().is_some() {
                let player = h.installed.name(&h.b.catalog(), &h.prefs, e);
                format!("{}  ·  {player}", e.platform())
            } else {
                "Android app".into()
            };
            add(&platform, 24., 38., Weight::Bold, p.accent_ink);
            let played = sessions::playtime(e.playtime.saturating_add(elapsed));
            let clock = sessions::elapsed(elapsed);
            add(
                &format!("Played {played}  ·  This session {clock}"),
                8.,
                32.,
                Weight::Bold,
                p.muted,
            );
            if let Some(score) = h.book.score(&e.key) {
                add(&score.label(), 8., 32., Weight::Bold, p.accent_ink);
            }
            if let Some(app) = e.app() {
                add(&app.package, 16., 31., Weight::Normal, p.muted);
            }
        } else if facts.is_none() {
            add(
                "No game metadata found yet.",
                22.,
                32.,
                Weight::Normal,
                p.muted,
            );
            return copy;
        }
        add(facts.unwrap_or_default(), 24., 32., Weight::Bold, p.muted);
        add(e.field("desc"), 18., 37., Weight::Normal, p.ink);
        let dev = e.field("developer");
        let publisher = e.field("publisher");
        if !dev.is_empty() {
            add(
                &format!("Developed by {dev}"),
                16.,
                31.,
                Weight::Bold,
                p.muted,
            );
        }
        if !publisher.is_empty() && publisher != dev {
            add(
                &format!("Published by {publisher}"),
                if dev.is_empty() { 16. } else { 0. },
                31.,
                Weight::Bold,
                p.muted,
            );
        }
        if matches!(context, InfoContext::Companion { .. }) {
            return copy;
        }
        let count = e.art.screenshots.len();
        if count == 1 {
            add("Screenshot", 24., 33., Weight::Bold, p.muted);
        } else if count > 1 {
            add(
                &format!("Screenshots  ·  {count}"),
                24.,
                33.,
                Weight::Bold,
                p.muted,
            );
        }
        copy
    }
    pub fn draw(&self, d: &mut Draw, area: Rect, top: f32) {
        for block in &self.lines {
            let spacing = block.size * 1.5;
            for (i, line) in block.lines.iter().enumerate() {
                let y = top + block.y + spacing * i as f32 + block.size * 1.06;
                if y >= area.t - spacing && y <= area.b + spacing {
                    d.label(
                        line,
                        (area.l, y),
                        TextStyle::new(block.size, block.color, block.weight, Align::Left),
                    );
                }
            }
        }
    }
}
