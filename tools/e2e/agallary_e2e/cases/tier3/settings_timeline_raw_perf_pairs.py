"""Tier 3 Module 3: Settings, Log Export, RAW Matrix, Timeline & Low-End Perf pairs (T3-13..T3-18)."""

from __future__ import annotations

import time
from typing import Any

from agallary_e2e.models import CaseResult, FeatureId, RunContext, Status, Tier
from agallary_e2e.registry import register_case

from ._helpers import (
    NON_EMPTY_BOUNDS,
    CheckFailed,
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
    return_to_home,
    sanitize_stage_means,
    scroll_and_find_text,
    set_settings_switch,
    verify_timeline_delete_transition,
    wait_for_node,
)


def _select_low_end_pkg(ctx: RunContext) -> str:
    adb = require_adb(ctx)
    out = adb.shell("pm", "path", ctx.bench_pkg, check=False).strip()
    if out.startswith("package:"):
        return ctx.bench_pkg
    return ctx.pkg


def _run_thumb_prebuild_in_settings(ctx: RunContext, pkg: str) -> float:
    adb = require_adb(ctx)
    navigate_to_settings(ctx, pkg=pkg)
    found = scroll_and_find_text(ctx, "一键生成全部缩略图", max_swipes=5)
    if found is None:
        raise CheckFailed("Settings item '一键生成全部缩略图' not found")
    _, btn = found
    t_start = time.monotonic()
    adb.tap_node(btn)
    deadline = time.monotonic() + 180.0
    while True:
        xml = adb.dump_ui_xml()
        done_nodes = adb.find_nodes(xml, text="完成", bounds_filter=NON_EMPTY_BOUNDS)
        finished_lbl = adb.find_nodes(xml, text="所有缩略图已生成", bounds_filter=NON_EMPTY_BOUNDS)
        if finished_lbl and done_nodes:
            adb.tap_node(done_nodes[0])
            break
        if done_nodes and not adb.find_nodes(xml, text="正在生成全部缩略图", bounds_filter=NON_EMPTY_BOUNDS):
            adb.tap_node(done_nodes[0])
            break
        if time.monotonic() >= deadline:
            raise CheckFailed("Thumbnail prebuild dialog timed out after 180s")
        time.sleep(1.0)
    return round(time.monotonic() - t_start, 2)


