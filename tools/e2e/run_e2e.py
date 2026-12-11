#!/usr/bin/env python3
"""Main CLI runner for Agallary opaque-box E2E test suite."""

from __future__ import annotations

import argparse
import datetime as dt
import json
import sys
import time
import traceback
from collections import Counter
from pathlib import Path
from typing import Any

# Allow invoking from repo root (`python tools/e2e/run_e2e.py`) without PYTHONPATH
_E2E_ROOT = Path(__file__).resolve().parent
if str(_E2E_ROOT) not in sys.path:
    sys.path.insert(0, str(_E2E_ROOT))

from agallary_e2e.adb_driver import AdbDriver
from agallary_e2e.config import E2EConfig
from agallary_e2e.fixtures import FixtureManager, validate_raw_manifest
from agallary_e2e.image_probe import ImageProbe
from agallary_e2e.models import CaseResult, FeatureId, RunContext, Status, TestCase, Tier
from agallary_e2e.registry import discover_cases, filter_cases


def _parse_tiers(raw: str | None) -> list[Tier] | None:
    if not raw or raw.strip().lower() == "all":
        return None
    return [Tier.from_token(tok) for tok in raw.split(",") if tok.strip()]


def _parse_features(raw: str | None) -> list[FeatureId] | None:
    if not raw:
        return None
    out: list[FeatureId] = []
    for tok in raw.split(","):
        norm = tok.strip().upper()
        if norm:
            out.append(FeatureId(norm))
    return out or None


def _parse_cases(raw: str | None) -> list[str] | None:
    if not raw:
        return None
    items = [tok.strip() for tok in raw.split(",") if tok.strip()]
    return items or None


def _print_case_listing(cases: list[TestCase]) -> None:
    print(f"Discovered {len(cases)} E2E test case(s).")
    tier_counts = Counter(c.tier.value for c in cases)
    feat_counts: Counter[str] = Counter()
    for c in cases:
        for f in c.features:
            feat_counts[f.value] += 1

    print("Tier breakdown:")
    for t in Tier:
        print(f"  {t.value}: {tier_counts.get(t.value, 0)}")

    print("Feature coverage:")
    for f in FeatureId:
        print(f"  {f.value}: {feat_counts.get(f.value, 0)}")

    if cases:
        print("\nCases:")
        for c in cases:
            feats = ",".join(f.value for f in c.features)
            print(f"  [{c.tier.value}] {c.case_id} ({feats}) - {c.title}")


