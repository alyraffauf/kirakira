use super::*;
use crate::{
    library::{
        catalog::Platform,
        entry::{Entry, Picture},
        media::Slot,
    },
    services::scraper::Changes,
};
use std::path::{Path, PathBuf};

const SLOTS: [Slot; 3] = [Slot::Cover, Slot::Hero, Slot::Logo];

fn picture(base: &Option<PathBuf>, custom: &Option<PathBuf>) -> Picture {
    match custom {
        Some(path) => Picture {
            path: Some(path.clone()),
            fallback: base.clone(),
        },
        None => Picture {
            path: base.clone(),
            fallback: None,
        },
    }
}

proptest! {
    #![proptest_config(cases())]
    #[test]
    fn queued_refreshes_preserve_local_art_and_replace_obsolete_fallbacks(
        prior in 0u8..8,
        local in 0u8..8,
        overrides in 0u8..4,
        arrivals in prop::collection::vec((0usize..3, prop::sample::select(vec!["jpg", "png", "webp"])), 3..=8),
    ) {
        let private = Path::new("files");
        let mut entry = Entry::game(
            Platform::new("gba", "Advance", "gba", "gba").into(),
            "Hero.gba".into(), "Hero.gba", Default::default(),
        );
        let [cover, hero] = [0, 1].map(|i| {
            (overrides & (1 << i) != 0).then(|| private.join(format!("custom-art/{i}.png")))
        });
        let mut base: [_; 3] = std::array::from_fn(|i| {
            if local & (1 << i) != 0 {
                Some(PathBuf::from(format!("ES-DE/{i}.jpg")))
            } else if prior & (1 << i) != 0 {
                Some(private.join(format!("scraped_media/gba/{}/Hero.png", SLOTS[i].directory())))
            } else {
                None
            }
        });
        entry.art.cover = picture(&base[0], &cover);
        entry.art.hero = picture(&base[1], &hero);
        entry.art.logo = base[2].clone();

        for (i, ext) in arrivals {
            let slot = SLOTS[i];
            let path = private.join(format!("scraped_media/gba/{}/Hero.{ext}", slot.directory()));
            if local & (1 << i) == 0 {
                base[i] = Some(path.clone());
            }
            Changes { images: vec![(slot, path)], ..Default::default() }.apply(&mut entry, private);
            prop_assert_eq!(&entry.art.cover, &picture(&base[0], &cover));
            prop_assert_eq!(&entry.art.hero, &picture(&base[1], &hero));
            prop_assert_eq!(&entry.art.logo, &base[2]);
        }
    }
}
