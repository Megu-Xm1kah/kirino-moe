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
use std::io::{Error, ErrorKind, Read};
use std::path::{Path, PathBuf};

use walkdir::WalkDir;

use crate::fs_scan::{is_ignored_dir, MAX_ENTRIES, MAX_WALK_DEPTH};

/// Magic and version of the compressed checkpoint format: "KMC" + version 1.
pub const CHECKPOINT_MAGIC: u32 = 0x4B4D_4301;

/// Absolute ceiling for one decompressed checkpoint, whatever cap the caller passes.
pub const MAX_DECOMPRESSED: usize = 64 * 1024 * 1024;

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
/// relative path, hashed as `path length, path, size, content hash`. Bounded by `max_entries`; an unreadable entry,
/// a walk error or more files than the cap is an error, never a hash of a partial tree.
pub fn hash_directory(root: &Path, max_entries: usize) -> std::io::Result<[u8; 32]> {
    let cap = max_entries.min(MAX_ENTRIES);
    // The real relative path (to open the file) next to the display string (stable manifest digest) and size.
    let mut files: Vec<(PathBuf, String, u64)> = Vec::new();
    let walker = WalkDir::new(root)
        .follow_links(false)
        .follow_root_links(false)
        .max_depth(MAX_WALK_DEPTH)
        .into_iter()
        .filter_entry(|entry| {
            entry.depth() == 0 || !entry.file_type().is_dir() || !is_ignored_dir(&entry.file_name().to_string_lossy())
        });
    for item in walker {
        let item = item.map_err(|error| Error::new(ErrorKind::Other, format!("walk failed: {error}")))?;
        // a directory at the depth cap may have children the walk could not see
        if item.depth() >= MAX_WALK_DEPTH && item.file_type().is_dir() {
            return Err(Error::new(ErrorKind::Other, "directory depth cap reached"));
        }
        let metadata = item
            .metadata()
            .map_err(|error| Error::new(ErrorKind::Other, format!("metadata failed: {error}")))?;
        if !metadata.is_file() {
            continue;
        }
        if files.len() >= cap {
            return Err(Error::new(ErrorKind::Other, "directory entry cap reached"));
        }
        let path = item
            .path()
            .strip_prefix(root)
            .unwrap_or(item.path())
            .to_path_buf();
        let relative = path
            .components()
            .map(|part| part.as_os_str().to_string_lossy())
            .collect::<Vec<_>>()
            .join("/");
        files.push((path, relative, metadata.len()));
    }
    files.sort_by(|a, b| a.1.cmp(&b.1).then_with(|| a.0.cmp(&b.0)));

    let mut hasher = blake3::Hasher::new();
    for (path, relative, size) in &files {
        let content = hash_file(&root.join(path))?;
        hasher.update(&(relative.len() as u32).to_le_bytes());
        hasher.update(relative.as_bytes());
        hasher.update(&size.to_le_bytes());
        hasher.update(&content);
    }
    Ok(*hasher.finalize().as_bytes())
}

/// Compresses `data`: `magic, original length, LZ4 block`. None when the input is above the
/// [`MAX_DECOMPRESSED`] ceiling (it could never be decompressed) or does not fit the header.
pub fn compress(data: &[u8]) -> Option<Vec<u8>> {
    if data.len() > MAX_DECOMPRESSED {
        return None;
    }
    let length = u32::try_from(data.len()).ok()?;
    // the canonical empty block is the header alone: the LZ4 payload of no bytes is empty
    let compressed = if data.is_empty() { Vec::new() } else { lz4_flex::block::compress(data) };
    let mut out = Vec::with_capacity(HEADER_LEN + compressed.len());
    out.extend_from_slice(&CHECKPOINT_MAGIC.to_le_bytes());
    out.extend_from_slice(&length.to_le_bytes());
    out.extend_from_slice(&compressed);
    Some(out)
}

