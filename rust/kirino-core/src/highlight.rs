//! IDE syntax highlighter mirroring `CodeSyntaxHighlighter.kt`, with incremental line recoloring.
//!
//! The Kotlin highlighter (`highlightCode`) runs a fixed set of `java.util.regex.Pattern`s over the whole file on
//! every edit. This module keeps the same token kinds and the same layering (strings, HTML tags, JSON keys,
//! numbers, words, function calls, comments last), but scans line by line and remembers each line's end state
//! (inside a block comment or a multi-line string). On an edit only the lines from the first change up to the
//! first unchanged line whose start state matches the cache are scanned again; the rest reuse their spans.
//!
//! Spans are UTF-16 code unit ranges (Android's `AnnotatedString` indices), computed per line.

/// Magic and format version of the highlight span wire format: "KMH" + version 1.
pub const HIGHLIGHT_MAGIC: u32 = 0x4B4D_4801;

/// The token kinds of `CodeSyntaxHighlighter.kt`, in the order the Kotlin highlighter applies them.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(u8)]
pub enum HighlightKind {
    /// Double-quoted, single-quoted and backtick strings.
    String = 0,
    /// HTML / XML / SVG tags (`html`, `xml`, `svg`, `jsx`, `tsx`).
    Tag = 1,
    /// JSON object keys (`"key":`).
    Property = 2,
    /// Decimal and `0x` numbers.
    Number = 3,
    /// `if`, `for`, `return`, ... (bold in the editor).
    ControlKeyword = 4,
    /// `class`, `fun`, `val`, ... (bold in the editor).
    Keyword = 5,
    /// `int`, `string`, `bool`, ...
    Type = 6,
    /// A word directly followed by `(`.
    Function = 7,
    /// `// ...`, `# ...` and `/* ... */`.
    Comment = 8,
}

/// One highlighted range: a UTF-16 code unit range `[start, end)` in the file.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct HighlightSpan {
    pub kind: HighlightKind,
    pub start: u32,
    pub end: u32,
}

#[derive(Clone, Copy, Debug)]
struct RawSpan {
    kind: HighlightKind,
    start: usize,
    end: usize,
}

/// Where a line starts and ends, lexically: the state a line begins in decides how its first characters read.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum LineState {
    #[default]
    Normal,
    /// Inside a `/* ... */` block comment.
    BlockComment,
    /// Inside a string opened with this quote (`"`, `'` or `` ` ``).
    Str(char),
}

#[derive(Clone, Debug)]
struct CachedLine {
    text: String,
    start: LineState,
    end: LineState,
    /// UTF-16 offset of the line's first code unit in the file.
    start_u16: u32,
    /// Spans relative to the line, in Kotlin's application order.
    spans: Vec<HighlightSpan>,
}

/// The incremental highlighter: one per open editor, kept across edits.
#[derive(Debug, Default)]
pub struct Highlighter {
    ext: String,
    lines: Vec<CachedLine>,
    /// Lines scanned during the last [`Highlighter::update`] (tests use it to check incrementality).
    last_recomputed: usize,
}

impl Highlighter {
    pub fn new(ext: &str) -> Self {
        Self {
            ext: ext.to_ascii_lowercase(),
            lines: Vec::new(),
            last_recomputed: 0,
        }
    }

    /// Changes the language: the next update re-highlights the whole text.
    pub fn set_language(&mut self, ext: &str) {
        let ext = ext.to_ascii_lowercase();
        if self.ext != ext {
            self.ext = ext;
            self.lines.clear();
        }
    }

    pub fn language(&self) -> &str {
        &self.ext
    }

    /// Lines scanned by the last update (0 when nothing changed).
    pub fn last_recomputed_lines(&self) -> usize {
        self.last_recomputed
    }

