"""Tier 4 Scenario 2: Multi-Vendor Camera RAW Review Workflow (T4-SCEN-02)."""

from __future__ import annotations

import time
from typing import Any

from agallary_e2e.models import CaseResult, FeatureId, RunContext, Status, Tier
from agallary_e2e.registry import register_case

from ._helpers import (
    assert_r1_viewer_chrome_and_dock,
    collect_combined_logs,
    dry_run_check_assets,
    ensure_app_ready,
    finalize_case_result,
    find_first_node,
    open_dock_metadata_sheet,
    open_three_dot_menu_and_check_no_speed,
    require_adb,
    wait_viewer_settled,
)


@register_case(
    case_id="T4-SCEN-02",
    tier=Tier.TIER4,
    features=[FeatureId.F1, FeatureId.F2, FeatureId.F4, FeatureId.F7, FeatureId.F15],
    title="Multi-Vendor Camera RAW Review Workflow (DNG, CR2, NEF, ARW, CR3, RAF, ORF, RW2, PEF + metadata + share/rotate)",
)
def t4_scen_02_raw_vendor_review(ctx: RunContext) -> CaseResult:
    feats = [FeatureId.F1, FeatureId.F2, FeatureId.F4, FeatureId.F7, FeatureId.F15]
    title = "Multi-Vendor Camera RAW Review Workflow (DNG, CR2, NEF, ARW, CR3, RAF, ORF, RW2, PEF + metadata + share/rotate)"
    raw_specs: list[tuple[str, str]] = [("IMG_20261123_TEST_RAW.dng", "DNG")]
    manifest_err: str | None = None
    try:
        manifest_raws = ctx.fixtures.get_raw_samples(include_corrupt=False)
        raw_specs.extend((e["filename"], e["format"]) for e in manifest_raws)
    except Exception as exc:
        manifest_err = f"get_raw_samples failed: {exc}"

    if ctx.dry_run:
        res = dry_run_check_assets(
            ctx,
            "T4-SCEN-02",
            Tier.TIER4,
            feats,
            title,
            [n for n, _ in raw_specs],
            raw_checks=raw_specs,
            extra_details={"raw_count": len(raw_specs)},
        )
        if manifest_err:
            res.details.setdefault("errors", []).append(manifest_err)
            res.status = Status.FAIL
            res.summary = f"dry-run FAIL: {'; '.join(res.details['errors'])}"
        return res

    t0 = time.monotonic()
    if manifest_err:
        return CaseResult(
            case_id="T4-SCEN-02",
            tier=Tier.TIER4,
            features=feats,
            title=title,
            status=Status.FAIL,
            duration_s=time.monotonic() - t0,
            summary=manifest_err,
            details={"errors": [manifest_err]},
        )
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    adb.clear_logcat()
    ensure_app_ready(ctx, ctx.pkg)

    raw_dir = f"{ctx.config.remote_media_dir.rstrip('/')}/RAW"
    uris: dict[str, str] = {}
    for fname, _ in raw_specs:
        p = ctx.fixtures.get_sample_path(fname)
        _, uri = adb.push_and_scan_media(p, remote_dir=raw_dir)
        uris[fname] = uri or f"{raw_dir}/{fname}"

    errs: list[str] = []
    artifacts: list[str] = []
    raw_matrix: list[dict[str, Any]] = []
    menu_checked_formats: set[str] = set()

    for fname, fmt in raw_specs:
        adb.open_via_action_view(ctx.pkg, uris[fname], mime="image/*")
        viewer_xml, state = wait_viewer_settled(ctx, timeout_s=14.0, allow_error=True)
        row_info: dict[str, Any] = {"filename": fname, "format": fmt, "state": state}

        if state == "decoded":
            shot = ctx.artifact_path(f"t4_s02_{fname}.png")
            adb.capture_screenshot(shot)
            artifacts.append(str(shot))
            stats = ctx.probe.roi_stats(shot, roi_norm=(0.2, 0.25, 0.8, 0.75))
            row_info["std_luma"] = round(stats["std_luma"], 2)
            if stats["std_luma"] <= 2.0:
                errs.append(f"{fname}: decoded screen blank (std_luma={stats['std_luma']:.2f})")

            if fmt in ("DNG", "CR2", "NEF") and fmt not in menu_checked_formats:
                _, m_errs = open_three_dot_menu_and_check_no_speed(ctx)
                errs.extend(f"{fname}: {e}" for e in m_errs)
                menu_checked_formats.add(fmt)

            _, rows, raw_texts = open_dock_metadata_sheet(ctx)
            row_info["dock_format"] = rows.get(sel.metadata_format_key, "")
            row_info["dock_decode_method"] = rows.get(sel.metadata_decode_method_key, "")
            errs.extend(
                f"{fname}: {e}"
                for e in assert_r1_viewer_chrome_and_dock(
                    ctx, viewer_xml, rows, raw_texts, expect_format=fmt if fmt == "DNG" else None
                )
            )

            # Rotate + Share workflow on primary DNGs
            if fname in ("IMG_20261123_TEST_RAW.dng", "dng_apple_iphone_6s_plus.dng"):
                rot_btn = find_first_node(adb, adb.dump_ui_xml(), descs=(sel.rotate_desc,))
                if rot_btn is None:
                    errs.append(f"{fname}: rotate button missing")
                else:
                    adb.tap_node(rot_btn)
                    time.sleep(0.5)
                    rot_shot = ctx.artifact_path(f"t4_s02_{fname}_rot.png")
                    adb.capture_screenshot(rot_shot)
                    artifacts.append(str(rot_shot))
                    mae = ctx.probe.frame_mae(shot, rot_shot, roi_norm=(0.15, 0.2, 0.85, 0.8))
                    row_info["rotate_mae"] = round(mae, 2)
                    if mae <= 3.0:
                        errs.append(f"{fname}: rotate 90° produced MAE={mae:.2f} <= 3.0")

                share_btn = find_first_node(adb, adb.dump_ui_xml(), descs=sel.share_descs)
                if share_btn is None:
                    errs.append(f"{fname}: Dock Share button missing")
                else:
                    adb.tap_node(share_btn)
                    time.sleep(0.6)
                    adb.press_back()
                    time.sleep(0.3)
        elif fmt == "DNG":
            errs.append(f"{fname}: F7 DNG failed to decode (state={state})")

        if not adb.is_process_alive(ctx.pkg):
            errs.append(f"{fname}: process crashed during RAW review")
        raw_matrix.append(row_info)

    logs = collect_combined_logs(ctx, ctx.pkg)
    return finalize_case_result(
        ctx,
        "T4-SCEN-02",
        feats,
        title,
        t0,
        errs,
        ok_summary=f"Multi-vendor RAW review ({len(raw_specs)} valid RAWs) completed without crash",
        details={"raw_matrix": raw_matrix},
        artifacts=artifacts,
        logs=logs,
    )
