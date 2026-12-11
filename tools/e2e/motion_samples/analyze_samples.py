#!/usr/bin/env python3
"""
Binary Analyzer & Reference Strategy Validator for Agallary Single-File Motion Photos.

Implements the exact decoupled 7-OEM strategy pipeline specified in MOTION_PHOTO_SPEC.md,
verifies every sample in tools/e2e/motion_samples/ (both real_public and spec_crafted, plus
negative controls), validates every extracted MP4 payload via ffprobe, and writes MANIFEST.json.
"""

from __future__ import annotations

import json
import pathlib
import re
import struct
import subprocess
import sys
import tempfile
from dataclasses import dataclass, asdict

SAMPLES_DIR = pathlib.Path(__file__).resolve().parent

MP4_VIDEO_BRANDS = {
    b"isom", b"iso2", b"iso4", b"iso5", b"iso6",
    b"mp41", b"mp42", b"avc1", b"hev1", b"hvc1",
    b"qt  ", b"M4V ", b"3gp4", b"3gp5", b"msnv",
}
NOT_VIDEO_BRANDS = {b"heic", b"heix", b"hevc", b"hevx", b"heim", b"heis", b"avif", b"avis", b"mif1", b"msf1", b"M4A "}
VALID_MP4_TOP_BOXES = {b"ftyp", b"moov", b"mdat", b"free", b"skip", b"wide", b"udta", b"meta", b"moof", b"mfra", b"uuid", b"pdin", b"styp", b"sidx"}

