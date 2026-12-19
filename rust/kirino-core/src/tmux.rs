//! Terminal byte-stream helpers mirroring `TmuxControlParser.kt`.
//!
//! tmux control mode (`-CC`) escapes non-printable bytes of pane output as octal (`\033`, `\134`, ...), so a
//! chunk of terminal output has to be decoded byte by byte, never through a UTF-8 string. These are the exact
//! Kotlin algorithms, on slices instead of whole arrays.

/// Decodes tmux `-CC` octal escapes (`\nnn`) into raw bytes: the whole input.
pub fn decode_octal_bytes(input: &[u8]) -> Vec<u8> {
    decode_octal_bytes_range(input, 0, input.len()).unwrap_or_default()
}

/// Decodes `input[offset..offset + length]`: `None` when the range does not fit the input.
pub fn decode_octal_bytes_range(input: &[u8], offset: usize, length: usize) -> Option<Vec<u8>> {
    let end = offset.checked_add(length)?;
    if end > input.len() {
        return None;
    }
    let mut out = Vec::with_capacity(length);
    let mut i = offset;
    while i < end {
        let b = input[i];
        if b == b'\\'
            && i + 3 < end
            && is_octal_digit(input[i + 1])
            && is_octal_digit(input[i + 2])
            && is_octal_digit(input[i + 3])
        {
            let value = ((input[i + 1] - b'0') & 0x07) << 6
                | ((input[i + 2] - b'0') & 0x07) << 3
                | ((input[i + 3] - b'0') & 0x07);
            out.push(value);
            i += 4;
        } else {
            out.push(b);
            i += 1;
        }
    }
    Some(out)
}

/// Encodes bytes as space-separated hex pairs for `send-keys -H` ("1b 5b 41"): the whole input.
pub fn encode_to_hex(bytes: &[u8]) -> String {
    encode_to_hex_range(bytes, 0, bytes.len()).unwrap_or_default()
}

/// Encodes `bytes[offset..offset + count]`; an empty string when `count <= 0`, `None` when the range is invalid.
pub fn encode_to_hex_range(bytes: &[u8], offset: usize, count: usize) -> Option<String> {
    if count == 0 {
        return Some(String::new());
    }
    let end = offset.checked_add(count)?;
    if end > bytes.len() {
        return None;
    }
    let mut out = String::with_capacity(count * 3);
    for (i, b) in bytes[offset..end].iter().enumerate() {
        if i > 0 {
            out.push(' ');
        }
        out.push_str(&format!("{b:02x}"));
    }
    Some(out)
}

/// Strips GNU Screen / tmux window-title sequences (`ESC k <title>` ended by `ESC \` or BEL) that shells print
/// as literal text in terminals without window-title support.
pub fn strip_screen_title(data: &[u8]) -> Vec<u8> {
    if data.is_empty() {
        return Vec::new();
    }
    // no ESC k pair: the data is returned as it is
    if !data.windows(2).any(|pair| pair == [0x1B, b'k']) {
        return data.to_vec();
    }
    let mut out = Vec::with_capacity(data.len());
    let mut i = 0;
    let n = data.len();
    while i < n {
        if i + 1 < n && data[i] == 0x1B && data[i + 1] == b'k' {
            i += 2;
            while i < n {
                if data[i] == 0x07 {
                    i += 1;
                    break;
                }
                if data[i] == 0x1B && i + 1 < n && data[i + 1] == b'\\' {
                    i += 2;
                    break;
                }
                i += 1;
            }
        } else {
            out.push(data[i]);
            i += 1;
        }
    }
    out
}

fn is_octal_digit(b: u8) -> bool {
    (b'0'..=b'7').contains(&b)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn octal_escapes_decode_to_bytes() {
        assert_eq!(decode_octal_bytes(b"\\033[31mred"), b"\x1b[31mred");
        // \134 is a backslash, kept as one byte
        assert_eq!(decode_octal_bytes(b"a\\134b"), b"a\\b");
        // an incomplete escape stays literal
        assert_eq!(decode_octal_bytes(b"a\\12"), b"a\\12");
        // non-octal digits after the backslash stay literal
        assert_eq!(decode_octal_bytes(b"\\089"), b"\\089");
        // UTF-8 bytes pass through untouched
        assert_eq!(decode_octal_bytes("🚀".as_bytes()), "🚀".as_bytes());
    }

    #[test]
    fn octal_ranges_are_bounded() {
        let data = b"xx\\101yy";
        assert_eq!(decode_octal_bytes_range(data, 2, 4), Some(b"A".to_vec()));
        assert_eq!(decode_octal_bytes_range(data, 2, 99), None);
        assert_eq!(decode_octal_bytes_range(data, 99, 1), None);
        // the end of the range stops an escape that would continue past it
        assert_eq!(
            decode_octal_bytes_range(b"\\101", 0, 3),
            Some(b"\\10".to_vec())
        );
    }

    #[test]
    fn hex_encoding_is_space_separated_pairs() {
        assert_eq!(encode_to_hex(b"\x1b[A"), "1b 5b 41");
        assert_eq!(encode_to_hex(b"\x00\x0a\xff"), "00 0a ff");
        assert_eq!(encode_to_hex(b""), "");
        assert_eq!(
            encode_to_hex_range(b"abcd", 1, 2),
            Some("62 63".to_string())
        );
        assert_eq!(encode_to_hex_range(b"abcd", 3, 5), None);
        assert_eq!(encode_to_hex_range(b"abcd", 0, 0), Some(String::new()));
    }

    #[test]
    fn screen_titles_are_stripped() {
        // ESC k title BEL
        assert_eq!(strip_screen_title(b"\x1bkmy title\x07hello"), b"hello");
        // ESC k title ESC \
        assert_eq!(strip_screen_title(b"\x1bkmy title\x1b\\hello"), b"hello");
        // an unterminated title eats the rest, like the Kotlin loop
        assert_eq!(strip_screen_title(b"\x1bktitle"), b"");
        // no title: the exact bytes come back
        let plain = b"\x1b[31mred\x1b[0m";
        assert_eq!(strip_screen_title(plain), plain);
        // a plain ESC that is not a title stays
        assert_eq!(strip_screen_title(b"\x1b[1m\x1bk t\x07x"), b"\x1b[1mx");
    }
}
