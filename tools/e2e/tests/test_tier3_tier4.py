"""Offline unit, CLI, and stateful Mock-ADB verification tests for Tier 3 & Tier 4."""

from __future__ import annotations

import importlib
import json
import re
import subprocess
import sys
import tempfile
import unittest
from dataclasses import replace
from pathlib import Path
from typing import Any, Callable
from unittest import mock

from lxml import etree
from PIL import Image, ImageDraw

_E2E_ROOT = Path(__file__).resolve().parents[1]
if str(_E2E_ROOT) not in sys.path:
    sys.path.insert(0, str(_E2E_ROOT))

from agallary_e2e.adb_driver import AdbDriver, UiNode
from agallary_e2e.config import E2EConfig
from agallary_e2e.fixtures import FixtureManager, validate_raw_manifest
from agallary_e2e.image_probe import ImageProbe
from agallary_e2e.models import FeatureId, RunContext, Status, TestCase, Tier
from agallary_e2e.registry import discover_cases, filter_cases, get_registered_cases


def _discover_all_cases() -> list[TestCase]:
    cases = discover_cases("agallary_e2e.cases")
    if not cases:
        for name, mod in list(sys.modules.items()):
            if name.startswith("agallary_e2e.cases.") and mod is not None:
                importlib.reload(mod)
        cases = get_registered_cases()
    return cases