# Ground-truth provenance table
PROVENANCE: dict[str, dict] = {
    "real_pixel_v1_microvideo.jpg": {
        "source_kind": "real_public",
        "source": "https://github.com/sickelap/motion-photo-samples/blob/master/google_pixel_sample_1.jpg",
        "expected_brand": "GOOGLE_PIXEL",
        "expected_protocol": "GOOGLE_MICROVIDEO_V1",
        "expected_motion": True,
        "notes": "Real Google Pixel V1 MicroVideoOffset JPEG",
    },
    "real_pixel6_v2.jpg": {
        "source_kind": "real_public",
        "source": "https://github.com/ente-io/motion_photos/blob/main/assets/pixel_6_small_video.jpg",
        "expected_brand": "GOOGLE_PIXEL",
        "expected_protocol": "GOOGLE_MOTION_V2",
        "expected_motion": True,
        "notes": "Real Pixel 6 V2 JPEG with 5,635-byte gap between JPEG EOI and MP4 ftyp (breaks 128B EOI rule!)",
    },
    "real_pixel9_ultrahdr_v2.jpg": {
        "source_kind": "real_public",
        "source": "https://github.com/NightMean/MotionPhotoSamples/blob/main/Google%20Motion%20Photo/Pixel%209%20Pro%20XL%20-%20Ultra%20HDR.jpg",
        "expected_brand": "GOOGLE_PIXEL",
        "expected_protocol": "GOOGLE_MOTION_V2",
        "expected_motion": True,
        "notes": "Real Pixel 9 Pro XL UltraHDR (Primary+GainMap+MotionPhoto) JPEG",
    },
    "real_samsung_legacy_seft.jpg": {
        "source_kind": "real_public",
        "source": "https://github.com/sickelap/motion-photo-samples/blob/master/samsung_sample_1.jpg",
        "expected_brand": "SAMSUNG",
        "expected_protocol": "SAMSUNG_SEF_JPEG",
        "expected_motion": True,
        "notes": "Real Samsung legacy JPEG with NO XMP, SEF 0x0A30 MotionPhoto_Data + SEFH/SEFT only",
    },
    "real_samsung_s20fe_mpv2.jpg": {
        "source_kind": "real_public",
        "source": "https://github.com/NightMean/MotionPhotoSamples/blob/main/Samsung%20Motion%20Photo/Galaxy%20S20FE%20-%20MP%2C%20no%20HDR%2C%20Google%20MP%20header%2C%20Samsung%20mpv2%20trailer.jpg",
        "expected_brand": "SAMSUNG",
        "expected_protocol": "SAMSUNG_SEF_JPEG",
        "expected_motion": True,
        "notes": "Real Galaxy S20FE dual-layer JPEG (Google V2 XMP + SEF mpv2 trailer)",
    },
    "real_samsung_tabs9_mpv3.jpg": {
        "source_kind": "real_public",
        "source": "https://github.com/NightMean/MotionPhotoSamples/blob/main/Samsung%20Motion%20Photo/Galaxy%20Tab%20S9%20-%20MP%2C%20no%20HDR%2C%20Google%20MP%20header%2C%20Samsung%20mpv3%20trailer.jpg",
        "expected_brand": "SAMSUNG",
        "expected_protocol": "SAMSUNG_SEF_JPEG",
        "expected_motion": True,
        "notes": "Real Galaxy Tab S9 dual-layer JPEG (Google V2 XMP Padding=119 + SEF mpv3 111B trailer)",
    },
    "real_samsung_s20_legacy_seft.heic": {
        "source_kind": "real_public",
        "source": "https://github.com/NightMean/MotionPhotoSamples/blob/main/Samsung%20Motion%20Photo/Galaxy%20S20%20-%20MP%2C%20no%20HDR%2C%20Only%20Samsung%20versionless%20trailer.heic",
        "expected_brand": "SAMSUNG",
        "expected_protocol": "SAMSUNG_SEFD_LEGACY_HEIC",
        "expected_motion": True,
        "notes": "Real Galaxy S20 legacy HEIC (NO XMP, NO mpvd; raw MP4 directly inside sefd box!)",
    },
    "real_samsung_s23u_mpv3.heic": {
        "source_kind": "real_public",
        "source": "https://github.com/NightMean/MotionPhotoSamples/blob/main/Samsung%20Motion%20Photo/Galaxy%20S23%20Ultra%20-%20MP%2C%20no%20HDR%2C%20Google%20MP%20header%2C%20Samsung%20mpv3%20trailer.heic",
        "expected_brand": "SAMSUNG",
        "expected_protocol": "SAMSUNG_MPVD_SEFD_HEIC",
        "expected_motion": True,
        "notes": "Real Galaxy S23 Ultra One UI HEIC (mpvd + sibling sefd mpv3 + meta after 1.77MB mdat!)",
    },
    "real_ente_heic_mp.heic": {
        "source_kind": "real_public",
        "source": "https://github.com/ente-io/motion_photos/blob/main/assets/motionphoto.heic",
        "expected_brand": "SAMSUNG",
        "expected_protocol": "SAMSUNG_MPVD_SEFD_HEIC",
        "expected_motion": True,
        "notes": "Real Samsung HEIC mpv2 with sefd NESTED inside mpvd AND broken XMP Item:Length=80!",
    },
    "real_xiaomi_redmi_k90_hyperos.jpg": {
        "source_kind": "real_public",
        "source": "workspace://格式样张/14-jpg实况.jpg",
        "expected_brand": "XIAOMI",
        "expected_protocol": "XIAOMI_HYPEROS_V2",
        "expected_motion": True,
        "notes": "Real 2026 Xiaomi REDMI K90 Pro Max HyperOS JPEG (Google V2 + SEF mpv3 75B trailer + Xiaomi EXIF/MakerNote)",
    },
    "crafted_pixel_heic_mpvd_v2.heic": {
        "source_kind": "spec_crafted",
        "source": "Android Motion Photo Format v1.0 ISOBMFF mpvd spec",
        "expected_brand": "GOOGLE_PIXEL",
        "expected_protocol": "GOOGLE_MPVD_HEIC",
        "expected_motion": True,
        "notes": "Standard Android HEIC Motion Photo with top-level mpvd box (no sefd)",
    },
    "crafted_google_v2_rdf_child_syntax.jpg": {
        "source_kind": "spec_crafted",
        "source": "Android Motion Photo V2 XMP <rdf:li> child-element syntax",
        "expected_brand": "GOOGLE_PIXEL",
        "expected_protocol": "GOOGLE_MOTION_V2",
        "expected_motion": True,
        "notes": "Tests <Item:Semantic>MotionPhoto</Item:Semantic><Item:Length>N</Item:Length> child XML form",
    },
    "crafted_oppo_coloros_olive_v2.jpg": {
        "source_kind": "spec_crafted",
        "source": "OPPO ColorOS OLive Photo V2 spec (OpCamera:OLivePhotoVersion=2 + MotionPhotoOwner=oplus)",
        "expected_brand": "OPPO",
        "expected_protocol": "OPPO_OLIVE_V2",
        "expected_motion": True,
        "notes": "OPPO/OnePlus/Realme OLive Photo V2 JPEG with OpCamera namespace & EXIF UserComment",
    },
    "crafted_oppo_coloros_ultrahdr_hevc.jpg": {
        "source_kind": "spec_crafted",
        "source": "OPPO ColorOS 15/16 ProXDR UltraHDR + OLive Photo HEVC spec",
        "expected_brand": "OPPO",
        "expected_protocol": "OPPO_OLIVE_V2",
        "expected_motion": True,
        "notes": "OnePlus/OPPO UltraHDR GainMap + OLive Photo HEVC JPEG",
    },
    "crafted_oppo_coloros_olive.heic": {
        "source_kind": "spec_crafted",
        "source": "OPPO ColorOS OLive Photo HEIC (mpvd + OpCamera XMP)",
        "expected_brand": "OPPO",
        "expected_protocol": "OPPO_OLIVE_HEIC",
        "expected_motion": True,
        "notes": "OPPO ColorOS HEIC OLive Photo with mpvd + OpCamera XMP",
    },
    "crafted_vivo_originos_single_x300.jpg": {
        "source_kind": "spec_crafted",
        "source": "vivo OriginOS X300 single-file spec (ZlcVivoSinglePlugin.kt / inspector_oppo_vivo.cpp)",
        "expected_brand": "VIVO",
        "expected_protocol": "VIVO_SINGLE_V2",
        "expected_motion": True,
        "notes": "vivo X300 OriginOS single-file JPEG with moov/lpex + trailing vivoMediaExtInfo/cameralbum! uuid box",
    },
    "crafted_vivo_originos_ultrahdr_single.jpg": {
        "source_kind": "spec_crafted",
        "source": "vivo OriginOS UltraHDR + single-file Live Photo spec",
        "expected_brand": "VIVO",
        "expected_protocol": "VIVO_SINGLE_V2",
        "expected_motion": True,
        "notes": "vivo/iQOO single-file UltraHDR GainMap + HEVC MP4 + vivo uuid trailer",
    },
    "crafted_vivo_originos_single.heic": {
        "source_kind": "spec_crafted",
        "source": "vivo OriginOS single-file HEIC (mpvd + EXIF Make=vivo + lpex)",
        "expected_brand": "VIVO",
        "expected_protocol": "VIVO_SINGLE_HEIC",
        "expected_motion": True,
        "notes": "vivo OriginOS single-file HEIC with mpvd + lpex",
    },
    "crafted_xiaomi_miui_legacy_v1.jpg": {
        "source_kind": "spec_crafted",
        "source": "Xiaomi MIUI Legacy MicroVideo V1 + MiCamera:XMPMeta spec",
        "expected_brand": "XIAOMI",
        "expected_protocol": "XIAOMI_MICROVIDEO_V1",
        "expected_motion": True,
        "notes": "Xiaomi MIUI legacy V1 JPEG with GCamera:MicroVideoOffset + MiCamera:XMPMeta",
    },
    "crafted_xiaomi_hyperos_heic.heic": {
        "source_kind": "spec_crafted",
        "source": "Xiaomi HyperOS HEIC Live Photo (mpvd + MiCamera/GCamera XMP)",
        "expected_brand": "XIAOMI",
        "expected_protocol": "XIAOMI_HYPEROS_HEIC",
        "expected_motion": True,
        "notes": "Xiaomi HyperOS HEIC Live Photo with mpvd",
    },
    "crafted_xiaomi_8k_hevc_live.jpg": {
        "source_kind": "spec_crafted",
        "source": "Xiaomi 8K (7680x4320) HEVC HyperOS Live Photo + SEF mpv3 dual-trailer",
        "expected_brand": "XIAOMI",
        "expected_protocol": "XIAOMI_HYPEROS_V2",
        "expected_motion": True,
        "notes": "Real 7680x4320 8K HEVC MP4 payload + SEF mpv3 75B trailer + Xiaomi EXIF",
    },
    "crafted_huawei_harmonyos_v6_live.jpg": {
        "source_kind": "spec_crafted",
        "source": "Huawei EMUI/HarmonyOS 60-byte ASCII trailer (v6_f + start:dur + LIVE_<len+20>)",
        "expected_brand": "HUAWEI",
        "expected_protocol": "HUAWEI_LIVE_FOOTER",
        "expected_motion": True,
        "notes": "Huawei HarmonyOS Moving Picture JPEG with NO XMP and exact 60B v6_f/LIVE_ trailer",
    },
    "crafted_huawei_harmonyos_minimal_20b.jpg": {
        "source_kind": "spec_crafted",
        "source": "Huawei legacy minimal 20-byte LIVE_ trailer without v6_f",
        "expected_brand": "HUAWEI",
        "expected_protocol": "HUAWEI_LIVE_FOOTER",
        "expected_motion": True,
        "notes": "Huawei legacy Moving Picture JPEG with minimal 20B LIVE_ trailer",
    },
    "crafted_huawei_emui_v3_plus1_quirk.jpg": {
        "source_kind": "spec_crafted",
        "source": "Huawei EMUI v3_f31_c +1B offset variance (verified in pulsejet/memories PR #1703)",
        "expected_brand": "HUAWEI",
        "expected_protocol": "HUAWEI_LIVE_FOOTER",
        "expected_motion": True,
        "notes": "Huawei EMUI v3_f31_c real-world quirk where LIVE_ length is off by +1B relative to ftyp",
    },
    # ---- Newly acquired real-world public camera samples (Wave 2: +23 real_public files!) ----
    "real_oppo_coloros15_ultrahdr.jpg": {
        "source_kind": "real_public",
        "source": "https://github.com/21Z121Z1/XDRemux/blob/main/fixtures/motion-photo/oppo/coloros15-ultrahdr-02.jpg",
        "expected_brand": "OPPO",
        "expected_protocol": "OPPO_OLIVE_V2",
        "expected_motion": True,
        "notes": "Real OPPO Find X8 Ultra ColorOS 15 UltraHDR OLive Photo with 2,572B trailing jxrs watermark metadata",
    },
    "real_oppo_coloros16_dualstream_ultrahdr.jpg": {
        "source_kind": "real_public",
        "source": "https://github.com/21Z121Z1/XDRemux/blob/main/fixtures/motion-photo/oppo/coloros16-dualstream-ultrahdr-01.jpg",
        "expected_brand": "OPPO",
        "expected_protocol": "OPPO_OLIVE_V2",
        "expected_motion": True,
        "notes": "Real OPPO Find X9 ColorOS 16 Dual-Stream 3840x3360 4K HDR OLive Photo (trims 1.73MB secondary stream + jxrs!)",
    },
    "real_vivo_single_sdr_01.jpg": {
        "source_kind": "real_public",
        "source": "https://github.com/21Z121Z1/XDRemux/blob/main/fixtures/motion-photo/vivo/android-v1-sdr-01.jpg",
        "expected_brand": "VIVO",
        "expected_protocol": "VIVO_SINGLE_V2",
        "expected_motion": True,
        "notes": "Real vivo S60 Series single-file Live Photo (VCamera:VMotionPhotoVersion=1 + 2,208B vivoMediaExtInfo/cameralbum! uuid)",
    },
    "real_vivo_single_sdr_02.jpg": {
        "source_kind": "real_public",
        "source": "https://github.com/21Z121Z1/XDRemux/blob/main/fixtures/motion-photo/vivo/android-v1-sdr-02.jpg",
        "expected_brand": "VIVO",
        "expected_protocol": "VIVO_SINGLE_V2",
        "expected_motion": True,
        "notes": "Real vivo 3840x2880 4K HEVC single-file Live Photo (VCamera:VMotionPhotoVersion=1 + 2,231B vivo uuid trailer)",
    },
    "real_xiaomi_ultrahdr_v1.jpg": {
        "source_kind": "real_public",
        "source": "https://github.com/21Z121Z1/XDRemux/blob/main/fixtures/motion-photo/xiaomi/android-v1-ultrahdr-01.jpg",
        "expected_brand": "XIAOMI",
        "expected_protocol": "XIAOMI_HYPEROS_V2",
        "expected_motion": True,
        "notes": "Real Xiaomi 2880x3840 4K HEVC UltraHDR HyperOS Motion Photo",
    },
    "real_xiaomi_mvimg_2025.jpg": {
        "source_kind": "real_public",
        "source": "https://github.com/Albresky/MotionPhoto2AppleLivePhoto/blob/main/android_xiaomi_motion_photo/MVIMG_20250625_165801.jpg",
        "expected_brand": "XIAOMI",
        "expected_protocol": "XIAOMI_MICROVIDEO_V1",
        "expected_motion": True,
        "notes": "Real Xiaomi 2025 hybrid JPEG (UltraHDR Container:Directory GainMap-only + MicroVideoOffset V1!)",
    },
    "real_xiaomi_mvimg_2026.jpg": {
        "source_kind": "real_public",
        "source": "https://github.com/Albresky/MotionPhoto2AppleLivePhoto/blob/main/android_xiaomi_motion_photo/MVIMG_20260324_220411.jpg",
        "expected_brand": "XIAOMI",
        "expected_protocol": "XIAOMI_HYPEROS_V2",
        "expected_motion": True,
        "notes": "Real Xiaomi 2026 HyperOS UltraHDR 3-item Container:Directory HEVC Motion Photo",
    },
    "real_samsung_ultrahdr_01.heic": {
        "source_kind": "real_public",
        "source": "https://github.com/21Z121Z1/XDRemux/blob/main/fixtures/motion-photo/samsung/heif-ultrahdr-01.heic",
        "expected_brand": "SAMSUNG",
        "expected_protocol": "SAMSUNG_MPVD_SEFD_HEIC",
        "expected_motion": True,
        "notes": "Real Samsung One UI 7 UltraHDR HEIC with 605KB sefd containing MotionPhoto_AutoPlay (0x0A33)!",
    },
    "real_samsung_ultrahdr_02.jpg": {
        "source_kind": "real_public",
        "source": "https://github.com/21Z121Z1/XDRemux/blob/main/fixtures/motion-photo/samsung/jpeg-ultrahdr-02.jpg",
        "expected_brand": "SAMSUNG",
        "expected_protocol": "SAMSUNG_SEF_JPEG",
        "expected_motion": True,
        "notes": "Real Samsung UltraHDR JPEG with TWO embedded MP4s (0x0A33 MotionPhoto_AutoPlay + 0x0A30 MotionPhoto_Data)",
    },
    "real_samsung_oneui5.jpg": {
        "source_kind": "real_public",
        "source": "https://github.com/immich-app/test-assets/blob/main/formats/motionphoto/samsung-one-ui-5.jpg",
        "expected_brand": "SAMSUNG",
        "expected_protocol": "SAMSUNG_SEF_JPEG",
        "expected_motion": True,
        "notes": "Real Samsung One UI 5 JPEG Motion Photo",
    },
    "real_samsung_oneui6.heic": {
        "source_kind": "real_public",
        "source": "https://github.com/immich-app/test-assets/blob/main/formats/motionphoto/samsung-one-ui-6.heic",
        "expected_brand": "SAMSUNG",
        "expected_protocol": "SAMSUNG_MPVD_SEFD_HEIC",
        "expected_motion": True,
        "notes": "Real Samsung One UI 6 HEIC Motion Photo (mpvd + sibling sefd mpv2)",
    },
    "real_samsung_a34_mpv2.jpg": {
        "source_kind": "real_public",
        "source": "https://github.com/NightMean/MotionPhotoSamples/blob/main/Samsung%20Motion%20Photo/Galaxy%20A34%205G%20-%20MP%2C%20no%20HDR%2C%20Google%20MP%20header%2C%20Samsung%20mpv2%20trailer.jpg",
        "expected_brand": "SAMSUNG",
        "expected_protocol": "SAMSUNG_SEF_JPEG",
        "expected_motion": True,
        "notes": "Real Galaxy A34 5G JPEG Motion Photo (Primary Item:Length non-zero + SEF mpv2)",
    },
    "real_samsung_s20fe_mpv2.heif": {
        "source_kind": "real_public",
        "source": "https://github.com/NightMean/MotionPhotoSamples/blob/main/Samsung%20Motion%20Photo/Galaxy%20S20FE%20-%20MP%2C%20no%20HDR%2C%20Google%20MP%20header%2C%20Samsung%20mpv2%20trailer.heif",
        "expected_brand": "SAMSUNG",
        "expected_protocol": "SAMSUNG_MPVD_SEFD_HEIC",
        "expected_motion": True,
        "notes": "Real Galaxy S20FE .heif Motion Photo (nested sefd inside mpvd)",
    },
    "real_samsung_smartswitch_heic.heic": {
        "source_kind": "real_public",
        "source": "https://github.com/immich-app/immich/issues/31289 (Smart Switch migrated Apple Live Photo -> Samsung HEIC)",
        "expected_brand": "SAMSUNG",
        "expected_protocol": "SAMSUNG_SEFD_LEGACY_HEIC",
        "expected_motion": True,
        "notes": "Real Samsung Smart Switch migrated HEIC (EXIF Make=Apple, raw QuickTime ftypqt + pcm_s16le inside sefd!)",
    },
    "real_samsung_2026_lpc.heic": {
        "source_kind": "real_public",
        "source": "https://github.com/wszqkzqk/live-photo-conv/issues/83 (20261005_141341.heic)",
        "expected_brand": "SAMSUNG",
        "expected_protocol": "SAMSUNG_MPVD_SEFD_HEIC",
        "expected_motion": True,
        "notes": "Real 2026 Samsung HEIC (nested sefd inside mpvd, failed XMPOffsetNotFoundWarning in other tools)",
    },
    "real_pixel2_2018_mvimg.jpg": {
        "source_kind": "real_public",
        "source": "https://commons.wikimedia.org/wiki/File:MVIMG_20180211_141455.jpg",
        "expected_brand": "GOOGLE_PIXEL",
        "expected_protocol": "GOOGLE_MICROVIDEO_V1",
        "expected_motion": True,
        "notes": "Real 2018 Google Pixel 2 MVIMG V1 MicroVideoOffset JPEG",
    },
    "real_pixel6pro_immich.jpg": {
        "source_kind": "real_public",
        "source": "https://github.com/immich-app/test-assets/blob/main/formats/motionphoto/pixel-6-pro.jpg",
        "expected_brand": "GOOGLE_PIXEL",
        "expected_protocol": "GOOGLE_MOTION_V2",
        "expected_motion": True,
        "notes": "Real Pixel 6 Pro UltraHDR + Motion Photo V2",
    },
    "real_pixel8a_immich.jpg": {
        "source_kind": "real_public",
        "source": "https://github.com/immich-app/test-assets/blob/main/formats/motionphoto/pixel-8a.jpg",
        "expected_brand": "GOOGLE_PIXEL",
        "expected_protocol": "GOOGLE_MOTION_V2",
        "expected_motion": True,
        "notes": "Real Pixel 8a UltraHDR + Motion Photo V2 with 64-bit extended mdat box (size==1)!",
    },
    "real_pixel_2021_mp.jpg": {
        "source_kind": "real_public",
        "source": "https://github.com/Albresky/MotionPhoto2AppleLivePhoto/blob/main/google_pixel_motion_photo/PXL_20210708_055922891.MP.jpg",
        "expected_brand": "OPPO",
        "expected_protocol": "GOOGLE_MOTION_V2",
        "expected_motion": True,
        "notes": "Real OnePlus phone shooting Google Camera Motion Photo V2 (Make=OnePlus, no OpCamera namespace)",
    },
    "real_androidx_sample_mp.heic": {
        "source_kind": "real_public",
        "source": "https://github.com/androidx/media/blob/release/libraries/test_data/src/test/assets/media/heif/sample_MP.heic",
        "expected_brand": "GOOGLE_PIXEL",
        "expected_protocol": "GOOGLE_MPVD_HEIC",
        "expected_motion": True,
        "notes": "Official Google AndroidX Media3 HEIC Motion Photo (64-bit extended mpvd box header = 16B!)",
    },
    "real_androidx_pixel_2hevc.jpg": {
        "source_kind": "real_public",
        "source": "https://github.com/androidx/media/blob/release/libraries/test_data/src/test/assets/media/jpeg/pixel-motion-photo-2-hevc-tracks.jpg",
        "expected_brand": "GOOGLE_PIXEL",
        "expected_protocol": "GOOGLE_MOTION_V2",
        "expected_motion": True,
        "notes": "Official Google AndroidX Media3 Pixel Motion Photo with 2 HEVC video tracks",
    },
    "real_androidx_pixel_noexif.jpg": {
        "source_kind": "real_public",
        "source": "https://github.com/androidx/media/blob/release/libraries/test_data/src/test/assets/media/jpeg/pixel-motion-photo-without-exif-shortened.jpg",
        "expected_brand": "GOOGLE_PIXEL",
        "expected_protocol": "GOOGLE_MOTION_V2",
        "expected_motion": True,
        "notes": "Official Google AndroidX Media3 Pixel Motion Photo with EXIF stripped",
    },
    "neg_real_androidx_video_removed.jpg": {
        "source_kind": "real_public",
        "source": "https://github.com/androidx/media/blob/release/libraries/test_data/src/test/assets/media/jpeg/pixel-motion-photo-video-removed-shortened.jpg",
        "expected_brand": None,
        "expected_protocol": None,
        "expected_motion": False,
        "notes": "Official AndroidX negative control: MotionPhoto='1' XMP present but MP4 video was stripped",
    },
    "crafted_huawei_harmonyos_heic_free.heic": {
        "source_kind": "spec_crafted",
        "source": "Huawei HarmonyOS HEIC trailing 'free' box envelope (huawei_conformance.cpp)",
        "expected_brand": "HUAWEI",
        "expected_protocol": "HUAWEI_HEIC_FREE_LIVE",
        "expected_motion": True,
        "notes": "Huawei HarmonyOS HEIC with MP4 + 60B v6_f/LIVE_ trailer wrapped inside trailing 'free' box",
    },
    "crafted_honor_magicos_v2_live.jpg": {
        "source_kind": "spec_crafted",
        "source": "Honor MagicOS 60-byte ASCII trailer (v2_f + start:dur + LIVE_<len+20> + HiHonor_OfflineData)",
        "expected_brand": "HONOR",
        "expected_protocol": "HONOR_LIVE_FOOTER",
        "expected_motion": True,
        "notes": "Honor MagicOS Moving Picture JPEG with HiHonor_OfflineData pre-gap and v2_f/LIVE_ trailer",
    },
    "crafted_honor_magicos_heic_free.heic": {
        "source_kind": "spec_crafted",
        "source": "Honor MagicOS HEIC trailing 'free' box envelope with v2_f/LIVE_ trailer",
        "expected_brand": "HONOR",
        "expected_protocol": "HONOR_HEIC_FREE_LIVE",
        "expected_motion": True,
        "notes": "Honor MagicOS HEIC with MP4 + 60B v2_f/LIVE_ trailer wrapped inside trailing 'free' box",
    },
    "neg_real_pixel8_ultrahdr_only.jpg": {
        "source_kind": "real_public",
        "source": "https://github.com/ente-io/motion_photos/blob/main/assets/pixel_8.jpg",
        "expected_brand": None,
        "expected_protocol": None,
        "expected_motion": False,
        "notes": "Negative control: Real Pixel 8 UltraHDR JPEG (Primary+GainMap, NO MotionPhoto)",
    },
    "neg_plain_jpeg.jpg": {
        "source_kind": "spec_crafted",
        "source": "Ordinary JPEG negative control",
        "expected_brand": None,
        "expected_protocol": None,
        "expected_motion": False,
        "notes": "Negative control: Plain JPEG",
    },
    "neg_disabled_motionphoto_zero.jpg": {
        "source_kind": "spec_crafted",
        "source": "Explicit GCamera:MotionPhoto='0' negative control",
        "expected_brand": None,
        "expected_protocol": None,
        "expected_motion": False,
        "notes": "Negative control: MotionPhoto='0' explicitly disabled even with trailing MP4 bytes",
    },
    "neg_truncated_corrupt_ftyp.jpg": {
        "source_kind": "spec_crafted",
        "source": "Corrupt/truncated ftyp without valid moov/mdat negative control",
        "expected_brand": None,
        "expected_protocol": None,
        "expected_motion": False,
        "notes": "Negative control: Declared MotionPhoto='1' with corrupt truncated MP4 tail",
    },
    "neg_plain_heic.heic": {
        "source_kind": "real_public",
        "source": "workspace://格式样张/09-heic-hdr.heic",
        "expected_brand": None,
        "expected_protocol": None,
        "expected_motion": False,
        "notes": "Negative control: Plain static HDR HEIC",
    },
    "neg_animated_heic_msf1.heic": {
        "source_kind": "real_public",
        "source": "workspace://格式样张/06-heic-animated.heic",
        "expected_brand": None,
        "expected_protocol": None,
        "expected_motion": False,
        "notes": "Negative control: Animated HEIC image sequence (msf1 + top-level moov)",
    },
    "neg_animated_avif.avif": {
        "source_kind": "real_public",
        "source": "workspace://格式样张/05-avif-animated.avif",
        "expected_brand": None,
        "expected_protocol": None,
        "expected_motion": False,
        "notes": "Negative control: Animated AVIF image sequence",
    },
}


