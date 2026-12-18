//! kirino-core: the native Markdown block parser behind `NativeMarkdown.kt`.
//!
//! `markdown` mirrors `parseMarkdownBlocks` from `MarkdownContent.kt`; `wire` is the compact binary format the
//! Kotlin bridge decodes. This file exposes the JNI entry point.

pub mod markdown;
pub mod wire;

pub use markdown::{parse_markdown_blocks, RawBlock};
pub use wire::{encode_blocks, MAGIC};

use jni::objects::{JClass, JString};
use jni::sys::jbyteArray;
use jni::JNIEnv;
use std::ptr;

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
    let outcome = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let text: String = match env.get_string(&input) {
            Ok(text) => text.into(),
            Err(_) => return ptr::null_mut(),
        };
        let blocks = parse_markdown_blocks(&text);
        let bytes = encode_blocks(&blocks);
        match env.byte_array_from_slice(&bytes) {
            Ok(array) => array.into_raw(),
            Err(_) => ptr::null_mut(),
        }
    }));
    match outcome {
        Ok(array) => array,
        Err(_) => ptr::null_mut(),
    }
}
