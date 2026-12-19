"""Config loader and schema validator for Hisn offline ML pipeline.

Uses PyYAML when available and falls back to a minimal pure-stdlib YAML subset
parser (nested mappings, lists of scalars/mappings, comments, inline lists).
"""

from __future__ import annotations

import math
from pathlib import Path
from typing import Any

try:
    import yaml as _yaml  # type: ignore[import-not-found]
except ImportError:  # pragma: no cover - optional dependency
    _yaml = None

EXPECTED_CLASSES = (
    "female_face",
    "male_face",
    "hair_head",
    "exposed_area",
    "nsfw_explicit",
    "nsfw_illustration",
)

EXPECTED_HNM_CATEGORIES = (
    "statues",
    "paintings",
    "children",
    "modest_loose_clothing",
    "scientific_diagrams",
    "skin_toned_text",
)

REQUIRED_BACKBONES = ("yolov11n", "mobilenetv4_ssd", "rtdetr_nano")


def _parse_scalar(raw: str) -> Any:
    value = raw.strip()
    if not value:
        return ""
    if (value.startswith('"') and value.endswith('"')) or (
        value.startswith("'") and value.endswith("'")
    ):
        return value[1:-1]
    lower = value.lower()
    if lower == "true":
        return True
    if lower == "false":
        return False
    if lower in ("null", "none", "~"):
        return None
    if value.startswith("[") and value.endswith("]"):
        inner = value[1:-1].strip()
        if not inner:
            return []
        return [_parse_scalar(item) for item in inner.split(",")]
    try:
        return int(value)
    except ValueError:
        pass
    try:
        return float(value)
    except ValueError:
        pass
    return value


def _strip_comment(line: str) -> str:
    in_single = False
    in_double = False
    for idx, ch in enumerate(line):
        if ch == "'" and not in_double:
            in_single = not in_single
        elif ch == '"' and not in_single:
            in_double = not in_double
        elif ch == "#" and not in_single and not in_double:
            return line[:idx]
    return line


def _parse_yaml_stdlib(text: str) -> dict[str, Any]:
    """Parse a clean subset of YAML using only Python stdlib."""
    tokens: list[tuple[int, str]] = []
    for raw_line in text.splitlines():
        cleaned = _strip_comment(raw_line).rstrip()
        if not cleaned.strip():
            continue
        indent = len(cleaned) - len(cleaned.lstrip(" "))
        tokens.append((indent, cleaned.strip()))

    def parse_block(index: int, min_indent: int) -> tuple[Any, int]:
        if index >= len(tokens):
            return {}, index
        indent, content = tokens[index]
        if content.startswith("- "):
            return parse_list(index, indent)
        return parse_dict(index, indent)

    def parse_list(index: int, list_indent: int) -> tuple[list[Any], int]:
        items: list[Any] = []
        while index < len(tokens):
            indent, content = tokens[index]
            if indent < list_indent or not content.startswith("- "):
                break
            rest = content[2:].strip()
            index += 1
            if ":" in rest:
                key, val_part = rest.split(":", 1)
                entry: dict[str, Any] = {}
                key = key.strip()
                val_str = val_part.strip()
                if val_str:
                    entry[key] = _parse_scalar(val_str)
                elif index < len(tokens) and tokens[index][0] > indent:
                    nested, index = parse_block(index, tokens[index][0])
                    entry[key] = nested
                else:
                    entry[key] = None
                while index < len(tokens) and tokens[index][0] > indent:
                    sub_indent, sub_content = tokens[index]
                    if sub_content.startswith("- "):
                        break
                    sub_key, sub_val_part = sub_content.split(":", 1)
                    sub_key = sub_key.strip()
                    sub_val_str = sub_val_part.strip()
                    index += 1
                    if sub_val_str:
                        entry[sub_key] = _parse_scalar(sub_val_str)
                    elif index < len(tokens) and tokens[index][0] > sub_indent:
                        nested, index = parse_block(index, tokens[index][0])
                        entry[sub_key] = nested
                    else:
                        entry[sub_key] = None
                items.append(entry)
            else:
                items.append(_parse_scalar(rest))
        return items, index

    def parse_dict(index: int, dict_indent: int) -> tuple[dict[str, Any], int]:
        result: dict[str, Any] = {}
        while index < len(tokens):
            indent, content = tokens[index]
            if indent < dict_indent or content.startswith("- "):
                break
            if ":" not in content:
                raise ValueError(f"Invalid YAML line: {content!r}")
            key, val_part = content.split(":", 1)
            key = key.strip()
            val_str = val_part.strip()
            index += 1
            if val_str:
                result[key] = _parse_scalar(val_str)
            elif index < len(tokens) and tokens[index][0] > indent:
                nested, index = parse_block(index, tokens[index][0])
                result[key] = nested
            else:
                result[key] = None
        return result, index

    parsed, _ = parse_block(0, 0)
    if not isinstance(parsed, dict):
        raise ValueError("Top-level YAML config must be a mapping.")
    return parsed


