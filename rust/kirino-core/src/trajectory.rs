//! Fast trajectory and transcript helpers mirroring `TrajectoryParser.kt`.
//!
//! The Kotlin parser builds whole `JSONObject`/`JSONArray` trees and compiles its
//! attachment regexes inside the step loop. Here the steps are walked once with
//! `serde_json`, tool names are normalized with the same table, attachment
//! markers are scanned with precompiled regexes, and step errors are reduced to
//! the fields the UI shows. The wire encoders below carry the results to
//! `NativeTrajectory.kt`; the Kotlin parser stays the fallback for every call.

use serde_json::Value;
use std::sync::OnceLock;

/// Magic and format version of the attachment list: "KTA" + version 1.
pub const ATTACHMENTS_MAGIC: u32 = 0x4B54_4101;
/// Magic and format version of the step summary list: "KTS" + version 1.
pub const SUMMARIES_MAGIC: u32 = 0x4B54_5301;
/// Magic and format version of the step error payload: "KTE" + version 1.
pub const STEP_ERROR_MAGIC: u32 = 0x4B54_4501;

/// Which localized title the UI shows for a step error. Kotlin maps it to `L.chat.trajectoryParser`.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(u8)]
pub enum ErrorTitle {
    AgentExecution = 0,
    Authentication = 1,
    Quota = 2,
    ModelConfiguration = 3,
    Network = 4,
}

/// The fields `TrajectoryParser.extractStepErrorJson` puts in its error object.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct StepError {
    pub title: ErrorTitle,
    pub user_message: String,
    pub short_error: String,
    pub full_error: String,
    pub error_code: Option<i32>,
    pub error_id: String,
    pub raw_json: Option<String>,
}

/// A text attachment marker (`[Attached Image: name](path)` / `[Attached File: name](path)`).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(u8)]
pub enum AttachmentKind {
    Image = 0,
    File = 1,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TextAttachment {
    pub kind: AttachmentKind,
    pub name: String,
    pub path: String,
}

/// One step's cheap summary, used for `findLastUserStepIndex` and batch reads.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct StepSummary {
    /// Position in the input array.
    pub position: i32,
    /// `sourceTrajectoryStepInfo.stepIndex`, else `stepIndex`, else the position.
    pub step_index: i32,
    pub is_user: bool,
    pub step_type: String,
    pub user_text: String,
    pub thought: String,
    pub response: String,
}

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct StepSummaries {
    /// -1 when no user step exists.
    pub last_user_step_index: i32,
    pub steps: Vec<StepSummary>,
}

// ---------------------------------------------------------------------------------------------------------------
// org.json semantics on serde_json values
// ---------------------------------------------------------------------------------------------------------------

fn opt_object<'a>(value: &'a Value, key: &str) -> Option<&'a Value> {
    value.get(key).filter(|child| child.is_object())
}

fn opt_array<'a>(value: &'a Value, key: &str) -> Option<&'a Vec<Value>> {
    value.get(key).and_then(Value::as_array)
}

fn has(value: &Value, key: &str) -> bool {
    value.get(key).is_some()
}

/// `JSONObject.optString(key, fallback)`: a missing key gives the fallback, an explicit null gives "null".
fn opt_string(value: &Value, key: &str, fallback: &str) -> String {
    match value.get(key) {
        Some(Value::Null) => "null".to_string(),
        Some(Value::String(text)) => text.clone(),
        Some(Value::Bool(value)) => value.to_string(),
        Some(Value::Number(number)) => number.to_string(),
        Some(other) => other.to_string(),
        None => fallback.to_string(),
    }
}

/// Java's `(int) Double.parseDouble(...)` cast: truncates toward zero and saturates.
fn double_to_int(value: f64) -> i32 {
    value as i32
}

/// `JSONObject.optInt(key, fallback)`: numbers, and strings Java parses as a double.
fn opt_int(value: &Value, key: &str, fallback: i32) -> i32 {
    match value.get(key) {
        Some(Value::Number(number)) => number.as_f64().map(double_to_int).unwrap_or(fallback),
        Some(Value::String(text)) => text
            .trim()
            .parse::<f64>()
            .map(double_to_int)
            .unwrap_or(fallback),
        _ => fallback,
    }
}

