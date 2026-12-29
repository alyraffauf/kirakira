//! Predict only the likely next scene. The image cache dispatches these
//! requests one at a time, after the visible page has finished loading.
use super::{Density, Image, Layout, Panel};
use crate::{launcher::home::Home, library::browser::Browser};

const FOLDER_DELAY: i64 = 165;

#[derive(Clone, Copy, PartialEq)]
pub struct Plan {
    version: u64,
    cursor: usize,
    dark: bool,
    action: Action,
}
#[derive(Clone, Copy, PartialEq)]
enum Action {
    Folder(Panel, Density),
    Move(i32, Panel, Panel, Density),
}

pub fn delay(h: &Home) -> Option<u32> {
    let elapsed = h.now.saturating_sub(h.focus.selected_at).max(0);
    (elapsed < FOLDER_DELAY && h.grid_focus() && h.b.selected().is_some_and(|e| e.folder()))
        .then(|| (FOLDER_DELAY - elapsed) as u32)
}

impl Plan {
    pub fn new(h: &Home) -> Option<Self> {
        if !h.grid_focus() || h.b.moving() {
            return None;
        }
        let action = if h.b.selected()?.folder() {
            if delay(h).is_some() {
                return None;
            }
            Action::Folder(h.panel(), h.density)
        } else if h.dual || h.layout().side() {
            let stride = if h.focus.stride == 0 {
                1
            } else {
                h.focus.stride
            };
            let artwork_panel = if h.dual {
                h.panels[1 - h.grid_slot()]
            } else {
                h.panel()
            };
            Action::Move(stride, h.panel(), artwork_panel, h.density)
        } else {
            return None;
        };
        Some(Self {
            version: h.b.version(),
            cursor: h.b.cursor(),
            dark: h.palette().dark,
            action,
        })
    }

    pub fn images(self, b: &Browser) -> Vec<Image> {
        let mut out = Vec::new();
        match self.action {
            Action::Folder(panel, density) => {
                if let Some(folder) = b.selected()
                    && let Some(preview) = b.preview(&folder.key)
                {
                    let layout = Layout::folder_preview(panel, density, preview.has_art);
                    for e in preview
                        .page(layout.capacity())
                        .iter()
                        .filter_map(|key| b.entry(key))
                    {
                        if let Some(p) = e.art.cover.primary() {
                            out.push(Image::Cover(p.clone(), layout.cover_pixels()));
                        }
                    }
                }
            }
            Action::Move(stride, panel, artwork_panel, density) => {
                if let Some(e) = b.predict(stride, |art| {
                    Layout::folder_preview(panel, density, art).grid
                }) {
                    let folder_game = artwork_panel.single && b.side_cover_folder(e).is_some();
                    let photo = if folder_game {
                        e.art.box_art()
                    } else {
                        &e.art.hero
                    };
                    if let Some(p) = photo.primary() {
                        out.push(Image::File(
                            p.clone(),
                            super::hero::hero_pixels(artwork_panel),
                        ));
                    }
                    if !folder_game
                        && !e.hide_logo
                        && let Some(p) = &e.art.logo
                    {
                        let logo = Image::File(p.clone(), super::hero::logo_pixels(artwork_panel));
                        let wants_shadow =
                            !(self.dark || artwork_panel.single && photo.primary().is_some());
                        if wants_shadow && let Some(shadow) = super::hero::logo_shadow(&logo) {
                            out.push(shadow);
                        }
                        out.push(logo);
                    }
                }
            }
        }
        out
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::{example, home};
    #[test]
    fn prefetched_covers_match_the_grid_with_or_without_fanart() {
        for density in Density::ALL {
            for art in [false, true] {
                let mut h = home(false);
                let mut scan = example(1, 50, 0);
                for (i, e) in scan.games.iter_mut().enumerate() {
                    e.art.cover.path = Some(format!("{i}.png").into());
                    e.art.hero.path = art.then(|| format!("{i}.jpg").into());
                }
                h.install(scan, Default::default());
                h.set_density(density);
                h.focus.selected_at = 0;
                let images = Plan::new(&h).unwrap().images(&h.b);
                h.tab("sys0");
                let layout = h.layout();
                assert!(layout.side());
                assert_eq!(images.len(), layout.capacity());
                let pixels = layout.cover_pixels();
                assert!(f32::from(pixels) >= layout.size.max(layout.case_height) * 1.078);
                assert!(pixels < 480);
                assert!(
                    images
                        .iter()
                        .all(|i| matches!(i, Image::Cover(_, n) if *n == pixels))
                );
            }
        }
    }
    #[test]
    fn crossing_systems_uses_the_arriving_folders_grid() {
        use crate::input::Key;
        let mut h = home(false);
        let mut scan = example(2, 16, 0);
        for (i, e) in scan.games.iter_mut().take(16).enumerate() {
            e.art.hero.path = Some(format!("{i}.jpg").into());
        }
        h.install(scan, Default::default());
        h.set_density(Density::Medium);
        h.tab("sys1");
        assert!(!h.layout().side());
        let panel = h.panel();
        let expected =
            h.b.predict(-1, |art| Layout::folder_preview(panel, h.density, art).grid)
                .unwrap()
                .key
                .clone();
        h.move_cursor(Key::Left, false);
        assert_eq!(h.b.tab().as_key(), "sys0");
        assert!(h.layout().side());
        assert_eq!(h.b.page_index(), h.b.pages() - 1);
        assert_eq!(h.b.cursor(), h.b.start() + h.b.grid().columns as usize - 1);
        assert_eq!(h.b.selected().unwrap().key, expected);
    }
    #[test]
    fn waits_for_a_folder_then_uses_the_direction_of_travel() {
        let mut h = home(true);
        let mut scan = example(1, 50, 0);
        for (i, e) in scan.games.iter_mut().enumerate() {
            e.art.cover.path = Some(format!("{i}.png").into());
            e.art.hero.path = Some(format!("{i}.jpg").into());
        }
        h.install(scan, Default::default());
        h.focus.selected_at = 0;
        h.now = 164;
        assert_eq!(delay(&h), Some(1));
        assert!(Plan::new(&h).is_none());
        h.now = 165;
        let images = Plan::new(&h).unwrap().images(&h.b);
        h.tab("sys0");
        assert_eq!(images.len(), h.layout().capacity());
        assert_eq!(
            images[0],
            Image::Cover("0.png".into(), h.layout().cover_pixels())
        );
        h.b.go(1);
        h.focus.stride = -1;
        assert_eq!(
            Plan::new(&h).unwrap().images(&h.b),
            [Image::File("0.jpg".into(), 1536)]
        );
        h.b.focus_surface(crate::launcher::interaction::SurfaceFocus::Tool(
            crate::launcher::interaction::HeaderTool::Primary,
        ));
        assert!(Plan::new(&h).is_none());
    }
}
