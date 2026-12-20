//! Compact binary wire format between the Rust block parser and `NativeMarkdown.kt`.
//!
//! Layout: magic/version (`u32`, little endian, [`MAGIC`]), block count (`u32`), then one record per block:
//! a `u8` tag and its fields. Strings are a `u32` UTF-8 byte length followed by the bytes, booleans a `u8` 0/1,
//! integers `i32` (block levels, indents, enum codes) or `i64` (thought durations), all little endian.
//! Everything is ordered and deterministic: the same block list always encodes to the same bytes.

use crate::markdown::{AlertType, RawBlock, StemKind, TableAlignment, ToolRefKind};
#[cfg(test)]
use crate::markdown::{TableBlock, ToolRef};

/// Magic and format version: "KMD" + version 1.
pub const MAGIC: u32 = 0x4B4D_4401;

// Block tags.
const TAG_PARAGRAPH: u8 = 0;
const TAG_ALERT: u8 = 1;
const TAG_AGENT_ERROR_RAW: u8 = 2;
const TAG_AGENT_TOOL_REF: u8 = 3;
const TAG_AGENT_THOUGHT: u8 = 4;
const TAG_HEADER: u8 = 5;
const TAG_BULLET: u8 = 6;
const TAG_NUMBERED: u8 = 7;
const TAG_TASK: u8 = 8;
const TAG_BLOCKQUOTE: u8 = 9;
const TAG_CODE: u8 = 10;
const TAG_MATH: u8 = 11;
const TAG_MERMAID: u8 = 12;
const TAG_STEM: u8 = 13;
const TAG_INTERACTIVE_UI: u8 = 14;
const TAG_MEMORY_CHIP: u8 = 15;
const TAG_IMAGE: u8 = 16;
const TAG_VIDEO: u8 = 17;
const TAG_YOUTUBE_VIDEO: u8 = 18;
const TAG_DETAILS: u8 = 19;
const TAG_TABLE: u8 = 20;
const TAG_HORIZONTAL_RULE: u8 = 21;

// ToolRef kinds.
const TOOL_MARKER: u8 = 0;
const TOOL_UNIFIED: u8 = 1;
const TOOL_CHOICE: u8 = 2;
const TOOL_EXEC_CMD: u8 = 3;
const TOOL_WEB_SEARCH: u8 = 4;
const TOOL_READ_URL: u8 = 5;

fn alert_code(value: AlertType) -> u8 {
    match value {
        AlertType::Note => 0,
        AlertType::Tip => 1,
        AlertType::Important => 2,
        AlertType::Warning => 3,
        AlertType::Caution => 4,
        AlertType::Success => 5,
    }
}

#[cfg(test)]
fn alert_from(code: u8) -> Option<AlertType> {
    match code {
        0 => Some(AlertType::Note),
        1 => Some(AlertType::Tip),
        2 => Some(AlertType::Important),
        3 => Some(AlertType::Warning),
        4 => Some(AlertType::Caution),
        5 => Some(AlertType::Success),
        _ => None,
    }
}

fn stem_code(value: StemKind) -> u8 {
    match value {
        StemKind::Smiles => 0,
        StemKind::FunctionPlot => 1,
        StemKind::JsxGraph => 2,
        StemKind::Matter => 3,
        StemKind::Tikz => 4,
    }
}

#[cfg(test)]
fn stem_from(code: u8) -> Option<StemKind> {
    match code {
        0 => Some(StemKind::Smiles),
        1 => Some(StemKind::FunctionPlot),
        2 => Some(StemKind::JsxGraph),
        3 => Some(StemKind::Matter),
        4 => Some(StemKind::Tikz),
        _ => None,
    }
}

fn alignment_code(value: TableAlignment) -> u8 {
    match value {
        TableAlignment::Left => 0,
        TableAlignment::Center => 1,
        TableAlignment::Right => 2,
    }
}

#[cfg(test)]
fn alignment_from(code: u8) -> Option<TableAlignment> {
    match code {
        0 => Some(TableAlignment::Left),
        1 => Some(TableAlignment::Center),
        2 => Some(TableAlignment::Right),
        _ => None,
    }
}