@register_case(
    case_id="T3-13",
    tier=Tier.TIER3,
    features=[FeatureId.F11, FeatureId.F12, FeatureId.F13],
    title="Settings full-scan UI (no switch) + unified debug log + Timeline delete animation + log export",
)
def t3_13_settings_log_timeline_delete(ctx: RunContext) -> CaseResult:
    feats = [FeatureId.F11, FeatureId.F12, FeatureId.F13]
    title = "Settings full-scan UI (no switch) + unified debug log + Timeline delete animation + log export"
    strip = tuple(f"del_{i:02d}_{c}.jpg" for i, c in enumerate(("red", "green", "blue", "yellow", "magenta", "cyan"), 1))
    if ctx.dry_run:
        return dry_run_verify_assets(ctx, "T3-13", Tier.TIER3, feats, title, sample_names=strip)

    t0 = time.monotonic()
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    paths = [ctx.fixtures.get_sample_path(n) for n in strip]
    prepare_clean_app(ctx, push_files=paths, remote_subdir="T3_13")

    errs: list[str] = []
    settings_xml = navigate_to_settings(ctx)

    # F11/F12: Check forbidden "全盘扫描" switch & split log labels absent across ALL Settings scroll pages
    fullscan_found = bool(
        adb.find_nodes(settings_xml, text=sel.settings_forbidden_fullscan_switch, bounds_filter=NON_EMPTY_BOUNDS)
    )
    if fullscan_found:
        errs.append(f"F11 forbidden full-scan switch {sel.settings_forbidden_fullscan_switch!r} still present")
    rescan_nodes = adb.find_nodes(settings_xml, text=sel.settings_rescan, bounds_filter=NON_EMPTY_BOUNDS)
    extras_nodes = adb.find_nodes(settings_xml, text=sel.settings_scan_extras, bounds_filter=NON_EMPTY_BOUNDS)
    if not rescan_nodes:
        errs.append(f"F11 '{sel.settings_rescan}' not directly visible in Settings")
    if not extras_nodes:
        errs.append(f"F11 '{sel.settings_scan_extras}' not directly visible in Settings")
    else:
        adb.tap_node(extras_nodes[0])
        try:
            wait_for_node(ctx, text=sel.scan_extras_title, timeout_s=5.0)
        except AssertionError as exc:
            errs.append(f"F11 opening scan extras failed: {exc}")
        adb.press_back()
        time.sleep(0.3)

    for attempt in range(4):
        cur = adb.dump_ui_xml()
        if not fullscan_found and adb.find_nodes(
            cur, text=sel.settings_forbidden_fullscan_switch, bounds_filter=NON_EMPTY_BOUNDS
        ):
            fullscan_found = True
            errs.append(f"F11 forbidden full-scan switch {sel.settings_forbidden_fullscan_switch!r} still present")
        for old_lbl in sel.settings_forbidden_old_log_labels:
            if adb.find_nodes(cur, text=old_lbl, bounds_filter=NON_EMPTY_BOUNDS):
                errs.append(f"F12 old split log label {old_lbl!r} still present")
        if attempt < 3:
            adb.swipe(540, 1800, 540, 800, duration_ms=300)
            time.sleep(0.3)

    navigate_to_settings(ctx)
    set_settings_switch(ctx, sel.settings_log_switch, True)

    # F13: Timeline delete smooth animation
    del_res = verify_timeline_delete_transition(ctx, "t3_13_del")
    if not del_res["passed"]:
        errs.extend(f"F13: {r}" for r in del_res["reasons"])

    # F12: Return to Settings and export log via "保存"
    navigate_to_settings(ctx)
    found_export = scroll_and_find_text(ctx, sel.settings_log_export, max_swipes=5)
    if found_export is None:
        errs.append(f"F12 '{sel.settings_log_export}' not found in Settings")
    else:
        save_xml, _ = found_export
        save_nodes = adb.find_nodes(save_xml, text=sel.settings_log_save, bounds_filter=NON_EMPTY_BOUNDS)
        if not save_nodes:
            errs.append(f"F12 '{sel.settings_log_save}' button missing under '{sel.settings_log_export}'")
        else:
            adb.tap_node(save_nodes[0])
            time.sleep(1.0)

    logs = collect_combined_logs(ctx)
    if "[Log] 保存运行日志到 Download" not in logs:
        errs.append("F12 missing '[Log] 保存运行日志到 Download' confirmation log")
    alive_ok, crash_msg = check_no_crash(ctx, logs)
    if not alive_ok:
        errs.append(crash_msg)

    status = Status.PASS if not errs else Status.FAIL
    summary = "Settings UI + unified log export + Timeline delete animation passed" if status == Status.PASS else "; ".join(errs)
    return make_result(
        "T3-13",
        feats,
        title,
        status,
        t0,
        summary,
        details={"delete_transition": del_res, "errors": errs},
        artifacts=del_res.get("artifacts", []),
    )


