//! Cached theme surfaces. One texture per style works at every display density.
//! The visible key is one unit wide, with 1/8 unit of transparent padding.
#[derive(Clone, Copy, Debug, Eq, Hash, PartialEq)]
pub enum Surface {
    Key {
        kind: Key,
        tile: u32,
        tint: u32,
        dark: bool,
    },
    Folder {
        tint: u32,
    },
}

#[derive(Clone, Copy, Debug, Eq, Hash, PartialEq)]
pub enum Key {
    Tile { active: bool },
    Case { active: bool },
}
impl Key {
    pub fn radius(self) -> f32 {
        if matches!(self, Self::Case { .. }) {
            0.088
        } else {
            0.19
        }
    }
}

type Rgb = [f32; 3];
const WHITE: Rgb = [255.; 3];
const BLACK: Rgb = [0.; 3];

fn mix(a: Rgb, b: Rgb, t: f32) -> Rgb {
    let t = t.clamp(0., 1.);
    std::array::from_fn(|i| a[i] + t * (b[i] - a[i]))
}

fn rgb(p: i32) -> Rgb {
    let [_, r, g, b] = p.to_be_bytes();
    [r as f32, g as f32, b as f32]
}

fn argb(c: Rgb, a: f32) -> i32 {
    let [r, g, b] = c.map(|v| v.round() as u8);
    i32::from_be_bytes([(255. * a).round() as u8, r, g, b])
}

fn edge(distance: f32, scale: f32) -> f32 {
    (0.5 - distance * scale).clamp(0., 1.)
}

fn rounded(x: f32, y: f32, radius: f32) -> f32 {
    let u = x.abs() - 0.5 + radius;
    let v = y.abs() - 0.5 + radius;
    (u.max(0.).powi(2) + v.max(0.).powi(2)).sqrt() + u.max(v).min(0.) - radius
}

struct KeyShader {
    radius: f32,
    active: bool,
    dark: bool,
    porcelain: Rgb,
    tint: Rgb,
    px: f32,
}

impl KeyShader {
    fn new(style: Key, px: f32, base: Rgb, accent: Rgb, dark: bool) -> Self {
        let radius = style.radius();
        let active = matches!(
            style,
            Key::Tile { active: true } | Key::Case { active: true }
        );
        let porcelain = mix(
            base,
            accent,
            if active {
                0.14
            } else if dark {
                0.013
            } else {
                0.032
            },
        );
        let tint = if dark {
            [8., 9., 14.]
        } else {
            mix([118., 96., 123.], accent, 0.22)
        };
        Self {
            radius,
            active,
            dark,
            porcelain,
            tint,
            px,
        }
    }
    fn sample(&self, x: f32, y: f32) -> i32 {
        let Self {
            radius,
            active,
            dark,
            porcelain,
            tint,
            px,
        } = *self;
        let d = rounded(x, y, radius);
        if d > 0.01 {
            // Keep the cast shadow off the selection backing.
            if active {
                return 0;
            }
            let gap = rounded(x, y - 0.035, radius).max(0.);
            let alpha = (-gap * 36.).exp() * 0.20 + (-gap * 19.).exp() * 0.095;
            return if dark {
                argb(BLACK, alpha * 2.7)
            } else {
                argb([74., 37., 68.], alpha)
            };
        }
        let light = (-y + 0.44).clamp(0., 1.);
        let face = mix(
            porcelain,
            WHITE,
            if dark { light * 0.11 } else { light * 0.77 },
        );
        let rim = mix(tint, WHITE, light * (if dark { 0.35 } else { 0.8 }));
        let bevel = ((-d - 0.004) * 46.).clamp(0., 1.);
        let mut key = mix(mix(face, rim, if dark { 0.78 } else { 0.62 }), face, bevel);
        let reflection = (1. - (d + 0.014).abs() * 99.).max(0.) * light;
        key = mix(key, WHITE, reflection * if dark { 0.29 } else { 1. });
        key = mix(
            key,
            tint,
            edge(d - 0.004, px) * (d * 400. + 1.).clamp(0., 1.) * 0.23,
        );
        let fade = edge(d - 0.005, px);
        argb(key, fade)
    }
}

// The back lip and tab sit under a rounded, raised front. The caller adds the
// platform mark or a user-selected cover to this texture before caching it.
fn folder(x: f32, y: f32, px: f32, tint: Rgb) -> i32 {
    let rect = |cx: f32, cy: f32, width: f32, height: f32, r: f32| {
        rounded(
            (x - cx).abs() + 0.5 - width / 2.,
            (y - cy).abs() + 0.5 - height / 2.,
            r,
        )
    };
    let tab = rect(-0.25, -0.22, 0.50, 0.56, 0.145);
    let back = rect(0., 0.015, 1., 0.89, 0.17);
    let front = rect(0., 0.065, 1., 0.87, 0.17);
    let dist = back.min(tab).min(front);
    let a = edge(dist, px);
    if a == 0. {
        return 0;
    }
    let glaze = |d: f32, light: f32| {
        let gleam = (1. - (d + 0.018).abs() * 46.).max(0.) * (0.08 - y).max(0.);
        let border = (1. + d * 40.).max(0.);
        let base = mix(tint, BLACK, 0.08 + 0.07 * y + 0.16 * border);
        mix(base, WHITE, light + gleam * 0.91)
    };
    let rear = mix(glaze(back, 0.53), glaze(tab, 0.31), edge(tab, px));
    let lip = (0.50 - y).clamp(0., 1.);
    let face = glaze(front, 0.058 + 0.21 * lip * lip + 0.2 * lip.powi(12));
    argb(mix(rear, face, edge(front, px)), a)
}

pub fn surface(size: usize, surface: Surface) -> Vec<i32> {
    if !(8..=1024).contains(&size) {
        return Vec::new();
    }
    match surface {
        Surface::Folder { tint } => {
            let accent = rgb(tint as i32);
            render(size, 0.5, |x, y| folder(x, y, size as f32, accent))
        }
        Surface::Key {
            kind,
            tile,
            tint,
            dark,
        } => {
            let shader = KeyShader::new(
                kind,
                size as f32 / 1.25,
                rgb(tile as i32),
                rgb(tint as i32),
                dark,
            );
            render(size, 0.625, |x, y| shader.sample(x, y))
        }
    }
}

fn render(size: usize, half: f32, sample: impl Fn(f32, f32) -> i32) -> Vec<i32> {
    let inv_px = 1. / (size as f32 / (2. * half));
    let mut output = vec![0; size * size];
    for (row, line) in output.chunks_exact_mut(size).enumerate() {
        let y = (row as f32 + 0.5) * inv_px - half;
        for (col, pixel) in line.iter_mut().enumerate() {
            let x = (col as f32 + 0.5) * inv_px - half;
            *pixel = sample(x, y);
        }
    }
    output
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn folder_has_a_raised_tab_and_a_solid_face() {
        let pixels = surface(200, Surface::Folder { tint: 0xffed4185 });
        let alpha = |x: usize, y: usize| pixels[y * 200 + x] as u32 >> 24;
        assert_eq!(alpha(55, 6), 255);
        assert_eq!(alpha(145, 6), 0);
        assert_eq!(alpha(100, 100), 255);
        assert_eq!(alpha(0, 199), 0);
    }
}
