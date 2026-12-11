"""Tier 4 Scenario 3: Large Panorama & High-MP Tiled Inspection + Motion Photo Coexistence (T4-SCEN-03)."""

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

BELOW_ASSETS = ("tile_3072x4096_below.jpg", "tile_4800x4800_below.jpg", "14-jpg实况.jpg")
ABOVE_ASSETS = ("IMG_20261123_50MP_EXIF_THUMB.jpg", "tile_5000x5000_above.jpg", "tile_7000x512_above.jpg")


@register_case(
    case_id="T4-SCEN-03",
    tier=Tier.TIER4,
    features=[FeatureId.F1, FeatureId.F2, FeatureId.F3, FeatureId.F4, FeatureId.F5, FeatureId.F6],
    title="Large Panorama & High-MP Tiled Inspection + Motion Photo Coexistence",
)
def t4_scen_03_tiling_and_motion_coexistence(ctx: RunContext) -> CaseResult:
    feats = [FeatureId.F1, FeatureId.F2, FeatureId.F3, FeatureId.F4, FeatureId.F5, FeatureId.F6]
    title = "Large Panorama & High-MP Tiled Inspection + Motion Photo Coexistence"
    all_names = BELOW_ASSETS + ABOVE_ASSETS
    if ctx.dry_run:
        return dry_run_check_assets(ctx, "T4-SCEN-03", Tier.TIER4, feats, title, all_names)

    t0 = time.monotonic()
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    ensure_app_ready(ctx, ctx.pkg)

    tile_dir = f"{ctx.config.remote_media_dir.rstrip('/')}/TileMix"
    uris: dict[str, str] = {}
    for name in all_names:
        p = ctx.fixtures.get_sample_path(name)
        _, uri = adb.push_and_scan_media(p, remote_dir=tile_dir)
        uris[name] = uri or f"{tile_dir}/{name}"

    errs: list[str] = []
    artifacts: list[str] = []
    all_logs: list[str] = []
    results_map: dict[str, Any] = {}

    # 1. Below-threshold + Motion Photo coexistence
    for name in BELOW_ASSETS:
        adb.clear_logcat()
        adb.open_via_action_view(ctx.pkg, uris[name], mime="image/*")
        viewer_xml, state = wait_viewer_settled(ctx)
        if state != "decoded":
            errs.append(f"{name}: failed to decode (state={state})")
            continue
        logs_one = collect_combined_logs(ctx, ctx.pkg, include_internal=False)
        all_logs.append(logs_one)
        if "below_threshold" not in logs_one and "tiled=false" not in logs_one:
            errs.append(f"{name}: F5 expected below_threshold/tiled=false log")
        if "[Tile] open" in logs_one or "[Tile] attach" in logs_one or "tiled=true" in logs_one:
            errs.append(f"{name}: F5 unexpected tiling log for below-threshold image")

        if name == "14-jpg实况.jpg":
            play_mp = find_first_node(adb, viewer_xml, descs=sel.play_motion_descs)
            if play_mp is None:
                errs.append("14-jpg实况.jpg: F6 Dock Motion Photo play button missing")
            else:
                frames = adb.record_video_frames(
                    duration_s=2.5,
                    out_dir=ctx.artifact_path("t4_s03_motion"),
                    fps=10,
                    trigger_fn=lambda: adb.tap_node(play_mp),
                )
                motion = ctx.probe.detect_animation_motion(frames, roi_norm=(0.2, 0.25, 0.8, 0.75), min_moving_pairs=2)
                if not motion.get("passed"):
                    errs.append(f"14-jpg实况.jpg: F6 Motion Photo playback failed: {motion}")
        results_map[name] = "below_ok"

    # 2. Above-threshold tiled inspection
    for name in ABOVE_ASSETS:
        adb.clear_logcat()
        adb.open_via_action_view(ctx.pkg, uris[name], mime="image/*")
        viewer_xml, state = wait_viewer_settled(ctx, timeout_s=15.0)
        if state != "decoded":
            errs.append(f"{name}: tiled image failed to settle (state={state})")
            continue
        logs_one = collect_combined_logs(ctx, ctx.pkg, include_internal=False)
        all_logs.append(logs_one)
        if "reason=below_threshold" in logs_one or "tiled=false" in logs_one:
            errs.append(f"{name}: F5 unexpectedly skipped tiling")

        _, m_errs = open_three_dot_menu_and_check_no_speed(ctx)
        errs.extend(f"{name}: {e}" for e in m_errs)
        _, rows, raw_texts = open_dock_metadata_sheet(ctx)
        errs.extend(
            f"{name}: {e}"
            for e in assert_r1_viewer_chrome_and_dock(
                ctx,
                viewer_xml,
                rows,
                raw_texts,
                expect_hdr=False,
                expect_format="JPEG",
                expect_decode_method_substr="切块",
            )
        )

        if name == "tile_5000x5000_above.jpg":
            pre = ctx.artifact_path("t4_s03_5000_pre.png")
            post = ctx.artifact_path("t4_s03_5000_post.png")
            adb.capture_screenshot(pre)
            artifacts.append(str(pre))
            adb.tap_xy(540, 1200)
            time.sleep(0.08)
            adb.tap_xy(540, 1200)
            time.sleep(0.45)
            adb.swipe(700, 1200, 350, 1200, duration_ms=250)
            time.sleep(0.45)
            adb.capture_screenshot(post)
            artifacts.append(str(post))
            mae = ctx.probe.frame_mae(pre, post, roi_norm=(0.15, 0.25, 0.85, 0.75))
            if mae <= 2.0:
                errs.append(f"{name}: zoom/pan produced MAE={mae:.2f} <= 2.0")

        results_map[name] = rows.get(sel.metadata_format_key, "")

    logs = "\n".join(p for p in all_logs if p)
    return finalize_case_result(
        ctx,
        "T4-SCEN-03",
        feats,
        title,
        t0,
        errs,
        ok_summary="Tiled panorama + 50MP + Motion Photo coexistence passed",
        details={"files": results_map},
        artifacts=artifacts,
        logs=logs,
    )
