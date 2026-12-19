"""Unit tests for Hisn offline ML pipeline (pure Python stdlib)."""

from __future__ import annotations

import io
import json
import math
import sys
import tempfile
import unittest
from contextlib import redirect_stdout
from pathlib import Path

ML_ROOT = Path(__file__).resolve().parents[1]
CONFIGS_DIR = ML_ROOT / "configs"
if str(ML_ROOT) not in sys.path:
    sys.path.insert(0, str(ML_ROOT))

from hisn_ml.compare_models import format_markdown_table, main as compare_main
from hisn_ml.config import (
    load_yaml_file,
    validate_classes_config,
    validate_distill_qat_config,
    validate_hard_negatives_config,
)
from hisn_ml.distillation import (
    combined_kd_loss,
    cross_entropy_from_logits,
    kd_kl_divergence,
    softmax,
)
from hisn_ml.hnm import compare_fpr, compute_category_fpr, validate_manifest


class TestConfigValidation(unittest.TestCase):
    def test_classes_config_valid(self) -> None:
        cfg = load_yaml_file(CONFIGS_DIR / "classes.yaml")
        self.assertEqual(validate_classes_config(cfg), [])
        names = [c["name"] for c in cfg["classes"]]
        self.assertEqual(
            names,
            [
                "female_face",
                "male_face",
                "hair_head",
                "exposed_area",
                "nsfw_explicit",
                "nsfw_illustration",
            ],
        )

    def test_classes_config_rejects_missing_class(self) -> None:
        cfg = {"classes": [{"id": 0, "name": "female_face"}]}
        errors = validate_classes_config(cfg)
        self.assertTrue(any("Expected 6 classes" in e for e in errors))
        self.assertTrue(any("Missing required classes" in e for e in errors))

    def test_distill_qat_config_valid(self) -> None:
        cfg = load_yaml_file(CONFIGS_DIR / "distill_qat.yaml")
        self.assertEqual(validate_distill_qat_config(cfg), [])
        self.assertEqual(cfg["input"]["tall_inputs"], [[640, 320], [416, 192]])

    def test_distill_qat_rejects_invalid_tall_inputs(self) -> None:
        cfg = load_yaml_file(CONFIGS_DIR / "distill_qat.yaml")
        cfg["input"]["tall_inputs"] = [[640, 0], [416]]
        errors = validate_distill_qat_config(cfg)
        self.assertTrue(any("tall_inputs[0]" in e for e in errors))
        self.assertTrue(any("tall_inputs[1]" in e for e in errors))

    def test_distill_qat_rejects_bad_alphas_and_budget(self) -> None:
        cfg = load_yaml_file(CONFIGS_DIR / "distill_qat.yaml")
        cfg["distillation"]["alpha_kd"] = 0.8
        cfg["distillation"]["alpha_hard"] = 0.8
        cfg["budget"]["end_to_end_latency_ms"] = 20.0
        errors = validate_distill_qat_config(cfg)
        self.assertTrue(any("alpha_kd + alpha_hard" in e for e in errors))
        self.assertTrue(any("12.0" in e for e in errors))

    def test_hard_negatives_config_valid(self) -> None:
        cfg = load_yaml_file(CONFIGS_DIR / "hard_negatives.yaml")
        self.assertEqual(validate_hard_negatives_config(cfg), [])
        self.assertEqual(validate_manifest(cfg), [])

    def test_hard_negatives_rejects_ratio_mismatch(self) -> None:
        cfg = load_yaml_file(CONFIGS_DIR / "hard_negatives.yaml")
        cfg["categories"][0]["sampling_ratio"] = 0.5
        errors = validate_hard_negatives_config(cfg)
        self.assertTrue(any("sum to 1.0" in e for e in errors))


class TestDistillationMath(unittest.TestCase):
    def test_softmax_sums_to_one(self) -> None:
        probs = softmax([1.0, 2.0, 3.0], temperature=2.0)
        self.assertTrue(math.isclose(sum(probs), 1.0, abs_tol=1e-9))
        self.assertGreater(probs[2], probs[1])
        self.assertGreater(probs[1], probs[0])

    def test_kl_divergence_zero_when_identical(self) -> None:
        logits = [0.5, -1.2, 2.3, 0.0, 1.1, -0.4]
        kl = kd_kl_divergence(logits, logits, temperature=4.0)
        self.assertAlmostEqual(kl, 0.0, places=9)

    def test_kl_divergence_positive_when_different(self) -> None:
        teacher = [4.0, 0.1, -1.0, -2.0, 0.5, -1.5]
        student = [0.0, 0.0, 0.0, 0.0, 0.0, 0.0]
        kl = kd_kl_divergence(student, teacher, temperature=4.0)
        self.assertGreater(kl, 0.0)

    def test_combined_kd_loss_weights(self) -> None:
        teacher = [3.0, 0.5, -0.5, -1.0, 0.2, -0.8]
        student = [1.5, 0.2, 0.0, -0.5, 0.1, -0.3]
        out = combined_kd_loss(
            student_logits=student,
            teacher_logits=teacher,
            target_class=0,
            temperature=4.0,
            alpha_kd=0.7,
            alpha_hard=0.3,
        )
        expected_hard = cross_entropy_from_logits(student, 0)
        expected_kd = kd_kl_divergence(student, teacher, temperature=4.0)
        self.assertAlmostEqual(out["hard_loss"], expected_hard, places=9)
        self.assertAlmostEqual(out["kd_loss"], expected_kd, places=9)
        self.assertAlmostEqual(
            out["total_loss"],
            0.7 * expected_kd + 0.3 * expected_hard,
            places=9,
        )

    def test_combined_kd_loss_invalid_alpha_raises(self) -> None:
        with self.assertRaises(ValueError):
            combined_kd_loss([1.0, 0.0], [1.0, 0.0], 0, alpha_kd=0.6, alpha_hard=0.6)


