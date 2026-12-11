"""Shared opaque-box workflow helpers for Tier 4 scenarios (no @register_case here)."""

from __future__ import annotations

import time
from pathlib import Path
from typing import Any, Sequence

from lxml import etree

from agallary_e2e.adb_driver import AdbDriver, UiNode, _element_to_ui_node
from agallary_e2e.fixtures import validate_raw_magic
from agallary_e2e.image_probe import _load_rgb_array
from agallary_e2e.models import CaseResult, FeatureId, RunContext, Status, Tier

NON_EMPTY_BOUNDS = lambda b: b[2] > b[0] and b[3] > b[1]


class CheckFailed(AssertionError):
    """Raised when an E2E functional check fails (mapped to Status.FAIL, never Status.ERROR)."""


def require_adb(ctx: RunContext) -> AdbDriver:
    if ctx.adb is None:
        raise RuntimeError("Live ADB driver is required when dry_run=False")
    return ctx.adb


def sanitize_stage_means(stage_means: dict[str, Any]) -> dict[str, float]:
    """Mitigate E2E-M1 Caveat #2: ignore INT64_MAX spikes in stage_means_ms."""
    clean: dict[str, float] = {}
    for k, v in (stage_means or {}).items():
        try:
            fv = float(v)
        except (TypeError, ValueError):
            continue
        if 0.0 <= fv < 10_000.0:
            clean[str(k)] = round(fv, 3)
    return clean


def dry_run_check_assets(
    ctx: RunContext,
    case_id: str,
    tier: Tier,
    features: Sequence[FeatureId],
    title: str,
    asset_names: Sequence[str],
    *,
    raw_checks: Sequence[tuple[str, str]] = (),
    allow_zero_byte: Sequence[str] = (),
    extra_details: dict[str, Any] | None = None,
) -> CaseResult:
    t0 = time.monotonic()
    verified: list[str] = []
    errors: list[str] = []
    zero_set = set(allow_zero_byte)
    try:
        ctx.fixtures.ensure_all_fixtures()
    except Exception as exc:
        errors.append(f"Fixture generation failed: {exc}")

    for name in asset_names:
        try:
            p = ctx.fixtures.get_sample_path(name)
            if not p.exists():
                errors.append(f"Missing asset: {name}")
                continue
            sz = p.stat().st_size
            if sz == 0 and name not in zero_set and "0byte" not in name:
                errors.append(f"Unexpected 0-byte asset: {name}")
                continue
            verified.append(name)
        except Exception as exc:
            errors.append(f"{name}: {exc}")

    for raw_name, fmt in raw_checks:
        try:
            p = ctx.fixtures.get_sample_path(raw_name)
            ok, detail = validate_raw_magic(p, fmt)
            if not ok:
                errors.append(f"RAW magic invalid ({raw_name}/{fmt}): {detail}")
        except Exception as exc:
            errors.append(f"RAW check {raw_name}: {exc}")

    status = Status.PASS if not errors else Status.FAIL
    summary = (
        f"dry-run OK: verified {len(verified)} scenario asset(s)"
        if status == Status.PASS
        else f"dry-run FAIL: {'; '.join(errors)}"
    )
    details: dict[str, Any] = {"dry_run": True, "verified_assets": verified, "errors": errors}
    if extra_details:
        details.update(extra_details)
    return CaseResult(
        case_id=case_id,
        tier=tier,
        features=list(features),
        title=title,
        status=status,
        duration_s=time.monotonic() - t0,
        summary=summary,
        details=details,
    )


def find_first_node(
    adb: AdbDriver,
    xml_root: etree._Element,
    *,
    texts: Sequence[str] = (),
    descs: Sequence[str] = (),
    text_regex: str | None = None,
    desc_regex: str | None = None,
) -> UiNode | None:
    for t in texts:
        nodes = adb.find_nodes(xml_root, text=t, bounds_filter=NON_EMPTY_BOUNDS)
        if nodes:
            return nodes[0]
    for d in descs:
        nodes = adb.find_nodes(xml_root, content_desc=d, bounds_filter=NON_EMPTY_BOUNDS)
        if nodes:
            return nodes[0]
    if text_regex:
        nodes = adb.find_nodes(xml_root, text_regex=text_regex, bounds_filter=NON_EMPTY_BOUNDS)
        if nodes:
            return nodes[0]
    if desc_regex:
        nodes = adb.find_nodes(xml_root, desc_regex=desc_regex, bounds_filter=NON_EMPTY_BOUNDS)
        if nodes:
            return nodes[0]
    return None


