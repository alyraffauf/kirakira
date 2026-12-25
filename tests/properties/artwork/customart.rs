use super::*;
use crate::{
    artwork::image,
    library::media::{self, Custom},
    library::{files, prefs::Prefs},
    testing::example,
    ui::Rect,
};

proptest! {
    #![proptest_config(super::cases())]

    #[test]
    fn fitting_and_cropping_never_stretch_images(
        sw in 1i32..=10000,
        sh in 1i32..=10000,
        tw in 1i32..=2000,
        th in 1i32..=2000
    ) {
        let scale = (tw as f32 / sw as f32).min(th as f32 / sh as f32);
        let [w, h] = image::bounded(sw, sh, scale);
        prop_assert!(w > 0 && h > 0 && w <= tw.min(sw) && h <= th.min(sh));
        if sw <= tw && sh <= th {
            prop_assert_eq!([w, h], [sw, sh]);
        }
        let r = Rect::new(0., 0., tw as f32, th as f32);
        let crop = r.cover(sw as f32, sh as f32, 0.5);
        prop_assert!(
            crop.l <= 0.005 && crop.t <= 0.005 && crop.r >= r.r - 0.005 && crop.b >= r.b - 0.005
        );
        prop_assert!((crop.x() - r.x()).abs() < 0.01 && (crop.y() - r.y()).abs() < 0.01);
    }

    #[test]
    fn custom_paths_do_not_derive_a_directory_from_the_title(key in ".{0,150}") {
        for item in [Custom::Cover(key.clone()), Custom::Hero(key)] {
            let file = item.path();
            prop_assert!(files::relative(&file) && file.split('/').count() == 2);
            prop_assert_eq!(file.split('/').nth(1).unwrap().len(), 36);
        }
    }
}
#[test]
fn missing_fallbacks_and_orphan_cleanup() {
    let mut games = example(1, 2, 0).games;
    let original = "systemArt.png";
    games[0].art.cover.path = Some(original.into());
    let id = &games[0].key;
    let items = [
        Custom::Cover(id.clone()),
        Custom::Hero(id.clone()),
        Custom::Cover(games[1].key.clone()),
        Custom::Wallpaper { upper: true },
        Custom::Wallpaper { upper: false },
    ];
    for keep in 0..1 << items.len() {
        let temp = tempfile::tempdir().unwrap();
        let private = temp.path();
        let mut prefs = Prefs::default();
        let root = private.join("custom-art");
        for (i, item) in items.iter().enumerate() {
            let path = item.path();
            files::replace(&root.join(&path), b"custom").unwrap();
            if keep & (1 << i) != 0 {
                prefs.set(item.key(), path);
            }
        }
        let mut e = games[0].clone();
        media::apply_custom(&mut e, &prefs, private);
        assert_eq!(e.art.cover.original(), Some(std::path::Path::new(original)));
        assert_eq!(e.art.cover.fallback.is_some(), keep & 1 != 0);
        let expected = items
            .iter()
            .enumerate()
            .filter(|(i, _)| keep & (1 << i) == 0)
            .count();
        assert_eq!(media::prune_custom(&prefs, private), expected);
        assert_eq!(media::prune_custom(&prefs, private), 0);
        for (i, item) in items.iter().enumerate() {
            let path = root.join(item.path());
            assert_eq!(path.is_file(), keep & (1 << i) != 0);
            if path.is_file() {
                std::fs::write(&path, []).unwrap();
            }
            assert!(item.resolve(&prefs, private).is_none());
            item.clear(&mut prefs);
            media::prune_custom(&prefs, private);
            assert!(!path.exists());
        }
        files::replace(&private.join("other.png"), b"outside").unwrap();
        for raw in ["../other.png", r"..\other.png", "heroes/../../other.png"] {
            prefs.set(items[0].key(), raw);
            assert!(items[0].resolve(&prefs, private).is_none());
            items[0].clear(&mut prefs);
            media::prune_custom(&prefs, private);
            assert!(private.join("other.png").is_file());
        }
    }
}

#[test]
fn interrupted_changes_keep_the_last_saved_wallpaper() {
    let dir = tempfile::tempdir().unwrap();
    let root = dir.path();
    let mut saved = Prefs::default();
    let lower = Custom::Wallpaper { upper: false };
    saved.set(lower.key(), lower.store(root, b"saved").unwrap());
    let old = lower.resolve(&saved, root).unwrap();
    let mut pending = saved.clone();
    pending.set(lower.key(), lower.store(root, b"replacement").unwrap());
    let new = lower.resolve(&pending, root).unwrap();
    assert_ne!(old, new);
    assert_eq!(std::fs::read(&old).unwrap(), b"saved");
    lower.clear(&mut pending);
    assert_eq!(lower.resolve(&saved, root), Some(old.clone()));
    assert!(lower.resolve(&pending, root).is_none());
    assert_eq!(media::prune_custom(&saved, root), 1);
    assert!(old.exists() && !new.exists());
    assert_eq!(media::prune_custom(&pending, root), 1);
    assert!(!old.exists());
}

#[test]
fn prune_preserves_resolvable_art_and_never_follows_directory_links() {
    let private = tempfile::tempdir().unwrap();
    let external = tempfile::tempdir().unwrap();
    let root = private.path().join("custom-art");
    let item = Custom::Wallpaper { upper: false };
    let file = root.join(item.path());
    files::replace(&file, b"active").unwrap();
    files::replace(&root.join("wallpapers/unused.png"), b"unused").unwrap();
    let outside = external.path().join("cover.png");
    files::replace(&outside, b"unrelated").unwrap();
    std::os::unix::fs::symlink(external.path(), root.join("covers")).unwrap();
    let mut prefs = Prefs::default();
    prefs.set(item.key(), format!("  {}  ", item.path()));
    assert_eq!(media::prune_custom(&prefs, private.path()), 1);
    assert_eq!(item.resolve(&prefs, private.path()), Some(file));
    assert!(outside.exists());
}
