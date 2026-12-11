"""Self-contained opaque-box UI/ADB/probe helpers for Tier 2 cases (NO @register_case here)."""

from __future__ import annotations

import re
import time
import traceback
from pathlib import Path
from typing import Any, Callable, Sequence

from lxml import etree
from PIL import Image

from agallary_e2e.adb_driver import AdbDriver, AdbError, UiNode
from agallary_e2e.fixtures import validate_raw_magic
from agallary_e2e.image_probe import _load_rgb_array
from agallary_e2e.models import CaseResult, FeatureId, RunContext, Status, Tier

NON_EMPTY_BOUNDS = lambda b: b[2] > b[0] and b[3] > b[1]


class CheckFailed(Exception):
    """Raised when a strict post-fix requirement or resilience assertion fails."""


def check_true(cond: bool, msg: str) -> None:
    if not cond:
        raise CheckFailed(msg)


def fail_if(cond: bool, msg: str) -> None:
    if cond:
        raise CheckFailed(msg)


def require_adb(ctx: RunContext) -> AdbDriver:
    if ctx.adb is None:
        raise RuntimeError("Live ADB driver is required when dry_run=False")
    return ctx.adb


def run_guarded(
    ctx: RunContext,
    case_id: str,
    features: Sequence[FeatureId],
    title: str,
    fn: Callable[[list[str]], tuple[str, dict[str, Any]]],
) -> CaseResult:
    """Execute a live test function, mapping CheckFailed->FAIL and unexpected errors->ERROR."""
    t0 = time.monotonic()
    artifacts: list[str] = []
    try:
        summary, details = fn(artifacts)
        return CaseResult(
            case_id=case_id,
            tier=Tier.TIER2,
            features=list(features),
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
            tier=Tier.TIER2,
            features=list(features),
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
            tier=Tier.TIER2,
            features=list(features),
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
            tier=Tier.TIER2,
            features=list(features),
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
    features: Sequence[FeatureId],
    title: str,
    *,
    required_samples: Sequence[str] = (),
    raw_checks: Sequence[tuple[str, str]] = (),
    synthetic_categories: Sequence[str] = (),
    tiling_expectations: Sequence[tuple[str, bool]] = (),
    allow_zero_byte: Sequence[str] = (),
    required_selectors: Sequence[str] = (),
    extra_details: dict[str, Any] | None = None,
) -> CaseResult:
    """Offline dry-run validation of fixture/sample availability and UiSelectors invariants."""
    t0 = time.monotonic()
    errors: list[str] = []
    verified: list[str] = []
    zero_set = set(allow_zero_byte)
    cats: dict[str, list[Path]] = {}
    try:
        cats = ctx.fixtures.ensure_all_fixtures()
    except Exception as exc:
        errors.append(f"ensure_all_fixtures failed: {exc}")

    for name in required_samples:
        try:
            p = ctx.fixtures.get_sample_path(name)
            if not p.exists():
                errors.append(f"Missing sample file: {name}")
                continue
            sz = p.stat().st_size
            if sz == 0 and name not in zero_set and "0byte" not in name:
                errors.append(f"Unexpected empty sample: {name}")
                continue
            verified.append(name)
        except Exception as exc:
            errors.append(f"Sample {name}: {exc}")

    raw_index: dict[str, dict[str, Any]] = {}
    if raw_checks:
        try:
            raw_index = {entry["filename"]: entry for entry in ctx.fixtures.get_raw_samples(include_corrupt=True)}
        except Exception as exc:
            errors.append(f"get_raw_samples failed: {exc}")
    for raw_name, expected_fmt in raw_checks:
        try:
            if raw_name in raw_index:
                p = Path(raw_index[raw_name]["path"])
            else:
                p = ctx.fixtures.get_sample_path(raw_name)
            ok, detail = validate_raw_magic(p, expected_fmt)
            if not ok:
                errors.append(f"RAW magic check failed for {raw_name} ({expected_fmt}): {detail}")
            else:
                verified.append(raw_name)
        except Exception as exc:
            errors.append(f"RAW {raw_name}: {exc}")

    for cat in synthetic_categories:
        items = ctx.fixtures.list_synthetic(cat)
        if not items:
            items = cats.get(cat, [])
        if not items:
            errors.append(f"Empty synthetic fixture category: {cat}")
        else:
            verified.append(f"category:{cat}({len(items)})")

    tiling_info: dict[str, Any] = {}
    for fname, expect_tiled in tiling_expectations:
        try:
            p = ctx.fixtures.get_sample_path(fname)
            with Image.open(p) as im:
                w, h = im.size
            actual_tiled = (w * h > ctx.config.tile_min_pixels) or (max(w, h) > ctx.config.tile_min_side)
            tiling_info[fname] = {"w": w, "h": h, "expect": expect_tiled, "actual": actual_tiled}
            if actual_tiled != expect_tiled:
                errors.append(f"Tiling threshold mismatch for {fname} ({w}x{h}): got {actual_tiled}, want {expect_tiled}")
        except Exception as exc:
            errors.append(f"Tiling inspect {fname}: {exc}")

    sel = ctx.config.selectors
    for attr in required_selectors:
        if not hasattr(sel, attr):
            errors.append(f"Missing UiSelectors attribute: {attr}")
        else:
            val = getattr(sel, attr)
            if val is None or (isinstance(val, (str, tuple, list)) and len(val) == 0):
                errors.append(f"Empty UiSelectors attribute: {attr}")

    status = Status.PASS if not errors else Status.FAIL
    summary = (
        f"dry-run validated {len(verified)} asset(s)"
        if status == Status.PASS
        else f"dry-run failed: {'; '.join(errors)}"
    )
    details: dict[str, Any] = {
        "dry_run": True,
        "verified": verified,
        "tiling": tiling_info,
        "errors": errors,
    }
    if extra_details:
        details.update(extra_details)
    return CaseResult(
        case_id=case_id,
        tier=Tier.TIER2,
        features=list(features),
        title=title,
        status=status,
        duration_s=time.monotonic() - t0,
        summary=summary,
        details=details,
    )