@dataclass
class DetectionResult:
    brand: str
    protocol: str
    video_offset: int
    video_length: int
    trailing_bytes_trimmed: int
    presentation_timestamp_us: int


def parse_exif_make_hint(data: bytes) -> str:
    """Lightweight streaming-safe EXIF Make hint extraction from JPEG APP1 or HEIC meta/Exif."""
    pos = 0
    while True:
        idx = data.find(b"Exif\x00\x00", pos)
        if idx < 0 or idx + 14 > len(data):
            return ""
        pos = idx + 6
        tiff_start = idx + 6
        endian = data[tiff_start:tiff_start + 2]
        if endian == b"MM":
            bo = ">"
        elif endian == b"II":
            bo = "<"
        else:
            continue
        try:
            ifd0_off = struct.unpack(bo + "I", data[tiff_start + 4:tiff_start + 8])[0]
            ifd0 = tiff_start + ifd0_off
            if ifd0 + 2 > len(data):
                continue
            count = struct.unpack(bo + "H", data[ifd0:ifd0 + 2])[0]
            for i in range(min(count, 64)):
                eoff = ifd0 + 2 + i * 12
                if eoff + 12 > len(data):
                    break
                tag, typ, cnt, val = struct.unpack(bo + "HHII", data[eoff:eoff + 12])
                if tag == 0x010F and typ == 2 and 0 < cnt <= 128:
                    if cnt <= 4:
                        raw = data[eoff + 8:eoff + 8 + cnt]
                    else:
                        voff = tiff_start + val
                        raw = data[voff:voff + cnt]
                    make = raw.split(b"\x00", 1)[0].decode("ascii", errors="ignore").strip()
                    if make:
                        return make
        except Exception:
            continue
    return ""