fn opt_int_or_zero(value: &Value, key: &str) -> i32 {
    opt_int(value, key, 0)
}

fn is_blank(text: &str) -> bool {
    text.trim().is_empty()
}

fn non_blank(text: String) -> Option<String> {
    if is_blank(&text) {
        None
    } else {
        Some(text)
    }
}

fn contains_ignore_case(haystack: &str, needle: &str) -> bool {
    haystack.to_lowercase().contains(&needle.to_lowercase())
}

// ---------------------------------------------------------------------------------------------------------------
// Tool names
// ---------------------------------------------------------------------------------------------------------------

/// `TrajectoryParser.normalizeToolName`: lowercase, trim, then fold the known aliases.
pub fn normalize_tool_name(name: &str) -> String {
    let key = name.trim().to_lowercase();
    match key.as_str() {
        "web_search" | "search_web" | "search" => "web_search",
        "read_url" | "read_url_content" | "web_reader" => "read_url",
        "run_command" | "terminal" | "bash" => "bash",
        "view_file" | "viewfile" => "view_file",
        "edit_file"
        | "modifyfile"
        | "write_to_file"
        | "replace_file_content"
        | "codeaction"
        | "filechange" => "edit_file",
        "list_dir" | "listdirectory" => "list_dir",
        "find" | "find_by_name" => "find",
        "grep_search" | "code_search" => "grep_search",
        "generate_image" | "generateimage" => "generate_image",
        _ => return key,
    }
    .to_string()
}

// ---------------------------------------------------------------------------------------------------------------
// Steps
// ---------------------------------------------------------------------------------------------------------------

/// `TrajectoryParser.findLastUserStepIndex` over a steps array.
pub fn find_last_user_step_index(steps: &Value) -> i32 {
    let Some(steps) = steps.as_array() else {
        return -1;
    };
    for position in (0..steps.len()).rev() {
        let step = &steps[position];
        if !step.is_object() {
            continue;
        }
        let step_type = opt_string(step, "type", "");
        if step_type == "CORTEX_STEP_TYPE_USER_INPUT" || has(step, "userInput") {
            let fallback = opt_int(step, "stepIndex", position as i32);
            return opt_object(step, "metadata")
                .and_then(|metadata| opt_object(metadata, "sourceTrajectoryStepInfo"))
                .map(|info| opt_int(info, "stepIndex", fallback))
                .unwrap_or(fallback);
        }
    }
    -1
}

fn is_user_step(step: &Value) -> bool {
    opt_string(step, "type", "") == "CORTEX_STEP_TYPE_USER_INPUT" || has(step, "userInput")
}

fn user_text(step: &Value) -> String {
    let Some(input) = opt_object(step, "userInput") else {
        return String::new();
    };
    match opt_array(input, "items") {
        Some(items) if !items.is_empty() => opt_string(&items[0], "text", ""),
        _ => opt_string(input, "content", ""),
    }
}

/// One pass over the steps array: the last user step index and a summary of every object step.
pub fn summarize_steps(steps: &Value) -> Option<StepSummaries> {
    let steps = steps.as_array()?;
    let mut summaries = StepSummaries {
        last_user_step_index: -1,
        steps: Vec::with_capacity(steps.len()),
    };
    for (position, step) in steps.iter().enumerate() {
        if !step.is_object() {
            continue;
        }
        let step_index = opt_object(step, "metadata")
            .and_then(|metadata| opt_object(metadata, "sourceTrajectoryStepInfo"))
            .map(|info| {
                opt_int(
                    info,
                    "stepIndex",
                    opt_int(step, "stepIndex", position as i32),
                )
            })
            .unwrap_or_else(|| opt_int(step, "stepIndex", position as i32));
        let is_user = is_user_step(step);
        if is_user {
            summaries.last_user_step_index = step_index;
        }
        let planner = opt_object(step, "plannerResponse");
        summaries.steps.push(StepSummary {
            position: position as i32,
            step_index,
            is_user,
            step_type: opt_string(step, "type", ""),
            user_text: if is_user {
                user_text(step)
            } else {
                String::new()
            },
            thought: planner
                .map(|p| opt_string(p, "thinking", ""))
                .unwrap_or_default(),
            response: planner
                .map(|p| opt_string(p, "response", ""))
                .unwrap_or_default(),
        });
    }
    Some(summaries)
}

