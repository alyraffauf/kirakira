//! Small ambient and session artwork. A running sum keeps both passes linear.
//! The stored pixels are straight ARGB, so weight RGB by alpha before averaging.
const RADIUS: usize = 6;
const SPAN: i32 = 2 * RADIUS as i32 + 1;

fn line(src: &[i32], dest: &mut [i32], length: usize, stride: usize, transparent: bool) {
    if length == 0 {
        return;
    }
    let channels = |i: usize| {
        let [a, r, g, b] = src[i * stride].to_be_bytes().map(i32::from);
        let weight = if transparent { a } else { 255 };
        [weight, r * weight, g * weight, b * weight]
    };
    let mut sum = [0; 4];
    for k in 0..SPAN as usize {
        let add = channels(k.saturating_sub(RADIUS).min(length - 1));
        for ch in 0..4 {
            sum[ch] += add[ch];
        }
    }
    for i in 0..length {
        let [a, r, g, b] = sum;
        dest[i * stride] = if a == 0 {
            0
        } else {
            i32::from_be_bytes([a / SPAN, r / a, g / a, b / a].map(|v| v as u8))
        };
        let remove = channels(i.saturating_sub(RADIUS));
        let add = channels((i + RADIUS + 1).min(length - 1));
        for ch in 0..4 {
            sum[ch] += add[ch] - remove[ch];
        }
    }
}

fn smooth(low: f32, high: f32, value: f32) -> f32 {
    let t = ((value - low) / (high - low)).clamp(0., 1.);
    t * t * (3. - 2. * t)
}

fn wash(pixels: &mut [i32], width: usize, height: usize, peak: f32) {
    let w = width as f32;
    let h = height as f32;
    for (y, row) in pixels.chunks_exact_mut(width).enumerate() {
        // Feather to zero under the status bar and along the lower edge.
        let ny = y as f32 / (h - 1.).max(1.);
        let top = smooth(0.11, 0.25, ny);
        let bottom = 1. - smooth(0.76, 0.99, ny);
        let dy = (y as f32 - (h - 1.) * 0.46) / (h * 0.58);
        for (x, pixel) in row.iter_mut().enumerate() {
            let dx = (x as f32 - (w - 1.) * 0.5) / (w * 0.62);
            let radial = 1. - smooth(0.28, 1.18, (dx * dx + dy * dy).sqrt());
            let alpha = (255. * peak * top * bottom * (0.28 + 0.72 * radial)) as u8;
            *pixel = (i32::from(alpha) << 24) | (*pixel & 0x00ffffff);
        }
    }
}

pub fn backdrop(pixels: &mut [i32], w: usize, h: usize, transparent: bool, wash_peak: f32) {
    if w == 0
        || h == 0
        || pixels.len() > super::image::PIXELS as usize
        || w.checked_mul(h) != Some(pixels.len())
    {
        return;
    }
    let mut tmp = vec![0; pixels.len()];
    for _ in 0..2 {
        for (row, output) in pixels.chunks_exact(w).zip(tmp.chunks_exact_mut(w)) {
            line(row, output, w, 1, transparent);
        }
        for x in 0..w {
            line(&tmp[x..], &mut pixels[x..], h, w, transparent);
        }
    }
    if wash_peak.is_finite() && wash_peak > 0. {
        wash(pixels, w, h, wash_peak.min(1.));
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn transparent_edges_keep_their_color() {
        let mut sample = vec![0x00ff0000; 3 * 5];
        sample[7] = 0xff00ffffu32 as i32;
        backdrop(&mut sample, 3, 5, true, 0.);
        assert!(sample.iter().all(|v| v & 0xffffff == 0x00ffff && *v != 0));
        let mut opaque = [0x00123456];
        backdrop(&mut opaque, 1, 1, false, 0.);
        assert_eq!(opaque[0] as u32, 0xff123456);
    }

    #[test]
    fn empty_lines_and_oversized_backdrops_are_ignored() {
        line(&[], &mut [], 0, 1, false);
        let width = crate::artwork::image::PIXELS as usize + 1;
        let mut pixels = vec![0; width];
        backdrop(&mut pixels, width, 1, false, 0.);
        assert_eq!(pixels[0], 0);
    }

    #[test]
    fn wash_is_optional_and_capped_at_full_opacity() {
        let sample = |peak| {
            let mut pixels = [-1; 25];
            backdrop(&mut pixels, 5, 5, false, peak);
            pixels
        };
        for peak in [f32::NAN, f32::INFINITY, f32::NEG_INFINITY, -1.] {
            assert_eq!(sample(peak), sample(0.));
        }
        assert_eq!(sample(f32::MAX), sample(1.));
    }

    #[test]
    fn ambient_wash_fades_to_transparent_at_both_edges() {
        let mut pixels = vec![-1; 120 * 68];
        backdrop(&mut pixels, 120, 68, false, 0.44);
        assert_eq!(pixels[60], 0x00ffffff);
        assert_eq!(pixels[67 * 120 + 60], 0x00ffffff);
        assert_eq!(pixels[32 * 120 + 60], 0x70ffffff);
    }
}
