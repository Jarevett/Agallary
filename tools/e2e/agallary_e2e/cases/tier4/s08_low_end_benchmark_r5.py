"""Tier 4 Scenario 8: Low-End Device Full-Pipeline Benchmark (com.agallary.benchmark, R5) (T4-SCEN-08)."""

from __future__ import annotations

import json
import re
import time
from typing import Any

from agallary_e2e.models import CaseResult, FeatureId, RunContext, Tier
from agallary_e2e.registry import register_case

from ._helpers import (
    collect_combined_logs,
    dry_run_check_assets,
    ensure_app_ready,
    finalize_case_result,
    find_first_node,
    navigate_to_settings,
    require_adb,
    sanitize_stage_means,
    scroll_settings_find_and_tap,
    wait_viewer_settled,
)

BENCH_VIEWER_ASSETS = ("01-jxl-still.jxl", "08-avif-hdr.avif", "IMG_20261123_50MP_EXIF_THUMB.jpg")
_COLD_START_RE = re.compile(r"\[Index\]\s+first content frame\s+\+(\d+)ms")
_DECODE_CONFIG_RE = re.compile(r"查看解码成功：[^\n]*?配置=([^\s，,]+)(?:[^\n]*?耗时=(\d+)ms)?")
_MEM_TOTAL_RE = re.compile(r"MemTotal:\s*(\d+)\s*kB")


def _count_mediastore_images(ctx: RunContext) -> int:
    adb = require_adb(ctx)
    out = adb.shell(
        "content",
        "query",
        "--uri",
        "content://media/external/images/media",
        "--projection",
        "_id",
        check=False,
    )
    return sum(1 for line in out.splitlines() if "_id=" in line)


def _ensure_12k_library(ctx: RunContext) -> int:
    adb = require_adb(ctx)
    count = _count_mediastore_images(ctx)
    if count >= 12_000:
        return count

    seed_names = ("del_01_red.jpg", "del_02_green.jpg", "del_03_blue.jpg", "del_04_yellow.jpg")
    seed_dir = "/sdcard/Pictures/AgallaryBenchSeed"
    adb.shell("mkdir", "-p", seed_dir, check=True)
    for idx, sname in enumerate(seed_names):
        p = ctx.fixtures.get_sample_path(sname)
        adb._run(["push", str(p), f"{seed_dir}/seed_{idx}.jpg"], timeout=60.0, check=True)

    # Batch-copy on-device into 12 subfolders x 1,000 files = 12,000 images
    script = (
        "for b in 00 01 02 03 04 05 06 07 08 09 10 11; do "
        "d=/sdcard/Pictures/AgallaryBench/b$b; mkdir -p $d; "
        "i=0; while [ $i -lt 1000 ]; do "
        "s=$((i % 4)); cp /sdcard/Pictures/AgallaryBenchSeed/seed_${s}.jpg $d/img_${i}.jpg; "
        "i=$((i + 1)); done; done"
    )
    adb.shell("sh", "-c", script, timeout=180.0, check=True)
    for _ in range(6):
        adb.shell(
            "content",
            "call",
            "--uri",
            "content://media/",
            "--method",
            "scan_volume",
            "--arg",
            "external_primary",
            check=False,
        )
        count = _count_mediastore_images(ctx)
        if count >= 12_000:
            break
        time.sleep(2.0)
    return count


