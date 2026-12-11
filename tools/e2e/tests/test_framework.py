"""Comprehensive host-side unit tests for the Agallary E2E framework."""

from __future__ import annotations

import datetime as dt
import json
import os
import shutil
import struct
import subprocess
import sys
import tempfile
import types
import unittest
from pathlib import Path
from unittest import mock

from lxml import etree
from PIL import Image, ImageDraw, ImageOps

_E2E_ROOT = Path(__file__).resolve().parents[1]
if str(_E2E_ROOT) not in sys.path:
    sys.path.insert(0, str(_E2E_ROOT))

from agallary_e2e.adb_driver import AdbDriver
from agallary_e2e.config import E2EConfig, resolve_ffmpeg
from agallary_e2e.fixtures import FixtureManager, compute_sha256, validate_raw_magic, validate_raw_manifest
from agallary_e2e.image_probe import ImageProbe
from agallary_e2e.models import CaseResult, FeatureId, RunContext, Status, Tier
from agallary_e2e.registry import (
    clear_registry,
    discover_cases,
    filter_cases,
    get_registered_cases,
    register_case,
)


class TestConfig(unittest.TestCase):
    def test_default_paths_and_thresholds(self) -> None:
        cfg = E2EConfig.default()
        self.assertTrue(cfg.repo_root.exists())
        self.assertTrue(cfg.samples_dir.exists(), f"Missing samples_dir: {cfg.samples_dir}")
        self.assertTrue(cfg.r12_mix_dir.exists(), f"Missing r12_mix_dir: {cfg.r12_mix_dir}")
        self.assertEqual(cfg.debug_pkg, "com.agallary.debug")
        self.assertEqual(cfg.bench_pkg, "com.agallary.benchmark")
        self.assertEqual(cfg.tile_min_pixels, 24_000_000)
        self.assertEqual(cfg.tile_min_side, 6000)

    def test_avd_profiles_and_dual_selectors(self) -> None:
        cfg = E2EConfig.default()
        std_cmd = cfg.avd_standard.build_command(cfg.emulator_path)
        self.assertIn("-cores", std_cmd)
        self.assertEqual(std_cmd[std_cmd.index("-cores") + 1], "4")
        self.assertEqual(std_cmd[std_cmd.index("-memory") + 1], "3072")
        self.assertEqual(std_cmd[std_cmd.index("-gpu") + 1], "host")

        low_cmd = cfg.avd_low_end.build_command(cfg.emulator_path)
        self.assertEqual(low_cmd[low_cmd.index("-cores") + 1], "2")
        self.assertEqual(low_cmd[low_cmd.index("-memory") + 1], "1536")
        self.assertEqual(low_cmd[low_cmd.index("-gpu") + 1], "swiftshader")

        self.assertIn("更多信息", cfg.selectors.more_info_descs)
        self.assertIn("详细信息", cfg.selectors.more_info_descs)
        self.assertIn("硬件解码", cfg.selectors.forbidden_r1_top_badges)
        self.assertIn("全盘扫描", cfg.selectors.settings_forbidden_fullscan_switch)

    def test_ffmpeg_fallback_order(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_dir = Path(tmp)
            env_ff = tmp_dir / "env_ffmpeg.exe"
            env_ff.write_bytes(b"stub")
            def_ff = tmp_dir / "def_ffmpeg.exe"
            def_ff.write_bytes(b"stub")

            # 1. E2E_FFMPEG wins
            resolved = resolve_ffmpeg(
                env_getter=lambda k: str(env_ff) if k == "E2E_FFMPEG" else None,
                default_install_path=def_ff,
                which_fn=lambda _: "which_ffmpeg.exe",
            )
            self.assertEqual(resolved, str(env_ff))

            # 2. Default install path wins when env unset
            resolved2 = resolve_ffmpeg(
                env_getter=lambda _: None,
                default_install_path=def_ff,
                which_fn=lambda _: "which_ffmpeg.exe",
            )
            self.assertEqual(resolved2, str(def_ff))

            # 3. shutil.which wins when default missing
            missing = tmp_dir / "nope.exe"
            resolved3 = resolve_ffmpeg(
                env_getter=lambda _: None,
                default_install_path=missing,
                which_fn=lambda _: "which_ffmpeg.exe",
            )
            self.assertEqual(resolved3, "which_ffmpeg.exe")

            # 4. imageio_ffmpeg fallback
            resolved4 = resolve_ffmpeg(
                env_getter=lambda _: None,
                default_install_path=missing,
                which_fn=lambda _: None,
            )
            self.assertTrue(Path(resolved4).exists())


class TestModelsAndRegistry(unittest.TestCase):
    def setUp(self) -> None:
        self._saved_cases = list(get_registered_cases())
        clear_registry()

    def tearDown(self) -> None:
        clear_registry()
        for tc in self._saved_cases:
            register_case(
                case_id=tc.case_id,
                tier=tc.tier,
                features=tc.features,
                title=tc.title,
                description=tc.description,
                requires_low_end=tc.requires_low_end,
                requires_arm64_for_full_raw=tc.requires_arm64_for_full_raw,
            )(tc.run)

    def test_tier_parsing_and_run_context_artifacts(self) -> None:
        self.assertEqual(Tier.from_token("1"), Tier.TIER1)
        self.assertEqual(Tier.from_token("TIER4"), Tier.TIER4)
        with self.assertRaises(ValueError):
            Tier.from_token("tier99")

        with tempfile.TemporaryDirectory() as tmp:
            cfg = E2EConfig.default()
            ctx = RunContext(
                config=cfg,
                adb=None,
                probe=ImageProbe(),
                fixtures=FixtureManager(cfg),
                run_dir=Path(tmp),
                dry_run=True,
            )
            art = ctx.artifact_path("shot.png")
            self.assertTrue(art.parent.exists())
            self.assertEqual(art.name, "shot.png")

    def test_register_discover_duplicate_and_filter(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            pkg_root = Path(tmp) / "tmp_e2e_pkg"
            sub_dir = pkg_root / "tier1"
            sub_dir.mkdir(parents=True)
            (pkg_root / "__init__.py").write_text("", encoding="utf-8")
            (sub_dir / "__init__.py").write_text("", encoding="utf-8")
            (sub_dir / "mod_a.py").write_text(
                "from agallary_e2e.models import CaseResult, FeatureId, Status, Tier\n"
                "from agallary_e2e.registry import register_case\n"
                "@register_case('T1-F1-01', Tier.TIER1, [FeatureId.F1], 'Badge test')\n"
                "def case_a(ctx):\n"
                "    return CaseResult('T1-F1-01', Tier.TIER1, [FeatureId.F1], 'Badge test', Status.PASS, 0.1, 'ok')\n",
                encoding="utf-8",
            )
            (sub_dir / "mod_b.py").write_text(
                "from agallary_e2e.models import CaseResult, FeatureId, Status, Tier\n"
                "from agallary_e2e.registry import register_case\n"
                "@register_case('T2-F7-01', Tier.TIER2, [FeatureId.F7], 'RAW test')\n"
                "def case_b(ctx):\n"
                "    return CaseResult('T2-F7-01', Tier.TIER2, [FeatureId.F7], 'RAW test', Status.PASS, 0.2, 'ok')\n",
                encoding="utf-8",
            )

            sys.path.insert(0, tmp)
            try:
                cases = discover_cases("tmp_e2e_pkg")
                self.assertEqual([c.case_id for c in cases], ["T1-F1-01", "T2-F7-01"])

                filtered_tier = filter_cases(cases, tiers=[Tier.TIER2])
                self.assertEqual([c.case_id for c in filtered_tier], ["T2-F7-01"])

                filtered_feat = filter_cases(cases, features=[FeatureId.F1])
                self.assertEqual([c.case_id for c in filtered_feat], ["T1-F1-01"])

                # Duplicate case_id from another function must raise ValueError
                with self.assertRaises(ValueError):

                    @register_case("T1-F1-01", Tier.TIER1, [FeatureId.F1], "Dup")
                    def dup_fn(ctx):  # pragma: no cover
                        raise RuntimeError("unused")
            finally:
                sys.path.remove(tmp)
                for mod in [m for m in list(sys.modules) if m == "tmp_e2e_pkg" or m.startswith("tmp_e2e_pkg.")]:
                    del sys.modules[mod]


class TestRawManifestAndValidation(unittest.TestCase):
    def test_manifest_integrity_sha256_and_magic_bytes(self) -> None:
        cfg = E2EConfig.default()
        res = validate_raw_manifest(cfg.raw_samples_dir)
        self.assertTrue(res["valid"], f"RAW manifest errors: {res['errors']}")
        self.assertGreaterEqual(res["count"], 15)

        broken = [s for s in res["samples"] if "broken" in s["filename"]]
        self.assertEqual(len(broken), 1)
        self.assertTrue(broken[0]["is_corrupt"])
        self.assertIn("sample_canon_350d_broken.cr2", broken[0]["url"])

        for sample in res["samples"]:
            ok, detail = validate_raw_magic(cfg.raw_samples_dir / sample["filename"], sample["format"])
            self.assertTrue(ok, f"Magic failed for {sample['filename']}: {detail}")

    def test_raw_magic_negative_cases(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            td = Path(tmp)
            html_file = td / "fake.dng"
            html_file.write_bytes(b"<!DOCTYPE html><html><body>404</body></html>" + b" " * 64)
            ok_html, _ = validate_raw_magic(html_file, "DNG")
            self.assertFalse(ok_html)

            zero_file = td / "zero.cr2"
            zero_file.write_bytes(b"")
            ok_zero, _ = validate_raw_magic(zero_file, "CR2")
            self.assertFalse(ok_zero)

            trunc_cr3 = td / "trunc.cr3"
            trunc_cr3.write_bytes(b"\x00\x00\x00\x18ftypmp42\x00\x00\x00\x00mp42isom" + b"\x00" * 64)
            ok_cr3, _ = validate_raw_magic(trunc_cr3, "CR3")
            self.assertFalse(ok_cr3)

            # Wrong format: real DNG tested as NEF must fail (0xC612 present & Make=Apple)
            cfg = E2EConfig.default()
            dng_path = cfg.raw_samples_dir / "dng_apple_iphone_6s_plus.dng"
            ok_mismatch, _ = validate_raw_magic(dng_path, "NEF")
            self.assertFalse(ok_mismatch)

    @staticmethod
    def _build_synthetic_ifd0_raw(
        magic: bytes,
        *,
        make: str | None = None,
        extra_header: bytes = b"",
    ) -> bytes:
        ifd0_off = 16
        entries: list[tuple[int, int, int, int]] = [
            (0x0100, 4, 1, 100),  # ImageWidth
            (0x0101, 4, 1, 100),  # ImageLength
        ]
        val_blob = b""
        if make is not None:
            make_bytes = make.encode("ascii") + b"\x00"
            if len(make_bytes) <= 4:
                val_u32 = int.from_bytes(make_bytes.ljust(4, b"\x00"), "little")
                entries.append((0x010F, 2, len(make_bytes), val_u32))
            else:
                val_off = ifd0_off + 2 + (len(entries) + 1) * 12 + 4
                entries.append((0x010F, 2, len(make_bytes), val_off))
                val_blob = make_bytes
        hdr = bytearray(magic + struct.pack("<I", ifd0_off) + extra_header.ljust(8, b"\x00")[:8])
        ifd = bytearray(struct.pack("<H", len(entries)))
        for tag, typ, cnt, val in entries:
            ifd.extend(struct.pack("<HHII", tag, typ, cnt, val))
        ifd.extend(struct.pack("<I", 0))
        buf = bytes(hdr) + bytes(ifd) + val_blob
        return buf.ljust(128, b"\x00")

    def test_raw_magic_hardened_orf_rw2_cr2_and_manifest_verified_count(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            td = Path(tmp)

            # 1. ORF / RW2 header + zero padding must fail IFD0 checks
            orf_zeros = td / "orf_zeros.orf"
            orf_zeros.write_bytes(b"IIRO\x08\x00\x00\x00" + b"\x00" * 64)
            self.assertFalse(validate_raw_magic(orf_zeros, "ORF")[0])

            orf_bogus_cnt = td / "orf_bogus.orf"
            orf_bogus_cnt.write_bytes(b"IIRO\x08\x00\x00\x00\x01\x00" + b"\x00" * 64)
            self.assertFalse(validate_raw_magic(orf_bogus_cnt, "ORF")[0])

            rw2_zeros = td / "rw2_zeros.rw2"
            rw2_zeros.write_bytes(b"IIU\x00\x18\x00\x00\x00" + b"\x00" * 64)
            self.assertFalse(validate_raw_magic(rw2_zeros, "RW2")[0])

            # 2. CR2 with CR\x02\x00 but wrong Make must fail; Canon Make must pass
            cr2_nikon = td / "cr2_nikon.cr2"
            cr2_nikon.write_bytes(self._build_synthetic_ifd0_raw(b"II*\x00", make="NIKON", extra_header=b"CR\x02\x00"))
            self.assertFalse(validate_raw_magic(cr2_nikon, "CR2")[0])

            cr2_canon = td / "cr2_canon.cr2"
            cr2_canon.write_bytes(self._build_synthetic_ifd0_raw(b"II*\x00", make="Canon", extra_header=b"CR\x02\x00"))
            self.assertTrue(validate_raw_magic(cr2_canon, "CR2")[0])

            # 3. TIFF-magic ORF requires Olympus/OM Make; valid IIRO IFD0 passes
            orf_tiff_bad = td / "orf_tiff_bad.orf"
            orf_tiff_bad.write_bytes(self._build_synthetic_ifd0_raw(b"II*\x00", make="NIKON"))
            self.assertFalse(validate_raw_magic(orf_tiff_bad, "ORF")[0])

            orf_tiff_ok = td / "orf_tiff_ok.orf"
            orf_tiff_ok.write_bytes(self._build_synthetic_ifd0_raw(b"II*\x00", make="OLYMPUS IMAGING CORP."))
            self.assertTrue(validate_raw_magic(orf_tiff_ok, "ORF")[0])

            orf_iiro_ok = td / "orf_iiro_ok.orf"
            orf_iiro_ok.write_bytes(self._build_synthetic_ifd0_raw(b"IIRO", make="OLYMPUS IMAGING CORP."))
            self.assertTrue(validate_raw_magic(orf_iiro_ok, "ORF")[0])

            rw2_ok = td / "rw2_ok.rw2"
            rw2_ok.write_bytes(self._build_synthetic_ifd0_raw(b"IIU\x00", make="Panasonic"))
            self.assertTrue(validate_raw_magic(rw2_ok, "RW2")[0])

            # 4. validate_raw_manifest must increment verified_count per valid entry even if entry 0 fails
            bad_file = td / "bad.dng"
            bad_file.write_bytes(b"<!DOCTYPE html><html>404</html>" + b" " * 64)
            cfg = E2EConfig.default()
            good_dng = td / "good.dng"
            shutil.copyfile(cfg.raw_samples_dir / "dng_apple_iphone_6s_plus.dng", good_dng)

            manifest_path = td / "manifest.json"
            manifest_path.write_text(
                json.dumps(
                    {
                        "schema_version": 1,
                        "samples": [
                            {
                                "format": "DNG",
                                "camera_model": "Fake",
                                "filename": "bad.dng",
                                "bytes": bad_file.stat().st_size,
                                "sha256": compute_sha256(bad_file),
                                "url": "https://example.com/bad.dng",
                                "license": "CC0",
                                "is_corrupt": False,
                                "magic_verified": True,
                            },
                            {
                                "format": "DNG",
                                "camera_model": "Apple iPhone 6s Plus",
                                "filename": "good.dng",
                                "bytes": good_dng.stat().st_size,
                                "sha256": compute_sha256(good_dng),
                                "url": "https://example.com/good.dng",
                                "license": "CC0",
                                "is_corrupt": False,
                                "magic_verified": True,
                            },
                        ],
                    }
                ),
                encoding="utf-8",
            )
            mres = validate_raw_manifest(td, manifest_path)
            self.assertFalse(mres["valid"])
            self.assertEqual(mres["count"], 2)
            self.assertEqual(mres["verified_count"], 1)
            self.assertGreaterEqual(len(mres["errors"]), 1)


class TestFixtures(unittest.TestCase):
    def test_synthetic_fixture_generation_and_properties(self) -> None:
        cfg = E2EConfig.default()
        fm = FixtureManager(cfg)
        cats = fm.ensure_all_fixtures()

        self.assertEqual(len(cats["corrupt"]), 28)
        self.assertEqual(len(cats["polyglot"]), 2)
        self.assertEqual(len(cats["tiling"]), 6)
        self.assertEqual(len(cats["orientation"]), 3)
        self.assertEqual(len(cats["delete_strip"]), 6)
        self.assertEqual(len(fm.list_synthetic()), 45)

        # Corrupt variants sizing
        self.assertEqual(fm.get_sample_path("corrupt_jpg_0byte.jpg").stat().st_size, 0)
        self.assertEqual(fm.get_sample_path("corrupt_png_rand4k.png").stat().st_size, 4096)
        self.assertLessEqual(fm.get_sample_path("corrupt_dng_header_only.dng").stat().st_size, 64)
        base_dng_sz = (cfg.r12_mix_dir / "IMG_20261123_TEST_RAW.dng").stat().st_size
        trunc_dng_sz = fm.get_sample_path("corrupt_dng_trunc35.dng").stat().st_size
        self.assertAlmostEqual(trunc_dng_sz, int(base_dng_sz * 0.35), delta=2)

        # Polyglot headers
        avif_poly = fm.get_sample_path("polyglot_avif_as.jpg").read_bytes()
        self.assertEqual(avif_poly[4:12], b"ftypavif")
        png_poly = fm.get_sample_path("polyglot_png_as.dng").read_bytes()
        self.assertTrue(png_poly.startswith(b"\x89PNG\r\n\x1a\n"))

        # Tiling dimensions
        expected_dims = {
            "tile_3072x4096_below.jpg": (3072, 4096),
            "tile_4800x4800_below.jpg": (4800, 4800),
            "tile_5000x5000_above.jpg": (5000, 5000),
            "tile_7000x512_above.jpg": (7000, 512),
            "min_1x1.png": (1, 1),
            "min_1x1.jpg": (1, 1),
        }
        for name, dims in expected_dims.items():
            with Image.open(fm.get_sample_path(name)) as im:
                self.assertEqual(im.size, dims, f"Dimension mismatch for {name}")

        # EXIF Orientation 3, 6, 8 quadrant validation via ImageOps.exif_transpose
        for name in ("orient_3_180.jpg", "orient_6_90cw.jpg", "orient_8_270cw.jpg"):
            with Image.open(fm.get_sample_path(name)) as raw_im:
                transposed = ImageOps.exif_transpose(raw_im)
                self.assertEqual(transposed.size, (640, 480), f"Transposed size mismatch for {name}")
                tl = transposed.getpixel((100, 100))
                tr = transposed.getpixel((500, 100))
                bl = transposed.getpixel((100, 380))
                br = transposed.getpixel((500, 380))
                self.assertGreater(tl[0], 180)
                self.assertLess(tl[1], 80)
                self.assertGreater(tr[1], 160)
                self.assertLess(tr[0], 80)
                self.assertGreater(bl[2], 180)
                self.assertLess(bl[0], 80)
                self.assertGreater(br[0], 190)
                self.assertGreater(br[1], 180)
                self.assertLess(br[2], 80)

        # Delete strip dated today
        today_prefix = dt.date.today().strftime("%Y:%m:%d")
        for p in cats["delete_strip"]:
            with Image.open(p) as im:
                self.assertEqual(im.size, (480, 480))
                ex = im.getexif()
                self.assertTrue(str(ex.get(0x9003, "")).startswith(today_prefix))


class TestImageProbeAndAdbDriver(unittest.TestCase):
    def setUp(self) -> None:
        self.probe = ImageProbe()
        self.cfg = E2EConfig.default()

    def test_roi_stats_and_animation_motion(self) -> None:
        static_a = Image.new("RGB", (200, 200), (100, 100, 100))
        static_b = Image.new("RGB", (200, 200), (100, 100, 100))
        static_c = Image.new("RGB", (200, 200), (100, 100, 100))
        st = self.probe.roi_stats(static_a)
        self.assertAlmostEqual(st["std_luma"], 0.0, places=4)
        self.assertFalse(self.probe.detect_animation_motion([static_a, static_b, static_c])["passed"])

        moving_frames = []
        for x in (20, 60, 100, 140):
            im = Image.new("RGB", (200, 200), (10, 10, 10))
            ImageDraw.Draw(im).rectangle([x, 50, x + 35, 150], fill=(240, 200, 40))
            moving_frames.append(im)
        res = self.probe.detect_animation_motion(moving_frames, pair_mae_threshold=2.0, min_moving_pairs=2)
        self.assertTrue(res["passed"])
        self.assertEqual(res["moving_pairs"], 3)

    def test_transition_continuity_rejects_hard_cut_and_passes_smooth(self) -> None:
        slots = [(0, 0, 100, 100), (100, 0, 200, 100)]
        before = Image.new("RGB", (200, 100), (220, 40, 40))
        ImageDraw.Draw(before).rectangle([100, 0, 199, 99], fill=(40, 200, 40))
        after = Image.new("RGB", (200, 100), (40, 200, 40))
        ImageDraw.Draw(after).rectangle([100, 0, 199, 99], fill=(40, 40, 220))

        # Hard cut: only before & after frames repeated
        hard_cut = [before, before, after, after]
        hc_res = self.probe.detect_transition_continuity(hard_cut, slots)
        self.assertFalse(hc_res["passed"])

        # Smooth transition: 5 intermediate blended/sliding frames
        smooth = [before]
        for alpha in (0.2, 0.4, 0.6, 0.8):
            smooth.append(Image.blend(before, after, alpha))
        smooth.append(after)
        sm_res = self.probe.detect_transition_continuity(smooth, slots)
        self.assertTrue(sm_res["passed"], f"Expected smooth transition pass, got {sm_res}")
        self.assertGreaterEqual(sm_res["intermediate_count"], 3)

    def test_transition_continuity_rejects_oscillating_and_backward_regressions(self) -> None:
        slots = [(0, 0, 100, 100), (100, 0, 200, 100)]
        before = Image.new("RGB", (200, 100), (220, 40, 40))
        ImageDraw.Draw(before).rectangle([100, 0, 199, 99], fill=(40, 200, 40))
        after = Image.new("RGB", (200, 100), (40, 200, 40))
        ImageDraw.Draw(after).rectangle([100, 0, 199, 99], fill=(40, 40, 220))

        # 7-frame oscillating jump: long monotonic sub-segment must NOT mask the 0.8 -> 0.2 drop
        osc = [Image.blend(before, after, a) for a in (0.0, 0.8, 0.2, 0.4, 0.6, 0.9, 1.0)]
        osc_res = self.probe.detect_transition_continuity(osc, slots)
        self.assertFalse(osc_res["passed"], f"Expected oscillating sequence rejection, got {osc_res}")
        self.assertTrue(osc_res["regression_detected"])
        self.assertEqual(osc_res["reason"], "non_monotonic_regression")

        # 7-frame mid-transition backward glitch (0.6 -> 0.1)
        glitch = [Image.blend(before, after, a) for a in (0.0, 0.2, 0.4, 0.6, 0.1, 0.9, 1.0)]
        glitch_res = self.probe.detect_transition_continuity(glitch, slots)
        self.assertFalse(glitch_res["passed"])
        self.assertTrue(glitch_res["regression_detected"])

        # Snap-back to before (0.6 -> 0.0) filtered from candidates must still be caught
        snap_zero = [Image.blend(before, after, a) for a in (0.0, 0.2, 0.4, 0.6, 0.0, 0.9, 1.0)]
        snap_res = self.probe.detect_transition_continuity(snap_zero, slots)
        self.assertFalse(snap_res["passed"])
        self.assertTrue(snap_res["regression_detected"])

        # Minor jitter within mono_tolerance/max_regression should still pass
        jitter = [Image.blend(before, after, a) for a in (0.0, 0.2, 0.19, 0.4, 0.6, 0.8, 1.0)]
        jit_res = self.probe.detect_transition_continuity(jitter, slots)
        self.assertTrue(jit_res["passed"], f"Expected minor jitter to pass, got {jit_res}")
        self.assertFalse(jit_res["regression_detected"])

    def test_xml_parsers_real_and_mock_post_r1_r4(self) -> None:
        real_xml = etree.fromstring((self.cfg.repo_root / "tmp" / "ui-emu.xml").read_bytes())
        badges = self.probe.parse_top_badges(real_xml)
        self.assertEqual([b["text"] for b in badges], ["动图", "HDR"])

        # Mock post-R1 MetadataSheet + 3-dot DropdownMenu
        mock_xml = etree.fromstring(
            """
            <hierarchy rotation="0">
              <node bounds="[0,0][1080,2400]" class="android.widget.FrameLayout">
                <node bounds="[0,1400][1080,2400]" class="android.view.View">
                  <node class="android.widget.TextView" text="图片元数据" bounds="[48,1440][400,1500]" />
                  <node class="android.widget.TextView" text="08-avif-hdr.avif" bounds="[48,1510][500,1550]" />
                  <node class="android.widget.TextView" text="图像" bounds="[48,1570][200,1620]" />
                  <node class="android.widget.TextView" text="格式" bounds="[48,1630][260,1680]" />
                  <node class="android.widget.TextView" text="AVIF" bounds="[300,1630][600,1680]" />
                  <node class="android.widget.TextView" text="编码档次" bounds="[48,1690][260,1740]" />
                  <node class="android.widget.TextView" text="High" bounds="[300,1690][600,1740]" />
                  <node class="android.widget.TextView" text="色彩空间" bounds="[48,1750][260,1800]" />
                  <node class="android.widget.TextView" text="BT2020_PQ (Perceptual Quantizer Encoding 广色域)" bounds="[300,1750][1000,1820]" />
                  <node class="android.widget.TextView" text="解码方式" bounds="[48,1830][260,1880]" />
                  <node class="android.widget.TextView" text="硬件解码" bounds="[300,1830][600,1880]" />
                  <node class="android.widget.TextView" text="解码耗时" bounds="[48,1890][260,1940]" />
                  <node class="android.widget.TextView" text="24ms" bounds="[300,1890][600,1940]" />
                </node>
              </node>
              <node bounds="[600,360][1050,700]" class="android.widget.PopupWindow">
                <node class="android.view.View" clickable="true" enabled="true" bounds="[600,370][1050,460]">
                  <node class="android.widget.TextView" text="另存为" enabled="true" bounds="[630,390][900,440]" />
                </node>
                <node class="android.view.View" clickable="true" enabled="true" bounds="[600,470][1050,560]">
                  <node class="android.widget.TextView" text="重新解码" enabled="true" bounds="[630,490][900,540]" />
                </node>
              </node>
            </hierarchy>
            """.encode("utf-8")
        )
        rows = self.probe.parse_metadata_sheet_rows(mock_xml)
        self.assertEqual(rows["格式"], "AVIF")
        self.assertEqual(rows["编码档次"], "High")
        self.assertIn("Perceptual Quantizer Encoding", rows["色彩空间"])
        self.assertEqual(rows["解码耗时"], "24ms")

        menu = self.probe.parse_menu_items(mock_xml)
        self.assertEqual([m["text"] for m in menu], ["另存为", "重新解码"])

    def test_parse_metadata_sheet_rows_center_vertically_multiline(self) -> None:
        center_xml = etree.fromstring(
            """
            <hierarchy rotation="0">
              <node bounds="[0,0][1080,2400]" class="android.widget.FrameLayout">
                <node bounds="[0,1000][1080,2400]" class="android.view.View">
                  <node class="android.widget.TextView" text="图片元数据" bounds="[48,1040][400,1100]" />
                  <node class="android.widget.TextView" text="格式" bounds="[48,1140][260,1190]" />
                  <node class="android.widget.TextView" text="AVIF" bounds="[300,1140][600,1190]" />
                  <node class="android.widget.TextView" text="色彩空间" bounds="[48,1248][260,1298]" />
                  <node class="android.widget.TextView" text="BT2020_PQ (Perceptual Quantizer Encoding 广色域 10bit 444)" bounds="[300,1200][1000,1346]" />
                  <node class="android.widget.TextView" text="解码耗时" bounds="[48,1360][260,1410]" />
                  <node class="android.widget.TextView" text="18ms" bounds="[300,1360][600,1410]" />
                </node>
              </node>
            </hierarchy>
            """.encode("utf-8")
        )
        rows = self.probe.parse_metadata_sheet_rows(center_xml)
        self.assertEqual(rows["格式"], "AVIF")
        self.assertIn("Perceptual Quantizer Encoding", rows["色彩空间"])
        self.assertEqual(rows["解码耗时"], "18ms")

    def test_parse_gfx_framestats_csv_and_summary(self) -> None:
        raw_csv = (
            "Stats since: 123\n"
            "---PROFILEDATA---\n"
            "Flags,IntendedVsync,Vsync,OldestInputEvent,NewestInputEvent,HandleInputStart,AnimationStart,PerformTraversalsStart,DrawStart,SyncQueued,SyncStart,IssueDrawCommandsStart,SwapBuffers,FrameCompleted\n"
            "0,1000000000,1000500000,0,0,1001000000,1001500000,1002000000,1003000000,1006000000,1006500000,1007500000,1009000000,1010000000\n"
            "0,2000000000,2000500000,0,0,2001000000,2002000000,2003000000,2006000000,2012000000,2013000000,2015000000,2018000000,2022000000\n"
            "---PROFILEDATA---\n"
        )
        parsed = self.probe.parse_gfx_framestats(raw_csv)
        self.assertEqual(parsed["source"], "framestats")
        self.assertEqual(parsed["frame_count"], 2)
        self.assertEqual(parsed["jank_count"], 1)
        self.assertEqual(parsed["jank_pct"], 50.0)
        self.assertAlmostEqual(parsed["max_ms"], 22.0, places=2)
        self.assertGreater(parsed["stage_means_ms"]["draw_ms"], 0.0)

    def test_parse_gfx_framestats_ignores_stage_int64_max_sentinels(self) -> None:
        raw_csv = (
            "---PROFILEDATA---\n"
            "Flags,IntendedVsync,Vsync,OldestInputEvent,NewestInputEvent,HandleInputStart,AnimationStart,PerformTraversalsStart,DrawStart,SyncQueued,SyncStart,IssueDrawCommandsStart,SwapBuffers,FrameCompleted\n"
            "0,1000000000,1000500000,0,0,1001000000,1001500000,1002000000,1003000000,9223372036854775807,9223372036854775807,1007500000,9223372036854775807,1010000000\n"
            "0,2000000000,2000500000,0,0,2001000000,9223372036854775807,2003000000,2006000000,2012000000,2013000000,9223372036854775807,2018000000,2022000000\n"
            "---PROFILEDATA---\n"
        )
        parsed = self.probe.parse_gfx_framestats(raw_csv)
        self.assertEqual(parsed["frame_count"], 2)
        self.assertEqual(parsed["jank_count"], 1)
        self.assertAlmostEqual(parsed["p50_ms"], 16.0, places=2)
        self.assertAlmostEqual(parsed["max_ms"], 22.0, places=2)
        # Only valid stage values are averaged; INT64_MAX rows do not pollute stage_means_ms
        self.assertAlmostEqual(parsed["stage_means_ms"]["input_ms"], 0.5, places=3)
        self.assertAlmostEqual(parsed["stage_means_ms"]["anim_ms"], 0.5, places=3)
        self.assertAlmostEqual(parsed["stage_means_ms"]["draw_ms"], 6.0, places=3)
        self.assertEqual(parsed["stage_means_ms"]["sync_ms"], 0.0)
        self.assertAlmostEqual(parsed["stage_means_ms"]["gpu_ms"], 4.0, places=3)

    def test_adb_driver_mocked_operations(self) -> None:
        drv = AdbDriver(self.cfg, serial="emulator-5554")
        real_xml_bytes = (self.cfg.repo_root / "tmp" / "ui-emu.xml").read_bytes()

        def fake_run(cmd, capture_output=True, timeout=30.0, text=True, encoding=None, errors=None):
            joined = " ".join(str(c) for c in cmd)
            if "exec-out cat /sdcard/e2e_ui.xml" in joined:
                return subprocess.CompletedProcess(cmd, 0, stdout=real_xml_bytes, stderr=b"")
            if "uiautomator dump" in joined:
                return subprocess.CompletedProcess(cmd, 0, stdout="UI hierchary dumped to: /sdcard/e2e_ui.xml", stderr="")
            if "dumpsys window windows" in joined:
                out = (
                    "  Window #1 Window{abc u0 com.agallary.debug/com.agallary.MainActivity}:\n"
                    "    mAttrs={(0,0)(fillxfill) colorMode=2}\n"
                )
                return subprocess.CompletedProcess(cmd, 0, stdout=out, stderr="")
            if "dumpsys meminfo" in joined:
                out = (
                    "  App Summary\n"
                    "    Java Heap:    24500\n"
                    "    Native Heap:  61200\n"
                    "    Graphics:     38400\n"
                    "    TOTAL PSS:   148200\n"
                    "    TOTAL RSS:   210400\n"
                )
                return subprocess.CompletedProcess(cmd, 0, stdout=out, stderr="")
            if "content query" in joined:
                return subprocess.CompletedProcess(cmd, 0, stdout="Row: 0 _id=42, _data=/sdcard/Pictures/AgallaryE2E/a.jpg\n", stderr="")
            if "exec-out run-as" in joined:
                if ".1" in joined:
                    return subprocess.CompletedProcess(cmd, 1, stdout="No such file", stderr="")
                return subprocess.CompletedProcess(cmd, 0, stdout="line1\nline2\n", stderr="")
            return subprocess.CompletedProcess(cmd, 0, stdout="Status: ok\n", stderr="")

        with mock.patch("subprocess.run", side_effect=fake_run) as m_run:
            root = drv.dump_ui_xml()
            info_nodes = drv.find_nodes(root, content_desc="详细信息")
            self.assertEqual(len(info_nodes), 1)
            self.assertFalse(info_nodes[0].clickable)
            x, y = drv.tap_node(info_nodes[0])
            self.assertEqual((x, y), (606, 2164))

            self.assertEqual(drv.get_window_color_mode("com.agallary.debug"), 2)
            mem = drv.get_meminfo("com.agallary.debug")
            self.assertEqual(mem["total_pss_kb"], 148200)
            self.assertEqual(mem["graphics_kb"], 38400)

            drv.open_via_action_view("com.agallary.debug", "a.jpg")
            self.assertIn("content://media/external/images/media/42", " ".join(str(x) for x in m_run.call_args_list[-1].args[0]))

            log_txt = drv.read_internal_log("com.agallary.debug")
            self.assertEqual(log_txt, "line1\nline2\n")

    def test_resolve_tap_target_zero_bounds_child_and_timeout_termination(self) -> None:
        drv = AdbDriver(self.cfg, serial="emulator-5554")

        # Zero-bounds child inside clickable parent (px1 > 0, py1 > 0) must resolve to parent center
        xml = etree.fromstring(
            """
            <hierarchy rotation="0">
              <node clickable="true" bounds="[100,200][200,300]">
                <node clickable="false" content-desc="target" bounds="[0,0][0,0]" />
              </node>
              <node clickable="true" bounds="[300,400][500,600]">
                <node clickable="false" bounds="[0,0][0,0]">
                  <node clickable="false" content-desc="nested_target" bounds="[0,0][0,0]" />
                </node>
              </node>
              <node clickable="true" bounds="[0,0][0,0]">
                <node clickable="false" content-desc="valid_child" bounds="[10,20][50,60]" />
              </node>
            </hierarchy>
            """.encode("utf-8")
        )
        t1 = drv.find_nodes(xml, content_desc="target")[0]
        self.assertEqual(drv.resolve_tap_target(t1), (150, 250))
        t2 = drv.find_nodes(xml, content_desc="nested_target")[0]
        self.assertEqual(drv.resolve_tap_target(t2), (400, 500))
        t3 = drv.find_nodes(xml, content_desc="valid_child")[0]
        self.assertEqual(drv.resolve_tap_target(t3), (30, 40))

        # TimeoutExpired fallback on Windows (os.name == 'nt') uses terminate()/kill(), not SIGINT
        with tempfile.TemporaryDirectory() as tmp:
            out_dir = Path(tmp) / "frames"
            fake_proc = mock.MagicMock()
            fake_proc.wait.side_effect = [
                subprocess.TimeoutExpired(cmd="adb", timeout=16),
                subprocess.TimeoutExpired(cmd="adb", timeout=10),
                0,
            ]

            def fake_run(cmd, capture_output=True, timeout=30.0, text=True, encoding=None, errors=None):
                if "ffmpeg" in str(cmd[0]).lower() or "-vf" in cmd:
                    (out_dir / "frame_0001.png").write_bytes(b"png")
                return subprocess.CompletedProcess(cmd, 0, stdout="", stderr="")

            with (
                mock.patch("agallary_e2e.adb_driver.os.name", "nt"),
                mock.patch("subprocess.Popen", return_value=fake_proc),
                mock.patch("subprocess.run", side_effect=fake_run),
            ):
                frames = drv.record_video_frames(
                    duration_s=1.0,
                    out_dir=out_dir,
                    fps=10,
                    trigger_fn=lambda: None,
                )
            fake_proc.send_signal.assert_not_called()
            fake_proc.terminate.assert_called_once()
            fake_proc.kill.assert_called_once()
            self.assertEqual(len(frames), 1)


class TestRunnerCli(unittest.TestCase):
    def test_cli_list_and_dry_run(self) -> None:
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
        self.assertIn("Discovered", list_res.stdout)

        with tempfile.TemporaryDirectory() as tmp:
            dry_res = subprocess.run(
                [sys.executable, runner, "--dry-run", "--out-dir", tmp],
                cwd=str(cfg.repo_root),
                capture_output=True,
                text=True,
                timeout=60,
            )
            self.assertEqual(dry_res.returncode, 0, dry_res.stderr + dry_res.stdout)
            self.assertIn("Dry-run OK:", dry_res.stdout)
            report_json = Path(tmp) / "report.json"
            report_md = Path(tmp) / "report.md"
            self.assertTrue(report_json.exists())
            self.assertTrue(report_md.exists())
            payload = json.loads(report_json.read_text(encoding="utf-8"))
            self.assertTrue(payload["preflight"]["raw_manifest_valid"])
            self.assertEqual(payload["preflight"]["synthetic_count"], 45)

    def test_cli_dry_run_missing_manifest_and_base_assets_exits_cleanly_with_reports(self) -> None:
        from dataclasses import replace
        import run_e2e

        base_cfg = E2EConfig.default()
        all_cases = discover_cases("agallary_e2e.cases")
        self.assertEqual(len(all_cases), 179)

        with tempfile.TemporaryDirectory() as tmp:
            td = Path(tmp)
            empty_samples = td / "samples"
            empty_r12 = td / "r12"
            empty_raw = td / "raw"
            empty_fixtures = td / "fixtures"
            out_dir = td / "out"
            for d in (empty_samples, empty_r12, empty_raw, empty_fixtures):
                d.mkdir(parents=True, exist_ok=True)

            empty_cfg = replace(
                base_cfg,
                samples_dir=empty_samples,
                r12_mix_dir=empty_r12,
                raw_samples_dir=empty_raw,
                fixtures_dir=empty_fixtures,
                runs_dir=td / "runs",
            )
            ctx = RunContext(
                config=empty_cfg,
                adb=None,
                probe=ImageProbe(),
                fixtures=FixtureManager(empty_cfg),
                run_dir=td / "sweep",
                dry_run=True,
            )
            for tc in all_cases:
                res = tc.run(ctx)
                self.assertEqual(
                    res.status,
                    Status.FAIL,
                    f"Expected Status.FAIL on empty assets for {tc.case_id}, got {res}",
                )

            with mock.patch.object(E2EConfig, "default", return_value=empty_cfg):
                rc = run_e2e.main(["--dry-run", "--out-dir", str(out_dir)])
            self.assertEqual(rc, 1)
            report_json = out_dir / "report.json"
            report_md = out_dir / "report.md"
            self.assertTrue(report_json.exists())
            self.assertTrue(report_md.exists())
            payload = json.loads(report_json.read_text(encoding="utf-8"))
            self.assertFalse(payload["preflight"]["raw_manifest_valid"])
            self.assertTrue(payload["preflight"]["preflight_errors"])
            self.assertEqual(payload["summary"]["total"], 179)
            self.assertEqual(payload["summary"]["fail"], 179)
            self.assertEqual(payload["summary"]["error"], 0)
            self.assertEqual(payload["summary"]["pass"], 0)


if __name__ == "__main__":
    unittest.main()
