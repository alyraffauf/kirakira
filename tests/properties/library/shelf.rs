use super::*;
use crate::library::browser::Navigate;
use crate::{
    library::{browser::Browser, entry::Entry},
    library::{
        prefs::Prefs,
        shelf::{HOME, Shelf, TRAY, TRAY_SIZE},
    },
    testing::example,
};
use std::collections::HashSet;
const TITLE: &str = "★ Weekend / 遊び 🎲";
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Op {
    Add,
    Remove,
    Swap,
    TogglePresence,
    Reload,
    Restore,
    Delete,
    Clear,
}

fn operation() -> impl Strategy<Value = Op> {
    prop_oneof![
        3 => Just(Op::Add),
        1 => Just(Op::Remove),
        1 => Just(Op::Swap),
        2 => Just(Op::TogglePresence),
        1 => Just(Op::Reload),
        1 => Just(Op::Restore),
        1 => Just(Op::Delete),
        1 => Just(Op::Clear),
    ]
}

proptest! {
    #![proptest_config(super::cases())]

    #[test]
    fn bounded_unique_tray_and_roundtrip(items in prop::collection::vec(0u8..15, 0..48)) {
        let mut shelf = Shelf::default();
        for item in &items {
            shelf.add(TRAY, &item.to_string());
        }
        let expected: indexmap::IndexSet<_> = items.into_iter().map(|n| n.to_string()).collect();
        prop_assert_eq!(
            shelf.row(TRAY),
            expected.into_iter().take(TRAY_SIZE).collect::<Vec<_>>()
        );
        let p = serde_json::to_string(&shelf).unwrap();
        prop_assert_eq!(serde_json::from_str::<Shelf>(&p).unwrap(), shelf);
    }

    #[test]
    fn missing_pins_keep_their_slots(
        count in 0..=TRAY_SIZE,
        steps in prop::collection::vec((operation(), 0usize..11), 1..=64)
    ) {
        let mut prefs = Prefs::default();
        let mut b = Browser::new(&mut prefs);
        let scan = example(1, 10, 0);
        let mut items = scan.games.clone();
        b.install(scan, &mut prefs, false);
        let id = b.edit_shelf(|s| s.create(TITLE));
        let first = items[0].key.clone();
        items.push(Entry::collection(&id, TITLE));
        b.edit_shelf(|s| s.add(&id, &first));
        b.edit_shelf(|s| s.set_cover(&id, &first));
        b.edit_shelf(|s| s.set_banner(&id, &first));
        b.edit_shelf(|s| s.reconcile(&[], &[], &[]));
        let mut pins: Vec<String> = Vec::new();
        let mut absent = HashSet::new();
        let mut deleted = false;
        for (op, index) in (0..count).map(|i| (Op::Add, i)).chain(steps) {
            let item = &items[index];
            let key = &item.key;
            match op {
                Op::Add if !absent.contains(key) => {
                    let allowed = pins.len() < TRAY_SIZE && !pins.contains(key);
                    prop_assert_eq!(b.edit_shelf(|s| s.add(TRAY, key)), allowed);
                    if allowed {
                        pins.push(key.clone());
                    }
                }
                Op::Remove => {
                    prop_assert_eq!(b.edit_shelf(|s| s.remove(TRAY, key)), pins.contains(key));
                    pins.retain(|p| p != key);
                }
                Op::Swap if b.tray_keys().len() > 1 => {
                    let visible: Vec<usize> = pins
                        .iter()
                        .enumerate()
                        .filter_map(|(i, k)| (!absent.contains(k)).then_some(i))
                        .collect();
                    let from = index % visible.len();
                    let to = (from + 1) % visible.len();
                    pins.swap(visible[from], visible[to]);
                    b.navigate(Navigate::Tray(Some(from)));
                    b.navigate(Navigate::ShiftTray(1));
                }
                Op::TogglePresence if key != &id => {
                    if !absent.remove(key) { absent.insert(key.clone()); }
                    let mut scan = example(1, 10, 0);
                    scan.games.retain(|e| !absent.contains(&e.key));
                    b.install(scan, &mut prefs, false);
                }
                Op::Reload | Op::Restore => {
                    prefs.save_shelf(b.shelf());
                    if op == Op::Restore {
                        let bytes = prefs.export().unwrap();
                        prefs = Prefs::default();
                        prefs.restore(&bytes).unwrap();
                    }
                    b.edit_shelf(|s| *s = prefs.load_or_recover_shelf());
                    b.edit_shelf(|s| s.reconcile(&[], &[], &["app:com.android.chrome/.Main".into()]));
                }
                Op::Delete => {
                    b.edit_shelf(|s| s.delete(&id));
                    pins.retain(|p| p != &id);
                    absent.insert(id.clone());
                    deleted = true;
                }
                Op::Clear => {
                    for p in pins.drain(..) {
                        b.edit_shelf(|s| s.remove(TRAY, &p));
                    }
                }
                _ => {}
            }
            let expected: Vec<_> = pins
                .iter()
                .filter(|k| !absent.contains(*k))
                .cloned()
                .collect();
            prop_assert_eq!(b.tray_keys(), &expected);
            prop_assert_eq!(b.shelf().row(TRAY), pins.as_slice());
            prop_assert_eq!(b.shelf().name(&id), (!deleted).then_some(TITLE));
            prop_assert_eq!(b.shelf().cover(&id), (!deleted).then_some(&first));
            prop_assert_eq!(b.shelf().banner(&id), (!deleted).then_some(&first));
            prop_assert_eq!(b.shelf().contains(HOME, &id), !deleted);
            prop_assert_eq!(b.shelf().row(&id).len(), usize::from(!deleted));
            if !deleted {
                prop_assert_eq!(b.shelf().row(&id), std::slice::from_ref(&first));
            }
        }
    }
}
