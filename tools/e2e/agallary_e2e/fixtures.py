"""RAW sample validation, manifest verification, and synthetic fixture generator."""

from __future__ import annotations

import datetime as dt
import hashlib
import json
import os
import random
import shutil
import struct
from pathlib import Path
from typing import Any

from PIL import Image, ImageDraw

from .config import E2EConfig

_HTML_PREFIXES = (b"<!doctype", b"<html", b"<head", b"<body", b"<?xml")
_EXIF_TAG_ORIENTATION = 0x0112
_EXIF_TAG_DATETIME = 0x0132
_EXIF_TAG_DATETIME_ORIGINAL = 0x9003
_EXIF_TAG_DATETIME_DIGITIZED = 0x9004


def compute_sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        while True:
            chunk = f.read(1024 * 1024)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest()


def _parse_ifd0(data: bytes, file_size: int, endian: str) -> tuple[bool, set[int], str]:
    """Parse IFD0 tags given endianness ('<' or '>') from header buffer."""
    if len(data) < 12:
        return (False, set(), "")

    ifd0_off = struct.unpack_from(endian + "I", data, 4)[0]
    if ifd0_off < 8 or ifd0_off + 2 > len(data) or ifd0_off >= file_size:
        return (False, set(), "")

    entry_count = struct.unpack_from(endian + "H", data, ifd0_off)[0]
    if entry_count <= 0 or entry_count > 512:
        return (False, set(), "")

    base = ifd0_off + 2
    if base + 12 > len(data) or base + entry_count * 12 > file_size:
        return (False, set(), "")

    tags: set[int] = set()
    make_str = ""
    type_sizes = {1: 1, 2: 1, 3: 2, 4: 4, 5: 8, 6: 1, 7: 1, 8: 2, 9: 4, 10: 8, 11: 4, 12: 8}

    for i in range(entry_count):
        pos = base + i * 12
        if pos + 12 > len(data):
            break
        tag, typ, count = struct.unpack_from(endian + "HHI", data, pos)
        if typ not in type_sizes or count == 0:
            continue
        tags.add(tag)
        if tag == 0x010F and typ == 2 and 0 < count <= 128:
            byte_len = count * type_sizes[typ]
            raw_val = b""
            if byte_len <= 4:
                raw_val = data[pos + 8 : pos + 8 + byte_len]
            else:
                val_off = struct.unpack_from(endian + "I", data, pos + 8)[0]
                if val_off + byte_len <= len(data):
                    raw_val = data[val_off : val_off + byte_len]
            make_str = raw_val.split(b"\x00", 1)[0].decode("ascii", "ignore").strip()

    if not tags:
        return (False, set(), "")
    return (True, tags, make_str)


def _parse_tiff_ifd0(data: bytes, file_size: int) -> tuple[bool, set[int], str]:
    """Parse TIFF IFD0 tags from header buffer; returns (ok, tag_ids, make_str)."""
    if len(data) < 12:
        return (False, set(), "")
    magic = data[:4]
    if magic == b"II*\x00":
        endian = "<"
    elif magic == b"MM\x00*":
        endian = ">"
    else:
        return (False, set(), "")
    return _parse_ifd0(data, file_size, endian)


