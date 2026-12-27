//! RetroAchievements cartridge identification, including normalized byte
//! order, copier headers and DS program segments. Hashes identify local
//! games against a console catalog. No ROM contents are sent to the API.
use crate::{
    artwork::rom::{MAX_DS_ROM_BYTES, ds_read_limit},
    library::files,
    library::{
        catalog::{self, Platform},
        embedded,
    },
};
use md5::{Digest, Md5};
use std::{
    fs::File,
    io::{self, Read},
    path::Path,
};

#[derive(Debug, thiserror::Error)]
pub enum HashError {
    #[error("Invalid cartridge length")]
    InvalidLength,
    #[error("Unknown N64 byte order")]
    UnknownByteOrder,
    #[error("Incomplete N64 word")]
    IncompleteWord,
    #[error("Unexpected extra cartridge data")]
    ExtraData,
    #[error("Invalid DS program size")]
    InvalidProgramSize,
    #[error("Invalid DS layout")]
    InvalidLayout,
    #[error("Invalid DS archive size")]
    InvalidArchiveSize,
    #[error("DS archive expansion limit exceeded")]
    ExpansionLimit,
    #[error("Truncated DS program")]
    TruncatedProgram,
    #[error(transparent)]
    Io(#[from] io::Error),
    #[error(transparent)]
    Cartridge(#[from] embedded::CartridgeError),
}
const MAX_ROM: u64 = 64 * 1024 * 1024;
const MAX_PROGRAMS: usize = 16 * 1024 * 1024;
pub fn canonical(folder: &str) -> &str {
    match catalog::hardware(folder) {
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

pub fn compute(p: &Platform, path: &Path) -> Result<String, HashError> {
    let folder = p.normalized_id();
    let kind = canonical(&folder);
    if !files::extension(path).eq_ignore_ascii_case("zip") {
        let file = File::open(path)?;
        let size = file.metadata()?.len();
        return hash(kind, file, size, None);
    }
    let mut zip = embedded::open_zip(path)?;
    let item = embedded::cartridge(&mut zip, |name| p.playable(name))?;
    let size = item.size();
    let compressed_bytes = item.compressed_size();
    hash(kind, item, size, Some(compressed_bytes))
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
fn hash(
    system: &str,
    mut input: impl Read,
    size: u64,
    compressed_bytes: Option<u64>,
) -> Result<String, HashError> {
    let mut digest = Md5::new();
    if system == "nds" {
        ds(&mut input, size, compressed_bytes, &mut digest)?;
    } else {
        if !(1..=MAX_ROM).contains(&size) {
            return Err(HashError::InvalidLength);
        }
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
                        _ => return Err(HashError::UnknownByteOrder),
                    };
                }
            }
            if word > 1 {
                if !n.is_multiple_of(word) {
                    return Err(HashError::IncompleteWord);
                }
                for part in block.chunks_exact_mut(word) {
                    part.reverse();
                }
            }
            digest.update(&block[skip..]);
            remaining -= n as u64;
        }
        if input.read(&mut [0])? != 0 {
            return Err(HashError::ExtraData);
        }
    }
    Ok(format!("{:x}", digest.finalize()))
}

fn ds(
    input: impl Read,
    length: u64,
    compressed_bytes: Option<u64>,
    digest: &mut Md5,
) -> Result<(), HashError> {
    let limit = ds_read_limit(length, compressed_bytes).ok_or(HashError::InvalidArchiveSize)?;
    let mut input = input.take(limit);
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
    if sizes[0].saturating_add(sizes[1]) > MAX_PROGRAMS {
        return Err(HashError::InvalidProgramSize);
    }
    let prefix = if prefixed { 512 } else { 0 };
    let mut skips = [0; 3];
    let mut reads = sizes;
    let mut order = [0, 1, 2];
    order.sort_by_key(|&i| (offsets[i], sizes[i]));
    let mut pos = 512;
    for i in order {
        let start = offsets[i];
        if i == 2 && start == 0 {
            reads[i] = 0;
            continue;
        }
        if !(pos..=MAX_DS_ROM_BYTES as usize).contains(&start) {
            return Err(HashError::InvalidLayout);
        }
        let absolute = prefix + start as u64;
        if i == 2 {
            // Emulators zero-pad short or absent final banners. Never skip past EOF.
            reads[i] = (sizes[i] as u64).min(length.saturating_sub(absolute)) as usize;
            if reads[i] == 0 {
                continue;
            }
        }
        let end = absolute + reads[i] as u64;
        if end > length {
            return Err(HashError::TruncatedProgram);
        }
        if end > limit {
            return Err(HashError::ExpansionLimit);
        }
        skips[i] = (start - pos) as u64;
        pos = start + reads[i];
    }

    let mut blocks = sizes.map(|n| vec![0; n]);
    for i in order {
        let skip = skips[i];
        let skipped = io::copy(&mut input.by_ref().take(skip), &mut io::sink())?;
        let read = io::copy(
            &mut input.by_ref().take(reads[i] as u64),
            &mut blocks[i].as_mut_slice(),
        )?;
        if i != 2 && (skipped != skip || read != sizes[i] as u64) {
            return Err(HashError::TruncatedProgram);
        }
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
        hash(kind, bytes, bytes.len() as u64, None).unwrap()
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
        assert!(matches!(
            hash("n64", &[0x37u8][..], 1, None),
            Err(HashError::IncompleteWord)
        ));
        assert!(matches!(
            hash("n64", &[0x15u8][..], 1, None),
            Err(HashError::UnknownByteOrder)
        ));
        assert!(matches!(
            hash("gb", &[0u8; 8][..], 7, None),
            Err(HashError::ExtraData)
        ));
        assert!(matches!(
            hash("gb", &[0u8; 8][..], MAX_ROM + 1, None),
            Err(HashError::InvalidLength)
        ));
        assert!(matches!(
            hash("gb", io::empty(), 0, None),
            Err(HashError::InvalidLength)
        ));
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
        assert!(matches!(
            hash("nds", raw.as_slice(), 524, None),
            Err(HashError::InvalidLayout)
        ));
    }
    #[test]
    fn ds_rejects_invalid_ranges_before_reading_any_section() {
        let mut header = [0; 512];
        header[0x20..0x24].copy_from_slice(&512u32.to_le_bytes());
        header[0x2c..0x30].copy_from_slice(&(MAX_PROGRAMS as u32).to_le_bytes());
        header[0x30..0x34].copy_from_slice(&(512u32 + MAX_PROGRAMS as u32).to_le_bytes());
        assert!(matches!(
            hash("nds", &header[..], 512, Some(0)),
            Err(HashError::InvalidArchiveSize)
        ));
        let allocated = crate::testing::allocated_bytes(|| {
            assert!(matches!(
                hash("nds", &header[..], 512, None),
                Err(HashError::TruncatedProgram)
            ));
        });
        assert!(allocated < MAX_PROGRAMS);

        header[0x2c..0x30].copy_from_slice(&1u32.to_le_bytes());
        header[0x30..0x34].copy_from_slice(&(512u32 * 1024 * 1024 - 1).to_le_bytes());
        header[0x3c..0x40].copy_from_slice(&1u32.to_le_bytes());
        let mut stream = io::Cursor::new([header, [0; 512]].concat());
        let error = hash("nds", &mut stream, 512 * 1024 * 1024, Some(1024)).unwrap_err();
        assert!(matches!(error, HashError::ExpansionLimit));
        assert_eq!(stream.position(), 512);
    }

    #[test]
    fn zipped_ds_program_must_fit_the_expansion_budget() {
        use std::io::Write;
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("game.zip");
        let mut zip = zip::ZipWriter::new(File::create(&path).unwrap());
        zip.start_file(
            "game.nds",
            zip::write::SimpleFileOptions::default()
                .compression_method(zip::CompressionMethod::Deflated),
        )
        .unwrap();
        let mut rom = vec![0; 2 * 1024 * 1024];
        rom[0x20..0x24].copy_from_slice(&512u32.to_le_bytes());
        rom[0x2c..0x30].copy_from_slice(&1u32.to_le_bytes());
        let last = rom.len() as u32 - 1;
        rom[0x30..0x34].copy_from_slice(&last.to_le_bytes());
        rom[0x3c..0x40].copy_from_slice(&1u32.to_le_bytes());
        zip.write_all(&rom).unwrap();
        zip.finish().unwrap();
        let platform = Platform::new("nds", "", "local", "nds zip");
        let error = compute(&platform, &path).unwrap_err();
        assert!(matches!(error, HashError::ExpansionLimit));
    }

    #[test]
    fn zip_accepts_exactly_one_playable_member() {
        use std::io::Write;
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("game.zip");
        let p = Platform::new("GB", "", "local", "gb zip");
        assert_eq!(console(&p), 4);
        assert!(matches!(
            compute(&p, &dir.path().join("missing.gb")),
            Err(HashError::Io(_))
        ));
        files::replace(&path, b"invalid").unwrap();
        assert!(matches!(
            compute(&p, &path),
            Err(HashError::Cartridge(embedded::CartridgeError::InvalidZip))
        ));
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
            let result = compute(&p, &path);
            match n {
                0 => assert!(matches!(
                    result,
                    Err(HashError::Cartridge(embedded::CartridgeError::Missing))
                )),
                1 => assert_eq!(result.unwrap(), read("gb", b"abc")),
                _ => assert!(matches!(
                    result,
                    Err(HashError::Cartridge(embedded::CartridgeError::Multiple))
                )),
            }
        }
    }
}
