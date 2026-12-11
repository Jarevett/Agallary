"""Shared opaque-box UI/ADB/probe helpers for Tier 3 cases (no @register_case here)."""

from __future__ import annotations

import time
from pathlib import Path
from typing import Any, Callable, Sequence

from lxml import etree
from PIL import Image

from agallary_e2e.adb_driver import AdbDriver, AdbError, UiNode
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


def make_result(
    case_id: str,
    features: Sequence[FeatureId],
    title: str,
    status: Status,
    t0: float,
    summary: str,
    details: dict[str, Any] | None = None,
    artifacts: list[str] | None = None,
) -> CaseResult:
    return CaseResult(
        case_id=case_id,
        tier=Tier.TIER3,
        features=list(features),
        title=title,
        status=status,
        duration_s=time.monotonic() - t0,
        summary=summary,
        details=details or {},
        artifacts=artifacts or [],
    )


def sanitize_stage_means(stage_means: dict[str, Any]) -> dict[str, float]:
    """Mitigate E2E-M1 Caveat #2: clamp/drop INT64_MAX spikes in stage_means_ms."""
    clean: dict[str, float] = {}
    for k, v in (stage_means or {}).items():
        try:
            fv = float(v)
        except (TypeError, ValueError):
            continue
        if 0.0 <= fv < 10_000.0:
            clean[str(k)] = round(fv, 3)
    return clean


def dry_run_verify_assets(
    ctx: RunContext,
    case_id: str,
    tier: Tier,
    features: Sequence[FeatureId],
    title: str,
    sample_names: Sequence[str] = (),
    raw_names: Sequence[tuple[str, str]] = (),
    check_tiling: Sequence[tuple[str, bool]] = (),
    allow_zero_byte: Sequence[str] = (),
    extra_checks: dict[str, Any] | None = None,
) -> CaseResult:
    t0 = time.monotonic()
    verified: list[str] = []
    errors: list[str] = []
    zero_set = set(allow_zero_byte)
    try:
        ctx.fixtures.ensure_all_fixtures()
    except Exception as exc:
        errors.append(f"Fixture generation failed: {exc}")
    tiling_info: dict[str, dict[str, Any]] = {}

    for name in sample_names:
        try:
            p = ctx.fixtures.get_sample_path(name)
            if not p.exists():
                errors.append(f"Missing sample: {name}")
                continue
            sz = p.stat().st_size
            if sz == 0 and name not in zero_set and "0byte" not in name:
                errors.append(f"Unexpected 0-byte sample: {name}")
                continue
            verified.append(name)
        except Exception as exc:
            errors.append(f"{name}: {exc}")

    for raw_name, expected_fmt in raw_names:
        try:
            p = ctx.fixtures.get_sample_path(raw_name)
            ok, detail = validate_raw_magic(p, expected_fmt)
            if not ok:
                errors.append(f"RAW magic failed ({raw_name}/{expected_fmt}): {detail}")
            else:
                verified.append(raw_name)
        except Exception as exc:
            errors.append(f"{raw_name}: {exc}")

    for fname, expect_tiled in check_tiling:
        try:
            p = ctx.fixtures.get_sample_path(fname)
            with Image.open(p) as im:
                w, h = im.size
            is_tiled = (w * h > ctx.config.tile_min_pixels) or (max(w, h) > ctx.config.tile_min_side)
            tiling_info[fname] = {"w": w, "h": h, "pixels": w * h, "expect_tiled": expect_tiled, "actual_tiled": is_tiled}
            if is_tiled != expect_tiled:
                errors.append(
                    f"Tiling mismatch for {fname}: {w}x{h} -> {is_tiled}, expected {expect_tiled}"
                )
        except Exception as exc:
            errors.append(f"Tiling check {fname}: {exc}")

    status = Status.PASS if not errors else Status.FAIL
    summary = (
        f"dry-run OK: verified {len(verified)} asset(s)"
        if status == Status.PASS
        else f"dry-run FAIL: {'; '.join(errors)}"
    )
    details: dict[str, Any] = {
        "dry_run": True,
        "verified_assets": verified,
        "tiling": tiling_info,
        "errors": errors,
    }
    if extra_checks:
        details.update(extra_checks)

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