def load_yaml_file(path: str | Path) -> dict[str, Any]:
    """Load a YAML file using PyYAML if installed, else the stdlib parser."""
    file_path = Path(path)
    text = file_path.read_text(encoding="utf-8")
    if _yaml is not None:
        data = _yaml.safe_load(text)
    else:
        data = _parse_yaml_stdlib(text)
    if not isinstance(data, dict):
        raise ValueError(f"Expected mapping in {file_path}, got {type(data).__name__}.")
    return data


def validate_classes_config(config: dict[str, Any]) -> list[str]:
    """Validate unified 6-class taxonomy config. Returns list of errors."""
    errors: list[str] = []
    classes = config.get("classes")
    if not isinstance(classes, list):
        return ["'classes' must be a list."]
    if len(classes) != len(EXPECTED_CLASSES):
        errors.append(f"Expected {len(EXPECTED_CLASSES)} classes, got {len(classes)}.")

    seen_ids: set[int] = set()
    seen_names: list[str] = []
    for idx, item in enumerate(classes):
        if not isinstance(item, dict):
            errors.append(f"classes[{idx}] must be a mapping.")
            continue
        cid = item.get("id")
        name = item.get("name")
        if not isinstance(cid, int) or cid < 0:
            errors.append(f"classes[{idx}].id must be a non-negative integer.")
        elif cid in seen_ids:
            errors.append(f"Duplicate class id: {cid}.")
        else:
            seen_ids.add(cid)
        if not isinstance(name, str) or not name.strip():
            errors.append(f"classes[{idx}].name must be a non-empty string.")
        else:
            seen_names.append(name)

    missing = [name for name in EXPECTED_CLASSES if name not in seen_names]
    if missing:
        errors.append(f"Missing required classes: {', '.join(missing)}.")
    if seen_ids and seen_ids != set(range(len(EXPECTED_CLASSES))):
        errors.append(f"Class IDs must be contiguous 0..{len(EXPECTED_CLASSES) - 1}.")
    return errors


