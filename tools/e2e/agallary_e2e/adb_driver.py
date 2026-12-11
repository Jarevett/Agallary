"""Real subprocess-backed ADB, Emulator, UIAutomator, and FFmpeg driver."""

from __future__ import annotations

import math
import os
import re
import signal
import subprocess
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Callable, Sequence

from lxml import etree

from .config import AvdProfile, E2EConfig

_BOUNDS_RE = re.compile(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]")
_MEDIA_ROW_ID_RE = re.compile(r"\b_id=(\d+)\b")


class AdbError(RuntimeError):
    """Raised when an ADB/emulator/ffmpeg operation fails."""


@dataclass
class UiNode:
    """Parsed UIAutomator XML node."""

    element: etree._Element | None
    text: str
    content_desc: str
    class_name: str
    resource_id: str
    clickable: bool
    enabled: bool
    bounds: tuple[int, int, int, int]

    @property
    def center(self) -> tuple[int, int]:
        x1, y1, x2, y2 = self.bounds
        return ((x1 + x2) // 2, (y1 + y2) // 2)

    @property
    def width(self) -> int:
        return max(0, self.bounds[2] - self.bounds[0])

    @property
    def height(self) -> int:
        return max(0, self.bounds[3] - self.bounds[1])


def parse_bounds(bounds_str: str) -> tuple[int, int, int, int]:
    m = _BOUNDS_RE.search(bounds_str or "")
    if not m:
        return (0, 0, 0, 0)
    return (int(m.group(1)), int(m.group(2)), int(m.group(3)), int(m.group(4)))


def _element_to_ui_node(el: etree._Element) -> UiNode:
    attrib = el.attrib
    return UiNode(
        element=el,
        text=attrib.get("text", ""),
        content_desc=attrib.get("content-desc", ""),
        class_name=attrib.get("class", ""),
        resource_id=attrib.get("resource-id", ""),
        clickable=attrib.get("clickable", "false").lower() == "true",
        enabled=attrib.get("enabled", "true").lower() == "true",
        bounds=parse_bounds(attrib.get("bounds", "")),
    )


class AdbDriver:
    """Subprocess wrapper around adb, emulator, and ffmpeg."""

    def __init__(self, config: E2EConfig, serial: str | None = None) -> None:
        self.config = config
        self.serial = serial

    def _base_cmd(self) -> list[str]:
        cmd = [self.config.adb_path]
        if self.serial:
            cmd.extend(["-s", self.serial])
        return cmd

    def _run(
        self,
        args: Sequence[str],
        *,
        timeout: float = 30.0,
        check: bool = True,
        binary: bool = False,
        use_serial: bool = True,
    ) -> subprocess.CompletedProcess:
        cmd = ([self.config.adb_path, "-s", self.serial] if (use_serial and self.serial) else [self.config.adb_path]) + list(args)
        res = subprocess.run(
            cmd,
            capture_output=True,
            timeout=timeout,
            text=not binary,
            encoding=None if binary else "utf-8",
            errors=None if binary else "replace",
        )
        if check and res.returncode != 0:
            stderr = res.stderr if isinstance(res.stderr, str) else res.stderr.decode("utf-8", "replace")
            stdout = res.stdout if isinstance(res.stdout, str) else res.stdout.decode("utf-8", "replace")
            raise AdbError(f"Command {' '.join(cmd)} failed (rc={res.returncode}): {stderr or stdout}")
        return res

    def shell(self, *args: str, timeout: float = 30.0, check: bool = True) -> str:
        res = self._run(["shell", *args], timeout=timeout, check=check)
        return res.stdout

    def ensure_device(self, timeout_s: float = 15.0) -> str:
        deadline = time.monotonic() + timeout_s
        while True:
            res = self._run(["devices"], timeout=10.0, check=True, use_serial=False)
            ready: list[str] = []
            for line in res.stdout.splitlines():
                parts = line.strip().split()
                if len(parts) >= 2 and parts[1] == "device":
                    ready.append(parts[0])
            if self.serial:
                if self.serial in ready:
                    return self.serial
            elif ready:
                self.serial = ready[0]
                return self.serial
            if time.monotonic() >= deadline:
                raise AdbError(f"No online ADB device found within {timeout_s}s (serial={self.serial!r})")
            time.sleep(0.5)

    def boot_avd(self, profile: AvdProfile, timeout_s: float = 120.0) -> subprocess.Popen:
        cmd = profile.build_command(self.config.emulator_path)
        proc = subprocess.Popen(
            cmd,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
        )
        self._run(["wait-for-device"], timeout=timeout_s, check=True)
        deadline = time.monotonic() + timeout_s
        while time.monotonic() < deadline:
            if proc.poll() is not None:
                raise AdbError(f"Emulator exited prematurely with code {proc.returncode}")
            out = self.shell("getprop", "sys.boot_completed", check=False).strip()
            if out == "1":
                self.ensure_device(timeout_s=10.0)
                return proc
            time.sleep(1.0)
        raise AdbError(f"AVD {profile.avd!r} failed to complete boot within {timeout_s}s")

    def stop_avd(self, timeout_s: float = 20.0) -> None:
        self._run(["emu", "kill"], timeout=timeout_s, check=False)

    def install_apk(self, apk_path: Path | str, grant_runtime_perms: bool = True) -> None:
        args = ["install", "-r", "-d"]
        if grant_runtime_perms:
            args.append("-g")
        args.append(str(apk_path))
        self._run(args, timeout=120.0, check=True)

    def grant_all_permissions(self, pkg: str) -> None:
        perms = (
            "android.permission.READ_MEDIA_IMAGES",
            "android.permission.READ_MEDIA_VIDEO",
            "android.permission.READ_MEDIA_AUDIO",
            "android.permission.READ_MEDIA_VISUAL_USER_SELECTED",
            "android.permission.ACCESS_MEDIA_LOCATION",
            "android.permission.READ_EXTERNAL_STORAGE",
            "android.permission.WRITE_EXTERNAL_STORAGE",
        )
        for perm in perms:
            self.shell("pm", "grant", pkg, perm, check=False)
        self.shell("appops", "set", pkg, "MANAGE_EXTERNAL_STORAGE", "allow", check=False)

    def clear_app_data(self, pkg: str) -> None:
        self.shell("pm", "clear", pkg, check=True)

    def force_stop(self, pkg: str) -> None:
        self.shell("am", "force-stop", pkg, check=True)

    def launch_app(
        self,
        pkg: str,
        activity: str | None = None,
        wait: bool = True,
    ) -> str:
        act = activity or self.config.main_activity
        args = ["am", "start"]
        if wait:
            args.append("-W")
        args.extend(["-n", f"{pkg}/{act}"])
        return self.shell(*args, timeout=30.0, check=True)

    def query_media_id(self, filename: str, table: str = "images") -> str | None:
        uri = (
            "content://media/external/images/media"
            if table == "images"
            else "content://media/external/file"
        )
        escaped = filename.replace("'", "''")
        out = self.shell(
            "content",
            "query",
            "--uri",
            uri,
            "--projection",
            "_id:_data",
            "--where",
            f"_display_name='{escaped}'",
            check=False,
        )
        m = _MEDIA_ROW_ID_RE.search(out)
        if m:
            return m.group(1)
        out2 = self.shell(
            "content",
            "query",
            "--uri",
            uri,
            "--projection",
            "_id:_data",
            "--where",
            f"_data LIKE '%/{escaped}'",
            check=False,
        )
        m2 = _MEDIA_ROW_ID_RE.search(out2)
        return m2.group(1) if m2 else None

    def push_and_scan_media(
        self,
        local_path: Path | str,
        remote_dir: str | None = None,
        wait_s: float = 5.0,
    ) -> tuple[str, str | None]:
        src = Path(local_path)
        if not src.exists():
            raise FileNotFoundError(f"Local media file not found: {src}")
        target_dir = (remote_dir or self.config.remote_media_dir).rstrip("/")
        remote_path = f"{target_dir}/{src.name}"
        self.shell("mkdir", "-p", target_dir, check=True)
        self._run(["push", str(src), remote_path], timeout=120.0, check=True)
        self.shell(
            "content",
            "call",
            "--uri",
            "content://media/",
            "--method",
            "scan_volume",
            "--arg",
            "external_primary",
            check=False,
        )
        deadline = time.monotonic() + wait_s
        while True:
            img_id = self.query_media_id(src.name, table="images")
            if img_id:
                return (remote_path, f"content://media/external/images/media/{img_id}")
            file_id = self.query_media_id(src.name, table="file")
            if file_id:
                return (remote_path, f"content://media/external/file/{file_id}")
            if time.monotonic() >= deadline:
                return (remote_path, None)
            time.sleep(0.5)

    def open_via_action_view(
        self,
        pkg: str,
        uri_or_path: str,
        mime: str = "image/*",
        activity: str | None = None,
    ) -> str:
        act = activity or self.config.main_activity
        if uri_or_path.startswith(("content://", "file://")):
            uri = uri_or_path
        elif uri_or_path.startswith("/"):
            uri = f"file://{uri_or_path}"
        else:
            img_id = self.query_media_id(uri_or_path, table="images")
            if img_id:
                uri = f"content://media/external/images/media/{img_id}"
            else:
                file_id = self.query_media_id(uri_or_path, table="file")
                if file_id:
                    uri = f"content://media/external/file/{file_id}"
                else:
                    uri = f"file://{self.config.remote_media_dir.rstrip('/')}/{uri_or_path}"
        return self.shell(
            "am",
            "start",
            "-W",
            "-a",
            "android.intent.action.VIEW",
            "-d",
            uri,
            "-t",
            mime,
            "-n",
            f"{pkg}/{act}",
            timeout=30.0,
            check=True,
        )

    def dump_ui_xml(self, retry: int = 1) -> etree._Element:
        remote_xml = "/sdcard/e2e_ui.xml"
        last_err: Exception | None = None
        for attempt in range(retry + 1):
            dump_out = self.shell("uiautomator", "dump", remote_xml, timeout=20.0, check=False)
            if "null root node" in dump_out.lower() or "error:" in dump_out.lower():
                last_err = AdbError(f"uiautomator dump failed: {dump_out.strip()}")
                time.sleep(0.5)
                continue
            raw_res = self._run(["exec-out", "cat", remote_xml], timeout=15.0, check=False, binary=True)
            xml_bytes = raw_res.stdout
            if raw_res.returncode != 0 or not xml_bytes or b"<hierarchy" not in xml_bytes:
                last_err = AdbError(f"Failed to read valid UI XML from {remote_xml}")
                time.sleep(0.5)
                continue
            try:
                return etree.fromstring(xml_bytes)
            except etree.XMLSyntaxError as exc:
                last_err = AdbError(f"Invalid UI XML syntax: {exc}")
                if attempt < retry:
                    time.sleep(0.5)
        raise last_err or AdbError("uiautomator dump failed")

    def find_nodes(
        self,
        xml_root: etree._Element,
        *,
        text: str | None = None,
        text_regex: str | None = None,
        content_desc: str | None = None,
        desc_regex: str | None = None,
        class_name: str | None = None,
        resource_id: str | None = None,
        clickable: bool | None = None,
        bounds_filter: Callable[[tuple[int, int, int, int]], bool] | None = None,
    ) -> list[UiNode]:
        text_pat = re.compile(text_regex) if text_regex is not None else None
        desc_pat = re.compile(desc_regex) if desc_regex is not None else None
        matches: list[UiNode] = []
        for el in xml_root.iter("node"):
            node = _element_to_ui_node(el)
            if text is not None and node.text != text:
                continue
            if text_pat is not None and not text_pat.search(node.text):
                continue
            if content_desc is not None and node.content_desc != content_desc:
                continue
            if desc_pat is not None and not desc_pat.search(node.content_desc):
                continue
            if class_name is not None and node.class_name != class_name:
                continue
            if resource_id is not None and node.resource_id != resource_id:
                continue
            if clickable is not None and node.clickable != clickable:
                continue
            if bounds_filter is not None and not bounds_filter(node.bounds):
                continue
            matches.append(node)
        return matches

    def resolve_tap_target(self, node: UiNode) -> tuple[int, int]:
        """Resolve tap coordinates, handling Compose IconButton inner content-desc children."""
        if not node.clickable and node.element is not None:
            cur = node.element.getparent()
            for _ in range(3):
                if cur is None or cur.tag != "node":
                    break
                parent_node = _element_to_ui_node(cur)
                if parent_node.clickable and parent_node.width > 0 and parent_node.height > 0:
                    if node.width <= 0 or node.height <= 0:
                        return parent_node.center
                    px1, py1, px2, py2 = parent_node.bounds
                    nx1, ny1, nx2, ny2 = node.bounds
                    if px1 <= nx1 and py1 <= ny1 and px2 >= nx2 and py2 >= ny2:
                        return node.center
                cur = cur.getparent()
        return node.center

    def tap_node(self, node: UiNode) -> tuple[int, int]:
        x, y = self.resolve_tap_target(node)
        self.tap_xy(x, y)
        return (x, y)

    def tap_xy(self, x: int, y: int) -> None:
        self.shell("input", "tap", str(int(x)), str(int(y)), check=True)

    def swipe(self, x1: int, y1: int, x2: int, y2: int, duration_ms: int = 300) -> None:
        self.shell(
            "input",
            "swipe",
            str(int(x1)),
            str(int(y1)),
            str(int(x2)),
            str(int(y2)),
            str(int(duration_ms)),
            check=True,
        )

    def long_press(self, x: int, y: int, duration_ms: int = 800) -> None:
        self.swipe(x, y, x, y, duration_ms=duration_ms)

    def press_back(self) -> None:
        self.shell("input", "keyevent", "4", check=True)

    def capture_screenshot(self, out_path: Path | str) -> Path:
        dest = Path(out_path)
        dest.parent.mkdir(parents=True, exist_ok=True)
        res = self._run(["exec-out", "screencap", "-p"], timeout=20.0, check=True, binary=True)
        png = res.stdout
        if not png.startswith(b"\x89PNG\r\n\x1a\n"):
            raise AdbError(f"Invalid PNG header from screencap ({len(png)} bytes)")
        dest.write_bytes(png)
        return dest

    def record_video_frames(
        self,
        duration_s: float,
        out_dir: Path | str,
        fps: int = 30,
        trigger_fn: Callable[[], None] | None = None,
    ) -> list[Path]:
        target_dir = Path(out_dir)
        target_dir.mkdir(parents=True, exist_ok=True)
        remote_mp4 = "/sdcard/e2e_rec.mp4"
        local_mp4 = target_dir / "e2e_rec.mp4"
        time_limit = max(1, int(math.ceil(duration_s)))
        rec_cmd = self._base_cmd() + [
            "shell",
            "screenrecord",
            "--bit-rate",
            "8000000",
            "--time-limit",
            str(time_limit),
            remote_mp4,
        ]
        if trigger_fn is None:
            subprocess.run(rec_cmd, capture_output=True, timeout=time_limit + 15, check=True)
        else:
            proc = subprocess.Popen(rec_cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
            try:
                time.sleep(0.3)
                trigger_fn()
                proc.wait(timeout=time_limit + 15)
            except subprocess.TimeoutExpired:
                if os.name == "nt":
                    proc.terminate()
                else:
                    proc.send_signal(signal.SIGINT)
                try:
                    proc.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    proc.kill()
                    proc.wait(timeout=5)
        self._run(["pull", remote_mp4, str(local_mp4)], timeout=60.0, check=True)
        frame_pattern = str(target_dir / "frame_%04d.png")
        ff_res = subprocess.run(
            [
                self.config.ffmpeg_path,
                "-y",
                "-i",
                str(local_mp4),
                "-vf",
                f"fps={int(fps)}",
                frame_pattern,
            ],
            capture_output=True,
            text=True,
            timeout=120.0,
        )
        if ff_res.returncode != 0:
            raise AdbError(f"ffmpeg frame extraction failed: {ff_res.stderr}")
        return sorted(target_dir.glob("frame_*.png"))

    def clear_logcat(self) -> None:
        self._run(["logcat", "-c"], timeout=10.0, check=False)

    def read_logcat(self, tag: str = "Agallary", clear: bool = False) -> str:
        res = self._run(["logcat", "-d", "-v", "threadtime", "-s", f"{tag}:*"], timeout=20.0, check=False)
        if clear:
            self.clear_logcat()
        return res.stdout

    def read_internal_log(
        self,
        pkg: str,
        rel_path: str = "files/log/agallary.log",
        include_rolled: bool = True,
    ) -> str:
        chunks: list[str] = []
        if include_rolled:
            rolled = self._run(
                ["exec-out", "run-as", pkg, "cat", f"{rel_path}.1"],
                timeout=15.0,
                check=False,
            )
            if rolled.returncode == 0 and rolled.stdout and "No such file" not in rolled.stdout:
                chunks.append(rolled.stdout)
        cur = self._run(
            ["exec-out", "run-as", pkg, "cat", rel_path],
            timeout=15.0,
            check=False,
        )
        if cur.returncode == 0 and cur.stdout and "No such file" not in cur.stdout:
            chunks.append(cur.stdout)
        return "".join(chunks)

    def get_window_color_mode(self, pkg: str) -> int:
        out = self.shell("dumpsys", "window", "windows", timeout=15.0, check=True)
        activity = f"{pkg}/{self.config.main_activity}"
        pattern = re.compile(
            r"Window\{[^\n]*" + re.escape(activity) + r".*?(?=\n\s*Window\{|\Z)",
            re.DOTALL,
        )
        m = pattern.search(out)
        if not m:
            # Fallback match any window belonging to pkg
            pattern_pkg = re.compile(
                r"Window\{[^\n]*" + re.escape(pkg) + r"/[^\s\}]+.*?(?=\n\s*Window\{|\Z)",
                re.DOTALL,
            )
            m = pattern_pkg.search(out)
        if not m:
            raise AdbError(f"Window for {pkg} not found in dumpsys window windows")
        block = m.group(0)
        cm = re.search(r"colorMode=(\d+)", block)
        return int(cm.group(1)) if cm else 0

    def reset_gfxinfo(self, pkg: str) -> None:
        self.shell("dumpsys", "gfxinfo", pkg, "reset", check=False)

    def get_gfxinfo_framestats(self, pkg: str) -> str:
        return self.shell("dumpsys", "gfxinfo", pkg, "framestats", timeout=20.0, check=True)

    def get_meminfo(self, pkg: str) -> dict[str, int]:
        out = self.shell("dumpsys", "meminfo", pkg, timeout=20.0, check=True)

        def _extract(regex: str) -> int:
            m = re.search(regex, out)
            return int(m.group(1).replace(",", "")) if m else 0

        return {
            "total_pss_kb": _extract(r"TOTAL PSS:\s*([\d,]+)"),
            "total_rss_kb": _extract(r"TOTAL RSS:\s*([\d,]+)"),
            "java_heap_kb": _extract(r"Java Heap:\s*([\d,]+)"),
            "native_heap_kb": _extract(r"Native Heap:\s*([\d,]+)"),
            "graphics_kb": _extract(r"Graphics:\s*([\d,]+)"),
        }

    def is_process_alive(self, pkg: str) -> bool:
        res = self._run(["shell", "pidof", pkg], timeout=10.0, check=False)
        return res.returncode == 0 and bool(res.stdout.strip())
