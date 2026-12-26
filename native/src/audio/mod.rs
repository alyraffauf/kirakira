//! Offline synthesis for the launcher's cue cache and seamless theme music.
//! The only VM traffic is one request and one PCM WAV per cache miss.
pub mod policy;
mod scores;
pub mod track;

use std::f64::consts::{PI, TAU};

const FX_HZ: f64 = 44100.;
const MUSIC_HZ: f64 = 24000.;
const LOOP_FRAMES: usize = MUSIC_HZ as usize * 16;

fn wav(samples: &[f32], rate_hz: u32, channels: u16, gain: f32) -> Vec<u8> {
    let bytes = (samples.len() * 2) as u32;
    let mut output = Vec::with_capacity(bytes as usize + 44);
    output.extend(b"RIFF");
    output.extend((bytes + 36).to_le_bytes());
    output.extend(b"WAVEfmt ");
    output.extend(16_u32.to_le_bytes());
    output.extend(1_u16.to_le_bytes());
    output.extend(channels.to_le_bytes());
    output.extend(rate_hz.to_le_bytes());
    output.extend((rate_hz * u32::from(channels) * 2).to_le_bytes());
    output.extend((channels * 2).to_le_bytes());
    output.extend(16_u16.to_le_bytes());
    output.extend(b"data");
    output.extend(bytes.to_le_bytes());
    for &value in samples {
        let pcm = (value * gain).clamp(-1., 1.) * 32767.;
        // JVM roundToInt resolves ties toward positive infinity.
        output.extend(((pcm + 0.5).floor() as i16).to_le_bytes());
    }
    output
}

fn ramp(pos: usize, length: f64) -> f64 {
    if (pos as f64) < length {
        0.5 * (1. - (PI * pos as f64 / length).cos())
    } else {
        1.
    }
}

fn part(samples: &mut [f32], time: f64, duration: f64) -> &mut [f32] {
    let start = ((time * FX_HZ) as usize).min(samples.len());
    let end = (start + (duration * FX_HZ) as usize).min(samples.len());
    &mut samples[start..end]
}

struct Glide {
    hz: [f64; 2],
    attack: f64,
    decay: f64,
    gain: f32,
}
impl Glide {
    fn add(self, mix: &mut [f32], time: f64, duration: f64) {
        let Self {
            hz: [start, end],
            attack,
            decay,
            gain,
        } = self;
        let samples = part(mix, time, duration);
        let n = samples.len();
        let tail = (n as f64 * 0.25).min(0.004 * FX_HZ);
        let mut phase = 0.;
        for (i, sample) in samples.iter_mut().enumerate() {
            let k = i as f64;
            let freq_hz = start + (end - start) * (k / n as f64);
            phase += TAU * freq_hz / FX_HZ;
            let env = ramp(i, attack * FX_HZ) * (-k / FX_HZ / decay).exp() * ramp(n - 1 - i, tail);
            *sample += (phase.sin() * env * f64::from(gain)) as f32;
        }
    }
}

struct Sweep {
    hz: [f64; 2],
    gain: f32,
}
impl Sweep {
    fn add(self, mix: &mut [f32], time: f64, duration: f64) {
        let Self {
            hz: [start, end],
            gain,
        } = self;
        let samples = part(mix, time, duration);
        let n = samples.len() as f64;
        let mut phase = 0.;
        for (i, sample) in samples.iter_mut().enumerate() {
            let u = i as f64 / n;
            let freq_hz = start + (end - start) * u;
            phase += TAU * freq_hz / FX_HZ;
            let bell = (PI * u).sin();
            *sample += (phase.sin() * bell * bell * f64::from(gain)) as f32;
        }
    }
}

struct Chime {
    freq: f64,
    attack: f64,
    decay: f64,
    body: f32,
    shimmer: f32,
}
impl Chime {
    fn add(self, mix: &mut [f32], time: f64, duration: f64) {
        let Self {
            freq: freq_hz,
            attack,
            decay,
            body,
            shimmer,
        } = self;
        let samples = part(mix, time, duration);
        let n = samples.len();
        let tail = (n as f64 * 0.25).min(0.005 * FX_HZ);
        let mut phase = 0_f64;
        for (i, sample) in samples.iter_mut().enumerate() {
            let t = i as f64 / FX_HZ;
            let a = phase.sin() * (-t / decay).exp() * f64::from(body);
            let b = (2. * phase).sin() * (-t / (decay * 0.48)).exp() * f64::from(shimmer);
            *sample += ((a + b) * ramp(i, attack * FX_HZ) * ramp(n - 1 - i, tail)) as f32;
            phase += TAU * freq_hz / FX_HZ;
        }
    }
}

fn peak(samples: &[f32]) -> f32 {
    samples.iter().map(|s| s.abs()).fold(0., f32::max)
}

pub fn cue(id: &str, ms: i32) -> Vec<u8> {
    if !(1..=1000).contains(&ms) {
        return vec![];
    }
    let frames = (ms as usize * FX_HZ as usize / 1000).max(64);
    let mut mix = vec![0.; frames];
    if !scores::play(id, &mut mix) {
        return vec![];
    }
    let n = 44.min(frames / 2);
    for i in 0..n {
        let taper = ramp(i, n as f64) as f32;
        mix[i] *= taper;
        mix[frames - 1 - i] *= taper;
    }
    wav(&mix, FX_HZ as u32, 1, 0.72 / peak(&mix).max(0.72))
}

struct Score {
    chords: [[u8; 4]; 4],
    notes: &'static [NoteEvent],
}

struct NoteEvent {
    time: f64,
    midi: u8,
    gain: f32,
    pan: f32,
}

