use super::*;
use Point::*;
use std::sync::LazyLock;

// Each pair gives the base and random variation, in seed order.
struct ParticleSpec {
    vx: (f32, f32),
    vy: (f32, f32),
    radius: (f32, f32),
    spin: (f32, f32),
}
const SEASON_PHYSICS: [ParticleSpec; 5] = [
    ParticleSpec {
        vx: (14., 22.),
        vy: (24., 26.),
        radius: (9., 7.),
        spin: (25., 35.),
    },
    ParticleSpec {
        vx: (-10., 20.),
        vy: (-12., -18.),
        radius: (5., 6.),
        spin: (0., 0.),
    },
    ParticleSpec {
        vx: (18., 26.),
        vy: (28., 30.),
        radius: (11., 8.),
        spin: (32., 44.),
    },
    ParticleSpec {
        vx: (-8., 16.),
        vy: (22., 26.),
        radius: (4.5, 5.5),
        spin: (0., 0.),
    },
    ParticleSpec {
        vx: (-4., 8.),
        vy: (-5., 10.),
        radius: (7., 8.),
        spin: (10., 0.),
    },
];
pub fn backdrop_image(panel: Panel, theme: &'static str, top: bool) -> Image {
    // Half-resolution RGB_565 backdrop cuts memory 8x and is baked once into the
    // opaque scene RenderNode rather than upscaled every frame.
    let scale = (960. / panel.w.max(panel.h))
        .min(panel.scale * 0.5)
        .max(0.1);
    Image::Backdrop {
        width: ((panel.w * scale).round() as i32).max(160),
        height: ((panel.h * scale).round() as i32).max(120),
        theme,
        top,
    }
}