def assert_process_alive(ctx: RunContext, pkg: str | None = None) -> None:
    adb = require_adb(ctx)
    target_pkg = pkg or ctx.pkg
    check_true(adb.is_process_alive(target_pkg), f"Process {target_pkg} crashed or exited unexpectedly")


def check_no_fatal_logs(logs: str) -> None:
    for marker in ("FATAL EXCEPTION", "OutOfMemoryError", "UnsatisfiedLinkError"):
        fail_if(marker in logs, f"Fatal error marker {marker!r} found in logs")


def read_combined_logs(ctx: RunContext, tag: str = "Agallary", pkg: str | None = None) -> str:
    adb = require_adb(ctx)
    target_pkg = pkg or ctx.pkg
    parts = [adb.read_logcat(tag=tag)]
    if target_pkg != ctx.bench_pkg:
        internal = adb.read_internal_log(target_pkg, "files/log/agallary.log", include_rolled=True)
        if internal:
            parts.append(internal)
    return "\n".join(p for p in parts if p)


def find_any_desc(adb: AdbDriver, xml_root: etree._Element, descs: Sequence[str]) -> UiNode | None:
    for d in descs:
        nodes = adb.find_nodes(xml_root, content_desc=d, bounds_filter=NON_EMPTY_BOUNDS)
        if nodes:
            return nodes[0]
    return None


def find_any_text(adb: AdbDriver, xml_root: etree._Element, texts: Sequence[str]) -> UiNode | None:
    for t in texts:
        nodes = adb.find_nodes(xml_root, text=t, bounds_filter=NON_EMPTY_BOUNDS)
        if nodes:
            return nodes[0]
    return None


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


def dismiss_onboarding_if_present(ctx: RunContext) -> None:
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    for _ in range(4):
        xml = adb.dump_ui_xml()
        if adb.find_nodes(xml, text=sel.perm_title, bounds_filter=NON_EMPTY_BOUNDS):
            for btn_lbl in sel.perm_buttons:
                btns = adb.find_nodes(xml, text=btn_lbl, bounds_filter=NON_EMPTY_BOUNDS)
                if btns:
                    adb.tap_node(btns[0])
                    time.sleep(0.6)
                    break
            continue
        sys_allow = find_any_text(adb, xml, ("允许", "全部允许", "Allow", "Allow all", "仅在使用中允许"))
        if sys_allow is not None:
            adb.tap_node(sys_allow)
            time.sleep(0.5)
            continue
        break


