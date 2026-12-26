use crate::artwork::image;
pub fn format(bytes: &[u8], mime: &str) -> Option<&'static str> {
    if !(12..=8 * 1024 * 1024).contains(&bytes.len()) {
        return None;
    }
    match mime {
        "image/png" if image::complete_png(bytes, 16384) => Some("png"),
        "image/jpeg" if bytes.starts_with(&[0xff, 0xd8]) && bytes.ends_with(&[0xff, 0xd9]) => {
            Some("jpg")
        }
        "image/webp" if &bytes[..4] == b"RIFF" && &bytes[8..12] == b"WEBP" => {
            let len = u32::from_le_bytes(bytes[4..8].try_into().ok()?) as usize;
            (12..=bytes.len() - 8).contains(&len).then_some("webp")
        }
        _ => None,
    }
}
