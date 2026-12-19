//! In-process `.git` reading for `GitApiClient.kt` (Phase 8), with no `git` process and no C library.
//!
//! - [`find_git_dir`]: walks up from a path to the repository, following a `.git` *file* (`gitdir: ...`) for
//!   worktrees and linked checkouts, and accepts a bare repository.
//! - [`read_head`]: `HEAD`, either `ref: refs/heads/<branch>` (resolved through loose refs, then
//!   `packed-refs`) or a detached object id.
//! - [`read_index`]: parses `.git/index` versions 2 and 3 (paths, mode, size, mtime, stage) with strict
//!   bounds checks and an entry cap.
//!
//! Object ids are kept as lowercase hex strings; the index stores the raw 20-byte ids.

use std::fs;
use std::io::Read;
use std::path::{Component, Path, PathBuf};

/// Magic and version of the `HEAD` wire format: "KMG" + version 1.
pub const HEAD_MAGIC: u32 = 0x4B4D_4701;

/// Magic and version of the index wire format: "KMI" + version 1.
pub const INDEX_MAGIC: u32 = 0x4B4D_4901;

/// Hard cap for one parsed index.
pub const MAX_INDEX_ENTRIES: usize = 100_000;

/// Hard cap for the raw `.git/index` file, enforced while reading so an oversized file is never fully in memory.
pub const MAX_INDEX_BYTES: usize = 128 * 1024 * 1024;

/// Hard cap for one loose ref or other small git metadata file (HEAD, a `.git` file, `commondir`).
pub const MAX_REF_BYTES: usize = 64 * 1024;

/// Hard cap for `packed-refs`.
pub const MAX_PACKED_REFS_BYTES: usize = 64 * 1024 * 1024;

/// How deep a symbolic ref (`ref: ...` pointing at another ref) may nest.
const MAX_REF_DEPTH: usize = 8;

/// Fixed part of an index v2 entry, before the path.
const INDEX_ENTRY_FIXED: usize = 62;

/// One resolved `HEAD`.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Head {
    /// Full ref name (`refs/heads/main`) when HEAD is symbolic.
    pub reference: Option<String>,
    /// Resolved object id (hex), when a ref or HEAD itself holds one.
    pub oid: Option<String>,
    pub detached: bool,
}

impl Head {
    /// Short branch name (`main`) for a symbolic HEAD.
    pub fn branch(&self) -> Option<&str> {
        self.reference.as_deref().map(|reference| reference.strip_prefix("refs/heads/").unwrap_or(reference))
    }
}

/// One `.git/index` entry.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct IndexEntry {
    pub path: String,
    /// Raw 20-byte object id.
    pub oid: [u8; 20],
    pub mode: u32,
    pub size: u32,
    pub mtime_seconds: u32,
    pub mtime_nanos: u32,
    /// 0 normal, 1..=3 merge stages.
    pub stage: u8,
}

/// Finds the working-tree root for `start`: the nearest ancestor holding a `.git` entry (directory or file), or
/// the bare repository itself. Unlike [`find_git_dir`] this returns the checkout the user sees, not the git dir.
pub fn find_repo_root(start: &Path) -> Option<PathBuf> {
    let mut current = if start.is_file() { start.parent()?.to_path_buf() } else { start.to_path_buf() };
    for _ in 0..64 {
        if current.join(".git").exists() || is_bare_git_dir(&current) {
            return Some(current);
        }
        current = current.parent()?.to_path_buf();
    }
    None
}

/// Finds the git directory for `start` (a file or directory): the nearest ancestor with `.git`, or a bare
/// repository (a directory holding `HEAD`, `objects` and `refs`). A `.git` file's `gitdir:` target is followed.
pub fn find_git_dir(start: &Path) -> Option<PathBuf> {
    let mut current = if start.is_file() { start.parent()?.to_path_buf() } else { start.to_path_buf() };
    for _ in 0..64 {
        let dot_git = current.join(".git");
        if dot_git.is_dir() {
            return Some(dot_git);
        }
        if dot_git.is_file() {
            return read_gitdir_file(&dot_git, &current);
        }
        if is_bare_git_dir(&current) {
            return Some(current);
        }
        current = current.parent()?.to_path_buf();
    }
    None
}