class TestHardNegativeMining(unittest.TestCase):
    def test_compute_category_fpr(self) -> None:
        records = [
            {"category": "statues", "predicted_positive": True},
            {"category": "statues", "predicted_positive": False},
            {"category": "statues", "predicted_positive": False},
            {"category": "statues", "predicted_positive": False},
            {"category": "paintings", "predicted_positive": True},
            {"category": "paintings", "predicted_positive": True},
        ]
        stats = compute_category_fpr(records)
        self.assertAlmostEqual(stats["statues"]["fpr"], 0.25, places=9)
        self.assertAlmostEqual(stats["paintings"]["fpr"], 1.0, places=9)
        self.assertAlmostEqual(stats["overall"]["fpr"], 0.5, places=9)

    def test_compare_fpr_shows_reduction(self) -> None:
        baseline = [
            {"category": "statues", "predicted_positive": True},
            {"category": "statues", "predicted_positive": True},
            {"category": "children", "predicted_positive": True},
            {"category": "children", "predicted_positive": False},
        ]
        candidate = [
            {"category": "statues", "predicted_positive": False},
            {"category": "statues", "predicted_positive": False},
            {"category": "children", "predicted_positive": False},
            {"category": "children", "predicted_positive": False},
        ]
        diff = compare_fpr(baseline, candidate)
        self.assertAlmostEqual(diff["statues"]["delta_fpr"], -1.0, places=9)
        self.assertAlmostEqual(diff["children"]["delta_fpr"], -0.5, places=9)
        self.assertAlmostEqual(diff["overall"]["delta_fpr"], -0.75, places=9)


class TestCompareModelsCLI(unittest.TestCase):
    def test_cli_prints_markdown_table(self) -> None:
        # Synthetic fixtures solely to verify CLI formatting and sorting logic.
        fixtures = [
            {
                "model": "fixture_yolov11n",
                "input_size": 320,
                "hard_negative_fpr": 0.03,
                "recall": 0.88,
                "latency_p50_ms": 9.5,
                "latency_p90_ms": 11.4,
                "int8_size_mb": 3.1,
            },
            {
                "model": "fixture_mobilenetv4_ssd",
                "input_size": 320,
                "hard_negative_fpr": 0.02,
                "recall": 0.86,
                "latency_p50_ms": 7.8,
                "latency_p90_ms": 12.6,
                "int8_size_mb": 4.2,
            },
            {
                "model": "fixture_rtdetr_nano",
                "input_size": 416,
                "hard_negative_fpr": 0.015,
                "recall": 0.90,
                "latency_p50_ms": 14.2,
                "latency_p90_ms": 17.5,
                "int8_size_mb": 6.5,
            },
        ]

        with tempfile.TemporaryDirectory() as tmpdir:
            paths: list[str] = []
            for rep in fixtures:
                p = Path(tmpdir) / f"{rep['model']}.json"
                p.write_text(json.dumps(rep), encoding="utf-8")
                paths.append(str(p))

            buf = io.StringIO()
            with redirect_stdout(buf):
                code = compare_main(["--reports", *paths, "--budget-ms", "12.0"])
            self.assertEqual(code, 0)
            output = buf.getvalue()
            self.assertIn("| Model | Input | HNM FPR | Recall |", output)
            self.assertIn("fixture_mobilenetv4_ssd", output)
            self.assertIn("P50 PASS / P90 OVER", output)
            self.assertIn("| fixture_yolov11n | 320x320 | 3.00% | 88.00% | 9.50 | 11.40 | 3.10 | PASS |", output)
            self.assertIn("| fixture_rtdetr_nano | 416x416 | 1.50% | 90.00% | 14.20 | 17.50 | 6.50 | OVER |", output)

            # Confirm under-budget models sort before over-budget models.
            self.assertLess(
                output.index("fixture_mobilenetv4_ssd"),
                output.index("fixture_rtdetr_nano"),
            )

    def test_format_markdown_table_direct(self) -> None:
        table = format_markdown_table(
            [
                {
                    "model": "fixture_a",
                    "input_size": 320,
                    "hard_negative_fpr": 0.01,
                    "recall": 0.9,
                    "latency_p50_ms": 8.0,
                    "latency_p90_ms": 10.0,
                    "int8_size_mb": 2.5,
                }
            ],
            budget_ms=12.0,
        )
        self.assertIn("PASS", table)


if __name__ == "__main__":
    unittest.main()
