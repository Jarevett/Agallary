"""Shared opaque-box UI/ADB/probe helpers for Tier 1 cases (NO @register_case here)."""

from __future__ import annotations

import re
import time
import traceback
from pathlib import Path
from typing import Any, Callable, Sequence

from lxml import etree

from agallary_e2e.adb_driver import AdbDriver, AdbError, UiNode
from agallary_e2e.fixtures import validate_raw_magic
from agallary_e2e.models import CaseResult, FeatureId, RunContext, Status, Tier

NON_EMPTY_BOUNDS = lambda b: b[2] > b[0] and b[3] > b[1]
SPEED_MENU_REGEX = r"^速度[：:]"


class CheckFailed(Exception):
    """Raised when an E2E functional requirement assertion fails."""


def check_true(cond: bool, msg: str) -> None:
    if not cond:
        raise CheckFailed(msg)


def fail_if(cond: bool, msg: str) -> None:
    if cond:
        raise CheckFailed(msg)


def require_adb(ctx: RunContext) -> AdbDriver:
    if ctx.adb is None:
        raise RuntimeError("Live AdbDriver is required when ctx.dry_run=False")
    return ctx.adb


def run_guarded(
    ctx: RunContext,
    case_id: str,
    tier: Tier,
    features: Sequence[FeatureId],
    title: str,
    fn: Callable[[list[str]], tuple[str, dict[str, Any]] | CaseResult],
) -> CaseResult:
    """Execute a live case body, mapping CheckFailed -> FAIL and unexpected errors -> ERROR."""
    t0 = time.monotonic()
    artifacts: list[str] = []
    feat_list = list(features)
    try:
        out = fn(artifacts)
        if isinstance(out, CaseResult):
            return out
        summary, details = out
        return CaseResult(
            case_id=case_id,
            tier=tier,
            features=feat_list,
            title=title,
            status=Status.PASS,
            duration_s=time.monotonic() - t0,
            summary=summary,
            details=details,
            artifacts=artifacts,
        )
    except CheckFailed as exc:
        return CaseResult(
            case_id=case_id,
            tier=tier,
            features=feat_list,
            title=title,
            status=Status.FAIL,
            duration_s=time.monotonic() - t0,
            summary=f"FAIL: {exc}",
            details={"failure": str(exc)},
            artifacts=artifacts,
        )
    except AdbError as exc:
        return CaseResult(
            case_id=case_id,
            tier=tier,
            features=feat_list,
            title=title,
            status=Status.ERROR,
            duration_s=time.monotonic() - t0,
            summary=f"ADB error: {exc}",
            details={"error": str(exc), "traceback": traceback.format_exc()},
            artifacts=artifacts,
        )
    except Exception as exc:
        return CaseResult(
            case_id=case_id,
            tier=tier,
            features=feat_list,
            title=title,
            status=Status.ERROR,
            duration_s=time.monotonic() - t0,
            summary=f"Unexpected error: {exc}",
            details={"error": str(exc), "traceback": traceback.format_exc()},
            artifacts=artifacts,
        )