fn is_bare_git_dir(path: &Path) -> bool {
    path.join("HEAD").is_file() && path.join("objects").is_dir() && path.join("refs").is_dir()
}

/// Reads a worktree `.git` file (`gitdir: ../somewhere`) into the real git dir.
fn read_gitdir_file(file: &Path, base: &Path) -> Option<PathBuf> {
    let text = read_to_string_limited(file, MAX_REF_BYTES)?;
    let target = text.trim().strip_prefix("gitdir:")?.trim();
    if target.is_empty() {
        return None;
    }
    let path = Path::new(target);
    Some(if path.is_absolute() { path.to_path_buf() } else { base.join(path) })
}

/// The common git dir: for a linked worktree, `commondir` points at the main repository where refs live.
fn common_dir(git_dir: &Path) -> PathBuf {
    match read_to_string_limited(&git_dir.join("commondir"), MAX_REF_BYTES) {
        Some(text) if !text.trim().is_empty() => {
            let path = Path::new(text.trim());
            if path.is_absolute() {
                path.to_path_buf()
            } else {
                git_dir.join(path)
            }
        }
        _ => git_dir.to_path_buf(),
    }
}

/// True for a ref name safe to join under the git dir: relative, no `.`/`..` components, no backslashes.
fn is_safe_ref(reference: &str) -> bool {
    if reference.is_empty() || reference.contains('\\') || reference.starts_with('/') {
        return false;
    }
    Path::new(reference).components().all(|component| matches!(component, Component::Normal(_)))
}

fn is_hex_oid(text: &str) -> bool {
    matches!(text.len(), 40 | 64) && text.bytes().all(|byte| byte.is_ascii_hexdigit())
}

/// Reads at most `limit` bytes of `path`, or None when it is missing, unreadable, or larger than `limit`.
/// The read goes through `take(limit + 1)`, so an oversized file is rejected without being loaded whole.
fn read_limited(path: &Path, limit: usize) -> Option<Vec<u8>> {
    let file = fs::File::open(path).ok()?;
    let mut reader = file.take(limit as u64 + 1);
    let mut bytes = Vec::new();
    reader.read_to_end(&mut bytes).ok()?;
    if bytes.len() > limit {
        return None;
    }
    Some(bytes)
}

/// [`read_limited`] as UTF-8 text.
fn read_to_string_limited(path: &Path, limit: usize) -> Option<String> {
    String::from_utf8(read_limited(path, limit)?).ok()
}

/// Resolves a ref through loose files (git dir, then common dir), then `packed-refs`. Returns lowercase hex.
pub fn resolve_ref(git_dir: &Path, reference: &str) -> Option<String> {
    let common = common_dir(git_dir);
    resolve_ref_depth(git_dir, &common, reference, 0)
}

fn resolve_ref_depth(git_dir: &Path, common: &Path, reference: &str, depth: usize) -> Option<String> {
    if depth > MAX_REF_DEPTH || !is_safe_ref(reference) {
        return None;
    }
    for root in [git_dir, common] {
        let loose = root.join(reference);
        if !loose.is_file() {
            continue;
        }
        // an oversized or unreadable loose ref is rejected, not silently replaced by a stale packed one
        let text = read_to_string_limited(&loose, MAX_REF_BYTES)?;
        let text = text.trim();
        if let Some(target) = text.strip_prefix("ref:") {
            return resolve_ref_depth(git_dir, common, target.trim(), depth + 1);
        }
        if is_hex_oid(text) {
            return Some(text.to_ascii_lowercase());
        }
        return None;
    }
    read_packed_refs(common).into_iter().find(|(name, _)| name == reference).map(|(_, oid)| oid)
}

