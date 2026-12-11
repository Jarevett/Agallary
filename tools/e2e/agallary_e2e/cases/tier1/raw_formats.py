"""Tier 1 E2E test cases for F7 (DNG/RAW opening & multi-vendor RAW matrix)."""

from __future__ import annotations

from agallary_e2e.models import CaseResult, FeatureId, RunContext, Tier
from agallary_e2e.registry import register_case

from ._helpers import (
    assert_process_alive_and_clean,
    check_true,
    dry_run_check,
    fail_if,
    open_more_info_sheet,
    prepare_and_open_sample,
    read_combined_logs,
    run_guarded,
    save_screenshot_artifact,
)


def _verify_raw_sample(
    ctx: RunContext,
    case_id: str,
    sample_name: str,
    artifacts: list[str],
    *,
    idx: int = 0,
    check_metadata: bool = False,
) -> dict:
    sel = ctx.config.selectors
    prefix = f"{case_id}_{idx}"
    prepare_and_open_sample(
        ctx,
        sample_name,
        clear_logs=(idx == 0),
        wait_s=10.0,
        settle_s=1.0,
        artifacts=artifacts,
        artifact_prefix=prefix,
    )
    shot = save_screenshot_artifact(ctx, f"{prefix}_render.png", artifacts)
    stats = ctx.probe.roi_stats(shot)
    check_true(
        stats["std_luma"] > 3.0,
        f"{sample_name}: rendered image appears blank/flat (std_luma={stats['std_luma']:.2f})",
    )
    info: dict = {"sample": sample_name, "std_luma": round(stats["std_luma"], 2)}
    if check_metadata:
        rows, _, _ = open_more_info_sheet(ctx, prefix, artifacts)
        fmt = rows.get(sel.metadata_format_key, "").strip()
        fail_if(not fmt or "未知" in fmt, f"{sample_name}: MetadataSheet 格式 is {fmt!r}")
        has_res = any(k in rows for k in ("分辨率", "原始分辨率", "显示分辨率"))
        check_true(has_res, f"{sample_name}: MetadataSheet missing dimensions: {rows}")
        info["format"] = fmt
        info["rows"] = rows
    return info


