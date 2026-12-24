use super::*;
use crate::{
    artwork::{self},
    library::embedded,
    library::files,
};
use std::{fs, io::Cursor, path::Path};

fn encode(color: [u8; 3]) -> Vec<u8> {
    let mut data = Vec::new();
    let mut encoder = png::Encoder::new(&mut data, 1, 1);
    encoder.set_color(png::ColorType::Rgb);
    let mut png = encoder.write_header().unwrap();
    png.write_image_data(&color).unwrap();
    png.finish().unwrap();
    data
}

fn put(bytes: &mut [u8], pos: usize, n: usize) {
    bytes[pos..pos + 4].copy_from_slice(&(n as u32).to_le_bytes());
}

fn package(cover: &[u8], hero: &[u8], pad: usize) -> Vec<u8> {
    let mut bytes = vec![0; 40 + pad];
    bytes[..4].copy_from_slice(b"\0PBP");
    for (i, slot) in [&[][..], cover, &[], &[], hero, &[], &[], &[]]
        .into_iter()
        .enumerate()
    {
        let pos = bytes.len();
        put(&mut bytes, 8 + i * 4, pos);
        bytes.extend(slot);
    }
    bytes
}

fn color(rgb: u16, index: u8) -> [u8; 4] {
    if index == 0 {
        return [0; 4];
    }
    let scale = |bits: u16| ((bits & 31) * 8 + (bits & 31) / 4) as u8;
    [scale(rgb), scale(rgb >> 5), scale(rgb >> 10), 255]
}
fn decode(path: &Path) -> Vec<u8> {
    let data = fs::read(path).unwrap();
    let mut reader = png::Decoder::new(Cursor::new(data)).read_info().unwrap();
    let mut pixels = vec![0; reader.output_buffer_size().unwrap()];
    let info = reader.next_frame(&mut pixels).unwrap();
    assert_eq!(
        (info.width, info.height, info.color_type),
        (256, 256, png::ColorType::Rgba)
    );
    pixels
}

fn check_banner(palette: [u16; 16], indices: Vec<u8>, wrapped: bool, pad: usize) {
    let offset = 512 + pad;
    let mut rom = vec![0u8; offset + 0x240];
    put(&mut rom, 0x68, offset);
    let banner = &mut rom[offset..];
    for (i, idx) in indices.iter().copied().enumerate() {
        let x = i % 32;
        let y = i / 32;
        let tile = y / 8 * 4 + x / 8;
        let byte = 0x20 + 32 * tile + (y % 8) * 4 + (x % 8) / 2;
        banner[byte] |= idx << (4 * (x & 1));
    }
    for (i, c) in palette.iter().enumerate() {
        let at = 0x220 + 2 * i;
        banner[at..at + 2].copy_from_slice(&c.to_le_bytes());
    }
    let decoded = artwork::nds_icon(banner).unwrap();
    let expected: Vec<_> = indices
        .into_iter()
        .map(|i| color(palette[i as usize], i))
        .collect();
    for (pixel, [r, g, b, a]) in decoded.into_iter().zip(&expected) {
        assert_eq!(pixel.to_be_bytes(), [*a, *r, *g, *b]);
    }
    let bytes = if wrapped { wrapped_ds(&rom) } else { rom };
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("Test.nds");
    let zip = archive(dir.path(), "nds", &bytes, 1);
    fs::write(&path, &bytes).unwrap();
    let extracted = embedded::cached(&path, dir.path(), false).unwrap();
    let archived = embedded::cached(&zip, dir.path(), false).unwrap();
    assert_eq!(fs::read(&extracted).unwrap(), fs::read(archived).unwrap());
    for (i, pixel) in decode(&extracted).chunks_exact(4).enumerate() {
        assert_eq!(pixel, expected[i / 256 / 8 * 32 + i % 256 / 8]);
    }
    assert_eq!(bytes, fs::read(&path).unwrap());
    assert!(embedded::cached(&path, dir.path(), true).is_none());
    fs::write(&path, &bytes[..bytes.len() - 1]).unwrap();
    assert!(embedded::cached(&path, dir.path(), false).is_none());
}

proptest! {
    #![proptest_config(disk_cases())]

    #[test]
    fn tiled_icons(
        palette in any::<[u16; 16]>(),
        mut indices in prop::collection::vec(0u8..16, 1024),
        wrapped in any::<bool>(),
        pad in 0usize..1024
    ) {
        indices[0] = 0;
        indices[1] = 1;
        check_banner(palette, indices, wrapped, pad);
    }

    #[test]
    fn independent_package_slots(
        colors in any::<[[u8; 3]; 2]>(),
        pad in 0usize..=1024,
        corrupt_hero in any::<bool>()
    ) {
        check_package(colors, pad, corrupt_hero);
    }
}

fn check_package(colors: [[u8; 3]; 2], pad: usize, hero: bool) {
    let [a, b] = colors.map(encode);
    let bytes = package(&a, &b, pad);
    let tmp = tempfile::tempdir().unwrap();
    let path = tmp.path().join("Game.PBP");
    let extract = |hero| embedded::cached(&path, tmp.path(), hero);
    fs::write(&path, &bytes).unwrap();
    for (is_hero, want) in [(false, &a), (true, &b)] {
        let out = extract(is_hero).unwrap();
        assert_eq!(fs::read(&out).unwrap(), *want);
        files::replace(&out, b"damaged").unwrap();
        assert_eq!(extract(is_hero), Some(out.clone()));
        assert_eq!(fs::read(out).unwrap(), *want);
    }
    assert_eq!(bytes, fs::read(&path).unwrap());
    let mut broken = bytes;
    let at = 40 + pad + if hero { a.len() } else { 0 };
    broken[at + 4] ^= 1;
    // Distinct size invalidates both slots even with coarse timestamp resolution.
    broken.push(0);
    fs::write(&path, &broken).unwrap();
    assert!(extract(hero).is_none());
    assert!(extract(!hero).is_some());
    broken.truncate(at + 20);
    fs::write(&path, &broken).unwrap();
    assert!(extract(hero).is_none());
    fs::write(&path, package(&b, &a, pad + 2)).unwrap();
    assert_eq!(fs::read(extract(false).unwrap()).unwrap(), b);
    assert_eq!(fs::read(extract(true).unwrap()).unwrap(), a);
}