/// Every ref in `packed-refs` as `(name, oid)`, in file order. `#` comments and `^` peeled lines are skipped.
pub fn read_packed_refs(common: &Path) -> Vec<(String, String)> {
    read_packed_refs_limited(common, MAX_PACKED_REFS_BYTES)
}

fn read_packed_refs_limited(common: &Path, limit: usize) -> Vec<(String, String)> {
    let text = match read_to_string_limited(&common.join("packed-refs"), limit) {
        Some(text) => text,
        None => return Vec::new(),
    };
    let mut refs = Vec::new();
    for line in text.lines() {
        let line = line.trim_end();
        if line.is_empty() || line.starts_with('#') || line.starts_with('^') {
            continue;
        }
        if let Some((oid, name)) = line.split_once(' ') {
            let oid = oid.trim();
            if is_hex_oid(oid) {
                refs.push((name.trim().to_string(), oid.to_ascii_lowercase()));
            }
        }
    }
    refs
}

/// Reads and resolves `HEAD` in `git_dir`.
pub fn read_head(git_dir: &Path) -> Option<Head> {
    let text = read_to_string_limited(&git_dir.join("HEAD"), MAX_REF_BYTES)?;
    let text = text.trim();
    if let Some(reference) = text.strip_prefix("ref:") {
        let reference = reference.trim().to_string();
        let oid = resolve_ref(git_dir, &reference);
        Some(Head { reference: Some(reference), oid, detached: false })
    } else if is_hex_oid(text) {
        Some(Head { reference: None, oid: Some(text.to_ascii_lowercase()), detached: true })
    } else {
        None
    }
}

/// Parses a `.git/index` (version 2 or 3) held in memory. None for another version, a bad signature, a
/// truncated file, or a count above `max_entries`/the payload.
pub fn parse_index(bytes: &[u8], max_entries: usize) -> Option<Vec<IndexEntry>> {
    // signature + version + count, and a 20-byte trailing checksum
    if bytes.len() < 12 + 20 || &bytes[0..4] != b"DIRC" {
        return None;
    }
    let version = u32::from_be_bytes(bytes[4..8].try_into().ok()?);
    if version != 2 && version != 3 {
        return None;
    }
    let count = u32::from_be_bytes(bytes[8..12].try_into().ok()?) as usize;
    let cap = max_entries.min(MAX_INDEX_ENTRIES);
    // every entry takes at least 64 bytes, so a forged count cannot make us allocate gigabytes
    if count > cap || count > bytes.len() / 64 {
        return None;
    }
    let end = bytes.len() - 20; // the checksum is not verified (no SHA-1 dependency)
    let mut offset = 12usize;
    let mut entries = Vec::with_capacity(count);
    for _ in 0..count {
        let start = offset;
        if start + INDEX_ENTRY_FIXED > end {
            return None;
        }
        let read_u32 = |at: usize| u32::from_be_bytes([bytes[at], bytes[at + 1], bytes[at + 2], bytes[at + 3]]);
        let mtime_seconds = read_u32(start + 8);
        let mtime_nanos = read_u32(start + 12);
        let mode = read_u32(start + 24);
        let size = read_u32(start + 36);
        let mut oid = [0u8; 20];
        oid.copy_from_slice(&bytes[start + 40..start + 60]);
        let flags = u16::from_be_bytes([bytes[start + 60], bytes[start + 61]]);
        let mut path_start = start + INDEX_ENTRY_FIXED;
        if version >= 3 && flags & 0x4000 != 0 {
            // extended flags (skip-worktree, intent-to-add)
            if path_start + 2 > end {
                return None;
            }
            path_start += 2;
        }
        let name_length = (flags & 0x0FFF) as usize;
        let path_end = if name_length < 0x0FFF {
            let path_end = path_start.checked_add(name_length)?;
            // the name must be NUL-terminated before the trailing checksum
            if path_end >= end || bytes.get(path_end) != Some(&0) {
                return None;
            }
            path_end
        } else {
            // 0xFFF: the name is longer than the flag can hold, so it ends at the next NUL
            let mut at = path_start;
            loop {
                match bytes.get(at) {
                    Some(0) => break at,
                    Some(_) if at < end => at += 1,
                    _ => return None,
                }
            }
        };
        let path = String::from_utf8_lossy(&bytes[path_start..path_end]).into_owned();
        entries.push(IndexEntry {
            path,
            oid,
            mode,
            size,
            mtime_seconds,
            mtime_nanos,
            stage: ((flags >> 12) & 0x3) as u8,
        });
        // the entry, name and NUL are padded to a multiple of eight bytes
        let consumed = (path_end - start) + 1;
        offset = start + ((consumed + 7) & !7);
        if offset > end {
            return None;
        }
    }
    Some(entries)
}

