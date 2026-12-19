//! Fuzzy and substring ranking for chat history and workspace search, on `nucleo-matcher`.
//!
//! The matcher is built once per call and reused for every candidate; haystacks
//! are viewed as `Utf32Str` without allocating a new string. Results are the
//! best `top_k` matches as `(index, score)` pairs, highest score first and then
//! the smaller index, encoded in the little-endian wire format below for
//! `NativeSearch.kt`.

use nucleo_matcher::pattern::{Atom, AtomKind, CaseMatching, Normalization, Pattern};
use nucleo_matcher::{Config, Matcher, Utf32Str};

/// Magic and format version of the search hit list: "KSE" + version 1.
pub const SEARCH_MAGIC: u32 = 0x4B53_4501;

/// One ranked candidate: its position in the input list and its match score.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct SearchHit {
    pub index: u32,
    pub score: u32,
}

fn sort_and_truncate(mut hits: Vec<SearchHit>, top_k: usize) -> Vec<SearchHit> {
    hits.sort_by(|a, b| b.score.cmp(&a.score).then(a.index.cmp(&b.index)));
    hits.truncate(top_k);
    hits
}

/// Fuzzy ranking (`nucleo`'s optimal fuzzy matcher). An empty pattern matches every candidate with score 0.
pub fn fuzzy_rank(pattern: &str, candidates: &[String], top_k: usize) -> Vec<SearchHit> {
    if top_k == 0 {
        return Vec::new();
    }
    let parsed = Pattern::new(
        pattern,
        CaseMatching::Ignore,
        Normalization::Smart,
        AtomKind::Fuzzy,
    );
    let mut matcher = Matcher::new(Config::DEFAULT);
    let mut buffer = Vec::new();
    let hits = candidates
        .iter()
        .enumerate()
        .filter_map(|(index, candidate)| {
            parsed
                .score(Utf32Str::new(candidate, &mut buffer), &mut matcher)
                .map(|score| SearchHit {
                    index: index as u32,
                    score,
                })
        })
        .collect();
    sort_and_truncate(hits, top_k)
}

/// Contiguous substring ranking: the whole pattern must appear in order without gaps.
pub fn substring_rank(pattern: &str, candidates: &[String], top_k: usize) -> Vec<SearchHit> {
    if top_k == 0 {
        return Vec::new();
    }
    let atom = Atom::new(
        pattern,
        CaseMatching::Ignore,
        Normalization::Smart,
        AtomKind::Substring,
        false,
    );
    let mut matcher = Matcher::new(Config::DEFAULT);
    let mut buffer = Vec::new();
    let hits = candidates
        .iter()
        .enumerate()
        .filter_map(|(index, candidate)| {
            atom.score(Utf32Str::new(candidate, &mut buffer), &mut matcher)
                .map(|score| SearchHit {
                    index: index as u32,
                    score: score as u32,
                })
        })
        .collect();
    sort_and_truncate(hits, top_k)
}

/// `magic, count, then (index, score)` per hit, all little endian.
pub fn encode_hits(hits: &[SearchHit]) -> Vec<u8> {
    let mut out = Vec::with_capacity(8 + hits.len() * 8);
    out.extend_from_slice(&SEARCH_MAGIC.to_le_bytes());
    out.extend_from_slice(&(hits.len() as u32).to_le_bytes());
    for hit in hits {
        out.extend_from_slice(&hit.index.to_le_bytes());
        out.extend_from_slice(&hit.score.to_le_bytes());
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn owned(values: &[&str]) -> Vec<String> {
        values.iter().map(|value| value.to_string()).collect()
    }

    #[test]
    fn fuzzy_ranks_the_better_match_first() {
        let candidates = owned(&["src/main/kotlin/Foo.kt", "docs/foo.md", "unrelated"]);
        let hits = fuzzy_rank("foo", &candidates, 10);
        assert_eq!(hits.len(), 2);
        assert!(hits.iter().all(|hit| hit.index != 2));
        assert!(hits[0].score >= hits[1].score);
    }

    #[test]
    fn fuzzy_handles_empty_inputs() {
        assert!(fuzzy_rank("foo", &[], 10).is_empty());
        assert!(fuzzy_rank("foo", &owned(&["foo"]), 0).is_empty());
        let all = fuzzy_rank("", &owned(&["a", "b"]), 10);
        assert_eq!(all.len(), 2);
        assert_eq!(all[0].index, 0);
        assert_eq!(all[1].index, 1);
    }

    #[test]
    fn fuzzy_is_unicode_aware() {
        let hits = fuzzy_rank("hello", &owned(&["héllo wörld", "nope"]), 10);
        assert_eq!(hits.len(), 1);
        assert_eq!(hits[0].index, 0);
        // normalization maps the haystack to the ASCII needle, not the other way around
        assert!(fuzzy_rank("wörld", &owned(&["hello world"]), 10).is_empty());
        assert_eq!(fuzzy_rank("world", &owned(&["hello wörld"]), 10).len(), 1);
    }

    #[test]
    fn substring_requires_a_contiguous_match() {
        let candidates = owned(&["foo bar", "foo   bar", "bar foo"]);
        let hits = substring_rank("foo bar", &candidates, 10);
        assert_eq!(hits.len(), 1);
        assert_eq!(hits[0].index, 0);
    }

    #[test]
    fn top_k_keeps_the_best_and_breaks_ties_by_index() {
        let candidates = owned(&["aaa", "aaa", "aaa", "aaa"]);
        let hits = fuzzy_rank("aaa", &candidates, 2);
        assert_eq!(hits.len(), 2);
        assert_eq!((hits[0].index, hits[1].index), (0, 1));
        assert_eq!(hits[0].score, hits[1].score);
    }

    #[test]
    fn wire_layout_is_little_endian() {
        let bytes = encode_hits(&[SearchHit {
            index: 3,
            score: 0x0102_0304,
        }]);
        assert_eq!(
            bytes,
            vec![
                0x01, 0x45, 0x53, 0x4B, // magic 0x4B534501
                1, 0, 0, 0, // one hit
                3, 0, 0, 0, // index
                4, 3, 2, 1, // score
            ]
        );
    }
}
