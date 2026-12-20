#!/usr/bin/env python3
"""Generate GitHub Release notes (and in-app UpdateDialog notes) for Ensemble builds.

Prefers the matching `## <version>` section from CHANGELOG.md when present, and automatically
falls back to git commit subjects since the previous matching tag so every stable and nightly
build always lists its actual fixes and changes instead of stale boilerplate.
"""
from __future__ import annotations

import argparse
import pathlib
import re
import subprocess
import sys

SEMVER_TAG = re.compile(
    r"^v(\d+)\.(\d+)\.(\d+)(?:-(beta|nightly)\.(\d+))?$"
)
MARKER_TAG = re.compile(r"\s*\[(?:release:[^\]]+|nightly)\]\s*", re.IGNORECASE)
MYSPOTI_MAJOR = 2


def parse_tag(tag: str) -> tuple[int, int, int, int, int] | None:
    """Return sortable tuple for Ensemble 1.x/3.x+ tags (skipping upstream 2.x)."""
    m = SEMVER_TAG.match(tag)
    if not m:
        return None
    major, minor, patch = int(m.group(1)), int(m.group(2)), int(m.group(3))
    pre = m.group(4)
    pre_num = int(m.group(5) or 0)
    if pre is None:
        rank = 2
    elif pre == "beta":
        rank = 1
    else:
        rank = 0
    return (major, minor, patch, rank, pre_num)


def extract_changelog_section(changelog_text: str, version: str) -> str:
    """Extract markdown body under `## <version>` up to the next `## ` heading.

    Stops at `## Upstream Revera Changelog` so Ensemble 1.x version numbers never collide
    with archived upstream Revera sections.
    """
    target = version.removeprefix("v")
    lines = changelog_text.splitlines()
    start = None
    for i, line in enumerate(lines):
        stripped = line.strip()
        if stripped.startswith("## Upstream Revera Changelog"):
            break
        if stripped in (f"## {target}", f"## v{target}"):
            start = i + 1
            break
    if start is None:
        return ""
    body: list[str] = []
    for line in lines[start:]:
        if line.startswith("## "):
            break
        body.append(line.rstrip())
    return "\n".join(body).strip()


def run_git(*args: str) -> str:
    res = subprocess.run(
        ["git", *args],
        capture_output=True,
        text=True,
        check=False,
    )
    if res.returncode != 0:
        return ""
    return res.stdout


def is_ancestor(ancestor: str, sha: str) -> bool:
    res = subprocess.run(
        ["git", "merge-base", "--is-ancestor", ancestor, sha],
        capture_output=True,
        check=False,
    )
    return res.returncode == 0


def find_previous_tag(tag: str, channel: str, sha: str, all_tags: list[str]) -> str | None:
    """Pick the newest earlier Ensemble tag reachable from `sha` (same major line)."""
    mine = parse_tag(tag)
    candidates: list[tuple[tuple[int, int, int, int, int], str]] = []
    for candidate in all_tags:
        if candidate == tag:
            continue
        parsed = parse_tag(candidate)
        if parsed is None:
            continue
        if mine is not None:
            if mine[0] < MYSPOTI_MAJOR and parsed[0] >= MYSPOTI_MAJOR:
                continue
            if parsed >= mine:
                continue
        if channel == "stable" and parsed[3] != 2:
            continue
        if sha and not is_ancestor(candidate, sha):
            continue
        candidates.append((parsed, candidate))
    if not candidates:
        return None
    candidates.sort(key=lambda item: item[0])
    return candidates[-1][1]


def clean_subject(subject: str) -> str:
    return MARKER_TAG.sub(" ", subject).strip()


def collect_commits(prev_tag: str | None, sha: str, limit: int = 20) -> list[str]:
    rev = f"{prev_tag}..{sha}" if prev_tag else sha
    args = ["log", "--no-merges", "--pretty=%s"]
    if not prev_tag:
        args += ["-n", str(limit)]
    args.append(rev)
    raw = run_git(*args)
    seen: set[str] = set()
    commits: list[str] = []
    for line in raw.splitlines():
        subj = clean_subject(line)
        if not subj or subj in seen:
            continue
        seen.add(subj)
        commits.append(subj)
    return commits


