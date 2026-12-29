//! Game transitions reuse the same layer, tile geometry and loaded artwork as
//! the library. They never change navigation or add accessibility children.
use crate::ui::*;
use crate::{
    launcher::{
        home::Home,
        panels::{Body, Command, Sheets, search::SearchSection},
    },
    library::entry::{Component, Entry},
    sessions::now::Session,
};

pub enum Preview<'a> {
    Session(&'a Session),
    Item(&'a str, &'a Entry),
}

/// Follow the list under any options or confirmation, without moving Home.
pub fn preview<'a>(
    sheets: &'a Sheets,
    sessions: &'a [Session],
    h: &'a Home,
) -> Option<Preview<'a>> {
    for sheet in sheets.stack.iter().rev() {
        let key = match &sheet.body {
            Body::Sessions => return sessions.get(sheet.list.index).map(Preview::Session),
            Body::Search(s) if s.section == SearchSection::Results => {
                s.results.get(s.list.index)?
            }
            Body::Activity => {
                let Command::Activity(key) = &sheet.options.get(sheet.list.index)?.command else {
                    return None;
                };
                key
            }
            _ => continue,
        };
        return Some(Preview::Item(&sheet.title, h.b.entry(key)?));
    }
    None
}

impl Preview<'_> {
    pub fn draw(self, d: &mut Draw, h: &Home) {
        match self {
            Self::Session(session) => draw_session(d, h, session),
            Self::Item(title, entry) => {
                d.background(h, true);
                let over_photo = hero::title_art(d, entry);
                if over_photo {
                    hero::Stage::shade_header(d);
                }
                d.upper_status(h, Some(title), over_photo);
            }
        }
    }
}

fn draw_session(d: &mut Draw, home: &Home, session: &Session) {
    d.background(home, true);
    let known = home.b.entry(&session.key);
    let fallback = if known.is_none() {
        Component::parse(&session.component)
            .filter(|c| c.package == session.pkg)
            .map(|c| Entry::application(c, session.title.clone()))
    } else {
        None
    };
    let entry = known.or(fallback.as_ref());
    let body = d.panel.below_header();
    let w = body.w();
    let center = body.y();
    let side = body.h().min(w * 0.74);
    if let Some(item) = entry {
        let art = item.art.wash();
        let blur = art
            .primary()
            .map(|p| Image::Blur(p.clone()))
            .or_else(|| item.app().cloned().map(Image::BlurIcon));
        if let Some(image) = blur {
            let bounds = d.panel.screen();
            if d.cover(&image, bounds, 0.) {
                d.fill(bounds, alpha(d.p.canvas, if d.p.dark { 184 } else { 197 }));
            }
        }
        d.tile(
            item,
            Rect::square(w * 0.5, center - side * 0.12, side * 0.48),
            false,
            true,
        );
    }
    let title_y = if entry.is_some() {
        center + side * 0.265
    } else {
        center
    };
    d.fit(
        &session.title,
        (w / 2., title_y),
        TextStyle::bold(side * 0.075, d.p.ink, Align::Center),
        w * 0.85,
    );
    d.fit(
        &session.subtitle(home.wall_time),
        (w / 2., title_y + side * 0.082),
        TextStyle::bold(side * 0.052, d.p.muted, Align::Center),
        w * 0.86,
    );
    d.upper_status(home, Some("Now playing"), false);
}

