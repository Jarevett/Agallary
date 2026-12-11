"""Tier 2 boundary, corner-case, and negative cases for F1–F4 (Viewer badges, 3-dot menu, Dock metadata)."""

from __future__ import annotations

import re
import shutil
import time
from typing import Any

from PIL import Image

from agallary_e2e.models import CaseResult, FeatureId, RunContext, Tier
from agallary_e2e.registry import register_case

from ._helpers import (
    NON_EMPTY_BOUNDS,
    assert_no_forbidden_r1_badges,
    assert_no_menu_speed,
    assert_process_alive,
    check_true,
    dismiss_onboarding_if_present,
    dry_run_check,
    extract_duration_value,
    fail_if,
    find_any_desc,
    find_any_text,
    navigate_to_settings,
    open_more_info_sheet,
    open_three_dot_menu,
    prepare_and_open_sample,
    prepare_clean_media,
    require_adb,
    run_guarded,
    save_ui_and_shot,
    set_device_landscape,
    set_settings_choice,
    set_settings_switch,
    wait_for_node,
)


def _assert_concise_decode_rows(rows: dict[str, str], raw_texts: list[str], ctx: RunContext) -> dict[str, str]:
    sel = ctx.config.selectors
    method = rows.get(sel.metadata_decode_method_key, "").strip()
    detail = rows.get(sel.metadata_decode_detail_key, "").strip()
    dur = extract_duration_value(ctx, rows, raw_texts)

    check_true(bool(method), f"Missing {sel.metadata_decode_method_key!r} in MetadataSheet: {rows}")
    fail_if("未知" in method or "null" in method.lower(), f"Invalid decode method: {method!r}")
    fail_if(len(method) > 36, f"Decode method too verbose ({len(method)} chars): {method!r}")
    if detail:
        fail_if("null" in detail.lower(), f"Decode detail contains null: {detail!r}")
        fail_if("\n" in detail, f"Decode detail must be single-line: {detail!r}")
        fail_if(len(detail) > 90, f"Decode detail too verbose ({len(detail)} chars): {detail!r}")
    check_true(dur is not None and bool(re.search(r"\d+\s*ms", dur)), f"Missing/invalid decode duration: {dur!r}")
    return {"method": method, "detail": detail, "duration": dur or ""}


# ---------------------------------------------------------------------------
# F1: Top-left badge cleanup (5 edge cases)
# ---------------------------------------------------------------------------


