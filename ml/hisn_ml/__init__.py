"""Hisn offline ML pipeline utilities (pure stdlib with optional ML deps)."""

from .config import (
    load_yaml_file,
    validate_classes_config,
    validate_distill_qat_config,
    validate_hard_negatives_config,
)
from .distillation import (
    combined_kd_loss,
    cross_entropy_from_logits,
    kd_kl_divergence,
    softmax,
)
from .hnm import (
    CATEGORY_IDS,
    compare_fpr,
    compute_category_fpr,
    validate_manifest,
)

__all__ = [
    "CATEGORY_IDS",
    "combined_kd_loss",
    "compare_fpr",
    "compute_category_fpr",
    "cross_entropy_from_logits",
    "kd_kl_divergence",
    "load_yaml_file",
    "softmax",
    "validate_classes_config",
    "validate_distill_qat_config",
    "validate_hard_negatives_config",
    "validate_manifest",
]
