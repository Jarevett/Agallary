"""Tier 1 E2E test cases for F1 (top-left badges), F2 (3-dot speed -> Dock), F3 (tiled/format detection), and F4 (unified decode descriptions)."""

from __future__ import annotations

import re

from agallary_e2e.models import CaseResult, FeatureId, RunContext, Tier
from agallary_e2e.registry import register_case

from ._helpers import (
    assert_no_forbidden_top_badges,
    assert_process_alive_and_clean,
    check_true,
    dry_run_check,
    fail_if,
    get_duration_row,
    open_more_info_sheet,
    open_three_dot_menu,
    prepare_and_open_sample,
    read_combined_logs,
    require_adb,
    run_guarded,
    set_settings_switch,
    wait_for_node,
)

_DURATION_RE = re.compile(r"\d+\s*ms", re.IGNORECASE)
_MP_RE = re.compile(r"([\d.]+)\s*MP", re.IGNORECASE)


def _assert_concise_decode_fields(ctx: RunContext, rows: dict[str, str], raw_texts: list[str], sample_name: str) -> None:
    sel = ctx.config.selectors
    method_val = rows.get(sel.metadata_decode_method_key, "").strip()
    check_true(bool(method_val), f"{sample_name}: MetadataSheet missing {sel.metadata_decode_method_key!r}")
    fail_if("未知" in method_val or "null" in method_val.lower(), f"{sample_name}: invalid 解码方式={method_val!r}")
    check_true(len(method_val) <= 48 and "\n" not in method_val, f"{sample_name}: verbose 解码方式={method_val!r}")

    dur_val = get_duration_row(rows, raw_texts, sel.metadata_duration_keys)
    check_true(bool(_DURATION_RE.search(dur_val)), f"{sample_name}: missing/invalid duration in Dock: {dur_val!r}")

    detail_val = rows.get(sel.metadata_decode_detail_key, "").strip()
    if detail_val:
        fail_if(
            "未知" in detail_val or "null" in detail_val.lower() or "Exception" in detail_val,
            f"{sample_name}: unpolished 解码说明={detail_val!r}",
        )
        check_true(len(detail_val) <= 80 and "\n" not in detail_val, f"{sample_name}: verbose 解码说明={detail_val!r}")


# ============================================================================
# F1: R1 Top-left badge cleanup (HDR only)
# ============================================================================


