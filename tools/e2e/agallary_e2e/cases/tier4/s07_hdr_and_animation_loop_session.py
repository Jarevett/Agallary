"""Tier 4 Scenario 7: HDR & Animated Playback Loop/One-Shot Toggle Session (T4-SCEN-07)."""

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
    set_settings_switch,
    wait_viewer_settled,
)

ANIM_REVERT_FILES = (("02-jxl-animated.jxl", "JXL"), ("04-webp-animated.webp", "WEBP"))
ANIM_AVIF_HEIC = (("05-avif-animated.avif", "AVIF"), ("06-heic-animated.heic", "HEIC"))
HDR_FILES = (("08-avif-hdr.avif", "AVIF"), ("09-heic-hdr.heic", "HEIC"), ("10-jxl-hdr.jxl", "JXL"))


@register_case(
    case_id="T4-SCEN-07",
    tier=Tier.TIER4,
    features=[FeatureId.F1, FeatureId.F8, FeatureId.F9, FeatureId.F10],
    title="HDR & Animated Playback Loop/One-Shot Toggle Session",
)
def t4_scen_07_hdr_and_animation_loop_session(ctx: RunContext) -> CaseResult:
    feats = [FeatureId.F1, FeatureId.F8, FeatureId.F9, FeatureId.F10]
    title = "HDR & Animated Playback Loop/One-Shot Toggle Session"
    all_names = [n for n, _ in ANIM_REVERT_FILES + ANIM_AVIF_HEIC + HDR_FILES]
    if ctx.dry_run:
        return dry_run_check_assets(ctx, "T4-SCEN-07", Tier.TIER4, feats, title, all_names)

    t0 = time.monotonic()
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    adb.clear_logcat()
    ensure_app_ready(ctx, ctx.pkg)

    hdr_dir = f"{ctx.config.remote_media_dir.rstrip('/')}/HdrAnim"
    uris: dict[str, str] = {}
    for name in all_names:
        _, uri = adb.push_and_scan_media(ctx.fixtures.get_sample_path(name), remote_dir=hdr_dir)
        uris[name] = uri or f"{hdr_dir}/{name}"

    errs: list[str] = []
    session: dict[str, Any] = {}

    # 1. Loop OFF -> JXL/WebP revert to Play triangle; AVIF/HEIC animate
    navigate_to_settings(ctx, ctx.pkg)
    set_settings_switch(ctx, "实况照片循环播放", False)

    for name, _ in ANIM_REVERT_FILES:
        adb.open_via_action_view(ctx.pkg, uris[name], mime="image/*")
        frames = adb.record_video_frames(duration_s=3.0, out_dir=ctx.artifact_path(f"t4_s07_{name}"), fps=12)
        _, state = wait_viewer_settled(ctx)
        if state != "decoded":
            errs.append(f"{name}: failed to settle (state={state})")
        motion = ctx.probe.detect_animation_motion(frames, roi_norm=(0.2, 0.25, 0.8, 0.75), min_moving_pairs=2)

        deadline = time.monotonic() + 8.0
        reverted = False
        play_btn = None
        while time.monotonic() < deadline:
            cur_xml = adb.dump_ui_xml()
            play_btn = find_first_node(adb, cur_xml, descs=sel.play_anim_descs)
            pause_btn = find_first_node(adb, cur_xml, descs=sel.pause_anim_descs)
            if play_btn is not None and pause_btn is None:
                reverted = True
                break
            time.sleep(0.5)

        if not motion.get("passed") and reverted and play_btn is not None:
            frames = adb.record_video_frames(
                duration_s=2.5,
                out_dir=ctx.artifact_path(f"t4_s07_{name}_initial_replay"),
                fps=12,
                trigger_fn=lambda: adb.tap_node(play_btn),
            )
            motion = ctx.probe.detect_animation_motion(frames, roi_norm=(0.2, 0.25, 0.8, 0.75), min_moving_pairs=2)
        if not motion.get("passed"):
            errs.append(f"{name}: F8 animation static")

        if not reverted or play_btn is None:
            errs.append(f"{name}: F8 Dock button did not revert to Play triangle after one-shot completion")
        else:
            replay_frames = adb.record_video_frames(
                duration_s=2.0,
                out_dir=ctx.artifact_path(f"t4_s07_{name}_replay"),
                fps=12,
                trigger_fn=lambda: adb.tap_node(play_btn),
            )
            replay_motion = ctx.probe.detect_animation_motion(
                replay_frames, roi_norm=(0.2, 0.25, 0.8, 0.75), min_moving_pairs=2
            )
            if not replay_motion.get("passed"):
                errs.append(f"{name}: F8 tapping Play failed to replay animation")
        session[name] = {"reverted": reverted}

    for name, _ in ANIM_AVIF_HEIC:
        adb.open_via_action_view(ctx.pkg, uris[name], mime="image/*")
        frames = adb.record_video_frames(duration_s=3.0, out_dir=ctx.artifact_path(f"t4_s07_{name}"), fps=12)
        _, state = wait_viewer_settled(ctx)
        if state != "decoded":
            errs.append(f"{name}: failed to settle (state={state})")
        motion = ctx.probe.detect_animation_motion(frames, roi_norm=(0.2, 0.25, 0.8, 0.75), min_moving_pairs=2)
        if not motion.get("passed"):
            replay_btn = find_first_node(adb, adb.dump_ui_xml(), descs=sel.play_anim_descs)
            if replay_btn is not None:
                frames = adb.record_video_frames(
                    duration_s=2.5,
                    out_dir=ctx.artifact_path(f"t4_s07_{name}_replay"),
                    fps=12,
                    trigger_fn=lambda: adb.tap_node(replay_btn),
                )
                motion = ctx.probe.detect_animation_motion(
                    frames, roi_norm=(0.2, 0.25, 0.8, 0.75), min_moving_pairs=2
                )
        if not motion.get("passed"):
            errs.append(f"{name}: F9 AVIF/HEIC animation static ({motion})")
        session[name] = {"moving_pairs": motion.get("moving_pairs", 0)}

    # 2. Loop ON + HDR Display ON -> verify HDR colorMode & metadata
    navigate_to_settings(ctx, ctx.pkg)
    set_settings_switch(ctx, "实况照片循环播放", True)
    set_settings_switch(ctx, "HDR 显示", True)

    for name, expected_fmt in HDR_FILES:
        adb.open_via_action_view(ctx.pkg, uris[name], mime="image/*")
        viewer_xml, _ = wait_viewer_settled(ctx)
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
            errs.append(f"{name}: F10 missing 'Perceptual Quantizer Encoding'")
        if name == "08-avif-hdr.avif":
            low = blob.lower()
            for tok in ("high", "10bit", "444", "16bit"):
                if tok not in low:
                    errs.append(f"{name}: F10 missing AVIF HDR token {tok!r}")
        session[name] = {"color_mode": cm}

    # 3. HDR Display OFF -> "HDR（已关）" badge -> restore ON
    navigate_to_settings(ctx, ctx.pkg)
    set_settings_switch(ctx, "HDR 显示", False)
    adb.open_via_action_view(ctx.pkg, uris["09-heic-hdr.heic"], mime="image/*")
    off_xml, _ = wait_viewer_settled(ctx)
    off_badges = [b["text"] for b in ctx.probe.parse_top_badges(off_xml, y_max=sel.top_badge_y_max)]
    for b in off_badges:
        b_low = b.lower()
        if any(forb.lower() in b_low for forb in sel.forbidden_r1_top_badges):
            errs.append(f"09-heic-hdr.heic: F1 forbidden top-left badge {b!r}")
        elif b not in sel.hdr_badge_texts:
            errs.append(f"09-heic-hdr.heic: F1 unlisted top-left badge {b!r}")
    if "HDR（已关）" not in off_badges:
        errs.append(f"09-heic-hdr.heic: F10 expected 'HDR（已关）' badge when HDR disabled, got {off_badges!r}")
    navigate_to_settings(ctx, ctx.pkg)
    set_settings_switch(ctx, "HDR 显示", True)

    logs = collect_combined_logs(ctx, ctx.pkg)
    return finalize_case_result(
        ctx,
        "T4-SCEN-07",
        feats,
        title,
        t0,
        errs,
        ok_summary="HDR + Animated loop/one-shot toggle session passed",
        details=session,
        logs=logs,
    )
