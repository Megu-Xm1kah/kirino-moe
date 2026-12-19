//! Line and word diffing for the IDE and the chat's edit cards, using the pure-Rust `similar` crate.
//!
//! `similar` provides Myers (its default) and Patience line diffs, plus Unicode-word diffs for the inline
//! emphasis of a changed line. The wire format below carries the ops to Kotlin, with UTF-16 offsets for words
//! (Android text indices) and line indices for lines.

use similar::{ChangeTag, TextDiff};

/// Magic and format version of the diff wire format: "KDF" + version 1.
pub const DIFF_MAGIC: u32 = 0x4B44_4601;

/// How a range changed.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(u8)]
pub enum DiffTag {
    Equal = 0,
    Insert = 1,
    Delete = 2,
    Replace = 3,
}

/// One line-level op: `old_start`/`new_start` are line indices, `*_len` line counts.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct DiffOp {
    pub tag: DiffTag,
    pub old_start: u32,
    pub old_len: u32,
    pub new_start: u32,
    pub new_len: u32,
}

/// One word-level op: UTF-16 code unit ranges in the old and the new line.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct WordOp {
    pub tag: DiffTag,
    pub old_start: u32,
    pub old_end: u32,
    pub new_start: u32,
    pub new_end: u32,
}

/// Line diff with Myers (`patience = false`) or Patience (`patience = true`).
pub fn diff_lines(old: &str, new: &str, patience: bool) -> Vec<DiffOp> {
    let mut config = TextDiff::configure();
    if patience {
        config.algorithm(similar::Algorithm::Patience);
    }
    let diff = config.diff_lines(old, new);
    diff.ops()
        .iter()
        .map(|op| match *op {
            similar::DiffOp::Equal {
                old_index,
                new_index,
                len,
            } => DiffOp {
                tag: DiffTag::Equal,
                old_start: old_index as u32,
                old_len: len as u32,
                new_start: new_index as u32,
                new_len: len as u32,
            },
            similar::DiffOp::Delete {
                old_index,
                old_len,
                new_index,
            } => DiffOp {
                tag: DiffTag::Delete,
                old_start: old_index as u32,
                old_len: old_len as u32,
                new_start: new_index as u32,
                new_len: 0,
            },
            similar::DiffOp::Insert {
                old_index,
                new_index,
                new_len,
            } => DiffOp {
                tag: DiffTag::Insert,
                old_start: old_index as u32,
                old_len: 0,
                new_start: new_index as u32,
                new_len: new_len as u32,
            },
            similar::DiffOp::Replace {
                old_index,
                old_len,
                new_index,
                new_len,
            } => DiffOp {
                tag: DiffTag::Replace,
                old_start: old_index as u32,
                old_len: old_len as u32,
                new_start: new_index as u32,
                new_len: new_len as u32,
            },
        })
        .collect()
}

/// Word diff of two lines (Unicode word boundaries), with UTF-16 ranges and adjacent ops merged.
pub fn diff_words(old: &str, new: &str) -> Vec<WordOp> {
    let diff = TextDiff::from_words(old, new);
    let mut ops: Vec<WordOp> = Vec::new();
    let mut old_pos = 0u32;
    let mut new_pos = 0u32;
    for change in diff.iter_all_changes() {
        let len = change.value().encode_utf16().count() as u32;
        let (tag, old_end, new_end) = match change.tag() {
            ChangeTag::Equal => (DiffTag::Equal, old_pos + len, new_pos + len),
            ChangeTag::Delete => (DiffTag::Delete, old_pos + len, new_pos),
            ChangeTag::Insert => (DiffTag::Insert, old_pos, new_pos + len),
        };
        let op = WordOp {
            tag,
            old_start: old_pos,
            old_end,
            new_start: new_pos,
            new_end,
        };
        // merge with the previous op when the tag continues
        match ops.last_mut() {
            Some(last)
                if last.tag == op.tag
                    && last.old_end == op.old_start
                    && last.new_end == op.new_start =>
            {
                last.old_end = op.old_end;
                last.new_end = op.new_end;
            }
            _ => ops.push(op),
        }
        old_pos = old_end;
        new_pos = new_end;
    }
    ops
}

/// Encodes line ops: magic, count, then `tag u8, old_start u32, old_len u32, new_start u32, new_len u32`.
pub fn encode_diff_ops(ops: &[DiffOp]) -> Vec<u8> {
    let mut out = Vec::with_capacity(8 + ops.len() * 17);
    out.extend_from_slice(&DIFF_MAGIC.to_le_bytes());
    out.extend_from_slice(&(ops.len() as u32).to_le_bytes());
    for op in ops {
        out.push(op.tag as u8);
        out.extend_from_slice(&op.old_start.to_le_bytes());
        out.extend_from_slice(&op.old_len.to_le_bytes());
        out.extend_from_slice(&op.new_start.to_le_bytes());
        out.extend_from_slice(&op.new_len.to_le_bytes());
    }
    out
}

