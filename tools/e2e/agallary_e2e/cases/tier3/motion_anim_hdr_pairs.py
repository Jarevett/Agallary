"""Tier 3 Module 2: HDR, Multi-Frame Animation, Motion Photo & Delete Transition pairs (T3-07..T3-12)."""

from __future__ import annotations

import time
from typing import Any

from agallary_e2e.models import CaseResult, FeatureId, RunContext, Status, Tier
from agallary_e2e.registry import register_case

from ._helpers import (
    NON_EMPTY_BOUNDS,
    check_no_crash,
    check_r1_badges_menu_and_dock,
    collect_combined_logs,
    collect_metadata_rows,
    dry_run_verify_assets,
    inspect_top_badges_and_menu,
    make_result,
    navigate_to_settings,
    open_image_in_viewer,
    prepare_clean_app,
    require_adb,
    set_settings_switch,
    wait_for_node,
)


def _find_any_desc_node(ctx: RunContext, descs: tuple[str, ...]):
    adb = require_adb(ctx)
    xml = adb.dump_ui_xml()
    for d in descs:
        nodes = adb.find_nodes(xml, content_desc=d, bounds_filter=NON_EMPTY_BOUNDS)
        if nodes:
            return nodes[0]
    return None


@register_case(
    case_id="T3-07",
    tier=Tier.TIER3,
    features=[FeatureId.F1, FeatureId.F4, FeatureId.F10],
    title="HDR HEIC/AVIF/JXL + zoom/pan + COLOR_MODE_HDR + Dock PQ/high/10bit-444/16bit metadata",
)
def t3_07_hdr_zoom_metadata_r1_r3(ctx: RunContext) -> CaseResult:
    feats = [FeatureId.F1, FeatureId.F4, FeatureId.F10]
    title = "HDR HEIC/AVIF/JXL + zoom/pan + COLOR_MODE_HDR + Dock PQ/high/10bit-444/16bit metadata"
    specs = (("09-heic-hdr.heic", "HEIC"), ("08-avif-hdr.avif", "AVIF"), ("10-jxl-hdr.jxl", "JXL"))
    if ctx.dry_run:
        return dry_run_verify_assets(ctx, "T3-07", Tier.TIER3, feats, title, sample_names=[n for n, _ in specs])

    t0 = time.monotonic()
    adb = require_adb(ctx)
    paths = [ctx.fixtures.get_sample_path(n) for n, _ in specs]
    pushed = prepare_clean_app(ctx, push_files=paths, remote_subdir="T3_07")

    errs: list[str] = []
    artifacts: list[str] = []
    per_file: dict[str, Any] = {}

    for fname, expected_fmt in specs:
        _, uri = pushed[fname]
        viewer_xml, state = open_image_in_viewer(ctx, uri or fname, settle_s=1.5)
        if state != "decoded":
            errs.append(f"{fname}: failed to decode (state={state})")
            continue

        cm_before = adb.get_window_color_mode(ctx.pkg)
        if cm_before != 2:
            errs.append(f"{fname}: F10 expected COLOR_MODE_HDR (2), got {cm_before}")

        badges = [b["text"] for b in ctx.probe.parse_top_badges(viewer_xml, y_max=ctx.config.selectors.top_badge_y_max)]
        for b in badges:
            b_low = b.lower()
            if any(forb.lower() in b_low for forb in ctx.config.selectors.forbidden_r1_top_badges):
                errs.append(f"{fname}: F1 forbidden badge {b!r}")
            elif b not in ctx.config.selectors.hdr_badge_texts:
                errs.append(f"{fname}: F1 unlisted top-left badge {b!r}")
        if "HDR" not in badges:
            errs.append(f"{fname}: F1/F10 missing 'HDR' top-left badge (got {badges!r})")

        shot_before = ctx.artifact_path(f"t3_07_{fname}_prezoom.png")
        adb.capture_screenshot(shot_before)
        artifacts.append(str(shot_before))

        # Double-tap zoom + pan swipe
        adb.tap_xy(540, 1200)
        time.sleep(0.08)
        adb.tap_xy(540, 1200)
        time.sleep(0.45)
        adb.swipe(700, 1200, 350, 1200, duration_ms=250)
        time.sleep(0.45)

        shot_after = ctx.artifact_path(f"t3_07_{fname}_postzoom.png")
        adb.capture_screenshot(shot_after)
        artifacts.append(str(shot_after))

        zoom_mae = ctx.probe.frame_mae(shot_before, shot_after, roi_norm=(0.15, 0.25, 0.85, 0.75))
        if zoom_mae <= 3.0:
            errs.append(f"{fname}: zoom/pan produced insufficient visual change (MAE={zoom_mae:.2f})")

        cm_after = adb.get_window_color_mode(ctx.pkg)
        if cm_after != 2:
            errs.append(f"{fname}: F10 lost COLOR_MODE_HDR after zoom/pan (got {cm_after})")

        rows, raw_texts, _ = collect_metadata_rows(ctx)
        joined = " ".join(list(rows.values()) + raw_texts)
        errs.extend(
            f"{fname}: {e}"
            for e in check_r1_badges_menu_and_dock(
                ctx, badges, [], rows, raw_texts, expect_hdr=True, expect_format=expected_fmt
            )
        )
        if fname == "09-heic-hdr.heic" and "Perceptual Quantizer Encoding" not in joined:
            errs.append(f"{fname}: F10 missing 'Perceptual Quantizer Encoding' in MetadataSheet")
        if fname == "08-avif-hdr.avif":
            low = joined.lower()
            for token in ("high", "10bit", "444", "16bit"):
                if token not in low:
                    errs.append(f"{fname}: F10 missing AVIF HDR token {token!r} in MetadataSheet")

        per_file[fname] = {
            "color_mode_before": cm_before,
            "color_mode_after": cm_after,
            "zoom_mae": round(zoom_mae, 2),
            "badges": badges,
            "metadata_rows": rows,
        }

    logs = collect_combined_logs(ctx)
    alive_ok, crash_msg = check_no_crash(ctx, logs)
    if not alive_ok:
        errs.append(crash_msg)

    status = Status.PASS if not errs else Status.FAIL
    summary = "HDR HEIC/AVIF/JXL + zoom/pan + Dock metadata passed" if status == Status.PASS else "; ".join(errs)
    return make_result("T3-07", feats, title, status, t0, summary, details={"files": per_file, "errors": errs}, artifacts=artifacts)


