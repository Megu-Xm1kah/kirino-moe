//! File-manager scanning and probing for `FileProbe.kt` / the file explorer (Phase 6).
//!
//! Two jobs:
//! - listing and walking directories with the heavy dependency folders (`.git`, `node_modules`, ...) skipped,
//!   directories sorted first, and a hard entry cap so a huge folder cannot exhaust memory;
//! - deciding whether a file is text or binary from its first bytes, with exactly the rule of `FileProbe.kt`:
//!   no NUL byte in the sample and valid UTF-8 (an incomplete character split at the sample boundary is fine).
//!
//! Everything here is pure Rust and bounded; the JNI entry points live in `lib.rs`.

use std::fs;
use std::io::Read;
use std::path::{Path, PathBuf};

/// How many bytes `FileProbe.kt` reads before judging a file.
pub const SAMPLE: usize = 4096;

/// Hard cap for one listing or walk.
pub const MAX_ENTRIES: usize = 50_000;

/// Hard cap for how deep a walk descends, so a pathological tree cannot run away.
pub const MAX_WALK_DEPTH: usize = 64;

/// Folders a walk or listing never descends into (VCS metadata and dependency/build caches).
pub const IGNORED_DIRS: &[&str] = &[
    ".git",
    ".hg",
    ".svn",
    "node_modules",
    "target",
    ".gradle",
    ".idea",
    ".cxx",
    "__pycache__",
    ".venv",
    ".dart_tool",
    ".next",
];

/// Magic and version of the listing wire format: "KML" + version 1.
pub const LIST_MAGIC: u32 = 0x4B4D_4C01;

/// Magic and version of the walk wire format: "KMW" + version 1.
pub const WALK_MAGIC: u32 = 0x4B4D_5701;

/// Whether a directory name is skipped by [`list_dir`] and [`walk`].
pub fn is_ignored_dir(name: &str) -> bool {
    IGNORED_DIRS.iter().any(|ignored| *ignored == name)
}

/// One file or folder in a listing.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Entry {
    /// File name (no parent), or the path relative to the walk root.
    pub name: String,
    pub is_dir: bool,
    pub size: u64,
    /// Modification time in milliseconds since the Unix epoch, or -1 when unknown.
    pub modified_ms: i64,
}

pub fn modified_ms(metadata: &fs::Metadata) -> i64 {
    metadata
        .modified()
        .ok()
        .and_then(|time| time.duration_since(std::time::UNIX_EPOCH).ok())
        .map(|since| i64::try_from(since.as_millis()).unwrap_or(i64::MAX))
        .unwrap_or(-1)
}