fn hz(midi: u8) -> f64 {
    440. * 2_f64.powf((f64::from(midi) - 69.) / 12.)
}

/// Each step is a complex rotation. Periodic re-anchoring bounds roundoff over long voices.
struct Wave {
    step: f64,
    phase: (f64, f64),
    rotate: (f64, f64),
}

impl Wave {
    fn new(freq_hz: f64) -> Self {
        let step = TAU * freq_hz / MUSIC_HZ;
        Self {
            step,
            phase: (0., 1.),
            rotate: step.sin_cos(),
        }
    }

    fn next(&mut self, frame: usize) -> (f64, f64) {
        if frame > 0 && frame.is_multiple_of(4096) {
            self.phase = (self.step * frame as f64).sin_cos();
        }
        let (s, c) = self.phase;
        let (ds, dc) = self.rotate;
        self.phase = (s * dc + c * ds, c * dc - s * ds);
        (s, c)
    }
}

struct Voice {
    time: f64,
    freq_hz: f64,
    gain: f32,
    pan: f32,
    overtone: f32,
}

impl Voice {
    fn add(
        &self,
        mix: &mut [f32],
        frames: usize,
        min_gain: f32,
        mut sample: impl FnMut(usize) -> [f32; 2],
    ) {
        let volume = |p: f32| self.gain * (0.5 * (1. + p)).clamp(min_gain, 1. - min_gain);
        let (l, r) = (volume(-self.pan), volume(self.pan));
        let mut idx = ((self.time * MUSIC_HZ) as usize % LOOP_FRAMES) * 2;
        for i in 0..frames {
            let [a, b] = sample(i);
            mix[idx] += a * l;
            mix[idx + 1] += b * r;
            idx += 2;
            if idx == mix.len() {
                idx = 0;
            }
        }
    }

    fn pad(&self, mix: &mut [f32]) {
        let n = (5.8 * MUSIC_HZ) as usize;
        let attack = 1.65 * MUSIC_HZ;
        let tail = (2.15 * MUSIC_HZ) as usize;
        let mut l = Wave::new(self.freq_hz - 0.18);
        let mut r = Wave::new(self.freq_hz + 0.18);
        let mut harmonic = Wave::new(self.freq_hz * 2.);
        self.add(mix, n, 0.10, |i| {
            let env = if i >= n - tail {
                0.5 * (1. + (PI * (i - (n - tail)) as f64 / tail as f64).cos())
            } else {
                ramp(i, attack)
            } as f32;
            let over = (harmonic.next(i).0 * f64::from(self.overtone)) as f32;
            [
                (l.next(i).0 as f32 + over) * env,
                (r.next(i).0 as f32 + over) * env,
            ]
        });
    }

    fn bell(&self, mix: &mut [f32], night: bool) {
        let n = (MUSIC_HZ * if night { 2.9 } else { 2.5 }) as usize;
        let mut wave = Wave::new(self.freq_hz);
        let mut env = [
            1.,
            f64::from(self.overtone),
            f64::from(self.overtone * 0.35),
        ];
        let decay = [0.82, 0.32, 0.14].map(|t| (-1. / (MUSIC_HZ * t)).exp());
        self.add(mix, n, 0.12, |i| {
            let (s, c) = wave.next(i);
            let s2 = 2. * s * c;
            let s3 = s * (3. - 4. * s * s);
            let value = s * env[0] + s2 * env[1] + s3 * env[2];
            for (amount, rate) in env.iter_mut().zip(decay) {
                *amount *= rate;
            }
            let sample =
                (value * ramp(i, 0.014 * MUSIC_HZ) * ramp(n - 1 - i, 0.18 * MUSIC_HZ)) as f32;
            [sample; 2]
        });
    }
}

pub fn theme(id: &str, night: bool) -> Vec<u8> {
    let Some(score) = scores::theme(id) else {
        return vec![];
    };
    let mut mix = vec![0.; LOOP_FRAMES * 2];
    for (bar, chord) in score.chords.into_iter().enumerate() {
        for (v, midi) in chord.into_iter().enumerate() {
            Voice {
                time: bar as f64 * 4. + v as f64 * 0.06,
                freq_hz: hz(midi) * if night && v == 0 { 0.5 } else { 1. },
                gain: if v == 0 { 0.072 } else { 0.056 },
                pan: -0.35 + 0.70 * (v as f32 / 3.),
                overtone: if night { 0.10 } else { 0.20 },
            }
            .pad(&mut mix);
        }
    }
    for note in score.notes {
        Voice {
            time: note.time,
            freq_hz: hz(note.midi) * if night { 0.5 } else { 1. },
            gain: note.gain * if night { 0.88 } else { 1. },
            pan: note.pan,
            overtone: if night { 0.14 } else { 0.28 },
        }
        .bell(&mut mix, night);
    }
    wav(
        &mix,
        MUSIC_HZ as u32,
        2,
        0.28 / peak(&mix).max(f32::EPSILON),
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn missing_or_invalid_cues_do_not_allocate_output() {
        assert!(cue("FOCUS", i32::MAX).is_empty());
        assert!(cue("Unknown", 30).is_empty());
        assert!(theme("Unknown", false).is_empty());
    }

    #[test]
    fn mono_tone_begins_and_ends_at_zero() {
        let data = cue("FOCUS", 30);
        assert_eq!(&data[..4], b"RIFF");
        assert_eq!(data.len(), 44 + 2 * 1323);
        assert_eq!(&data[44..46], &[0; 2]);
        assert_eq!(&data[data.len() - 2..], &[0; 2]);
        assert!(data[44..].iter().any(|s| *s != 0));
    }
}