@register_case(
    case_id="T3-08",
    tier=Tier.TIER3,
    features=[FeatureId.F1, FeatureId.F4, FeatureId.F8, FeatureId.F9],
    title="Animated JXL/WebP/AVIF/HEIC playback + one-shot end-state Dock Play triangle + Dock decode info",
)
def t3_08_animated_oneshot_endstate_r1_r3(ctx: RunContext) -> CaseResult:
    feats = [FeatureId.F1, FeatureId.F4, FeatureId.F8, FeatureId.F9]
    title = "Animated JXL/WebP/AVIF/HEIC playback + one-shot end-state Dock Play triangle + Dock decode info"
    specs = (
        ("02-jxl-animated.jxl", "JXL"),
        ("04-webp-animated.webp", "WEBP"),
        ("05-avif-animated.avif", "AVIF"),
        ("06-heic-animated.heic", "HEIC"),
    )
    if ctx.dry_run:
        return dry_run_verify_assets(ctx, "T3-08", Tier.TIER3, feats, title, sample_names=[n for n, _ in specs])

    t0 = time.monotonic()
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    paths = [ctx.fixtures.get_sample_path(n) for n, _ in specs]
    pushed = prepare_clean_app(ctx, push_files=paths, remote_subdir="T3_08")

    # Disable loop playback so one-shot completion reverts Dock icon to Play triangle
    navigate_to_settings(ctx)
    set_settings_switch(ctx, "实况照片循环播放", False)

    errs: list[str] = []
    per_file: dict[str, Any] = {}

    for fname, expected_fmt in specs:
        _, uri = pushed[fname]
        frames_dir = ctx.artifact_path(f"t3_08_{fname}_frames")
        adb.open_via_action_view(ctx.pkg, uri or fname, mime="image/*")
        frames = adb.record_video_frames(duration_s=5.0, out_dir=frames_dir, fps=15)
        motion = ctx.probe.detect_animation_motion(frames, roi_norm=(0.2, 0.25, 0.8, 0.75), min_moving_pairs=2)
        if not motion.get("passed"):
            errs.append(f"{fname}: F8/F9 animated playback had no visual motion ({motion})")

        # Wait up to 8.0s for one-shot completion -> Dock Play triangle ("播放动图")
        deadline = time.monotonic() + 8.0
        play_visible = False
        pause_still_visible = False
        while True:
            cur_xml = adb.dump_ui_xml()
            play_nodes = [
                n for d in sel.play_anim_descs for n in adb.find_nodes(cur_xml, content_desc=d, bounds_filter=NON_EMPTY_BOUNDS)
            ]
            pause_nodes = [
                n for d in sel.pause_anim_descs for n in adb.find_nodes(cur_xml, content_desc=d, bounds_filter=NON_EMPTY_BOUNDS)
            ]
            if play_nodes and not pause_nodes:
                play_visible = True
                break
            pause_still_visible = bool(pause_nodes)
            if time.monotonic() >= deadline:
                break
            time.sleep(0.5)

        if not play_visible:
            errs.append(
                f"{fname}: F8/F9 Dock did not revert to Play icon after completion (pause_visible={pause_still_visible})"
            )

        viewer_xml = adb.dump_ui_xml()
        badges = [b["text"] for b in ctx.probe.parse_top_badges(viewer_xml, y_max=sel.top_badge_y_max)]
        rows, raw_texts, _ = collect_metadata_rows(ctx)
        errs.extend(
            f"{fname}: {e}"
            for e in check_r1_badges_menu_and_dock(
                ctx,
                badges,
                [],
                rows,
                raw_texts,
                expect_hdr=False,
                allow_motion_badge=True,
                expect_format=expected_fmt,
            )
        )
        per_file[fname] = {
            "motion_passed": motion.get("passed"),
            "moving_pairs": motion.get("moving_pairs"),
            "reverted_to_play": play_visible,
            "badges": badges,
        }

    logs = collect_combined_logs(ctx)
    alive_ok, crash_msg = check_no_crash(ctx, logs)
    if not alive_ok:
        errs.append(crash_msg)

    status = Status.PASS if not errs else Status.FAIL
    summary = "Animated JXL/WebP/AVIF/HEIC playback + end-state revert + R1 passed" if status == Status.PASS else "; ".join(errs)
    return make_result("T3-08", feats, title, status, t0, summary, details={"files": per_file, "errors": errs})


