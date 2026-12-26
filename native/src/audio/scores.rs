use super::{Chime, Glide, NoteEvent, Score, Sweep};

/// The timings and gains are part of KiraKira's original sound set.
pub(super) fn play(id: &str, mix: &mut [f32]) -> bool {
    match id {
        "FOCUS" => {
            Glide {
                hz: [1420.0, 960.0],
                attack: 0.0009,
                decay: 0.0075,
                gain: 0.24,
            }
            .add(mix, 0.0, 0.026);
            Glide {
                hz: [2840.0, 2120.0],
                attack: 0.0007,
                decay: 0.0042,
                gain: 0.08,
            }
            .add(mix, 0.0, 0.018);
        }
        "BUMP" => {
            Glide {
                hz: [185.0, 106.0],
                attack: 0.0014,
                decay: 0.020,
                gain: 0.35,
            }
            .add(mix, 0.0, 0.055);
            Glide {
                hz: [335.0, 215.0],
                attack: 0.0010,
                decay: 0.009,
                gain: 0.15,
            }
            .add(mix, 0.0, 0.032);
        }
        "PAGE" => {
            Sweep {
                hz: [440.0, 880.0],
                gain: 0.15,
            }
            .add(mix, 0.0, 0.068);
            Sweep {
                hz: [880.0, 1540.0],
                gain: 0.09,
            }
            .add(mix, 0.004, 0.064);
            for freq in [1870., 2310., 2790., 3280., 3760.] {
                Sweep {
                    hz: [freq, freq * 1.18],
                    gain: 0.016,
                }
                .add(mix, 0.002, 0.062);
            }
        }
        "CONFIRM" => {
            Chime {
                freq: 1174.66,
                attack: 0.0012,
                decay: 0.030,
                body: 0.22,
                shimmer: 0.06,
            }
            .add(mix, 0.0, 0.072);
            Chime {
                freq: 1760.00,
                attack: 0.0014,
                decay: 0.042,
                body: 0.25,
                shimmer: 0.05,
            }
            .add(mix, 0.024, 0.080);
        }
        "BACK" => {
            Chime {
                freq: 880.00,
                attack: 0.0014,
                decay: 0.026,
                body: 0.21,
                shimmer: 0.04,
            }
            .add(mix, 0.0, 0.060);
            Chime {
                freq: 659.26,
                attack: 0.0016,
                decay: 0.036,
                body: 0.23,
                shimmer: 0.03,
            }
            .add(mix, 0.023, 0.066);
        }
        "FOLDER_OPEN" => {
            Chime {
                freq: 1046.50,
                attack: 0.0015,
                decay: 0.040,
                body: 0.18,
                shimmer: 0.04,
            }
            .add(mix, 0.0, 0.090);
            Chime {
                freq: 1318.51,
                attack: 0.0015,
                decay: 0.044,
                body: 0.20,
                shimmer: 0.04,
            }
            .add(mix, 0.020, 0.095);
            Chime {
                freq: 1567.98,
                attack: 0.0015,
                decay: 0.052,
                body: 0.22,
                shimmer: 0.05,
            }
            .add(mix, 0.040, 0.094);
        }
        "FAVORITE_ON" => {
            Chime {
                freq: 1396.91,
                attack: 0.0012,
                decay: 0.036,
                body: 0.19,
                shimmer: 0.04,
            }
            .add(mix, 0.0, 0.085);
            Chime {
                freq: 1760.00,
                attack: 0.0012,
                decay: 0.040,
                body: 0.20,
                shimmer: 0.04,
            }
            .add(mix, 0.022, 0.090);
            Chime {
                freq: 2093.00,
                attack: 0.0012,
                decay: 0.052,
                body: 0.23,
                shimmer: 0.05,
            }
            .add(mix, 0.044, 0.100);
        }
        "FAVORITE_OFF" => {
            Chime {
                freq: 1046.50,
                attack: 0.0014,
                decay: 0.024,
                body: 0.19,
                shimmer: 0.03,
            }
            .add(mix, 0.0, 0.056);
            Chime {
                freq: 783.99,
                attack: 0.0016,
                decay: 0.034,
                body: 0.20,
                shimmer: 0.02,
            }
            .add(mix, 0.022, 0.065);
        }
        "TOGGLE" => {
            Glide {
                hz: [1180.0, 1060.0],
                attack: 0.0009,
                decay: 0.0085,
                gain: 0.20,
            }
            .add(mix, 0.0, 0.026);
            Glide {
                hz: [1580.0, 1480.0],
                attack: 0.0009,
                decay: 0.012,
                gain: 0.22,
            }
            .add(mix, 0.012, 0.034);
        }
        "GAME_LAUNCH" => {
            Chime {
                freq: 1174.66,
                attack: 0.0014,
                decay: 0.042,
                body: 0.16,
                shimmer: 0.04,
            }
            .add(mix, 0.0, 0.120);
            Chime {
                freq: 392.00,
                attack: 0.018,
                decay: 0.165,
                body: 0.15,
                shimmer: 0.04,
            }
            .add(mix, 0.0, 0.360);
            Chime {
                freq: 587.33,
                attack: 0.018,
                decay: 0.160,
                body: 0.15,
                shimmer: 0.04,
            }
            .add(mix, 0.012, 0.350);
            Chime {
                freq: 880.00,
                attack: 0.016,
                decay: 0.150,
                body: 0.14,
                shimmer: 0.03,
            }
            .add(mix, 0.030, 0.335);
            Chime {
                freq: 987.77,
                attack: 0.014,
                decay: 0.145,
                body: 0.14,
                shimmer: 0.03,
            }
            .add(mix, 0.052, 0.315);
            Chime {
                freq: 1567.98,
                attack: 0.012,
                decay: 0.140,
                body: 0.16,
                shimmer: 0.04,
            }
            .add(mix, 0.078, 0.295);
        }
        _ => return false,
    }
    true
}

