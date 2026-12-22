//! Rust port of the Markdown block parser in `MarkdownContent.kt` (`parseMarkdownBlocks`).
//!
//! The Kotlin implementation stays the source of truth and the fallback; this crate mirrors it branch by branch so
//! the native path and the Kotlin path produce the same blocks. Localized defaults (the details summary, the
//! "thinking" thought, the interactive app title, the YouTube title, table column names) are emitted empty here and
//! filled in by the Kotlin bridge, which owns the `L` strings. Tool call cards are emitted as [`RawBlock::AgentToolRef`]
//! because resolving them needs the chat's `toolCalls` list, which lives on the Kotlin side.

use regex::Regex;
use std::collections::HashMap;
use std::sync::OnceLock;

// ---------------------------------------------------------------------------------------------------------------
// Regexes (the Kotlin ones, translated: Java's \s and \d are ASCII, so @W@ / @D@ stand for those classes)
// ---------------------------------------------------------------------------------------------------------------

// Java's \s and \d are ASCII without UNICODE_CHARACTER_CLASS, so Unicode matching is disabled here:
// NBSP and non-ASCII digits must classify exactly like MarkdownContent.kt. @WC@ lands inside a character
// class, where a (?-u:...) group is not allowed, so it is the explicit ASCII whitespace set instead.
const JWS: &str = r"(?-u:\s)";
const JWC: &str = r" \t\n\x0B\x0C\r";
const JD: &str = r"(?-u:\d)";

/// `<details>` trailing text is parsed recursively; a line of hundreds of tags would exhaust the stack.
const MAX_DETAILS_DEPTH: usize = 32;
/// A table pads every row to the header's column count; a wide header times many rows would exhaust memory.
const MAX_TABLE_CELLS: usize = 50_000;

fn rx(pattern: &str) -> Regex {
    let pattern = pattern
        .replace("@WC@", JWC)
        .replace("@W@", JWS)
        .replace("@D@", JD);
    // A bad static pattern is a programming error, but it must not abort the process (and a panic inside the
    // OnceLock would repeat on every call): fall back to a regex that never matches.
    Regex::new(&pattern).unwrap_or_else(|_| Regex::new(r"[^\s\S]").expect("fallback regex is valid"))
}

macro_rules! lazy_re {
    ($name:ident, $pat:expr) => {
        fn $name() -> &'static Regex {
            static CELL: OnceLock<Regex> = OnceLock::new();
            CELL.get_or_init(|| rx($pat))
        }
    };
}

// Structured agent markers.
lazy_re!(
    thought_comment_start,
    r#"(?i)^<!--@W@*thought(?:[:@W@]+(streaming))?(?:[:@W@]+(?:duration=)?["']?([0-9]+)["']?)?@W@*-->$"#
);
lazy_re!(
    thought_comment_inline,
    r#"(?i)^<!--@W@*thought(?:[:@W@]+(streaming))?(?:[:@W@]+(?:duration=)?["']?([0-9]+)["']?)?@W@*-->([\s\S]*?)<!--@W@*/thought@W@*-->$"#
);
lazy_re!(thought_comment_end, r"(?i)^<!--@W@*/thought@W@*-->$");
lazy_re!(
    thought_tag_start,
    r#"(?i)^<thought(?:[:@W@]+(streaming))?(?:[:@W@]+(?:duration=)?["']?([0-9]+)["']?)?>"#
);
lazy_re!(thought_tag_end, r"(?i)</thought>$");
lazy_re!(thought_duration, r"(?i)(?:duration=|:)([0-9]+)");
lazy_re!(
    error_comment_start,
    r#"(?i)^<!--@W@*error(?:[:@W@]+([a-zA-Z0-9_-]+))?@W@*-->$"#
);
lazy_re!(
    error_comment_inline,
    r#"(?i)^<!--@W@*error(?:[:@W@]+([a-zA-Z0-9_-]+))?@W@*-->([\s\S]*?)<!--@W@*/error@W@*-->$"#
);
lazy_re!(error_comment_end, r"(?i)^<!--@W@*/error@W@*-->$");
lazy_re!(
    error_tag_start,
    r#"(?i)^<error(?:[:@W@]+([a-zA-Z0-9_-]+))?>"#
);
lazy_re!(error_tag_end, r"(?i)</error>$");

// Tool call markers.
lazy_re!(tool_marker, r"^<!--@W@*tool_call:([a-zA-Z0-9_-]+)@W@*-->$");
lazy_re!(
    unified_tool,
    r#"(?i)<tool_call@W@+name=["']?([a-zA-Z0-9_-]+)["']?@W@*>([\s\S]*?)</tool_call>"#
);
lazy_re!(
    choice,
    r"<(ask_choices|user_choice)>([\s\S]*?)</(ask_choices|user_choice)>"
);
lazy_re!(exec_cmd, r"<execute_command>([\s\S]*?)</execute_command>");
lazy_re!(web_search, r"<web_search>([\s\S]*?)</web_search>");
lazy_re!(read_url, r"<read_url>([\s\S]*?)</read_url>");