def dismiss_onboarding_if_present(ctx: RunContext) -> None:
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    for _ in range(3):
        xml = adb.dump_ui_xml()
        if find_first_node(adb, xml, texts=(sel.perm_title,)) is not None:
            btn = find_first_node(adb, xml, texts=sel.perm_buttons)
            if btn is not None:
                adb.tap_node(btn)
                time.sleep(0.5)
                continue
        sys_btn = find_first_node(adb, xml, texts=("允许", "全部允许", "Allow", "Allow all"))
        if sys_btn is not None:
            adb.tap_node(sys_btn)
            time.sleep(0.5)
            continue
        break


def return_to_home(ctx: RunContext, pkg: str | None = None, max_backs: int = 5) -> etree._Element:
    """Unwind Settings/Viewer/dialogs back to Home tabs, falling back to force_stop + launch_app."""
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    target_pkg = pkg or ctx.pkg

    def _on_home(xml_root: etree._Element) -> bool:
        if find_first_node(adb, xml_root, texts=sel.home_tabs) is None:
            return False
        if find_first_node(adb, xml_root, texts=(sel.home_menu_settings,)) is not None:
            return False
        return True

    if adb.is_process_alive(target_pkg):
        for _ in range(max_backs):
            xml = adb.dump_ui_xml()
            if _on_home(xml):
                return xml
            if find_first_node(adb, xml, texts=(sel.perm_title,)) is not None:
                dismiss_onboarding_if_present(ctx)
                xml = adb.dump_ui_xml()
                if _on_home(xml):
                    return xml
            adb.press_back()
            time.sleep(0.35)
        xml = adb.dump_ui_xml()
        if _on_home(xml):
            return xml

    adb.force_stop(target_pkg)
    adb.launch_app(target_pkg, wait=True)
    dismiss_onboarding_if_present(ctx)

    deadline = time.monotonic() + 15.0
    while True:
        xml = adb.dump_ui_xml()
        if _on_home(xml):
            return xml
        dismiss_onboarding_if_present(ctx)
        xml = adb.dump_ui_xml()
        if _on_home(xml):
            return xml
        if time.monotonic() >= deadline:
            raise CheckFailed(f"App {target_pkg} did not return to home tabs within 15s")
        time.sleep(0.4)


def ensure_app_ready(ctx: RunContext, pkg: str | None = None, *, clear_data: bool = False) -> None:
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    target_pkg = pkg or ctx.pkg
    if clear_data:
        adb.force_stop(target_pkg)
        adb.clear_app_data(target_pkg)
        adb.shell("rm", "-rf", ctx.config.remote_media_dir.rstrip("/"), check=False)
        adb.grant_all_permissions(target_pkg)
        adb.launch_app(target_pkg, wait=True)
        deadline = time.monotonic() + 15.0
        while True:
            xml = adb.dump_ui_xml()
            if find_first_node(adb, xml, texts=sel.home_tabs) is not None:
                return
            dismiss_onboarding_if_present(ctx)
            xml = adb.dump_ui_xml()
            if find_first_node(adb, xml, texts=sel.home_tabs) is not None:
                return
            if time.monotonic() >= deadline:
                raise CheckFailed(f"App {target_pkg} did not reach home tabs within 15s")
            time.sleep(0.4)
    else:
        adb.grant_all_permissions(target_pkg)
        return_to_home(ctx, pkg=target_pkg)


def wait_viewer_settled(
    ctx: RunContext,
    timeout_s: float = 12.0,
    *,
    allow_error: bool = False,
) -> tuple[etree._Element, str]:
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    deadline = time.monotonic() + timeout_s
    last_xml: etree._Element | None = None
    while True:
        xml = adb.dump_ui_xml()
        last_xml = xml
        loading = find_first_node(adb, xml, texts=(sel.loading_text,))
        err = find_first_node(adb, xml, texts=(sel.error_title,))
        if err is not None and loading is None:
            return (xml, "error")
        more_btn = find_first_node(adb, xml, descs=(sel.more_btn_desc,))
        info_btn = find_first_node(adb, xml, descs=sel.more_info_descs)
        if loading is None and (more_btn is not None or info_btn is not None):
            return (xml, "decoded")
        if time.monotonic() >= deadline:
            state = "error" if (allow_error and err is not None) else "timeout"
            return (last_xml, state)
        time.sleep(0.4)


