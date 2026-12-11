"""Tier 4 Scenario 1: Full 格式样张 Gallery Tour (T4-SCEN-01)."""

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

STILL_SAMPLES = (
    ("01-jxl-still.jxl", "JXL"),
    ("03-webp-still.webp", "WEBP"),
    ("07-svg-still.svg", "SVG"),
    ("11-bmp-still.bmp", "BMP"),
    ("12-ico-still.ico", "ICO"),
    ("13-tif-still.tif", "TIFF"),
)
ANIM_SAMPLES = (
    ("02-jxl-animated.jxl", "JXL"),
    ("04-webp-animated.webp", "WEBP"),
    ("05-avif-animated.avif", "AVIF"),
    ("06-heic-animated.heic", "HEIC"),
)
HDR_SAMPLES = (
    ("08-avif-hdr.avif", "AVIF"),
    ("09-heic-hdr.heic", "HEIC"),
    ("10-jxl-hdr.jxl", "JXL"),
)
MOTION_SAMPLE = "14-jpg实况.jpg"


@register_case(
    case_id="T4-SCEN-01",
    tier=Tier.TIER4,
    features=[
        FeatureId.F1,
        FeatureId.F2,
        FeatureId.F4,
        FeatureId.F5,
        FeatureId.F6,
        FeatureId.F8,
        FeatureId.F9,
        FeatureId.F10,
    ],
    title="Full 格式样张 Gallery Tour (still -> anim -> HDR -> Motion Photo -> Dock info)",
)
def t4_scen_01_format_samples_tour(ctx: RunContext) -> CaseResult:
    feats = [
        FeatureId.F1,
        FeatureId.F2,
        FeatureId.F4,
        FeatureId.F5,
        FeatureId.F6,
        FeatureId.F8,
        FeatureId.F9,
        FeatureId.F10,
    ]
    title = "Full 格式样张 Gallery Tour (still -> anim -> HDR -> Motion Photo -> Dock info)"
    all_names = (
        [n for n, _ in STILL_SAMPLES]
        + [n for n, _ in ANIM_SAMPLES]
        + [n for n, _ in HDR_SAMPLES]
        + [MOTION_SAMPLE]
    )
    if ctx.dry_run:
        return dry_run_check_assets(ctx, "T4-SCEN-01", Tier.TIER4, feats, title, all_names)

    t0 = time.monotonic()
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    adb.clear_logcat()
    ensure_app_ready(ctx, ctx.pkg)

    tour_dir = f"{ctx.config.remote_media_dir.rstrip('/')}/Tour"
    uris: dict[str, str] = {}
    for name in all_names:
        p = ctx.fixtures.get_sample_path(name)
        _, uri = adb.push_and_scan_media(p, remote_dir=tour_dir)
        uris[name] = uri or f"{tour_dir}/{name}"

    errs: list[str] = []
    tour_log: dict[str, Any] = {"still": {}, "anim": {}, "hdr": {}, "motion": {}}

    # 1. Still samples
    for name, expected_fmt in STILL_SAMPLES:
        adb.open_via_action_view(ctx.pkg, uris[name], mime="image/*")
        viewer_xml, state = wait_viewer_settled(ctx)
        if state != "decoded":
            errs.append(f"{name}: failed to settle (state={state})")
            continue
        _, rows, raw_texts = open_dock_metadata_sheet(ctx)
        errs.extend(
            f"{name}: {e}"
            for e in assert_r1_viewer_chrome_and_dock(
                ctx, viewer_xml, rows, raw_texts, expect_hdr=False, expect_format=expected_fmt
            )
        )
        if name in ("01-jxl-still.jxl", "13-tif-still.tif"):
            _, menu_errs = open_three_dot_menu_and_check_no_speed(ctx)
            errs.extend(f"{name}: {e}" for e in menu_errs)
        tour_log["still"][name] = rows.get(sel.metadata_format_key, "")

    # 2. Animated samples
    for name, expected_fmt in ANIM_SAMPLES:
        adb.open_via_action_view(ctx.pkg, uris[name], mime="image/*")
        frames = adb.record_video_frames(duration_s=2.5, out_dir=ctx.artifact_path(f"t4_s01_{name}"), fps=12)
        viewer_xml, state = wait_viewer_settled(ctx)
        if state != "decoded":
            errs.append(f"{name}: animated failed to settle (state={state})")
            continue
        motion = ctx.probe.detect_animation_motion(frames, roi_norm=(0.2, 0.25, 0.8, 0.75), min_moving_pairs=2)
        if not motion.get("passed"):
            replay_btn = find_first_node(adb, adb.dump_ui_xml(), descs=sel.play_anim_descs)
            if replay_btn is not None:
                frames = adb.record_video_frames(
                    duration_s=2.5,
                    out_dir=ctx.artifact_path(f"t4_s01_{name}_replay"),
                    fps=12,
                    trigger_fn=lambda: adb.tap_node(replay_btn),
                )
                motion = ctx.probe.detect_animation_motion(
                    frames, roi_norm=(0.2, 0.25, 0.8, 0.75), min_moving_pairs=2
                )
        if not motion.get("passed"):
            errs.append(f"{name}: F8/F9 animation produced insufficient motion ({motion})")
        badges = [b["text"] for b in ctx.probe.parse_top_badges(viewer_xml, y_max=sel.top_badge_y_max)]
        for b in badges:
            b_low = b.lower()
            if any(forb.lower() in b_low for forb in sel.forbidden_r1_top_badges):
                errs.append(f"{name}: F1 forbidden top-left badge {b!r}")
            elif b != sel.anim_badge_text:
                errs.append(f"{name}: F1 unlisted top-left badge {b!r}")
        pause_btn = find_first_node(adb, adb.dump_ui_xml(), descs=sel.pause_anim_descs)
        if pause_btn is not None:
            adb.tap_node(pause_btn)
            time.sleep(0.3)
            play_btn = find_first_node(adb, adb.dump_ui_xml(), descs=sel.play_anim_descs)
            if play_btn is None:
                errs.append(f"{name}: F8 Dock pause did not switch to play")
            else:
                adb.tap_node(play_btn)
                time.sleep(0.3)
        tour_log["anim"][name] = {"moving_pairs": motion.get("moving_pairs", 0)}

    # 3. HDR samples
    for name, expected_fmt in HDR_SAMPLES:
        adb.open_via_action_view(ctx.pkg, uris[name], mime="image/*")
        viewer_xml, state = wait_viewer_settled(ctx)
        if state != "decoded":
            errs.append(f"{name}: HDR failed to settle (state={state})")
            continue
        cm = adb.get_window_color_mode(ctx.pkg)
        if cm != 2:
            errs.append(f"{name}: F10 expected colorMode == 2, got {cm}")
        _, rows, raw_texts = open_dock_metadata_sheet(ctx)
        errs.extend(
            f"{name}: {e}"
            for e in assert_r1_viewer_chrome_and_dock(
                ctx, viewer_xml, rows, raw_texts, expect_hdr=True, expect_format=expected_fmt
            )
        )
        blob = " ".join(list(rows.values()) + raw_texts)
        if name == "09-heic-hdr.heic" and "Perceptual Quantizer Encoding" not in blob:
            errs.append(f"{name}: F10 missing 'Perceptual Quantizer Encoding' in Dock")
        if name == "08-avif-hdr.avif":
            low = blob.lower()
            for tok in ("high", "10bit", "444", "16bit"):
                if tok not in low:
                    errs.append(f"{name}: F10 missing AVIF HDR token {tok!r}")
        tour_log["hdr"][name] = {"color_mode": cm, "rows": rows}

    # 4. Motion Photo
    adb.clear_logcat()
    adb.open_via_action_view(ctx.pkg, uris[MOTION_SAMPLE], mime="image/*")
    mp_xml, mp_state = wait_viewer_settled(ctx)
    if mp_state != "decoded":
        errs.append(f"{MOTION_SAMPLE}: failed to settle (state={mp_state})")
    else:
        mp_badges = [b["text"] for b in ctx.probe.parse_top_badges(mp_xml, y_max=sel.top_badge_y_max)]
        if sel.anim_badge_text not in mp_badges:
            errs.append(f"{MOTION_SAMPLE}: missing '{sel.anim_badge_text}' badge (got {mp_badges!r})")
        _, mp_rows, mp_raw_texts = open_dock_metadata_sheet(ctx)
        errs.extend(
            f"{MOTION_SAMPLE}: {e}"
            for e in assert_r1_viewer_chrome_and_dock(
                ctx,
                mp_xml,
                mp_rows,
                mp_raw_texts,
                expect_hdr=False,
                allow_motion_badge=True,
                expect_format="JPEG",
            )
        )
        mp_method = mp_rows.get(sel.metadata_decode_method_key, "")
        if "切块" in mp_method or "区域" in mp_method:
            errs.append(f"{MOTION_SAMPLE}: F5 unexpected tiled decode method in Dock: {mp_method!r}")
        play_mp = find_first_node(adb, adb.dump_ui_xml(), descs=sel.play_motion_descs)
        if play_mp is None:
            errs.append(f"{MOTION_SAMPLE}: F6 missing Dock Motion Photo play button")
        else:
            mp_frames = adb.record_video_frames(
                duration_s=2.0,
                out_dir=ctx.artifact_path("t4_s01_motion"),
                fps=10,
                trigger_fn=lambda: adb.tap_node(play_mp),
            )
            mp_motion = ctx.probe.detect_animation_motion(mp_frames, roi_norm=(0.2, 0.25, 0.8, 0.75), min_moving_pairs=2)
            if not mp_motion.get("passed"):
                errs.append(f"{MOTION_SAMPLE}: F6 Motion Photo playback static: {mp_motion}")
            tour_log["motion"]["moving_pairs"] = mp_motion.get("moving_pairs", 0)

    logs = collect_combined_logs(ctx, ctx.pkg, include_internal=False)
    if "实况照片：检测到内嵌视频" not in logs:
        errs.append(f"{MOTION_SAMPLE}: F6 missing embedded video log")
    if "below_threshold" not in logs and "tiled=false" not in logs:
        errs.append(f"{MOTION_SAMPLE}: F5 missing non-tiled log ('below_threshold' or 'tiled=false')")
    if "[Tile] open" in logs or "[Tile] attach" in logs or "tiled=true" in logs:
        errs.append(f"{MOTION_SAMPLE}: F5 unexpected tiling log detected for Motion Photo")

    return finalize_case_result(
        ctx,
        "T4-SCEN-01",
        feats,
        title,
        t0,
        errs,
        ok_summary="Full 格式样张 Gallery Tour (14 formats) passed R1/R2/R3",
        details={"tour": tour_log},
        logs=logs,
    )
