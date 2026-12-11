"""Tier 2 boundary, corner-case, and negative cases for F7 (DNG & RAW resilience / ABI matrix)."""

from __future__ import annotations

import time
from typing import Any

from agallary_e2e.models import CaseResult, FeatureId, RunContext, Tier
from agallary_e2e.registry import register_case

from ._helpers import (
    NON_EMPTY_BOUNDS,
    assert_process_alive,
    check_no_fatal_logs,
    check_true,
    dry_run_check,
    fail_if,
    navigate_to_settings,
    open_more_info_sheet,
    prepare_and_open_sample,
    read_combined_logs,
    require_adb,
    run_guarded,
    save_ui_and_shot,
    set_settings_switch,
    wait_for_node,
)


@register_case(
    "T2-F07-01",
    Tier.TIER2,
    [FeatureId.F7],
    "Corrupt DNG suite (0byte, rand4k, header_only, trunc35) fails gracefully without crash",
)
def case_t2_f07_01(ctx: RunContext) -> CaseResult:
    title = "Corrupt DNG suite (0byte, rand4k, header_only, trunc35) fails gracefully without crash"
    variants = (
        "corrupt_dng_0byte.dng",
        "corrupt_dng_rand4k.dng",
        "corrupt_dng_header_only.dng",
        "corrupt_dng_trunc35.dng",
    )
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F07-01",
            [FeatureId.F7],
            title,
            required_samples=variants,
            allow_zero_byte=("corrupt_dng_0byte.dng",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        states: dict[str, str] = {}
        for name in variants:
            xml, state, _ = prepare_and_open_sample(ctx, name, settle_s=1.0, timeout_s=8.0)
            save_ui_and_shot(ctx, f"T2-F07-01_{name}", artifacts, xml, capture_shot=False)
            if name != "corrupt_dng_trunc35.dng":
                err = adb.find_nodes(xml, text=sel.error_title, bounds_filter=NON_EMPTY_BOUNDS)
                check_true(state == "error" and bool(err), f"{name}: expected error card, got state={state}")
            else:
                check_true(state in ("decoded", "error"), f"{name}: unexpected state={state}")
            states[name] = state
            assert_process_alive(ctx)
        check_no_fatal_logs(read_combined_logs(ctx))
        return (f"Corrupt DNG suite handled cleanly: {states}", {"states": states})

    return run_guarded(ctx, "T2-F07-01", [FeatureId.F7], title, _run)


@register_case(
    "T2-F07-02",
    Tier.TIER2,
    [FeatureId.F7],
    "Real broken RAW sample (cr2_canon_350d_broken.cr2) handled gracefully without crash",
)
def case_t2_f07_02(ctx: RunContext) -> CaseResult:
    title = "Real broken RAW sample (cr2_canon_350d_broken.cr2) handled gracefully without crash"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F07-02",
            [FeatureId.F7],
            title,
            raw_checks=(("cr2_canon_350d_broken.cr2", "CR2"),),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        xml, state, _ = prepare_and_open_sample(ctx, "cr2_canon_350d_broken.cr2", settle_s=1.5, timeout_s=10.0)
        _, shot = save_ui_and_shot(ctx, "T2-F07-02", artifacts, xml)
        check_true(state in ("decoded", "error"), f"Broken CR2 hung or timed out: state={state}")
        details: dict[str, Any] = {"state": state}
        if state == "decoded" and shot is not None:
            stats = ctx.probe.roi_stats(shot)
            check_true(stats["std_luma"] > 1.0, f"Decoded broken CR2 rendered blank image: {stats}")
            details["roi_stats"] = stats
        check_no_fatal_logs(read_combined_logs(ctx))
        assert_process_alive(ctx)
        return (f"cr2_canon_350d_broken.cr2 handled cleanly (state={state})", details)

    return run_guarded(ctx, "T2-F07-02", [FeatureId.F7], title, _run)


@register_case(
    "T2-F07-03",
    Tier.TIER2,
    [FeatureId.F7],
    "Polyglot PNG disguised as .dng (polyglot_png_as.dng) sniffs PNG format",
)
def case_t2_f07_03(ctx: RunContext) -> CaseResult:
    title = "Polyglot PNG disguised as .dng (polyglot_png_as.dng) sniffs PNG format"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F07-03",
            [FeatureId.F7],
            title,
            required_samples=("polyglot_png_as.dng",),
            synthetic_categories=("polyglot",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        sel = ctx.config.selectors
        xml, state, _ = prepare_and_open_sample(ctx, "polyglot_png_as.dng", settle_s=1.0)
        check_true(state == "decoded", f"Failed to decode polyglot_png_as.dng: {state}")
        _, shot = save_ui_and_shot(ctx, "T2-F07-03", artifacts, xml)
        assert shot is not None
        stats = ctx.probe.roi_stats(shot)
        check_true(stats["std_luma"] > 3.0, f"Polyglot PNG rendered blank: {stats}")
        rows, _, _ = open_more_info_sheet(ctx, "T2-F07-03", artifacts)
        fmt = rows.get(sel.metadata_format_key, "").strip()
        check_true(fmt.upper() == "PNG", f"Expected content-sniffed 格式='PNG', got {fmt!r}")
        assert_process_alive(ctx)
        return (f"Polyglot PNG-as-DNG rendered & reported 格式={fmt}", {"rows": rows, "stats": stats})

    return run_guarded(ctx, "T2-F07-03", [FeatureId.F7], title, _run)


@register_case(
    "T2-F07-04",
    Tier.TIER2,
    [FeatureId.F7],
    "RAW 重新解码 & 旋转 90° interaction on DNG/CR2 completes without OOM or distortion",
)
def case_t2_f07_04(ctx: RunContext) -> CaseResult:
    title = "RAW 重新解码 & 旋转 90° interaction on DNG/CR2 completes without OOM or distortion"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F07-04",
            [FeatureId.F7],
            title,
            raw_checks=(("dng_leica_m9.dng", "DNG"), ("cr2_canon_eos_350d.cr2", "CR2")),
            required_selectors=("rotate_desc", "more_btn_desc", "redecode_menu_text"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors

        # 1. DNG rotate 90 + re-decode
        xml_dng, state_dng, _ = prepare_and_open_sample(ctx, "dng_leica_m9.dng", settle_s=1.5, timeout_s=12.0)
        check_true(state_dng == "decoded", f"dng_leica_m9.dng failed to decode: {state_dng}")
        rot = adb.find_nodes(xml_dng, content_desc=sel.rotate_desc, bounds_filter=NON_EMPTY_BOUNDS)
        check_true(bool(rot), "Rotate 90° button missing on DNG")
        adb.tap_node(rot[0])
        time.sleep(0.4)
        more_btn = adb.find_nodes(adb.dump_ui_xml(), content_desc=sel.more_btn_desc, bounds_filter=NON_EMPTY_BOUNDS)
        check_true(bool(more_btn), "3-dot menu button missing on DNG")
        adb.tap_node(more_btn[0])
        time.sleep(0.4)
        _, redec_item = wait_for_node(ctx, text=sel.redecode_menu_text, timeout_s=4.0)
        adb.tap_node(redec_item)
        time.sleep(2.0)
        _, shot_dng = save_ui_and_shot(ctx, "T2-F07-04_dng", artifacts)
        assert shot_dng is not None
        check_true(ctx.probe.roi_stats(shot_dng)["std_luma"] > 2.0, "DNG blank after rotate+redecode")

        # 2. CR2 double-tap zoom
        xml_cr2, state_cr2, _ = prepare_and_open_sample(ctx, "cr2_canon_eos_350d.cr2", settle_s=1.5, timeout_s=12.0)
        check_true(state_cr2 == "decoded", f"cr2_canon_eos_350d.cr2 failed to decode: {state_cr2}")
        w, h = ctx.probe._screen_dims(xml_cr2)
        adb.tap_xy(w // 2, h // 2)
        time.sleep(0.08)
        adb.tap_xy(w // 2, h // 2)
        time.sleep(1.0)
        _, shot_cr2 = save_ui_and_shot(ctx, "T2-F07-04_cr2", artifacts)
        assert shot_cr2 is not None
        check_true(ctx.probe.roi_stats(shot_cr2)["std_luma"] > 2.0, "CR2 blank after zoom")

        check_no_fatal_logs(read_combined_logs(ctx))
        assert_process_alive(ctx)
        return ("DNG rotate+redecode and CR2 zoom succeeded without OOM/error", {})

    return run_guarded(ctx, "T2-F07-04", [FeatureId.F7], title, _run)


@register_case(
    "T2-F07-05",
    Tier.TIER2,
    [FeatureId.F7],
    "High-MP RAWs (NEF D3200 22.6MB, CR3 M50 20.9MB) respect BitmapBudget under fullResolution=ON",
    requires_arm64_for_full_raw=True,
)
def case_t2_f07_05(ctx: RunContext) -> CaseResult:
    title = "High-MP RAWs (NEF D3200 22.6MB, CR3 M50 20.9MB) respect BitmapBudget under fullResolution=ON"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F07-05",
            [FeatureId.F7],
            title,
            raw_checks=(("nef_nikon_d3200.nef", "NEF"), ("cr3_canon_eos_m50.cr3", "CR3")),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        navigate_to_settings(ctx)
        set_settings_switch(ctx, "全分辨率解码（更吃内存）", True)
        mem_snapshots: dict[str, dict[str, int]] = {}
        try:
            for name in ("nef_nikon_d3200.nef", "cr3_canon_eos_m50.cr3"):
                xml, state, _ = prepare_and_open_sample(ctx, name, settle_s=2.0, timeout_s=15.0)
                check_true(state == "decoded", f"{name} failed under fullResolution=ON: {state}")
                _, shot = save_ui_and_shot(ctx, f"T2-F07-05_{name}", artifacts, xml)
                assert shot is not None
                check_true(ctx.probe.roi_stats(shot)["std_luma"] > 2.0, f"{name} rendered blank")
                mem = adb.get_meminfo(ctx.pkg)
                mem_snapshots[name] = mem
                fail_if(mem.get("total_pss_kb", 0) <= 0, f"Invalid meminfo for {name}: {mem}")
                logs = read_combined_logs(ctx)
                fail_if("trying to draw too large" in logs, f"Canvas bitmap limit exceeded on {name}")
                check_no_fatal_logs(logs)
                assert_process_alive(ctx)
            return (f"High-MP RAWs respected BitmapBudget: {mem_snapshots}", mem_snapshots)
        finally:
            navigate_to_settings(ctx)
            set_settings_switch(ctx, "全分辨率解码（更吃内存）", False)

    return run_guarded(ctx, "T2-F07-05", [FeatureId.F7], title, _run)


@register_case(
    "T2-F07-06",
    Tier.TIER2,
    [FeatureId.F7],
    "HTML error page renamed .dng rejected gracefully with error card",
)
def case_t2_f07_06(ctx: RunContext) -> CaseResult:
    title = "HTML error page renamed .dng rejected gracefully with error card"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F07-06",
            [FeatureId.F7],
            title,
            required_selectors=("error_title",),
            extra_details={"runtime_gen": "fake_html.dng"},
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        fake_dng = ctx.artifact_path("fake_html.dng")
        fake_dng.write_bytes(b"<!DOCTYPE html><html><head><title>404</title></head><body>Not Found</body></html>")
        xml, state, _ = prepare_and_open_sample(ctx, fake_dng, settle_s=1.0, timeout_s=8.0)
        save_ui_and_shot(ctx, "T2-F07-06", artifacts, xml)
        err = adb.find_nodes(xml, text=sel.error_title, bounds_filter=NON_EMPTY_BOUNDS)
        check_true(state == "error" and bool(err), f"Expected error card for fake_html.dng, got state={state}")
        check_no_fatal_logs(read_combined_logs(ctx))
        assert_process_alive(ctx)
        return ("HTML payload disguised as .dng rejected gracefully", {"state": state})

    return run_guarded(ctx, "T2-F07-06", [FeatureId.F7], title, _run)