fn tool_kind_code(value: ToolRefKind) -> u8 {
    match value {
        ToolRefKind::Marker => TOOL_MARKER,
        ToolRefKind::Unified => TOOL_UNIFIED,
        ToolRefKind::Choice => TOOL_CHOICE,
        ToolRefKind::ExecCmd => TOOL_EXEC_CMD,
        ToolRefKind::WebSearch => TOOL_WEB_SEARCH,
        ToolRefKind::ReadUrl => TOOL_READ_URL,
    }
}

#[cfg(test)]
fn tool_kind_from(code: u8) -> Option<ToolRefKind> {
    match code {
        TOOL_MARKER => Some(ToolRefKind::Marker),
        TOOL_UNIFIED => Some(ToolRefKind::Unified),
        TOOL_CHOICE => Some(ToolRefKind::Choice),
        TOOL_EXEC_CMD => Some(ToolRefKind::ExecCmd),
        TOOL_WEB_SEARCH => Some(ToolRefKind::WebSearch),
        TOOL_READ_URL => Some(ToolRefKind::ReadUrl),
        _ => None,
    }
}

struct Writer {
    buf: Vec<u8>,
    /// Set when a length does not fit its `u32` prefix; [`encode_blocks`] then returns no payload.
    overflowed: bool,
}

impl Writer {
    fn new() -> Self {
        Writer {
            buf: Vec::with_capacity(256),
            overflowed: false,
        }
    }

    fn u8(&mut self, value: u8) {
        self.buf.push(value);
    }

    fn u32(&mut self, value: u32) {
        self.buf.extend_from_slice(&value.to_le_bytes());
    }

    fn i32(&mut self, value: i32) {
        self.buf.extend_from_slice(&value.to_le_bytes());
    }

    fn i64(&mut self, value: i64) {
        self.buf.extend_from_slice(&value.to_le_bytes());
    }

    fn boolean(&mut self, value: bool) {
        self.u8(u8::from(value));
    }

    fn string(&mut self, value: &str) {
        match u32::try_from(value.len()) {
            Ok(len) => {
                self.u32(len);
                self.buf.extend_from_slice(value.as_bytes());
            }
            // never truncate a length prefix: the payload would decode as a different string
            Err(_) => self.overflowed = true,
        }
    }

    fn opt_string(&mut self, value: Option<&str>) {
        match value {
            Some(value) => {
                self.boolean(true);
                self.string(value);
            }
            None => self.boolean(false),
        }
    }

    fn opt_i64(&mut self, value: Option<i64>) {
        match value {
            Some(value) => {
                self.boolean(true);
                self.i64(value);
            }
            None => self.boolean(false),
        }
    }

    fn strings(&mut self, values: &[String]) {
        self.u32(values.len() as u32);
        for value in values {
            self.string(value);
        }
    }
}