impl Draw<'_> {
    pub fn backdrop(&mut self, top: bool) {
        let panel = self.panel;
        let img = backdrop_image(panel, self.p.id, top);
        if self.request_image(&img).is_some() {
            self.image(&img, panel.screen(), WHITE);
        } else {
            self.gradient(panel.screen(), 0., &self.p.backdrop_ramp);
        }
    }
    // Rasterize the static stipple and washes once per theme and display.
    pub fn paint_backdrop(&mut self, top: bool) {
        static DOTS: LazyLock<Vec<f32>> = LazyLock::new(|| {
            let mut dots = vec![];
            for row in -1..=57 {
                for col in -1..=58 {
                    dots.extend([
                        col as f32 * 34. + if row % 2 == 0 { 0. } else { 17. },
                        row as f32 * 19.,
                    ]);
                }
            }
            dots
        });
        let p = self.p;
        let panel = self.panel;
        self.gradient(panel.screen(), 0., &p.backdrop_ramp);
        let s = (panel.w / 1920.).max(panel.h / 1080.);
        self.local((panel.w - 1920. * s) * 0.5, (panel.h - 1080. * s) * 0.5, s);
        let washes: &[(f32, f32, f32)] = if p.dark {
            &[(960., 180., 1080.), (960., 920., 940.)]
        } else {
            &[
                (160., 160., 920.),
                (1750., 720., 920.),
                (1620., 210., 740.),
                (380., 1050., 760.),
            ]
        };
        for (&(x, y, r), &tint) in washes.iter().zip(p.backdrop_washes.iter()) {
            if tint != 0 {
                self.glow(x, y, r, fade(tint, 0.5));
            }
        }
        self.paint(
            Shape::Dots(&DOTS),
            Ink::Stroke(p.pick(0x196b5375, 0x13dfdae3), 4.2),
        );
        if top {
            for (i, (x, y, r)) in [
                (152., 201., 14.),
                (1701., 170., 9.),
                (250., 870., 11.),
                (1610., 938., 17.),
                (77., 609., 7.),
                (1830., 672., 10.),
                (1030., 904., 6.),
                (1366., 240., 9.),
            ]
            .into_iter()
            .enumerate()
            {
                self.star(x, y, r, p.top_stars[i % 4]);
            }
        }
        self.restore();
    }
    /// Clip moving effects to the illustration area. The bottom controls
    /// and status bars remain readable at every density.
    pub fn particles(&mut self, area: Rect, count: usize) {
        if !self.motion || !area.valid() {
            return;
        }
        let kind = self.p.season;
        // Keep each theme's seeded positions stable across changes to Season.
        let seed = match kind {
            Season::Spring => 0,
            Season::Summer => 1,
            Season::Autumn => 2,
            Season::Winter => 3,
            Season::Stars => 4,
        };
        let spec = &SEASON_PHYSICS[seed];
        let mut state = 0x51a7_u64 ^ (seed as u64).wrapping_mul(0x9e3779b97f4a7c15);
        let mut rand = || {
            state = state
                .wrapping_mul(6364136223846793005)
                .wrapping_add(1442695040888963407);
            (state >> 40) as f32 / 16777216.
        };
        let t = (self.now.rem_euclid(3600000) as f32) * 0.001;
        self.save();
        self.clip(area, 0.);
        for i in 0..count {
            self.draw_particle(area, i, t, spec, &mut rand);
        }
        self.restore();
        // Ambient motion can wait two to three refreshes. Interaction and row slides
        // still ask for the next vsync and win over this delay.
        self.after(if kind == Season::Stars { 48 } else { 33 });
    }
    fn draw_particle(
        &mut self,
        area: Rect,
        i: usize,
        t: f32,
        spec: &ParticleSpec,
        rand: &mut impl FnMut() -> f32,
    ) {
        let p = self.p;
        let kind = p.season;
        let d = 0.45 + 0.55 * rand();
        let x = rand() * area.w();
        let y = rand() * area.h();
        let phase = rand() * std::f32::consts::TAU;
        let angle = rand() * 360.;
        // Fixed spin must not advance the seeded sequence for the next particle.
        let mut sample = |(base, variation)| {
            if variation == 0. {
                base
            } else {
                base + variation * rand()
            }
        };
        let vx = sample(spec.vx);
        let vy = sample(spec.vy);
        let r = sample(spec.radius);
        let spin = sample(spec.spin);
        let sway = (phase + t * 0.85).sin() * if kind == Season::Stars { 5. } else { 17. };
        let x = area.l - 25. + (x + t * vx * d + sway).rem_euclid(area.w() + 50.);
        let y = area.t - 25. + (y + t * vy * d).rem_euclid(area.h() + 50.);
        let a = (0.40 + 0.26 * (phase + t * 1.9).sin()) * d;
        let r = r * d;
        let tint = fade([p.accent, p.star_gold, p.accent_soft, WHITE][i % 4], a);
        if kind == Season::Summer {
            self.glow(x, y, r * 2.65, fade(p.star_gold, a));
            self.circle(x, y, r * 0.42, fade(WHITE, a));
            return;
        }
        if kind == Season::Winter {
            self.circle(x, y, r, fade(p.pick(0xff879dd5, WHITE), a));
            return;
        }
        self.local(x, y, r);
        self.rotate(angle + spin * t * if i.is_multiple_of(2) { 1. } else { -1. });
        match kind {
            Season::Spring | Season::Autumn => {
                let color = if kind == Season::Spring {
                    mix(p.accent, WHITE, d * 0.58)
                } else {
                    mix(p.accent, p.star_gold, d)
                };
                self.path(
                    &[
                        Move(0., 1.),
                        Quad(-1.4, -0.13, -0.22, -1.),
                        Line(0., -0.65),
                        Line(0.30, -1.),
                        Quad(1.3, -0.2, 0., 1.),
                        Close,
                    ],
                    Ink::Solid(fade(color, a)),
                );
            }
            _ => self.star(0., 0., 1., tint),
        }
        self.restore();
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn seasonal_particles_follow_the_complete_season_name() {
        use Season::*;
        for (i, p) in THEMES.iter().enumerate() {
            assert_eq!(
                p.season,
                [Stars, Spring, Summer, Autumn, Winter][i % 5],
                "{}",
                p.id
            );
        }
    }
}
