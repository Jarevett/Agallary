"""Tier 3 Module 1: Viewer, Decode, Tiling, Orientation, Format & Motion Photo pairs (T3-01..T3-06)."""

from __future__ import annotations

import time
from typing import Any

from PIL import Image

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
    open_image_in_viewer,
    prepare_clean_app,
    require_adb,
)


@register_case(
    case_id="T3-01",
    tier=Tier.TIER3,
    features=[FeatureId.F1, FeatureId.F2, FeatureId.F3, FeatureId.F4, FeatureId.F5],
    title="50MP tiled JPEG EXIF orientation + badge cleanup + 3-dot speed move + Dock format/desc",
)
def t3_01_50mp_tiled_r1_r2(ctx: RunContext) -> CaseResult:
    feats = [FeatureId.F1, FeatureId.F2, FeatureId.F3, FeatureId.F4, FeatureId.F5]
    title = "50MP tiled JPEG EXIF orientation + badge cleanup + 3-dot speed move + Dock format/desc"
    fname = "IMG_20261123_50MP_EXIF_THUMB.jpg"
    if ctx.dry_run:
        res = dry_run_verify_assets(
            ctx,
            "T3-01",
            Tier.TIER3,
            feats,
            title,
            sample_names=(fname,),
            check_tiling=((fname, True),),
        )
        if res.status == Status.PASS:
            p = ctx.fixtures.get_sample_path(fname)
            with Image.open(p) as im:
                orient = im.getexif().get(0x0112)
                if im.size != (8192, 6144) or orient != 6:
                    res.status = Status.FAIL
                    res.summary = f"dry-run FAIL: expected (8192, 6144) orient=6, got {im.size} orient={orient}"
        return res

    t0 = time.monotonic()
    adb = require_adb(ctx)
    p = ctx.fixtures.get_sample_path(fname)
    pushed = prepare_clean_app(ctx, push_files=[p], remote_subdir="T3_01")
    _, uri = pushed[fname]
    viewer_xml, state = open_image_in_viewer(ctx, uri or fname, settle_s=2.5)
    errs: list[str] = []
    if state != "decoded":
        errs.append(f"Viewer did not decode 50MP JPEG (state={state})")

    ui = inspect_top_badges_and_menu(ctx, viewer_xml)
    rows, raw_texts, info_desc = collect_metadata_rows(ctx)
    logs = collect_combined_logs(ctx)

    errs.extend(
        check_r1_badges_menu_and_dock(
            ctx,
            ui["badges"],
            ui["menu_items"],
            rows,
            raw_texts,
            expect_hdr=False,
            expect_format="JPEG",
        )
    )

    method_txt = rows.get(ctx.config.selectors.metadata_decode_method_key, "") + " " + " ".join(raw_texts)
    if "切块" not in method_txt and "区域" not in method_txt:
        errs.append(f"F4/F5 expected tiled decode method in Dock MetadataSheet, got {rows!r}")
    if "[Tile] skip" in logs and "reason=below_threshold" in logs:
        errs.append("F5 unexpected below_threshold tile skip log for 50MP image")

    alive_ok, crash_msg = check_no_crash(ctx, logs)
    if not alive_ok:
        errs.append(crash_msg)

    status = Status.PASS if not errs else Status.FAIL
    summary = "50MP tiled JPEG passed R1+R2 pairwise checks" if status == Status.PASS else "; ".join(errs)
    return make_result(
        "T3-01",
        feats,
        title,
        status,
        t0,
        summary,
        details={
            "badges": ui["badges"],
            "menu_items": ui["menu_items"],
            "dock_info_desc": info_desc,
            "metadata_rows": rows,
            "errors": errs,
        },
    )


