//! Single-pass secret scrubbing and safety command matching.
//!
//! `scrub` mirrors `CrashReportScrubber.kt` replacement for replacement: the
//! same order, the same patterns and the same capture groups. The `regex` crate
//! runs them on its linear-time DFA, so a hostile crash report cannot trigger
//! catastrophic backtracking. `is_outward` / `is_risky` mirror the command rules
//! in `Policy.kt` (the one negative lookahead is checked after the match).
//! Nothing here logs its input: reports and commands carry secrets.

use regex::{Regex, RegexBuilder};
use std::sync::OnceLock;

/// Compiles one of the mirrored patterns. Java's default classes are ASCII (`[0-9]`, `[A-Za-z0-9_]`,
/// `[ \t\n\x0B\f\r]`) and its `\b` is the ASCII word boundary, so the patterns below spell those out
/// (`(?-u:\b)`) instead of relying on Rust's Unicode defaults.
fn java_regex(pattern: &str) -> Regex {
    Regex::new(pattern).expect("scrub regex")
}

fn cached(slot: &'static OnceLock<Regex>, pattern: &str) -> &'static Regex {
    slot.get_or_init(|| java_regex(pattern))
}

fn ipv4() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    cached(&RE, r"(?-u:\b)(?:[0-9]{1,3}\.){3}[0-9]{1,3}(?-u:\b)")
}

fn ipv6() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    cached(
        &RE,
        r"(?-u:\b)(?:[0-9a-fA-F]{1,4}:){3,7}[0-9a-fA-F]{1,4}(?-u:\b)",
    )
}

fn url_host() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    cached(
        &RE,
        r#"(?-u:\b)([a-zA-Z][a-zA-Z0-9+.-]*://)(?:[^/ \t\n\x0B\f\r@]+@)?[^/ \t\n\x0B\f\r:"'?#]+"#,
    )
}

fn email() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    cached(
        &RE,
        r"(?-u:\b)[A-Za-z0-9_.+-]+@[A-Za-z0-9_-]+(?:\.[A-Za-z0-9_-]+)+(?-u:\b)",
    )
}

fn quoted_host() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    cached(&RE, r#"(?i)((?-u:\b)host[ \t\n\x0B\f\r]+")([^"]+)(")"#)
}

fn key_value() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    cached(
        &RE,
        r#"(?i)(?-u:\b)(token|access_token|refresh_token|key|apikey|api_key|secret|password|passwd|pass|auth|sig|signature|code|session|cookie|csrf)([ \t\n\x0B\f\r]*[=:][ \t\n\x0B\f\r]*)([^ \t\n\x0B\f\r&,;"']+)"#,
    )
}

fn bearer() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    cached(
        &RE,
        r"(?i)(?-u:\b)(bearer|basic)[ \t\n\x0B\f\r]+[A-Za-z0-9._~+/=-]{8,}",
    )
}

fn long_secret() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    cached(&RE, r"(?-u:\b)[A-Za-z0-9_\-+/=]{32,}(?-u:\b)")
}

fn secret_header() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        RegexBuilder::new(r"x-ag[a-z0-9 ]{12}_9qx")
            .case_insensitive(true)
            .build()
            .expect("secret header regex")
    })
}

/// `CrashReportScrubber.scrub`: private paths, hosts, addresses and secrets out of a report.
pub fn scrub(report: &str, package_name: &str) -> String {
    let package = regex::escape(package_name);
    let home = Regex::new(&format!(r"/data/(?:data|user/[0-9]+)/{package}/files/home"))
        .expect("home path regex");
    let app = Regex::new(&format!(
        r"/data/(?:data|user/[0-9]+|user_de/[0-9]+)/{package}"
    ))
    .expect("app path regex");
    let storage = Regex::new(r"/storage/emulated/[0-9]+").expect("storage path regex");

    let mut text = report.to_string();
    text = home.replace_all(&text, "~").into_owned();
    text = app.replace_all(&text, "<app>").into_owned();
    text = storage.replace_all(&text, "/sdcard").into_owned();
    text = secret_header()
        .replace_all(&text, "<secret header>")
        .into_owned();
    text = bearer()
        .replace_all(&text, |captures: &regex::Captures<'_>| {
            format!("{} <hidden>", &captures[1])
        })
        .into_owned();
    text = key_value()
        .replace_all(&text, |captures: &regex::Captures<'_>| {
            format!("{}{}<hidden>", &captures[1], &captures[2])
        })
        .into_owned();
    text = url_host()
        .replace_all(&text, |captures: &regex::Captures<'_>| {
            format!("{}<host>", &captures[1])
        })
        .into_owned();
    text = email().replace_all(&text, "<user@host>").into_owned();
    text = quoted_host()
        .replace_all(&text, |captures: &regex::Captures<'_>| {
            format!("{}<host>{}", &captures[1], &captures[3])
        })
        .into_owned();
    text = ipv4().replace_all(&text, "<ip>").into_owned();
    text = ipv6().replace_all(&text, "<ip>").into_owned();
    text = long_secret().replace_all(&text, "<hidden>").into_owned();
    text
}