def validate_distill_qat_config(config: dict[str, Any]) -> list[str]:
    """Validate Teacher->Student KD + INT8 QAT config. Returns list of errors."""
    errors: list[str] = []

    inp = config.get("input")
    if not isinstance(inp, dict):
        errors.append("'input' section must be a mapping.")
    else:
        width = inp.get("width")
        height = inp.get("height")
        if width not in (320, 416) or height not in (320, 416) or width != height:
            errors.append("input width/height must be matching 320x320 or 416x416.")
        tall_inputs = inp.get("tall_inputs")
        if tall_inputs is not None:
            if not isinstance(tall_inputs, list) or not tall_inputs:
                errors.append("input.tall_inputs must be a non-empty list of [height, width] pairs.")
            else:
                for idx, pair in enumerate(tall_inputs):
                    if (
                        not isinstance(pair, (list, tuple))
                        or len(pair) != 2
                        or any(isinstance(d, bool) or not isinstance(d, int) or d <= 0 for d in pair)
                    ):
                        errors.append(
                            f"input.tall_inputs[{idx}] must be a positive [height, width] integer pair."
                        )

    kd = config.get("distillation")
    if not isinstance(kd, dict):
        errors.append("'distillation' section must be a mapping.")
    else:
        temp = kd.get("temperature")
        if not isinstance(temp, (int, float)) or temp <= 0:
            errors.append("distillation.temperature must be > 0.")
        a_kd = kd.get("alpha_kd")
        a_hard = kd.get("alpha_hard")
        if not isinstance(a_kd, (int, float)) or not (0.0 <= a_kd <= 1.0):
            errors.append("distillation.alpha_kd must be in [0, 1].")
        if not isinstance(a_hard, (int, float)) or not (0.0 <= a_hard <= 1.0):
            errors.append("distillation.alpha_hard must be in [0, 1].")
        if (
            isinstance(a_kd, (int, float))
            and isinstance(a_hard, (int, float))
            and not math.isclose(a_kd + a_hard, 1.0, abs_tol=1e-6)
        ):
            errors.append("distillation.alpha_kd + alpha_hard must equal 1.0.")

    qat = config.get("qat")
    if not isinstance(qat, dict):
        errors.append("'qat' section must be a mapping.")
    else:
        if qat.get("target_precision") != "int8":
            errors.append("qat.target_precision must be 'int8'.")
        total_epochs = qat.get("total_epochs")
        qat_start = qat.get("qat_start_epoch")
        if not isinstance(total_epochs, int) or total_epochs <= 0:
            errors.append("qat.total_epochs must be a positive integer.")
        if not isinstance(qat_start, int) or qat_start < 1:
            errors.append("qat.qat_start_epoch must be >= 1.")
        if (
            isinstance(total_epochs, int)
            and isinstance(qat_start, int)
            and qat_start > total_epochs
        ):
            errors.append("qat.qat_start_epoch cannot exceed total_epochs.")

    backbones = config.get("candidate_backbones")
    if not isinstance(backbones, list) or not backbones:
        errors.append("'candidate_backbones' must be a non-empty list.")
    else:
        names = [b.get("name") for b in backbones if isinstance(b, dict)]
        missing = [b for b in REQUIRED_BACKBONES if b not in names]
        if missing:
            errors.append(f"Missing candidate backbones: {', '.join(missing)}.")

    budget = config.get("budget")
    if not isinstance(budget, dict):
        errors.append("'budget' section must be a mapping.")
    else:
        e2e = budget.get("end_to_end_latency_ms")
        if not isinstance(e2e, (int, float)) or e2e <= 0 or e2e > 12.0:
            errors.append("budget.end_to_end_latency_ms must be in (0, 12.0].")

    return errors


def validate_hard_negatives_config(config: dict[str, Any]) -> list[str]:
    """Validate Hard Negative Mining category manifest config."""
    errors: list[str] = []
    categories = config.get("categories")
    if not isinstance(categories, list) or not categories:
        return ["'categories' must be a non-empty list."]

    seen_ids: list[str] = []
    ratio_sum = 0.0
    for idx, item in enumerate(categories):
        if not isinstance(item, dict):
            errors.append(f"categories[{idx}] must be a mapping.")
            continue
        cid = item.get("id")
        ratio = item.get("sampling_ratio")
        if not isinstance(cid, str) or not cid.strip():
            errors.append(f"categories[{idx}].id must be a non-empty string.")
        else:
            seen_ids.append(cid)
        if not isinstance(ratio, (int, float)) or ratio <= 0.0 or ratio > 1.0:
            errors.append(f"categories[{idx}].sampling_ratio must be in (0, 1].")
        else:
            ratio_sum += float(ratio)

    missing = [cid for cid in EXPECTED_HNM_CATEGORIES if cid not in seen_ids]
    if missing:
        errors.append(f"Missing required HNM categories: {', '.join(missing)}.")
    if not math.isclose(ratio_sum, 1.0, abs_tol=1e-6):
        errors.append(f"HNM sampling_ratio values must sum to 1.0, got {ratio_sum:.6f}.")
    return errors