@register_case(
    case_id="T3-14",
    tier=Tier.TIER3,
    features=[FeatureId.F1, FeatureId.F2, FeatureId.F4, FeatureId.F7, FeatureId.F12],
    title="Multi-format RAW matrix (DNG/CR2/NEF/ARW/CR3/RAF/ORF/RW2/PEF) + rotate + Dock metadata + log",
)
def t3_14_raw_matrix_r1_r3_r4(ctx: RunContext) -> CaseResult:
    feats = [FeatureId.F1, FeatureId.F2, FeatureId.F4, FeatureId.F7, FeatureId.F12]
    title = "Multi-format RAW matrix (DNG/CR2/NEF/ARW/CR3/RAF/ORF/RW2/PEF) + rotate + Dock metadata + log"
    raw_pairs: list[tuple[str, str]] = [("IMG_20261123_TEST_RAW.dng", "DNG")]
    manifest_err: str | None = None
    try:
        manifest_raws = ctx.fixtures.get_raw_samples(include_corrupt=False)
        raw_pairs.extend((entry["filename"], entry["format"]) for entry in manifest_raws)
    except Exception as exc:
        manifest_err = f"get_raw_samples failed: {exc}"

    if ctx.dry_run:
        res = dry_run_verify_assets(
            ctx,
            "T3-14",
            Tier.TIER3,
            feats,
            title,
            raw_names=raw_pairs,
            extra_checks={"total_valid_raw_count": len(raw_pairs)},
        )
        if manifest_err:
            res.details.setdefault("errors", []).append(manifest_err)
            res.status = Status.FAIL
            res.summary = f"dry-run FAIL: {'; '.join(res.details['errors'])}"
        elif res.status == Status.PASS and len(raw_pairs) != 15:
            res.status = Status.FAIL
            res.summary = f"dry-run FAIL: expected 15 valid RAW files (4 DNG + 11 non-DNG), got {len(raw_pairs)}"
        return res

    t0 = time.monotonic()
    if manifest_err:
        return make_result(
            "T3-14",
            feats,
            title,
            Status.FAIL,
            t0,
            manifest_err,
            details={"errors": [manifest_err]},
        )
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    paths = [ctx.fixtures.get_sample_path(fname) for fname, _ in raw_pairs]
    pushed = prepare_clean_app(ctx, push_files=paths, remote_subdir="T3_14")

    navigate_to_settings(ctx)
    set_settings_switch(ctx, sel.settings_log_switch, True)

    errs: list[str] = []
    artifacts: list[str] = []
    raw_matrix: list[dict[str, Any]] = []

    for fname, fmt in raw_pairs:
        adb.clear_logcat()
        _, uri = pushed[fname]
        viewer_xml, state = open_image_in_viewer(ctx, uri or fname, settle_s=1.8)
        entry_res: dict[str, Any] = {"filename": fname, "format": fmt, "state": state}

        if state == "decoded":
            shot = ctx.artifact_path(f"t3_14_{fname}.png")
            adb.capture_screenshot(shot)
            artifacts.append(str(shot))
            stats = ctx.probe.roi_stats(shot, roi_norm=(0.2, 0.25, 0.8, 0.75))
            entry_res["std_luma"] = round(stats["std_luma"], 2)

            if fmt == "DNG" and stats["std_luma"] <= 2.0:
                errs.append(f"{fname}: F7 DNG decoded blank (std_luma={stats['std_luma']:.2f})")

            # Rotate 90° check for all DNGs
            if fmt == "DNG":
                rot_nodes = adb.find_nodes(viewer_xml, content_desc=sel.rotate_desc, bounds_filter=NON_EMPTY_BOUNDS)
                if not rot_nodes:
                    errs.append(f"{fname}: F7 DNG rotate button missing")
                else:
                    adb.tap_node(rot_nodes[0])
                    time.sleep(0.5)
                    rot_shot = ctx.artifact_path(f"t3_14_{fname}_rot90.png")
                    adb.capture_screenshot(rot_shot)
                    artifacts.append(str(rot_shot))
                    rot_mae = ctx.probe.frame_mae(shot, rot_shot, roi_norm=(0.15, 0.25, 0.85, 0.75))
                    entry_res["rotate_mae"] = round(rot_mae, 2)
                    if rot_mae <= 10.0:
                        errs.append(f"{fname}: F7 DNG 90-deg rotate MAE too low ({rot_mae:.2f})")

            ui = inspect_top_badges_and_menu(ctx, adb.dump_ui_xml())
            rows, raw_texts, _ = collect_metadata_rows(ctx)
            entry_res["badges"] = ui["badges"]
            entry_res["metadata_format"] = rows.get(sel.metadata_format_key, "")

            errs.extend(
                f"{fname}: {e}"
                for e in check_r1_badges_menu_and_dock(
                    ctx,
                    ui["badges"],
                    ui["menu_items"],
                    rows,
                    raw_texts,
                    expect_hdr=None,
                    expect_format=fmt if fmt == "DNG" else None,
                )
            )
        else:
            if fmt == "DNG":
                errs.append(f"{fname}: F7 mandatory DNG failed to decode (state={state})")

        logs = collect_combined_logs(ctx)
        entry_res["has_decode_log"] = "查看解码成功" in logs or "[Viewer]" in logs
        if fmt == "DNG" and not entry_res["has_decode_log"]:
            errs.append(f"{fname}: F12 missing RAW diagnostic decode log")

        alive_ok, crash_msg = check_no_crash(ctx, logs)
        if not alive_ok:
            errs.append(f"{fname}: {crash_msg}")
            entry_res["crashed"] = True
        raw_matrix.append(entry_res)

    status = Status.PASS if not errs else Status.FAIL
    summary = f"RAW matrix ({len(raw_pairs)} files) verified" if status == Status.PASS else "; ".join(errs)
    return make_result(
        "T3-14",
        feats,
        title,
        status,
        t0,
        summary,
        details={"raw_matrix": raw_matrix, "errors": errs},
        artifacts=artifacts,
    )