class FakeAdbDriver(AdbDriver):
    """Stateful in-memory mock ADB driver exercising real XML parsing and ImageProbe logic."""

    def __init__(self, config: E2EConfig) -> None:
        super().__init__(config, serial="mock-emulator")
        self.app_running = False
        self.screen = "stopped"
        self.current_file = "01-jxl-still.jxl"
        self.pushed_media: dict[str, str] = {}  # media_id -> filename
        self.next_media_id = 100
        self.logcat_buf: list[str] = []
        self.internal_log_lines: list[str] = []
        self.internal_log_calls: list[str] = []
        self.debug_log_on = False
        self.hdr_on = True
        self.loop_on = True
        self.anim_paused = False
        self.deleted_count = 0
        self.settings_scroll_idx = 0
        self.viewer_pan_x = 0
        self.viewer_rot = 0

        # Fault-injection knobs for negative regression tests
        self.inject_forbidden_badge: str | None = None
        self.inject_speed_menu: bool = False
        self.omit_decode_method: bool = False
        self.inject_fullscan_switch: bool = False
        self.inject_fullscan_scroll_page: int | None = None
        self.delete_mode: str = "smooth"  # "smooth" | "hard_cut" | "oscillating"
        self.crash_on_file: str | None = None
        self.crashed: bool = False
        self.override_jxl_config: str | None = None
        self.override_file_configs: dict[str, str] = {}
        self.inject_second_decode_line: dict[str, str] = {}
        self.override_avif_hdr_meta: str | None = None
        self.inject_tiling_on_file: dict[str, str] = {}
        self.viewer_back_to_launcher: bool = False
        self.bench_installed: bool = True
        self.inject_jank_gfx: bool = False
        self.omit_thumb_prebuild: bool = False
        self.mediastore_count: int = 12_500
        self.cores: int = 2
        self.mem_total_kb: int = 1_572_864

    def _emit_log(self, line: str) -> None:
        self.logcat_buf.append(line)
        self.internal_log_lines.append(line)

    def shell(self, *args: str, timeout: float = 30.0, check: bool = True) -> str:
        cmd = " ".join(args)
        if args and args[0] == "nproc":
            return str(self.cores)
        if cmd == "cat /proc/meminfo":
            return f"MemTotal:        {self.mem_total_kb} kB\nMemFree:         256000 kB\n"
        if args[:2] == ("pm", "path"):
            if args[2] == self.config.bench_pkg and not self.bench_installed:
                return ""
            return f"package:/data/app/{args[2]}/base.apk"
        if "content query" in cmd and "--projection _id" in cmd:
            return "\n".join(f"Row: {i} _id={i + 1}" for i in range(self.mediastore_count))
        if "ls -s /sdcard/Download/Gallary_log_" in cmd:
            return "4096 /sdcard/Download/Gallary_log_20261126.txt"
        return "ok"

    def _run(self, args, *, timeout=30.0, check=True, binary=False, use_serial=True):
        return subprocess.CompletedProcess(["adb", *args], 0, stdout="" if not binary else b"", stderr="" if not binary else b"")

    def grant_all_permissions(self, pkg: str) -> None:
        return None

    def clear_app_data(self, pkg: str) -> None:
        self.crashed = False
        self.app_running = False
        self.screen = "stopped"
        self.settings_scroll_idx = 0
        self.internal_log_lines.clear()

    def force_stop(self, pkg: str) -> None:
        self.app_running = False
        self.screen = "stopped"

    def launch_app(self, pkg: str, activity: str | None = None, wait: bool = True) -> str:
        # Realistic singleTop semantics: preserve existing screen when process is already active
        if not self.app_running or self.screen in ("stopped", "launcher"):
            self.screen = "home"
            self.app_running = True
        if pkg == self.config.bench_pkg and self.screen == "home":
            self._emit_log("[Index] first content frame +620ms since process start (total=12500)")
        return "Status: ok"

    def push_and_scan_media(
        self, local_path: Path | str, remote_dir: str | None = None, wait_s: float = 5.0
    ) -> tuple[str, str | None]:
        name = Path(local_path).name
        mid = str(self.next_media_id)
        self.next_media_id += 1
        self.pushed_media[mid] = name
        target = f"{(remote_dir or self.config.remote_media_dir).rstrip('/')}/{name}"
        return (target, f"content://media/external/images/media/{mid}")

    def open_via_action_view(
        self, pkg: str, uri_or_path: str, mime: str = "image/*", activity: str | None = None
    ) -> str:
        fname = uri_or_path
        if uri_or_path.startswith("content://"):
            mid = uri_or_path.rsplit("/", 1)[-1]
            fname = self.pushed_media.get(mid, uri_or_path)
        elif "/" in uri_or_path:
            fname = uri_or_path.rsplit("/", 1)[-1]
        self.current_file = fname
        self.anim_paused = False
        self.viewer_pan_x = 0
        self.viewer_rot = 0
        self.app_running = True
        if self.crash_on_file and self.crash_on_file == fname:
            self.crashed = True
            self._emit_log(f"FATAL EXCEPTION: main on {fname}")
        self.screen = "viewer"

        is_corrupt = fname.startswith("corrupt_") or "broken" in fname
        tile_fault = self.inject_tiling_on_file.get(fname)
        is_tiled = ("50MP" in fname) or ("5000x5000" in fname) or ("7000x512" in fname)
        cfg_override = self.override_file_configs.get(fname) or (
            self.override_jxl_config if fname == "01-jxl-still.jxl" else None
        )

        if is_corrupt:
            self._emit_log(f"[Viewer] decode failed for {fname}")
        elif tile_fault == "attach":
            self._emit_log(f"[Tile] attach src=3072x4096 name={fname}")
            if "实况" in fname:
                self._emit_log("实况照片：检测到内嵌视频 262144 字节")
            cfg_name = cfg_override or "ARGB_8888"
            self._emit_log(f"查看解码成功：3072×4096，配置={cfg_name}，源位深=8bit，通道=region，回退=none，耗时=25ms")
        elif tile_fault == "open":
            self._emit_log(f"[Tile] open region decoder name={fname}")
            if "实况" in fname:
                self._emit_log("实况照片：检测到内嵌视频 262144 字节")
            cfg_name = cfg_override or "ARGB_8888"
            self._emit_log(f"查看解码成功：3072×4096，配置={cfg_name}，源位深=8bit，通道=region，回退=none，耗时=25ms")
        elif tile_fault == "tiled=true":
            self._emit_log(f"[Viewer] fast-gate format=JPEG tiled=true name={fname}")
            if "实况" in fname:
                self._emit_log("实况照片：检测到内嵌视频 262144 字节")
            cfg_name = cfg_override or "ARGB_8888"
            self._emit_log(f"查看解码成功：3072×4096，配置={cfg_name}，源位深=8bit，通道=region，回退=none，耗时=25ms")
        elif tile_fault == "skip" or (not is_tiled):
            self._emit_log(f"[Tile] skip src=1080x1080 reason=below_threshold name={fname}")
            if "实况" in fname:
                self._emit_log("实况照片：检测到内嵌视频 262144 字节")
            cfg_name = cfg_override or ("RGBA_F16" if "-hdr" in fname else "ARGB_8888")
            self._emit_log(f"查看解码成功：1080×1080，配置={cfg_name}，源位深=8bit，通道=bitmap，回退=none，耗时=14ms")
        else:
            self._emit_log(f"[Viewer] fast-gate format=JPEG tiled=true name={fname}")
            cfg_name = cfg_override or "ARGB_8888"
            self._emit_log(f"查看解码成功：8192×6144，配置={cfg_name}，源位深=8bit，通道=region，回退=none，耗时=45ms")
        if fname in self.inject_second_decode_line:
            self._emit_log(self.inject_second_decode_line[fname])
        return "Status: ok"

    def is_process_alive(self, pkg: str) -> bool:
        return self.app_running and not self.crashed

    def clear_logcat(self) -> None:
        self.logcat_buf.clear()

    def read_logcat(self, tag: str = "Agallary", clear: bool = False) -> str:
        out = "\n".join(self.logcat_buf)
        if clear:
            self.logcat_buf.clear()
        return out

    def read_internal_log(
        self, pkg: str, rel_path: str = "files/log/agallary.log", include_rolled: bool = True
    ) -> str:
        self.internal_log_calls.append(pkg)
        return "\n".join(self.internal_log_lines) + ("\n" if self.internal_log_lines else "")

    def get_window_color_mode(self, pkg: str) -> int:
        if self.hdr_on and ("-hdr" in self.current_file or self.current_file == "polyglot_avif_as.jpg"):
            return 2
        return 0

    def reset_gfxinfo(self, pkg: str) -> None:
        return None

    def get_gfxinfo_framestats(self, pkg: str) -> str:
        header = (
            "---PROFILEDATA---\n"
            "Flags,IntendedVsync,Vsync,OldestInputEvent,NewestInputEvent,"
            "HandleInputStart,AnimationStart,PerformTraversalsStart,DrawStart,"
            "SyncQueued,SyncStart,IssueDrawCommandsStart,SwapBuffers,FrameCompleted\n"
        )
        rows = []
        # Include an INT64_MAX sub-stage on row 0 to test Caveat #2 sanitization!
        frame_dur_ns = 40_000_000 if self.inject_jank_gfx else 9_000_000
        for i in range(40):
            base = (i + 1) * 1_000_000_000
            h_in = base + 500_000
            anim = base + 1_000_000 if i > 0 else 9_223_372_036_854_775_807
            trav = base + 1_500_000
            draw = base + 2_500_000
            sync_q = base + 5_000_000
            sync_s = base + 5_500_000
            issue = base + 6_500_000
            swap = base + 7_500_000
            comp = base + frame_dur_ns
            rows.append(f"0,{base},{base+100000},0,0,{h_in},{anim},{trav},{draw},{sync_q},{sync_s},{issue},{swap},{comp}")
        return header + "\n".join(rows) + "\n---PROFILEDATA---\n"

    def get_meminfo(self, pkg: str) -> dict[str, int]:
        return {
            "total_pss_kb": 195_000,
            "total_rss_kb": 260_000,
            "java_heap_kb": 32_000,
            "native_heap_kb": 80_000,
            "graphics_kb": 42_000,
        }

    def tap_node(self, node: UiNode) -> tuple[int, int]:
        t = node.text
        d = node.content_desc
        if d == "更多":
            self.screen = "home_menu" if self.screen == "home" else "viewer_menu"
        elif t == "设置":
            self.screen = "settings"
            self.settings_scroll_idx = 0
        elif t == "查看扫描补充":
            self.screen = "scan_extras"
            self._emit_log("[ScanExtras] 进入扫描补充页")
        elif t == "立即重新扫描":
            self._emit_log("[Scan] full rescan done")
        elif t == "保存" and self.screen == "settings":
            self._emit_log("[Log] 保存运行日志到 Download -> Gallary_log_20261126.txt")
        elif t == "分享" or d == "分享":
            self.screen = "share_chooser"
        elif t == "一键生成全部缩略图":
            self.screen = "prebuild_done"
        elif t == "完成":
            self.screen = "settings"
        elif d in ("更多信息", "详细信息"):
            self.screen = "metadata_sheet"
        elif d == "暂停动图":
            self.anim_paused = True
        elif d in ("播放动图", "播放动态照片"):
            self.anim_paused = False
        elif t == "重新解码":
            self.screen = "viewer"
        elif t == "删除" and self.screen == "select_mode":
            self.screen = "app_delete_dialog"
        elif t == "删除" and self.screen == "app_delete_dialog":
            self.screen = "sys_trash_dialog"
        elif t in ("允许", "移至回收站", "Allow") and self.screen == "sys_trash_dialog":
            self.deleted_count += 1
            self.screen = "home"
            for ln in (
                "[Anim] timeline_delete start",
                "[Anim] timeline_delete items_shifted moved=3 wrapped=0 entered=1 deletedVis=0",
                "[Anim] timeline_delete finish reason=completed elapsedMs=240 frames=12",
                "[Delete] 确认删除 count=1",
            ):
                self._emit_log(ln)
        elif d == "HDR 显示" or t == "HDR 显示":
            self.hdr_on = not self.hdr_on
        elif d == "实况照片循环播放" or t == "实况照片循环播放":
            self.loop_on = not self.loop_on
        elif d == "调试日志" or t == "调试日志":
            self.debug_log_on = not self.debug_log_on
        elif d == "旋转 90°":
            self.viewer_rot = (self.viewer_rot + 1) % 4
        return node.center

    def tap_xy(self, x: int, y: int) -> None:
        return None

    def swipe(self, x1: int, y1: int, x2: int, y2: int, duration_ms: int = 300) -> None:
        if self.screen == "settings":
            if y2 < y1:
                self.settings_scroll_idx = min(3, self.settings_scroll_idx + 1)
            elif y2 > y1:
                self.settings_scroll_idx = max(0, self.settings_scroll_idx - 1)
        elif self.screen == "viewer":
            self.viewer_pan_x += (x2 - x1) // 3

    def long_press(self, x: int, y: int, duration_ms: int = 800) -> None:
        if self.screen == "home":
            self.screen = "select_mode"

    def press_back(self) -> None:
        if self.screen in ("viewer_menu", "metadata_sheet", "share_chooser"):
            self.screen = "viewer"
        elif self.screen == "scan_extras":
            self.screen = "settings"
        elif self.screen in ("settings", "home_menu"):
            self.screen = "home"
        elif self.screen == "viewer":
            self.screen = "launcher" if self.viewer_back_to_launcher else "home"

    def capture_screenshot(self, out_path: Path | str) -> Path:
        dest = Path(out_path)
        dest.parent.mkdir(parents=True, exist_ok=True)
        im = Image.new("RGB", (1080, 2400), (24, 24, 24))
        draw = ImageDraw.Draw(im)
        if self.screen == "home":
            # Timeline row [0, 320][1080, 680] with 3 distinct color slots
            colors_base = [(220, 40, 40), (40, 200, 40), (40, 40, 220), (230, 220, 40), (210, 40, 210)]
            shift = self.deleted_count
            for col in range(3):
                c = colors_base[(col + shift) % len(colors_base)]
                draw.rectangle([col * 360 + 4, 324, (col + 1) * 360 - 4, 676], fill=c)
        else:
            # Non-blank viewer image with contrasting shapes (reflects pan/rotate state)
            ox = self.viewer_pan_x
            if self.viewer_rot % 2 == 0:
                draw.rectangle([120 + ox, 500, 960 + ox, 1800], fill=(70, 140, 210))
                draw.ellipse([300 + ox, 800, 780 + ox, 1400], fill=(230, 180, 50))
            else:
                draw.rectangle([200 + ox, 700, 880 + ox, 1600], fill=(210, 140, 70))
                draw.ellipse([360 + ox, 900, 720 + ox, 1300], fill=(50, 180, 230))
        im.save(dest, format="PNG")
        return dest

    def record_video_frames(
        self,
        duration_s: float,
        out_dir: Path | str,
        fps: int = 30,
        trigger_fn: Callable[[], None] | None = None,
    ) -> list[Path]:
        target = Path(out_dir)
        target.mkdir(parents=True, exist_ok=True)
        is_delete_rec = self.screen == "sys_trash_dialog"
        before_im = Image.new("RGB", (1080, 2400), (24, 24, 24))
        bd = ImageDraw.Draw(before_im)
        colors_base = [(220, 40, 40), (40, 200, 40), (40, 40, 220), (230, 220, 40), (210, 40, 210)]
        for col in range(3):
            bd.rectangle([col * 360 + 4, 324, (col + 1) * 360 - 4, 676], fill=colors_base[(col + self.deleted_count) % len(colors_base)])

        if trigger_fn is not None:
            trigger_fn()

        frames: list[Path] = []
        if is_delete_rec:
            after_im = Image.new("RGB", (1080, 2400), (24, 24, 24))
            ad = ImageDraw.Draw(after_im)
            for col in range(3):
                ad.rectangle([col * 360 + 4, 324, (col + 1) * 360 - 4, 676], fill=colors_base[(col + self.deleted_count) % len(colors_base)])

            if self.delete_mode == "hard_cut":
                seq = [before_im, before_im, after_im, after_im]
            elif self.delete_mode == "oscillating":
                # Passes naive monotonic tail if unchecked, fails Caveat #1 post-check
                seq = [
                    before_im,
                    Image.blend(before_im, after_im, 0.8),
                    Image.blend(before_im, after_im, 0.2),
                    Image.blend(before_im, after_im, 0.4),
                    Image.blend(before_im, after_im, 0.6),
                    Image.blend(before_im, after_im, 0.9),
                    after_im,
                ]
            else:
                seq = [Image.blend(before_im, after_im, a) for a in (0.0, 0.15, 0.35, 0.55, 0.75, 0.9, 1.0)]
            for idx, im in enumerate(seq):
                p = target / f"frame_{idx+1:04d}.png"
                im.save(p, format="PNG")
                frames.append(p)
            return frames

        # Animated / Motion Photo frames
        for idx in range(5):
            im = Image.new("RGB", (1080, 2400), (20, 20, 20))
            d = ImageDraw.Draw(im)
            x = 180 + idx * 110
            d.rectangle([x, 800, x + 260, 1400], fill=(240, 190, 40))
            p = target / f"frame_{idx+1:04d}.png"
            im.save(p, format="PNG")
            frames.append(p)
        return frames

    def _infer_format(self) -> str:
        low = self.current_file.lower()
        if "polyglot_avif" in low:
            return "AVIF"
        if "polyglot_png" in low:
            return "PNG"
        for ext, fmt in (
            (".jxl", "JXL"),
            (".webp", "WEBP"),
            (".avif", "AVIF"),
            (".heic", "HEIC"),
            (".svg", "SVG"),
            (".bmp", "BMP"),
            (".ico", "ICO"),
            (".tif", "TIFF"),
            (".dng", "DNG"),
            (".cr2", "CR2"),
            (".nef", "NEF"),
            (".arw", "ARW"),
            (".cr3", "CR3"),
            (".raf", "RAF"),
            (".orf", "ORF"),
            (".rw2", "RW2"),
            (".pef", "PEF"),
        ):
            if low.endswith(ext):
                return fmt
        return "JPEG"

    def dump_ui_xml(self, retry: int = 1) -> etree._Element:
        if self.screen in ("stopped", "launcher"):
            return etree.fromstring(
                '<hierarchy rotation="0"><node class="android.widget.FrameLayout" bounds="[0,0][1080,2400]" /></hierarchy>'.encode(
                    "utf-8"
                )
            )

        if self.screen == "home":
            xml_str = """
            <hierarchy rotation="0">
              <node class="android.widget.FrameLayout" bounds="[0,0][1080,2400]">
                <node class="android.widget.TextView" text="时间轴" bounds="[40,140][220,210]" clickable="true" />
                <node class="android.widget.TextView" text="媒体库" bounds="[240,140][420,210]" clickable="true" />
                <node class="android.view.View" content-desc="更多" bounds="[940,130][1060,230]" clickable="true" />
                <node class="android.view.View" content-desc="timeline-row-0" bounds="[0,320][1080,680]" />
              </node>
            </hierarchy>"""
            return etree.fromstring(xml_str.encode("utf-8"))

        if self.screen == "home_menu":
            xml_str = """
            <hierarchy rotation="0">
              <node class="android.widget.FrameLayout" bounds="[0,0][1080,2400]" />
              <node class="android.widget.PopupWindow" bounds="[600,220][1040,560]">
                <node class="android.widget.TextView" text="设置" bounds="[630,310][960,380]" clickable="true" />
              </node>
            </hierarchy>"""
            return etree.fromstring(xml_str.encode("utf-8"))

        if self.screen == "settings":
            show_fullscan = self.inject_fullscan_switch or (
                self.inject_fullscan_scroll_page is not None
                and self.settings_scroll_idx == self.inject_fullscan_scroll_page
            )
            fullscan = (
                '<node class="android.widget.TextView" text="全盘扫描" bounds="[48,480][400,540]" />'
                if show_fullscan
                else ""
            )
            prebuild_node = (
                ""
                if self.omit_thumb_prebuild
                else '<node class="android.widget.TextView" text="一键生成全部缩略图" bounds="[48,580][600,650]" clickable="true" />'
            )
            xml_str = f"""
            <hierarchy rotation="0">
              <node class="android.widget.FrameLayout" bounds="[0,0][1080,2400]">
                <node class="android.widget.TextView" text="设置" bounds="[140,140][400,220]" />
                {fullscan}
                <node class="android.widget.TextView" text="立即重新扫描" bounds="[48,320][500,390]" clickable="true" />
                <node class="android.widget.TextView" text="查看扫描补充" bounds="[48,410][500,470]" clickable="true" />
                {prebuild_node}
                <node class="android.view.View" bounds="[48,680][1032,760]">
                  <node class="android.widget.TextView" text="调试日志" bounds="[48,690][400,750]" />
                  <node class="android.widget.Switch" content-desc="调试日志" checkable="true" checked="{str(self.debug_log_on).lower()}" bounds="[900,685][1020,755]" clickable="true" />
                </node>
                <node class="android.view.View" bounds="[48,790][1032,870]">
                  <node class="android.widget.TextView" text="HDR 显示" bounds="[48,800][400,860]" />
                  <node class="android.widget.Switch" content-desc="HDR 显示" checkable="true" checked="{str(self.hdr_on).lower()}" bounds="[900,795][1020,865]" clickable="true" />
                </node>
                <node class="android.view.View" bounds="[48,900][1032,980]">
                  <node class="android.widget.TextView" text="实况照片循环播放" bounds="[48,910][500,970]" />
                  <node class="android.widget.Switch" content-desc="实况照片循环播放" checkable="true" checked="{str(self.loop_on).lower()}" bounds="[900,905][1020,975]" clickable="true" />
                </node>
                <node class="android.widget.TextView" text="导出运行日志" bounds="[48,1020][400,1080]" />
                <node class="android.widget.TextView" text="保存" bounds="[640,1020][800,1080]" clickable="true" />
                <node class="android.widget.TextView" text="分享" bounds="[840,1020][1000,1080]" clickable="true" />
              </node>
            </hierarchy>"""
            return etree.fromstring(xml_str.encode("utf-8"))

        if self.screen == "scan_extras":
            return etree.fromstring(
                '<hierarchy rotation="0"><node class="android.widget.FrameLayout" bounds="[0,0][1080,2400]">'
                '<node class="android.widget.TextView" text="扫描补充" bounds="[140,140][500,220]" />'
                "</node></hierarchy>".encode("utf-8")
            )

        if self.screen == "prebuild_done":
            return etree.fromstring(
                '<hierarchy rotation="0"><node class="android.widget.FrameLayout" bounds="[0,0][1080,2400]">'
                '<node class="android.widget.TextView" text="所有缩略图已生成" bounds="[160,1000][800,1080]" />'
                '<node class="android.widget.TextView" text="完成" bounds="[640,1200][860,1280]" clickable="true" />'
                "</node></hierarchy>".encode("utf-8")
            )

        if self.screen == "select_mode":
            return etree.fromstring(
                '<hierarchy rotation="0"><node class="android.widget.FrameLayout" bounds="[0,0][1080,2400]">'
                '<node class="android.widget.TextView" text="删除" bounds="[820,2120][980,2200]" clickable="true" />'
                "</node></hierarchy>".encode("utf-8")
            )

        if self.screen == "app_delete_dialog":
            return etree.fromstring(
                '<hierarchy rotation="0"><node class="android.widget.FrameLayout" bounds="[0,0][1080,2400]">'
                '<node class="android.widget.TextView" text="删除 1 项？" bounds="[200,950][700,1030]" />'
                '<node class="android.widget.TextView" text="删除" bounds="[700,1200][900,1280]" clickable="true" />'
                "</node></hierarchy>".encode("utf-8")
            )

        if self.screen == "sys_trash_dialog":
            return etree.fromstring(
                '<hierarchy rotation="0"><node class="android.widget.FrameLayout" bounds="[0,0][1080,2400]">'
                '<node class="android.widget.TextView" text="允许" bounds="[700,1300][920,1380]" clickable="true" />'
                "</node></hierarchy>".encode("utf-8")
            )

        if self.screen == "viewer_menu":
            speed_item = (
                '<node class="android.widget.TextView" text="速度：12ms" bounds="[630,570][950,620]" />'
                if self.inject_speed_menu
                else ""
            )
            xml_str = f"""
            <hierarchy rotation="0">
              <node class="android.widget.FrameLayout" bounds="[0,0][1080,2400]" />
              <node class="android.widget.PopupWindow" bounds="[600,360][1050,700]">
                <node class="android.widget.TextView" text="另存为" bounds="[630,390][950,440]" clickable="true" />
                <node class="android.widget.TextView" text="重新解码" bounds="[630,480][950,530]" clickable="true" />
                {speed_item}
              </node>
            </hierarchy>"""
            return etree.fromstring(xml_str.encode("utf-8"))

        if self.screen == "metadata_sheet":
            fmt = self._infer_format()
            tile_fault = self.inject_tiling_on_file.get(self.current_file)
            is_tiled = (
                ("50MP" in self.current_file)
                or ("5000x5000" in self.current_file)
                or ("7000x512" in self.current_file)
                or tile_fault in ("attach", "open", "tiled=true")
            )
            decode_method = "区域切块解码" if is_tiled else "硬件解码"
            decode_row = (
                ""
                if self.omit_decode_method
                else (
                    '<node class="android.widget.TextView" text="解码方式" bounds="[48,1750][260,1800]" />'
                    f'<node class="android.widget.TextView" text="{decode_method}" bounds="[300,1750][700,1800]" />'
                )
            )
            extra_rows = ""
            if self.current_file == "09-heic-hdr.heic":
                extra_rows = (
                    '<node class="android.widget.TextView" text="色彩空间" bounds="[48,1870][260,1920]" />'
                    '<node class="android.widget.TextView" text="BT2020_PQ (Perceptual Quantizer Encoding 广色域)" bounds="[300,1870][1020,1920]" />'
                )
            elif self.current_file == "08-avif-hdr.avif":
                avif_profile = self.override_avif_hdr_meta or "High 10bit 444 16bit"
                extra_rows = (
                    '<node class="android.widget.TextView" text="分辨率" bounds="[48,1810][260,1860]" />'
                    '<node class="android.widget.TextView" text="1080×1600" bounds="[300,1810][700,1860]" />'
                    '<node class="android.widget.TextView" text="编码档次" bounds="[48,1870][260,1920]" />'
                    f'<node class="android.widget.TextView" text="{avif_profile}" bounds="[300,1870][1020,1920]" />'
                )
            elif "实况" in self.current_file:
                extra_rows = '<node class="android.widget.TextView" text="实况视频" bounds="[48,1870][260,1920]" />'

            xml_str = f"""
            <hierarchy rotation="0">
              <node class="android.widget.FrameLayout" bounds="[0,0][1080,2400]">
                <node class="android.widget.TextView" text="图片元数据" bounds="[48,1440][400,1500]" />
                <node class="android.widget.TextView" text="格式" bounds="[48,1630][260,1680]" />
                <node class="android.widget.TextView" text="{fmt}" bounds="[300,1630][600,1680]" />
                <node class="android.widget.TextView" text="解码耗时" bounds="[48,1690][260,1740]" />
                <node class="android.widget.TextView" text="18ms" bounds="[300,1690][600,1740]" />
                {decode_row}
                {extra_rows}
              </node>
            </hierarchy>"""
            return etree.fromstring(xml_str.encode("utf-8"))

        # Default: viewer screen
        is_corrupt = self.current_file.startswith("corrupt_") or "broken" in self.current_file
        if is_corrupt:
            return etree.fromstring(
                '<hierarchy rotation="0"><node class="android.widget.FrameLayout" bounds="[0,0][1080,2400]">'
                '<node class="android.widget.TextView" text="这张图解码失败了" bounds="[200,1000][880,1080]" />'
                '<node class="android.widget.TextView" text="重试" bounds="[440,1200][640,1280]" clickable="true" />'
                "</node></hierarchy>".encode("utf-8")
            )

        badges: list[str] = []
        if "-animated" in self.current_file or "实况" in self.current_file:
            badges.append('<node class="android.widget.TextView" text="动图" bounds="[40,280][130,345]" />')
        if "-hdr" in self.current_file:
            hdr_lbl = "HDR" if self.hdr_on else "HDR（已关）"
            badges.append(f'<node class="android.widget.TextView" text="{hdr_lbl}" bounds="[150,280][300,345]" />')
        if self.inject_forbidden_badge:
            badges.append(
                f'<node class="android.widget.TextView" text="{self.inject_forbidden_badge}" bounds="[320,280][520,345]" />'
            )

        extra_dock = ""
        if "实况" in self.current_file:
            extra_dock = '<node class="android.view.View" content-desc="播放动态照片" bounds="[674,2101][800,2227]" clickable="true" />'
        elif "-animated" in self.current_file:
            desc = "播放动图" if self.anim_paused or not self.loop_on else "暂停动图"
            extra_dock = f'<node class="android.view.View" content-desc="{desc}" bounds="[674,2101][800,2227]" clickable="true" />'

        xml_str = f"""
        <hierarchy rotation="0">
          <node class="android.widget.FrameLayout" bounds="[0,0][1080,2400]">
            <node class="android.view.View" content-desc="返回" bounds="[37,160][100,223]" clickable="true" />
            <node class="android.widget.TextView" text="{self.current_file}" bounds="[131,160][900,223]" />
            {"".join(badges)}
            <node class="android.view.View" content-desc="旋转 90°" bounds="[692,255][818,381]" clickable="true" />
            <node class="android.view.View" content-desc="删除" bounds="[818,255][944,381]" clickable="true" />
            <node class="android.view.View" content-desc="更多" bounds="[944,255][1070,381]" clickable="true" />
            <node class="android.view.View" content-desc="分享" bounds="[281,2101][407,2227]" clickable="true" />
            <node class="android.view.View" content-desc="添加书签" bounds="[412,2101][538,2227]" clickable="true" />
            <node class="android.view.View" content-desc="更多信息" bounds="[543,2101][669,2227]" clickable="true" />
            {extra_dock}
          </node>
        </hierarchy>"""
        return etree.fromstring(xml_str.encode("utf-8"))


