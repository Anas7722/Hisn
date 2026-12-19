"""CLI harness comparing offline model evaluation JSON reports.

Expected JSON schema per model report:
{
  "model": "yolov11n",
  "input_size": 320,
  "measured": true,
  "hard_negative_fpr": 0.018,
  "recall": 0.91,
  "latency_p50_ms": 8.4,
  "latency_p90_ms": 10.9,
  "int8_size_mb": 3.2,
  "backend": "litert_npu_qnn"
}
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path
from typing import Any

REQUIRED_FIELDS = (
    "model",
    "input_size",
    "hard_negative_fpr",
    "recall",
    "latency_p50_ms",
    "latency_p90_ms",
    "int8_size_mb",
)


def validate_report(report: dict[str, Any], source: str = "<memory>") -> None:
    missing = [key for key in REQUIRED_FIELDS if key not in report]
    if missing:
        raise ValueError(f"Report {source} missing required fields: {', '.join(missing)}.")
    for key in ("hard_negative_fpr", "recall"):
        val = report[key]
        if not isinstance(val, (int, float)) or not (0.0 <= float(val) <= 1.0):
            raise ValueError(f"Report {source} field '{key}' must be in [0, 1].")
    for key in ("latency_p50_ms", "latency_p90_ms", "int8_size_mb"):
        val = report[key]
        if not isinstance(val, (int, float)) or float(val) <= 0.0:
            raise ValueError(f"Report {source} field '{key}' must be > 0.")


def load_report(path: str | Path) -> dict[str, Any]:
    file_path = Path(path)
    data = json.loads(file_path.read_text(encoding="utf-8"))
    if not isinstance(data, dict):
        raise ValueError(f"Report {file_path} must contain a JSON object.")
    validate_report(data, str(file_path))
    return data


def format_markdown_table(
    reports: list[dict[str, Any]],
    budget_ms: float = 12.0,
) -> str:
    """Format model comparison rows as a Markdown table."""
    sorted_reports = sorted(
        reports,
        key=lambda r: (
            0 if float(r["latency_p50_ms"]) < budget_ms else 1,
            float(r["hard_negative_fpr"]),
            -float(r["recall"]),
            float(r["latency_p50_ms"]),
        ),
    )

    lines = [
        "| Model | Input | HNM FPR | Recall | p50 (ms) | p90 (ms) | INT8 Size (MB) | < "
        f"{budget_ms:.1f}ms Budget |",
        "|---|---:|---:|---:|---:|---:|---:|:---:|",
    ]
    for rep in sorted_reports:
        p50 = float(rep["latency_p50_ms"])
        p90 = float(rep["latency_p90_ms"])
        status = "PASS" if p50 < budget_ms else "OVER"
        if p50 < budget_ms and p90 >= budget_ms:
            status = "P50 PASS / P90 OVER"
        lines.append(
            f"| {rep['model']} | {rep['input_size']}x{rep['input_size']} "
            f"| {float(rep['hard_negative_fpr']) * 100:.2f}% "
            f"| {float(rep['recall']) * 100:.2f}% "
            f"| {p50:.2f} | {p90:.2f} "
            f"| {float(rep['int8_size_mb']):.2f} "
            f"| {status} |"
        )
    return "\n".join(lines)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Compare Hisn offline model evaluation JSON reports."
    )
    parser.add_argument(
        "--reports",
        nargs="+",
        required=True,
        help="Paths to evaluation JSON report files.",
    )
    parser.add_argument(
        "--budget-ms",
        type=float,
        default=12.0,
        help="End-to-end frame latency budget in ms (default: 12.0).",
    )
    args = parser.parse_args(argv)

    reports = [load_report(p) for p in args.reports]
    print(format_markdown_table(reports, budget_ms=args.budget_ms))
    return 0


if __name__ == "__main__":
    sys.exit(main())
