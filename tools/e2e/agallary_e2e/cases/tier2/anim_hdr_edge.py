"""Tier 2 boundary, corner-case, and negative cases for F8–F10 (Animation loop/pause/pager, AVIF/HEIC anim, HDR toggles & metadata)."""

from __future__ import annotations

import time
from typing import Any

from agallary_e2e.models import CaseResult, FeatureId, RunContext, Tier
from agallary_e2e.registry import register_case

from ._helpers import (
    NON_EMPTY_BOUNDS,
    assert_no_forbidden_r1_badges,
    assert_process_alive,
    check_no_fatal_logs,
    check_true,
    dismiss_onboarding_if_present,
    dry_run_check,
    fail_if,
    find_any_desc,
    navigate_to_settings,
    open_more_info_sheet,
    prepare_and_open_sample,
    prepare_clean_media,
    read_combined_logs,
    require_adb,
    run_guarded,
    save_ui_and_shot,
    set_settings_switch,
    wait_for_node,
)


def _poll_for_dock_desc(ctx: RunContext, descs: tuple[str, ...], timeout_s: float = 12.0) -> bool:
    adb = require_adb(ctx)
    deadline = time.monotonic() + timeout_s
    while time.monotonic() < deadline:
        xml = adb.dump_ui_xml()
        if find_any_desc(adb, xml, descs) is not None:
            return True
        time.sleep(0.5)
    return False


# ---------------------------------------------------------------------------
# F8: JXL / WebP animation end -> Dock Play button & pause/resume/pager (5 cases)
# ---------------------------------------------------------------------------