def prepare_clean_app(
    ctx: RunContext,
    pkg: str | None = None,
    push_files: Sequence[Path] = (),
    remote_subdir: str | None = None,
) -> dict[str, tuple[str, str | None]]:
    adb = require_adb(ctx)
    target_pkg = pkg or ctx.pkg
    adb.force_stop(target_pkg)
    adb.clear_app_data(target_pkg)
    adb.grant_all_permissions(target_pkg)

    base_dir = ctx.config.remote_media_dir.rstrip("/")
    adb.shell("rm", "-rf", base_dir, check=False)
    target_dir = f"{base_dir}/{remote_subdir.strip('/')}" if remote_subdir else base_dir

    pushed: dict[str, tuple[str, str | None]] = {}
    for p in push_files:
        remote_path, content_uri = adb.push_and_scan_media(p, remote_dir=target_dir)
        pushed[p.name] = (remote_path, content_uri)

    adb.clear_logcat()
    return pushed


def dismiss_onboarding_if_present(ctx: RunContext) -> None:
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    for _ in range(3):
        xml = adb.dump_ui_xml()
        perm_nodes = adb.find_nodes(xml, text=sel.perm_title, bounds_filter=NON_EMPTY_BOUNDS)
        if perm_nodes:
            for btn_lbl in sel.perm_buttons:
                btns = adb.find_nodes(xml, text=btn_lbl, bounds_filter=NON_EMPTY_BOUNDS)
                if btns:
                    adb.tap_node(btns[0])
                    time.sleep(0.6)
                    break
            continue
        sys_allow = None
        for txt in ("允许", "全部允许", "Allow", "Allow all"):
            found = adb.find_nodes(xml, text=txt, bounds_filter=NON_EMPTY_BOUNDS)
            if found:
                sys_allow = found[0]
                break
        if sys_allow is not None:
            adb.tap_node(sys_allow)
            time.sleep(0.5)
            continue
        break


def wait_for_node(
    ctx: RunContext,
    *,
    text: str | None = None,
    text_regex: str | None = None,
    content_desc: str | None = None,
    desc_regex: str | None = None,
    timeout_s: float = 8.0,
    poll_s: float = 0.4,
) -> tuple[etree._Element, UiNode]:
    adb = require_adb(ctx)
    deadline = time.monotonic() + timeout_s
    while True:
        xml = adb.dump_ui_xml()
        nodes = adb.find_nodes(
            xml,
            text=text,
            text_regex=text_regex,
            content_desc=content_desc,
            desc_regex=desc_regex,
            bounds_filter=NON_EMPTY_BOUNDS,
        )
        if nodes:
            return (xml, nodes[0])
        if time.monotonic() >= deadline:
            raise CheckFailed(
                f"Timed out after {timeout_s}s waiting for node "
                f"(text={text!r}, text_regex={text_regex!r}, content_desc={content_desc!r}, desc_regex={desc_regex!r})"
            )
        time.sleep(poll_s)


def _find_any_desc(adb: AdbDriver, xml_root: etree._Element, descs: Sequence[str]) -> UiNode | None:
    for d in descs:
        nodes = adb.find_nodes(xml_root, content_desc=d, bounds_filter=NON_EMPTY_BOUNDS)
        if nodes:
            return nodes[0]
    return None


def _find_any_text(adb: AdbDriver, xml_root: etree._Element, texts: Sequence[str]) -> UiNode | None:
    for t in texts:
        nodes = adb.find_nodes(xml_root, text=t, bounds_filter=NON_EMPTY_BOUNDS)
        if nodes:
            return nodes[0]
    return None