@register_case(
    case_id="T1-F01-01",
    tier=Tier.TIER1,
    features=[FeatureId.F1],
    title="Still JPEG top-left badges clean & decode method in Dock",
)
def t1_f01_01(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F01-01",
            Tier.TIER1,
            [FeatureId.F1],
            "Still JPEG top-left badges clean & decode method in Dock",
            required_samples=("tile_3072x4096_below.jpg",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        sel = ctx.config.selectors
        xml, _, _ = prepare_and_open_sample(
            ctx, "tile_3072x4096_below.jpg", artifacts=artifacts, artifact_prefix="T1-F01-01"
        )
        badges = assert_no_forbidden_top_badges(ctx, xml, expect_hdr=False)
        check_true(len(badges) == 0, f"Expected 0 top-left badges on SDR still JPEG, got {badges!r}")
        rows, raw_texts, info_desc = open_more_info_sheet(ctx, "T1-F01-01", artifacts)
        method_val = rows.get(sel.metadata_decode_method_key, "").strip()
        check_true(bool(method_val), "Dock MetadataSheet missing '解码方式'")
        logs = read_combined_logs(ctx)
        assert_process_alive_and_clean(ctx, logs)
        return (
            f"Top-left badges clean ({badges}), Dock 解码方式={method_val!r}",
            {"badges": badges, "metadata_rows": rows, "info_desc": info_desc, "raw_texts": raw_texts},
        )

    return run_guarded(
        ctx, "T1-F01-01", Tier.TIER1, [FeatureId.F1], "Still JPEG top-left badges clean & decode method in Dock", _run
    )


@register_case(
    case_id="T1-F01-02",
    tier=Tier.TIER1,
    features=[FeatureId.F1],
    title="Still WebP top-left empty of decode badges & Dock shows decode info",
)
def t1_f01_02(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F01-02",
            Tier.TIER1,
            [FeatureId.F1],
            "Still WebP top-left empty of decode badges & Dock shows decode info",
            required_samples=("03-webp-still.webp",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        sel = ctx.config.selectors
        xml, _, _ = prepare_and_open_sample(
            ctx, "03-webp-still.webp", artifacts=artifacts, artifact_prefix="T1-F01-02"
        )
        badges = assert_no_forbidden_top_badges(ctx, xml, expect_hdr=False)
        check_true(len(badges) == 0, f"Expected 0 top-left badges on SDR still WebP, got {badges!r}")
        rows, raw_texts, _ = open_more_info_sheet(ctx, "T1-F01-02", artifacts)
        check_true(bool(rows.get(sel.metadata_decode_method_key, "").strip()), "Missing '解码方式' in Dock")
        dur = get_duration_row(rows, raw_texts, sel.metadata_duration_keys)
        check_true(bool(_DURATION_RE.search(dur)), f"Missing decode duration in Dock: {dur!r}")
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return (
            f"SDR WebP top-left badges empty; Dock shows 解码方式={rows.get('解码方式')!r}, dur={dur!r}",
            {"badges": badges, "metadata_rows": rows},
        )

    return run_guarded(
        ctx,
        "T1-F01-02",
        Tier.TIER1,
        [FeatureId.F1],
        "Still WebP top-left empty of decode badges & Dock shows decode info",
        _run,
    )


@register_case(
    case_id="T1-F01-03",
    tier=Tier.TIER1,
    features=[FeatureId.F1],
    title="HDR AVIF top-left shows ONLY HDR badge",
)
def t1_f01_03(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F01-03",
            Tier.TIER1,
            [FeatureId.F1],
            "HDR AVIF top-left shows ONLY HDR badge",
            required_samples=("08-avif-hdr.avif",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        sel = ctx.config.selectors
        set_settings_switch(ctx, "T1-F01-03", artifacts, "HDR 显示", True)
        xml, _, _ = prepare_and_open_sample(
            ctx, "08-avif-hdr.avif", artifacts=artifacts, artifact_prefix="T1-F01-03"
        )
        badges = assert_no_forbidden_top_badges(ctx, xml, expect_hdr=True)
        check_true(badges == ["HDR"], f"Expected top-left badges == ['HDR'], got {badges!r}")
        rows, raw_texts, _ = open_more_info_sheet(ctx, "T1-F01-03", artifacts)
        check_true(bool(rows.get(sel.metadata_decode_method_key, "").strip()), "Missing '解码方式' in Dock")
        dur = get_duration_row(rows, raw_texts, sel.metadata_duration_keys)
        check_true(bool(_DURATION_RE.search(dur)), f"Missing duration in Dock: {dur!r}")
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return ("HDR AVIF top-left has ONLY ['HDR']", {"badges": badges, "metadata_rows": rows})

    return run_guarded(ctx, "T1-F01-03", Tier.TIER1, [FeatureId.F1], "HDR AVIF top-left shows ONLY HDR badge", _run)


@register_case(
    case_id="T1-F01-04",
    tier=Tier.TIER1,
    features=[FeatureId.F1],
    title="HDR HEIC and JXL top-left retain ONLY HDR badge",
)
def t1_f01_04(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F01-04",
            Tier.TIER1,
            [FeatureId.F1],
            "HDR HEIC and JXL top-left retain ONLY HDR badge",
            required_samples=("09-heic-hdr.heic", "10-jxl-hdr.jxl"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        sel = ctx.config.selectors
        set_settings_switch(ctx, "T1-F01-04", artifacts, "HDR 显示", True)
        results_map: dict[str, dict] = {}
        for idx, sample in enumerate(("09-heic-hdr.heic", "10-jxl-hdr.jxl")):
            xml, _, _ = prepare_and_open_sample(
                ctx, sample, artifacts=artifacts, artifact_prefix=f"T1-F01-04_{idx}"
            )
            badges = assert_no_forbidden_top_badges(ctx, xml, expect_hdr=True)
            check_true(badges == ["HDR"], f"{sample}: expected ['HDR'], got {badges!r}")
            rows, _, _ = open_more_info_sheet(ctx, f"T1-F01-04_{idx}", artifacts)
            check_true(bool(rows.get(sel.metadata_decode_method_key, "").strip()), f"{sample}: missing '解码方式'")
            results_map[sample] = {"badges": badges, "decode_method": rows.get(sel.metadata_decode_method_key)}
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return ("Both HDR HEIC & JXL retain ONLY HDR badge", results_map)

    return run_guarded(
        ctx, "T1-F01-04", Tier.TIER1, [FeatureId.F1], "HDR HEIC and JXL top-left retain ONLY HDR badge", _run
    )


@register_case(
    case_id="T1-F01-05",
    tier=Tier.TIER1,
    features=[FeatureId.F1],
    title="Large tiled JPEG top-left removes 区域切块解码 badge",
)
def t1_f01_05(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F01-05",
            Tier.TIER1,
            [FeatureId.F1],
            "Large tiled JPEG top-left removes 区域切块解码 badge",
            required_samples=("tile_5000x5000_above.jpg",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        sel = ctx.config.selectors
        xml, _, _ = prepare_and_open_sample(
            ctx, "tile_5000x5000_above.jpg", artifacts=artifacts, artifact_prefix="T1-F01-05", wait_s=10.0
        )
        logs = read_combined_logs(ctx)
        check_true("[Tile] attach" in logs, "Expected [Tile] attach in logs for 5000x5000 image")
        badges = assert_no_forbidden_top_badges(ctx, xml, expect_hdr=False)
        check_true(len(badges) == 0, f"Expected 0 top-left badges on SDR still JPEG, got {badges!r}")
        rows, _, _ = open_more_info_sheet(ctx, "T1-F01-05", artifacts)
        method_val = rows.get(sel.metadata_decode_method_key, "")
        check_true("切块" in method_val, f"Expected tiled decode in Dock 解码方式, got {method_val!r}")
        assert_process_alive_and_clean(ctx, logs)
        return (f"Tiled JPEG top-left clean ({badges}), Dock={method_val!r}", {"badges": badges, "rows": rows})

    return run_guarded(
        ctx, "T1-F01-05", Tier.TIER1, [FeatureId.F1], "Large tiled JPEG top-left removes 区域切块解码 badge", _run
    )


# ============================================================================
# F2: R1 Three-dot menu speed move to Dock
# ============================================================================


@register_case(
    case_id="T1-F02-01",
    tier=Tier.TIER1,
    features=[FeatureId.F2],
    title="Viewer 3-dot menu omits decode speed on still JPEG",
)
def t1_f02_01(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F02-01",
            Tier.TIER1,
            [FeatureId.F2],
            "Viewer 3-dot menu omits decode speed on still JPEG",
            required_samples=("tile_3072x4096_below.jpg",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        sel = ctx.config.selectors
        prepare_and_open_sample(ctx, "tile_3072x4096_below.jpg", artifacts=artifacts, artifact_prefix="T1-F02-01")
        menu_items, speed_hits, _ = open_three_dot_menu(ctx, "T1-F02-01", artifacts)
        texts = [m["text"] for m in menu_items]
        check_true(sel.redecode_menu_text in texts, f"Missing {sel.redecode_menu_text!r} in menu: {texts}")
        check_true("另存为" in texts, f"Missing '另存为' in menu: {texts}")
        fail_if(bool(speed_hits), f"3-dot menu still contains decode speed entry: {speed_hits!r}")
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return (f"3-dot menu clean (items={texts})", {"menu_items": texts})

    return run_guarded(
        ctx, "T1-F02-01", Tier.TIER1, [FeatureId.F2], "Viewer 3-dot menu omits decode speed on still JPEG", _run
    )


@register_case(
    case_id="T1-F02-02",
    tier=Tier.TIER1,
    features=[FeatureId.F2],
    title="Decode speed moved to Dock MetadataSheet on JPEG",
)
def t1_f02_02(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F02-02",
            Tier.TIER1,
            [FeatureId.F2],
            "Decode speed moved to Dock MetadataSheet on JPEG",
            required_samples=("tile_3072x4096_below.jpg",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        sel = ctx.config.selectors
        prepare_and_open_sample(ctx, "tile_3072x4096_below.jpg", artifacts=artifacts, artifact_prefix="T1-F02-02")
        rows, raw_texts, _ = open_more_info_sheet(ctx, "T1-F02-02", artifacts)
        dur = get_duration_row(rows, raw_texts, sel.metadata_duration_keys)
        check_true(bool(_DURATION_RE.search(dur)), f"Dock MetadataSheet missing valid decode duration (got {dur!r})")
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return (f"Dock MetadataSheet shows decode duration={dur!r}", {"duration": dur, "metadata_rows": rows})

    return run_guarded(
        ctx, "T1-F02-02", Tier.TIER1, [FeatureId.F2], "Decode speed moved to Dock MetadataSheet on JPEG", _run
    )


@register_case(
    case_id="T1-F02-03",
    tier=Tier.TIER1,
    features=[FeatureId.F2],
    title="3-dot menu omits speed & Dock shows speed on AVIF",
)
def t1_f02_03(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F02-03",
            Tier.TIER1,
            [FeatureId.F2],
            "3-dot menu omits speed & Dock shows speed on AVIF",
            required_samples=("08-avif-hdr.avif",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        sel = ctx.config.selectors
        prepare_and_open_sample(ctx, "08-avif-hdr.avif", artifacts=artifacts, artifact_prefix="T1-F02-03")
        menu_items, speed_hits, _ = open_three_dot_menu(ctx, "T1-F02-03", artifacts)
        fail_if(bool(speed_hits), f"AVIF 3-dot menu still contains speed: {speed_hits!r}")
        rows, raw_texts, _ = open_more_info_sheet(ctx, "T1-F02-03", artifacts)
        dur = get_duration_row(rows, raw_texts, sel.metadata_duration_keys)
        check_true(bool(_DURATION_RE.search(dur)), f"AVIF Dock MetadataSheet missing duration: {dur!r}")
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return (f"AVIF menu speed-free, Dock duration={dur!r}", {"menu_items": [m["text"] for m in menu_items], "dur": dur})

    return run_guarded(
        ctx, "T1-F02-03", Tier.TIER1, [FeatureId.F2], "3-dot menu omits speed & Dock shows speed on AVIF", _run
    )


@register_case(
    case_id="T1-F02-04",
    tier=Tier.TIER1,
    features=[FeatureId.F2],
    title="3-dot 重新解码 refreshes decode time in Dock",
)
def t1_f02_04(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F02-04",
            Tier.TIER1,
            [FeatureId.F2],
            "3-dot 重新解码 refreshes decode time in Dock",
            required_samples=("13-tif-still.tif",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        prepare_and_open_sample(ctx, "13-tif-still.tif", artifacts=artifacts, artifact_prefix="T1-F02-04")
        menu_items, speed_hits, menu_xml = open_three_dot_menu(ctx, "T1-F02-04", artifacts, dismiss=False)
        fail_if(bool(speed_hits), f"3-dot menu contains speed: {speed_hits!r}")
        redecode_nodes = adb.find_nodes(menu_xml, text=sel.redecode_menu_text)
        check_true(bool(redecode_nodes), f"Menu item {sel.redecode_menu_text!r} not found")
        adb.tap_node(redecode_nodes[0])
        wait_for_node(ctx, content_desc=sel.more_btn_desc, timeout_s=8.0)

        rows, raw_texts, _ = open_more_info_sheet(ctx, "T1-F02-04", artifacts)
        dur = get_duration_row(rows, raw_texts, sel.metadata_duration_keys)
        check_true(bool(_DURATION_RE.search(dur)), f"Missing valid duration after redecode: {dur!r}")
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return (f"Redecode completed cleanly; Dock duration={dur!r}", {"dur": dur, "menu": [m["text"] for m in menu_items]})

    return run_guarded(
        ctx, "T1-F02-04", Tier.TIER1, [FeatureId.F2], "3-dot 重新解码 refreshes decode time in Dock", _run
    )


@register_case(
    case_id="T1-F02-05",
    tier=Tier.TIER1,
    features=[FeatureId.F2],
    title="3-dot menu omits speed on tiled large image & animated WebP",
)
def t1_f02_05(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F02-05",
            Tier.TIER1,
            [FeatureId.F2],
            "3-dot menu omits speed on tiled large image & animated WebP",
            required_samples=("tile_5000x5000_above.jpg", "04-webp-animated.webp"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        sel = ctx.config.selectors
        summary_data: dict[str, dict] = {}
        for idx, sample in enumerate(("tile_5000x5000_above.jpg", "04-webp-animated.webp")):
            prepare_and_open_sample(
                ctx, sample, artifacts=artifacts, artifact_prefix=f"T1-F02-05_{idx}", wait_s=10.0
            )
            menu_items, speed_hits, _ = open_three_dot_menu(ctx, f"T1-F02-05_{idx}", artifacts)
            fail_if(bool(speed_hits), f"{sample}: 3-dot menu still contains speed: {speed_hits!r}")
            rows, raw_texts, _ = open_more_info_sheet(ctx, f"T1-F02-05_{idx}", artifacts)
            dur = get_duration_row(rows, raw_texts, sel.metadata_duration_keys)
            check_true(bool(_DURATION_RE.search(dur)), f"{sample}: Dock missing duration: {dur!r}")
            summary_data[sample] = {"menu_count": len(menu_items), "duration": dur}
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return ("Tiled JPEG & animated WebP menus omit speed; Dock shows duration", summary_data)

    return run_guarded(
        ctx,
        "T1-F02-05",
        Tier.TIER1,
        [FeatureId.F2],
        "3-dot menu omits speed on tiled large image & animated WebP",
        _run,
    )


# ============================================================================
# F3: R1 Tiled decode format fix & format recognition
# ============================================================================


@register_case(
    case_id="T1-F03-01",
    tier=Tier.TIER1,
    features=[FeatureId.F3],
    title="Tiled large JPEG reports 格式=JPEG in Dock",
)
def t1_f03_01(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F03-01",
            Tier.TIER1,
            [FeatureId.F3],
            "Tiled large JPEG reports 格式=JPEG in Dock",
            required_samples=("tile_5000x5000_above.jpg",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        sel = ctx.config.selectors
        prepare_and_open_sample(
            ctx, "tile_5000x5000_above.jpg", artifacts=artifacts, artifact_prefix="T1-F03-01", wait_s=10.0
        )
        logs = read_combined_logs(ctx)
        check_true("[Tile] attach" in logs, "Expected [Tile] attach in logs")
        rows, _, _ = open_more_info_sheet(ctx, "T1-F03-01", artifacts)
        fmt = rows.get(sel.metadata_format_key, "").strip()
        check_true(fmt.upper() == "JPEG", f"Expected 格式 == 'JPEG' for tiled JPEG, got {fmt!r}")
        method = rows.get(sel.metadata_decode_method_key, "")
        check_true("切块" in method, f"Expected tiled decode method, got {method!r}")
        assert_process_alive_and_clean(ctx, logs)
        return (f"Tiled 5000x5000 JPEG reports 格式={fmt!r}, 解码方式={method!r}", {"rows": rows})

    return run_guarded(
        ctx, "T1-F03-01", Tier.TIER1, [FeatureId.F3], "Tiled large JPEG reports 格式=JPEG in Dock", _run
    )


@register_case(
    case_id="T1-F03-02",
    tier=Tier.TIER1,
    features=[FeatureId.F3],
    title="Tiled wide JPEG (7000x512) reports 格式=JPEG and resolution in Dock",
)
def t1_f03_02(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F03-02",
            Tier.TIER1,
            [FeatureId.F3],
            "Tiled wide JPEG (7000x512) reports 格式=JPEG and resolution in Dock",
            required_samples=("tile_7000x512_above.jpg",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        sel = ctx.config.selectors
        prepare_and_open_sample(
            ctx, "tile_7000x512_above.jpg", artifacts=artifacts, artifact_prefix="T1-F03-02", wait_s=10.0
        )
        logs = read_combined_logs(ctx)
        check_true("[Tile] attach" in logs, "Expected [Tile] attach for 7000x512 image")
        rows, raw_texts, _ = open_more_info_sheet(ctx, "T1-F03-02", artifacts)
        fmt = rows.get(sel.metadata_format_key, "").strip()
        check_true(fmt.upper() == "JPEG", f"Expected 格式 == 'JPEG', got {fmt!r}")
        res_val = rows.get("原始分辨率") or rows.get("分辨率") or ""
        check_true(
            "7000" in res_val and "512" in res_val or any("7000" in t and "512" in t for t in raw_texts),
            f"Expected 7000 x 512 resolution in MetadataSheet, got {res_val!r}",
        )
        assert_process_alive_and_clean(ctx, logs)
        return (f"Wide tiled JPEG reports 格式={fmt!r}, res={res_val!r}", {"rows": rows})

    return run_guarded(
        ctx,
        "T1-F03-02",
        Tier.TIER1,
        [FeatureId.F3],
        "Tiled wide JPEG (7000x512) reports 格式=JPEG and resolution in Dock",
        _run,
    )


@register_case(
    case_id="T1-F03-03",
    tier=Tier.TIER1,
    features=[FeatureId.F3],
    title="Standard JPEG/PNG avoid signed-byte 未知 format bug",
)
def t1_f03_03(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F03-03",
            Tier.TIER1,
            [FeatureId.F3],
            "Standard JPEG/PNG avoid signed-byte 未知 format bug",
            required_samples=("tile_3072x4096_below.jpg", "min_1x1.png"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        sel = ctx.config.selectors
        seen: dict[str, str] = {}
        for idx, (sample, expected) in enumerate((("tile_3072x4096_below.jpg", "JPEG"), ("min_1x1.png", "PNG"))):
            prepare_and_open_sample(ctx, sample, artifacts=artifacts, artifact_prefix=f"T1-F03-03_{idx}")
            rows, _, _ = open_more_info_sheet(ctx, f"T1-F03-03_{idx}", artifacts)
            fmt = rows.get(sel.metadata_format_key, "").strip()
            check_true(fmt.upper() == expected, f"{sample}: expected 格式={expected!r}, got {fmt!r}")
            seen[sample] = fmt
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return (f"Signed-byte magic formats accurate: {seen}", seen)

    return run_guarded(
        ctx, "T1-F03-03", Tier.TIER1, [FeatureId.F3], "Standard JPEG/PNG avoid signed-byte 未知 format bug", _run
    )


@register_case(
    case_id="T1-F03-04",
    tier=Tier.TIER1,
    features=[FeatureId.F3],
    title="Tiled 50MP EXIF-thumb JPEG reports 格式=JPEG & >=45MP",
)
def t1_f03_04(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F03-04",
            Tier.TIER1,
            [FeatureId.F3],
            "Tiled 50MP EXIF-thumb JPEG reports 格式=JPEG & >=45MP",
            required_samples=("IMG_20261123_50MP_EXIF_THUMB.jpg",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        sel = ctx.config.selectors
        prepare_and_open_sample(
            ctx, "IMG_20261123_50MP_EXIF_THUMB.jpg", artifacts=artifacts, artifact_prefix="T1-F03-04", wait_s=12.0
        )
        logs = read_combined_logs(ctx)
        check_true("[Tile] attach" in logs, "Expected [Tile] attach for 50MP JPEG")
        rows, _, _ = open_more_info_sheet(ctx, "T1-F03-04", artifacts)
        fmt = rows.get(sel.metadata_format_key, "").strip()
        check_true(fmt.upper() == "JPEG", f"Expected 格式='JPEG', got {fmt!r}")
        method = rows.get(sel.metadata_decode_method_key, "")
        check_true("切块" in method, f"Expected tiled decode method, got {method!r}")
        mp_str = rows.get("像素", "")
        m = _MP_RE.search(mp_str)
        check_true(m is not None and float(m.group(1)) >= 45.0, f"Expected >= 45.0 MP, got {mp_str!r}")
        assert_process_alive_and_clean(ctx, logs)
        return (f"50MP tiled JPEG 格式={fmt!r}, 像素={mp_str!r}", {"rows": rows})

    return run_guarded(
        ctx,
        "T1-F03-04",
        Tier.TIER1,
        [FeatureId.F3],
        "Tiled 50MP EXIF-thumb JPEG reports 格式=JPEG & >=45MP",
        _run,
    )


@register_case(
    case_id="T1-F03-05",
    tier=Tier.TIER1,
    features=[FeatureId.F3],
    title="All non-tiled formats report accurate 格式 label in Dock",
)
def t1_f03_05(ctx: RunContext) -> CaseResult:
    samples = (
        ("01-jxl-still.jxl", ("JXL", "JPEG XL")),
        ("03-webp-still.webp", ("WEBP",)),
        ("07-svg-still.svg", ("SVG",)),
        ("11-bmp-still.bmp", ("BMP",)),
        ("12-ico-still.ico", ("ICO", "ICON")),
        ("13-tif-still.tif", ("TIFF", "TIF")),
    )
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F03-05",
            Tier.TIER1,
            [FeatureId.F3],
            "All non-tiled formats report accurate 格式 label in Dock",
            required_samples=[s[0] for s in samples],
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        sel = ctx.config.selectors
        reported: dict[str, str] = {}
        for idx, (sample, allowed_tokens) in enumerate(samples):
            prepare_and_open_sample(ctx, sample, artifacts=artifacts, artifact_prefix=f"T1-F03-05_{idx}")
            rows, _, _ = open_more_info_sheet(ctx, f"T1-F03-05_{idx}", artifacts)
            fmt = rows.get(sel.metadata_format_key, "").strip()
            fail_if(not fmt or "未知" in fmt, f"{sample}: invalid/unknown 格式={fmt!r}")
            check_true(
                any(tok in fmt.upper() for tok in allowed_tokens),
                f"{sample}: expected 格式 matching {allowed_tokens}, got {fmt!r}",
            )
            reported[sample] = fmt
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return (f"All 6 non-tiled formats accurately identified: {reported}", reported)

    return run_guarded(
        ctx, "T1-F03-05", Tier.TIER1, [FeatureId.F3], "All non-tiled formats report accurate 格式 label in Dock", _run
    )


# ============================================================================
# F4: R1 Unified concise decode descriptions
# ============================================================================


@register_case(
    case_id="T1-F04-01",
    tier=Tier.TIER1,
    features=[FeatureId.F4],
    title="Unified concise 解码方式 & 解码说明 on JPEG and PNG",
)
def t1_f04_01(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F04-01",
            Tier.TIER1,
            [FeatureId.F4],
            "Unified concise 解码方式 & 解码说明 on JPEG and PNG",
            required_samples=("tile_3072x4096_below.jpg", "min_1x1.png"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        collected: dict[str, dict] = {}
        for idx, sample in enumerate(("tile_3072x4096_below.jpg", "min_1x1.png")):
            prepare_and_open_sample(ctx, sample, artifacts=artifacts, artifact_prefix=f"T1-F04-01_{idx}")
            rows, raw_texts, _ = open_more_info_sheet(ctx, f"T1-F04-01_{idx}", artifacts)
            _assert_concise_decode_fields(ctx, rows, raw_texts, sample)
            collected[sample] = rows
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return ("JPEG and PNG decode descriptions are unified and concise", collected)

    return run_guarded(
        ctx, "T1-F04-01", Tier.TIER1, [FeatureId.F4], "Unified concise 解码方式 & 解码说明 on JPEG and PNG", _run
    )


@register_case(
    case_id="T1-F04-02",
    tier=Tier.TIER1,
    features=[FeatureId.F4],
    title="Unified concise decode description on JXL, WebP, BMP, SVG, TIFF",
)
def t1_f04_02(ctx: RunContext) -> CaseResult:
    samples = ("01-jxl-still.jxl", "03-webp-still.webp", "07-svg-still.svg", "11-bmp-still.bmp", "13-tif-still.tif")
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F04-02",
            Tier.TIER1,
            [FeatureId.F4],
            "Unified concise decode description on JXL, WebP, BMP, SVG, TIFF",
            required_samples=samples,
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        collected: dict[str, dict] = {}
        for idx, sample in enumerate(samples):
            prepare_and_open_sample(ctx, sample, artifacts=artifacts, artifact_prefix=f"T1-F04-02_{idx}")
            rows, raw_texts, _ = open_more_info_sheet(ctx, f"T1-F04-02_{idx}", artifacts)
            _assert_concise_decode_fields(ctx, rows, raw_texts, sample)
            collected[sample] = rows
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return ("JXL/WebP/BMP/SVG/TIFF decode descriptions unified & concise", collected)

    return run_guarded(
        ctx,
        "T1-F04-02",
        Tier.TIER1,
        [FeatureId.F4],
        "Unified concise decode description on JXL, WebP, BMP, SVG, TIFF",
        _run,
    )


@register_case(
    case_id="T1-F04-03",
    tier=Tier.TIER1,
    features=[FeatureId.F4],
    title="Unified concise decode description on AVIF and HEIC",
)
def t1_f04_03(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F04-03",
            Tier.TIER1,
            [FeatureId.F4],
            "Unified concise decode description on AVIF and HEIC",
            required_samples=("08-avif-hdr.avif", "09-heic-hdr.heic"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        collected: dict[str, dict] = {}
        for idx, sample in enumerate(("08-avif-hdr.avif", "09-heic-hdr.heic")):
            prepare_and_open_sample(ctx, sample, artifacts=artifacts, artifact_prefix=f"T1-F04-03_{idx}")
            rows, raw_texts, _ = open_more_info_sheet(ctx, f"T1-F04-03_{idx}", artifacts)
            _assert_concise_decode_fields(ctx, rows, raw_texts, sample)
            collected[sample] = rows
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return ("AVIF & HEIC decode descriptions unified & concise", collected)

    return run_guarded(
        ctx, "T1-F04-03", Tier.TIER1, [FeatureId.F4], "Unified concise decode description on AVIF and HEIC", _run
    )


@register_case(
    case_id="T1-F04-04",
    tier=Tier.TIER1,
    features=[FeatureId.F4],
    title="Unified concise decode description on tiled large image",
)
def t1_f04_04(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F04-04",
            Tier.TIER1,
            [FeatureId.F4],
            "Unified concise decode description on tiled large image",
            required_samples=("tile_5000x5000_above.jpg",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        sel = ctx.config.selectors
        prepare_and_open_sample(
            ctx, "tile_5000x5000_above.jpg", artifacts=artifacts, artifact_prefix="T1-F04-04", wait_s=10.0
        )
        rows, raw_texts, _ = open_more_info_sheet(ctx, "T1-F04-04", artifacts)
        _assert_concise_decode_fields(ctx, rows, raw_texts, "tile_5000x5000_above.jpg")
        method = rows.get(sel.metadata_decode_method_key, "")
        check_true("切块" in method, f"Expected tiled decode method, got {method!r}")
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return (f"Tiled decode description concise: 解码方式={method!r}", {"rows": rows})

    return run_guarded(
        ctx, "T1-F04-04", Tier.TIER1, [FeatureId.F4], "Unified concise decode description on tiled large image", _run
    )


@register_case(
    case_id="T1-F04-05",
    tier=Tier.TIER1,
    features=[FeatureId.F4],
    title="Unified concise decode description on animated and RAW formats",
)
def t1_f04_05(ctx: RunContext) -> CaseResult:
    samples = ("02-jxl-animated.jxl", "04-webp-animated.webp", "IMG_20261123_TEST_RAW.dng")
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F04-05",
            Tier.TIER1,
            [FeatureId.F4],
            "Unified concise decode description on animated and RAW formats",
            required_samples=samples,
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        sel = ctx.config.selectors
        collected: dict[str, dict] = {}
        for idx, sample in enumerate(samples):
            prepare_and_open_sample(ctx, sample, artifacts=artifacts, artifact_prefix=f"T1-F04-05_{idx}")
            rows, raw_texts, _ = open_more_info_sheet(ctx, f"T1-F04-05_{idx}", artifacts)
            fmt = rows.get(sel.metadata_format_key, "").strip()
            fail_if(not fmt or "未知" in fmt, f"{sample}: invalid 格式={fmt!r}")
            _assert_concise_decode_fields(ctx, rows, raw_texts, sample)
            collected[sample] = rows
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return ("Animated & RAW decode descriptions unified & concise", collected)

    return run_guarded(
        ctx,
        "T1-F04-05",
        Tier.TIER1,
        [FeatureId.F4],
        "Unified concise decode description on animated and RAW formats",
        _run,
    )