def open_dock_metadata_sheet(ctx: RunContext) -> tuple[etree._Element, dict[str, str], list[str]]:
    """Mitigate E2E-M1 Caveat #4: scroll MetadataSheet, merge rows, and keep raw TextView texts."""
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    xml = adb.dump_ui_xml()
    info_btn = find_first_node(adb, xml, descs=sel.more_info_descs)
    if info_btn is None:
        adb.tap_xy(540, 1200)
        time.sleep(0.35)
        xml = adb.dump_ui_xml()
        info_btn = find_first_node(adb, xml, descs=sel.more_info_descs)
    if info_btn is None:
        raise CheckFailed(f"Dock metadata button not found among {sel.more_info_descs}")
    adb.tap_node(info_btn)

    deadline = time.monotonic() + 3.5
    sheet_xml1: etree._Element | None = None
    while True:
        cur = adb.dump_ui_xml()
        if find_first_node(adb, cur, texts=(sel.metadata_title,)) is not None:
            sheet_xml1 = cur
            break
        if time.monotonic() >= deadline:
            raise CheckFailed(f"MetadataSheet '{sel.metadata_title}' did not appear within 3.5s")
        time.sleep(0.25)

    rows = ctx.probe.parse_metadata_sheet_rows(sheet_xml1)
    raw_texts: list[str] = []

    def _collect_raw(root: etree._Element) -> None:
        title_node = find_first_node(adb, root, texts=(sel.metadata_title,))
        y_min = title_node.bounds[3] if title_node is not None else 0
        for el in root.iter("node"):
            if el.attrib.get("class") != "android.widget.TextView":
                continue
            txt = (el.attrib.get("text") or "").strip()
            if not txt:
                continue
            nodes = adb.find_nodes(root, text=txt, bounds_filter=NON_EMPTY_BOUNDS)
            if any(n.bounds[1] >= y_min for n in nodes) and txt not in raw_texts:
                raw_texts.append(txt)

    _collect_raw(sheet_xml1)

    adb.swipe(540, 1950, 540, 1250, duration_ms=300)
    time.sleep(0.3)
    sheet_xml2 = adb.dump_ui_xml()
    rows2 = ctx.probe.parse_metadata_sheet_rows(sheet_xml2)
    for k, v in rows2.items():
        if k not in rows or not rows[k]:
            rows[k] = v
    _collect_raw(sheet_xml2)

    adb.press_back()
    time.sleep(0.3)
    return (sheet_xml1, rows, raw_texts)


def assert_r1_viewer_chrome_and_dock(
    ctx: RunContext,
    viewer_xml: etree._Element,
    sheet_rows: dict[str, str],
    raw_texts: Sequence[str] = (),
    *,
    expect_hdr: bool | None = None,
    allow_motion_badge: bool = False,
    expect_format: str | None = None,
    expect_decode_method_substr: str | None = None,
) -> list[str]:
    sel = ctx.config.selectors
    errs: list[str] = []
    badges = [b["text"] for b in ctx.probe.parse_top_badges(viewer_xml, y_max=sel.top_badge_y_max)]

    for b in badges:
        b_low = b.lower()
        for forb in sel.forbidden_r1_top_badges:
            if forb.lower() in b_low:
                errs.append(f"F1 forbidden top-left badge {b!r}")

    allowed: set[str] = set()
    if allow_motion_badge:
        allowed.add(sel.anim_badge_text)
    if expect_hdr is True or expect_hdr is None:
        allowed.update(sel.hdr_badge_texts)

    if expect_hdr is True and not any(b in sel.hdr_badge_texts for b in badges):
        errs.append(f"F1/F10 expected HDR badge in top-left, got {badges!r}")
    if expect_hdr is False:
        if any(b in sel.hdr_badge_texts for b in badges):
            errs.append(f"F1 unexpected HDR badge for non-HDR media: {badges!r}")
        if not allow_motion_badge and len(badges) != 0:
            errs.append(f"F1 expected 0 top-left badges on non-HDR still media, got {badges!r}")
    unlisted = [b for b in badges if b not in allowed]
    if unlisted:
        errs.append(f"F1 unlisted top-left badge(s) present (allowed={sorted(allowed)}): {unlisted!r}")

    if sel.metadata_decode_method_key not in sheet_rows and sel.metadata_decode_method_key not in raw_texts:
        errs.append(f"F4 MetadataSheet missing {sel.metadata_decode_method_key!r}")

    has_duration = any(k in sheet_rows for k in sel.metadata_duration_keys) or any(
        k in raw_texts for k in sel.metadata_duration_keys
    )
    if not has_duration:
        errs.append(f"F2/F4 MetadataSheet missing duration key ({sel.metadata_duration_keys})")

    fmt_val = sheet_rows.get(sel.metadata_format_key, "").strip()
    if not fmt_val or fmt_val == "未知":
        errs.append(f"F3/F4 MetadataSheet missing/unknown '格式': {fmt_val!r}")
    if expect_format and expect_format.lower() not in fmt_val.lower():
        if not any(expect_format.lower() in t.lower() for t in raw_texts):
            errs.append(f"F3 expected format {expect_format!r}, got {fmt_val!r}")

    if expect_decode_method_substr:
        method_blob = (
            sheet_rows.get(sel.metadata_decode_method_key, "")
            + " "
            + sheet_rows.get(sel.metadata_decode_detail_key, "")
            + " "
            + " ".join(raw_texts)
        )
        if expect_decode_method_substr not in method_blob:
            errs.append(
                f"F4 expected {expect_decode_method_substr!r} in decode method/detail, got {sheet_rows!r}"
            )
    return errs