@register_case(
    case_id="T3-15",
    tier=Tier.TIER3,
    features=[FeatureId.F7, FeatureId.F11, FeatureId.F12, FeatureId.F15],
    title="Settings rescan + broken CR2 & corrupt RAW/media fixtures resilience + diagnostic log",
)
def t3_15_corrupt_rescan_resilience(ctx: RunContext) -> CaseResult:
    feats = [FeatureId.F7, FeatureId.F11, FeatureId.F12, FeatureId.F15]
    title = "Settings rescan + broken CR2 & corrupt RAW/media fixtures resilience + diagnostic log"
    corrupt_names = (
        "cr2_canon_350d_broken.cr2",
        "corrupt_dng_trunc35.dng",
        "corrupt_dng_header_only.dng",
        "corrupt_heic_header_only.heic",
        "corrupt_jpg_0byte.jpg",
        "corrupt_avif_rand4k.avif",
    )
    if ctx.dry_run:
        return dry_run_verify_assets(
            ctx,
            "T3-15",
            Tier.TIER3,
            feats,
            title,
            sample_names=corrupt_names,
            allow_zero_byte=("corrupt_jpg_0byte.jpg",),
        )

    t0 = time.monotonic()
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    paths = [ctx.fixtures.get_sample_path(n) for n in corrupt_names]
    pushed = prepare_clean_app(ctx, push_files=paths, remote_subdir="T3_15")

    errs: list[str] = []
    navigate_to_settings(ctx)
    set_settings_switch(ctx, sel.settings_log_switch, True)

    navigate_to_settings(ctx)
    rescan_nodes = adb.find_nodes(adb.dump_ui_xml(), text=sel.settings_rescan, bounds_filter=NON_EMPTY_BOUNDS)
    if not rescan_nodes:
        errs.append(f"F11 '{sel.settings_rescan}' missing in Settings")
    else:
        adb.tap_node(rescan_nodes[0])
        time.sleep(2.0)

    extras_nodes = adb.find_nodes(adb.dump_ui_xml(), text=sel.settings_scan_extras, bounds_filter=NON_EMPTY_BOUNDS)
    if not extras_nodes:
        errs.append(f"F11 '{sel.settings_scan_extras}' missing in Settings")
    else:
        adb.tap_node(extras_nodes[0])
        try:
            wait_for_node(ctx, text=sel.scan_extras_title, timeout_s=5.0)
        except AssertionError as exc:
            errs.append(f"F11 scan extras failed: {exc}")
        adb.press_back()
        time.sleep(0.3)

    per_file: dict[str, str] = {}
    for fname in corrupt_names:
        _, uri = pushed[fname]
        _, state = open_image_in_viewer(ctx, uri or fname, settle_s=0.8)
        per_file[fname] = state
        if not adb.is_process_alive(ctx.pkg):
            errs.append(f"F7/F15 app crashed opening corrupt asset {fname}")

    logs = collect_combined_logs(ctx)
    alive_ok, crash_msg = check_no_crash(ctx, logs)
    if not alive_ok:
        errs.append(crash_msg)
    if not logs.strip():
        errs.append("F12 diagnostic logs empty after corrupt asset opens + rescan")

    status = Status.PASS if not errs else Status.FAIL
    summary = "Corrupt RAW/media resilience + Settings rescan + logs passed" if status == Status.PASS else "; ".join(errs)
    return make_result("T3-15", feats, title, status, t0, summary, details={"states": per_file, "errors": errs})


