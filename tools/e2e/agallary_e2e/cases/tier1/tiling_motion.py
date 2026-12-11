"""Tier 1 E2E test cases for F5 (large-only tiled decode) and F6 (JPG Motion Photo)."""

from __future__ import annotations

import time

from agallary_e2e.models import CaseResult, FeatureId, RunContext, Tier
from agallary_e2e.registry import register_case

from ._helpers import (
    NON_EMPTY_BOUNDS,
    assert_process_alive_and_clean,
    check_true,
    dismiss_permission_if_present,
    dry_run_check,
    fail_if,
    find_first_desc,
    open_more_info_sheet,
    prepare_and_open_sample,
    read_combined_logs,
    require_adb,
    reveal_viewer_chrome,
    run_guarded,
    save_screenshot_artifact,
    save_xml_artifact,
    set_settings_switch,
    wait_for_node,
)


def _double_tap_center(ctx: RunContext) -> None:
    adb = require_adb(ctx)
    adb.tap_xy(540, 1150)
    time.sleep(0.08)
    adb.tap_xy(540, 1150)


# ============================================================================
# F5: R2 Large-only tiled decode
# ============================================================================


@register_case(
    case_id="T1-F05-01",
    tier=Tier.TIER1,
    features=[FeatureId.F5],
    title="Small images (1600x1200 WebP/BMP) do NOT trigger tiled decode",
)
def t1_f05_01(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F05-01",
            Tier.TIER1,
            [FeatureId.F5],
            "Small images (1600x1200 WebP/BMP) do NOT trigger tiled decode",
            required_samples=("03-webp-still.webp", "11-bmp-still.bmp"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        results: dict[str, bool] = {}
        for idx, sample in enumerate(("03-webp-still.webp", "11-bmp-still.bmp")):
            prepare_and_open_sample(ctx, sample, clear_logs=True, artifacts=artifacts, artifact_prefix=f"T1-F05-01_{idx}")
            time.sleep(1.0)
            logs = read_combined_logs(ctx)
            fail_if("[Tile] attach" in logs, f"{sample}: small image unexpectedly triggered [Tile] attach")
            results[sample] = True
            assert_process_alive_and_clean(ctx, logs)
        return ("Small 1600x1200 WebP & BMP did not trigger tiled decode", results)

    return run_guarded(
        ctx,
        "T1-F05-01",
        Tier.TIER1,
        [FeatureId.F5],
        "Small images (1600x1200 WebP/BMP) do NOT trigger tiled decode",
        _run,
    )


@register_case(
    case_id="T1-F05-02",
    tier=Tier.TIER1,
    features=[FeatureId.F5],
    title="Standard 3072x4096 photo (12.58MP) does NOT trigger tiled decode",
)
def t1_f05_02(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F05-02",
            Tier.TIER1,
            [FeatureId.F5],
            "Standard 3072x4096 photo (12.58MP) does NOT trigger tiled decode",
            required_samples=("14-jpg实况.jpg",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        prepare_and_open_sample(ctx, "14-jpg实况.jpg", clear_logs=True, artifacts=artifacts, artifact_prefix="T1-F05-02")
        time.sleep(1.0)
        logs = read_combined_logs(ctx)
        fail_if("[Tile] attach" in logs, "Standard 3072x4096 photo unexpectedly triggered [Tile] attach")
        check_true(
            "isLarge=false" in logs or "tiled=false" in logs or "below_threshold" in logs,
            "Expected non-tiled gate log (isLarge=false / tiled=false / below_threshold) for 3072x4096",
        )
        assert_process_alive_and_clean(ctx, logs)
        return ("3072x4096 photo skipped tiled decode cleanly", {"tiled": False})

    return run_guarded(
        ctx,
        "T1-F05-02",
        Tier.TIER1,
        [FeatureId.F5],
        "Standard 3072x4096 photo (12.58MP) does NOT trigger tiled decode",
        _run,
    )


@register_case(
    case_id="T1-F05-03",
    tier=Tier.TIER1,
    features=[FeatureId.F5],
    title="Large 50MP photo triggers tiled decode & renders center zoom",
)
def t1_f05_03(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F05-03",
            Tier.TIER1,
            [FeatureId.F5],
            "Large 50MP photo triggers tiled decode & renders center zoom",
            required_samples=("IMG_20261123_50MP_EXIF_THUMB.jpg",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        prepare_and_open_sample(
            ctx,
            "IMG_20261123_50MP_EXIF_THUMB.jpg",
            clear_logs=True,
            wait_s=12.0,
            artifacts=artifacts,
            artifact_prefix="T1-F05-03",
        )
        _double_tap_center(ctx)
        time.sleep(1.2)
        shot = save_screenshot_artifact(ctx, "T1-F05-03_zoomed.png", artifacts)
        stats = ctx.probe.roi_stats(shot)
        check_true(stats["std_luma"] > 5.0, f"Zoomed 50MP screenshot appears blank: std_luma={stats['std_luma']:.2f}")
        logs = read_combined_logs(ctx)
        check_true("[Tile] attach" in logs, "Missing [Tile] attach for 50MP photo")
        check_true("[Tile] drawn" in logs, "Missing [Tile] drawn after zooming 50MP photo")
        assert_process_alive_and_clean(ctx, logs)
        return (f"50MP tiled decode attached & drawn (std_luma={stats['std_luma']:.2f})", {"roi_stats": stats})

    return run_guarded(
        ctx,
        "T1-F05-03",
        Tier.TIER1,
        [FeatureId.F5],
        "Large 50MP photo triggers tiled decode & renders center zoom",
        _run,
    )


@register_case(
    case_id="T1-F05-04",
    tier=Tier.TIER1,
    features=[FeatureId.F5],
    title="Large 5000x5000 (25MP) triggers tiled decode & tile draw on zoom",
)
def t1_f05_04(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F05-04",
            Tier.TIER1,
            [FeatureId.F5],
            "Large 5000x5000 (25MP) triggers tiled decode & tile draw on zoom",
            required_samples=("tile_5000x5000_above.jpg",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        prepare_and_open_sample(
            ctx,
            "tile_5000x5000_above.jpg",
            clear_logs=True,
            wait_s=10.0,
            artifacts=artifacts,
            artifact_prefix="T1-F05-04",
        )
        _double_tap_center(ctx)
        time.sleep(1.2)
        shot = save_screenshot_artifact(ctx, "T1-F05-04_zoomed.png", artifacts)
        stats = ctx.probe.roi_stats(shot)
        check_true(stats["std_luma"] > 5.0, f"Zoomed 5000x5000 blank: std_luma={stats['std_luma']:.2f}")
        logs = read_combined_logs(ctx)
        check_true("[Tile] attach" in logs and "5000x5000" in logs, "Missing [Tile] attach for 5000x5000")
        check_true("[Tile] drawn" in logs, "Missing [Tile] drawn on zoomed 5000x5000")
        assert_process_alive_and_clean(ctx, logs)
        return ("5000x5000 tiled decode attached & drawn", {"roi_stats": stats})

    return run_guarded(
        ctx,
        "T1-F05-04",
        Tier.TIER1,
        [FeatureId.F5],
        "Large 5000x5000 (25MP) triggers tiled decode & tile draw on zoom",
        _run,
    )


@register_case(
    case_id="T1-F05-05",
    tier=Tier.TIER1,
    features=[FeatureId.F5],
    title="Closing tiled viewer cleanly closes TileDecoder",
)
def t1_f05_05(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F05-05",
            Tier.TIER1,
            [FeatureId.F5],
            "Closing tiled viewer cleanly closes TileDecoder",
            required_samples=("tile_5000x5000_above.jpg",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        prepare_and_open_sample(
            ctx,
            "tile_5000x5000_above.jpg",
            clear_logs=True,
            wait_s=10.0,
            artifacts=artifacts,
            artifact_prefix="T1-F05-05",
        )
        logs_open = read_combined_logs(ctx)
        check_true("[Tile] attach" in logs_open, "Expected [Tile] attach before closing viewer")
        adb.press_back()
        time.sleep(1.0)
        logs_close = read_combined_logs(ctx)
        check_true("[Tile] closed" in logs_close, "Expected [Tile] closed after pressing Back")
        assert_process_alive_and_clean(ctx, logs_close)
        return ("TileDecoder closed cleanly on Back", {"closed_logged": True})

    return run_guarded(
        ctx, "T1-F05-05", Tier.TIER1, [FeatureId.F5], "Closing tiled viewer cleanly closes TileDecoder", _run
    )


# ============================================================================
# F6: R2 JPG Motion Photo detection & playback
# ============================================================================


@register_case(
    case_id="T1-F06-01",
    tier=Tier.TIER1,
    features=[FeatureId.F6],
    title="14-jpg实况.jpg (3072x4096) detected as Motion Photo",
)
def t1_f06_01(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F06-01",
            Tier.TIER1,
            [FeatureId.F6],
            "14-jpg实况.jpg (3072x4096) detected as Motion Photo",
            required_samples=("14-jpg实况.jpg",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        xml, _, _ = prepare_and_open_sample(
            ctx, "14-jpg实况.jpg", clear_logs=True, settle_s=1.5, artifacts=artifacts, artifact_prefix="T1-F06-01"
        )
        xml = reveal_viewer_chrome(ctx, xml)
        play_btn = find_first_desc(adb, xml, sel.play_motion_descs)
        check_true(play_btn is not None, f"Dock missing Motion Photo button {sel.play_motion_descs}")
        logs = read_combined_logs(ctx)
        check_true("实况照片：检测到内嵌视频" in logs, "Logcat missing Motion Photo detection entry")
        fail_if("tiled=true" in logs, "3072x4096 Motion Photo should have tiled=false")
        assert_process_alive_and_clean(ctx, logs)
        return ("14-jpg实况.jpg detected as Motion Photo with Dock button", {"motion_button": play_btn.content_desc})

    return run_guarded(
        ctx, "T1-F06-01", Tier.TIER1, [FeatureId.F6], "14-jpg实况.jpg (3072x4096) detected as Motion Photo", _run
    )


@register_case(
    case_id="T1-F06-02",
    tier=Tier.TIER1,
    features=[FeatureId.F6],
    title="Tapping 播放动态照片 plays embedded MP4 with pixel motion",
)
def t1_f06_02(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F06-02",
            Tier.TIER1,
            [FeatureId.F6],
            "Tapping 播放动态照片 plays embedded MP4 with pixel motion",
            required_samples=("14-jpg实况.jpg",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        xml, _, _ = prepare_and_open_sample(
            ctx, "14-jpg实况.jpg", clear_logs=True, settle_s=1.5, artifacts=artifacts, artifact_prefix="T1-F06-02"
        )
        xml = reveal_viewer_chrome(ctx, xml)
        play_btn = find_first_desc(adb, xml, sel.play_motion_descs)
        check_true(play_btn is not None, "Dock missing '播放动态照片' button")

        frames_dir = ctx.artifact_path("T1-F06-02_motion_frames")
        frames = adb.record_video_frames(
            duration_s=2.5,
            out_dir=frames_dir,
            fps=10,
            trigger_fn=lambda: adb.tap_node(play_btn),
        )
        artifacts.extend(str(p) for p in frames[:4])
        motion = ctx.probe.detect_animation_motion(frames, pair_mae_threshold=1.5, min_moving_pairs=2)
        check_true(motion["passed"], f"Motion Photo playback showed insufficient pixel motion: {motion}")
        logs = read_combined_logs(ctx)
        check_true(
            "实况照片：抽出视频" in logs or "流式抽出视频" in logs,
            "Expected Motion Photo extraction log",
        )
        assert_process_alive_and_clean(ctx, logs)
        return (f"Motion Photo played cleanly (moving_pairs={motion['moving_pairs']})", {"motion": motion})

    return run_guarded(
        ctx,
        "T1-F06-02",
        Tier.TIER1,
        [FeatureId.F6],
        "Tapping 播放动态照片 plays embedded MP4 with pixel motion",
        _run,
    )


@register_case(
    case_id="T1-F06-03",
    tier=Tier.TIER1,
    features=[FeatureId.F6],
    title="Motion Photo MetadataSheet shows 实况视频 section",
)
def t1_f06_03(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F06-03",
            Tier.TIER1,
            [FeatureId.F6],
            "Motion Photo MetadataSheet shows 实况视频 section",
            required_samples=("14-jpg实况.jpg",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        prepare_and_open_sample(
            ctx, "14-jpg实况.jpg", clear_logs=True, settle_s=1.5, artifacts=artifacts, artifact_prefix="T1-F06-03"
        )
        rows, raw_texts, _ = open_more_info_sheet(ctx, "T1-F06-03", artifacts, scroll_passes=2)
        check_true("实况视频" in raw_texts, f"Expected '实况视频' section in MetadataSheet, got texts={raw_texts}")
        has_video_meta = any(k in rows for k in ("编码", "尺寸", "时长", "内嵌大小"))
        check_true(has_video_meta, f"Expected embedded video rows in MetadataSheet, got rows={rows}")
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return ("MetadataSheet displays 实况视频 section with video info", {"rows": rows})

    return run_guarded(
        ctx, "T1-F06-03", Tier.TIER1, [FeatureId.F6], "Motion Photo MetadataSheet shows 实况视频 section", _run
    )


@register_case(
    case_id="T1-F06-04",
    tier=Tier.TIER1,
    features=[FeatureId.F6],
    title="Motion Photo detection persists across DecodeCache revisit",
)
def t1_f06_04(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F06-04",
            Tier.TIER1,
            [FeatureId.F6],
            "Motion Photo detection persists across DecodeCache revisit",
            required_samples=("14-jpg实况.jpg",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        sample = ctx.fixtures.get_sample_path("14-jpg实况.jpg")
        adb.push_and_scan_media(sample)

        # First open via Timeline or ACTION_VIEW, then Back, then reopen
        adb.launch_app(ctx.pkg, wait=True)
        dismiss_permission_if_present(ctx)

        xml1, _, _ = prepare_and_open_sample(
            ctx, "14-jpg实况.jpg", clear_logs=True, settle_s=1.5, artifacts=artifacts, artifact_prefix="T1-F06-04_1"
        )
        xml1 = reveal_viewer_chrome(ctx, xml1)
        check_true(
            find_first_desc(adb, xml1, sel.play_motion_descs) is not None,
            "First open missing '播放动态照片'",
        )
        adb.press_back()
        time.sleep(0.5)

        # Reopen from Timeline top-left cell or ACTION_VIEW within same process session (DecodeCache hit)
        adb.clear_logcat()
        cur_xml = adb.dump_ui_xml()
        rows = adb.find_nodes(cur_xml, desc_regex=r"^" + sel.timeline_row_desc_prefix, bounds_filter=NON_EMPTY_BOUNDS)
        if rows:
            rx1, ry1, rx2, ry2 = rows[0].bounds
            adb.tap_xy(rx1 + (rx2 - rx1) // 8, (ry1 + ry2) // 2)
            time.sleep(1.2)
            xml2 = adb.dump_ui_xml()
        else:
            xml2, _, _ = prepare_and_open_sample(
                ctx, "14-jpg实况.jpg", clear_logs=False, settle_s=1.2, artifacts=artifacts, artifact_prefix="T1-F06-04_2"
            )
        xml2 = reveal_viewer_chrome(ctx, xml2)
        save_xml_artifact(ctx, "T1-F06-04_reopen.xml", xml2, artifacts)
        play_btn2 = find_first_desc(adb, xml2, sel.play_motion_descs)
        check_true(play_btn2 is not None, "Second open lost '播放动态照片' button on DecodeCache revisit")
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return ("Motion Photo Dock button preserved across revisit", {"reopen_button": play_btn2.content_desc})

    return run_guarded(
        ctx,
        "T1-F06-04",
        Tier.TIER1,
        [FeatureId.F6],
        "Motion Photo detection persists across DecodeCache revisit",
        _run,
    )


@register_case(
    case_id="T1-F06-05",
    tier=Tier.TIER1,
    features=[FeatureId.F6],
    title="Motion Photo still works when fullResolution=ON",
)
def t1_f06_05(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F06-05",
            Tier.TIER1,
            [FeatureId.F6],
            "Motion Photo still works when fullResolution=ON",
            required_samples=("14-jpg实况.jpg",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        set_settings_switch(ctx, "T1-F06-05", artifacts, "全分辨率解码（更吃内存）", True)
        try:
            xml, _, _ = prepare_and_open_sample(
                ctx, "14-jpg实况.jpg", clear_logs=True, settle_s=1.5, artifacts=artifacts, artifact_prefix="T1-F06-05"
            )
            xml = reveal_viewer_chrome(ctx, xml)
            play_btn = find_first_desc(adb, xml, sel.play_motion_descs)
            check_true(play_btn is not None, "Motion Photo button missing when fullResolution=ON")
            logs = read_combined_logs(ctx)
            check_true("实况照片：检测到内嵌视频" in logs, "Motion Photo detection missing when fullResolution=ON")
            assert_process_alive_and_clean(ctx, logs)
            return ("Motion Photo recognized with fullResolution=ON", {"motion_button": play_btn.content_desc})
        finally:
            set_settings_switch(ctx, "T1-F06-05_restore", artifacts, "全分辨率解码（更吃内存）", False)

    return run_guarded(
        ctx, "T1-F06-05", Tier.TIER1, [FeatureId.F6], "Motion Photo still works when fullResolution=ON", _run
    )
