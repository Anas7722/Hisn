#!/usr/bin/env python3
"""Verify Hisn repository documentation structure and core invariants."""

from pathlib import Path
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


def main() -> int:
    errors: list[str] = []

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

    for rel_path, snippets in REQUIRED_SNIPPETS.items():
        file_path = ROOT / rel_path
        if not file_path.is_file():
            continue
        content = file_path.read_text(encoding="utf-8")
        for snippet in snippets:
            if snippet not in content:
                errors.append(f"Expected '{snippet}' in {rel_path}")

    if errors:
        for err in errors:
            print(f"ERROR: {err}", file=sys.stderr)
        return 1

    print(f"OK: Verified {len(REQUIRED_FILES)} repository documents and core invariants.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
