"""Unit, coverage-gate, dry-run, and mocked-ADB tests for Tier 1 and Tier 2 E2E suites (F1-F15)."""

from __future__ import annotations

import ast
import dataclasses
import json
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
from collections import Counter
from pathlib import Path
from typing import Any
from unittest import mock

from lxml import etree
from PIL import Image, ImageDraw

_E2E_ROOT = Path(__file__).resolve().parents[1]
if str(_E2E_ROOT) not in sys.path:
    sys.path.insert(0, str(_E2E_ROOT))

from agallary_e2e.adb_driver import AdbDriver
from agallary_e2e.config import E2EConfig
from agallary_e2e.fixtures import FixtureManager
from agallary_e2e.image_probe import ImageProbe
from agallary_e2e.models import FeatureId, RunContext, Status, TestCase, Tier
from agallary_e2e.registry import discover_cases, filter_cases


# ---------------------------------------------------------------------------
# Synthetic UI XML, PIL image, and Mocked AdbDriver harness
# ---------------------------------------------------------------------------


def _make_xml(nodes_xml: str, w: int = 1080, h: int = 2400) -> etree._Element:
    raw = (
        f'<hierarchy rotation="0">'
        f'<node bounds="[0,0][{w},{h}]" class="android.widget.FrameLayout" enabled="true">'
        f"{nodes_xml}"
        f"</node>"
        f"</hierarchy>"
    )
    return etree.fromstring(raw.encode("utf-8"))


def _viewer_xml(
    *,
    badges: tuple[str, ...] = (),
    dock_extra_descs: tuple[str, ...] = (),
    error_card: bool = False,
    filename: str = "sample.jpg",
) -> etree._Element:
    parts: list[str] = [
        '<node class="android.view.View" clickable="true" enabled="true" bounds="[16,70][112,166]">'
        '<node class="android.view.View" content-desc="返回" bounds="[16,70][112,166]" enabled="true" />'
        '</node>',
        f'<node class="android.widget.TextView" text="{filename}" bounds="[120,90][760,150]" enabled="true" />',
        '<node class="android.view.View" content-desc="旋转 90°" clickable="true" enabled="true" bounds="[760,70][856,166]" />',
        '<node class="android.view.View" content-desc="删除" clickable="true" enabled="true" bounds="[860,70][956,166]" />',
        '<node class="android.view.View" content-desc="更多" clickable="true" enabled="true" bounds="[960,70][1056,166]" />',
    ]
    bx = 32
    for idx, b in enumerate(badges):
        x2 = bx + max(90, len(b) * 28)
        parts.append(
            f'<node class="android.widget.TextView" text="{b}" '
            f'bounds="[{bx},{190 + (idx // 3) * 60}][{x2},{242 + (idx // 3) * 60}]" enabled="true" />'
        )
        bx = x2 + 16

    if error_card:
        parts.extend(
            [
                '<node class="android.widget.TextView" text="这张图解码失败了" bounds="[200,1100][880,1160]" enabled="true" />',
                '<node class="android.view.View" text="重试" clickable="true" enabled="true" bounds="[420,1200][660,1290]" />',
            ]
        )
    else:
        parts.extend(
            [
                '<node class="android.view.View" content-desc="分享" clickable="true" enabled="true" bounds="[120,2140][240,2260]" />',
                '<node class="android.view.View" content-desc="添加书签" clickable="true" enabled="true" bounds="[300,2140][420,2260]" />',
                '<node class="android.view.View" content-desc="更多信息" clickable="true" enabled="true" bounds="[540,2140][660,2260]" />',
            ]
        )
        dx = 720
        for desc in dock_extra_descs:
            parts.append(
                f'<node class="android.view.View" content-desc="{desc}" clickable="true" enabled="true" '
                f'bounds="[{dx},2140][{dx + 120},2260]" />'
            )
            dx += 130
    return _make_xml("".join(parts))


def _menu_xml(items: tuple[str, ...]) -> etree._Element:
    rows: list[str] = []
    y = 370
    for txt in items:
        rows.append(
            f'<node class="android.view.View" clickable="true" enabled="true" bounds="[600,{y}][1050,{y + 90}]">'
            f'<node class="android.widget.TextView" text="{txt}" enabled="true" bounds="[630,{y + 20}][960,{y + 70}]" />'
            f"</node>"
        )
        y += 100
    return _make_xml(
        f'<node bounds="[600,360][1050,{y + 20}]" class="android.widget.PopupWindow" enabled="true">{"".join(rows)}</node>'
    )


def _metadata_sheet_xml(rows: dict[str, str], extra_texts: tuple[str, ...] = ()) -> etree._Element:
    parts = [
        '<node class="android.widget.TextView" text="图片元数据" bounds="[48,1120][400,1180]" enabled="true" />',
    ]
    y = 1200
    for txt in extra_texts:
        parts.append(
            f'<node class="android.widget.TextView" text="{txt}" bounds="[48,{y}][500,{y + 44}]" enabled="true" />'
        )
        y += 52
    for k, v in rows.items():
        parts.append(
            f'<node class="android.widget.TextView" text="{k}" bounds="[48,{y}][300,{y + 48}]" enabled="true" />'
        )
        parts.append(
            f'<node class="android.widget.TextView" text="{v}" bounds="[320,{y}][1020,{y + 48}]" enabled="true" />'
        )
        y += 56
    parts.append(
        f'<node class="android.widget.TextView" text="复制全部" clickable="true" enabled="true" bounds="[48,{y}][300,{y + 56}]" />'
    )
    return _make_xml(f'<node bounds="[0,1100][1080,2400]" class="android.view.View" enabled="true">{"".join(parts)}</node>')


def _home_timeline_xml() -> etree._Element:
    return _make_xml(
        '<node class="android.widget.TextView" text="时间轴" clickable="true" enabled="true" bounds="[40,120][220,190]" />'
        '<node class="android.widget.TextView" text="媒体库" clickable="true" enabled="true" bounds="[240,120][420,190]" />'
        '<node class="android.widget.TextView" text="音频" clickable="true" enabled="true" bounds="[440,120][620,190]" />'
        '<node class="android.view.View" content-desc="更多" clickable="true" enabled="true" bounds="[960,100][1056,196]" />'
        '<node class="android.view.View" content-desc="timeline-row-0" clickable="true" enabled="true" bounds="[0,300][1080,570]" />'
    )


def _home_menu_xml() -> etree._Element:
    return _make_xml(
        '<node bounds="[600,200][1050,520]" class="android.widget.PopupWindow" enabled="true">'
        '<node class="android.view.View" clickable="true" enabled="true" bounds="[600,210][1050,300]">'
        '<node class="android.widget.TextView" text="刷新媒体库" enabled="true" bounds="[630,230][920,280]" />'
        '</node>'
        '<node class="android.view.View" clickable="true" enabled="true" bounds="[600,310][1050,400]">'
        '<node class="android.widget.TextView" text="最近删除" enabled="true" bounds="[630,330][920,380]" />'
        '</node>'
        '<node class="android.view.View" clickable="true" enabled="true" bounds="[600,410][1050,500]">'
        '<node class="android.widget.TextView" text="设置" enabled="true" bounds="[630,430][920,480]" />'
        '</node>'
        '</node>'
    )