pub struct Transition {
    key: String,
    start: i64,
    returning: bool,
}
impl Transition {
    pub fn outgoing(&self) -> bool {
        !self.returning
    }
    fn duration(&self) -> i64 {
        if self.returning { 620 } else { 560 }
    }
    pub fn remaining(&self, now: i64) -> u32 {
        let duration = self.duration() + if self.returning { 0 } else { 800 };
        duration
            .saturating_sub(now.saturating_sub(self.start).max(0))
            .max(0) as u32
    }
    pub fn finished(&self, now: i64, motion: bool) -> bool {
        self.returning && !motion || self.remaining(now) == 0
    }
    pub fn new(key: &str, start: i64, returning: bool) -> Self {
        Self {
            key: key.into(),
            start,
            returning,
        }
    }
    fn progress(&self, now: i64) -> Option<(f32, bool)> {
        let duration = self.duration();
        let age = now.saturating_sub(self.start).max(0);
        if age >= duration {
            // Cover the outgoing frame until Android presents the next task.
            return (self.remaining(now) != 0).then_some((1., false));
        }
        let t = age as f32 / duration as f32;
        let eased = 1. - (1. - t).powi(3);
        Some((if self.returning { 1. - eased } else { eased }, true))
    }
    pub fn draw(&self, d: &mut Draw, home: &Home, slot: usize) {
        if !d.motion {
            return;
        }
        let Some((u, running)) = self.progress(d.now) else {
            return;
        };
        let Some(entry) = home.b.entry(&self.key) else {
            return;
        };
        let upper = slot != home.grid_slot();
        let panel = d.panel.screen();
        let origin = if upper {
            panel
        } else {
            let Some(node) = d
                .tree
                .nodes
                .iter()
                .find(|n| matches!(n.hit, Hit::Tile(_) | Hit::Tray(_)) && n.key == self.key)
            else {
                return;
            };
            node.rect
        };
        let lerp = |a: f32, b: f32| a + (b - a) * u;
        let r = Rect::centered(
            lerp(origin.x(), panel.x()),
            lerp(origin.y(), panel.y()),
            lerp(origin.w(), panel.w()),
            lerp(origin.h(), panel.h()),
        );
        let radius = (1. - u) * origin.w() * if upper { 0. } else { 0.2 };
        d.layer(r, (u * 255.) as u8);
        d.round(r, radius, 0xff000000);
        if !upper || slot != 0 {
            if let Some(img) = d.hero_image(entry) {
                d.cover(&img, r, radius);
            } else if let Some((img, size)) = d.cover_art(entry, 480) {
                d.image(&img, r.enlarge(1. - u * 0.45).fit(size.w, size.h), WHITE);
            }
        }
        d.restore();
        if running {
            d.animate();
        }
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        launcher::panels::{Sheet, sessions::list},
        testing::home,
    };

    #[test]
    fn scales_in_the_right_direction_and_finishes() {
        let out = Transition::new("a", 10, false);
        let back = Transition::new("a", 10, true);
        assert_eq!(out.progress(10), Some((0., true)));
        assert_eq!(back.progress(10), Some((1., true)));
        assert!(back.progress(300).unwrap().0 < out.progress(300).unwrap().0);
        assert_eq!(out.progress(570), Some((1., false)));
        assert_eq!(out.progress(1370), None);
        assert_eq!(back.progress(630), None);
        assert!(!back.finished(629, true));
        assert!(back.finished(630, true));
        assert!(back.finished(10, false));
        for motion in [false, true] {
            assert!(!out.finished(1369, motion));
            assert_eq!(out.remaining(1369), 1);
            assert!(out.finished(1370, motion));
        }
    }
    #[test]
    fn preview_tracks_search_and_activity_without_navigating() {
        use crate::launcher::panels::{Choice, items, search};
        let mut h = home(true);
        let original = h.b.highlighted().unwrap().key.clone();
        let mut s = Sheets::default();
        let search = search::sheet(&h);
        s.push(&mut h, search);
        assert!(preview(&s, &[], &h).is_none());
        for c in "app 20".chars() {
            s.key(&mut h, crate::input::Key::Character(c));
        }
        s.key(&mut h, crate::input::Key::Next);
        let Some(Preview::Item(_, entry)) = preview(&s, &[], &h) else {
            panic!()
        };
        assert_eq!(entry.title, "App 20");
        let key = entry.key.clone();
        let menu = items::organize(&h, entry);
        assert!(menu.options.iter().any(
            |o| o.command == Command::Route(crate::launcher::home::Route::AppInfo(key.clone()))
        ));
        s.clear();
        s.push(
            &mut h,
            Sheet::new(
                "Activity log",
                Body::Activity,
                vec![Choice::new("", "App 20", Command::Activity(key.clone()))],
            ),
        );
        s.push(&mut h, menu);
        assert!(
            matches!(preview(&s, &[], &h), Some(Preview::Item("Activity log", e)) if e.key == key)
        );
        assert_eq!(h.b.highlighted().unwrap().key, original);
    }
    #[test]
    fn session_preview_survives_options_and_does_not_move_the_grid() {
        let mut h = home(true);
        let original = h.b.highlighted().map(|v| v.key.clone());
        let mut s = Sheets::default();
        let sessions = [
            Session::default(),
            Session {
                title: "Selected".into(),
                ..Default::default()
            },
        ];
        s.push(&mut h, list(&sessions, 1, 0));
        s.push(&mut h, Sheet::info("Options", "Cancel"));
        assert!(
            matches!(preview(&s, &sessions, &h), Some(Preview::Session(v)) if v.title == "Selected")
        );
        assert!(preview(&s, &sessions[..1], &h).is_none());
        s.clear();
        assert!(preview(&s, &sessions, &h).is_none());
        assert_eq!(h.b.highlighted().map(|v| v.key.clone()), original);
    }
}
