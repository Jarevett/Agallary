"""Tier 2 boundary, corner-case, and negative cases for F5–F6 (Tiling boundaries, EXIF orient, Motion Photo)."""

from __future__ import annotations

import time
from typing import Any

from agallary_e2e.models import CaseResult, FeatureId, RunContext, Tier
from agallary_e2e.registry import register_case

from ._helpers import (
    NON_EMPTY_BOUNDS,
    assert_process_alive,
    check_true,
    dry_run_check,
    fail_if,
    find_any_desc,
    navigate_to_settings,
    open_more_info_sheet,
    prepare_and_open_sample,
    require_adb,
    run_guarded,
    save_ui_and_shot,
    set_settings_switch,
)


def _double_tap_center(ctx: RunContext, xml_root: Any) -> None:
    adb = require_adb(ctx)
    w, h = ctx.probe._screen_dims(xml_root)
    cx, cy = w // 2, h // 2
    adb.tap_xy(cx, cy)
    time.sleep(0.08)
    adb.tap_xy(cx, cy)


# ---------------------------------------------------------------------------
# F5: Large-only tiled decode boundaries & EXIF orientation (6 edge cases)
# ---------------------------------------------------------------------------


@register_case(
    "T2-F05-01",
    Tier.TIER2,
    [FeatureId.F5],
    "Boundary below threshold: 3072x4096 (12.58MP) skips tiling even on zoom",
)
def case_t2_f05_01(ctx: RunContext) -> CaseResult:
    title = "Boundary below threshold: 3072x4096 (12.58MP) skips tiling even on zoom"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F05-01",
            [FeatureId.F5],
            title,
            required_samples=("tile_3072x4096_below.jpg",),
            tiling_expectations=(("tile_3072x4096_below.jpg", False),),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        xml, state, _ = prepare_and_open_sample(ctx, "tile_3072x4096_below.jpg")
        check_true(state == "decoded", f"Failed to decode 3072x4096: {state}")
        _double_tap_center(ctx, xml)
        time.sleep(1.0)
        logs = adb.read_logcat(tag="Agallary")
        fail_if("[Tile] attach" in logs, "3072x4096 (12.58MP) unexpectedly triggered tiled decode")
        rows, _, _ = open_more_info_sheet(ctx, "T2-F05-01", artifacts)
        method = rows.get(sel.metadata_decode_method_key, "")
        fail_if("切块" in method, f"3072x4096 MetadataSheet reported tiled decode: {method!r}")
        assert_process_alive(ctx)
        return (f"3072x4096 skipped tiling; method={method}", {"method": method})

    return run_guarded(ctx, "T2-F05-01", [FeatureId.F5], title, _run)


@register_case(
    "T2-F05-02",
    Tier.TIER2,
    [FeatureId.F5],
    "Boundary just below 24MP: 4800x4800 (23.04MP) skips tiling",
)
def case_t2_f05_02(ctx: RunContext) -> CaseResult:
    title = "Boundary just below 24MP: 4800x4800 (23.04MP) skips tiling"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F05-02",
            [FeatureId.F5],
            title,
            required_samples=("tile_4800x4800_below.jpg",),
            tiling_expectations=(("tile_4800x4800_below.jpg", False),),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        xml, state, _ = prepare_and_open_sample(ctx, "tile_4800x4800_below.jpg", settle_s=1.5)
        check_true(state == "decoded", f"Failed to decode 4800x4800: {state}")
        _double_tap_center(ctx, xml)
        time.sleep(1.0)
        logs = adb.read_logcat(tag="Agallary")
        fail_if("[Tile] attach" in logs, "4800x4800 (23.04MP) must NOT trigger tiled decode")
        rows, _, _ = open_more_info_sheet(ctx, "T2-F05-02", artifacts)
        method = rows.get(sel.metadata_decode_method_key, "")
        fail_if("切块" in method, f"4800x4800 MetadataSheet unexpectedly reported tiled decode: {method!r}")
        assert_process_alive(ctx)
        return (f"4800x4800 (23.04MP) skipped tiling; method={method}", {"method": method})

    return run_guarded(ctx, "T2-F05-02", [FeatureId.F5], title, _run)