def validate_raw_magic(path: Path | str, expected_format: str) -> tuple[bool, str]:
    """Deterministically validate container + IFD0 magic signatures for RAW formats."""
    p = Path(path)
    if not p.exists():
        return (False, f"missing_file: {p}")
    file_size = p.stat().st_size
    if file_size < 64:
        return (False, f"too_small: {file_size} bytes")

    with p.open("rb") as f:
        data = f.read(65536)

    prefix_low = data[:256].lstrip().lower()
    if any(prefix_low.startswith(hp) for hp in _HTML_PREFIXES):
        return (False, "html_or_xml_error_page")

    fmt = expected_format.strip().upper()
    if fmt == "DNG":
        ok, tags, make_str = _parse_tiff_ifd0(data, file_size)
        if not ok:
            return (False, "invalid_tiff_ifd0")
        if 0xC612 not in tags:
            return (False, f"missing_dng_version_tag_0xC612 (make={make_str!r})")
        return (True, f"DNG valid (0xC612 present, make={make_str!r})")

    if fmt == "CR2":
        ok, tags, make_str = _parse_tiff_ifd0(data, file_size)
        if not ok or data[:4] != b"II*\x00":
            return (False, "invalid_cr2_tiff_header")
        if 0xC612 in tags:
            return (False, "unexpected_dng_tag_0xC612_in_cr2")
        if data[8:12] != b"CR\x02\x00":
            return (False, f"missing_cr2_signature: {data[8:12]!r}")
        if not make_str.upper().startswith("CANON"):
            return (False, f"unexpected_cr2_make: {make_str!r}")
        return (True, f"CR2 valid (CR\\x02\\x00, make={make_str!r})")

    if fmt == "NEF":
        ok, tags, make_str = _parse_tiff_ifd0(data, file_size)
        if not ok:
            return (False, "invalid_nef_tiff_header")
        if 0xC612 in tags:
            return (False, "unexpected_dng_tag_0xC612_in_nef")
        if not make_str.upper().startswith("NIKON"):
            return (False, f"unexpected_nef_make: {make_str!r}")
        return (True, f"NEF valid (make={make_str!r})")

    if fmt == "ARW":
        ok, tags, make_str = _parse_tiff_ifd0(data, file_size)
        if not ok:
            return (False, "invalid_arw_tiff_header")
        if 0xC612 in tags:
            return (False, "unexpected_dng_tag_0xC612_in_arw")
        if not make_str.upper().startswith("SONY"):
            return (False, f"unexpected_arw_make: {make_str!r}")
        return (True, f"ARW valid (make={make_str!r})")

    if fmt == "PEF":
        ok, tags, make_str = _parse_tiff_ifd0(data, file_size)
        if not ok:
            return (False, "invalid_pef_tiff_header")
        if 0xC612 in tags:
            return (False, "unexpected_dng_tag_0xC612_in_pef")
        if not make_str.upper().startswith("PENTAX"):
            return (False, f"unexpected_pef_make: {make_str!r}")
        return (True, f"PEF valid (make={make_str!r})")

    if fmt == "CR3":
        if len(data) < 24 or data[4:8] != b"ftyp":
            return (False, "missing_isobmff_ftyp")
        box_size = struct.unpack_from(">I", data, 0)[0]
        if box_size < 16 or box_size > len(data):
            return (False, f"invalid_ftyp_box_size: {box_size}")
        brands = [data[i : i + 4] for i in range(8, box_size, 4)]
        if b"crx " not in brands:
            return (False, f"missing_crx_brand: {brands!r}")
        return (True, f"CR3 valid (ftyp+crx, brands={brands!r})")

    if fmt == "RAF":
        if data[:16] != b"FUJIFILMCCD-RAW ":
            return (False, f"missing_raf_magic: {data[:16]!r}")
        return (True, "RAF valid (FUJIFILMCCD-RAW)")

    if fmt == "ORF":
        magic = data[:4]
        if magic in (b"IIRO", b"IIRS", b"MMOR"):
            endian = "<" if magic.startswith(b"II") else ">"
            ok, tags, make_str = _parse_ifd0(data, file_size, endian)
            if not ok:
                return (False, f"invalid_orf_ifd0: {magic!r}")
            if 0xC612 in tags:
                return (False, "unexpected_dng_tag_0xC612_in_orf")
            return (True, f"ORF valid ({magic!r}, tags={len(tags)}, make={make_str!r})")
        if magic in (b"II*\x00", b"MM\x00*"):
            ok, tags, make_str = _parse_tiff_ifd0(data, file_size)
            if not ok:
                return (False, "invalid_orf_tiff_ifd0")
            if 0xC612 in tags:
                return (False, "unexpected_dng_tag_0xC612_in_orf")
            if "OLYMPUS" not in make_str.upper() and not make_str.upper().startswith("OM "):
                return (False, f"unexpected_orf_make: {make_str!r}")
            return (True, f"ORF valid (TIFF, make={make_str!r})")
        return (False, f"invalid_orf_magic: {magic!r}")

    if fmt == "RW2":
        if data[:4] != b"IIU\x00":
            return (False, f"invalid_rw2_magic: {data[:4]!r}")
        ok, tags, make_str = _parse_ifd0(data, file_size, "<")
        if not ok:
            return (False, "invalid_rw2_ifd0")
        if 0xC612 in tags:
            return (False, "unexpected_dng_tag_0xC612_in_rw2")
        return (True, f"RW2 valid (IIU\\x00, tags={len(tags)}, make={make_str!r})")

    return (False, f"unsupported_raw_format: {expected_format}")


