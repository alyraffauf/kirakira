use super::{Draw, TextStyle, Weight};
use std::borrow::Cow;

impl Draw<'_> {
    pub fn measure(&mut self, s: &str, size: f32, weight: Weight) -> f32 {
        self.painter.measure(
            crate::launcher::language::translate(s, self.language),
            size,
            weight,
        )
    }
    pub fn width(&mut self, s: &str, size: f32) -> f32 {
        self.measure(s, size, Weight::Bold)
    }

    pub fn fit(&mut self, s: &str, at: (f32, f32), mut style: TextStyle, max: f32) {
        let minimum = style.size * 0.72;
        while style.size > minimum {
            let width = self.measure(s, style.size, style.weight);
            if width <= max {
                return self.label(s, at, style);
            }
            // Recheck after scaling. Rounded glyph widths can still overshoot the edge.
            style.size = (style.size * max.floor() / width)
                .min(style.size - 1.)
                .max(minimum);
        }
        let s = self.ellipsis(s, max, minimum, style.weight);
        self.label(&s, at, style);
    }

    fn fit_prefix_len(&mut self, s: &str, width: f32, size: f32, weight: Weight) -> usize {
        let mut lo = 0;
        let mut hi = s.len();
        while lo < hi {
            let i = s.floor_char_boundary((lo + hi) / 2);
            let j = s.ceil_char_boundary(i + 1);
            if self.measure(&s[..j], size, weight) <= width {
                lo = j;
            } else {
                hi = i;
            }
        }
        lo
    }
    pub fn ellipsis<'s>(
        &mut self,
        s: &'s str,
        width: f32,
        size: f32,
        weight: Weight,
    ) -> Cow<'s, str> {
        if self.measure(s, size, weight) <= width {
            return Cow::Borrowed(s);
        }
        let end = self.measure("…", size, weight);
        if end > width {
            return Cow::Borrowed("");
        }
        let lo = self.fit_prefix_len(s, width - end, size, weight);
        Cow::Owned(format!("{}…", s[..lo].trim_end()))
    }

    // Return the number of bytes consumed by hard breaks. Keep the final
    // fragment on the current line so the next word can still fit beside it.
    fn wrap_token(
        &mut self,
        part: &str,
        width: f32,
        size: f32,
        weight: Weight,
        lines: usize,
        out: &mut Vec<String>,
    ) -> usize {
        let mut token = part.trim_end();
        let mut consumed = 0;
        while !token.is_empty() && out.len() < lines && self.measure(token, size, weight) > width {
            // Even a single glyph can be wider than the available space.
            let cut = self
                .fit_prefix_len(token, width, size, weight)
                .max(token.ceil_char_boundary(1));
            out.push(token[..cut].to_owned());
            token = &token[cut..];
            consumed += cut;
        }
        consumed
    }

    fn mark_truncated(&mut self, line: &mut String, width: f32, size: f32, weight: Weight) {
        let suffix = self.measure("…", size, weight);
        let cut = self.fit_prefix_len(line, width - suffix, size, weight);
        line.truncate(line[..cut].trim_end().len());
        if suffix <= width {
            line.push('…');
        }
    }

    pub fn wrap(
        &mut self,
        s: &str,
        width: f32,
        size: f32,
        weight: Weight,
        lines: usize,
    ) -> Vec<String> {
        let mut out = Vec::new();
        let mut start = 0;
        let mut end = 0;
        for part in s.split_inclusive(char::is_whitespace) {
            let next = end + part.len();
            if self.measure(s[start..next].trim_end(), size, weight) > width {
                let line = s[start..end].trim_end();
                if !line.is_empty() {
                    out.push(line.to_owned());
                }
                start = end + self.wrap_token(part, width, size, weight, lines, &mut out);
            }
            end = next;
            if part.ends_with('\n') && out.len() < lines {
                out.push(s[start..end].trim_end().to_owned());
                start = end;
            }
            if out.len() >= lines {
                break;
            }
        }
        let rest = s[start..].trim_end();
        if !rest.is_empty() && out.len() < lines {
            out.push(rest.to_owned());
        } else if !rest.is_empty()
            && let Some(last) = out.last_mut()
        {
            self.mark_truncated(last, width, size, weight);
        }
        out
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        launcher::view::{Panel, THEMES},
        testing::Canvas,
    };

    #[test]
    fn hard_breaks_use_the_full_width_and_preserve_literal_ellipses() {
        let mut canvas = Canvas::default();
        let mut d = Draw::new(&mut canvas, Panel::default(), &THEMES[0], 0, false);
        let width = d.width("猫…猫", 20.);
        let text = "猫…猫猫猫猫犬";
        assert_eq!(
            d.wrap(text, width, 20., Weight::Bold, 3),
            ["猫…猫", "猫猫猫", "犬"]
        );
        assert_eq!(
            d.wrap(text, width, 20., Weight::Bold, 2),
            ["猫…猫", "猫猫…"]
        );
        assert_eq!(d.wrap("a\nb\nc", width, 20., Weight::Bold, 2), ["a", "b…"]);
        assert_eq!(d.wrap("猫犬", 1., 20., Weight::Bold, 2), ["猫", "犬"]);
        assert!(d.wrap(text, width, 20., Weight::Bold, 0).is_empty());
    }
}
