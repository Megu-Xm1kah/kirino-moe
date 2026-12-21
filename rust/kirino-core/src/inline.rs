//! Inline Markdown tokenizer mirroring `INLINE_MARKDOWN_PATTERN` and `buildRichAnnotatedString` in
//! `MarkdownContent.kt`.
//!
//! The tokenizer walks the text left to right and, at every position, tries the pattern's alternatives in their
//! order: Java's regex takes the leftmost match and, at one position, the first alternative that matches. The
//! matchers below follow that rule branch by branch (links, bare links, code, math, emphasis, HTML tags).
//!
//! Spans are UTF-16 code unit ranges, the indices Android's `AnnotatedString` uses: a Rust byte offset is
//! converted in one linear pass at the end, so emoji, CJK and accented text before a token never shift its span.

/// Magic and format version of the inline span wire format: "KMI" + version 1.
pub const INLINE_MAGIC: u32 = 0x4B4D_4901;

/// The token kinds of `buildRichAnnotatedString`, in the pattern's alternation order.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(u8)]
pub enum InlineKind {
    /// `[title](url)` Markdown link.
    Link = 0,
    /// `<a href="url">title</a>` HTML link.
    HtmlLink = 1,
    /// Bare `file:///path` link.
    BareFileLink = 2,
    /// Bare `conversation://id` link.
    BareConversationLink = 3,
    /// `` `code` `` inline code.
    InlineCode = 4,
    /// `<code>code</code>` HTML code.
    HtmlCode = 5,
    /// `$formula$` / `$$formula$$` inline math.
    InlineMath = 6,
    /// `\(formula\)` inline math.
    InlineMathParen = 7,
    /// `***text***` bold italic.
    BoldItalic = 8,
    /// `___text___` bold italic.
    BoldItalicUnderscore = 9,
    /// `**text**` bold.
    Bold = 10,
    /// `__text__` bold.
    BoldUnderscore = 11,
    /// `<b>text</b>`.
    HtmlBold = 12,
    /// `<strong>text</strong>`.
    HtmlStrong = 13,
    /// `~~text~~` strikethrough.
    Strike = 14,
    /// `<s>text</s>`.
    HtmlS = 15,
    /// `<del>text</del>`.
    HtmlDel = 16,
    /// `<strike>text</strike>`.
    HtmlStrike = 17,
    /// `<u>text</u>` underline.
    HtmlUnderline = 18,
    /// `*text*` italic.
    Italic = 19,
    /// `_text_` italic.
    ItalicUnderscore = 20,
    /// `<i>text</i>`.
    HtmlItalic = 21,
    /// `<em>text</em>`.
    HtmlEm = 22,
    /// `<kbd>text</kbd>`.
    HtmlKbd = 23,
}

/// One inline token: a UTF-16 code unit range `[start, end)` in the source text.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct InlineSpan {
    pub kind: InlineKind,
    pub start: u32,
    pub end: u32,
}

/// A span in UTF-8 byte offsets, before the UTF-16 conversion.
#[derive(Clone, Copy, Debug)]
struct RawSpan {
    kind: InlineKind,
    start: usize,
    end: usize,
}

/// Tokenizes inline Markdown, returning UTF-16 spans in source order (non-overlapping).
pub fn tokenize_inline(text: &str) -> Vec<InlineSpan> {
    let mut raw = Vec::new();
    let links = markdown_links(text);
    let mut i = 0;
    while i < text.len() {
        match match_at(text, i, &links) {
            Some((kind, end)) => {
                raw.push(RawSpan {
                    kind,
                    start: i,
                    end,
                });
                i = end;
            }
            None => i += next_char_len(text, i),
        }
    }
    to_utf16_spans(text, &raw)
}

/// Encodes spans for the Kotlin bridge: magic, count, then `kind u8, start u32, end u32` per span.
pub fn encode_inline_spans(spans: &[InlineSpan]) -> Vec<u8> {
    let mut out = Vec::with_capacity(8 + spans.len() * 9);
    out.extend_from_slice(&INLINE_MAGIC.to_le_bytes());
    out.extend_from_slice(&(spans.len() as u32).to_le_bytes());
    for span in spans {
        out.push(span.kind as u8);
        out.extend_from_slice(&span.start.to_le_bytes());
        out.extend_from_slice(&span.end.to_le_bytes());
    }
    out
}

// ---------------------------------------------------------------------------------------------------------------
// UTF-16 conversion
// ---------------------------------------------------------------------------------------------------------------