def normalize_make_to_brand(make: str) -> str | None:
    m = make.lower()
    if not m:
        return None
    if any(k in m for k in ("xiaomi", "redmi", "poco", "blackshark")):
        return "XIAOMI"
    if any(k in m for k in ("oppo", "oneplus", "realme", "oplus")):
        return "OPPO"
    if any(k in m for k in ("vivo", "iqoo")):
        return "VIVO"
    if "samsung" in m:
        return "SAMSUNG"
    if "honor" in m:
        return "HONOR"
    if "huawei" in m:
        return "HUAWEI"
    if "google" in m or "pixel" in m:
        return "GOOGLE_PIXEL"
    return None


def walk_top_level_boxes(data: bytes, start: int = 0, limit: int | None = None) -> list[tuple[bytes, int, int, int]]:
    """Return list of (box_type, box_start, box_size, header_size)."""
    if limit is None:
        limit = len(data)
    boxes = []
    off = start
    steps = 0
    while off + 8 <= limit and steps < 512:
        steps += 1
        sz, bt = struct.unpack(">I4s", data[off:off + 8])
        hdr = 8
        if sz == 1:
            if off + 16 > limit:
                break
            sz = struct.unpack(">Q", data[off + 8:off + 16])[0]
            hdr = 16
        elif sz == 0:
            sz = limit - off
        if sz < hdr or off + sz > limit:
            break
        if not all(32 <= b <= 126 for b in bt):
            break
        boxes.append((bt, off, sz, hdr))
        off += sz
    return boxes


