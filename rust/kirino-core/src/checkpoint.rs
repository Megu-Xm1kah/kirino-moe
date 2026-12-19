//! Checkpoint hashing and compression (Phase 9): `blake3` digests and size-prepended LZ4 blocks.
//!
//! - Hashing: bytes, one file (streamed) or a whole directory as a deterministic manifest (sorted relative
//!   paths, each file's size and content hash), so the same tree always hashes the same.
//! - Compression: a small header (`magic`, original length) followed by an LZ4 block. Decompression checks the
//!   declared length against the caller's cap *before* allocating, so a corrupt or malicious header cannot make
//!   the JVM/VM allocate gigabytes (zip-bomb OOM).
//!
//! Pure Rust: `blake3` in its `pure` mode (no C compiler) and `lz4_flex` (no C library).

use std::fs;
use std::io::Read;
use std::path::Path;

use walkdir::WalkDir;

use crate::fs_scan::{is_ignored_dir, MAX_ENTRIES};

/// Magic and version of the compressed checkpoint format: "KMC" + version 1.
pub const CHECKPOINT_MAGIC: u32 = 0x4B4D_4301;

/// Absolute ceiling for one decompressed checkpoint, whatever cap the caller passes.
pub const MAX_DECOMPRESSED: usize = 256 * 1024 * 1024;

/// Header: magic + original length.
pub const HEADER_LEN: usize = 8;

/// BLAKE3 digest of `bytes` as 32 raw bytes.
pub fn hash_bytes(bytes: &[u8]) -> [u8; 32] {
    *blake3::hash(bytes).as_bytes()
}

/// BLAKE3 digest of a file, streamed in chunks so a huge file is never fully in memory.
pub fn hash_file(path: &Path) -> std::io::Result<[u8; 32]> {
    let mut file = fs::File::open(path)?;
    let mut hasher = blake3::Hasher::new();
    let mut buffer = vec![0u8; 64 * 1024];
    loop {
        match file.read(&mut buffer) {
            Ok(0) => break,
            Ok(count) => {
                hasher.update(&buffer[..count]);
            }
            Err(error) if error.kind() == std::io::ErrorKind::Interrupted => continue,
            Err(error) => return Err(error),
        }
    }
    Ok(*hasher.finalize().as_bytes())
}

/// BLAKE3 digest of a directory manifest: every regular file below `root` (ignored folders skipped), sorted by
/// relative path, hashed as `path length, path, size, content hash`. Bounded by `max_entries`.
pub fn hash_directory(root: &Path, max_entries: usize) -> std::io::Result<[u8; 32]> {
    let cap = max_entries.min(MAX_ENTRIES);
    let mut files: Vec<(String, u64)> = Vec::new();
    let walker = WalkDir::new(root).follow_links(false).into_iter().filter_entry(|entry| {
        entry.depth() == 0 || !entry.file_type().is_dir() || !is_ignored_dir(&entry.file_name().to_string_lossy())
    });
    for item in walker {
        if files.len() >= cap {
            break;
        }
        let item = match item {
            Ok(item) => item,
            Err(_) => continue,
        };
        let metadata = match item.metadata() {
            Ok(metadata) => metadata,
            Err(_) => continue,
        };
        if !metadata.is_file() {
            continue;
        }
        let relative = item
            .path()
            .strip_prefix(root)
            .unwrap_or(item.path())
            .components()
            .map(|part| part.as_os_str().to_string_lossy())
            .collect::<Vec<_>>()
            .join("/");
        files.push((relative, metadata.len()));
    }
    files.sort_by(|a, b| a.0.cmp(&b.0));

    let mut hasher = blake3::Hasher::new();
    for (relative, size) in &files {
        let path = root.join(relative);
        let content = hash_file(&path)?;
        hasher.update(&(relative.len() as u32).to_le_bytes());
        hasher.update(relative.as_bytes());
        hasher.update(&size.to_le_bytes());
        hasher.update(&content);
    }
    Ok(*hasher.finalize().as_bytes())
}

/// Compresses `data`: `magic, original length, LZ4 block`. None when the input does not fit the header.
pub fn compress(data: &[u8]) -> Option<Vec<u8>> {
    let length = u32::try_from(data.len()).ok()?;
    let compressed = lz4_flex::block::compress(data);
    let mut out = Vec::with_capacity(HEADER_LEN + compressed.len());
    out.extend_from_slice(&CHECKPOINT_MAGIC.to_le_bytes());
    out.extend_from_slice(&length.to_le_bytes());
    out.extend_from_slice(&compressed);
    Some(out)
}