@register_case(
    case_id="T3-02",
    tier=Tier.TIER3,
    features=[FeatureId.F1, FeatureId.F2, FeatureId.F3, FeatureId.F5],
    title="Tiling threshold pair (below vs above) + top-left HDR-only badge + 3-dot cleanup + Dock format",
)
def t3_02_tiling_threshold_r1(ctx: RunContext) -> CaseResult:
    feats = [FeatureId.F1, FeatureId.F2, FeatureId.F3, FeatureId.F5]
    title = "Tiling threshold pair (below vs above) + top-left HDR-only badge + 3-dot cleanup + Dock format"
    specs = (
        ("tile_4800x4800_below.jpg", False),
        ("tile_5000x5000_above.jpg", True),
        ("tile_7000x512_above.jpg", True),
    )
    if ctx.dry_run:
        return dry_run_verify_assets(
            ctx,
            "T3-02",
            Tier.TIER3,
            feats,
            title,
            sample_names=[n for n, _ in specs],
            check_tiling=specs,
        )

    t0 = time.monotonic()
    adb = require_adb(ctx)
    paths = [ctx.fixtures.get_sample_path(n) for n, _ in specs]
    pushed = prepare_clean_app(ctx, push_files=paths, remote_subdir="T3_02")

    errs: list[str] = []
    per_file: dict[str, Any] = {}
    for fname, expect_tiled in specs:
        adb.clear_logcat()
        _, uri = pushed[fname]
        viewer_xml, state = open_image_in_viewer(ctx, uri or fname, settle_s=1.8)
        if state != "decoded":
            errs.append(f"{fname}: failed to decode (state={state})")
            continue
        ui = inspect_top_badges_and_menu(ctx, viewer_xml)
        rows, raw_texts, _ = collect_metadata_rows(ctx)
        logs = collect_combined_logs(ctx, include_internal=False)

        file_errs = check_r1_badges_menu_and_dock(
            ctx,
            ui["badges"],
            ui["menu_items"],
            rows,
            raw_texts,
            expect_hdr=False,
            expect_format="JPEG",
        )
        has_skip = "[Tile] skip" in logs and "reason=below_threshold" in logs
        if not expect_tiled and not has_skip:
            file_errs.append(f"F5 expected '[Tile] skip ... reason=below_threshold' for {fname}")
        if expect_tiled and has_skip:
            file_errs.append(f"F5 unexpected below_threshold skip log for above-threshold {fname}")

        alive_ok, crash_msg = check_no_crash(ctx, logs)
        if not alive_ok:
            file_errs.append(crash_msg)

        per_file[fname] = {
            "expect_tiled": expect_tiled,
            "badges": ui["badges"],
            "menu_items": ui["menu_items"],
            "metadata_rows": rows,
            "has_skip_log": has_skip,
            "errors": file_errs,
        }
        errs.extend(f"{fname}: {e}" for e in file_errs)

    status = Status.PASS if not errs else Status.FAIL
    summary = "All 3 tiling threshold boundaries passed R1+F5 checks" if status == Status.PASS else "; ".join(errs)
    return make_result("T3-02", feats, title, status, t0, summary, details={"files": per_file, "errors": errs})