/// Decompresses a block written by [`compress`]. None on a bad magic, an empty payload, a truncated block, a
/// corrupt payload, or a declared size above `max_size` (itself capped at [`MAX_DECOMPRESSED`]): the allocation
/// never exceeds the checked size, so a forged length header cannot exhaust memory.
pub fn decompress(data: &[u8], max_size: usize) -> Option<Vec<u8>> {
    if data.len() < HEADER_LEN {
        return None;
    }
    let magic = u32::from_le_bytes(data[0..4].try_into().ok()?);
    if magic != CHECKPOINT_MAGIC {
        return None;
    }
    let declared = u32::from_le_bytes(data[4..8].try_into().ok()?) as usize;
    let payload = &data[HEADER_LEN..];
    let cap = max_size.min(MAX_DECOMPRESSED);
    if declared > cap {
        return None;
    }
    if declared == 0 {
        // accept header-only empty blocks and legacy LZ4 empty blocks ([0x00]); reject anything else
        return if payload.is_empty() || payload == [0x00] {
            Some(Vec::new())
        } else {
            None
        };
    }
    // a non-zero declared size with nothing to decompress: reject before allocating
    if payload.is_empty() {
        return None;
    }
    let mut out = Vec::new();
    out.try_reserve_exact(declared).ok()?;
    out.resize(declared, 0);
    let written = lz4_flex::block::decompress_into(payload, &mut out).ok()?;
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
        // a cap that cannot hold every file is an error, not a partial manifest
        assert!(hash_directory(&dir, 0).is_err());
        assert!(hash_directory(&dir, 1).is_ok());
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn incomplete_directory_traversal_is_an_error() {
        let dir = temp_dir("incomplete");
        fs::write(dir.join("a"), b"a").unwrap();
        fs::write(dir.join("b"), b"b").unwrap();
        assert!(hash_directory(&dir, 1).is_err());
        assert!(hash_directory(&dir, 2).is_ok());
        // a missing root makes the walk incomplete
        assert!(hash_directory(&dir.join("missing"), 10).is_err());
        // so does a tree cut by the depth cap
        let mut deep = dir.clone();
        for i in 0..MAX_WALK_DEPTH {
            deep = deep.join(format!("d{i}"));
        }
        fs::create_dir_all(&deep).unwrap();
        assert!(hash_directory(&dir, 1000).is_err());
        fs::remove_dir_all(dir).unwrap();
    }

    #[cfg(unix)]
    #[test]
    fn directory_manifest_hashes_non_utf8_names() {
        use std::ffi::OsString;
        use std::os::unix::ffi::OsStringExt;
        let dir = temp_dir("nonutf8");
        let name = OsString::from_vec(b"bad-\xFF-name.txt".to_vec());
        fs::write(dir.join(&name), b"content").unwrap();
        // the lossy display path is not the real path: hashing succeeds only when the PathBuf is kept
        let first = hash_directory(&dir, 100).unwrap();
        assert_eq!(first, hash_directory(&dir, 100).unwrap());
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

    #[test]
    fn empty_payload_is_rejected_before_allocating() {
        let mut header = Vec::new();
        header.extend_from_slice(&CHECKPOINT_MAGIC.to_le_bytes());
        header.extend_from_slice(&(1024u32).to_le_bytes());
        assert!(decompress(&header, MAX_DECOMPRESSED).is_none());
    }

    #[test]
    fn compression_rejects_inputs_above_the_decompression_ceiling() {
        assert!(compress(&vec![0u8; MAX_DECOMPRESSED + 1]).is_none());
        assert!(compress(b"small").is_some());
    }

    #[test]
    fn zero_length_declaration_rejects_a_nonempty_payload() {
        // the exact bytes from the review: a zero length prefix and a bogus LZ4 byte
        assert!(decompress(&[0, 0, 0, 0, 0xFF], MAX_DECOMPRESSED).is_none());
        // in this format: magic, a zero declared length, one bogus payload byte
        let mut forged = Vec::new();
        forged.extend_from_slice(&CHECKPOINT_MAGIC.to_le_bytes());
        forged.extend_from_slice(&0u32.to_le_bytes());
        forged.push(0xFF);
        assert!(decompress(&forged, MAX_DECOMPRESSED).is_none());
        // the canonical empty block is the header alone and still round-trips
        let empty = compress(&[]).unwrap();
        assert_eq!(empty.len(), HEADER_LEN);
        assert_eq!(decompress(&empty, MAX_DECOMPRESSED), Some(Vec::new()));
        // backward compatibility: legacy LZ4 empty block ([0x00]) is accepted, longer payloads are rejected
        let mut legacy = Vec::new();
        legacy.extend_from_slice(&CHECKPOINT_MAGIC.to_le_bytes());
        legacy.extend_from_slice(&0u32.to_le_bytes());
        legacy.push(0x00);
        assert_eq!(decompress(&legacy, MAX_DECOMPRESSED), Some(Vec::new()));
        legacy.push(0x00);
        assert!(decompress(&legacy, MAX_DECOMPRESSED).is_none());
    }

    #[test]
    fn absolute_cap_is_sixty_four_mebibytes() {
        assert_eq!(MAX_DECOMPRESSED, 64 * 1024 * 1024);
    }
}
