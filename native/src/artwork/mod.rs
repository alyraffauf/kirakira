//! Image analysis on decoded thumbnail samples and extraction of game metadata.
pub mod blur;
pub mod image;
pub mod material;
pub mod rom;
pub mod spec;

/// DS banners store sixteen 8x8 tiles in row-major order. Palette index zero
/// is transparent even when its RGB value is nonzero.
pub fn nds_icon(banner: &[u8]) -> Option<[i32; 1024]> {
    let entries = banner.get(0x220..0x240)?.chunks_exact(2);
    let mut palette = [0; 16];
    for (index, rgb) in entries.enumerate().skip(1) {
        let packed = i32::from(u16::from_le_bytes([rgb[0], rgb[1]]));
        let channel = |shift: u32| {
            let bits = (packed >> shift) & 31;
            (bits << 3) | (bits >> 2)
        };
        palette[index] = (0xffu32 << 24) as i32 | channel(0) << 16 | channel(5) << 8 | channel(10);
    }
    let bytes = &banner[0x20..0x220];
    if bytes.iter().all(|&v| v == 0) {
        return None;
    }
    let mut pixels = [0; 1024];
    for (tile, bytes) in bytes.chunks_exact(32).enumerate() {
        let origin = (tile / 4) * 8 * 32 + (tile % 4) * 8;
        for (i, &pair) in bytes.iter().enumerate() {
            let k = origin + i / 4 * 32 + i % 4 * 2;
            pixels[k] = palette[usize::from(pair & 15)];
            pixels[k + 1] = palette[usize::from(pair >> 4)];
        }
    }
    Some(pixels)
}

fn distance(a: i32, b: i32) -> i32 {
    [0, 8, 16]
        .map(|shift| ((a >> shift) & 255i32).abs_diff((b >> shift) & 255) as i32)
        .iter()
        .sum()
}

/// Find a detailed subject near the center without biasing a balanced panorama
/// toward one figure. Sample the upper two thirds, above most captions.
pub fn focus_x(pixels: &[i32], w: usize, h: usize, aspect: f32) -> f32 {
    if w < 8
        || h < 8
        || w.checked_mul(h) != Some(pixels.len())
        || !aspect.is_finite()
        || aspect <= 0.0
        || (w as f32) < h as f32 * aspect * 1.5
    {
        return 0.5;
    }
    let mut detail = vec![0.0_f32; w];
    for y in (h / 10).max(1)..h * 2 / 3 {
        for (x, value) in detail.iter_mut().enumerate().take(w - 1).skip(1) {
            let i = y * w + x;
            let delta =
                distance(pixels[i - 1], pixels[i + 1]) + distance(pixels[i - w], pixels[i + w]);
            *value += (delta * delta) as f32;
        }
    }
    let center = w / 2;
    let left: f32 = detail[..center].iter().sum();
    let right: f32 = detail.iter().rev().take(center).sum();
    if left.max(right) <= 2.0 * left.min(right) {
        return 0.5;
    }
    let radius = ((h as f32 * aspect / 2.0).round() as usize).max(1);
    let margin = radius.max(w / 5);
    if margin > (w - 1) / 2 {
        return 0.5;
    }
    let score = |x: usize| {
        let mut sum = 0.0;
        for (i, weight) in detail[x - radius..=x + radius].iter().enumerate() {
            let dx = i.abs_diff(radius) as f32;
            sum += weight * (1.0 - dx * dx / (radius as f32).powi(2));
        }
        sum * (1.0 - (x as f32 / w as f32 - 0.5).abs())
    };
    let mut best = center;
    let mut peak = score(center) * 1.15;
    for x in margin..w - margin {
        let value = score(x);
        if value > peak {
            best = x;
            peak = value;
        }
    }
    if best == center || best.abs_diff(center) > w / 5 {
        0.5
    } else {
        (best as f32 + radius as f32 * 0.2) / w as f32
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn banner_boundaries_and_palette_order() {
        let mut banner = [0; 576];
        for n in 0..=banner.len() {
            assert!(nds_icon(&banner[..n]).is_none());
        }
        banner[0x222..0x226].copy_from_slice(&[0x1f, 0, 0, 0x7c]);
        banner[0x20] = 0x21;
        banner[0x21f] = 0x10;
        let icon = nds_icon(&banner).unwrap();
        assert_eq!(icon[0] as u32, 0xffff0000);
        assert_eq!(icon[1] as u32, 0xff0000ff);
        assert_eq!(icon[1023], icon[0]);
        assert_eq!(icon[1022], 0);
    }

    #[test]
    fn invalid_images_do_not_pan() {
        assert_eq!(focus_x(&[], usize::MAX, 50, 0.7), 0.5);
        assert_eq!(focus_x(&[0; 100], 10, 10, f32::NAN), 0.5);
    }
}