def open_image_in_viewer(
    ctx: RunContext,
    uri_or_name: str,
    mime: str = "image/*",
    settle_s: float = 1.5,
    pkg: str | None = None,
    timeout_s: float = 12.0,
) -> tuple[etree._Element, str]:
    """Open image via ACTION_VIEW and settle until viewer chrome or error state appears."""
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    target_pkg = pkg or ctx.pkg
    adb.open_via_action_view(target_pkg, uri_or_name, mime=mime)

    deadline = time.monotonic() + timeout_s
    last_xml: etree._Element | None = None
    state = "timeout"
    while True:
        xml = adb.dump_ui_xml()
        last_xml = xml
        loading = adb.find_nodes(xml, text=sel.loading_text, bounds_filter=NON_EMPTY_BOUNDS)
        err = adb.find_nodes(xml, text=sel.error_title, bounds_filter=NON_EMPTY_BOUNDS)
        if err and not loading:
            state = "error"
            break
        more_btn = adb.find_nodes(xml, content_desc=sel.more_btn_desc, bounds_filter=NON_EMPTY_BOUNDS)
        info_btn = _find_any_desc(adb, xml, sel.more_info_descs)
        if not loading and (more_btn or info_btn):
            state = "decoded"
            break
        if time.monotonic() >= deadline:
            break
        time.sleep(0.4)

    if settle_s > 0:
        time.sleep(settle_s)
        last_xml = adb.dump_ui_xml()
    if last_xml is None:
        raise CheckFailed(f"Failed to capture UI XML while opening {uri_or_name}")
    return (last_xml, state)


def reveal_viewer_chrome_if_hidden(ctx: RunContext, xml_root: etree._Element) -> etree._Element:
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    if adb.find_nodes(xml_root, content_desc=sel.more_btn_desc, bounds_filter=NON_EMPTY_BOUNDS):
        return xml_root
    if _find_any_desc(adb, xml_root, sel.more_info_descs):
        return xml_root
    adb.tap_xy(540, 1200)
    time.sleep(0.4)
    return adb.dump_ui_xml()


def inspect_top_badges_and_menu(ctx: RunContext, xml_root: etree._Element) -> dict[str, Any]:
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    xml_root = reveal_viewer_chrome_if_hidden(ctx, xml_root)
    badges = ctx.probe.parse_top_badges(xml_root, y_max=sel.top_badge_y_max)

    more_nodes = adb.find_nodes(xml_root, content_desc=sel.more_btn_desc, bounds_filter=NON_EMPTY_BOUNDS)
    if not more_nodes:
        raise CheckFailed(f"Viewer 3-dot button {sel.more_btn_desc!r} not found")
    adb.tap_node(more_nodes[0])
    time.sleep(0.4)
    menu_xml = adb.dump_ui_xml()
    menu = ctx.probe.parse_menu_items(menu_xml)
    adb.press_back()
    time.sleep(0.3)

    return {
        "badges": [b["text"] for b in badges],
        "menu_items": [m["text"] for m in menu],
        "menu_raw": menu,
    }


def collect_metadata_rows(ctx: RunContext) -> tuple[dict[str, str], list[str], str]:
    """Mitigate E2E-M1 Caveat #4: scroll MetadataSheet, merge rows, and keep raw TextView texts."""
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    xml = reveal_viewer_chrome_if_hidden(ctx, adb.dump_ui_xml())
    info_node = _find_any_desc(adb, xml, sel.more_info_descs)
    if info_node is None:
        raise CheckFailed(f"Dock info button not found among {sel.more_info_descs}")
    matched_desc = info_node.content_desc
    adb.tap_node(info_node)

    sheet_xml1, _ = wait_for_node(ctx, text=sel.metadata_title, timeout_s=4.0, poll_s=0.3)
    rows = ctx.probe.parse_metadata_sheet_rows(sheet_xml1)
    raw_texts: list[str] = []

    def _collect_raw(root: etree._Element) -> None:
        title_nodes = adb.find_nodes(root, text=sel.metadata_title, bounds_filter=NON_EMPTY_BOUNDS)
        y_min = title_nodes[0].bounds[3] if title_nodes else 0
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
    return (rows, raw_texts, matched_desc)