def validate_mp4_bounds(data: bytes, start: int, max_end: int) -> tuple[int, int] | None:
    """
    Core anti-false-positive & footer-trimming engine:
    Starting at `start`, walk top-level ISO-BMFF boxes up to `max_end`.
    Requirements:
      1. First box MUST be 'ftyp' with size >= 16 and major brand in MP4_VIDEO_BRANDS (not heic/avif/msf1).
      2. Must contain valid media structure: at least one 'mdat' AND at least one 'moov' (or 'moof').
      3. Stop immediately before any OEM non-MP4 box ('sefd') or OEM trailer 'uuid' box
         (e.g., vivoMediaExtInfo / cameralbum!) or raw ASCII/SEF trailer bytes.
    Returns exact (clean_video_start, clean_video_length) or None.
    """
    if start < 0 or start + 24 > max_end or max_end > len(data):
        return None
    sz0, bt0 = struct.unpack(">I4s", data[start:start + 8])
    if bt0 != b"ftyp" or sz0 < 16 or sz0 > 256 or start + sz0 > max_end:
        return None
    brand = data[start + 8:start + 12]
    if brand in NOT_VIDEO_BRANDS or brand not in MP4_VIDEO_BRANDS:
        return None

    off = start
    has_moov = False
    has_mdat = False
    clean_end = start
    steps = 0
    while off + 8 <= max_end and steps < 256:
        steps += 1
        sz, bt = struct.unpack(">I4s", data[off:off + 8])
        hdr = 8
        if sz == 1:
            if off + 16 > max_end:
                break
            sz = struct.unpack(">Q", data[off + 8:off + 16])[0]
            hdr = 16
        elif sz == 0:
            sz = max_end - off
        if sz < hdr or off + sz > max_end:
            break
        if bt not in VALID_MP4_TOP_BOXES:
            # Stop cleanly before Samsung 'sefd' or non-MP4 trailing footer!
            break
        if bt == b"uuid":
            # Strip trailing OEM trailer uuid boxes (vivo vivoMediaExtInfo / cameralbum!) if we already have complete MP4
            payload_head = data[off + hdr:min(off + sz, off + hdr + 64)]
            if has_moov and has_mdat and (b"vivoMediaExtInfo" in payload_head or b"cameralbum!" in data[off + hdr:off + sz]):
                break
        if bt in (b"moov", b"moof"):
            has_moov = True
        elif bt == b"mdat":
            has_mdat = True
        off += sz
        clean_end = off

    if not (has_moov and has_mdat) or clean_end <= start + 64:
        return None
    return (start, clean_end - start)


def extract_xmp_text(data: bytes, is_isobmff: bool) -> str:
    if not is_isobmff:
        head = data[:512 * 1024]
        xb = head.find(b"<x:xmpmeta")
        if xb < 0:
            xb = head.find(b"<xmpmeta")
        if xb < 0:
            return ""
        xe = head.find(b"</x:xmpmeta>", xb)
        if xe < 0:
            xe = head.find(b"</xmpmeta>", xb)
        return head[xb:(xe + 12 if xe >= 0 else min(len(head), xb + 65536))].decode("utf-8", errors="replace")
    else:
        # Walk top-level ISOBMFF boxes to inspect 'meta' and 'uuid' (even after multi-MB mdat!)
        chunks = []
        for bt, off, sz, hdr in walk_top_level_boxes(data):
            if bt in (b"meta", b"uuid"):
                box_bytes = data[off:off + sz]
                xb = box_bytes.find(b"<x:xmpmeta")
                if xb < 0:
                    xb = box_bytes.find(b"<xmpmeta")
                if xb >= 0:
                    xe = box_bytes.find(b"</x:xmpmeta>", xb)
                    if xe < 0:
                        xe = box_bytes.find(b"</xmpmeta>", xb)
                    chunks.append(box_bytes[xb:(xe + 12 if xe >= 0 else len(box_bytes))].decode("utf-8", errors="replace"))
        return "\n".join(chunks)


def parse_xmp_pts_us(xmp: str) -> int:
    for pat in (
        r'GCamera:MotionPhotoPresentationTimestampUs\s*=\s*["\'](-?\d+)["\']',
        r'OpCamera:MotionPhotoPrimaryPresentationTimestampUs\s*=\s*["\'](-?\d+)["\']',
        r'GCamera:MicroVideoPresentationTimestampUs\s*=\s*["\'](-?\d+)["\']',
    ):
        m = re.search(pat, xmp)
        if m:
            v = int(m.group(1))
            if v > 0:
                return v
    return 0


