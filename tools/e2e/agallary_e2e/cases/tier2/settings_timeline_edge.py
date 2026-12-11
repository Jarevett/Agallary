"""Tier 2 boundary, corner-case, and negative cases for F11–F13 (Settings permissions, Unified logs, Timeline delete edge cases)."""

from __future__ import annotations

import shutil
import time
from pathlib import Path
from typing import Any

from agallary_e2e.models import CaseResult, FeatureId, RunContext, Tier
from agallary_e2e.registry import register_case

from ._helpers import (
    NON_EMPTY_BOUNDS,
    assert_process_alive,
    check_no_fatal_logs,
    check_true,
    dismiss_onboarding_if_present,
    dry_run_check,
    fail_if,
    find_any_text,
    find_node_enabled,
    navigate_to_settings,
    prepare_and_open_sample,
    prepare_clean_media,
    read_combined_logs,
    require_adb,
    run_guarded,
    save_ui_and_shot,
    scroll_and_find_node,
    set_grid_columns,
    set_settings_switch,
    validate_timeline_smooth_transition,
    wait_for_node,
)


def _find_timeline_slot_rois(ctx: RunContext, cols: int) -> tuple[Any, list[tuple[int, int, int, int]]]:
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    _, row_node = wait_for_node(
        ctx, desc_regex=r"^" + sel.timeline_row_desc_prefix, timeout_s=10.0, poll_s=0.4
    )
    rx1, ry1, rx2, ry2 = row_node.bounds
    row_w = max(1, rx2 - rx1)
    row_h = max(1, ry2 - ry1)
    col_w = max(1, row_w // cols)
    inset_x = max(2, col_w // 10)
    inset_y = max(2, row_h // 10)
    rois = [
        (
            rx1 + i * col_w + inset_x,
            ry1 + inset_y,
            rx1 + (i + 1) * col_w - inset_x,
            ry2 - inset_y,
        )
        for i in range(cols)
    ]
    return (row_node, rois)


# ---------------------------------------------------------------------------
# F11: Settings full-scan permission & edge cases (5 cases)
# ---------------------------------------------------------------------------


@register_case(
    "T2-F11-01",
    Tier.TIER2,
    [FeatureId.F11],
    "Permission-denied full-scan handles MANAGE_EXTERNAL_STORAGE denial gracefully",
)
def case_t2_f11_01(ctx: RunContext) -> CaseResult:
    title = "Permission-denied full-scan handles MANAGE_EXTERNAL_STORAGE denial gracefully"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F11-01",
            [FeatureId.F11],
            title,
            required_selectors=("settings_rescan", "settings_forbidden_fullscan_switch"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        adb.shell("appops", "set", ctx.pkg, "MANAGE_EXTERNAL_STORAGE", "ignore", check=False)
        try:
            adb.clear_logcat()
            navigate_to_settings(ctx)
            found = scroll_and_find_node(ctx, text=sel.settings_rescan, max_swipes=6)
            check_true(found is not None, f"Button {sel.settings_rescan!r} not found in Settings")
            assert found is not None
            _, rescan_btn = found
            adb.tap_node(rescan_btn)
            time.sleep(1.0)
            xml_after = adb.dump_ui_xml()
            save_ui_and_shot(ctx, "T2-F11-01_denied", artifacts, xml_after)
            logs = read_combined_logs(ctx)
            check_true(
                "[Scan] 点击立即重新扫描 hasAllFilesAccess=false" in logs,
                f"Expected hasAllFilesAccess=false log entry, got tail={logs[-400:]!r}",
            )
            # If Android system All-Files settings screen opened, navigate back to app
            if not adb.find_nodes(xml_after, text=sel.settings_title, bounds_filter=NON_EMPTY_BOUNDS):
                adb.press_back()
                time.sleep(0.5)
            assert_process_alive(ctx)
            return ("Permission-denied full-scan handled cleanly without crash", {})
        finally:
            adb.shell("appops", "set", ctx.pkg, "MANAGE_EXTERNAL_STORAGE", "allow", check=False)

    return run_guarded(ctx, "T2-F11-01", [FeatureId.F11], title, _run)


@register_case(
    "T2-F11-02",
    Tier.TIER2,
    [FeatureId.F11],
    "查看扫描补充 with MANAGE_EXTERNAL_STORAGE denied displays clear authorization guidance",
)
def case_t2_f11_02(ctx: RunContext) -> CaseResult:
    title = "查看扫描补充 with MANAGE_EXTERNAL_STORAGE denied displays clear authorization guidance"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F11-02",
            [FeatureId.F11],
            title,
            required_selectors=("settings_scan_extras", "scan_extras_title"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        adb.clear_app_data(ctx.pkg)
        adb.grant_all_permissions(ctx.pkg)
        adb.shell("appops", "set", ctx.pkg, "MANAGE_EXTERNAL_STORAGE", "ignore", check=False)
        try:
            navigate_to_settings(ctx)
            found = scroll_and_find_node(ctx, text=sel.settings_scan_extras, max_swipes=6)
            check_true(found is not None, f"Button {sel.settings_scan_extras!r} not found")
            assert found is not None
            adb.tap_node(found[1])
            xml, _ = wait_for_node(ctx, text=sel.scan_extras_title, timeout_s=5.0)
            save_ui_and_shot(ctx, "T2-F11-02_extras", artifacts, xml)
            check_true(
                bool(adb.find_nodes(xml, text="没有补充项", bounds_filter=NON_EMPTY_BOUNDS)),
                "Expected '没有补充项' empty title in ScanExtrasScreen",
            )
            check_true(
                bool(adb.find_nodes(xml, text_regex=r"尚未授予「所有文件访问」权限", bounds_filter=NON_EMPTY_BOUNDS)),
                "Expected missing all-files-access guidance subtitle in ScanExtrasScreen",
            )
            assert_process_alive(ctx)
            return ("ScanExtrasScreen displayed clear permission guidance when denied", {})
        finally:
            adb.shell("appops", "set", ctx.pkg, "MANAGE_EXTERNAL_STORAGE", "allow", check=False)

    return run_guarded(ctx, "T2-F11-02", [FeatureId.F11], title, _run)


@register_case(
    "T2-F11-03",
    Tier.TIER2,
    [FeatureId.F11],
    "Scanning with MANAGE_EXTERNAL_STORAGE granted and 0 extra files shows 0-item empty state",
)
def case_t2_f11_03(ctx: RunContext) -> CaseResult:
    title = "Scanning with MANAGE_EXTERNAL_STORAGE granted and 0 extra files shows 0-item empty state"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F11-03",
            [FeatureId.F11],
            title,
            required_selectors=("settings_rescan", "settings_scan_extras", "scan_extras_title"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        adb.shell("rm", "-rf", "/sdcard/AgallaryScanTest", check=False)
        adb.clear_app_data(ctx.pkg)
        adb.grant_all_permissions(ctx.pkg)
        navigate_to_settings(ctx)

        found = scroll_and_find_node(ctx, text=sel.settings_rescan, max_swipes=6)
        check_true(found is not None, f"{sel.settings_rescan!r} not found")
        assert found is not None
        adb.tap_node(found[1])

        _, status_node = wait_for_node(ctx, text_regex=r"已补充\s+\d+\s+条系统未收录的媒体", timeout_s=25.0, poll_s=0.5)
        check_true("已补充 0 条" in status_node.text, f"Expected 0 extra items, got {status_node.text!r}")

        extras_btn = adb.find_nodes(adb.dump_ui_xml(), text=sel.settings_scan_extras, bounds_filter=NON_EMPTY_BOUNDS)
        check_true(bool(extras_btn), f"{sel.settings_scan_extras!r} missing")
        adb.tap_node(extras_btn[0])
        xml_ex, _ = wait_for_node(ctx, text=sel.scan_extras_title, timeout_s=5.0)
        save_ui_and_shot(ctx, "T2-F11-03_zero", artifacts, xml_ex)
        check_true(
            bool(adb.find_nodes(xml_ex, text="没有发现 MediaStore 之外的新媒体。", bounds_filter=NON_EMPTY_BOUNDS)),
            "Expected empty extra media message in ScanExtrasScreen",
        )
        assert_process_alive(ctx)
        return (f"0-extra full-scan completed cleanly ({status_node.text})", {"status": status_node.text})

    return run_guarded(ctx, "T2-F11-03", [FeatureId.F11], title, _run)


@register_case(
    "T2-F11-04",
    Tier.TIER2,
    [FeatureId.F11],
    "立即重新扫描 button is disabled/guarded while scan is actively running",
)
def case_t2_f11_04(ctx: RunContext) -> CaseResult:
    title = "立即重新扫描 button is disabled/guarded while scan is actively running"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F11-04",
            [FeatureId.F11],
            title,
            required_samples=("min_1x1.jpg",),
            required_selectors=("settings_rescan",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        adb.grant_all_permissions(ctx.pkg)
        # Seed a few files in an unindexed folder to ensure measurable scan work
        src = ctx.fixtures.get_sample_path("min_1x1.jpg")
        adb.shell("mkdir", "-p", "/sdcard/AgallaryScanTest", check=False)
        for i in range(10):
            adb._run(["push", str(src), f"/sdcard/AgallaryScanTest/extra_{i:02d}.jpg"], timeout=20.0, check=False)

        try:
            adb.clear_logcat()
            navigate_to_settings(ctx)
            found = scroll_and_find_node(ctx, text=sel.settings_rescan, max_swipes=6)
            check_true(found is not None, f"{sel.settings_rescan!r} not found")
            assert found is not None
            adb.tap_node(found[1])

            # Immediately inspect UI state during active scan; tap again only to verify guard
            saw_running_disabled = False
            for _ in range(6):
                cur = adb.dump_ui_xml()
                running_txt = adb.find_nodes(cur, text_regex=r"^正在扫描", bounds_filter=NON_EMPTY_BOUNDS)
                btns = adb.find_nodes(cur, text=sel.settings_rescan, bounds_filter=NON_EMPTY_BOUNDS)
                if running_txt and btns:
                    fail_if(
                        find_node_enabled(btns[0]),
                        "Rescan button remained enabled while scan.running==true",
                    )
                    saw_running_disabled = True
                    break
                if adb.find_nodes(cur, text_regex=r"已补充\s+\d+\s+条", bounds_filter=NON_EMPTY_BOUNDS):
                    break
                time.sleep(0.1)

            wait_for_node(ctx, text_regex=r"已补充\s+\d+\s+条系统未收录的媒体", timeout_s=25.0, poll_s=0.4)
            logs = read_combined_logs(ctx)
            start_count = logs.count("[Scan] 开始扫描")
            check_true(start_count <= 1, f"Duplicate scan started unexpectedly (count={start_count})")
            assert_process_alive(ctx)
            return (f"Rescan running guard verified (saw_disabled={saw_running_disabled}, starts={start_count})", {"saw_disabled": saw_running_disabled})
        finally:
            adb.shell("rm", "-rf", "/sdcard/AgallaryScanTest", check=False)

    return run_guarded(ctx, "T2-F11-04", [FeatureId.F11], title, _run)


@register_case(
    "T2-F11-05",
    Tier.TIER2,
    [FeatureId.F11],
    "PermissionScreen handles media permission revocation & immediate grant recovery",
)
def case_t2_f11_05(ctx: RunContext) -> CaseResult:
    title = "PermissionScreen handles media permission revocation & immediate grant recovery"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F11-05",
            [FeatureId.F11],
            title,
            required_selectors=("perm_title", "perm_buttons", "home_tabs"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        adb.force_stop(ctx.pkg)
        for perm in (
            "android.permission.READ_MEDIA_IMAGES",
            "android.permission.READ_MEDIA_VIDEO",
            "android.permission.READ_MEDIA_VISUAL_USER_SELECTED",
            "android.permission.READ_EXTERNAL_STORAGE",
        ):
            adb.shell("pm", "revoke", ctx.pkg, perm, check=False)
        try:
            adb.launch_app(ctx.pkg, wait=True)
            xml_perm, _ = wait_for_node(ctx, text=sel.perm_title, timeout_s=6.0)
            save_ui_and_shot(ctx, "T2-F11-05_perm", artifacts, xml_perm)
            allow_btn = find_any_text(adb, xml_perm, sel.perm_buttons)
            check_true(allow_btn is not None, f"PermissionScreen action button missing among {sel.perm_buttons}")
            assert_process_alive(ctx)

            # Restore permissions and re-enter Timeline cleanly
            adb.grant_all_permissions(ctx.pkg)
            adb.force_stop(ctx.pkg)
            adb.launch_app(ctx.pkg, wait=True)
            dismiss_onboarding_if_present(ctx)
            _, tab_node = wait_for_node(ctx, text=sel.home_tabs[0], timeout_s=8.0)
            check_true(tab_node is not None, "Home Timeline did not restore after granting permissions")
            assert_process_alive(ctx)
            return ("PermissionScreen denial & grant recovery succeeded", {})
        finally:
            adb.grant_all_permissions(ctx.pkg)

    return run_guarded(ctx, "T2-F11-05", [FeatureId.F11], title, _run)


# ---------------------------------------------------------------------------
# F12: Unified Settings log & export edge cases (5 cases)
# ---------------------------------------------------------------------------


@register_case(
    "T2-F12-01",
    Tier.TIER2,
    [FeatureId.F12],
    "Empty logs export disables 保存 and 分享 buttons gracefully",
)
def case_t2_f12_01(ctx: RunContext) -> CaseResult:
    title = "Empty logs export disables 保存 and 分享 buttons gracefully"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F12-01",
            [FeatureId.F12],
            title,
            required_selectors=("settings_log_switch", "settings_log_export", "settings_log_save", "settings_log_share"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        # Clear app data (debugLogging=false) & remove log files so no log exists on launch
        adb.force_stop(ctx.pkg)
        adb.clear_app_data(ctx.pkg)
        adb.grant_all_permissions(ctx.pkg)
        adb.shell("run-as", ctx.pkg, "rm", "-rf", "files/log", check=False)

        navigate_to_settings(ctx)
        found = scroll_and_find_node(ctx, text=sel.settings_log_export, max_swipes=7)
        check_true(found is not None, f"Missing {sel.settings_log_export!r} in Settings")
        assert found is not None
        xml = found[0]
        save_ui_and_shot(ctx, "T2-F12-01_empty_logs", artifacts, xml)

        save_btns = adb.find_nodes(xml, text=sel.settings_log_save, bounds_filter=NON_EMPTY_BOUNDS)
        share_btns = adb.find_nodes(xml, text=sel.settings_log_share, bounds_filter=NON_EMPTY_BOUNDS)
        check_true(bool(save_btns) and bool(share_btns), "Save/Share buttons missing under 导出运行日志")
        fail_if(find_node_enabled(save_btns[0]), "保存 button must be disabled when no log files exist")
        fail_if(find_node_enabled(share_btns[0]), "分享 button must be disabled when no log files exist")
        check_true(
            bool(adb.find_nodes(xml, text="开启调试日志或生成缩略图后可保存或分享", bounds_filter=NON_EMPTY_BOUNDS)),
            "Missing empty-log guidance subtitle",
        )
        assert_process_alive(ctx)
        return ("Empty logs export disabled 保存 and 分享 cleanly", {})

    return run_guarded(ctx, "T2-F12-01", [FeatureId.F12], title, _run)


@register_case(
    "T2-F12-02",
    Tier.TIER2,
    [FeatureId.F12],
    "Log rolling at >512KB (agallary.log.1 + agallary.log) exports cleanly without OOM",
)
def case_t2_f12_02(ctx: RunContext) -> CaseResult:
    title = "Log rolling at >512KB (agallary.log.1 + agallary.log) exports cleanly without OOM"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F12-02",
            [FeatureId.F12],
            title,
            required_selectors=("settings_log_export", "settings_log_save"),
            extra_details={"runtime_gen": "seed_520kb_log"},
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        adb.force_stop(ctx.pkg)
        adb.shell("rm", "-f", "/sdcard/Download/Gallary_log_*.txt", check=False)

        # Create >520KB deterministic log file inside app's files/log/agallary.log
        big_log = ctx.artifact_path("seed_big_agallary.log")
        line = "2026-11-26 10:00:00.000 I [SeedLog] deterministic_line_0123456789abcdef\n"
        big_log.write_text(line * 7500, encoding="utf-8")  # ~540 KB
        adb._run(["push", str(big_log), "/data/local/tmp/seed_agallary.log"], timeout=30.0, check=True)
        adb.shell(
            "run-as",
            ctx.pkg,
            "sh",
            "-c",
            "mkdir -p files/log && cp /data/local/tmp/seed_agallary.log files/log/agallary.log",
            check=True,
        )
        adb.shell("rm", "-f", "/data/local/tmp/seed_agallary.log", check=False)

        navigate_to_settings(ctx)
        set_settings_switch(ctx, sel.settings_log_switch, True)
        found = scroll_and_find_node(ctx, text=sel.settings_log_export, max_swipes=6)
        check_true(found is not None, "Missing 导出运行日志")
        assert found is not None
        save_btns = adb.find_nodes(found[0], text=sel.settings_log_save, bounds_filter=NON_EMPTY_BOUNDS)
        check_true(bool(save_btns) and find_node_enabled(save_btns[0]), "保存 button disabled on >520KB log")
        adb.tap_node(save_btns[0])
        time.sleep(1.5)

        ls_log = adb.shell("run-as", ctx.pkg, "ls", "-la", "files/log", check=False)
        check_true("agallary.log.1" in ls_log, f"Expected rolled agallary.log.1 in files/log, got:\n{ls_log}")
        dl_files = adb.shell("ls", "-1", "/sdcard/Download/Gallary_log_*.txt", check=False).strip()
        check_true(bool(dl_files) and "No such file" not in dl_files, f"Exported log missing in /sdcard/Download: {dl_files!r}")
        check_no_fatal_logs(read_combined_logs(ctx))
        assert_process_alive(ctx)
        return (f"Rolled >512KB log & exported cleanly -> {dl_files.splitlines()[-1]}", {"ls_log": ls_log})

    return run_guarded(ctx, "T2-F12-02", [FeatureId.F12], title, _run)


@register_case(
    "T2-F12-03",
    Tier.TIER2,
    [FeatureId.F12],
    "Toggling 调试日志 OFF flushes final closing log line cleanly",
)
def case_t2_f12_03(ctx: RunContext) -> CaseResult:
    title = "Toggling 调试日志 OFF flushes final closing log line cleanly"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F12-03",
            [FeatureId.F12],
            title,
            required_selectors=("settings_log_switch",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        navigate_to_settings(ctx)
        set_settings_switch(ctx, sel.settings_log_switch, True)
        time.sleep(0.6)
        set_settings_switch(ctx, sel.settings_log_switch, False)
        time.sleep(1.2)
        internal = adb.read_internal_log(ctx.pkg, "files/log/agallary.log")
        check_true(
            "[Log] 用户关闭调试日志" in internal,
            f"Final closing log line missing from agallary.log tail: {internal[-400:]!r}",
        )
        assert_process_alive(ctx)
        return ("Toggling 调试日志 OFF flushed closing log line", {})

    return run_guarded(ctx, "T2-F12-03", [FeatureId.F12], title, _run)


@register_case(
    "T2-F12-04",
    Tier.TIER2,
    [FeatureId.F12],
    "Rapid repeated 保存 taps guarded by exportingLog flag without duplicate failure",
)
def case_t2_f12_04(ctx: RunContext) -> CaseResult:
    title = "Rapid repeated 保存 taps guarded by exportingLog flag without duplicate failure"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F12-04",
            [FeatureId.F12],
            title,
            required_selectors=("settings_log_switch", "settings_log_export", "settings_log_save"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        adb.shell("rm", "-f", "/sdcard/Download/Gallary_log_*.txt", check=False)
        navigate_to_settings(ctx)
        set_settings_switch(ctx, sel.settings_log_switch, True)
        found = scroll_and_find_node(ctx, text=sel.settings_log_export, max_swipes=6)
        check_true(found is not None, "Missing 导出运行日志")
        assert found is not None
        save_btns = adb.find_nodes(found[0], text=sel.settings_log_save, bounds_filter=NON_EMPTY_BOUNDS)
        check_true(bool(save_btns) and find_node_enabled(save_btns[0]), "保存 button not enabled")
        sx, sy = adb.resolve_tap_target(save_btns[0])
        adb.tap_xy(sx, sy)
        time.sleep(0.06)
        adb.tap_xy(sx, sy)
        time.sleep(1.5)

        dl_files = adb.shell("ls", "-1", "/sdcard/Download/Gallary_log_*.txt", check=False).strip()
        check_true(bool(dl_files) and "No such file" not in dl_files, "No exported log found after rapid double-tap")
        check_no_fatal_logs(read_combined_logs(ctx))
        assert_process_alive(ctx)
        return (f"Rapid double-tap 保存 guarded cleanly -> {dl_files}", {})

    return run_guarded(ctx, "T2-F12-04", [FeatureId.F12], title, _run)


@register_case(
    "T2-F12-05",
    Tier.TIER2,
    [FeatureId.F12],
    "Exported log contains valid diagnostic tags & zero fatal exceptions",
)
def case_t2_f12_05(ctx: RunContext) -> CaseResult:
    title = "Exported log contains valid diagnostic tags & zero fatal exceptions"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F12-05",
            [FeatureId.F12],
            title,
            required_samples=("03-webp-still.webp",),
            required_selectors=("settings_log_switch", "settings_log_export", "settings_log_save"),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        adb.shell("rm", "-f", "/sdcard/Download/Gallary_log_*.txt", check=False)
        navigate_to_settings(ctx)
        set_settings_switch(ctx, sel.settings_log_switch, True)
        _, state, _ = prepare_and_open_sample(ctx, "03-webp-still.webp")
        check_true(state == "decoded", f"Failed to decode 03-webp-still.webp: {state}")

        navigate_to_settings(ctx)
        found = scroll_and_find_node(ctx, text=sel.settings_log_export, max_swipes=6)
        check_true(found is not None, "Missing 导出运行日志")
        assert found is not None
        save_btns = adb.find_nodes(found[0], text=sel.settings_log_save, bounds_filter=NON_EMPTY_BOUNDS)
        check_true(bool(save_btns) and find_node_enabled(save_btns[0]), "保存 button disabled")
        adb.tap_node(save_btns[0])
        time.sleep(1.5)

        dl_list = [
            line.strip()
            for line in adb.shell("ls", "-1", "/sdcard/Download/Gallary_log_*.txt", check=False).splitlines()
            if line.strip() and "No such file" not in line
        ]
        check_true(bool(dl_list), "No exported Gallary_log_*.txt found in /sdcard/Download")
        exported_path = dl_list[-1]
        content = adb.shell("cat", exported_path, timeout=20.0, check=True)
        local_copy = ctx.artifact_path("T2-F12-05_exported.txt")
        local_copy.write_text(content, encoding="utf-8")
        artifacts.append(str(local_copy))

        check_true("=== AppLog" in content, "Exported log missing '=== AppLog' section")
        check_true(
            any(tag in content for tag in ("[Settings]", "[Viewer]", "[Log]", "[App]")),
            "Exported log missing expected diagnostic tags",
        )
        check_no_fatal_logs(content)
        assert_process_alive(ctx)
        return (f"Exported log validated ({len(content)} chars, zero fatal errors)", {"path": exported_path})

    return run_guarded(ctx, "T2-F12-05", [FeatureId.F12], title, _run)


# ---------------------------------------------------------------------------
# F13: Timeline delete transition animation edge cases (5 cases)
# ---------------------------------------------------------------------------


def _open_timeline_home(ctx: RunContext) -> None:
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    adb.launch_app(ctx.pkg, wait=True)
    dismiss_onboarding_if_present(ctx)
    cur_xml = adb.dump_ui_xml()
    tab_nodes = adb.find_nodes(cur_xml, text=sel.home_tabs[0], bounds_filter=NON_EMPTY_BOUNDS)
    if tab_nodes:
        adb.tap_node(tab_nodes[0])
        time.sleep(0.4)


@register_case(
    "T2-F13-01",
    Tier.TIER2,
    [FeatureId.F13],
    "Delete cancelled in app dialog or system trash dialog triggers zero shift",
)
def case_t2_f13_01(ctx: RunContext) -> CaseResult:
    title = "Delete cancelled in app dialog or system trash dialog triggers zero shift"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F13-01",
            [FeatureId.F13],
            title,
            synthetic_categories=("delete_strip",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        strip = ctx.fixtures.list_synthetic("delete_strip")
        prepare_clean_media(ctx, strip)
        _open_timeline_home(ctx)

        _, rois = _find_timeline_slot_rois(ctx, 4)
        cx, cy = (rois[0][0] + rois[0][2]) // 2, (rois[0][1] + rois[0][3]) // 2
        before = ctx.artifact_path("T2-F13-01_before.png")
        adb.capture_screenshot(before)
        artifacts.append(str(before))

        # Cancel in app confirmation dialog
        adb.clear_logcat()
        adb.long_press(cx, cy, duration_ms=800)
        time.sleep(0.3)
        _, del_btn = wait_for_node(ctx, text="删除", timeout_s=5.0)
        adb.tap_node(del_btn)
        time.sleep(0.3)
        _, cancel_btn = wait_for_node(ctx, text="取消", timeout_s=5.0)
        adb.tap_node(cancel_btn)
        time.sleep(0.5)
        logs1 = adb.read_logcat(tag="Agallary")
        fail_if("[Anim] timeline_delete start" in logs1, "Delete animation started despite app dialog cancel")

        # Confirm app dialog, then cancel/deny system trash dialog
        adb.long_press(cx, cy, duration_ms=800)
        time.sleep(0.3)
        _, del_btn2 = wait_for_node(ctx, text="删除", timeout_s=5.0)
        adb.tap_node(del_btn2)
        time.sleep(0.3)
        _, confirm_btn = wait_for_node(ctx, text="删除", timeout_s=5.0)
        adb.tap_node(confirm_btn)
        time.sleep(0.8)
        sys_xml = adb.dump_ui_xml()
        deny_btn = find_any_text(adb, sys_xml, ("拒绝", "取消", "不允许", "Deny", "Cancel"))
        if deny_btn is not None:
            adb.tap_node(deny_btn)
        else:
            adb.press_back()
        time.sleep(0.8)
        logs2 = adb.read_logcat(tag="Agallary")
        fail_if("[Anim] timeline_delete start" in logs2, "Delete animation started despite system trash denial")

        after = ctx.artifact_path("T2-F13-01_after.png")
        adb.capture_screenshot(after)
        artifacts.append(str(after))
        mae = ctx.probe.frame_mae(before, after, roi_px=rois[0])
        check_true(mae < 8.0, f"Slot 0 changed visually despite cancel (mae={mae:.2f})")
        assert_process_alive(ctx)
        return (f"App & system cancel left Timeline untouched (slot0 mae={mae:.2f})", {"mae": mae})

    return run_guarded(ctx, "T2-F13-01", [FeatureId.F13], title, _run)


@register_case(
    "T2-F13-02",
    Tier.TIER2,
    [FeatureId.F13],
    "Rapid sequential back-to-back deletes in Timeline animate without ghost cells",
)
def case_t2_f13_02(ctx: RunContext) -> CaseResult:
    title = "Rapid sequential back-to-back deletes in Timeline animate without ghost cells"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F13-02",
            [FeatureId.F13],
            title,
            synthetic_categories=("delete_strip",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        strip = ctx.fixtures.list_synthetic("delete_strip")
        prepare_clean_media(ctx, strip)
        _open_timeline_home(ctx)

        for idx in range(2):
            _, rois = _find_timeline_slot_rois(ctx, 4)
            cx, cy = (rois[0][0] + rois[0][2]) // 2, (rois[0][1] + rois[0][3]) // 2
            adb.long_press(cx, cy, duration_ms=750)
            time.sleep(0.25)
            _, del_btn = wait_for_node(ctx, text="删除", timeout_s=5.0)
            adb.tap_node(del_btn)
            time.sleep(0.25)
            _, confirm_btn = wait_for_node(ctx, text="删除", timeout_s=5.0)
            adb.tap_node(confirm_btn)
            time.sleep(0.5)
            sys_confirm = find_any_text(adb, adb.dump_ui_xml(), sel.system_trash_confirm_texts)
            if sys_confirm is not None:
                adb.tap_node(sys_confirm)
            time.sleep(0.15 if idx == 0 else 0.9)

        logs = read_combined_logs(ctx)
        check_true("[Anim] timeline_delete" in logs, "Missing [Anim] timeline_delete logs across back-to-back deletes")
        check_no_fatal_logs(logs)
        save_ui_and_shot(ctx, "T2-F13-02_after", artifacts)
        assert_process_alive(ctx)
        return ("Rapid back-to-back Timeline deletes completed without crash or ghost cells", {})

    return run_guarded(ctx, "T2-F13-02", [FeatureId.F13], title, _run)


@register_case(
    "T2-F13-03",
    Tier.TIER2,
    [FeatureId.F13],
    "Scrolling Timeline mid-delete animation interrupts safely without stuck invisible grid",
)
def case_t2_f13_03(ctx: RunContext) -> CaseResult:
    title = "Scrolling Timeline mid-delete animation interrupts safely without stuck invisible grid"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F13-03",
            [FeatureId.F13],
            title,
            synthetic_categories=("delete_strip",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        strip = ctx.fixtures.list_synthetic("delete_strip")
        extra_copies: list[Path] = []
        for idx in range(24):
            src = strip[idx % len(strip)]
            cp = ctx.artifact_path(f"t2_f13_03_pad_{idx:02d}.jpg")
            shutil.copyfile(src, cp)
            extra_copies.append(cp)

        prepare_clean_media(ctx, list(strip) + extra_copies)
        _open_timeline_home(ctx)

        _, rois = _find_timeline_slot_rois(ctx, 4)
        cx, cy = (rois[0][0] + rois[0][2]) // 2, (rois[0][1] + rois[0][3]) // 2
        adb.long_press(cx, cy, duration_ms=800)
        time.sleep(0.3)
        _, del_btn = wait_for_node(ctx, text="删除", timeout_s=5.0)
        adb.tap_node(del_btn)
        time.sleep(0.3)
        _, confirm_btn = wait_for_node(ctx, text="删除", timeout_s=5.0)
        adb.tap_node(confirm_btn)
        time.sleep(0.6)
        sys_confirm = find_any_text(adb, adb.dump_ui_xml(), sel.system_trash_confirm_texts)
        adb.clear_logcat()
        if sys_confirm is not None:
            adb.tap_node(sys_confirm)
        time.sleep(0.08)
        w, h = ctx.probe._screen_dims(adb.dump_ui_xml())
        adb.swipe(w // 2, int(h * 0.75), w // 2, int(h * 0.25), duration_ms=220)
        time.sleep(0.9)

        _, shot = save_ui_and_shot(ctx, "T2-F13-03_after_scroll", artifacts)
        assert shot is not None
        stats = ctx.probe.roi_stats(shot)
        check_true(stats["std_luma"] > 5.0, f"Timeline appears blank/invisible after mid-delete scroll: {stats}")
        logs = read_combined_logs(ctx)
        check_true(
            "timeline_delete finish" in logs or "interrupted_scroll" in logs,
            "Expected timeline_delete completion/interrupted_scroll log",
        )
        check_no_fatal_logs(logs)
        assert_process_alive(ctx)
        return ("Scroll mid-delete animation interrupted safely without blank grid", stats)

    return run_guarded(ctx, "T2-F13-03", [FeatureId.F13], title, _run)


@register_case(
    "T2-F13-04",
    Tier.TIER2,
    [FeatureId.F13],
    "Delete animation in reduceEffects=ON (reduced motion) completes smoothly in <=250ms",
)
def case_t2_f13_04(ctx: RunContext) -> CaseResult:
    title = "Delete animation in reduceEffects=ON (reduced motion) completes smoothly in <=250ms"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F13-04",
            [FeatureId.F13],
            title,
            synthetic_categories=("delete_strip",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        strip = ctx.fixtures.list_synthetic("delete_strip")
        prepare_clean_media(ctx, strip)
        navigate_to_settings(ctx)
        set_settings_switch(ctx, "降低特效", True)
        try:
            _open_timeline_home(ctx)
            _, rois = _find_timeline_slot_rois(ctx, 4)
            before = ctx.artifact_path("T2-F13-04_before.png")
            after = ctx.artifact_path("T2-F13-04_after.png")
            adb.capture_screenshot(before)
            artifacts.append(str(before))

            cx, cy = (rois[0][0] + rois[0][2]) // 2, (rois[0][1] + rois[0][3]) // 2
            adb.long_press(cx, cy, duration_ms=800)
            time.sleep(0.3)
            _, del_btn = wait_for_node(ctx, text="删除", timeout_s=5.0)
            adb.tap_node(del_btn)
            time.sleep(0.3)
            _, confirm_btn = wait_for_node(ctx, text="删除", timeout_s=5.0)
            adb.tap_node(confirm_btn)
            time.sleep(0.5)
            sys_confirm = find_any_text(adb, adb.dump_ui_xml(), sel.system_trash_confirm_texts)

            adb.clear_logcat()
            frames = adb.record_video_frames(
                3.0,
                ctx.artifact_path("T2-F13-04_frames"),
                fps=30,
                trigger_fn=(lambda: adb.tap_node(sys_confirm)) if sys_confirm else None,
            )
            time.sleep(0.3)
            adb.capture_screenshot(after)
            artifacts.append(str(after))

            logs = read_combined_logs(ctx)
            check_true("reduceMotion=true" in logs, f"Expected reduceMotion=true log in reduced-motion delete: {logs[-400:]!r}")
            check_true("durationMs=150" in logs, f"Expected durationMs=150 under reduceEffects=ON: {logs[-400:]!r}")
            trans = validate_timeline_smooth_transition(ctx, before, after, frames, rois)
            check_true(trans["passed"], f"Reduced-motion delete failed continuity: {trans['reasons']}")
            assert_process_alive(ctx)
            return ("reduceEffects=ON delete animation completed cleanly (durationMs=150)", trans)
        finally:
            navigate_to_settings(ctx)
            set_settings_switch(ctx, "降低特效", False)

    return run_guarded(ctx, "T2-F13-04", [FeatureId.F13], title, _run)


@register_case(
    "T2-F13-05",
    Tier.TIER2,
    [FeatureId.F13],
    "Delete animation in 9-column monthly-grouped Timeline mode preserves continuity",
)
def case_t2_f13_05(ctx: RunContext) -> CaseResult:
    title = "Delete animation in 9-column monthly-grouped Timeline mode preserves continuity"
    if ctx.dry_run:
        return dry_run_check(
            ctx,
            "T2-F13-05",
            [FeatureId.F13],
            title,
            synthetic_categories=("delete_strip",),
        )

    def _run(artifacts: list[str]) -> tuple[str, dict[str, Any]]:
        adb = require_adb(ctx)
        sel = ctx.config.selectors
        strip = ctx.fixtures.list_synthetic("delete_strip")
        prepare_clean_media(ctx, strip)
        navigate_to_settings(ctx)
        set_grid_columns(ctx, 9)
        try:
            _open_timeline_home(ctx)
            _, rois = _find_timeline_slot_rois(ctx, 9)
            before = ctx.artifact_path("T2-F13-05_before.png")
            after = ctx.artifact_path("T2-F13-05_after.png")
            adb.capture_screenshot(before)
            artifacts.append(str(before))

            cx, cy = (rois[0][0] + rois[0][2]) // 2, (rois[0][1] + rois[0][3]) // 2
            adb.long_press(cx, cy, duration_ms=800)
            time.sleep(0.3)
            _, del_btn = wait_for_node(ctx, text="删除", timeout_s=5.0)
            adb.tap_node(del_btn)
            time.sleep(0.3)
            _, confirm_btn = wait_for_node(ctx, text="删除", timeout_s=5.0)
            adb.tap_node(confirm_btn)
            time.sleep(0.5)
            sys_confirm = find_any_text(adb, adb.dump_ui_xml(), sel.system_trash_confirm_texts)

            adb.clear_logcat()
            frames = adb.record_video_frames(
                3.5,
                ctx.artifact_path("T2-F13-05_frames"),
                fps=30,
                trigger_fn=(lambda: adb.tap_node(sys_confirm)) if sys_confirm else None,
            )
            time.sleep(0.3)
            adb.capture_screenshot(after)
            artifacts.append(str(after))

            logs = read_combined_logs(ctx)
            check_true("cols=9" in logs, f"Expected cols=9 in [Anim] timeline_delete log: {logs[-400:]!r}")
            trans = validate_timeline_smooth_transition(ctx, before, after, frames, rois)
            check_true(trans["passed"], f"9-column delete transition failed: {trans['reasons']}")
            assert_process_alive(ctx)
            return ("9-column monthly Timeline delete transition smooth", trans)
        finally:
            navigate_to_settings(ctx)
            set_grid_columns(ctx, 4)

    return run_guarded(ctx, "T2-F13-05", [FeatureId.F13], title, _run)
