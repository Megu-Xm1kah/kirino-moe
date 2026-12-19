//! Hybrid local recall: BM25 over document text plus cosine similarity over vectors.
//!
//! The request is one JSON document (query, documents with text and optional
//! vectors, top-K and weights). BM25 uses `k1 = 1.2`, `b = 0.75`; its scores are
//! divided by the best BM25 score of the request before mixing so the two
//! weights are comparable. Cosine is the plain f32 dot product over the norms;
//! missing, mismatched or zero vectors score 0. Hits with a score of 0 or less
//! are dropped, then the best `topK` are kept (score descending, index ascending).

use serde::Deserialize;

/// Magic and format version of the recall hit list: "KRE" + version 1.
pub const RECALL_MAGIC: u32 = 0x4B52_4501;

/// BM25 term-frequency saturation.
const K1: f32 = 1.2;
/// BM25 document-length normalization.
const B: f32 = 0.75;

fn default_top_k() -> usize {
    10
}

fn default_weight() -> f32 {
    1.0
}

#[derive(Clone, Debug, Deserialize)]
pub struct RecallDocument {
    #[serde(default)]
    pub text: String,
    #[serde(default)]
    pub vector: Vec<f32>,
}

#[derive(Clone, Debug, Deserialize)]
pub struct RecallRequest {
    #[serde(default)]
    pub query: String,
    #[serde(default)]
    pub documents: Vec<RecallDocument>,
    #[serde(default = "default_top_k", rename = "topK")]
    pub top_k: usize,
    #[serde(default = "default_weight", rename = "bm25Weight")]
    pub bm25_weight: f32,
    #[serde(default = "default_weight", rename = "cosineWeight")]
    pub cosine_weight: f32,
    #[serde(default, rename = "queryVector")]
    pub query_vector: Vec<f32>,
}

/// One recalled document: its input position and hybrid score.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct RecallHit {
    pub index: u32,
    pub score: f32,
}

/// Lowercased alphanumeric words: anything else separates tokens.
fn tokenize(text: &str) -> Vec<String> {
    text.split(|c: char| !c.is_alphanumeric())
        .filter(|token| !token.is_empty())
        .map(|token| token.to_lowercase())
        .collect()
}

fn unique(mut terms: Vec<String>) -> Vec<String> {
    let mut seen = Vec::new();
    terms.retain(|term| {
        if seen.contains(term) {
            false
        } else {
            seen.push(term.clone());
            true
        }
    });
    terms
}

fn bm25_scores(query: &str, documents: &[RecallDocument]) -> Vec<f32> {
    let query_terms = unique(tokenize(query));
    let mut scores = vec![0.0f32; documents.len()];
    if query_terms.is_empty() || documents.is_empty() {
        return scores;
    }
    let tokenized: Vec<Vec<String>> = documents.iter().map(|doc| tokenize(&doc.text)).collect();
    let total: usize = tokenized.iter().map(Vec::len).sum();
    let average_length = if total == 0 {
        1.0
    } else {
        total as f32 / documents.len() as f32
    };
    let count = documents.len() as f32;
    for term in &query_terms {
        let document_frequency = tokenized
            .iter()
            .filter(|tokens| tokens.iter().any(|token| token == term))
            .count() as f32;
        if document_frequency == 0.0 {
            continue;
        }
        let idf = (1.0 + (count - document_frequency + 0.5) / (document_frequency + 0.5)).ln();
        for (index, tokens) in tokenized.iter().enumerate() {
            let frequency = tokens.iter().filter(|token| *token == term).count() as f32;
            if frequency == 0.0 {
                continue;
            }
            let length = tokens.len() as f32;
            let denominator = frequency + K1 * (1.0 - B + B * length / average_length);
            scores[index] += idf * frequency * (K1 + 1.0) / denominator;
        }
    }
    scores
}