def validate_raw_manifest(
    raw_dir: Path | str,
    manifest_path: Path | str | None = None,
) -> dict[str, Any]:
    """Validate raw_samples/manifest.json schema, SHA-256 digests, sizes, and magic bytes."""
    rdir = Path(raw_dir)
    mpath = Path(manifest_path) if manifest_path is not None else (rdir / "manifest.json")
    if not mpath.exists():
        raise FileNotFoundError(f"RAW manifest not found: {mpath}")

    payload = json.loads(mpath.read_text(encoding="utf-8"))
    if payload.get("schema_version") != 1:
        raise ValueError(f"Unsupported manifest schema_version: {payload.get('schema_version')!r}")
    samples = payload.get("samples")
    if not isinstance(samples, list) or not samples:
        raise ValueError("RAW manifest 'samples' must be a non-empty list")

    required_keys = {
        "format",
        "camera_model",
        "filename",
        "bytes",
        "sha256",
        "url",
        "license",
        "is_corrupt",
        "magic_verified",
    }

    errors: list[str] = []
    verified_count = 0
    for idx, entry in enumerate(samples):
        entry_ok = True
        missing = required_keys - set(entry.keys())
        if missing:
            errors.append(f"entry[{idx}] missing keys: {sorted(missing)}")
            continue
        fpath = rdir / entry["filename"]
        if not fpath.exists():
            errors.append(f"missing file: {fpath}")
            continue
        actual_bytes = fpath.stat().st_size
        if actual_bytes != entry["bytes"]:
            errors.append(f"{entry['filename']}: size {actual_bytes} != manifest {entry['bytes']}")
            entry_ok = False
        actual_sha = compute_sha256(fpath)
        if actual_sha != entry["sha256"]:
            errors.append(f"{entry['filename']}: sha256 {actual_sha} != manifest {entry['sha256']}")
            entry_ok = False
        magic_ok, detail = validate_raw_magic(fpath, entry["format"])
        if magic_ok != bool(entry["magic_verified"]):
            errors.append(
                f"{entry['filename']}: magic_verified={entry['magic_verified']} != actual={magic_ok} ({detail})"
            )
            entry_ok = False
        if not magic_ok:
            errors.append(f"{entry['filename']}: magic validation failed ({detail})")
            entry_ok = False
        if entry_ok:
            verified_count += 1

    return {
        "valid": len(errors) == 0,
        "count": len(samples),
        "verified_count": verified_count,
        "errors": errors,
        "samples": samples,
    }


