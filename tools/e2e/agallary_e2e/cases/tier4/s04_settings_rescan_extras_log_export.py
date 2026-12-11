"""Tier 4 Scenario 4: Settings Rescan, Scan-Extras & Unified Diagnostic Log Export Workflow (T4-SCEN-04)."""

from __future__ import annotations

import time

from agallary_e2e.models import CaseResult, FeatureId, RunContext, Tier
from agallary_e2e.registry import register_case

from ._helpers import (
    NON_EMPTY_BOUNDS,
    collect_combined_logs,
    dry_run_check_assets,
    finalize_case_result,
    find_first_node,
    navigate_to_settings,
    require_adb,
    scroll_settings_find_and_tap,
    set_settings_switch,
)


@register_case(
    case_id="T4-SCEN-04",
    tier=Tier.TIER4,
    features=[FeatureId.F11, FeatureId.F12, FeatureId.F15],
    title="Settings Rescan, Scan-Extras & Unified Diagnostic Log Export Workflow",
)
def t4_scen_04_settings_rescan_extras_log_export(ctx: RunContext) -> CaseResult:
    feats = [FeatureId.F11, FeatureId.F12, FeatureId.F15]
    title = "Settings Rescan, Scan-Extras & Unified Diagnostic Log Export Workflow"
    asset = "01-jxl-still.jxl"
    if ctx.dry_run:
        return dry_run_check_assets(ctx, "T4-SCEN-04", Tier.TIER4, feats, title, [asset])

    t0 = time.monotonic()
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    adb.clear_logcat()

    # 1. Seed /sdcard/AgallaryScanExtraTest/extra_test.jxl + .nomedia
    extra_dir = "/sdcard/AgallaryScanExtraTest"
    adb.shell("mkdir", "-p", extra_dir, check=True)
    adb.shell("touch", f"{extra_dir}/.nomedia", check=True)
    src = ctx.fixtures.get_sample_path(asset)
    adb._run(["push", str(src), f"{extra_dir}/extra_test.jxl"], timeout=60.0, check=True)

    errs: list[str] = []
    settings_xml = navigate_to_settings(ctx, ctx.pkg)

    # 2. Verify F11 Settings media index controls directly visible & no full-scan switch
    fullscan_found = find_first_node(adb, settings_xml, texts=(sel.settings_forbidden_fullscan_switch,)) is not None
    if fullscan_found:
        errs.append(f"F11 forbidden switch {sel.settings_forbidden_fullscan_switch!r} present")
    if find_first_node(adb, settings_xml, texts=(sel.settings_rescan,)) is None:
        errs.append(f"F11 '{sel.settings_rescan}' not directly visible")
    if find_first_node(adb, settings_xml, texts=(sel.settings_scan_extras,)) is None:
        errs.append(f"F11 '{sel.settings_scan_extras}' not directly visible")

    # 3. Verify F11/F12 forbidden full-scan switch & old split log labels absent across ALL Settings scroll pages
    for attempt in range(4):
        cur = adb.dump_ui_xml()
        if not fullscan_found and find_first_node(adb, cur, texts=(sel.settings_forbidden_fullscan_switch,)) is not None:
            fullscan_found = True
            errs.append(f"F11 forbidden switch {sel.settings_forbidden_fullscan_switch!r} present")
        for old_lbl in sel.settings_forbidden_old_log_labels:
            if find_first_node(adb, cur, texts=(old_lbl,)) is not None:
                errs.append(f"F12 old split log label {old_lbl!r} present")
        if attempt < 3:
            adb.swipe(540, 1800, 540, 800, duration_ms=300)
            time.sleep(0.3)

    navigate_to_settings(ctx, ctx.pkg)
    set_settings_switch(ctx, sel.settings_log_switch, True)

    # 4. Trigger rescan and inspect ScanExtras
    navigate_to_settings(ctx, ctx.pkg)
    rescan_btn = scroll_settings_find_and_tap(ctx, text=sel.settings_rescan, max_swipes=3)
    if rescan_btn is None:
        errs.append(f"F11 unable to tap '{sel.settings_rescan}'")
    else:
        time.sleep(2.5)

    extras_btn = scroll_settings_find_and_tap(ctx, text=sel.settings_scan_extras, max_swipes=3)
    if extras_btn is None:
        errs.append(f"F11 unable to tap '{sel.settings_scan_extras}'")
    else:
        deadline = time.monotonic() + 5.0
        found_extras = False
        while time.monotonic() < deadline:
            if find_first_node(adb, adb.dump_ui_xml(), texts=(sel.scan_extras_title,)) is not None:
                found_extras = True
                break
            time.sleep(0.3)
        if not found_extras:
            errs.append(f"F11 '{sel.scan_extras_title}' page did not open")
        adb.press_back()
        time.sleep(0.3)

    # 5. Export diagnostic log via Save + Share
    navigate_to_settings(ctx, ctx.pkg)
    export_node = scroll_settings_find_and_tap(ctx, text=sel.settings_log_export, max_swipes=5)
    # Scroll ensured export row visible; locate "保存" and "分享"
    cur_xml = adb.dump_ui_xml()
    save_nodes = adb.find_nodes(cur_xml, text=sel.settings_log_save, bounds_filter=NON_EMPTY_BOUNDS)
    if not save_nodes:
        if export_node is None:
            errs.append(f"F12 '{sel.settings_log_export}' row not found")
        errs.append(f"F12 '{sel.settings_log_save}' button missing")
    else:
        adb.tap_node(save_nodes[0])
        time.sleep(1.0)

    share_nodes = adb.find_nodes(adb.dump_ui_xml(), text=sel.settings_log_share, bounds_filter=NON_EMPTY_BOUNDS)
    if not share_nodes:
        errs.append(f"F12 '{sel.settings_log_share}' button missing")
    else:
        adb.tap_node(share_nodes[0])
        time.sleep(0.6)
        adb.press_back()
        time.sleep(0.3)

    logs = collect_combined_logs(ctx, ctx.pkg)
    if "[ScanExtras]" not in logs:
        errs.append("F11/F12 missing [ScanExtras] log marker")
    if "[Log] 保存运行日志到 Download" not in logs:
        errs.append("F12 missing '[Log] 保存运行日志到 Download' log marker")

    dl_listing = adb.shell("sh", "-c", "ls -s /sdcard/Download/Gallary_log_*.txt 2>/dev/null", check=False).strip()
    if not dl_listing or dl_listing.startswith("0 "):
        errs.append(f"F12 exported Gallary_log_*.txt missing or empty in /sdcard/Download: {dl_listing!r}")

    return finalize_case_result(
        ctx,
        "T4-SCEN-04",
        feats,
        title,
        t0,
        errs,
        ok_summary="Settings rescan + ScanExtras + unified diagnostic log export passed",
        details={"exported_files": dl_listing},
        logs=logs,
    )