def dry_run_check(
    ctx: RunContext,
    case_id: str,
    tier: Tier,
    features: Sequence[FeatureId],
    title: str,
    *,
    required_samples: Sequence[str] = (),
    raw_formats: Sequence[str] = (),
    synthetic_categories: Sequence[str] = (),
    check_low_end: bool = False,
) -> CaseResult:
    """Validate sample/RAW/synthetic asset availability and UiSelectors invariants offline."""
    t0 = time.monotonic()
    sel = ctx.config.selectors
    errors: list[str] = []
    verified_assets: list[str] = []
    try:
        ctx.fixtures.ensure_all_fixtures()
    except Exception as exc:
        errors.append(f"ensure_all_fixtures failed: {exc}")

    # 1. Verify UiSelectors core invariants
    if not sel.more_info_descs or "更多信息" not in sel.more_info_descs:
        errors.append("UiSelectors.more_info_descs missing '更多信息'")
    if not sel.hdr_badge_texts or "HDR" not in sel.hdr_badge_texts:
        errors.append("UiSelectors.hdr_badge_texts missing 'HDR'")
    if not sel.forbidden_r1_top_badges or "硬件解码" not in sel.forbidden_r1_top_badges:
        errors.append("UiSelectors.forbidden_r1_top_badges incomplete")
    if not sel.speed_menu_prefixes:
        errors.append("UiSelectors.speed_menu_prefixes empty")
    if not sel.settings_rescan or not sel.settings_scan_extras:
        errors.append("UiSelectors settings scan labels missing")
    if not sel.settings_log_switch or not sel.settings_log_export:
        errors.append("UiSelectors settings log labels missing")

    # 2. Verify named sample / fixture paths
    for name in required_samples:
        try:
            p = ctx.fixtures.get_sample_path(name)
            if not p.exists() or not p.is_file():
                errors.append(f"Missing sample file: {name}")
                continue
            if p.stat().st_size == 0 and "0byte" not in name:
                errors.append(f"Unexpected 0-byte sample: {name}")
                continue
            verified_assets.append(name)
        except Exception as exc:
            errors.append(f"Sample lookup failed for {name!r}: {exc}")

    # 3. Verify RAW formats from manifest
    if raw_formats:
        try:
            raw_entries: list[dict[str, Any]] | None = ctx.fixtures.get_raw_samples(include_corrupt=True)
        except Exception as exc:
            errors.append(f"get_raw_samples failed: {exc}")
            raw_entries = None
        if raw_entries is not None:
            for fmt in raw_formats:
                fmt_upper = fmt.strip().upper()
                matches = [e for e in raw_entries if e.get("format", "").upper() == fmt_upper]
                if not matches:
                    errors.append(f"No RAW sample found in manifest for format {fmt_upper}")
                    continue
                valid_matches = [e for e in matches if not e.get("is_corrupt", False)]
                target_list = valid_matches or matches
                for entry in target_list:
                    rpath = Path(entry["path"])
                    if not rpath.exists():
                        errors.append(f"Missing RAW file on disk: {rpath}")
                        continue
                    ok, detail = validate_raw_magic(rpath, fmt_upper)
                    if not ok:
                        errors.append(f"RAW magic invalid for {rpath.name}: {detail}")
                    else:
                        verified_assets.append(rpath.name)

    # 4. Verify synthetic fixture categories
    for cat in synthetic_categories:
        files = ctx.fixtures.list_synthetic(cat)
        if not files:
            errors.append(f"No synthetic fixtures found for category {cat!r}")
        else:
            verified_assets.extend(f.name for f in files)

    # 5. Low-end AVD profile sanity check
    if check_low_end:
        if ctx.config.avd_low_end.memory_mb > 2048 or ctx.config.avd_low_end.cores > 2:
            errors.append(
                f"Low-end AVD profile invalid: cores={ctx.config.avd_low_end.cores}, "
                f"mem={ctx.config.avd_low_end.memory_mb}"
            )
        if not ctx.bench_pkg:
            errors.append("Benchmark package name is empty")

    status = Status.PASS if not errors else Status.FAIL
    summary = (
        f"dry-run validated {len(verified_assets)} asset(s)"
        if status == Status.PASS
        else f"dry-run FAIL: {'; '.join(errors)}"
    )
    return CaseResult(
        case_id=case_id,
        tier=tier,
        features=list(features),
        title=title,
        status=status,
        duration_s=time.monotonic() - t0,
        summary=summary,
        details={
            "dry_run": True,
            "assets": verified_assets,
            "raw_formats": list(raw_formats),
            "synthetic_categories": list(synthetic_categories),
            "check_low_end": check_low_end,
            "errors": errors,
        },
    )


def save_xml_artifact(ctx: RunContext, name: str, xml_root: etree._Element, artifacts: list[str]) -> Path:
    path = ctx.artifact_path(name)
    path.write_bytes(etree.tostring(xml_root, encoding="utf-8", pretty_print=True))
    artifacts.append(str(path))
    return path


def save_screenshot_artifact(ctx: RunContext, name: str, artifacts: list[str]) -> Path:
    adb = require_adb(ctx)
    path = ctx.artifact_path(name)
    adb.capture_screenshot(path)
    artifacts.append(str(path))
    return path