fn utf16_len(text: &str) -> usize {
    text.chars().map(|c| c.len_utf16()).sum()
}

/// Converts ordered, non-overlapping byte spans to UTF-16 spans in one linear pass over [text].
fn to_utf16_spans(text: &str, raw: &[RawSpan]) -> Vec<InlineSpan> {
    let mut out = Vec::with_capacity(raw.len());
    let mut byte = 0;
    let mut unit = 0;
    for span in raw {
        unit += utf16_len(&text[byte..span.start]);
        let start = unit;
        unit += utf16_len(&text[span.start..span.end]);
        out.push(InlineSpan {
            kind: span.kind,
            start: start as u32,
            end: unit as u32,
        });
        byte = span.end;
    }
    out
}

// ---------------------------------------------------------------------------------------------------------------
// Matching helpers
// ---------------------------------------------------------------------------------------------------------------

fn next_char_len(text: &str, i: usize) -> usize {
    text[i..].chars().next().map(|c| c.len_utf8()).unwrap_or(1)
}

fn starts_with_ci(text: &str, at: usize, needle: &str) -> bool {
    let hay = text.as_bytes();
    let want = needle.as_bytes();
    at <= hay.len()
        && hay.len() - at >= want.len()
        && hay[at..at + want.len()].eq_ignore_ascii_case(want)
}

/// Finds [needle] (ASCII) at or after [from], ignoring ASCII case.
fn find_ci(text: &str, from: usize, needle: &str) -> Option<usize> {
    let hay = text.as_bytes();
    let want = needle.as_bytes();
    if want.is_empty() || from > hay.len() || hay.len() - from < want.len() {
        return None;
    }
    (from..=hay.len() - want.len()).find(|&i| hay[i..i + want.len()].eq_ignore_ascii_case(want))
}

fn is_ascii_space(b: u8) -> bool {
    matches!(b, b' ' | b'\t' | b'\n' | 0x0B | 0x0C | b'\r')
}

/// The URL rule of the Markdown link alternative: a known scheme, an absolute path, or a scheme-less relative
/// path that contains a `/` or `.`.
fn valid_link_url(url: &str) -> bool {
    if url.is_empty() || url.chars().any(|c| c.is_whitespace() || c == ')') {
        return false;
    }
    let lower = url.to_ascii_lowercase();
    if lower.starts_with("http://")
        || lower.starts_with("https://")
        || lower.starts_with("file://")
        || lower.starts_with("conversation://")
    {
        return true;
    }
    if url.starts_with('/') {
        return true;
    }
    // (?![A-Za-z][A-Za-z0-9+.\-]*:): not a scheme-looking prefix
    if let Some(colon) = url.find(':') {
        let mut chars = url[..colon].chars();
        if let Some(first) = chars.next() {
            let scheme = first.is_ascii_alphabetic()
                && chars.all(|c| c.is_ascii_alphanumeric() || c == '+' || c == '.' || c == '-');
            if scheme {
                return false;
            }
        }
    }
    // (?=[^\s)]*[./])
    if !url.contains('.') && !url.contains('/') {
        return false;
    }
    // [A-Za-z0-9_.~\-]
    let first = url.chars().next().unwrap_or(' ');
    first.is_ascii_alphanumeric() || matches!(first, '_' | '.' | '~' | '-')
}

/// `\[(.*?)\]\((url)\)`: the first `](` whose URL is valid, but only when the label between
/// the brackets holds no other bracket (the non-greedy title must never swallow a later
/// `[file](url)`: in `[DONE] renamed [a.md](file:///x)` only `a.md` is the link).
fn match_markdown_link(text: &str, start: usize, links: &[(usize, usize)]) -> Option<usize> {
    if text.as_bytes()[start] != b'[' {
        return None;
    }
    // (close bracket, end after the paren) for every candidate with a valid URL, in text order.
    let first = links.partition_point(|&(close, _)| close < start + 1);
    let &(close, end) = links.get(first)?;
    if text[start + 1..close].contains(['[', ']']) {
        return None;
    }
    Some(end)
}

