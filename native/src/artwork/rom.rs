//! Read only the directory sectors and artwork required for a preview.
//! Offsets are 64-bit even on armeabi-v7a and x86 handsets.
use super::image;
use std::fs::File;
use std::io::{Read, Seek, SeekFrom};

const SECTOR_BYTES: usize = 2048;
const MAX_DIRECTORY_BYTES: u32 = 1024 * 1024;
const MAX_PNG_BYTES: u32 = 4 * 1024 * 1024;

fn u16_at(bytes: &[u8], offset: usize) -> Option<u16> {
    Some(u16::from_le_bytes(
        bytes.get(offset..offset.checked_add(2)?)?.try_into().ok()?,
    ))
}

fn u32_at(bytes: &[u8], offset: usize) -> Option<u32> {
    Some(u32::from_le_bytes(
        bytes.get(offset..offset.checked_add(4)?)?.try_into().ok()?,
    ))
}

struct Disc {
    file: File,
    len: u64,
}

#[derive(Clone, Copy)]
struct Entry {
    offset: u64,
    size: u32,
}

impl Entry {
    fn parse(record: &[u8]) -> Option<Self> {
        Some(Self {
            offset: u64::from(u32_at(record, 2)?) * SECTOR_BYTES as u64,
            size: u32_at(record, 10)?,
        })
    }
}

impl Disc {
    fn read(&mut self, offset: u64, buf: &mut [u8]) -> Option<()> {
        if buf.len() as u64 > self.len.checked_sub(offset)? {
            return None;
        }
        self.file.seek(SeekFrom::Start(offset)).ok()?;
        self.file.read_exact(buf).ok()
    }

    fn png(&mut self, art: Entry) -> Option<Vec<u8>> {
        if !(57..=MAX_PNG_BYTES).contains(&art.size)
            || u64::from(art.size) > self.len.checked_sub(art.offset)?
        {
            return None;
        }
        let mut signature = [0; 8];
        self.read(art.offset, &mut signature)?;
        if &signature != image::PNG_SIGNATURE {
            return None;
        }
        let mut bytes = vec![0; art.size as usize];
        bytes[..8].copy_from_slice(&signature);
        self.file.read_exact(&mut bytes[8..]).ok()?;
        image::complete_png(&bytes, 4096).then_some(bytes)
    }

    fn package(&mut self, hero: bool) -> Option<Entry> {
        let mut header = [0; 40];
        self.read(0, &mut header)?;
        if !header.starts_with(b"\0PBP") {
            return None;
        }
        let slot = if hero { 4 } else { 1 };
        let start = u32_at(&header, 8 + slot * 4)?;
        let end = u32_at(&header, 8 + (slot + 1) * 4)?;
        if start < header.len() as u32 {
            return None;
        }
        Some(Entry {
            offset: start.into(),
            size: end.checked_sub(start)?,
        })
    }

    fn root(&mut self) -> Option<Entry> {
        let mut sector = [0; SECTOR_BYTES];
        for n in 16..32 {
            self.read(n * SECTOR_BYTES as u64, &mut sector)?;
            if &sector[1..7] != b"CD001\x01" {
                return None;
            }
            match sector[0] {
                255 => return None,
                1 => {
                    let root = &sector[156..];
                    if u16_at(&sector, 128)? as usize != SECTOR_BYTES
                        || root[0] < 34
                        || root[25] & 2 == 0
                    {
                        return None;
                    }
                    return Entry::parse(root);
                }
                _ => (),
            }
        }
        None
    }

    fn find(&mut self, dir: Entry, name: &[u8], directory: bool) -> Option<Entry> {
        if !(1..=MAX_DIRECTORY_BYTES).contains(&dir.size)
            || u64::from(dir.size) > self.len.checked_sub(dir.offset)?
        {
            return None;
        }
        let mut sector = [0; SECTOR_BYTES];
        for at in (0..dir.size as usize).step_by(SECTOR_BYTES) {
            let chunk = &mut sector[..SECTOR_BYTES.min(dir.size as usize - at)];
            self.read(dir.offset + at as u64, chunk)?;
            let mut records: &[u8] = chunk;
            while let Some(&length) = records.first() {
                if length == 0 {
                    break;
                } // Padding to the next sector.
                if length < 34 {
                    return None;
                }
                let record = records.get(..length as usize)?;
                let raw = record.get(33..33 + record[32] as usize)?;
                if (record[25] & 2 != 0) == directory {
                    let mut base = raw.split(|&b| b == b';').next()?;
                    while let Some(shorter) = base.strip_suffix(b".") {
                        base = shorter;
                    }
                    if base.eq_ignore_ascii_case(name) {
                        return Entry::parse(record);
                    }
                }
                records = &records[length as usize..];
            }
        }
        None
    }
}