@register_case(
    case_id="T4-SCEN-08",
    tier=Tier.TIER4,
    features=[FeatureId.F14, FeatureId.F15],
    title="Low-End Device Full-Pipeline Benchmark (12k Library Cold Start, Fling, Thumb Prebuild, Viewer Open)",
    requires_low_end=True,
)
def t4_scen_08_low_end_benchmark_r5(ctx: RunContext) -> CaseResult:
    feats = [FeatureId.F14, FeatureId.F15]
    title = "Low-End Device Full-Pipeline Benchmark (12k Library Cold Start, Fling, Thumb Prebuild, Viewer Open)"
    if ctx.dry_run:
        res = dry_run_check_assets(
            ctx,
            "T4-SCEN-08",
            Tier.TIER4,
            feats,
            title,
            BENCH_VIEWER_ASSETS,
            extra_details={
                "bench_pkg": ctx.bench_pkg,
                "avd_low_end": {
                    "cores": ctx.config.avd_low_end.cores,
                    "memory_mb": ctx.config.avd_low_end.memory_mb,
                    "gpu": ctx.config.avd_low_end.gpu,
                },
                "requires_low_end": True,
            },
        )
        if ctx.bench_pkg != "com.agallary.benchmark" or ctx.config.avd_low_end.cores != 2 or ctx.config.avd_low_end.memory_mb != 1536:
            res.status = res.status.FAIL
            res.summary = "dry-run FAIL: benchmark package or low-end AVD profile mismatch"
        return res

    t0 = time.monotonic()
    adb = require_adb(ctx)
    pkg = ctx.bench_pkg
    errs: list[str] = []
    artifacts: list[str] = []
    all_logs: list[str] = []

    # 1. Device Profile Gate
    nproc_raw = adb.shell("nproc", check=False).strip()
    cores = int(nproc_raw) if nproc_raw.isdigit() else 0
    meminfo_proc = adb.shell("cat", "/proc/meminfo", check=False)
    m_mem = _MEM_TOTAL_RE.search(meminfo_proc)
    mem_total_mb = round(int(m_mem.group(1)) / 1024.0, 1) if m_mem else 0.0
    if ctx.low_end:
        if cores <= 0 or cores > 2:
            errs.append(f"Low-end profile gate failed: nproc={cores} (expected <= 2)")
        if mem_total_mb <= 0 or mem_total_mb > 1792.0:
            errs.append(f"Low-end profile gate failed: MemTotal={mem_total_mb}MB (expected <= 1792MB)")

    # 2. 12k Library Seeding
    library_count = _ensure_12k_library(ctx)
    if library_count < 12_000:
        errs.append(f"12k library seeding incomplete: count={library_count} < 12000")

    # 3. Cold Start (warm timeline_index.db once, then force_stop + clear_logcat + launch)
    ensure_app_ready(ctx, pkg, clear_data=False)
    adb.force_stop(pkg)
    adb.clear_logcat()
    adb.launch_app(pkg, wait=True)

    cold_start_ms: int | None = None
    deadline = time.monotonic() + 8.0
    while time.monotonic() < deadline:
        # IMPORTANT: benchmark APK has isDebuggable=false -> logcat only!
        lc = collect_combined_logs(ctx, pkg, include_internal=False)
        m_cs = _COLD_START_RE.search(lc)
        if m_cs:
            cold_start_ms = int(m_cs.group(1))
            all_logs.append(lc)
            break
        time.sleep(0.3)

    if cold_start_ms is None:
        errs.append("Cold start log '[Index] first content frame +<ms>ms' not found in logcat")
    elif cold_start_ms > 3000:
        errs.append(f"F14 Cold start too slow: {cold_start_ms}ms > 3000ms")

    # 4. 15-Fling Scroll + gfxinfo + meminfo
    adb.reset_gfxinfo(pkg)
    for idx in range(15):
        if idx < 10:
            adb.swipe(540, 1850, 540, 450, duration_ms=140)
        else:
            adb.swipe(540, 550, 540, 1850, duration_ms=140)
        time.sleep(0.15)

    gfx_raw = adb.get_gfxinfo_framestats(pkg)
    gfx = ctx.probe.parse_gfx_framestats(gfx_raw)
    mem_scroll = adb.get_meminfo(pkg)
    safe_stages = sanitize_stage_means(gfx.get("stage_means_ms", {}))

    if gfx.get("frame_count", 0) < 30:
        errs.append(f"F14 gfxinfo frame_count={gfx.get('frame_count', 0)} < 30")
    if gfx.get("jank_pct", 0.0) > 25.0:
        errs.append(f"F14 scroll jank_pct={gfx.get('jank_pct')}% > 25.0%")
    if gfx.get("p95_ms", 0.0) > 36.0:
        errs.append(f"F14 scroll p95_ms={gfx.get('p95_ms')}ms > 36.0ms")
    if mem_scroll.get("total_pss_kb", 0) > 512_000:
        errs.append(f"F14 scroll total_pss_kb={mem_scroll.get('total_pss_kb')} > 512000")

    # 5. Thumbnail Prebuild
    navigate_to_settings(ctx, pkg)
    prebuild_btn = scroll_settings_find_and_tap(ctx, text="一键生成全部缩略图", max_swipes=5)
    prebuild_duration_s = 0.0
    if prebuild_btn is None:
        errs.append("F14 Settings '一键生成全部缩略图' not found")
    else:
        t_pre = time.monotonic()
        pre_deadline = t_pre + 180.0
        completed = False
        while time.monotonic() < pre_deadline:
            xml = adb.dump_ui_xml()
            done_btn = find_first_node(adb, xml, texts=("完成",))
            fin_lbl = find_first_node(adb, xml, texts=("所有缩略图已生成",))
            running_lbl = find_first_node(adb, xml, texts=("正在生成全部缩略图",))
            if (fin_lbl is not None and done_btn is not None) or (done_btn is not None and running_lbl is None):
                adb.tap_node(done_btn)
                completed = True
                break
            time.sleep(1.0)
        prebuild_duration_s = round(time.monotonic() - t_pre, 2)
        if not completed:
            errs.append("F14 thumbnail prebuild did not complete within 180s")

    mem_prebuild = adb.get_meminfo(pkg)
    if mem_prebuild.get("total_pss_kb", 0) > 600_000:
        errs.append(f"F14 post-prebuild total_pss_kb={mem_prebuild.get('total_pss_kb')} > 600000")

    # 6. Viewer Open & R5 Quality-Preservation Gate
    viewer_dir = f"{ctx.config.remote_media_dir.rstrip('/')}/BenchViewer"
    viewer_metrics: dict[str, Any] = {}
    for fname in BENCH_VIEWER_ASSETS:
        p = ctx.fixtures.get_sample_path(fname)
        _, uri = adb.push_and_scan_media(p, remote_dir=viewer_dir)
        adb.clear_logcat()
        adb.open_via_action_view(pkg, uri or f"{viewer_dir}/{fname}", mime="image/*")
        _, state = wait_viewer_settled(ctx, timeout_s=15.0)
        lc = collect_combined_logs(ctx, pkg, include_internal=False)
        all_logs.append(lc)

        cfg_matches = list(_DECODE_CONFIG_RE.finditer(lc))
        decode_configs = [m.group(1) for m in cfg_matches]
        decode_cfg = decode_configs[0] if decode_configs else ""
        decode_ms = int(cfg_matches[0].group(2)) if (cfg_matches and cfg_matches[0].group(2)) else None
        item_meta: dict[str, Any] = {
            "state": state,
            "decode_config": decode_cfg,
            "decode_configs": decode_configs,
            "decode_ms": decode_ms,
        }

        if state != "decoded":
            errs.append(f"{fname}: failed to decode on benchmark build (state={state})")

        if not decode_configs:
            errs.append(f"{fname}: F14 missing '查看解码成功：... 配置=...' telemetry in logcat")
        else:
            for cfg_val in decode_configs:
                if "RGB_565" in cfg_val.upper():
                    errs.append(f"{fname}: R5 VIOLATION — quality downgraded to {cfg_val} (forbidden RGB_565)")
                    break

        if fname == "08-avif-hdr.avif":
            cm = adb.get_window_color_mode(pkg)
            item_meta["color_mode"] = cm
            if cm != 2:
                errs.append(f"{fname}: R5/F10 HDR colorMode downgraded on low-end (got {cm}, expected 2)")

        if fname == "IMG_20261123_50MP_EXIF_THUMB.jpg":
            shot = ctx.artifact_path("t4_s08_50mp.png")
            adb.capture_screenshot(shot)
            artifacts.append(str(shot))
            stats = ctx.probe.roi_stats(shot, roi_norm=(0.2, 0.25, 0.8, 0.75))
            item_meta["std_luma"] = round(stats["std_luma"], 2)
            if stats["std_luma"] <= 5.0:
                errs.append(f"{fname}: rendered 50MP screen blank (std_luma={stats['std_luma']:.2f})")

        viewer_metrics[fname] = item_meta

    telemetry = {
        "pkg": pkg,
        "low_end_flag": ctx.low_end,
        "device_profile": {"cores": cores, "mem_total_mb": mem_total_mb},
        "library_count": library_count,
        "cold_start_ms": cold_start_ms,
        "gfxinfo": {
            "frame_count": gfx.get("frame_count", 0),
            "jank_count": gfx.get("jank_count", 0),
            "jank_pct": gfx.get("jank_pct", 0.0),
            "p50_ms": gfx.get("p50_ms", 0.0),
            "p90_ms": gfx.get("p90_ms", 0.0),
            "p95_ms": gfx.get("p95_ms", 0.0),
            "p99_ms": gfx.get("p99_ms", 0.0),
            "max_ms": gfx.get("max_ms", 0.0),
            "mean_ms": gfx.get("mean_ms", 0.0),
            "stage_means_ms": safe_stages,
        },
        "mem_scroll": mem_scroll,
        "prebuild_duration_s": prebuild_duration_s,
        "mem_prebuild": mem_prebuild,
        "viewer": viewer_metrics,
    }
    telem_path = ctx.artifact_path("r5_telemetry.json")
    telem_path.write_text(json.dumps(telemetry, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    artifacts.append(str(telem_path))

    return finalize_case_result(
        ctx,
        "T4-SCEN-08",
        feats,
        title,
        t0,
        errs,
        pkg=pkg,
        ok_summary=(
            f"R5 low-end benchmark passed (cold={cold_start_ms}ms, "
            f"p95={gfx.get('p95_ms')}ms, jank={gfx.get('jank_pct')}%, quality preserved)"
        ),
        details=telemetry,
        artifacts=artifacts,
        logs="\n".join(all_logs),
    )