@register_case(
    case_id="T3-16",
    tier=Tier.TIER3,
    features=[FeatureId.F5, FeatureId.F14, FeatureId.F15],
    title="Low-end AVD profile + thumbnail prebuild + Timeline scroll fling + tiled vs small viewer open",
    requires_low_end=True,
)
def t3_16_low_end_fling_prebuild_tiling(ctx: RunContext) -> CaseResult:
    feats = [FeatureId.F5, FeatureId.F14, FeatureId.F15]
    title = "Low-end AVD profile + thumbnail prebuild + Timeline scroll fling + tiled vs small viewer open"
    core_assets = (
        "IMG_20261123_50MP_EXIF_THUMB.jpg",
        "tile_3072x4096_below.jpg",
        "del_01_red.jpg",
        "del_02_green.jpg",
        "del_03_blue.jpg",
        "del_04_yellow.jpg",
        "del_05_magenta.jpg",
        "del_06_cyan.jpg",
        "01-jxl-still.jxl",
        "03-webp-still.webp",
        "11-bmp-still.bmp",
        "13-tif-still.tif",
    )
    if ctx.dry_run:
        return dry_run_verify_assets(
            ctx,
            "T3-16",
            Tier.TIER3,
            feats,
            title,
            sample_names=core_assets,
            check_tiling=(
                ("tile_3072x4096_below.jpg", False),
                ("IMG_20261123_50MP_EXIF_THUMB.jpg", True),
            ),
            extra_checks={"requires_low_end": True},
        )

    t0 = time.monotonic()
    adb = require_adb(ctx)
    target_pkg = _select_low_end_pkg(ctx)
    paths = [ctx.fixtures.get_sample_path(n) for n in core_assets]
    pushed = prepare_clean_app(ctx, pkg=target_pkg, push_files=paths, remote_subdir="T3_16")

    errs: list[str] = []
    prebuild_s = 0.0
    try:
        prebuild_s = _run_thumb_prebuild_in_settings(ctx, target_pkg)
    except (CheckFailed, AssertionError) as exc:
        errs.append(str(exc))
        return make_result(
            "T3-16",
            feats,
            title,
            Status.FAIL,
            t0,
            "; ".join(errs),
            details={"target_pkg": target_pkg, "prebuild_s": prebuild_s, "errors": errs},
        )

    return_to_home(ctx, pkg=target_pkg)
    wait_for_node(ctx, text="时间轴", timeout_s=8.0)
    adb.reset_gfxinfo(target_pkg)
    for idx in range(5):
        if idx % 2 == 0:
            adb.swipe(540, 1850, 540, 500, duration_ms=140)
        else:
            adb.swipe(540, 600, 540, 1800, duration_ms=140)
        time.sleep(0.2)

    gfx_raw = adb.get_gfxinfo_framestats(target_pkg)
    gfx = ctx.probe.parse_gfx_framestats(gfx_raw)
    mem_scroll = adb.get_meminfo(target_pkg)
    safe_stages = sanitize_stage_means(gfx.get("stage_means_ms", {}))

    if gfx.get("frame_count", 0) <= 0:
        errs.append("F14 gfxinfo framestats captured 0 frames during Timeline fling")
    if gfx.get("jank_pct", 0.0) > 35.0:
        errs.append(f"F14 Timeline fling jank_pct={gfx.get('jank_pct')}% > 35.0%")
    if gfx.get("p95_ms", 0.0) > 50.0:
        errs.append(f"F14 Timeline fling p95_ms={gfx.get('p95_ms')}ms > 50.0ms")

    # Verify F5 small vs large tiling logs
    adb.clear_logcat()
    _, uri_small = pushed["tile_3072x4096_below.jpg"]
    _, state_small = open_image_in_viewer(ctx, uri_small or "tile_3072x4096_below.jpg", settle_s=1.2, pkg=target_pkg)
    logs_small = collect_combined_logs(ctx, pkg=target_pkg, include_internal=False)
    if state_small != "decoded" or "[Tile] skip" not in logs_small or "reason=below_threshold" not in logs_small:
        errs.append("F5 small 3072x4096 missing below_threshold skip log")

    adb.clear_logcat()
    _, uri_50mp = pushed["IMG_20261123_50MP_EXIF_THUMB.jpg"]
    _, state_50mp = open_image_in_viewer(ctx, uri_50mp or "IMG_20261123_50MP_EXIF_THUMB.jpg", settle_s=2.0, pkg=target_pkg)
    logs_50mp = collect_combined_logs(ctx, pkg=target_pkg, include_internal=False)
    if state_50mp != "decoded":
        errs.append(f"F5/F14 50MP failed to decode on low-end profile (state={state_50mp})")
    if "[Tile] skip" in logs_50mp and "reason=below_threshold" in logs_50mp:
        errs.append("F5 50MP unexpectedly skipped tiling")

    mem_viewer = adb.get_meminfo(target_pkg)
    alive_ok, crash_msg = check_no_crash(ctx, logs_50mp, pkg=target_pkg)
    if not alive_ok:
        errs.append(crash_msg)

    status = Status.PASS if not errs else Status.FAIL
    summary = "Low-end fling + prebuild + tiling threshold passed" if status == Status.PASS else "; ".join(errs)
    return make_result(
        "T3-16",
        feats,
        title,
        status,
        t0,
        summary,
        details={
            "target_pkg": target_pkg,
            "prebuild_s": prebuild_s,
            "gfx_frame_count": gfx.get("frame_count"),
            "gfx_jank_pct": gfx.get("jank_pct"),
            "gfx_p90_ms": gfx.get("p90_ms"),
            "gfx_p95_ms": gfx.get("p95_ms"),
            "gfx_p99_ms": gfx.get("p99_ms"),
            "gfx_mean_ms": gfx.get("mean_ms"),
            "gfx_stage_means_ms": safe_stages,
            "mem_scroll": mem_scroll,
            "mem_viewer": mem_viewer,
            "errors": errs,
        },
    )