@register_case(
    case_id="T3-03",
    tier=Tier.TIER3,
    features=[FeatureId.F1, FeatureId.F2, FeatureId.F4, FeatureId.F5],
    title="EXIF orientation quadrants (3/6/8) + non-tiled small path + 90-deg rotate + Dock unified desc",
)
def t3_03_orientation_rotate_nontiled_r1(ctx: RunContext) -> CaseResult:
    feats = [FeatureId.F1, FeatureId.F2, FeatureId.F4, FeatureId.F5]
    title = "EXIF orientation quadrants (3/6/8) + non-tiled small path + 90-deg rotate + Dock unified desc"
    names = ("orient_3_180.jpg", "orient_6_90cw.jpg", "orient_8_270cw.jpg")
    if ctx.dry_run:
        return dry_run_verify_assets(
            ctx,
            "T3-03",
            Tier.TIER3,
            feats,
            title,
            sample_names=names,
            check_tiling=[(n, False) for n in names],
        )

    t0 = time.monotonic()
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    paths = [ctx.fixtures.get_sample_path(n) for n in names]
    pushed = prepare_clean_app(ctx, push_files=paths, remote_subdir="T3_03")

    errs: list[str] = []
    artifacts: list[str] = []
    per_file: dict[str, Any] = {}

    for fname in names:
        adb.clear_logcat()
        _, uri = pushed[fname]
        viewer_xml, state = open_image_in_viewer(ctx, uri or fname, settle_s=1.2)
        if state != "decoded":
            errs.append(f"{fname}: decode state={state}")
            continue

        before_shot = ctx.artifact_path(f"t3_03_{fname}_before.png")
        adb.capture_screenshot(before_shot)
        artifacts.append(str(before_shot))

        # Verify EXIF-transposed quadrant dominance (center-cropped inner region avoids bars)
        tl = ctx.probe.roi_stats(before_shot, roi_norm=(0.25, 0.38, 0.42, 0.46))["mean_rgb"]
        tr = ctx.probe.roi_stats(before_shot, roi_norm=(0.58, 0.38, 0.75, 0.46))["mean_rgb"]
        bl = ctx.probe.roi_stats(before_shot, roi_norm=(0.25, 0.54, 0.42, 0.62))["mean_rgb"]
        br = ctx.probe.roi_stats(before_shot, roi_norm=(0.58, 0.54, 0.75, 0.62))["mean_rgb"]
        quad_ok = (
            tl[0] > tl[1] + 40 and tl[0] > tl[2] + 40
            and tr[1] > tr[0] + 40 and tr[1] > tr[2] + 40
            and bl[2] > bl[0] + 40 and bl[2] > bl[1] + 40
            and br[0] > br[2] + 40 and br[1] > br[2] + 40
        )
        if not quad_ok:
            errs.append(f"{fname}: EXIF orientation quadrant color mismatch tl={tl} tr={tr} bl={bl} br={br}")

        # Tap Rotate 90° and verify visual change
        rot_nodes = adb.find_nodes(viewer_xml, content_desc=sel.rotate_desc, bounds_filter=NON_EMPTY_BOUNDS)
        if not rot_nodes:
            errs.append(f"{fname}: rotate button {sel.rotate_desc!r} not found")
            rot_mae = 0.0
        else:
            adb.tap_node(rot_nodes[0])
            time.sleep(0.5)
            after_shot = ctx.artifact_path(f"t3_03_{fname}_rot90.png")
            adb.capture_screenshot(after_shot)
            artifacts.append(str(after_shot))
            rot_mae = ctx.probe.frame_mae(before_shot, after_shot, roi_norm=(0.15, 0.25, 0.85, 0.75))
            if rot_mae <= 15.0:
                errs.append(f"{fname}: 90-deg rotate MAE too low ({rot_mae:.2f})")

        ui = inspect_top_badges_and_menu(ctx, adb.dump_ui_xml())
        rows, raw_texts, _ = collect_metadata_rows(ctx)
        logs = collect_combined_logs(ctx, include_internal=False)

        errs.extend(
            f"{fname}: {e}"
            for e in check_r1_badges_menu_and_dock(
                ctx, ui["badges"], ui["menu_items"], rows, raw_texts, expect_hdr=False, expect_format="JPEG"
            )
        )
        if "[Tile] skip" not in logs or "reason=below_threshold" not in logs:
            errs.append(f"{fname}: F5 missing non-tiled skip log")
        alive_ok, crash_msg = check_no_crash(ctx, logs)
        if not alive_ok:
            errs.append(crash_msg)

        per_file[fname] = {"quad_ok": quad_ok, "rot_mae": round(rot_mae, 2), "badges": ui["badges"]}

    status = Status.PASS if not errs else Status.FAIL
    summary = "EXIF orientations (3/6/8) + rotate + non-tiled + R1 passed" if status == Status.PASS else "; ".join(errs)
    return make_result("T3-03", feats, title, status, t0, summary, details={"files": per_file, "errors": errs}, artifacts=artifacts)