def prepare_clean_media(
    ctx: RunContext,
    files: Sequence[Path] = (),
    *,
    pkg: str | None = None,
    remote_subdir: str | None = None,
    clear_data: bool = False,
    grant_perms: bool = True,
) -> dict[str, tuple[str, str | None]]:
    adb = require_adb(ctx)
    target_pkg = pkg or ctx.pkg
    adb.force_stop(target_pkg)
    if clear_data:
        adb.clear_app_data(target_pkg)
    if grant_perms:
        adb.grant_all_permissions(target_pkg)

    base_dir = ctx.config.remote_media_dir.rstrip("/")
    adb.shell("rm", "-rf", base_dir, check=False)
    target_dir = f"{base_dir}/{remote_subdir.strip('/')}" if remote_subdir else base_dir

    pushed: dict[str, tuple[str, str | None]] = {}
    for p in files:
        pushed[p.name] = adb.push_and_scan_media(p, remote_dir=target_dir)

    adb.clear_logcat()
    return pushed


def prepare_and_open_sample(
    ctx: RunContext,
    path_or_name: Path | str,
    *,
    mime: str = "image/*",
    clear_logs: bool = True,
    settle_s: float = 1.2,
    timeout_s: float = 12.0,
    pkg: str | None = None,
    push_first: bool = True,
    remote_subdir: str | None = None,
) -> tuple[etree._Element, str, str]:
    """Push sample if needed, open via ACTION_VIEW, settle, and verify liveness.

    Returns (xml_root, state, target_uri_or_path) where state in {'decoded', 'error', 'timeout'}.
    """
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    target_pkg = pkg or ctx.pkg

    if clear_logs:
        adb.clear_logcat()

    if isinstance(path_or_name, Path) or (
        isinstance(path_or_name, str) and not path_or_name.startswith(("/", "content://", "file://"))
    ):
        local_path = path_or_name if isinstance(path_or_name, Path) else ctx.fixtures.get_sample_path(path_or_name)
        target_dir = (
            f"{ctx.config.remote_media_dir.rstrip('/')}/{remote_subdir.strip('/')}"
            if remote_subdir
            else ctx.config.remote_media_dir.rstrip("/")
        )
        if push_first:
            remote_path, content_uri = adb.push_and_scan_media(local_path, remote_dir=target_dir)
            target_uri = content_uri or f"file://{remote_path}"
        else:
            target_uri = f"file://{target_dir}/{local_path.name}"
    else:
        target_uri = str(path_or_name)

    adb.open_via_action_view(target_pkg, target_uri, mime=mime)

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
        info_btn = find_any_desc(adb, xml, sel.more_info_descs)
        rotate_btn = adb.find_nodes(xml, content_desc=sel.rotate_desc, bounds_filter=NON_EMPTY_BOUNDS)
        if not loading and (more_btn or info_btn or rotate_btn):
            state = "decoded"
            break
        if time.monotonic() >= deadline:
            break
        time.sleep(0.4)

    if settle_s > 0:
        time.sleep(settle_s)
        last_xml = adb.dump_ui_xml()

    assert_process_alive(ctx, target_pkg)
    assert last_xml is not None
    return (last_xml, state, target_uri)


def save_ui_and_shot(
    ctx: RunContext,
    tag: str,
    artifacts: list[str],
    xml_root: etree._Element | None = None,
    *,
    capture_shot: bool = True,
) -> tuple[etree._Element, Path | None]:
    adb = require_adb(ctx)
    xml = xml_root if xml_root is not None else adb.dump_ui_xml()
    xml_path = ctx.artifact_path(f"{tag}.xml")
    xml_path.write_bytes(etree.tostring(xml, encoding="utf-8", pretty_print=True))
    artifacts.append(str(xml_path))
    shot_path: Path | None = None
    if capture_shot:
        shot_path = ctx.artifact_path(f"{tag}.png")
        adb.capture_screenshot(shot_path)
        artifacts.append(str(shot_path))
    return (xml, shot_path)