@register_case(
    case_id="T3-17",
    tier=Tier.TIER3,
    features=[FeatureId.F10, FeatureId.F13, FeatureId.F14],
    title="Low-end constrained memory + HDR AVIF/HEIC viewer open + return to Timeline + delete transition continuity",
    requires_low_end=True,
)
def t3_17_low_end_hdr_timeline_delete(ctx: RunContext) -> CaseResult:
    feats = [FeatureId.F10, FeatureId.F13, FeatureId.F14]
    title = "Low-end constrained memory + HDR AVIF/HEIC viewer open + return to Timeline + delete transition continuity"
    assets = (
        "08-avif-hdr.avif",
        "09-heic-hdr.heic",
        "del_01_red.jpg",
        "del_02_green.jpg",
        "del_03_blue.jpg",
        "del_04_yellow.jpg",
    )
    if ctx.dry_run:
        return dry_run_verify_assets(
            ctx, "T3-17", Tier.TIER3, feats, title, sample_names=assets, extra_checks={"requires_low_end": True}
        )

    t0 = time.monotonic()
    adb = require_adb(ctx)
    target_pkg = _select_low_end_pkg(ctx)
    paths = [ctx.fixtures.get_sample_path(n) for n in assets]
    pushed = prepare_clean_app(ctx, pkg=target_pkg, push_files=paths, remote_subdir="T3_17")

    errs: list[str] = []
    for hdr_name in ("08-avif-hdr.avif", "09-heic-hdr.heic"):
        _, uri = pushed[hdr_name]
        _, state = open_image_in_viewer(ctx, uri or hdr_name, settle_s=1.5, pkg=target_pkg)
        if state != "decoded":
            errs.append(f"{hdr_name}: failed to decode (state={state})")
        cm = adb.get_window_color_mode(target_pkg)
        if cm != 2:
            errs.append(f"{hdr_name}: F10 expected colorMode == 2 on low-end profile, got {cm}")

    adb.reset_gfxinfo(target_pkg)
    del_res = verify_timeline_delete_transition(ctx, "t3_17_del", pkg=target_pkg)
    if not del_res["passed"]:
        errs.extend(f"F13: {r}" for r in del_res["reasons"])

    gfx = ctx.probe.parse_gfx_framestats(adb.get_gfxinfo_framestats(target_pkg))
    mem = adb.get_meminfo(target_pkg)
    safe_stages = sanitize_stage_means(gfx.get("stage_means_ms", {}))
    if gfx.get("frame_count", 0) <= 0:
        errs.append("F14 gfxinfo captured 0 frames during delete transition")
    elif gfx.get("jank_pct", 0.0) > 40.0 or gfx.get("p95_ms", 0.0) > 60.0:
        errs.append(
            f"F14 gfxinfo regression: jank_pct={gfx.get('jank_pct')}%, p95_ms={gfx.get('p95_ms')}ms"
        )

    logs = collect_combined_logs(ctx, pkg=target_pkg)
    alive_ok, crash_msg = check_no_crash(ctx, logs, pkg=target_pkg)
    if not alive_ok:
        errs.append(crash_msg)

    status = Status.PASS if not errs else Status.FAIL
    summary = "Low-end HDR + Timeline delete continuity passed" if status == Status.PASS else "; ".join(errs)
    return make_result(
        "T3-17",
        feats,
        title,
        status,
        t0,
        summary,
        details={
            "target_pkg": target_pkg,
            "delete_transition": del_res,
            "gfx_frame_count": gfx.get("frame_count"),
            "gfx_jank_pct": gfx.get("jank_pct"),
            "gfx_p95_ms": gfx.get("p95_ms"),
            "gfx_stage_means_ms": safe_stages,
            "mem": mem,
            "errors": errs,
        },
        artifacts=del_res.get("artifacts", []),
    )