// ---------------------------------------------------------------------------------------------------------------
// Attachments
// ---------------------------------------------------------------------------------------------------------------

fn image_regex() -> &'static regex::Regex {
    static IMAGE: OnceLock<regex::Regex> = OnceLock::new();
    IMAGE.get_or_init(|| {
        regex::RegexBuilder::new(r"\[Attached Image:[ \t\n\x0B\f\r]*([^\]]+)\]\(([^)]+)\)")
            .case_insensitive(true)
            .build()
            .expect("image attachment regex")
    })
}

fn file_regex() -> &'static regex::Regex {
    static FILE: OnceLock<regex::Regex> = OnceLock::new();
    FILE.get_or_init(|| {
        regex::RegexBuilder::new(r"\[Attached File:[ \t\n\x0B\f\r]*([^\]]+)\]\(([^)]+)\)")
            .case_insensitive(true)
            .build()
            .expect("file attachment regex")
    })
}

fn strip_file_scheme(path: &str) -> &str {
    path.strip_prefix("file://").unwrap_or(path)
}

/// The `[Attached Image: …]` markers first, then the `[Attached File: …]` ones, like the Kotlin loop.
pub fn extract_attachments(text: &str) -> Vec<TextAttachment> {
    let mut attachments = Vec::new();
    for (kind, regex) in [
        (AttachmentKind::Image, image_regex()),
        (AttachmentKind::File, file_regex()),
    ] {
        for captures in regex.captures_iter(text) {
            let name = captures.get(1).map(|m| m.as_str().trim()).unwrap_or("");
            let path = captures.get(2).map(|m| m.as_str().trim()).unwrap_or("");
            attachments.push(TextAttachment {
                kind,
                name: name.to_string(),
                path: strip_file_scheme(path).to_string(),
            });
        }
    }
    attachments
}

// ---------------------------------------------------------------------------------------------------------------
// Step errors
// ---------------------------------------------------------------------------------------------------------------

fn error_says(value: &Value) -> bool {
    !is_blank(&opt_string(value, "userErrorMessage", ""))
        || !is_blank(&opt_string(value, "shortError", ""))
        || !is_blank(&opt_string(value, "fullError", ""))
        || !is_blank(&opt_string(value, "modelErrorMessage", ""))
        || !is_blank(&opt_string(value, "message", ""))
        || opt_int_or_zero(value, "errorCode") != 0
}

/// `TrajectoryParser.extractStepErrorJson`: the error target and its fields, or `None`.
pub fn extract_step_error(step: &Value) -> Option<StepError> {
    if !step.is_object() {
        return None;
    }
    let error_message = opt_object(step, "errorMessage");
    let error_object = error_message
        .and_then(|message| opt_object(message, "error"))
        .or_else(|| opt_object(step, "error"))
        .filter(|error| error_says(error));
    let planner_error = opt_object(step, "plannerResponse")
        .and_then(|planner| opt_object(planner, "error"))
        .filter(|error| error_says(error));
    let step_type = opt_string(step, "type", "");
    let is_error_step = error_object.is_some()
        || planner_error.is_some()
        || contains_ignore_case(&step_type, "error");
    if !is_error_step {
        return None;
    }

    let target = error_object.or(planner_error).unwrap_or(step);
    let user_message = non_blank(opt_string(target, "userErrorMessage", "")).unwrap_or_else(|| {
        if contains_ignore_case(&step_type, "auth") {
            "Authentication Required".to_string()
        } else {
            "Agent Execution Error".to_string()
        }
    });
    let short_error = non_blank(opt_string(target, "shortError", ""))
        .or_else(|| non_blank(opt_string(target, "message", "")))
        .or_else(|| non_blank(opt_string(target, "modelErrorMessage", "")))
        .unwrap_or_default();
    let full_error = non_blank(opt_string(target, "fullError", "")).unwrap_or_default();
    let error_code = if has(target, "errorCode") {
        Some(opt_int_or_zero(target, "errorCode"))
    } else if has(target, "code") {
        Some(opt_int_or_zero(target, "code"))
    } else {
        None
    };
    let error_id = opt_string(target, "errorId", "");
    let title = if contains_ignore_case(&short_error, "auth")
        || contains_ignore_case(&user_message, "auth")
    {
        ErrorTitle::Authentication
    } else if contains_ignore_case(&short_error, "quota")
        || contains_ignore_case(&short_error, "credit")
        || error_code == Some(429)
    {
        ErrorTitle::Quota
    } else if contains_ignore_case(&short_error, "model not found")
        || contains_ignore_case(&short_error, "unknown model")
    {
        ErrorTitle::ModelConfiguration
    } else if contains_ignore_case(&short_error, "network")
        || contains_ignore_case(&short_error, "connect")
    {
        ErrorTitle::Network
    } else {
        ErrorTitle::AgentExecution
    };
    let raw_json = if full_error.is_empty() {
        error_object.map(|error| error.to_string())
    } else {
        None
    };
    Some(StepError {
        title,
        user_message,
        short_error,
        full_error,
        error_code,
        error_id,
        raw_json,
    })
}

