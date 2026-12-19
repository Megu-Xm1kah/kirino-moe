//! kirino-core: the native engines behind the `data/nativecore` bridges.
//!
//! - `markdown` / `wire`: the block Markdown parser behind `NativeMarkdown.kt` (Phase 1).
//! - `inline`: inline Markdown spans (Phase 2).
//! - `highlight`: the IDE syntax highlighter with incremental line states (Phase 2).
//! - `tmux`: terminal byte-stream decoding (Phase 4).
//! - `diff`: line and word diffs on the `similar` crate (Phase 4).
//! - `trajectory`: trajectory/transcript scanning for `TrajectoryParser.kt` (Phase 3).
//! - `search`: fuzzy and substring ranking on `nucleo-matcher` (Phase 5).
//! - `scrub`: secret scrubbing and safety command matching (Phase 10).
//! - `recall`: hybrid BM25 + cosine ranking (Phase 11).
//!
//! Every JNI entry point catches panics and returns null / 0: native code never unwinds into the JVM, and the
//! Kotlin bridge falls back to its own implementation.

pub mod diff;
pub mod highlight;
pub mod inline;
pub mod markdown;
pub mod recall;
pub mod scrub;
pub mod search;
pub mod tmux;
pub mod trajectory;
pub mod wire;

pub use markdown::{parse_markdown_blocks, RawBlock};
pub use wire::{encode_blocks, MAGIC};

use jni::objects::{JByteArray, JClass, JObjectArray, JString};
use jni::sys::{jboolean, jbyteArray, jint, jlong, jstring};
use jni::JNIEnv;
use std::collections::HashMap;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::ptr;
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::{Mutex, MutexGuard, OnceLock};

/// `NativeMarkdown.nativeParseBlocks(input: String): ByteArray?`
///
/// Parses and encodes the blocks. Any failure (bad input, a panic, an allocation error in the JNI copy) returns
/// null so the Kotlin side falls back to its own parser instead of crashing the app.
#[no_mangle]
pub extern "system" fn Java_ai_antigem_data_nativecore_NativeMarkdown_nativeParseBlocks(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    input: JString<'_>,
) -> jbyteArray {
    // A panic must never unwind into the JVM: catch it and report null.
    let outcome = catch_unwind(AssertUnwindSafe(|| {
        let text: String = match env.get_string(&input) {
            Ok(text) => text.into(),
            Err(_) => return ptr::null_mut(),
        };
        let blocks = parse_markdown_blocks(&text);
        let bytes = encode_blocks(&blocks);
        byte_array_or_null(&env, &bytes)
    }));
    outcome.unwrap_or(ptr::null_mut())
}

/// `NativeMarkdown.nativeParseInlineSpans(input: String): ByteArray?`
#[no_mangle]
pub extern "system" fn Java_ai_antigem_data_nativecore_NativeMarkdown_nativeParseInlineSpans(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    input: JString<'_>,
) -> jbyteArray {
    let outcome = catch_unwind(AssertUnwindSafe(|| {
        let text: String = match env.get_string(&input) {
            Ok(text) => text.into(),
            Err(_) => return ptr::null_mut(),
        };
        let spans = inline::tokenize_inline(&text);
        byte_array_or_null(&env, &inline::encode_inline_spans(&spans))
    }));
    outcome.unwrap_or(ptr::null_mut())
}

// ---------------------------------------------------------------------------------------------------------------
// The syntax highlighter's handles: one incremental engine per open editor, created by Kotlin and destroyed by it
// ---------------------------------------------------------------------------------------------------------------

fn highlighters() -> &'static Mutex<HashMap<i64, highlight::Highlighter>> {
    static HIGHLIGHTERS: OnceLock<Mutex<HashMap<i64, highlight::Highlighter>>> = OnceLock::new();
    HIGHLIGHTERS.get_or_init(|| Mutex::new(HashMap::new()))
}

static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);

/// A poisoned lock still holds valid engines: recover the map instead of failing the call.
fn lock_highlighters() -> MutexGuard<'static, HashMap<i64, highlight::Highlighter>> {
    highlighters()
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner())
}