@register_case(
    case_id="T3-09",
    tier=Tier.TIER3,
    features=[FeatureId.F2, FeatureId.F8, FeatureId.F9, FeatureId.F10],
    title="HDR Setting Off -> On toggle + 3-dot Redecode on HDR & animated AVIF/HEIC + colorMode transition",
)
def t3_09_hdr_toggle_redecode_anim(ctx: RunContext) -> CaseResult:
    feats = [FeatureId.F2, FeatureId.F8, FeatureId.F9, FeatureId.F10]
    title = "HDR Setting Off -> On toggle + 3-dot Redecode on HDR & animated AVIF/HEIC + colorMode transition"
    hdr_files = ("08-avif-hdr.avif", "09-heic-hdr.heic")
    anim_files = ("05-avif-animated.avif", "06-heic-animated.heic")
    if ctx.dry_run:
        return dry_run_verify_assets(ctx, "T3-09", Tier.TIER3, feats, title, sample_names=hdr_files + anim_files)

    t0 = time.monotonic()
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    paths = [ctx.fixtures.get_sample_path(n) for n in (hdr_files + anim_files)]
    pushed = prepare_clean_app(ctx, push_files=paths, remote_subdir="T3_09")

    errs: list[str] = []
    details: dict[str, Any] = {"hdr": {}, "anim": {}}

    # Phase 1: HDR Display OFF -> verify colorMode != 2, clean 3-dot menu, Redecode works
    navigate_to_settings(ctx)
    set_settings_switch(ctx, "HDR 显示", False)
    for fname in hdr_files:
        _, uri = pushed[fname]
        viewer_xml, _ = open_image_in_viewer(ctx, uri or fname, settle_s=1.2)
        cm_off = adb.get_window_color_mode(ctx.pkg)
        if cm_off == 2:
            errs.append(f"{fname}: F10 expected colorMode != 2 when HDR display disabled, got 2")
        ui = inspect_top_badges_and_menu(ctx, viewer_xml)
        for item in ui["menu_items"]:
            if any(item.startswith(pfx) for pfx in sel.speed_menu_prefixes):
                errs.append(f"{fname}: F2 forbidden speed menu item {item!r}")
        # Trigger 3-dot Redecode
        more_btn = adb.find_nodes(adb.dump_ui_xml(), content_desc=sel.more_btn_desc, bounds_filter=NON_EMPTY_BOUNDS)
        if more_btn:
            adb.tap_node(more_btn[0])
            time.sleep(0.35)
            redecode_nodes = adb.find_nodes(adb.dump_ui_xml(), text=sel.redecode_menu_text, bounds_filter=NON_EMPTY_BOUNDS)
            if not redecode_nodes:
                errs.append(f"{fname}: 3-dot '{sel.redecode_menu_text}' missing")
                adb.press_back()
            else:
                adb.tap_node(redecode_nodes[0])
                time.sleep(1.0)
        details["hdr"][f"{fname}_off_cm"] = cm_off

    # Phase 2: HDR Display ON -> re-open & Redecode -> colorMode == 2
    navigate_to_settings(ctx)
    set_settings_switch(ctx, "HDR 显示", True)
    for fname in hdr_files:
        _, uri = pushed[fname]
        open_image_in_viewer(ctx, uri or fname, settle_s=1.2)
        more_btn = adb.find_nodes(adb.dump_ui_xml(), content_desc=sel.more_btn_desc, bounds_filter=NON_EMPTY_BOUNDS)
        if more_btn:
            adb.tap_node(more_btn[0])
            time.sleep(0.35)
            redecode_nodes = adb.find_nodes(adb.dump_ui_xml(), text=sel.redecode_menu_text, bounds_filter=NON_EMPTY_BOUNDS)
            if redecode_nodes:
                adb.tap_node(redecode_nodes[0])
                time.sleep(1.2)
        cm_on = adb.get_window_color_mode(ctx.pkg)
        if cm_on != 2:
            errs.append(f"{fname}: F10 expected colorMode == 2 after enabling HDR + Redecode, got {cm_on}")
        details["hdr"][f"{fname}_on_cm"] = cm_on

    # Phase 3: Animated AVIF/HEIC motion + 3-dot cleanup + Dock pause/play
    for fname in anim_files:
        _, uri = pushed[fname]
        adb.open_via_action_view(ctx.pkg, uri or fname, mime="image/*")
        frames = adb.record_video_frames(duration_s=4.0, out_dir=ctx.artifact_path(f"t3_09_{fname}"), fps=15)
        motion = ctx.probe.detect_animation_motion(frames, roi_norm=(0.2, 0.25, 0.8, 0.75), min_moving_pairs=2)
        if not motion.get("passed"):
            errs.append(f"{fname}: F9 animated playback failed ({motion})")
        ui = inspect_top_badges_and_menu(ctx, adb.dump_ui_xml())
        for item in ui["menu_items"]:
            if any(item.startswith(pfx) for pfx in sel.speed_menu_prefixes):
                errs.append(f"{fname}: F2 forbidden speed menu item {item!r}")
        pause_node = _find_any_desc_node(ctx, sel.pause_anim_descs)
        if pause_node is not None:
            adb.tap_node(pause_node)
            time.sleep(0.4)
            play_node = _find_any_desc_node(ctx, sel.play_anim_descs)
            if play_node is None:
                errs.append(f"{fname}: F8 tapping pause did not toggle to play")
        details["anim"][fname] = {"motion_passed": motion.get("passed"), "menu_items": ui["menu_items"]}

    logs = collect_combined_logs(ctx)
    alive_ok, crash_msg = check_no_crash(ctx, logs)
    if not alive_ok:
        errs.append(crash_msg)

    status = Status.PASS if not errs else Status.FAIL
    summary = "HDR toggle + Redecode + animated AVIF/HEIC + F2 passed" if status == Status.PASS else "; ".join(errs)
    return make_result("T3-09", feats, title, status, t0, summary, details={**details, "errors": errs})