def build_notes(
    tag: str,
    repo: str,
    sha: str,
    version_code: str,
    sign_mode: str,
    channel: str,
    changelog_text: str,
    prev_tag: str | None,
    commits: list[str],
) -> str:
    version = tag.removeprefix("v")
    short_sha = sha[:8] if sha else "HEAD"
    if channel == "nightly":
        header = (
            f"**Ensemble Nightly {version}** — automated pre-release "
            f"(versionCode {version_code}) built from `{short_sha}` on **{repo}**."
        )
    else:
        header = (
            f"**Ensemble {tag}** — release (versionCode {version_code}) "
            f"built from `{short_sha}` on **{repo}**."
        )

    section = extract_changelog_section(changelog_text, version)
    if not section and "-" in version:
        section = extract_changelog_section(changelog_text, version.split("-", 1)[0])
    if section:
        changes_block = section
    elif commits:
        changes_block = "\n".join(f"- {c}" for c in commits)
    elif prev_tag:
        changes_block = f"- No new commits since `{prev_tag}`."
    else:
        changes_block = "- Maintenance build."

    if sign_mode == "release":
        sign_note = (
            "Signed with the Ensemble release key (APK Signature Scheme v2/v3 "
            "with rotation lineage, package ID `app.ensemble.dev`)."
        )
    elif channel == "nightly":
        sign_note = (
            "Signed with the standard Android debug key (package ID `app.ensemble.dev`). "
            "Intended for testing; if you previously installed an APK signed with a different "
            "key, uninstall it first."
        )
    else:
        sign_note = (
            "Signed with the standard Android debug key (package ID `app.ensemble.dev`), "
            "because persistent release signing secrets (`ENSEMBLE_KEYSTORE_*`) are not "
            "configured yet. If you previously installed an APK signed with a different key "
            "or a higher versionCode, uninstall it first."
        )

    parts = [
        header,
        "",
        "### What's fixed & changed",
        changes_block,
        "",
        "### Which APK to install",
        "- **`ARMv8`** — most modern 64-bit Android phones",
        "- **`ARMv7`** — older 32-bit Android devices",
        "- **`universal`** — works on both architectures (larger file)",
        "",
        f"> {sign_note}",
        "",
        "_Ensemble is not affiliated with or endorsed by Revera or Spotify._",
    ]
    if prev_tag:
        parts += [
            "",
            f"**Full Changelog**: https://github.com/{repo}/compare/{prev_tag}...{tag}",
        ]
    return "\n".join(parts) + "\n"


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--tag", required=True)
    parser.add_argument("--repo", required=True)
    parser.add_argument("--sha", required=True)
    parser.add_argument("--version-code", required=True)
    parser.add_argument("--sign-mode", choices=("release", "debug"), default="debug")
    parser.add_argument("--channel", choices=("stable", "nightly"), default="stable")
    parser.add_argument("--changelog", default="CHANGELOG.md")
    parser.add_argument("--out", default="-")
    args = parser.parse_args(argv)

    changelog_path = pathlib.Path(args.changelog)
    changelog_text = changelog_path.read_text(encoding="utf-8") if changelog_path.is_file() else ""
    all_tags = run_git("tag", "-l", "v*").split()
    prev_tag = find_previous_tag(args.tag, args.channel, args.sha, all_tags)
    commits = collect_commits(prev_tag, args.sha)
    notes = build_notes(
        tag=args.tag,
        repo=args.repo,
        sha=args.sha,
        version_code=args.version_code,
        sign_mode=args.sign_mode,
        channel=args.channel,
        changelog_text=changelog_text,
        prev_tag=prev_tag,
        commits=commits,
    )
    if args.out == "-":
        sys.stdout.write(notes)
    else:
        pathlib.Path(args.out).write_text(notes, encoding="utf-8")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
