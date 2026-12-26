//! Bounded, lazy artwork extraction. Cache entries are keyed by media
//! identity, so replacing a ROM never reuses the old cartridge's picture.
use crate::{
    artwork::{self, image, rom},
    library::entry::Entry,
    library::files,
};
use sha2::{Digest, Sha256};
use std::{
    fs::{self, File},
    io::{self, Read, Seek, SeekFrom},
    path::{Path, PathBuf},
    sync::Mutex,
    time::SystemTime,
};
const MAX_PNG: usize = 4 * 1024 * 1024;
pub fn supported(entry: &Entry, hero: bool) -> bool {
    let Some(path) = entry.rom() else {
        return false;
    };
    let ext = files::extension(path);
    if ext.eq_ignore_ascii_case("pbp") {
        return true;
    }
    if ext.eq_ignore_ascii_case("iso") {
        return entry
            .system_id()
            .get(..3)
            .is_some_and(|id| id.eq_ignore_ascii_case("psp"));
    }
    if hero {
        return false;
    }
    ext.eq_ignore_ascii_case("nds")
        || ext.eq_ignore_ascii_case("zip")
            && ["nds", "ndsna", "dsi"]
                .iter()
                .any(|id| entry.system_id().eq_ignore_ascii_case(id))
        || ext.eq_ignore_ascii_case("png")
            && files::name(path).to_ascii_lowercase().ends_with(".p8.png")
}
fn read_png(path: &Path) -> Option<Vec<u8>> {
    let data = files::read(path, MAX_PNG).ok()?;
    image::complete_png(&data, 4096).then_some(data)
}
fn encode(pixels: &[i32; 1024]) -> Option<Vec<u8>> {
    let mut bytes = Vec::new();
    let mut encoder = png::Encoder::new(&mut bytes, 256, 256);
    encoder.set_color(png::ColorType::Rgba);
    encoder.set_depth(png::BitDepth::Eight);
    let mut rgba = Vec::with_capacity(256 * 256 * 4);
    for y in 0..256 {
        for x in 0..256 {
            let [a, r, g, b] = pixels[y / 8 * 32 + x / 8].to_be_bytes();
            rgba.extend_from_slice(&[r, g, b, a]);
        }
    }
    let mut writer = encoder.write_header().ok()?;
    writer.write_image_data(&rgba).ok()?;
    writer.finish().ok()?;
    Some(bytes)
}
fn banner<R: Read>(
    mut file: R,
    size: u64,
    compressed: Option<u64>,
    skip: impl FnOnce(&mut R, u64) -> io::Result<()>,
) -> Option<Vec<u8>> {
    let mut head = [0; 0x26c];
    file.read_exact(&mut head[..0xb4]).ok()?;
    let wrapper =
        head[..4] == 0xea00002eu32.to_le_bytes() && head[0xb0..0xb4] == 0x00964644u32.to_le_bytes();
    let n = if wrapper {
        file.read_exact(&mut head[0xb4..]).ok()?;
        head.len()
    } else {
        0xb4
    };
    let start =
        rom::banner_start(&head, size.try_into().ok()?, compressed.map(|c| c as i64))? as usize;
    let mut block = [0u8; 0x240];
    let overlap = n.saturating_sub(start).min(block.len());
    if overlap > 0 {
        block[..overlap].copy_from_slice(&head[start..start + overlap]);
    }
    if start > n {
        skip(&mut file, (start - n) as u64).ok()?;
    }
    file.read_exact(&mut block[overlap..]).ok()?;
    encode(&artwork::nds_icon(&block)?)
}
#[derive(Debug, thiserror::Error)]
pub enum CartridgeError {
    #[error(transparent)]
    Io(#[from] io::Error),
    #[error("Invalid ZIP")]
    InvalidZip,
    #[error(transparent)]
    Zip(#[from] zip::result::ZipError),
    #[error("More than one cartridge")]
    Multiple,
    #[error("No cartridge")]
    Missing,
}
pub fn open_zip(path: &Path) -> Result<zip::ZipArchive<File>, CartridgeError> {
    let mut file = File::open(path)?;
    let length = file.metadata()?.len();
    let tail_size = length.min(65535 + 22 + 20);
    file.seek(SeekFrom::End(-(tail_size as i64)))?;
    let mut tail = vec![0u8; tail_size as usize];
    file.read_exact(&mut tail)?;
    rom::zip_directory(&tail, length).ok_or(CartridgeError::InvalidZip)?;
    file.rewind()?;
    let archive = zip::ZipArchive::new(file)?;
    (archive.len() <= 1024)
        .then_some(archive)
        .ok_or(CartridgeError::InvalidZip)
}
pub(crate) fn cartridge(
    archive: &mut zip::ZipArchive<File>,
    playable: impl Fn(&str) -> bool,
) -> Result<zip::read::ZipFile<'_, File>, CartridgeError> {
    let mut slot = None;
    for i in 0..archive.len() {
        let entry = archive.by_index_raw(i)?;
        let mut parts = entry.name().rsplit(['/', '\\']);
        let name = parts.next().unwrap_or_default();
        if !entry.is_file()
            || name.starts_with('.')
            || parts.any(|dir| dir == "__MACOSX")
            || files::extension(Path::new(name)).eq_ignore_ascii_case("zip")
            || !playable(name)
        {
            continue;
        }
        if slot.replace(i).is_some() {
            return Err(CartridgeError::Multiple);
        }
    }
    let slot = slot.ok_or(CartridgeError::Missing)?;
    Ok(archive.by_index(slot)?)
}
fn zipped(path: &Path) -> Option<Vec<u8>> {
    let mut archive = open_zip(path).ok()?;
    let f = cartridge(&mut archive, |name| {
        files::extension(Path::new(name)).eq_ignore_ascii_case("nds")
    })
    .ok()?;
    let (size, compressed) = (f.size(), f.compressed_size());
    banner(f, size, Some(compressed), |file, n| {
        io::copy(&mut file.take(n), &mut io::sink()).map(|_| ())
    })
}
pub fn cached(path: &Path, dir: &Path, hero: bool) -> Option<PathBuf> {
    let ext = files::extension(path).to_ascii_lowercase();
    if ext == "png" && !hero && files::name(path).to_ascii_lowercase().ends_with(".p8.png") {
        read_png(path)?;
        return Some(path.to_owned());
    }
    let info = path.metadata().ok()?;
    if !info.is_file() || info.len() == 0 {
        return None;
    }
    let tag = if hero { "hero" } else { "cover" };
    let signature = format!(
        "v1\0{}\0{}\0{}\0{tag}",
        path.to_str()?,
        info.len(),
        files::timestamp(&info)
    );
    let hash = format!("{:x}", Sha256::digest(signature.as_bytes()));
    let dir = dir.join("embedded-art");
    let out = dir.join(format!("{}_{tag}.png", &hash[..32]));
    if out.is_file() && read_png(&out).is_some() {
        let _ = File::options()
            .write(true)
            .open(&out)
            .and_then(|f| f.set_modified(SystemTime::now()));
        return Some(out);
    }
    let bytes = match ext.as_str() {
        "nds" if !hero => banner(File::open(path).ok()?, info.len(), None, |file, n| {
            file.seek_relative(n as i64)
        })?,
        "zip" if !hero => zipped(path)?,
        "iso" | "pbp" => rom::playstation(path, hero)?,
        _ => return None,
    };
    store(&dir, &out, &bytes).ok()?;
    Some(out)
}
fn store(dir: &Path, out: &Path, bytes: &[u8]) -> io::Result<()> {
    const LIMIT: u64 = 32 * 1024 * 1024;
    // Both image workers share the same private directory. Replacements
    // can overcount, so measure again before actually evicting a file.
    static SIZES: Mutex<std::collections::BTreeMap<PathBuf, u64>> =
        Mutex::new(std::collections::BTreeMap::new());
    let mut sizes = SIZES.lock().unwrap_or_else(|e| e.into_inner());
    files::replace(out, bytes)?;
    if let Some(used) = sizes.get_mut(dir) {
        *used = used.saturating_add(bytes.len() as u64);
        if *used <= LIMIT {
            return Ok(());
        }
    }
    if let Some(used) = prune(dir, out, LIMIT) {
        sizes.insert(dir.to_owned(), used);
    } else {
        sizes.remove(dir);
    }
    Ok(())
}
fn prune(dir: &Path, keep: &Path, limit: u64) -> Option<u64> {
    let files = dir.read_dir().ok()?;
    let mut total = 0u64;
    let mut stamps = Vec::new();
    for f in files.flatten() {
        if let Ok(m) = f.metadata()
            && m.is_file()
            && files::extension(&f.path()) == "png"
        {
            total = total.saturating_add(m.len());
            if f.path() != keep {
                stamps.push((files::timestamp(&m), m.len(), f.path()));
            }
        }
    }
    if total > limit {
        stamps.sort_unstable();
        for (_, len, file) in stamps {
            if fs::remove_file(file).is_ok() {
                total -= len;
            }
            if total <= limit - limit / 8 {
                break;
            }
        }
    }
    Some(total)
}
#[cfg(test)]
mod tests {
    use super::*;
    use crate::library::catalog::Platform;
    use std::io::Write;