// HTML video.
lazy_re!(video_open_tag, r"(?i)<video\b[^>]*>");
lazy_re!(source_tag, r"(?i)<source\b[^>]*>");
lazy_re!(html_src_attr, r#"(?i)\bsrc@W@*=@W@*["']([^"']+)["']"#);
lazy_re!(
    html_title_attr,
    r#"(?i)\b(title|aria-label)@W@*=@W@*["']([^"']*)["']"#
);

// Media lines.
lazy_re!(
    linked_image_line,
    r"(?i)^@W@*\[!\[(.*?)\]\((.*?)\)\]\((.*?)\)@W@*$"
);
lazy_re!(
    video_line,
    r"(?i)^@W@*!\[(.*?)\]\(([^@WC@)]+\.(?:mp4|webm|mov|m4v|3gp|m3u8)(?:\?[^@WC@)]*)?)\)@W@*$"
);
lazy_re!(
    image_url_line,
    r"(?i)^@W@*!\[(.*?)\]\(((?:https?://|file://|content://|data:image/)[^@WC@)]+)\)@W@*$"
);
lazy_re!(
    image_path_line,
    r"(?i)^@W@*!\[(.*?)\]\(([^@WC@)]+\.(?:png|jpe?g|webp|gif|svg)(?:\?[^@WC@)]*)?)\)@W@*$"
);
lazy_re!(
    youtube_extract,
    r"(?i)(?:https?://)?(?:www\.|m\.)?(?:youtube\.com/(?:watch\?(?:.*&)?v=|embed/|v/|shorts/)|youtu\.be/|img\.youtube\.com/vi/)([a-zA-Z0-9_-]{11})"
);

// Block line patterns.
lazy_re!(header_line, r"^(#{1,6})@W@+(.*)");
lazy_re!(task_line, r"^[-*]@W@+\[([ xX])\]@W@+.*");
lazy_re!(task_parts, r"^[-*]@W@+\[([ xX])\]@W@+(.*)");
lazy_re!(
    alert_tag,
    r"(?i)^\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION|SUCCESS|INFO)\](.*)"
);
lazy_re!(
    alert_line,
    r"(?i)^\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION|SUCCESS|INFO)\](@W@+.*)?$"
);
lazy_re!(list_item_line, r"^[-*]@W@+.*");
lazy_re!(numbered_line, r"^@D@+\.@W@+.*");
lazy_re!(numbered_parts, r"^(@D@+\.)@W@+(.*)");

// Footnotes and details.
lazy_re!(footnote_def, r"^\[\^([^\]@WC@]+)\]:@W@?(.*)$");
lazy_re!(footnote_ref, r"\[\^([^\]@WC@]+)\]");
lazy_re!(details_open_tag, r"(?i)^@W@*<details(@W@[^>]*)?>");
lazy_re!(details_tag, r"(?i)<(/?)details(@W@[^>]*)?>");
lazy_re!(details_open_attr, r"(?i)(^|@W@)open(@W@|=|$)");
lazy_re!(
    summary_block,
    r"(?i)^<summary(?:@W@[^>]*)?>([\s\S]*?)</summary>"
);
lazy_re!(summary_line, r"(?i)^<summary(?:@W@[^>]*)?>(.*)");
lazy_re!(inline_html_tag, r"</?[a-zA-Z][^>]*>");
lazy_re!(summary_spaces, r"@W@+");
lazy_re!(table_sep_cell, r"^:?-+:?$");

// ---------------------------------------------------------------------------------------------------------------
// Kotlin string semantics
// ---------------------------------------------------------------------------------------------------------------

/// Kotlin's `Char.isWhitespace()` (`Character.isWhitespace(c) || Character.isSpaceChar(c)`):
/// includes Unicode `Zs` spaces (`U+00A0`, `U+2007`, `U+202F`), excludes `U+0085` and `U+180E`.
fn is_kws(c: char) -> bool {
    match c {
        '\t' | '\n' | '\u{0B}' | '\u{0C}' | '\r' | '\u{1C}'..='\u{1F}' => true,
        '\u{85}' | '\u{180E}' => false,
        c => c.is_whitespace(),
    }
}

fn ktrim(s: &str) -> &str {
    s.trim_matches(is_kws)
}

fn ktrim_start(s: &str) -> &str {
    s.trim_start_matches(is_kws)
}

fn ktrim_end(s: &str) -> &str {
    s.trim_end_matches(is_kws)
}

fn is_kblank(s: &str) -> bool {
    s.chars().all(is_kws)
}

/// Kotlin's `CharSequence.lines()`: split on CRLF, LF or CR, keeping a trailing empty line.
pub fn kotlin_lines(text: &str) -> Vec<&str> {
    let mut out = Vec::new();
    let bytes = text.as_bytes();
    let mut start = 0usize;
    let mut i = 0usize;
    while i < bytes.len() {
        match bytes[i] {
            b'\r' => {
                out.push(&text[start..i]);
                i += if i + 1 < bytes.len() && bytes[i + 1] == b'\n' {
                    2
                } else {
                    1
                };
                start = i;
            }
            b'\n' => {
                out.push(&text[start..i]);
                i += 1;
                start = i;
            }
            _ => i += 1,
        }
    }
    out.push(&text[start..]);
    out
}

fn eq_ic(a: &str, b: &str) -> bool {
    a.to_lowercase() == b.to_lowercase()
}

fn contains_ic(haystack: &str, needle: &str) -> bool {
    haystack.to_lowercase().contains(&needle.to_lowercase())
}

fn starts_with_ic(s: &str, prefix: &str) -> bool {
    let mut chars = s.chars();
    for p in prefix.chars() {
        match chars.next() {
            Some(c) if c.eq_ignore_ascii_case(&p) => {}
            _ => return false,
        }
    }
    true
}

fn ends_with_ic(s: &str, suffix: &str) -> bool {
    let mut chars = s.chars().rev();
    for p in suffix.chars().rev() {
        match chars.next() {
            Some(c) if c.eq_ignore_ascii_case(&p) => {}
            _ => return false,
        }
    }
    true
}

// ---------------------------------------------------------------------------------------------------------------
// Block types (the Kotlin `MarkdownBlock` variants, minus the ones resolved in Kotlin)
// ---------------------------------------------------------------------------------------------------------------

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum AlertType {
    Note,
    Tip,
    Important,
    Warning,
    Caution,
    Success,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TableAlignment {
    Left,
    Center,
    Right,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum StemKind {
    Smiles,
    FunctionPlot,
    JsxGraph,
    Matter,
    Tikz,
}

impl StemKind {
    pub fn from_lang(lang: &str) -> Option<StemKind> {
        match ktrim(lang).to_lowercase().as_str() {
            "smiles" => Some(StemKind::Smiles),
            "functionplot" | "function-plot" | "function_plot" => Some(StemKind::FunctionPlot),
            "jsxgraph" => Some(StemKind::JsxGraph),
            "matter" | "matterjs" | "matter-js" | "matter.js" => Some(StemKind::Matter),
            "tikz" | "circuitikz" | "tikzpicture" => Some(StemKind::Tikz),
            _ => None,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ToolRefKind {
    /// `<!-- tool_call:ID -->`
    Marker,
    /// `<tool_call name="...">payload</tool_call>`
    Unified,
    /// `<ask_choices>` / `<user_choice>` JSON
    Choice,
    /// `<execute_command>...`
    ExecCmd,
    /// `<web_search>...`
    WebSearch,
    /// `<read_url>...`
    ReadUrl,
}

/// A tool card the Kotlin bridge resolves against the chat's tool calls (see `NativeMarkdown.parseBlocks`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ToolRef {
    pub kind: ToolRefKind,
    pub name: String,
    pub command: String,
    /// False inside a nested parse (text after `</details>`), whose Kotlin recursion gets no tool calls.
    pub resolve: bool,
    /// Parse invocation path: empty for the top-level parse, `[1]` for its first nested parse, `[1, 2]` for the second
    /// nested parse inside that one. Each invocation has its own handled-ids set, like each Kotlin recursion.
    pub path: Vec<u32>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TableBlock {
    pub headers: Vec<String>,
    pub rows: Vec<Vec<String>>,
    pub alignments: Vec<TableAlignment>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum RawBlock {
    Paragraph(String),
    Alert {
        alert_type: AlertType,
        title: Option<String>,
        text: String,
    },
    /// The error payload text; Kotlin turns it into `MarkdownBlock.AgentError` (`parseErrorPayloadToBlock`).
    AgentErrorRaw(String),
    AgentToolRef(ToolRef),
    AgentThought {
        thought: String,
        duration_ms: Option<i64>,
        is_streaming: bool,
    },
    Header {
        level: i32,
        text: String,
    },
    Bullet {
        indent: i32,
        text: String,
    },
    Numbered {
        number: String,
        text: String,
    },
    Task {
        checked: bool,
        text: String,
    },
    Blockquote(String),
    Code {
        language: String,
        code: String,
    },
    Math {
        latex: String,
        is_display: bool,
    },
    Mermaid(String),
    Stem {
        kind: StemKind,
        code: String,
    },
    InteractiveUi {
        html_code: String,
        /// Empty when the default (`L.components.markdown.interactiveApp`) applies.
        title: String,
        entry: String,
        files: Vec<(String, String)>,
        site_path: String,
        complete: bool,
    },
    MemoryChip {
        body: String,
        complete: bool,
    },
    Image {
        alt: String,
        url: String,
    },
    Video {
        alt: String,
        url: String,
    },
    YouTubeVideo {
        video_id: String,
        original_url: String,
        /// None when the default (`L.components.markdown.youtubeVideo`) applies.
        title: Option<String>,
        custom_thumbnail_url: Option<String>,
    },
    Details {
        summary: String,
        body: String,
        default_open: bool,
    },
    Table(TableBlock),
    HorizontalRule,
}

// ---------------------------------------------------------------------------------------------------------------
// Fences and footnotes
// ---------------------------------------------------------------------------------------------------------------

/// Length of the backtick fence starting `line` (3 or more), or None when the line does not open one.
fn fence_length(line: &str) -> Option<usize> {
    let n = ktrim_start(line).chars().take_while(|&c| c == '`').count();
    if n >= 3 {
        Some(n)
    } else {
        None
    }
}

/// A line that closes a fence opened with `opener_length` backticks: backticks only, same length or longer.
fn is_fence_close(line: &str, opener_length: usize) -> bool {
    let trimmed = ktrim_end(ktrim_start(line));
    trimmed.chars().count() >= opener_length && trimmed.chars().all(|c| c == '`')
}

/// True when `lines` end inside an open code fence (an app file may still be arriving).
fn has_open_fence(lines: &[&str]) -> bool {
    let mut opener = 0usize;
    for line in lines {
        if opener == 0 {
            opener = fence_length(line).unwrap_or(0);
        } else if is_fence_close(line, opener) {
            opener = 0;
        }
    }
    opener > 0
}

const SUPERSCRIPT_DIGITS: [char; 10] = ['⁰', '¹', '²', '³', '⁴', '⁵', '⁶', '⁷', '⁸', '⁹'];

/// Markdown footnotes: definitions leave the text, references become superscript numbers, definitions follow at
/// the end as a numbered list under a rule. Code fences are left alone; text without definitions is unchanged.
pub fn resolve_footnotes(text: &str) -> String {
    if !text.contains("[^") {
        return text.to_string();
    }
    let mut defs: Vec<(String, String)> = Vec::new();
    let mut def_index: HashMap<String, usize> = HashMap::new();
    let mut body: Vec<&str> = Vec::new();
    let mut fence_opener = 0usize;
    let mut current: Option<usize> = None;
    for line in kotlin_lines(text) {
        let fence = fence_length(line);
        if fence_opener > 0 || fence.is_some() {
            if fence_opener == 0 {
                fence_opener = fence.unwrap_or(0);
            } else if is_fence_close(line, fence_opener) {
                fence_opener = 0;
            }
            current = None;
            body.push(line);
            continue;
        }
        if let Some(c) = footnote_def().captures(line) {
            let label = c[1].to_string();
            let value = ktrim(&c[2]).to_string();
            let index = if let Some(&index) = def_index.get(&label) {
                defs[index].1 = value;
                index
            } else {
                defs.push((label.clone(), value));
                let index = defs.len() - 1;
                def_index.insert(label, index);
                index
            };
            current = Some(index);
            continue;
        }
        if let Some(index) = current {
            if !is_kblank(line) && (line.starts_with("    ") || line.starts_with('\t')) {
                defs[index].1.push(' ');
                defs[index].1.push_str(ktrim(line));
                continue;
            }
        }
        current = None;
        body.push(line);
    }
    if defs.is_empty() {
        return text.to_string();
    }
    let mut order: Vec<String> = Vec::new();
    fence_opener = 0;
    let out: Vec<String> = body
        .iter()
        .map(|line| {
            let fence = fence_length(line);
            if fence_opener == 0 && fence.is_some() {
                fence_opener = fence.unwrap();
                (*line).to_string()
            } else if fence_opener > 0 {
                if is_fence_close(line, fence_opener) {
                    fence_opener = 0;
                }
                (*line).to_string()
            } else {
                replace_footnote_refs(line, &mut order, &def_index)
            }
        })
        .collect();
    for (label, _) in &defs {
        if !order.contains(label) {
            order.push(label.clone());
        }
    }
    let mut result = ktrim_end(&out.join("\n")).to_string();
    result.push_str("\n\n---\n\n");
    let defs_list = order
        .iter()
        .enumerate()
        .map(|(n, label)| format!("{}. {}", n + 1, defs[def_index[label]].1))
        .collect::<Vec<_>>()
        .join("\n");
    result.push_str(&defs_list);
    result
}

fn replace_footnote_refs(
    line: &str,
    order: &mut Vec<String>,
    def_index: &HashMap<String, usize>,
) -> String {
    let mut out = String::new();
    let mut last = 0usize;
    for c in footnote_ref().captures_iter(line) {
        let m = c.get(0).unwrap();
        // (?!:) - a definition `[^x]:` is not a reference
        if line[m.end()..].starts_with(':') {
            continue;
        }
        let label = c.get(1).unwrap().as_str();
        let Some(&_def) = def_index.get(label) else {
            continue;
        };
        out.push_str(&line[last..m.start()]);
        if !order.iter().any(|o| o == label) {
            order.push(label.to_string());
        }
        let number = order.iter().position(|o| o == label).unwrap() + 1;
        for digit in number.to_string().chars() {
            out.push(SUPERSCRIPT_DIGITS[digit.to_digit(10).unwrap() as usize]);
        }
        last = m.end();
    }
    out.push_str(&line[last..]);
    out
}

// ---------------------------------------------------------------------------------------------------------------
// <details>
// ---------------------------------------------------------------------------------------------------------------

pub struct DetailsParse {
    pub block: RawBlock,
    pub next: usize,
    pub trailing: String,
}

/// `s` with the text inside `inline code` blanked, plus a map from masked byte offset to original byte offset.
fn masked_with_offsets(s: &str) -> (String, Vec<(usize, usize)>) {
    let mut masked = String::with_capacity(s.len());
    let mut map: Vec<(usize, usize)> = Vec::new();
    let mut in_code = false;
    for (original, ch) in s.char_indices() {
        map.push((masked.len(), original));
        if ch == '`' {
            in_code = !in_code;
            masked.push('`');
        } else if in_code {
            masked.push(' ');
        } else {
            masked.push(ch);
        }
    }
    map.push((masked.len(), s.len()));
    (masked, map)
}

fn original_offset(map: &[(usize, usize)], masked_offset: usize) -> usize {
    match map.binary_search_by_key(&masked_offset, |&(masked, _)| masked) {
        Ok(index) => map[index].1,
        Err(index) => map.get(index).map(|&(_, original)| original).unwrap_or(0),
    }
}

/// The `<details>` block opening at `lines[start]`, the line after it and text that followed `</details>`.
/// None when `start` is past the end of `lines`.
pub fn parse_details_at(lines: &[&str], start: usize) -> Option<DetailsParse> {
    let first = lines.get(start)?;
    let open = details_open_tag().captures(first);
    let default_open = open
        .as_ref()
        .and_then(|c| c.get(1))
        .map(|g| details_open_attr().is_match(g.as_str()))
        .unwrap_or(false);
    let mut inner: Vec<String> = Vec::new();
    let mut depth = 1i32;
    let mut fence_opener = 0usize;
    let mut trailing = String::new();
    let mut i = start;
    let mut segment = match open {
        Some(c) => first[c.get(0).unwrap().end()..].to_string(),
        None => first.to_string(),
    };
    loop {
        let fence = fence_length(&segment);
        if fence_opener > 0 || fence.is_some() {
            if fence_opener == 0 {
                fence_opener = fence.unwrap_or(0);
            } else if is_fence_close(&segment, fence_opener) {
                fence_opener = 0;
            }
            inner.push(segment.clone());
        } else {
            let (masked, map) = masked_with_offsets(&segment);
            let mut cut: Option<usize> = None;
            for c in details_tag().captures_iter(&masked) {
                let whole = c.get(0).unwrap();
                if c.get(1).unwrap().as_str().is_empty() {
                    depth += 1;
                } else {
                    depth -= 1;
                }
                if depth == 0 {
                    cut = Some(original_offset(&map, whole.start()));
                    trailing = segment[original_offset(&map, whole.end())..].to_string();
                    break;
                }
            }
            if let Some(cut) = cut {
                inner.push(segment[..cut].to_string());
                i += 1;
                break;
            }
            inner.push(segment.clone());
        }
        i += 1;
        if i >= lines.len() {
            break;
        }
        segment = lines[i].to_string();
    }
    let mut body = ktrim_start(&inner.join("\n")).to_string();
    // "" means the default summary (L.common.details), filled by the Kotlin bridge.
    let mut summary = String::new();
    if let Some(c) = summary_block().captures(&body) {
        summary = c[1].to_string();
        body = body[c.get(0).unwrap().end()..].to_string();
    } else {
        let first_line = body.split('\n').next().unwrap_or("");
        if let Some(c) = summary_line().captures(first_line) {
            summary = c[1].to_string();
            body = match body.split_once('\n') {
                Some((_, rest)) => rest.to_string(),
                None => String::new(),
            };
        }
    }
    let summary = inline_html_tag().replace_all(&summary, "").to_string();
    let summary = summary_spaces().replace_all(&summary, " ").to_string();
    let summary = ktrim(&summary);
    let summary = if is_kblank(summary) {
        String::new()
    } else {
        summary.to_string()
    };
    Some(DetailsParse {
        block: RawBlock::Details {
            summary,
            body: ktrim(&body).to_string(),
            default_open,
        },
        next: i,
        trailing,
    })
}

// ---------------------------------------------------------------------------------------------------------------
// Tables
// ---------------------------------------------------------------------------------------------------------------

fn split_table_row(line: &str) -> Vec<String> {
    let mut trimmed = ktrim(line);
    if let Some(rest) = trimmed.strip_prefix('|') {
        trimmed = rest;
    }
    if trimmed.ends_with('|') && !trimmed.ends_with("\\|") {
        trimmed = &trimmed[..trimmed.len() - 1];
    }
    let safe_line = trimmed.replace("\\|", "\u{0}");
    safe_line
        .split('|')
        .map(|cell| ktrim(&cell.replace('\u{0}', "|")).to_string())
        .collect()
}

fn parse_table(lines: &[&str], start: usize) -> Option<(TableBlock, usize)> {
    if start + 1 >= lines.len() {
        return None;
    }
    let header_line = ktrim(lines[start]);
    let sep_line = ktrim(lines[start + 1]);
    if !header_line.contains('|') || !sep_line.contains('|') {
        return None;
    }
    let sep_cells = split_table_row(sep_line);
    if sep_cells.is_empty()
        || !sep_cells
            .iter()
            .all(|cell| table_sep_cell().is_match(&cell.replace(' ', "")))
    {
        return None;
    }
    let raw_headers = split_table_row(header_line);
    let alignments: Vec<TableAlignment> = sep_cells
        .iter()
        .map(|cell| {
            let clean = cell.replace(' ', "");
            let left = clean.starts_with(':');
            let right = clean.ends_with(':');
            if left && right {
                TableAlignment::Center
            } else if right {
                TableAlignment::Right
            } else {
                TableAlignment::Left
            }
        })
        .collect();
    let num_cols = raw_headers.len().max(sep_cells.len());
    if num_cols > MAX_TABLE_CELLS {
        return None;
    }
    // raw_headers is never empty in practice (Kotlin's split always returns a cell); no localized column names here.
    let mut headers = raw_headers;
    headers.resize(num_cols, String::new());
    headers.truncate(num_cols);
    let mut normalized_alignments = alignments;
    normalized_alignments.resize(num_cols, TableAlignment::Left);
    normalized_alignments.truncate(num_cols);

    let mut rows: Vec<Vec<String>> = Vec::new();
    let mut current = start + 2;
    let mut expanded_cells = num_cols;
    while current < lines.len() {
        let row_line = ktrim(lines[current]);
        if is_kblank(row_line) || !row_line.contains('|') {
            break;
        }
        let mut cells = split_table_row(row_line);
        if cells.is_empty() {
            break;
        }
        // Count before padding: a wide header makes every short row num_cols long.
        if expanded_cells.saturating_add(num_cols) > MAX_TABLE_CELLS {
            return None;
        }
        expanded_cells += num_cols;
        cells.resize(num_cols, String::new());
        cells.truncate(num_cols);
        rows.push(cells);
        current += 1;
    }
    Some((
        TableBlock {
            headers,
            rows,
            alignments: normalized_alignments,
        },
        current,
    ))
}

// ---------------------------------------------------------------------------------------------------------------
// App files
// ---------------------------------------------------------------------------------------------------------------

fn is_app_lang(lang: &str) -> bool {
    matches!(
        lang.to_lowercase().as_str(),
        "interactive_ui"
            | "interactive_app"
            | "html_app"
            | "canvas_app"
            | "widget"
            | "ui"
            | "mini_app"
    )
}

/// A file name after ```lang: - a relative path inside the app (no "..", no hidden parts), or None.
fn app_file_path(raw: &str) -> Option<String> {
    let mut p = ktrim(raw);
    if let Some(rest) = p.strip_prefix("./") {
        p = rest;
    }
    p = p.trim_start_matches('/');
    if p.is_empty() || p.encode_utf16().count() > 200 {
        return None;
    }
    if p.chars()
        .any(|c| is_kws(c) || c == '\\' || c == '?' || c == '#')
    {
        return None;
    }
    if p.split('/')
        .any(|part| part.is_empty() || part.starts_with('.'))
    {
        return None;
    }
    Some(p.to_string())
}

/// A multi-file app: the other file blocks of a message join the first named ```html_app:<entry> block.
fn group_app_files(blocks: Vec<RawBlock>, lines: &[&str]) -> Vec<RawBlock> {
    let app_index = blocks.iter().position(|block| {
        matches!(block, RawBlock::InteractiveUi { entry, site_path, .. } if !entry.is_empty() && site_path.is_empty())
    });
    let Some(app_index) = app_index else {
        return blocks;
    };
    let app = match &blocks[app_index] {
        RawBlock::InteractiveUi {
            html_code,
            entry,
            complete,
            ..
        } => (html_code.clone(), entry.clone(), *complete),
        _ => unreachable!(),
    };
    let mut files: Vec<(String, String)> = vec![(app.1.clone(), app.0.clone())];
    let mut out: Vec<RawBlock> = Vec::with_capacity(blocks.len());
    let mut app_at = 0usize;
    for (index, block) in blocks.into_iter().enumerate() {
        if index == app_index {
            app_at = out.len();
            continue;
        }
        let named = match &block {
            RawBlock::Code { language, code } if language.contains(':') => {
                let after = language.split_once(':').map(|(_, rest)| rest).unwrap_or("");
                app_file_path(after).map(|path| (path, ktrim_end(code).to_string()))
            }
            RawBlock::InteractiveUi {
                entry,
                html_code,
                site_path,
                ..
            } if !entry.is_empty() && site_path.is_empty() => {
                Some((entry.clone(), html_code.clone()))
            }
            _ => None,
        };
        match named {
            Some((name, content)) => {
                if !files.iter().any(|(existing, _)| existing == &name) {
                    files.push((name, content));
                }
            }
            None => out.push(block),
        }
    }
    let streaming = has_open_fence(lines);
    out.insert(
        app_at,
        RawBlock::InteractiveUi {
            html_code: app.0,
            title: String::new(),
            entry: app.1,
            files,
            site_path: String::new(),
            complete: app.2 && !streaming,
        },
    );
    out
}

// ---------------------------------------------------------------------------------------------------------------
// Main parser
// ---------------------------------------------------------------------------------------------------------------

fn alert_type(tag: &str) -> AlertType {
    match tag {
        "TIP" => AlertType::Tip,
        "IMPORTANT" => AlertType::Important,
        "WARNING" => AlertType::Warning,
        "CAUTION" => AlertType::Caution,
        "SUCCESS" => AlertType::Success,
        _ => AlertType::Note,
    }
}

fn extract_youtube_video_id(url: &str) -> Option<String> {
    youtube_extract().captures(url).map(|c| c[1].to_string())
}

/// Parses a chat reply into blocks. Mirrors `parseMarkdownBlocks` in `MarkdownContent.kt`.
pub fn parse_markdown_blocks(text: &str) -> Vec<RawBlock> {
    parse_markdown_blocks_in_scope(text, &[])
}

fn parse_markdown_blocks_in_scope(text: &str, path: &[u32]) -> Vec<RawBlock> {
    let mut result: Vec<RawBlock> = Vec::new();
    let resolved = resolve_footnotes(text);
    let lines = kotlin_lines(&resolved);
    let mut i = 0usize;
    // Nested parses of this invocation (`</details>` trailing text) are numbered in order.
    let mut child_index = 0u32;

    while i < lines.len() {
        let line = lines[i];

        // Fast-path for tool tags, errors and thoughts.
        if line.contains('<') {
            let trimmed_line = ktrim(line);

            // Structured Agent Error Block <!-- error -->...<!-- /error --> or <error>...</error>
            if trimmed_line.starts_with("<!--") && contains_ic(trimmed_line, "error") {
                if let Some(m) = error_comment_inline().captures(trimmed_line) {
                    let raw = ktrim(&m[2]);
                    if !is_kblank(raw) {
                        result.push(RawBlock::AgentErrorRaw(raw.to_string()));
                    }
                    i += 1;
                    continue;
                }
            }
            let error_comment_match = if trimmed_line.starts_with("<!--")
                && contains_ic(trimmed_line, "error")
            {
                error_comment_start().captures(trimmed_line)
            } else {
                None
            };
            let error_tag_match = if error_comment_match.is_none()
                && trimmed_line.len() >= 6
                && trimmed_line.as_bytes()[..6].eq_ignore_ascii_case(b"<error")
            {
                error_tag_start().captures(trimmed_line)
            } else {
                None
            };
            if error_comment_match.is_some() || error_tag_match.is_some() {
                let is_comment_error = error_comment_match.is_some();
                if !is_comment_error && error_tag_end().is_match(trimmed_line) {
                    let without_start = error_tag_start().replace(trimmed_line, "");
                    let without_end = error_tag_end().replace(&without_start, "");
                    let raw = ktrim(&without_end);
                    if !is_kblank(raw) {
                        result.push(RawBlock::AgentErrorRaw(raw.to_string()));
                    }
                    i += 1;
                    continue;
                }
                let mut error_lines: Vec<String> = Vec::new();
                if !is_comment_error {
                    let first = error_tag_start().replace(trimmed_line, "");
                    let first = ktrim(&first);
                    if !is_kblank(first) {
                        error_lines.push(first.to_string());
                    }
                }
                i += 1;
                let mut fence_opener: i32 = 0;
                while i < lines.len() {
                    let curr = lines[i];
                    let curr_trimmed = ktrim(curr);
                    if fence_opener == 0 {
                        if let Some(ticks) = fence_length(curr) {
                            fence_opener = ticks as i32;
                            error_lines.push(curr.to_string());
                            i += 1;
                            continue;
                        }
                        if curr_trimmed.starts_with("~~~") {
                            fence_opener = -1;
                            error_lines.push(curr.to_string());
                            i += 1;
                            continue;
                        }
                        if is_comment_error && error_comment_end().is_match(curr_trimmed) {
                            i += 1;
                            break;
                        }
                        if !is_comment_error && error_tag_end().is_match(curr_trimmed) {
                            let end_content = error_tag_end().replace(curr_trimmed, "");
                            let end_content = ktrim(&end_content);
                            if !is_kblank(end_content) {
                                error_lines.push(end_content.to_string());
                            }
                            i += 1;
                            break;
                        }
                    } else if fence_opener > 0 && is_fence_close(curr, fence_opener as usize) {
                        fence_opener = 0;
                    } else if fence_opener < 0 && curr_trimmed.starts_with("~~~") {
                        fence_opener = 0;
                    }
                    error_lines.push(curr.to_string());
                    i += 1;
                }
                let payload = ktrim(&error_lines.join("\n")).to_string();
                if !is_kblank(&payload) {
                    result.push(RawBlock::AgentErrorRaw(payload));
                }
                continue;
            }

            // Sequential Agent Thought Block <!-- thought -->...<!-- /thought --> or <thought>
            if trimmed_line.starts_with("<!--") && contains_ic(trimmed_line, "thought") {
                if let Some(m) = thought_comment_inline().captures(trimmed_line) {
                    let explicit_streaming = contains_ic(trimmed_line, ":streaming")
                        || contains_ic(trimmed_line, " streaming");
                    let duration_ms = thought_duration()
                        .captures(trimmed_line)
                        .and_then(|c| c.get(1))
                        .and_then(|g| g.as_str().parse::<i64>().ok())
                        .or_else(|| m.get(2).and_then(|g| g.as_str().parse::<i64>().ok()));
                    let raw = ktrim(&m[3]);
                    if !is_kblank(raw) {
                        result.push(RawBlock::AgentThought {
                            thought: raw.to_string(),
                            duration_ms,
                            is_streaming: explicit_streaming,
                        });
                    }
                    i += 1;
                    continue;
                }
            }
            let thought_comment_match = if trimmed_line.starts_with("<!--")
                && contains_ic(trimmed_line, "thought")
            {
                thought_comment_start().captures(trimmed_line)
            } else {
                None
            };
            let thought_tag_match = if thought_comment_match.is_none()
                && trimmed_line.len() >= 8
                && trimmed_line.as_bytes()[..8].eq_ignore_ascii_case(b"<thought")
            {
                thought_tag_start().captures(trimmed_line)
            } else {
                None
            };
            let is_comment_thought = thought_comment_match.is_some();
            if let Some(m) = thought_comment_match.or(thought_tag_match) {
                let explicit_streaming = contains_ic(trimmed_line, ":streaming")
                    || contains_ic(trimmed_line, " streaming");
                let duration_ms = thought_duration()
                    .captures(trimmed_line)
                    .and_then(|c| c.get(1))
                    .and_then(|g| g.as_str().parse::<i64>().ok())
                    .or_else(|| m.get(2).and_then(|g| g.as_str().parse::<i64>().ok()));
                if !is_comment_thought && thought_tag_end().is_match(trimmed_line) {
                    let without_start = thought_tag_start().replace(trimmed_line, "");
                    let without_end = thought_tag_end().replace(&without_start, "");
                    let raw = ktrim(&without_end);
                    if !is_kblank(raw) {
                        result.push(RawBlock::AgentThought {
                            thought: raw.to_string(),
                            duration_ms,
                            is_streaming: explicit_streaming,
                        });
                    }
                    i += 1;
                    continue;
                }
                let mut thought_lines: Vec<String> = Vec::new();
                if !is_comment_thought {
                    let first = thought_tag_start().replace(trimmed_line, "");
                    let first = ktrim(&first);
                    if !is_kblank(first) {
                        thought_lines.push(first.to_string());
                    }
                }
                i += 1;
                let mut closed = false;
                let mut fence_opener: i32 = 0;
                while i < lines.len() {
                    let curr = lines[i];
                    let curr_trimmed = ktrim(curr);
                    if fence_opener == 0 {
                        if let Some(ticks) = fence_length(curr) {
                            fence_opener = ticks as i32;
                            thought_lines.push(curr.to_string());
                            i += 1;
                            continue;
                        }
                        if curr_trimmed.starts_with("~~~") {
                            fence_opener = -1;
                            thought_lines.push(curr.to_string());
                            i += 1;
                            continue;
                        }
                        if is_comment_thought && thought_comment_end().is_match(curr_trimmed) {
                            closed = true;
                            i += 1;
                            break;
                        }
                        if !is_comment_thought && thought_tag_end().is_match(curr_trimmed) {
                            let end_content = thought_tag_end().replace(curr_trimmed, "");
                            let end_content = ktrim(&end_content);
                            if !is_kblank(end_content) {
                                thought_lines.push(end_content.to_string());
                            }
                            closed = true;
                            i += 1;
                            break;
                        }
                    } else if fence_opener > 0 && is_fence_close(curr, fence_opener as usize) {
                        fence_opener = 0;
                    } else if fence_opener < 0 && curr_trimmed.starts_with("~~~") {
                        fence_opener = 0;
                    }
                    thought_lines.push(curr.to_string());
                    i += 1;
                }
                let final_thought = ktrim(&thought_lines.join("\n")).to_string();
                let streaming = explicit_streaming || !closed;
                if !is_kblank(&final_thought) {
                    result.push(RawBlock::AgentThought {
                        thought: final_thought,
                        duration_ms,
                        is_streaming: streaming,
                    });
                } else if !closed || explicit_streaming {
                    // The empty thought means L.components.markdown.thinking (filled by Kotlin).
                    result.push(RawBlock::AgentThought {
                        thought: String::new(),
                        duration_ms,
                        is_streaming: true,
                    });
                }
                continue;
            }

            // Inline Agent Tool Call Marker <!-- tool_call:ID --> or <tool_call>
            if let Some(c) = tool_marker().captures(trimmed_line) {
                result.push(RawBlock::AgentToolRef(ToolRef {
                    kind: ToolRefKind::Marker,
                    name: c[1].to_string(),
                    command: String::new(),
                    resolve: path.is_empty(),
                    path: path.to_vec(),
                }));
                i += 1;
                continue;
            }

            if let Some(c) = unified_tool().captures(line) {
                let name = ktrim(&c[1]).to_lowercase();
                let payload = ktrim(&c[2]).to_string();
                if matches!(
                    name.as_str(),
                    "interactive_ui" | "render_ui" | "create_interactive_app" | "interactive_app"
                ) {
                    result.push(RawBlock::InteractiveUi {
                        html_code: payload,
                        title: String::new(),
                        entry: String::new(),
                        files: Vec::new(),
                        site_path: String::new(),
                        complete: true,
                    });
                    i += 1;
                    continue;
                }
                result.push(RawBlock::AgentToolRef(ToolRef {
                    kind: ToolRefKind::Unified,
                    name,
                    command: payload,
                    resolve: path.is_empty(),
                    path: path.to_vec(),
                }));
                i += 1;
                continue;
            }

            if let Some(c) = choice().captures(line) {
                result.push(RawBlock::AgentToolRef(ToolRef {
                    kind: ToolRefKind::Choice,
                    name: String::new(),
                    command: ktrim(&c[2]).to_string(),
                    resolve: path.is_empty(),
                    path: path.to_vec(),
                }));
                i += 1;
                continue;
            }

            if let Some(c) = exec_cmd().captures(line) {
                result.push(RawBlock::AgentToolRef(ToolRef {
                    kind: ToolRefKind::ExecCmd,
                    name: String::new(),
                    command: ktrim(&c[1]).to_string(),
                    resolve: path.is_empty(),
                    path: path.to_vec(),
                }));
                i += 1;
                continue;
            }

            if let Some(c) = web_search().captures(line) {
                result.push(RawBlock::AgentToolRef(ToolRef {
                    kind: ToolRefKind::WebSearch,
                    name: "web_search".to_string(),
                    command: ktrim(&c[1]).to_string(),
                    resolve: path.is_empty(),
                    path: path.to_vec(),
                }));
                i += 1;
                continue;
            }

            if let Some(c) = read_url().captures(line) {
                result.push(RawBlock::AgentToolRef(ToolRef {
                    kind: ToolRefKind::ReadUrl,
                    name: "read_url".to_string(),
                    command: ktrim(&c[1]).to_string(),
                    resolve: path.is_empty(),
                    path: path.to_vec(),
                }));
                i += 1;
                continue;
            }
        }

        let trimmed_start = ktrim_start(line);

        // Warning notice / fallback error notice starting with the warning sign.
        if trimmed_start.starts_with("\u{26A0}\u{FE0F}") {
            let mut error_lines: Vec<String> = vec![trimmed_start.to_string()];
            i += 1;
            while i < lines.len()
                && !is_kblank(lines[i])
                && !lines[i].starts_with('#')
                && !lines[i].starts_with('<')
                && !lines[i].starts_with("```")
                && !lines[i].starts_with("$$")
            {
                error_lines.push(lines[i].to_string());
                i += 1;
            }
            result.push(RawBlock::AgentErrorRaw(
                ktrim(&error_lines.join("\n")).to_string(),
            ));
            continue;
        }

        // Math block starting with $$
        if trimmed_start.starts_with("$$") {
            let first = &trimmed_start[2..];
            if first.ends_with("$$") && first.len() >= 2 {
                let math = ktrim(first.strip_suffix("$$").unwrap_or(first)).to_string();
                result.push(RawBlock::Math {
                    latex: math,
                    is_display: true,
                });
                i += 1;
                continue;
            }
            let mut math_lines: Vec<String> = Vec::new();
            if !is_kblank(first) {
                math_lines.push(first.to_string());
            }
            i += 1;
            while i < lines.len() && !lines[i].contains("$$") {
                math_lines.push(lines[i].to_string());
                i += 1;
            }
            if i < lines.len() {
                let last = lines[i]
                    .split_once("$$")
                    .map(|(before, _)| before)
                    .unwrap_or(lines[i]);
                let last = ktrim(last);
                if !is_kblank(last) {
                    math_lines.push(last.to_string());
                }
            }
            result.push(RawBlock::Math {
                latex: ktrim(&math_lines.join("\n")).to_string(),
                is_display: true,
            });
            i += 1;
            continue;
        }

        // Math block starting with \[
        if trimmed_start.starts_with("\\[") {
            let first = &trimmed_start[2..];
            if first.contains("\\]") {
                let math = ktrim(
                    first
                        .split_once("\\]")
                        .map(|(before, _)| before)
                        .unwrap_or(first),
                )
                .to_string();
                result.push(RawBlock::Math {
                    latex: math,
                    is_display: true,
                });
                i += 1;
                continue;
            }
            let mut math_lines: Vec<String> = Vec::new();
            if !is_kblank(first) {
                math_lines.push(first.to_string());
            }
            i += 1;
            while i < lines.len() && !lines[i].contains("\\]") {
                math_lines.push(lines[i].to_string());
                i += 1;
            }
            if i < lines.len() {
                let last = lines[i]
                    .split_once("\\]")
                    .map(|(before, _)| before)
                    .unwrap_or(lines[i]);
                let last = ktrim(last);
                if !is_kblank(last) {
                    math_lines.push(last.to_string());
                }
            }
            result.push(RawBlock::Math {
                latex: ktrim(&math_lines.join("\n")).to_string(),
                is_display: true,
            });
            i += 1;
            continue;
        }

        // Fenced code block (math/latex/katex, memory, mermaid, STEM and app languages have their own blocks)
        if trimmed_start.starts_with("```") {
            let opener_length = trimmed_start.chars().take_while(|&c| c == '`').count();
            let lang = ktrim(&trimmed_start[opener_length..]).to_string();
            let mut code_lines: Vec<String> = Vec::new();
            i += 1;
            while i < lines.len() && !is_fence_close(lines[i], opener_length) {
                code_lines.push(lines[i].to_string());
                i += 1;
            }
            let closed = i < lines.len();
            let code = code_lines.join("\n");
            if eq_ic(&lang, "math") || eq_ic(&lang, "latex") || eq_ic(&lang, "katex") {
                result.push(RawBlock::Math {
                    latex: code,
                    is_display: true,
                });
            } else if eq_ic(&lang, "antigem-memory") {
                result.push(RawBlock::MemoryChip {
                    body: code,
                    complete: closed,
                });
            } else if eq_ic(&lang, "mermaid") {
                result.push(RawBlock::Mermaid(ktrim(&code).to_string()));
            } else if closed && StemKind::from_lang(&lang).is_some() {
                result.push(RawBlock::Stem {
                    kind: StemKind::from_lang(&lang).unwrap(),
                    code: ktrim(&code).to_string(),
                });
            } else if is_app_lang(
                lang.split_once(':')
                    .map(|(before, _)| before)
                    .unwrap_or(&lang),
            ) {
                let code = ktrim(&code).to_string();
                let entry = app_file_path(ktrim(
                    lang.split_once(':').map(|(_, after)| after).unwrap_or(""),
                ))
                .unwrap_or_default();
                let site_path = if !code.contains('\n')
                    && code.starts_with('/')
                    && (ends_with_ic(&code, ".html") || ends_with_ic(&code, ".htm"))
                {
                    code.clone()
                } else {
                    String::new()
                };
                result.push(RawBlock::InteractiveUi {
                    html_code: code,
                    title: String::new(),
                    entry,
                    files: Vec::new(),
                    site_path,
                    complete: closed,
                });
            } else {
                result.push(RawBlock::Code {
                    language: lang,
                    code,
                });
            }
            i += 1;
            continue;
        }

        // <details> and <summary> collapsible sections (nested ones stay in the body)
        if details_open_tag().is_match(line) {
            let Some(details) = parse_details_at(&lines, i) else {
                i += 1;
                continue;
            };
            result.push(details.block);
            i = details.next;
            if !is_kblank(&details.trailing) {
                // The Kotlin recursion gets no tool calls: nested refs do not resolve against the chat's list.
                if path.len() >= MAX_DETAILS_DEPTH {
                    // A pile of <details></details> on one line would otherwise recurse without end.
                    result.push(RawBlock::Paragraph(details.trailing));
                } else {
                    child_index += 1;
                    let mut child_path = path.to_vec();
                    child_path.push(child_index);
                    result.extend(parse_markdown_blocks_in_scope(
                        &details.trailing,
                        &child_path,
                    ));
                }
            }
            continue;
        }

        // HTML video: <video src="..."></video>, or <video> with <source src="..."> lines up to </video>
        if starts_with_ic(trimmed_start, "<video") {
            let mut end = i;
            while end < lines.len() && end - i < 20 && !contains_ic(lines[end], "</video>") {
                end += 1;
            }
            if end >= lines.len() || end - i >= 20 {
                end = i;
            }
            let html = lines[i..=end].join("\n");
            let open_tag = video_open_tag()
                .find(&html)
                .map(|m| m.as_str())
                .unwrap_or("");
            let src = html_src_attr()
                .captures(open_tag)
                .and_then(|c| c.get(1))
                .map(|g| g.as_str().to_string())
                .or_else(|| {
                    source_tag().find_iter(&html).find_map(|m| {
                        html_src_attr()
                            .captures(m.as_str())
                            .and_then(|c| c.get(1))
                            .map(|g| g.as_str().to_string())
                    })
                });
            if let Some(src) = src {
                if !is_kblank(&src) {
                    let title = html_title_attr()
                        .captures(open_tag)
                        .and_then(|c| c.get(2))
                        .map(|g| g.as_str().to_string())
                        .unwrap_or_default();
                    result.push(RawBlock::Video {
                        alt: title,
                        url: ktrim(&src).to_string(),
                    });
                    i = end + 1;
                    continue;
                }
            }
        }

        // Linked Markdown images: [![alt](imgUrl)](linkUrl)
        if let Some(c) = linked_image_line().captures(line) {
            let alt = c[1].to_string();
            let img_url = c[2].to_string();
            let link_url = c[3].to_string();
            let youtube_id =
                extract_youtube_video_id(&link_url).or_else(|| extract_youtube_video_id(&img_url));
            if let Some(youtube_id) = youtube_id {
                result.push(RawBlock::YouTubeVideo {
                    video_id: youtube_id.clone(),
                    original_url: if !is_kblank(&link_url) {
                        link_url
                    } else {
                        format!("https://www.youtube.com/watch?v={youtube_id}")
                    },
                    title: if is_kblank(&alt) { None } else { Some(alt) },
                    custom_thumbnail_url: if is_kblank(&img_url) {
                        None
                    } else {
                        Some(img_url)
                    },
                });
            } else {
                result.push(RawBlock::Image { alt, url: img_url });
            }
            i += 1;
            continue;
        }

        // Video files: ![alt](path.mp4) plays; a link [alt](path.mp4) stays a link.
        if let Some(c) = video_line().captures(line) {
            result.push(RawBlock::Video {
                alt: c[1].to_string(),
                url: c[2].to_string(),
            });
            i += 1;
            continue;
        }

        // Standalone Markdown images: ![alt](url)
        if let Some(c) = image_url_line().captures(line) {
            let alt = c[1].to_string();
            let url = c[2].to_string();
            if let Some(youtube_id) = extract_youtube_video_id(&url) {
                result.push(RawBlock::YouTubeVideo {
                    video_id: youtube_id.clone(),
                    original_url: if url.contains("youtube.com/watch") || url.contains("youtu.be") {
                        url.clone()
                    } else {
                        format!("https://www.youtube.com/watch?v={youtube_id}")
                    },
                    title: if is_kblank(&alt) { None } else { Some(alt) },
                    custom_thumbnail_url: if url.contains("img.youtube.com") {
                        Some(url)
                    } else {
                        None
                    },
                });
            } else {
                result.push(RawBlock::Image { alt, url });
            }
            i += 1;
            continue;
        }

        // Standalone image markdown with a plain path: ![alt](path.jpg)
        if let Some(c) = image_path_line().captures(line) {
            result.push(RawBlock::Image {
                alt: c[1].to_string(),
                url: c[2].to_string(),
            });
            i += 1;
            continue;
        }

        // GFM tables
        if line.contains('|') && i + 1 < lines.len() {
            if let Some((table, next)) = parse_table(&lines, i) {
                result.push(RawBlock::Table(table));
                i = next;
                continue;
            }
        }

        if let Some(c) = header_line().captures(trimmed_start) {
            let level = c[1].chars().count() as i32;
            let title = ktrim(&c[2]).to_string();
            result.push(RawBlock::Header { level, text: title });
        } else if task_line().is_match(trimmed_start) {
            if let Some(c) = task_parts().captures(trimmed_start) {
                let checked = eq_ic(ktrim(&c[1]), "x");
                let text = ktrim(&c[2]).to_string();
                result.push(RawBlock::Task { checked, text });
            } else {
                result.push(RawBlock::Paragraph(line.to_string()));
            }
        } else if trimmed_start.starts_with('>') {
            let mut quote_lines: Vec<String> = vec![ktrim(&trimmed_start[1..]).to_string()];
            i += 1;
            while i < lines.len() && ktrim_start(lines[i]).starts_with('>') {
                let rest = &ktrim_start(lines[i])[1..];
                quote_lines.push(ktrim(rest).to_string());
                i += 1;
            }
            let first = quote_lines.first().cloned().unwrap_or_default();
            if let Some(c) = alert_tag().captures(&first) {
                let tag = c[1].to_uppercase();
                let custom_title_or_inline = ktrim(&c[2]).to_string();
                let mut body_lines: Vec<String> = Vec::new();
                if !is_kblank(&custom_title_or_inline) {
                    body_lines.push(custom_title_or_inline);
                }
                if quote_lines.len() > 1 {
                    body_lines.extend(quote_lines[1..].iter().cloned());
                }
                result.push(RawBlock::Alert {
                    alert_type: alert_type(&tag),
                    title: None,
                    text: ktrim(&body_lines.join("\n")).to_string(),
                });
            } else {
                result.push(RawBlock::Blockquote(
                    ktrim(&quote_lines.join("\n")).to_string(),
                ));
            }
            continue;
        } else if alert_line().is_match(trimmed_start) {
            if let Some(c) = alert_tag().captures(trimmed_start) {
                let tag = c[1].to_uppercase();
                let custom_title_or_inline = ktrim(&c[2]).to_string();
                let mut body_lines: Vec<String> = Vec::new();
                if !is_kblank(&custom_title_or_inline) {
                    body_lines.push(custom_title_or_inline);
                }
                i += 1;
                while i < lines.len()
                    && !is_kblank(lines[i])
                    && !lines[i].starts_with('#')
                    && !lines[i].starts_with("```")
                    && !lines[i].starts_with('>')
                    && !lines[i].starts_with('<')
                    && !list_item_line().is_match(lines[i])
                    && !numbered_line().is_match(lines[i])
                {
                    body_lines.push(ktrim(lines[i]).to_string());
                    i += 1;
                }
                result.push(RawBlock::Alert {
                    alert_type: alert_type(&tag),
                    title: None,
                    text: ktrim(&body_lines.join("\n")).to_string(),
                });
                continue;
            }
        } else if matches!(ktrim(line), "---" | "***" | "___") {
            result.push(RawBlock::HorizontalRule);
        } else if numbered_line().is_match(trimmed_start) {
            if let Some(c) = numbered_parts().captures(trimmed_start) {
                result.push(RawBlock::Numbered {
                    number: c[1].to_string(),
                    text: c[2].to_string(),
                });
            } else {
                result.push(RawBlock::Paragraph(line.to_string()));
            }
        } else if trimmed_start.starts_with("- ")
            || trimmed_start.starts_with("* ")
            || trimmed_start.starts_with("+ ")
        {
            let leading_spaces = line.chars().take_while(|&c| c == ' ' || c == '\t').count();
            let indent = ((leading_spaces / 2) as i32).min(3);
            let content = ktrim(&trimmed_start[2..]).to_string();
            result.push(RawBlock::Bullet {
                indent,
                text: content,
            });
        } else if !is_kblank(line) {
            result.push(RawBlock::Paragraph(line.to_string()));
        }

        i += 1;
    }

    group_app_files(result, &lines)
}

// ---------------------------------------------------------------------------------------------------------------
// Tests
// ---------------------------------------------------------------------------------------------------------------

#[cfg(test)]
mod tests {
    use super::*;

    fn parse(text: &str) -> Vec<RawBlock> {
        parse_markdown_blocks(text)
    }

    fn code_language(block: &RawBlock) -> Option<&str> {
        match block {
            RawBlock::Code { language, .. } => Some(language),
            _ => None,
        }
    }

    #[test]
    fn empty_and_blank_text() {
        assert_eq!(parse(""), Vec::<RawBlock>::new());
        assert_eq!(parse("\n\n"), Vec::<RawBlock>::new());
        assert_eq!(parse("   \n\t\n"), Vec::<RawBlock>::new());
    }

    #[test]
    fn paragraph_and_headers() {
        assert_eq!(parse("hello"), vec![RawBlock::Paragraph("hello".into())]);
        assert_eq!(
            parse("# One\n## Two\n###### Six\n####### Seven"),
            vec![
                RawBlock::Header {
                    level: 1,
                    text: "One".into()
                },
                RawBlock::Header {
                    level: 2,
                    text: "Two".into()
                },
                RawBlock::Header {
                    level: 6,
                    text: "Six".into()
                },
                RawBlock::Paragraph("####### Seven".into()),
            ]
        );
        // Header without a space after the hashes is a paragraph.
        assert_eq!(parse("#nope"), vec![RawBlock::Paragraph("#nope".into())]);
    }

    #[test]
    fn bullets_numbered_and_tasks() {
        assert_eq!(
            parse("- a\n  - b\n      * c\n+ d"),
            vec![
                RawBlock::Bullet {
                    indent: 0,
                    text: "a".into()
                },
                RawBlock::Bullet {
                    indent: 1,
                    text: "b".into()
                },
                RawBlock::Bullet {
                    indent: 3,
                    text: "c".into()
                },
                RawBlock::Bullet {
                    indent: 0,
                    text: "d".into()
                },
            ]
        );
        assert_eq!(
            parse("1. first\n12. second"),
            vec![
                RawBlock::Numbered {
                    number: "1.".into(),
                    text: "first".into()
                },
                RawBlock::Numbered {
                    number: "12.".into(),
                    text: "second".into()
                },
            ]
        );
        assert_eq!(
            parse("- [ ] todo\n- [x] done\n* [X] also"),
            vec![
                RawBlock::Task {
                    checked: false,
                    text: "todo".into()
                },
                RawBlock::Task {
                    checked: true,
                    text: "done".into()
                },
                RawBlock::Task {
                    checked: true,
                    text: "also".into()
                },
            ]
        );
    }

    #[test]
    fn blockquote_and_alerts() {
        assert_eq!(
            parse("> quoted\n> more"),
            vec![RawBlock::Blockquote("quoted\nmore".into())]
        );
        assert_eq!(
            parse("> [!WARNING] Careful\n> body line"),
            vec![RawBlock::Alert {
                alert_type: AlertType::Warning,
                title: None,
                text: "Careful\nbody line".into()
            }]
        );
        assert_eq!(
            parse("> [!TIP]\n> just body"),
            vec![RawBlock::Alert {
                alert_type: AlertType::Tip,
                title: None,
                text: "just body".into()
            }]
        );
        assert_eq!(
            parse("[!SUCCESS] Title\nbody\n# stop"),
            vec![
                RawBlock::Alert {
                    alert_type: AlertType::Success,
                    title: None,
                    text: "Title\nbody".into()
                },
                RawBlock::Header {
                    level: 1,
                    text: "stop".into()
                },
            ]
        );
        assert_eq!(
            parse("[!INFO]"),
            vec![RawBlock::Alert {
                alert_type: AlertType::Note,
                title: None,
                text: "".into()
            }]
        );
        // Kotlin's matches() wants the whole line: no space after the tag means it is a paragraph.
        assert_eq!(
            parse("[!NOTE]extra"),
            vec![RawBlock::Paragraph("[!NOTE]extra".into())]
        );
    }

    #[test]
    fn horizontal_rules() {
        assert_eq!(
            parse("---\n***\n ___ "),
            vec![
                RawBlock::HorizontalRule,
                RawBlock::HorizontalRule,
                RawBlock::HorizontalRule
            ]
        );
    }

    #[test]
    fn fenced_code_and_languages() {
        assert_eq!(
            parse("```kotlin\nval x = 1\n```"),
            vec![RawBlock::Code {
                language: "kotlin".into(),
                code: "val x = 1".into()
            }]
        );
        // An unclosed fence is still code (and consumes the rest).
        assert_eq!(
            parse("```\nline"),
            vec![RawBlock::Code {
                language: "".into(),
                code: "line".into()
            }]
        );
        // Closing fence must be backticks only and at least as long.
        assert_eq!(
            parse("````\na\n```\nb\n````"),
            vec![RawBlock::Code {
                language: "".into(),
                code: "a\n```\nb".into()
            }]
        );
    }

    #[test]
    fn math_blocks() {
        assert_eq!(
            parse("$$x^2$$\n\\[a+b\\]"),
            vec![
                RawBlock::Math {
                    latex: "x^2".into(),
                    is_display: true
                },
                RawBlock::Math {
                    latex: "a+b".into(),
                    is_display: true
                },
            ]
        );
        assert_eq!(
            parse("$$\nx+y\n$$"),
            vec![RawBlock::Math {
                latex: "x+y".into(),
                is_display: true
            }]
        );
        assert_eq!(
            parse("\\[\nx+y\n\\]"),
            vec![RawBlock::Math {
                latex: "x+y".into(),
                is_display: true
            }]
        );
        assert_eq!(
            parse("```math\na = b\n```"),
            vec![RawBlock::Math {
                latex: "a = b".into(),
                is_display: true
            }]
        );
    }

    #[test]
    fn mermaid_stem_and_memory() {
        assert_eq!(
            parse("```mermaid\n  graph TD;\n```"),
            vec![RawBlock::Mermaid("graph TD;".into())]
        );
        assert_eq!(
            parse("```smiles\nCCO\n```"),
            vec![RawBlock::Stem {
                kind: StemKind::Smiles,
                code: "CCO".into()
            }]
        );
        // A STEM language still streaming stays code.
        let blocks = parse("```smiles\nCCO");
        assert_eq!(code_language(&blocks[0]), Some("smiles"));
        assert_eq!(
            parse("```antigem-memory\nremember this\n```"),
            vec![RawBlock::MemoryChip {
                body: "remember this".into(),
                complete: true
            }]
        );
        assert_eq!(
            parse("```antigem-memory\nremember"),
            vec![RawBlock::MemoryChip {
                body: "remember".into(),
                complete: false
            }]
        );
    }

    #[test]
    fn interactive_app_single_and_site_path() {
        assert_eq!(
            parse("```html_app\n<h1>hi</h1>\n```"),
            vec![RawBlock::InteractiveUi {
                html_code: "<h1>hi</h1>".into(),
                title: String::new(),
                entry: String::new(),
                files: Vec::new(),
                site_path: String::new(),
                complete: true,
            }]
        );
        assert_eq!(
            parse("```html_app\n/path/to/page.html\n```"),
            vec![RawBlock::InteractiveUi {
                html_code: "/path/to/page.html".into(),
                title: String::new(),
                entry: String::new(),
                files: Vec::new(),
                site_path: "/path/to/page.html".into(),
                complete: true,
            }]
        );
        // Entry name: the file after the colon.
        let blocks = parse("```html_app:index.html\n<html></html>\n```");
        match &blocks[0] {
            RawBlock::InteractiveUi { entry, .. } => assert_eq!(entry, "index.html"),
            other => panic!("unexpected {other:?}"),
        }
    }

    #[test]
    fn interactive_app_multi_file_grouping() {
        let text = "```html_app:index.html\n<html></html>\n```\n```css:style.css\nbody { }\n```\n```js:app.js\nrun()\n```";
        let blocks = parse(text);
        assert_eq!(blocks.len(), 1);
        match &blocks[0] {
            RawBlock::InteractiveUi {
                entry,
                files,
                complete,
                ..
            } => {
                assert_eq!(entry, "index.html");
                assert_eq!(
                    files,
                    &vec![
                        ("index.html".to_string(), "<html></html>".to_string()),
                        ("style.css".to_string(), "body { }".to_string()),
                        ("app.js".to_string(), "run()".to_string()),
                    ]
                );
                assert!(complete);
            }
            other => panic!("unexpected {other:?}"),
        }
    }

    #[test]
    fn interactive_app_grouping_waits_while_a_fence_is_open() {
        let text = "```html_app:index.html\n<html>\n```\n```css:style.css\nbody {";
        let blocks = parse(text);
        match &blocks[0] {
            RawBlock::InteractiveUi {
                complete, files, ..
            } => {
                assert!(!complete);
                assert_eq!(files.len(), 2);
            }
            other => panic!("unexpected {other:?}"),
        }
    }

    #[test]
    fn interactive_app_bad_file_names_stay_code() {
        let text = "```html_app:index.html\nx\n```\n```css:../evil.css\ny\n```";
        let blocks = parse(text);
        assert!(blocks.iter().any(
            |b| matches!(b, RawBlock::Code { language, .. } if language == "css:../evil.css")
        ));
    }

    #[test]
    fn images_videos_and_youtube() {
        assert_eq!(
            parse("![alt](https://example.com/a.png)"),
            vec![RawBlock::Image {
                alt: "alt".into(),
                url: "https://example.com/a.png".into()
            }]
        );
        assert_eq!(
            parse("![alt](local/pic.jpg)"),
            vec![RawBlock::Image {
                alt: "alt".into(),
                url: "local/pic.jpg".into()
            }]
        );
        assert_eq!(
            parse("![cat](https://example.com/cat.mp4)"),
            vec![RawBlock::Video {
                alt: "cat".into(),
                url: "https://example.com/cat.mp4".into()
            }]
        );
        assert_eq!(
            parse("![thumb](https://img.youtube.com/vi/dQw4w9WgXcQ/0.jpg)"),
            vec![RawBlock::YouTubeVideo {
                video_id: "dQw4w9WgXcQ".into(),
                original_url: "https://www.youtube.com/watch?v=dQw4w9WgXcQ".into(),
                title: Some("thumb".into()),
                custom_thumbnail_url: Some("https://img.youtube.com/vi/dQw4w9WgXcQ/0.jpg".into()),
            }]
        );
        assert_eq!(
            parse("![title](https://youtu.be/dQw4w9WgXcQ)"),
            vec![RawBlock::YouTubeVideo {
                video_id: "dQw4w9WgXcQ".into(),
                original_url: "https://youtu.be/dQw4w9WgXcQ".into(),
                title: Some("title".into()),
                custom_thumbnail_url: None,
            }]
        );
        // Blank alt text: the Kotlin bridge fills L.components.markdown.youtubeVideo.
        assert_eq!(
            parse(
                "[![](https://img.youtube.com/vi/dQw4w9WgXcQ/0.jpg)](https://youtu.be/dQw4w9WgXcQ)"
            ),
            vec![RawBlock::YouTubeVideo {
                video_id: "dQw4w9WgXcQ".into(),
                original_url: "https://youtu.be/dQw4w9WgXcQ".into(),
                title: None,
                custom_thumbnail_url: Some("https://img.youtube.com/vi/dQw4w9WgXcQ/0.jpg".into()),
            }]
        );
        // A linked image that is not YouTube is a plain image.
        assert_eq!(
            parse("[![alt](https://example.com/a.png)](https://example.com)"),
            vec![RawBlock::Image {
                alt: "alt".into(),
                url: "https://example.com/a.png".into()
            }]
        );
    }

    #[test]
    fn html_video() {
        assert_eq!(
            parse("<video src=\"https://example.com/clip.mp4\"></video>"),
            vec![RawBlock::Video {
                alt: "".into(),
                url: "https://example.com/clip.mp4".into()
            }]
        );
        assert_eq!(
            parse("<video title=\"Clip\">\n<source src=\"https://example.com/c.webm\">\n</video>"),
            vec![RawBlock::Video {
                alt: "Clip".into(),
                url: "https://example.com/c.webm".into()
            }]
        );
    }

    #[test]
    fn tables_with_alignments() {
        let blocks = parse("| a | b | c |\n|:--|:-:|--:|\n| 1 | 2 | 3 |\n| 4 |\n\nafter");
        assert_eq!(blocks.len(), 2);
        match &blocks[0] {
            RawBlock::Table(t) => {
                assert_eq!(t.headers, vec!["a", "b", "c"]);
                assert_eq!(
                    t.alignments,
                    vec![
                        TableAlignment::Left,
                        TableAlignment::Center,
                        TableAlignment::Right
                    ]
                );
                assert_eq!(t.rows, vec![vec!["1", "2", "3"], vec!["4", "", ""]]);
            }
            other => panic!("unexpected {other:?}"),
        }
        assert_eq!(blocks[1], RawBlock::Paragraph("after".into()));
    }

    #[test]
    fn table_escaped_pipes_and_not_a_table() {
        match &parse("| a | b |\n|---|---|\n| x \\| y | z |")[0] {
            RawBlock::Table(t) => assert_eq!(t.rows[0], vec!["x | y", "z"]),
            other => panic!("unexpected {other:?}"),
        }
        // No separator row: ordinary paragraphs.
        assert_eq!(
            parse("| a | b |"),
            vec![RawBlock::Paragraph("| a | b |".into())]
        );
        assert_eq!(
            parse("| a |\n| nope |"),
            vec![
                RawBlock::Paragraph("| a |".into()),
                RawBlock::Paragraph("| nope |".into())
            ]
        );
    }

    #[test]
    fn details_plain_and_open() {
        assert_eq!(
            parse("<details>\n<summary>Title</summary>\nbody\n</details>"),
            vec![RawBlock::Details {
                summary: "Title".into(),
                body: "body".into(),
                default_open: false,
            }]
        );
        assert_eq!(
            parse("<details open>\n<summary>Title</summary>\nx\n</details>"),
            vec![RawBlock::Details {
                summary: "Title".into(),
                body: "x".into(),
                default_open: true,
            }]
        );
        // Summary without a closing tag: its line is the title.
        assert_eq!(
            parse("<details>\n<summary>Unclosed\nrest\n</details>"),
            vec![RawBlock::Details {
                summary: "Unclosed".into(),
                body: "rest".into(),
                default_open: false,
            }]
        );
    }

    #[test]
    fn details_nested_and_trailing() {
        let blocks = parse("<details>\n<summary>Outer</summary>\n<details>\n<summary>Inner</summary>\nin\n</details>\nafter\n</details>trailing text");
        assert_eq!(
            blocks,
            vec![
                RawBlock::Details {
                    summary: "Outer".into(),
                    body: "<details>\n<summary>Inner</summary>\nin\n</details>\nafter".into(),
                    default_open: false,
                },
                RawBlock::Paragraph("trailing text".into()),
            ]
        );
    }

    #[test]
    fn details_unclosed_streams_to_the_end() {
        assert_eq!(
            parse("<details>\n<summary>Title</summary>\nstill arriving"),
            vec![RawBlock::Details {
                summary: "Title".into(),
                body: "still arriving".into(),
                default_open: false,
            }]
        );
    }

    #[test]
    fn details_tag_inside_code_is_text() {
        let blocks = parse("<details>\n<summary>T</summary>\n```\n<details>\n```\n</details>");
        match &blocks[0] {
            RawBlock::Details { summary, body, .. } => {
                assert_eq!(summary, "T");
                assert_eq!(body, "```\n<details>\n```");
            }
            other => panic!("unexpected {other:?}"),
        }
    }

    #[test]
    fn footnotes_resolve_and_attach() {
        let text = "Hello[^a] world[^b].\n\n[^a]: First note\n[^b]: Second note\n    continued";
        let blocks = parse(text);
        assert_eq!(
            blocks,
            vec![
                RawBlock::Paragraph("Hello¹ world².".into()),
                RawBlock::HorizontalRule,
                RawBlock::Numbered {
                    number: "1.".into(),
                    text: "First note".into()
                },
                RawBlock::Numbered {
                    number: "2.".into(),
                    text: "Second note continued".into()
                },
            ]
        );
    }

    #[test]
    fn footnotes_without_definitions_are_unchanged() {
        assert_eq!(
            parse("see [^x] here"),
            vec![RawBlock::Paragraph("see [^x] here".into())]
        );
    }

    #[test]
    fn footnotes_skip_code_fences() {
        let text = "```\n[^a]: not a def\n```\n[^a]: real";
        let resolved = resolve_footnotes(text);
        assert!(resolved.contains("```\n[^a]: not a def\n```"));
        assert!(resolved.contains("1. real"));
    }

    #[test]
    fn error_blocks_are_raw_payloads() {
        assert_eq!(
            parse("<!-- error -->{\"userMessage\":\"bad\"}<!-- /error -->"),
            vec![RawBlock::AgentErrorRaw("{\"userMessage\":\"bad\"}".into())]
        );
        assert_eq!(
            parse("<!-- error -->\nline one\nline two\n<!-- /error -->"),
            vec![RawBlock::AgentErrorRaw("line one\nline two".into())]
        );
        assert_eq!(
            parse("⚠️ Something failed\nmore detail\n# stop"),
            vec![
                RawBlock::AgentErrorRaw("⚠️ Something failed\nmore detail".into()),
                RawBlock::Header {
                    level: 1,
                    text: "stop".into()
                },
            ]
        );
    }

    #[test]
    fn thought_blocks() {
        assert_eq!(
            parse("<!-- thought:duration=1200 -->\nplanning\n<!-- /thought -->"),
            vec![RawBlock::AgentThought {
                thought: "planning".into(),
                duration_ms: Some(1200),
                is_streaming: false,
            }]
        );
        assert_eq!(
            parse("<thought>\nopen ended"),
            vec![RawBlock::AgentThought {
                thought: "open ended".into(),
                duration_ms: None,
                is_streaming: true,
            }]
        );
        // Empty, still open: an empty thought (Kotlin fills L.components.markdown.thinking).
        assert_eq!(
            parse("<!-- thought -->"),
            vec![RawBlock::AgentThought {
                thought: String::new(),
                duration_ms: None,
                is_streaming: true,
            }]
        );
        // Inline mentions of closing/opening markers or fenced markers inside a thought must not leak out.
        let leaky = "<!-- thought -->\nDiscussing `<!-- /thought -->` and `</thought>` inline.\n\n```html\n<!-- /thought -->\n```\n\nStill thinking.\n<!-- /thought -->\nFinal answer citing `<!-- thought -->` and `<!-- tool_call:t1 -->`.";
        assert_eq!(
            parse(leaky),
            vec![
                RawBlock::AgentThought {
                    thought: "Discussing `<!-- /thought -->` and `</thought>` inline.\n\n```html\n<!-- /thought -->\n```\n\nStill thinking.".into(),
                    duration_ms: None,
                    is_streaming: false,
                },
                RawBlock::Paragraph(
                    "Final answer citing `<!-- thought -->` and `<!-- tool_call:t1 -->`.".into()
                ),
            ]
        );
    }

    #[test]
    fn tool_refs() {
        assert_eq!(
            parse("<!-- tool_call:tool_1 -->"),
            vec![RawBlock::AgentToolRef(ToolRef {
                kind: ToolRefKind::Marker,
                name: "tool_1".into(),
                command: String::new(),
                resolve: true,
                path: Vec::new(),
            })]
        );
        assert_eq!(
            parse("<tool_call name=\"Bash\">ls -la</tool_call>"),
            vec![RawBlock::AgentToolRef(ToolRef {
                kind: ToolRefKind::Unified,
                name: "bash".into(),
                command: "ls -la".into(),
                resolve: true,
                path: Vec::new(),
            })]
        );
        assert_eq!(
            parse("<execute_command>pwd</execute_command>"),
            vec![RawBlock::AgentToolRef(ToolRef {
                kind: ToolRefKind::ExecCmd,
                name: String::new(),
                command: "pwd".into(),
                resolve: true,
                path: Vec::new(),
            })]
        );
        assert_eq!(
            parse("<web_search>rust regex</web_search>"),
            vec![RawBlock::AgentToolRef(ToolRef {
                kind: ToolRefKind::WebSearch,
                name: "web_search".into(),
                command: "rust regex".into(),
                resolve: true,
                path: Vec::new(),
            })]
        );
        assert_eq!(
            parse("<read_url>https://example.com</read_url>"),
            vec![RawBlock::AgentToolRef(ToolRef {
                kind: ToolRefKind::ReadUrl,
                name: "read_url".into(),
                command: "https://example.com".into(),
                resolve: true,
                path: Vec::new(),
            })]
        );
        assert_eq!(
            parse("<ask_choices>{\"q\":1}</ask_choices>"),
            vec![RawBlock::AgentToolRef(ToolRef {
                kind: ToolRefKind::Choice,
                name: String::new(),
                command: "{\"q\":1}".into(),
                resolve: true,
                path: Vec::new(),
            })]
        );
    }

    #[test]
    fn unified_interactive_tool_becomes_an_app() {
        assert_eq!(
            parse("<tool_call name=\"interactive_ui\"><h1>x</h1></tool_call>"),
            vec![RawBlock::InteractiveUi {
                html_code: "<h1>x</h1>".into(),
                title: String::new(),
                entry: String::new(),
                files: Vec::new(),
                site_path: String::new(),
                complete: true,
            }]
        );
    }

    #[test]
    fn nested_parse_refs_do_not_resolve() {
        let blocks = parse("<details>\n<summary>s</summary>\ninside\n</details><tool_call name=\"bash\">ls</tool_call>");
        match &blocks[0] {
            RawBlock::Details { body, .. } => assert_eq!(body, "inside"),
            other => panic!("unexpected {other:?}"),
        }
        match &blocks[1] {
            RawBlock::AgentToolRef(r) => {
                assert_eq!(r.path, vec![1]);
                assert!(!r.resolve);
            }
            other => panic!("unexpected {other:?}"),
        }
    }

    #[test]
    fn sibling_nested_parses_get_distinct_paths() {
        let blocks = parse(
            "<details>\n<summary>a</summary>\n</details><tool_call name=\"bash\">one</tool_call>\n\
             <details>\n<summary>b</summary>\n</details><tool_call name=\"bash\">two</tool_call>",
        );
        let paths: Vec<Vec<u32>> = blocks
            .iter()
            .filter_map(|block| match block {
                RawBlock::AgentToolRef(r) => Some(r.path.clone()),
                _ => None,
            })
            .collect();
        assert_eq!(paths, vec![vec![1], vec![2]]);
    }

    #[test]
    fn tool_tag_on_a_details_line_wins_over_the_details_block() {
        // The fast path for tool tags runs before the <details> branch, so the tag on that line is consumed there
        // (the same as Kotlin): the path is the first nested parse, not a nested-nested one.
        let blocks = parse(
            "<details>\n<summary>a</summary>\n</details><details><summary>b</summary></details><tool_call name=\"bash\">deep</tool_call>"
        );
        let paths: Vec<Vec<u32>> = blocks
            .iter()
            .filter_map(|block| match block {
                RawBlock::AgentToolRef(r) => Some(r.path.clone()),
                _ => None,
            })
            .collect();
        assert_eq!(paths, vec![vec![1]]);
    }

    #[test]
    fn kotlin_lines_semantics() {
        assert_eq!(kotlin_lines(""), vec![""]);
        assert_eq!(kotlin_lines("a"), vec!["a"]);
        assert_eq!(kotlin_lines("a\n"), vec!["a", ""]);
        assert_eq!(kotlin_lines("a\r\nb\rc"), vec!["a", "b", "c"]);
    }

    #[test]
    fn whitespace_trimming_matches_kotlin() {
        // Kotlin's Char.isWhitespace() includes Character.isSpaceChar() (U+00A0, U+2007, U+202F).
        assert_eq!(ktrim("\u{00A0}x\u{202F}"), "x");
        assert_eq!(ktrim("\u{2007}y\u{00A0}"), "y");
        assert_eq!(ktrim(" \t x \n"), "x");
        // Leading NBSP trims as whitespace just like Kotlin's String.trimStart().
        assert_eq!(
            parse("\u{00A0}- item"),
            vec![RawBlock::Bullet {
                indent: 0,
                text: "item".into()
            }]
        );
    }

    #[test]
    fn crlf_input_parses_like_lf() {
        assert_eq!(
            parse("# H\r\n- a\r\n"),
            vec![
                RawBlock::Header {
                    level: 1,
                    text: "H".into()
                },
                RawBlock::Bullet {
                    indent: 0,
                    text: "a".into()
                },
            ]
        );
    }

    #[test]
    fn details_summary_can_span_lines() {
        assert_eq!(
            parse("<details>\n<summary>\nmulti\nline\n</summary>\nbody\n</details>"),
            vec![RawBlock::Details {
                summary: "multi line".into(),
                body: "body".into(),
                default_open: false,
            }]
        );
    }

    #[test]
    fn duplicate_footnote_definitions_keep_the_first_position() {
        let blocks = parse("x[^a]\n[^a]: one\n[^a]: two");
        assert_eq!(
            blocks,
            vec![
                RawBlock::Paragraph("x¹".into()),
                RawBlock::HorizontalRule,
                RawBlock::Numbered {
                    number: "1.".into(),
                    text: "two".into()
                },
            ]
        );
    }

    #[test]
    fn warning_notice_needs_the_exact_warning_sign() {
        // Kotlin startsWith("⚠️") includes the variation selector: without it the line is a paragraph.
        assert_eq!(
            parse("\u{26A0}\u{FE0F} boom"),
            vec![RawBlock::AgentErrorRaw("\u{26A0}\u{FE0F} boom".into())]
        );
        assert_eq!(
            parse("\u{26A0} boom"),
            vec![RawBlock::Paragraph("\u{26A0} boom".into())]
        );
    }

    #[test]
    fn deep_details_on_one_line_do_not_overflow_the_stack() {
        let text = "<details></details>".repeat(500);
        let blocks = parse(&text);
        let details = blocks
            .iter()
            .filter(|block| matches!(block, RawBlock::Details { .. }))
            .count();
        assert_eq!(details, MAX_DETAILS_DEPTH + 1);
        assert!(matches!(blocks.last(), Some(RawBlock::Paragraph(_))));
    }

    #[test]
    fn wide_table_falls_back_to_paragraphs() {
        let header = format!("|{}", " h |".repeat(100));
        let separator = format!("|{}", "---|".repeat(100));
        let mut text = format!("{header}\n{separator}\n");
        for _ in 0..600 {
            text.push_str("| x |\n");
        }
        let blocks = parse(&text);
        assert!(!blocks
            .iter()
            .any(|block| matches!(block, RawBlock::Table(_))));
        assert!(blocks
            .iter()
            .all(|block| matches!(block, RawBlock::Paragraph(_))));
    }

    #[test]
    fn digits_and_whitespace_are_ascii_like_java() {
        // java.util.regex without UNICODE_CHARACTER_CLASS: \d is [0-9] and \s is ASCII whitespace.
        assert_eq!(parse("١. Item"), vec![RawBlock::Paragraph("١. Item".into())]);
        assert_eq!(
            parse("1.\u{00A0}Item"),
            vec![RawBlock::Paragraph("1.\u{00A0}Item".into())]
        );
        assert_eq!(
            parse("#\u{00A0}Title"),
            vec![RawBlock::Paragraph("#\u{00A0}Title".into())]
        );
        assert_eq!(
            parse("- [x]\u{00A0}done"),
            vec![RawBlock::Bullet {
                indent: 0,
                text: "[x]\u{00A0}done".into()
            }]
        );
    }

    #[test]
    fn details_at_out_of_bounds_is_none() {
        assert!(parse_details_at(&[], 0).is_none());
        assert!(parse_details_at(&["<details>"], 1).is_none());
    }

    #[test]
    fn a_bad_static_regex_falls_back_to_never_matching() {
        assert!(!rx("(").is_match("anything ( at all"));
    }
}