fn encode_block(w: &mut Writer, block: &RawBlock) {
    match block {
        RawBlock::Paragraph(text) => {
            w.u8(TAG_PARAGRAPH);
            w.string(text);
        }
        RawBlock::Alert {
            alert_type,
            title,
            text,
        } => {
            w.u8(TAG_ALERT);
            w.u8(alert_code(*alert_type));
            w.opt_string(title.as_deref());
            w.string(text);
        }
        RawBlock::AgentErrorRaw(raw) => {
            w.u8(TAG_AGENT_ERROR_RAW);
            w.string(raw);
        }
        RawBlock::AgentToolRef(reference) => {
            w.u8(TAG_AGENT_TOOL_REF);
            w.u8(tool_kind_code(reference.kind));
            w.string(&reference.name);
            w.string(&reference.command);
            w.boolean(reference.resolve);
            w.u32(reference.path.len() as u32);
            for part in &reference.path {
                w.u32(*part);
            }
        }
        RawBlock::AgentThought {
            thought,
            duration_ms,
            is_streaming,
        } => {
            w.u8(TAG_AGENT_THOUGHT);
            w.string(thought);
            w.opt_i64(*duration_ms);
            w.boolean(*is_streaming);
        }
        RawBlock::Header { level, text } => {
            w.u8(TAG_HEADER);
            w.i32(*level);
            w.string(text);
        }
        RawBlock::Bullet { indent, text } => {
            w.u8(TAG_BULLET);
            w.i32(*indent);
            w.string(text);
        }
        RawBlock::Numbered { number, text } => {
            w.u8(TAG_NUMBERED);
            w.string(number);
            w.string(text);
        }
        RawBlock::Task { checked, text } => {
            w.u8(TAG_TASK);
            w.boolean(*checked);
            w.string(text);
        }
        RawBlock::Blockquote(text) => {
            w.u8(TAG_BLOCKQUOTE);
            w.string(text);
        }
        RawBlock::Code { language, code } => {
            w.u8(TAG_CODE);
            w.string(language);
            w.string(code);
        }
        RawBlock::Math { latex, is_display } => {
            w.u8(TAG_MATH);
            w.string(latex);
            w.boolean(*is_display);
        }
        RawBlock::Mermaid(code) => {
            w.u8(TAG_MERMAID);
            w.string(code);
        }
        RawBlock::Stem { kind, code } => {
            w.u8(TAG_STEM);
            w.u8(stem_code(*kind));
            w.string(code);
        }
        RawBlock::InteractiveUi {
            html_code,
            title,
            entry,
            files,
            site_path,
            complete,
        } => {
            w.u8(TAG_INTERACTIVE_UI);
            w.string(html_code);
            w.string(title);
            w.string(entry);
            w.u32(files.len() as u32);
            for (path, text) in files {
                w.string(path);
                w.string(text);
            }
            w.string(site_path);
            w.boolean(*complete);
        }
        RawBlock::MemoryChip { body, complete } => {
            w.u8(TAG_MEMORY_CHIP);
            w.string(body);
            w.boolean(*complete);
        }
        RawBlock::Image { alt, url } => {
            w.u8(TAG_IMAGE);
            w.string(alt);
            w.string(url);
        }
        RawBlock::Video { alt, url } => {
            w.u8(TAG_VIDEO);
            w.string(alt);
            w.string(url);
        }
        RawBlock::YouTubeVideo {
            video_id,
            original_url,
            title,
            custom_thumbnail_url,
        } => {
            w.u8(TAG_YOUTUBE_VIDEO);
            w.string(video_id);
            w.string(original_url);
            w.opt_string(title.as_deref());
            w.opt_string(custom_thumbnail_url.as_deref());
        }
        RawBlock::Details {
            summary,
            body,
            default_open,
        } => {
            w.u8(TAG_DETAILS);
            w.string(summary);
            w.string(body);
            w.boolean(*default_open);
        }
        RawBlock::Table(table) => {
            w.u8(TAG_TABLE);
            w.strings(&table.headers);
            w.u32(table.rows.len() as u32);
            for row in &table.rows {
                w.strings(row);
            }
            w.u32(table.alignments.len() as u32);
            for alignment in &table.alignments {
                w.u8(alignment_code(*alignment));
            }
        }
        RawBlock::HorizontalRule => {
            w.u8(TAG_HORIZONTAL_RULE);
        }
    }
}

/// Encodes a block list into the wire format.
pub fn encode_blocks(blocks: &[RawBlock]) -> Vec<u8> {
    let mut writer = Writer::new();
    writer.u32(MAGIC);
    writer.u32(blocks.len() as u32);
    for block in blocks {
        encode_block(&mut writer, block);
    }
    // A string above 4 GiB cannot be length-prefixed: return no payload (the decoder rejects it) rather
    // than a stream with a truncated length.
    if writer.overflowed {
        return Vec::new();
    }
    writer.buf
}

// ---------------------------------------------------------------------------------------------------------------
// Decoder (tests only: it verifies that everything encoded comes back identical)
// ---------------------------------------------------------------------------------------------------------------