fn cosine(a: &[f32], b: &[f32]) -> f32 {
    if a.is_empty() || a.len() != b.len() {
        return 0.0;
    }
    let (mut dot, mut norm_a, mut norm_b) = (0.0f32, 0.0f32, 0.0f32);
    for (x, y) in a.iter().zip(b) {
        dot += x * y;
        norm_a += x * x;
        norm_b += y * y;
    }
    let denominator = norm_a.sqrt() * norm_b.sqrt();
    if denominator <= 0.0 || !denominator.is_finite() {
        return 0.0;
    }
    let value = dot / denominator;
    if value.is_finite() {
        value.clamp(-1.0, 1.0)
    } else {
        0.0
    }
}

/// Ranks the request's documents and keeps the best `topK` positive scores.
pub fn rank(request: &RecallRequest) -> Vec<RecallHit> {
    if request.top_k == 0 || request.documents.is_empty() {
        return Vec::new();
    }
    let bm25 = bm25_scores(&request.query, &request.documents);
    let best_bm25 = bm25.iter().copied().fold(0.0f32, f32::max);
    let mut hits: Vec<RecallHit> = request
        .documents
        .iter()
        .enumerate()
        .filter_map(|(index, document)| {
            let text_score = if best_bm25 > 0.0 {
                bm25[index] / best_bm25
            } else {
                0.0
            };
            let vector_score = cosine(&request.query_vector, &document.vector);
            let score = request.bm25_weight * text_score + request.cosine_weight * vector_score;
            if score > 0.0 && score.is_finite() {
                Some(RecallHit {
                    index: index as u32,
                    score,
                })
            } else {
                None
            }
        })
        .collect();
    hits.sort_by(|a, b| {
        b.score
            .partial_cmp(&a.score)
            .unwrap_or(std::cmp::Ordering::Equal)
            .then(a.index.cmp(&b.index))
    });
    hits.truncate(request.top_k);
    hits
}

/// Parses the JSON request and ranks it; `None` on malformed JSON or a non-object request.
pub fn parse_and_rank(request_json: &str) -> Option<Vec<RecallHit>> {
    let value: serde_json::Value = serde_json::from_str(request_json).ok()?;
    if !value.is_object() {
        return None;
    }
    let request: RecallRequest = serde_json::from_value(value).ok()?;
    Some(rank(&request))
}