def find_first_desc(adb: AdbDriver, xml_root: etree._Element, descs: Sequence[str]) -> UiNode | None:
    for d in descs:
        nodes = adb.find_nodes(xml_root, content_desc=d, bounds_filter=NON_EMPTY_BOUNDS)
        if nodes:
            return nodes[0]
    return None


def find_first_text(adb: AdbDriver, xml_root: etree._Element, texts: Sequence[str]) -> UiNode | None:
    for t in texts:
        nodes = adb.find_nodes(xml_root, text=t, bounds_filter=NON_EMPTY_BOUNDS)
        if nodes:
            return nodes[0]
    return None


def find_node_enabled(node: UiNode) -> bool:
    if not node.enabled:
        return False
    if node.element is not None:
        parent = node.element.getparent()
        if parent is not None and parent.tag == "node":
            if parent.attrib.get("enabled", "true").lower() == "false":
                return False
    return True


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
                f"Timed out after {timeout_s}s waiting for UI node "
                f"(text={text!r}, text_regex={text_regex!r}, content_desc={content_desc!r}, desc_regex={desc_regex!r})"
            )
        time.sleep(poll_s)


def dismiss_permission_if_present(ctx: RunContext) -> None:
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    for _ in range(3):
        xml = adb.dump_ui_xml()
        if adb.find_nodes(xml, text=sel.perm_title, bounds_filter=NON_EMPTY_BOUNDS):
            btn = find_first_text(adb, xml, sel.perm_buttons)
            if btn is not None:
                adb.tap_node(btn)
                time.sleep(0.5)
                continue
        sys_btn = find_first_text(adb, xml, ("允许", "全部允许", "Allow", "Allow all"))
        if sys_btn is not None:
            adb.tap_node(sys_btn)
            time.sleep(0.5)
            continue
        break


def reveal_viewer_chrome(ctx: RunContext, xml_root: etree._Element | None = None) -> etree._Element:
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    cur = xml_root if xml_root is not None else adb.dump_ui_xml()
    if adb.find_nodes(cur, content_desc=sel.more_btn_desc, bounds_filter=NON_EMPTY_BOUNDS):
        return cur
    if find_first_desc(adb, cur, sel.more_info_descs) is not None:
        return cur
    adb.tap_xy(540, 1200)
    time.sleep(0.35)
    return adb.dump_ui_xml()


def prepare_and_open_sample(
    ctx: RunContext,
    sample_path_or_name: Path | str,
    *,
    clear_logs: bool = True,
    wait_s: float = 8.0,
    settle_s: float = 0.8,
    mime: str = "image/*",
    pkg: str | None = None,
    artifacts: list[str] | None = None,
    artifact_prefix: str | None = None,
    allow_error: bool = False,
) -> tuple[etree._Element, str, str]:
    """Push sample, scan MediaStore, open via ACTION_VIEW, wait until loading clears, verify process alive."""
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    target_pkg = pkg or ctx.pkg

    if isinstance(sample_path_or_name, Path):
        local_path = sample_path_or_name
    else:
        cand = Path(sample_path_or_name)
        local_path = cand if cand.exists() else ctx.fixtures.get_sample_path(sample_path_or_name)

    if clear_logs:
        adb.clear_logcat()

    remote_path, content_uri = adb.push_and_scan_media(local_path)
    target_uri = content_uri or remote_path
    adb.open_via_action_view(target_pkg, target_uri, mime=mime)

    deadline = time.monotonic() + wait_s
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
        info_btn = find_first_desc(adb, xml, sel.more_info_descs)
        if not loading and (more_btn or info_btn):
            state = "decoded"
            break
        if time.monotonic() >= deadline:
            break
        time.sleep(0.4)

    if settle_s > 0:
        time.sleep(settle_s)
        last_xml = adb.dump_ui_xml()

    assert last_xml is not None
    check_true(adb.is_process_alive(target_pkg), f"Process {target_pkg} died while opening {local_path.name}")

    if artifacts is not None and artifact_prefix:
        save_xml_artifact(ctx, f"{artifact_prefix}_viewer.xml", last_xml, artifacts)
        save_screenshot_artifact(ctx, f"{artifact_prefix}_viewer.png", artifacts)

    if not allow_error:
        fail_if(
            state == "error",
            f"Viewer displayed error card ({sel.error_title!r}) for {local_path.name}",
        )
        check_true(
            state == "decoded",
            f"Viewer did not finish decoding {local_path.name} within {wait_s}s (state={state})",
        )

    return (last_xml, state, remote_path)