@register_case(
    case_id="T1-F07-01",
    tier=Tier.TIER1,
    features=[FeatureId.F7],
    title="Local test DNG IMG_20261123_TEST_RAW.dng opens and renders",
    requires_arm64_for_full_raw=False,
)
def t1_f07_01(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F07-01",
            Tier.TIER1,
            [FeatureId.F7],
            "Local test DNG IMG_20261123_TEST_RAW.dng opens and renders",
            required_samples=("IMG_20261123_TEST_RAW.dng",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        res = _verify_raw_sample(ctx, "T1-F07-01", "IMG_20261123_TEST_RAW.dng", artifacts, check_metadata=True)
        logs = read_combined_logs(ctx)
        check_true(
            any(tok in logs for tok in ("[DNG]", "RAW：", "查看解码成功", "decode-fast", "ImageDecoder")),
            "Missing DNG/RAW decode trace in logs",
        )
        assert_process_alive_and_clean(ctx, logs)
        return (f"Test DNG rendered cleanly (std_luma={res['std_luma']}, fmt={res.get('format')!r})", res)

    return run_guarded(
        ctx,
        "T1-F07-01",
        Tier.TIER1,
        [FeatureId.F7],
        "Local test DNG IMG_20261123_TEST_RAW.dng opens and renders",
        _run,
    )


@register_case(
    case_id="T1-F07-02",
    tier=Tier.TIER1,
    features=[FeatureId.F7],
    title="Real camera DNGs (Apple iPhone 6s Plus, Ricoh GR, Leica M9) open",
    requires_arm64_for_full_raw=False,
)
def t1_f07_02(ctx: RunContext) -> CaseResult:
    samples = ("dng_apple_iphone_6s_plus.dng", "dng_ricoh_gr.dng", "dng_leica_m9.dng")
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F07-02",
            Tier.TIER1,
            [FeatureId.F7],
            "Real camera DNGs (Apple iPhone 6s Plus, Ricoh GR, Leica M9) open",
            required_samples=samples,
            raw_formats=("DNG",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        results = {}
        for idx, sample in enumerate(samples):
            results[sample] = _verify_raw_sample(ctx, "T1-F07-02", sample, artifacts, idx=idx, check_metadata=True)
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return ("All 3 real camera DNG samples opened and rendered", results)

    return run_guarded(
        ctx,
        "T1-F07-02",
        Tier.TIER1,
        [FeatureId.F7],
        "Real camera DNGs (Apple iPhone 6s Plus, Ricoh GR, Leica M9) open",
        _run,
    )


@register_case(
    case_id="T1-F07-03",
    tier=Tier.TIER1,
    features=[FeatureId.F7],
    title="Valid Canon CR2 samples open and render",
    requires_arm64_for_full_raw=True,
)
def t1_f07_03(ctx: RunContext) -> CaseResult:
    samples = ("cr2_canon_eos_350d.cr2", "cr2_canon_eos_7d_sraw2.cr2")
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F07-03",
            Tier.TIER1,
            [FeatureId.F7],
            "Valid Canon CR2 samples open and render",
            required_samples=samples,
            raw_formats=("CR2",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        results = {}
        for idx, sample in enumerate(samples):
            results[sample] = _verify_raw_sample(ctx, "T1-F07-03", sample, artifacts, idx=idx)
        logs = read_combined_logs(ctx)
        check_true(
            any(tok in logs for tok in ("[RAW-TIFF]", "RAW：", "查看解码成功")),
            "Missing CR2 RAW decode log entry",
        )
        assert_process_alive_and_clean(ctx, logs)
        return ("Both Canon CR2 samples opened and rendered", results)

    return run_guarded(
        ctx, "T1-F07-03", Tier.TIER1, [FeatureId.F7], "Valid Canon CR2 samples open and render", _run
    )


@register_case(
    case_id="T1-F07-04",
    tier=Tier.TIER1,
    features=[FeatureId.F7],
    title="Valid Nikon NEF and Sony ARW samples open and render",
    requires_arm64_for_full_raw=True,
)
def t1_f07_04(ctx: RunContext) -> CaseResult:
    samples = ("nef_nikon_d40x.nef", "nef_nikon_d3200.nef", "arw_sony_slt_a57.arw", "arw_sony_nex6.arw")
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F07-04",
            Tier.TIER1,
            [FeatureId.F7],
            "Valid Nikon NEF and Sony ARW samples open and render",
            required_samples=samples,
            raw_formats=("NEF", "ARW"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        results = {}
        for idx, sample in enumerate(samples):
            results[sample] = _verify_raw_sample(ctx, "T1-F07-04", sample, artifacts, idx=idx)
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return ("All 4 Nikon NEF & Sony ARW samples opened and rendered", results)

    return run_guarded(
        ctx, "T1-F07-04", Tier.TIER1, [FeatureId.F7], "Valid Nikon NEF and Sony ARW samples open and render", _run
    )


@register_case(
    case_id="T1-F07-05",
    tier=Tier.TIER1,
    features=[FeatureId.F7],
    title="Extended RAW formats (CR3, RAF, ORF, RW2, PEF) open and render",
    requires_arm64_for_full_raw=True,
)
def t1_f07_05(ctx: RunContext) -> CaseResult:
    samples = (
        "cr3_canon_eos_m50.cr3",
        "raf_fujifilm_xs1.raf",
        "orf_olympus_ep3.orf",
        "rw2_panasonic_gf6.rw2",
        "pef_pentax_kx.pef",
    )
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F07-05",
            Tier.TIER1,
            [FeatureId.F7],
            "Extended RAW formats (CR3, RAF, ORF, RW2, PEF) open and render",
            required_samples=samples,
            raw_formats=("CR3", "RAF", "ORF", "RW2", "PEF"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        results = {}
        for idx, sample in enumerate(samples):
            results[sample] = _verify_raw_sample(ctx, "T1-F07-05", sample, artifacts, idx=idx)
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return ("All 5 extended RAW formats (CR3/RAF/ORF/RW2/PEF) opened and rendered", results)

    return run_guarded(
        ctx,
        "T1-F07-05",
        Tier.TIER1,
        [FeatureId.F7],
        "Extended RAW formats (CR3, RAF, ORF, RW2, PEF) open and render",
        _run,
    )