/// `NativeHighlight.nativeCreate(ext: String): Long` (0 when it cannot be created).
#[no_mangle]
pub extern "system" fn Java_ai_antigem_data_nativecore_NativeHighlight_nativeCreate(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    ext: JString<'_>,
) -> jlong {
    let outcome = catch_unwind(AssertUnwindSafe(|| {
        let ext: String = match env.get_string(&ext) {
            Ok(text) => text.into(),
            Err(_) => return 0,
        };
        let handle = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
        lock_highlighters().insert(handle, highlight::Highlighter::new(&ext));
        handle
    }));
    outcome.unwrap_or(0)
}

/// `NativeHighlight.nativeUpdate(handle: Long, text: String): ByteArray?`
#[no_mangle]
pub extern "system" fn Java_ai_antigem_data_nativecore_NativeHighlight_nativeUpdate(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    text: JString<'_>,
) -> jbyteArray {
    let outcome = catch_unwind(AssertUnwindSafe(|| {
        let text: String = match env.get_string(&text) {
            Ok(text) => text.into(),
            Err(_) => return ptr::null_mut(),
        };
        let spans = {
            let mut engines = lock_highlighters();
            match engines.get_mut(&handle) {
                Some(engine) => engine.update(&text),
                None => return ptr::null_mut(),
            }
        };
        byte_array_or_null(&env, &highlight::encode_highlight_spans(&spans))
    }));
    outcome.unwrap_or(ptr::null_mut())
}

/// `NativeHighlight.nativeDestroy(handle: Long)`
#[no_mangle]
pub extern "system" fn Java_ai_antigem_data_nativecore_NativeHighlight_nativeDestroy(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        lock_highlighters().remove(&handle);
    }));
}

// ---------------------------------------------------------------------------------------------------------------
// Terminal byte streams
// ---------------------------------------------------------------------------------------------------------------

/// `NativeTmux.nativeDecodeOctalBytes(input: ByteArray, offset: Int, length: Int): ByteArray?`
#[no_mangle]
pub extern "system" fn Java_ai_antigem_data_nativecore_NativeTmux_nativeDecodeOctalBytes(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
    input: JByteArray<'_>,
    offset: jint,
    length: jint,
) -> jbyteArray {
    let outcome = catch_unwind(AssertUnwindSafe(|| {
        let bytes = match env.convert_byte_array(&input) {
            Ok(bytes) => bytes,
            Err(_) => return ptr::null_mut(),
        };
        if offset < 0 || length < 0 {
            return ptr::null_mut();
        }
        match tmux::decode_octal_bytes_range(&bytes, offset as usize, length as usize) {
            Some(decoded) => byte_array_or_null(&env, &decoded),
            None => ptr::null_mut(),
        }
    }));
    outcome.unwrap_or(ptr::null_mut())
}

/// `NativeTmux.nativeEncodeToHex(input: ByteArray, offset: Int, count: Int): String?`
#[no_mangle]
pub extern "system" fn Java_ai_antigem_data_nativecore_NativeTmux_nativeEncodeToHex(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
    input: JByteArray<'_>,
    offset: jint,
    count: jint,
) -> jstring {
    let outcome = catch_unwind(AssertUnwindSafe(|| {
        let bytes = match env.convert_byte_array(&input) {
            Ok(bytes) => bytes,
            Err(_) => return ptr::null_mut(),
        };
        if offset < 0 || count < 0 {
            return ptr::null_mut();
        }
        match tmux::encode_to_hex_range(&bytes, offset as usize, count as usize) {
            Some(hex) => match env.new_string(hex) {
                Ok(text) => text.into_raw(),
                Err(_) => ptr::null_mut(),
            },
            None => ptr::null_mut(),
        }
    }));
    outcome.unwrap_or(ptr::null_mut())
}