def _collect_sheet_texts(adb: AdbDriver, xml_root: etree._Element, title: str, out: list[str]) -> None:
    title_nodes = adb.find_nodes(xml_root, text=title, bounds_filter=NON_EMPTY_BOUNDS)
    y_min = title_nodes[0].bounds[3] if title_nodes else 0
    for el in xml_root.iter("node"):
        if el.attrib.get("class") != "android.widget.TextView":
            continue
        txt = (el.attrib.get("text") or "").strip()
        if not txt or txt in out:
            continue
        bounds_str = el.attrib.get("bounds", "")
        if bounds_str:
            nodes = adb.find_nodes(xml_root, text=txt, bounds_filter=NON_EMPTY_BOUNDS)
            if any(n.bounds[1] >= y_min for n in nodes):
                out.append(txt)


def open_more_info_sheet(
    ctx: RunContext,
    case_id: str,
    artifacts: list[str],
    *,
    scroll_passes: int = 2,
    dismiss: bool = True,
) -> tuple[dict[str, str], list[str], str]:
    """Tap Dock '更多信息'/'详细信息' (or landscape top-right info icon), scroll MetadataSheet, and merge rows."""
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    xml = reveal_viewer_chrome(ctx)

    info_btn = find_first_desc(adb, xml, sel.more_info_descs)
    check_true(
        info_btn is not None,
        f"Metadata info button not found among {sel.more_info_descs} (portrait Dock or landscape top-right)",
    )
    matched_desc = info_btn.content_desc
    adb.tap_node(info_btn)

    sheet_xml, _ = wait_for_node(ctx, text=sel.metadata_title, timeout_s=5.0, poll_s=0.3)
    save_xml_artifact(ctx, f"{case_id}_meta_0.xml", sheet_xml, artifacts)
    save_screenshot_artifact(ctx, f"{case_id}_meta_0.png", artifacts)

    merged_rows: dict[str, str] = dict(ctx.probe.parse_metadata_sheet_rows(sheet_xml))
    raw_texts: list[str] = []
    _collect_sheet_texts(adb, sheet_xml, sel.metadata_title, raw_texts)

    for idx in range(scroll_passes):
        adb.swipe(540, 1850, 540, 950, duration_ms=300)
        time.sleep(0.35)
        next_xml = adb.dump_ui_xml()
        save_xml_artifact(ctx, f"{case_id}_meta_{idx + 1}.xml", next_xml, artifacts)
        rows_next = ctx.probe.parse_metadata_sheet_rows(next_xml)
        for k, v in rows_next.items():
            if k not in merged_rows or not merged_rows[k]:
                merged_rows[k] = v
        _collect_sheet_texts(adb, next_xml, sel.metadata_title, raw_texts)

    if dismiss:
        adb.press_back()
        time.sleep(0.3)

    return (merged_rows, raw_texts, matched_desc)


def open_three_dot_menu(
    ctx: RunContext,
    case_id: str,
    artifacts: list[str],
    *,
    dismiss: bool = True,
) -> tuple[list[dict[str, Any]], list[str], etree._Element]:
    """Tap viewer 3-dot menu, parse menu items, and check regex ^速度[：:] across XML."""
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    xml = reveal_viewer_chrome(ctx)

    more_nodes = adb.find_nodes(xml, content_desc=sel.more_btn_desc, bounds_filter=NON_EMPTY_BOUNDS)
    check_true(bool(more_nodes), f"3-dot button {sel.more_btn_desc!r} not found")
    adb.tap_node(more_nodes[0])
    time.sleep(0.4)

    menu_xml = adb.dump_ui_xml()
    save_xml_artifact(ctx, f"{case_id}_menu.xml", menu_xml, artifacts)
    save_screenshot_artifact(ctx, f"{case_id}_menu.png", artifacts)

    menu_items = ctx.probe.parse_menu_items(menu_xml)
    speed_nodes = adb.find_nodes(menu_xml, text_regex=SPEED_MENU_REGEX, bounds_filter=NON_EMPTY_BOUNDS)
    speed_texts = [n.text for n in speed_nodes]
    for item in menu_items:
        txt = item["text"]
        if re.search(SPEED_MENU_REGEX, txt) and txt not in speed_texts:
            speed_texts.append(txt)

    if dismiss:
        adb.press_back()
        time.sleep(0.3)

    return (menu_items, speed_texts, menu_xml)