def open_three_dot_menu_and_check_no_speed(ctx: RunContext) -> tuple[list[dict[str, Any]], list[str]]:
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    xml = adb.dump_ui_xml()
    more_btn = find_first_node(adb, xml, descs=(sel.more_btn_desc,))
    if more_btn is None:
        adb.tap_xy(540, 1200)
        time.sleep(0.35)
        xml = adb.dump_ui_xml()
        more_btn = find_first_node(adb, xml, descs=(sel.more_btn_desc,))
    if more_btn is None:
        return ([], [f"Viewer 3-dot button {sel.more_btn_desc!r} not found"])

    adb.tap_node(more_btn)
    time.sleep(0.4)
    menu_xml = adb.dump_ui_xml()
    items = ctx.probe.parse_menu_items(menu_xml)
    adb.press_back()
    time.sleep(0.3)

    errs: list[str] = []
    texts = [m["text"] for m in items]
    for t in texts:
        if any(t.startswith(pfx) for pfx in sel.speed_menu_prefixes):
            errs.append(f"F2 forbidden speed item in 3-dot menu: {t!r}")
    if sel.redecode_menu_text not in texts:
        errs.append(f"3-dot menu missing {sel.redecode_menu_text!r} (items={texts!r})")
    return (items, errs)


def scroll_settings_find_and_tap(
    ctx: RunContext,
    *,
    text: str | None = None,
    text_regex: str | None = None,
    max_swipes: int = 5,
) -> UiNode | None:
    adb = require_adb(ctx)
    for attempt in range(max_swipes + 1):
        xml = adb.dump_ui_xml()
        node = find_first_node(adb, xml, texts=(text,) if text else (), text_regex=text_regex)
        if node is not None:
            adb.tap_node(node)
            time.sleep(0.4)
            return node
        if attempt < max_swipes:
            adb.swipe(540, 1800, 540, 700, duration_ms=300)
            time.sleep(0.35)
    return None


def navigate_to_settings(ctx: RunContext, pkg: str | None = None) -> etree._Element:
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    ensure_app_ready(ctx, pkg=pkg, clear_data=False)
    xml = adb.dump_ui_xml()
    more = find_first_node(adb, xml, descs=(sel.home_more_desc,))
    if more is None:
        raise CheckFailed(f"Home more button {sel.home_more_desc!r} not found")
    adb.tap_node(more)
    time.sleep(0.4)
    menu_xml = adb.dump_ui_xml()
    settings_item = find_first_node(adb, menu_xml, texts=(sel.home_menu_settings,))
    if settings_item is None:
        raise CheckFailed(f"Home menu item {sel.home_menu_settings!r} not found")
    adb.tap_node(settings_item)
    time.sleep(0.5)
    s_xml = adb.dump_ui_xml()
    if find_first_node(adb, s_xml, texts=(sel.settings_title,)) is None:
        raise CheckFailed("Settings screen title not visible")
    return s_xml


def set_settings_switch(ctx: RunContext, label: str, desired: bool, max_swipes: int = 5) -> bool:
    adb = require_adb(ctx)
    for attempt in range(max_swipes + 1):
        xml = adb.dump_ui_xml()
        lbl = find_first_node(adb, xml, texts=(label,))
        if lbl is not None:
            sw: UiNode | None = None
            if lbl.element is not None:
                cur = lbl.element.getparent()
                for _ in range(3):
                    if cur is None:
                        break
                    for el in cur.iter("node"):
                        cls = el.attrib.get("class", "")
                        chk = el.attrib.get("checkable", "false").lower() == "true"
                        if chk or "Switch" in cls:
                            cand = _element_to_ui_node(el)
                            if NON_EMPTY_BOUNDS(cand.bounds):
                                sw = cand
                                break
                    if sw is not None:
                        break
                    cur = cur.getparent()
            if sw is not None and sw.element is not None:
                cur_state = sw.element.attrib.get("checked", "false").lower() == "true"
                if cur_state != desired:
                    adb.tap_node(sw)
                    time.sleep(0.4)
                return desired
            adb.tap_node(lbl)
            time.sleep(0.4)
            return desired
        if attempt < max_swipes:
            adb.swipe(540, 1800, 540, 700, duration_ms=300)
            time.sleep(0.35)
    raise CheckFailed(f"Settings switch {label!r} not found")