    #[test]
    fn platform_gates_ignore_case_and_keep_unrelated_archives_disabled() {
        for (system, rom, expected) in [
            ("NdS", "Game.Zip", [true, false]),
            ("ndsna", "Game.zip", [true, false]),
            ("dsi", "Game.zip", [true, false]),
            ("gba", "Game.zip", [false, false]),
            ("PSP", "Game.ISO", [true, true]),
            ("pspmini", "Game.iso", [true, true]),
            ("ps2", "Game.iso", [false, false]),
        ] {
            let platform = Platform::new(system, system, system, "zip iso");
            let game = Entry::game(platform.into(), rom.into(), rom, Default::default());
            assert_eq!(
                [supported(&game, false), supported(&game, true)],
                expected,
                "{system}"
            );
        }
    }

    #[test]
    fn pruning_makes_room_for_more_icons_without_removing_the_current_one() {
        let dir = tempfile::tempdir().unwrap();
        let first = dir.path().join("first.png");
        let last = dir.path().join("last.png");
        store(dir.path(), &first, &[1; 16]).unwrap();
        store(dir.path(), &last, &[2; 16]).unwrap();
        assert_eq!(prune(dir.path(), &last, 31), Some(16));
        assert!(!first.exists());
        assert!(last.exists());
    }
    #[test]
    fn cached_cartridge_and_archive_match() {
        let tmp = tempfile::tempdir().unwrap();
        let p = tmp.path().join("x.nds");
        let mut rom = vec![0; 0x640];
        rom[0x68..0x6c].copy_from_slice(&0x400u32.to_le_bytes());
        rom[0x420] = 0x11;
        rom[0x622] = 31;
        files::replace(&p, &rom).unwrap();
        let cover = cached(&p, tmp.path(), false).unwrap();
        assert!(cached(&p, tmp.path(), true).is_none());
        let expected = read_png(&cover).unwrap();
        for n in [1, 2] {
            let z = tmp.path().join(format!("bundle{n}.zip"));
            let mut writer = zip::ZipWriter::new(File::create(&z).unwrap());
            writer
                .start_file(
                    r"subdir\._Game.nds",
                    zip::write::SimpleFileOptions::default(),
                )
                .unwrap();
            writer.write_all(b"metadata").unwrap();
            for i in 0..n {
                writer
                    .start_file(format!("{i}.nds"), zip::write::SimpleFileOptions::default())
                    .unwrap();
                writer.write_all(&rom).unwrap();
            }
            writer.finish().unwrap();
            let file = cached(&z, tmp.path(), false);
            if n == 1 {
                assert_eq!(file.as_deref().and_then(read_png).as_ref(), Some(&expected));
            } else {
                assert!(file.is_none());
            }
        }
    }
}
