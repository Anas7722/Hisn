"""Pure-Python Knowledge Distillation (KD) loss helpers.

Implements standard Hinton et al. logit distillation:

    L_kd   = T^2 * KL(softmax(z_teacher / T) || softmax(z_student / T))
    L_hard = cross_entropy(softmax(z_student), target_index)
    L      = alpha_kd * L_kd + alpha_hard * L_hard

Optional NumPy/PyTorch imports are guarded so unit tests and CLI checks run
cleanly without GPU or heavy ML dependencies installed.
"""

from __future__ import annotations

import math
from typing import Sequence

try:
    import numpy as _np  # type: ignore[import-not-found]
except ImportError:  # pragma: no cover - optional dependency
    _np = None

_EPS = 1e-12


def _to_float_list(values: Sequence[float]) -> list[float]:
    if _np is not None and isinstance(values, _np.ndarray):
        return [float(x) for x in values.tolist()]
    return [float(x) for x in values]


def softmax(logits: Sequence[float], temperature: float = 1.0) -> list[float]:
    """Numerically stable softmax with temperature scaling."""
    if temperature <= 0.0:
        raise ValueError("temperature must be > 0.")
    data = _to_float_list(logits)
    if not data:
        raise ValueError("logits must not be empty.")
    scaled = [x / temperature for x in data]
    max_val = max(scaled)
    exps = [math.exp(x - max_val) for x in scaled]
    denom = sum(exps)
    return [e / denom for e in exps]


def kd_kl_divergence(
    student_logits: Sequence[float],
    teacher_logits: Sequence[float],
    temperature: float = 4.0,
) -> float:
    """Compute temperature-scaled KL divergence T^2 * KL(P_teacher || P_student)."""
    s = _to_float_list(student_logits)
    t = _to_float_list(teacher_logits)
    if len(s) != len(t) or not s:
        raise ValueError("student_logits and teacher_logits must have the same non-zero length.")
    p_teacher = softmax(t, temperature=temperature)
    p_student = softmax(s, temperature=temperature)
    kl = 0.0
    for pt, ps in zip(p_teacher, p_student):
        pt_safe = max(pt, _EPS)
        ps_safe = max(ps, _EPS)
        kl += pt * (math.log(pt_safe) - math.log(ps_safe))
    return (temperature * temperature) * max(0.0, kl)


def cross_entropy_from_logits(student_logits: Sequence[float], target_class: int) -> float:
    """Standard single-label cross-entropy loss from raw logits."""
    probs = softmax(student_logits, temperature=1.0)
    if target_class < 0 or target_class >= len(probs):
        raise ValueError(f"target_class {target_class} out of range [0, {len(probs) - 1}].")
    return -math.log(max(probs[target_class], _EPS))


def combined_kd_loss(
    student_logits: Sequence[float],
    teacher_logits: Sequence[float],
    target_class: int,
    temperature: float = 4.0,
    alpha_kd: float = 0.7,
    alpha_hard: float = 0.3,
) -> dict[str, float]:
    """Compute combined hard-target and soft-teacher distillation loss."""
    if not (0.0 <= alpha_kd <= 1.0) or not (0.0 <= alpha_hard <= 1.0):
        raise ValueError("alpha_kd and alpha_hard must be in [0, 1].")
    if not math.isclose(alpha_kd + alpha_hard, 1.0, abs_tol=1e-6):
        raise ValueError("alpha_kd + alpha_hard must equal 1.0.")

    loss_kd = kd_kl_divergence(student_logits, teacher_logits, temperature=temperature)
    loss_hard = cross_entropy_from_logits(student_logits, target_class)
    total = alpha_kd * loss_kd + alpha_hard * loss_hard
    return {
        "total_loss": total,
        "kd_loss": loss_kd,
        "hard_loss": loss_hard,
    }
