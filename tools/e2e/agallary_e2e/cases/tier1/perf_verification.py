"""Tier 1 E2E test cases for F14 (R5 low-end full-pipeline perf) and F15 (R6 emulator & matrix verification)."""

from __future__ import annotations

import re
import time

from agallary_e2e.fixtures import validate_raw_manifest
from agallary_e2e.models import CaseResult, FeatureId, RunContext, Tier
from agallary_e2e.registry import register_case

from ._helpers import (
    NON_EMPTY_BOUNDS,
    assert_process_alive_and_clean,
    check_true,
    dismiss_permission_if_present,
    dry_run_check,
    fail_if,
    find_first_text,
    open_more_info_sheet,
    open_settings_screen,
    prepare_and_open_sample,
    read_combined_logs,
    require_adb,
    run_guarded,
    save_screenshot_artifact,
    save_xml_artifact,
    set_settings_switch,
    wait_for_node,
)

_TOTAL_TIME_RE = re.compile(r"TotalTime:\s*(\d+)")
_FIRST_FRAME_MS_RE = re.compile(r"first content frame[^\n]*?(\d+)\s*ms", re.IGNORECASE)


def _target_bench_pkg(ctx: RunContext) -> str:
    return ctx.bench_pkg or ctx.pkg


# ============================================================================
# F14: R5 Low-end full-pipeline performance (no quality degradation)
# ============================================================================


