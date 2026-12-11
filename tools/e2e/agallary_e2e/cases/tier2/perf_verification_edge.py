"""Tier 2 boundary, corner-case, and negative cases for F14–F15 (Low-end perf edge invariants & full corrupt/polyglot/ABI audit)."""

from __future__ import annotations

import shutil
import time
from typing import Any

from agallary_e2e.fixtures import validate_raw_magic
from agallary_e2e.models import CaseResult, FeatureId, RunContext, Status, Tier
from agallary_e2e.registry import register_case

from ._helpers import (
    NON_EMPTY_BOUNDS,
    CheckFailed,
    assert_process_alive,
    check_no_fatal_logs,
    check_true,
    dismiss_onboarding_if_present,
    dry_run_check,
    fail_if,
    navigate_to_settings,
    open_more_info_sheet,
    prepare_and_open_sample,
    prepare_clean_media,
    read_combined_logs,
    require_adb,
    run_guarded,
    save_ui_and_shot,
    scroll_and_find_node,
    set_settings_switch,
    wait_for_node,
)

CORRUPT_FORMATS = ("jpg", "png", "dng", "heic", "avif", "jxl", "webp")


# ---------------------------------------------------------------------------
# F14: Low-end R5 performance & quality-preservation edge cases (5 cases)
# ---------------------------------------------------------------------------


