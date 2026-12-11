"""Tier 1 E2E test cases for F8 (JXL/WebP anim end sync), F9 (AVIF/HEIC multi-frame anim), and F10 (HDR & metadata)."""

from __future__ import annotations

import time

from agallary_e2e.models import CaseResult, FeatureId, RunContext, Tier
from agallary_e2e.registry import register_case

from ._helpers import (
    CheckFailed,
    assert_no_forbidden_top_badges,
    assert_process_alive_and_clean,
    check_true,
    dry_run_check,
    fail_if,
    find_first_desc,
    open_more_info_sheet,
    prepare_and_open_sample,
    read_combined_logs,
    require_adb,
    reveal_viewer_chrome,
    run_guarded,
    save_xml_artifact,
    set_settings_switch,
)


def _poll_for_dock_desc(ctx: RunContext, descs: tuple[str, ...], timeout_s: float = 14.0) -> str:
    adb = require_adb(ctx)
    deadline = time.monotonic() + timeout_s
    while True:
        xml = reveal_viewer_chrome(ctx, adb.dump_ui_xml())
        node = find_first_desc(adb, xml, descs)
        if node is not None:
            return node.content_desc
        if time.monotonic() >= deadline:
            raise CheckFailed(f"Timed out waiting for Dock button {descs} within {timeout_s}s")
        time.sleep(0.5)


def _poll_dock_play_return(ctx: RunContext, sample: str, timeout_s: float = 14.0) -> str:
    sel = ctx.config.selectors
    adb = require_adb(ctx)
    deadline = time.monotonic() + timeout_s
    while True:
        xml = reveal_viewer_chrome(ctx, adb.dump_ui_xml())
        play_btn = find_first_desc(adb, xml, sel.play_anim_descs)
        if play_btn is not None:
            return play_btn.content_desc
        if time.monotonic() >= deadline:
            raise CheckFailed(f"{sample}: Dock button did not revert to {sel.play_anim_descs} within {timeout_s}s")
        time.sleep(0.5)


# ============================================================================
# F8: R3 JXL/WebP animation end -> Dock Play icon
# ============================================================================


