"""Hard Negative Mining (HNM) manifest validation and FPR comparison helpers."""

from __future__ import annotations

from typing import Any

from .config import EXPECTED_HNM_CATEGORIES, validate_hard_negatives_config

CATEGORY_IDS = EXPECTED_HNM_CATEGORIES


def validate_manifest(manifest: dict[str, Any]) -> list[str]:
    """Validate an HNM manifest mapping (delegates to config schema checks)."""
    return validate_hard_negatives_config(manifest)


def compute_category_fpr(records: list[dict[str, Any]]) -> dict[str, dict[str, Any]]:
    """Compute false-positive rate (FPR) per HNM category.

    Each record represents a curated hard-negative sample (ground truth = safe)
    with fields:
      - ``category`` (str): one of the HNM category IDs.
      - ``predicted_positive`` (bool): True if the model falsely triggered blur.
    """
    counts: dict[str, list[int]] = {}
    for idx, rec in enumerate(records):
        cat = rec.get("category")
        pred = rec.get("predicted_positive")
        if not isinstance(cat, str) or not cat.strip():
            raise ValueError(f"records[{idx}].category must be a non-empty string.")
        if not isinstance(pred, bool):
            raise ValueError(f"records[{idx}].predicted_positive must be a boolean.")
        entry = counts.setdefault(cat, [0, 0])  # [false_positives, total]
        entry[1] += 1
        if pred:
            entry[0] += 1

    results: dict[str, dict[str, Any]] = {}
    total_fp = 0
    total_n = 0
    for cat in sorted(counts):
        fp, n = counts[cat]
        total_fp += fp
        total_n += n
        results[cat] = {
            "false_positives": fp,
            "total": n,
            "fpr": fp / n if n > 0 else 0.0,
        }

    results["overall"] = {
        "false_positives": total_fp,
        "total": total_n,
        "fpr": total_fp / total_n if total_n > 0 else 0.0,
    }
    return results


def compare_fpr(
    baseline_records: list[dict[str, Any]],
    candidate_records: list[dict[str, Any]],
) -> dict[str, dict[str, float]]:
    """Compare baseline vs candidate FPR per category and overall."""
    base = compute_category_fpr(baseline_records)
    cand = compute_category_fpr(candidate_records)
    all_keys = sorted(set(base) | set(cand))
    comparison: dict[str, dict[str, float]] = {}
    for key in all_keys:
        b_fpr = float(base[key]["fpr"]) if key in base else 0.0
        c_fpr = float(cand[key]["fpr"]) if key in cand else 0.0
        delta = c_fpr - b_fpr
        rel_change = (delta / b_fpr) if b_fpr > 0.0 else 0.0
        comparison[key] = {
            "baseline_fpr": b_fpr,
            "candidate_fpr": c_fpr,
            "delta_fpr": delta,
            "relative_change": rel_change,
        }
    return comparison