#[cfg(test)]
struct Reader<'a> {
    bytes: &'a [u8],
    at: usize,
}

#[cfg(test)]
impl<'a> Reader<'a> {
    fn new(bytes: &'a [u8]) -> Self {
        Reader { bytes, at: 0 }
    }

    fn u8(&mut self) -> Option<u8> {
        let value = *self.bytes.get(self.at)?;
        self.at += 1;
        Some(value)
    }

    fn u32(&mut self) -> Option<u32> {
        let end = self.at.checked_add(4)?;
        let slice = self.bytes.get(self.at..end)?;
        self.at = end;
        Some(u32::from_le_bytes(slice.try_into().ok()?))
    }

    fn i32(&mut self) -> Option<i32> {
        self.u32().map(|value| value as i32)
    }

    fn i64(&mut self) -> Option<i64> {
        let end = self.at.checked_add(8)?;
        let slice = self.bytes.get(self.at..end)?;
        self.at = end;
        Some(i64::from_le_bytes(slice.try_into().ok()?))
    }

    fn boolean(&mut self) -> Option<bool> {
        match self.u8()? {
            0 => Some(false),
            1 => Some(true),
            _ => None,
        }
    }

    fn string(&mut self) -> Option<String> {
        let len = self.u32()? as usize;
        let end = self.at.checked_add(len)?;
        let slice = self.bytes.get(self.at..end)?;
        self.at = end;
        String::from_utf8(slice.to_vec()).ok()
    }

    fn opt_string(&mut self) -> Option<Option<String>> {
        if self.boolean()? {
            Some(Some(self.string()?))
        } else {
            Some(None)
        }
    }

    fn opt_i64(&mut self) -> Option<Option<i64>> {
        if self.boolean()? {
            Some(Some(self.i64()?))
        } else {
            Some(None)
        }
    }

    fn strings(&mut self) -> Option<Vec<String>> {
        let count = self.u32()? as usize;
        let mut values = Vec::with_capacity(count.min(1024));
        for _ in 0..count {
            values.push(self.string()?);
        }
        Some(values)
    }
}