def _make_gradient_image(width: int, height: int) -> Image.Image:
    im = Image.new("RGB", (width, height))
    draw = ImageDraw.Draw(im)
    for y in range(height):
        r = int(255 * y / max(1, height - 1))
        g = int(255 * (1.0 - y / max(1, height - 1)))
        b = (y * 3) % 256
        draw.line([(0, y), (width - 1, y)], fill=(r, g, b))
    draw.rectangle([width // 4, height // 4, 3 * width // 4, 3 * height // 4], outline=(255, 255, 255), width=4)
    return im


def _make_tiling_image(width: int, height: int) -> Image.Image:
    im = Image.new("RGB", (width, height), (36, 72, 128))
    draw = ImageDraw.Draw(im)
    draw.rectangle([0, 0, width // 2, height // 2], fill=(200, 60, 60))
    draw.rectangle([width // 2, height // 2, width, height], fill=(60, 180, 90))
    draw.line([(0, 0), (width - 1, height - 1)], fill=(255, 255, 255), width=8)
    draw.line([(0, height - 1), (width - 1, 0)], fill=(255, 220, 40), width=8)
    return im


class FixtureManager:
    """Manages deterministic synthetic E2E fixtures, sample lookups, and RAW manifests."""

    CORRUPT_FORMATS = ("jpg", "png", "dng", "heic", "avif", "jxl", "webp")

    def __init__(self, config: E2EConfig | None = None) -> None:
        self.config = config or E2EConfig.default()

    def _corrupt_base_bytes(self, ext: str) -> bytes:
        import io

        if ext in ("jpg", "png", "webp"):
            buf = io.BytesIO()
            im = _make_gradient_image(256, 256)
            pil_fmt = {"jpg": "JPEG", "png": "PNG", "webp": "WEBP"}[ext]
            im.save(buf, format=pil_fmt)
            return buf.getvalue()
        if ext == "dng":
            return (self.config.r12_mix_dir / "IMG_20261123_TEST_RAW.dng").read_bytes()
        if ext == "heic":
            return (self.config.samples_dir / "09-heic-hdr.heic").read_bytes()
        if ext == "avif":
            return (self.config.samples_dir / "08-avif-hdr.avif").read_bytes()
        if ext == "jxl":
            return (self.config.samples_dir / "01-jxl-still.jxl").read_bytes()
        raise ValueError(f"Unsupported corrupt fixture extension: {ext}")

    def ensure_all_fixtures(self, force: bool = False) -> dict[str, list[Path]]:
        base_dir = self.config.fixtures_dir
        base_dir.mkdir(parents=True, exist_ok=True)
        rng = random.Random(20261126)

        categories: dict[str, list[Path]] = {
            "corrupt": [],
            "polyglot": [],
            "tiling": [],
            "orientation": [],
            "delete_strip": [],
        }

        # 1. Corrupt suite (7 formats x 4 variants = 28 files)
        corrupt_dir = base_dir / "corrupt"
        corrupt_dir.mkdir(parents=True, exist_ok=True)
        for ext in self.CORRUPT_FORMATS:
            raw_bytes = self._corrupt_base_bytes(ext)
            header_len = 64 if ext in ("dng", "heic", "avif") else 32
            trunc_len = max(64, int(len(raw_bytes) * 0.35))
            variants = [
                (f"corrupt_{ext}_0byte.{ext}", b""),
                (f"corrupt_{ext}_rand4k.{ext}", rng.randbytes(4096)),
                (f"corrupt_{ext}_header_only.{ext}", raw_bytes[:header_len]),
                (f"corrupt_{ext}_trunc35.{ext}", raw_bytes[:trunc_len]),
            ]
            for name, content in variants:
                dest = corrupt_dir / name
                if force or not dest.exists() or dest.stat().st_size != len(content):
                    dest.write_bytes(content)
                categories["corrupt"].append(dest)

        # 2. Polyglot suite (2 files)
        poly_dir = base_dir / "polyglot"
        poly_dir.mkdir(parents=True, exist_ok=True)
        avif_as_jpg = poly_dir / "polyglot_avif_as.jpg"
        avif_src = self.config.samples_dir / "08-avif-hdr.avif"
        if force or not avif_as_jpg.exists() or avif_as_jpg.stat().st_size != avif_src.stat().st_size:
            shutil.copyfile(avif_src, avif_as_jpg)
        categories["polyglot"].append(avif_as_jpg)

        png_as_dng = poly_dir / "polyglot_png_as.dng"
        if force or not png_as_dng.exists():
            _make_gradient_image(256, 256).save(png_as_dng, format="PNG")
        categories["polyglot"].append(png_as_dng)

        # 3. Tiling boundary & minimum size suite (6 files)
        tiling_dir = base_dir / "tiling"
        tiling_dir.mkdir(parents=True, exist_ok=True)
        tiling_specs = [
            ("tile_3072x4096_below.jpg", 3072, 4096, "JPEG"),
            ("tile_4800x4800_below.jpg", 4800, 4800, "JPEG"),
            ("tile_5000x5000_above.jpg", 5000, 5000, "JPEG"),
            ("tile_7000x512_above.jpg", 7000, 512, "JPEG"),
            ("min_1x1.png", 1, 1, "PNG"),
            ("min_1x1.jpg", 1, 1, "JPEG"),
        ]
        for fname, w, h, pil_fmt in tiling_specs:
            dest = tiling_dir / fname
            if force or not dest.exists():
                im = _make_tiling_image(w, h) if w > 1 else Image.new("RGB", (1, 1), (200, 80, 40))
                im.save(dest, format=pil_fmt, quality=85)
            categories["tiling"].append(dest)

        # 4. EXIF Orientation quadrant suite (3 files)
        orient_dir = base_dir / "orientation"
        orient_dir.mkdir(parents=True, exist_ok=True)
        base_quad = Image.new("RGB", (640, 480))
        qdraw = ImageDraw.Draw(base_quad)
        qdraw.rectangle([0, 0, 319, 239], fill=(220, 40, 40))      # TL: Red
        qdraw.rectangle([320, 0, 639, 239], fill=(40, 200, 40))    # TR: Green
        qdraw.rectangle([0, 240, 319, 479], fill=(40, 40, 220))    # BL: Blue
        qdraw.rectangle([320, 240, 639, 479], fill=(230, 220, 40)) # BR: Yellow

        orient_specs = [
            ("orient_3_180.jpg", 3, Image.Transpose.ROTATE_180),
            ("orient_6_90cw.jpg", 6, Image.Transpose.ROTATE_90),
            ("orient_8_270cw.jpg", 8, Image.Transpose.ROTATE_270),
        ]
        for fname, tag_val, transpose_op in orient_specs:
            dest = orient_dir / fname
            if force or not dest.exists():
                stored = base_quad.transpose(transpose_op)
                exif = Image.Exif()
                exif[_EXIF_TAG_ORIENTATION] = tag_val
                stored.save(dest, format="JPEG", quality=95, exif=exif.tobytes())
            categories["orientation"].append(dest)

        # 5. Timeline Delete Strip (6 solid-color JPEGs dated today)
        del_dir = base_dir / "delete_strip"
        del_dir.mkdir(parents=True, exist_ok=True)
        strip_specs = [
            ("del_01_red.jpg", (220, 40, 40)),
            ("del_02_green.jpg", (40, 200, 40)),
            ("del_03_blue.jpg", (40, 40, 220)),
            ("del_04_yellow.jpg", (230, 220, 40)),
            ("del_05_magenta.jpg", (210, 40, 210)),
            ("del_06_cyan.jpg", (40, 210, 210)),
        ]
        now = dt.datetime.now()
        today_base = dt.datetime(now.year, now.month, now.day, 12, 0, 0)
        for idx, (fname, color) in enumerate(strip_specs):
            dest = del_dir / fname
            stamp_dt = today_base + dt.timedelta(seconds=(50 - idx * 5))
            exif_str = stamp_dt.strftime("%Y:%m:%d %H:%M:%S")
            # Always refresh if missing or EXIF date is not today
            needs_write = force or not dest.exists()
            if not needs_write:
                try:
                    with Image.open(dest) as chk:
                        ex = chk.getexif()
                        cur_dt = str(ex.get(_EXIF_TAG_DATETIME_ORIGINAL) or ex.get(_EXIF_TAG_DATETIME) or "")
                        if not cur_dt.startswith(today_base.strftime("%Y:%m:%d")):
                            needs_write = True
                except Exception:
                    needs_write = True
            if needs_write:
                im = Image.new("RGB", (480, 480), color)
                exif = Image.Exif()
                exif[_EXIF_TAG_DATETIME] = exif_str
                exif[_EXIF_TAG_DATETIME_ORIGINAL] = exif_str
                exif[_EXIF_TAG_DATETIME_DIGITIZED] = exif_str
                im.save(dest, format="JPEG", quality=95, exif=exif.tobytes())
            ts = stamp_dt.timestamp()
            os.utime(dest, (ts, ts))
            categories["delete_strip"].append(dest)

        return categories

    def get_sample_path(self, name: str) -> Path:
        direct_roots = (
            self.config.samples_dir,
            self.config.r12_mix_dir,
            self.config.raw_samples_dir,
            self.config.fixtures_dir,
        )
        for root in direct_roots:
            candidate = root / name
            if candidate.exists():
                return candidate
        if self.config.fixtures_dir.exists():
            for match in self.config.fixtures_dir.rglob(name):
                if match.is_file():
                    return match
        raise FileNotFoundError(f"Sample {name!r} not found in configured asset directories")

    def get_raw_samples(self, include_corrupt: bool = True) -> list[dict[str, Any]]:
        manifest_path = self.config.raw_samples_dir / "manifest.json"
        payload = json.loads(manifest_path.read_text(encoding="utf-8"))
        out: list[dict[str, Any]] = []
        for entry in payload.get("samples", []):
            if not include_corrupt and entry.get("is_corrupt", False):
                continue
            item = dict(entry)
            item["path"] = self.config.raw_samples_dir / entry["filename"]
            out.append(item)
        return out

    def list_synthetic(self, category: str | None = None) -> list[Path]:
        if category:
            cat_dir = self.config.fixtures_dir / category
            if not cat_dir.exists():
                return []
            return sorted(p for p in cat_dir.iterdir() if p.is_file())
        if not self.config.fixtures_dir.exists():
            return []
        return sorted(p for p in self.config.fixtures_dir.rglob("*") if p.is_file())