pub fn playstation(path: &std::path::Path, hero: bool) -> Option<Vec<u8>> {
    let file = File::open(path).ok()?;
    let len = file.metadata().ok()?.len();
    let mut disc = Disc { file, len };
    let art = if path.extension()?.eq_ignore_ascii_case("iso") {
        let root = disc.root()?;
        let game = disc.find(root, b"PSP_GAME", true)?;
        let name: &[u8] = if hero { b"PIC1.PNG" } else { b"ICON0.PNG" };
        disc.find(game, name, false)?
    } else {
        disc.package(hero)?
    };
    disc.png(art)
}

/// Inspect the bounded tail before Android opens the ZIP's directory. The
/// additional 20 bytes include any ZIP64 locator even with a full comment.
pub fn zip_directory(tail: &[u8], length: u64) -> Option<()> {
    let start = length.checked_sub(tail.len() as u64)?;
    let skip = tail.len().saturating_sub(22 + 65535);
    let mut records = tail
        .windows(22)
        .enumerate()
        .skip(skip)
        .filter(|(_, window)| window.starts_with(b"PK\x05\x06"));
    let (pos, record) = records.next()?;
    if records.next().is_some() || pos + 22 + usize::from(u16_at(record, 20)?) != tail.len() {
        return None;
    }
    if pos >= 20 && tail[pos - 20..pos].starts_with(b"PK\x06\x07") {
        return None;
    }
    let entries = u16_at(record, 10)?;
    let size = u32_at(record, 12)?;
    let offset = u32_at(record, 16)?;
    if !(1..=1024).contains(&entries)
        || u16_at(record, 8)? != entries
        || !(1..=2 * 1024 * 1024).contains(&size)
        || offset == u32::MAX
        || u64::from(offset) + u64::from(size) > start + pos as u64
    {
        return None;
    }
    Some(())
}

pub(crate) const MAX_DS_ROM_BYTES: u64 = 512 * 1024 * 1024;

/// Bound the entire decompressed prefix, including skipped bytes and any copier header.
pub(crate) fn ds_read_limit(size: u64, compressed: Option<u64>) -> Option<u64> {
    match compressed {
        None => Some(size),
        Some(0) => None,
        Some(bytes) if size <= MAX_DS_ROM_BYTES => {
            let budget = bytes
                .saturating_mul(100)
                .clamp(1024 * 1024, 128 * 1024 * 1024);
            Some(size.min(budget))
        }
        Some(_) => None,
    }
}

/// Both regular and archived cartridges may have a 512-byte copier header.
/// Never ask the decompressor to skip beyond a reasonable expansion budget.
pub fn banner_start(header: &[u8], size: u64, compressed: Option<u64>) -> Option<i32> {
    let base = if u32_at(header, 0)? == 0xea00002e && u32_at(header, 0xb0)? == 0x00964644 {
        512
    } else {
        0
    };
    let offset = u64::from(u32_at(header, base + 0x68)?);
    if !(0x6c..=MAX_DS_ROM_BYTES).contains(&offset) {
        return None;
    }
    let start = base as u64 + offset;
    if start + 0x240 > ds_read_limit(size, compressed)? {
        return None;
    }
    i32::try_from(start).ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn overflowing_word_offsets_are_rejected() {
        assert_eq!(u16_at(&[], usize::MAX), None);
        assert_eq!(u32_at(&[], usize::MAX), None);
    }

    #[test]
    fn non_png_disc_art_stops_after_the_signature() {
        let file = tempfile::tempfile().unwrap();
        let len = u64::from(MAX_PNG_BYTES);
        file.set_len(len).unwrap();
        let mut disc = Disc { file, len };
        let art = Entry {
            offset: 0,
            size: MAX_PNG_BYTES,
        };
        let allocated = crate::testing::allocated_bytes(|| {
            assert!(disc.png(art).is_none());
        });
        assert!(allocated < MAX_PNG_BYTES as usize);
        assert_eq!(disc.file.stream_position().unwrap(), 8);
    }

    #[test]
    fn ordinary_and_compressed_cartridges_share_offsets() {
        let mut header = [0u8; 1024];
        header[0x68..0x6c].copy_from_slice(&0x6cu32.to_le_bytes());
        assert_eq!(banner_start(&header, 0x2ac, None), Some(0x6c));
        assert_eq!(banner_start(&header, 0x2ac, Some(0)), None);
        assert_eq!(banner_start(&header, 0x2ab, Some(20)), None);
        header[0x68..0x6c].copy_from_slice(&0x200000u32.to_le_bytes());
        assert_eq!(banner_start(&header, 0x300000, None), Some(0x200000));
        assert_eq!(banner_start(&header, 0x300000, Some(32)), None);
        assert_eq!(banner_start(&header, 0x300000, Some(50000)), Some(0x200000));
    }

    #[test]
    fn directory_must_end_before_footer() {
        let mut tail = [0u8; 22];
        tail[..4].copy_from_slice(b"PK\x05\x06");
        tail[8] = 1;
        tail[10] = 1;
        tail[12] = 30;
        assert!(zip_directory(&tail, 52).is_some());
        assert!(zip_directory(&tail, 51).is_none());
        tail[20] = 1;
        assert!(zip_directory(&tail, 52).is_none());
    }
}