/// `NativeTmux.nativeStripScreenTitle(input: ByteArray): ByteArray?`
#[no_mangle]
pub extern "system" fn Java_ai_antigem_data_nativecore_NativeTmux_nativeStripScreenTitle(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
    input: JByteArray<'_>,
) -> jbyteArray {
    let outcome = catch_unwind(AssertUnwindSafe(|| {
        let bytes = match env.convert_byte_array(&input) {
            Ok(bytes) => bytes,
            Err(_) => return ptr::null_mut(),
        };
        byte_array_or_null(&env, &tmux::strip_screen_title(&bytes))
    }));
    outcome.unwrap_or(ptr::null_mut())
}

// ---------------------------------------------------------------------------------------------------------------
// Diffs
// ---------------------------------------------------------------------------------------------------------------

/// `NativeDiff.nativeDiffLines(oldText: String, newText: String, patience: Boolean): ByteArray?`
#[no_mangle]
pub extern "system" fn Java_ai_antigem_data_nativecore_NativeDiff_nativeDiffLines(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    old_text: JString<'_>,
    new_text: JString<'_>,
    patience: jboolean,
) -> jbyteArray {
    let outcome = catch_unwind(AssertUnwindSafe(|| {
        let old: String = match env.get_string(&old_text) {
            Ok(text) => text.into(),
            Err(_) => return ptr::null_mut(),
        };
        let new: String = match env.get_string(&new_text) {
            Ok(text) => text.into(),
            Err(_) => return ptr::null_mut(),
        };
        let ops = diff::diff_lines(&old, &new, patience != 0);
        byte_array_or_null(&env, &diff::encode_diff_ops(&ops))
    }));
    outcome.unwrap_or(ptr::null_mut())
}

/// `NativeDiff.nativeDiffWords(oldText: String, newText: String): ByteArray?`
#[no_mangle]
pub extern "system" fn Java_ai_antigem_data_nativecore_NativeDiff_nativeDiffWords(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    old_text: JString<'_>,
    new_text: JString<'_>,
) -> jbyteArray {
    let outcome = catch_unwind(AssertUnwindSafe(|| {
        let old: String = match env.get_string(&old_text) {
            Ok(text) => text.into(),
            Err(_) => return ptr::null_mut(),
        };
        let new: String = match env.get_string(&new_text) {
            Ok(text) => text.into(),
            Err(_) => return ptr::null_mut(),
        };
        let ops = diff::diff_words(&old, &new);
        byte_array_or_null(&env, &diff::encode_word_ops(&ops))
    }));
    outcome.unwrap_or(ptr::null_mut())
}

// ---------------------------------------------------------------------------------------------------------------
// Trajectories
// ---------------------------------------------------------------------------------------------------------------

/// `NativeTrajectory.nativeNormalizeToolName(name: String): String?`
#[no_mangle]
pub extern "system" fn Java_ai_antigem_data_nativecore_NativeTrajectory_nativeNormalizeToolName(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    name: JString<'_>,
) -> jstring {
    let outcome = catch_unwind(AssertUnwindSafe(|| {
        let name: String = match env.get_string(&name) {
            Ok(text) => text.into(),
            Err(_) => return ptr::null_mut(),
        };
        string_or_null(&env, &trajectory::normalize_tool_name(&name))
    }));
    outcome.unwrap_or(ptr::null_mut())
}

/// `NativeTrajectory.nativeSummarizeSteps(stepsJson: String): ByteArray?`
#[no_mangle]
pub extern "system" fn Java_ai_antigem_data_nativecore_NativeTrajectory_nativeSummarizeSteps(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    steps_json: JString<'_>,
) -> jbyteArray {
    let outcome = catch_unwind(AssertUnwindSafe(|| {
        let json: String = match env.get_string(&steps_json) {
            Ok(text) => text.into(),
            Err(_) => return ptr::null_mut(),
        };
        let steps: serde_json::Value = match serde_json::from_str(&json) {
            Ok(value) => value,
            Err(_) => return ptr::null_mut(),
        };
        match trajectory::summarize_steps(&steps) {
            Some(summaries) => byte_array_or_null(&env, &trajectory::encode_summaries(&summaries)),
            None => ptr::null_mut(),
        }
    }));
    outcome.unwrap_or(ptr::null_mut())
}