@register_case(
    "T2-F01-01",
    Tier.TIER2,
    [FeatureId.F1],
    "HDR image with hdrEnabled=OFF keeps top-left free of legacy decode/wide-color badges",
)
def case_t2_f01_01(ctx: RunContext) -> CaseResult:
    title = "HDR image with hdrEnabled=OFF keeps top-left free of legacy decode/wide-color badges"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F01-01",
            [FeatureId.F1],
            title,
            required_samples=("08-avif-hdr.avif",),
            required_selectors=("forbidden_r1_top_badges", "hdr_badge_texts"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        navigate_to_settings(ctx)
        set_settings_switch(ctx, "HDR 显示", False)
        try:
            xml, state, _ = prepare_and_open_sample(ctx, "08-avif-hdr.avif")
            check_true(state == "decoded", f"Expected decoded state for 08-avif-hdr.avif, got {state}")
            _, shot = save_ui_and_shot(ctx, "T2-F01-01", artifacts, xml)
            badges = [b["text"] for b in ctx.probe.parse_top_badges(xml, y_max=sel.top_badge_y_max)]
            assert_no_forbidden_r1_badges(ctx, badges, expect_hdr=None)
            for b in badges:
                check_true(
                    b in sel.hdr_badge_texts or b == sel.anim_badge_text,
                    f"Unexpected non-HDR badge when hdrEnabled=OFF: {b!r}",
                )
            assert_process_alive(ctx)
            return (f"hdrEnabled=OFF top badges={badges}", {"badges": badges, "shot": str(shot)})
        finally:
            navigate_to_settings(ctx)
            set_settings_switch(ctx, "HDR 显示", True)

    return run_guarded(ctx, "T2-F01-01", [FeatureId.F1], title, _run)


@register_case(
    "T2-F01-02",
    Tier.TIER2,
    [FeatureId.F1],
    "Chromeless tap toggle hides & restores ONLY HDR badge",
)
def case_t2_f01_02(ctx: RunContext) -> CaseResult:
    title = "Chromeless tap toggle hides & restores ONLY HDR badge"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F01-02",
            [FeatureId.F1],
            title,
            required_samples=("09-heic-hdr.heic",),
            required_selectors=("hdr_badge_texts", "forbidden_r1_top_badges"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        xml, state, _ = prepare_and_open_sample(ctx, "09-heic-hdr.heic")
        check_true(state == "decoded", f"09-heic-hdr.heic failed to decode: {state}")
        initial_badges = [b["text"] for b in ctx.probe.parse_top_badges(xml, y_max=sel.top_badge_y_max)]
        assert_no_forbidden_r1_badges(ctx, initial_badges, expect_hdr=True)
        check_true("HDR" in initial_badges, f"Expected HDR badge initially, got {initial_badges}")

        w, h = ctx.probe._screen_dims(xml)
        adb.tap_xy(w // 2, h // 2)
        time.sleep(0.5)
        hidden_xml = adb.dump_ui_xml()
        save_ui_and_shot(ctx, "T2-F01-02_hidden", artifacts, hidden_xml, capture_shot=False)
        hidden_badges = [b["text"] for b in ctx.probe.parse_top_badges(hidden_xml, y_max=sel.top_badge_y_max)]
        check_true(len(hidden_badges) == 0, f"Expected 0 top badges when chrome hidden, got {hidden_badges}")

        adb.tap_xy(w // 2, h // 2)
        time.sleep(0.5)
        restored_xml = adb.dump_ui_xml()
        save_ui_and_shot(ctx, "T2-F01-02_restored", artifacts, restored_xml)
        restored_badges = [b["text"] for b in ctx.probe.parse_top_badges(restored_xml, y_max=sel.top_badge_y_max)]
        assert_no_forbidden_r1_badges(ctx, restored_badges, expect_hdr=True)
        check_true("HDR" in restored_badges, f"Expected HDR badge after restore, got {restored_badges}")
        assert_process_alive(ctx)
        return (
            f"Chrome toggle preserved HDR-only badges: {restored_badges}",
            {"initial": initial_badges, "hidden": hidden_badges, "restored": restored_badges},
        )

    return run_guarded(ctx, "T2-F01-02", [FeatureId.F1], title, _run)


@register_case(
    "T2-F01-03",
    Tier.TIER2,
    [FeatureId.F1],
    "Landscape rotation keeps top-left badges clean of decode labels",
)
def case_t2_f01_03(ctx: RunContext) -> CaseResult:
    title = "Landscape rotation keeps top-left badges clean of decode labels"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F01-03",
            [FeatureId.F1],
            title,
            required_samples=("08-avif-hdr.avif",),
            required_selectors=("forbidden_r1_top_badges", "rotate_desc", "more_btn_desc"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        set_device_landscape(ctx, True)
        try:
            xml, state, _ = prepare_and_open_sample(ctx, "08-avif-hdr.avif")
            check_true(state == "decoded", f"Failed to decode in landscape: {state}")
            save_ui_and_shot(ctx, "T2-F01-03_land", artifacts, xml)
            w, h = ctx.probe._screen_dims(xml)
            check_true(w > h, f"Expected landscape dimensions (w>h), got {w}x{h}")
            badges = [b["text"] for b in ctx.probe.parse_top_badges(xml, y_max=sel.top_badge_y_max)]
            assert_no_forbidden_r1_badges(ctx, badges, expect_hdr=True)
            check_true("HDR" in badges, f"Expected HDR badge in landscape, got {badges}")
            check_true(
                bool(adb.find_nodes(xml, content_desc=sel.more_btn_desc, bounds_filter=NON_EMPTY_BOUNDS)),
                "Top-right more button missing in landscape",
            )
            assert_process_alive(ctx)
            return (f"Landscape badges clean: {badges} ({w}x{h})", {"badges": badges, "screen": [w, h]})
        finally:
            set_device_landscape(ctx, False)

    return run_guarded(ctx, "T2-F01-03", [FeatureId.F1], title, _run)


@register_case(
    "T2-F01-04",
    Tier.TIER2,
    [FeatureId.F1],
    "Ultra-long filename does not collide with top-left HDR badge",
)
def case_t2_f01_04(ctx: RunContext) -> CaseResult:
    title = "Ultra-long filename does not collide with top-left HDR badge"
    long_name = "very_long_filename_0123456789_abcdef_ghijkl_mnopqr_stuvwxyz.avif"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F01-04",
            [FeatureId.F1],
            title,
            required_samples=("08-avif-hdr.avif",),
            extra_details={"runtime_long_name": long_name},
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        src = ctx.fixtures.get_sample_path("08-avif-hdr.avif")
        long_copy = ctx.artifact_path(long_name)
        shutil.copyfile(src, long_copy)

        xml, state, _ = prepare_and_open_sample(ctx, long_copy)
        check_true(state == "decoded", f"Failed to open long-named AVIF: {state}")
        save_ui_and_shot(ctx, "T2-F01-04", artifacts, xml)

        badges = ctx.probe.parse_top_badges(xml, y_max=sel.top_badge_y_max)
        badge_texts = [b["text"] for b in badges]
        assert_no_forbidden_r1_badges(ctx, badge_texts, expect_hdr=True)
        hdr_badges = [b for b in badges if b["text"] in sel.hdr_badge_texts]
        check_true(bool(hdr_badges), f"HDR badge missing on long filename: {badge_texts}")

        title_nodes = adb.find_nodes(xml, text_regex=r"very_long_filename", bounds_filter=NON_EMPTY_BOUNDS)
        check_true(bool(title_nodes), "Filename TextView not found in viewer top bar")
        fn_bounds = title_nodes[0].bounds
        hb = hdr_badges[0]["bounds"]
        check_true(
            hb[1] >= fn_bounds[3] - 4,
            f"HDR badge {hb} overlaps filename row {fn_bounds}",
        )
        assert_process_alive(ctx)
        return (f"Long filename {fn_bounds} cleanly above HDR badge {hb}", {"filename_bounds": fn_bounds, "hdr_bounds": hb})

    return run_guarded(ctx, "T2-F01-04", [FeatureId.F1], title, _run)


@register_case(
    "T2-F01-05",
    Tier.TIER2,
    [FeatureId.F1],
    "Viewer opened on corrupt 0-byte file shows error card and zero stale badges",
)
def case_t2_f01_05(ctx: RunContext) -> CaseResult:
    title = "Viewer opened on corrupt 0-byte file shows error card and zero stale badges"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F01-05",
            [FeatureId.F1],
            title,
            required_samples=("corrupt_jpg_0byte.jpg",),
            allow_zero_byte=("corrupt_jpg_0byte.jpg",),
            required_selectors=("error_title", "forbidden_r1_top_badges"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        xml, state, _ = prepare_and_open_sample(ctx, "corrupt_jpg_0byte.jpg", settle_s=1.0)
        save_ui_and_shot(ctx, "T2-F01-05", artifacts, xml)
        err_nodes = adb.find_nodes(xml, text=sel.error_title, bounds_filter=NON_EMPTY_BOUNDS)
        check_true(state == "error" and bool(err_nodes), f"Expected error card {sel.error_title!r}, got state={state}")
        badges = [b["text"] for b in ctx.probe.parse_top_badges(xml, y_max=sel.top_badge_y_max)]
        assert_no_forbidden_r1_badges(ctx, badges, expect_hdr=False)
        fail_if(any(b in sel.hdr_badge_texts for b in badges), f"Unexpected HDR badge on failed decode: {badges}")
        assert_process_alive(ctx)
        return (f"Corrupt 0-byte showed error card with badges={badges}", {"badges": badges})

    return run_guarded(ctx, "T2-F01-05", [FeatureId.F1], title, _run)


# ---------------------------------------------------------------------------
# F2: Three-dot menu speed move to Dock (5 edge cases)
# ---------------------------------------------------------------------------


@register_case(
    "T2-F02-01",
    Tier.TIER2,
    [FeatureId.F2],
    "3-dot menu has no speed entry after SOFTWARE decode fallback on JXL",
)
def case_t2_f02_01(ctx: RunContext) -> CaseResult:
    title = "3-dot menu has no speed entry after SOFTWARE decode fallback on JXL"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F02-01",
            [FeatureId.F2],
            title,
            required_samples=("01-jxl-still.jxl",),
            required_selectors=("more_btn_desc", "speed_menu_prefixes"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        navigate_to_settings(ctx)
        set_settings_choice(ctx, "图片解码", "软件")
        try:
            xml, state, _ = prepare_and_open_sample(ctx, "01-jxl-still.jxl")
            check_true(state == "decoded", f"Failed to decode 01-jxl-still.jxl: {state}")
            menu, menu_xml = open_three_dot_menu(ctx, "T2-F02-01", artifacts)
            assert_no_menu_speed(ctx, menu, menu_xml)
            rows, raw_texts, _ = open_more_info_sheet(ctx, "T2-F02-01", artifacts)
            dur = extract_duration_value(ctx, rows, raw_texts)
            check_true(dur is not None and bool(re.search(r"\d+\s*ms", dur)), f"Missing Dock decode duration: {rows}")
            assert_process_alive(ctx)
            return (f"Menu speed-free under software fallback; Dock duration={dur}", {"menu": menu, "duration": dur})
        finally:
            navigate_to_settings(ctx)
            set_settings_choice(ctx, "图片解码", "自动")

    return run_guarded(ctx, "T2-F02-01", [FeatureId.F2], title, _run)


@register_case(
    "T2-F02-02",
    Tier.TIER2,
    [FeatureId.F2],
    "3-dot menu has no speed entry in Trash (最近删除) viewer & Dock has duration",
)
def case_t2_f02_02(ctx: RunContext) -> CaseResult:
    title = "3-dot menu has no speed entry in Trash (最近删除) viewer & Dock has duration"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F02-02",
            [FeatureId.F2],
            title,
            required_samples=("del_01_red.jpg",),
            required_selectors=("home_menu_trash", "speed_menu_prefixes", "more_info_descs"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        src = ctx.fixtures.get_sample_path("del_01_red.jpg")
        trash_copy = ctx.artifact_path("t2_f02_02_trash.jpg")
        shutil.copyfile(src, trash_copy)
        prepare_clean_media(ctx, [trash_copy])

        xml, state, _ = prepare_and_open_sample(ctx, trash_copy, push_first=False)
        check_true(state == "decoded", f"Failed to open test JPEG before trashing: {state}")

        del_btns = adb.find_nodes(xml, content_desc=sel.delete_desc, bounds_filter=NON_EMPTY_BOUNDS)
        check_true(bool(del_btns), "Delete button missing in viewer")
        adb.tap_node(del_btns[0])
        time.sleep(0.4)
        app_confirm = find_any_text(adb, adb.dump_ui_xml(), sel.app_delete_confirm_texts)
        check_true(app_confirm is not None, "App delete confirmation button not found")
        assert app_confirm is not None
        adb.tap_node(app_confirm)
        time.sleep(0.6)
        sys_confirm = find_any_text(adb, adb.dump_ui_xml(), sel.system_trash_confirm_texts)
        if sys_confirm is not None:
            adb.tap_node(sys_confirm)
            time.sleep(0.8)

        # Open Home -> 更多 -> 最近删除
        adb.launch_app(ctx.pkg, wait=True)
        dismiss_onboarding_if_present(ctx)
        _, more_node = wait_for_node(ctx, content_desc=sel.home_more_desc, timeout_s=6.0)
        adb.tap_node(more_node)
        time.sleep(0.4)
        _, trash_menu = wait_for_node(ctx, text=sel.home_menu_trash, timeout_s=5.0)
        adb.tap_node(trash_menu)
        time.sleep(0.8)

        trash_xml = adb.dump_ui_xml()
        save_ui_and_shot(ctx, "T2-F02-02_trash_grid", artifacts, trash_xml, capture_shot=False)
        w, h = ctx.probe._screen_dims(trash_xml)
        # Tap first grid cell in Trash screen
        row_nodes = adb.find_nodes(trash_xml, desc_regex=r"^timeline-row-", bounds_filter=NON_EMPTY_BOUNDS)
        if row_nodes:
            rx1, ry1, rx2, ry2 = row_nodes[0].bounds
            adb.tap_xy(rx1 + (rx2 - rx1) // 8, (ry1 + ry2) // 2)
        else:
            adb.tap_xy(w // 6, int(h * 0.25))
        time.sleep(1.0)

        menu, menu_xml = open_three_dot_menu(ctx, "T2-F02-02", artifacts)
        assert_no_menu_speed(ctx, menu, menu_xml)
        rows, raw_texts, _ = open_more_info_sheet(ctx, "T2-F02-02", artifacts)
        dur = extract_duration_value(ctx, rows, raw_texts)
        check_true(dur is not None and bool(re.search(r"\d+\s*ms", dur)), f"Missing duration in Trash MetadataSheet: {rows}")
        assert_process_alive(ctx)
        return (f"Trash viewer 3-dot menu speed-free; duration={dur}", {"menu": menu, "duration": dur})

    return run_guarded(ctx, "T2-F02-02", [FeatureId.F2], title, _run)


@register_case(
    "T2-F02-03",
    Tier.TIER2,
    [FeatureId.F2],
    "Rapid 3-dot menu open/close & immediate Dock MetadataSheet switch",
)
def case_t2_f02_03(ctx: RunContext) -> CaseResult:
    title = "Rapid 3-dot menu open/close & immediate Dock MetadataSheet switch"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F02-03",
            [FeatureId.F2],
            title,
            required_samples=("03-webp-still.webp",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        xml, state, _ = prepare_and_open_sample(ctx, "03-webp-still.webp")
        check_true(state == "decoded", f"Failed to decode 03-webp-still.webp: {state}")

        more_nodes = adb.find_nodes(xml, content_desc=sel.more_btn_desc, bounds_filter=NON_EMPTY_BOUNDS)
        check_true(bool(more_nodes), "3-dot button missing")
        adb.tap_node(more_nodes[0])
        time.sleep(0.15)
        menu_xml = adb.dump_ui_xml()
        assert_no_menu_speed(ctx, ctx.probe.parse_menu_items(menu_xml), menu_xml)
        adb.press_back()
        time.sleep(0.12)

        rows, raw_texts, _ = open_more_info_sheet(ctx, "T2-F02-03", artifacts)
        dur = extract_duration_value(ctx, rows, raw_texts)
        check_true(dur is not None and bool(re.search(r"\d+\s*ms", dur)), f"MetadataSheet missing duration after rapid switch: {rows}")
        assert_process_alive(ctx)
        return (f"Rapid menu->Dock switch succeeded; duration={dur}", {"duration": dur})

    return run_guarded(ctx, "T2-F02-03", [FeatureId.F2], title, _run)


@register_case(
    "T2-F02-04",
    Tier.TIER2,
    [FeatureId.F2],
    "Sub-millisecond (0ms/1ms) fast cache-hit decode duration formatted cleanly",
)
def case_t2_f02_04(ctx: RunContext) -> CaseResult:
    title = "Sub-millisecond (0ms/1ms) fast cache-hit decode duration formatted cleanly"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F02-04",
            [FeatureId.F2],
            title,
            required_samples=("min_1x1.png",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        p = ctx.fixtures.get_sample_path("min_1x1.png")
        prepare_clean_media(ctx, [p])
        # First open populates DecodeCache
        _, state1, target_uri = prepare_and_open_sample(ctx, p, push_first=False)
        check_true(state1 == "decoded", f"First open of min_1x1.png failed: {state1}")
        adb.press_back()
        time.sleep(0.4)
        # Second open hits cache
        _, state2, _ = prepare_and_open_sample(ctx, target_uri, push_first=False)
        check_true(state2 == "decoded", f"Cache-hit open of min_1x1.png failed: {state2}")
        menu, menu_xml = open_three_dot_menu(ctx, "T2-F02-04", artifacts)
        assert_no_menu_speed(ctx, menu, menu_xml)
        rows, raw_texts, _ = open_more_info_sheet(ctx, "T2-F02-04", artifacts)
        dur = extract_duration_value(ctx, rows, raw_texts)
        check_true(dur is not None and bool(re.fullmatch(r"\d+\s*ms", dur)), f"Invalid cache-hit duration: {dur!r}")
        assert_process_alive(ctx)
        return (f"Sub-ms cache-hit duration={dur}", {"duration": dur, "rows": rows})

    return run_guarded(ctx, "T2-F02-04", [FeatureId.F2], title, _run)


@register_case(
    "T2-F02-05",
    Tier.TIER2,
    [FeatureId.F2],
    "Landscape mode moves Dock info to top-right & keeps 3-dot menu speed-free",
)
def case_t2_f02_05(ctx: RunContext) -> CaseResult:
    title = "Landscape mode moves Dock info to top-right & keeps 3-dot menu speed-free"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F02-05",
            [FeatureId.F2],
            title,
            required_samples=("03-webp-still.webp",),
            required_selectors=("more_info_descs", "more_btn_desc"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        set_device_landscape(ctx, True)
        try:
            xml, state, _ = prepare_and_open_sample(ctx, "03-webp-still.webp")
            check_true(state == "decoded", f"Landscape open failed: {state}")
            info_node = find_any_desc(adb, xml, sel.more_info_descs)
            check_true(info_node is not None, "Top-right info icon missing in landscape")
            assert info_node is not None
            _, h = ctx.probe._screen_dims(xml)
            check_true(info_node.bounds[1] < h * 0.35, f"Expected info icon in top bar in landscape, got {info_node.bounds}")

            menu, menu_xml = open_three_dot_menu(ctx, "T2-F02-05", artifacts)
            assert_no_menu_speed(ctx, menu, menu_xml)
            rows, raw_texts, _ = open_more_info_sheet(ctx, "T2-F02-05", artifacts)
            dur = extract_duration_value(ctx, rows, raw_texts)
            check_true(dur is not None and bool(re.search(r"\d+\s*ms", dur)), f"Landscape MetadataSheet missing duration: {rows}")
            assert_process_alive(ctx)
            return (f"Landscape top-right info & speed-free menu OK; dur={dur}", {"duration": dur})
        finally:
            set_device_landscape(ctx, False)

    return run_guarded(ctx, "T2-F02-05", [FeatureId.F2], title, _run)


# ---------------------------------------------------------------------------
# F3: Tiled decode format fix & signed-byte magic sniffing (5 edge cases)
# ---------------------------------------------------------------------------


@register_case(
    "T2-F03-01",
    Tier.TIER2,
    [FeatureId.F3],
    "Polyglot polyglot_avif_as.jpg identifies AVIF, not JPEG or 未知",
)
def case_t2_f03_01(ctx: RunContext) -> CaseResult:
    title = "Polyglot polyglot_avif_as.jpg identifies AVIF, not JPEG or 未知"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F03-01",
            [FeatureId.F3],
            title,
            required_samples=("polyglot_avif_as.jpg",),
            synthetic_categories=("polyglot",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        sel = ctx.config.selectors
        xml, state, _ = prepare_and_open_sample(ctx, "polyglot_avif_as.jpg")
        check_true(state == "decoded", f"Failed to decode polyglot_avif_as.jpg: {state}")
        rows, raw_texts, _ = open_more_info_sheet(ctx, "T2-F03-01", artifacts)
        fmt = rows.get(sel.metadata_format_key, "").strip()
        check_true(fmt.upper() == "AVIF", f"Expected format 'AVIF' for polyglot_avif_as.jpg, got {fmt!r}")
        fail_if("未知" in fmt, f"Format returned unknown: {fmt!r}")
        assert_process_alive(ctx)
        return (f"Polyglot AVIF-as-JPG sniffed as 格式={fmt}", {"rows": rows})

    return run_guarded(ctx, "T2-F03-01", [FeatureId.F3], title, _run)


@register_case(
    "T2-F03-02",
    Tier.TIER2,
    [FeatureId.F3],
    "Tiled wide JPEG (7000x512) reports 格式=JPEG in Dock MetadataSheet",
)
def case_t2_f03_02(ctx: RunContext) -> CaseResult:
    title = "Tiled wide JPEG (7000x512) reports 格式=JPEG in Dock MetadataSheet"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F03-02",
            [FeatureId.F3],
            title,
            required_samples=("tile_7000x512_above.jpg",),
            tiling_expectations=(("tile_7000x512_above.jpg", True),),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        xml, state, _ = prepare_and_open_sample(ctx, "tile_7000x512_above.jpg", settle_s=1.8)
        check_true(state == "decoded", f"Failed to decode tile_7000x512_above.jpg: {state}")
        logs = adb.read_logcat(tag="Agallary")
        check_true("[Tile] attach" in logs, "Expected [Tile] attach log for 7000x512 image")
        rows, _, _ = open_more_info_sheet(ctx, "T2-F03-02", artifacts)
        fmt = rows.get(sel.metadata_format_key, "").strip()
        check_true(fmt == "JPEG", f"Expected 格式='JPEG', got {fmt!r}")
        method = rows.get(sel.metadata_decode_method_key, "")
        check_true("切块" in method, f"Expected tiled decode method, got {method!r}")
        assert_process_alive(ctx)
        return (f"7000x512 tiled JPEG reported 格式={fmt}, method={method}", {"rows": rows})

    return run_guarded(ctx, "T2-F03-02", [FeatureId.F3], title, _run)


@register_case(
    "T2-F03-03",
    Tier.TIER2,
    [FeatureId.F3],
    "Tiled large WebP (5000x5000) reports 格式=WebP in Dock MetadataSheet",
)
def case_t2_f03_03(ctx: RunContext) -> CaseResult:
    title = "Tiled large WebP (5000x5000) reports 格式=WebP in Dock MetadataSheet"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F03-03",
            [FeatureId.F3],
            title,
            required_samples=("tile_5000x5000_above.jpg",),
            tiling_expectations=(("tile_5000x5000_above.jpg", True),),
            extra_details={"runtime_gen": "5000x5000_webp"},
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        src_jpg = ctx.fixtures.get_sample_path("tile_5000x5000_above.jpg")
        webp_path = ctx.artifact_path("tile_5000x5000_above.webp")
        with Image.open(src_jpg) as im:
            im.save(webp_path, format="WEBP", quality=80)

        xml, state, _ = prepare_and_open_sample(ctx, webp_path, settle_s=2.0)
        check_true(state == "decoded", f"Failed to decode 5000x5000 WebP: {state}")
        logs = adb.read_logcat(tag="Agallary")
        check_true("[Tile] attach" in logs, "Expected [Tile] attach for 5000x5000 WebP")
        rows, _, _ = open_more_info_sheet(ctx, "T2-F03-03", artifacts)
        fmt = rows.get(sel.metadata_format_key, "").strip()
        check_true(fmt.lower() == "webp", f"Expected 格式='WebP', got {fmt!r}")
        method = rows.get(sel.metadata_decode_method_key, "")
        check_true("切块" in method, f"Expected tiled decode method for 5000x5000 WebP, got {method!r}")
        assert_process_alive(ctx)
        return (f"5000x5000 tiled WebP reported 格式={fmt}, method={method}", {"rows": rows})

    return run_guarded(ctx, "T2-F03-03", [FeatureId.F3], title, _run)


@register_case(
    "T2-F03-04",
    Tier.TIER2,
    [FeatureId.F3],
    "High-byte magic PNG (0x89) & JPEG (0xFF) retain format under cache-hit revisit",
)
def case_t2_f03_04(ctx: RunContext) -> CaseResult:
    title = "High-byte magic PNG (0x89) & JPEG (0xFF) retain format under cache-hit revisit"
    samples = ("tile_5000x5000_above.jpg", "tile_3072x4096_below.jpg", "min_1x1.png")
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F03-04",
            [FeatureId.F3],
            title,
            required_samples=samples,
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        expected = {
            "tile_5000x5000_above.jpg": "JPEG",
            "tile_3072x4096_below.jpg": "JPEG",
            "min_1x1.png": "PNG",
        }
        paths = [ctx.fixtures.get_sample_path(n) for n in samples]
        pushed = prepare_clean_media(ctx, paths)

        observed: dict[str, str] = {}
        for name, want_fmt in expected.items():
            _, uri = pushed[name]
            target = uri or f"file://{ctx.config.remote_media_dir.rstrip('/')}/{name}"
            # First open + Back + Reopen (cache hit)
            _, s1, _ = prepare_and_open_sample(ctx, target, push_first=False, settle_s=0.8)
            check_true(s1 == "decoded", f"First open failed for {name}: {s1}")
            adb.press_back()
            time.sleep(0.3)
            _, s2, _ = prepare_and_open_sample(ctx, target, push_first=False, settle_s=0.8)
            check_true(s2 == "decoded", f"Cache-hit open failed for {name}: {s2}")
            rows, _, _ = open_more_info_sheet(ctx, f"T2-F03-04_{name}", artifacts)
            fmt = rows.get(sel.metadata_format_key, "").strip()
            check_true(fmt.upper() == want_fmt, f"{name}: expected 格式={want_fmt!r}, got {fmt!r}")
            observed[name] = fmt
            adb.press_back()
            time.sleep(0.3)
        assert_process_alive(ctx)
        return (f"Cache-hit magic sniffing accurate: {observed}", {"formats": observed})

    return run_guarded(ctx, "T2-F03-04", [FeatureId.F3], title, _run)


@register_case(
    "T2-F03-05",
    Tier.TIER2,
    [FeatureId.F3],
    "Truncated 35% JPEG recovers with JPEG format or fails cleanly without unknown crash",
)
def case_t2_f03_05(ctx: RunContext) -> CaseResult:
    title = "Truncated 35% JPEG recovers with JPEG format or fails cleanly without unknown crash"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F03-05",
            [FeatureId.F3],
            title,
            required_samples=("corrupt_jpg_trunc35.jpg",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        sel = ctx.config.selectors
        xml, state, _ = prepare_and_open_sample(ctx, "corrupt_jpg_trunc35.jpg", settle_s=1.5)
        save_ui_and_shot(ctx, "T2-F03-05", artifacts, xml)
        check_true(state in ("decoded", "error"), f"Unexpected state for truncated JPEG: {state}")
        details: dict[str, Any] = {"state": state}
        if state == "decoded":
            rows, _, _ = open_more_info_sheet(ctx, "T2-F03-05", artifacts)
            fmt = rows.get(sel.metadata_format_key, "").strip()
            check_true(fmt == "JPEG", f"Partial truncated JPEG must report JPEG, got {fmt!r}")
            details["format"] = fmt
        assert_process_alive(ctx)
        return (f"corrupt_jpg_trunc35 handled cleanly (state={state})", details)

    return run_guarded(ctx, "T2-F03-05", [FeatureId.F3], title, _run)


# ---------------------------------------------------------------------------
# F4: Unified concise decode descriptions (5 edge cases)
# ---------------------------------------------------------------------------


@register_case(
    "T2-F04-01",
    Tier.TIER2,
    [FeatureId.F4],
    "MetadataSheet 复制全部 preserves unified concise decode fields without verbose/null text",
)
def case_t2_f04_01(ctx: RunContext) -> CaseResult:
    title = "MetadataSheet 复制全部 preserves unified concise decode fields without verbose/null text"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F04-01",
            [FeatureId.F4],
            title,
            required_samples=("08-avif-hdr.avif",),
            required_selectors=("metadata_action_buttons", "metadata_decode_method_key"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        xml, state, _ = prepare_and_open_sample(ctx, "08-avif-hdr.avif")
        check_true(state == "decoded", f"Failed to decode 08-avif-hdr.avif: {state}")
        rows, raw_texts, _ = open_more_info_sheet(ctx, "T2-F04-01", artifacts, dismiss=False)
        concise = _assert_concise_decode_rows(rows, raw_texts, ctx)

        # Scroll down if needed to tap 复制全部
        copy_nodes = adb.find_nodes(adb.dump_ui_xml(), text="复制全部", bounds_filter=NON_EMPTY_BOUNDS)
        if not copy_nodes:
            w, h = ctx.probe._screen_dims(xml)
            adb.swipe(w // 2, int(h * 0.80), w // 2, int(h * 0.35), duration_ms=300)
            time.sleep(0.3)
            copy_nodes = adb.find_nodes(adb.dump_ui_xml(), text="复制全部", bounds_filter=NON_EMPTY_BOUNDS)
        check_true(bool(copy_nodes), "'复制全部' button not found in MetadataSheet")
        adb.tap_node(copy_nodes[0])
        time.sleep(0.3)
        adb.press_back()
        assert_process_alive(ctx)
        return (f"Concise decode rows & 复制全部 OK: {concise}", concise)

    return run_guarded(ctx, "T2-F04-01", [FeatureId.F4], title, _run)


@register_case(
    "T2-F04-02",
    Tier.TIER2,
    [FeatureId.F4],
    "Unrecognizable magic (corrupt_jpg_rand4k.jpg) shows actionable error card, not crash",
)
def case_t2_f04_02(ctx: RunContext) -> CaseResult:
    title = "Unrecognizable magic (corrupt_jpg_rand4k.jpg) shows actionable error card, not crash"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F04-02",
            [FeatureId.F4],
            title,
            required_samples=("corrupt_jpg_rand4k.jpg",),
            required_selectors=("error_title", "error_retry_text", "back_desc"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        xml, state, _ = prepare_and_open_sample(ctx, "corrupt_jpg_rand4k.jpg", settle_s=1.0)
        save_ui_and_shot(ctx, "T2-F04-02", artifacts, xml)
        check_true(state == "error", f"Expected error state for random 4KB garbage, got {state}")
        check_true(bool(adb.find_nodes(xml, text=sel.error_title, bounds_filter=NON_EMPTY_BOUNDS)), "Missing error_title")
        retry_or_back = adb.find_nodes(xml, text=sel.error_retry_text, bounds_filter=NON_EMPTY_BOUNDS) or adb.find_nodes(
            xml, content_desc=sel.back_desc, bounds_filter=NON_EMPTY_BOUNDS
        )
        check_true(bool(retry_or_back), "Error screen lacks retry/back controls")
        assert_process_alive(ctx)
        return ("corrupt_jpg_rand4k displayed clear error card with action controls", {"state": state})

    return run_guarded(ctx, "T2-F04-02", [FeatureId.F4], title, _run)


@register_case(
    "T2-F04-03",
    Tier.TIER2,
    [FeatureId.F4],
    "Software vs Auto decode strategy produces consistent concise 解码方式 terminology",
)
def case_t2_f04_03(ctx: RunContext) -> CaseResult:
    title = "Software vs Auto decode strategy produces consistent concise 解码方式 terminology"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F04-03",
            [FeatureId.F4],
            title,
            required_samples=("08-avif-hdr.avif",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        results: dict[str, dict[str, str]] = {}
        try:
            for strategy in ("自动", "软件"):
                navigate_to_settings(ctx)
                set_settings_choice(ctx, "图片解码", strategy)
                _, state, _ = prepare_and_open_sample(ctx, "08-avif-hdr.avif")
                check_true(state == "decoded", f"Failed to decode under strategy={strategy}: {state}")
                rows, raw_texts, _ = open_more_info_sheet(ctx, f"T2-F04-03_{strategy}", artifacts)
                results[strategy] = _assert_concise_decode_rows(rows, raw_texts, ctx)
            check_true(
                "软件" in results["软件"]["method"],
                f"Expected software label under 软件 strategy, got {results['软件']}",
            )
            assert_process_alive(ctx)
            return (f"Auto vs Software concise decode rows: {results}", results)
        finally:
            navigate_to_settings(ctx)
            set_settings_choice(ctx, "图片解码", "自动")

    return run_guarded(ctx, "T2-F04-03", [FeatureId.F4], title, _run)


@register_case(
    "T2-F04-04",
    Tier.TIER2,
    [FeatureId.F4],
    "fullResolution=ON on large image retains concise tiled decode description",
)
def case_t2_f04_04(ctx: RunContext) -> CaseResult:
    title = "fullResolution=ON on large image retains concise tiled decode description"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F04-04",
            [FeatureId.F4],
            title,
            required_samples=("tile_5000x5000_above.jpg",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        navigate_to_settings(ctx)
        set_settings_switch(ctx, "全分辨率解码（更吃内存）", True)
        try:
            _, state, _ = prepare_and_open_sample(ctx, "tile_5000x5000_above.jpg", settle_s=1.8)
            check_true(state == "decoded", f"Failed to decode 5000x5000 with fullResolution=ON: {state}")
            rows, raw_texts, _ = open_more_info_sheet(ctx, "T2-F04-04", artifacts)
            concise = _assert_concise_decode_rows(rows, raw_texts, ctx)
            check_true("切块" in concise["method"], f"Expected tiled decode method, got {concise}")
            assert_process_alive(ctx)
            return (f"fullResolution=ON concise tiled rows: {concise}", concise)
        finally:
            navigate_to_settings(ctx)
            set_settings_switch(ctx, "全分辨率解码（更吃内存）", False)

    return run_guarded(ctx, "T2-F04-04", [FeatureId.F4], title, _run)


@register_case(
    "T2-F04-05",
    Tier.TIER2,
    [FeatureId.F4],
    "File without EXIF (07-svg-still.svg) hides 拍摄 section & keeps unified decode rows",
)
def case_t2_f04_05(ctx: RunContext) -> CaseResult:
    title = "File without EXIF (07-svg-still.svg) hides 拍摄 section & keeps unified decode rows"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F04-05",
            [FeatureId.F4],
            title,
            required_samples=("07-svg-still.svg",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        sel = ctx.config.selectors
        _, state, _ = prepare_and_open_sample(ctx, "07-svg-still.svg", mime="image/svg+xml")
        check_true(state == "decoded", f"Failed to decode 07-svg-still.svg: {state}")
        rows, raw_texts, _ = open_more_info_sheet(ctx, "T2-F04-05", artifacts)
        concise = _assert_concise_decode_rows(rows, raw_texts, ctx)
        fmt = rows.get(sel.metadata_format_key, "").strip()
        check_true(fmt.upper() == "SVG", f"Expected 格式='SVG', got {fmt!r}")
        fail_if("拍摄" in raw_texts, f"Unexpected '拍摄' section header for EXIF-less SVG: {raw_texts}")
        check_true(
            any("没有可读取的拍摄信息" in t for t in raw_texts),
            f"Missing no-EXIF notice in MetadataSheet for SVG: {raw_texts}",
        )
        assert_process_alive(ctx)
        return (f"SVG no-EXIF MetadataSheet clean & concise: {concise}", concise)

    return run_guarded(ctx, "T2-F04-05", [FeatureId.F4], title, _run)