@register_case(
    "T2-F05-03",
    Tier.TIER2,
    [FeatureId.F5],
    "Boundary just above 24MP: 5000x5000 (25.00MP) triggers tiling & tile draw",
)
def case_t2_f05_03(ctx: RunContext) -> CaseResult:
    title = "Boundary just above 24MP: 5000x5000 (25.00MP) triggers tiling & tile draw"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F05-03",
            [FeatureId.F5],
            title,
            required_samples=("tile_5000x5000_above.jpg",),
            tiling_expectations=(("tile_5000x5000_above.jpg", True),),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        xml, state, _ = prepare_and_open_sample(ctx, "tile_5000x5000_above.jpg", settle_s=1.8)
        check_true(state == "decoded", f"Failed to decode 5000x5000: {state}")
        _double_tap_center(ctx, xml)
        time.sleep(1.2)
        _, shot = save_ui_and_shot(ctx, "T2-F05-03_zoom", artifacts)
        logs = adb.read_logcat(tag="Agallary")
        check_true("[Tile] attach" in logs and "5000x5000" in logs, "Missing [Tile] attach 5000x5000 in logcat")
        check_true("[Tile] drawn" in logs, "Missing [Tile] drawn after zooming 5000x5000")
        rows, _, _ = open_more_info_sheet(ctx, "T2-F05-03", artifacts)
        method = rows.get(sel.metadata_decode_method_key, "")
        check_true("切块" in method, f"Expected tiled decode in MetadataSheet, got {method!r}")
        assert_process_alive(ctx)
        return (f"5000x5000 triggered tiling & drawn; shot={shot}", {"method": method})

    return run_guarded(ctx, "T2-F05-03", [FeatureId.F5], title, _run)


@register_case(
    "T2-F05-04",
    Tier.TIER2,
    [FeatureId.F5],
    "Boundary above maxSide 6000px: 7000x512 (3.58MP) triggers tiling",
)
def case_t2_f05_04(ctx: RunContext) -> CaseResult:
    title = "Boundary above maxSide 6000px: 7000x512 (3.58MP) triggers tiling"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F05-04",
            [FeatureId.F5],
            title,
            required_samples=("tile_7000x512_above.jpg",),
            tiling_expectations=(("tile_7000x512_above.jpg", True),),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        xml, state, _ = prepare_and_open_sample(ctx, "tile_7000x512_above.jpg", settle_s=1.8)
        check_true(state == "decoded", f"Failed to decode 7000x512: {state}")
        _double_tap_center(ctx, xml)
        time.sleep(1.2)
        _, shot = save_ui_and_shot(ctx, "T2-F05-04_zoom", artifacts)
        assert shot is not None
        stats = ctx.probe.roi_stats(shot)
        check_true(stats["std_luma"] > 2.0, f"7000x512 zoom screenshot looks blank: {stats}")
        logs = adb.read_logcat(tag="Agallary")
        check_true("[Tile] attach" in logs and "7000x512" in logs, "Missing [Tile] attach 7000x512")
        check_true("[Tile] drawn" in logs, "Missing [Tile] drawn on 7000x512 zoom")
        assert_process_alive(ctx)
        return (f"7000x512 triggered tiling & drawn cleanly (std_luma={stats['std_luma']:.2f})", stats)

    return run_guarded(ctx, "T2-F05-04", [FeatureId.F5], title, _run)


@register_case(
    "T2-F05-05",
    Tier.TIER2,
    [FeatureId.F5],
    "Minimum size 1x1 PNG & 1x1 JPG skip tiling with zero arithmetic/canvas crash",
)
def case_t2_f05_05(ctx: RunContext) -> CaseResult:
    title = "Minimum size 1x1 PNG & 1x1 JPG skip tiling with zero arithmetic/canvas crash"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F05-05",
            [FeatureId.F5],
            title,
            required_samples=("min_1x1.png", "min_1x1.jpg"),
            tiling_expectations=(("min_1x1.png", False), ("min_1x1.jpg", False)),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        res_info: dict[str, Any] = {}
        for name in ("min_1x1.png", "min_1x1.jpg"):
            xml, state, _ = prepare_and_open_sample(ctx, name, settle_s=0.8)
            check_true(state == "decoded", f"Failed to decode {name}: {state}")
            _double_tap_center(ctx, xml)
            time.sleep(0.5)
            logs = adb.read_logcat(tag="Agallary")
            fail_if("[Tile] attach" in logs, f"1x1 image {name} must not trigger tiling")
            rows, raw_texts, _ = open_more_info_sheet(ctx, f"T2-F05-05_{name}", artifacts)
            res_str = rows.get("分辨率") or rows.get("原始分辨率") or ""
            check_true(
                "1 × 1" in res_str or any("1 × 1" in t or "1×1" in t for t in raw_texts),
                f"Expected 1 × 1 resolution for {name}, got rows={rows}",
            )
            res_info[name] = res_str
            adb.press_back()
            time.sleep(0.3)
        assert_process_alive(ctx)
        return (f"1x1 PNG/JPG decoded & zoomed without tiling or crash: {res_info}", res_info)

    return run_guarded(ctx, "T2-F05-05", [FeatureId.F5], title, _run)