/// `NativeTrajectory.nativeExtractAttachments(userText: String): ByteArray?`
#[no_mangle]
pub extern "system" fn Java_ai_antigem_data_nativecore_NativeTrajectory_nativeExtractAttachments(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    user_text: JString<'_>,
) -> jbyteArray {
    let outcome = catch_unwind(AssertUnwindSafe(|| {
        let text: String = match env.get_string(&user_text) {
            Ok(text) => text.into(),
            Err(_) => return ptr::null_mut(),
        };
        let attachments = trajectory::extract_attachments(&text);
        byte_array_or_null(&env, &trajectory::encode_attachments(&attachments))
    }));
    outcome.unwrap_or(ptr::null_mut())
}

/// `NativeTrajectory.nativeExtractStepError(stepJson: String): ByteArray?`
#[no_mangle]
pub extern "system" fn Java_ai_antigem_data_nativecore_NativeTrajectory_nativeExtractStepError(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    step_json: JString<'_>,
) -> jbyteArray {
    let outcome = catch_unwind(AssertUnwindSafe(|| {
        let json: String = match env.get_string(&step_json) {
            Ok(text) => text.into(),
            Err(_) => return ptr::null_mut(),
        };
        match trajectory::extract_step_error_json(&json) {
            Some(error) => byte_array_or_null(&env, &trajectory::encode_step_error(&error)),
            None => ptr::null_mut(),
        }
    }));
    outcome.unwrap_or(ptr::null_mut())
}

// ---------------------------------------------------------------------------------------------------------------
// Search
// ---------------------------------------------------------------------------------------------------------------

fn read_string_array(env: &mut JNIEnv<'_>, array: &JObjectArray<'_>) -> Option<Vec<String>> {
    let length = env.get_array_length(array).ok()?;
    let mut values = Vec::with_capacity(length.max(0) as usize);
    for index in 0..length {
        let element = env.get_object_array_element(array, index).ok()?;
        if element.is_null() {
            values.push(String::new());
            continue;
        }
        let text = JString::from(element);
        let value: Option<String> = env.get_string(&text).ok().map(Into::into);
        // a native frame's local references are only released on return; delete each candidate now
        let _ = env.delete_local_ref(text);
        values.push(value?);
    }
    Some(values)
}

/// `NativeSearch.nativeFuzzyRank(pattern: String, candidates: Array<String>, topK: Int): ByteArray?`
#[no_mangle]
pub extern "system" fn Java_ai_antigem_data_nativecore_NativeSearch_nativeFuzzyRank(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    pattern: JString<'_>,
    candidates: JObjectArray<'_>,
    top_k: jint,
) -> jbyteArray {
    let outcome = catch_unwind(AssertUnwindSafe(|| {
        let pattern: String = match env.get_string(&pattern) {
            Ok(text) => text.into(),
            Err(_) => return ptr::null_mut(),
        };
        let candidates = match read_string_array(&mut env, &candidates) {
            Some(values) => values,
            None => return ptr::null_mut(),
        };
        let hits = search::fuzzy_rank(&pattern, &candidates, top_k.max(0) as usize);
        byte_array_or_null(&env, &search::encode_hits(&hits))
    }));
    outcome.unwrap_or(ptr::null_mut())
}

/// `NativeSearch.nativeSubstringRank(pattern: String, candidates: Array<String>, topK: Int): ByteArray?`
#[no_mangle]
pub extern "system" fn Java_ai_antigem_data_nativecore_NativeSearch_nativeSubstringRank(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    pattern: JString<'_>,
    candidates: JObjectArray<'_>,
    top_k: jint,
) -> jbyteArray {
    let outcome = catch_unwind(AssertUnwindSafe(|| {
        let pattern: String = match env.get_string(&pattern) {
            Ok(text) => text.into(),
            Err(_) => return ptr::null_mut(),
        };
        let candidates = match read_string_array(&mut env, &candidates) {
            Some(values) => values,
            None => return ptr::null_mut(),
        };
        let hits = search::substring_rank(&pattern, &candidates, top_k.max(0) as usize);
        byte_array_or_null(&env, &search::encode_hits(&hits))
    }));
    outcome.unwrap_or(ptr::null_mut())
}

