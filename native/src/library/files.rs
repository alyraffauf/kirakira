//! Bounded reads and atomic writes for launcher-owned files.
use anyhow::{Result, ensure};
use std::fs::{self, File, OpenOptions};
use std::io::{self, Read, Write};
use std::path::{Component, Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::UNIX_EPOCH;

pub fn limited(input: impl Read, max_bytes: usize) -> Result<Vec<u8>> {
    let mut bytes = Vec::new();
    input
        .take((max_bytes as u64).saturating_add(1))
        .read_to_end(&mut bytes)?;
    ensure!(bytes.len() <= max_bytes, "File too large");
    Ok(bytes)
}
pub fn read(path: &Path, max_bytes: usize) -> Result<Vec<u8>> {
    limited(File::open(path)?, max_bytes)
}
pub fn text(path: &Path, max_bytes: usize) -> Result<String> {
    Ok(String::from_utf8(read(path, max_bytes)?)?)
}
pub fn replace(path: &Path, bytes: &[u8]) -> io::Result<()> {
    atomic(path, |f| f.write_all(bytes))
}
/// Create a unique sibling on the same volume. A failed writer leaves the last
/// complete file visible to readers, including when two downloads race.
pub fn atomic(path: &Path, write: impl FnOnce(&mut File) -> io::Result<()>) -> io::Result<()> {
    checked(path, write, |_| Ok(()))
}
pub fn checked<E: From<io::Error>>(
    path: &Path,
    write: impl FnOnce(&mut File) -> io::Result<()>,
    verify: impl FnOnce(&Path) -> Result<(), E>,
) -> Result<(), E> {
    static NEXT: AtomicU64 = AtomicU64::new(1);
    let dir = path
        .parent()
        .ok_or_else(|| io::Error::other("Missing parent"))?;
    fs::create_dir_all(dir)?;
    let (tmp, mut f) = loop {
        let tmp = dir.join(format!(
            ".kira-{}-{}.tmp",
            std::process::id(),
            NEXT.fetch_add(1, Ordering::Relaxed)
        ));
        match OpenOptions::new().create_new(true).write(true).open(&tmp) {
            Err(e) if e.kind() == io::ErrorKind::AlreadyExists => continue,
            result => break (tmp, result?),
        }
    };
    let result = write(&mut f)
        .and_then(|_| f.sync_all())
        .map_err(E::from)
        .and_then(|_| verify(&tmp))
        .and_then(|_| fs::rename(&tmp, path).map_err(E::from));
    if result.is_err() {
        let _ = fs::remove_file(tmp);
    }
    result
}
pub fn timestamp(info: &fs::Metadata) -> i64 {
    info.modified()
        .ok()
        .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
        .map_or(0, |d| d.as_millis() as i64)
}
pub fn canonical(path: &Path) -> PathBuf {
    path.canonicalize().unwrap_or_else(|_| normalize(path))
}
pub fn normalize(path: &Path) -> PathBuf {
    let mut out = PathBuf::new();
    for part in path.components() {
        match part {
            Component::CurDir => {}
            Component::ParentDir => {
                if out.file_name().is_some() {
                    out.pop();
                } else if !out.has_root() {
                    out.push(part);
                }
            }
            _ => out.push(part),
        }
    }
    out
}
pub fn relative(s: &str) -> bool {
    !s.is_empty()
        && !s.contains(['\\', '\0'])
        && s.split('/').all(|c| !c.is_empty() && !c.starts_with('.'))
}
pub fn name(path: &Path) -> &str {
    path.file_name().and_then(|s| s.to_str()).unwrap_or("")
}
pub fn stem(path: &Path) -> &str {
    path.file_stem().and_then(|s| s.to_str()).unwrap_or("")
}
pub fn extension(path: &Path) -> &str {
    path.extension().and_then(|s| s.to_str()).unwrap_or("")
}
pub fn image(path: &Path) -> bool {
    matches!(
        extension(path).to_ascii_lowercase().as_str(),
        "png" | "jpg" | "jpeg" | "webp"
    )
}
#[cfg(unix)]
pub fn identity(info: &fs::Metadata) -> (u64, u64) {
    use std::os::unix::fs::MetadataExt;
    (info.dev(), info.ino())
}
pub fn same(a: &Path, b: &Path) -> bool {
    a == b
        || match (a.metadata(), b.metadata()) {
            (Ok(x), Ok(y)) => identity(&x) == identity(&y),
            _ => canonical(a) == canonical(b),
        }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn failed_transaction_does_not_publish_partial_data() {
        let dir = tempfile::tempdir().unwrap();
        let file = dir.path().join("a");
        replace(&file, b"original").unwrap();
        let result = atomic(&file, |writer| {
            writer.write_all(b"bad")?;
            Err(io::Error::other("full"))
        });
        assert!(result.is_err());
        assert_eq!(read(&file, 8).unwrap(), b"original");
        assert!(read(&file, 7).is_err());
        assert_eq!(fs::read_dir(dir.path()).unwrap().count(), 1);
        std::thread::scope(|scope| {
            for value in 0..8u8 {
                let path = &file;
                scope.spawn(move || replace(path, &[value; 4096]).unwrap());
            }
        });
        let data = fs::read(&file).unwrap();
        assert_eq!(data, vec![data[0]; 4096]);
    }
}