def _settings_xml(
    switches: dict[str, bool], extra_nodes: str = "", *, include_save: bool = True
) -> etree._Element:
    parts = [
        '<node class="android.widget.TextView" text="设置" bounds="[120,90][400,160]" enabled="true" />',
        '<node class="android.widget.TextView" text="图片解码" bounds="[48,220][320,270]" enabled="true" />',
        '<node class="android.widget.TextView" text="自动" clickable="true" enabled="true" bounds="[48,280][200,340]" />',
        '<node class="android.widget.TextView" text="硬件" clickable="true" enabled="true" bounds="[220,280][370,340]" />',
        '<node class="android.widget.TextView" text="软件" clickable="true" enabled="true" bounds="[390,280][540,340]" />',
        '<node class="android.widget.TextView" text="立即重新扫描" clickable="true" enabled="true" bounds="[48,380][420,450]" />',
        '<node class="android.widget.TextView" text="查看扫描补充" clickable="true" enabled="true" bounds="[48,470][420,540]" />',
        '<node class="android.widget.TextView" text="导出运行日志" bounds="[48,570][420,620]" enabled="true" />',
    ]
    if include_save:
        parts.append(
            '<node class="android.widget.TextView" text="保存" clickable="true" enabled="true" bounds="[48,630][220,700]" />'
        )
    parts.append(
        '<node class="android.widget.TextView" text="分享" clickable="true" enabled="true" bounds="[260,630][430,700]" />'
    )
    y = 740
    for label, checked in switches.items():
        chk_str = "true" if checked else "false"
        parts.append(
            f'<node class="android.view.View" bounds="[48,{y}][1032,{y + 90}]" enabled="true">'
            f'<node class="android.widget.TextView" text="{label}" bounds="[48,{y + 20}][760,{y + 70}]" enabled="true" />'
            f'<node class="android.widget.Switch" checkable="true" checked="{chk_str}" clickable="true" enabled="true" '
            f'bounds="[880,{y + 15}][1010,{y + 75}]" />'
            f"</node>"
        )
        y += 105
    if extra_nodes:
        parts.append(extra_nodes)
    return _make_xml("".join(parts))


def _save_patterned_png(path: Path, size: tuple[int, int] = (1080, 2400), accent: tuple[int, int, int] = (40, 160, 220)) -> Path:
    path.parent.mkdir(parents=True, exist_ok=True)
    im = Image.new("RGB", size, (24, 28, 36))
    draw = ImageDraw.Draw(im)
    draw.rectangle([120, 420, size[0] - 120, size[1] - 420], fill=accent)
    draw.ellipse([260, 720, size[0] - 260, size[1] - 720], fill=(240, 210, 80))
    im.save(path, format="PNG")
    return path


def _save_timeline_strip(path: Path, colors: list[tuple[int, int, int]], size: tuple[int, int] = (1080, 640)) -> Path:
    path.parent.mkdir(parents=True, exist_ok=True)
    im = Image.new("RGB", size, (18, 18, 22))
    draw = ImageDraw.Draw(im)
    col_w = size[0] // 4
    for idx, color in enumerate(colors[:4]):
        draw.rectangle([idx * col_w + 6, 306, (idx + 1) * col_w - 6, 564], fill=color)
    im.save(path, format="PNG")
    return path


def _make_gfx_csv(frame_count: int = 36, jank_every: int = 12, frame_ms: float = 11.0, jank_ms: float = 21.0) -> str:
    lines = [
        "Stats since: 100",
        "---PROFILEDATA---",
        "Flags,IntendedVsync,Vsync,OldestInputEvent,NewestInputEvent,HandleInputStart,AnimationStart,PerformTraversalsStart,DrawStart,SyncQueued,SyncStart,IssueDrawCommandsStart,SwapBuffers,FrameCompleted",
    ]
    for i in range(frame_count):
        base = (i + 1) * 1_000_000_000
        dur_ns = int((jank_ms if (jank_every and i % jank_every == 0) else frame_ms) * 1_000_000)
        vals = [
            0,
            base,
            base + 400_000,
            0,
            0,
            base + 1_000_000,
            base + 1_500_000,
            base + 2_000_000,
            base + 3_000_000,
            base + dur_ns - 3_000_000,
            base + dur_ns - 2_500_000,
            base + dur_ns - 1_500_000,
            base + dur_ns - 500_000,
            base + dur_ns,
        ]
        lines.append(",".join(str(v) for v in vals))
    lines.append("---PROFILEDATA---")
    return "\n".join(lines) + "\n"


class _MockClock:
    def __init__(self, step: float = 0.5) -> None:
        self._val = 0.0
        self._step = step

    def __call__(self) -> float:
        self._val += self._step
        return self._val