class TestTier3AndTier4CoverageAndIntegrity(unittest.TestCase):
    def setUp(self) -> None:
        self.cases = _discover_all_cases()
        self.cfg = E2EConfig.default()

    def test_discovery_counts_unique_ids_and_feature_coverage(self) -> None:
        tier3 = filter_cases(self.cases, tiers=[Tier.TIER3])
        tier4 = filter_cases(self.cases, tiers=[Tier.TIER4])
        self.assertGreaterEqual(len(tier3), 15)
        self.assertGreaterEqual(len(tier4), 8)
        self.assertEqual(len(tier3), 18)
        self.assertEqual(len(tier4), 9)

        all_ids = [c.case_id for c in self.cases]
        self.assertEqual(len(all_ids), len(set(all_ids)), "Duplicate case_ids discovered")

        for c in tier3:
            self.assertRegex(c.case_id, r"^T3-\d{2}$")
            self.assertGreaterEqual(len(c.features), 2, f"{c.case_id} must be pairwise (>=2 features)")
        for c in tier4:
            self.assertRegex(c.case_id, r"^T4-SCEN-\d{2}$")

        t3_feats = {f for c in tier3 for f in c.features}
        t3_t4_feats = {f for c in (tier3 + tier4) for f in c.features}
        self.assertEqual(t3_feats, set(FeatureId))
        self.assertEqual(t3_t4_feats, set(FeatureId))

        by_id = {c.case_id: c for c in self.cases}
        self.assertTrue(by_id["T3-16"].requires_low_end)
        self.assertTrue(by_id["T3-17"].requires_low_end)
        self.assertTrue(by_id["T4-SCEN-08"].requires_low_end)

    def test_assets_manifest_fixtures_and_dry_run_all_pass(self) -> None:
        raw_res = validate_raw_manifest(self.cfg.raw_samples_dir)
        self.assertTrue(raw_res["valid"], f"RAW manifest invalid: {raw_res['errors']}")
        self.assertEqual(raw_res["count"], 15)

        sample_files = [p for p in self.cfg.samples_dir.iterdir() if p.is_file()]
        self.assertEqual(len(sample_files), 14)
        self.assertTrue((self.cfg.r12_mix_dir / "IMG_20261123_50MP_EXIF_THUMB.jpg").exists())
        self.assertTrue((self.cfg.r12_mix_dir / "IMG_20261123_TEST_RAW.dng").exists())

        fm = FixtureManager(self.cfg)
        fm.ensure_all_fixtures()
        self.assertEqual(len(fm.list_synthetic()), 45)

        probe = ImageProbe()
        with tempfile.TemporaryDirectory() as tmp:
            ctx = RunContext(
                config=self.cfg,
                adb=None,
                probe=probe,
                fixtures=fm,
                run_dir=Path(tmp),
                dry_run=True,
            )
            for tc in filter_cases(self.cases, tiers=[Tier.TIER3, Tier.TIER4]):
                res = tc.run(ctx)
                self.assertEqual(res.status, Status.PASS, f"Dry-run failed for {tc.case_id}: {res.summary}")