@register_case(
    case_id="T3-04",
    tier=Tier.TIER3,
    features=[FeatureId.F1, FeatureId.F3, FeatureId.F4, FeatureId.F5],
    title="Polyglot container sniffing (AVIF-as-JPG, PNG-as-DNG) + non-tiled path + Dock real format & desc",
)
def t3_04_polyglot_sniffing_r1_r2(ctx: RunContext) -> CaseResult:
    feats = [FeatureId.F1, FeatureId.F3, FeatureId.F4, FeatureId.F5]
    title = "Polyglot container sniffing (AVIF-as-JPG, PNG-as-DNG) + non-tiled path + Dock real format & desc"
    specs = (("polyglot_avif_as.jpg", "AVIF"), ("polyglot_png_as.dng", "PNG"))
    if ctx.dry_run:
        res = dry_run_verify_assets(
            ctx,
            "T3-04",
            Tier.TIER3,
            feats,
            title,
            sample_names=[n for n, _ in specs],
        )
        if res.status == Status.PASS:
            avif_hdr = ctx.fixtures.get_sample_path("polyglot_avif_as.jpg").read_bytes()[:16]
            png_hdr = ctx.fixtures.get_sample_path("polyglot_png_as.dng").read_bytes()[:8]
            if b"ftypavif" not in avif_hdr or not png_hdr.startswith(b"\x89PNG\r\n\x1a\n"):
                res.status = Status.FAIL
                res.summary = "dry-run FAIL: polyglot magic header mismatch"
        return res

    t0 = time.monotonic()
    adb = require_adb(ctx)
    paths = [ctx.fixtures.get_sample_path(n) for n, _ in specs]
    pushed = prepare_clean_app(ctx, push_files=paths, remote_subdir="T3_04")

    errs: list[str] = []
    artifacts: list[str] = []
    per_file: dict[str, Any] = {}

    for fname, expected_fmt in specs:
        adb.clear_logcat()
        _, uri = pushed[fname]
        viewer_xml, state = open_image_in_viewer(ctx, uri or fname, settle_s=1.2)
        if state != "decoded":
            errs.append(f"{fname}: failed to decode polyglot (state={state})")
            continue

        shot = ctx.artifact_path(f"t3_04_{fname}.png")
        adb.capture_screenshot(shot)
        artifacts.append(str(shot))
        stats = ctx.probe.roi_stats(shot, roi_norm=(0.2, 0.25, 0.8, 0.75))
        if stats["std_luma"] <= 1.0:
            errs.append(f"{fname}: rendered image appears blank (std_luma={stats['std_luma']:.2f})")

        ui = inspect_top_badges_and_menu(ctx, viewer_xml)
        rows, raw_texts, _ = collect_metadata_rows(ctx)
        logs = collect_combined_logs(ctx, include_internal=False)

        errs.extend(
            f"{fname}: {e}"
            for e in check_r1_badges_menu_and_dock(
                ctx,
                ui["badges"],
                ui["menu_items"],
                rows,
                raw_texts,
                expect_hdr=None,
                expect_format=expected_fmt,
            )
        )
        if "tiled=true" in logs:
            errs.append(f"{fname}: F5 unexpected tiled=true for small polyglot")
        alive_ok, crash_msg = check_no_crash(ctx, logs)
        if not alive_ok:
            errs.append(crash_msg)

        per_file[fname] = {
            "expected_format": expected_fmt,
            "actual_format": rows.get(ctx.config.selectors.metadata_format_key, ""),
            "std_luma": round(stats["std_luma"], 2),
        }

    status = Status.PASS if not errs else Status.FAIL
    summary = "Polyglot format sniffing + non-tiled + R1 passed" if status == Status.PASS else "; ".join(errs)
    return make_result("T3-04", feats, title, status, t0, summary, details={"files": per_file, "errors": errs}, artifacts=artifacts)