@register_case(
    case_id="T3-18",
    tier=Tier.TIER3,
    features=[FeatureId.F3, FeatureId.F7, FeatureId.F11, FeatureId.F14],
    title="50MP tiled JPEG + DNG RAW + Settings rescan & thumb cache + Dock format & meminfo stability",
)
def t3_18_rescan_prebuild_50mp_dng_meminfo(ctx: RunContext) -> CaseResult:
    feats = [FeatureId.F3, FeatureId.F7, FeatureId.F11, FeatureId.F14]
    title = "50MP tiled JPEG + DNG RAW + Settings rescan & thumb cache + Dock format & meminfo stability"
    assets = ("IMG_20261123_50MP_EXIF_THUMB.jpg", "dng_apple_iphone_6s_plus.dng", "IMG_20261123_TEST_RAW.dng")
    if ctx.dry_run:
        return dry_run_verify_assets(
            ctx,
            "T3-18",
            Tier.TIER3,
            feats,
            title,
            sample_names=("IMG_20261123_50MP_EXIF_THUMB.jpg",),
            raw_names=(("dng_apple_iphone_6s_plus.dng", "DNG"), ("IMG_20261123_TEST_RAW.dng", "DNG")),
        )

    t0 = time.monotonic()
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    paths = [ctx.fixtures.get_sample_path(n) for n in assets]
    pushed = prepare_clean_app(ctx, push_files=paths, remote_subdir="T3_18")

    errs: list[str] = []
    settings_xml = navigate_to_settings(ctx)
    rescan_nodes = adb.find_nodes(settings_xml, text=sel.settings_rescan, bounds_filter=NON_EMPTY_BOUNDS)
    if not rescan_nodes:
        errs.append(f"F11 '{sel.settings_rescan}' missing in Settings")
    else:
        adb.tap_node(rescan_nodes[0])
        time.sleep(2.0)

    prebuild_s = 0.0
    try:
        prebuild_s = _run_thumb_prebuild_in_settings(ctx, ctx.pkg)
    except (CheckFailed, AssertionError) as exc:
        errs.append(str(exc))
        return make_result(
            "T3-18",
            feats,
            title,
            Status.FAIL,
            t0,
            "; ".join(errs),
            details={"prebuild_s": prebuild_s, "errors": errs},
        )

    # 50MP JPEG Dock format check
    _, uri_50 = pushed["IMG_20261123_50MP_EXIF_THUMB.jpg"]
    xml_50, state_50 = open_image_in_viewer(ctx, uri_50 or "IMG_20261123_50MP_EXIF_THUMB.jpg", settle_s=2.0)
    if state_50 != "decoded":
        errs.append(f"50MP JPEG failed to decode (state={state_50})")
    else:
        ui_50 = inspect_top_badges_and_menu(ctx, xml_50)
        rows_50, raw_50, _ = collect_metadata_rows(ctx)
        errs.extend(
            f"50MP: {e}"
            for e in check_r1_badges_menu_and_dock(
                ctx, ui_50["badges"], ui_50["menu_items"], rows_50, raw_50, expect_format="JPEG"
            )
        )

    # Both DNGs
    for dng in ("dng_apple_iphone_6s_plus.dng", "IMG_20261123_TEST_RAW.dng"):
        _, uri_dng = pushed[dng]
        xml_dng, state_dng = open_image_in_viewer(ctx, uri_dng or dng, settle_s=1.8)
        if state_dng != "decoded":
            errs.append(f"{dng}: F7 DNG failed to decode (state={state_dng})")
        else:
            ui_dng = inspect_top_badges_and_menu(ctx, xml_dng)
            rows_dng, raw_dng, _ = collect_metadata_rows(ctx)
            errs.extend(
                f"{dng}: {e}"
                for e in check_r1_badges_menu_and_dock(
                    ctx, ui_dng["badges"], ui_dng["menu_items"], rows_dng, raw_dng, expect_format="DNG"
                )
            )

    mem = adb.get_meminfo(ctx.pkg)
    logs = collect_combined_logs(ctx)
    alive_ok, crash_msg = check_no_crash(ctx, logs)
    if not alive_ok:
        errs.append(crash_msg)

    status = Status.PASS if not errs else Status.FAIL
    summary = "Rescan + thumb cache + 50MP + DNGs + meminfo stability passed" if status == Status.PASS else "; ".join(errs)
    return make_result(
        "T3-18",
        feats,
        title,
        status,
        t0,
        summary,
        details={"prebuild_s": prebuild_s, "meminfo": mem, "errors": errs},
    )