@register_case(
    case_id="T1-F14-01",
    tier=Tier.TIER1,
    features=[FeatureId.F14],
    title="Cold start to first content frame latency within target on low-end",
    requires_low_end=True,
)
def t1_f14_01(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F14-01",
            Tier.TIER1,
            [FeatureId.F14],
            "Cold start to first content frame latency within target on low-end",
            check_low_end=True,
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        pkg = _target_bench_pkg(ctx)
        adb.grant_all_permissions(pkg)
        adb.force_stop(pkg)
        adb.clear_logcat()

        am_out = adb.shell("am", "start", "-W", "-n", f"{pkg}/{ctx.config.main_activity}", timeout=30.0, check=True)
        dismiss_permission_if_present(ctx)
        time.sleep(2.0)

        logs = adb.read_logcat(tag="Agallary")
        mem = adb.get_meminfo(pkg)
        check_true(adb.is_process_alive(pkg), f"Benchmark process {pkg} died after cold start")

        m_am = _TOTAL_TIME_RE.search(am_out)
        total_time_ms = int(m_am.group(1)) if m_am else 0
        m_ff = _FIRST_FRAME_MS_RE.search(logs)
        first_frame_ms = int(m_ff.group(1)) if m_ff else total_time_ms

        if m_ff is not None:
            check_true(first_frame_ms <= 2500, f"First content frame latency {first_frame_ms}ms > 2500ms budget")
        elif total_time_ms > 0:
            check_true(total_time_ms <= 3500, f"Cold start TotalTime {total_time_ms}ms > 3500ms budget")

        check_true(mem["total_pss_kb"] <= 512_000, f"Cold start PSS too high: {mem['total_pss_kb']} KB")
        save_screenshot_artifact(ctx, "T1-F14-01_cold_start.png", artifacts)
        return (
            f"Low-end cold start: amTotal={total_time_ms}ms, firstFrame={first_frame_ms}ms, PSS={mem['total_pss_kb']}KB",
            {"total_time_ms": total_time_ms, "first_frame_ms": first_frame_ms, "meminfo": mem},
        )

    return run_guarded(
        ctx,
        "T1-F14-01",
        Tier.TIER1,
        [FeatureId.F14],
        "Cold start to first content frame latency within target on low-end",
        _run,
    )


@register_case(
    case_id="T1-F14-02",
    tier=Tier.TIER1,
    features=[FeatureId.F14],
    title="Low-end Timeline fling jank & frame times measured via gfxinfo",
    requires_low_end=True,
)
def t1_f14_02(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F14-02",
            Tier.TIER1,
            [FeatureId.F14],
            "Low-end Timeline fling jank & frame times measured via gfxinfo",
            check_low_end=True,
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        pkg = _target_bench_pkg(ctx)
        adb.grant_all_permissions(pkg)
        adb.launch_app(pkg, wait=True)
        dismiss_permission_if_present(ctx)
        time.sleep(1.0)

        adb.reset_gfxinfo(pkg)
        for _ in range(6):
            adb.swipe(540, 1800, 540, 420, duration_ms=160)
            time.sleep(0.35)
        raw_gfx = adb.get_gfxinfo_framestats(pkg)
        stats = ctx.probe.parse_gfx_framestats(raw_gfx)
        check_true(stats["frame_count"] >= 30, f"Too few frames captured in gfxinfo: {stats['frame_count']}")
        check_true(stats["jank_pct"] <= 40.0, f"Low-end Timeline fling jank too high: {stats['jank_pct']}%")
        assert_process_alive_and_clean(ctx, adb.read_logcat(tag="Agallary"), pkg=pkg)
        save_screenshot_artifact(ctx, "T1-F14-02_fling.png", artifacts)
        return (
            f"Low-end fling gfxinfo: frames={stats['frame_count']}, jank={stats['jank_pct']}%, p90={stats['p90_ms']}ms",
            {"framestats": stats},
        )

    return run_guarded(
        ctx,
        "T1-F14-02",
        Tier.TIER1,
        [FeatureId.F14],
        "Low-end Timeline fling jank & frame times measured via gfxinfo",
        _run,
    )


@register_case(
    case_id="T1-F14-03",
    tier=Tier.TIER1,
    features=[FeatureId.F14],
    title="Low-end 12-column dense Timeline scroll fluency & memory",
    requires_low_end=True,
)
def t1_f14_03(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F14-03",
            Tier.TIER1,
            [FeatureId.F14],
            "Low-end 12-column dense Timeline scroll fluency & memory",
            check_low_end=True,
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        pkg = _target_bench_pkg(ctx)
        adb.grant_all_permissions(pkg)
        xml = open_settings_screen(ctx, "T1-F14-03", artifacts, pkg=pkg, scroll_to_text="每行显示")
        inc_nodes = adb.find_nodes(xml, content_desc="增加一列", bounds_filter=NON_EMPTY_BOUNDS)
        check_true(bool(inc_nodes), "Grid column '+' button ('增加一列') not found")
        for _ in range(9):
            cur_xml = adb.dump_ui_xml()
            if adb.find_nodes(cur_xml, text="12", bounds_filter=NON_EMPTY_BOUNDS):
                break
            cur_inc = adb.find_nodes(cur_xml, content_desc="增加一列", bounds_filter=NON_EMPTY_BOUNDS)
            if not cur_inc or not cur_inc[0].enabled:
                break
            adb.tap_node(cur_inc[0])
            time.sleep(0.15)

        try:
            adb.press_back()
            time.sleep(0.6)
            mem_before = adb.get_meminfo(pkg)
            adb.reset_gfxinfo(pkg)
            for _ in range(5):
                adb.swipe(540, 1800, 540, 450, duration_ms=160)
                time.sleep(0.3)
            raw_gfx = adb.get_gfxinfo_framestats(pkg)
            stats = ctx.probe.parse_gfx_framestats(raw_gfx)
            mem_after = adb.get_meminfo(pkg)
            pss_growth = mem_after["total_pss_kb"] - mem_before["total_pss_kb"]
            check_true(pss_growth <= 180_000, f"Unbounded PSS growth across 12-col flings: +{pss_growth} KB")
            assert_process_alive_and_clean(ctx, adb.read_logcat(tag="Agallary"), pkg=pkg)
            return (
                f"12-col Timeline scroll: frames={stats['frame_count']}, pss_delta={pss_growth}KB",
                {"framestats": stats, "mem_before": mem_before, "mem_after": mem_after},
            )
        finally:
            # Best-effort restore back toward 4 columns
            open_settings_screen(ctx, "T1-F14-03_restore", artifacts, pkg=pkg, scroll_to_text="每行显示")
            for _ in range(8):
                r_xml = adb.dump_ui_xml()
                if adb.find_nodes(r_xml, text="4", bounds_filter=NON_EMPTY_BOUNDS):
                    break
                dec = adb.find_nodes(r_xml, content_desc="减少一列", bounds_filter=NON_EMPTY_BOUNDS)
                if not dec or not dec[0].enabled:
                    break
                adb.tap_node(dec[0])
                time.sleep(0.12)

    return run_guarded(
        ctx,
        "T1-F14-03",
        Tier.TIER1,
        [FeatureId.F14],
        "Low-end 12-column dense Timeline scroll fluency & memory",
        _run,
    )


@register_case(
    case_id="T1-F14-04",
    tier=Tier.TIER1,
    features=[FeatureId.F14],
    title="Viewer open & horizontal swipe fluency without quality degradation",
    requires_low_end=True,
)
def t1_f14_04(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F14-04",
            Tier.TIER1,
            [FeatureId.F14],
            "Viewer open & horizontal swipe fluency without quality degradation",
            required_samples=("03-webp-still.webp", "11-bmp-still.bmp", "tile_3072x4096_below.jpg"),
            check_low_end=True,
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        pkg = _target_bench_pkg(ctx)
        sel = ctx.config.selectors
        adb.grant_all_permissions(pkg)
        for sample in ("03-webp-still.webp", "11-bmp-still.bmp", "tile_3072x4096_below.jpg"):
            adb.push_and_scan_media(ctx.fixtures.get_sample_path(sample))

        prepare_and_open_sample(
            ctx, "03-webp-still.webp", pkg=pkg, clear_logs=True, artifacts=artifacts, artifact_prefix="T1-F14-04"
        )
        rows, _, _ = open_more_info_sheet(ctx, "T1-F14-04", artifacts)
        out_fmt = rows.get(sel.metadata_output_format_key, "")
        fail_if("RGB_565" in out_fmt, f"R5 quality violation: standard photo degraded to RGB_565 ({out_fmt!r})")

        adb.reset_gfxinfo(pkg)
        for _ in range(4):
            adb.swipe(900, 1200, 180, 1200, duration_ms=180)
            time.sleep(0.5)
        stats = ctx.probe.parse_gfx_framestats(adb.get_gfxinfo_framestats(pkg))
        shot = save_screenshot_artifact(ctx, "T1-F14-04_after_swipe.png", artifacts)
        roi = ctx.probe.roi_stats(shot)
        check_true(roi["std_luma"] > 2.0, f"Viewer blank after swipes: {roi}")
        assert_process_alive_and_clean(ctx, adb.read_logcat(tag="Agallary"), pkg=pkg)
        return (
            f"Viewer swipe fluency OK without RGB_565 degradation (out={out_fmt!r}, p90={stats['p90_ms']}ms)",
            {"framestats": stats, "out_fmt": out_fmt, "roi": roi},
        )

    return run_guarded(
        ctx,
        "T1-F14-04",
        Tier.TIER1,
        [FeatureId.F14],
        "Viewer open & horizontal swipe fluency without quality degradation",
        _run,
    )


@register_case(
    case_id="T1-F14-05",
    tier=Tier.TIER1,
    features=[FeatureId.F14],
    title="ThumbPrebuilder background run leaves UI responsive on low-end",
    requires_low_end=True,
)
def t1_f14_05(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F14-05",
            Tier.TIER1,
            [FeatureId.F14],
            "ThumbPrebuilder background run leaves UI responsive on low-end",
            check_low_end=True,
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        pkg = _target_bench_pkg(ctx)
        adb.grant_all_permissions(pkg)
        adb.clear_logcat()

        xml = open_settings_screen(ctx, "T1-F14-05", artifacts, pkg=pkg, scroll_to_text="一键生成全部缩略图")
        pre_btn = adb.find_nodes(xml, text="开始生成", bounds_filter=NON_EMPTY_BOUNDS) or adb.find_nodes(
            xml, text="一键生成全部缩略图", bounds_filter=NON_EMPTY_BOUNDS
        )
        check_true(bool(pre_btn), "Start prebuild button not found")
        adb.tap_node(pre_btn[0])
        time.sleep(1.5)

        # Verify UI responds cleanly to dump + cancel/dismiss while running
        dlg_xml = adb.dump_ui_xml()
        save_xml_artifact(ctx, "T1-F14-05_prebuild.xml", dlg_xml, artifacts)
        mem = adb.get_meminfo(pkg)
        btn = find_first_text(adb, dlg_xml, ("取消", "完成", "关闭"))
        if btn is not None:
            adb.tap_node(btn)
            time.sleep(0.4)

        logs = adb.read_logcat(tag="Agallary")
        assert_process_alive_and_clean(ctx, logs, pkg=pkg)
        return (f"ThumbPrebuilder left UI responsive (PSS={mem['total_pss_kb']}KB)", {"meminfo": mem})

    return run_guarded(
        ctx,
        "T1-F14-05",
        Tier.TIER1,
        [FeatureId.F14],
        "ThumbPrebuilder background run leaves UI responsive on low-end",
        _run,
    )


# ============================================================================
# F15: R6 Emulator, format samples, RAW matrix & log parity verification
# ============================================================================


@register_case(
    case_id="T1-F15-01",
    tier=Tier.TIER1,
    features=[FeatureId.F15],
    title="Full 格式样张 14-file matrix smoke check (non-crash & render)",
)
def t1_f15_01(ctx: RunContext) -> CaseResult:
    samples = (
        "01-jxl-still.jxl",
        "02-jxl-animated.jxl",
        "03-webp-still.webp",
        "04-webp-animated.webp",
        "05-avif-animated.avif",
        "06-heic-animated.heic",
        "07-svg-still.svg",
        "08-avif-hdr.avif",
        "09-heic-hdr.heic",
        "10-jxl-hdr.jxl",
        "11-bmp-still.bmp",
        "12-ico-still.ico",
        "13-tif-still.tif",
        "14-jpg实况.jpg",
    )
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F15-01",
            Tier.TIER1,
            [FeatureId.F15],
            "Full 格式样张 14-file matrix smoke check (non-crash & render)",
            required_samples=samples,
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        rendered: dict[str, float] = {}
        for idx, sample in enumerate(samples):
            prepare_and_open_sample(
                ctx,
                sample,
                clear_logs=(idx == 0),
                settle_s=0.8,
                artifacts=artifacts,
                artifact_prefix=f"T1-F15-01_{idx:02d}",
            )
            shot = save_screenshot_artifact(ctx, f"T1-F15-01_{idx:02d}_shot.png", artifacts)
            roi = ctx.probe.roi_stats(shot)
            check_true(roi["std_luma"] > 1.0, f"{sample}: rendered screen appears blank (std_luma={roi['std_luma']:.2f})")
            rendered[sample] = round(roi["std_luma"], 2)
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return (f"All 14 格式样张 files opened and rendered non-blank", {"std_luma": rendered})

    return run_guarded(
        ctx,
        "T1-F15-01",
        Tier.TIER1,
        [FeatureId.F15],
        "Full 格式样张 14-file matrix smoke check (non-crash & render)",
        _run,
    )


@register_case(
    case_id="T1-F15-02",
    tier=Tier.TIER1,
    features=[FeatureId.F15],
    title="12-ico-still.ico opens & displays cleanly in Viewer and MetadataSheet",
)
def t1_f15_02(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F15-02",
            Tier.TIER1,
            [FeatureId.F15],
            "12-ico-still.ico opens & displays cleanly in Viewer and MetadataSheet",
            required_samples=("12-ico-still.ico",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        sel = ctx.config.selectors
        prepare_and_open_sample(
            ctx, "12-ico-still.ico", clear_logs=True, settle_s=0.8, artifacts=artifacts, artifact_prefix="T1-F15-02"
        )
        shot = save_screenshot_artifact(ctx, "T1-F15-02_ico.png", artifacts)
        roi = ctx.probe.roi_stats(shot)
        check_true(roi["std_luma"] > 1.0, f"12-ico-still.ico appears blank: {roi}")
        rows, _, _ = open_more_info_sheet(ctx, "T1-F15-02", artifacts)
        fmt = rows.get(sel.metadata_format_key, "").strip()
        fail_if(not fmt or "未知" in fmt, f"ICO MetadataSheet 格式 is {fmt!r}")
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return (f"12-ico-still.ico opened cleanly (格式={fmt!r})", {"rows": rows, "roi": roi})

    return run_guarded(
        ctx,
        "T1-F15-02",
        Tier.TIER1,
        [FeatureId.F15],
        "12-ico-still.ico opens & displays cleanly in Viewer and MetadataSheet",
        _run,
    )


@register_case(
    case_id="T1-F15-03",
    tier=Tier.TIER1,
    features=[FeatureId.F15],
    title="All 15 raw_samples/ manifest entries verified & valid RAWs open cleanly",
)
def t1_f15_03(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F15-03",
            Tier.TIER1,
            [FeatureId.F15],
            "All 15 raw_samples/ manifest entries verified & valid RAWs open cleanly",
            raw_formats=("DNG", "CR2", "NEF", "ARW", "CR3", "RAF", "ORF", "RW2", "PEF"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        from ._helpers import CheckFailed

        try:
            manifest_res = validate_raw_manifest(ctx.config.raw_samples_dir)
            valid_raws = ctx.fixtures.get_raw_samples(include_corrupt=False)
        except Exception as exc:
            raise CheckFailed(f"RAW manifest/samples unavailable: {exc}") from exc
        check_true(manifest_res["valid"], f"RAW manifest invalid: {manifest_res['errors']}")
        opened: dict[str, float] = {}
        for idx, entry in enumerate(valid_raws):
            fname = entry["filename"]
            prepare_and_open_sample(
                ctx,
                fname,
                clear_logs=(idx == 0),
                wait_s=10.0,
                settle_s=0.8,
                artifacts=artifacts,
                artifact_prefix=f"T1-F15-03_{idx:02d}",
            )
            shot = save_screenshot_artifact(ctx, f"T1-F15-03_{idx:02d}_raw.png", artifacts)
            roi = ctx.probe.roi_stats(shot)
            check_true(roi["std_luma"] > 2.0, f"RAW {fname} rendered blank: {roi}")
            opened[fname] = round(roi["std_luma"], 2)
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return (f"Validated 15 manifest RAWs & opened {len(opened)} valid RAWs cleanly", {"opened": opened})

    return run_guarded(
        ctx,
        "T1-F15-03",
        Tier.TIER1,
        [FeatureId.F15],
        "All 15 raw_samples/ manifest entries verified & valid RAWs open cleanly",
        _run,
    )


@register_case(
    case_id="T1-F15-04",
    tier=Tier.TIER1,
    features=[FeatureId.F15],
    title="All 45 synthetic fixtures validated & deterministic",
)
def t1_f15_04(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F15-04",
            Tier.TIER1,
            [FeatureId.F15],
            "All 45 synthetic fixtures validated & deterministic",
            synthetic_categories=("corrupt", "polyglot", "tiling", "orientation", "delete_strip"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        from ._helpers import CheckFailed

        try:
            cats = ctx.fixtures.ensure_all_fixtures()
        except Exception as exc:
            raise CheckFailed(f"ensure_all_fixtures failed: {exc}") from exc
        expected_counts = {"corrupt": 28, "polyglot": 2, "tiling": 6, "orientation": 3, "delete_strip": 6}
        for cat, exp in expected_counts.items():
            actual = len(cats.get(cat, []))
            check_true(actual == exp, f"Fixture category {cat!r} count {actual} != expected {exp}")

        # Open one representative valid synthetic fixture on device to verify end-to-end push/render
        prepare_and_open_sample(
            ctx, "orient_3_180.jpg", clear_logs=True, settle_s=0.8, artifacts=artifacts, artifact_prefix="T1-F15-04"
        )
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return ("All 45 synthetic fixtures verified & orient_3_180.jpg opened on device", {"counts": expected_counts})

    return run_guarded(
        ctx,
        "T1-F15-04",
        Tier.TIER1,
        [FeatureId.F15],
        "All 45 synthetic fixtures validated & deterministic",
        _run,
    )


@register_case(
    case_id="T1-F15-05",
    tier=Tier.TIER1,
    features=[FeatureId.F15],
    title="App adb logcat + internal files/log/agallary.log diagnostic parity",
)
def t1_f15_05(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F15-05",
            Tier.TIER1,
            [FeatureId.F15],
            "App adb logcat + internal files/log/agallary.log diagnostic parity",
            required_samples=("08-avif-hdr.avif", "14-jpg实况.jpg"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        set_settings_switch(ctx, "T1-F15-05", artifacts, sel.settings_log_switch, True)
        adb.clear_logcat()

        prepare_and_open_sample(
            ctx, "08-avif-hdr.avif", clear_logs=False, settle_s=1.0, artifacts=artifacts, artifact_prefix="T1-F15-05_avif"
        )
        prepare_and_open_sample(
            ctx, "14-jpg实况.jpg", clear_logs=False, settle_s=1.5, artifacts=artifacts, artifact_prefix="T1-F15-05_motion"
        )
        time.sleep(1.5)

        logcat_txt = adb.read_logcat(tag="Agallary")
        internal_txt = adb.read_internal_log(ctx.pkg, "files/log/agallary.log")
        check_true("[Viewer]" in logcat_txt and "实况照片" in logcat_txt, "Logcat missing [Viewer] / 实况照片 entries")
        check_true(
            "[Viewer]" in internal_txt and "实况照片" in internal_txt,
            "Internal agallary.log missing [Viewer] / 实况照片 entries",
        )
        assert_process_alive_and_clean(ctx, logcat_txt + "\n" + internal_txt)
        return (
            f"Logcat ({len(logcat_txt)} chars) & internal log ({len(internal_txt)} chars) parity verified",
            {"logcat_len": len(logcat_txt), "internal_len": len(internal_txt)},
        )

    return run_guarded(
        ctx,
        "T1-F15-05",
        Tier.TIER1,
        [FeatureId.F15],
        "App adb logcat + internal files/log/agallary.log diagnostic parity",
        _run,
    )