/// Parses a step object and extracts its error, if any.
pub fn extract_step_error_json(step_json: &str) -> Option<StepError> {
    let step: Value = serde_json::from_str(step_json).ok()?;
    extract_step_error(&step)
}

// ---------------------------------------------------------------------------------------------------------------
// Wire formats
// ---------------------------------------------------------------------------------------------------------------

fn push_string(out: &mut Vec<u8>, text: &str) {
    out.extend_from_slice(&(text.len() as u32).to_le_bytes());
    out.extend_from_slice(text.as_bytes());
}

fn push_opt_string(out: &mut Vec<u8>, text: Option<&str>) {
    match text {
        Some(text) => {
            out.push(1);
            push_string(out, text);
        }
        None => out.push(0),
    }
}

/// `magic, count, then (kind, name, path)` per attachment.
pub fn encode_attachments(attachments: &[TextAttachment]) -> Vec<u8> {
    let mut out = Vec::with_capacity(16 + attachments.len() * 24);
    out.extend_from_slice(&ATTACHMENTS_MAGIC.to_le_bytes());
    out.extend_from_slice(&(attachments.len() as u32).to_le_bytes());
    for attachment in attachments {
        out.push(attachment.kind as u8);
        push_string(&mut out, &attachment.name);
        push_string(&mut out, &attachment.path);
    }
    out
}

/// `magic, lastUserStepIndex, count, then (position, stepIndex, isUser, type, userText, thought, response)`.
pub fn encode_summaries(summaries: &StepSummaries) -> Vec<u8> {
    let mut out = Vec::with_capacity(16 + summaries.steps.len() * 32);
    out.extend_from_slice(&SUMMARIES_MAGIC.to_le_bytes());
    out.extend_from_slice(&summaries.last_user_step_index.to_le_bytes());
    out.extend_from_slice(&(summaries.steps.len() as u32).to_le_bytes());
    for step in &summaries.steps {
        out.extend_from_slice(&step.position.to_le_bytes());
        out.extend_from_slice(&step.step_index.to_le_bytes());
        out.push(u8::from(step.is_user));
        push_string(&mut out, &step.step_type);
        push_string(&mut out, &step.user_text);
        push_string(&mut out, &step.thought);
        push_string(&mut out, &step.response);
    }
    out
}