/// Decompresses a block written by [`compress`]. None on a bad magic, a truncated block, a corrupt payload, or
/// a declared size above `max_size` (itself capped at [`MAX_DECOMPRESSED`]): the allocation never exceeds the
/// checked size, so a forged length header cannot exhaust memory.
pub fn decompress(data: &[u8], max_size: usize) -> Option<Vec<u8>> {
    if data.len() < HEADER_LEN {
        return None;
    }
    let magic = u32::from_le_bytes(data[0..4].try_into().ok()?);
    if magic != CHECKPOINT_MAGIC {
        return None;
    }
    let declared = u32::from_le_bytes(data[4..8].try_into().ok()?) as usize;
    let cap = max_size.min(MAX_DECOMPRESSED);
    if declared > cap {
        return None;
    }
    if declared == 0 {
        return Some(Vec::new());
    }
    let mut out = vec![0u8; declared];
    let written = lz4_flex::block::decompress_into(&data[HEADER_LEN..], &mut out).ok()?;
    if written != declared {
        return None;
    }
    Some(out)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicU32, Ordering};

    static NEXT: AtomicU32 = AtomicU32::new(0);

    fn temp_dir(tag: &str) -> std::path::PathBuf {
        let base = std::env::var_os("TMPDIR")
            .map(std::path::PathBuf::from)
            .unwrap_or_else(std::env::temp_dir);
        let path = base.join(format!("kirino-cp-{tag}-{}-{}", std::process::id(), NEXT.fetch_add(1, Ordering::Relaxed)));
        fs::create_dir_all(&path).unwrap();
        path
    }

    fn hex(bytes: &[u8; 32]) -> String {
        bytes.iter().map(|b| format!("{b:02x}")).collect()
    }

    #[test]
    fn blake3_known_vectors() {
        assert_eq!(hex(&hash_bytes(b"")), "af1349b9f5f9a1a6a0404dea36dcc9499bcb25c9adc112b7cc9a93cae41f3262");
        assert_eq!(hex(&hash_bytes(b"abc")), "6437b3ac38465133ffb63b75273a8db548c558465d79db03fd359c6cd5bd9d85");
    }

    #[test]
    fn file_hash_matches_byte_hash() {
        let dir = temp_dir("file");
        let path = dir.join("a.bin");
        fs::write(&path, b"checkpoint contents").unwrap();
        assert_eq!(hash_file(&path).unwrap(), hash_bytes(b"checkpoint contents"));
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn directory_manifest_is_deterministic_and_content_sensitive() {
        let dir = temp_dir("dir");
        fs::create_dir_all(dir.join("src")).unwrap();
        fs::write(dir.join("src/a.rs"), b"a").unwrap();
        fs::write(dir.join("b.txt"), b"b").unwrap();
        let first = hash_directory(&dir, 1000).unwrap();
        assert_eq!(first, hash_directory(&dir, 1000).unwrap());
        fs::write(dir.join("b.txt"), b"changed").unwrap();
        assert_ne!(first, hash_directory(&dir, 1000).unwrap());
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn directory_manifest_skips_ignored_and_bounds_entries() {
        let dir = temp_dir("skip");
        fs::create_dir_all(dir.join("node_modules/x")).unwrap();
        fs::create_dir_all(dir.join(".git")).unwrap();
        fs::write(dir.join("node_modules/x/i.js"), b"x").unwrap();
        fs::write(dir.join(".git/HEAD"), b"ref").unwrap();
        fs::write(dir.join("a.txt"), b"a").unwrap();
        let with_ignored = hash_directory(&dir, 1000).unwrap();
        fs::remove_dir_all(dir.join("node_modules")).unwrap();
        fs::remove_dir_all(dir.join(".git")).unwrap();
        assert_eq!(with_ignored, hash_directory(&dir, 1000).unwrap());
        // cap of zero files still yields a stable (empty) manifest
        assert_eq!(hash_directory(&dir, 0).unwrap(), hash_bytes(b""));
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn lz4_round_trip() {
        for data in [Vec::new(), b"hello hello hello".to_vec(), vec![7u8; 1024 * 1024]] {
            let packed = compress(&data).unwrap();
            assert_eq!(decompress(&packed, MAX_DECOMPRESSED).unwrap(), data);
        }
    }

    #[test]
    fn corrupt_header_is_rejected() {
        let packed = compress(b"payload").unwrap();
        assert!(decompress(&packed[..4], MAX_DECOMPRESSED).is_none());
        let mut bad_magic = packed.clone();
        bad_magic[0] ^= 0xFF;
        assert!(decompress(&bad_magic, MAX_DECOMPRESSED).is_none());
        let mut bad_length = packed;
        bad_length[4..8].copy_from_slice(&u32::MAX.to_le_bytes());
        assert!(decompress(&bad_length, MAX_DECOMPRESSED).is_none());
    }

    #[test]
    fn declared_size_over_the_cap_is_rejected_before_allocating() {
        let packed = compress(&vec![0u8; 64 * 1024]).unwrap();
        assert!(decompress(&packed, 1024).is_none());
        // the caller's cap can never exceed the absolute cap
        assert!(decompress(&packed, usize::MAX).is_some());
    }

    #[test]
    fn lying_length_header_cannot_overrun_the_buffer() {
        // 10 KB of zeros compress to a tiny block; claim only 16 bytes back
        let packed = compress(&vec![0u8; 10 * 1024]).unwrap();
        let mut lying = packed.clone();
        lying[4..8].copy_from_slice(&16u32.to_le_bytes());
        assert!(decompress(&lying, MAX_DECOMPRESSED).is_none());
    }

    #[test]
    fn truncated_payload_is_rejected() {
        let packed = compress(&vec![1u8; 4096]).unwrap();
        assert!(decompress(&packed[..HEADER_LEN + 2], MAX_DECOMPRESSED).is_none());
    }
}
