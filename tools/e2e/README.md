# Agallary Opaque-Box E2E Test Framework

Requirement-driven, opaque-box 4-tier E2E suite for Agallary (`com.agallary.debug` and `com.agallary.benchmark`).

## Prerequisites & Host Dependencies

- **Python**: 3.12+ with `Pillow`, `numpy`, `lxml`, `imageio-ffmpeg`
- **Android SDK**:
  - `adb.exe` (`E2E_ADB` env override or `D:\Apps\Android\Sdk\platform-tools\adb.exe`)
  - `emulator.exe` (`E2E_EMULATOR` env override or `D:\Apps\Android\Sdk\emulator\emulator.exe`)
- **FFmpeg**:
  - Resolved in order: `E2E_FFMPEG` env -> `D:\Program Files\ffmpeg\bin\ffmpeg.exe` -> `PATH` -> `imageio_ffmpeg.get_ffmpeg_exe()`

## Directory Layout

- `tools/e2e/run_e2e.py` — Main CLI runner (`--list`, `--dry-run`, `--tier`, `--feature`, `--case`, `--pkg`, `--bench-pkg`, `--low-end`, `--out-dir`)
- `tools/e2e/agallary_e2e/` — Framework package:
  - `config.py` — Repo-anchored paths, binary resolvers, AVD profiles, dual-mode UI selectors, tiling thresholds (`>24 MP || >6000 px`)
  - `models.py` — `FeatureId` (`F1`–`F15`), `Tier` (`tier1`–`tier4`), `Status` (`PASS`/`FAIL`/`ERROR`), `CaseResult`, `TestCase`, `RunContext`
  - `registry.py` — `@register_case(...)` decorator and `pkgutil.walk_packages` case discovery
  - `adb_driver.py` — `AdbDriver` for AVD lifecycle, `ACTION_VIEW` deep-linking, UIAutomator XML dump/query/tap, `screencap`, `screenrecord`+`ffmpeg`, `logcat`/`run-as` logs, `dumpsys window/gfxinfo/meminfo`
  - `image_probe.py` — `ImageProbe` for ROI statistics, frame MAE, animation motion detection, timeline delete transition continuity (`>=3` monotonic frames), UI XML badge/menu/metadata-sheet parsers, and raw `---PROFILEDATA---` nanosecond framestats analysis
  - `fixtures.py` — `FixtureManager` generating 45 deterministic synthetic fixtures into `tmp/e2e_fixtures/` and validating `tools/e2e/raw_samples/manifest.json`
  - `cases/` — Tier 1–4 test case packages (`tier1/`, `tier2/`, `tier3/`, `tier4/`)
- `tools/e2e/raw_samples/` — Acquired public camera RAW samples + SHA-256 `manifest.json`
- `tools/e2e/tests/` — Host-side Python `unittest` self-tests (`test_framework.py`)

## Public RAW Sample Pack (`tools/e2e/raw_samples/`)

All 15 real-camera RAW files are container + IFD0 magic-byte validated and SHA-256 checksummed in `manifest.json`:
- **DNG** (CC0): Apple iPhone 6s Plus, Ricoh GR, Leica M9
- **CR2** (CC0 / CCL): Canon EOS 350D, Canon EOS 7D (sRAW2), plus `cr2_canon_350d_broken.cr2` (`is_corrupt: true` from `f-spot/raw-samples/sample_canon_350d_broken.cr2`)
- **NEF** (CC0): Nikon D40X, Nikon D3200
- **ARW** (CC0): Sony SLT-A57, Sony NEX-6
- **Extended RAWs** (CC0): Canon EOS M50 (`CR3`), Fujifilm X-S1 (`RAF`), Olympus E-P3 (`ORF`), Panasonic DMC-GF6 (`RW2`), Pentax K-x (`PEF`)

> Note: `x86_64` AVDs do not bundle `librawjni.so` (which is `arm64-v8a` only); on `x86_64`, RAW tests exercise Android `ImageDecoder` (`SkRawCodec`) and embedded-JPEG preview paths.

## AVD Profiles

- **Standard (`agallary_e2e.config.E2EConfig.avd_standard`)**:
  `emulator -avd agallary -no-window -no-audio -no-boot-anim -no-snapshot-save -cores 4 -memory 3072 -gpu host`
- **Low-End R5 (`avd_low_end`)**:
  `emulator -avd agallary -no-window -no-audio -no-boot-anim -no-snapshot-load -no-snapshot-save -cores 2 -memory 1536 -gpu swiftshader`
- **Low-End CPU/RAM Isolated (`avd_low_end_host_gpu`)**:
  Same as `low_end` with `-gpu host`

## Usage

```powershell
# Run host unit self-tests
python -m unittest discover -s tools/e2e/tests -v

# List discovered cases and feature/tier coverage
python tools/e2e/run_e2e.py --list

# Validate RAW manifest, generate all synthetic fixtures, and emit dry-run report
python tools/e2e/run_e2e.py --dry-run

# Run specific tiers or features against a booted emulator
python tools/e2e/run_e2e.py --tier 1,2 --pkg com.agallary.debug
python tools/e2e/run_e2e.py --tier all --pkg com.agallary.debug --bench-pkg com.agallary.benchmark --low-end
```

Reports (`report.json` and `report.md`) and captured artifacts are written under `tmp/e2e_runs/<timestamp>/` (or `--out-dir`).