/// Encodes word ops: magic, count, then `tag u8, old_start u32, old_end u32, new_start u32, new_end u32`.
pub fn encode_word_ops(ops: &[WordOp]) -> Vec<u8> {
    let mut out = Vec::with_capacity(8 + ops.len() * 17);
    out.extend_from_slice(&DIFF_MAGIC.to_le_bytes());
    out.extend_from_slice(&(ops.len() as u32).to_le_bytes());
    for op in ops {
        out.push(op.tag as u8);
        out.extend_from_slice(&op.old_start.to_le_bytes());
        out.extend_from_slice(&op.old_end.to_le_bytes());
        out.extend_from_slice(&op.new_start.to_le_bytes());
        out.extend_from_slice(&op.new_end.to_le_bytes());
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tags(ops: &[DiffOp]) -> Vec<DiffTag> {
        ops.iter().map(|op| op.tag).collect()
    }

    #[test]
    fn equal_texts_have_one_equal_op() {
        let ops = diff_lines("a\nb\n", "a\nb\n", false);
        assert_eq!(tags(&ops), vec![DiffTag::Equal]);
        assert_eq!(
            (ops[0].old_start, ops[0].old_len, ops[0].new_len),
            (0, 2, 2)
        );
    }

    #[test]
    fn insert_delete_and_replace() {
        let inserted = diff_lines("a\nc\n", "a\nb\nc\n", false);
        assert!(inserted
            .iter()
            .any(|op| op.tag == DiffTag::Insert && op.new_len == 1));

        let deleted = diff_lines("a\nb\nc\n", "a\nc\n", true);
        assert!(deleted
            .iter()
            .any(|op| op.tag == DiffTag::Delete && op.old_len == 1));

        let replaced = diff_lines("a\nb\nc\n", "a\nX\nc\n", false);
        assert_eq!(
            tags(&replaced),
            vec![DiffTag::Equal, DiffTag::Replace, DiffTag::Equal]
        );
        let replace = replaced
            .iter()
            .find(|op| op.tag == DiffTag::Replace)
            .unwrap();
        assert_eq!((replace.old_start, replace.new_start), (1, 1));
    }

    #[test]
    fn ops_cover_both_texts_in_order() {
        let old = "one\ntwo\nthree\nfour\nfive\n";
        let new = "one\n2\nthree\nfour\nfive\nsix\n";
        for patience in [false, true] {
            let ops = diff_lines(old, new, patience);
            // the token counts of similar's own line tokenizer
            let old_lines = TextDiff::from_lines(old, new).old_slices().len() as u32;
            let new_lines = TextDiff::from_lines(old, new).new_slices().len() as u32;
            let mut old_at = 0;
            let mut new_at = 0;
            for op in &ops {
                assert_eq!(op.old_start, old_at, "{patience} {ops:?}");
                assert_eq!(op.new_start, new_at, "{patience} {ops:?}");
                old_at += op.old_len;
                new_at += op.new_len;
            }
            assert_eq!(old_at, old_lines, "{patience}");
            assert_eq!(new_at, new_lines, "{patience}");
        }
    }

    #[test]
    fn patience_and_myers_both_diff() {
        let old = "a\nb\nc\nd\ne\n";
        let new = "a\nx\nc\ny\ne\n";
        for patience in [false, true] {
            let ops = diff_lines(old, new, patience);
            assert!(ops.iter().any(|op| op.tag != DiffTag::Equal), "{patience}");
        }
    }

    #[test]
    fn word_diff_marks_changed_words() {
        let ops = diff_words("the quick fox", "the slow fox");
        // "the " equal, "quick" -> "slow", " fox" equal
        assert_eq!(ops[0].tag, DiffTag::Equal);
        assert!(ops.iter().any(|op| op.tag == DiffTag::Delete));
        assert!(ops.iter().any(|op| op.tag == DiffTag::Insert));
        assert_eq!(ops.last().unwrap().tag, DiffTag::Equal);
    }

    #[test]
    fn word_diff_uses_utf16_offsets() {
        // 🚀 is two UTF-16 units: the changed word after it starts at unit 3 ("🚀 " = 2 + 1)
        let ops = diff_words("🚀 old", "🚀 new");
        let delete = ops.iter().find(|op| op.tag == DiffTag::Delete).unwrap();
        assert_eq!(delete.old_start, 3);
        assert_eq!(delete.old_end, 6);
        let insert = ops.iter().find(|op| op.tag == DiffTag::Insert).unwrap();
        assert_eq!(insert.new_start, 3);
        // CJK and accents count one unit per code point
        let ops = diff_words("漢字 é a", "漢字 é b");
        let delete = ops.iter().find(|op| op.tag == DiffTag::Delete).unwrap();
        assert_eq!(delete.old_start, 5);
    }

    #[test]
    fn wire_formats_round_trip_lengths() {
        let ops = diff_lines("a\nb\n", "a\nc\n", true);
        let bytes = encode_diff_ops(&ops);
        assert_eq!(
            u32::from_le_bytes(bytes[0..4].try_into().unwrap()),
            DIFF_MAGIC
        );
        assert_eq!(bytes.len(), 8 + ops.len() * 17);

        let words = diff_words("a b", "a c");
        let bytes = encode_word_ops(&words);
        assert_eq!(
            u32::from_le_bytes(bytes[0..4].try_into().unwrap()),
            DIFF_MAGIC
        );
        assert_eq!(bytes.len(), 8 + words.len() * 17);
    }
}