class _StatefulMockAdb:
    """In-memory state machine driving a `MagicMock(spec=AdbDriver)` without subprocesses."""

    def __init__(self, cfg: E2EConfig) -> None:
        self.cfg = cfg
        self.real_adb = AdbDriver(cfg, serial="mock-offline")
        self.screen = "home"
        self.switches: dict[str, bool] = {
            "HDR 显示": True,
            "实况照片循环播放": False,
            "全分辨率解码（更吃内存）": False,
            "降低特效": False,
            "调试日志": True,
        }
        self.viewer_xml: etree._Element = _viewer_xml()
        self.menu_xml: etree._Element = _menu_xml(("另存为", "重新解码"))
        self.meta_xml: etree._Element = _metadata_sheet_xml(
            {
                "格式": "JPEG",
                "解码方式": "软件解码",
                "解码说明": "ImageDecoder 软件解码",
                "解码耗时": "12ms",
                "输出格式": "ARGB_8888 (8 bit)",
            }
        )
        self.settings_extra_nodes: str = ""
        self.settings_include_save: bool = True
        self.logcat_text: str = ""
        self.internal_log_text: str = ""
        self.color_mode: int = 0
        self.alive: bool = True
        self.meminfo: dict[str, int] = {
            "total_pss_kb": 160_000,
            "total_rss_kb": 220_000,
            "java_heap_kb": 22_000,
            "native_heap_kb": 58_000,
            "graphics_kb": 32_000,
        }
        self.gfxinfo_text: str = _make_gfx_csv()
        self.am_start_out: str = "Status: ok\nTotalTime: 1120\nWaitTime: 1150\nComplete\n"
        self.motion_frames: bool = True
        self.hard_cut_delete: bool = False
        self.dock_sequence: list[etree._Element] = []
        self.screenshot_colors: tuple[tuple[int, int, int], ...] = ((40, 160, 220),)
        self._shot_idx = 0
        self.mock = self._build_mock()

    def _build_mock(self) -> mock.MagicMock:
        m = mock.MagicMock(spec=AdbDriver)
        m.find_nodes.side_effect = self.real_adb.find_nodes
        m.resolve_tap_target.side_effect = self.real_adb.resolve_tap_target
        m.dump_ui_xml.side_effect = self._dump_ui_xml
        m.tap_node.side_effect = self._tap_node
        m.tap_xy.side_effect = self._tap_xy
        m.swipe.side_effect = lambda *a, **kw: None
        m.long_press.side_effect = self._long_press
        m.press_back.side_effect = self._press_back
        m.launch_app.side_effect = self._launch_app
        m.push_and_scan_media.side_effect = self._push_and_scan_media
        m.open_via_action_view.side_effect = self._open_via_action_view
        m.capture_screenshot.side_effect = self._capture_screenshot
        m.record_video_frames.side_effect = self._record_video_frames
        m.clear_logcat.side_effect = lambda: None
        m.read_logcat.side_effect = lambda tag="Agallary", clear=False: self.logcat_text
        m.read_internal_log.side_effect = lambda pkg, rel_path="files/log/agallary.log", include_rolled=True: self.internal_log_text
        m.get_window_color_mode.side_effect = lambda pkg: self.color_mode
        m.reset_gfxinfo.side_effect = lambda pkg: None
        m.get_gfxinfo_framestats.side_effect = lambda pkg: self.gfxinfo_text
        m.get_meminfo.side_effect = lambda pkg: dict(self.meminfo)
        m.is_process_alive.side_effect = lambda pkg: self.alive
        m.shell.side_effect = self._shell
        m._run.side_effect = lambda *a, **kw: subprocess.CompletedProcess(a[0] if a else [], 0, stdout="", stderr="")
        return m

    def _shell(self, *args: str, timeout: float = 30.0, check: bool = True) -> str:
        if args[:2] == ("am", "start"):
            return self.am_start_out
        return ""

    def _launch_app(self, pkg: str, activity: str | None = None, wait: bool = True) -> str:
        self.screen = "home"
        return self.am_start_out

    def _push_and_scan_media(self, local_path: Path | str, remote_dir: str | None = None, wait_s: float = 5.0) -> tuple[str, str]:
        p = Path(local_path)
        return (f"/sdcard/Pictures/AgallaryE2E/{p.name}", "content://media/external/images/media/101")

    def _open_via_action_view(self, pkg: str, uri_or_path: str, mime: str = "image/*", activity: str | None = None) -> str:
        self.screen = "viewer"
        return "Status: ok\n"

    def _dump_ui_xml(self, retry: int = 1) -> etree._Element:
        if self.screen == "viewer" and self.dock_sequence:
            if len(self.dock_sequence) > 1:
                return self.dock_sequence.pop(0)
            return self.dock_sequence[0]
        if self.screen == "viewer":
            return self.viewer_xml
        if self.screen == "menu":
            return self.menu_xml
        if self.screen == "meta":
            return self.meta_xml
        if self.screen == "home_menu":
            return _home_menu_xml()
        if self.screen == "settings":
            return _settings_xml(
                self.switches,
                extra_nodes=self.settings_extra_nodes,
                include_save=self.settings_include_save,
            )
        if self.screen == "del_btn":
            return _make_xml(
                '<node class="android.widget.TextView" text="删除" clickable="true" enabled="true" bounds="[820,90][980,160]" />'
            )
        if self.screen == "app_confirm":
            return _make_xml(
                '<node class="android.widget.TextView" text="删除" clickable="true" enabled="true" bounds="[680,1300][880,1380]" />'
            )
        if self.screen == "sys_confirm":
            return _make_xml(
                '<node class="android.widget.TextView" text="允许" clickable="true" enabled="true" bounds="[640,1400][860,1480]" />'
            )
        return _home_timeline_xml()

    def _tap_node(self, node: Any) -> tuple[int, int]:
        txt = getattr(node, "text", "")
        desc = getattr(node, "content_desc", "")
        if desc == "更多" and self.screen == "home":
            self.screen = "home_menu"
        elif desc == "更多" and self.screen == "viewer":
            self.screen = "menu"
        elif txt == "设置" and self.screen == "home_menu":
            self.screen = "settings"
        elif desc in ("更多信息", "详细信息") and self.screen == "viewer":
            self.screen = "meta"
        elif txt == "重新解码" and self.screen == "menu":
            self.screen = "viewer"
        elif txt == "删除" and self.screen == "del_btn":
            self.screen = "app_confirm"
        elif txt == "删除" and self.screen == "app_confirm":
            self.screen = "sys_confirm"
        elif txt == "允许" and self.screen == "sys_confirm":
            self.screen = "home"
        elif getattr(node, "element", None) is not None and "Switch" in node.class_name:
            parent = node.element.getparent()
            if parent is not None:
                for child in parent.iter("node"):
                    lbl = child.attrib.get("text", "")
                    if lbl in self.switches:
                        self.switches[lbl] = not self.switches[lbl]
        return getattr(node, "center", (540, 1200))

    def _tap_xy(self, x: int, y: int) -> None:
        if self.screen == "settings" and y > 250 and y < 360:
            return
        if self.screen == "home":
            self.screen = "viewer"

    def _long_press(self, x: int, y: int, duration_ms: int = 800) -> None:
        self.screen = "del_btn"

    def _press_back(self) -> None:
        if self.screen in ("menu", "meta"):
            self.screen = "viewer"
        elif self.screen == "settings":
            self.screen = "home"
        elif self.screen == "home_menu":
            self.screen = "home"
        else:
            self.screen = "home"

    def _capture_screenshot(self, out_path: Path | str) -> Path:
        p = Path(out_path)
        if "T1-F13" in p.name or "T2-F13" in p.name:
            if "before" in p.name:
                return _save_timeline_strip(p, [(220, 40, 40), (40, 200, 40), (40, 40, 220), (230, 220, 40)])
            return _save_timeline_strip(p, [(40, 200, 40), (40, 40, 220), (230, 220, 40), (210, 40, 210)])
        color = self.screenshot_colors[self._shot_idx % len(self.screenshot_colors)]
        self._shot_idx += 1
        return _save_patterned_png(p, accent=color)

    def _record_video_frames(
        self,
        duration_s: float,
        out_dir: Path | str,
        fps: int = 30,
        trigger_fn: Any = None,
    ) -> list[Path]:
        if trigger_fn is not None:
            trigger_fn()
        od = Path(out_dir)
        od.mkdir(parents=True, exist_ok=True)
        frames: list[Path] = []
        if "T1-F13" in od.name or "T2-F13" in od.name:
            before_im = Image.new("RGB", (1080, 640), (18, 18, 22))
            after_im = Image.new("RGB", (1080, 640), (18, 18, 22))
            _save_timeline_strip(od / "_tmp_b.png", [(220, 40, 40), (40, 200, 40), (40, 40, 220), (230, 220, 40)])
            _save_timeline_strip(od / "_tmp_a.png", [(40, 200, 40), (40, 40, 220), (230, 220, 40), (210, 40, 210)])
            before_im = Image.open(od / "_tmp_b.png").convert("RGB")
            after_im = Image.open(od / "_tmp_a.png").convert("RGB")
            (od / "_tmp_b.png").unlink()
            (od / "_tmp_a.png").unlink()
            alphas = [0.0, 0.0, 1.0, 1.0] if self.hard_cut_delete else [0.0, 0.2, 0.4, 0.6, 0.8, 1.0]
            for idx, alpha in enumerate(alphas):
                fp = od / f"frame_{idx:04d}.png"
                Image.blend(before_im, after_im, alpha).save(fp, format="PNG")
                frames.append(fp)
            before_im.close()
            after_im.close()
            return frames

        for idx in range(5):
            fp = od / f"frame_{idx:04d}.png"
            im = Image.new("RGB", (400, 400), (20, 20, 25))
            x = (40 + idx * 55) if self.motion_frames else 120
            ImageDraw.Draw(im).rectangle([x, 100, x + 90, 300], fill=(240, 180, 40))
            im.save(fp, format="PNG")
            frames.append(fp)
        return frames