/// Reads and parses `<git_dir>/index`.
pub fn read_index(git_dir: &Path, max_entries: usize) -> Option<Vec<IndexEntry>> {
    read_index_limited(git_dir, max_entries, MAX_INDEX_BYTES)
}

fn read_index_limited(git_dir: &Path, max_entries: usize, byte_limit: usize) -> Option<Vec<IndexEntry>> {
    let bytes = read_limited(&git_dir.join("index"), byte_limit)?;
    parse_index(&bytes, max_entries)
}

/// Encodes `HEAD` for the Kotlin bridge: `magic, flags, oid, reference`.
pub fn encode_head(head: &Head) -> Vec<u8> {
    let oid = head.oid.as_deref().unwrap_or("");
    let reference = head.reference.as_deref().unwrap_or("");
    let mut out = Vec::with_capacity(4 + 1 + 4 + oid.len() + 4 + reference.len());
    out.extend_from_slice(&HEAD_MAGIC.to_le_bytes());
    out.push(u8::from(head.detached));
    out.extend_from_slice(&(oid.len() as u32).to_le_bytes());
    out.extend_from_slice(oid.as_bytes());
    out.extend_from_slice(&(reference.len() as u32).to_le_bytes());
    out.extend_from_slice(reference.as_bytes());
    out
}