def check_r1_badges_menu_and_dock(
    ctx: RunContext,
    badges: Sequence[str],
    menu_items: Sequence[str],
    rows: dict[str, str],
    raw_texts: Sequence[str],
    *,
    expect_hdr: bool | None = None,
    allow_motion_badge: bool = False,
    expect_format: str | None = None,
    require_decode_info: bool = True,
) -> list[str]:
    """Validate F1/F2/F3/F4 R1 requirements; return list of failure reasons."""
    sel = ctx.config.selectors
    errs: list[str] = []

    # F1: No forbidden decode/color badges in top-left + strict allow-listing
    for b in badges:
        b_low = b.lower()
        for forb in sel.forbidden_r1_top_badges:
            if forb.lower() in b_low:
                errs.append(f"F1 forbidden top-left badge present: {b!r}")
    allowed: set[str] = set()
    if allow_motion_badge:
        allowed.add(sel.anim_badge_text)
    if expect_hdr is True or expect_hdr is None:
        allowed.update(sel.hdr_badge_texts)
    if expect_hdr is True and not any(b in sel.hdr_badge_texts for b in badges):
        errs.append(f"F1/F10 expected HDR badge in top-left, got {list(badges)!r}")
    if expect_hdr is False:
        if any(b in sel.hdr_badge_texts for b in badges):
            errs.append(f"F1 unexpected HDR badge for non-HDR image: {list(badges)!r}")
        if not allow_motion_badge and len(badges) != 0:
            errs.append(f"F1 expected 0 top-left badges on non-HDR still image, got {list(badges)!r}")
    unlisted = [b for b in badges if b not in allowed]
    if unlisted:
        errs.append(f"F1 unlisted top-left badge(s) present (allowed={sorted(allowed)}): {unlisted!r}")

    # F2: No speed prefix in 3-dot menu
    for item in menu_items:
        if any(item.startswith(pfx) for pfx in sel.speed_menu_prefixes):
            errs.append(f"F2 forbidden speed item in 3-dot menu: {item!r}")

    # F3 / F4: Dock MetadataSheet checks
    fmt_val = rows.get(sel.metadata_format_key, "").strip()
    if require_decode_info:
        if not fmt_val or fmt_val == "未知":
            errs.append(f"F3/F4 MetadataSheet missing/unknown 格式: {fmt_val!r}")
        if expect_format and expect_format.lower() not in fmt_val.lower():
            # Fallback to raw_texts only if row parser missed wrapping
            if not any(expect_format.lower() in t.lower() for t in raw_texts):
                errs.append(f"F3 expected format {expect_format!r}, got {fmt_val!r}")
        if sel.metadata_decode_method_key not in rows and sel.metadata_decode_method_key not in raw_texts:
            errs.append(f"F4 MetadataSheet missing {sel.metadata_decode_method_key!r}")
        has_dur = any(k in rows for k in sel.metadata_duration_keys) or any(
            k in raw_texts for k in sel.metadata_duration_keys
        )
        if not has_dur:
            errs.append(f"F2/F4 MetadataSheet missing duration key ({sel.metadata_duration_keys})")
    return errs


def return_to_home(ctx: RunContext, pkg: str | None = None, max_backs: int = 5) -> etree._Element:
    """Unwind Settings/Viewer/dialogs back to Home tabs, falling back to force_stop + launch_app."""
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    target_pkg = pkg or ctx.pkg

    def _on_home(xml_root: etree._Element) -> bool:
        has_tab = any(
            adb.find_nodes(xml_root, text=t, bounds_filter=NON_EMPTY_BOUNDS)
            for t in sel.home_tabs
        )
        if not has_tab:
            return False
        if adb.find_nodes(xml_root, text=sel.home_menu_settings, bounds_filter=NON_EMPTY_BOUNDS):
            return False
        return True

    if adb.is_process_alive(target_pkg):
        for _ in range(max_backs):
            xml = adb.dump_ui_xml()
            if _on_home(xml):
                return xml
            if adb.find_nodes(xml, text=sel.perm_title, bounds_filter=NON_EMPTY_BOUNDS):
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
            raise CheckFailed(f"App {target_pkg} did not return to Home tabs within 15s")
        time.sleep(0.4)


def navigate_to_settings(ctx: RunContext, pkg: str | None = None) -> etree._Element:
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    target_pkg = pkg or ctx.pkg
    return_to_home(ctx, pkg=target_pkg)

    _, more_node = wait_for_node(ctx, content_desc=sel.home_more_desc, timeout_s=8.0)
    adb.tap_node(more_node)
    time.sleep(0.4)
    _, settings_item = wait_for_node(ctx, text=sel.home_menu_settings, timeout_s=5.0)
    adb.tap_node(settings_item)
    xml, _ = wait_for_node(ctx, text=sel.settings_title, timeout_s=5.0)
    return xml