const fn note(time: f64, midi: u8, gain: f32, pan: f32) -> NoteEvent {
    NoteEvent {
        time,
        midi,
        gain,
        pan,
    }
}

pub(super) fn theme(id: &str) -> Option<&'static Score> {
    Some(match id {
        "KIRAKIRA_LIGHT" | "KIRAKIRA_DARK" => &KIRAKIRA,
        "MADOROMI_HARU_DAY" | "MADOROMI_HARU_NIGHT" => &MADOROMI_HARU,
        "MADOROMI_NATSU_DAY" | "MADOROMI_NATSU_NIGHT" => &MADOROMI_NATSU,
        "MADOROMI_AKI_DAY" | "MADOROMI_AKI_NIGHT" => &MADOROMI_AKI,
        "MADOROMI_FUYU_DAY" | "MADOROMI_FUYU_NIGHT" => &MADOROMI_FUYU,
        _ => return None,
    })
}

const KIRAKIRA: Score = Score {
    chords: [
        [53, 60, 64, 67], // Fmaj9
        [52, 55, 60, 62], // Cmaj9/E
        [50, 57, 60, 64], // Dm9
        [46, 53, 57, 60], // Bbmaj7
    ],
    notes: &[
        note(0.35, 76, 0.070, -0.25),
        note(1.25, 79, 0.062, 0.20),
        note(2.40, 81, 0.056, -0.10),
        note(4.45, 79, 0.068, 0.28),
        note(5.65, 74, 0.058, -0.22),
        note(8.35, 76, 0.066, -0.18),
        note(9.55, 72, 0.058, 0.24),
        note(10.85, 74, 0.052, -0.12),
        note(12.50, 77, 0.065, 0.20),
        note(14.10, 72, 0.056, -0.20),
    ],
};

const MADOROMI_HARU: Score = Score {
    chords: [
        [55, 62, 66, 69], // Gmaj9
        [52, 59, 62, 66], // Em9
        [48, 55, 59, 62], // Cmaj9
        [50, 57, 62, 64], // Dadd9
    ],
    notes: &[
        note(0.40, 78, 0.068, -0.22),
        note(1.30, 81, 0.062, 0.24),
        note(2.55, 79, 0.056, -0.15),
        note(4.50, 74, 0.064, 0.20),
        note(6.05, 78, 0.054, -0.26),
        note(8.40, 76, 0.066, 0.18),
        note(9.80, 79, 0.058, -0.20),
        note(12.45, 81, 0.064, 0.25),
        note(13.85, 74, 0.055, -0.16),
    ],
};

const MADOROMI_NATSU: Score = Score {
    chords: [
        [51, 58, 62, 65], // Ebmaj9
        [44, 51, 55, 58], // Abmaj9
        [48, 55, 58, 62], // Cm9
        [46, 53, 58, 60], // Bbadd9
    ],
    notes: &[
        note(0.30, 74, 0.066, -0.28),
        note(1.15, 77, 0.060, 0.22),
        note(2.20, 79, 0.058, -0.12),
        note(4.35, 75, 0.066, 0.26),
        note(5.85, 82, 0.052, -0.24),
        note(8.45, 79, 0.064, 0.16),
        note(9.70, 74, 0.058, -0.20),
        note(12.40, 77, 0.064, 0.24),
        note(13.95, 75, 0.054, -0.18),
    ],
};

const MADOROMI_AKI: Score = Score {
    chords: [
        [45, 52, 56, 59], // Amaj9
        [54, 57, 61, 64], // F#m7
        [50, 57, 61, 64], // Dmaj9
        [52, 57, 59, 64], // E9sus4
    ],
    notes: &[
        note(0.50, 73, 0.068, -0.20),
        note(1.65, 76, 0.060, 0.22),
        note(4.45, 80, 0.062, -0.24),
        note(5.90, 76, 0.056, 0.18),
        note(8.40, 78, 0.066, -0.16),
        note(9.95, 73, 0.058, 0.25),
        note(12.55, 76, 0.064, -0.22),
        note(14.20, 71, 0.056, 0.15),
    ],
};

const MADOROMI_FUYU: Score = Score {
    chords: [
        [49, 56, 60, 63], // Dbmaj9
        [46, 53, 56, 60], // Bbm9
        [42, 49, 53, 56], // Gbmaj9
        [44, 51, 56, 58], // Abadd9
    ],
    notes: &[
        note(0.45, 75, 0.066, -0.24),
        note(1.80, 80, 0.058, 0.26),
        note(4.55, 77, 0.064, -0.18),
        note(6.20, 73, 0.054, 0.20),
        note(8.50, 75, 0.064, -0.22),
        note(10.10, 72, 0.056, 0.24),
        note(12.50, 77, 0.064, -0.16),
        note(14.15, 75, 0.054, 0.20),
    ],
};