def reveal_viewer_chrome(ctx: RunContext, xml_root: etree._Element | None = None) -> etree._Element:
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    xml = xml_root if xml_root is not None else adb.dump_ui_xml()
    if adb.find_nodes(xml, content_desc=sel.more_btn_desc, bounds_filter=NON_EMPTY_BOUNDS):
        return xml
    if find_any_desc(adb, xml, sel.more_info_descs):
        return xml
    w, h = ctx.probe._screen_dims(xml)
    adb.tap_xy(w // 2, h // 2)
    time.sleep(0.4)
    return adb.dump_ui_xml()


def open_three_dot_menu(
    ctx: RunContext,
    case_id: str,
    artifacts: list[str],
    *,
    dismiss: bool = True,
) -> tuple[list[dict[str, Any]], etree._Element]:
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    xml = reveal_viewer_chrome(ctx)
    more_nodes = adb.find_nodes(xml, content_desc=sel.more_btn_desc, bounds_filter=NON_EMPTY_BOUNDS)
    check_true(bool(more_nodes), f"Viewer 3-dot button {sel.more_btn_desc!r} not found")
    adb.tap_node(more_nodes[0])
    time.sleep(0.45)
    menu_xml = adb.dump_ui_xml()
    save_ui_and_shot(ctx, f"{case_id}_menu", artifacts, menu_xml, capture_shot=False)
    items = ctx.probe.parse_menu_items(menu_xml)
    if dismiss:
        adb.press_back()
        time.sleep(0.3)
    return (items, menu_xml)


def open_more_info_sheet(
    ctx: RunContext,
    case_id: str,
    artifacts: list[str],
    *,
    dismiss: bool = True,
    scroll_steps: int = 2,
) -> tuple[dict[str, str], list[str], str]:
    """Open MetadataSheet via Dock (or landscape top-right info icon), scroll, and merge rows."""
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    xml = reveal_viewer_chrome(ctx)
    info_node = find_any_desc(adb, xml, sel.more_info_descs)
    check_true(info_node is not None, f"Info button not found among {sel.more_info_descs}")
    assert info_node is not None
    matched_desc = info_node.content_desc
    adb.tap_node(info_node)

    sheet_xml, _ = wait_for_node(ctx, text=sel.metadata_title, timeout_s=4.5, poll_s=0.3)
    save_ui_and_shot(ctx, f"{case_id}_meta_0", artifacts, sheet_xml, capture_shot=False)
    rows: dict[str, str] = ctx.probe.parse_metadata_sheet_rows(sheet_xml)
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

    _collect_raw(sheet_xml)
    w, h = ctx.probe._screen_dims(sheet_xml)
    for step in range(scroll_steps):
        adb.swipe(w // 2, int(h * 0.80), w // 2, int(h * 0.42), duration_ms=300)
        time.sleep(0.35)
        scrolled = adb.dump_ui_xml()
        save_ui_and_shot(ctx, f"{case_id}_meta_{step + 1}", artifacts, scrolled, capture_shot=False)
        for k, v in ctx.probe.parse_metadata_sheet_rows(scrolled).items():
            if k not in rows or not rows[k]:
                rows[k] = v
        _collect_raw(scrolled)

    if dismiss:
        adb.press_back()
        time.sleep(0.3)
    return (rows, raw_texts, matched_desc)


def assert_no_forbidden_r1_badges(
    ctx: RunContext,
    badges: Sequence[str],
    *,
    expect_hdr: bool | None = None,
    allow_motion_badge: bool = False,
) -> None:
    sel = ctx.config.selectors
    for b in badges:
        b_low = b.lower()
        for forb in sel.forbidden_r1_top_badges:
            fail_if(forb.lower() in b_low, f"Forbidden R1 top-left badge present: {b!r}")

    allowed: set[str] = set()
    if allow_motion_badge:
        allowed.add(sel.anim_badge_text)
    if expect_hdr is True or expect_hdr is None:
        allowed.update(sel.hdr_badge_texts)

    if expect_hdr is True:
        check_true(
            any(b in sel.hdr_badge_texts for b in badges),
            f"Expected HDR badge in top-left, got {list(badges)!r}",
        )
    elif expect_hdr is False:
        fail_if(
            any(b in sel.hdr_badge_texts for b in badges),
            f"Unexpected HDR badge for non-HDR image: {list(badges)!r}",
        )
        if not allow_motion_badge:
            check_true(
                len(badges) == 0,
                f"Expected 0 top-left badges on non-HDR still image, got {list(badges)!r}",
            )

    unlisted = [b for b in badges if b not in allowed]
    fail_if(
        bool(unlisted),
        f"Unlisted top-left badge(s) present (allowed={sorted(allowed)}): {unlisted!r}",
    )


def assert_no_menu_speed(ctx: RunContext, menu_items: Sequence[dict[str, Any]], menu_xml: etree._Element | None = None) -> None:
    sel = ctx.config.selectors
    for item in menu_items:
        txt = item["text"]
        for pfx in sel.speed_menu_prefixes:
            fail_if(txt.startswith(pfx), f"Forbidden speed entry in 3-dot menu: {txt!r}")
    if menu_xml is not None:
        adb = require_adb(ctx)
        spd = adb.find_nodes(menu_xml, text_regex=r"^速度[：:]", bounds_filter=NON_EMPTY_BOUNDS)
        fail_if(bool(spd), f"Forbidden speed TextView node found in menu XML: {[n.text for n in spd]!r}")


def extract_duration_value(ctx: RunContext, rows: dict[str, str], raw_texts: Sequence[str]) -> str | None:
    sel = ctx.config.selectors
    for k in sel.metadata_duration_keys:
        if k in rows and rows[k].strip():
            return rows[k].strip()
    for t in raw_texts:
        if re.fullmatch(r"\d+\s*ms", t.strip()):
            return t.strip()
    return None


def navigate_to_settings(ctx: RunContext, pkg: str | None = None) -> etree._Element:
    adb = require_adb(ctx)
    sel = ctx.config.selectors
    target_pkg = pkg or ctx.pkg
    adb.launch_app(target_pkg, wait=True)
    dismiss_onboarding_if_present(ctx)

    _, more_node = wait_for_node(ctx, content_desc=sel.home_more_desc, timeout_s=8.0)
    adb.tap_node(more_node)
    time.sleep(0.4)
    _, settings_item = wait_for_node(ctx, text=sel.home_menu_settings, timeout_s=5.0)
    adb.tap_node(settings_item)
    xml, _ = wait_for_node(ctx, text=sel.settings_title, timeout_s=5.0)
    return xml


def _find_switch_near_label(label_node: UiNode) -> UiNode | None:
    from agallary_e2e.adb_driver import _element_to_ui_node

    if label_node.element is None:
        return None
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


def scroll_and_find_node(
    ctx: RunContext,
    *,
    text: str | None = None,
    text_regex: str | None = None,
    content_desc: str | None = None,
    max_swipes: int = 6,
) -> tuple[etree._Element, UiNode] | None:
    adb = require_adb(ctx)
    for attempt in range(max_swipes + 1):
        xml = adb.dump_ui_xml()
        nodes = adb.find_nodes(
            xml,
            text=text,
            text_regex=text_regex,
            content_desc=content_desc,
            bounds_filter=NON_EMPTY_BOUNDS,
        )
        if nodes:
            return (xml, nodes[0])
        if attempt < max_swipes:
            w, h = ctx.probe._screen_dims(xml)
            adb.swipe(w // 2, int(h * 0.78), w // 2, int(h * 0.30), duration_ms=320)
            time.sleep(0.35)
    return None


def set_settings_switch(ctx: RunContext, label: str, desired: bool, max_swipes: int = 6) -> bool:
    adb = require_adb(ctx)
    found = scroll_and_find_node(ctx, text=label, max_swipes=max_swipes)
    check_true(found is not None, f"Settings switch {label!r} not found")
    assert found is not None
    xml, lbl = found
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
                    return sw2.element.attrib.get("checked", "false").lower() == "true"
        return desired
    adb.tap_node(lbl)
    time.sleep(0.45)
    return desired


def set_settings_choice(ctx: RunContext, label: str, option_text: str, max_swipes: int = 6) -> None:
    """Select an option in a segmented ChoiceRow (e.g. 图片解码 -> 软件)."""
    adb = require_adb(ctx)
    found = scroll_and_find_node(ctx, text=label, max_swipes=max_swipes)
    check_true(found is not None, f"Settings choice row {label!r} not found")
    assert found is not None
    xml, lbl = found
    w, h = ctx.probe._screen_dims(xml)
    ly1 = lbl.bounds[1]
    opts = adb.find_nodes(
        xml,
        text=option_text,
        bounds_filter=lambda b: NON_EMPTY_BOUNDS(b) and b[1] >= ly1 and b[1] <= ly1 + 260,
    )
    if not opts:
        adb.swipe(w // 2, int(h * 0.65), w // 2, int(h * 0.45), duration_ms=250)
        time.sleep(0.3)
        xml = adb.dump_ui_xml()
        lbls = adb.find_nodes(xml, text=label, bounds_filter=NON_EMPTY_BOUNDS)
        check_true(bool(lbls), f"Settings choice row {label!r} lost after scroll")
        ly1 = lbls[0].bounds[1]
        opts = adb.find_nodes(
            xml,
            text=option_text,
            bounds_filter=lambda b: NON_EMPTY_BOUNDS(b) and b[1] >= ly1 and b[1] <= ly1 + 260,
        )
    check_true(bool(opts), f"Option {option_text!r} not found under {label!r}")
    adb.tap_node(opts[0])
    time.sleep(0.4)


def set_grid_columns(ctx: RunContext, target_cols: int) -> int:
    adb = require_adb(ctx)
    found = scroll_and_find_node(ctx, text="每行显示", max_swipes=3)
    check_true(found is not None, "Settings '每行显示' stepper not found")
    for _ in range(12):
        xml = adb.dump_ui_xml()
        lbl_nodes = adb.find_nodes(xml, text="每行显示", bounds_filter=NON_EMPTY_BOUNDS)
        check_true(bool(lbl_nodes), "Settings '每行显示' disappeared")
        ly1, ly2 = lbl_nodes[0].bounds[1], lbl_nodes[0].bounds[3]
        num_nodes = adb.find_nodes(
            xml,
            text_regex=r"^\d{1,2}$",
            bounds_filter=lambda b: NON_EMPTY_BOUNDS(b) and abs(b[1] - ly1) < 120,
        )
        check_true(bool(num_nodes), "Could not read current grid column count")
        cur_cols = int(num_nodes[0].text)
        if cur_cols == target_cols:
            return cur_cols
        desc = "增加一列" if cur_cols < target_cols else "减少一列"
        btns = adb.find_nodes(xml, content_desc=desc, bounds_filter=NON_EMPTY_BOUNDS)
        check_true(bool(btns), f"Stepper button {desc!r} not found")
        adb.tap_node(btns[0])
        time.sleep(0.25)
    raise CheckFailed(f"Failed to reach grid columns={target_cols}")


def set_device_landscape(ctx: RunContext, landscape: bool) -> None:
    adb = require_adb(ctx)
    if landscape:
        adb.shell("settings", "put", "system", "accelerometer_rotation", "0", check=False)
        adb.shell("settings", "put", "system", "user_rotation", "1", check=False)
    else:
        adb.shell("settings", "put", "system", "user_rotation", "0", check=False)
        adb.shell("settings", "put", "system", "accelerometer_rotation", "1", check=False)
    time.sleep(0.8)


def find_node_enabled(node: UiNode) -> bool:
    if not node.enabled:
        return False
    if node.element is not None:
        parent = node.element.getparent()
        if parent is not None and parent.tag == "node":
            if parent.attrib.get("enabled", "true").lower() == "false":
                return False
    return True


def collect_all_settings_texts(ctx: RunContext, max_swipes: int = 7) -> list[str]:
    adb = require_adb(ctx)
    seen: list[str] = []
    for step in range(max_swipes + 1):
        xml = adb.dump_ui_xml()
        for el in xml.iter("node"):
            txt = (el.attrib.get("text") or "").strip()
            if txt and txt not in seen:
                seen.append(txt)
        if step < max_swipes:
            w, h = ctx.probe._screen_dims(xml)
            adb.swipe(w // 2, int(h * 0.78), w // 2, int(h * 0.30), duration_ms=300)
            time.sleep(0.3)
    return seen


def validate_timeline_smooth_transition(
    ctx: RunContext,
    before_path: Path,
    after_path: Path,
    frames: Sequence[Path],
    slot_rois: Sequence[tuple[int, int, int, int]],
) -> dict[str, Any]:
    cont = ctx.probe.detect_transition_continuity(
        frames,
        slot_rois,
        before_img=before_path,
        after_img=after_path,
        min_intermediate_frames=3,
    )
    reasons: list[str] = []
    pv = cont.get("progress_values", [])
    fi = cont.get("frame_indices", [])
    if not cont.get("passed"):
        reasons.append(f"continuity failed: {cont.get('reason')}")
    if not fi or cont.get("intermediate_count", 0) < 3:
        reasons.append(f"intermediate_count={cont.get('intermediate_count', 0)} < 3")
    if cont.get("endpoint_diff", 0.0) < 10.0:
        reasons.append(f"endpoint_diff={cont.get('endpoint_diff', 0.0):.2f} < 10.0")
    if not pv or pv[0] >= 0.50 or pv[-1] <= 0.50:
        reasons.append(f"progress_values do not span midpoint: {pv}")
    elif any((b - a) >= 0.65 for a, b in zip(pv, pv[1:])):
        reasons.append(f"hard-cut jump >= 0.65 in progress_values: {pv}")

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
                reasons.append(f"oscillation detected: peak={peak_prog:.3f}, drop={prog:.3f}")
                break
    return {"passed": len(reasons) == 0, "reasons": reasons, "continuity": cont}
