"""Image, video-frame, UIAutomator XML, and gfxinfo framestats probes."""

from __future__ import annotations

import csv
import io
import re
from pathlib import Path
from typing import Any, Sequence

import numpy as np
from lxml import etree
from PIL import Image

from .adb_driver import parse_bounds

ImageInput = Path | str | Image.Image


def _load_rgb_array(
    img_or_path: ImageInput,
    roi_norm: tuple[float, float, float, float] | None = None,
    roi_px: tuple[int, int, int, int] | None = None,
) -> np.ndarray:
    if isinstance(img_or_path, Image.Image):
        im = img_or_path.convert("RGB")
    else:
        with Image.open(img_or_path) as opened:
            im = opened.convert("RGB")
    w, h = im.size
    if roi_px is not None:
        x1, y1, x2, y2 = roi_px
        box = (max(0, x1), max(0, y1), min(w, x2), min(h, y2))
        im = im.crop(box)
    elif roi_norm is not None:
        nx1, ny1, nx2, ny2 = roi_norm
        box = (
            max(0, int(round(nx1 * w))),
            max(0, int(round(ny1 * h))),
            min(w, int(round(nx2 * w))),
            min(h, int(round(ny2 * h))),
        )
        im = im.crop(box)
    return np.asarray(im, dtype=np.float32)