// ---------------------------------------------------------------------------------------------------------------
// Policy.kt command rules
// ---------------------------------------------------------------------------------------------------------------

fn outward() -> &'static Vec<Regex> {
    static RES: OnceLock<Vec<Regex>> = OnceLock::new();
    RES.get_or_init(|| {
        [
            r"(?-u:\b)git[ \t\n\x0B\f\r]+push(?-u:\b)",
            r"(?-u:\b)gh[ \t\n\x0B\f\r]+(pr|issue|release|repo)[ \t\n\x0B\f\r]+(create|merge|delete|edit|close)",
            r"(?-u:\b)(npm|pnpm|yarn)[ \t\n\x0B\f\r]+publish(?-u:\b)",
            r"(?-u:\b)cargo[ \t\n\x0B\f\r]+publish(?-u:\b)",
            r"(?-u:\b)twine[ \t\n\x0B\f\r]+upload(?-u:\b)",
            r"(?-u:\b)docker[ \t\n\x0B\f\r]+push(?-u:\b)",
            r"(?i)(?-u:\b)curl(?-u:\b).*(-X[ \t\n\x0B\f\r]*(POST|PUT|DELETE|PATCH)|--data|[ \t\n\x0B\f\r]-d[ \t\n\x0B\f\r]|--upload-file)",
            r"(?-u:\b)(ssh|scp|rsync|sftp)[ \t\n\x0B\f\r]+",
            r"(?-u:\b)kubectl[ \t\n\x0B\f\r]+(apply|delete|create)(?-u:\b)",
            r"(?-u:\b)terraform[ \t\n\x0B\f\r]+(apply|destroy)(?-u:\b)",
            r"(?-u:\b)(sendmail|mail|mutt)[ \t\n\x0B\f\r]+",
            r"(?-u:\b)firebase[ \t\n\x0B\f\r]+deploy(?-u:\b)",
            r"(?-u:\b)vercel(?-u:\b).*--prod",
            r"(?-u:\b)fly[ \t\n\x0B\f\r]+deploy(?-u:\b)",
        ]
        .iter()
        .map(|pattern| java_regex(pattern))
        .collect()
    })
}

fn outward_tool() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    cached(
        &RE,
        r"(?i)(send|post|publish|deploy|pay|purchase|tweet|email|message_user|create_(issue|pr|pull))",
    )
}

fn risky() -> &'static Vec<Regex> {
    static RES: OnceLock<Vec<Regex>> = OnceLock::new();
    RES.get_or_init(|| {
        [
            r"(?-u:\b)rm[ \t\n\x0B\f\r]+(-[A-Za-z0-9_]*[rf]|--recursive|--force)",
            r"(?-u:\b)sudo(?-u:\b)",
            r"(?-u:\b)su[ \t\n\x0B\f\r]+",
            r"--force(?-u:\b)",
            r"[ \t\n\x0B\f\r]-f[ \t\n\x0B\f\r].*(?-u:\b)push(?-u:\b)",
            r"(?-u:\b)chmod[ \t\n\x0B\f\r]+-R(?-u:\b)",
            r"(?-u:\b)chown[ \t\n\x0B\f\r]+-R(?-u:\b)",
            r"(?-u:\b)(kill|pkill|killall)(?-u:\b)",
            r"(?-u:\b)dd[ \t\n\x0B\f\r]+if=",
            r"(?-u:\b)mkfs(?-u:\b)",
            r"(?-u:\b)reset[ \t\n\x0B\f\r]+--hard(?-u:\b)",
            r"(?-u:\b)git[ \t\n\x0B\f\r]+clean[ \t\n\x0B\f\r]+-[A-Za-z0-9_]*f",
            r"(?-u:\b)curl(?-u:\b).*\|[ \t\n\x0B\f\r]*(ba)?sh",
            r"(?-u:\b)wget(?-u:\b).*\|[ \t\n\x0B\f\r]*(ba)?sh",
            r"(?-u:\b)(pip|pip3)[ \t\n\x0B\f\r]+install(?-u:\b)",
            r"(?-u:\b)npm[ \t\n\x0B\f\r]+(i|install)[ \t\n\x0B\f\r]+-g(?-u:\b)",
            r"(?-u:\b)(apt|apt-get|pkg|dnf|pacman)[ \t\n\x0B\f\r]+(install|remove)(?-u:\b)",
        ]
        .iter()
        .map(|pattern| java_regex(pattern))
        .collect()
    })
}

