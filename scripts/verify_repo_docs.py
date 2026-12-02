#!/usr/bin/env python3
"""Verify Hisn repository documentation, links, and static code invariants."""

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

FORBIDDEN_WALL_CLOCK_CALLS = (
    "System.currentTimeMillis(",
    "Instant.now(",
)

LINK_RE = re.compile(r"\[[^\]]+\]\(([^)]+)\)")


def check_relative_markdown_links(rel_path: str, content: str, errors: list[str]) -> None:
    base_dir = (ROOT / rel_path).parent
    for match in LINK_RE.finditer(content):
        target = match.group(1).strip()
        if not target or target.startswith(("http://", "https://", "mailto:", "#")):
            continue
        target_no_anchor = target.split("#", 1)[0]
        if not target_no_anchor:
            continue
        resolved = (base_dir / target_no_anchor).resolve()
        if not resolved.exists():
            errors.append(f"Broken relative link in {rel_path}: '{target}'")


def check_core_engine_no_wall_clock(errors: list[str]) -> None:
    source_roots = [
        ROOT / "core-engine" / "src" / "main",
        ROOT / "core-engine" / "src" / "fortress",
        ROOT / "core-engine" / "src" / "standard",
    ]
    for src_root in source_roots:
        if not src_root.is_dir():
            continue
        for kt_file in src_root.rglob("*.kt"):
            try:
                text = kt_file.read_text(encoding="utf-8")
            except UnicodeDecodeError as exc:
                errors.append(f"Invalid UTF-8 in {kt_file.relative_to(ROOT)}: {exc}")
                continue
            for line_no, line in enumerate(text.splitlines(), start=1):
                stripped = line.strip()
                if stripped.startswith(("//", "*", "/*")):
                    continue
                for forbidden in FORBIDDEN_WALL_CLOCK_CALLS:
                    if forbidden in line:
                        rel = kt_file.relative_to(ROOT)
                        errors.append(
                            f"Forbidden wall-clock call '{forbidden}' in {rel}:{line_no} (violates ADR-005)"
                        )


def main() -> int:
    errors: list[str] = []
    contents: dict[str, str] = {}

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

    for rel_path, snippets in REQUIRED_SNIPPETS.items():
        content = contents.get(rel_path)
        if content is None:
            continue
        for snippet in snippets:
            if snippet not in content:
                errors.append(f"Expected '{snippet}' in {rel_path}")

    for rel_path, content in contents.items():
        if rel_path.endswith(".md"):
            check_relative_markdown_links(rel_path, content, errors)

    check_core_engine_no_wall_clock(errors)

    if errors:
        for err in errors:
            print(f"ERROR: {err}", file=sys.stderr)
        return 1

    print(
        f"OK: Verified {len(REQUIRED_FILES)} documents, relative links, and static No-Wall-Clock invariants."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