/// `magic, title, userMessage, shortError, fullError, hasErrorCode[, errorCode], errorId, hasRawJson[, rawJson]`.
pub fn encode_step_error(error: &StepError) -> Vec<u8> {
    let mut out = Vec::with_capacity(64);
    out.extend_from_slice(&STEP_ERROR_MAGIC.to_le_bytes());
    out.push(error.title as u8);
    push_string(&mut out, &error.user_message);
    push_string(&mut out, &error.short_error);
    push_string(&mut out, &error.full_error);
    match error.error_code {
        Some(code) => {
            out.push(1);
            out.extend_from_slice(&code.to_le_bytes());
        }
        None => out.push(0),
    }
    push_string(&mut out, &error.error_id);
    push_opt_string(&mut out, error.raw_json.as_deref());
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn normalized_tool_names_match_the_kotlin_table() {
        assert_eq!(normalize_tool_name("web_search"), "web_search");
        assert_eq!(normalize_tool_name("Search_Web"), "web_search");
        assert_eq!(normalize_tool_name(" search "), "web_search");
        assert_eq!(normalize_tool_name("read_url_content"), "read_url");
        assert_eq!(normalize_tool_name("Terminal"), "bash");
        assert_eq!(normalize_tool_name("viewFile"), "view_file");
        assert_eq!(normalize_tool_name("write_to_file"), "edit_file");
        assert_eq!(normalize_tool_name("CodeAction"), "edit_file");
        assert_eq!(normalize_tool_name("listDirectory"), "list_dir");
        assert_eq!(normalize_tool_name("find_by_name"), "find");
        assert_eq!(normalize_tool_name("code_search"), "grep_search");
        assert_eq!(normalize_tool_name("GenerateImage"), "generate_image");
        assert_eq!(normalize_tool_name("My_Custom_Tool"), "my_custom_tool");
        assert_eq!(normalize_tool_name(""), "");
    }

    #[test]
    fn last_user_step_prefers_source_step_index() {
        let steps = json!([
            {"type": "CORTEX_STEP_TYPE_USER_INPUT", "stepIndex": 0},
            {"type": "CORTEX_STEP_TYPE_PLANNER_RESPONSE", "stepIndex": 1},
            {"type": "CORTEX_STEP_TYPE_USER_INPUT", "metadata": {"sourceTrajectoryStepInfo": {"stepIndex": 7}}, "stepIndex": 2},
            {"type": "CORTEX_STEP_TYPE_PLANNER_RESPONSE", "stepIndex": 3}
        ]);
        assert_eq!(find_last_user_step_index(&steps), 7);
    }

    #[test]
    fn last_user_step_falls_back_to_step_index_and_position() {
        assert_eq!(
            find_last_user_step_index(
                &json!([{"type": "CORTEX_STEP_TYPE_USER_INPUT", "stepIndex": "4"}])
            ),
            4
        );
        assert_eq!(
            find_last_user_step_index(&json!([{"type": "OTHER"}, {"userInput": null}])),
            1
        );
        assert_eq!(find_last_user_step_index(&json!([])), -1);
        assert_eq!(find_last_user_step_index(&json!([{"type": "OTHER"}])), -1);
        assert_eq!(find_last_user_step_index(&json!({"steps": []})), -1);
    }

    #[test]
    fn summaries_collect_user_text_and_planner_texts() {
        let steps = json!([
            {"type": "CORTEX_STEP_TYPE_USER_INPUT", "userInput": {"items": [{"text": "hello"}]}},
            {"type": "CORTEX_STEP_TYPE_PLANNER_RESPONSE", "plannerResponse": {"thinking": "hmm", "response": "answer"}, "stepIndex": 5},
            "not an object",
            {"userInput": {"content": "again"}, "metadata": {"sourceTrajectoryStepInfo": {"stepIndex": 9}}}
        ]);
        let summaries = summarize_steps(&steps).expect("array");
        assert_eq!(summaries.last_user_step_index, 9);
        assert_eq!(summaries.steps.len(), 3);
        assert_eq!(summaries.steps[0].user_text, "hello");
        assert_eq!(summaries.steps[1].step_index, 5);
        assert_eq!(summaries.steps[1].thought, "hmm");
        assert_eq!(summaries.steps[1].response, "answer");
        assert_eq!(summaries.steps[2].user_text, "again");
        assert_eq!(summaries.steps[2].step_index, 9);
    }

    #[test]
    fn summaries_reject_non_arrays() {
        assert!(summarize_steps(&json!({"steps": []})).is_none());
        assert!(summarize_steps(&json!("nope")).is_none());
    }

    #[test]
    fn attachments_keep_images_then_files_and_strip_file_scheme() {
        let text = "see [Attached File: notes.txt](file:///sdcard/notes.txt) and \
                    [Attached Image: Cat.png](file:///sdcard/cat.png) and \
                    [attached image: héllo ✓](https://example.com/h.png)";
        let attachments = extract_attachments(text);
        assert_eq!(
            attachments,
            vec![
                TextAttachment {
                    kind: AttachmentKind::Image,
                    name: "Cat.png".into(),
                    path: "/sdcard/cat.png".into()
                },
                TextAttachment {
                    kind: AttachmentKind::Image,
                    name: "héllo ✓".into(),
                    path: "https://example.com/h.png".into()
                },
                TextAttachment {
                    kind: AttachmentKind::File,
                    name: "notes.txt".into(),
                    path: "/sdcard/notes.txt".into()
                },
            ]
        );
    }

    #[test]
    fn attachments_handle_empty_and_unmatched_text() {
        assert!(extract_attachments("").is_empty());
        assert!(extract_attachments("plain text, [Attached Image: no path]").is_empty());
    }

    #[test]
    fn empty_error_objects_are_ignored() {
        assert_eq!(
            extract_step_error(&json!({"errorMessage": {"error": {}}})),
            None
        );
        assert_eq!(
            extract_step_error(&json!({"type": "CORTEX_STEP_TYPE_OTHER"})),
            None
        );
        assert_eq!(extract_step_error(&json!(["not an object"])), None);
    }

    #[test]
    fn error_fields_match_the_kotlin_extractor() {
        let error = extract_step_error(&json!({
            "errorMessage": {"error": {
                "userErrorMessage": "You are signed out",
                "shortError": "auth failed",
                "fullError": "details",
                "errorCode": 401,
                "errorId": "abc"
            }}
        }))
        .expect("error");
        assert_eq!(error.title, ErrorTitle::Authentication);
        assert_eq!(error.user_message, "You are signed out");
        assert_eq!(error.short_error, "auth failed");
        assert_eq!(error.full_error, "details");
        assert_eq!(error.error_code, Some(401));
        assert_eq!(error.error_id, "abc");
        assert_eq!(error.raw_json, None);
    }

    #[test]
    fn planner_errors_and_quota_titles() {
        let error = extract_step_error(&json!({
            "plannerResponse": {"error": {"shortError": "quota exceeded", "message": "fallback"}},
            "type": "CORTEX_STEP_TYPE_PLANNER_RESPONSE"
        }))
        .expect("error");
        assert_eq!(error.title, ErrorTitle::Quota);
        assert_eq!(error.short_error, "quota exceeded");
        assert_eq!(error.user_message, "Agent Execution Error");

        let error = extract_step_error(&json!({
            "error": {"shortError": "slow down", "errorCode": 429, "fullError": ""}
        }))
        .expect("error");
        assert_eq!(error.title, ErrorTitle::Quota);
        let raw: Value =
            serde_json::from_str(error.raw_json.as_deref().expect("raw json")).expect("json");
        assert_eq!(
            raw,
            json!({"shortError": "slow down", "errorCode": 429, "fullError": ""})
        );
    }

    #[test]
    fn error_type_without_target_uses_the_step_itself() {
        let error = extract_step_error(&json!({
            "type": "CORTEX_STEP_TYPE_AUTH_ERROR",
            "description": "signed out"
        }))
        .expect("error");
        assert_eq!(error.title, ErrorTitle::Authentication);
        assert_eq!(error.user_message, "Authentication Required");
        assert_eq!(error.short_error, "");
    }

    #[test]
    fn error_json_handles_malformed_input() {
        assert_eq!(extract_step_error_json("{not json"), None);
        assert_eq!(extract_step_error_json("[]"), None);
        assert!(extract_step_error_json(r#"{"error": {"message": "boom"}}"#).is_some());
    }

    #[test]
    fn attachment_wire_round_trips_its_header() {
        let bytes = encode_attachments(&[TextAttachment {
            kind: AttachmentKind::File,
            name: "a".into(),
            path: "/b".into(),
        }]);
        assert_eq!(&bytes[..4], &ATTACHMENTS_MAGIC.to_le_bytes());
        assert_eq!(&bytes[4..8], &1u32.to_le_bytes());
        assert_eq!(bytes[8], AttachmentKind::File as u8);
    }

    #[test]
    fn summary_wire_starts_with_the_last_user_index() {
        let summaries = StepSummaries {
            last_user_step_index: 3,
            steps: Vec::new(),
        };
        let bytes = encode_summaries(&summaries);
        assert_eq!(&bytes[..4], &SUMMARIES_MAGIC.to_le_bytes());
        assert_eq!(&bytes[4..8], &3i32.to_le_bytes());
        assert_eq!(&bytes[8..12], &0u32.to_le_bytes());
    }
}
