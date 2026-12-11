"""Tier 4 Scenario 9: EXIF Orientation, Bookmark & Redecode Session (T4-SCEN-09)."""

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
    open_dock_metadata_sheet,
    open_three_dot_menu_and_check_no_speed,
    require_adb,
    wait_viewer_settled,
)

ORIENT_FILES = ("orient_3_180.jpg", "orient_6_90cw.jpg", "orient_8_270cw.jpg")
MIN_BOUNDARY_FILES = ("min_1x1.png", "min_1x1.jpg")


@register_case(
    case_id="T4-SCEN-09",
    tier=Tier.TIER4,
    features=[FeatureId.F1, FeatureId.F2, FeatureId.F4, FeatureId.F15],
    title="EXIF Orientation, Bookmark & Redecode Session",
)
def t4_scen_09_orientation_bookmark_history_redecode(ctx: RunContext) -> CaseResult:
    feats = [FeatureId.F1, FeatureId.F2, FeatureId.F4, FeatureId.F15]
    title = "EXIF Orientation, Bookmark & Redecode Session"
    all_names = ORIENT_FILES + MIN_BOUNDARY_FILES
    if ctx.dry_run:
        return dry_run_check_assets(ctx, "T4-SCEN-09", Tier.TIER4, feats, title, all_names)

    t0 = time.monotonic()
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    adb.clear_logcat()
    ensure_app_ready(ctx, ctx.pkg)

    sess_dir = f"{ctx.config.remote_media_dir.rstrip('/')}/OrientBookmark"
    uris: dict[str, str] = {}
    for name in all_names:
        _, uri = adb.push_and_scan_media(ctx.fixtures.get_sample_path(name), remote_dir=sess_dir)
        uris[name] = uri or f"{sess_dir}/{name}"

    errs: list[str] = []
    artifacts: list[str] = []
    session_info: dict[str, Any] = {}

    # 1. Orientation quadrant verification + Bookmark toggle + Redecode
    for idx, name in enumerate(ORIENT_FILES):
        adb.open_via_action_view(ctx.pkg, uris[name], mime="image/*")
        viewer_xml, state = wait_viewer_settled(ctx)
        if state != "decoded":
            errs.append(f"{name}: failed to settle (state={state})")
            continue

        shot = ctx.artifact_path(f"t4_s09_{name}.png")
        adb.capture_screenshot(shot)
        artifacts.append(str(shot))

        tl = ctx.probe.roi_stats(shot, roi_norm=(0.25, 0.38, 0.42, 0.46))["mean_rgb"]
        tr = ctx.probe.roi_stats(shot, roi_norm=(0.58, 0.38, 0.75, 0.46))["mean_rgb"]
        bl = ctx.probe.roi_stats(shot, roi_norm=(0.25, 0.54, 0.42, 0.62))["mean_rgb"]
        br = ctx.probe.roi_stats(shot, roi_norm=(0.58, 0.54, 0.75, 0.62))["mean_rgb"]
        quad_ok = (
            tl[0] > tl[1] + 40 and tl[0] > tl[2] + 40
            and tr[1] > tr[0] + 40 and tr[1] > tr[2] + 40
            and bl[2] > bl[0] + 40 and bl[2] > bl[1] + 40
            and br[0] > br[2] + 40 and br[1] > br[2] + 40
        )
        if not quad_ok:
            errs.append(f"{name}: EXIF orientation quadrant mismatch tl={tl} tr={tr} bl={bl} br={br}")

        if idx == 0:
            # Bookmark toggle cycle
            bm = find_first_node(adb, viewer_xml, descs=sel.bookmark_descs)
            if bm is None:
                errs.append(f"{name}: Dock bookmark button missing ({sel.bookmark_descs})")
            else:
                adb.tap_node(bm)
                time.sleep(0.35)
                bm2 = find_first_node(adb, adb.dump_ui_xml(), descs=sel.bookmark_descs)
                if bm2 is not None:
                    adb.tap_node(bm2)
                    time.sleep(0.35)

        _, m_errs = open_three_dot_menu_and_check_no_speed(ctx)
        errs.extend(f"{name}: {e}" for e in m_errs)

        # Trigger Redecode via 3-dot menu
        more_btn = find_first_node(adb, adb.dump_ui_xml(), descs=(sel.more_btn_desc,))
        if more_btn is not None:
            adb.tap_node(more_btn)
            time.sleep(0.35)
            redecode = find_first_node(adb, adb.dump_ui_xml(), texts=(sel.redecode_menu_text,))
            if redecode is not None:
                adb.tap_node(redecode)
                wait_viewer_settled(ctx)

        _, rows, raw_texts = open_dock_metadata_sheet(ctx)
        errs.extend(
            f"{name}: {e}"
            for e in assert_r1_viewer_chrome_and_dock(
                ctx, adb.dump_ui_xml(), rows, raw_texts, expect_hdr=False, expect_format="JPEG"
            )
        )
        session_info[name] = {"quad_ok": quad_ok}

    # 2. 1x1 boundary images (tiled=false, no crash)
    boundary_logs: list[str] = []
    for name in MIN_BOUNDARY_FILES:
        adb.clear_logcat()
        adb.open_via_action_view(ctx.pkg, uris[name], mime="image/*")
        _, state = wait_viewer_settled(ctx)
        if state != "decoded":
            errs.append(f"{name}: 1x1 boundary failed to settle (state={state})")
        one_logs = collect_combined_logs(ctx, ctx.pkg, include_internal=False)
        boundary_logs.append(one_logs)
        if "tiled=true" in one_logs:
            errs.append(f"{name}: 1x1 boundary unexpectedly triggered tiling")
        session_info[name] = state

    logs = collect_combined_logs(ctx, ctx.pkg, include_internal=False)
    if boundary_logs:
        logs = "\n".join([*boundary_logs, logs])
    return finalize_case_result(
        ctx,
        "T4-SCEN-09",
        feats,
        title,
        t0,
        errs,
        ok_summary="EXIF orientation quadrants + bookmark + redecode + 1x1 boundaries passed",
        details=session_info,
        artifacts=artifacts,
        logs=logs,
    )
