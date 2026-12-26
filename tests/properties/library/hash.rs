//! Match local cartridge formats to RetroAchievements IDs.
use super::*;
use crate::{
    library::catalog::Platform,
    services::achievements::cartridge::{HashError, compute},
};
use md5::{Digest, Md5};
use proptest::test_runner::TestCaseResult;

fn expected(bytes: &[u8]) -> String {
    format!("{:x}", Md5::digest(bytes))
}

fn verify(
    dir: &std::path::Path,
    id: &str,
    ext: &str,
    bytes: &[u8],
    want: Option<&str>,
) -> TestCaseResult {
    let sys = Platform::new(id, id, id, &format!("{ext} zip"));
    let path = dir.join(format!("Game.{ext}"));
    std::fs::write(&path, bytes).unwrap();
    let zip = archive(dir, ext, bytes, 1);
    for file in [path, zip] {
        let actual = compute(&sys, &file).ok();
        prop_assert_eq!(
            actual.as_deref(),
            want,
            "{} {} ({})",
            id,
            file.display(),
            bytes.len()
        );
    }
    Ok(())
}

const BOUNDARIES: &[usize] = &[
    1, 15, 16, 17, 511, 512, 513, 8191, 8192, 8193, 24576, 32767, 32768, 32769, 65519, 65520,
    65521, 65535, 65536, 65537,
];

proptest! {
    #![proptest_config(disk_cases())]

    #[test]
    fn bank_and_copier_boundaries(
        size in prop::sample::select(BOUNDARIES),
        pattern in any::<[u8; 32]>(),
        id in prop::sample::select(vec!["gba", "gb", "gbc"])
    ) {
        let dir = tempfile::tempdir().unwrap();
        let body: Vec<u8> = pattern.into_iter().cycle().take(size).collect();
        let reference = expected(&body);
        verify(dir.path(), id, id, &body, Some(&reference))?;

        let mut nes = vec![0u8; 16];
        nes[..4].copy_from_slice(b"NES\x1a");
        nes.extend(&body);
        verify(dir.path(), "nes", "nes", &nes, Some(&reference))?;
        if size <= 16 {
            let slice = if size < 16 { &nes[..size] } else { &[] };
            verify(dir.path(), "nes", "nes", &nes[..size], Some(&expected(slice)))?;
        }
        nes[3] = 25;
        verify(dir.path(), "nes", "nes", &nes, Some(&expected(&nes)))?;

        let mut snes = vec![0u8; 512];
        snes.extend(&body);
        let logical = if size.is_multiple_of(8192) {
            &body
        } else {
            &snes
        };
        verify(dir.path(), "snes", "smc", &snes, Some(&expected(logical)))?;
    }

    #[test]
    fn byte_order_in_every_n64_format(
        words in prop::sample::select(vec![1usize, 2, 16383, 16384, 16385, 32769]),
        pattern in any::<[u8; 32]>()
    ) {
        let dir = tempfile::tempdir().unwrap();
        let mut data: Vec<_> = pattern.into_iter().cycle().take(4 * words).collect();
        data[..4].copy_from_slice(&0x80371240u32.to_be_bytes());
        let reference = expected(&data);
        for (unit, ext) in [(1, "z64"), (2, "v64"), (4, "n64")] {
            let image: Vec<u8> = data
                .chunks_exact(unit)
                .flat_map(|c| c.iter().rev().copied())
                .collect();
            verify(dir.path(), "n64", ext, &image, Some(&reference))?;
            if unit > 1 {
                verify(dir.path(), "n64", ext, &image[..image.len() - 1], None)?;
            }
        }
        data[0] = 0x12;
        verify(dir.path(), "n64", "z64", &data, None)?;
    }

    #[test]
    fn ds_programs_are_read_in_logical_order(
        order in prop::sample::select(vec!["97", "79", "97I", "79I", "9I7", "7I9", "I97", "I79"]),
        tail in prop::sample::select(vec![-1i32, 0, 1, 2559, 2560, 2561]),
        wrapped in any::<bool>(),
        a9 in prop::collection::vec(any::<u8>(), 1..1024),
        a7 in prop::collection::vec(any::<u8>(), 1..512),
        icon in any::<[u8; 32]>()
    ) {
        check_ds(order, tail, wrapped, &a9, &a7, icon)?;
    }
}

fn check_ds(
    order: &str,
    tail: i32,
    wrapped: bool,
    a9: &[u8],
    a7: &[u8],
    icon: [u8; 32],
) -> TestCaseResult {
    let dir = tempfile::tempdir().unwrap();
    let len = if order.ends_with('I') {
        tail
    } else if order.contains('I') {
        2560
    } else {
        0
    };
    let banner: Vec<_> = icon.into_iter().cycle().take(len.max(0) as usize).collect();
    let mut image = vec![0u8; 512];
    let set = |image: &mut [u8], offset: usize, n: usize| {
        image[offset..offset + 4].copy_from_slice(&(n as u32).to_le_bytes())
    };
    set(&mut image, 0x2c, a9.len());
    set(&mut image, 0x3c, a7.len());
    for c in order.chars() {
        let (offset, content) = match c {
            '9' => (0x20, a9),
            '7' => (0x30, a7),
            _ => (0x68, banner.as_slice()),
        };
        image.extend_from_slice(&[0u8; 5]);
        let pos = image.len() + usize::from(c == 'I' && len < 0);
        set(&mut image, offset, pos);
        image.extend_from_slice(content);
    }
    let mut padded = banner;
    padded.resize(2560, 0);
    let reference = expected(&[&image[..352], a9, a7, &padded].concat());
    let contents = |data: Vec<u8>| if wrapped { wrapped_ds(&data) } else { data };
    verify(
        dir.path(),
        "nds",
        "nds",
        &contents(image.clone()),
        Some(&reference),
    )?;
    if order.ends_with('I') {
        image.copy_within(0x20..0x24, 0x30);
    } else {
        image.pop();
    }
    verify(dir.path(), "nds", "nds", &contents(image), None)
}

#[test]
fn ambiguous_or_empty_cartridges_are_skipped() {
    let dir = tempfile::tempdir().unwrap();
    verify(dir.path(), "gba", "gba", &[], None).unwrap();
    let sys = Platform::new("gba", "Handheld", "gba", "gba zip");
    for n in [0, 2, 3] {
        assert!(matches!(
            compute(&sys, &archive(dir.path(), "gba", &[1], n)),
            Err(HashError::Cartridge(_))
        ));
    }
}