def open_settings_screen(
    ctx: RunContext,
    case_id: str,
    artifacts: list[str],
    *,
    pkg: str | None = None,
    scroll_to_text: str | None = None,
    max_swipes: int = 6,
) -> etree._Element:
    """Launch app, navigate Home '更多' -> '设置', and optionally scroll vertically to target text."""
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    target_pkg = pkg or ctx.pkg

    adb.launch_app(target_pkg, wait=True)
    dismiss_permission_if_present(ctx)

    _, more_node = wait_for_node(ctx, content_desc=sel.home_more_desc, timeout_s=8.0)
    adb.tap_node(more_node)
    time.sleep(0.4)
    _, settings_node = wait_for_node(ctx, text=sel.home_menu_settings, timeout_s=5.0)
    adb.tap_node(settings_node)
    xml, _ = wait_for_node(ctx, text=sel.settings_title, timeout_s=5.0)

    if scroll_to_text:
        found = False
        for attempt in range(max_swipes + 1):
            xml = adb.dump_ui_xml()
            if adb.find_nodes(xml, text=scroll_to_text, bounds_filter=NON_EMPTY_BOUNDS):
                found = True
                break
            if attempt < max_swipes:
                adb.swipe(540, 1800, 540, 750, duration_ms=300)
                time.sleep(0.35)
        check_true(found, f"Settings entry {scroll_to_text!r} not found after scrolling")

    save_xml_artifact(ctx, f"{case_id}_settings.xml", xml, artifacts)
    save_screenshot_artifact(ctx, f"{case_id}_settings.png", artifacts)
    return xml


def _find_switch_near_label(label_node: UiNode) -> UiNode | None:
    if label_node.element is None:
        return None
    from agallary_e2e.adb_driver import _element_to_ui_node

    cur = label_node.element.getparent()
    for _ in range(3):
        if cur is None:
            break
        for el in cur.iter("node"):
            cls = el.attrib.get("class", "")
            checkable = el.attrib.get("checkable", "false").lower() == "true"
            if checkable or "Switch" in cls:
                cand = _element_to_ui_node(el)
                if NON_EMPTY_BOUNDS(cand.bounds):
                    return cand
        cur = cur.getparent()
    return None


def set_settings_switch(
    ctx: RunContext,
    case_id: str,
    artifacts: list[str],
    label: str,
    desired: bool,
    *,
    pkg: str | None = None,
    max_swipes: int = 6,
) -> bool:
    """Open Settings, scroll to `label`, toggle Switch to `desired`, and return resulting checked state."""
    adb = require_adb(ctx)
    xml = open_settings_screen(ctx, case_id, artifacts, pkg=pkg, scroll_to_text=label, max_swipes=max_swipes)
    nodes = adb.find_nodes(xml, text=label, bounds_filter=NON_EMPTY_BOUNDS)
    check_true(bool(nodes), f"Switch label {label!r} not found in Settings")
    lbl = nodes[0]
    sw = _find_switch_near_label(lbl)
    if sw is not None and sw.element is not None:
        is_checked = sw.element.attrib.get("checked", "false").lower() == "true"
        if is_checked != desired:
            adb.tap_node(sw)
            time.sleep(0.45)
            xml2 = adb.dump_ui_xml()
            nodes2 = adb.find_nodes(xml2, text=label, bounds_filter=NON_EMPTY_BOUNDS)
            if nodes2:
                sw2 = _find_switch_near_label(nodes2[0])
                if sw2 is not None and sw2.element is not None:
                    final_checked = sw2.element.attrib.get("checked", "false").lower() == "true"
                    check_true(final_checked == desired, f"Failed to toggle {label!r} to {desired}")
                    return final_checked
        return desired
    # Fallback: tap label row directly
    adb.tap_node(lbl)
    time.sleep(0.45)
    return desired


