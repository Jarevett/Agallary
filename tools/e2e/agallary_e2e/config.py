"""Configuration, path/binary resolvers, AVD profiles, and UI selector tables."""

from __future__ import annotations

import os
import shutil
from dataclasses import dataclass, field
from pathlib import Path
from typing import Callable


def _default_repo_root() -> Path:
    # config.py -> agallary_e2e -> e2e -> tools -> repo_root
    return Path(__file__).resolve().parents[3]


def resolve_adb(env_getter: Callable[[str], str | None] = os.environ.get) -> str:
    """Resolve adb.exe: E2E_ADB env -> standard SDK path -> PATH."""
    env_val = env_getter("E2E_ADB")
    if env_val:
        p = Path(env_val)
        if p.exists():
            return str(p)
    default = Path(r"D:\Apps\Android\Sdk\platform-tools\adb.exe")
    if default.exists():
        return str(default)
    found = shutil.which("adb")
    return found or str(default)


def resolve_emulator(env_getter: Callable[[str], str | None] = os.environ.get) -> str:
    """Resolve emulator.exe: E2E_EMULATOR env -> standard SDK path -> PATH."""
    env_val = env_getter("E2E_EMULATOR")
    if env_val:
        p = Path(env_val)
        if p.exists():
            return str(p)
    default = Path(r"D:\Apps\Android\Sdk\emulator\emulator.exe")
    if default.exists():
        return str(default)
    found = shutil.which("emulator")
    return found or str(default)


def resolve_ffmpeg(
    env_getter: Callable[[str], str | None] = os.environ.get,
    default_install_path: Path = Path(r"D:\Program Files\ffmpeg\bin\ffmpeg.exe"),
    which_fn: Callable[[str], str | None] = shutil.which,
) -> str:
    """Resolve ffmpeg: E2E_FFMPEG env -> D:\\Program Files\\ffmpeg -> PATH -> imageio_ffmpeg."""
    env_val = env_getter("E2E_FFMPEG")
    if env_val:
        p = Path(env_val)
        if p.exists():
            return str(p)
    if default_install_path.exists():
        return str(default_install_path)
    which_val = which_fn("ffmpeg")
    if which_val:
        return which_val
    try:
        import imageio_ffmpeg

        exe = imageio_ffmpeg.get_ffmpeg_exe()
        if exe and Path(exe).exists():
            return exe
    except Exception:
        pass
    raise FileNotFoundError(
        "Unable to locate ffmpeg binary via E2E_FFMPEG, D:\\Program Files\\ffmpeg, PATH, or imageio_ffmpeg."
    )


@dataclass(frozen=True)
class AvdProfile:
    """Android Virtual Device launch configuration."""

    name: str
    avd: str
    cores: int
    memory_mb: int
    gpu: str
    flags: tuple[str, ...]

    def build_command(self, emulator_exe: str) -> list[str]:
        return [
            emulator_exe,
            "-avd",
            self.avd,
            *self.flags,
            "-cores",
            str(self.cores),
            "-memory",
            str(self.memory_mb),
            "-gpu",
            self.gpu,
        ]