    /// Highlights [text], reusing the cached lines after the first edit whose start state still matches.
    pub fn update(&mut self, text: &str) -> Vec<HighlightSpan> {
        let lines: Vec<&str> = text.split('\n').collect();
        // first line that differs from the cache (a shorter text ends in new lines)
        let mut first = 0;
        while first < lines.len()
            && first < self.lines.len()
            && self.lines[first].text == lines[first]
        {
            first += 1;
        }
        let mut out = Vec::new();
        let mut kept: Vec<CachedLine> = Vec::with_capacity(lines.len());

        // the untouched prefix keeps its cached spans and offsets
        for line in &self.lines[..first] {
            out.extend(line.spans.iter().map(|span| HighlightSpan {
                kind: span.kind,
                start: line.start_u16 + span.start,
                end: line.start_u16 + span.end,
            }));
            kept.push(line.clone());
        }

        let mut state = if first == 0 {
            LineState::Normal
        } else {
            self.lines[first - 1].end
        };
        let mut offset = kept
            .last()
            .map(|line| line.start_u16 + line.text.encode_utf16().count() as u32 + 1)
            .unwrap_or(0);
        let mut recomputed = 0;
        let mut i = first;
        while i < lines.len() {
            // an unchanged line whose start state is the one we reached: the run of unchanged lines after it is
            // still valid (the scan is deterministic), so reuse their spans with a shifted offset
            if i < self.lines.len()
                && self.lines[i].text == lines[i]
                && self.lines[i].start == state
            {
                let mut end = i;
                while end < self.lines.len()
                    && end < lines.len()
                    && self.lines[end].text == lines[end]
                {
                    end += 1;
                }
                let delta = offset as i64 - self.lines[i].start_u16 as i64;
                for line in &self.lines[i..end] {
                    out.extend(line.spans.iter().map(|span| HighlightSpan {
                        kind: span.kind,
                        start: (line.start_u16 as i64 + delta + span.start as i64) as u32,
                        end: (line.start_u16 as i64 + delta + span.end as i64) as u32,
                    }));
                    kept.push(CachedLine {
                        text: line.text.clone(),
                        start: line.start,
                        end: line.end,
                        start_u16: (line.start_u16 as i64 + delta) as u32,
                        spans: line.spans.clone(),
                    });
                }
                if let Some(last) = kept.last() {
                    offset = last.start_u16 + last.text.encode_utf16().count() as u32 + 1;
                    state = last.end;
                }
                i = end;
                continue;
            }
            let (raw, end) = scan_line(lines[i], state, &self.ext);
            let spans = to_utf16_spans(lines[i], &raw);
            for span in &spans {
                out.push(HighlightSpan {
                    kind: span.kind,
                    start: offset + span.start,
                    end: offset + span.end,
                });
            }
            kept.push(CachedLine {
                text: lines[i].to_string(),
                start: state,
                end,
                start_u16: offset,
                spans,
            });
            offset += lines[i].encode_utf16().count() as u32 + 1;
            state = end;
            recomputed += 1;
            i += 1;
        }
        self.lines = kept;
        self.last_recomputed = recomputed;
        out
    }
}

/// Highlights a whole text in one call (no cache).
pub fn highlight(text: &str, ext: &str) -> Vec<HighlightSpan> {
    let mut highlighter = Highlighter::new(ext);
    highlighter.update(text)
}

/// Encodes spans for the Kotlin bridge: magic, count, then `kind u8, start u32, end u32` per span.
pub fn encode_highlight_spans(spans: &[HighlightSpan]) -> Vec<u8> {
    let mut out = Vec::with_capacity(8 + spans.len() * 9);
    out.extend_from_slice(&HIGHLIGHT_MAGIC.to_le_bytes());
    out.extend_from_slice(&(spans.len() as u32).to_le_bytes());
    for span in spans {
        out.push(span.kind as u8);
        out.extend_from_slice(&span.start.to_le_bytes());
        out.extend_from_slice(&span.end.to_le_bytes());
    }
    out
}

// ---------------------------------------------------------------------------------------------------------------
// Line scanning
// ---------------------------------------------------------------------------------------------------------------

fn utf16_len(text: &str) -> usize {
    text.chars().map(|c| c.len_utf16()).sum()
}

fn to_utf16_spans(text: &str, raw: &[RawSpan]) -> Vec<HighlightSpan> {
    let mut out = Vec::with_capacity(raw.len());
    let mut byte = 0;
    let mut unit = 0;
    for span in raw {
        // raw spans come in layers and may overlap: map each offset on its own
        let start = unit_at(text, &mut byte, &mut unit, span.start);
        let end = unit_at(text, &mut byte, &mut unit, span.end);
        out.push(HighlightSpan {
            kind: span.kind,
            start: start as u32,
            end: end as u32,
        });
    }
    out
}