/// Encodes index entries for the Kotlin bridge.
pub fn encode_index(entries: &[IndexEntry]) -> Vec<u8> {
    let mut out = Vec::with_capacity(8 + entries.len() * 48);
    out.extend_from_slice(&INDEX_MAGIC.to_le_bytes());
    out.extend_from_slice(&(entries.len() as u32).to_le_bytes());
    for entry in entries {
        out.extend_from_slice(&(entry.path.len() as u32).to_le_bytes());
        out.extend_from_slice(entry.path.as_bytes());
        out.extend_from_slice(&entry.oid);
        out.extend_from_slice(&entry.mode.to_le_bytes());
        out.extend_from_slice(&entry.size.to_le_bytes());
        out.extend_from_slice(&entry.mtime_seconds.to_le_bytes());
        out.extend_from_slice(&entry.mtime_nanos.to_le_bytes());
        out.push(entry.stage);
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicU32, Ordering};

    static NEXT: AtomicU32 = AtomicU32::new(0);

    fn temp_dir(tag: &str) -> PathBuf {
        let base = std::env::var_os("TMPDIR").map(PathBuf::from).unwrap_or_else(std::env::temp_dir);
        let path = base.join(format!("kirino-git-{tag}-{}-{}", std::process::id(), NEXT.fetch_add(1, Ordering::Relaxed)));
        fs::create_dir_all(&path).unwrap();
        path
    }

    const OID_A: &str = "0123456789abcdef0123456789abcdef01234567";
    const OID_B: &str = "89abcdef0123456789abcdef0123456789abcdef";

    fn repo(tag: &str) -> (PathBuf, PathBuf) {
        let root = temp_dir(tag);
        let git = root.join(".git");
        fs::create_dir_all(git.join("refs/heads")).unwrap();
        fs::create_dir_all(git.join("objects")).unwrap();
        (root, git)
    }

    fn entry_bytes(path: &str, stage: u8, size: u32, mtime: u32) -> Vec<u8> {
        entry_bytes_ext(path, stage, size, mtime, false)
    }

    fn entry_bytes_ext(path: &str, stage: u8, size: u32, mtime: u32, extended: bool) -> Vec<u8> {
        let mut out = Vec::new();
        out.extend_from_slice(&mtime.to_be_bytes()); // ctime
        out.extend_from_slice(&0u32.to_be_bytes());
        out.extend_from_slice(&mtime.to_be_bytes()); // mtime
        out.extend_from_slice(&500u32.to_be_bytes()); // mtime nanos
        out.extend_from_slice(&1u32.to_be_bytes()); // dev
        out.extend_from_slice(&2u32.to_be_bytes()); // ino
        out.extend_from_slice(&0o100644u32.to_be_bytes()); // mode
        out.extend_from_slice(&0u32.to_be_bytes()); // uid
        out.extend_from_slice(&0u32.to_be_bytes()); // gid
        out.extend_from_slice(&size.to_be_bytes());
        out.extend_from_slice(&[7u8; 20]); // oid
        let flags = (path.len().min(0xFFF) as u16) | ((stage as u16) << 12) | if extended { 0x4000 } else { 0 };
        out.extend_from_slice(&flags.to_be_bytes());
        if extended {
            out.extend_from_slice(&0x0001u16.to_be_bytes());
        }
        out.extend_from_slice(path.as_bytes());
        out.push(0);
        while out.len() % 8 != 0 {
            out.push(0);
        }
        out
    }

    fn index_bytes(version: u32, entries: &[Vec<u8>]) -> Vec<u8> {
        let mut out = Vec::new();
        out.extend_from_slice(b"DIRC");
        out.extend_from_slice(&version.to_be_bytes());
        out.extend_from_slice(&(entries.len() as u32).to_be_bytes());
        for entry in entries {
            out.extend_from_slice(entry);
        }
        out.extend_from_slice(&[0u8; 20]); // checksum (not verified)
        out
    }

    #[test]
    fn finds_the_repo_and_follows_a_gitdir_file() {
        let (root, git) = repo("find");
        assert_eq!(find_git_dir(&root).unwrap(), git);
        assert_eq!(find_git_dir(&root.join("sub/dir")).unwrap(), git);
        assert_eq!(find_repo_root(&root.join("sub/dir")).unwrap(), root);
        // worktree: .git is a file pointing elsewhere
        let worktree = temp_dir("worktree");
        let target = temp_dir("worktree-git");
        fs::write(worktree.join(".git"), format!("gitdir: {}\n", target.display())).unwrap();
        assert_eq!(find_git_dir(&worktree).unwrap(), target);
        assert_eq!(find_repo_root(&worktree).unwrap(), worktree);
        fs::remove_dir_all(root).unwrap();
        fs::remove_dir_all(worktree).unwrap();
        fs::remove_dir_all(target).unwrap();
    }

    #[test]
    fn finds_a_bare_repo() {
        let bare = temp_dir("bare");
        fs::create_dir_all(bare.join("objects")).unwrap();
        fs::create_dir_all(bare.join("refs")).unwrap();
        fs::write(bare.join("HEAD"), "ref: refs/heads/main\n").unwrap();
        assert_eq!(find_git_dir(&bare).unwrap(), bare);
        fs::remove_dir_all(bare).unwrap();
    }

    #[test]
    fn reads_a_symbolic_head_through_a_loose_ref() {
        let (root, git) = repo("head");
        fs::write(git.join("HEAD"), "ref: refs/heads/main\n").unwrap();
        fs::write(git.join("refs/heads/main"), format!("{OID_A}\n")).unwrap();
        let head = read_head(&git).unwrap();
        assert_eq!(head.reference.as_deref(), Some("refs/heads/main"));
        assert_eq!(head.branch(), Some("main"));
        assert_eq!(head.oid.as_deref(), Some(OID_A));
        assert!(!head.detached);
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn reads_a_detached_head() {
        let (root, git) = repo("detached");
        fs::write(git.join("HEAD"), format!("{OID_B}\n")).unwrap();
        let head = read_head(&git).unwrap();
        assert!(head.detached);
        assert_eq!(head.reference, None);
        assert_eq!(head.oid.as_deref(), Some(OID_B));
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn resolves_packed_refs_and_skips_peeled_lines() {
        let (root, git) = repo("packed");
        fs::write(git.join("HEAD"), "ref: refs/heads/dev\n").unwrap();
        fs::write(
            git.join("packed-refs"),
            format!("# pack-refs with: peeled fully-peeled sorted\n{OID_A} refs/heads/dev\n^{OID_B}\n{OID_B} refs/tags/v1\n"),
        )
        .unwrap();
        let head = read_head(&git).unwrap();
        assert_eq!(head.oid.as_deref(), Some(OID_A));
        assert_eq!(resolve_ref(&git, "refs/tags/v1").as_deref(), Some(OID_B));
        assert_eq!(resolve_ref(&git, "refs/heads/missing"), None);
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn follows_symbolic_refs_but_rejects_unsafe_names() {
        let (root, git) = repo("symref");
        fs::write(git.join("refs/heads/alias"), "ref: refs/heads/main\n").unwrap();
        fs::write(git.join("refs/heads/main"), OID_A).unwrap();
        assert_eq!(resolve_ref(&git, "refs/heads/alias").as_deref(), Some(OID_A));
        assert_eq!(resolve_ref(&git, "../../etc/passwd"), None);
        assert_eq!(resolve_ref(&git, "/etc/passwd"), None);
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn parses_index_v2_entries() {
        let bytes = index_bytes(2, &[entry_bytes("a.txt", 0, 10, 1000), entry_bytes("dir/b.rs", 0, 20, 2000)]);
        let entries = parse_index(&bytes, 100).unwrap();
        assert_eq!(entries.len(), 2);
        assert_eq!(entries[0].path, "a.txt");
        assert_eq!(entries[0].mtime_seconds, 1000);
        assert_eq!(entries[0].mtime_nanos, 500);
        assert_eq!(entries[0].size, 10);
        assert_eq!(entries[0].mode, 0o100644);
        assert_eq!(entries[0].oid, [7u8; 20]);
        assert_eq!(entries[1].path, "dir/b.rs");
        assert_eq!(entries[1].size, 20);
    }

    #[test]
    fn parses_index_v3_extended_flags_and_stage() {
        let bytes = index_bytes(3, &[entry_bytes_ext("conflict.txt", 2, 5, 42, true)]);
        let entries = parse_index(&bytes, 100).unwrap();
        assert_eq!(entries.len(), 1);
        assert_eq!(entries[0].path, "conflict.txt");
        assert_eq!(entries[0].stage, 2);
        assert_eq!(entries[0].mtime_seconds, 42);
    }

    #[test]
    fn index_bounds_are_enforced() {
        let good = index_bytes(2, &[entry_bytes("a.txt", 0, 1, 1)]);
        assert!(parse_index(&good, 100).is_some());
        // entry cap, and the absolute cap
        assert!(parse_index(&good, 0).is_none());
        // unsupported version 4 and a bad signature
        assert!(parse_index(&index_bytes(4, &[]), 100).is_none());
        let mut bad = good.clone();
        bad[0] = b'X';
        assert!(parse_index(&bad, 100).is_none());
        // truncated entry
        assert!(parse_index(&good[..good.len() - 25], 100).is_none());
        // forged count
        let mut forged = good.clone();
        forged[8..12].copy_from_slice(&1_000_000u32.to_be_bytes());
        assert!(parse_index(&forged, MAX_INDEX_ENTRIES).is_none());
    }

    #[test]
    fn long_paths_use_the_nul_terminator() {
        let long = "d/".repeat(2100) + "file.txt";
        assert!(long.len() > 0xFFF);
        let bytes = index_bytes(2, &[entry_bytes(&long, 0, 1, 1)]);
        let entries = parse_index(&bytes, 100).unwrap();
        assert_eq!(entries[0].path, long);
    }

    #[test]
    fn read_index_reads_the_file() {
        let (root, git) = repo("indexfile");
        fs::write(git.join("index"), index_bytes(2, &[entry_bytes("x", 0, 3, 4)])).unwrap();
        let entries = read_index(&git, 10).unwrap();
        assert_eq!(entries[0].path, "x");
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn oversized_index_and_refs_are_rejected_while_reading() {
        let (root, git) = repo("oversized");
        fs::write(git.join("index"), index_bytes(2, &[entry_bytes("a.txt", 0, 1, 1)])).unwrap();
        // a limit below the file size rejects it instead of reading it all
        assert!(read_index_limited(&git, 10, 8).is_none());
        assert!(read_index_limited(&git, 10, MAX_INDEX_BYTES).is_some());
        // an oversized loose ref is rejected (not resolved through a stale packed-refs entry)
        fs::write(git.join("packed-refs"), format!("{OID_A} refs/heads/huge\n")).unwrap();
        fs::write(git.join("refs/heads/huge"), vec![b'a'; MAX_REF_BYTES + 1]).unwrap();
        assert_eq!(resolve_ref(&git, "refs/heads/huge"), None);
        // packed-refs itself is bounded too
        assert!(read_packed_refs_limited(&git, 4).is_empty());
        assert_eq!(read_packed_refs(&git).len(), 1);
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn oversized_git_metadata_is_rejected() {
        let (root, git) = repo("bigmeta");
        // HEAD is read through the same byte limit as a ref
        fs::write(git.join("HEAD"), vec![b'a'; MAX_REF_BYTES + 1]).unwrap();
        assert_eq!(read_head(&git), None);
        // a .git file is not followed past the limit
        let worktree = temp_dir("biggitfile");
        let dot_git = worktree.join(".git");
        fs::write(&dot_git, format!("gitdir: {}", "x".repeat(MAX_REF_BYTES))).unwrap();
        assert_eq!(read_gitdir_file(&dot_git, &worktree), None);
        // an oversized commondir falls back to the git dir instead of being read whole
        fs::write(git.join("commondir"), vec![b'x'; MAX_REF_BYTES + 1]).unwrap();
        assert_eq!(common_dir(&git), git);
        fs::remove_dir_all(root).unwrap();
        fs::remove_dir_all(worktree).unwrap();
    }

    #[test]
    fn wire_encoders_carry_the_header() {
        let head = Head { reference: Some("refs/heads/main".into()), oid: Some(OID_A.into()), detached: false };
        let bytes = encode_head(&head);
        assert_eq!(u32::from_le_bytes(bytes[0..4].try_into().unwrap()), HEAD_MAGIC);
        assert_eq!(bytes[4], 0);
        assert_eq!(u32::from_le_bytes(bytes[5..9].try_into().unwrap()), 40);
        let entries = parse_index(&index_bytes(2, &[entry_bytes("a", 0, 1, 1)]), 10).unwrap();
        let bytes = encode_index(&entries);
        assert_eq!(u32::from_le_bytes(bytes[0..4].try_into().unwrap()), INDEX_MAGIC);
        assert_eq!(u32::from_le_bytes(bytes[4..8].try_into().unwrap()), 1);
        assert_eq!(u32::from_le_bytes(bytes[8..12].try_into().unwrap()), 1);
        assert_eq!(bytes[12], b'a');
    }
}
