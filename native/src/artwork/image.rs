//! Decode geometry is in Android ImageDecoder's post-resize coordinates.
//! Keep allocations bounded even for extreme aspect ratios.
pub(super) const PNG_SIGNATURE: &[u8; 8] = b"\x89PNG\r\n\x1a\n";
pub(super) const PIXELS: i32 = 4_194_304;

pub fn bounded(width: i32, height: i32, scale: f32) -> [i32; 2] {
    if !scale.is_finite() || scale <= 0. {
        return [1, 1];
    }
    let resize = |side| ((side as f32 * scale.min(1.)).round() as i32).max(1);
    let (w, h) = (resize(width), resize(height));
    let pixels = i64::from(w) * i64::from(h);
    if pixels <= i64::from(PIXELS) {
        return [w, h];
    }
    let cap = (f64::from(PIXELS) / pixels as f64).sqrt();
    [w, h].map(|side| ((f64::from(side) * cap) as i32).clamp(1, PIXELS))
}

pub fn cover(width: i32, height: i32, target_w: i32, target_h: i32, focus: f32) -> [i32; 6] {
    let [w, h, x, y] = [width, height, target_w, target_h].map(|v| v.max(1));
    let scale = (x as f32 / w as f32).max(y as f32 / h as f32);
    let [w, h] = bounded(w, h, scale);
    let aspect = f64::from(x) / f64::from(y);
    let cw = ((f64::from(h) * aspect).round() as i32).clamp(1, w);
    let ch = ((f64::from(w) / aspect).round() as i32).clamp(1, h);
    let focus = if focus.is_finite() {
        focus.clamp(0., 1.)
    } else {
        0.5
    };
    // Match Math.round for negative half-pixel offsets.
    let shift = (((focus - 0.5) * w as f32) + 0.5).floor() as i32;
    let left = ((w - cw) / 2).saturating_add(shift).clamp(0, w - cw);
    let top = (h - ch) / 2;
    [w, h, left, top, left + cw, top + ch]
}

fn u32_be_at(bytes: &[u8], offset: usize) -> Option<u32> {
    Some(u32::from_be_bytes(
        bytes.get(offset..offset.checked_add(4)?)?.try_into().ok()?,
    ))
}

/// A successful sampled decoder can accept a truncated download. Verify the
/// chunk stream before caching it. Android still handles the actual pixels.
pub fn complete_png(bytes: &[u8], limit: i32) -> bool {
    if !(57..=8 * 1024 * 1024).contains(&bytes.len()) || limit <= 0 {
        return false;
    }
    let Some(mut rest) = bytes.strip_prefix(PNG_SIGNATURE) else {
        return false;
    };
    let mut pixels = false;
    for index in 0..4096 {
        let Some(size) = u32_be_at(rest, 0) else {
            return false;
        };
        let size = size as usize;
        if rest.len() < 12 || size > rest.len() - 12 {
            return false;
        }
        let (chunk, next) = rest.split_at(size + 12);
        if Some(crc32fast::hash(&chunk[4..8 + size])) != u32_be_at(chunk, 8 + size) {
            return false;
        }
        let tag = &chunk[4..8];
        if index == 0 {
            let valid = 1..=limit as u32;
            if tag != b"IHDR"
                || size != 13
                || !u32_be_at(chunk, 8).is_some_and(|w| valid.contains(&w))
                || !u32_be_at(chunk, 12).is_some_and(|h| valid.contains(&h))
            {
                return false;
            }
        } else if tag == b"IDAT" && size != 0 {
            pixels = true;
        } else if tag == b"IEND" {
            return pixels && size == 0 && next.is_empty();
        }
        rest = next;
    }
    false
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fits_panorama_or_tall_image_without_upsampling() {
        assert_eq!(
            cover(4000, 1000, 1856, 918, 0.5),
            [3672, 918, 908, 0, 2764, 918]
        );
        assert_eq!(
            cover(4000, 3000, 1856, 918, 0.5),
            [1856, 1392, 0, 237, 1856, 1155]
        );
        assert_eq!(
            cover(200, 100, 1200, 1200, 1.),
            [200, 100, 100, 0, 200, 100]
        );
        assert_eq!(bounded(i32::MAX, 1, 1.), [PIXELS, 1]);
        assert_eq!(bounded(0, 0, 1.), [1, 1]);
    }

    #[test]
    fn invalid_scale_and_focus_have_bounded_defaults() {
        for value in [f32::NAN, f32::INFINITY, f32::NEG_INFINITY] {
            assert_eq!(bounded(4000, 2000, value), [1, 1]);
            assert_eq!(
                cover(200, 100, 100, 100, value),
                [200, 100, 50, 0, 150, 100]
            );
        }
        assert_eq!(cover(200, 100, 100, 100, -1.)[2], 0);
        assert_eq!(cover(200, 100, 100, 100, 2.)[2], 100);
    }

    #[test]
    fn png_must_end_at_iend() {
        let mut bytes = Vec::new();
        png::Encoder::new(&mut bytes, 1, 1)
            .write_header()
            .unwrap()
            .write_image_data(&[0])
            .unwrap();
        assert!(complete_png(&bytes, 1));
        bytes.push(0);
        assert!(!complete_png(&bytes, 1));
        assert_eq!(u32_be_at(&bytes, usize::MAX), None);
    }

    #[test]
    fn truncated_and_extreme_chunks_are_rejected() {
        let mut png = b"\x89PNG\r\n\x1a\n".to_vec();
        png.extend([255; 64]);
        for i in 0..=png.len() {
            assert!(!complete_png(&png[..i], 2048));
        }
    }
}
