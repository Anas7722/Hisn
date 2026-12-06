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
FENCED_CODE_BLOCK_RE = re.compile(r"```.*?```", flags=re.DOTALL)

# Enforces AGENTS.md Hard Invariant #4 & ADR-005: no wall-clock APIs in production sources.
FORBIDDEN_WALL_CLOCK_RE = re.compile(
    r"(?:"
    r"\bSystem\s*\.\s*currentTimeMillis\b"
    r"|\bSystem\s*::\s*currentTimeMillis\b"
    r"|\bimport\s+java\.lang\.System\.currentTimeMillis\b"
    r"|\bInstant\s*\.\s*now\s*\("
    r"|\bClock\s*\.\s*system(?:UTC|DefaultZone)\s*\("
    r"|\bCalendar\s*\.\s*getInstance\s*\("
    r"|\b(?:java\.util\.)?Date\s*\(\s*\)"
    r"|\b(?:LocalDateTime|ZonedDateTime|OffsetDateTime)\s*\.\s*now\s*\("
    r")"
)

PRODUCTION_SOURCE_ROOTS = (
    "app/src/main",
    "app/src/fortress",
    "app/src/standard",
    "core-engine/src/main",
    "core-engine/src/fortress",
    "core-engine/src/standard",
    "core-data/src/main",
    "vision-shield/src/main",
    "recovery-domain/src/main",
)


def strip_kotlin_comments_and_strings(source: str) -> str:
    """Lexes Kotlin source to strip line comments, nested /* */ comments, and literal string
    contents while preserving `${...}` template expressions and avoiding URL corruption."""
    out: list[str] = []
    i = 0
    n = len(source)
    block_depth = 0
    # Frame stack holds ['code', brace_depth], 'str', or 'raw' (triple-quoted string).
    frames: list[object] = [["code", 0]]

    while i < n:
        ch = source[i]
        nxt = source[i + 1] if i + 1 < n else ""
        top = frames[-1]

        if isinstance(top, list):
            if block_depth > 0:
                if ch == "/" and nxt == "*":
                    block_depth += 1
                    i += 2
                elif ch == "*" and nxt == "/":
                    block_depth -= 1
                    i += 2
                else:
                    if ch == "\n":
                        out.append("\n")
                    i += 1
                continue

            # Line comment
            if ch == "/" and nxt == "/":
                i += 2
                while i < n and source[i] != "\n":
                    i += 1
                continue

            # Block comment (supports Kotlin nested block comments)
            if ch == "/" and nxt == "*":
                block_depth = 1
                i += 2
                continue

            # Raw triple-quoted string literal """..."""
            if source.startswith('"""', i):
                out.append(" ")
                frames.append("raw")
                i += 3
                continue

            # Normal string literal "..."
            if ch == '"':
                out.append(" ")
                frames.append("str")
                i += 1
                continue

            # Char literal '.'
            if ch == "'":
                out.append("''")
                i += 1
                while i < n and source[i] != "'":
                    if source[i] == "\\" and i + 1 < n:
                        i += 2
                    else:
                        i += 1
                i += 1
                continue

            if ch == "{":
                if len(frames) > 1:
                    top[1] += 1
                out.append(ch)
                i += 1
                continue

            if ch == "}":
                if len(frames) > 1:
                    top[1] -= 1
                    if top[1] == 0:
                        frames.pop()
                        out.append(" ")
                        i += 1
                        continue
                out.append(ch)
                i += 1
                continue

            out.append(ch)
            i += 1
            continue

        if top == "raw":
            if source.startswith('"""', i):
                out.append(" ")
                frames.pop()
                i += 3
            elif ch == "$" and nxt == "{":
                out.append(" ")
                frames.append(["code", 1])
                i += 2
            else:
                if ch == "\n":
                    out.append("\n")
                i += 1
            continue

        # top == "str"
        if ch == "\\" and i + 1 < n:
            i += 2
        elif ch == '"':
            out.append(" ")
            frames.pop()
            i += 1
        elif ch == "$" and nxt == "{":
            out.append(" ")
            frames.append(["code", 1])
            i += 2
        else:
            if ch == "\n":
                out.append("\n")
            i += 1

    return "".join(out)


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

    # 3. Verify relative Markdown links (excluding fenced code blocks) resolve inside ROOT.
    for rel_path, content in contents.items():
        if not rel_path.endswith(".md"):
            continue
        doc_dir = (ROOT / rel_path).parent
        prose_only = FENCED_CODE_BLOCK_RE.sub("", content)
        for target in MD_LINK_RE.findall(prose_only):
            if target.startswith(("http://", "https://", "mailto:", "#")):
                continue
            target_path = target.split("#", 1)[0].strip()
            if not target_path:
                continue
            resolved = (doc_dir / target_path).resolve()
            try:
                resolved.relative_to(ROOT)
            except ValueError:
                errors.append(f"Relative link escapes repository root in {rel_path}: {target}")
                continue
            if not resolved.exists():
                errors.append(f"Broken relative link in {rel_path}: {target}")

    # 4. Enforce AGENTS.md Hard Invariant #4: No wall-clock APIs across all production modules.
    for source_root in PRODUCTION_SOURCE_ROOTS:
        root_dir = ROOT / source_root
        if not root_dir.is_dir():
            continue
        for kt_file in root_dir.rglob("*.kt"):
            try:
                raw = kt_file.read_text(encoding="utf-8")
            except UnicodeDecodeError as exc:
                errors.append(f"Non-UTF8 Kotlin file ({kt_file.relative_to(ROOT)}): {exc}")
                continue
            cleaned = strip_kotlin_comments_and_strings(raw)
            match = FORBIDDEN_WALL_CLOCK_RE.search(cleaned)
            if match:
                errors.append(
                    f"Forbidden wall-clock API '{match.group(0)}' in {kt_file.relative_to(ROOT)} (ADR-005)"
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