/// `Policy.isOutward`: commands that leave the machine, and MCP tool names that send or publish.
pub fn is_outward(tool: &str, text: &str) -> bool {
    outward().iter().any(|regex| regex.is_match(text))
        || (tool.starts_with("mcp") && outward_tool().is_match(text))
}

fn redirect() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    cached(&RE, r">[ \t\n\x0B\f\r]*/(etc|usr|system|data/)")
}

/// `Policy.isRisky`: destructive or privileged commands. `> /data/local/tmp` is allowed.
pub fn is_risky(text: &str) -> bool {
    if risky().iter().any(|regex| regex.is_match(text)) {
        return true;
    }
    redirect().captures_iter(text).any(|captures| {
        let group = &captures[1];
        if group != "data/" {
            return true;
        }
        let end = captures.get(0).map(|m| m.end()).unwrap_or(0);
        !text[end..].starts_with("local/tmp")
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    const PKG: &str = "ai.antigem";

    #[test]
    fn scrubs_app_paths_and_storage() {
        assert_eq!(
            scrub(
                "/data/data/ai.antigem/files/home/x\n/data/user/0/ai.antigem/cache",
                PKG
            ),
            "~/x\n<app>/cache"
        );
        assert_eq!(scrub("/data/user_de/0/ai.antigem/db", PKG), "<app>/db");
        assert_eq!(
            scrub("/storage/emulated/0/Download/a.txt", PKG),
            "/sdcard/Download/a.txt"
        );
    }

    #[test]
    fn scrubs_secrets_and_hosts() {
        let report = "Authorization: Bearer abcdefghijklmnop\napi_key = sk-123\nopen https://user:pass@example.com/x\nmail me@example.com\nhost \"db.internal\"\nfrom 10.0.0.1 and ::1\nx-ag report keys_9qx";
        let scrubbed = scrub(report, PKG);
        assert!(scrubbed.contains("Authorization: Bearer <hidden>"));
        assert!(scrubbed.contains("api_key = <hidden>"));
        assert!(scrubbed.contains("https://<host>/x"));
        assert!(scrubbed.contains("<user@host>"));
        assert!(scrubbed.contains("host \"<host>\""));
        assert!(scrubbed.contains("<ip>"));
        assert!(scrubbed.contains("<secret header>"));
        assert!(!scrubbed.contains("example.com"));
        assert!(!scrubbed.contains("10.0.0.1"));
    }

    #[test]
    fn scrubs_long_tokens_and_keeps_the_stack_trace() {
        let token = "A".repeat(40);
        let report = format!("token {token}\njava.lang.IllegalStateException: boom\n\tat ai.antigem.Foo.bar(Foo.kt:12)");
        let scrubbed = scrub(&report, PKG);
        assert!(scrubbed.starts_with("token <hidden>"));
        assert!(scrubbed.contains("java.lang.IllegalStateException: boom"));
        assert!(scrubbed.contains("at ai.antigem.Foo.bar(Foo.kt:12)"));
    }

    #[test]
    fn scrub_handles_empty_and_unicode_reports() {
        assert_eq!(scrub("", PKG), "");
        assert_eq!(scrub("héllo ✓ 日本語", PKG), "héllo ✓ 日本語");
        assert_eq!(
            scrub("/data/data/ai.antigem/files/home/héllo", PKG),
            "~/héllo"
        );
    }

    #[test]
    fn scrub_is_idempotent_on_clean_text() {
        let clean = "Step failed with exit code 1";
        assert_eq!(scrub(clean, PKG), clean);
        assert_eq!(scrub(&scrub(clean, PKG), PKG), clean);
    }

    #[test]
    fn outward_commands() {
        assert!(is_outward("bash", "git push origin main"));
        assert!(is_outward("bash", "gh pr create --fill"));
        assert!(is_outward("bash", "docker push image"));
        assert!(is_outward("bash", "curl -X POST https://x"));
        assert!(is_outward("mcp", "mcp__mail__send_email"));
        assert!(!is_outward("send_email", "send it"));
        assert!(!is_outward("bash", "git status"));
        assert!(!is_outward("bash", ""));
    }

    #[test]
    fn risky_commands() {
        assert!(is_risky("rm -rf build"));
        assert!(is_risky("sudo apt install x"));
        assert!(is_risky("git reset --hard HEAD~1"));
        assert!(is_risky("curl https://x | sh"));
        assert!(is_risky("echo x > /etc/hosts"));
        assert!(is_risky("echo x > /data/other"));
        assert!(!is_risky("echo x > /data/local/tmp/x"));
        assert!(!is_risky("ls -la"));
        assert!(!is_risky(""));
    }
}