class TestRunnerCliTier3Tier4(unittest.TestCase):
    def test_cli_list_and_dry_run_tier3_tier4(self) -> None:
        cfg = E2EConfig.default()
        runner = str(cfg.e2e_root / "run_e2e.py")

        list_res = subprocess.run(
            [sys.executable, runner, "--list"],
            cwd=str(cfg.repo_root),
            capture_output=True,
            text=True,
            timeout=30,
        )
        self.assertEqual(list_res.returncode, 0, list_res.stderr + list_res.stdout)
        m_t3 = re.search(r"tier3:\s*(\d+)", list_res.stdout)
        m_t4 = re.search(r"tier4:\s*(\d+)", list_res.stdout)
        self.assertIsNotNone(m_t3)
        self.assertIsNotNone(m_t4)
        self.assertGreaterEqual(int(m_t3.group(1)), 15)
        self.assertGreaterEqual(int(m_t4.group(1)), 8)
        for fid in FeatureId:
            m_f = re.search(rf"\b{fid.value}:\s*(\d+)", list_res.stdout)
            self.assertIsNotNone(m_f, f"Missing {fid.value} in --list output")
            self.assertGreater(int(m_f.group(1)), 0)

        with tempfile.TemporaryDirectory() as tmp:
            dry_res = subprocess.run(
                [sys.executable, runner, "--dry-run", "--tier", "3,4", "--out-dir", tmp],
                cwd=str(cfg.repo_root),
                capture_output=True,
                text=True,
                timeout=60,
            )
            self.assertEqual(dry_res.returncode, 0, dry_res.stderr + dry_res.stdout)
            report_json = Path(tmp) / "report.json"
            report_md = Path(tmp) / "report.md"
            self.assertTrue(report_json.exists())
            self.assertTrue(report_md.exists())
            data = json.loads(report_json.read_text(encoding="utf-8"))
            self.assertEqual(data["summary"]["fail"], 0)
            self.assertEqual(data["summary"]["error"], 0)
            self.assertGreaterEqual(data["summary"]["total"], 27)