@register_case(
    case_id="T3-05",
    tier=Tier.TIER3,
    features=[FeatureId.F1, FeatureId.F2, FeatureId.F4, FeatureId.F15],
    title="All-still 格式样张 matrix (JXL/WebP/SVG/BMP/ICO/TIFF) + badge/menu cleanup + unified Dock desc",
)
def t3_05_all_still_samples_r1_r6(ctx: RunContext) -> CaseResult:
    feats = [FeatureId.F1, FeatureId.F2, FeatureId.F4, FeatureId.F15]
    title = "All-still 格式样张 matrix (JXL/WebP/SVG/BMP/ICO/TIFF) + badge/menu cleanup + unified Dock desc"
    specs = (
        ("01-jxl-still.jxl", "JXL"),
        ("03-webp-still.webp", "WEBP"),
        ("07-svg-still.svg", "SVG"),
        ("11-bmp-still.bmp", "BMP"),
        ("12-ico-still.ico", "ICO"),
        ("13-tif-still.tif", "TIFF"),
    )
    if ctx.dry_run:
        return dry_run_verify_assets(ctx, "T3-05", Tier.TIER3, feats, title, sample_names=[n for n, _ in specs])

    t0 = time.monotonic()
    adb = require_adb(ctx)
    paths = [ctx.fixtures.get_sample_path(n) for n, _ in specs]
    pushed = prepare_clean_app(ctx, push_files=paths, remote_subdir="T3_05")

    errs: list[str] = []
    artifacts: list[str] = []
    matrix: dict[str, Any] = {}

    for fname, expected_fmt in specs:
        adb.clear_logcat()
        _, uri = pushed[fname]
        viewer_xml, state = open_image_in_viewer(ctx, uri or fname, settle_s=1.2)
        if state != "decoded":
            errs.append(f"{fname}: failed to decode (state={state})")
            continue
        shot = ctx.artifact_path(f"t3_05_{fname}.png")
        adb.capture_screenshot(shot)
        artifacts.append(str(shot))
        stats = ctx.probe.roi_stats(shot, roi_norm=(0.2, 0.25, 0.8, 0.75))
        if stats["std_luma"] <= 2.0:
            errs.append(f"{fname}: rendered image blank (std_luma={stats['std_luma']:.2f})")

        ui = inspect_top_badges_and_menu(ctx, viewer_xml)
        rows, raw_texts, _ = collect_metadata_rows(ctx)
        logs = collect_combined_logs(ctx, include_internal=False)

        errs.extend(
            f"{fname}: {e}"
            for e in check_r1_badges_menu_and_dock(
                ctx, ui["badges"], ui["menu_items"], rows, raw_texts, expect_hdr=False, expect_format=expected_fmt
            )
        )
        alive_ok, crash_msg = check_no_crash(ctx, logs)
        if not alive_ok:
            errs.append(crash_msg)

        matrix[fname] = {
            "std_luma": round(stats["std_luma"], 2),
            "format": rows.get(ctx.config.selectors.metadata_format_key, ""),
            "badges": ui["badges"],
        }

    status = Status.PASS if not errs else Status.FAIL
    summary = "All 6 still 格式样张 passed R1+F15 verification" if status == Status.PASS else "; ".join(errs)
    return make_result("T3-05", feats, title, status, t0, summary, details={"matrix": matrix, "errors": errs}, artifacts=artifacts)