def parse_container_directory_motion_length(xmp: str) -> int | None:
    # Attr syntax: <Container:Item ... Item:Semantic="MotionPhoto" ... Item:Length="N" .../>
    for m in re.finditer(r"<Container:Item\b[^>]*>", xmp):
        tag = m.group(0)
        sem = re.search(r'(?:Item:Semantic|GContainer:ItemSemantic)\s*=\s*["\']([^"\']+)["\']', tag)
        if sem and sem.group(1).lower() == "motionphoto":
            lm = re.search(r'(?:Item:Length|GContainer:ItemLength)\s*=\s*["\'](\d+)["\']', tag)
            if lm:
                return int(lm.group(1))
    # Child element syntax: <rdf:li ...><Item:Semantic>MotionPhoto</Item:Semantic><Item:Length>N</Item:Length></rdf:li>
    for m in re.finditer(r"<rdf:li\b[^>]*>([\s\S]*?)</rdf:li>", xmp):
        body = m.group(1)
        sem = re.search(r"<(?:Item:Semantic|GContainer:ItemSemantic)\b[^>]*>\s*([^<\s]+)\s*</", body)
        if sem and sem.group(1).lower() == "motionphoto":
            lm = re.search(r"<(?:Item:Length|GContainer:ItemLength)\b[^>]*>\s*(\d+)\s*</", body)
            if lm:
                return int(lm.group(1))
    return None


def is_motion_explicitly_disabled(xmp: str) -> bool:
    if not xmp:
        return False
    m = re.search(r'\b(?:GCamera:|Camera:)?MotionPhoto\s*=\s*["\'](-?\d+)["\']', xmp)
    if m:
        return int(m.group(1)) <= 0
    mv = re.search(r'\b(?:GCamera:|Camera:)?MicroVideo\s*=\s*["\'](-?\d+)["\']', xmp)
    if mv and int(mv.group(1)) <= 0:
        return parse_container_directory_motion_length(xmp) is None
    return False


def parse_sef_trailer(buf: bytes, base_offset: int) -> dict[int, tuple[int, int, str]] | None:
    """
    Parse Samsung Extensible Format (SEFH ... SEFT) trailer at the end of `buf`.
    Returns {tag_type_u16: (abs_payload_offset, payload_length, name)} or None.
    """
    if len(buf) < 24 or buf[-4:] != b"SEFT":
        return None
    sefh_len = struct.unpack("<I", buf[-8:-4])[0]
    sefh_pos = len(buf) - 8 - sefh_len
    if sefh_pos < 0 or sefh_pos + 12 > len(buf) - 8 or buf[sefh_pos:sefh_pos + 4] != b"SEFH":
        return None
    _version, count = struct.unpack("<II", buf[sefh_pos + 4:sefh_pos + 12])
    if count == 0 or count > 128 or sefh_pos + 12 + count * 12 > len(buf) - 8:
        return None
    entries = {}
    for i in range(count):
        eoff = sefh_pos + 12 + i * 12
        _sub, tag_type, rel_off, entry_len = struct.unpack("<HHII", buf[eoff:eoff + 12])
        entry_start = sefh_pos - rel_off
        if entry_start < 0 or entry_start + 8 > sefh_pos or entry_len < 8:
            continue
        name_len = struct.unpack("<I", buf[entry_start + 4:entry_start + 8])[0]
        if name_len > 64 or entry_start + 8 + name_len > entry_start + entry_len:
            continue
        name = buf[entry_start + 8:entry_start + 8 + name_len].decode("ascii", errors="ignore")
        payload_off = base_offset + entry_start + 8 + name_len
        payload_len = entry_len - 8 - name_len
        entries[tag_type] = (payload_off, payload_len, name)
    return entries


