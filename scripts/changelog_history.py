#!/usr/bin/env python3
"""Writes CHANGELOG.md: every change of every Kirino version, stable releases and betas, newest first.

version.json only holds the current release (and the current beta), so the history comes from git: every commit of
version.json, with the same rules as the app's "What's new" page (app/build.gradle.kts, GenerateChangelogTask): the
newest edit of each version_code wins, dated by its commit, and the version.json on disk counts for its own version (so
an uncommitted bump shows up too). Needs the full git history (CI checks out with fetch-depth 0).

The release workflow runs this after each release and commits CHANGELOG.md. It is for people and for AI tools that want
the whole history in one file.

Usage: python3 scripts/changelog_history.py [--out CHANGELOG.md]
"""
import datetime
import json
import os
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def git(*args):
    r = subprocess.run(("git", "-C", ROOT) + args, capture_output=True, text=True)
    return r.stdout if r.returncode == 0 else None


def changes_of(raw):
    items = raw if isinstance(raw, list) else str(raw or "").split("\n")
    out = []
    for item in items:
        text = str(item).strip().lstrip("•-* ").strip()
        if text:
            out.append(text)
    return out


def main(argv):
    out_path = os.path.join(ROOT, argv[argv.index("--out") + 1]) if "--out" in argv else os.path.join(ROOT, "CHANGELOG.md")
    stable, betas = {}, {}  # version_code -> (name, date, changes)

    def add_beta(data, date):
        beta = data.get("beta")
        if isinstance(beta, dict) and isinstance(beta.get("version_code"), int) and beta["version_code"] not in betas:
            betas[beta["version_code"]] = (str(beta.get("version_name") or "?"), date, changes_of(beta.get("changelog")))

    log = git("log", "--format=%H %cI", "--", "version.json")
    if log is None:
        sys.exit("changelog_history: git history unavailable")
    if (git("rev-parse", "--is-shallow-repository") or "").strip() == "true":
        print("changelog_history: shallow clone, older versions may be missing", file=sys.stderr)
    # newest commit first: the first one seen for a version is its latest edit
    for line in filter(None, log.split("\n")):
        sha, _, date = line.partition(" ")
        try:
            data = json.loads(git("show", sha + ":version.json") or "")
        except ValueError:
            continue
        add_beta(data, date[:10])
        code = data.get("version_code")
        if isinstance(code, int) and code not in stable:
            stable[code] = (str(data.get("version_name") or "?"), date[:10], changes_of(data.get("changelog")))
    # the version.json on disk, for its own version (an uncommitted bump)
    with open(os.path.join(ROOT, "version.json"), encoding="utf-8") as f:
        current = json.load(f)
    code = current.get("version_code")
    if isinstance(code, int):
        stable[code] = (str(current.get("version_name") or "?"), (stable.get(code) or (None, None))[1], changes_of(current.get("changelog")))
    beta = current.get("beta")
    if isinstance(beta, dict) and isinstance(beta.get("version_code"), int):
        b = beta["version_code"]
        betas[b] = (str(beta.get("version_name") or "?"), (betas.get(b) or (None, None))[1], changes_of(beta.get("changelog")))

    entries = [(c, n, d, ch, False) for c, (n, d, ch) in stable.items()]
    entries += [(c, n, d, ch, True) for c, (n, d, ch) in betas.items() if c not in stable]
    entries.sort(key=lambda e: e[0], reverse=True)

    lines = [
        "# Kirino changelog",
        "",
        "Every change in every Kirino release, newest first: the stable releases and the betas before them (marked *beta*).",
        "This file is made from the history of `version.json` by `scripts/changelog_history.py` after each release: don't",
        "edit it by hand.",
        "",
        "For what the app can do today, see the [README](README.md).",
        "",
    ]
    for code, name, date, changes, is_beta in entries:
        title = "## " + name + (" (beta)" if is_beta else "") + (" · " + date if date else "")
        lines += [title, ""]
        lines += ["%d. %s" % (i, text) for i, text in enumerate(changes, 1)] or ["No changes listed."]
        lines.append("")
    text = "\n".join(lines)
    old = open(out_path, encoding="utf-8").read() if os.path.exists(out_path) else None
    if text != old:
        with open(out_path, "w", encoding="utf-8") as f:
            f.write(text)
    stamp = datetime.date.today().isoformat()
    print("%s: %d stable versions, %d betas, %d changes (%s)%s" % (
        os.path.relpath(out_path, ROOT), sum(1 for e in entries if not e[4]), sum(1 for e in entries if e[4]),
        sum(len(e[3]) for e in entries), stamp, "" if text != old else ", unchanged"))


if __name__ == "__main__":
    main(sys.argv[1:])