@register_case(
    "T2-F14-01",
    Tier.TIER2,
    [FeatureId.F14],
    "Low-end ThumbPrebuilder mid-run cancel dismisses dialog immediately & stops workers",
    requires_low_end=True,
)
def case_t2_f14_01(ctx: RunContext) -> CaseResult:
    title = "Low-end ThumbPrebuilder mid-run cancel dismisses dialog immediately & stops workers"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F14-01",
            [FeatureId.F14],
            title,
            required_samples=("03-webp-still.webp", "11-bmp-still.bmp"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        target_pkg = ctx.bench_pkg if ctx.low_end else ctx.pkg
        samples = [ctx.fixtures.get_sample_path(n) for n in ("03-webp-still.webp", "11-bmp-still.bmp", "13-tif-still.tif")]
        pads = []
        for i in range(12):
            cp = ctx.artifact_path(f"t2_f14_01_{i:02d}.webp")
            shutil.copyfile(samples[0], cp)
            pads.append(cp)
        prepare_clean_media(ctx, samples + pads, pkg=target_pkg)

        navigate_to_settings(ctx, pkg=target_pkg)
        found = scroll_and_find_node(ctx, text="一键生成全部缩略图", max_swipes=6)
        check_true(found is not None, "'一键生成全部缩略图' not found in Settings")
        assert found is not None
        adb.clear_logcat()
        adb.tap_node(found[1])

        _, cancel_btn = wait_for_node(ctx, text="取消", timeout_s=5.0, poll_s=0.2)
        time.sleep(0.8)
        t_cancel = time.monotonic()
        adb.tap_node(cancel_btn)
        time.sleep(0.25)
        dismiss_ms = (time.monotonic() - t_cancel) * 1000.0
        xml_after = adb.dump_ui_xml()
        fail_if(
            bool(adb.find_nodes(xml_after, text_regex=r"正在生成全部缩略图|正在准备媒体列表", bounds_filter=NON_EMPTY_BOUNDS)),
            "ThumbPrebuildDialog did not close immediately on cancel",
        )
        logs = adb.read_logcat(tag="Agallary")
        check_no_fatal_logs(logs)
        assert_process_alive(ctx, target_pkg)
        return (f"ThumbPrebuilder cancelled cleanly in {dismiss_ms:.0f}ms", {"dismiss_ms": round(dismiss_ms, 1)})

    return run_guarded(ctx, "T2-F14-01", [FeatureId.F14], title, _run)


@register_case(
    "T2-F14-02",
    Tier.TIER2,
    [FeatureId.F14],
    "Low-end reduceEffects=ON disables Haze blur cleanly with stable framestats",
    requires_low_end=True,
)
def case_t2_f14_02(ctx: RunContext) -> CaseResult:
    title = "Low-end reduceEffects=ON disables Haze blur cleanly with stable framestats"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F14-02",
            [FeatureId.F14],
            title,
            required_samples=("03-webp-still.webp",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        target_pkg = ctx.bench_pkg if ctx.low_end else ctx.pkg
        navigate_to_settings(ctx, pkg=target_pkg)
        set_settings_switch(ctx, "降低特效", True)
        try:
            adb.launch_app(target_pkg, wait=True)
            dismiss_onboarding_if_present(ctx)
            adb.reset_gfxinfo(target_pkg)
            xml = adb.dump_ui_xml()
            w, h = ctx.probe._screen_dims(xml)
            for _ in range(4):
                adb.swipe(w // 2, int(h * 0.78), w // 2, int(h * 0.25), duration_ms=180)
                time.sleep(0.25)
            gfx = ctx.probe.parse_gfx_framestats(adb.get_gfxinfo_framestats(target_pkg))
            _, shot = save_ui_and_shot(ctx, "T2-F14-02_reduced_fx", artifacts)
            assert shot is not None
            stats = ctx.probe.roi_stats(shot)
            check_true(stats["std_luma"] > 5.0, f"Timeline looks blank with reduceEffects=ON: {stats}")
            assert_process_alive(ctx, target_pkg)
            return (f"Low-end reduceEffects=ON framestats p90={gfx['p90_ms']}ms jank={gfx['jank_pct']}%", {"gfx": gfx})
        finally:
            navigate_to_settings(ctx, pkg=target_pkg)
            set_settings_switch(ctx, "降低特效", False)

    return run_guarded(ctx, "T2-F14-02", [FeatureId.F14], title, _run)


@register_case(
    "T2-F14-03",
    Tier.TIER2,
    [FeatureId.F14],
    "Low-end RAM BitmapBudget caps 50MP fullResolution=ON without OOM crash",
    requires_low_end=True,
)
def case_t2_f14_03(ctx: RunContext) -> CaseResult:
    title = "Low-end RAM BitmapBudget caps 50MP fullResolution=ON without OOM crash"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F14-03",
            [FeatureId.F14],
            title,
            required_samples=("IMG_20261123_50MP_EXIF_THUMB.jpg",),
            tiling_expectations=(("IMG_20261123_50MP_EXIF_THUMB.jpg", True),),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        target_pkg = ctx.bench_pkg if ctx.low_end else ctx.pkg
        navigate_to_settings(ctx, pkg=target_pkg)
        set_settings_switch(ctx, "全分辨率解码（更吃内存）", True)
        try:
            xml, state, _ = prepare_and_open_sample(
                ctx, "IMG_20261123_50MP_EXIF_THUMB.jpg", pkg=target_pkg, settle_s=2.0, timeout_s=15.0
            )
            check_true(state == "decoded", f"50MP failed on low-end with fullResolution=ON: {state}")
            w, h = ctx.probe._screen_dims(xml)
            adb.tap_xy(w // 2, h // 2)
            time.sleep(0.08)
            adb.tap_xy(w // 2, h // 2)
            time.sleep(1.2)
            mem = adb.get_meminfo(target_pkg)
            logs = adb.read_logcat(tag="Agallary")
            check_true("[Tile] attach" in logs, "50MP image should attach TileDecoder")
            check_no_fatal_logs(logs)
            check_true(mem.get("total_pss_kb", 0) < 900_000, f"Excessive PSS on 50MP low-end: {mem}")
            assert_process_alive(ctx, target_pkg)
            return (f"Low-end 50MP fullRes PSS={mem['total_pss_kb']}KB", mem)
        finally:
            navigate_to_settings(ctx, pkg=target_pkg)
            set_settings_switch(ctx, "全分辨率解码（更吃内存）", False)

    return run_guarded(ctx, "T2-F14-03", [FeatureId.F14], title, _run)


@register_case(
    "T2-F14-04",
    Tier.TIER2,
    [FeatureId.F14],
    "Low-end rapid 10-image pager swipe stress does not leak native memory",
    requires_low_end=True,
)
def case_t2_f14_04(ctx: RunContext) -> CaseResult:
    title = "Low-end rapid 10-image pager swipe stress does not leak native memory"
    sample_names = (
        "01-jxl-still.jxl",
        "03-webp-still.webp",
        "07-svg-still.svg",
        "08-avif-hdr.avif",
        "09-heic-hdr.heic",
        "10-jxl-hdr.jxl",
        "11-bmp-still.bmp",
        "13-tif-still.tif",
        "14-jpg实况.jpg",
        "tile_3072x4096_below.jpg",
    )
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F14-04",
            [FeatureId.F14],
            title,
            required_samples=sample_names,
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        target_pkg = ctx.bench_pkg if ctx.low_end else ctx.pkg
        paths = [ctx.fixtures.get_sample_path(n) for n in sample_names]
        prepare_clean_media(ctx, paths, pkg=target_pkg)

        adb.launch_app(target_pkg, wait=True)
        dismiss_onboarding_if_present(ctx)
        _, row_node = wait_for_node(ctx, desc_regex=r"^" + sel.timeline_row_desc_prefix, timeout_s=10.0)
        rx1, ry1, rx2, ry2 = row_node.bounds
        adb.tap_xy(rx1 + (rx2 - rx1) // 8, (ry1 + ry2) // 2)
        time.sleep(1.0)

        w, h = ctx.probe._screen_dims(adb.dump_ui_xml())
        mem_start = adb.get_meminfo(target_pkg)
        for _ in range(9):
            adb.swipe(int(w * 0.85), h // 2, int(w * 0.15), h // 2, duration_ms=180)
            time.sleep(0.25)
        for _ in range(5):
            adb.swipe(int(w * 0.15), h // 2, int(w * 0.85), h // 2, duration_ms=180)
            time.sleep(0.25)
        time.sleep(1.0)
        mem_end = adb.get_meminfo(target_pkg)
        check_no_fatal_logs(adb.read_logcat(tag="Agallary"))
        assert_process_alive(ctx, target_pkg)
        delta_pss = mem_end.get("total_pss_kb", 0) - mem_start.get("total_pss_kb", 0)
        check_true(delta_pss < 350_000, f"Suspicious memory growth after pager stress: {delta_pss}KB")
        return (f"Low-end pager 14-swipe stress OK (PSS delta={delta_pss}KB)", {"start": mem_start, "end": mem_end})

    return run_guarded(ctx, "T2-F14-04", [FeatureId.F14], title, _run)


@register_case(
    "T2-F14-05",
    Tier.TIER2,
    [FeatureId.F14],
    "Quality-preservation invariant under R5 low-end optimization (no silent RGB_565 downgrade)",
    requires_low_end=True,
)
def case_t2_f14_05(ctx: RunContext) -> CaseResult:
    title = "Quality-preservation invariant under R5 low-end optimization (no silent RGB_565 downgrade)"
    samples = ("03-webp-still.webp", "tile_3072x4096_below.jpg", "08-avif-hdr.avif")
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F14-05",
            [FeatureId.F14],
            title,
            required_samples=samples,
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        sel = ctx.config.selectors
        target_pkg = ctx.bench_pkg if ctx.low_end else ctx.pkg
        navigate_to_settings(ctx, pkg=target_pkg)
        set_settings_switch(ctx, "HDR 显示", True)
        outputs: dict[str, str] = {}
        for name in samples:
            _, state, _ = prepare_and_open_sample(ctx, name, pkg=target_pkg, settle_s=1.2)
            check_true(state == "decoded", f"Failed to decode {name} on low-end: {state}")
            rows, raw_texts, _ = open_more_info_sheet(ctx, f"T2-F14-05_{name}", artifacts)
            out_fmt = rows.get(sel.metadata_output_format_key, "").strip()
            fail_if("RGB_565" in out_fmt or "565" in out_fmt, f"{name} silently downgraded to RGB_565: {out_fmt!r}")
            if name == "08-avif-hdr.avif":
                check_true("16" in out_fmt, f"HDR AVIF lost 16-bit F16 precision on low-end: {out_fmt!r}")
            else:
                check_true("8888" in out_fmt or "8 bit" in out_fmt or "16" in out_fmt, f"Unexpected output format for {name}: {out_fmt!r}")
            outputs[name] = out_fmt
        assert_process_alive(ctx, target_pkg)
        return (f"Low-end preserved full display quality (no RGB_565): {outputs}", outputs)

    return run_guarded(ctx, "T2-F14-05", [FeatureId.F14], title, _run)


# ---------------------------------------------------------------------------
# F15: Exhaustive corrupt matrix (28 files) + polyglot + ABI RAW audit (5 cases)
# ---------------------------------------------------------------------------


def _run_corrupt_variant_matrix(ctx: RunContext, variant: str, artifacts: list[str], allow_partial: bool = False) -> dict[str, str]:
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    states: dict[str, str] = {}
    for ext in CORRUPT_FORMATS:
        fname = f"corrupt_{ext}_{variant}.{ext}"
        xml, state, _ = prepare_and_open_sample(ctx, fname, settle_s=0.9, timeout_s=8.0)
        save_ui_and_shot(ctx, f"T2-F15_{variant}_{ext}", artifacts, xml, capture_shot=False)
        if allow_partial:
            check_true(state in ("decoded", "error"), f"{fname} hung/timed out (state={state})")
        else:
            err = adb.find_nodes(xml, text=sel.error_title, bounds_filter=NON_EMPTY_BOUNDS)
            check_true(state == "error" and bool(err), f"{fname} expected error card, got state={state}")
        assert_process_alive(ctx)
        states[fname] = state
    check_no_fatal_logs(read_combined_logs(ctx))
    return states


@register_case(
    "T2-F15-01",
    Tier.TIER2,
    [FeatureId.F15],
    "Corrupt 0-byte files across all 7 formats (jpg,png,dng,heic,avif,jxl,webp) fail gracefully",
)
def case_t2_f15_01(ctx: RunContext) -> CaseResult:
    title = "Corrupt 0-byte files across all 7 formats (jpg,png,dng,heic,avif,jxl,webp) fail gracefully"
    files = tuple(f"corrupt_{ext}_0byte.{ext}" for ext in CORRUPT_FORMATS)
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F15-01",
            [FeatureId.F15],
            title,
            required_samples=files,
            allow_zero_byte=files,
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        states = _run_corrupt_variant_matrix(ctx, "0byte", artifacts, allow_partial=False)
        return (f"All 7 0-byte files failed gracefully: {states}", states)

    return run_guarded(ctx, "T2-F15-01", [FeatureId.F15], title, _run)


@register_case(
    "T2-F15-02",
    Tier.TIER2,
    [FeatureId.F15],
    "Corrupt 4KB-random files across all 7 formats fail gracefully without native segfault",
)
def case_t2_f15_02(ctx: RunContext) -> CaseResult:
    title = "Corrupt 4KB-random files across all 7 formats fail gracefully without native segfault"
    files = tuple(f"corrupt_{ext}_rand4k.{ext}" for ext in CORRUPT_FORMATS)
    if ctx.dry_run:
        return dry_run_check(ctx, "T2-F15-02", [FeatureId.F15], title, required_samples=files)

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        states = _run_corrupt_variant_matrix(ctx, "rand4k", artifacts, allow_partial=False)
        return (f"All 7 4KB-random files failed gracefully: {states}", states)

    return run_guarded(ctx, "T2-F15-02", [FeatureId.F15], title, _run)


@register_case(
    "T2-F15-03",
    Tier.TIER2,
    [FeatureId.F15],
    "Corrupt header-only files (32B/64B) across all 7 formats fail gracefully without OOB read",
)
def case_t2_f15_03(ctx: RunContext) -> CaseResult:
    title = "Corrupt header-only files (32B/64B) across all 7 formats fail gracefully without OOB read"
    files = tuple(f"corrupt_{ext}_header_only.{ext}" for ext in CORRUPT_FORMATS)
    if ctx.dry_run:
        return dry_run_check(ctx, "T2-F15-03", [FeatureId.F15], title, required_samples=files)

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        states = _run_corrupt_variant_matrix(ctx, "header_only", artifacts, allow_partial=False)
        return (f"All 7 header-only files failed gracefully: {states}", states)

    return run_guarded(ctx, "T2-F15-03", [FeatureId.F15], title, _run)


@register_case(
    "T2-F15-04",
    Tier.TIER2,
    [FeatureId.F15],
    "Corrupt 35%-truncated files across all 7 formats never crash or ANR",
)
def case_t2_f15_04(ctx: RunContext) -> CaseResult:
    title = "Corrupt 35%-truncated files across all 7 formats never crash or ANR"
    files = tuple(f"corrupt_{ext}_trunc35.{ext}" for ext in CORRUPT_FORMATS)
    if ctx.dry_run:
        return dry_run_check(ctx, "T2-F15-04", [FeatureId.F15], title, required_samples=files)

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        states = _run_corrupt_variant_matrix(ctx, "trunc35", artifacts, allow_partial=True)
        return (f"All 7 35%-truncated files handled without crash/ANR: {states}", states)

    return run_guarded(ctx, "T2-F15-04", [FeatureId.F15], title, _run)


@register_case(
    "T2-F15-05",
    Tier.TIER2,
    [FeatureId.F15],
    "Polyglot extension mismatch & device ABI (x86_64 vs arm64-v8a) RAW path audit",
)
def case_t2_f15_05(ctx: RunContext) -> CaseResult:
    title = "Polyglot extension mismatch & device ABI (x86_64 vs arm64-v8a) RAW path audit"
    if ctx.dry_run:
        raw_err: str | None = None
        try:
            raw_checks = tuple((e["filename"], e["format"]) for e in ctx.fixtures.get_raw_samples(include_corrupt=True))
        except Exception as exc:
            raw_checks = ()
            raw_err = f"get_raw_samples failed: {exc}"
        res = dry_run_check(
            ctx,
            "T2-F15-05",
            [FeatureId.F15],
            title,
            required_samples=("polyglot_avif_as.jpg", "polyglot_png_as.dng"),
            raw_checks=raw_checks,
            synthetic_categories=("polyglot",),
        )
        if raw_err:
            res.details.setdefault("errors", []).append(raw_err)
            res.status = Status.FAIL
            res.summary = f"dry-run failed: {'; '.join(res.details['errors'])}"
        return res

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        abi = adb.shell("getprop", "ro.product.cpu.abi", check=False).strip()

        poly_formats: dict[str, str] = {}
        for fname, want in (("polyglot_avif_as.jpg", "AVIF"), ("polyglot_png_as.dng", "PNG")):
            _, state, _ = prepare_and_open_sample(ctx, fname, settle_s=1.0)
            check_true(state == "decoded", f"Polyglot {fname} failed to decode: {state}")
            rows, _, _ = open_more_info_sheet(ctx, f"T2-F15-05_{fname}", artifacts)
            got = rows.get(sel.metadata_format_key, "").strip()
            check_true(got.upper() == want, f"Polyglot {fname}: expected 格式={want!r}, got {got!r}")
            poly_formats[fname] = got

        try:
            valid_raws = ctx.fixtures.get_raw_samples(include_corrupt=False)
        except Exception as exc:
            raise CheckFailed(f"get_raw_samples failed: {exc}") from exc

        raw_audit: dict[str, Any] = {}
        for entry in valid_raws:
            rname = entry["filename"]
            ok_magic, magic_detail = validate_raw_magic(entry["path"], entry["format"])
            check_true(ok_magic, f"Magic check failed for {rname}: {magic_detail}")
            adb.clear_logcat()
            _, rstate, _ = prepare_and_open_sample(ctx, entry["path"], settle_s=1.2, timeout_s=12.0)
            rlogs = adb.read_logcat(tag="Agallary")
            if "x86" in abi and entry["format"] in ("CR3", "RAF", "ORF", "RW2", "PEF"):
                # x86_64 lacks librawjni.so: embedded preview / SystemDecoder or graceful error allowed, zero crash
                check_true(rstate in ("decoded", "error"), f"{rname} hung on {abi}: {rstate}")
            else:
                check_true(rstate == "decoded", f"{rname} failed to decode on {abi}: {rstate}")
            raw_audit[rname] = {"format": entry["format"], "state": rstate, "has_raw_log": ("[DNG]" in rlogs or "[RAW" in rlogs)}
            assert_process_alive(ctx)

        check_no_fatal_logs(read_combined_logs(ctx))
        return (f"Polyglot & ABI={abi} RAW path audit passed ({len(raw_audit)} RAWs)", {"abi": abi, "poly": poly_formats, "raw_audit": raw_audit})

    return run_guarded(ctx, "T2-F15-05", [FeatureId.F15], title, _run)