def select_settings_choice(
    ctx: RunContext,
    case_id: str,
    artifacts: list[str],
    row_label: str,
    option_text: str,
    *,
    pkg: str | None = None,
) -> None:
    """Open Settings, scroll to `row_label`, and tap segmented option `option_text` nearest that row."""
    adb = require_adb(ctx)
    xml = open_settings_screen(ctx, case_id, artifacts, pkg=pkg, scroll_to_text=row_label)
    row_nodes = adb.find_nodes(xml, text=row_label, bounds_filter=NON_EMPTY_BOUNDS)
    check_true(bool(row_nodes), f"Choice row {row_label!r} not found")
    row_y = row_nodes[0].bounds[1]
    opt_nodes = adb.find_nodes(xml, text=option_text, bounds_filter=NON_EMPTY_BOUNDS)
    nearby = [n for n in opt_nodes if abs(n.bounds[1] - row_y) <= 220]
    target = nearby[0] if nearby else (opt_nodes[0] if opt_nodes else None)
    check_true(target is not None, f"Option {option_text!r} near {row_label!r} not found")
    adb.tap_node(target)
    time.sleep(0.4)


def read_combined_logs(ctx: RunContext, *, tag: str = "Agallary", pkg: str | None = None) -> str:
    """Concatenate adb logcat + internal files/log/agallary.log."""
    adb = require_adb(ctx)
    target_pkg = pkg or ctx.pkg
    parts: list[str] = []
    lc = adb.read_logcat(tag=tag)
    if lc:
        parts.append(lc)
    if target_pkg != ctx.bench_pkg:
        internal = adb.read_internal_log(target_pkg, "files/log/agallary.log")
        if internal:
            parts.append(internal)
    return "\n".join(parts)


def assert_process_alive_and_clean(ctx: RunContext, logs: str = "", pkg: str | None = None) -> None:
    adb = require_adb(ctx)
    target_pkg = pkg or ctx.pkg
    check_true(adb.is_process_alive(target_pkg), f"Process {target_pkg} is not alive")
    for marker in ("FATAL EXCEPTION", "OutOfMemoryError", "UnsatisfiedLinkError"):
        fail_if(marker in logs, f"Fatal marker {marker!r} found in logs")


def get_duration_row(rows: dict[str, str], raw_texts: Sequence[str], keys: Sequence[str]) -> str:
    for k in keys:
        if k in rows and rows[k].strip():
            return rows[k].strip()
    for i, txt in enumerate(raw_texts):
        if txt in keys and i + 1 < len(raw_texts):
            return raw_texts[i + 1].strip()
    return ""


def assert_no_forbidden_top_badges(
    ctx: RunContext,
    xml_root: etree._Element,
    *,
    expect_hdr: bool | None = None,
    allow_motion_badge: bool = False,
) -> list[str]:
    sel = ctx.config.selectors
    badges = ctx.probe.parse_top_badges(xml_root, y_max=sel.top_badge_y_max)
    texts = [b["text"] for b in badges]
    for b_txt in texts:
        b_low = b_txt.lower()
        for forb in sel.forbidden_r1_top_badges:
            fail_if(forb.lower() in b_low, f"Forbidden R1 top-left badge still present: {b_txt!r}")

    allowed: set[str] = set()
    if allow_motion_badge:
        allowed.add(sel.anim_badge_text)
    if expect_hdr is True or expect_hdr is None:
        allowed.update(sel.hdr_badge_texts)

    if expect_hdr is True:
        check_true(
            any(t in sel.hdr_badge_texts for t in texts),
            f"Expected HDR badge in top-left, got {texts!r}",
        )
    elif expect_hdr is False:
        fail_if(
            any(t in sel.hdr_badge_texts for t in texts),
            f"Unexpected HDR badge for non-HDR image: {texts!r}",
        )
        if not allow_motion_badge:
            check_true(
                len(texts) == 0,
                f"Expected 0 top-left badges on non-HDR still image, got {texts!r}",
            )

    unlisted = [t for t in texts if t not in allowed]
    fail_if(
        bool(unlisted),
        f"Unlisted top-left badge(s) present (allowed={sorted(allowed)}): {unlisted!r}",
    )
    return texts
