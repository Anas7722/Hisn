# Changelog

All notable changes to **Hisn (حصن)** during the rebuild are documented in this file.

## [Unreleased] — Phase 1 (Rebuild): Speed Core

Tracking Issue: #37

### Added
- Foundational reference documentation: `README.md`, `AGENTS.md`, `PRD.md`, `ARCHITECTURE.md`, `ROADMAP.md`, `PARITY.md`.
- Architecture Decision Records (`docs/adr/0001` through `0005` + `docs/adr/README.md`).
- Cross-platform GitHub Actions CI (`.github/workflows/ci.yml`) on `ubuntu-latest` and `windows-latest`.

### Pending (Not Yet Verified)
- Real Android device `< 12ms` end-to-end latency benchmark (no physical device connected yet).
- Linking real `LiteRT` runtime and `INT8` `.tflite` model weights.