def collect_combined_logs(ctx: RunContext, pkg: str | None = None, *, include_internal: bool = True) -> str:
    """Read logcat; skip run-as internal log cleanly when target pkg == bench_pkg (isDebuggable=false)."""
    adb = require_adb(ctx)
    target_pkg = pkg or ctx.pkg
    parts = [adb.read_logcat("Agallary")]
    if include_internal and target_pkg != ctx.bench_pkg:
        internal = adb.read_internal_log(target_pkg)
        if internal:
            parts.append(internal)
    return "\n".join(p for p in parts if p)


def verify_transition_strict(
    ctx: RunContext,
    frames: Sequence[Path],
    slot_rois: Sequence[tuple[int, int, int, int]],
    before_path: Path,
    after_path: Path,
) -> tuple[bool, list[str], dict[str, Any]]:
    """Run detect_transition_continuity + Caveat #1 post-checks."""
    cont = ctx.probe.detect_transition_continuity(
        frames,
        slot_rois,
        before_img=before_path,
        after_img=after_path,
        min_intermediate_frames=3,
    )
    reasons: list[str] = []
    frame_indices = cont.get("frame_indices", [])
    pv = cont.get("progress_values", [])
    if not cont.get("passed"):
        reasons.append(f"continuity failed: {cont.get('reason')}")
    if not frame_indices or cont.get("intermediate_count", 0) < 3:
        reasons.append(f"insufficient intermediate frames ({cont.get('intermediate_count', 0)})")
    if cont.get("endpoint_diff", 0.0) < 10.0:
        reasons.append(f"endpoint_diff too low ({cont.get('endpoint_diff', 0.0):.2f})")
    if not pv or pv[0] >= 0.50 or pv[-1] <= 0.50:
        reasons.append(f"progress_values do not span midpoint: {pv}")
    elif any((b - a) >= 0.65 for a, b in zip(pv, pv[1:])):
        reasons.append(f"step jump >= 0.65 in progress_values: {pv}")

    selected_slot = cont.get("selected_slot")
    if selected_slot is not None and frames:
        before_arr = _load_rgb_array(before_path, roi_px=selected_slot)
        after_arr = _load_rgb_array(after_path, roi_px=selected_slot)
        crossed = False
        peak = 0.0
        for fpath in frames:
            arr = _load_rgb_array(fpath, roi_px=selected_slot)
            db = float(abs(arr - before_arr).mean())
            da = float(abs(arr - after_arr).mean())
            denom = db + da
            prog = db / denom if denom > 0.0 else 0.0
            if prog >= 0.25:
                crossed = True
            if prog > peak:
                peak = prog
            if crossed and (peak - prog) > 0.25:
                reasons.append(f"oscillation regression after crossing 0.25 (peak={peak:.3f}, drop={prog:.3f})")
                break
    return (len(reasons) == 0, reasons, cont)


def finalize_case_result(
    ctx: RunContext,
    case_id: str,
    features: Sequence[FeatureId],
    title: str,
    t0: float,
    errs: list[str],
    *,
    pkg: str | None = None,
    ok_summary: str,
    details: dict[str, Any] | None = None,
    artifacts: list[str] | None = None,
    logs: str = "",
) -> CaseResult:
    adb = require_adb(ctx)
    target_pkg = pkg or ctx.pkg
    if not adb.is_process_alive(target_pkg):
        errs.append(f"Process {target_pkg} is not alive (crashed)")
    for marker in ("FATAL EXCEPTION", "OutOfMemoryError", "UnsatisfiedLinkError"):
        if marker in logs:
            errs.append(f"Fatal marker {marker!r} in logs")

    status = Status.PASS if not errs else Status.FAIL
    summary = ok_summary if status == Status.PASS else "; ".join(errs)
    merged_details = dict(details or {})
    merged_details["errors"] = errs
    return CaseResult(
        case_id=case_id,
        tier=Tier.TIER4,
        features=list(features),
        title=title,
        status=status,
        duration_s=time.monotonic() - t0,
        summary=summary,
        details=merged_details,
        artifacts=artifacts or [],
    )
