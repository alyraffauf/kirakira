use super::*;
use crate::{
    audio::policy::{FocusState, Gate, MusicContext, Pulse, Target},
    launcher::home::Cue,
};

#[test]
fn only_transient_focus_loss_keeps_a_silent_track_loaded() {
    use FocusState::*;
    for flags in 0..16 {
        let enabled = flags & 1 != 0;
        let foreground = flags & 2 != 0;
        let launching = flags & 4 != 0;
        let suppressed = flags & 8 != 0;
        for (state, volume) in [
            (Free, 0.32),
            (Granted, 0.32),
            (Ducked, 0.08),
            (Transient, 0.),
            (Lost, 0.),
        ] {
            let target = Target::evaluate(MusicContext {
                enabled,
                foreground,
                launching,
                suppressed,
                focus: state,
            });
            let eligible = enabled && foreground && !launching && !suppressed;
            let goal = if eligible { volume } else { 0. };
            assert_eq!(target.volume, goal);
            assert_eq!(target.release, !eligible || state == Lost);
            for start in [0.0f32, 0.08, 0.32] {
                let mut value = start;
                for _ in 0..24 {
                    let next = target.step(value, 35);
                    assert!((value.min(goal)..=value.max(goal)).contains(&next));
                    value = next;
                }
                assert_eq!(value, goal);
            }
        }
    }
}

proptest! {
    #![proptest_config(cases())]
    #[test]
    fn ignored_focus_repeats_do_not_extend_sounds_or_haptics(
        steps in prop::collection::vec((0i64..=35, any::<bool>()), 3..=8)
    ) {
        let mut gate = Gate::default();
        let (mut now, mut sound_due, mut pulse_due) = (0, 0, 0);
        for (gap, sound) in steps {
            now += gap;
            let (played, due, cooldown) = if sound {
                (gate.sound(now, Cue::Focus, 1, false).is_some(), &mut sound_due, 30)
            } else {
                (gate.pulse(now, Pulse::Step), &mut pulse_due, 26)
            };
            prop_assert_eq!(played, now >= *due);
            if played {
                *due = now + cooldown;
            }
        }
    }
}