#[cfg(test)]
fn decode_block(r: &mut Reader<'_>) -> Option<RawBlock> {
    let tag = r.u8()?;
    Some(match tag {
        TAG_PARAGRAPH => RawBlock::Paragraph(r.string()?),
        TAG_ALERT => RawBlock::Alert {
            alert_type: alert_from(r.u8()?)?,
            title: r.opt_string()?,
            text: r.string()?,
        },
        TAG_AGENT_ERROR_RAW => RawBlock::AgentErrorRaw(r.string()?),
        TAG_AGENT_TOOL_REF => {
            let kind = tool_kind_from(r.u8()?)?;
            let name = r.string()?;
            let command = r.string()?;
            let resolve = r.boolean()?;
            let count = r.u32()? as usize;
            let mut path = Vec::with_capacity(count.min(1024));
            for _ in 0..count {
                path.push(r.u32()?);
            }
            RawBlock::AgentToolRef(ToolRef {
                kind,
                name,
                command,
                resolve,
                path,
            })
        }
        TAG_AGENT_THOUGHT => RawBlock::AgentThought {
            thought: r.string()?,
            duration_ms: r.opt_i64()?,
            is_streaming: r.boolean()?,
        },
        TAG_HEADER => RawBlock::Header {
            level: r.i32()?,
            text: r.string()?,
        },
        TAG_BULLET => RawBlock::Bullet {
            indent: r.i32()?,
            text: r.string()?,
        },
        TAG_NUMBERED => RawBlock::Numbered {
            number: r.string()?,
            text: r.string()?,
        },
        TAG_TASK => RawBlock::Task {
            checked: r.boolean()?,
            text: r.string()?,
        },
        TAG_BLOCKQUOTE => RawBlock::Blockquote(r.string()?),
        TAG_CODE => RawBlock::Code {
            language: r.string()?,
            code: r.string()?,
        },
        TAG_MATH => RawBlock::Math {
            latex: r.string()?,
            is_display: r.boolean()?,
        },
        TAG_MERMAID => RawBlock::Mermaid(r.string()?),
        TAG_STEM => RawBlock::Stem {
            kind: stem_from(r.u8()?)?,
            code: r.string()?,
        },
        TAG_INTERACTIVE_UI => {
            let html_code = r.string()?;
            let title = r.string()?;
            let entry = r.string()?;
            let count = r.u32()? as usize;
            let mut files = Vec::with_capacity(count.min(1024));
            for _ in 0..count {
                files.push((r.string()?, r.string()?));
            }
            RawBlock::InteractiveUi {
                html_code,
                title,
                entry,
                files,
                site_path: r.string()?,
                complete: r.boolean()?,
            }
        }
        TAG_MEMORY_CHIP => RawBlock::MemoryChip {
            body: r.string()?,
            complete: r.boolean()?,
        },
        TAG_IMAGE => RawBlock::Image {
            alt: r.string()?,
            url: r.string()?,
        },
        TAG_VIDEO => RawBlock::Video {
            alt: r.string()?,
            url: r.string()?,
        },
        TAG_YOUTUBE_VIDEO => RawBlock::YouTubeVideo {
            video_id: r.string()?,
            original_url: r.string()?,
            title: r.opt_string()?,
            custom_thumbnail_url: r.opt_string()?,
        },
        TAG_DETAILS => RawBlock::Details {
            summary: r.string()?,
            body: r.string()?,
            default_open: r.boolean()?,
        },
        TAG_TABLE => {
            let headers = r.strings()?;
            let row_count = r.u32()? as usize;
            let mut rows = Vec::with_capacity(row_count.min(1024));
            for _ in 0..row_count {
                rows.push(r.strings()?);
            }
            let alignment_count = r.u32()? as usize;
            let mut alignments = Vec::with_capacity(alignment_count.min(1024));
            for _ in 0..alignment_count {
                alignments.push(alignment_from(r.u8()?)?);
            }
            RawBlock::Table(TableBlock {
                headers,
                rows,
                alignments,
            })
        }
        TAG_HORIZONTAL_RULE => RawBlock::HorizontalRule,
        _ => return None,
    })
}