def _find_switch_near_label(label_node: UiNode, xml_root: etree._Element) -> UiNode | None:
    if label_node.element is None:
        return None
    # Walk up up to 3 ancestors looking for a checkable/Switch sibling or descendant
    cur = label_node.element.getparent()
    for _ in range(3):
        if cur is None:
            break
        for el in cur.iter("node"):
            cls = el.attrib.get("class", "")
            checkable = el.attrib.get("checkable", "false").lower() == "true"
            if checkable or "Switch" in cls:
                from agallary_e2e.adb_driver import _element_to_ui_node

                cand = _element_to_ui_node(el)
                if NON_EMPTY_BOUNDS(cand.bounds):
                    return cand
        cur = cur.getparent()
    return None


def set_settings_switch(ctx: RunContext, label: str, desired: bool, max_swipes: int = 5) -> bool:
    """Scroll Settings LazyColumn to `label` and toggle sibling Switch to `desired`. Returns final state."""
    adb = require_adb(ctx)
    for attempt in range(max_swipes + 1):
        xml = adb.dump_ui_xml()
        nodes = adb.find_nodes(xml, text=label, bounds_filter=NON_EMPTY_BOUNDS)
        if nodes:
            lbl = nodes[0]
            sw = _find_switch_near_label(lbl, xml)
            if sw is not None and sw.element is not None:
                is_checked = sw.element.attrib.get("checked", "false").lower() == "true"
                if is_checked != desired:
                    adb.tap_node(sw)
                    time.sleep(0.4)
                    xml2 = adb.dump_ui_xml()
                    nodes2 = adb.find_nodes(xml2, text=label, bounds_filter=NON_EMPTY_BOUNDS)
                    if nodes2:
                        sw2 = _find_switch_near_label(nodes2[0], xml2)
                        if sw2 is not None and sw2.element is not None:
                            return sw2.element.attrib.get("checked", "false").lower() == "true"
                return desired
            # Fallback: tap label row directly if switch node wasn't checkable
            adb.tap_node(lbl)
            time.sleep(0.4)
            return desired
        if attempt < max_swipes:
            adb.swipe(540, 1800, 540, 750, duration_ms=300)
            time.sleep(0.35)
    raise CheckFailed(f"Settings switch {label!r} not found after {max_swipes} scrolls")


def scroll_and_find_text(ctx: RunContext, text: str, max_swipes: int = 5) -> tuple[etree._Element, UiNode] | None:
    adb = require_adb(ctx)
    for attempt in range(max_swipes + 1):
        xml = adb.dump_ui_xml()
        nodes = adb.find_nodes(xml, text=text, bounds_filter=NON_EMPTY_BOUNDS)
        if nodes:
            return (xml, nodes[0])
        if attempt < max_swipes:
            adb.swipe(540, 1800, 540, 750, duration_ms=300)
            time.sleep(0.35)
    return None


def collect_combined_logs(
    ctx: RunContext,
    tag: str = "Agallary",
    pkg: str | None = None,
    *,
    include_internal: bool = True,
) -> str:
    """Collect logcat plus optional internal file log (skipped cleanly for non-debuggable benchmark pkg)."""
    adb = require_adb(ctx)
    target_pkg = pkg or ctx.pkg
    parts = [adb.read_logcat(tag=tag)]
    if include_internal and target_pkg != ctx.bench_pkg:
        internal = adb.read_internal_log(target_pkg, "files/log/agallary.log")
        if internal:
            parts.append(internal)
    return "\n".join(p for p in parts if p)


def check_no_crash(ctx: RunContext, logs: str, pkg: str | None = None) -> tuple[bool, str]:
    adb = require_adb(ctx)
    target_pkg = pkg or ctx.pkg
    if not adb.is_process_alive(target_pkg):
        return (False, f"Process {target_pkg} is not alive")
    for marker in ("FATAL EXCEPTION", "OutOfMemoryError", "UnsatisfiedLinkError"):
        if marker in logs:
            return (False, f"Fatal error marker {marker!r} found in logs")
    return (True, "ok")