/// UTF-16 offset of byte [target], walking forward from the last position (spans may overlap, so it re-walks
/// when a target is behind).
fn unit_at(text: &str, byte: &mut usize, unit: &mut usize, target: usize) -> usize {
    if target < *byte {
        *byte = 0;
        *unit = 0;
    }
    *unit += utf16_len(&text[*byte..target]);
    *byte = target;
    *unit
}

fn char_len(text: &str, i: usize) -> usize {
    text[i..].chars().next().map(|c| c.len_utf8()).unwrap_or(1)
}

/// Scans one line from [state]: string and comment regions (carrying state), then the code tokens between them.
fn scan_line(line: &str, state: LineState, ext: &str) -> (Vec<RawSpan>, LineState) {
    let bytes = line.as_bytes();
    let mut strings = Vec::new();
    let mut comments = Vec::new();
    let mut state = state;
    let mut i = 0;

    // 1. strings and comments, carrying the state across lines
    while i < bytes.len() {
        match state {
            LineState::BlockComment => match line[i..].find("*/") {
                Some(rel) => {
                    let end = i + rel + 2;
                    comments.push(RawSpan {
                        kind: HighlightKind::Comment,
                        start: i,
                        end,
                    });
                    i = end;
                    state = LineState::Normal;
                }
                None => {
                    comments.push(RawSpan {
                        kind: HighlightKind::Comment,
                        start: i,
                        end: bytes.len(),
                    });
                    i = bytes.len();
                }
            },
            LineState::Str(quote) => {
                let mut j = i;
                let mut closed = None;
                while j < bytes.len() {
                    let c = line[j..].chars().next().unwrap();
                    if c == '\\' {
                        j += c.len_utf8();
                        if j < bytes.len() {
                            j += char_len(line, j);
                        }
                        continue;
                    }
                    j += c.len_utf8();
                    if c == quote {
                        closed = Some(j);
                        break;
                    }
                }
                let end = closed.unwrap_or(bytes.len());
                strings.push(RawSpan {
                    kind: HighlightKind::String,
                    start: i,
                    end,
                });
                if closed.is_some() {
                    state = LineState::Normal;
                }
                i = end;
            }
            LineState::Normal => {
                let c = line[i..].chars().next().unwrap();
                if c == '#' || (c == '/' && bytes.get(i + 1) == Some(&b'/')) {
                    comments.push(RawSpan {
                        kind: HighlightKind::Comment,
                        start: i,
                        end: bytes.len(),
                    });
                    i = bytes.len();
                } else if c == '/' && bytes.get(i + 1) == Some(&b'*') {
                    match line[i + 2..].find("*/") {
                        Some(rel) => {
                            let end = i + 2 + rel + 2;
                            comments.push(RawSpan {
                                kind: HighlightKind::Comment,
                                start: i,
                                end,
                            });
                            i = end;
                        }
                        None => {
                            comments.push(RawSpan {
                                kind: HighlightKind::Comment,
                                start: i,
                                end: bytes.len(),
                            });
                            i = bytes.len();
                            state = LineState::BlockComment;
                        }
                    }
                } else if c == '"' || c == '\'' || c == '`' {
                    let mut j = i + c.len_utf8();
                    let mut closed = None;
                    while j < bytes.len() {
                        let d = line[j..].chars().next().unwrap();
                        if d == '\\' {
                            j += d.len_utf8();
                            if j < bytes.len() {
                                j += char_len(line, j);
                            }
                            continue;
                        }
                        j += d.len_utf8();
                        if d == c {
                            closed = Some(j);
                            break;
                        }
                    }
                    let end = closed.unwrap_or(bytes.len());
                    strings.push(RawSpan {
                        kind: HighlightKind::String,
                        start: i,
                        end,
                    });
                    if closed.is_none() {
                        state = LineState::Str(c);
                    }
                    i = end;
                } else {
                    i += c.len_utf8();
                }
            }
        }
    }

    // 2. code tokens outside strings and comments
    let mut masked = vec![false; bytes.len()];
    for span in strings.iter().chain(comments.iter()) {
        for byte in masked.iter_mut().take(span.end).skip(span.start) {
            *byte = true;
        }
    }
    let mut tags = Vec::new();
    let mut properties = Vec::new();
    let mut numbers = Vec::new();
    let mut words = Vec::new();
    let mut functions = Vec::new();
    let html = matches!(ext, "html" | "xml" | "svg" | "jsx" | "tsx");
    let json = ext == "json";
    let mut i = 0;
    while i < bytes.len() {
        if masked[i] {
            i += char_len(line, i);
            continue;
        }
        let c = line[i..].chars().next().unwrap();
        if html && c == '<' {
            if let Some(end) = html_tag_end(line, i) {
                tags.push(RawSpan {
                    kind: HighlightKind::Tag,
                    start: i,
                    end,
                });
                i = end;
                continue;
            }
        }
        if c.is_ascii_digit() {
            let end = number_end(line, i);
            if end > i && boundary_before(line, i) && boundary_after(line, end) {
                numbers.push(RawSpan {
                    kind: HighlightKind::Number,
                    start: i,
                    end,
                });
                i = end;
                continue;
            }
        }
        if c.is_ascii_alphabetic() || c == '_' {
            let mut end = i + 1;
            while end < bytes.len() && (bytes[end].is_ascii_alphanumeric() || bytes[end] == b'_') {
                end += 1;
            }
            let word = &line[i..end];
            let kind = if CONTROL_KEYWORDS.contains(&word) {
                Some(HighlightKind::ControlKeyword)
            } else if KEYWORDS.contains(&word) {
                Some(HighlightKind::Keyword)
            } else if TYPES.contains(&word) {
                Some(HighlightKind::Type)
            } else {
                None
            };
            if let Some(kind) = kind {
                words.push(RawSpan {
                    kind,
                    start: i,
                    end,
                });
            }
            // a call: the word, spaces, then '('
            let mut after = end;
            while after < bytes.len() && (bytes[after] == b' ' || bytes[after] == b'\t') {
                after += 1;
            }
            if bytes.get(after) == Some(&b'(')
                && !matches!(
                    kind,
                    Some(HighlightKind::ControlKeyword) | Some(HighlightKind::Keyword)
                )
            {
                functions.push(RawSpan {
                    kind: HighlightKind::Function,
                    start: i,
                    end,
                });
            }
            i = end;
            continue;
        }
        i += c.len_utf8();
    }

    // 3. JSON keys: a string followed by optional spaces and ':' (after strings, like the Kotlin order)
    if json {
        for span in &strings {
            let mut after = span.end;
            while after < bytes.len() && (bytes[after] == b' ' || bytes[after] == b'\t') {
                after += 1;
            }
            if bytes.get(after) == Some(&b':') {
                properties.push(RawSpan {
                    kind: HighlightKind::Property,
                    start: span.start,
                    end: span.end,
                });
            }
        }
    }

    // 4. Kotlin's application order: strings, tags, properties, numbers, words, functions, comments last
    let mut spans = strings;
    spans.extend(tags);
    spans.extend(properties);
    spans.extend(numbers);
    spans.extend(words);
    spans.extend(functions);
    spans.extend(comments);
    (spans, state)
}