# ---------------------------------------------------------------------------
# 1. Registry & Coverage Gate
# ---------------------------------------------------------------------------


class TestTier1Tier2RegistryAndCoverage(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.cases = discover_cases("agallary_e2e.cases")
        cls.tier1 = [c for c in cls.cases if c.tier == Tier.TIER1]
        cls.tier2 = [c for c in cls.cases if c.tier == Tier.TIER2]

    def test_tier1_and_tier2_totals_and_per_feature_coverage(self) -> None:
        self.assertGreaterEqual(len(self.tier1), 75, f"Expected >=75 Tier 1 cases, got {len(self.tier1)}")
        self.assertGreaterEqual(len(self.tier2), 75, f"Expected >=75 Tier 2 cases, got {len(self.tier2)}")

        t1_feat: Counter[FeatureId] = Counter()
        t2_feat: Counter[FeatureId] = Counter()
        for tc in self.tier1:
            for f in tc.features:
                t1_feat[f] += 1
        for tc in self.tier2:
            for f in tc.features:
                t2_feat[f] += 1

        for feat in FeatureId:
            self.assertGreaterEqual(
                t1_feat[feat], 5, f"Tier 1 coverage for {feat.value} is {t1_feat[feat]} < 5"
            )
            self.assertGreaterEqual(
                t2_feat[feat], 5, f"Tier 2 coverage for {feat.value} is {t2_feat[feat]} < 5"
            )

    def test_unique_case_ids_non_empty_metadata_and_flags(self) -> None:
        all_ids = [c.case_id for c in self.cases]
        self.assertEqual(len(all_ids), len(set(all_ids)), "Duplicate case_ids discovered")

        for tc in self.tier1 + self.tier2:
            self.assertTrue(tc.case_id.strip(), f"Empty case_id in {tc}")
            self.assertTrue(tc.title.strip(), f"Empty title for {tc.case_id}")
            self.assertIsInstance(tc.description, str)
            self.assertTrue(tc.features, f"Empty features for {tc.case_id}")
            self.assertTrue(callable(tc.run), f"Non-callable run for {tc.case_id}")
            if FeatureId.F14 in tc.features:
                self.assertTrue(tc.requires_low_end, f"{tc.case_id} should set requires_low_end=True")

    def test_filter_cases_for_tier1_and_tier2(self) -> None:
        only_t1 = filter_cases(self.cases, tiers=[Tier.TIER1])
        only_t2 = filter_cases(self.cases, tiers=[Tier.TIER2])
        self.assertEqual([c.case_id for c in only_t1], [c.case_id for c in self.tier1])
        self.assertEqual([c.case_id for c in only_t2], [c.case_id for c in self.tier2])
        self.assertTrue(all(c.tier == Tier.TIER1 for c in only_t1))
        self.assertTrue(all(c.tier == Tier.TIER2 for c in only_t2))

        f1_t1 = filter_cases(self.cases, tiers=[Tier.TIER1], features=[FeatureId.F1])
        f1_t2 = filter_cases(self.cases, tiers=[Tier.TIER2], features=[FeatureId.F1])
        self.assertGreaterEqual(len(f1_t1), 5)
        self.assertGreaterEqual(len(f1_t2), 5)

        exact = filter_cases(self.cases, case_ids=["T1-F01-01", "T2-F15-05"])
        self.assertEqual([c.case_id for c in exact], ["T1-F01-01", "T2-F15-05"])

    def test_helpers_have_no_register_case_decorators_and_init_markers_exist(self) -> None:
        cfg = E2EConfig.default()
        cases_dir = cfg.e2e_root / "agallary_e2e" / "cases"
        for tier_name in ("tier1", "tier2"):
            tdir = cases_dir / tier_name
            self.assertTrue((tdir / "__init__.py").is_file(), f"Missing {tdir / '__init__.py'}")
            helper_path = tdir / "_helpers.py"
            self.assertTrue(helper_path.is_file(), f"Missing {helper_path}")
            tree = ast.parse(helper_path.read_text(encoding="utf-8"))
            for node in ast.walk(tree):
                if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef)):
                    for dec in node.decorator_list:
                        dec_src = ast.unparse(dec)
                        self.assertNotIn(
                            "register_case",
                            dec_src,
                            f"{helper_path} must not contain @register_case on {node.name}",
                        )


# ---------------------------------------------------------------------------
# 2. CLI & Offline Dry-Run Verification
# ---------------------------------------------------------------------------