class TestMockAdbTier3AndTier4PassAndFailPaths(unittest.TestCase):
    def setUp(self) -> None:
        self.cases = _discover_all_cases()
        self.cfg = E2EConfig.default()
        self.fm = FixtureManager(self.cfg)
        self.fm.ensure_all_fixtures()
        self.probe = ImageProbe()
        self._sleep_patch = mock.patch("time.sleep", return_value=None)
        self._sleep_patch.start()

    def tearDown(self) -> None:
        self._sleep_patch.stop()

    def _run_case(self, tc, fake_adb: FakeAdbDriver, tmp_dir: Path, *, low_end: bool = False):
        ctx = RunContext(
            config=self.cfg,
            adb=fake_adb,
            probe=self.probe,
            fixtures=self.fm,
            run_dir=tmp_dir,
            dry_run=False,
            low_end=low_end,
        )
        return tc.run(ctx)

    def test_tier3_f1_dynamic_pass_and_fail_paths(self) -> None:
        f1_t3 = filter_cases(self.cases, tiers=[Tier.TIER3], features=[FeatureId.F1])
        self.assertTrue(f1_t3)
        rep = next((c for c in f1_t3 if c.case_id == "T3-01"), f1_t3[0])

        with tempfile.TemporaryDirectory() as tmp:
            adb_ok = FakeAdbDriver(self.cfg)
            res_ok = self._run_case(rep, adb_ok, Path(tmp))
            self.assertEqual(res_ok.status, Status.PASS, res_ok.summary)

            adb_bad_badge = FakeAdbDriver(self.cfg)
            adb_bad_badge.inject_forbidden_badge = "硬件解码"
            res_bad = self._run_case(rep, adb_bad_badge, Path(tmp))
            self.assertEqual(res_bad.status, Status.FAIL)
            self.assertIn("硬件解码", res_bad.summary)

            adb_bad_menu = FakeAdbDriver(self.cfg)
            adb_bad_menu.inject_speed_menu = True
            res_bad2 = self._run_case(rep, adb_bad_menu, Path(tmp))
            self.assertEqual(res_bad2.status, Status.FAIL)
            self.assertIn("速度", res_bad2.summary)

    def test_tier3_t3_13_and_t3_16_benchmark_caveats(self) -> None:
        by_id = {c.case_id: c for c in self.cases}
        with tempfile.TemporaryDirectory() as tmp:
            adb_ok = FakeAdbDriver(self.cfg)
            res13 = self._run_case(by_id["T3-13"], adb_ok, Path(tmp))
            self.assertEqual(res13.status, Status.PASS, res13.summary)

            adb_old_switch = FakeAdbDriver(self.cfg)
            adb_old_switch.inject_fullscan_switch = True
            res13_fail = self._run_case(by_id["T3-13"], adb_old_switch, Path(tmp))
            self.assertEqual(res13_fail.status, Status.FAIL)

            # T3-16 uses bench_pkg when installed -> must skip read_internal_log & sanitize INT64_MAX stage
            adb_bench = FakeAdbDriver(self.cfg)
            res16 = self._run_case(by_id["T3-16"], adb_bench, Path(tmp), low_end=True)
            self.assertEqual(res16.status, Status.PASS, res16.summary)
            self.assertNotIn(self.cfg.bench_pkg, adb_bench.internal_log_calls)
            stages = res16.details.get("gfx_stage_means_ms", {})
            # Row 0 INT64_MAX sentinel is ignored per-row; rows 1-39 yield 0.5 ms (no 1e11 pollution)
            self.assertIn("input_ms", stages)
            self.assertAlmostEqual(stages["input_ms"], 0.5, places=3)

    def test_tier4_s01_format_tour_pass_and_fail(self) -> None:
        scen = {c.case_id: c for c in self.cases}["T4-SCEN-01"]
        with tempfile.TemporaryDirectory() as tmp:
            adb_ok = FakeAdbDriver(self.cfg)
            res_ok = self._run_case(scen, adb_ok, Path(tmp))
            self.assertEqual(res_ok.status, Status.PASS, res_ok.summary)

            adb_bad_badge = FakeAdbDriver(self.cfg)
            adb_bad_badge.inject_forbidden_badge = "硬件解码"
            self.assertEqual(self._run_case(scen, adb_bad_badge, Path(tmp)).status, Status.FAIL)

            adb_no_method = FakeAdbDriver(self.cfg)
            adb_no_method.omit_decode_method = True
            self.assertEqual(self._run_case(scen, adb_no_method, Path(tmp)).status, Status.FAIL)

    def test_tier4_s05_timeline_delete_pass_hardcut_and_oscillating_fail(self) -> None:
        scen = {c.case_id: c for c in self.cases}["T4-SCEN-05"]
        with tempfile.TemporaryDirectory() as tmp:
            adb_ok = FakeAdbDriver(self.cfg)
            res_ok = self._run_case(scen, adb_ok, Path(tmp))
            self.assertEqual(res_ok.status, Status.PASS, res_ok.summary)

            adb_hard = FakeAdbDriver(self.cfg)
            adb_hard.delete_mode = "hard_cut"
            self.assertEqual(self._run_case(scen, adb_hard, Path(tmp)).status, Status.FAIL)

            adb_osc = FakeAdbDriver(self.cfg)
            adb_osc.delete_mode = "oscillating"
            res_osc = self._run_case(scen, adb_osc, Path(tmp))
            self.assertEqual(res_osc.status, Status.FAIL)

    def test_tier4_s06_corrupt_recovery_pass_and_crash_fail(self) -> None:
        scen = {c.case_id: c for c in self.cases}["T4-SCEN-06"]
        with tempfile.TemporaryDirectory() as tmp:
            adb_ok = FakeAdbDriver(self.cfg)
            res_ok = self._run_case(scen, adb_ok, Path(tmp))
            self.assertEqual(res_ok.status, Status.PASS, res_ok.summary)

            adb_crash = FakeAdbDriver(self.cfg)
            adb_crash.crash_on_file = "cr2_canon_350d_broken.cr2"
            res_fail = self._run_case(scen, adb_crash, Path(tmp))
            self.assertEqual(res_fail.status, Status.FAIL)

    def test_tier4_s08_r5_benchmark_pass_jank_fail_and_rgb565_fail(self) -> None:
        scen = {c.case_id: c for c in self.cases}["T4-SCEN-08"]
        with tempfile.TemporaryDirectory() as tmp:
            td = Path(tmp)
            adb_ok = FakeAdbDriver(self.cfg)
            res_ok = self._run_case(scen, adb_ok, td, low_end=True)
            self.assertEqual(res_ok.status, Status.PASS, res_ok.summary)
            self.assertTrue((td / "artifacts" / "r5_telemetry.json").exists())
            self.assertNotIn(self.cfg.bench_pkg, adb_ok.internal_log_calls)

            adb_jank = FakeAdbDriver(self.cfg)
            adb_jank.inject_jank_gfx = True
            res_jank = self._run_case(scen, adb_jank, td, low_end=True)
            self.assertEqual(res_jank.status, Status.FAIL)
            self.assertIn("p95_ms", res_jank.summary)

            adb_565 = FakeAdbDriver(self.cfg)
            adb_565.override_jxl_config = "RGB_565"
            res_565 = self._run_case(scen, adb_565, td, low_end=True)
            self.assertEqual(res_565.status, Status.FAIL)
            self.assertIn("RGB_565", res_565.summary)

    def test_fake_adb_singletop_and_persistent_internal_log(self) -> None:
        adb = FakeAdbDriver(self.cfg)
        adb.launch_app(self.cfg.debug_pkg)
        self.assertEqual(adb.screen, "home")
        adb.screen = "settings"
        adb.launch_app(self.cfg.debug_pkg)
        self.assertEqual(adb.screen, "settings")  # singleTop preserves active screen

        adb.open_via_action_view(self.cfg.debug_pkg, "tile_4800x4800_below.jpg")
        self.assertEqual(adb.screen, "viewer")
        adb.launch_app(self.cfg.debug_pkg)
        self.assertEqual(adb.screen, "viewer")

        adb.clear_logcat()
        self.assertEqual(adb.read_logcat(), "")
        self.assertIn("reason=below_threshold", adb.read_internal_log(self.cfg.debug_pkg))

    def test_persistent_agallary_log_carryover_t3_02_t3_16_fallback_and_t4_s03(self) -> None:
        by_id = {c.case_id: c for c in self.cases}
        with tempfile.TemporaryDirectory() as tmp:
            td = Path(tmp)

            # T3-02 must PASS even when below-threshold lines persist in files/log/agallary.log
            adb02 = FakeAdbDriver(self.cfg)
            res02 = self._run_case(by_id["T3-02"], adb02, td)
            self.assertEqual(res02.status, Status.PASS, res02.summary)
            self.assertIn("reason=below_threshold", adb02.read_internal_log(self.cfg.debug_pkg))

            # T3-16 fallback to ctx.pkg (bench_pkg absent) must PASS despite persistent below_threshold log
            adb16_fb = FakeAdbDriver(self.cfg)
            adb16_fb.bench_installed = False
            res16_fb = self._run_case(by_id["T3-16"], adb16_fb, td, low_end=True)
            self.assertEqual(res16_fb.status, Status.PASS, res16_fb.summary)

            # T3-16 FAIL paths: jank regression + 50MP unexpectedly skipping tiling
            adb16_jank = FakeAdbDriver(self.cfg)
            adb16_jank.inject_jank_gfx = True
            self.assertEqual(self._run_case(by_id["T3-16"], adb16_jank, td, low_end=True).status, Status.FAIL)

            adb16_skip = FakeAdbDriver(self.cfg)
            adb16_skip.inject_tiling_on_file = {"IMG_20261123_50MP_EXIF_THUMB.jpg": "skip"}
            res16_skip = self._run_case(by_id["T3-16"], adb16_skip, td, low_end=True)
            self.assertEqual(res16_skip.status, Status.FAIL)
            self.assertIn("50MP", res16_skip.summary)

            # T4-SCEN-03 must PASS with persistent agallary.log, and FAIL on 14-jpg实况.jpg tiling regression
            adb_s03_ok = FakeAdbDriver(self.cfg)
            res_s03_ok = self._run_case(by_id["T4-SCEN-03"], adb_s03_ok, td)
            self.assertEqual(res_s03_ok.status, Status.PASS, res_s03_ok.summary)

            for fault_mode in ("attach", "open"):
                adb_s03_bad = FakeAdbDriver(self.cfg)
                adb_s03_bad.inject_tiling_on_file = {"14-jpg实况.jpg": fault_mode}
                res_s03_bad = self._run_case(by_id["T4-SCEN-03"], adb_s03_bad, td)
                self.assertEqual(res_s03_bad.status, Status.FAIL, f"Expected FAIL for mode={fault_mode}")

    def test_singletop_renavigation_and_fullscan_below_fold(self) -> None:
        by_id = {c.case_id: c for c in self.cases}
        with tempfile.TemporaryDirectory() as tmp:
            td = Path(tmp)
            for cid in ("T3-09", "T3-13", "T4-SCEN-04", "T4-SCEN-07"):
                adb_ok = FakeAdbDriver(self.cfg)
                res_ok = self._run_case(by_id[cid], adb_ok, td)
                self.assertEqual(res_ok.status, Status.PASS, f"{cid}: {res_ok.summary}")

            # Verify force_stop + launch_app fallback when back from ACTION_VIEW viewer exits to launcher
            adb_launcher = FakeAdbDriver(self.cfg)
            adb_launcher.viewer_back_to_launcher = True
            res09_fb = self._run_case(by_id["T3-09"], adb_launcher, td)
            self.assertEqual(res09_fb.status, Status.PASS, res09_fb.summary)

            # Verify below-fold "全盘扫描" switch is caught across Settings scroll pages
            for cid in ("T3-13", "T4-SCEN-04"):
                adb_below = FakeAdbDriver(self.cfg)
                adb_below.inject_fullscan_scroll_page = 2
                res_bad = self._run_case(by_id[cid], adb_below, td)
                self.assertEqual(res_bad.status, Status.FAIL, f"{cid} missed below-fold 全盘扫描")
                self.assertIn("全盘扫描", res_bad.summary)

    def test_t4_s01_motion_tiling_and_avif_hdr_token_precision(self) -> None:
        by_id = {c.case_id: c for c in self.cases}
        with tempfile.TemporaryDirectory() as tmp:
            td = Path(tmp)
            # T4-SCEN-01 must FAIL if 14-jpg实况.jpg triggers [Tile] attach or [Tile] open
            for mode in ("attach", "open"):
                adb_tile = FakeAdbDriver(self.cfg)
                adb_tile.inject_tiling_on_file = {"14-jpg实况.jpg": mode}
                res_bad = self._run_case(by_id["T4-SCEN-01"], adb_tile, td)
                self.assertEqual(res_bad.status, Status.FAIL, f"T4-SCEN-01 false-PASS on mode={mode}")

            # T4-SCEN-01 and T4-SCEN-07 must FAIL when AVIF HDR lacks 10bit/16bit despite 1080x1600 resolution
            for cid in ("T4-SCEN-01", "T4-SCEN-07"):
                adb_hdr = FakeAdbDriver(self.cfg)
                adb_hdr.override_avif_hdr_meta = "High 444"
                res_hdr = self._run_case(by_id[cid], adb_hdr, td)
                self.assertEqual(res_hdr.status, Status.FAIL, f"{cid} false-PASS on 1080x1600 collision")
                self.assertTrue("10bit" in res_hdr.summary or "16bit" in res_hdr.summary, res_hdr.summary)

    def test_t4_s06_omit_decode_method_and_t4_s08_50mp_rgb565_fail(self) -> None:
        by_id = {c.case_id: c for c in self.cases}
        with tempfile.TemporaryDirectory() as tmp:
            td = Path(tmp)
            adb_s06 = FakeAdbDriver(self.cfg)
            adb_s06.omit_decode_method = True
            res_s06 = self._run_case(by_id["T4-SCEN-06"], adb_s06, td)
            self.assertEqual(res_s06.status, Status.FAIL)
            self.assertIn("解码方式", res_s06.summary)

            # Single-line RGB_565 on 50MP
            adb_50mp = FakeAdbDriver(self.cfg)
            adb_50mp.override_file_configs = {"IMG_20261123_50MP_EXIF_THUMB.jpg": "RGB_565"}
            res_50mp = self._run_case(by_id["T4-SCEN-08"], adb_50mp, td, low_end=True)
            self.assertEqual(res_50mp.status, Status.FAIL)
            self.assertIn("RGB_565", res_50mp.summary)

            # Second-line RGB_565 on 50MP (verifies finditer across all matches)
            adb_50mp_2 = FakeAdbDriver(self.cfg)
            adb_50mp_2.inject_second_decode_line = {
                "IMG_20261123_50MP_EXIF_THUMB.jpg": "查看解码成功：4096×3072，配置=RGB_565，通道=region，耗时=12ms"
            }
            res_50mp_2 = self._run_case(by_id["T4-SCEN-08"], adb_50mp_2, td, low_end=True)
            self.assertEqual(res_50mp_2.status, Status.FAIL)
            self.assertIn("RGB_565", res_50mp_2.summary)

    def test_dry_run_missing_base_asset_returns_fail_not_exception(self) -> None:
        by_id = {c.case_id: c for c in self.cases}
        with tempfile.TemporaryDirectory() as tmp:
            td = Path(tmp)
            empty_samples = td / "samples"
            empty_mix = td / "r12_mix"
            empty_raw = td / "raw_samples"
            empty_fixtures = td / "fixtures"
            empty_samples.mkdir()
            empty_mix.mkdir()
            empty_raw.mkdir()
            empty_fixtures.mkdir()

            broken_cfg = replace(
                self.cfg,
                samples_dir=empty_samples,
                r12_mix_dir=empty_mix,
                raw_samples_dir=empty_raw,
                fixtures_dir=empty_fixtures,
            )
            ctx = RunContext(
                config=broken_cfg,
                adb=None,
                probe=self.probe,
                fixtures=FixtureManager(broken_cfg),
                run_dir=td / "run",
                dry_run=True,
            )
            for tc in filter_cases(self.cases, tiers=[Tier.TIER3, Tier.TIER4]):
                res = tc.run(ctx)
                self.assertEqual(res.status, Status.FAIL, f"{tc.case_id} expected Status.FAIL on missing base assets/manifest")
                self.assertIn("dry-run FAIL", res.summary)

    def test_bug2_hardware_badge_and_bug3_t3_16_missing_prebuild_return_fail(self) -> None:
        by_id = {c.case_id: c for c in self.cases}
        with tempfile.TemporaryDirectory() as tmp:
            td = Path(tmp)

            # BUG-2: "hardware解码" top-left badge must return Status.FAIL in Tier 3 and Tier 4
            for cid in ("T3-01", "T4-SCEN-01"):
                adb_hw = FakeAdbDriver(self.cfg)
                adb_hw.inject_forbidden_badge = "hardware解码"
                res_hw = self._run_case(by_id[cid], adb_hw, td)
                self.assertEqual(res_hw.status, Status.FAIL, f"{cid} should FAIL on 'hardware解码' badge")

            # BUG-3: Missing '一键生成全部缩略图' in T3-16 must return Status.FAIL (not Status.ERROR / AssertionError)
            adb_no_pre = FakeAdbDriver(self.cfg)
            adb_no_pre.omit_thumb_prebuild = True
            res_no_pre = self._run_case(by_id["T3-16"], adb_no_pre, td, low_end=True)
            self.assertEqual(res_no_pre.status, Status.FAIL, f"Expected Status.FAIL, got {res_no_pre}")
            self.assertIn("一键生成全部缩略图", res_no_pre.summary)


if __name__ == "__main__":
    unittest.main()
