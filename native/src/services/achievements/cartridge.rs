//! RetroAchievements cartridge identification, including normalized byte
//! order, copier headers and DS program segments. Hashes identify local
//! games against a console catalog. No ROM contents are sent to the API.
use crate::{
    library::files,
    library::{catalog::Platform, embedded},
};
use anyhow::{Result, bail, ensure};
use md5::{Digest, Md5};
use std::{
    fs::File,
    io::{self, Read},
    path::Path,
};

const MAX_ROM: u64 = 64 * 1024 * 1024;
const MAX_PROGRAMS: usize = 16 * 1024 * 1024;
pub fn canonical(folder: &str) -> &str {
    match folder {
        "sfc" | "snesna" => "snes",
        "famicom" => "nes",
        "sgb" => "gb",
        "megadrive" | "megadrivejp" => "genesis",
        "sega32xjp" | "sega32xna" => "sega32x",
        "tg16" | "supergrafx" => "pcengine",
        "lynx" => "atarilynx",
        "ngpc" => "ngp",
        "wonderswancolor" => "wonderswan",
        other => other,
    }
}
pub fn console(p: &Platform) -> i32 {
    if p.console > 0 {
        return p.console;
    }
    match canonical(&p.normalized_id()) {
        "genesis" => 1,
        "n64" => 2,
        "snes" => 3,
        "gb" => 4,
        "gba" => 5,
        "gbc" => 6,
        "nes" => 7,
        "pcengine" => 8,
        "sega32x" => 10,
        "mastersystem" => 11,
        "atarilynx" => 13,
        "ngp" => 14,
        "gamegear" => 15,
        "nds" => 18,
        "atari2600" => 25,
        "virtualboy" => 28,
        "wonderswan" => 53,
        _ => 0,
    }
}
pub fn stamp(platform: &Platform, key: &str, size: i64, modified: i64) -> String {
    let suffix = if matches!(
        canonical(&platform.normalized_id()),
        "atarilynx" | "pcengine"
    ) {
        "/v2"
    } else {
        ""
    };
    format!("{key}/{size}/{modified}{suffix}")
}

pub fn compute(p: &Platform, path: &Path) -> Result<String> {
    let folder = p.normalized_id();
    let kind = canonical(&folder);
    if !files::extension(path).eq_ignore_ascii_case("zip") {
        let file = File::open(path)?;
        let size = file.metadata()?.len();
        return hash(kind, file, size);
    }
    let mut zip = embedded::open_zip(path).ok_or_else(|| anyhow::anyhow!("Invalid ZIP"))?;
    let mut item = embedded::cartridge(&mut zip, |name| p.playable(name))?;
    let size = item.size();
    hash(kind, &mut item, size)
}

fn header(system: &str, size: u64, first: &[u8]) -> usize {
    match system {
        "snes" if size % 8192 == 512 => 512,
        "pcengine" if size & 512 != 0 => 512,
        "atarilynx" if first.len() > 64 && first.starts_with(b"LYNX\0") => 64,
        "nes" if first.len() >= 16 && first.starts_with(b"NES\x1a") => 16,
        _ => 0,
    }
}
fn hash(system: &str, mut input: impl Read, size: u64) -> Result<String> {
    let mut digest = Md5::new();
    if system == "nds" {
        ds(&mut input, size, &mut digest)?;
    } else {
        ensure!((1..=MAX_ROM).contains(&size), "Invalid cartridge length");
        let mut bytes = vec![0; 65536];
        let mut remaining = size;
        let mut word = 1;
        while remaining > 0 {
            let n = remaining.min(bytes.len() as u64) as usize;
            let block = &mut bytes[..n];
            input.read_exact(block)?;
            let mut skip = 0;
            if remaining == size {
                skip = header(system, size, block);
                if system == "n64" {
                    word = match block[0] {
                        0x80 => 1,
                        0x37 => 2,
                        0x40 => 4,
                        _ => bail!("Unknown N64 byte order"),
                    };
                }
            }
            if word > 1 {
                ensure!(n.is_multiple_of(word), "Incomplete N64 word");
                for part in block.chunks_exact_mut(word) {
                    part.reverse();
                }
            }
            digest.update(&block[skip..]);
            remaining -= n as u64;
        }
        ensure!(
            input.read(&mut [0])? == 0,
            "Unexpected extra cartridge data"
        );
    }
    Ok(format!("{:x}", digest.finalize()))
}

