//! Model-based histories and exhaustive porting checks. Each module keeps its
//! original command-line suite name so old CI seeds can still be selected.
use proptest::prelude::*;
mod artwork;
mod launcher;
mod library;
mod sessions;

fn cases() -> ProptestConfig {
    let mut config = ProptestConfig::default();
    if let Ok(raw) = std::env::var("KIRAKIRA_TEST_CASES") {
        config.cases = raw.parse().expect("invalid CASES value");
    }
    config
}

// A single case writes several cartridges and archives. Keep the disk budget
// proportional to the selected case count, as in the original suites.
fn disk_cases() -> ProptestConfig {
    let config = cases();
    ProptestConfig {
        cases: (config.cases / 10).clamp(1, 200),
        ..config
    }
}

fn archive(dir: &std::path::Path, ext: &str, data: &[u8], count: usize) -> std::path::PathBuf {
    let path = dir.join("Game.zip");
    let readme = ("readme.txt".to_owned(), Some(b"test fixture".as_slice()));
    let games = (0..count).map(|i| (format!("Folder/Game {i}.{ext}"), Some(data)));
    write_archive(
        &path,
        zip::CompressionMethod::Stored,
        std::iter::once(readme).chain(games),
    );
    path
}

fn write_archive<'a>(
    path: &std::path::Path,
    compression: zip::CompressionMethod,
    members: impl IntoIterator<Item = (String, Option<&'a [u8]>)>,
) {
    use std::io::Write;
    let mut zip = zip::ZipWriter::new(std::fs::File::create(path).unwrap());
    let options = zip::write::SimpleFileOptions::default().compression_method(compression);
    for (name, data) in members {
        if let Some(bytes) = data {
            zip.start_file(name, options).unwrap();
            zip.write_all(bytes).unwrap();
        } else {
            zip.add_directory(name, options).unwrap();
        }
    }
    zip.finish().unwrap();
}

fn wrapped_ds(bytes: &[u8]) -> Vec<u8> {
    let mut out = vec![0u8; 512];
    out[..4].copy_from_slice(&0xea00002eu32.to_le_bytes());
    out[0xb0..0xb4].copy_from_slice(&0x00964644u32.to_le_bytes());
    out.extend(bytes);
    out
}
