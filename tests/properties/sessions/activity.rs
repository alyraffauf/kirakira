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
        if !(MIN_MS..=DAY_MS).contains(&delta) || clock - self.wall > 7 * DAY_MS {
            0
        } else {
            delta
        }
    }
}
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Op {
    Begin,
    Pause,
    ResetUptime,
    AdvanceWall,
    Flush,
    StaleFinish,
    Restore,
    Cancel,
    ReturnHome,
    Finish,
}

fn operation() -> impl Strategy<Value = Op> {
    prop_oneof![
        3 => Just(Op::Begin),
        1 => Just(Op::Pause),
        1 => Just(Op::ResetUptime),
        1 => Just(Op::AdvanceWall),
        2 => Just(Op::Flush),
        1 => Just(Op::StaleFinish),
        1 => Just(Op::Restore),
        1 => Just(Op::Cancel),
        1 => Just(Op::ReturnHome),
        3 => Just(Op::Finish),
    ]
}

fn replay(steps: Vec<(Op, usize, i64)>) {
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
        let now = Clock {
            uptime_ms: up,
            wall_ms: clock,
            boot_count: 10,
        };
        match op {
            Op::Begin => {
                let id = tracker.begin(&mut prefs, &entries[index], now);
                active = Some(Model {
                    id,
                    game: index,
                    start: up,
                    wall: clock,
                    paused: false,
                    flushed: 0,
                });
            }
            Op::Pause => {
                tracker.pause(&mut prefs);
                if let Some(a) = &mut active {
                    a.paused = true;
                }
            }
            Op::ResetUptime => {
                up = 1;
            }
            Op::AdvanceWall => {
                clock += 8 * DAY_MS;
            }
            Op::Flush => {
                if let Some(a) = &mut active {
                    let current = a.elapsed(up, clock);
                    let delta = (current - a.flushed).max(0);
                    assert_eq!(tracker.flush(&mut prefs, a.id, now), delta);
                    ms[a.game] += delta;
                    a.flushed += delta;
                    assert_eq!(tracker.flush(&mut prefs, a.id, now), 0);
                }
            }
            Op::StaleFinish => {
                if let Some(a) = &active {
                    assert!(
                        tracker
                            .finish(&mut prefs, Some(a.id + 1), now, false)
                            .is_none()
                    );
                }
            }
            Op::Restore => {
                // The last persisted pause can predate a companion flush.
                let mut old = std::mem::replace(&mut tracker, Tracker::restore(&mut prefs, 10));
                let mut discarded = prefs.clone();
                old.cancel(&mut discarded);
                if let Some(a) = &active {
                    assert_eq!(
                        old.flush(
                            &mut discarded,
                            a.id,
                            Clock {
                                uptime_ms: up + 6000,
                                wall_ms: clock + 6000,
                                ..now
                            }
                        ),
                        0
                    );
                    if !a.paused {
                        active = None;
                    }
                }
            }
            Op::Cancel => {
                tracker.cancel(&mut prefs);
                active = None;
            }
            Op::ReturnHome | Op::Finish => {
                let require_pause = op == Op::ReturnHome;
                let mut expected = None;
                if active.as_ref().is_some_and(|a| a.paused || !require_pause) {
                    let a = active.take().unwrap();
                    let total = a.flushed.max(a.elapsed(up, clock));
                    if total >= MIN_MS {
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
                    tracker.finish(&mut prefs, None, now, require_pause),
                    expected
                );
                if let Some(row) = &expected {
                    assert!(!complete(&mut prefs, row, row.duration_ms));
                    assert!(tracker.finish(&mut prefs, None, now, false).is_none());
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
                operation(),
                0usize..6,
                prop_oneof![0i64..=18_000, Just(0), Just(MIN_MS), Just(DAY_MS + 1)],
            ),
            1..=70,
        )
    ) {
        replay(history);
    }
}