@dataclass(frozen=True)
class UiSelectors:
    """Dual-mode UIAutomator selectors supporting both pre-M4 and R1-R4 target UI labels."""

    # Viewer top bar & badges
    back_desc: str = "返回"
    top_badge_y_max: int = 440
    top_badge_y_max_ratio: float = 0.22
    hdr_badge_texts: tuple[str, ...] = ("HDR", "HDR（已关）")
    anim_badge_text: str = "动图"
    forbidden_r1_top_badges: tuple[str, ...] = (
        "硬件解码",
        "软件解码",
        "区域切块解码",
        "AVIF 区域切块解码",
        "宽色深 F16",
        "宽色深（HDR 已关）",
        "RGB_565",
        "hardware",
        "software",
        "tiled",
        "解码",
    )

    # Viewer top-right actions & 3-dot menu
    rotate_desc: str = "旋转 90°"
    delete_desc: str = "删除"
    more_btn_desc: str = "更多"
    redecode_menu_text: str = "重新解码"
    speed_menu_prefixes: tuple[str, ...] = ("速度：", "速度:")

    # Viewer bottom Dock (dual-mode: pre-M4 & R1 target)
    share_descs: tuple[str, ...] = ("分享",)
    bookmark_descs: tuple[str, ...] = ("添加书签", "取消书签", "收藏")
    restore_descs: tuple[str, ...] = ("恢复",)
    more_info_descs: tuple[str, ...] = ("更多信息", "详细信息")
    play_motion_descs: tuple[str, ...] = ("播放动态照片",)
    play_anim_descs: tuple[str, ...] = ("播放动图",)
    pause_anim_descs: tuple[str, ...] = ("暂停动图",)

    # Viewer loading / error / delete dialog
    loading_text: str = "正在解码，请等待"
    large_loading_hint: str = "这张图较大，解码需要更长时间，请勿退出"
    error_title: str = "这张图解码失败了"
    error_retry_text: str = "重试"
    viewer_delete_titles: tuple[str, ...] = ("删除这张图片？", "永久删除这张图片？")
    app_delete_confirm_texts: tuple[str, ...] = ("删除", "永久删除")

    # MetadataSheet ("图片元数据")
    metadata_title: str = "图片元数据"
    metadata_sections: tuple[str, ...] = ("文件", "图像", "实况视频", "拍摄", "位置")
    metadata_action_buttons: tuple[str, ...] = ("复制全部", "在地图中打开")
    metadata_format_key: str = "格式"
    metadata_decode_method_key: str = "解码方式"
    metadata_decode_detail_key: str = "解码说明"
    metadata_duration_keys: tuple[str, ...] = ("解码耗时", "速度", "解码时间")
    metadata_color_space_key: str = "色彩空间"
    metadata_output_format_key: str = "输出格式"
    metadata_profile_key: str = "编码档次"
    metadata_bit_depth_key: str = "源位深"
    metadata_chroma_key: str = "色度采样"

    # Permission, Home, Timeline & Settings
    perm_title: str = "需要访问你的照片"
    perm_buttons: tuple[str, ...] = ("允许访问", "管理已选照片")
    home_tabs: tuple[str, ...] = ("时间轴", "媒体库", "音频")
    home_more_desc: str = "更多"
    home_menu_settings: str = "设置"
    home_menu_trash: str = "最近删除"
    home_menu_refresh: str = "刷新媒体库"
    timeline_row_desc_prefix: str = "timeline-row-"

    settings_title: str = "设置"
    settings_rescan: str = "立即重新扫描"
    settings_scan_extras: str = "查看扫描补充"
    settings_forbidden_fullscan_switch: str = "全盘扫描"
    settings_log_switch: str = "调试日志"
    settings_log_export: str = "导出运行日志"
    settings_log_save: str = "保存"
    settings_log_share: str = "分享"
    settings_forbidden_old_log_labels: tuple[str, ...] = (
        "查看器调试日志",
        "导出缩略图运行日志",
    )
    scan_extras_title: str = "扫描补充"

    system_trash_confirm_texts: tuple[str, ...] = (
        "允许",
        "移至回收站",
        "移到回收站",
        "Allow",
        "Move to trash",
    )


@dataclass(frozen=True)
class E2EConfig:
    """Centralized configuration for Agallary opaque-box E2E tests."""

    repo_root: Path
    e2e_root: Path
    samples_dir: Path
    r12_mix_dir: Path
    raw_samples_dir: Path
    fixtures_dir: Path
    runs_dir: Path

    adb_path: str
    emulator_path: str
    ffmpeg_path: str

    debug_pkg: str = "com.agallary.debug"
    bench_pkg: str = "com.agallary.benchmark"
    main_activity: str = "com.agallary.MainActivity"

    tile_min_pixels: int = 24_000_000
    tile_min_side: int = 6000

    remote_media_dir: str = "/sdcard/Pictures/AgallaryE2E"

    avd_standard: AvdProfile = field(
        default_factory=lambda: AvdProfile(
            name="standard",
            avd="agallary",
            cores=4,
            memory_mb=3072,
            gpu="host",
            flags=("-no-window", "-no-audio", "-no-boot-anim", "-no-snapshot-save"),
        )
    )
    avd_low_end: AvdProfile = field(
        default_factory=lambda: AvdProfile(
            name="low_end",
            avd="agallary",
            cores=2,
            memory_mb=1536,
            gpu="swiftshader",
            flags=(
                "-no-window",
                "-no-audio",
                "-no-boot-anim",
                "-no-snapshot-load",
                "-no-snapshot-save",
            ),
        )
    )
    avd_low_end_host_gpu: AvdProfile = field(
        default_factory=lambda: AvdProfile(
            name="low_end_host_gpu",
            avd="agallary",
            cores=2,
            memory_mb=1536,
            gpu="host",
            flags=(
                "-no-window",
                "-no-audio",
                "-no-boot-anim",
                "-no-snapshot-load",
                "-no-snapshot-save",
            ),
        )
    )
    selectors: UiSelectors = field(default_factory=UiSelectors)

    @classmethod
    def default(cls, repo_root: Path | None = None) -> "E2EConfig":
        root = (repo_root or _default_repo_root()).resolve()
        e2e_root = root / "tools" / "e2e"
        return cls(
            repo_root=root,
            e2e_root=e2e_root,
            samples_dir=root / "格式样张",
            r12_mix_dir=root / "tmp" / "r12-mix",
            raw_samples_dir=e2e_root / "raw_samples",
            fixtures_dir=root / "tmp" / "e2e_fixtures",
            runs_dir=root / "tmp" / "e2e_runs",
            adb_path=resolve_adb(),
            emulator_path=resolve_emulator(),
            ffmpeg_path=resolve_ffmpeg(),
        )