fn ds(mut input: impl Read, length: u64, digest: &mut Md5) -> Result<()> {
    let mut header = [0; 512];
    input.read_exact(&mut header)?;
    let get = |h: &[u8], i: usize| u32::from_le_bytes(h[i..i + 4].try_into().unwrap()) as usize;
    let prefixed = get(&header, 0) == 0xea00_002e && get(&header, 0xb0) == 0x0096_4644;
    if prefixed {
        input.read_exact(&mut header)?;
    }
    digest.update(&header[..0x160]);
    let offsets = [get(&header, 0x20), get(&header, 0x30), get(&header, 0x68)];
    let sizes = [get(&header, 0x2c), get(&header, 0x3c), 0xa00];
    ensure!(
        sizes[0].saturating_add(sizes[1]) <= MAX_PROGRAMS,
        "Invalid DS program size"
    );
    let mut blocks = sizes.map(|n| vec![0; n]);
    let mut order = [0, 1, 2];
    order.sort_by_key(|&i| (offsets[i], sizes[i]));
    let mut pos = 512;
    for i in order {
        let start = offsets[i];
        if i == 2 && start == 0 {
            continue;
        }
        ensure!(
            (pos..=512 * 1024 * 1024).contains(&start),
            "Invalid DS layout"
        );
        let end = start + sizes[i];
        if i != 2 {
            ensure!(
                end as u64 + if prefixed { 512 } else { 0 } <= length,
                "Truncated DS program"
            );
        }
        let skip = (start - pos) as u64;
        let skipped = io::copy(&mut input.by_ref().take(skip), &mut io::sink())?;
        // DS emulators accept a short final banner. Keep the bytes actually
        // present and pad its missing tail with zeroes. Both program sections
        // remain mandatory, even when an archive reports an incorrect size.
        let read = io::copy(
            &mut input.by_ref().take(sizes[i] as u64),
            &mut blocks[i].as_mut_slice(),
        )?;
        if i != 2 {
            ensure!(
                skipped == skip && read == sizes[i] as u64,
                "Truncated DS program"
            );
        }
        pos = end;
    }
    for b in blocks {
        digest.update(b);
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    fn read(kind: &str, bytes: &[u8]) -> String {
        hash(kind, bytes, bytes.len() as u64).unwrap()
    }
    #[test]
    fn normalizes_copier_headers_but_leaves_raw_data_intact() {
        let raw = [5u8; 8192];
        for (system, prefix) in [
            ("nes", 16),
            ("snes", 512),
            ("pcengine", 512),
            ("atarilynx", 64),
        ] {
            let mut bytes = vec![0; prefix];
            if system == "nes" {
                bytes[..4].copy_from_slice(b"NES\x1a");
            }
            if system == "atarilynx" {
                bytes[..4].copy_from_slice(b"LYNX");
            }
            bytes.extend(raw);
            assert_eq!(read(system, &bytes), read("gb", &raw));
            assert_ne!(read("gb", &bytes), read("gb", &raw));
        }
        assert_eq!(read("gb", b"abc"), "900150983cd24fb0d6963f7d28e17f72");
    }
    #[test]
    fn n64_orders_invalid_lengths_and_oversize() {
        let expected = read("n64", &[0x80, 0x37, 0x12, 0x40]);
        for other in [[0x37, 0x80, 0x40, 0x12], [0x40, 0x12, 0x37, 0x80]] {
            assert_eq!(expected, read("n64", &other));
        }
        assert!(hash("n64", &[0x37u8][..], 1).is_err());
        assert!(hash("n64", &[0x15u8][..], 1).is_err());
        assert!(hash("gb", &[0u8; 8][..], 7).is_err());
        assert!(hash("gb", &[0u8; 8][..], MAX_ROM + 1).is_err());
        assert!(hash("gb", io::empty(), 0).is_err());
    }
    #[test]
    fn ds_programs_in_logical_order_with_optional_short_icon_and_prefix() {
        let mut raw = vec![0; 524];
        for (i, n) in [
            (0x20, 516u32),
            (0x30, 512),
            (0x2c, 4),
            (0x3c, 4),
            (0x68, 520),
        ] {
            raw[i..i + 4].copy_from_slice(&n.to_le_bytes());
        }
        raw[512..].copy_from_slice(b"arm7arm9icon");
        let mut logical = raw[..0x160].to_vec();
        logical.extend_from_slice(b"arm9arm7icon");
        logical.resize(0x160 + 8 + 0xa00, 0);
        assert_eq!(read("nds", &raw), read("gb", &logical));
        let mut wrapper = vec![0; 512];
        wrapper[..4].copy_from_slice(&0xea00_002eu32.to_le_bytes());
        wrapper[0xb0..0xb4].copy_from_slice(&0x0096_4644u32.to_le_bytes());
        wrapper.extend_from_slice(&raw);
        assert_eq!(read("nds", &wrapper), read("nds", &raw));
        raw[0x20..0x24].copy_from_slice(&513u32.to_le_bytes());
        assert!(hash("nds", raw.as_slice(), 524).is_err());
    }
    #[test]
    fn zip_accepts_exactly_one_playable_member() {
        use std::io::Write;
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("game.zip");
        let p = Platform::new("GB", "", "local", "gb zip");
        assert_eq!(console(&p), 4);
        for n in 0..=2 {
            let mut z = zip::ZipWriter::new(File::create(&path).unwrap());
            z.start_file("__MACOSX/copy.gb", zip::write::SimpleFileOptions::default())
                .unwrap();
            z.write_all(b"metadata").unwrap();
            for i in 0..=n {
                z.start_file(
                    if i == 0 {
                        "note.txt".into()
                    } else {
                        format!("a/{i}.gb")
                    },
                    zip::write::SimpleFileOptions::default(),
                )
                .unwrap();
                z.write_all(b"abc").unwrap();
            }
            z.finish().unwrap();
            assert_eq!(
                compute(&p, &path).ok(),
                (n == 1).then(|| read("gb", b"abc"))
            );
        }
    }
}