#[cfg(test)]
fn decode_blocks(bytes: &[u8]) -> Option<Vec<RawBlock>> {
    let mut reader = Reader::new(bytes);
    if reader.u32()? != MAGIC {
        return None;
    }
    let count = reader.u32()? as usize;
    let mut blocks = Vec::with_capacity(count.min(1024));
    for _ in 0..count {
        blocks.push(decode_block(&mut reader)?);
    }
    if reader.at != bytes.len() {
        return None;
    }
    Some(blocks)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn all_blocks() -> Vec<RawBlock> {
        vec![
            RawBlock::Paragraph("a paragraph".into()),
            RawBlock::Alert {
                alert_type: AlertType::Caution,
                title: Some("Careful".into()),
                text: "body".into(),
            },
            RawBlock::Alert {
                alert_type: AlertType::Note,
                title: None,
                text: String::new(),
            },
            RawBlock::AgentErrorRaw("{\"userMessage\":\"bad\"}".into()),
            RawBlock::AgentToolRef(ToolRef {
                kind: ToolRefKind::Marker,
                name: "tool_1".into(),
                command: String::new(),
                resolve: true,
                path: Vec::new(),
            }),
            RawBlock::AgentToolRef(ToolRef {
                kind: ToolRefKind::ReadUrl,
                name: "read_url".into(),
                command: "https://example.com".into(),
                resolve: false,
                path: vec![1, 1],
            }),
            RawBlock::AgentThought {
                thought: "thinking".into(),
                duration_ms: Some(1_700_000_000_123),
                is_streaming: true,
            },
            RawBlock::AgentThought {
                thought: String::new(),
                duration_ms: None,
                is_streaming: false,
            },
            RawBlock::Header {
                level: 3,
                text: "Header".into(),
            },
            RawBlock::Bullet {
                indent: 2,
                text: "bullet".into(),
            },
            RawBlock::Numbered {
                number: "7.".into(),
                text: "numbered".into(),
            },
            RawBlock::Task {
                checked: true,
                text: "task".into(),
            },
            RawBlock::Blockquote("quote".into()),
            RawBlock::Code {
                language: "kotlin".into(),
                code: "val x = 1".into(),
            },
            RawBlock::Math {
                latex: "x^2".into(),
                is_display: true,
            },
            RawBlock::Mermaid("graph TD;".into()),
            RawBlock::Stem {
                kind: StemKind::Matter,
                code: "{}".into(),
            },
            RawBlock::InteractiveUi {
                html_code: "<html></html>".into(),
                title: String::new(),
                entry: "index.html".into(),
                files: vec![
                    ("index.html".into(), "<html></html>".into()),
                    ("style.css".into(), "body {}".into()),
                ],
                site_path: String::new(),
                complete: false,
            },
            RawBlock::MemoryChip {
                body: "note".into(),
                complete: true,
            },
            RawBlock::Image {
                alt: "alt".into(),
                url: "https://example.com/a.png".into(),
            },
            RawBlock::Video {
                alt: "clip".into(),
                url: "https://example.com/a.mp4".into(),
            },
            RawBlock::YouTubeVideo {
                video_id: "dQw4w9WgXcQ".into(),
                original_url: "https://youtu.be/dQw4w9WgXcQ".into(),
                title: Some("title".into()),
                custom_thumbnail_url: None,
            },
            RawBlock::Details {
                summary: "Summary".into(),
                body: "body".into(),
                default_open: true,
            },
            RawBlock::Table(TableBlock {
                headers: vec!["a".into(), "b".into()],
                rows: vec![
                    vec!["1".into(), "2".into()],
                    vec![String::new(), "x".into()],
                ],
                alignments: vec![TableAlignment::Left, TableAlignment::Right],
            }),
            RawBlock::HorizontalRule,
        ]
    }

    #[test]
    fn round_trip_every_variant() {
        let blocks = all_blocks();
        let bytes = encode_blocks(&blocks);
        assert_eq!(decode_blocks(&bytes), Some(blocks));
    }

    #[test]
    fn empty_list_is_magic_and_zero_count() {
        let bytes = encode_blocks(&[]);
        assert_eq!(bytes, vec![0x01, 0x44, 0x4D, 0x4B, 0, 0, 0, 0]);
        assert_eq!(decode_blocks(&bytes), Some(Vec::new()));
    }

    #[test]
    fn layout_is_little_endian() {
        let bytes = encode_blocks(&[RawBlock::Paragraph("hi".into())]);
        assert_eq!(
            bytes,
            vec![
                0x01,
                0x44,
                0x4D,
                0x4B, // magic 0x4B4D4401
                1,
                0,
                0,
                0, // one block
                TAG_PARAGRAPH,
                2,
                0,
                0,
                0,
                b'h',
                b'i', // string length + UTF-8
            ]
        );
    }

    #[test]
    fn bad_magic_and_truncation_are_rejected() {
        assert_eq!(decode_blocks(&[0, 0, 0, 0]), None);
        let mut bytes = encode_blocks(&all_blocks());
        bytes.pop();
        assert_eq!(decode_blocks(&bytes), None);
    }

    #[test]
    fn utf8_is_byte_length() {
        let block = RawBlock::Paragraph("héllo ✓".into());
        let bytes = encode_blocks(&[block.clone()]);
        // 4 magic + 4 count + 1 tag + 4 length + 10 UTF-8 bytes
        assert_eq!(bytes.len(), 4 + 4 + 1 + 4 + "héllo ✓".len());
        assert_eq!(decode_blocks(&bytes), Some(vec![block]));
    }

    #[test]
    fn encoding_is_deterministic() {
        let blocks = all_blocks();
        assert_eq!(encode_blocks(&blocks), encode_blocks(&blocks));
        assert_eq!(encode_blocks(&[]), encode_blocks(&[]));
    }
}
