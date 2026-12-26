use super::*;
use crate::services::{
    achievements::{
        Book, SyncScope, cache,
        progress::{self, Score},
    },
    net::Error,
};
use serde_json::json;
use std::collections::BTreeMap;

fn award_count() -> impl Strategy<Value = i32> {
    prop_oneof![8 => 0..30, 1 => Just(i32::MAX)]
}

proptest! {
    #![proptest_config(cases())]
    #[test]
    fn pages_replace_earlier_scores_for_the_same_game(
        rows in prop::collection::vec((1..=4i32, award_count(), 0..10i32), 0..=8),
        width in 1..=4usize
    ) {
        let mut expected = BTreeMap::new();
        for &(id, count, hardcore) in &rows {
            expected.insert(id, (count.max(hardcore), hardcore));
        }
        let sum: i64 = expected.values().map(|&(count, _)| i64::from(count)).sum();
        let result = progress::completion(|offset| {
            let page: Vec<_> = rows[offset..].iter().take(width).map(|&(id, count, hardcore)| {
                json!({"GameID":id, "NumAwarded": count.to_string(), "NumAwardedHardcore": hardcore})
            }).collect();
            Ok(json!({"Total":rows.len(), "Results":page}))
        });
        if sum > i64::from(i32::MAX) {
            prop_assert_eq!(result.err(), Some(Error::Invalid));
        } else {
            let mut book = Book::default();
            book.earned.set("game/5", 7);
            result.unwrap().apply(&mut book.earned, 42);
            prop_assert_eq!(book.count(), Some(sum));
            prop_assert_eq!(book.earned.number("played"), expected.len() as i64);
            prop_assert!(!book.earned.has("game/5"));
            for (id, (count, hardcore)) in expected {
                let score = Score::saved(id, &book.sets, &book.earned);
                prop_assert_eq!((score.earned, score.hardcore), (count, hardcore));
            }
        }
    }
}

#[test]
fn partial_progress_is_rejected_on_an_empty_second_page() {
    for total in [1, 2] {
        let result = progress::completion(|offset| match offset {
            0 => Ok(json!({"Total":2,"Results":[{"GameID":1,"NumAwarded":5}]})),
            1 => Ok(json!({"Total":total,"Results":[]})),
            _ => unreachable!(),
        });
        assert_eq!(result.err(), Some(Error::Invalid));
    }
}

#[test]
fn a_report_cannot_include_more_rows_than_its_declared_total() {
    let result =
        progress::completion(|_| Ok(json!({"Total":0,"Results":[{"GameID":1,"NumAwarded":5}]})));
    assert_eq!(result.err(), Some(Error::Invalid));
}

#[test]
fn zero_is_not_a_matchable_game_id() {
    let result =
        progress::completion(|_| Ok(json!({"Total":1,"Results":[{"GameID":0,"NumAwarded":1}]})));
    assert_eq!(result.err(), Some(Error::Invalid));
}

#[test]
fn invalid_catalog_counts_leave_the_previous_match_available() {
    for count in [
        "-1",
        "true",
        "0.1",
        "2147483648",
        r#""3.5""#,
        r#""""#,
        "1e400",
    ] {
        let dir = tempfile::tempdir().unwrap();
        let load = |raw: &[u8]| cache::catalog(dir.path(), 1, i64::MAX, || Ok(raw.to_vec()));
        let first = load(br#"[{"ID":1,"Hashes":["ABC"],"NumAchievements":12}]"#).unwrap();
        let response = format!(r#"[{{"ID":2,"Hashes":["ABC"],"NumAchievements":{count}}}]"#);
        assert_eq!(load(response.as_bytes()), Ok(first.clone()), "{count}");
        assert_eq!(
            cache::catalog(dir.path(), 1, i64::MAX, || Err(Error::Offline)),
            Ok(first)
        );
    }
}

#[test]
fn a_catalog_refreshes_at_one_week_or_after_a_clock_rollback() {
    const WEEK_MS: i64 = 7 * 86_400_000;
    for (age_ms, expected) in [
        (-1, 9),
        (0, 5),
        (WEEK_MS - 1, 5),
        (WEEK_MS, 9),
        (WEEK_MS + 1, 9),
    ] {
        let dir = tempfile::tempdir().unwrap();
        let load = |now, count| {
            cache::catalog(dir.path(), 1, now, || {
                let data = json!([{"ID":1,"Hashes":["ABC"],"NumAchievements":count}]);
                Ok(data.to_string().into_bytes())
            })
            .unwrap()
        };
        assert_eq!(load(0, 5)["abc"], (1, 5));
        let file = dir.path().join("catalog-1.json");
        let saved = crate::library::files::timestamp(&file.metadata().unwrap());
        assert_eq!(load(saved + age_ms, 9)["abc"], (1, expected));
    }
}

#[test]
fn library_changes_do_not_refetch_fresh_progress() {
    const NOW: i64 = 1_000_000;
    for (last, stale) in [
        (0, true),
        (NOW - 300_001, true),
        (NOW - 300_000, true),
        (NOW - 299_999, false),
        (NOW, false),
        (NOW + 1, true),
    ] {
        for matched in [0, 1, NOW, NOW + 1] {
            for same_games in [false, true] {
                let mut book = Book::default();
                book.earned.set("progressTime", last);
                book.sets.set("matchTime", matched);
                book.sets
                    .set("fingerprint", if same_games { "a" } else { "b" });
                for manual in [false, true] {
                    let expected = if manual || stale {
                        SyncScope::Full {
                            force_rehash: manual,
                        }
                    } else if !same_games || !(1..=NOW).contains(&matched) {
                        SyncScope::LibraryOnly
                    } else {
                        SyncScope::None
                    };
                    assert_eq!(book.plan(manual, NOW, "a"), expected);
                }
            }
        }
    }
}
