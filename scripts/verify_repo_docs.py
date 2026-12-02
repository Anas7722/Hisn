#!/usr/bin/env python3
"""Verify Hisn repository documentation structure, relative links, and core code invariants."""

from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parent.parent

REQUIRED_FILES = [
    "README.md",
    "AGENTS.md",
    "CHANGELOG.md",
    ".gitignore",
    "docs/OVERVIEW.md",
    "docs/PRD.md",
    "docs/ARCHITECTURE.md",
    "docs/ROADMAP.md",
    "docs/PARITY.md",
    "docs/adr/ADR.md",
]

REQUIRED_SNIPPETS = {
    "AGENTS.md": ["API 26–35", "Zero-Cloud", "MonotonicClockProvider", "fortress"],
    "docs/ROADMAP.md": ["المرحلة 0", "minSdk = 26", "targetSdk = 35", "DISALLOW_SAFE_BOOT"],
    "docs/ARCHITECTURE.md": [":core-engine", ":vision-shield", ":recovery-domain", ":core-data"],
    "docs/adr/ADR.md": ["ADR-001", "ADR-002", "ADR-003", "ADR-004", "ADR-005", "ADR-006", "ADR-007"],
}

MD_LINK_RE = re.compile(r"\[[^\]]+\]\(([^)]+)\)")
FORBIDDEN_WALL_CLOCK_RE = re.compile(r"\b(System\.currentTimeMillis|Instant\.now)\s*\(")


def strip_code_and_comments(kt_source: str) -> str:
    without_block = re.sub(r"/\*.*?\*/", "", kt_source, flags=re.DOTALL)
    return re.sub(r"//.*", "", without_block)


def main() -> int:
    errors: list[str] = []
    contents: dict[str, str] = {}

    # 1. Verify required docs exist, are valid UTF-8, and are non-empty (read once).
    for rel_path in REQUIRED_FILES:
        file_path = ROOT / rel_path
        if not file_path.is_file():
            errors.append(f"Missing required file: {rel_path}")
            continue
        try:
            content = file_path.read_text(encoding="utf-8")
        except UnicodeDecodeError as exc:
            errors.append(f"File is not valid UTF-8 ({rel_path}): {exc}")
            continue
        if not content.strip():
            errors.append(f"File is empty: {rel_path}")
            continue
        contents[rel_path] = content

    # 2. Verify required snippets from already-read content (no duplicate reads / uncaught errors).
    for rel_path, snippets in REQUIRED_SNIPPETS.items():
        content = contents.get(rel_path)
        if content is None:
            continue
        for snippet in snippets:
            if snippet not in content:
                errors.append(f"Expected '{snippet}' in {rel_path}")

    # 3. Verify relative Markdown links in README.md and docs/**/*.md resolve to real files.
    for rel_path, content in contents.items():
        if not rel_path.endswith(".md"):
            continue
        doc_dir = (ROOT / rel_path).parent
        for target in MD_LINK_RE.findall(content):
            if target.startswith(("http://", "https://", "mailto:", "#")):
                continue
            target_path = target.split("#", 1)[0].strip()
            if not target_path:
                continue
            resolved = (doc_dir / target_path).resolve()
            if not resolved.exists():
                errors.append(f"Broken relative link in {rel_path}: {target}")

    # 4. Enforce AGENTS.md Hard Invariant #4: No wall-clock APIs in :core-engine production sources.
    for source_root in ("core-engine/src/main", "core-engine/src/fortress", "core-engine/src/standard"):
        root_dir = ROOT / source_root
        if not root_dir.is_dir():
            continue
        for kt_file in root_dir.rglob("*.kt"):
            try:
                raw = kt_file.read_text(encoding="utf-8")
            except UnicodeDecodeError as exc:
                errors.append(f"Non-UTF8 Kotlin file ({kt_file.relative_to(ROOT)}): {exc}")
                continue
            cleaned = strip_code_and_comments(raw)
            match = FORBIDDEN_WALL_CLOCK_RE.search(cleaned)
            if match:
                errors.append(
                    f"Forbidden wall-clock call '{match.group(1)}()' in {kt_file.relative_to(ROOT)} (ADR-005)"
                )

    if errors:
        for err in errors:
            print(f"ERROR: {err}", file=sys.stderr)
        return 1

    print(
        f"OK: Verified {len(REQUIRED_FILES)} repository documents, relative links, and core invariants."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