/// `</?[a-zA-Z0-9:-]+(\s+[^>]*)?/?>`: the `>` before the line ends.
fn html_tag_end(line: &str, start: usize) -> Option<usize> {
    let bytes = line.as_bytes();
    let mut i = start + 1;
    if bytes.get(i) == Some(&b'/') {
        i += 1;
    }
    let name = i;
    while i < bytes.len()
        && (bytes[i].is_ascii_alphanumeric() || bytes[i] == b':' || bytes[i] == b'-')
    {
        i += 1;
    }
    if i == name {
        return None;
    }
    let gt = line[i..].find('>')?;
    Some(i + gt + 1)
}

fn number_end(line: &str, start: usize) -> usize {
    let bytes = line.as_bytes();
    if bytes[start] == b'0' && matches!(bytes.get(start + 1), Some(b'x') | Some(b'X')) {
        let mut i = start + 2;
        while i < bytes.len() && bytes[i].is_ascii_hexdigit() {
            i += 1;
        }
        return i;
    }
    let mut i = start;
    while i < bytes.len() && bytes[i].is_ascii_digit() {
        i += 1;
    }
    if bytes.get(i) == Some(&b'.')
        && bytes
            .get(i + 1)
            .map(|b| b.is_ascii_digit())
            .unwrap_or(false)
    {
        i += 1;
        while i < bytes.len() && bytes[i].is_ascii_digit() {
            i += 1;
        }
    }
    i
}