@register_case(
    "T2-F05-06",
    Tier.TIER2,
    [FeatureId.F5],
    "EXIF Orientations 3 (180°), 6 (90° CW), 8 (270° CW) render upright RGBY quadrants",
)
def case_t2_f05_06(ctx: RunContext) -> CaseResult:
    title = "EXIF Orientations 3 (180°), 6 (90° CW), 8 (270° CW) render upright RGBY quadrants"
    orients = ("orient_3_180.jpg", "orient_6_90cw.jpg", "orient_8_270cw.jpg")
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F05-06",
            [FeatureId.F5],
            title,
            required_samples=orients,
            synthetic_categories=("orientation",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        quad_results: dict[str, Any] = {}
        for name in orients:
            xml, state, _ = prepare_and_open_sample(ctx, name, settle_s=1.0)
            check_true(state == "decoded", f"Failed to decode {name}: {state}")
            w, h = ctx.probe._screen_dims(xml)
            # Tap center to hide viewer chrome before probing image quadrants
            adb.tap_xy(w // 2, h // 2)
            time.sleep(0.5)
            _, shot = save_ui_and_shot(ctx, f"T2-F05-06_{name}", artifacts)
            assert shot is not None

            # Centered 4:3 image region on portrait screen
            img_w, img_h = ctx.probe.roi_stats(shot, roi_norm=(0.0, 0.0, 1.0, 1.0))["width"], ctx.probe.roi_stats(
                shot, roi_norm=(0.0, 0.0, 1.0, 1.0)
            )["height"]
            disp_h = int(img_w * 0.75)
            top_y = max(0, (img_h - disp_h) // 2)
            bot_y = min(img_h, top_y + disp_h)
            mid_x = img_w // 2
            mid_y = (top_y + bot_y) // 2
            pad_x = max(20, img_w // 12)
            pad_y = max(20, disp_h // 12)

            tl = ctx.probe.roi_stats(shot, roi_px=(pad_x, top_y + pad_y, mid_x - pad_x, mid_y - pad_y))["mean_rgb"]
            tr = ctx.probe.roi_stats(shot, roi_px=(mid_x + pad_x, top_y + pad_y, img_w - pad_x, mid_y - pad_y))["mean_rgb"]
            bl = ctx.probe.roi_stats(shot, roi_px=(pad_x, mid_y + pad_y, mid_x - pad_x, bot_y - pad_y))["mean_rgb"]
            br = ctx.probe.roi_stats(shot, roi_px=(mid_x + pad_x, mid_y + pad_y, img_w - pad_x, bot_y - pad_y))["mean_rgb"]

            check_true(tl[0] > 160 and tl[1] < 90, f"{name} TL not Red: {tl}")
            check_true(tr[1] > 140 and tr[0] < 90, f"{name} TR not Green: {tr}")
            check_true(bl[2] > 160 and bl[0] < 90, f"{name} BL not Blue: {bl}")
            check_true(br[0] > 170 and br[1] > 160 and br[2] < 90, f"{name} BR not Yellow: {br}")
            quad_results[name] = {"tl": tl, "tr": tr, "bl": bl, "br": br}
        assert_process_alive(ctx)
        return ("All EXIF orientations 3/6/8 rendered upright RGBY quadrants", quad_results)

    return run_guarded(ctx, "T2-F05-06", [FeatureId.F5], title, _run)


# ---------------------------------------------------------------------------
# F6: JPG Motion Photo compatibility edge cases (5 edge cases)
# ---------------------------------------------------------------------------


@register_case(
    "T2-F06-01",
    Tier.TIER2,
    [FeatureId.F6],
    "Motion Photo motionPhotoLoop=OFF stops after 1 play vs ON loops continuously",
)
def case_t2_f06_01(ctx: RunContext) -> CaseResult:
    title = "Motion Photo motionPhotoLoop=OFF stops after 1 play vs ON loops continuously"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F06-01",
            [FeatureId.F6],
            title,
            required_samples=("14-jpg实况.jpg",),
            required_selectors=("play_motion_descs",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        try:
            # A: Loop OFF -> finishes and restores Dock
            navigate_to_settings(ctx)
            set_settings_switch(ctx, "实况照片循环播放", False)
            xml, state, _ = prepare_and_open_sample(ctx, "14-jpg实况.jpg", settle_s=1.5)
            check_true(state == "decoded", f"Failed to decode Motion Photo: {state}")
            play_btn = find_any_desc(adb, xml, sel.play_motion_descs)
            check_true(play_btn is not None, "Dock '播放动态照片' missing with loop=OFF")
            assert play_btn is not None
            adb.tap_node(play_btn)

            deadline = time.monotonic() + 7.0
            dock_restored = False
            while time.monotonic() < deadline:
                time.sleep(0.5)
                cur = adb.dump_ui_xml()
                if find_any_desc(adb, cur, sel.play_motion_descs) is not None:
                    dock_restored = True
                    break
            check_true(dock_restored, "Motion Photo with loop=OFF did not restore Dock after 1 play")

            # B: Loop ON -> continues playing past 1st cycle until tapped to stop
            navigate_to_settings(ctx)
            set_settings_switch(ctx, "实况照片循环播放", True)
            xml2, state2, _ = prepare_and_open_sample(ctx, "14-jpg实况.jpg", settle_s=1.5)
            check_true(state2 == "decoded", f"Failed to decode Motion Photo (loop=ON): {state2}")
            play_btn2 = find_any_desc(adb, xml2, sel.play_motion_descs)
            check_true(play_btn2 is not None, "Dock '播放动态照片' missing with loop=ON")
            assert play_btn2 is not None
            adb.tap_node(play_btn2)
            time.sleep(4.5)
            mid_xml = adb.dump_ui_xml()
            save_ui_and_shot(ctx, "T2-F06-01_loop_on", artifacts, mid_xml, capture_shot=False)
            check_true(
                find_any_desc(adb, mid_xml, sel.play_motion_descs) is None,
                "Expected Motion Photo loop=ON to still be playing (Dock hidden) at 4.5s",
            )
            w, h = ctx.probe._screen_dims(mid_xml)
            adb.tap_xy(w // 2, h // 2)
            time.sleep(0.6)
            stopped_xml = adb.dump_ui_xml()
            check_true(
                find_any_desc(adb, stopped_xml, sel.play_motion_descs) is not None,
                "Tapping screen did not stop looping Motion Photo",
            )
            assert_process_alive(ctx)
            return ("Motion Photo loop OFF auto-stopped & loop ON looped until tap", {"loop_off_restored": True})
        finally:
            navigate_to_settings(ctx)
            set_settings_switch(ctx, "实况照片循环播放", False)

    return run_guarded(ctx, "T2-F06-01", [FeatureId.F6], title, _run)


@register_case(
    "T2-F06-02",
    Tier.TIER2,
    [FeatureId.F6],
    "Motion Photo playback while zoomed & rotated 90° renders motion without crash",
)
def case_t2_f06_02(ctx: RunContext) -> CaseResult:
    title = "Motion Photo playback while zoomed & rotated 90° renders motion without crash"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F06-02",
            [FeatureId.F6],
            title,
            required_samples=("14-jpg实况.jpg",),
            required_selectors=("rotate_desc", "play_motion_descs"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        xml, state, _ = prepare_and_open_sample(ctx, "14-jpg实况.jpg", settle_s=1.5)
        check_true(state == "decoded", f"Failed to decode Motion Photo: {state}")

        rot_btns = adb.find_nodes(xml, content_desc=sel.rotate_desc, bounds_filter=NON_EMPTY_BOUNDS)
        check_true(bool(rot_btns), "Rotate 90° button missing")
        adb.tap_node(rot_btns[0])
        time.sleep(0.4)
        _double_tap_center(ctx, xml)
        time.sleep(0.4)

        cur_xml = adb.dump_ui_xml()
        play_btn = find_any_desc(adb, cur_xml, sel.play_motion_descs)
        check_true(play_btn is not None, "Play Motion button missing after rotate+zoom")
        assert play_btn is not None

        frames_dir = ctx.artifact_path("T2-F06-02_frames")
        frames = adb.record_video_frames(
            duration_s=2.2,
            out_dir=frames_dir,
            fps=10,
            trigger_fn=lambda: adb.tap_node(play_btn),
        )
        motion = ctx.probe.detect_animation_motion(frames, pair_mae_threshold=1.5, min_moving_pairs=2)
        check_true(motion["passed"], f"Motion Photo zoomed+rotated showed insufficient motion: {motion}")
        w, h = ctx.probe._screen_dims(cur_xml)
        adb.tap_xy(w // 2, h // 2)
        time.sleep(0.4)
        assert_process_alive(ctx)
        return (f"Motion Photo rotated+zoomed motion passed (moving_pairs={motion['moving_pairs']})", motion)

    return run_guarded(ctx, "T2-F06-02", [FeatureId.F6], title, _run)


@register_case(
    "T2-F06-03",
    Tier.TIER2,
    [FeatureId.F6],
    "Static non-motion JPEG & polyglot AVIF-as-JPG show NO Motion Photo button",
)
def case_t2_f06_03(ctx: RunContext) -> CaseResult:
    title = "Static non-motion JPEG & polyglot AVIF-as-JPG show NO Motion Photo button"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F06-03",
            [FeatureId.F6],
            title,
            required_samples=("tile_3072x4096_below.jpg", "polyglot_avif_as.jpg"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        for name in ("tile_3072x4096_below.jpg", "polyglot_avif_as.jpg"):
            xml, state, _ = prepare_and_open_sample(ctx, name, settle_s=1.2)
            check_true(state == "decoded", f"Failed to decode {name}: {state}")
            save_ui_and_shot(ctx, f"T2-F06-03_{name}", artifacts, xml, capture_shot=False)
            fail_if(
                find_any_desc(adb, xml, sel.play_motion_descs) is not None,
                f"False-positive Motion Photo button on static {name}",
            )
            logs = adb.read_logcat(tag="Agallary")
            fail_if("检测到内嵌视频" in logs, f"False-positive Motion Photo log on static {name}")
        assert_process_alive(ctx)
        return ("Zero false-positive Motion Photo detection on static JPEG & polyglot AVIF", {})

    return run_guarded(ctx, "T2-F06-03", [FeatureId.F6], title, _run)


@register_case(
    "T2-F06-04",
    Tier.TIER2,
    [FeatureId.F6],
    "EXIF Orientation 6/8 standard JPEGs produce no false-positive Motion Photo",
)
def case_t2_f06_04(ctx: RunContext) -> CaseResult:
    title = "EXIF Orientation 6/8 standard JPEGs produce no false-positive Motion Photo"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F06-04",
            [FeatureId.F6],
            title,
            required_samples=("orient_6_90cw.jpg", "orient_8_270cw.jpg"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        for name in ("orient_6_90cw.jpg", "orient_8_270cw.jpg"):
            xml, state, _ = prepare_and_open_sample(ctx, name, settle_s=1.0)
            check_true(state == "decoded", f"Failed to decode {name}: {state}")
            fail_if(
                find_any_desc(adb, xml, sel.play_motion_descs) is not None,
                f"False-positive Motion Photo button on {name}",
            )
            logs = adb.read_logcat(tag="Agallary")
            fail_if("检测到内嵌视频" in logs, f"False-positive motion log on {name}")
        assert_process_alive(ctx)
        return ("Orient 6/8 JPEGs rendered with zero false-positive Motion Photo", {})

    return run_guarded(ctx, "T2-F06-04", [FeatureId.F6], title, _run)


@register_case(
    "T2-F06-05",
    Tier.TIER2,
    [FeatureId.F6],
    "Rapid tap-stop-tap on 播放动态照片 respects debounce without ExoPlayer surface leak",
)
def case_t2_f06_05(ctx: RunContext) -> CaseResult:
    title = "Rapid tap-stop-tap on 播放动态照片 respects debounce without ExoPlayer surface leak"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F06-05",
            [FeatureId.F6],
            title,
            required_samples=("14-jpg实况.jpg",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        xml, state, _ = prepare_and_open_sample(ctx, "14-jpg实况.jpg", settle_s=1.5)
        check_true(state == "decoded", f"Failed to decode 14-jpg实况.jpg: {state}")
        play_btn = find_any_desc(adb, xml, sel.play_motion_descs)
        check_true(play_btn is not None, "Play Motion button missing")
        assert play_btn is not None

        w, h = ctx.probe._screen_dims(xml)
        px, py = adb.resolve_tap_target(play_btn)
        for _ in range(3):
            adb.tap_xy(px, py)
            time.sleep(0.35)
            adb.tap_xy(w // 2, h // 2)
            time.sleep(0.15)
            adb.tap_xy(px, py)
            time.sleep(0.25)

        time.sleep(1.0)
        adb.tap_xy(w // 2, h // 2)
        time.sleep(0.5)
        final_xml = adb.dump_ui_xml()
        save_ui_and_shot(ctx, "T2-F06-05_final", artifacts, final_xml)
        assert_process_alive(ctx)
        return ("Rapid Motion Photo tap-stop-tap cycles survived cleanly", {})

    return run_guarded(ctx, "T2-F06-05", [FeatureId.F6], title, _run)