// ---------------------------------------------------------------------------------------------------------------
// Scrubbing and safety
// ---------------------------------------------------------------------------------------------------------------

/// `NativeScrub.nativeScrub(report: String, packageName: String): String?`
#[no_mangle]
pub extern "system" fn Java_ai_antigem_data_nativecore_NativeScrub_nativeScrub(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    report: JString<'_>,
    package_name: JString<'_>,
) -> jstring {
    let outcome = catch_unwind(AssertUnwindSafe(|| {
        let report: String = match env.get_string(&report) {
            Ok(text) => text.into(),
            Err(_) => return ptr::null_mut(),
        };
        let package: String = match env.get_string(&package_name) {
            Ok(text) => text.into(),
            Err(_) => return ptr::null_mut(),
        };
        string_or_null(&env, &scrub::scrub(&report, &package))
    }));
    outcome.unwrap_or(ptr::null_mut())
}

/// `NativeScrub.nativeIsOutward(tool: String, text: String): Int` (-1 on failure, else 0/1)
#[no_mangle]
pub extern "system" fn Java_ai_antigem_data_nativecore_NativeScrub_nativeIsOutward(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    tool: JString<'_>,
    text: JString<'_>,
) -> jint {
    let outcome = catch_unwind(AssertUnwindSafe(|| {
        let tool: String = match env.get_string(&tool) {
            Ok(text) => text.into(),
            Err(_) => return -1,
        };
        let text: String = match env.get_string(&text) {
            Ok(text) => text.into(),
            Err(_) => return -1,
        };
        i32::from(scrub::is_outward(&tool, &text))
    }));
    outcome.unwrap_or(-1)
}

/// `NativeScrub.nativeIsRisky(text: String): Int` (-1 on failure, else 0/1)
#[no_mangle]
pub extern "system" fn Java_ai_antigem_data_nativecore_NativeScrub_nativeIsRisky(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    text: JString<'_>,
) -> jint {
    let outcome = catch_unwind(AssertUnwindSafe(|| {
        let text: String = match env.get_string(&text) {
            Ok(text) => text.into(),
            Err(_) => return -1,
        };
        i32::from(scrub::is_risky(&text))
    }));
    outcome.unwrap_or(-1)
}

// ---------------------------------------------------------------------------------------------------------------
// Local recall
// ---------------------------------------------------------------------------------------------------------------

/// `NativeRecall.nativeRecall(requestJson: String): ByteArray?`
#[no_mangle]
pub extern "system" fn Java_ai_antigem_data_nativecore_NativeRecall_nativeRecall(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    request_json: JString<'_>,
) -> jbyteArray {
    let outcome = catch_unwind(AssertUnwindSafe(|| {
        let json: String = match env.get_string(&request_json) {
            Ok(text) => text.into(),
            Err(_) => return ptr::null_mut(),
        };
        match recall::parse_and_rank(&json) {
            Some(hits) => byte_array_or_null(&env, &recall::encode_hits(&hits)),
            None => ptr::null_mut(),
        }
    }));
    outcome.unwrap_or(ptr::null_mut())
}

/// Copies a Rust string into a JVM string; null when the JVM refuses it.
fn string_or_null(env: &JNIEnv<'_>, text: &str) -> jstring {
    match env.new_string(text) {
        Ok(text) => text.into_raw(),
        Err(_) => ptr::null_mut(),
    }
}

/// Copies [bytes] into an Android byte array; null when the JVM refuses the allocation.
fn byte_array_or_null(env: &JNIEnv<'_>, bytes: &[u8]) -> jbyteArray {
    match env.byte_array_from_slice(bytes) {
        Ok(array) => array.into_raw(),
        Err(_) => ptr::null_mut(),
    }
}