fn boundary_before(line: &str, at: usize) -> bool {
    line[..at]
        .chars()
        .next_back()
        .map(|c| !c.is_ascii_alphanumeric() && c != '_')
        .unwrap_or(true)
}

fn boundary_after(line: &str, at: usize) -> bool {
    line[at..]
        .chars()
        .next()
        .map(|c| !c.is_ascii_alphanumeric() && c != '_')
        .unwrap_or(true)
}

// ---------------------------------------------------------------------------------------------------------------
// The Kotlin highlighter's word lists
// ---------------------------------------------------------------------------------------------------------------

const KEYWORDS: &[&str] = &[
    "package",
    "import",
    "func",
    "def",
    "class",
    "struct",
    "interface",
    "type",
    "val",
    "var",
    "const",
    "let",
    "function",
    "fn",
    "pub",
    "mut",
    "impl",
    "trait",
    "enum",
    "union",
    "typedef",
    "namespace",
    "using",
    "template",
    "typename",
    "public",
    "private",
    "protected",
    "override",
    "abstract",
    "sealed",
    "virtual",
    "static",
    "final",
    "volatile",
    "transient",
    "synchronized",
    "native",
    "extern",
    "inline",
    "constexpr",
    "explicit",
    "friend",
    "operator",
    "alias",
    "as",
];

const CONTROL_KEYWORDS: &[&str] = &[
    "if", "else", "for", "while", "do", "switch", "case", "default", "break", "continue", "return",
    "goto", "yield", "await", "async", "defer", "go", "try", "catch", "finally", "throw", "throws",
    "raise", "except", "with", "select", "range", "in", "is", "not", "and", "or",
];

const TYPES: &[&str] = &[
    "int", "int8", "int16", "int32", "int64", "uint", "uint8", "uint16", "uint32", "uint64",
    "uintptr", "float", "float32", "float64", "double", "real", "bool", "boolean", "string",
    "rune", "byte", "char", "short", "long", "void", "any", "object", "nil", "null", "none",
    "true", "false", "self", "this", "super", "True", "False", "None",
];

#[cfg(test)]
mod tests {
    use super::*;

    /// The final color of every character: later spans win, like Compose's SpanStyle merge.
    fn colors(text: &str, ext: &str) -> Vec<Option<HighlightKind>> {
        let len = text.encode_utf16().count();
        let mut out = vec![None; len];
        for span in highlight(text, ext) {
            for slot in out
                .iter_mut()
                .take(span.end as usize)
                .skip(span.start as usize)
            {
                *slot = Some(span.kind);
            }
        }
        out
    }

    fn colored(text: &str, kind: HighlightKind) -> String {
        let cs = colors(text, "kt");
        text.chars()
            .enumerate()
            .filter(|(i, _)| cs.get(*i) == Some(&Some(kind)))
            .map(|(_, c)| c)
            .collect()
    }

    #[test]
    fn keywords_controls_and_types() {
        let text = "val main() { if (x) return int }";
        let cs = colors(text, "kt");
        let at = |needle: &str| text.find(needle).unwrap();
        assert_eq!(cs[at("val")], Some(HighlightKind::Keyword));
        assert_eq!(cs[at("main")], Some(HighlightKind::Function));
        assert_eq!(cs[at("if")], Some(HighlightKind::ControlKeyword));
        assert_eq!(cs[at("return")], Some(HighlightKind::ControlKeyword));
        assert_eq!(cs[at("int")], Some(HighlightKind::Type));
    }

    #[test]
    fn strings_numbers_and_comments() {
        let text = "val s = \"hi\" // note\nval n = 42";
        let cs = colors(text, "kt");
        let at = |needle: &str| text.find(needle).unwrap();
        assert_eq!(cs[at("\"hi\"")], Some(HighlightKind::String));
        assert_eq!(cs[at("// note")], Some(HighlightKind::Comment));
        assert_eq!(cs[at("42")], Some(HighlightKind::Number));
    }