class TestTier1Tier2CliAndDryRun(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.cfg = E2EConfig.default()
        cls.cases = discover_cases("agallary_e2e.cases")
        cls.t12_cases = [c for c in cls.cases if c.tier in (Tier.TIER1, Tier.TIER2)]

    def test_cli_list_and_dry_run_tier1_tier2(self) -> None:
        runner = str(self.cfg.e2e_root / "run_e2e.py")
        list_proc = subprocess.run(
            [sys.executable, runner, "--list"],
            cwd=str(self.cfg.repo_root),
            capture_output=True,
            text=True,
            timeout=30,
        )
        self.assertEqual(list_proc.returncode, 0, list_proc.stderr + list_proc.stdout)
        m1 = re.search(r"^\s*tier1:\s*(\d+)", list_proc.stdout, re.MULTILINE)
        m2 = re.search(r"^\s*tier2:\s*(\d+)", list_proc.stdout, re.MULTILINE)
        self.assertIsNotNone(m1, f"Missing tier1 count in --list output:\n{list_proc.stdout}")
        self.assertIsNotNone(m2, f"Missing tier2 count in --list output:\n{list_proc.stdout}")
        assert m1 is not None and m2 is not None
        self.assertGreaterEqual(int(m1.group(1)), 75)
        self.assertGreaterEqual(int(m2.group(1)), 75)

        with tempfile.TemporaryDirectory() as tmp:
            dry_proc = subprocess.run(
                [sys.executable, runner, "--dry-run", "--tier", "1,2", "--out-dir", tmp],
                cwd=str(self.cfg.repo_root),
                capture_output=True,
                text=True,
                timeout=60,
            )
            self.assertEqual(dry_proc.returncode, 0, dry_proc.stderr + dry_proc.stdout)
            self.assertIn("Dry-run OK:", dry_proc.stdout)
            report = json.loads((Path(tmp) / "report.json").read_text(encoding="utf-8"))
            self.assertGreaterEqual(report["summary"]["total"], 150)
            self.assertEqual(report["summary"]["pass"], report["summary"]["total"])
            self.assertEqual(report["summary"]["fail"], 0)
            self.assertEqual(report["summary"]["error"], 0)

    def test_in_process_dry_run_all_tier1_tier2_pass(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            ctx = RunContext(
                config=self.cfg,
                adb=None,
                probe=ImageProbe(),
                fixtures=FixtureManager(self.cfg),
                run_dir=Path(tmp),
                dry_run=True,
            )
            for tc in self.t12_cases:
                res = tc.run(ctx)
                self.assertEqual(
                    res.status,
                    Status.PASS,
                    f"Dry-run failed for {tc.case_id}: {res.summary} ({res.details})",
                )
                self.assertTrue(res.details.get("dry_run"), f"{tc.case_id} missing dry_run=True in details")

    def test_in_process_dry_run_fails_on_missing_samples_and_fixtures(self) -> None:
        case_map: dict[str, TestCase] = {c.case_id: c for c in self.t12_cases}
        with tempfile.TemporaryDirectory() as tmp:
            td = Path(tmp)
            missing_cfg = dataclasses.replace(
                self.cfg,
                samples_dir=td / "no_samples",
                r12_mix_dir=td / "no_r12",
                raw_samples_dir=td / "no_raw",
                fixtures_dir=td / "no_fixtures",
                runs_dir=td / "runs",
            )
            stub_fm = mock.MagicMock(spec=FixtureManager)
            stub_fm.ensure_all_fixtures.return_value = {}
            stub_fm.get_sample_path.side_effect = FileNotFoundError("missing sample")
            stub_fm.get_raw_samples.return_value = []
            stub_fm.list_synthetic.return_value = []

            ctx = RunContext(
                config=missing_cfg,
                adb=None,
                probe=ImageProbe(),
                fixtures=stub_fm,
                run_dir=td / "run",
                dry_run=True,
            )
            for cid in ("T1-F01-01", "T1-F06-01", "T1-F07-02", "T1-F13-01", "T2-F03-01", "T2-F07-02", "T2-F15-01"):
                res = case_map[cid].run(ctx)
                self.assertEqual(
                    res.status,
                    Status.FAIL,
                    f"Expected dry-run Status.FAIL when assets are missing for {cid}, got {res}",
                )

    def test_in_process_dry_run_real_fixture_manager_missing_base_assets_returns_fail(self) -> None:
        case_map: dict[str, TestCase] = {c.case_id: c for c in self.t12_cases}
        with tempfile.TemporaryDirectory() as tmp:
            td = Path(tmp)
            samples_copy = td / "samples"
            r12_copy = td / "r12"
            shutil.copytree(self.cfg.samples_dir, samples_copy)
            shutil.copytree(self.cfg.r12_mix_dir, r12_copy)
            (samples_copy / "08-avif-hdr.avif").unlink()
            (r12_copy / "IMG_20261123_TEST_RAW.dng").unlink()

            iso_cfg = dataclasses.replace(
                self.cfg,
                samples_dir=samples_copy,
                r12_mix_dir=r12_copy,
                fixtures_dir=td / "fixtures",
                runs_dir=td / "runs",
            )
            real_fm = FixtureManager(iso_cfg)
            ctx = RunContext(
                config=iso_cfg,
                adb=None,
                probe=ImageProbe(),
                fixtures=real_fm,
                run_dir=td / "run",
                dry_run=True,
            )
            for cid in ("T1-F01-03", "T1-F04-05", "T1-F07-01", "T2-F10-01"):
                res = case_map[cid].run(ctx)
                self.assertEqual(
                    res.status,
                    Status.FAIL,
                    f"Expected Status.FAIL (not ERROR/FileNotFoundError) for {cid}, got {res}",
                )
                self.assertTrue(
                    res.details.get("errors"),
                    f"Expected non-empty dry-run error list for {cid}, got {res.details}",
                )


# ---------------------------------------------------------------------------
# 3. Mocked-ADB Execution (Post-Fix PASS & Pre-Fix Regression FAIL)
# ---------------------------------------------------------------------------


class TestMockedAdbTier1Tier2PassAndRegressionFail(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.cfg = E2EConfig.default()
        cases = discover_cases("agallary_e2e.cases")
        cls.case_map: dict[str, TestCase] = {
            c.case_id: c for c in cases if c.tier in (Tier.TIER1, Tier.TIER2)
        }

    def _run_with_harness(self, case_id: str, harness: _StatefulMockAdb, *, low_end: bool = False):
        clock = _MockClock(step=1.0)
        with tempfile.TemporaryDirectory() as tmp:
            ctx = RunContext(
                config=self.cfg,
                adb=harness.mock,
                probe=ImageProbe(),
                fixtures=FixtureManager(self.cfg),
                run_dir=Path(tmp),
                dry_run=False,
                low_end=low_end,
            )
            with mock.patch("time.sleep", return_value=None), mock.patch("time.monotonic", side_effect=clock):
                return self.case_map[case_id].run(ctx)

    # --- R1: F1, F2, F3, F4 ---

    def test_f1_top_left_badges_pass_and_regression_fail(self) -> None:
        h_pass = _StatefulMockAdb(self.cfg)
        h_pass.viewer_xml = _viewer_xml(badges=())
        h_pass.meta_xml = _metadata_sheet_xml(
            {"格式": "JPEG", "解码方式": "软件解码", "解码说明": "ImageDecoder 软件解码", "解码耗时": "12ms"}
        )
        res_pass = self._run_with_harness("T1-F01-01", h_pass)
        self.assertEqual(res_pass.status, Status.PASS, res_pass.summary)

        # Regression: pre-fix top-left "硬件解码" badge
        h_fail = _StatefulMockAdb(self.cfg)
        h_fail.viewer_xml = _viewer_xml(badges=("硬件解码",))
        res_fail = self._run_with_harness("T1-F01-01", h_fail)
        self.assertEqual(res_fail.status, Status.FAIL)
        self.assertIn("硬件解码", res_fail.summary)

        # HDR AVIF F1: ONLY HDR allowed in top-left
        h_hdr_pass = _StatefulMockAdb(self.cfg)
        h_hdr_pass.viewer_xml = _viewer_xml(badges=("HDR",))
        h_hdr_pass.meta_xml = _metadata_sheet_xml(
            {"格式": "AVIF", "解码方式": "硬件解码", "解码耗时": "19ms"}
        )
        self.assertEqual(self._run_with_harness("T1-F01-03", h_hdr_pass).status, Status.PASS)

        h_hdr_fail = _StatefulMockAdb(self.cfg)
        h_hdr_fail.viewer_xml = _viewer_xml(badges=("硬件解码", "HDR"))
        self.assertEqual(self._run_with_harness("T1-F01-03", h_hdr_fail).status, Status.FAIL)

        # Regression BUG-2: unlisted/English-hybrid top-left badges on non-HDR stills must FAIL
        for bad_badge in ("hardware解码", "CustomUnlistedBadge"):
            h_f01_01 = _StatefulMockAdb(self.cfg)
            h_f01_01.viewer_xml = _viewer_xml(badges=(bad_badge,))
            res_01 = self._run_with_harness("T1-F01-01", h_f01_01)
            self.assertEqual(res_01.status, Status.FAIL, f"T1-F01-01 should FAIL on {bad_badge!r}")

            h_f01_05 = _StatefulMockAdb(self.cfg)
            h_f01_05.logcat_text = "[Tile] attach 5000x5000\n"
            h_f01_05.viewer_xml = _viewer_xml(badges=(bad_badge,))
            h_f01_05.meta_xml = _metadata_sheet_xml(
                {"格式": "JPEG", "解码方式": "区域切块解码", "解码耗时": "35ms"}
            )
            res_05 = self._run_with_harness("T1-F01-05", h_f01_05)
            self.assertEqual(res_05.status, Status.FAIL, f"T1-F01-05 should FAIL on {bad_badge!r}")

        h_f01_05_pass = _StatefulMockAdb(self.cfg)
        h_f01_05_pass.logcat_text = "[Tile] attach 5000x5000\n"
        h_f01_05_pass.viewer_xml = _viewer_xml(badges=())
        h_f01_05_pass.meta_xml = _metadata_sheet_xml(
            {"格式": "JPEG", "解码方式": "区域切块解码", "解码耗时": "35ms"}
        )
        self.assertEqual(self._run_with_harness("T1-F01-05", h_f01_05_pass).status, Status.PASS)

    def test_f2_three_dot_menu_speed_pass_and_regression_fail(self) -> None:
        h_pass = _StatefulMockAdb(self.cfg)
        h_pass.menu_xml = _menu_xml(("另存为", "重新解码"))
        self.assertEqual(self._run_with_harness("T1-F02-01", h_pass).status, Status.PASS)

        # Regression: pre-fix 3-dot menu still exposes "速度：18ms"
        h_fail = _StatefulMockAdb(self.cfg)
        h_fail.menu_xml = _menu_xml(("另存为", "重新解码", "速度：18ms"))
        res_fail = self._run_with_harness("T1-F02-01", h_fail)
        self.assertEqual(res_fail.status, Status.FAIL)

        # Tier 2 F2: software JXL menu + Dock duration
        h_t2_pass = _StatefulMockAdb(self.cfg)
        h_t2_pass.menu_xml = _menu_xml(("另存为", "重新解码"))
        h_t2_pass.meta_xml = _metadata_sheet_xml({"格式": "JXL", "解码方式": "软件解码", "解码耗时": "21ms"})
        self.assertEqual(self._run_with_harness("T2-F02-01", h_t2_pass).status, Status.PASS)

        h_t2_fail = _StatefulMockAdb(self.cfg)
        h_t2_fail.menu_xml = _menu_xml(("另存为", "速度：21ms"))
        self.assertEqual(self._run_with_harness("T2-F02-01", h_t2_fail).status, Status.FAIL)

    def test_f3_tiled_and_polyglot_format_pass_and_regression_fail(self) -> None:
        h_pass = _StatefulMockAdb(self.cfg)
        h_pass.logcat_text = "[Tile] attach 5000x5000\n"
        h_pass.meta_xml = _metadata_sheet_xml(
            {"格式": "JPEG", "解码方式": "区域切块解码", "解码耗时": "45ms"}
        )
        self.assertEqual(self._run_with_harness("T1-F03-01", h_pass).status, Status.PASS)

        # Regression: pre-fix Dock reports 格式="未知" on tiled JPEG
        h_fail = _StatefulMockAdb(self.cfg)
        h_fail.logcat_text = "[Tile] attach 5000x5000\n"
        h_fail.meta_xml = _metadata_sheet_xml(
            {"格式": "未知", "解码方式": "区域切块解码", "解码耗时": "45ms"}
        )
        self.assertEqual(self._run_with_harness("T1-F03-01", h_fail).status, Status.FAIL)

        # Tier 2 F3: Polyglot AVIF disguised as .jpg
        h_poly_pass = _StatefulMockAdb(self.cfg)
        h_poly_pass.meta_xml = _metadata_sheet_xml({"格式": "AVIF", "解码方式": "硬件解码", "解码耗时": "15ms"})
        self.assertEqual(self._run_with_harness("T2-F03-01", h_poly_pass).status, Status.PASS)

        h_poly_fail = _StatefulMockAdb(self.cfg)
        h_poly_fail.meta_xml = _metadata_sheet_xml({"格式": "未知", "解码方式": "硬件解码", "解码耗时": "15ms"})
        self.assertEqual(self._run_with_harness("T2-F03-01", h_poly_fail).status, Status.FAIL)

    def test_f4_concise_decode_descriptions_pass_and_regression_fail(self) -> None:
        h_pass = _StatefulMockAdb(self.cfg)
        h_pass.meta_xml = _metadata_sheet_xml(
            {"格式": "JPEG", "解码方式": "硬件解码", "解码说明": "系统硬解", "解码耗时": "14ms"}
        )
        self.assertEqual(self._run_with_harness("T1-F04-01", h_pass).status, Status.PASS)

        h_fail = _StatefulMockAdb(self.cfg)
        h_fail.meta_xml = _metadata_sheet_xml(
            {"格式": "JPEG", "解码方式": "硬件解码", "解码说明": "null Exception trace", "解码耗时": "14ms"}
        )
        self.assertEqual(self._run_with_harness("T1-F04-01", h_fail).status, Status.FAIL)

    # --- R2: F5, F6 ---

    def test_f5_tiling_threshold_pass_and_regression_fail(self) -> None:
        # 3072x4096 must NOT attach TileDecoder
        h_small_pass = _StatefulMockAdb(self.cfg)
        h_small_pass.logcat_text = "[Viewer] decode isLarge=false tiled=false\n"
        self.assertEqual(self._run_with_harness("T1-F05-02", h_small_pass).status, Status.PASS)

        # Regression: pre-fix attaches [Tile] attach on 3072x4096
        h_small_fail = _StatefulMockAdb(self.cfg)
        h_small_fail.logcat_text = "[Tile] attach 3072x4096\n"
        self.assertEqual(self._run_with_harness("T1-F05-02", h_small_fail).status, Status.FAIL)

        # Tier 2 F5: tile_3072x4096_below.jpg
        h_t2_pass = _StatefulMockAdb(self.cfg)
        h_t2_pass.logcat_text = "[Viewer] tiled=false\n"
        h_t2_pass.meta_xml = _metadata_sheet_xml({"格式": "JPEG", "解码方式": "硬件解码", "解码耗时": "16ms"})
        self.assertEqual(self._run_with_harness("T2-F05-01", h_t2_pass).status, Status.PASS)

        h_t2_fail = _StatefulMockAdb(self.cfg)
        h_t2_fail.logcat_text = "[Tile] attach 3072x4096\n"
        self.assertEqual(self._run_with_harness("T2-F05-01", h_t2_fail).status, Status.FAIL)

        # 5000x5000 MUST attach & draw tiles
        h_large_pass = _StatefulMockAdb(self.cfg)
        h_large_pass.logcat_text = "[Tile] attach 5000x5000\n[Tile] drawn 4 tiles\n"
        self.assertEqual(self._run_with_harness("T1-F05-04", h_large_pass).status, Status.PASS)

        h_large_fail = _StatefulMockAdb(self.cfg)
        h_large_fail.logcat_text = "[Tile] attach 5000x5000\n"
        self.assertEqual(self._run_with_harness("T1-F05-04", h_large_fail).status, Status.FAIL)

    def test_f6_motion_photo_pass_and_regression_fail(self) -> None:
        h_pass = _StatefulMockAdb(self.cfg)
        h_pass.viewer_xml = _viewer_xml(dock_extra_descs=("播放动态照片",))
        h_pass.logcat_text = "实况照片：检测到内嵌视频 tiled=false\n实况照片：抽出视频 ok\n"
        self.assertEqual(self._run_with_harness("T1-F06-01", h_pass).status, Status.PASS)
        self.assertEqual(self._run_with_harness("T1-F06-02", h_pass).status, Status.PASS)

        # Regression: missing "播放动态照片"
        h_missing_btn = _StatefulMockAdb(self.cfg)
        h_missing_btn.viewer_xml = _viewer_xml(dock_extra_descs=())
        h_missing_btn.logcat_text = "tiled=true\n"
        self.assertEqual(self._run_with_harness("T1-F06-01", h_missing_btn).status, Status.FAIL)

        # Regression: static frames on playback
        h_static = _StatefulMockAdb(self.cfg)
        h_static.viewer_xml = _viewer_xml(dock_extra_descs=("播放动态照片",))
        h_static.logcat_text = "实况照片：抽出视频 ok\n"
        h_static.motion_frames = False
        self.assertEqual(self._run_with_harness("T1-F06-02", h_static).status, Status.FAIL)

    # --- R3: F7, F8, F9, F10 ---

    def test_f7_raw_and_corrupt_dng_pass_and_regression_fail(self) -> None:
        h_pass = _StatefulMockAdb(self.cfg)
        h_pass.logcat_text = "[DNG] decode ok\n"
        h_pass.meta_xml = _metadata_sheet_xml(
            {"格式": "DNG", "分辨率": "640 × 480", "解码方式": "RAW 解码", "解码耗时": "35ms"}
        )
        self.assertEqual(self._run_with_harness("T1-F07-01", h_pass).status, Status.PASS)

        # Regression: DNG shows error card
        h_fail = _StatefulMockAdb(self.cfg)
        h_fail.viewer_xml = _viewer_xml(error_card=True)
        self.assertEqual(self._run_with_harness("T1-F07-01", h_fail).status, Status.FAIL)

        # Tier 2 F7: corrupt DNG variants handled gracefully with error card
        h_corrupt_pass = _StatefulMockAdb(self.cfg)
        h_corrupt_pass.viewer_xml = _viewer_xml(error_card=True)
        self.assertEqual(self._run_with_harness("T2-F07-01", h_corrupt_pass).status, Status.PASS)

        h_corrupt_fail = _StatefulMockAdb(self.cfg)
        h_corrupt_fail.viewer_xml = _viewer_xml(error_card=True)
        h_corrupt_fail.logcat_text = "FATAL EXCEPTION: main\n"
        self.assertEqual(self._run_with_harness("T2-F07-01", h_corrupt_fail).status, Status.FAIL)

    def test_f8_jxl_webp_animation_revert_pass_and_regression_fail(self) -> None:
        h_pass = _StatefulMockAdb(self.cfg)
        h_pass.dock_sequence = [
            _viewer_xml(dock_extra_descs=("暂停动图",)),
            _viewer_xml(dock_extra_descs=("播放动图",)),
        ]
        self.assertEqual(self._run_with_harness("T1-F08-02", h_pass).status, Status.PASS)

        # Regression: Dock icon never reverts from "暂停动图" back to "播放动图"
        h_fail = _StatefulMockAdb(self.cfg)
        h_fail.viewer_xml = _viewer_xml(dock_extra_descs=("暂停动图",))
        res_fail = self._run_with_harness("T1-F08-02", h_fail)
        self.assertEqual(res_fail.status, Status.FAIL)

        # Tier 2 F8-05: explicitly forces 实况照片循环播放=True regardless of prior OFF state
        h_pager = _StatefulMockAdb(self.cfg)
        h_pager.switches["实况照片循环播放"] = False
        h_pager.viewer_xml = _viewer_xml(dock_extra_descs=("暂停动图",))
        res_pager = self._run_with_harness("T2-F08-05", h_pager)
        self.assertEqual(res_pager.status, Status.PASS, res_pager.summary)
        self.assertTrue(h_pager.switches["实况照片循环播放"])

    def test_f9_avif_heic_multiframe_pass_and_regression_fail(self) -> None:
        h_pass = _StatefulMockAdb(self.cfg)
        h_pass.viewer_xml = _viewer_xml(dock_extra_descs=("暂停动图",))
        h_pass.logcat_text = "[Viewer] HEIC animation playing frames=24\n"
        self.assertEqual(self._run_with_harness("T1-F09-01", h_pass).status, Status.PASS)
        self.assertEqual(self._run_with_harness("T1-F09-02", h_pass).status, Status.PASS)

        # Regression: "不支持播放" in logs or static frames on 05/06
        h_fail_msg = _StatefulMockAdb(self.cfg)
        h_fail_msg.viewer_xml = _viewer_xml(dock_extra_descs=("暂停动图",))
        h_fail_msg.logcat_text = "HEIC 不支持播放\n"
        self.assertEqual(self._run_with_harness("T1-F09-02", h_fail_msg).status, Status.FAIL)

        h_fail_static = _StatefulMockAdb(self.cfg)
        h_fail_static.viewer_xml = _viewer_xml(dock_extra_descs=("暂停动图",))
        h_fail_static.motion_frames = False
        self.assertEqual(self._run_with_harness("T1-F09-01", h_fail_static).status, Status.FAIL)

    def test_f10_hdr_color_mode_and_metadata_pass_and_regression_fail(self) -> None:
        # AVIF HDR metadata
        h_avif_pass = _StatefulMockAdb(self.cfg)
        h_avif_pass.color_mode = 2
        h_avif_pass.viewer_xml = _viewer_xml(badges=("HDR",))
        h_avif_pass.meta_xml = _metadata_sheet_xml(
            {
                "格式": "AVIF",
                "编码档次": "High",
                "源位深": "10 bit",
                "色度采样": "4:4:4",
                "输出格式": "RGBA_F16 (16 bit)",
                "解码方式": "硬件解码",
                "解码耗时": "20ms",
            }
        )
        self.assertEqual(self._run_with_harness("T1-F10-02", h_avif_pass).status, Status.PASS)

        # Regression: missing High / 10bit / 4:4:4 / 16bit
        h_avif_fail = _StatefulMockAdb(self.cfg)
        h_avif_fail.meta_xml = _metadata_sheet_xml(
            {"格式": "AVIF", "编码档次": "Main", "源位深": "8 bit", "色度采样": "4:2:0", "输出格式": "ARGB_8888 (8 bit)"}
        )
        self.assertEqual(self._run_with_harness("T1-F10-02", h_avif_fail).status, Status.FAIL)

        # HEIC HDR PQ wide gamut + colorMode=2
        h_heic_pass = _StatefulMockAdb(self.cfg)
        h_heic_pass.color_mode = 2
        h_heic_pass.viewer_xml = _viewer_xml(badges=("HDR",))
        h_heic_pass.meta_xml = _metadata_sheet_xml(
            {
                "格式": "HEIC",
                "色彩空间": "BT2020_PQ (Perceptual Quantizer Encoding 广色域)",
                "输出格式": "RGBA_F16 (16 bit)",
            }
        )
        self.assertEqual(self._run_with_harness("T1-F10-03", h_heic_pass).status, Status.PASS)

        # Regression: colorMode=0 (HDR inactive)
        h_heic_fail = _StatefulMockAdb(self.cfg)
        h_heic_fail.color_mode = 0
        h_heic_fail.viewer_xml = _viewer_xml(badges=("HDR",))
        self.assertEqual(self._run_with_harness("T1-F10-03", h_heic_fail).status, Status.FAIL)

    # --- R4: F11, F12, F13 ---

    def test_f11_settings_fullscan_removed_pass_and_regression_fail(self) -> None:
        h_pass = _StatefulMockAdb(self.cfg)
        self.assertEqual(self._run_with_harness("T1-F11-01", h_pass).status, Status.PASS)

        # Regression: legacy "全盘扫描" switch still visible in Settings
        h_fail = _StatefulMockAdb(self.cfg)
        h_fail.settings_extra_nodes = (
            '<node class="android.widget.TextView" text="全盘扫描" bounds="[48,1400][320,1450]" enabled="true" />'
        )
        self.assertEqual(self._run_with_harness("T1-F11-01", h_fail).status, Status.FAIL)

        # T1-F11-02: rescan count >= 1 passes, count == 0 fails
        h_scan_pass = _StatefulMockAdb(self.cfg)
        h_scan_pass.settings_extra_nodes = (
            '<node class="android.widget.TextView" text="已补充 1 条系统未收录的媒体" bounds="[48,1400][620,1450]" enabled="true" />'
        )
        h_scan_pass.logcat_text = "[Scan] 开始扫描\n[Scan] 索引完成\n"
        self.assertEqual(self._run_with_harness("T1-F11-02", h_scan_pass).status, Status.PASS)

        h_scan_zero = _StatefulMockAdb(self.cfg)
        h_scan_zero.settings_extra_nodes = (
            '<node class="android.widget.TextView" text="已补充 0 条系统未收录的媒体" bounds="[48,1400][620,1450]" enabled="true" />'
        )
        h_scan_zero.logcat_text = "[Scan] 开始扫描\n[Scan] 索引完成\n"
        self.assertEqual(self._run_with_harness("T1-F11-02", h_scan_zero).status, Status.FAIL)

    def test_f12_unified_log_settings_pass_and_regression_fail(self) -> None:
        h_pass = _StatefulMockAdb(self.cfg)
        self.assertEqual(self._run_with_harness("T1-F12-01", h_pass).status, Status.PASS)

        # Regression: legacy split log label still present
        h_fail = _StatefulMockAdb(self.cfg)
        h_fail.settings_extra_nodes = (
            '<node class="android.widget.TextView" text="查看器调试日志" bounds="[48,1400][420,1450]" enabled="true" />'
        )
        self.assertEqual(self._run_with_harness("T1-F12-01", h_fail).status, Status.FAIL)

        # Regression: T1-F12-05 missing "保存" in Settings XML returns Status.FAIL (not Status.ERROR)
        h_missing_save = _StatefulMockAdb(self.cfg)
        h_missing_save.settings_include_save = False
        h_missing_save.settings_extra_nodes = (
            '<node class="android.widget.TextView" text="一键生成全部缩略图" clickable="true" enabled="true" bounds="[48,1400][460,1460]" />'
        )
        res_missing_save = self._run_with_harness("T1-F12-05", h_missing_save)
        self.assertEqual(res_missing_save.status, Status.FAIL, res_missing_save.summary)
        self.assertIn("保存", res_missing_save.summary)

    def test_f13_timeline_delete_animation_pass_and_hard_cut_fail(self) -> None:
        h_pass = _StatefulMockAdb(self.cfg)
        h_pass.logcat_text = (
            "[Anim] timeline_delete start removed=1 cols=4\n"
            "[Anim] timeline_delete items_shifted moved=3\n"
            "[Anim] timeline_delete finish reason=completed\n"
        )
        self.assertEqual(self._run_with_harness("T1-F13-01", h_pass).status, Status.PASS)

        # Regression: hard-cut frames without intermediate animation frames
        h_fail = _StatefulMockAdb(self.cfg)
        h_fail.hard_cut_delete = True
        h_fail.logcat_text = "[Anim] timeline_delete start\n"
        self.assertEqual(self._run_with_harness("T1-F13-01", h_fail).status, Status.FAIL)

        # Tier 2 F13: reduceEffects=ON smooth transition
        h_t2_pass = _StatefulMockAdb(self.cfg)
        h_t2_pass.logcat_text = (
            "[Anim] timeline_delete start reduceMotion=true durationMs=150\n"
            "[Anim] timeline_delete finish reason=completed\n"
        )
        self.assertEqual(self._run_with_harness("T2-F13-04", h_t2_pass).status, Status.PASS)

        h_t2_fail = _StatefulMockAdb(self.cfg)
        h_t2_fail.hard_cut_delete = True
        h_t2_fail.logcat_text = "reduceMotion=true durationMs=150\n"
        self.assertEqual(self._run_with_harness("T2-F13-04", h_t2_fail).status, Status.FAIL)

    # --- R5: F14 ---

    def test_f14_low_end_perf_and_no_rgb565_pass_and_regression_fail(self) -> None:
        h_pass = _StatefulMockAdb(self.cfg)
        h_pass.logcat_text = "[Perf] first content frame in 880 ms\n"
        self.assertEqual(self._run_with_harness("T1-F14-01", h_pass, low_end=True).status, Status.PASS)

        # Regression: cold start latency > 2500ms budget
        h_slow = _StatefulMockAdb(self.cfg)
        h_slow.logcat_text = "[Perf] first content frame in 4100 ms\n"
        self.assertEqual(self._run_with_harness("T1-F14-01", h_slow, low_end=True).status, Status.FAIL)

        # R5 quality-preservation: ARGB_8888 passes, silent RGB_565 downgrade fails
        h_q_pass = _StatefulMockAdb(self.cfg)
        h_q_pass.meta_xml = _metadata_sheet_xml(
            {"格式": "WebP", "输出格式": "ARGB_8888 (8 bit)", "解码方式": "硬件解码", "解码耗时": "11ms"}
        )
        self.assertEqual(self._run_with_harness("T1-F14-04", h_q_pass, low_end=True).status, Status.PASS)

        h_q_fail = _StatefulMockAdb(self.cfg)
        h_q_fail.meta_xml = _metadata_sheet_xml(
            {"格式": "WebP", "输出格式": "RGB_565", "解码方式": "硬件解码", "解码耗时": "9ms"}
        )
        self.assertEqual(self._run_with_harness("T1-F14-04", h_q_fail, low_end=True).status, Status.FAIL)

    # --- R6: F15 ---

    def test_f15_ico_and_corrupt_matrix_pass_and_crash_fail(self) -> None:
        h_pass = _StatefulMockAdb(self.cfg)
        h_pass.meta_xml = _metadata_sheet_xml({"格式": "ICO", "解码方式": "软件解码", "解码耗时": "8ms"})
        self.assertEqual(self._run_with_harness("T1-F15-02", h_pass).status, Status.PASS)

        # Regression: process crash
        h_crash = _StatefulMockAdb(self.cfg)
        h_crash.alive = False
        self.assertEqual(self._run_with_harness("T1-F15-02", h_crash).status, Status.FAIL)

        # Tier 2 F15: 7-format 0-byte matrix graceful error card
        h_mat_pass = _StatefulMockAdb(self.cfg)
        h_mat_pass.viewer_xml = _viewer_xml(error_card=True)
        self.assertEqual(self._run_with_harness("T2-F15-01", h_mat_pass).status, Status.PASS)

        h_mat_fail = _StatefulMockAdb(self.cfg)
        h_mat_fail.viewer_xml = _viewer_xml(error_card=True)
        h_mat_fail.logcat_text = "OutOfMemoryError\n"
        self.assertEqual(self._run_with_harness("T2-F15-01", h_mat_fail).status, Status.FAIL)


if __name__ == "__main__":
    unittest.main()