def verify_timeline_delete_transition(
    ctx: RunContext,
    out_subdir: str,
    pkg: str | None = None,
) -> dict[str, Any]:
    """Execute Timeline delete + screenrecord and verify Caveat #1 strict continuity."""
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    target_pkg = pkg or ctx.pkg

    return_to_home(ctx, pkg=target_pkg)

    # Ensure Timeline tab active
    cur_xml = adb.dump_ui_xml()
    tab_nodes = adb.find_nodes(cur_xml, text="时间轴", bounds_filter=NON_EMPTY_BOUNDS)
    if tab_nodes:
        adb.tap_node(tab_nodes[0])
        time.sleep(0.4)

    _, row_node = wait_for_node(
        ctx, desc_regex=r"^" + sel.timeline_row_desc_prefix, timeout_s=10.0, poll_s=0.5
    )
    rx1, ry1, rx2, ry2 = row_node.bounds
    row_w = max(1, rx2 - rx1)
    row_h = max(1, ry2 - ry1)
    cols = 3
    col_w = row_w // cols
    inset_x = max(4, col_w // 12)
    inset_y = max(4, row_h // 12)
    slot_rois = [
        (
            rx1 + i * col_w + inset_x,
            ry1 + inset_y,
            rx1 + (i + 1) * col_w - inset_x,
            ry2 - inset_y,
        )
        for i in range(cols)
    ]

    before_path = ctx.artifact_path(f"{out_subdir}_before.png")
    after_path = ctx.artifact_path(f"{out_subdir}_after.png")
    frames_dir = ctx.artifact_path(f"{out_subdir}_frames")
    adb.capture_screenshot(before_path)

    # Long-press cell 0 -> tap Delete -> confirm Delete -> tap system Trash confirm inside screenrecord
    cx0 = (slot_rois[0][0] + slot_rois[0][2]) // 2
    cy0 = (slot_rois[0][1] + slot_rois[0][3]) // 2
    adb.long_press(cx0, cy0, duration_ms=800)
    time.sleep(0.4)

    _, del_btn = wait_for_node(ctx, text="删除", timeout_s=5.0)
    adb.tap_node(del_btn)
    time.sleep(0.4)

    _, confirm_btn = wait_for_node(ctx, text="删除", timeout_s=5.0)
    adb.tap_node(confirm_btn)
    time.sleep(0.5)

    # System createTrashRequest dialog confirm button
    sys_xml = adb.dump_ui_xml()
    sys_confirm = _find_any_text(adb, sys_xml, sel.system_trash_confirm_texts)
    if sys_confirm is None:
        # Poll briefly in case system dialog animates in
        deadline = time.monotonic() + 4.0
        while time.monotonic() < deadline and sys_confirm is None:
            time.sleep(0.3)
            sys_xml = adb.dump_ui_xml()
            sys_confirm = _find_any_text(adb, sys_xml, sel.system_trash_confirm_texts)

    def _trigger_delete() -> None:
        if sys_confirm is not None:
            adb.tap_node(sys_confirm)

    adb.clear_logcat()
    frames = adb.record_video_frames(
        duration_s=4.0,
        out_dir=frames_dir,
        fps=30,
        trigger_fn=_trigger_delete,
    )
    time.sleep(0.3)
    adb.capture_screenshot(after_path)

    cont = ctx.probe.detect_transition_continuity(
        frames,
        slot_rois,
        before_img=before_path,
        after_img=after_path,
        min_intermediate_frames=3,
    )

    # Caveat #1 post-checks: reject oscillating tails / hard cuts / empty frame_indices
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
        reasons.append(f"jump step >= 0.65 in progress_values: {pv}")

    # Scan ALL frames on selected_slot to reject oscillation after crossing 0.25
    selected_slot = cont.get("selected_slot")
    if selected_slot is not None and frames:
        before_arr = _load_rgb_array(before_path, roi_px=selected_slot)
        after_arr = _load_rgb_array(after_path, roi_px=selected_slot)
        crossed_025 = False
        peak_prog = 0.0
        for fpath in frames:
            arr = _load_rgb_array(fpath, roi_px=selected_slot)
            db = float(abs(arr - before_arr).mean())
            da = float(abs(arr - after_arr).mean())
            denom = db + da
            prog = db / denom if denom > 0.0 else 0.0
            if prog >= 0.25:
                crossed_025 = True
            if prog > peak_prog:
                peak_prog = prog
            if crossed_025 and (peak_prog - prog) > 0.25:
                reasons.append(
                    f"oscillating transition regression detected: peak={peak_prog:.3f}, dropped_to={prog:.3f}"
                )
                break

    return {
        "passed": len(reasons) == 0,
        "reasons": reasons,
        "continuity": cont,
        "frame_count": len(frames),
        "artifacts": [str(before_path), str(after_path)],
    }