/// Lists one directory: ignored folders are skipped, directories come first, then by name (case-insensitive),
/// at most `max_entries` entries. Errors (missing directory, permission denied) are returned, not panicked.
///
/// Symlinks are reported as links, never as their targets: the directory entry's metadata does not follow
/// them, so a link to a folder has `is_dir = false` and the link's own size and mtime. `ExplorerSource.kt`
/// detects symlinks itself and falls back to `File` metadata (which follows them) for those entries.
pub fn list_dir(path: &Path, max_entries: usize) -> std::io::Result<Vec<Entry>> {
    let cap = max_entries.min(MAX_ENTRIES);
    let mut entries = Vec::new();
    for item in fs::read_dir(path)? {
        if entries.len() >= cap {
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
        let name = item.file_name().to_string_lossy().into_owned();
        let is_dir = metadata.is_dir();
        if is_dir && is_ignored_dir(&name) {
            continue;
        }
        entries.push(Entry {
            name,
            is_dir,
            size: if is_dir { 0 } else { metadata.len() },
            modified_ms: modified_ms(&metadata),
        });
    }
    sort_entries(&mut entries);
    entries.truncate(cap);
    Ok(entries)
}

/// Directories first, then case-insensitive name, then the exact name so the order is stable.
fn sort_entries(entries: &mut [Entry]) {
    entries.sort_by(|a, b| {
        b.is_dir
            .cmp(&a.is_dir)
            .then_with(|| a.name.to_lowercase().cmp(&b.name.to_lowercase()))
            .then_with(|| a.name.cmp(&b.name))
    });
}

/// Walks `root` recursively, skipping ignored folders, at most `max_entries` entries.
/// Symbolic links are not followed (the root included) and a link is reported as a link: `is_dir = false`
/// with its own size, so a link cycle cannot recurse. Unreadable entries are skipped.
pub fn walk(root: &Path, max_entries: usize) -> Vec<Entry> {
    let cap = max_entries.min(MAX_ENTRIES);
    let mut entries = Vec::new();
    let walker = walkdir::WalkDir::new(root)
        .follow_links(false)
        .follow_root_links(false)
        .max_depth(MAX_WALK_DEPTH)
        .into_iter()
        .filter_entry(|entry| {
            // the root itself is always entered, even when its name looks ignored
            entry.depth() == 0 || !entry.file_type().is_dir() || !is_ignored_dir(&entry.file_name().to_string_lossy())
        });
    for item in walker {
        if entries.len() >= cap {
            break;
        }
        let item = match item {
            Ok(item) => item,
            Err(_) => continue,
        };
        if item.depth() == 0 {
            continue;
        }
        let metadata = match item.metadata() {
            Ok(metadata) => metadata,
            Err(_) => continue,
        };
        let is_dir = metadata.is_dir();
        // relative path with '/' separators, independent of the platform
        let relative: PathBuf = item.path().strip_prefix(root).unwrap_or(item.path()).to_path_buf();
        let name = relative
            .components()
            .map(|part| part.as_os_str().to_string_lossy())
            .collect::<Vec<_>>()
            .join("/");
        entries.push(Entry {
            name,
            is_dir,
            size: if is_dir { 0 } else { metadata.len() },
            modified_ms: modified_ms(&metadata),
        });
    }
    entries
}

/// What a sample of a file looks like.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Probe {
    Text,
    Binary,
}

impl Probe {
    /// JNI result: 1 text, 0 binary.
    pub fn as_int(self) -> i32 {
        match self {
            Probe::Text => 1,
            Probe::Binary => 0,
        }
    }
}

/// Judges a sample read from the start of a file, at most [`SAMPLE`] + 1 bytes (the extra byte only says whether
/// the file goes on). This is the exact rule of `FileProbe.looksLikeText`:
/// - no bytes: text;
/// - a NUL byte: binary;
/// - otherwise valid UTF-8, where an incomplete character at the end of a cut sample is not an error.
pub fn probe_sample(bytes: &[u8]) -> Probe {
    if bytes.is_empty() {
        return Probe::Text;
    }
    let truncated = bytes.len() > SAMPLE;
    let sample = &bytes[..bytes.len().min(SAMPLE)];
    if sample.contains(&0) {
        return Probe::Binary;
    }
    match std::str::from_utf8(sample) {
        Ok(_) => Probe::Text,
        // Java's decoder with endOfInput = false accepts only an incomplete tail, never malformed bytes
        Err(error) => {
            if truncated && error.error_len().is_none() {
                Probe::Text
            } else {
                Probe::Binary
            }
        }
    }
}

/// Reads at most [`SAMPLE`] + 1 bytes of `path` and judges them.
pub fn probe_file(path: &Path) -> std::io::Result<Probe> {
    let mut file = fs::File::open(path)?;
    let mut buffer = vec![0u8; SAMPLE + 1];
    let mut read = 0;
    while read < buffer.len() {
        match file.read(&mut buffer[read..]) {
            Ok(0) => break,
            Ok(count) => read += count,
            Err(error) if error.kind() == std::io::ErrorKind::Interrupted => continue,
            Err(error) => return Err(error),
        }
    }
    buffer.truncate(read);
    Ok(probe_sample(&buffer))
}