    #[test]
    fn multiline_block_comment_carries_state() {
        let text = "/* open\n still comment */ val x()";
        let cs = colors(text, "kt");
        assert_eq!(cs[0], Some(HighlightKind::Comment));
        assert_eq!(
            cs[text.find("still").unwrap()],
            Some(HighlightKind::Comment)
        );
        let val = text.find("val").unwrap();
        assert_eq!(cs[val], Some(HighlightKind::Keyword));
        assert_eq!(cs[text.find("x(").unwrap()], Some(HighlightKind::Function));
    }

    #[test]
    fn multiline_string_carries_state() {
        let text = "val a = \"open\nstill\"\nval b = 1";
        let cs = colors(text, "kt");
        assert_eq!(cs[text.find("still").unwrap()], Some(HighlightKind::String));
        assert_eq!(
            cs[text.find("val b").unwrap()],
            Some(HighlightKind::Keyword)
        );
    }

    #[test]
    fn utf16_offsets_after_emoji_cjk_and_accents() {
        // 🚀 = 2 UTF-16 units, 漢 = 1, é = 1
        let text = "🚀 漢字 é val";
        let cs = colors(text, "kt");
        let val = text.find("val").unwrap();
        // byte index of "val" differs from its UTF-16 index (emoji is 4 bytes / 2 units)
        assert_ne!(val, text[..val].encode_utf16().count());
        assert_eq!(
            cs[text[..val].encode_utf16().count()],
            Some(HighlightKind::Keyword)
        );
        // the span in the wire format is UTF-16 too
        let span = highlight(text, "kt")
            .into_iter()
            .find(|s| s.kind == HighlightKind::Keyword)
            .unwrap();
        assert_eq!(span.start as usize, text[..val].encode_utf16().count());
    }

    #[test]
    fn html_tags_and_json_keys() {
        let html = "<div class=\"x\">";
        let cs = colors(html, "html");
        assert_eq!(cs[0], Some(HighlightKind::Tag));

        let json = "{\"key\": 1}";
        let cs = colors(json, "json");
        let key = json.find("\"key\"").unwrap();
        assert_eq!(cs[key], Some(HighlightKind::Property));
        assert_eq!(cs[json.find('1').unwrap()], Some(HighlightKind::Number));
    }

    #[test]
    fn incremental_reuses_unchanged_lines() {
        let text = "fun a() {\n  val x = 1\n}\n\nfun b() {\n  val y = 2\n}\n";
        let mut highlighter = Highlighter::new("kt");
        let full = highlighter.update(text);
        assert_eq!(
            highlighter.last_recomputed_lines(),
            text.split('\n').count()
        );

        // edit the first line: everything after the edit is re-checked until the states line up again
        let edited = text.replace("fun a()", "fun aa()");
        let after = highlighter.update(&edited);
        assert!(highlighter.last_recomputed_lines() < text.split('\n').count());
        assert_eq!(after, highlight(&edited, "kt"));
        assert_eq!(full.len(), after.len());
    }

    #[test]
    fn incremental_matches_full_after_edits() {
        let mut highlighter = Highlighter::new("kt");
        let mut text = String::from("val a = 1\n");
        highlighter.update(&text);
        for i in 0..20 {
            text.push_str(&format!("val v{i} = {i} // line\n"));
            let incremental = highlighter.update(&text);
            assert_eq!(incremental, highlight(&text, "kt"), "step {i}");
        }
        // an edit in the middle, a deletion and a language change all stay correct
        let edited = text.replace("val v5", "fun v5");
        assert_eq!(highlighter.update(&edited), highlight(&edited, "kt"));
        let shorter = &edited[..edited.len() / 2];
        assert_eq!(highlighter.update(shorter), highlight(shorter, "kt"));
        highlighter.set_language("json");
        assert_eq!(highlighter.update(shorter), highlight(shorter, "json"));
    }

    #[test]
    fn wire_round_trip_fields() {
        let spans = highlight("fun x()", "kt");
        let bytes = encode_highlight_spans(&spans);
        assert_eq!(
            u32::from_le_bytes(bytes[0..4].try_into().unwrap()),
            HIGHLIGHT_MAGIC
        );
        assert_eq!(
            u32::from_le_bytes(bytes[4..8].try_into().unwrap()) as usize,
            spans.len()
        );
        assert_eq!(bytes.len(), 8 + spans.len() * 9);
    }

    #[test]
    fn colored_helper_sanity() {
        assert_eq!(colored("val x", HighlightKind::Keyword), "val");
    }
}