class ImageProbe:
    """Visual pixel, animation, XML, and framestats analysis utilities."""

    def roi_stats(
        self,
        img_or_path: ImageInput,
        roi_norm: tuple[float, float, float, float] | None = (0.2, 0.2, 0.8, 0.8),
        roi_px: tuple[int, int, int, int] | None = None,
    ) -> dict[str, Any]:
        arr = _load_rgb_array(img_or_path, roi_norm=roi_norm, roi_px=roi_px)
        if arr.size == 0:
            raise ValueError("Empty ROI crop")
        luma = 0.2126 * arr[..., 0] + 0.7152 * arr[..., 1] + 0.0722 * arr[..., 2]
        return {
            "width": int(arr.shape[1]),
            "height": int(arr.shape[0]),
            "mean_rgb": [float(x) for x in np.mean(arr, axis=(0, 1))],
            "std_rgb": [float(x) for x in np.std(arr, axis=(0, 1))],
            "mean_luma": float(np.mean(luma)),
            "std_luma": float(np.std(luma)),
        }

    def frame_mae(
        self,
        img_a: ImageInput,
        img_b: ImageInput,
        roi_norm: tuple[float, float, float, float] | None = None,
        roi_px: tuple[int, int, int, int] | None = None,
    ) -> float:
        a = _load_rgb_array(img_a, roi_norm=roi_norm, roi_px=roi_px)
        b = _load_rgb_array(img_b, roi_norm=roi_norm, roi_px=roi_px)
        if a.shape != b.shape:
            raise ValueError(f"Frame ROI shape mismatch: {a.shape} vs {b.shape}")
        return float(np.mean(np.abs(a - b)))

    def detect_animation_motion(
        self,
        frames: Sequence[ImageInput],
        roi_norm: tuple[float, float, float, float] | None = (0.2, 0.2, 0.8, 0.8),
        roi_px: tuple[int, int, int, int] | None = None,
        pair_mae_threshold: float = 2.0,
        min_moving_pairs: int = 2,
    ) -> dict[str, Any]:
        if len(frames) < 2:
            return {
                "passed": False,
                "pair_maes": [],
                "moving_pairs": 0,
                "max_pair_mae": 0.0,
                "reason": "need_at_least_2_frames",
            }
        arrays = [_load_rgb_array(f, roi_norm=roi_norm, roi_px=roi_px) for f in frames]
        pair_maes = [float(np.mean(np.abs(arrays[i] - arrays[i + 1]))) for i in range(len(arrays) - 1)]
        moving_pairs = sum(1 for m in pair_maes if m >= pair_mae_threshold)
        passed = moving_pairs >= min_moving_pairs
        return {
            "passed": passed,
            "pair_maes": pair_maes,
            "moving_pairs": moving_pairs,
            "max_pair_mae": max(pair_maes) if pair_maes else 0.0,
            "reason": "ok" if passed else "insufficient_motion",
        }

    def detect_transition_continuity(
        self,
        frames: Sequence[ImageInput],
        slot_rois: Sequence[tuple[int, int, int, int]],
        before_img: ImageInput | None = None,
        after_img: ImageInput | None = None,
        min_intermediate_frames: int = 3,
        endpoint_mae_min: float = 3.0,
        step_mae_min: float = 0.8,
        progress_range: tuple[float, float] = (0.05, 0.95),
        mono_tolerance: float = 0.03,
        max_regression: float = 0.15,
    ) -> dict[str, Any]:
        if len(frames) < 3 or not slot_rois:
            return {
                "passed": False,
                "intermediate_count": 0,
                "selected_slot": None,
                "endpoint_diff": 0.0,
                "progress_values": [],
                "reason": "insufficient_frames_or_slots",
            }
        before = before_img if before_img is not None else frames[0]
        after = after_img if after_img is not None else frames[-1]

        best_slot = slot_rois[0]
        best_diff = -1.0
        for slot in slot_rois:
            diff = self.frame_mae(before, after, roi_px=slot)
            if diff > best_diff:
                best_diff = diff
                best_slot = slot

        if best_diff < 10.0:
            return {
                "passed": False,
                "intermediate_count": 0,
                "selected_slot": best_slot,
                "endpoint_diff": best_diff,
                "progress_values": [],
                "reason": "insufficient_endpoint_diff",
            }

        before_arr = _load_rgb_array(before, roi_px=best_slot)
        after_arr = _load_rgb_array(after, roi_px=best_slot)
        slot_arrays = [_load_rgb_array(f, roi_px=best_slot) for f in frames]

        all_progress: list[float] = []
        candidates: list[tuple[int, float, np.ndarray]] = []
        for idx, arr in enumerate(slot_arrays):
            d_before = float(np.mean(np.abs(arr - before_arr)))
            d_after = float(np.mean(np.abs(arr - after_arr)))
            denom = d_before + d_after
            progress = d_before / denom if denom > 0.0 else 0.0
            all_progress.append(progress)
            if (
                d_before >= endpoint_mae_min
                and d_after >= endpoint_mae_min
                and progress_range[0] < progress < progress_range[1]
            ):
                candidates.append((idx, progress, arr))

        deduped: list[tuple[int, float, np.ndarray]] = []
        for item in candidates:
            if not deduped:
                deduped.append(item)
            else:
                step_delta = float(np.mean(np.abs(item[2] - deduped[-1][2])))
                if step_delta >= step_mae_min:
                    deduped.append(item)

        # Reject sequences with significant backward progress drops anywhere in the transition
        max_seen_prog = 0.0
        has_regression = False
        for prog in all_progress:
            if prog > max_seen_prog:
                max_seen_prog = prog
            elif prog < max_seen_prog - max_regression:
                has_regression = True
                break

        # Find longest monotonic non-decreasing progression across deduped intermediate frames
        best_run: list[tuple[int, float]] = []
        current_run: list[tuple[int, float]] = []
        for idx, prog, _ in deduped:
            if not current_run or prog >= current_run[-1][1] - mono_tolerance:
                current_run.append((idx, prog))
            else:
                if len(current_run) > len(best_run):
                    best_run = current_run
                current_run = [(idx, prog)]
        if len(current_run) > len(best_run):
            best_run = current_run

        net_advance = (best_run[-1][1] - best_run[0][1]) if len(best_run) >= 2 else 0.0
        passed = (
            not has_regression
            and len(best_run) >= min_intermediate_frames
            and net_advance >= 0.05
        )
        if has_regression:
            reason = "non_monotonic_regression"
        elif passed:
            reason = "ok"
        else:
            reason = "hard_cut_or_non_monotonic"
        return {
            "passed": passed,
            "intermediate_count": len(best_run),
            "selected_slot": best_slot,
            "endpoint_diff": best_diff,
            "progress_values": [round(p, 4) for _, p in best_run],
            "frame_indices": [i for i, _ in best_run],
            "regression_detected": has_regression,
            "reason": reason,
        }

    def _screen_dims(self, xml_root: etree._Element) -> tuple[int, int]:
        for el in xml_root.iter("node"):
            b = parse_bounds(el.attrib.get("bounds", ""))
            if b[2] > 0 and b[3] > 0:
                return (b[2], b[3])
        return (1080, 2400)

    def parse_top_badges(
        self,
        xml_root: etree._Element,
        y_max: int = 440,
        x_max_ratio: float = 0.72,
    ) -> list[dict[str, Any]]:
        screen_w, _ = self._screen_dims(xml_root)
        # Identify back button row bounds so top-row title TextView is excluded cleanly
        back_row_bounds: tuple[int, int, int, int] | None = None
        for el in xml_root.iter("node"):
            if el.attrib.get("content-desc", "") == "返回":
                b = parse_bounds(el.attrib.get("bounds", ""))
                parent = el.getparent()
                if parent is not None and parent.tag == "node":
                    pb = parse_bounds(parent.attrib.get("bounds", ""))
                    if (
                        pb[2] > pb[0]
                        and pb[3] > pb[1]
                        and (pb[2] - pb[0]) <= screen_w * 0.45
                        and pb[3] <= y_max
                    ):
                        back_row_bounds = pb
                        break
                back_row_bounds = b
                break

        badges: list[dict[str, Any]] = []
        for el in xml_root.iter("node"):
            if el.attrib.get("class") != "android.widget.TextView":
                continue
            txt = (el.attrib.get("text") or "").strip()
            if not txt:
                continue
            x1, y1, x2, y2 = parse_bounds(el.attrib.get("bounds", ""))
            if y2 <= 0 or y2 > y_max:
                continue
            if x1 >= screen_w * x_max_ratio:
                continue
            if back_row_bounds is not None:
                bx1, by1, bx2, by2 = back_row_bounds
                cy = (y1 + y2) / 2.0
                if by1 <= cy <= by2 and x1 >= bx2 - 10:
                    # Top title filename sits horizontally next to the Back button
                    continue
            elif y1 < 235 and x1 >= 100:
                continue
            badges.append({"text": txt, "bounds": (x1, y1, x2, y2)})
        return badges

    def parse_menu_items(self, xml_root: etree._Element) -> list[dict[str, Any]]:
        screen_w, _ = self._screen_dims(xml_root)
        candidates: list[etree._Element] = []

        # Case 1: Popup / separate overlay window or ScrollView container
        top_nodes = list(xml_root)
        if len(top_nodes) > 1:
            for extra in top_nodes[1:]:
                candidates.extend(extra.iter("node"))

        if not candidates:
            for el in xml_root.iter("node"):
                cls = el.attrib.get("class", "")
                if any(k in cls for k in ("Popup", "ListView", "ScrollView")):
                    b = parse_bounds(el.attrib.get("bounds", ""))
                    if b[0] >= screen_w * 0.30 or (b[2] - b[0]) < screen_w * 0.85:
                        candidates.extend(el.iter("node"))

        # Case 2: Fallback scan on upper-right overlay items in single-window dumps
        if not candidates:
            for el in xml_root.iter("node"):
                if el.attrib.get("class") != "android.widget.TextView":
                    continue
                x1, y1, _, _ = parse_bounds(el.attrib.get("bounds", ""))
                if x1 >= screen_w * 0.45 and y1 >= 180:
                    candidates.append(el)

        seen: set[tuple[str, tuple[int, int, int, int]]] = set()
        items: list[dict[str, Any]] = []
        for el in candidates:
            if el.attrib.get("class") != "android.widget.TextView":
                continue
            txt = (el.attrib.get("text") or "").strip()
            if not txt:
                continue
            b = parse_bounds(el.attrib.get("bounds", ""))
            key = (txt, b)
            if key in seen:
                continue
            seen.add(key)
            enabled = el.attrib.get("enabled", "true").lower() == "true"
            parent = el.getparent()
            if parent is not None and parent.tag == "node":
                if parent.attrib.get("enabled", "true").lower() == "false":
                    enabled = False
            items.append({"text": txt, "bounds": b, "enabled": enabled})
        return items

    def parse_metadata_sheet_rows(self, xml_root: etree._Element) -> dict[str, str]:
        title_bounds: tuple[int, int, int, int] | None = None
        for el in xml_root.iter("node"):
            if el.attrib.get("class") == "android.widget.TextView" and el.attrib.get("text", "").strip() == "图片元数据":
                title_bounds = parse_bounds(el.attrib.get("bounds", ""))
                break
        if title_bounds is None:
            return {}

        screen_w, _ = self._screen_dims(xml_root)
        excluded_texts = {
            "图片元数据",
            "文件",
            "图像",
            "实况视频",
            "拍摄",
            "位置",
            "复制全部",
            "在地图中打开",
        }

        tvs: list[tuple[str, tuple[int, int, int, int]]] = []
        for el in xml_root.iter("node"):
            if el.attrib.get("class") != "android.widget.TextView":
                continue
            txt = (el.attrib.get("text") or "").strip()
            if not txt or txt in excluded_texts:
                continue
            b = parse_bounds(el.attrib.get("bounds", ""))
            if b[1] >= title_bounds[3]:
                tvs.append((txt, b))

        if not tvs:
            return {}

        sheet_left = min(b[0] for _, b in tvs)
        sheet_right = max(b[2] for _, b in tvs)
        sheet_w = max(sheet_right - sheet_left, screen_w // 2)
        left_cutoff = sheet_left + 0.38 * sheet_w

        left_labels = [(t, b) for t, b in tvs if b[0] <= left_cutoff]
        rows: dict[str, str] = {}
        for label, lb in left_labels:
            lx1, ly1, lx2, ly2 = lb
            best_val: tuple[str, tuple[int, int, int, int]] | None = None
            best_score = 1e9
            for val, vb in tvs:
                if (val, vb) == (label, lb):
                    continue
                vx1, vy1, vx2, vy2 = vb
                if vx1 < lx2 - 12:
                    continue
                overlap = min(ly2, vy2) - max(ly1, vy1)
                lcy = (ly1 + ly2) / 2.0
                vcy = (vy1 + vy2) / 2.0
                same_row = (
                    abs(vy1 - ly1) <= 30
                    or (ly1 <= vcy <= ly2)
                    or (vy1 <= lcy <= vy2)
                )
                if overlap <= -12 or not same_row:
                    continue
                score = min(abs(vy1 - ly1), abs(vcy - lcy)) * 10.0 + (vx1 - lx2)
                if score < best_score:
                    best_score = score
                    best_val = (val, vb)
            if best_val is not None:
                rows[label] = best_val[0]
        return rows

    def parse_gfx_framestats(
        self,
        raw_text: str,
        frame_budget_ms: float = 16.6667,
    ) -> dict[str, Any]:
        lines = raw_text.splitlines()
        in_block = False
        csv_lines: list[str] = []
        for line in lines:
            stripped = line.strip()
            if stripped == "---PROFILEDATA---":
                if not in_block:
                    in_block = True
                    continue
                else:
                    break
            if in_block and stripped:
                csv_lines.append(stripped)

        total_ms_list: list[float] = []
        input_ms_list: list[float] = []
        anim_ms_list: list[float] = []
        layout_ms_list: list[float] = []
        draw_ms_list: list[float] = []
        sync_ms_list: list[float] = []
        gpu_ms_list: list[float] = []

        if len(csv_lines) >= 2:
            reader = csv.DictReader(io.StringIO("\n".join(csv_lines)))
            for row in reader:
                try:
                    intended = int(row.get("IntendedVsync", "0") or "0")
                    completed = int(row.get("FrameCompleted", "0") or "0")
                    if intended <= 0 or completed <= intended or completed >= 9_000_000_000_000_000_000:
                        continue
                    total_ms_list.append((completed - intended) / 1e6)

                    def _col(name: str) -> int:
                        return int(row.get(name, "0") or "0")

                    h_in = _col("HandleInputStart")
                    anim_s = _col("AnimationStart")
                    trav_s = _col("PerformTraversalsStart")
                    draw_s = _col("DrawStart")
                    sync_q = _col("SyncQueued")
                    sync_s = _col("SyncStart")
                    issue_s = _col("IssueDrawCommandsStart")
                    swap_b = _col("SwapBuffers")

                    _sentinel = 9_000_000_000_000_000_000
                    if 0 < h_in <= anim_s < _sentinel:
                        input_ms_list.append((anim_s - h_in) / 1e6)
                    if 0 < anim_s <= trav_s < _sentinel:
                        anim_ms_list.append((trav_s - anim_s) / 1e6)
                    if 0 < trav_s <= draw_s < _sentinel:
                        layout_ms_list.append((draw_s - trav_s) / 1e6)
                    if 0 < draw_s <= sync_q < _sentinel:
                        draw_ms_list.append((sync_q - draw_s) / 1e6)
                    if 0 < sync_s <= issue_s < _sentinel:
                        sync_ms_list.append((issue_s - sync_s) / 1e6)
                    if 0 < swap_b <= completed < _sentinel:
                        gpu_ms_list.append((completed - swap_b) / 1e6)
                except (ValueError, TypeError):
                    continue

        if total_ms_list:
            arr = np.asarray(total_ms_list, dtype=np.float64)
            jank_count = int(np.sum(arr > frame_budget_ms))
            p50, p90, p95, p99 = [float(x) for x in np.percentile(arr, [50, 90, 95, 99])]
            return {
                "source": "framestats",
                "frame_count": int(arr.size),
                "jank_count": jank_count,
                "jank_pct": round(100.0 * jank_count / float(arr.size), 2),
                "p50_ms": round(p50, 3),
                "p90_ms": round(p90, 3),
                "p95_ms": round(p95, 3),
                "p99_ms": round(p99, 3),
                "max_ms": round(float(np.max(arr)), 3),
                "mean_ms": round(float(np.mean(arr)), 3),
                "stage_means_ms": {
                    "input_ms": round(float(np.mean(input_ms_list)), 3) if input_ms_list else 0.0,
                    "anim_ms": round(float(np.mean(anim_ms_list)), 3) if anim_ms_list else 0.0,
                    "layout_ms": round(float(np.mean(layout_ms_list)), 3) if layout_ms_list else 0.0,
                    "draw_ms": round(float(np.mean(draw_ms_list)), 3) if draw_ms_list else 0.0,
                    "sync_ms": round(float(np.mean(sync_ms_list)), 3) if sync_ms_list else 0.0,
                    "gpu_ms": round(float(np.mean(gpu_ms_list)), 3) if gpu_ms_list else 0.0,
                },
            }

        # Fallback to dumpsys summary lines if PROFILEDATA is absent or empty
        def _re_num(pat: str, default: float = 0.0) -> float:
            m = re.search(pat, raw_text)
            return float(m.group(1)) if m else default

        total_frames = int(_re_num(r"Total frames rendered:\s*(\d+)", 0.0))
        janky_frames = int(_re_num(r"Janky frames:\s*(\d+)", 0.0))
        jank_pct = _re_num(r"Janky frames:\s*\d+\s*\(([\d.]+)%\)", 0.0)
        return {
            "source": "summary_fallback",
            "frame_count": total_frames,
            "jank_count": janky_frames,
            "jank_pct": jank_pct,
            "p50_ms": _re_num(r"50th percentile:\s*(\d+)ms", 0.0),
            "p90_ms": _re_num(r"90th percentile:\s*(\d+)ms", 0.0),
            "p95_ms": _re_num(r"95th percentile:\s*(\d+)ms", 0.0),
            "p99_ms": _re_num(r"99th percentile:\s*(\d+)ms", 0.0),
            "max_ms": 0.0,
            "mean_ms": 0.0,
            "stage_means_ms": {},
        }