@register_case(
    "T2-F08-01",
    Tier.TIER2,
    [FeatureId.F8],
    "JXL animation loop=OFF stops after 1 loop, reverts Dock to 播放动图 & stays static",
)
def case_t2_f08_01(ctx: RunContext) -> CaseResult:
    title = "JXL animation loop=OFF stops after 1 loop, reverts Dock to 播放动图 & stays static"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F08-01",
            [FeatureId.F8],
            title,
            required_samples=("02-jxl-animated.jxl",),
            required_selectors=("play_anim_descs", "pause_anim_descs"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        navigate_to_settings(ctx)
        set_settings_switch(ctx, "实况照片循环播放", False)
        try:
            _, state, _ = prepare_and_open_sample(ctx, "02-jxl-animated.jxl", settle_s=0.4)
            check_true(state == "decoded", f"Failed to open 02-jxl-animated.jxl: {state}")
            reverted = _poll_for_dock_desc(ctx, sel.play_anim_descs, timeout_s=14.0)
            check_true(reverted, "JXL loop=OFF did not revert Dock button to '播放动图'")
            frames = adb.record_video_frames(1.5, ctx.artifact_path("T2-F08-01_post"), fps=8)
            motion = ctx.probe.detect_animation_motion(frames, pair_mae_threshold=2.0, min_moving_pairs=2)
            fail_if(motion["passed"], f"JXL continued moving after one-shot completion: {motion}")
            assert_process_alive(ctx)
            return ("JXL loop=OFF stopped & reverted Dock to 播放动图", motion)
        finally:
            navigate_to_settings(ctx)
            set_settings_switch(ctx, "实况照片循环播放", True)

    return run_guarded(ctx, "T2-F08-01", [FeatureId.F8], title, _run)


@register_case(
    "T2-F08-02",
    Tier.TIER2,
    [FeatureId.F8],
    "WebP animation loop=OFF stops after 1 loop, reverts Dock to 播放动图 & stays static",
)
def case_t2_f08_02(ctx: RunContext) -> CaseResult:
    title = "WebP animation loop=OFF stops after 1 loop, reverts Dock to 播放动图 & stays static"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F08-02",
            [FeatureId.F8],
            title,
            required_samples=("04-webp-animated.webp",),
            required_selectors=("play_anim_descs", "pause_anim_descs"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        navigate_to_settings(ctx)
        set_settings_switch(ctx, "实况照片循环播放", False)
        try:
            _, state, _ = prepare_and_open_sample(ctx, "04-webp-animated.webp", settle_s=0.4)
            check_true(state == "decoded", f"Failed to open 04-webp-animated.webp: {state}")
            reverted = _poll_for_dock_desc(ctx, sel.play_anim_descs, timeout_s=14.0)
            check_true(reverted, "WebP loop=OFF did not revert Dock button to '播放动图'")
            frames = adb.record_video_frames(1.5, ctx.artifact_path("T2-F08-02_post"), fps=8)
            motion = ctx.probe.detect_animation_motion(frames, pair_mae_threshold=2.0, min_moving_pairs=2)
            fail_if(motion["passed"], f"WebP continued moving after one-shot completion: {motion}")
            assert_process_alive(ctx)
            return ("WebP loop=OFF stopped & reverted Dock to 播放动图", motion)
        finally:
            navigate_to_settings(ctx)
            set_settings_switch(ctx, "实况照片循环播放", True)

    return run_guarded(ctx, "T2-F08-02", [FeatureId.F8], title, _run)


@register_case(
    "T2-F08-03",
    Tier.TIER2,
    [FeatureId.F8],
    "JXL & WebP loop=ON keep playing past 1st loop with Dock staying 暂停动图",
)
def case_t2_f08_03(ctx: RunContext) -> CaseResult:
    title = "JXL & WebP loop=ON keep playing past 1st loop with Dock staying 暂停动图"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F08-03",
            [FeatureId.F8],
            title,
            required_samples=("02-jxl-animated.jxl", "04-webp-animated.webp"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        navigate_to_settings(ctx)
        set_settings_switch(ctx, "实况照片循环播放", True)
        results: dict[str, Any] = {}
        for name in ("02-jxl-animated.jxl", "04-webp-animated.webp"):
            _, state, _ = prepare_and_open_sample(ctx, name, settle_s=0.5)
            check_true(state == "decoded", f"Failed to open {name}: {state}")
            time.sleep(5.5)
            xml = adb.dump_ui_xml()
            check_true(
                find_any_desc(adb, xml, sel.pause_anim_descs) is not None,
                f"{name} loop=ON: expected Dock '暂停动图' after 5.5s",
            )
            frames = adb.record_video_frames(2.0, ctx.artifact_path(f"T2-F08-03_{name}"), fps=10)
            motion = ctx.probe.detect_animation_motion(frames, pair_mae_threshold=1.5, min_moving_pairs=2)
            check_true(motion["passed"], f"{name} loop=ON stopped moving after 1st loop: {motion}")
            results[name] = motion
        assert_process_alive(ctx)
        return ("JXL & WebP loop=ON continued playing past 1st loop", results)

    return run_guarded(ctx, "T2-F08-03", [FeatureId.F8], title, _run)


@register_case(
    "T2-F08-04",
    Tier.TIER2,
    [FeatureId.F8],
    "Tapping 暂停动图 freezes JXL/WebP & 播放动图 resumes playback",
)
def case_t2_f08_04(ctx: RunContext) -> CaseResult:
    title = "Tapping 暂停动图 freezes JXL/WebP & 播放动图 resumes playback"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F08-04",
            [FeatureId.F8],
            title,
            required_samples=("02-jxl-animated.jxl", "04-webp-animated.webp"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        navigate_to_settings(ctx)
        set_settings_switch(ctx, "实况照片循环播放", True)
        summary_data: dict[str, Any] = {}
        for name in ("02-jxl-animated.jxl", "04-webp-animated.webp"):
            xml, state, _ = prepare_and_open_sample(ctx, name, settle_s=0.5)
            check_true(state == "decoded", f"Failed to open {name}: {state}")
            pause_btn = find_any_desc(adb, xml, sel.pause_anim_descs)
            check_true(pause_btn is not None, f"{name}: missing '暂停动图'")
            assert pause_btn is not None
            adb.tap_node(pause_btn)
            time.sleep(0.4)
            paused_xml = adb.dump_ui_xml()
            play_btn = find_any_desc(adb, paused_xml, sel.play_anim_descs)
            check_true(play_btn is not None, f"{name}: button did not switch to '播放动图' on pause")
            assert play_btn is not None

            paused_frames = adb.record_video_frames(1.5, ctx.artifact_path(f"T2-F08-04_{name}_paused"), fps=8)
            paused_motion = ctx.probe.detect_animation_motion(paused_frames, pair_mae_threshold=1.5, min_moving_pairs=2)
            fail_if(paused_motion["passed"], f"{name} kept moving while paused: {paused_motion}")

            adb.tap_node(play_btn)
            time.sleep(0.3)
            resumed_xml = adb.dump_ui_xml()
            check_true(
                find_any_desc(adb, resumed_xml, sel.pause_anim_descs) is not None,
                f"{name}: button did not switch back to '暂停动图' on resume",
            )
            resumed_frames = adb.record_video_frames(1.5, ctx.artifact_path(f"T2-F08-04_{name}_resumed"), fps=10)
            resumed_motion = ctx.probe.detect_animation_motion(resumed_frames, pair_mae_threshold=1.5, min_moving_pairs=2)
            check_true(resumed_motion["passed"], f"{name} failed to resume motion: {resumed_motion}")
            summary_data[name] = {"paused_max_mae": paused_motion["max_pair_mae"], "resumed_pairs": resumed_motion["moving_pairs"]}
        assert_process_alive(ctx)
        return (f"Pause/resume verified for JXL & WebP: {summary_data}", summary_data)

    return run_guarded(ctx, "T2-F08-04", [FeatureId.F8], title, _run)


@register_case(
    "T2-F08-05",
    Tier.TIER2,
    [FeatureId.F8],
    "Switching away from playing JXL/WebP in Pager pauses & cleanly re-activates on return",
)
def case_t2_f08_05(ctx: RunContext) -> CaseResult:
    title = "Switching away from playing JXL/WebP in Pager pauses & cleanly re-activates on return"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F08-05",
            [FeatureId.F8],
            title,
            required_samples=("02-jxl-animated.jxl", "04-webp-animated.webp"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        jxl = ctx.fixtures.get_sample_path("02-jxl-animated.jxl")
        webp = ctx.fixtures.get_sample_path("04-webp-animated.webp")
        prepare_clean_media(ctx, [jxl, webp])

        navigate_to_settings(ctx)
        set_settings_switch(ctx, "实况照片循环播放", True)

        adb.launch_app(ctx.pkg, wait=True)
        dismiss_onboarding_if_present(ctx)
        _, row_node = wait_for_node(ctx, desc_regex=r"^" + sel.timeline_row_desc_prefix, timeout_s=10.0)
        rx1, ry1, rx2, ry2 = row_node.bounds
        adb.tap_xy(rx1 + (rx2 - rx1) // 8, (ry1 + ry2) // 2)
        time.sleep(1.2)

        xml1 = adb.dump_ui_xml()
        w, h = ctx.probe._screen_dims(xml1)
        check_true(find_any_desc(adb, xml1, sel.pause_anim_descs) is not None, "First animated item not playing in Pager")

        # Swipe to adjacent animated item
        adb.swipe(int(w * 0.85), h // 2, int(w * 0.15), h // 2, duration_ms=250)
        time.sleep(1.0)
        xml2 = adb.dump_ui_xml()
        check_true(find_any_desc(adb, xml2, sel.pause_anim_descs) is not None, "Second animated item not playing in Pager")

        # Swipe back to first item
        adb.swipe(int(w * 0.15), h // 2, int(w * 0.85), h // 2, duration_ms=250)
        time.sleep(1.0)
        xml3 = adb.dump_ui_xml()
        save_ui_and_shot(ctx, "T2-F08-05_return", artifacts, xml3)
        check_true(
            find_any_desc(adb, xml3, sel.pause_anim_descs) is not None,
            "Returning to first animated item did not cleanly restore playback",
        )
        check_no_fatal_logs(read_combined_logs(ctx))
        assert_process_alive(ctx)
        return ("Pager swipe between animated JXL & WebP paused offscreen & restarted cleanly", {})

    return run_guarded(ctx, "T2-F08-05", [FeatureId.F8], title, _run)


# ---------------------------------------------------------------------------
# F9: AVIF & HEIC multi-frame animation edge cases (5 cases)
# ---------------------------------------------------------------------------


@register_case(
    "T2-F09-01",
    Tier.TIER2,
    [FeatureId.F9],
    "AVIF animation respects motionPhotoLoop OFF (reverts to 播放动图) vs ON",
)
def case_t2_f09_01(ctx: RunContext) -> CaseResult:
    title = "AVIF animation respects motionPhotoLoop OFF (reverts to 播放动图) vs ON"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F09-01",
            [FeatureId.F9],
            title,
            required_samples=("05-avif-animated.avif",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        try:
            navigate_to_settings(ctx)
            set_settings_switch(ctx, "实况照片循环播放", False)
            _, state1, _ = prepare_and_open_sample(ctx, "05-avif-animated.avif", settle_s=0.4)
            check_true(state1 == "decoded", f"Failed to open 05-avif-animated.avif (OFF): {state1}")
            check_true(_poll_for_dock_desc(ctx, sel.play_anim_descs, timeout_s=15.0), "AVIF loop=OFF did not revert to '播放动图'")

            navigate_to_settings(ctx)
            set_settings_switch(ctx, "实况照片循环播放", True)
            _, state2, _ = prepare_and_open_sample(ctx, "05-avif-animated.avif", settle_s=0.4)
            check_true(state2 == "decoded", f"Failed to open 05-avif-animated.avif (ON): {state2}")
            time.sleep(5.0)
            xml_on = adb.dump_ui_xml()
            check_true(find_any_desc(adb, xml_on, sel.pause_anim_descs) is not None, "AVIF loop=ON did not stay playing")
            frames = adb.record_video_frames(2.0, ctx.artifact_path("T2-F09-01_on"), fps=10)
            motion = ctx.probe.detect_animation_motion(frames, pair_mae_threshold=1.5, min_moving_pairs=2)
            check_true(motion["passed"], f"AVIF loop=ON showed no motion past 1st loop: {motion}")
            assert_process_alive(ctx)
            return ("AVIF animation respected loop OFF vs ON", motion)
        finally:
            navigate_to_settings(ctx)
            set_settings_switch(ctx, "实况照片循环播放", True)

    return run_guarded(ctx, "T2-F09-01", [FeatureId.F9], title, _run)


@register_case(
    "T2-F09-02",
    Tier.TIER2,
    [FeatureId.F9],
    "HEIC animation respects motionPhotoLoop OFF (reverts to 播放动图) vs ON",
)
def case_t2_f09_02(ctx: RunContext) -> CaseResult:
    title = "HEIC animation respects motionPhotoLoop OFF (reverts to 播放动图) vs ON"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F09-02",
            [FeatureId.F9],
            title,
            required_samples=("06-heic-animated.heic",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        try:
            navigate_to_settings(ctx)
            set_settings_switch(ctx, "实况照片循环播放", False)
            _, state1, _ = prepare_and_open_sample(ctx, "06-heic-animated.heic", settle_s=0.4)
            check_true(state1 == "decoded", f"Failed to open 06-heic-animated.heic (OFF): {state1}")
            logs = read_combined_logs(ctx)
            fail_if("不支持播放" in logs, "HEIC animation still refused playback in logs")
            check_true(_poll_for_dock_desc(ctx, sel.play_anim_descs, timeout_s=15.0), "HEIC loop=OFF did not revert to '播放动图'")

            navigate_to_settings(ctx)
            set_settings_switch(ctx, "实况照片循环播放", True)
            _, state2, _ = prepare_and_open_sample(ctx, "06-heic-animated.heic", settle_s=0.4)
            check_true(state2 == "decoded", f"Failed to open 06-heic-animated.heic (ON): {state2}")
            time.sleep(5.0)
            xml_on = adb.dump_ui_xml()
            check_true(find_any_desc(adb, xml_on, sel.pause_anim_descs) is not None, "HEIC loop=ON did not stay playing")
            frames = adb.record_video_frames(2.0, ctx.artifact_path("T2-F09-02_on"), fps=10)
            motion = ctx.probe.detect_animation_motion(frames, pair_mae_threshold=1.5, min_moving_pairs=2)
            check_true(motion["passed"], f"HEIC loop=ON showed no motion past 1st loop: {motion}")
            assert_process_alive(ctx)
            return ("HEIC animation respected loop OFF vs ON", motion)
        finally:
            navigate_to_settings(ctx)
            set_settings_switch(ctx, "实况照片循环播放", True)

    return run_guarded(ctx, "T2-F09-02", [FeatureId.F9], title, _run)


@register_case(
    "T2-F09-03",
    Tier.TIER2,
    [FeatureId.F9],
    "Still AVIF (08-avif-hdr.avif) & still HEIC (09-heic-hdr.heic) NOT misclassified as animated",
)
def case_t2_f09_03(ctx: RunContext) -> CaseResult:
    title = "Still AVIF (08-avif-hdr.avif) & still HEIC (09-heic-hdr.heic) NOT misclassified as animated"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F09-03",
            [FeatureId.F9],
            title,
            required_samples=("08-avif-hdr.avif", "09-heic-hdr.heic"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        for name in ("08-avif-hdr.avif", "09-heic-hdr.heic"):
            xml, state, _ = prepare_and_open_sample(ctx, name, settle_s=1.0)
            check_true(state == "decoded", f"Failed to decode still {name}: {state}")
            fail_if(
                find_any_desc(adb, xml, sel.play_anim_descs + sel.pause_anim_descs) is not None,
                f"Still {name} falsely exposed animation Dock controls",
            )
            badges = [b["text"] for b in ctx.probe.parse_top_badges(xml, y_max=sel.top_badge_y_max)]
            assert_no_forbidden_r1_badges(ctx, badges, expect_hdr=None)
            fail_if(sel.anim_badge_text in badges, f"Still {name} falsely showed '动图' badge: {badges}")
        assert_process_alive(ctx)
        return ("Still AVIF & HEIC not misclassified as animated", {})

    return run_guarded(ctx, "T2-F09-03", [FeatureId.F9], title, _run)


@register_case(
    "T2-F09-04",
    Tier.TIER2,
    [FeatureId.F9],
    "Animated AVIF & HEIC survive 90° rotation and chrome hide/show while playing",
)
def case_t2_f09_04(ctx: RunContext) -> CaseResult:
    title = "Animated AVIF & HEIC survive 90° rotation and chrome hide/show while playing"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F09-04",
            [FeatureId.F9],
            title,
            required_samples=("05-avif-animated.avif", "06-heic-animated.heic"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        motions: dict[str, Any] = {}
        for name in ("05-avif-animated.avif", "06-heic-animated.heic"):
            xml, state, _ = prepare_and_open_sample(ctx, name, settle_s=0.6)
            check_true(state == "decoded", f"Failed to open {name}: {state}")
            rot = adb.find_nodes(xml, content_desc=sel.rotate_desc, bounds_filter=NON_EMPTY_BOUNDS)
            check_true(bool(rot), f"Missing rotate button on {name}")
            adb.tap_node(rot[0])
            time.sleep(0.3)
            w, h = ctx.probe._screen_dims(xml)
            adb.tap_xy(w // 2, h // 2)  # hide chrome
            time.sleep(0.3)
            frames = adb.record_video_frames(1.8, ctx.artifact_path(f"T2-F09-04_{name}"), fps=10)
            motion = ctx.probe.detect_animation_motion(frames, pair_mae_threshold=1.5, min_moving_pairs=2)
            check_true(motion["passed"], f"{name} stopped moving after rotate+chrome-hide: {motion}")
            adb.tap_xy(w // 2, h // 2)  # restore chrome
            time.sleep(0.3)
            motions[name] = motion["moving_pairs"]
        assert_process_alive(ctx)
        return (f"Animated AVIF/HEIC continued playing through rotate+chrome-hide: {motions}", motions)

    return run_guarded(ctx, "T2-F09-04", [FeatureId.F9], title, _run)


@register_case(
    "T2-F09-05",
    Tier.TIER2,
    [FeatureId.F9],
    "Truncated 35% AVIF & HEIC fail gracefully or render first frame without thread crash",
)
def case_t2_f09_05(ctx: RunContext) -> CaseResult:
    title = "Truncated 35% AVIF & HEIC fail gracefully or render first frame without thread crash"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F09-05",
            [FeatureId.F9],
            title,
            required_samples=("corrupt_avif_trunc35.avif", "corrupt_heic_trunc35.heic"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        states: dict[str, str] = {}
        for name in ("corrupt_avif_trunc35.avif", "corrupt_heic_trunc35.heic"):
            xml, state, _ = prepare_and_open_sample(ctx, name, settle_s=1.2, timeout_s=8.0)
            save_ui_and_shot(ctx, f"T2-F09-05_{name}", artifacts, xml, capture_shot=False)
            check_true(state in ("decoded", "error"), f"{name}: unexpected state={state}")
            states[name] = state
            assert_process_alive(ctx)
        check_no_fatal_logs(read_combined_logs(ctx))
        return (f"Truncated AVIF/HEIC handled gracefully: {states}", states)

    return run_guarded(ctx, "T2-F09-05", [FeatureId.F9], title, _run)


# ---------------------------------------------------------------------------
# F10: HEIC / JXL / AVIF HDR toggles & metadata (5 cases)
# ---------------------------------------------------------------------------


@register_case(
    "T2-F10-01",
    Tier.TIER2,
    [FeatureId.F10],
    "AVIF HDR toggle OFF disables COLOR_MODE_HDR & F16 vs ON enables HDR + High/10bit/4:4:4/16bit",
)
def case_t2_f10_01(ctx: RunContext) -> CaseResult:
    title = "AVIF HDR toggle OFF disables COLOR_MODE_HDR & F16 vs ON enables HDR + High/10bit/4:4:4/16bit"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F10-01",
            [FeatureId.F10],
            title,
            required_samples=("08-avif-hdr.avif",),
            required_selectors=("metadata_profile_key", "metadata_bit_depth_key", "metadata_chroma_key", "metadata_output_format_key"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        try:
            navigate_to_settings(ctx)
            set_settings_switch(ctx, "HDR 显示", False)
            _, state_off, _ = prepare_and_open_sample(ctx, "08-avif-hdr.avif", settle_s=1.2)
            check_true(state_off == "decoded", f"Failed to decode AVIF HDR OFF: {state_off}")
            cm_off = adb.get_window_color_mode(ctx.pkg)
            fail_if(cm_off == 2, f"Expected colorMode != 2 when HDR 显示=OFF, got {cm_off}")
            rows_off, _, _ = open_more_info_sheet(ctx, "T2-F10-01_off", artifacts)
            out_off = rows_off.get(sel.metadata_output_format_key, "")
            check_true("8" in out_off or "8888" in out_off, f"Expected 8-bit output when HDR=OFF, got {out_off!r}")

            navigate_to_settings(ctx)
            set_settings_switch(ctx, "HDR 显示", True)
            _, state_on, _ = prepare_and_open_sample(ctx, "08-avif-hdr.avif", settle_s=1.2)
            check_true(state_on == "decoded", f"Failed to decode AVIF HDR ON: {state_on}")
            cm_on = adb.get_window_color_mode(ctx.pkg)
            check_true(cm_on == 2, f"Expected colorMode==2 (COLOR_MODE_HDR) when HDR=ON, got {cm_on}")
            rows_on, raw_on, _ = open_more_info_sheet(ctx, "T2-F10-01_on", artifacts)
            joined = " | ".join(list(rows_on.values()) + raw_on).lower()
            prof = rows_on.get(sel.metadata_profile_key, "")
            bdepth = rows_on.get(sel.metadata_bit_depth_key, "")
            chroma = rows_on.get(sel.metadata_chroma_key, "")
            out_on = rows_on.get(sel.metadata_output_format_key, "")
            check_true("high" in prof.lower() or "high" in joined, f"Missing AVIF 'high' profile: {rows_on}")
            check_true("10" in bdepth or "10bit" in joined or "10 bit" in joined, f"Missing AVIF 10bit: {rows_on}")
            check_true("4:4:4" in chroma or "444" in chroma or "4:4:4" in joined, f"Missing AVIF 4:4:4 chroma: {rows_on}")
            check_true("16" in out_on, f"Expected 16bit F16 output when HDR=ON, got {out_on!r}")
            assert_process_alive(ctx)
            return ("AVIF HDR OFF vs ON verified (colorMode + High/10bit/4:4:4/16bit)", {"off": rows_off, "on": rows_on})
        finally:
            navigate_to_settings(ctx)
            set_settings_switch(ctx, "HDR 显示", True)

    return run_guarded(ctx, "T2-F10-01", [FeatureId.F10], title, _run)


@register_case(
    "T2-F10-02",
    Tier.TIER2,
    [FeatureId.F10],
    "HEIC HDR toggle OFF vs ON (Perceptual Quantizer Encoding wide gamut + 16bit)",
)
def case_t2_f10_02(ctx: RunContext) -> CaseResult:
    title = "HEIC HDR toggle OFF vs ON (Perceptual Quantizer Encoding wide gamut + 16bit)"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F10-02",
            [FeatureId.F10],
            title,
            required_samples=("09-heic-hdr.heic",),
            required_selectors=("metadata_color_space_key", "metadata_output_format_key"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        try:
            navigate_to_settings(ctx)
            set_settings_switch(ctx, "HDR 显示", False)
            _, state_off, _ = prepare_and_open_sample(ctx, "09-heic-hdr.heic", settle_s=1.2)
            check_true(state_off == "decoded", f"HEIC HDR OFF decode failed: {state_off}")
            cm_off = adb.get_window_color_mode(ctx.pkg)
            fail_if(cm_off == 2, f"Expected colorMode != 2 when HDR=OFF, got {cm_off}")

            navigate_to_settings(ctx)
            set_settings_switch(ctx, "HDR 显示", True)
            _, state_on, _ = prepare_and_open_sample(ctx, "09-heic-hdr.heic", settle_s=1.2)
            check_true(state_on == "decoded", f"HEIC HDR ON decode failed: {state_on}")
            cm_on = adb.get_window_color_mode(ctx.pkg)
            check_true(cm_on == 2, f"Expected colorMode==2 on HEIC HDR=ON, got {cm_on}")
            rows_on, raw_on, _ = open_more_info_sheet(ctx, "T2-F10-02_on", artifacts)
            cs = rows_on.get(sel.metadata_color_space_key, "")
            out_on = rows_on.get(sel.metadata_output_format_key, "")
            cs_search = cs if cs else " ".join(raw_on)
            check_true(
                "perceptual quantizer encoding" in cs_search.lower(),
                f"HEIC HDR missing 'Perceptual Quantizer Encoding': {cs_search!r}",
            )
            check_true("广色域" in cs_search, f"HEIC HDR missing '广色域': {cs_search!r}")
            check_true("16" in out_on, f"HEIC HDR expected 16bit output format, got {out_on!r}")
            assert_process_alive(ctx)
            return ("HEIC HDR OFF vs ON verified with PQ wide gamut & 16bit", {"cs": cs, "output": out_on})
        finally:
            navigate_to_settings(ctx)
            set_settings_switch(ctx, "HDR 显示", True)

    return run_guarded(ctx, "T2-F10-02", [FeatureId.F10], title, _run)


@register_case(
    "T2-F10-03",
    Tier.TIER2,
    [FeatureId.F10],
    "JXL HDR toggle OFF vs ON switches RGBA_8888 vs RGBA_F16 & COLOR_MODE_HDR",
)
def case_t2_f10_03(ctx: RunContext) -> CaseResult:
    title = "JXL HDR toggle OFF vs ON switches RGBA_8888 vs RGBA_F16 & COLOR_MODE_HDR"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F10-03",
            [FeatureId.F10],
            title,
            required_samples=("10-jxl-hdr.jxl",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        try:
            navigate_to_settings(ctx)
            set_settings_switch(ctx, "HDR 显示", False)
            _, state_off, _ = prepare_and_open_sample(ctx, "10-jxl-hdr.jxl", settle_s=1.2)
            check_true(state_off == "decoded", f"JXL HDR OFF decode failed: {state_off}")
            cm_off = adb.get_window_color_mode(ctx.pkg)
            fail_if(cm_off == 2, f"Expected colorMode != 2 when HDR=OFF, got {cm_off}")
            rows_off, _, _ = open_more_info_sheet(ctx, "T2-F10-03_off", artifacts)
            out_off = rows_off.get(sel.metadata_output_format_key, "")
            check_true("8" in out_off or "8888" in out_off, f"Expected 8-bit output when HDR=OFF, got {out_off!r}")

            navigate_to_settings(ctx)
            set_settings_switch(ctx, "HDR 显示", True)
            _, state_on, _ = prepare_and_open_sample(ctx, "10-jxl-hdr.jxl", settle_s=1.2)
            check_true(state_on == "decoded", f"JXL HDR ON decode failed: {state_on}")
            cm_on = adb.get_window_color_mode(ctx.pkg)
            check_true(cm_on == 2, f"Expected colorMode==2 on JXL HDR=ON, got {cm_on}")
            rows_on, _, _ = open_more_info_sheet(ctx, "T2-F10-03_on", artifacts)
            out_on = rows_on.get(sel.metadata_output_format_key, "")
            check_true("16" in out_on, f"Expected 16bit F16 output on JXL HDR=ON, got {out_on!r}")
            assert_process_alive(ctx)
            return ("JXL HDR OFF (8bit) vs ON (16bit F16 + COLOR_MODE_HDR) verified", {"off": out_off, "on": out_on})
        finally:
            navigate_to_settings(ctx)
            set_settings_switch(ctx, "HDR 显示", True)

    return run_guarded(ctx, "T2-F10-03", [FeatureId.F10], title, _run)


@register_case(
    "T2-F10-04",
    Tier.TIER2,
    [FeatureId.F10],
    "SDR images (01-jxl-still.jxl, 03-webp-still.webp) with hdrEnabled=ON stay non-HDR",
)
def case_t2_f10_04(ctx: RunContext) -> CaseResult:
    title = "SDR images (01-jxl-still.jxl, 03-webp-still.webp) with hdrEnabled=ON stay non-HDR"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F10-04",
            [FeatureId.F10],
            title,
            required_samples=("01-jxl-still.jxl", "03-webp-still.webp"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        navigate_to_settings(ctx)
        set_settings_switch(ctx, "HDR 显示", True)
        modes: dict[str, int] = {}
        for name in ("01-jxl-still.jxl", "03-webp-still.webp"):
            xml, state, _ = prepare_and_open_sample(ctx, name, settle_s=1.0)
            check_true(state == "decoded", f"Failed to decode SDR {name}: {state}")
            cm = adb.get_window_color_mode(ctx.pkg)
            fail_if(cm == 2, f"SDR {name} falsely activated COLOR_MODE_HDR (colorMode={cm})")
            badges = [b["text"] for b in ctx.probe.parse_top_badges(xml, y_max=sel.top_badge_y_max)]
            assert_no_forbidden_r1_badges(ctx, badges, expect_hdr=False)
            fail_if("HDR" in badges, f"SDR {name} falsely displayed HDR badge: {badges}")
            modes[name] = cm
        assert_process_alive(ctx)
        return (f"SDR images remained non-HDR: {modes}", modes)

    return run_guarded(ctx, "T2-F10-04", [FeatureId.F10], title, _run)


@register_case(
    "T2-F10-05",
    Tier.TIER2,
    [FeatureId.F10],
    "Corrupt header-only HDR AVIF & HEIC fail cleanly without AvifProbe/HeifProbe crash",
)
def case_t2_f10_05(ctx: RunContext) -> CaseResult:
    title = "Corrupt header-only HDR AVIF & HEIC fail cleanly without AvifProbe/HeifProbe crash"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F10-05",
            [FeatureId.F10],
            title,
            required_samples=("corrupt_avif_header_only.avif", "corrupt_heic_header_only.heic"),
            required_selectors=("error_title",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        for name in ("corrupt_avif_header_only.avif", "corrupt_heic_header_only.heic"):
            xml, state, _ = prepare_and_open_sample(ctx, name, settle_s=1.0, timeout_s=8.0)
            save_ui_and_shot(ctx, f"T2-F10-05_{name}", artifacts, xml, capture_shot=False)
            err = adb.find_nodes(xml, text=sel.error_title, bounds_filter=NON_EMPTY_BOUNDS)
            check_true(state == "error" and bool(err), f"{name}: expected error card, got state={state}")
            assert_process_alive(ctx)
        check_no_fatal_logs(read_combined_logs(ctx))
        return ("Header-only corrupt AVIF/HEIC failed gracefully without probe crash", {})

    return run_guarded(ctx, "T2-F10-05", [FeatureId.F10], title, _run)
