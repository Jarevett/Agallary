"""Tier 4 Scenario 5: Timeline Multi-Day Browsing & Sequential Delete Animation Workflow (T4-SCEN-05)."""

from __future__ import annotations

import time
from typing import Any

from agallary_e2e.models import CaseResult, FeatureId, RunContext, Status, Tier
from agallary_e2e.registry import register_case

from ._helpers import (
    NON_EMPTY_BOUNDS,
    collect_combined_logs,
    dry_run_check_assets,
    ensure_app_ready,
    finalize_case_result,
    find_first_node,
    require_adb,
    verify_transition_strict,
)

STRIP_NAMES = tuple(f"del_{i:02d}_{c}.jpg" for i, c in enumerate(("red", "green", "blue", "yellow", "magenta", "cyan"), 1))


def _derive_row_slot_rois(bounds: tuple[int, int, int, int], cols: int = 3) -> list[tuple[int, int, int, int]]:
    rx1, ry1, rx2, ry2 = bounds
    row_w = max(1, rx2 - rx1)
    row_h = max(1, ry2 - ry1)
    col_w = row_w // cols
    inset_x = max(4, col_w // 12)
    inset_y = max(4, row_h // 12)
    return [
        (rx1 + i * col_w + inset_x, ry1 + inset_y, rx1 + (i + 1) * col_w - inset_x, ry2 - inset_y)
        for i in range(cols)
    ]


def _perform_single_delete(ctx: RunContext, seq_idx: int) -> tuple[bool, list[str], dict[str, Any], list[str], str]:
    adb = require_adb(ctx)
    sel = ctx.config.selectors

    deadline = time.monotonic() + 10.0
    row_node = None
    while time.monotonic() < deadline:
        xml = adb.dump_ui_xml()
        row_node = find_first_node(adb, xml, desc_regex=r"^" + sel.timeline_row_desc_prefix)
        if row_node is not None:
            break
        time.sleep(0.4)
    if row_node is None:
        return (False, [f"delete#{seq_idx}: timeline-row-* not found"], {}, [], "")

    slot_rois = _derive_row_slot_rois(row_node.bounds, cols=3)
    before_path = ctx.artifact_path(f"t4_s05_del{seq_idx}_before.png")
    after_path = ctx.artifact_path(f"t4_s05_del{seq_idx}_after.png")
    frames_dir = ctx.artifact_path(f"t4_s05_del{seq_idx}_frames")
    adb.capture_screenshot(before_path)

    cx = (slot_rois[0][0] + slot_rois[0][2]) // 2
    cy = (slot_rois[0][1] + slot_rois[0][3]) // 2
    adb.long_press(cx, cy, duration_ms=800)
    time.sleep(0.4)

    del_btn = find_first_node(adb, adb.dump_ui_xml(), texts=("删除",))
    if del_btn is None:
        return (False, [f"delete#{seq_idx}: selection bar '删除' button missing"], {}, [str(before_path)], "")
    adb.tap_node(del_btn)
    time.sleep(0.4)

    confirm_btn = find_first_node(adb, adb.dump_ui_xml(), texts=sel.app_delete_confirm_texts)
    if confirm_btn is None:
        return (False, [f"delete#{seq_idx}: app ConfirmDialog delete button missing"], {}, [str(before_path)], "")
    adb.tap_node(confirm_btn)
    time.sleep(0.5)

    sys_confirm = None
    sys_deadline = time.monotonic() + 4.0
    while time.monotonic() < sys_deadline:
        sys_confirm = find_first_node(adb, adb.dump_ui_xml(), texts=sel.system_trash_confirm_texts)
        if sys_confirm is not None:
            break
        time.sleep(0.3)

    def _trigger() -> None:
        if sys_confirm is not None:
            adb.tap_node(sys_confirm)

    adb.clear_logcat()
    frames = adb.record_video_frames(duration_s=3.5, out_dir=frames_dir, fps=30, trigger_fn=_trigger)
    time.sleep(0.3)
    adb.capture_screenshot(after_path)

    ok, reasons, cont = verify_transition_strict(ctx, frames, slot_rois, before_path, after_path)
    logs = collect_combined_logs(ctx, ctx.pkg, include_internal=False)
    for marker in ("[Anim] timeline_delete start", "items_shifted", "finish reason=completed"):
        if marker not in logs:
            ok = False
            reasons.append(f"delete#{seq_idx}: missing animation log marker {marker!r}")

    return (ok, reasons, cont, [str(before_path), str(after_path)], logs)


@register_case(
    case_id="T4-SCEN-05",
    tier=Tier.TIER4,
    features=[FeatureId.F12, FeatureId.F13, FeatureId.F15],
    title="Timeline Multi-Day Browsing & Sequential Delete Animation Workflow",
)
def t4_scen_05_timeline_delete_animation(ctx: RunContext) -> CaseResult:
    feats = [FeatureId.F12, FeatureId.F13, FeatureId.F15]
    title = "Timeline Multi-Day Browsing & Sequential Delete Animation Workflow"
    assets = STRIP_NAMES + ("03-webp-still.webp",)
    if ctx.dry_run:
        return dry_run_check_assets(ctx, "T4-SCEN-05", Tier.TIER4, feats, title, assets)

    t0 = time.monotonic()
    adb = require_adb(ctx)
    try:
        ctx.fixtures.ensure_all_fixtures()
    except Exception as exc:
        err = f"ensure_all_fixtures failed: {exc}"
        return CaseResult(
            case_id="T4-SCEN-05",
            tier=Tier.TIER4,
            features=feats,
            title=title,
            status=Status.FAIL,
            duration_s=time.monotonic() - t0,
            summary=err,
            details={"errors": [err]},
        )
    ensure_app_ready(ctx, ctx.pkg, clear_data=True)

    del_dir = f"{ctx.config.remote_media_dir.rstrip('/')}/DeleteStrip"
    for name in assets:
        adb.push_and_scan_media(ctx.fixtures.get_sample_path(name), remote_dir=del_dir)

    ensure_app_ready(ctx, ctx.pkg)
    tab = find_first_node(adb, adb.dump_ui_xml(), texts=("时间轴",))
    if tab is not None:
        adb.tap_node(tab)
        time.sleep(0.4)

    # Brief multi-day scroll and return to top
    adb.swipe(540, 1750, 540, 750, duration_ms=250)
    time.sleep(0.3)
    adb.swipe(540, 750, 540, 1750, duration_ms=250)
    time.sleep(0.4)

    errs: list[str] = []
    artifacts: list[str] = []
    all_logs: list[str] = []
    seq_details: dict[str, Any] = {}

    for seq_idx in (1, 2):
        ok, reasons, cont, arts, logs = _perform_single_delete(ctx, seq_idx)
        artifacts.extend(arts)
        all_logs.append(logs)
        seq_details[f"delete_{seq_idx}"] = {"passed": ok, "continuity": cont, "reasons": reasons}
        if not ok:
            errs.extend(reasons)

    return finalize_case_result(
        ctx,
        "T4-SCEN-05",
        feats,
        title,
        t0,
        errs,
        ok_summary="Sequential Timeline delete transition animations passed continuity & log checks",
        details=seq_details,
        artifacts=artifacts,
        logs="\n".join(all_logs),
    )