/// The `](` candidates of [text] whose URL passes [`valid_link_url`], as `(close bracket, end offset)`.
/// Built once per tokenize call: rescanning the rest of the text at every `[` was quadratic.
fn markdown_links(text: &str) -> Vec<(usize, usize)> {
    let mut links = Vec::new();
    let bytes = text.as_bytes();
    let mut search = 0;
    // The first ')' after a candidate is also the first one after every later candidate: sweep once.
    let mut paren = 0;
    while let Some(rel) = text[search..].find("](") {
        let close = search + rel;
        let url_start = close + 2;
        if paren < url_start {
            paren = url_start;
        }
        while paren < bytes.len() && bytes[paren] != b')' {
            paren += 1;
        }
        if paren >= bytes.len() {
            break;
        }
        if valid_link_url(&text[url_start..paren]) {
            links.push((close, paren + 1));
        }
        search = close + 2;
    }
    links
}

/// `<a\s+href=["'](url)["']\s*>(.*?)</a>`.
fn match_html_link(text: &str, start: usize) -> Option<usize> {
    if !starts_with_ci(text, start, "<a") {
        return None;
    }
    let bytes = text.as_bytes();
    let mut i = start + 2;
    let ws = i;
    while i < bytes.len() && is_ascii_space(bytes[i]) {
        i += 1;
    }
    if i == ws || !starts_with_ci(text, i, "href=") {
        return None;
    }
    i += 5;
    let quote = *bytes.get(i)?;
    if quote != b'"' && quote != b'\'' {
        return None;
    }
    i += 1;
    let url_start = i;
    while i < bytes.len() && bytes[i] != quote {
        i += 1;
    }
    if i >= bytes.len() {
        return None;
    }
    let url = &text[url_start..i];
    i += 1;
    while i < bytes.len() && is_ascii_space(bytes[i]) {
        i += 1;
    }
    if bytes.get(i) != Some(&b'>') {
        return None;
    }
    let lower = url.to_ascii_lowercase();
    if !(lower.starts_with("http://")
        || lower.starts_with("https://")
        || lower.starts_with("file://")
        || lower.starts_with("conversation://")
        || url.starts_with('/'))
    {
        return None;
    }
    let close = find_ci(text, i + 1, "</a>")?;
    Some(close + 4)
}

/// `<open>(.*?)<close>` with a literal tag pair (the pattern is case-insensitive).
fn match_tag_pair(text: &str, start: usize, open: &str, close: &str) -> Option<usize> {
    if !starts_with_ci(text, start, open) {
        return None;
    }
    let close_at = find_ci(text, start + open.len(), close)?;
    Some(close_at + close.len())
}

/// A bare link: the prefix then one or more `[a-zA-Z0-9_./\-#]`.
fn match_bare_link(text: &str, start: usize, prefix: &str) -> Option<usize> {
    if !starts_with_ci(text, start, prefix) {
        return None;
    }
    let bytes = text.as_bytes();
    let mut i = start + prefix.len();
    let first = i;
    while i < bytes.len() {
        let b = bytes[i];
        if b.is_ascii_alphanumeric() || matches!(b, b'_' | b'.' | b'/' | b'-' | b'#') {
            i += 1;
        } else {
            break;
        }
    }
    if i == first {
        None
    } else {
        Some(i)
    }
}

/// `` `([^`\n]+)` ``.
fn match_inline_code(text: &str, start: usize) -> Option<usize> {
    if text.as_bytes()[start] != b'`' {
        return None;
    }
    let bytes = text.as_bytes();
    let mut i = start + 1;
    while i < bytes.len() {
        match bytes[i] {
            b'\n' => return None,
            b'`' => return if i > start + 1 { Some(i + 1) } else { None },
            _ => i += 1,
        }
    }
    None
}

/// `(?:[$]{2}|[$](?!\s))([^$\n]+)(?:[$]{2}|(?<!\s)[$](?!\d))`.
fn match_inline_math(text: &str, start: usize) -> Option<usize> {
    let bytes = text.as_bytes();
    if bytes[start] != b'$' {
        return None;
    }
    let double_open = bytes.get(start + 1) == Some(&b'$');
    let content_start = if double_open { start + 2 } else { start + 1 };
    if !double_open {
        let next = text[content_start..].chars().next()?;
        if next.is_whitespace() || next == '$' || next == '\n' {
            return None;
        }
    }
    let mut i = content_start;
    while i < bytes.len() && bytes[i] != b'$' && bytes[i] != b'\n' {
        i += 1;
    }
    if i == content_start || bytes.get(i) != Some(&b'$') {
        return None;
    }
    if bytes.get(i + 1) == Some(&b'$') {
        return Some(i + 2);
    }
    let prev = text[..i].chars().next_back()?;
    if prev.is_whitespace() {
        return None;
    }
    if bytes
        .get(i + 1)
        .map(|b| b.is_ascii_digit())
        .unwrap_or(false)
    {
        return None;
    }
    Some(i + 1)
}