/// `magic, count, then (index, f32 score bits)` per hit, all little endian.
pub fn encode_hits(hits: &[RecallHit]) -> Vec<u8> {
    let mut out = Vec::with_capacity(8 + hits.len() * 8);
    out.extend_from_slice(&RECALL_MAGIC.to_le_bytes());
    out.extend_from_slice(&(hits.len() as u32).to_le_bytes());
    for hit in hits {
        out.extend_from_slice(&hit.index.to_le_bytes());
        out.extend_from_slice(&hit.score.to_bits().to_le_bytes());
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn document(text: &str) -> RecallDocument {
        RecallDocument {
            text: text.into(),
            vector: Vec::new(),
        }
    }

    fn request(query: &str, documents: Vec<RecallDocument>) -> RecallRequest {
        RecallRequest {
            query: query.into(),
            documents,
            top_k: 10,
            bm25_weight: 1.0,
            cosine_weight: 1.0,
            query_vector: Vec::new(),
        }
    }

    #[test]
    fn bm25_ranks_the_relevant_document_first() {
        let request = request(
            "rust android",
            vec![
                document("rust android jni bridge"),
                document("android kotlin compose"),
                document("cooking pasta"),
            ],
        );
        let hits = rank(&request);
        assert_eq!(
            hits.iter().map(|hit| hit.index).collect::<Vec<_>>(),
            vec![0, 1]
        );
        assert!(hits[0].score >= hits[1].score);
    }

    #[test]
    fn bm25_prefers_term_frequency_and_shorter_documents() {
        let request = request(
            "memory",
            vec![
                document("memory"),
                document("memory memory memory"),
                document("memory and a very long unrelated tail of words here"),
            ],
        );
        let hits = rank(&request);
        assert_eq!(hits[0].index, 1);
        assert_eq!(hits[1].index, 0);
        assert_eq!(hits[2].index, 2);
    }

    #[test]
    fn cosine_ranks_vectors_and_drops_negative_similarity() {
        let request = RecallRequest {
            query: String::new(),
            documents: vec![
                RecallDocument {
                    text: String::new(),
                    vector: vec![1.0, 0.0],
                },
                RecallDocument {
                    text: String::new(),
                    vector: vec![0.0, 1.0],
                },
                RecallDocument {
                    text: String::new(),
                    vector: vec![-1.0, 0.0],
                },
            ],
            top_k: 10,
            bm25_weight: 0.0,
            cosine_weight: 1.0,
            query_vector: vec![1.0, 0.0],
        };
        let hits = rank(&request);
        assert_eq!(hits.len(), 1);
        assert_eq!(hits[0].index, 0);
        assert_eq!(hits[0].score, 1.0);
    }

    #[test]
    fn hybrid_combines_both_signals() {
        let mut text_heavy = document("rust rust rust");
        text_heavy.vector = vec![0.0, 1.0];
        let mut vector_heavy = document("unrelated");
        vector_heavy.vector = vec![1.0, 0.0];
        let request = RecallRequest {
            query: "rust".into(),
            documents: vec![text_heavy, vector_heavy],
            top_k: 10,
            bm25_weight: 1.0,
            cosine_weight: 0.0,
            query_vector: vec![1.0, 0.0],
        };
        assert_eq!(rank(&request)[0].index, 0);
        let mut request = request;
        request.bm25_weight = 0.0;
        request.cosine_weight = 1.0;
        assert_eq!(rank(&request)[0].index, 1);
    }

    #[test]
    fn tokenizer_is_unicode_and_case_insensitive() {
        let request = request("héllo wörld", vec![document("HÉLLO, WÖRLD!")]);
        let hits = rank(&request);
        assert_eq!(hits.len(), 1);
        assert!(hits[0].score > 0.0);
    }

    #[test]
    fn empty_inputs_and_limits() {
        assert!(rank(&request("", vec![])).is_empty());
        assert!(rank(&request("rust", vec![document("rust")])).len() == 1);
        let mut limited = request("rust", vec![document("rust"), document("rust")]);
        limited.top_k = 1;
        assert_eq!(rank(&limited).len(), 1);
        limited.top_k = 0;
        assert!(rank(&limited).is_empty());
    }

    #[test]
    fn mismatched_or_zero_vectors_score_zero() {
        let mut request = request(
            "rust",
            vec![RecallDocument {
                text: "rust".into(),
                vector: vec![0.0, 0.0],
            }],
        );
        request.query_vector = vec![1.0, 0.0];
        let hits = rank(&request);
        assert_eq!(hits.len(), 1);
        assert_eq!(hits[0].score, 1.0);
        request.query_vector = vec![1.0];
        assert_eq!(rank(&request)[0].score, 1.0);
    }

    #[test]
    fn json_request_uses_defaults_and_rejects_garbage() {
        let hits =
            parse_and_rank(r#"{"query": "rust", "documents": [{"text": "rust"}]}"#).expect("json");
        assert_eq!(hits.len(), 1);
        assert_eq!(hits[0].index, 0);
        assert_eq!(parse_and_rank("{not json"), None);
        assert_eq!(parse_and_rank("[]"), None);
    }

    #[test]
    fn wire_layout_is_little_endian() {
        let bytes = encode_hits(&[RecallHit {
            index: 2,
            score: 0.5,
        }]);
        assert_eq!(&bytes[..4], &RECALL_MAGIC.to_le_bytes());
        assert_eq!(&bytes[4..8], &1u32.to_le_bytes());
        assert_eq!(&bytes[8..12], &2u32.to_le_bytes());
        assert_eq!(&bytes[12..16], &0.5f32.to_bits().to_le_bytes());
    }
}