def _write_reports(
    out_dir: Path,
    *,
    mode: str,
    config: E2EConfig,
    pkg: str,
    bench_pkg: str,
    low_end: bool,
    preflight: dict[str, Any],
    results: list[CaseResult],
) -> tuple[Path, Path]:
    out_dir.mkdir(parents=True, exist_ok=True)
    counts = Counter(r.status.value for r in results)
    report_data = {
        "schema_version": 1,
        "generated_at": dt.datetime.now(dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "mode": mode,
        "pkg": pkg,
        "bench_pkg": bench_pkg,
        "low_end": low_end,
        "preflight": preflight,
        "summary": {
            "total": len(results),
            "pass": counts.get(Status.PASS.value, 0),
            "fail": counts.get(Status.FAIL.value, 0),
            "error": counts.get(Status.ERROR.value, 0),
        },
        "results": [r.to_dict() for r in results],
    }

    json_path = out_dir / "report.json"
    json_path.write_text(json.dumps(report_data, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")

    lines = [
        f"# Agallary E2E Report ({mode})",
        "",
        f"- Generated: `{report_data['generated_at']}`",
        f"- Debug package: `{pkg}` | Benchmark package: `{bench_pkg}` | Low-end mode: `{low_end}`",
        f"- Totals: `total={report_data['summary']['total']}`, "
        f"`PASS={report_data['summary']['pass']}`, "
        f"`FAIL={report_data['summary']['fail']}`, "
        f"`ERROR={report_data['summary']['error']}`",
        f"- Preflight RAW manifest valid: `{preflight.get('raw_manifest_valid')}` "
        f"({preflight.get('raw_count', 0)} files), Synthetic fixtures: `{preflight.get('synthetic_count', 0)}`",
    ]
    if preflight.get("preflight_errors"):
        err_str = "; ".join(str(e) for e in preflight["preflight_errors"]).replace("`", "'")
        lines.append(f"- Preflight errors: `{err_str}`")
    lines.extend(
        [
            "",
            "| Case ID | Tier | Features | Status | Duration (s) | Summary |",
            "|---|---|---|---|---:|---|",
        ]
    )
    for r in results:
        feats = ", ".join(f.value for f in r.features)
        summary = r.summary.replace("|", "\\|").replace("\n", " ")
        lines.append(f"| `{r.case_id}` | `{r.tier.value}` | `{feats}` | **{r.status.value}** | {r.duration_s:.2f} | {summary} |")

    md_path = out_dir / "report.md"
    md_path.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return (json_path, md_path)


def _run_preflight(config: E2EConfig, fixtures: FixtureManager) -> dict[str, Any]:
    preflight_errors: list[str] = []
    synth: dict[str, list[Path]] = {}
    try:
        synth = fixtures.ensure_all_fixtures()
    except (FileNotFoundError, OSError, RuntimeError) as exc:
        preflight_errors.append(f"ensure_all_fixtures failed: {exc}")
    synth_count = sum(len(v) for v in synth.values())

    try:
        raw_res = validate_raw_manifest(config.raw_samples_dir)
    except (FileNotFoundError, OSError, ValueError, RuntimeError) as exc:
        raw_res = {
            "valid": False,
            "count": 0,
            "verified_count": 0,
            "errors": [str(exc)],
            "samples": [],
        }
        preflight_errors.append(f"validate_raw_manifest failed: {exc}")

    if not raw_res.get("valid", False):
        for err in raw_res.get("errors", []):
            msg = f"RAW manifest: {err}"
            if msg not in preflight_errors:
                preflight_errors.append(msg)

    core_samples = sorted(p.name for p in config.samples_dir.iterdir() if p.is_file()) if config.samples_dir.exists() else []
    r12_samples = sorted(p.name for p in config.r12_mix_dir.iterdir() if p.is_file()) if config.r12_mix_dir.exists() else []
    return {
        "raw_manifest_valid": bool(raw_res["valid"]),
        "raw_count": raw_res["count"],
        "raw_errors": raw_res["errors"],
        "preflight_errors": preflight_errors,
        "synthetic_count": synth_count,
        "synthetic_categories": {k: len(v) for k, v in synth.items()},
        "core_samples_count": len(core_samples),
        "r12_mix_count": len(r12_samples),
        "binaries": {
            "adb": config.adb_path,
            "adb_exists": Path(config.adb_path).exists(),
            "emulator": config.emulator_path,
            "emulator_exists": Path(config.emulator_path).exists(),
            "ffmpeg": config.ffmpeg_path,
            "ffmpeg_exists": Path(config.ffmpeg_path).exists(),
        },
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Agallary opaque-box E2E test runner")
    parser.add_argument("--list", action="store_true", help="List discovered E2E cases and coverage counts")
    parser.add_argument("--dry-run", action="store_true", help="Validate fixtures, RAW manifest, and plan without live ADB")
    parser.add_argument("--tier", type=str, default=None, help="Comma-separated tiers (e.g. 1,2 or all)")
    parser.add_argument("--feature", type=str, default=None, help="Comma-separated features (e.g. F1,F7)")
    parser.add_argument("--case", type=str, default=None, help="Comma-separated case IDs")
    parser.add_argument("--pkg", type=str, default=None, help="Target debug APK package")
    parser.add_argument("--bench-pkg", type=str, default=None, help="Target benchmark APK package")
    parser.add_argument("--low-end", action="store_true", help="Mark run context as low-end AVD profile")
    parser.add_argument("--out-dir", type=str, default=None, help="Custom output directory for report.json/report.md")
    args = parser.parse_args(argv)

    config = E2EConfig.default()
    pkg = args.pkg or config.debug_pkg
    bench_pkg = args.bench_pkg or config.bench_pkg

    all_cases = discover_cases("agallary_e2e.cases")
    selected = filter_cases(
        all_cases,
        tiers=_parse_tiers(args.tier),
        features=_parse_features(args.feature),
        case_ids=_parse_cases(args.case),
    )

    if args.list:
        _print_case_listing(selected)
        return 0

    timestamp = dt.datetime.now().strftime("%Y%m%d_%H%M%S")
    run_dir = Path(args.out_dir).resolve() if args.out_dir else (config.runs_dir / timestamp)

    fixtures = FixtureManager(config)
    probe = ImageProbe()
    preflight = _run_preflight(config, fixtures)

    if args.dry_run:
        ctx = RunContext(
            config=config,
            adb=None,
            probe=probe,
            fixtures=fixtures,
            run_dir=run_dir,
            pkg=pkg,
            bench_pkg=bench_pkg,
            dry_run=True,
            low_end=args.low_end,
        )
        results: list[CaseResult] = []
        for tc in selected:
            t0 = time.monotonic()
            try:
                res = tc.run(ctx)
            except Exception as exc:
                res = CaseResult(
                    case_id=tc.case_id,
                    tier=tc.tier,
                    features=list(tc.features),
                    title=tc.title,
                    status=Status.ERROR,
                    duration_s=time.monotonic() - t0,
                    summary=f"Dry-run error: {exc}",
                    details={"traceback": traceback.format_exc()},
                )
            results.append(res)

        json_path, md_path = _write_reports(
            run_dir,
            mode="dry-run",
            config=config,
            pkg=pkg,
            bench_pkg=bench_pkg,
            low_end=args.low_end,
            preflight=preflight,
            results=results,
        )
        has_preflight_errors = (not preflight["raw_manifest_valid"]) or bool(preflight.get("preflight_errors"))
        has_case_failures = bool(results and any(r.status != Status.PASS for r in results))
        if has_preflight_errors or has_case_failures:
            if not preflight["raw_manifest_valid"]:
                print(f"ERROR: RAW manifest validation failed: {preflight['raw_errors']}", file=sys.stderr)
            for err in preflight.get("preflight_errors", []):
                print(f"ERROR: Preflight failed: {err}", file=sys.stderr)
            print(
                f"Dry-run FAIL: raw_samples={preflight['raw_count']}, "
                f"synthetic_fixtures={preflight['synthetic_count']}, "
                f"selected_cases={len(selected)} -> {json_path}, {md_path}",
                file=sys.stderr,
            )
            return 1
        print(
            f"Dry-run OK: raw_samples={preflight['raw_count']}, "
            f"synthetic_fixtures={preflight['synthetic_count']}, "
            f"selected_cases={len(selected)} -> {json_path}, {md_path}"
        )
        return 0

    # Live execution mode
    if not preflight["raw_manifest_valid"] or preflight.get("preflight_errors"):
        if not preflight["raw_manifest_valid"]:
            print(f"ERROR: RAW manifest validation failed: {preflight['raw_errors']}", file=sys.stderr)
        for err in preflight.get("preflight_errors", []):
            print(f"ERROR: Preflight failed: {err}", file=sys.stderr)
        return 1
    if not selected:
        print("ERROR: No matching E2E test cases found for live execution.", file=sys.stderr)
        return 1

    adb = AdbDriver(config)
    adb.ensure_device()
    ctx = RunContext(
        config=config,
        adb=adb,
        probe=probe,
        fixtures=fixtures,
        run_dir=run_dir,
        pkg=pkg,
        bench_pkg=bench_pkg,
        dry_run=False,
        low_end=args.low_end,
    )

    results = []
    for tc in selected:
        t0 = time.monotonic()
        try:
            res = tc.run(ctx)
        except Exception as exc:
            res = CaseResult(
                case_id=tc.case_id,
                tier=tc.tier,
                features=list(tc.features),
                title=tc.title,
                status=Status.ERROR,
                duration_s=time.monotonic() - t0,
                summary=f"Unhandled exception: {exc}",
                details={"traceback": traceback.format_exc()},
            )
        results.append(res)
        print(f"[{res.status.value}] {res.case_id} ({res.duration_s:.2f}s) - {res.summary}")

    json_path, md_path = _write_reports(
        run_dir,
        mode="live",
        config=config,
        pkg=pkg,
        bench_pkg=bench_pkg,
        low_end=args.low_end,
        preflight=preflight,
        results=results,
    )
    print(f"Reports written to {json_path} and {md_path}")
    all_passed = len(results) > 0 and all(r.status == Status.PASS for r in results)
    return 0 if all_passed else 1


if __name__ == "__main__":
    raise SystemExit(main())