@register_case(
    case_id="T3-10",
    tier=Tier.TIER3,
    features=[FeatureId.F4, FeatureId.F8, FeatureId.F9, FeatureId.F10],
    title="Loop playback ON vs OFF (实况照片循环播放) across JXL/WebP/AVIF/HEIC + HDR metadata check",
)
def t3_10_loop_vs_oneshot_hdr(ctx: RunContext) -> CaseResult:
    feats = [FeatureId.F4, FeatureId.F8, FeatureId.F9, FeatureId.F10]
    title = "Loop playback ON vs OFF (实况照片循环播放) across JXL/WebP/AVIF/HEIC + HDR metadata check"
    loop_on_files = ("02-jxl-animated.jxl", "05-avif-animated.avif")
    loop_off_files = ("04-webp-animated.webp", "06-heic-animated.heic")
    hdr_jxl = "10-jxl-hdr.jxl"
    all_files = loop_on_files + loop_off_files + (hdr_jxl,)
    if ctx.dry_run:
        return dry_run_verify_assets(ctx, "T3-10", Tier.TIER3, feats, title, sample_names=all_files)

    t0 = time.monotonic()
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    paths = [ctx.fixtures.get_sample_path(n) for n in all_files]
    pushed = prepare_clean_app(ctx, push_files=paths, remote_subdir="T3_10")

    errs: list[str] = []
    details: dict[str, Any] = {}

    # Loop ON
    navigate_to_settings(ctx)
    set_settings_switch(ctx, "实况照片循环播放", True)
    for fname in loop_on_files:
        _, uri = pushed[fname]
        open_image_in_viewer(ctx, uri or fname, settle_s=6.0)
        frames = adb.record_video_frames(duration_s=3.5, out_dir=ctx.artifact_path(f"t3_10_on_{fname}"), fps=12)
        motion = ctx.probe.detect_animation_motion(frames, roi_norm=(0.2, 0.25, 0.8, 0.75), min_moving_pairs=2)
        if not motion.get("passed"):
            errs.append(f"{fname}: F8/F9 loop ON stopped animating after 6s ({motion})")
        pause_node = _find_any_desc_node(ctx, sel.pause_anim_descs)
        if pause_node is None:
            errs.append(f"{fname}: F8/F9 expected pause button ('暂停动图') while looping")
        details[f"loop_on_{fname}"] = motion.get("moving_pairs", 0)

    # Loop OFF
    navigate_to_settings(ctx)
    set_settings_switch(ctx, "实况照片循环播放", False)
    for fname in loop_off_files:
        _, uri = pushed[fname]
        open_image_in_viewer(ctx, uri or fname, settle_s=1.0)
        deadline = time.monotonic() + 8.0
        reverted = False
        while True:
            if _find_any_desc_node(ctx, sel.play_anim_descs) is not None and _find_any_desc_node(ctx, sel.pause_anim_descs) is None:
                reverted = True
                break
            if time.monotonic() >= deadline:
                break
            time.sleep(0.5)
        if not reverted:
            errs.append(f"{fname}: F8/F9 loop OFF did not revert to '播放动图'")
        details[f"loop_off_{fname}"] = reverted

    # 10-jxl-hdr.jxl HDR + Dock metadata
    _, hdr_uri = pushed[hdr_jxl]
    hdr_xml, state = open_image_in_viewer(ctx, hdr_uri or hdr_jxl, settle_s=1.5)
    if state != "decoded":
        errs.append(f"{hdr_jxl}: failed to decode (state={state})")
    else:
        cm = adb.get_window_color_mode(ctx.pkg)
        if cm != 2:
            errs.append(f"{hdr_jxl}: F10 expected colorMode == 2, got {cm}")
        badges = [b["text"] for b in ctx.probe.parse_top_badges(hdr_xml, y_max=sel.top_badge_y_max)]
        rows, raw_texts, _ = collect_metadata_rows(ctx)
        errs.extend(
            f"{hdr_jxl}: {e}"
            for e in check_r1_badges_menu_and_dock(
                ctx, badges, [], rows, raw_texts, expect_hdr=True, expect_format="JXL"
            )
        )
        details["jxl_hdr"] = {"color_mode": cm, "rows": rows}

    logs = collect_combined_logs(ctx)
    alive_ok, crash_msg = check_no_crash(ctx, logs)
    if not alive_ok:
        errs.append(crash_msg)

    status = Status.PASS if not errs else Status.FAIL
    summary = "Loop ON/OFF + JXL HDR + Dock metadata passed" if status == Status.PASS else "; ".join(errs)
    return make_result("T3-10", feats, title, status, t0, summary, details={**details, "errors": errs})