def detect_motion_photo_reference(data: bytes) -> DetectionResult | None:
    """
    Decoupled 7-OEM Strategy Pipeline (1:1 reference for MotionPhoto.kt):
      Stage 0: Container sniffing + hard negative guards (animated msf1/avif, explicit MotionPhoto=0)
      Stage 1: Huawei / Honor LIVE_ footer strategy (JPEG & HEIC trailing 'free' box)
      Stage 2: HEIC/ISOBMFF box-graph strategies (mpvd, Samsung legacy sefd)
      Stage 3: OPPO OLive Photo strategy (OpCamera namespace)
      Stage 4: vivo Single-File strategy (Container:Directory + vivo uuid trailer / EXIF vivo / lpex)
      Stage 5: Xiaomi strategy (HyperOS V2 + optional SEF mpv3, MIUI Legacy V1 + MiCamera) — strict Make/MiCamera guard!
      Stage 6: Samsung JPEG SEF strategy (SEFH/SEFT 0x0A30 MotionPhoto_Data — never runs before Xiaomi guard!)
      Stage 7: Google Pixel / Standard Motion Photo V2 & MicroVideo V1 strategy
    """
    n = len(data)
    if n < 256:
        return None
    is_jpeg = data[:2] == b"\xff\xd8"
    is_isobmff = n >= 16 and data[4:8] == b"ftyp"
    if not (is_jpeg or is_isobmff):
        return None

    # Guard 0A: Reject animated HEIC/AVIF sequences (top-level moov or msf1/avis brand)
    top_boxes = []
    if is_isobmff:
        ftyp_sz = struct.unpack(">I", data[:4])[0]
        ftyp_slice = data[8:min(ftyp_sz, 64)]
        brands = [ftyp_slice[i:i + 4] for i in range(0, len(ftyp_slice) - 3, 4)]
        if b"msf1" in brands or b"avis" in brands:
            return None
        top_boxes = walk_top_level_boxes(data)
        if any(bt == b"moov" for bt, _, _, _ in top_boxes):
            return None

    xmp = extract_xmp_text(data, is_isobmff)
    if is_motion_explicitly_disabled(xmp):
        return None

    make_str = parse_exif_make_hint(data)
    make_brand = normalize_make_to_brand(make_str)
    pts_us = parse_xmp_pts_us(xmp)

    # ---------------- STRATEGY 1: Huawei / Honor LIVE_ Footer (JPEG & HEIC 'free' envelope) ----------------
    if n >= 80:
        tail60 = data[-60:]
        tag20 = tail60[:20].decode("ascii", errors="ignore").rstrip(" \x00")
        live20 = tail60[40:60].decode("ascii", errors="ignore").rstrip(" \x00")
        if live20.startswith("LIVE_") and live20[5:].isdigit():
            raw_len = int(live20[5:])
            for footer_size in (60, 40, 20, 80):
                video_max_end = n - footer_size
                if video_max_end <= 64:
                    continue
                for cand_len in (raw_len - 20, raw_len):
                    if cand_len <= 64:
                        continue
                    vid_off = video_max_end - cand_len
                    if vid_off < 16:
                        continue
                    validated = validate_mp4_bounds(data, vid_off, video_max_end)
                    if not validated:
                        # ±64B calibration window for real-world Huawei v3_f31_c +1B offset variance (memories#1703)
                        w_lo = max(4, vid_off - 64)
                        w_hi = min(video_max_end - 12, vid_off + 64)
                        pos = data.find(b"ftyp", w_lo, w_hi)
                        if pos >= 4:
                            validated = validate_mp4_bounds(data, pos - 4, video_max_end)
                    if validated:
                        v_off, v_len = validated
                        is_honor = (
                            (footer_size == 60 and tag20.startswith("v2_f"))
                            or make_brand == "HONOR"
                            or b"HiHonor_" in data[max(0, v_off - 4096):v_off]
                        )
                        if is_isobmff:
                            proto = "HONOR_HEIC_FREE_LIVE" if is_honor else "HUAWEI_HEIC_FREE_LIVE"
                        else:
                            proto = "HONOR_LIVE_FOOTER" if is_honor else "HUAWEI_LIVE_FOOTER"
                        return DetectionResult(
                            brand="HONOR" if is_honor else "HUAWEI",
                            protocol=proto,
                            video_offset=v_off,
                            video_length=v_len,
                            trailing_bytes_trimmed=n - (v_off + v_len),
                            presentation_timestamp_us=pts_us,
                        )

    # ---------------- STRATEGY 2: HEIC / ISOBMFF Box-Graph (mpvd / sefd) ----------------
    if is_isobmff:
        mpvd_box = next((b for b in top_boxes if b[0] == b"mpvd"), None)
        sefd_box = next((b for b in top_boxes if b[0] == b"sefd"), None)

        # 2A. Standard / Samsung / OPPO / Xiaomi / vivo HEIC with top-level 'mpvd' box
        if mpvd_box is not None:
            _, m_off, m_sz, m_hdr = mpvd_box
            v_start = m_off + m_hdr
            v_limit = m_off + m_sz
            validated = validate_mp4_bounds(data, v_start, v_limit)
            if validated:
                v_off, v_len = validated
                has_nested_sefd = (v_off + v_len + 8 <= v_limit and data[v_off + v_len + 4:v_off + v_len + 8] == b"sefd")
                has_sefd = sefd_box is not None or has_nested_sefd
                if "OpCamera:" in xmp or "ns.oplus.com" in xmp or make_brand == "OPPO":
                    brand, proto = "OPPO", "OPPO_OLIVE_HEIC"
                elif make_brand == "XIAOMI" or "MiCamera:" in xmp or "ns.xiaomi.com" in xmp:
                    brand, proto = "XIAOMI", "XIAOMI_HYPEROS_HEIC"
                elif make_brand == "VIVO" or b"lpex" in data[v_off:v_off + v_len]:
                    brand, proto = "VIVO", "VIVO_SINGLE_HEIC"
                elif has_sefd or make_brand == "SAMSUNG":
                    brand, proto = "SAMSUNG", "SAMSUNG_MPVD_SEFD_HEIC"
                else:
                    brand, proto = (make_brand or "GOOGLE_PIXEL"), "GOOGLE_MPVD_HEIC"
                return DetectionResult(
                    brand=brand,
                    protocol=proto,
                    video_offset=v_off,
                    video_length=v_len,
                    trailing_bytes_trimmed=n - (v_off + v_len),
                    presentation_timestamp_us=pts_us,
                )

        # 2B. Samsung Legacy HEIC (Galaxy S20): NO mpvd, raw MP4 directly inside top-level 'sefd' box!
        if sefd_box is not None:
            _, s_off, s_sz, s_hdr = sefd_box
            sefd_payload = data[s_off + s_hdr:s_off + s_sz]
            entries = parse_sef_trailer(sefd_payload, s_off + s_hdr)
            if entries and 0x0A30 in entries:
                mp_off, mp_len, _ = entries[0x0A30]
                validated = validate_mp4_bounds(data, mp_off, min(n, mp_off + mp_len))
                if validated:
                    v_off, v_len = validated
                    return DetectionResult(
                        brand="SAMSUNG",
                        protocol="SAMSUNG_SEFD_LEGACY_HEIC",
                        video_offset=v_off,
                        video_length=v_len,
                        trailing_bytes_trimmed=n - (v_off + v_len),
                        presentation_timestamp_us=pts_us,
                    )
        return None

    # ---------------- JPEG STRATEGIES (Strictly Ordered & Decoupled!) ----------------
    def resolve_declared_length(declared_len: int) -> tuple[int, int] | None:
        if declared_len <= 64 or declared_len >= n:
            return None
        guess = n - declared_len
        # First check exact offset (O(1))
        exact = validate_mp4_bounds(data, guess, n)
        if exact:
            return exact
        # Small ±4KB tolerance for padding mismatch
        w_start = max(4, guess - 4096)
        w_end = min(n - 12, guess + 4096)
        idx = w_start
        best = None
        best_dist = 1 << 30
        while True:
            pos = data.find(b"ftyp", idx, w_end)
            if pos < 0:
                break
            cand = validate_mp4_bounds(data, pos - 4, n)
            if cand:
                d = abs(cand[0] - guess)
                if d < best_dist:
                    best_dist = d
                    best = cand
            idx = pos + 4
        return best

    # Pre-parse common XMP lengths
    dir_len = parse_container_directory_motion_length(xmp)
    micro_m = re.search(r'\b(?:GCamera:)?MicroVideoOffset\s*=\s*["\'](\d+)["\']', xmp)
    micro_len = int(micro_m.group(1)) if micro_m else None
    op_len_m = re.search(r'\bOpCamera:VideoLength\s*=\s*["\'](\d+)["\']', xmp)
    op_len = int(op_len_m.group(1)) if op_len_m else None

    # STRATEGY 3: OPPO / OnePlus / Realme OLive Photo (OpCamera namespace)
    if "OpCamera:" in xmp or "ns.oplus.com" in xmp:
        for cand_len in (dir_len, op_len):
            if cand_len:
                validated = resolve_declared_length(cand_len)
                if validated:
                    v_off, v_len = validated
                    return DetectionResult("OPPO", "OPPO_OLIVE_V2", v_off, v_len, n - (v_off + v_len), pts_us)

    # STRATEGY 4: vivo Single-File (OriginOS X300/S60 VCamera namespace OR uuid vivoMediaExtInfo/cameralbum! OR EXIF Make=vivo)
    tail_probe = data[max(0, n - 16384):]
    vivo_magic = bytes([0x1B, 0x2A, 0x39, 0x48, 0x57, 0x66, 0x75, 0x84, 0x93, 0xA2, 0xB3])
    has_vivo_trailer = (b"cameralbum!" in tail_probe) and (b"vivoMediaExtInfo" in tail_probe or vivo_magic in tail_probe)
    has_vivo_xmp = ("VCamera:" in xmp or "ns.vivo.com" in xmp)
    if (has_vivo_trailer or has_vivo_xmp or make_brand == "VIVO") and (dir_len or micro_len):
        validated = resolve_declared_length(dir_len or micro_len)
        if validated:
            v_off, v_len = validated
            return DetectionResult("VIVO", "VIVO_SINGLE_V2", v_off, v_len, n - (v_off + v_len), pts_us)

    # STRATEGY 5: Xiaomi (HyperOS V2 w/ optional SEF mpv3 + MIUI V1 w/ MiCamera) — MUST precede Samsung SEF!
    is_xiaomi = (make_brand == "XIAOMI" or "MiCamera:" in xmp or "ns.xiaomi.com" in xmp)
    if is_xiaomi:
        if dir_len:
            validated = resolve_declared_length(dir_len)
            if validated:
                v_off, v_len = validated
                return DetectionResult("XIAOMI", "XIAOMI_HYPEROS_V2", v_off, v_len, n - (v_off + v_len), pts_us)
        if micro_len:
            validated = resolve_declared_length(micro_len)
            if validated:
                v_off, v_len = validated
                return DetectionResult("XIAOMI", "XIAOMI_MICROVIDEO_V1", v_off, v_len, n - (v_off + v_len), pts_us)

    # STRATEGY 6: Samsung JPEG SEF (SEFH/SEFT 0x0A30 MotionPhoto_Data — handles legacy no-XMP & One UI mpv2/mpv3)
    if data[-4:] == b"SEFT":
        # Parse SEF footer from the last 256KB window (zero full-file scan needed for SEFH!)
        # Note: in JPEG SEF, MotionPhoto_Data offset is relative to SEFH so we resolve against full file size.
        sefh_len = struct.unpack("<I", data[-8:-4])[0]
        sefh_pos = n - 8 - sefh_len
        if 0 <= sefh_pos and data[sefh_pos:sefh_pos + 4] == b"SEFH":
            _ver, cnt = struct.unpack("<II", data[sefh_pos + 4:sefh_pos + 12])
            for i in range(min(cnt, 128)):
                eoff = sefh_pos + 12 + i * 12
                if eoff + 12 > n - 8:
                    break
                _sub, tag_type, rel_off, entry_len = struct.unpack("<HHII", data[eoff:eoff + 12])
                if tag_type == 0x0A30:
                    entry_start = sefh_pos - rel_off
                    if 0 <= entry_start and entry_start + 8 <= sefh_pos:
                        name_len = struct.unpack("<I", data[entry_start + 4:entry_start + 8])[0]
                        mp_off = entry_start + 8 + name_len
                        mp_max_end = min(sefh_pos, entry_start + entry_len)
                        validated = validate_mp4_bounds(data, mp_off, mp_max_end)
                        if validated:
                            v_off, v_len = validated
                            brand = make_brand if make_brand in ("XIAOMI", "OPPO", "VIVO") else "SAMSUNG"
                            return DetectionResult(brand, "SAMSUNG_SEF_JPEG", v_off, v_len, n - (v_off + v_len), pts_us)

    # STRATEGY 7: Google Pixel / Standard Android Motion Photo V2 & MicroVideo V1
    if dir_len:
        validated = resolve_declared_length(dir_len)
        if validated:
            v_off, v_len = validated
            return DetectionResult(make_brand or "GOOGLE_PIXEL", "GOOGLE_MOTION_V2", v_off, v_len, n - (v_off + v_len), pts_us)
    if micro_len:
        validated = resolve_declared_length(micro_len)
        if validated:
            v_off, v_len = validated
            return DetectionResult(make_brand or "GOOGLE_PIXEL", "GOOGLE_MICROVIDEO_V1", v_off, v_len, n - (v_off + v_len), pts_us)

    return None