/// `\\\((.*?)\\\)`.
fn match_math_paren(text: &str, start: usize) -> Option<usize> {
    if !text[start..].starts_with("\\(") {
        return None;
    }
    find_ci(text, start + 2, "\\)").map(|i| i + 2)
}

/// `\*{2}(.+?)\*{2}`, `\*{3}` handled by the caller first.
fn match_star(text: &str, start: usize, count: usize) -> Option<usize> {
    let open = "*".repeat(count);
    if !text[start..].starts_with(&open) {
        return None;
    }
    let content_start = start + count;
    let mut search = content_start;
    while let Some(rel) = text[search..].find(&open) {
        let close = search + rel;
        if close > content_start {
            return Some(close + count);
        }
        search = close + 1;
    }
    None
}

/// `\*(?!\s)(.+?)(?<!\s)\*`.
fn match_star_italic(text: &str, start: usize) -> Option<usize> {
    if text.as_bytes()[start] != b'*' {
        return None;
    }
    let after = start + 1;
    let next = text[after..].chars().next()?;
    if next.is_whitespace() {
        return None;
    }
    let mut search = after;
    while let Some(rel) = text[search..].find('*') {
        let close = search + rel;
        if close > after {
            let prev = text[..close].chars().next_back().unwrap_or(' ');
            if !prev.is_whitespace() {
                return Some(close + 1);
            }
        }
        search = close + 1;
    }
    None
}

/// `__([^_\n]+)__` and `___([^_\n]+)___`.
fn match_underscore(text: &str, start: usize, count: usize) -> Option<usize> {
    let open = "_".repeat(count);
    if !text[start..].starts_with(&open) {
        return None;
    }
    let content_start = start + count;
    let rel = text[content_start..].find(|c: char| c == '_' || c == '\n')?;
    let close = content_start + rel;
    if close == content_start || text.as_bytes()[close] != b'_' {
        return None;
    }
    if text[close..].starts_with(&open) {
        Some(close + count)
    } else {
        None
    }
}

/// `_(?!\s)([^_\n]+?)(?<!\s)_`.
fn match_underscore_italic(text: &str, start: usize) -> Option<usize> {
    if text.as_bytes()[start] != b'_' {
        return None;
    }
    let after = start + 1;
    let next = text[after..].chars().next()?;
    if next.is_whitespace() {
        return None;
    }
    let rel = text[after..].find(|c: char| c == '_' || c == '\n')?;
    let close = after + rel;
    if close == after || text.as_bytes()[close] != b'_' {
        return None;
    }
    let prev = text[..close].chars().next_back()?;
    if prev.is_whitespace() {
        return None;
    }
    Some(close + 1)
}

/// `~~(.+?)~~`.
fn match_tilde(text: &str, start: usize) -> Option<usize> {
    if !text[start..].starts_with("~~") {
        return None;
    }
    let content_start = start + 2;
    let mut search = content_start;
    while let Some(rel) = text[search..].find("~~") {
        let close = search + rel;
        if close > content_start {
            return Some(close + 2);
        }
        search = close + 1;
    }
    None
}