@register_case(
    case_id="T3-06",
    tier=Tier.TIER3,
    features=[FeatureId.F1, FeatureId.F4, FeatureId.F5, FeatureId.F6],
    title="14-jpg实况.jpg (3072x4096) non-tiling + JPG Motion Photo playback + Dock live video & decode info",
)
def t3_06_motion_photo_nontiled_r1_r2(ctx: RunContext) -> CaseResult:
    feats = [FeatureId.F1, FeatureId.F4, FeatureId.F5, FeatureId.F6]
    title = "14-jpg实况.jpg (3072x4096) non-tiling + JPG Motion Photo playback + Dock live video & decode info"
    fname = "14-jpg实况.jpg"
    if ctx.dry_run:
        res = dry_run_verify_assets(
            ctx,
            "T3-06",
            Tier.TIER3,
            feats,
            title,
            sample_names=(fname,),
            check_tiling=((fname, False),),
        )
        if res.status == Status.PASS:
            with Image.open(ctx.fixtures.get_sample_path(fname)) as im:
                if im.size != (3072, 4096):
                    res.status = Status.FAIL
                    res.summary = f"dry-run FAIL: expected (3072, 4096), got {im.size}"
        return res

    t0 = time.monotonic()
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    p = ctx.fixtures.get_sample_path(fname)
    pushed = prepare_clean_app(ctx, push_files=[p], remote_subdir="T3_06")
    _, uri = pushed[fname]
    viewer_xml, state = open_image_in_viewer(ctx, uri or fname, settle_s=1.5)

    errs: list[str] = []
    if state != "decoded":
        errs.append(f"Motion Photo failed to decode (state={state})")

    ui = inspect_top_badges_and_menu(ctx, viewer_xml)
    rows, raw_texts, _ = collect_metadata_rows(ctx)
    errs.extend(
        check_r1_badges_menu_and_dock(
            ctx,
            ui["badges"],
            ui["menu_items"],
            rows,
            raw_texts,
            expect_hdr=False,
            allow_motion_badge=True,
            expect_format="JPEG",
        )
    )
    if "实况视频" not in raw_texts and not any("实况" in k or "视频" in k for k in rows):
        errs.append("F6 Dock MetadataSheet missing Motion Photo live video section ('实况视频')")

    # Locate and trigger Motion Photo playback
    cur_xml = adb.dump_ui_xml()
    play_nodes = []
    for d in sel.play_motion_descs:
        play_nodes = adb.find_nodes(cur_xml, content_desc=d, bounds_filter=NON_EMPTY_BOUNDS)
        if play_nodes:
            break
    motion_res: dict[str, Any] = {}
    if not play_nodes:
        errs.append(f"F6 Motion Photo play button missing ({sel.play_motion_descs})")
    else:
        frames_dir = ctx.artifact_path("t3_06_motion_frames")
        frames = adb.record_video_frames(
            duration_s=4.5,
            out_dir=frames_dir,
            fps=15,
            trigger_fn=lambda: adb.tap_node(play_nodes[0]),
        )
        motion_res = ctx.probe.detect_animation_motion(frames, roi_norm=(0.2, 0.25, 0.8, 0.75), min_moving_pairs=2)
        if not motion_res.get("passed"):
            errs.append(f"F6 Motion Photo playback produced no visual motion: {motion_res}")

    logs = collect_combined_logs(ctx)
    if "[Tile] skip" not in logs or "reason=below_threshold" not in logs:
        errs.append("F5 missing non-tiled skip log for 14-jpg实况.jpg")
    if "实况照片：检测到内嵌视频" not in logs:
        errs.append("F6 missing embedded video detection log ('实况照片：检测到内嵌视频')")
    alive_ok, crash_msg = check_no_crash(ctx, logs)
    if not alive_ok:
        errs.append(crash_msg)

    status = Status.PASS if not errs else Status.FAIL
    summary = "Motion Photo playback + non-tiling + R1 passed" if status == Status.PASS else "; ".join(errs)
    return make_result(
        "T3-06",
        feats,
        title,
        status,
        t0,
        summary,
        details={"badges": ui["badges"], "metadata_rows": rows, "motion": motion_res, "errors": errs},
    )