@register_case(
    case_id="T3-11",
    tier=Tier.TIER3,
    features=[FeatureId.F6, FeatureId.F12, FeatureId.F13],
    title="Motion Photo (14-jpg实况.jpg) playback + unified debug log + Timeline delete transition animation",
)
def t3_11_motion_log_timeline_delete(ctx: RunContext) -> CaseResult:
    feats = [FeatureId.F6, FeatureId.F12, FeatureId.F13]
    title = "Motion Photo (14-jpg实况.jpg) playback + unified debug log + Timeline delete transition animation"
    assets = ("14-jpg实况.jpg", "del_01_red.jpg", "del_02_green.jpg", "del_03_blue.jpg", "del_04_yellow.jpg")
    if ctx.dry_run:
        return dry_run_verify_assets(ctx, "T3-11", Tier.TIER3, feats, title, sample_names=assets)

    t0 = time.monotonic()
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    paths = [ctx.fixtures.get_sample_path(n) for n in assets]
    pushed = prepare_clean_app(ctx, push_files=paths, remote_subdir="T3_11")

    errs: list[str] = []
    navigate_to_settings(ctx)
    set_settings_switch(ctx, sel.settings_log_switch, True)

    _, mp_uri = pushed["14-jpg实况.jpg"]
    open_image_in_viewer(ctx, mp_uri or "14-jpg实况.jpg", settle_s=1.5)
    play_btn = _find_any_desc_node(ctx, sel.play_motion_descs)
    motion_res: dict[str, Any] = {}
    if play_btn is None:
        errs.append("F6 Motion Photo play button missing")
    else:
        frames = adb.record_video_frames(
            duration_s=4.5,
            out_dir=ctx.artifact_path("t3_11_motion"),
            fps=15,
            trigger_fn=lambda: adb.tap_node(play_btn),
        )
        motion_res = ctx.probe.detect_animation_motion(frames, roi_norm=(0.2, 0.25, 0.8, 0.75), min_moving_pairs=2)
        if not motion_res.get("passed"):
            errs.append(f"F6 Motion Photo playback failed: {motion_res}")

    mp_logs = collect_combined_logs(ctx)
    if "实况照片：检测到内嵌视频" not in mp_logs:
        errs.append("F6/F12 missing Motion Photo log")

    del_res = _run_delete_transition(ctx, "t3_11_del")
    if not del_res["passed"]:
        errs.extend(f"F13: {r}" for r in del_res["reasons"])

    del_logs = collect_combined_logs(ctx)
    if "[Delete]" not in del_logs and "[Anim]" not in del_logs:
        errs.append("F12 missing [Delete] / [Anim] diagnostic logs after Timeline deletion")
    alive_ok, crash_msg = check_no_crash(ctx, del_logs)
    if not alive_ok:
        errs.append(crash_msg)

    status = Status.PASS if not errs else Status.FAIL
    summary = "Motion Photo + unified log + Timeline delete animation passed" if status == Status.PASS else "; ".join(errs)
    return make_result(
        "T3-11",
        feats,
        title,
        status,
        t0,
        summary,
        details={"motion": motion_res, "delete_transition": del_res, "errors": errs},
        artifacts=del_res.get("artifacts", []),
    )


