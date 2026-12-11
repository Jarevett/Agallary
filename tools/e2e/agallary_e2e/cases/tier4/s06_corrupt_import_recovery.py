"""Tier 4 Scenario 6: Mixed Corrupt/Valid Import Resilience & Recovery Workflow (T4-SCEN-06)."""

from __future__ import annotations

import time
from typing import Any

from agallary_e2e.models import CaseResult, FeatureId, RunContext, Tier
from agallary_e2e.registry import register_case

from ._helpers import (
    assert_r1_viewer_chrome_and_dock,
    collect_combined_logs,
    dry_run_check_assets,
    ensure_app_ready,
    finalize_case_result,
    find_first_node,
    navigate_to_settings,
    open_dock_metadata_sheet,
    require_adb,
    scroll_settings_find_and_tap,
    wait_viewer_settled,
)

CORRUPT_FILES = (
    "cr2_canon_350d_broken.cr2",
    "corrupt_jpg_0byte.jpg",
    "corrupt_png_rand4k.png",
    "corrupt_dng_header_only.dng",
    "corrupt_heic_trunc35.heic",
    "corrupt_avif_trunc35.avif",
    "corrupt_jxl_rand4k.jxl",
    "corrupt_webp_header_only.webp",
)
POLYGLOT_FILES = (("polyglot_avif_as.jpg", "AVIF"), ("polyglot_png_as.dng", "PNG"))
RECOVERY_FILES = ("01-jxl-still.jxl", "IMG_20261123_TEST_RAW.dng")


@register_case(
    case_id="T4-SCEN-06",
    tier=Tier.TIER4,
    features=[FeatureId.F5, FeatureId.F7, FeatureId.F11, FeatureId.F12, FeatureId.F15],
    title="Mixed Corrupt/Valid Import Resilience & Recovery Workflow",
)
def t4_scen_06_corrupt_import_recovery(ctx: RunContext) -> CaseResult:
    feats = [FeatureId.F5, FeatureId.F7, FeatureId.F11, FeatureId.F12, FeatureId.F15]
    title = "Mixed Corrupt/Valid Import Resilience & Recovery Workflow"
    all_names = list(CORRUPT_FILES) + [n for n, _ in POLYGLOT_FILES] + list(RECOVERY_FILES)
    if ctx.dry_run:
        return dry_run_check_assets(
            ctx,
            "T4-SCEN-06",
            Tier.TIER4,
            feats,
            title,
            all_names,
            allow_zero_byte=("corrupt_jpg_0byte.jpg",),
        )

    t0 = time.monotonic()
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    adb.clear_logcat()
    ensure_app_ready(ctx, ctx.pkg)

    mixed_dir = f"{ctx.config.remote_media_dir.rstrip('/')}/MixedCorrupt"
    uris: dict[str, str] = {}
    for name in all_names:
        _, uri = adb.push_and_scan_media(ctx.fixtures.get_sample_path(name), remote_dir=mixed_dir)
        uris[name] = uri or f"{mixed_dir}/{name}"

    errs: list[str] = []
    artifacts: list[str] = []
    states: dict[str, Any] = {}

    # 1. Rescan with corrupt assets present
    navigate_to_settings(ctx, ctx.pkg)
    rescan = scroll_settings_find_and_tap(ctx, text=sel.settings_rescan, max_swipes=3)
    if rescan is None:
        errs.append(f"F11 '{sel.settings_rescan}' not found in Settings")
    else:
        time.sleep(2.0)

    # 2. Open all corrupt files cleanly (no crash)
    for name in CORRUPT_FILES:
        adb.open_via_action_view(ctx.pkg, uris[name], mime="image/*")
        xml, state = wait_viewer_settled(ctx, timeout_s=10.0, allow_error=True)
        states[name] = state
        if not adb.is_process_alive(ctx.pkg):
            errs.append(f"{name}: process crashed opening corrupt media")
            break
        if name == "corrupt_jpg_0byte.jpg":
            retry_btn = find_first_node(adb, xml, texts=(sel.error_retry_text,))
            if retry_btn is not None:
                adb.tap_node(retry_btn)
                time.sleep(0.5)
            adb.press_back()
            time.sleep(0.3)

    # 3. Polyglot format sniffing + R1 decode method check
    for name, expected_fmt in POLYGLOT_FILES:
        adb.open_via_action_view(ctx.pkg, uris[name], mime="image/*")
        viewer_xml, state = wait_viewer_settled(ctx, allow_error=True)
        states[name] = state
        if not adb.is_process_alive(ctx.pkg):
            errs.append(f"{name}: crashed on polyglot")
            continue
        if state == "decoded":
            _, rows, raw_texts = open_dock_metadata_sheet(ctx)
            errs.extend(
                f"{name}: {e}"
                for e in assert_r1_viewer_chrome_and_dock(
                    ctx,
                    viewer_xml,
                    rows,
                    raw_texts,
                    expect_hdr=None,
                    expect_format=expected_fmt,
                )
            )

    # 4. Recovery: valid JXL + DNG must decode cleanly immediately after corrupt stress + R1 check
    for name in RECOVERY_FILES:
        adb.open_via_action_view(ctx.pkg, uris[name], mime="image/*")
        viewer_xml, state = wait_viewer_settled(ctx, timeout_s=12.0, allow_error=False)
        states[name] = state
        if state != "decoded":
            errs.append(f"{name}: recovery decode failed (state={state})")
            continue
        shot = ctx.artifact_path(f"t4_s06_recovery_{name}.png")
        adb.capture_screenshot(shot)
        artifacts.append(str(shot))
        stats = ctx.probe.roi_stats(shot, roi_norm=(0.2, 0.25, 0.8, 0.75))
        if stats["std_luma"] <= 2.0:
            errs.append(f"{name}: recovery render blank (std_luma={stats['std_luma']:.2f})")
        _, rows, raw_texts = open_dock_metadata_sheet(ctx)
        rec_fmt = "DNG" if name.lower().endswith(".dng") else "JXL"
        rec_hdr = None if rec_fmt == "DNG" else False
        errs.extend(
            f"{name}: {e}"
            for e in assert_r1_viewer_chrome_and_dock(
                ctx,
                viewer_xml,
                rows,
                raw_texts,
                expect_hdr=rec_hdr,
                expect_format=rec_fmt,
            )
        )

    logs = collect_combined_logs(ctx, ctx.pkg)
    return finalize_case_result(
        ctx,
        "T4-SCEN-06",
        feats,
        title,
        t0,
        errs,
        ok_summary="Mixed corrupt resilience + polyglot sniffing + valid recovery passed",
        details={"states": states},
        artifacts=artifacts,
        logs=logs,
    )