@register_case(
    case_id="T1-F08-01",
    tier=Tier.TIER1,
    features=[FeatureId.F8],
    title="Animated JXL auto-plays & shows 暂停动图 in Dock initially",
)
def t1_f08_01(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F08-01",
            Tier.TIER1,
            [FeatureId.F8],
            "Animated JXL auto-plays & shows 暂停动图 in Dock initially",
            required_samples=("02-jxl-animated.jxl",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        set_settings_switch(ctx, "T1-F08-01", artifacts, "实况照片循环播放", True)
        try:
            xml, _, _ = prepare_and_open_sample(
                ctx, "02-jxl-animated.jxl", settle_s=0.4, artifacts=artifacts, artifact_prefix="T1-F08-01"
            )
            xml = reveal_viewer_chrome(ctx, xml)
            pause_btn = find_first_desc(adb, xml, sel.pause_anim_descs)
            check_true(pause_btn is not None, f"Expected Dock button {sel.pause_anim_descs} during JXL auto-play")
            frames_dir = ctx.artifact_path("T1-F08-01_frames")
            frames = adb.record_video_frames(duration_s=2.0, out_dir=frames_dir, fps=10)
            artifacts.extend(str(p) for p in frames[:3])
            motion = ctx.probe.detect_animation_motion(frames, pair_mae_threshold=1.5, min_moving_pairs=2)
            check_true(motion["passed"], f"JXL animation did not show pixel motion: {motion}")
            assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
            return (f"JXL auto-played with 暂停动图 (moving_pairs={motion['moving_pairs']})", {"motion": motion})
        finally:
            set_settings_switch(ctx, "T1-F08-01_restore", artifacts, "实况照片循环播放", False)

    return run_guarded(
        ctx,
        "T1-F08-01",
        Tier.TIER1,
        [FeatureId.F8],
        "Animated JXL auto-plays & shows 暂停动图 in Dock initially",
        _run,
    )


@register_case(
    case_id="T1-F08-02",
    tier=Tier.TIER1,
    features=[FeatureId.F8],
    title="Animated JXL one-shot completion reverts Dock icon to 播放动图",
)
def t1_f08_02(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F08-02",
            Tier.TIER1,
            [FeatureId.F8],
            "Animated JXL one-shot completion reverts Dock icon to 播放动图",
            required_samples=("02-jxl-animated.jxl",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        set_settings_switch(ctx, "T1-F08-02", artifacts, "实况照片循环播放", False)
        prepare_and_open_sample(
            ctx, "02-jxl-animated.jxl", clear_logs=True, settle_s=0.3, artifacts=artifacts, artifact_prefix="T1-F08-02"
        )
        reverted_desc = _poll_dock_play_return(ctx, "02-jxl-animated.jxl", timeout_s=14.0)
        end_xml = adb.dump_ui_xml()
        save_xml_artifact(ctx, "T1-F08-02_end.xml", end_xml, artifacts)
        logs = read_combined_logs(ctx)
        assert_process_alive_and_clean(ctx, logs)
        return (f"JXL one-shot completion reverted Dock icon to {reverted_desc!r}", {"reverted_desc": reverted_desc})

    return run_guarded(
        ctx,
        "T1-F08-02",
        Tier.TIER1,
        [FeatureId.F8],
        "Animated JXL one-shot completion reverts Dock icon to 播放动图",
        _run,
    )


@register_case(
    case_id="T1-F08-03",
    tier=Tier.TIER1,
    features=[FeatureId.F8],
    title="Animated WebP auto-plays with pixel motion",
)
def t1_f08_03(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F08-03",
            Tier.TIER1,
            [FeatureId.F8],
            "Animated WebP auto-plays with pixel motion",
            required_samples=("04-webp-animated.webp",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        set_settings_switch(ctx, "T1-F08-03", artifacts, "实况照片循环播放", True)
        try:
            xml, _, _ = prepare_and_open_sample(
                ctx, "04-webp-animated.webp", settle_s=0.4, artifacts=artifacts, artifact_prefix="T1-F08-03"
            )
            xml = reveal_viewer_chrome(ctx, xml)
            pause_btn = find_first_desc(adb, xml, sel.pause_anim_descs)
            check_true(pause_btn is not None, f"Expected Dock button {sel.pause_anim_descs} for animated WebP")
            frames_dir = ctx.artifact_path("T1-F08-03_frames")
            frames = adb.record_video_frames(duration_s=2.0, out_dir=frames_dir, fps=10)
            artifacts.extend(str(p) for p in frames[:3])
            motion = ctx.probe.detect_animation_motion(frames, pair_mae_threshold=1.5, min_moving_pairs=2)
            check_true(motion["passed"], f"Animated WebP showed insufficient motion: {motion}")
            assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
            return (f"WebP auto-played with pixel motion (moving_pairs={motion['moving_pairs']})", {"motion": motion})
        finally:
            set_settings_switch(ctx, "T1-F08-03_restore", artifacts, "实况照片循环播放", False)

    return run_guarded(
        ctx, "T1-F08-03", Tier.TIER1, [FeatureId.F8], "Animated WebP auto-plays with pixel motion", _run
    )


@register_case(
    case_id="T1-F08-04",
    tier=Tier.TIER1,
    features=[FeatureId.F8],
    title="Animated WebP one-shot completion reverts Dock icon to 播放动图",
)
def t1_f08_04(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F08-04",
            Tier.TIER1,
            [FeatureId.F8],
            "Animated WebP one-shot completion reverts Dock icon to 播放动图",
            required_samples=("04-webp-animated.webp",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        set_settings_switch(ctx, "T1-F08-04", artifacts, "实况照片循环播放", False)
        prepare_and_open_sample(
            ctx, "04-webp-animated.webp", clear_logs=True, settle_s=0.3, artifacts=artifacts, artifact_prefix="T1-F08-04"
        )
        reverted_desc = _poll_dock_play_return(ctx, "04-webp-animated.webp", timeout_s=14.0)
        save_xml_artifact(ctx, "T1-F08-04_end.xml", adb.dump_ui_xml(), artifacts)
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return (f"WebP one-shot completion reverted Dock icon to {reverted_desc!r}", {"reverted_desc": reverted_desc})

    return run_guarded(
        ctx,
        "T1-F08-04",
        Tier.TIER1,
        [FeatureId.F8],
        "Animated WebP one-shot completion reverts Dock icon to 播放动图",
        _run,
    )


@register_case(
    case_id="T1-F08-05",
    tier=Tier.TIER1,
    features=[FeatureId.F8],
    title="Tapping 播放动图 after one-shot completion replays JXL & WebP",
)
def t1_f08_05(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F08-05",
            Tier.TIER1,
            [FeatureId.F8],
            "Tapping 播放动图 after one-shot completion replays JXL & WebP",
            required_samples=("02-jxl-animated.jxl", "04-webp-animated.webp"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        set_settings_switch(ctx, "T1-F08-05", artifacts, "实况照片循环播放", False)
        summary_data: dict[str, dict] = {}
        for idx, sample in enumerate(("02-jxl-animated.jxl", "04-webp-animated.webp")):
            prepare_and_open_sample(
                ctx, sample, clear_logs=(idx == 0), settle_s=0.3, artifacts=artifacts, artifact_prefix=f"T1-F08-05_{idx}"
            )
            _poll_dock_play_return(ctx, sample, timeout_s=14.0)
            xml_done = reveal_viewer_chrome(ctx)
            play_btn = find_first_desc(adb, xml_done, sel.play_anim_descs)
            check_true(play_btn is not None, f"{sample}: missing '播放动图' button after completion")
            frames_dir = ctx.artifact_path(f"T1-F08-05_{idx}_replay")
            frames = adb.record_video_frames(
                duration_s=1.8,
                out_dir=frames_dir,
                fps=10,
                trigger_fn=lambda b=play_btn: adb.tap_node(b),
            )
            motion = ctx.probe.detect_animation_motion(frames, pair_mae_threshold=1.5, min_moving_pairs=2)
            check_true(motion["passed"], f"{sample}: replay after tapping 播放动图 showed no motion: {motion}")
            reverted_again = _poll_dock_play_return(ctx, sample, timeout_s=14.0)
            summary_data[sample] = {"moving_pairs": motion["moving_pairs"], "reverted_again": reverted_again}
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return ("Replay after one-shot completion succeeded for JXL and WebP", summary_data)

    return run_guarded(
        ctx,
        "T1-F08-05",
        Tier.TIER1,
        [FeatureId.F8],
        "Tapping 播放动图 after one-shot completion replays JXL & WebP",
        _run,
    )


# ============================================================================
# F9: R3 AVIF/HEIC multi-frame animation playback
# ============================================================================


@register_case(
    case_id="T1-F09-01",
    tier=Tier.TIER1,
    features=[FeatureId.F9],
    title="Animated AVIF (05-avif-animated.avif) plays multi-frame motion",
)
def t1_f09_01(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F09-01",
            Tier.TIER1,
            [FeatureId.F9],
            "Animated AVIF (05-avif-animated.avif) plays multi-frame motion",
            required_samples=("05-avif-animated.avif",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        set_settings_switch(ctx, "T1-F09-01", artifacts, "实况照片循环播放", True)
        try:
            xml, _, _ = prepare_and_open_sample(
                ctx, "05-avif-animated.avif", clear_logs=True, settle_s=0.4, artifacts=artifacts, artifact_prefix="T1-F09-01"
            )
            xml = reveal_viewer_chrome(ctx, xml)
            pause_btn = find_first_desc(adb, xml, sel.pause_anim_descs)
            check_true(pause_btn is not None, f"Animated AVIF missing Dock animation control {sel.pause_anim_descs}")
            frames_dir = ctx.artifact_path("T1-F09-01_frames")
            frames = adb.record_video_frames(duration_s=2.5, out_dir=frames_dir, fps=10)
            artifacts.extend(str(p) for p in frames[:3])
            motion = ctx.probe.detect_animation_motion(frames, pair_mae_threshold=1.5, min_moving_pairs=2)
            check_true(motion["passed"], f"Animated AVIF failed pixel motion detection: {motion}")
            assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
            return (f"Animated AVIF playing smoothly (moving_pairs={motion['moving_pairs']})", {"motion": motion})
        finally:
            set_settings_switch(ctx, "T1-F09-01_restore", artifacts, "实况照片循环播放", False)

    return run_guarded(
        ctx,
        "T1-F09-01",
        Tier.TIER1,
        [FeatureId.F9],
        "Animated AVIF (05-avif-animated.avif) plays multi-frame motion",
        _run,
    )


@register_case(
    case_id="T1-F09-02",
    tier=Tier.TIER1,
    features=[FeatureId.F9],
    title="Animated HEIC (06-heic-animated.heic) plays multi-frame motion",
)
def t1_f09_02(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F09-02",
            Tier.TIER1,
            [FeatureId.F9],
            "Animated HEIC (06-heic-animated.heic) plays multi-frame motion",
            required_samples=("06-heic-animated.heic",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        set_settings_switch(ctx, "T1-F09-02", artifacts, "实况照片循环播放", True)
        try:
            xml, _, _ = prepare_and_open_sample(
                ctx, "06-heic-animated.heic", clear_logs=True, settle_s=0.4, artifacts=artifacts, artifact_prefix="T1-F09-02"
            )
            logs = read_combined_logs(ctx)
            fail_if("不支持播放" in logs, "HEIC decoder refused animated HEIC playback ('不支持播放')")
            xml = reveal_viewer_chrome(ctx, xml)
            pause_btn = find_first_desc(adb, xml, sel.pause_anim_descs)
            check_true(pause_btn is not None, f"Animated HEIC missing Dock animation control {sel.pause_anim_descs}")
            frames_dir = ctx.artifact_path("T1-F09-02_frames")
            frames = adb.record_video_frames(duration_s=2.5, out_dir=frames_dir, fps=10)
            artifacts.extend(str(p) for p in frames[:3])
            motion = ctx.probe.detect_animation_motion(frames, pair_mae_threshold=1.5, min_moving_pairs=2)
            check_true(motion["passed"], f"Animated HEIC failed pixel motion detection: {motion}")
            assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
            return (f"Animated HEIC playing smoothly (moving_pairs={motion['moving_pairs']})", {"motion": motion})
        finally:
            set_settings_switch(ctx, "T1-F09-02_restore", artifacts, "实况照片循环播放", False)

    return run_guarded(
        ctx,
        "T1-F09-02",
        Tier.TIER1,
        [FeatureId.F9],
        "Animated HEIC (06-heic-animated.heic) plays multi-frame motion",
        _run,
    )


def _verify_pause_resume(ctx: RunContext, case_id: str, sample: str, artifacts: list[str]) -> dict:
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    set_settings_switch(ctx, case_id, artifacts, "实况照片循环播放", True)
    try:
        xml, _, _ = prepare_and_open_sample(
            ctx, sample, clear_logs=True, settle_s=0.4, artifacts=artifacts, artifact_prefix=case_id
        )
        xml = reveal_viewer_chrome(ctx, xml)
        pause_btn = find_first_desc(adb, xml, sel.pause_anim_descs)
        check_true(pause_btn is not None, f"{sample}: expected '暂停动图' button")
        adb.tap_node(pause_btn)
        time.sleep(0.4)

        xml_paused = reveal_viewer_chrome(ctx)
        play_btn = find_first_desc(adb, xml_paused, sel.play_anim_descs)
        check_true(play_btn is not None, f"{sample}: expected '播放动图' after tapping pause")

        paused_frames = adb.record_video_frames(duration_s=1.5, out_dir=ctx.artifact_path(f"{case_id}_paused"), fps=8)
        paused_motion = ctx.probe.detect_animation_motion(paused_frames, pair_mae_threshold=1.5, min_moving_pairs=2)
        fail_if(
            paused_motion["passed"] or paused_motion["max_pair_mae"] >= 1.5,
            f"{sample}: animation kept moving while paused: {paused_motion}",
        )

        adb.tap_node(play_btn)
        time.sleep(0.3)
        resumed_frames = adb.record_video_frames(duration_s=1.5, out_dir=ctx.artifact_path(f"{case_id}_resumed"), fps=8)
        resumed_motion = ctx.probe.detect_animation_motion(resumed_frames, pair_mae_threshold=1.5, min_moving_pairs=2)
        check_true(resumed_motion["passed"], f"{sample}: animation failed to resume moving: {resumed_motion}")
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return {"paused": paused_motion, "resumed": resumed_motion}
    finally:
        set_settings_switch(ctx, f"{case_id}_restore", artifacts, "实况照片循环播放", False)


@register_case(
    case_id="T1-F09-03",
    tier=Tier.TIER1,
    features=[FeatureId.F9],
    title="Animated AVIF pause/resume Dock button toggles playback",
)
def t1_f09_03(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F09-03",
            Tier.TIER1,
            [FeatureId.F9],
            "Animated AVIF pause/resume Dock button toggles playback",
            required_samples=("05-avif-animated.avif",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        res = _verify_pause_resume(ctx, "T1-F09-03", "05-avif-animated.avif", artifacts)
        return ("AVIF pause froze frames and resume restored motion", res)

    return run_guarded(
        ctx,
        "T1-F09-03",
        Tier.TIER1,
        [FeatureId.F9],
        "Animated AVIF pause/resume Dock button toggles playback",
        _run,
    )


@register_case(
    case_id="T1-F09-04",
    tier=Tier.TIER1,
    features=[FeatureId.F9],
    title="Animated HEIC pause/resume Dock button toggles playback",
)
def t1_f09_04(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F09-04",
            Tier.TIER1,
            [FeatureId.F9],
            "Animated HEIC pause/resume Dock button toggles playback",
            required_samples=("06-heic-animated.heic",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        res = _verify_pause_resume(ctx, "T1-F09-04", "06-heic-animated.heic", artifacts)
        return ("HEIC pause froze frames and resume restored motion", res)

    return run_guarded(
        ctx,
        "T1-F09-04",
        Tier.TIER1,
        [FeatureId.F9],
        "Animated HEIC pause/resume Dock button toggles playback",
        _run,
    )


@register_case(
    case_id="T1-F09-05",
    tier=Tier.TIER1,
    features=[FeatureId.F9],
    title="Animated AVIF/HEIC clean resource release on navigate away",
)
def t1_f09_05(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F09-05",
            Tier.TIER1,
            [FeatureId.F9],
            "Animated AVIF/HEIC clean resource release on navigate away",
            required_samples=("05-avif-animated.avif", "06-heic-animated.heic"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        mem_snapshots: list[dict] = []
        for cycle in range(2):
            for idx, sample in enumerate(("05-avif-animated.avif", "06-heic-animated.heic")):
                prepare_and_open_sample(
                    ctx,
                    sample,
                    clear_logs=(cycle == 0 and idx == 0),
                    settle_s=0.8,
                    artifacts=artifacts if cycle == 0 else None,
                    artifact_prefix=f"T1-F09-05_{idx}" if cycle == 0 else None,
                )
                adb.press_back()
                time.sleep(0.6)
            mem_snapshots.append(adb.get_meminfo(ctx.pkg))

        logs = read_combined_logs(ctx)
        assert_process_alive_and_clean(ctx, logs)
        return ("Repeated AVIF/HEIC open & Back released decoders cleanly", {"mem_snapshots": mem_snapshots})

    return run_guarded(
        ctx,
        "T1-F09-05",
        Tier.TIER1,
        [FeatureId.F9],
        "Animated AVIF/HEIC clean resource release on navigate away",
        _run,
    )


# ============================================================================
# F10: R3 HEIC/JXL/AVIF HDR & colr/av1C metadata recognition
# ============================================================================


@register_case(
    case_id="T1-F10-01",
    tier=Tier.TIER1,
    features=[FeatureId.F10],
    title="AVIF HDR activates COLOR_MODE_HDR & RGBA_F16 + HDR badge",
)
def t1_f10_01(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F10-01",
            Tier.TIER1,
            [FeatureId.F10],
            "AVIF HDR activates COLOR_MODE_HDR & RGBA_F16 + HDR badge",
            required_samples=("08-avif-hdr.avif",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        set_settings_switch(ctx, "T1-F10-01", artifacts, "HDR 显示", True)
        xml, _, _ = prepare_and_open_sample(
            ctx, "08-avif-hdr.avif", clear_logs=True, settle_s=1.2, artifacts=artifacts, artifact_prefix="T1-F10-01"
        )
        color_mode = adb.get_window_color_mode(ctx.pkg)
        check_true(color_mode == 2, f"Expected window colorMode==2 (COLOR_MODE_HDR), got {color_mode}")
        badges = assert_no_forbidden_top_badges(ctx, xml, expect_hdr=True)
        rows, _, _ = open_more_info_sheet(ctx, "T1-F10-01", artifacts)
        logs = read_combined_logs(ctx)
        out_fmt = rows.get(ctx.config.selectors.metadata_output_format_key, "")
        check_true("16" in out_fmt or "RGBA_F16" in logs, f"Expected 16-bit F16 output, got out_fmt={out_fmt!r}")
        assert_process_alive_and_clean(ctx, logs)
        return (f"AVIF HDR active: colorMode={color_mode}, badges={badges}, out={out_fmt!r}", {"rows": rows})

    return run_guarded(
        ctx,
        "T1-F10-01",
        Tier.TIER1,
        [FeatureId.F10],
        "AVIF HDR activates COLOR_MODE_HDR & RGBA_F16 + HDR badge",
        _run,
    )


@register_case(
    case_id="T1-F10-02",
    tier=Tier.TIER1,
    features=[FeatureId.F10],
    title="AVIF HDR metadata reports High, 10bit, 4:4:4, 16bit",
)
def t1_f10_02(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F10-02",
            Tier.TIER1,
            [FeatureId.F10],
            "AVIF HDR metadata reports High, 10bit, 4:4:4, 16bit",
            required_samples=("08-avif-hdr.avif",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        sel = ctx.config.selectors
        set_settings_switch(ctx, "T1-F10-02", artifacts, "HDR 显示", True)
        prepare_and_open_sample(
            ctx, "08-avif-hdr.avif", clear_logs=True, settle_s=1.0, artifacts=artifacts, artifact_prefix="T1-F10-02"
        )
        rows, raw_texts, _ = open_more_info_sheet(ctx, "T1-F10-02", artifacts)
        profile = rows.get(sel.metadata_profile_key, "")
        bit_depth = rows.get(sel.metadata_bit_depth_key, "")
        chroma = rows.get(sel.metadata_chroma_key, "")
        out_fmt = rows.get(sel.metadata_output_format_key, "")

        check_true("high" in profile.lower(), f"Expected 'high' in 编码档次, got {profile!r}")
        check_true("10" in bit_depth, f"Expected '10' in 源位深, got {bit_depth!r}")
        check_true("4:4:4" in chroma or "444" in chroma, f"Expected 4:4:4 in 色度采样, got {chroma!r}")
        check_true("16" in out_fmt, f"Expected '16' in 输出格式, got {out_fmt!r}")
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return (
            f"AVIF HDR metadata: profile={profile!r}, depth={bit_depth!r}, chroma={chroma!r}, out={out_fmt!r}",
            {"rows": rows, "raw_texts": raw_texts},
        )

    return run_guarded(
        ctx, "T1-F10-02", Tier.TIER1, [FeatureId.F10], "AVIF HDR metadata reports High, 10bit, 4:4:4, 16bit", _run
    )


@register_case(
    case_id="T1-F10-03",
    tier=Tier.TIER1,
    features=[FeatureId.F10],
    title="HEIC HDR activates COLOR_MODE_HDR & identifies PQ wide gamut",
)
def t1_f10_03(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F10-03",
            Tier.TIER1,
            [FeatureId.F10],
            "HEIC HDR activates COLOR_MODE_HDR & identifies PQ wide gamut",
            required_samples=("09-heic-hdr.heic",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        set_settings_switch(ctx, "T1-F10-03", artifacts, "HDR 显示", True)
        xml, _, _ = prepare_and_open_sample(
            ctx, "09-heic-hdr.heic", clear_logs=True, settle_s=1.2, artifacts=artifacts, artifact_prefix="T1-F10-03"
        )
        color_mode = adb.get_window_color_mode(ctx.pkg)
        check_true(color_mode == 2, f"HEIC HDR expected colorMode==2, got {color_mode}")
        badges = assert_no_forbidden_top_badges(ctx, xml, expect_hdr=True)
        rows, raw_texts, _ = open_more_info_sheet(ctx, "T1-F10-03", artifacts)
        cs = rows.get(sel.metadata_color_space_key, "")
        out_fmt = rows.get(sel.metadata_output_format_key, "")
        check_true(
            "perceptual quantizer encoding" in cs.lower() and "广色域" in cs,
            f"HEIC HDR expected Perceptual Quantizer Encoding + 广色域 in 色彩空间, got {cs!r}",
        )
        check_true("16" in out_fmt, f"HEIC HDR expected 16-bit 输出格式, got {out_fmt!r}")
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return (f"HEIC HDR active: colorMode={color_mode}, cs={cs!r}, badges={badges}", {"rows": rows, "raw_texts": raw_texts})

    return run_guarded(
        ctx,
        "T1-F10-03",
        Tier.TIER1,
        [FeatureId.F10],
        "HEIC HDR activates COLOR_MODE_HDR & identifies PQ wide gamut",
        _run,
    )


@register_case(
    case_id="T1-F10-04",
    tier=Tier.TIER1,
    features=[FeatureId.F10],
    title="JXL HDR activates COLOR_MODE_HDR, RGBA_F16, and HDR badge",
)
def t1_f10_04(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F10-04",
            Tier.TIER1,
            [FeatureId.F10],
            "JXL HDR activates COLOR_MODE_HDR, RGBA_F16, and HDR badge",
            required_samples=("10-jxl-hdr.jxl",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        set_settings_switch(ctx, "T1-F10-04", artifacts, "HDR 显示", True)
        xml, _, _ = prepare_and_open_sample(
            ctx, "10-jxl-hdr.jxl", clear_logs=True, settle_s=1.2, artifacts=artifacts, artifact_prefix="T1-F10-04"
        )
        color_mode = adb.get_window_color_mode(ctx.pkg)
        check_true(color_mode == 2, f"JXL HDR expected colorMode==2, got {color_mode}")
        badges = assert_no_forbidden_top_badges(ctx, xml, expect_hdr=True)
        rows, _, _ = open_more_info_sheet(ctx, "T1-F10-04", artifacts)
        out_fmt = rows.get(sel.metadata_output_format_key, "")
        cs = rows.get(sel.metadata_color_space_key, "")
        check_true("16" in out_fmt, f"JXL HDR expected 16-bit 输出格式, got {out_fmt!r}")
        check_true("广色域" in cs or "PQ" in cs.upper() or "HLG" in cs.upper() or "BT2020" in cs.upper(), f"JXL HDR expected wide gamut 色彩空间, got {cs!r}")
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return (f"JXL HDR active: colorMode={color_mode}, out={out_fmt!r}, cs={cs!r}", {"badges": badges, "rows": rows})

    return run_guarded(
        ctx,
        "T1-F10-04",
        Tier.TIER1,
        [FeatureId.F10],
        "JXL HDR activates COLOR_MODE_HDR, RGBA_F16, and HDR badge",
        _run,
    )


@register_case(
    case_id="T1-F10-05",
    tier=Tier.TIER1,
    features=[FeatureId.F10],
    title="Leaving HDR viewer restores non-HDR window color mode",
)
def t1_f10_05(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F10-05",
            Tier.TIER1,
            [FeatureId.F10],
            "Leaving HDR viewer restores non-HDR window color mode",
            required_samples=("08-avif-hdr.avif", "03-webp-still.webp"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        set_settings_switch(ctx, "T1-F10-05", artifacts, "HDR 显示", True)
        prepare_and_open_sample(
            ctx, "08-avif-hdr.avif", clear_logs=True, settle_s=1.0, artifacts=artifacts, artifact_prefix="T1-F10-05_hdr"
        )
        hdr_mode = adb.get_window_color_mode(ctx.pkg)
        check_true(hdr_mode == 2, f"Expected colorMode==2 on HDR AVIF, got {hdr_mode}")

        prepare_and_open_sample(
            ctx, "03-webp-still.webp", clear_logs=False, settle_s=1.0, artifacts=artifacts, artifact_prefix="T1-F10-05_sdr"
        )
        sdr_mode = adb.get_window_color_mode(ctx.pkg)
        check_true(sdr_mode in (0, 1), f"Expected non-HDR colorMode (0 or 1) on SDR WebP, got {sdr_mode}")
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return (f"Window colorMode restored from {hdr_mode} -> {sdr_mode}", {"hdr_mode": hdr_mode, "sdr_mode": sdr_mode})

    return run_guarded(
        ctx,
        "T1-F10-05",
        Tier.TIER1,
        [FeatureId.F10],
        "Leaving HDR viewer restores non-HDR window color mode",
        _run,
    )