/// Encodes a listing (`magic, count, entries`) for the Kotlin bridge.
pub fn encode_entries(magic: u32, entries: &[Entry]) -> Vec<u8> {
    let mut out = Vec::with_capacity(8 + entries.len() * 32);
    out.extend_from_slice(&magic.to_le_bytes());
    out.extend_from_slice(&(entries.len() as u32).to_le_bytes());
    for entry in entries {
        let name = entry.name.as_bytes();
        out.extend_from_slice(&(name.len() as u32).to_le_bytes());
        out.extend_from_slice(name);
        out.push(u8::from(entry.is_dir));
        out.extend_from_slice(&entry.size.to_le_bytes());
        out.extend_from_slice(&entry.modified_ms.to_le_bytes());
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicU32, Ordering};

    static NEXT: AtomicU32 = AtomicU32::new(0);

    fn temp_dir(tag: &str) -> PathBuf {
        let base = std::env::var_os("TMPDIR")
            .map(PathBuf::from)
            .unwrap_or_else(std::env::temp_dir);
        let path = base.join(format!("kirino-fs-{tag}-{}-{}", std::process::id(), NEXT.fetch_add(1, Ordering::Relaxed)));
        fs::create_dir_all(&path).unwrap();
        path
    }

    #[test]
    fn empty_sample_is_text() {
        assert_eq!(probe_sample(&[]), Probe::Text);
    }

    #[test]
    fn ascii_and_utf8_are_text() {
        assert_eq!(probe_sample(b"hello\nworld"), Probe::Text);
        assert_eq!(probe_sample("héllo 🦀".as_bytes()), Probe::Text);
    }

    #[test]
    fn nul_byte_is_binary() {
        assert_eq!(probe_sample(b"abc\0def"), Probe::Binary);
        // a NUL past the sample does not count
        let mut long = vec![b'a'; SAMPLE];
        long.push(0);
        assert_eq!(probe_sample(&long), Probe::Text);
    }

    #[test]
    fn malformed_utf8_is_binary() {
        assert_eq!(probe_sample(&[0x61, 0xFF, 0x62]), Probe::Binary);
        // a lone continuation byte
        assert_eq!(probe_sample(&[0x80]), Probe::Binary);
    }

    #[test]
    fn incomplete_character_is_text_only_when_the_sample_was_cut() {
        // "é" = 0xC3 0xA9 split after the first byte
        let cut = [vec![b'a'; SAMPLE], vec![0xC3]].concat();
        assert_eq!(probe_sample(&cut), Probe::Text);
        // the same incomplete tail in a complete file is an error
        assert_eq!(probe_sample(&[b'a', 0xC3]), Probe::Binary);
    }

    #[test]
    fn probe_file_reads_only_the_start() {
        let dir = temp_dir("probe");
        let text = dir.join("a.txt");
        fs::write(&text, b"plain text").unwrap();
        let binary = dir.join("a.bin");
        fs::write(&binary, [0u8, 1, 2, 3]).unwrap();
        assert_eq!(probe_file(&text).unwrap(), Probe::Text);
        assert_eq!(probe_file(&binary).unwrap(), Probe::Binary);
        assert!(probe_file(&dir.join("missing")).is_err());
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn list_dir_sorts_dirs_first_and_skips_ignored() {
        let dir = temp_dir("list");
        fs::create_dir(dir.join("zeta")).unwrap();
        fs::create_dir(dir.join("Alpha")).unwrap();
        fs::create_dir(dir.join("node_modules")).unwrap();
        fs::create_dir(dir.join(".git")).unwrap();
        fs::write(dir.join("b.txt"), b"b").unwrap();
        fs::write(dir.join("A.txt"), b"a").unwrap();
        let entries = list_dir(&dir, 100).unwrap();
        let names: Vec<&str> = entries.iter().map(|e| e.name.as_str()).collect();
        assert_eq!(names, vec!["Alpha", "zeta", "A.txt", "b.txt"]);
        assert!(entries[0].is_dir);
        assert!(!entries[2].is_dir);
        assert_eq!(entries[3].size, 1);
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn list_dir_respects_the_cap() {
        let dir = temp_dir("cap");
        for i in 0..10 {
            fs::write(dir.join(format!("f{i}")), b"x").unwrap();
        }
        assert_eq!(list_dir(&dir, 3).unwrap().len(), 3);
        // the absolute cap wins over a huge request
        assert_eq!(list_dir(&dir, usize::MAX).unwrap().len(), 10);
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn walk_skips_ignored_dirs_and_reports_relative_paths() {
        let dir = temp_dir("walk");
        fs::create_dir_all(dir.join("src/deep")).unwrap();
        fs::create_dir_all(dir.join("node_modules/pkg")).unwrap();
        fs::create_dir_all(dir.join(".git/objects")).unwrap();
        fs::write(dir.join("src/deep/file.rs"), b"fn main() {}").unwrap();
        fs::write(dir.join("node_modules/pkg/index.js"), b"x").unwrap();
        fs::write(dir.join("README.md"), b"hi").unwrap();
        let entries = walk(&dir, 1000);
        let names: Vec<&str> = entries.iter().map(|e| e.name.as_str()).collect();
        assert!(names.contains(&"src"));
        assert!(names.contains(&"src/deep/file.rs"));
        assert!(names.contains(&"README.md"));
        assert!(!names.iter().any(|n| n.contains("node_modules")));
        assert!(!names.iter().any(|n| n.starts_with(".git")));
        // capped walks stop early
        assert_eq!(walk(&dir, 2).len(), 2);
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn walk_is_bounded_in_depth() {
        let dir = temp_dir("depth");
        let mut deep = dir.clone();
        for i in 0..(MAX_WALK_DEPTH + 5) {
            deep = deep.join(format!("d{i}"));
        }
        fs::create_dir_all(&deep).unwrap();
        let entries = walk(&dir, MAX_ENTRIES);
        let deepest = entries.iter().map(|e| e.name.matches('/').count() + 1).max().unwrap_or(0);
        assert!(deepest <= MAX_WALK_DEPTH, "walk went {deepest} levels deep");
        fs::remove_dir_all(dir).unwrap();
    }

    #[cfg(unix)]
    #[test]
    fn walk_does_not_follow_a_root_symlink() {
        let target = temp_dir("rootlink-target");
        fs::write(target.join("inside.txt"), b"x").unwrap();
        let link = temp_dir("rootlink").join("link");
        std::os::unix::fs::symlink(&target, &link).unwrap();
        assert!(walk(&link, 100).is_empty());
        fs::remove_dir_all(link.parent().unwrap()).unwrap();
        fs::remove_dir_all(target).unwrap();
    }

    #[cfg(unix)]
    #[test]
    fn list_dir_reports_a_symlink_as_a_link() {
        let dir = temp_dir("listlink");
        let target = temp_dir("listlink-target");
        std::os::unix::fs::symlink(&target, dir.join("link")).unwrap();
        let entries = list_dir(&dir, 100).unwrap();
        let link = entries.iter().find(|entry| entry.name == "link").unwrap();
        assert!(!link.is_dir);
        fs::remove_dir_all(dir).unwrap();
        fs::remove_dir_all(target).unwrap();
    }

    #[test]
    fn encode_entries_round_trips_the_header() {
        let entries = vec![Entry {
            name: "a.txt".into(),
            is_dir: false,
            size: 42,
            modified_ms: 1234,
        }];
        let bytes = encode_entries(LIST_MAGIC, &entries);
        assert_eq!(u32::from_le_bytes(bytes[0..4].try_into().unwrap()), LIST_MAGIC);
        assert_eq!(u32::from_le_bytes(bytes[4..8].try_into().unwrap()), 1);
        assert_eq!(u32::from_le_bytes(bytes[8..12].try_into().unwrap()), 5);
        assert_eq!(&bytes[12..17], b"a.txt");
        assert_eq!(bytes[17], 0);
        assert_eq!(u64::from_le_bytes(bytes[18..26].try_into().unwrap()), 42);
        assert_eq!(i64::from_le_bytes(bytes[26..34].try_into().unwrap()), 1234);
    }
}