def _run_delete_transition(ctx: RunContext, out_subdir: str) -> dict[str, Any]:
    from ._helpers import verify_timeline_delete_transition

    return verify_timeline_delete_transition(ctx, out_subdir)


@register_case(
    case_id="T3-12",
    tier=Tier.TIER3,
    features=[FeatureId.F1, FeatureId.F2, FeatureId.F6, FeatureId.F8],
    title="Motion Photo vs Animated WebP badge parity (动图) + 3-dot menu cleanup + Play/Pause cycle",
)
def t3_12_motion_vs_webp_parity(ctx: RunContext) -> CaseResult:
    feats = [FeatureId.F1, FeatureId.F2, FeatureId.F6, FeatureId.F8]
    title = "Motion Photo vs Animated WebP badge parity (动图) + 3-dot menu cleanup + Play/Pause cycle"
    assets = ("14-jpg实况.jpg", "04-webp-animated.webp")
    if ctx.dry_run:
        return dry_run_verify_assets(ctx, "T3-12", Tier.TIER3, feats, title, sample_names=assets)

    t0 = time.monotonic()
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    paths = [ctx.fixtures.get_sample_path(n) for n in assets]
    pushed = prepare_clean_app(ctx, push_files=paths, remote_subdir="T3_12")

    errs: list[str] = []

    # 1. Motion Photo
    _, mp_uri = pushed["14-jpg实况.jpg"]
    mp_xml, _ = open_image_in_viewer(ctx, mp_uri or "14-jpg实况.jpg", settle_s=1.5)
    mp_ui = inspect_top_badges_and_menu(ctx, mp_xml)
    for b in mp_ui["badges"]:
        b_low = b.lower()
        if any(forb.lower() in b_low for forb in sel.forbidden_r1_top_badges):
            errs.append(f"14-jpg实况.jpg F1 forbidden badge {b!r}")
        elif b != sel.anim_badge_text:
            errs.append(f"14-jpg实况.jpg F1 unlisted top-left badge {b!r}")
    for m in mp_ui["menu_items"]:
        if any(m.startswith(pfx) for pfx in sel.speed_menu_prefixes):
            errs.append(f"14-jpg实况.jpg F2 speed menu item {m!r}")
    play_mp = _find_any_desc_node(ctx, sel.play_motion_descs)
    if play_mp is None:
        errs.append("F6 Motion Photo play button missing")
    else:
        mp_frames = adb.record_video_frames(
            duration_s=4.0,
            out_dir=ctx.artifact_path("t3_12_mp"),
            fps=15,
            trigger_fn=lambda: adb.tap_node(play_mp),
        )
        mp_motion = ctx.probe.detect_animation_motion(mp_frames, roi_norm=(0.2, 0.25, 0.8, 0.75), min_moving_pairs=2)
        if not mp_motion.get("passed"):
            errs.append(f"F6 Motion Photo failed motion check: {mp_motion}")

    # 2. Animated WebP pause/resume cycle
    _, wp_uri = pushed["04-webp-animated.webp"]
    wp_xml, _ = open_image_in_viewer(ctx, wp_uri or "04-webp-animated.webp", settle_s=1.2)
    wp_ui = inspect_top_badges_and_menu(ctx, wp_xml)
    for b in wp_ui["badges"]:
        b_low = b.lower()
        if any(forb.lower() in b_low for forb in sel.forbidden_r1_top_badges):
            errs.append(f"04-webp-animated.webp F1 forbidden badge {b!r}")
        elif b != sel.anim_badge_text:
            errs.append(f"04-webp-animated.webp F1 unlisted top-left badge {b!r}")
    for m in wp_ui["menu_items"]:
        if any(m.startswith(pfx) for pfx in sel.speed_menu_prefixes):
            errs.append(f"04-webp-animated.webp F2 speed menu item {m!r}")

    pause_btn = _find_any_desc_node(ctx, sel.pause_anim_descs)
    if pause_btn is None:
        errs.append("04-webp-animated.webp F8 missing pause button ('暂停动图')")
    else:
        adb.tap_node(pause_btn)
        time.sleep(0.4)
        play_btn = _find_any_desc_node(ctx, sel.play_anim_descs)
        if play_btn is None:
            errs.append("04-webp-animated.webp F8 did not show '播放动图' after pause")
        else:
            wp_frames = adb.record_video_frames(
                duration_s=3.5,
                out_dir=ctx.artifact_path("t3_12_webp"),
                fps=15,
                trigger_fn=lambda: adb.tap_node(play_btn),
            )
            wp_motion = ctx.probe.detect_animation_motion(wp_frames, roi_norm=(0.2, 0.25, 0.8, 0.75), min_moving_pairs=2)
            if not wp_motion.get("passed"):
                errs.append(f"04-webp-animated.webp F8 resume play produced no motion: {wp_motion}")

    logs = collect_combined_logs(ctx)
    alive_ok, crash_msg = check_no_crash(ctx, logs)
    if not alive_ok:
        errs.append(crash_msg)

    status = Status.PASS if not errs else Status.FAIL
    summary = "Motion Photo + Animated WebP parity & pause/resume passed" if status == Status.PASS else "; ".join(errs)
    return make_result(
        "T3-12",
        feats,
        title,
        status,
        t0,
        summary,
        details={"mp_badges": mp_ui["badges"], "webp_badges": wp_ui["badges"], "errors": errs},
    )
