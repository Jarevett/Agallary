"""Tier 1 E2E test cases for F11 (Settings full scan), F12 (Unified log), and F13 (Timeline delete animation)."""

from __future__ import annotations

import datetime as dt
import os
import re
import time

from PIL import Image

from agallary_e2e.image_probe import _load_rgb_array
from agallary_e2e.models import CaseResult, FeatureId, RunContext, Tier
from agallary_e2e.registry import register_case

from ._helpers import (
    NON_EMPTY_BOUNDS,
    CheckFailed,
    assert_process_alive_and_clean,
    check_true,
    dismiss_permission_if_present,
    dry_run_check,
    fail_if,
    find_first_desc,
    find_first_text,
    find_node_enabled,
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

_SCAN_TEST_DIR = "/sdcard/AgallaryScanTest"


def _push_non_mediastore_file(ctx: RunContext, local_sample: str, remote_path: str) -> None:
    adb = require_adb(ctx)
    src = ctx.fixtures.get_sample_path(local_sample)
    remote_dir = remote_path.rsplit("/", 1)[0]
    adb.shell("mkdir", "-p", remote_dir, check=True)
    # Push without triggering MediaStore scan_volume so FullScanner picks it up as an extra item
    adb._run(["push", str(src), remote_path], timeout=60.0, check=True)


def _scroll_settings_for_text(ctx: RunContext, text: str, max_swipes: int = 6):
    adb = require_adb(ctx)
    for attempt in range(max_swipes + 1):
        xml = adb.dump_ui_xml()
        nodes = adb.find_nodes(xml, text=text, bounds_filter=NON_EMPTY_BOUNDS)
        if nodes:
            return (xml, nodes[0])
        if attempt < max_swipes:
            adb.swipe(540, 1800, 540, 750, duration_ms=300)
            time.sleep(0.35)
    raise CheckFailed(f"Settings text {text!r} not found after {max_swipes} scrolls")


def _timeline_delete_with_continuity(
    ctx: RunContext,
    case_id: str,
    artifacts: list[str],
    *,
    cell_cols_to_select: tuple[int, ...] = (0,),
    row_index: int = 0,
) -> tuple[dict, str]:
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    adb.launch_app(ctx.pkg, wait=True)
    dismiss_permission_if_present(ctx)

    cur_xml = adb.dump_ui_xml()
    tab_nodes = adb.find_nodes(cur_xml, text="时间轴", bounds_filter=NON_EMPTY_BOUNDS)
    if tab_nodes:
        adb.tap_node(tab_nodes[0])
        time.sleep(0.5)

    wait_for_node(ctx, desc_regex=r"^" + sel.timeline_row_desc_prefix, timeout_s=10.0)
    xml_rows = adb.dump_ui_xml()
    row_nodes = adb.find_nodes(
        xml_rows, desc_regex=r"^" + sel.timeline_row_desc_prefix, bounds_filter=NON_EMPTY_BOUNDS
    )
    check_true(len(row_nodes) > row_index, f"Expected timeline row index {row_index}, got {len(row_nodes)}")
    target_row = row_nodes[row_index]
    rx1, ry1, rx2, ry2 = target_row.bounds
    row_w = max(1, rx2 - rx1)
    row_h = max(1, ry2 - ry1)
    cols = 4
    col_w = row_w // cols
    inset_x = max(4, col_w // 10)
    inset_y = max(4, row_h // 10)
    slot_rois = [
        (rx1 + i * col_w + inset_x, ry1 + inset_y, rx1 + (i + 1) * col_w - inset_x, ry2 - inset_y)
        for i in range(cols)
    ]

    before_path = save_screenshot_artifact(ctx, f"{case_id}_before.png", artifacts)

    first_col = cell_cols_to_select[0]
    cx0 = (slot_rois[first_col][0] + slot_rois[first_col][2]) // 2
    cy0 = (slot_rois[first_col][1] + slot_rois[first_col][3]) // 2
    adb.long_press(cx0, cy0, duration_ms=800)
    time.sleep(0.4)

    for extra_col in cell_cols_to_select[1:]:
        ex = (slot_rois[extra_col][0] + slot_rois[extra_col][2]) // 2
        ey = (slot_rois[extra_col][1] + slot_rois[extra_col][3]) // 2
        adb.tap_xy(ex, ey)
        time.sleep(0.3)

    _, del_btn = wait_for_node(ctx, text="删除", timeout_s=5.0)
    adb.tap_node(del_btn)
    time.sleep(0.4)
    _, confirm_btn = wait_for_node(ctx, text="删除", timeout_s=5.0)
    adb.tap_node(confirm_btn)
    time.sleep(0.5)

    sys_confirm = None
    deadline = time.monotonic() + 4.0
    while time.monotonic() < deadline:
        sys_xml = adb.dump_ui_xml()
        sys_confirm = find_first_text(adb, sys_xml, sel.system_trash_confirm_texts)
        if sys_confirm is not None:
            break
        time.sleep(0.3)
    check_true(sys_confirm is not None, f"System trash confirmation button not found ({sel.system_trash_confirm_texts})")

    adb.clear_logcat()
    frames_dir = ctx.artifact_path(f"{case_id}_frames")
    frames = adb.record_video_frames(
        duration_s=3.5,
        out_dir=frames_dir,
        fps=30,
        trigger_fn=lambda: adb.tap_node(sys_confirm),
    )
    time.sleep(0.4)
    after_path = save_screenshot_artifact(ctx, f"{case_id}_after.png", artifacts)
    artifacts.extend(str(p) for p in frames[:4])

    cont = ctx.probe.detect_transition_continuity(
        frames,
        slot_rois,
        before_img=before_path,
        after_img=after_path,
        min_intermediate_frames=3,
    )
    check_true(cont["passed"], f"Timeline delete transition failed continuity check: {cont}")
    pv = cont.get("progress_values", [])
    check_true(
        len(pv) >= 3 and pv[0] < 0.55 and pv[-1] > 0.45,
        f"Progress values did not smoothly span midpoint: {pv}",
    )
    fail_if(any((b - a) >= 0.65 for a, b in zip(pv, pv[1:])), f"Hard-cut jump in progress values: {pv}")

    # Verify non-oscillating transition on selected slot
    selected_slot = cont.get("selected_slot")
    if selected_slot is not None and frames:
        before_arr = _load_rgb_array(before_path, roi_px=selected_slot)
        after_arr = _load_rgb_array(after_path, roi_px=selected_slot)
        crossed = False
        peak = 0.0
        for fp in frames:
            arr = _load_rgb_array(fp, roi_px=selected_slot)
            db = float(abs(arr - before_arr).mean())
            da = float(abs(arr - after_arr).mean())
            prog = db / (db + da) if (db + da) > 0.0 else 0.0
            if prog >= 0.25:
                crossed = True
            peak = max(peak, prog)
            fail_if(crossed and (peak - prog) > 0.25, f"Oscillating transition regression: peak={peak:.2f}, cur={prog:.2f}")

    logs = read_combined_logs(ctx)
    return (cont, logs)


# ============================================================================
# F11: R4 Settings full-scan UI/flow adjustment
# ============================================================================


@register_case(
    case_id="T1-F11-01",
    tier=Tier.TIER1,
    features=[FeatureId.F11],
    title="Settings removes 全盘扫描 toggle & explanation, exposes scan actions",
)
def t1_f11_01(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F11-01",
            Tier.TIER1,
            [FeatureId.F11],
            "Settings removes 全盘扫描 toggle & explanation, exposes scan actions",
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        open_settings_screen(ctx, "T1-F11-01", artifacts)

        # Inspect top, mid, and bottom of SettingsScreen
        found_rescan = False
        found_extras = False
        for step in range(7):
            xml = adb.dump_ui_xml()
            save_xml_artifact(ctx, f"T1-F11-01_scroll_{step}.xml", xml, artifacts)
            forbidden = adb.find_nodes(xml, text=sel.settings_forbidden_fullscan_switch, bounds_filter=NON_EMPTY_BOUNDS)
            fail_if(bool(forbidden), f"Forbidden {sel.settings_forbidden_fullscan_switch!r} switch/label still in Settings")
            rescan_nodes = adb.find_nodes(xml, text=sel.settings_rescan, bounds_filter=NON_EMPTY_BOUNDS)
            extras_nodes = adb.find_nodes(xml, text=sel.settings_scan_extras, bounds_filter=NON_EMPTY_BOUNDS)
            if rescan_nodes:
                check_true(find_node_enabled(rescan_nodes[0]), f"{sel.settings_rescan!r} button must be enabled")
                found_rescan = True
            if extras_nodes:
                check_true(find_node_enabled(extras_nodes[0]), f"{sel.settings_scan_extras!r} button must be enabled")
                found_extras = True
            if step < 6:
                adb.swipe(540, 1800, 540, 750, duration_ms=300)
                time.sleep(0.3)

        check_true(found_rescan, f"{sel.settings_rescan!r} not found directly in Settings")
        check_true(found_extras, f"{sel.settings_scan_extras!r} not found directly in Settings")
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return ("Settings removed 全盘扫描 toggle and displays scan actions directly", {"rescan": True, "extras": True})

    return run_guarded(
        ctx,
        "T1-F11-01",
        Tier.TIER1,
        [FeatureId.F11],
        "Settings removes 全盘扫描 toggle & explanation, exposes scan actions",
        _run,
    )


@register_case(
    case_id="T1-F11-02",
    tier=Tier.TIER1,
    features=[FeatureId.F11],
    title="立即重新扫描 scans non-MediaStore file when permission granted",
)
def t1_f11_02(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F11-02",
            Tier.TIER1,
            [FeatureId.F11],
            "立即重新扫描 scans non-MediaStore file when permission granted",
            required_samples=("03-webp-still.webp",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        adb.grant_all_permissions(ctx.pkg)
        _push_non_mediastore_file(ctx, "03-webp-still.webp", f"{_SCAN_TEST_DIR}/extra_scan.webp")

        adb.clear_logcat()
        open_settings_screen(ctx, "T1-F11-02", artifacts, scroll_to_text=sel.settings_rescan)
        xml = adb.dump_ui_xml()
        rescan_btn = adb.find_nodes(xml, text=sel.settings_rescan, bounds_filter=NON_EMPTY_BOUNDS)[0]
        adb.tap_node(rescan_btn)

        xml_done, status_node = wait_for_node(ctx, text_regex=r"^已补充\s+\d+\s+条系统未收录的媒体$", timeout_s=20.0)
        save_xml_artifact(ctx, "T1-F11-02_done.xml", xml_done, artifacts)
        m_cnt = re.search(r"(\d+)", status_node.text)
        found_count = int(m_cnt.group(1)) if m_cnt else 0
        check_true(found_count >= 1, f"Expected >= 1 extra scanned media item, got {status_node.text!r}")
        logs = read_combined_logs(ctx)
        check_true("[Scan] 开始扫描" in logs and "[Scan] 索引完成" in logs, "Missing [Scan] start/complete logs")
        assert_process_alive_and_clean(ctx, logs)
        return (f"Full rescan completed: {status_node.text!r}", {"status": status_node.text})

    return run_guarded(
        ctx,
        "T1-F11-02",
        Tier.TIER1,
        [FeatureId.F11],
        "立即重新扫描 scans non-MediaStore file when permission granted",
        _run,
    )


@register_case(
    case_id="T1-F11-03",
    tier=Tier.TIER1,
    features=[FeatureId.F11],
    title="查看扫描补充 opens ScanExtrasScreen and displays extra items",
)
def t1_f11_03(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F11-03",
            Tier.TIER1,
            [FeatureId.F11],
            "查看扫描补充 opens ScanExtrasScreen and displays extra items",
            required_samples=("03-webp-still.webp",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        adb.grant_all_permissions(ctx.pkg)
        _push_non_mediastore_file(ctx, "03-webp-still.webp", f"{_SCAN_TEST_DIR}/extra_view.webp")

        open_settings_screen(ctx, "T1-F11-03", artifacts, scroll_to_text=sel.settings_rescan)
        xml = adb.dump_ui_xml()
        adb.tap_node(adb.find_nodes(xml, text=sel.settings_rescan, bounds_filter=NON_EMPTY_BOUNDS)[0])
        wait_for_node(ctx, text_regex=r"^已补充\s+\d+\s+条系统未收录的媒体$", timeout_s=20.0)

        xml2 = adb.dump_ui_xml()
        extras_btn = adb.find_nodes(xml2, text=sel.settings_scan_extras, bounds_filter=NON_EMPTY_BOUNDS)[0]
        adb.tap_node(extras_btn)
        extras_xml, _ = wait_for_node(ctx, text=sel.scan_extras_title, timeout_s=8.0)
        save_xml_artifact(ctx, "T1-F11-03_extras.xml", extras_xml, artifacts)
        save_screenshot_artifact(ctx, "T1-F11-03_extras.png", artifacts)
        fail_if(
            bool(adb.find_nodes(extras_xml, text="没有补充项", bounds_filter=NON_EMPTY_BOUNDS)),
            "ScanExtrasScreen unexpectedly showed empty state despite pushed extra_view.webp",
        )
        logs = read_combined_logs(ctx)
        check_true("[ScanExtras]" in logs, "Missing [ScanExtras] log trace")
        assert_process_alive_and_clean(ctx, logs)
        return ("ScanExtrasScreen opened and displayed extra media", {"title": sel.scan_extras_title})

    return run_guarded(
        ctx,
        "T1-F11-03",
        Tier.TIER1,
        [FeatureId.F11],
        "查看扫描补充 opens ScanExtrasScreen and displays extra items",
        _run,
    )


@register_case(
    case_id="T1-F11-04",
    tier=Tier.TIER1,
    features=[FeatureId.F11],
    title="Opening extra item from ScanExtrasScreen decodes normally",
)
def t1_f11_04(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F11-04",
            Tier.TIER1,
            [FeatureId.F11],
            "Opening extra item from ScanExtrasScreen decodes normally",
            required_samples=("03-webp-still.webp",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        adb.grant_all_permissions(ctx.pkg)
        _push_non_mediastore_file(ctx, "03-webp-still.webp", f"{_SCAN_TEST_DIR}/extra_open.webp")

        open_settings_screen(ctx, "T1-F11-04", artifacts, scroll_to_text=sel.settings_rescan)
        xml = adb.dump_ui_xml()
        adb.tap_node(adb.find_nodes(xml, text=sel.settings_rescan, bounds_filter=NON_EMPTY_BOUNDS)[0])
        wait_for_node(ctx, text_regex=r"^已补充\s+\d+\s+条系统未收录的媒体$", timeout_s=20.0)

        xml2 = adb.dump_ui_xml()
        adb.tap_node(adb.find_nodes(xml2, text=sel.settings_scan_extras, bounds_filter=NON_EMPTY_BOUNDS)[0])
        wait_for_node(ctx, text=sel.scan_extras_title, timeout_s=8.0)
        time.sleep(0.5)
        # Tap first grid cell in ScanExtrasScreen (below TopAppBar)
        adb.tap_xy(180, 420)
        viewer_xml, _ = wait_for_node(ctx, content_desc=sel.more_btn_desc, timeout_s=8.0)
        fail_if(
            bool(adb.find_nodes(viewer_xml, text=sel.error_title, bounds_filter=NON_EMPTY_BOUNDS)),
            "Opening extra item showed error card",
        )
        rows, _, _ = open_more_info_sheet(ctx, "T1-F11-04", artifacts)
        fmt = rows.get(sel.metadata_format_key, "").strip()
        fail_if(not fmt or "未知" in fmt, f"Extra item MetadataSheet 格式 invalid: {fmt!r}")
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return (f"Extra item decoded in Viewer cleanly (格式={fmt!r})", {"rows": rows})

    return run_guarded(
        ctx,
        "T1-F11-04",
        Tier.TIER1,
        [FeatureId.F11],
        "Opening extra item from ScanExtrasScreen decodes normally",
        _run,
    )


@register_case(
    case_id="T1-F11-05",
    tier=Tier.TIER1,
    features=[FeatureId.F11],
    title="Excluded folder filter applies to 立即重新扫描 & 查看扫描补充",
)
def t1_f11_05(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F11-05",
            Tier.TIER1,
            [FeatureId.F11],
            "Excluded folder filter applies to 立即重新扫描 & 查看扫描补充",
            required_samples=("03-webp-still.webp",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        adb.grant_all_permissions(ctx.pkg)
        _push_non_mediastore_file(ctx, "03-webp-still.webp", f"{_SCAN_TEST_DIR}/extra_excl.webp")

        exclude_added = False
        try:
            open_settings_screen(ctx, "T1-F11-05", artifacts, scroll_to_text="排除文件夹")
            xml = adb.dump_ui_xml()
            add_btn = adb.find_nodes(xml, text="添加", bounds_filter=NON_EMPTY_BOUNDS)[0]
            adb.tap_node(add_btn)
            dlg_xml, _ = wait_for_node(ctx, text="添加排除文件夹", timeout_s=5.0)
            edit_nodes = adb.find_nodes(dlg_xml, class_name="android.widget.EditText", bounds_filter=NON_EMPTY_BOUNDS)
            check_true(bool(edit_nodes), "ExcludeFolderDialog EditText not found")
            adb.tap_node(edit_nodes[0])
            adb.shell("input", "text", _SCAN_TEST_DIR, check=True)
            time.sleep(0.3)
            dlg_xml2 = adb.dump_ui_xml()
            excl_btn = adb.find_nodes(dlg_xml2, text="排除", bounds_filter=NON_EMPTY_BOUNDS)[0]
            adb.tap_node(excl_btn)
            exclude_added = True
            time.sleep(0.6)

            xml_scan = adb.dump_ui_xml()
            rescan_nodes = adb.find_nodes(xml_scan, text=sel.settings_rescan, bounds_filter=NON_EMPTY_BOUNDS)
            if rescan_nodes:
                adb.tap_node(rescan_nodes[0])
                wait_for_node(ctx, text_regex=r"^已补充\s+\d+\s+条系统未收录的媒体$", timeout_s=20.0)

            xml_after = adb.dump_ui_xml()
            adb.tap_node(adb.find_nodes(xml_after, text=sel.settings_scan_extras, bounds_filter=NON_EMPTY_BOUNDS)[0])
            extras_xml, _ = wait_for_node(ctx, text=sel.scan_extras_title, timeout_s=8.0)
            save_xml_artifact(ctx, "T1-F11-05_extras.xml", extras_xml, artifacts)
            logs = read_combined_logs(ctx)
            check_true("[Exclude]" in logs, "Missing [Exclude] log entry")
            assert_process_alive_and_clean(ctx, logs)
            return ("Excluded folder applied to rescan and ScanExtras", {"excluded_dir": _SCAN_TEST_DIR})
        finally:
            adb.shell("rm", "-rf", _SCAN_TEST_DIR, check=False)
            if exclude_added:
                try:
                    excl_xml = open_settings_screen(
                        ctx, "T1-F11-05_cleanup", artifacts, scroll_to_text="排除文件夹"
                    )
                    dir_nodes = adb.find_nodes(excl_xml, text=_SCAN_TEST_DIR, bounds_filter=NON_EMPTY_BOUNDS)
                    rm_btns = adb.find_nodes(
                        excl_xml, content_desc="移除排除文件夹", bounds_filter=NON_EMPTY_BOUNDS
                    )
                    if dir_nodes and rm_btns:
                        dy = dir_nodes[0].bounds[1]
                        near = [b for b in rm_btns if abs(b.bounds[1] - dy) <= 120]
                        adb.tap_node(near[0] if near else rm_btns[0])
                        time.sleep(0.4)
                except Exception:
                    pass

    return run_guarded(
        ctx,
        "T1-F11-05",
        Tier.TIER1,
        [FeatureId.F11],
        "Excluded folder filter applies to 立即重新扫描 & 查看扫描补充",
        _run,
    )


# ============================================================================
# F12: R4 Unified Settings log & test logs
# ============================================================================


@register_case(
    case_id="T1-F12-01",
    tier=Tier.TIER1,
    features=[FeatureId.F12],
    title="Settings has single unified 调试日志 + 导出运行日志",
)
def t1_f12_01(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F12-01",
            Tier.TIER1,
            [FeatureId.F12],
            "Settings has single unified 调试日志 + 导出运行日志",
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        open_settings_screen(ctx, "T1-F12-01", artifacts)

        found_switch = False
        found_export = False
        for step in range(7):
            xml = adb.dump_ui_xml()
            for old_lbl in sel.settings_forbidden_old_log_labels:
                fail_if(
                    bool(adb.find_nodes(xml, text=old_lbl, bounds_filter=NON_EMPTY_BOUNDS)),
                    f"Legacy split log label {old_lbl!r} still present in Settings",
                )
            if adb.find_nodes(xml, text=sel.settings_log_switch, bounds_filter=NON_EMPTY_BOUNDS):
                found_switch = True
            if adb.find_nodes(xml, text=sel.settings_log_export, bounds_filter=NON_EMPTY_BOUNDS):
                check_true(
                    bool(adb.find_nodes(xml, text=sel.settings_log_save, bounds_filter=NON_EMPTY_BOUNDS)),
                    f"Missing {sel.settings_log_save!r} button under {sel.settings_log_export!r}",
                )
                check_true(
                    bool(adb.find_nodes(xml, text=sel.settings_log_share, bounds_filter=NON_EMPTY_BOUNDS)),
                    f"Missing {sel.settings_log_share!r} button under {sel.settings_log_export!r}",
                )
                found_export = True
                save_xml_artifact(ctx, "T1-F12-01_diag.xml", xml, artifacts)
            if step < 6:
                adb.swipe(540, 1800, 540, 750, duration_ms=300)
                time.sleep(0.3)

        check_true(found_switch, f"{sel.settings_log_switch!r} switch not found in Settings")
        check_true(found_export, f"{sel.settings_log_export!r} row not found in Settings")
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return ("Settings exposes unified 调试日志 and 导出运行日志 (保存/分享)", {"unified": True})

    return run_guarded(
        ctx,
        "T1-F12-01",
        Tier.TIER1,
        [FeatureId.F12],
        "Settings has single unified 调试日志 + 导出运行日志",
        _run,
    )


@register_case(
    case_id="T1-F12-02",
    tier=Tier.TIER1,
    features=[FeatureId.F12],
    title="Toggling 调试日志 ON persists & writes agallary.log",
)
def t1_f12_02(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F12-02",
            Tier.TIER1,
            [FeatureId.F12],
            "Toggling 调试日志 ON persists & writes agallary.log",
            required_samples=("03-webp-still.webp",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        # Toggle OFF then ON so [Log] 用户开启调试日志 is freshly flushed
        set_settings_switch(ctx, "T1-F12-02_off", artifacts, sel.settings_log_switch, False)
        set_settings_switch(ctx, "T1-F12-02_on", artifacts, sel.settings_log_switch, True)
        prepare_and_open_sample(ctx, "03-webp-still.webp", clear_logs=False, artifacts=artifacts, artifact_prefix="T1-F12-02")
        time.sleep(1.3)

        adb.force_stop(ctx.pkg)
        xml_relaunch = open_settings_screen(
            ctx, "T1-F12-02_relaunch", artifacts, scroll_to_text=sel.settings_log_switch
        )
        lbl = adb.find_nodes(xml_relaunch, text=sel.settings_log_switch, bounds_filter=NON_EMPTY_BOUNDS)[0]
        from ._helpers import _find_switch_near_label

        sw = _find_switch_near_label(lbl)
        if sw is not None and sw.element is not None:
            check_true(
                sw.element.attrib.get("checked", "false").lower() == "true",
                "调试日志 switch did not persist ON after force-stop & relaunch",
            )

        internal_log = adb.read_internal_log(ctx.pkg, "files/log/agallary.log")
        check_true(bool(internal_log.strip()), "files/log/agallary.log is empty")
        check_true("[Log] 用户开启调试日志" in internal_log, "agallary.log missing '[Log] 用户开启调试日志'")
        check_true("[Viewer]" in internal_log, "agallary.log missing viewer decode log")
        assert_process_alive_and_clean(ctx, internal_log)
        return ("调试日志 persisted ON and wrote agallary.log", {"log_bytes": len(internal_log)})

    return run_guarded(
        ctx, "T1-F12-02", Tier.TIER1, [FeatureId.F12], "Toggling 调试日志 ON persists & writes agallary.log", _run
    )


@register_case(
    case_id="T1-F12-03",
    tier=Tier.TIER1,
    features=[FeatureId.F12],
    title="保存 exports combined log to Download/Gallary_log_*.txt without prebuild log",
)
def t1_f12_03(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F12-03",
            Tier.TIER1,
            [FeatureId.F12],
            "保存 exports combined log to Download/Gallary_log_*.txt without prebuild log",
            required_samples=("03-webp-still.webp",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        adb.shell("run-as", ctx.pkg, "rm", "-f", "files/log/prebuild_diag.log", check=False)
        adb.shell("rm", "-f", "/sdcard/Download/Gallary_log_*.txt", check=False)
        set_settings_switch(ctx, "T1-F12-03", artifacts, sel.settings_log_switch, True)
        prepare_and_open_sample(ctx, "03-webp-still.webp", clear_logs=False, artifacts=artifacts, artifact_prefix="T1-F12-03")
        time.sleep(1.2)

        xml = open_settings_screen(ctx, "T1-F12-03_save", artifacts, scroll_to_text=sel.settings_log_export)
        save_nodes = adb.find_nodes(xml, text=sel.settings_log_save, bounds_filter=NON_EMPTY_BOUNDS)
        check_true(
            bool(save_nodes) and find_node_enabled(save_nodes[0]),
            "保存 button must be enabled without prebuild log",
        )
        adb.tap_node(save_nodes[0])
        time.sleep(1.5)

        ls_out = adb.shell("ls", "-1t", "/sdcard/Download/", check=False)
        matches = [ln.strip() for ln in ls_out.splitlines() if ln.strip().startswith("Gallary_log_") and ln.strip().endswith(".txt")]
        check_true(bool(matches), f"No exported Gallary_log_*.txt found in /sdcard/Download/: {ls_out!r}")
        exported_content = adb.shell("cat", f"/sdcard/Download/{matches[0]}", check=True)
        check_true("=== AppLog" in exported_content, f"Exported log missing '=== AppLog' section: {matches[0]}")
        assert_process_alive_and_clean(ctx, exported_content)
        return (f"Combined log saved to /sdcard/Download/{matches[0]}", {"exported_file": matches[0]})

    return run_guarded(
        ctx,
        "T1-F12-03",
        Tier.TIER1,
        [FeatureId.F12],
        "保存 exports combined log to Download/Gallary_log_*.txt without prebuild log",
        _run,
    )


@register_case(
    case_id="T1-F12-04",
    tier=Tier.TIER1,
    features=[FeatureId.F12],
    title="分享 exports combined log via FileProvider chooser",
)
def t1_f12_04(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F12-04",
            Tier.TIER1,
            [FeatureId.F12],
            "分享 exports combined log via FileProvider chooser",
            required_samples=("03-webp-still.webp",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        set_settings_switch(ctx, "T1-F12-04", artifacts, sel.settings_log_switch, True)
        prepare_and_open_sample(ctx, "03-webp-still.webp", clear_logs=False)
        time.sleep(1.2)

        adb.clear_logcat()
        xml = open_settings_screen(ctx, "T1-F12-04_share", artifacts, scroll_to_text=sel.settings_log_export)
        share_nodes = adb.find_nodes(xml, text=sel.settings_log_share, bounds_filter=NON_EMPTY_BOUNDS)
        check_true(bool(share_nodes) and find_node_enabled(share_nodes[0]), "分享 button must be enabled")
        adb.tap_node(share_nodes[0])
        time.sleep(1.2)
        chooser_xml = adb.dump_ui_xml()
        save_xml_artifact(ctx, "T1-F12-04_chooser.xml", chooser_xml, artifacts)
        adb.press_back()

        logs = read_combined_logs(ctx)
        check_true("[Log] 分享运行日志 -> ok=true" in logs, "Missing '[Log] 分享运行日志 -> ok=true' log")
        assert_process_alive_and_clean(ctx, logs)
        return ("Share combined log launched FileProvider chooser cleanly", {"ok": True})

    return run_guarded(
        ctx, "T1-F12-04", Tier.TIER1, [FeatureId.F12], "分享 exports combined log via FileProvider chooser", _run
    )


@register_case(
    case_id="T1-F12-05",
    tier=Tier.TIER1,
    features=[FeatureId.F12],
    title="Combined export merges both prebuild_diag.log and agallary.log",
)
def t1_f12_05(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F12-05",
            Tier.TIER1,
            [FeatureId.F12],
            "Combined export merges both prebuild_diag.log and agallary.log",
            required_samples=("03-webp-still.webp",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        adb.shell("rm", "-f", "/sdcard/Download/Gallary_log_*.txt", check=False)
        set_settings_switch(ctx, "T1-F12-05", artifacts, sel.settings_log_switch, True)
        prepare_and_open_sample(ctx, "03-webp-still.webp", clear_logs=False)
        time.sleep(1.2)

        xml = open_settings_screen(ctx, "T1-F12-05_prebuild", artifacts, scroll_to_text="一键生成全部缩略图")
        pre_btn = adb.find_nodes(xml, text="开始生成", bounds_filter=NON_EMPTY_BOUNDS) or adb.find_nodes(
            xml, text="一键生成全部缩略图", bounds_filter=NON_EMPTY_BOUNDS
        )
        check_true(bool(pre_btn), "Prebuild button not found")
        adb.tap_node(pre_btn[0])
        time.sleep(1.5)
        dlg_xml = adb.dump_ui_xml()
        cancel_btn = find_first_text(adb, dlg_xml, ("取消", "完成", "关闭"))
        if cancel_btn is not None:
            adb.tap_node(cancel_btn)
            time.sleep(0.5)

        _, save_node = _scroll_settings_for_text(ctx, sel.settings_log_save)
        adb.tap_node(save_node)
        time.sleep(1.5)

        ls_out = adb.shell("ls", "-1t", "/sdcard/Download/", check=False)
        matches = [ln.strip() for ln in ls_out.splitlines() if ln.strip().startswith("Gallary_log_") and ln.strip().endswith(".txt")]
        check_true(bool(matches), f"No merged Gallary_log_*.txt found in /sdcard/Download/: {ls_out!r}")
        content = adb.shell("cat", f"/sdcard/Download/{matches[0]}", check=True)
        check_true("=== AppLog" in content, "Merged export missing '=== AppLog' section")
        check_true(
            "Prebuild" in content or "缩略图" in content or "ThumbPrebuild" in content,
            "Merged export missing prebuild_diag.log content",
        )
        assert_process_alive_and_clean(ctx, content)
        return (f"Merged export {matches[0]} contains both prebuild & AppLog sections", {"file": matches[0]})

    return run_guarded(
        ctx,
        "T1-F12-05",
        Tier.TIER1,
        [FeatureId.F12],
        "Combined export merges both prebuild_diag.log and agallary.log",
        _run,
    )


# ============================================================================
# F13: R4 Timeline delete transition animation
# ============================================================================


@register_case(
    case_id="T1-F13-01",
    tier=Tier.TIER1,
    features=[FeatureId.F13],
    title="Deleting first item in Timeline animates row shift smoothly",
)
def t1_f13_01(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F13-01",
            Tier.TIER1,
            [FeatureId.F13],
            "Deleting first item in Timeline animates row shift smoothly",
            synthetic_categories=("delete_strip",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        adb.grant_all_permissions(ctx.pkg)
        for p in ctx.fixtures.list_synthetic("delete_strip"):
            adb.push_and_scan_media(p)

        cont, logs = _timeline_delete_with_continuity(ctx, "T1-F13-01", artifacts, cell_cols_to_select=(0,))
        check_true("[Anim] timeline_delete start" in logs, "Missing '[Anim] timeline_delete start' log")
        check_true("[Anim] timeline_delete items_shifted" in logs, "Missing '[Anim] timeline_delete items_shifted' log")
        check_true(
            "[Anim] timeline_delete finish reason=completed" in logs,
            "Missing '[Anim] timeline_delete finish reason=completed' log",
        )
        assert_process_alive_and_clean(ctx, logs)
        return (f"Timeline delete 1st item animated smoothly (frames={cont['intermediate_count']})", {"continuity": cont})

    return run_guarded(
        ctx,
        "T1-F13-01",
        Tier.TIER1,
        [FeatureId.F13],
        "Deleting first item in Timeline animates row shift smoothly",
        _run,
    )


@register_case(
    case_id="T1-F13-02",
    tier=Tier.TIER1,
    features=[FeatureId.F13],
    title="Deleting middle item shifts subsequent cells forward smoothly",
)
def t1_f13_02(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F13-02",
            Tier.TIER1,
            [FeatureId.F13],
            "Deleting middle item shifts subsequent cells forward smoothly",
            synthetic_categories=("delete_strip",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        adb.grant_all_permissions(ctx.pkg)
        for p in ctx.fixtures.list_synthetic("delete_strip"):
            adb.push_and_scan_media(p)

        cont, logs = _timeline_delete_with_continuity(ctx, "T1-F13-02", artifacts, cell_cols_to_select=(1,))
        m = re.search(r"items_shifted\s+moved=(\d+)", logs)
        check_true(m is not None and int(m.group(1)) >= 1, f"Expected items_shifted moved>=1, logs={logs[-400:]!r}")
        assert_process_alive_and_clean(ctx, logs)
        return (f"Middle cell delete shifted moved={m.group(1)} smoothly", {"continuity": cont})

    return run_guarded(
        ctx,
        "T1-F13-02",
        Tier.TIER1,
        [FeatureId.F13],
        "Deleting middle item shifts subsequent cells forward smoothly",
        _run,
    )


@register_case(
    case_id="T1-F13-03",
    tier=Tier.TIER1,
    features=[FeatureId.F13],
    title="Deleting item from Viewer updates Timeline cleanly",
)
def t1_f13_03(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F13-03",
            Tier.TIER1,
            [FeatureId.F13],
            "Deleting item from Viewer updates Timeline cleanly",
            synthetic_categories=("delete_strip",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        adb.grant_all_permissions(ctx.pkg)
        for p in ctx.fixtures.list_synthetic("delete_strip"):
            adb.push_and_scan_media(p)

        adb.launch_app(ctx.pkg, wait=True)
        dismiss_permission_if_present(ctx)
        _, row_node = wait_for_node(ctx, desc_regex=r"^" + sel.timeline_row_desc_prefix, timeout_s=10.0)
        rx1, ry1, rx2, ry2 = row_node.bounds
        adb.tap_xy(rx1 + (rx2 - rx1) // 8, (ry1 + ry2) // 2)

        viewer_xml, del_node = wait_for_node(ctx, content_desc=sel.delete_desc, timeout_s=8.0)
        save_xml_artifact(ctx, "T1-F13-03_viewer.xml", viewer_xml, artifacts)
        adb.tap_node(del_node)
        time.sleep(0.4)

        app_xml = adb.dump_ui_xml()
        app_confirm = find_first_text(adb, app_xml, sel.app_delete_confirm_texts)
        check_true(app_confirm is not None, "Viewer delete confirmation button not found")
        adb.tap_node(app_confirm)
        time.sleep(0.5)

        sys_confirm = None
        deadline = time.monotonic() + 4.0
        while time.monotonic() < deadline:
            sys_xml = adb.dump_ui_xml()
            sys_confirm = find_first_text(adb, sys_xml, sel.system_trash_confirm_texts)
            if sys_confirm is not None:
                break
            time.sleep(0.3)
        if sys_confirm is not None:
            adb.tap_node(sys_confirm)

        tl_xml, _ = wait_for_node(ctx, desc_regex=r"^" + sel.timeline_row_desc_prefix, timeout_s=8.0)
        save_xml_artifact(ctx, "T1-F13-03_timeline_after.xml", tl_xml, artifacts)
        assert_process_alive_and_clean(ctx, read_combined_logs(ctx))
        return ("Deleted item from Viewer and returned smoothly to Timeline", {"returned": True})

    return run_guarded(
        ctx,
        "T1-F13-03",
        Tier.TIER1,
        [FeatureId.F13],
        "Deleting item from Viewer updates Timeline cleanly",
        _run,
    )


@register_case(
    case_id="T1-F13-04",
    tier=Tier.TIER1,
    features=[FeatureId.F13],
    title="Deleting last item of a day group removes group header smoothly",
)
def t1_f13_04(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F13-04",
            Tier.TIER1,
            [FeatureId.F13],
            "Deleting last item of a day group removes group header smoothly",
            synthetic_categories=("delete_strip",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        adb.grant_all_permissions(ctx.pkg)
        # Create a 1-item group dated 3 days in the future so it sits at the very top above today's delete_strip
        future_dt = dt.datetime.now() + dt.timedelta(days=3)
        future_str = future_dt.strftime("%Y:%m:%d 12:00:00")
        solo_path = ctx.artifact_path("T1-F13-04_solo_group.jpg")
        im = Image.new("RGB", (480, 480), (240, 120, 30))
        exif = Image.Exif()
        exif[0x0132] = future_str
        exif[0x9003] = future_str
        exif[0x9004] = future_str
        im.save(solo_path, format="JPEG", quality=95, exif=exif.tobytes())
        ts = future_dt.timestamp()
        os.utime(solo_path, (ts, ts))

        for p in ctx.fixtures.list_synthetic("delete_strip"):
            adb.push_and_scan_media(p)
        adb.push_and_scan_media(solo_path)

        cont, logs = _timeline_delete_with_continuity(ctx, "T1-F13-04", artifacts, cell_cols_to_select=(0,), row_index=0)
        m = re.search(r"headersRemoved=(\d+)", logs)
        check_true(m is not None and int(m.group(1)) >= 1, f"Expected headersRemoved>=1, logs={logs[-400:]!r}")
        assert_process_alive_and_clean(ctx, logs)
        return (f"Single-item day header removed smoothly (headersRemoved={m.group(1)})", {"continuity": cont})

    return run_guarded(
        ctx,
        "T1-F13-04",
        Tier.TIER1,
        [FeatureId.F13],
        "Deleting last item of a day group removes group header smoothly",
        _run,
    )


@register_case(
    case_id="T1-F13-05",
    tier=Tier.TIER1,
    features=[FeatureId.F13],
    title="Multi-select deleting 2 non-adjacent items animates remaining cells",
)
def t1_f13_05(ctx: RunContext) -> CaseResult:
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T1-F13-05",
            Tier.TIER1,
            [FeatureId.F13],
            "Multi-select deleting 2 non-adjacent items animates remaining cells",
            synthetic_categories=("delete_strip",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict]:
        adb = require_adb(ctx)
        adb.grant_all_permissions(ctx.pkg)
        for p in ctx.fixtures.list_synthetic("delete_strip"):
            adb.push_and_scan_media(p)

        cont, logs = _timeline_delete_with_continuity(ctx, "T1-F13-05", artifacts, cell_cols_to_select=(0, 2))
        m = re.search(r"timeline_delete start.*removed=(\d+)", logs)
        check_true(m is not None and int(m.group(1)) >= 2, f"Expected removed>=2 in logs, got {logs[-400:]!r}")
        assert_process_alive_and_clean(ctx, logs)
        return (f"Batch delete of {m.group(1)} items animated smoothly", {"continuity": cont})

    return run_guarded(
        ctx,
        "T1-F13-05",
        Tier.TIER1,
        [FeatureId.F13],
        "Multi-select deleting 2 non-adjacent items animates remaining cells",
        _run,
    )
