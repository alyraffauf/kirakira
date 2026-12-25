use super::*;
use crate::{library::prefs::Prefs, sessions::history::*, testing::example};

struct Model {
    id: u64,
    game: usize,
    start: i64,
    wall: i64,
    paused: bool,
    flushed: i64,
}
impl Model {
    fn elapsed(&self, uptime: i64, clock: i64) -> i64 {
        let delta = uptime - self.start;
        if !(MIN..=DAY).contains(&delta) || clock - self.wall > 7 * DAY {
            0
        } else {
            delta
        }
    }
}
fn replay(steps: Vec<(u8, usize, i64)>) {
    let mut prefs = Prefs::default();
    let data = example(1, 4, 2);
    let entries: Vec<_> = data.games.into_iter().chain(data.apps).collect();
    let mut tracker = Tracker::default();
    let mut ms = [0i64; 6];
    let mut plays = [0i64; 6];
    let mut active: Option<Model> = None;
    let mut past = vec![];
    let mut clock = 1_700_000_000_000;
    let mut up = 30_000;
    for (op, index, advance) in steps {
        up += advance;
        clock += advance + 1;
        match op {
            0..=2 => {
                let id = tracker.begin(&mut prefs, &entries[index], up, clock, 10);
                active = Some(Model {
                    id,
                    game: index,
                    start: up,
                    wall: clock,
                    paused: false,
                    flushed: 0,
                });
            }
            3 => {
                tracker.pause(&mut prefs);
                if let Some(a) = &mut active {
                    a.paused = true;
                }
            }
            4 => {
                up = 1;
            }
            5 => {
                clock += 8 * DAY;
            }
            6 | 7 => {
                if let Some(a) = &mut active {
                    let current = a.elapsed(up, clock);
                    let delta = (current - a.flushed).max(0);
                    assert_eq!(tracker.flush(&mut prefs, a.id, up, clock), delta);
                    ms[a.game] += delta;
                    a.flushed += delta;
                    assert_eq!(tracker.flush(&mut prefs, a.id, up, clock), 0);
                }
            }
            8 => {
                if let Some(a) = &active {
                    assert!(
                        tracker
                            .finish(&mut prefs, Some(a.id + 1), up, clock, false)
                            .is_none()
                    );
                }
            }
            9 => {
                // The last persisted pause can predate a companion flush.
                let mut old = std::mem::replace(&mut tracker, Tracker::restore(&mut prefs, 10));
                let mut discarded = prefs.clone();
                old.cancel(&mut discarded);
                if let Some(a) = &active {
                    assert_eq!(old.flush(&mut discarded, a.id, up + 6000, clock + 6000), 0);
                    if !a.paused {
                        active = None;
                    }
                }
            }
            10 => {
                tracker.cancel(&mut prefs);
                active = None;
            }
            _ => {
                let require_pause = op == 11;
                let mut expected = None;
                if active.as_ref().is_some_and(|a| a.paused || !require_pause) {
                    let a = active.take().unwrap();
                    let total = a.flushed.max(a.elapsed(up, clock));
                    if total >= MIN {
                        let game = &entries[a.game];
                        let row = Row {
                            key: game.key.clone(),
                            title: game.title.clone(),
                            system: system(game),
                            started_at: a.wall,
                            duration_ms: total,
                        };
                        ms[a.game] += total - a.flushed;
                        plays[a.game] += 1;
                        past.insert(0, row.clone());
                        expected = Some(row);
                    }
                }
                assert_eq!(
                    tracker.finish(&mut prefs, None, up, clock, require_pause),
                    expected
                );
                if let Some(row) = &expected {
                    assert!(!complete(&mut prefs, row, row.duration_ms));
                    assert!(tracker.finish(&mut prefs, None, up, clock, false).is_none());
                }
            }
        }
        assert_eq!(tracker.active_id(), active.as_ref().map(|a| a.id));
        for (i, e) in entries.iter().enumerate() {
            assert_eq!(prefs.number(&format!("playtime/{}", e.key)), ms[i]);
            assert_eq!(prefs.number(&format!("plays/{}", e.key)), plays[i]);
        }
        let summary = Summary::new(&prefs, |_| None);
        assert_eq!(summary.recent, past);
        assert_eq!(summary.total, ms.iter().sum::<i64>());
        assert_eq!(summary.sessions, plays.iter().sum::<i64>());
        assert_eq!(summary.games.len(), ms.iter().filter(|&&n| n > 0).count());
        assert!(
            summary
                .games
                .windows(2)
                .all(|r| (r[0].ms, r[0].count) >= (r[1].ms, r[1].count))
        );
    }
}
proptest! {
    #![proptest_config(super::cases())]

    #[test]
    fn partial_flush_restore_and_late_callbacks(
        history in prop::collection::vec(
            (
                0u8..15,
                0usize..6,
                prop_oneof![0i64..=18_000, Just(0), Just(MIN), Just(DAY + 1)],
            ),
            1..=70,
        )
    ) {
        replay(history);
    }
}