/// Tries the pattern's alternatives at [i], in their order.
fn match_at(text: &str, i: usize, links: &[(usize, usize)]) -> Option<(InlineKind, usize)> {
    match text.as_bytes()[i] {
        b'[' => match_markdown_link(text, i, links).map(|end| (InlineKind::Link, end)),
        b'<' => match_html_link(text, i)
            .map(|end| (InlineKind::HtmlLink, end))
            .or_else(|| {
                match_tag_pair(text, i, "<code>", "</code>").map(|end| (InlineKind::HtmlCode, end))
            })
            .or_else(|| {
                match_tag_pair(text, i, "<b>", "</b>").map(|end| (InlineKind::HtmlBold, end))
            })
            .or_else(|| {
                match_tag_pair(text, i, "<strong>", "</strong>")
                    .map(|end| (InlineKind::HtmlStrong, end))
            })
            .or_else(|| match_tag_pair(text, i, "<s>", "</s>").map(|end| (InlineKind::HtmlS, end)))
            .or_else(|| {
                match_tag_pair(text, i, "<del>", "</del>").map(|end| (InlineKind::HtmlDel, end))
            })
            .or_else(|| {
                match_tag_pair(text, i, "<strike>", "</strike>")
                    .map(|end| (InlineKind::HtmlStrike, end))
            })
            .or_else(|| {
                match_tag_pair(text, i, "<u>", "</u>").map(|end| (InlineKind::HtmlUnderline, end))
            })
            .or_else(|| {
                match_tag_pair(text, i, "<i>", "</i>").map(|end| (InlineKind::HtmlItalic, end))
            })
            .or_else(|| {
                match_tag_pair(text, i, "<em>", "</em>").map(|end| (InlineKind::HtmlEm, end))
            })
            .or_else(|| {
                match_tag_pair(text, i, "<kbd>", "</kbd>").map(|end| (InlineKind::HtmlKbd, end))
            }),
        b'f' | b'F' => {
            match_bare_link(text, i, "file:///").map(|end| (InlineKind::BareFileLink, end))
        }
        b'c' | b'C' => match_bare_link(text, i, "conversation://")
            .map(|end| (InlineKind::BareConversationLink, end)),
        b'`' => match_inline_code(text, i).map(|end| (InlineKind::InlineCode, end)),
        b'$' => match_inline_math(text, i).map(|end| (InlineKind::InlineMath, end)),
        b'\\' => match_math_paren(text, i).map(|end| (InlineKind::InlineMathParen, end)),
        b'*' => match_star(text, i, 3)
            .map(|end| (InlineKind::BoldItalic, end))
            .or_else(|| match_star(text, i, 2).map(|end| (InlineKind::Bold, end)))
            .or_else(|| match_star_italic(text, i).map(|end| (InlineKind::Italic, end))),
        b'_' => match_underscore(text, i, 3)
            .map(|end| (InlineKind::BoldItalicUnderscore, end))
            .or_else(|| match_underscore(text, i, 2).map(|end| (InlineKind::BoldUnderscore, end)))
            .or_else(|| {
                match_underscore_italic(text, i).map(|end| (InlineKind::ItalicUnderscore, end))
            }),
        b'~' => match_tilde(text, i).map(|end| (InlineKind::Strike, end)),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn kinds(text: &str) -> Vec<(InlineKind, u32, u32)> {
        tokenize_inline(text)
            .iter()
            .map(|s| (s.kind, s.start, s.end))
            .collect()
    }

    #[test]
    fn plain_text_has_no_spans() {
        assert!(tokenize_inline("hello world").is_empty());
    }

    #[test]
    fn bold_and_italic() {
        assert_eq!(kinds("a **b** c"), vec![(InlineKind::Bold, 2, 7)]);
        assert_eq!(kinds("a *b* c"), vec![(InlineKind::Italic, 2, 5)]);
        assert_eq!(kinds("a ***b*** c"), vec![(InlineKind::BoldItalic, 2, 9)]);
        assert_eq!(kinds("a __b__ c"), vec![(InlineKind::BoldUnderscore, 2, 7)]);
        assert_eq!(kinds("a _b_ c"), vec![(InlineKind::ItalicUnderscore, 2, 5)]);
        assert_eq!(kinds("a ~~b~~ c"), vec![(InlineKind::Strike, 2, 7)]);
    }

    #[test]
    fn alternation_order_favors_the_earlier_branch() {
        // *** is tried before ** and *
        assert_eq!(kinds("***x***"), vec![(InlineKind::BoldItalic, 0, 7)]);
        // ** before *
        assert_eq!(kinds("**x**"), vec![(InlineKind::Bold, 0, 5)]);
    }

    #[test]
    fn links_bare_links_and_code() {
        assert_eq!(kinds("[t](https://e.com)"), vec![(InlineKind::Link, 0, 18)]);
        assert_eq!(kinds("[t](src/Foo.kt)"), vec![(InlineKind::Link, 0, 15)]);
        assert_eq!(kinds("[t](not a url)"), Vec::new());
        assert_eq!(
            kinds("file:///a/b.kt"),
            vec![(InlineKind::BareFileLink, 0, 14)]
        );
        assert_eq!(
            kinds("conversation://abc"),
            vec![(InlineKind::BareConversationLink, 0, 18)]
        );
        assert_eq!(kinds("`code`"), vec![(InlineKind::InlineCode, 0, 6)]);
        assert_eq!(
            kinds("<a href=\"https://e.com\">t</a>"),
            vec![(InlineKind::HtmlLink, 0, 29)]
        );
    }

    #[test]
    fn a_link_skips_invalid_candidates_without_rescanning() {
        // The first "](" has an invalid URL, so the link is the second one: a label never spans another bracket.
        assert_eq!(
            kinds("[a](not a url) [b](https://e.com)"),
            vec![(InlineKind::Link, 15, 33)]
        );
        // A long run of unmatched "[" must stay linear (the scan used to restart at every "[").
        assert!(kinds(&"[".repeat(100_000)).is_empty());
    }

    #[test]
    fn a_bracket_tag_before_a_link_stays_text() {
        // [DONE] is not a link just because a later [file](url) exists: only the file label links.
        let text = "[DONE] Renamed **momo** and updated [AGENTS.core.md](file:///example/AGENTS.core.md)";
        let links: Vec<_> = kinds(text).into_iter().filter(|k| k.0 == InlineKind::Link).collect();
        assert_eq!(links.len(), 1);
        let (_, start, end) = links[0];
        assert_eq!(&text[start as usize..end as usize], "[AGENTS.core.md](file:///example/AGENTS.core.md)");
    }

    #[test]
    fn math_needs_its_closing_rule() {
        assert_eq!(kinds("$x+1$"), vec![(InlineKind::InlineMath, 0, 5)]);
        assert_eq!(kinds("$$x+1$$"), vec![(InlineKind::InlineMath, 0, 7)]);
        assert_eq!(
            kinds("\\(x+1\\)"),
            vec![(InlineKind::InlineMathParen, 0, 7)]
        );
        // "$ x$": the opening $ is followed by a space
        assert!(tokenize_inline("$ x$").is_empty());
    }

    #[test]
    fn html_tags_by_alternation_order() {
        assert_eq!(kinds("<b>x</b>"), vec![(InlineKind::HtmlBold, 0, 8)]);
        assert_eq!(
            kinds("<strong>x</strong>"),
            vec![(InlineKind::HtmlStrong, 0, 18)]
        );
        assert_eq!(kinds("<s>x</s>"), vec![(InlineKind::HtmlS, 0, 8)]);
        assert_eq!(
            kinds("<strike>x</strike>"),
            vec![(InlineKind::HtmlStrike, 0, 18)]
        );
        assert_eq!(kinds("<kbd>x</kbd>"), vec![(InlineKind::HtmlKbd, 0, 12)]);
    }

    #[test]
    fn utf16_offsets_after_emoji() {
        // 🚀 is one char, two UTF-16 units, four UTF-8 bytes
        assert_eq!(kinds("🚀 **b**"), vec![(InlineKind::Bold, 3, 8)]);
        // a ZWJ sequence stays several code points, all counted in UTF-16 units
        assert_eq!(kinds("👩‍💻 `x`"), vec![(InlineKind::InlineCode, 6, 9)]);
    }

    #[test]
    fn utf16_offsets_after_cjk_and_accents() {
        // CJK: 3 bytes each in UTF-8, one UTF-16 unit each
        assert_eq!(kinds("漢字 *x*"), vec![(InlineKind::Italic, 3, 6)]);
        // é as one composed code point
        assert_eq!(kinds("café **x**"), vec![(InlineKind::Bold, 5, 10)]);
        // e + combining acute: two code points, still two UTF-16 units
        assert_eq!(kinds("cafe\u{0301} **x**"), vec![(InlineKind::Bold, 6, 11)]);
    }

    #[test]
    fn spans_are_ordered_and_non_overlapping() {
        let spans = tokenize_inline("a **b** `c` [d](https://e.com)");
        let mut last = 0;
        for span in &spans {
            assert!(span.start >= last, "{spans:?}");
            assert!(span.end > span.start);
            last = span.end;
        }
    }

    #[test]
    fn wire_round_trip_fields() {
        let spans = tokenize_inline("**a** 🚀 `b`");
        let bytes = encode_inline_spans(&spans);
        assert_eq!(
            u32::from_le_bytes(bytes[0..4].try_into().unwrap()),
            INLINE_MAGIC
        );
        assert_eq!(
            u32::from_le_bytes(bytes[4..8].try_into().unwrap()) as usize,
            spans.len()
        );
        let mut at = 8;
        for span in &spans {
            assert_eq!(bytes[at] as u32, span.kind as u32);
            assert_eq!(
                u32::from_le_bytes(bytes[at + 1..at + 5].try_into().unwrap()),
                span.start
            );
            assert_eq!(
                u32::from_le_bytes(bytes[at + 5..at + 9].try_into().unwrap()),
                span.end
            );
            at += 9;
        }
        assert_eq!(at, bytes.len());
    }
}