def probe_mp4_with_ffprobe(mp4_bytes: bytes) -> dict:
    with tempfile.NamedTemporaryFile(suffix=".mp4", delete=False) as tf:
        tf.write(mp4_bytes)
        tmp_path = pathlib.Path(tf.name)
    try:
        res = subprocess.run(
            ["ffprobe", "-v", "error", "-show_format", "-show_streams", "-of", "json", str(tmp_path)],
            capture_output=True, text=True, timeout=15,
        )
        if res.returncode != 0:
            return {"ok": False, "error": res.stderr.strip()}
        info = json.loads(res.stdout)
        vstreams = [s for s in info.get("streams", []) if s.get("codec_type") == "video"]
        astreams = [s for s in info.get("streams", []) if s.get("codec_type") == "audio"]
        if not vstreams:
            return {"ok": False, "error": "no video stream"}
        vs = vstreams[0]
        fps_str = vs.get("avg_frame_rate") or vs.get("r_frame_rate") or "0/1"
        try:
            num, den = fps_str.split("/")
            fps = round(float(num) / float(den), 2) if float(den) > 0 else 0.0
        except Exception:
            fps = 0.0
        dur = float(info.get("format", {}).get("duration") or vs.get("duration") or 0.0)
        return {
            "ok": True,
            "video_codec": vs.get("codec_name"),
            "width": int(vs.get("width") or 0),
            "height": int(vs.get("height") or 0),
            "fps": fps,
            "duration_sec": round(dur, 3),
            "has_audio": len(astreams) > 0,
            "audio_codec": astreams[0].get("codec_name") if astreams else None,
        }
    finally:
        tmp_path.unlink(missing_ok=True)


def main() -> None:
    manifest = []
    failures = []

    files = sorted(
        p for p in SAMPLES_DIR.iterdir()
        if p.is_file() and p.suffix.lower() in (".jpg", ".jpeg", ".heic", ".heif", ".avif")
    )

    print(f"Analyzing {len(files)} samples in {SAMPLES_DIR}...\n")
    print(f"{'FILE':44} {'KIND':12} {'BRAND':13} {'PROTOCOL':24} {'OFFSET':>9} {'LEN':>9} {'TRIM':>5} {'VIDEO'}")
    print("-" * 145)

    for p in files:
        data = p.read_bytes()
        prov = PROVENANCE.get(p.name, {
            "source_kind": "unknown",
            "source": "",
            "expected_brand": None,
            "expected_protocol": None,
            "expected_motion": False,
            "notes": "",
        })
        det = detect_motion_photo_reference(data)
        make_str = parse_exif_make_hint(data)
        container = "JPEG" if data[:2] == b"\xff\xd8" else (
            f"ISOBMFF({data[8:12].decode('ascii', errors='ignore')})" if len(data) > 12 and data[4:8] == b"ftyp" else "OTHER"
        )

        video_probe = None
        if det is not None:
            video_probe = probe_mp4_with_ffprobe(data[det.video_offset:det.video_offset + det.video_length])

        # Assertions against ground truth
        exp_motion = prov["expected_motion"]
        ok = True
        err_msgs = []
        if exp_motion and det is None:
            ok = False
            err_msgs.append("MISSED motion photo (returned None)")
        elif not exp_motion and det is not None:
            ok = False
            err_msgs.append(f"FALSE POSITIVE detected as {det.brand}/{det.protocol}")
        elif exp_motion and det is not None:
            if prov["expected_brand"] and det.brand != prov["expected_brand"]:
                ok = False
                err_msgs.append(f"BRAND MISMATCH: got {det.brand}, want {prov['expected_brand']}")
            if prov["expected_protocol"] and det.protocol != prov["expected_protocol"]:
                ok = False
                err_msgs.append(f"PROTOCOL MISMATCH: got {det.protocol}, want {prov['expected_protocol']}")
            if not video_probe or not video_probe.get("ok"):
                ok = False
                err_msgs.append(f"FFPROBE FAILED: {video_probe}")

        if not ok:
            failures.append((p.name, "; ".join(err_msgs)))

        v_desc = "-"
        if video_probe and video_probe.get("ok"):
            v_desc = f"{video_probe['video_codec']} {video_probe['width']}x{video_probe['height']} @{video_probe['fps']}fps {video_probe['duration_sec']}s"
        elif video_probe:
            v_desc = f"ERR:{video_probe.get('error')}"

        print(
            f"{p.name:44} {prov['source_kind']:12} {(det.brand if det else 'NONE'):13} "
            f"{(det.protocol if det else '-'):24} {(det.video_offset if det else 0):9d} "
            f"{(det.video_length if det else 0):9d} {(det.trailing_bytes_trimmed if det else 0):5d} {v_desc}"
        )

        entry = {
            "file": p.name,
            "size_bytes": len(data),
            "container": container,
            "exif_make": make_str,
            "source_kind": prov["source_kind"],
            "source": prov["source"],
            "notes": prov["notes"],
            "expected_motion": exp_motion,
            "detected": asdict(det) if det else None,
            "ffprobe": video_probe,
            "verified_ok": ok,
        }
        manifest.append(entry)

    manifest_path = SAMPLES_DIR / "MANIFEST.json"
    manifest_path.write_text(json.dumps(manifest, indent=2, ensure_ascii=False), encoding="utf-8")

    real_cnt = sum(1 for m in manifest if m["source_kind"] == "real_public")
    crafted_cnt = sum(1 for m in manifest if m["source_kind"] == "spec_crafted")
    pos_cnt = sum(1 for m in manifest if m["expected_motion"])
    neg_cnt = sum(1 for m in manifest if not m["expected_motion"])
    print("\n" + "=" * 100)
    print(f"SUMMARY: total={len(manifest)} (real_public={real_cnt}, spec_crafted={crafted_cnt} | positive={pos_cnt}, negative={neg_cnt})")
    print(f"MANIFEST written to: {manifest_path}")
    if failures:
        print(f"FAILURES ({len(failures)}):")
        for fn, msg in failures:
            print(f"  [FAIL] {fn}: {msg}")
        sys.exit(1)
    else:
        print("ALL 100% SAMPLES PASSED BINARY VALIDATION + FFPROBE PLAYABILITY + ZERO FALSE POSITIVES!")


if __name__ == "__main__":
    main()
