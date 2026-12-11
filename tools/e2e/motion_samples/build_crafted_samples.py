#!/usr/bin/env python3
"""
Build spec-accurate single-file Motion Photo test samples covering all 7 OEMs
(Google Pixel, OPPO, vivo, Samsung, Xiaomi, Huawei, Honor), JPEG & HEIC containers,
UltraHDR+MotionPhoto, 8K HEVC high-resolution, and negative controls.

Every generated sample embeds a REAL playable MP4 (H.264 or HEVC) encoded via ffmpeg
and a REAL decodable JPEG or HEIC primary still image.
"""

from __future__ import annotations

import json
import pathlib
import shutil
import struct
import subprocess
import tempfile

SAMPLES_DIR = pathlib.Path(__file__).resolve().parent
WORKSPACE_SAMPLES = SAMPLES_DIR.parents[2] / "格式样张"


def run_ffmpeg(args: list[str]) -> None:
    cmd = ["ffmpeg", "-y", "-hide_banner", "-loglevel", "error", *args]
    res = subprocess.run(cmd, capture_output=True, text=True)
    if res.returncode != 0:
        raise RuntimeError(f"ffmpeg failed ({' '.join(cmd)}): {res.stderr}")


def make_base_jpeg(tmp: pathlib.Path, color: str, label: str, w: int = 640, h: int = 480) -> bytes:
    out = tmp / f"base_{label}.jpg"
    run_ffmpeg([
        "-f", "lavfi", "-i", f"color=c={color}:s={w}x{h}:d=0.1",
        "-frames:v", "1", "-q:v", "4", str(out)
    ])
    return out.read_bytes()


def make_gainmap_jpeg(tmp: pathlib.Path, w: int = 320, h: int = 240) -> bytes:
    out = tmp / "gainmap.jpg"
    run_ffmpeg([
        "-f", "lavfi", "-i", f"color=c=gray:s={w}x{h}:d=0.1",
        "-frames:v", "1", "-q:v", "6", str(out)
    ])
    return out.read_bytes()


def make_mp4(tmp: pathlib.Path, name: str, codec: str = "libx264", w: int = 640, h: int = 480,
             dur: float = 1.2, fps: int = 24, moov_at_end: bool = True, audio: bool = True) -> bytes:
    out = tmp / f"{name}.mp4"
    args = [
        "-f", "lavfi", "-i", f"testsrc2=size={w}x{h}:rate={fps}:duration={dur}",
    ]
    if audio:
        args += ["-f", "lavfi", "-i", f"sine=frequency=440:duration={dur}"]
    args += ["-c:v", codec, "-pix_fmt", "yuv420p"]
    if codec == "libx265":
        args += ["-tag:v", "hvc1", "-preset", "ultrafast", "-x265-params", "log-level=error"]
    else:
        args += ["-preset", "ultrafast", "-profile:v", "baseline"]
    if audio:
        args += ["-c:a", "aac", "-b:a", "64k", "-shortest"]
    if not moov_at_end:
        args += ["-movflags", "+faststart"]
    args += [str(out)]
    run_ffmpeg(args)
    return out.read_bytes()


def build_minimal_exif_app1(make: str, model: str, user_comment: str | None = None) -> bytes:
    """Build a valid big-endian TIFF EXIF APP1 segment with Make, Model, and optional UserComment."""
    make_b = make.encode("ascii") + b"\x00"
    model_b = model.encode("ascii") + b"\x00"

    entries = []
    # IFD0 tags: 0x010F Make (ASCII=2), 0x0110 Model (ASCII=2), optional 0x8769 ExifIFDPointer (LONG=4)
    has_exif_ifd = user_comment is not None
    ifd0_count = 3 if has_exif_ifd else 2
    # TIFF header = 8 bytes; IFD0 = 2 + 12*ifd0_count + 4
    data_offset = 8 + 2 + 12 * ifd0_count + 4

    def pad2(b: bytes) -> bytes:
        return b + (b"\x00" if len(b) % 2 == 1 else b"")

    blob = bytearray()
    make_off = data_offset + len(blob)
    blob.extend(pad2(make_b))
    model_off = data_offset + len(blob)
    blob.extend(pad2(model_b))

    entries.append((0x010F, 2, len(make_b), make_off))
    entries.append((0x0110, 2, len(model_b), model_off))

    if has_exif_ifd:
        exif_ifd_off = data_offset + len(blob)
        entries.append((0x8769, 4, 1, exif_ifd_off))
        uc_payload = b"ASCII\x00\x00\x00" + user_comment.encode("ascii")
        # ExifIFD: 2 + 12*1 + 4 = 18 bytes
        uc_off = exif_ifd_off + 18
        blob.extend(struct.pack(">H", 1))
        blob.extend(struct.pack(">HHII", 0x9286, 7, len(uc_payload), uc_off))
        blob.extend(struct.pack(">I", 0))
        blob.extend(pad2(uc_payload))

    tiff = bytearray(b"MM\x00\x2a\x00\x00\x00\x08")
    tiff.extend(struct.pack(">H", len(entries)))
    for tag, typ, cnt, val in entries:
        if typ == 2 and cnt <= 4:
            raw = (make_b if tag == 0x010F else model_b).ljust(4, b"\x00")
            tiff.extend(struct.pack(">HHI", tag, typ, cnt) + raw)
        else:
            tiff.extend(struct.pack(">HHII", tag, typ, cnt, val))
    tiff.extend(struct.pack(">I", 0))
    tiff.extend(blob)

    payload = b"Exif\x00\x00" + bytes(tiff)
    return b"\xff\xe1" + struct.pack(">H", len(payload) + 2) + payload


def build_xmp_app1(xmp_xml: str) -> bytes:
    xmp_bytes = (
        '<?xpacket begin="\ufeff" id="W5M0MpCehiHzreSzNTczkc9d"?>\n'
        + xmp_xml.strip()
        + '\n<?xpacket end="w"?>'
    ).encode("utf-8")
    payload = b"http://ns.adobe.com/xap/1.0/\x00" + xmp_bytes
    return b"\xff\xe1" + struct.pack(">H", len(payload) + 2) + payload


def inject_jpeg_segments(jpeg: bytes, segments: list[bytes]) -> bytes:
    assert jpeg[:2] == b"\xff\xd8"
    return b"\xff\xd8" + b"".join(segments) + jpeg[2:]


def extract_clean_heic_base(src_heic: pathlib.Path) -> bytes:
    """Take a real HEIC file and strip any trailing mpvd/sefd/free motion boxes, leaving a valid static HEIC."""
    data = src_heic.read_bytes()
    out = bytearray()
    off = 0
    while off + 8 <= len(data):
        sz, bt = struct.unpack(">I4s", data[off:off + 8])
        hdr = 8
        if sz == 1:
            sz = struct.unpack(">Q", data[off + 8:off + 16])[0]
            hdr = 16
        elif sz == 0:
            sz = len(data) - off
        if bt not in (b"mpvd", b"sefd"):
            out.extend(data[off:off + sz])
        off += sz
    return bytes(out)


def build_isobmff_box(btype: bytes, payload: bytes) -> bytes:
    assert len(btype) == 4
    total = 8 + len(payload)
    if total <= 0xFFFFFFFF:
        return struct.pack(">I4s", total, btype) + payload
    return struct.pack(">I4sQ", 1, btype, 16 + len(payload)) + payload


def build_heic_with_xmp_and_boxes(base_heic: bytes, xmp_xml: str | None, make: str | None,
                                  extra_boxes: list[bytes]) -> bytes:
    """
    Build a valid HEIC container by taking a real decodable static HEIC (e.g. 09-heic-hdr.heic),
    optionally adding an XMP uuid box (standard Adobe XMP UUID BE7ACFCB-97A9-42E8-9C71-999491E3AFAC)
    and optional brand metadata box, followed by extra top-level boxes (mpvd / free / sefd).
    Note: keeping original ftyp/meta/mdat untouched preserves all iloc offsets 100%!
    """
    parts = [base_heic]
    if make:
        # Lightweight brand EXIF/make marker inside a free/udta-safe box before XMP so make is visible
        # without shifting any iloc offsets in base_heic!
        exif_payload = build_minimal_exif_app1(make, f"{make} MotionTest")[4:]
        parts.append(build_isobmff_box(b"Exif", b"\x00\x00\x00\x00" + exif_payload))
    if xmp_xml:
        xmp_uuid = bytes.fromhex("be7acfcb97a942e89c71999491e3afac")
        xmp_bytes = (
            '<?xpacket begin="\ufeff" id="W5M0MpCehiHzreSzNTczkc9d"?>\n'
            + xmp_xml.strip()
            + '\n<?xpacket end="w"?>'
        ).encode("utf-8")
        parts.append(build_isobmff_box(b"uuid", xmp_uuid + xmp_bytes))
    parts.extend(extra_boxes)
    return b"".join(parts)


def build_vivo_uuid_trailer(live_id: str, image_time: int = 18) -> bytes:
    """Exact vivo single-file UUID trailer matching ZlcVivoSinglePlugin.kt / vivo_modern_inventory.h."""
    footer_json = json.dumps({
        "com.vivo.gallery.livePhoto.otherPhone.MotionRotationOffset": 0,
        "com.android.camera.imageTime": image_time,
        "com.vivo.gallery.file.convert": 10004,
        "com.vivo.gallery.livePhoto.otherPhone.MotionRotationCheck": 1,
        "com.android.camera.livephoto": live_id,
        "version": 2200,
    }, separators=(",", ":")).encode("utf-8")
    prefix = b"vivoMediaExtInfo"
    marker = b"cameralbum!"
    magic = bytes([0x1B, 0x2A, 0x39, 0x48, 0x57, 0x66, 0x75, 0x84, 0x93, 0xA2, 0xB3])
    id_bytes = live_id.encode("ascii")[:28].ljust(28, b"0")
    tail = id_bytes + b"\xff\xff\xff\xff" + magic
    footer = (
        prefix + footer_json
        + struct.pack(">I", len(footer_json))
        + marker
        + struct.pack(">I", len(tail) + 4)
        + tail
    )
    # Standard vivo UUID box type
    vivo_uuid = bytes.fromhex("7669766f4d65646961457874496e666f")
    return build_isobmff_box(b"uuid", vivo_uuid + footer)


def insert_box_into_moov(mp4_bytes: bytes, child_type: bytes, child_payload: bytes) -> bytes:
    """Append a child box (e.g. 'lpex') inside top-level 'moov' without shifting mdat chunk offsets."""
    off = 0
    while off + 8 <= len(mp4_bytes):
        sz, bt = struct.unpack(">I4s", mp4_bytes[off:off + 8])
        if bt == b"moov" and off + sz == len(mp4_bytes):
            child = build_isobmff_box(child_type, child_payload)
            new_moov_sz = sz + len(child)
            return mp4_bytes[:off] + struct.pack(">I4s", new_moov_sz, b"moov") + mp4_bytes[off + 8:] + child
        if sz < 8:
            break
        off += sz
    return mp4_bytes


def build_samsung_sef_jpeg_tail(mp4_bytes: bytes, version_str: str = "mpv3") -> tuple[bytes, bytes]:
    """
    Return (pre_mp4_header_24B, post_mp4_trailer_75B) matching real_xiaomi_redmi_k90_hyperos.jpg
    and Samsung Galaxy Tab S9 mpv3 JPEG layout.
    """
    pre = b"\x00\x00\x30\x0a" + struct.pack("<I", 16) + b"MotionPhoto_Data"
    ver_tag = b"\x00\x00\x31\x0a" + struct.pack("<I", 19) + b"MotionPhoto_Version" + version_str.encode("ascii")
    mp_len = len(pre) + len(mp4_bytes)
    ver_len = len(ver_tag)
    sefh = (
        b"SEFH"
        + struct.pack("<II", 107, 2)
        + b"\x00\x00\x30\x0a" + struct.pack("<II", mp_len + ver_len, mp_len)
        + b"\x00\x00\x31\x0a" + struct.pack("<II", ver_len, ver_len)
    )
    sefh += struct.pack("<I", len(sefh)) + b"SEFT"
    return pre, ver_tag + sefh


def pad20(s: str) -> bytes:
    return s.encode("ascii")[:20].ljust(20, b" ")


def build_huawei_honor_footer(mp4_len: int, prefix_tag: str, start_ms: int = 0, dur_ms: int = 1200) -> bytes:
    """
    Exact 60-byte ASCII trailer verified against huawei_conformance.cpp & Map9876/video-to-live-photo-honor:
      [0..20)  : 'v6_f15              ' (Huawei) or 'v2_f12              ' (Honor)
      [20..40) : '0:1200              '
      [40..60) : 'LIVE_<mp4_len + 20> '
    """
    return pad20(prefix_tag) + pad20(f"{start_ms}:{dur_ms}") + pad20(f"LIVE_{mp4_len + 20}")


def main() -> None:
    # 1. Clean up non-JPEG neg_real_normal_jpeg.jpg (was PNG from ente repo) and rename pixel8 UltraHDR negative
    bad_png = SAMPLES_DIR / "neg_real_normal_jpeg.jpg"
    if bad_png.exists() and bad_png.read_bytes()[:4] == b"\x89PNG":
        bad_png.unlink()
    p8_old = SAMPLES_DIR / "real_pixel8_v2.jpg"
    p8_new = SAMPLES_DIR / "neg_real_pixel8_ultrahdr_only.jpg"
    if p8_old.exists() and not p8_new.exists():
        p8_old.rename(p8_new)

    # Copy workspace animated HEIC / AVIF negative controls
    for src_name, dst_name in [
        ("06-heic-animated.heic", "neg_animated_heic_msf1.heic"),
        ("05-avif-animated.avif", "neg_animated_avif.avif"),
    ]:
        src = WORKSPACE_SAMPLES / src_name
        dst = SAMPLES_DIR / dst_name
        if src.exists() and not dst.exists():
            shutil.copyfile(src, dst)

    static_heic_src = WORKSPACE_SAMPLES / "09-heic-hdr.heic"
    assert static_heic_src.exists(), f"Missing {static_heic_src}"
    base_heic = static_heic_src.read_bytes()

    with tempfile.TemporaryDirectory() as td:
        tmp = pathlib.Path(td)

        # Generate reusable real MP4 video payloads (H.264, HEVC, and 8K HEVC!)
        print("Encoding H.264 MP4...")
        mp4_h264 = make_mp4(tmp, "h264", codec="libx264", w=640, h=480, dur=1.2, fps=24, moov_at_end=True)
        print(f"  mp4_h264 = {len(mp4_h264):,} bytes")

        print("Encoding HEVC MP4...")
        mp4_hevc = make_mp4(tmp, "hevc", codec="libx265", w=1280, h=720, dur=1.2, fps=30, moov_at_end=True)
        print(f"  mp4_hevc = {len(mp4_hevc):,} bytes")

        print("Encoding 8K (7680x4320) HEVC MP4...")
        # Real 8K 7680x4320 HEVC clip (0.4s @ 10fps = 4 frames, fast ultrafast encode, real 8K SPS/PPS/hvcC!)
        mp4_8k_hevc = make_mp4(tmp, "8k_hevc", codec="libx265", w=7680, h=4320, dur=0.4, fps=10, moov_at_end=True, audio=True)
        print(f"  mp4_8k_hevc = {len(mp4_8k_hevc):,} bytes")

        gainmap_jpg = make_gainmap_jpeg(tmp)

        # ---- 1. Google Pixel HEIC Motion Photo V2 (pure mpvd, no sefd) ----
        xmp_pixel_heic = f"""
<x:xmpmeta xmlns:x="adobe:ns:meta/">
  <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
    <rdf:Description rdf:about=""
      xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
      xmlns:Container="http://ns.google.com/photos/1.0/container/"
      xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
      GCamera:MotionPhoto="1"
      GCamera:MotionPhotoVersion="1"
      GCamera:MotionPhotoPresentationTimestampUs="600000">
      <Container:Directory>
        <rdf:Seq>
          <rdf:li rdf:parseType="Resource">
            <Container:Item Item:Mime="image/heic" Item:Semantic="Primary" Item:Length="0" Item:Padding="8"/>
          </rdf:li>
          <rdf:li rdf:parseType="Resource">
            <Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="{len(mp4_h264)}" Item:Padding="0"/>
          </rdf:li>
        </rdf:Seq>
      </Container:Directory>
    </rdf:Description>
  </rdf:RDF>
</x:xmpmeta>"""
        (SAMPLES_DIR / "crafted_pixel_heic_mpvd_v2.heic").write_bytes(
            build_heic_with_xmp_and_boxes(base_heic, xmp_pixel_heic, "Google", [build_isobmff_box(b"mpvd", mp4_h264)])
        )

        # ---- 2. Google Pixel V2 <rdf:li> child-element XML syntax ----
        jpg_gchild = make_base_jpeg(tmp, "0x1E88E5", "gchild")
        xmp_gchild = f"""
<x:xmpmeta xmlns:x="adobe:ns:meta/">
  <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
    <rdf:Description rdf:about=""
      xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
      xmlns:Container="http://ns.google.com/photos/1.0/container/"
      xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
      GCamera:MotionPhoto="1"
      GCamera:MotionPhotoVersion="1"
      GCamera:MotionPhotoPresentationTimestampUs="500000">
      <Container:Directory>
        <rdf:Seq>
          <rdf:li rdf:parseType="Resource">
            <Item:Mime>image/jpeg</Item:Mime>
            <Item:Semantic>Primary</Item:Semantic>
            <Item:Length>0</Item:Length>
            <Item:Padding>0</Item:Padding>
          </rdf:li>
          <rdf:li rdf:parseType="Resource">
            <Item:Mime>video/mp4</Item:Mime>
            <Item:Semantic>MotionPhoto</Item:Semantic>
            <Item:Length>{len(mp4_h264)}</Item:Length>
            <Item:Padding>0</Item:Padding>
          </rdf:li>
        </rdf:Seq>
      </Container:Directory>
    </rdf:Description>
  </rdf:RDF>
</x:xmpmeta>"""
        (SAMPLES_DIR / "crafted_google_v2_rdf_child_syntax.jpg").write_bytes(
            inject_jpeg_segments(jpg_gchild, [
                build_minimal_exif_app1("Google", "Pixel 9 Pro"),
                build_xmp_app1(xmp_gchild),
            ]) + mp4_h264
        )

        # ---- 3. OPPO ColorOS OLive Photo V2 JPEG ----
        jpg_oppo = make_base_jpeg(tmp, "0x2E7D32", "oppo")
        xmp_oppo = f"""
<x:xmpmeta xmlns:x="adobe:ns:meta/">
  <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
    <rdf:Description rdf:about=""
      xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
      xmlns:OpCamera="http://ns.oplus.com/photos/1.0/camera/"
      xmlns:Container="http://ns.google.com/photos/1.0/container/"
      xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
      GCamera:MotionPhoto="1"
      GCamera:MotionPhotoVersion="1"
      GCamera:MotionPhotoPresentationTimestampUs="650000"
      OpCamera:MotionPhotoPrimaryPresentationTimestampUs="650000"
      OpCamera:MotionPhotoOwner="oplus"
      OpCamera:OLivePhotoVersion="2"
      OpCamera:VideoLength="{len(mp4_h264)}">
      <Container:Directory>
        <rdf:Seq>
          <rdf:li rdf:parseType="Resource">
            <Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary" Item:Length="0" Item:Padding="0"/>
          </rdf:li>
          <rdf:li rdf:parseType="Resource">
            <Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="{len(mp4_h264)}" Item:Padding="0"/>
          </rdf:li>
        </rdf:Seq>
      </Container:Directory>
    </rdf:Description>
  </rdf:RDF>
</x:xmpmeta>"""
        (SAMPLES_DIR / "crafted_oppo_coloros_olive_v2.jpg").write_bytes(
            inject_jpeg_segments(jpg_oppo, [
                build_minimal_exif_app1("OPPO", "OPPO Find X8 Ultra", "oplus_11534336"),
                build_xmp_app1(xmp_oppo),
            ]) + mp4_h264
        )

        # ---- 4. OPPO ColorOS ProXDR UltraHDR + OLive Photo JPEG (HEVC video) ----
        jpg_oppo_hdr = make_base_jpeg(tmp, "0x00897B", "oppo_hdr")
        xmp_oppo_hdr = f"""
<x:xmpmeta xmlns:x="adobe:ns:meta/">
  <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
    <rdf:Description rdf:about=""
      xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
      xmlns:OpCamera="http://ns.oplus.com/photos/1.0/camera/"
      xmlns:Container="http://ns.google.com/photos/1.0/container/"
      xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
      xmlns:hdrgm="http://ns.adobe.com/hdr-gain-map/1.0/"
      hdrgm:Version="1.0"
      GCamera:MotionPhoto="1"
      GCamera:MotionPhotoVersion="1"
      GCamera:MotionPhotoPresentationTimestampUs="720000"
      OpCamera:MotionPhotoPrimaryPresentationTimestampUs="720000"
      OpCamera:MotionPhotoOwner="oplus"
      OpCamera:OLivePhotoVersion="2"
      OpCamera:VideoLength="{len(mp4_hevc)}">
      <Container:Directory>
        <rdf:Seq>
          <rdf:li rdf:parseType="Resource">
            <Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary"/>
          </rdf:li>
          <rdf:li rdf:parseType="Resource">
            <Container:Item Item:Mime="image/jpeg" Item:Semantic="GainMap" Item:Length="{len(gainmap_jpg)}"/>
          </rdf:li>
          <rdf:li rdf:parseType="Resource">
            <Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="{len(mp4_hevc)}" Item:Padding="0"/>
          </rdf:li>
        </rdf:Seq>
      </Container:Directory>
    </rdf:Description>
  </rdf:RDF>
</x:xmpmeta>"""
        (SAMPLES_DIR / "crafted_oppo_coloros_ultrahdr_hevc.jpg").write_bytes(
            inject_jpeg_segments(jpg_oppo_hdr, [
                build_minimal_exif_app1("OnePlus", "OnePlus 13", "oplus_11534336"),
                build_xmp_app1(xmp_oppo_hdr),
            ]) + gainmap_jpg + mp4_hevc
        )

        # ---- 5. OPPO ColorOS OLive Photo HEIC (mpvd + OpCamera XMP) ----
        xmp_oppo_heic = f"""
<x:xmpmeta xmlns:x="adobe:ns:meta/">
  <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
    <rdf:Description rdf:about=""
      xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
      xmlns:OpCamera="http://ns.oplus.com/photos/1.0/camera/"
      xmlns:Container="http://ns.google.com/photos/1.0/container/"
      xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
      GCamera:MotionPhoto="1"
      GCamera:MotionPhotoVersion="1"
      GCamera:MotionPhotoPresentationTimestampUs="550000"
      OpCamera:MotionPhotoOwner="oplus"
      OpCamera:OLivePhotoVersion="2"
      OpCamera:VideoLength="{len(mp4_hevc)}">
      <Container:Directory>
        <rdf:Seq>
          <rdf:li rdf:parseType="Resource">
            <Container:Item Item:Mime="image/heic" Item:Semantic="Primary" Item:Length="0" Item:Padding="8"/>
          </rdf:li>
          <rdf:li rdf:parseType="Resource">
            <Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="{len(mp4_hevc)}" Item:Padding="0"/>
          </rdf:li>
        </rdf:Seq>
      </Container:Directory>
    </rdf:Description>
  </rdf:RDF>
</x:xmpmeta>"""
        (SAMPLES_DIR / "crafted_oppo_coloros_olive.heic").write_bytes(
            build_heic_with_xmp_and_boxes(base_heic, xmp_oppo_heic, "OPPO", [build_isobmff_box(b"mpvd", mp4_hevc)])
        )

        # ---- 6. vivo OriginOS X300 Single-File Live Photo JPEG (with lpex + trailing vivo uuid box) ----
        lpex_payload = b"LivePhotoExtension" + json.dumps({
            "coverFramePts": 600000, "version": 1, "videoSize": [640, 480]
        }, separators=(",", ":")).encode("utf-8")
        vivo_mp4 = insert_box_into_moov(mp4_h264, b"lpex", lpex_payload)
        vivo_uuid_box = build_vivo_uuid_trailer("1733117200000VIVO00000000001")
        jpg_vivo = make_base_jpeg(tmp, "0x1565C0", "vivo")
        xmp_vivo = f"""
<x:xmpmeta xmlns:x="adobe:ns:meta/">
  <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
    <rdf:Description rdf:about=""
      xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
      xmlns:Container="http://ns.google.com/photos/1.0/container/"
      xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
      GCamera:MotionPhoto="1"
      GCamera:MotionPhotoVersion="1"
      GCamera:MotionPhotoPresentationTimestampUs="600000">
      <Container:Directory>
        <rdf:Seq>
          <rdf:li rdf:parseType="Resource">
            <Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary"/>
          </rdf:li>
          <rdf:li rdf:parseType="Resource">
            <Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="{len(vivo_mp4) + len(vivo_uuid_box)}" Item:Padding="0"/>
          </rdf:li>
        </rdf:Seq>
      </Container:Directory>
    </rdf:Description>
  </rdf:RDF>
</x:xmpmeta>"""
        (SAMPLES_DIR / "crafted_vivo_originos_single_x300.jpg").write_bytes(
            inject_jpeg_segments(jpg_vivo, [
                build_minimal_exif_app1("vivo", "vivo X300 Pro"),
                build_xmp_app1(xmp_vivo),
            ]) + vivo_mp4 + vivo_uuid_box
        )

        # ---- 7. vivo OriginOS Single-File UltraHDR + Live Photo JPEG ----
        vivo_mp4_hevc = insert_box_into_moov(mp4_hevc, b"lpex", lpex_payload)
        vivo_uuid_box2 = build_vivo_uuid_trailer("1733117200002VIVO00000000002")
        jpg_vivo_hdr = make_base_jpeg(tmp, "0x0D47A1", "vivo_hdr")
        xmp_vivo_hdr = f"""
<x:xmpmeta xmlns:x="adobe:ns:meta/">
  <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
    <rdf:Description rdf:about=""
      xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
      xmlns:Container="http://ns.google.com/photos/1.0/container/"
      xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
      xmlns:hdrgm="http://ns.adobe.com/hdr-gain-map/1.0/"
      hdrgm:Version="1.0"
      GCamera:MotionPhoto="1"
      GCamera:MotionPhotoVersion="1"
      GCamera:MotionPhotoPresentationTimestampUs="620000">
      <Container:Directory>
        <rdf:Seq>
          <rdf:li rdf:parseType="Resource">
            <Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary"/>
          </rdf:li>
          <rdf:li rdf:parseType="Resource">
            <Container:Item Item:Mime="image/jpeg" Item:Semantic="GainMap" Item:Length="{len(gainmap_jpg)}"/>
          </rdf:li>
          <rdf:li rdf:parseType="Resource">
            <Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="{len(vivo_mp4_hevc) + len(vivo_uuid_box2)}" Item:Padding="0"/>
          </rdf:li>
        </rdf:Seq>
      </Container:Directory>
    </rdf:Description>
  </rdf:RDF>
</x:xmpmeta>"""
        (SAMPLES_DIR / "crafted_vivo_originos_ultrahdr_single.jpg").write_bytes(
            inject_jpeg_segments(jpg_vivo_hdr, [
                build_minimal_exif_app1("vivo", "iQOO 13"),
                build_xmp_app1(xmp_vivo_hdr),
            ]) + gainmap_jpg + vivo_mp4_hevc + vivo_uuid_box2
        )

        # ---- 8. vivo OriginOS Single-File Live Photo HEIC ----
        xmp_vivo_heic = f"""
<x:xmpmeta xmlns:x="adobe:ns:meta/">
  <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
    <rdf:Description rdf:about=""
      xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
      xmlns:Container="http://ns.google.com/photos/1.0/container/"
      xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
      GCamera:MotionPhoto="1"
      GCamera:MotionPhotoVersion="1"
      GCamera:MotionPhotoPresentationTimestampUs="600000">
      <Container:Directory>
        <rdf:Seq>
          <rdf:li rdf:parseType="Resource">
            <Container:Item Item:Mime="image/heic" Item:Semantic="Primary" Item:Length="0" Item:Padding="8"/>
          </rdf:li>
          <rdf:li rdf:parseType="Resource">
            <Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="{len(vivo_mp4_hevc)}" Item:Padding="0"/>
          </rdf:li>
        </rdf:Seq>
      </Container:Directory>
    </rdf:Description>
  </rdf:RDF>
</x:xmpmeta>"""
        (SAMPLES_DIR / "crafted_vivo_originos_single.heic").write_bytes(
            build_heic_with_xmp_and_boxes(base_heic, xmp_vivo_heic, "vivo", [build_isobmff_box(b"mpvd", vivo_mp4_hevc)])
        )

        # ---- 9. Xiaomi MIUI Legacy V1 JPEG (MicroVideoOffset + MiCamera:XMPMeta) ----
        jpg_mi_v1 = make_base_jpeg(tmp, "0xFF6F00", "mi_v1")
        xmp_mi_v1 = f"""
<x:xmpmeta xmlns:x="adobe:ns:meta/">
  <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
    <rdf:Description rdf:about=""
      xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
      xmlns:MiCamera="http://ns.xiaomi.com/photos/1.0/camera/"
      GCamera:MicroVideo="1"
      GCamera:MicroVideoVersion="1"
      GCamera:MicroVideoOffset="{len(mp4_h264)}"
      GCamera:MicroVideoPresentationTimestampUs="500000"
      MiCamera:XMPMeta="&lt;video_madrid_image offset=&quot;0&quot; length=&quot;0&quot;/&gt;"/>
  </rdf:RDF>
</x:xmpmeta>"""
        (SAMPLES_DIR / "crafted_xiaomi_miui_legacy_v1.jpg").write_bytes(
            inject_jpeg_segments(jpg_mi_v1, [
                build_minimal_exif_app1("Xiaomi", "Mi 11 Ultra"),
                build_xmp_app1(xmp_mi_v1),
            ]) + mp4_h264
        )

        # ---- 10. Xiaomi HyperOS HEIC Live Photo ----
        xmp_mi_heic = f"""
<x:xmpmeta xmlns:x="adobe:ns:meta/">
  <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
    <rdf:Description rdf:about=""
      xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
      xmlns:MiCamera="http://ns.xiaomi.com/photos/1.0/camera/"
      xmlns:Container="http://ns.google.com/photos/1.0/container/"
      xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
      GCamera:MotionPhoto="1"
      GCamera:MotionPhotoVersion="1"
      GCamera:MotionPhotoPresentationTimestampUs="600000">
      <Container:Directory>
        <rdf:Seq>
          <rdf:li rdf:parseType="Resource">
            <Container:Item Item:Mime="image/heic" Item:Semantic="Primary" Item:Length="0" Item:Padding="8"/>
          </rdf:li>
          <rdf:li rdf:parseType="Resource">
            <Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="{len(mp4_hevc)}" Item:Padding="0"/>
          </rdf:li>
        </rdf:Seq>
      </Container:Directory>
    </rdf:Description>
  </rdf:RDF>
</x:xmpmeta>"""
        (SAMPLES_DIR / "crafted_xiaomi_hyperos_heic.heic").write_bytes(
            build_heic_with_xmp_and_boxes(base_heic, xmp_mi_heic, "Xiaomi", [build_isobmff_box(b"mpvd", mp4_hevc)])
        )

        # ---- 11. Xiaomi 8K (7680x4320) HEVC Live Photo JPEG (with SEF mpv3 dual-trailer!) ----
        jpg_mi_8k = make_base_jpeg(tmp, "0xE65100", "mi_8k", w=1920, h=1080)
        pre_sef, post_sef = build_samsung_sef_jpeg_tail(mp4_8k_hevc, "mpv3")
        xmp_mi_8k = f"""
<x:xmpmeta xmlns:x="adobe:ns:meta/">
  <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
    <rdf:Description rdf:about=""
      xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
      xmlns:Container="http://ns.google.com/photos/1.0/container/"
      xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
      xmlns:hdrgm="http://ns.adobe.com/hdr-gain-map/1.0/"
      hdrgm:Version="1.0"
      GCamera:MotionPhoto="1"
      GCamera:MotionPhotoVersion="1"
      GCamera:MotionPhotoPresentationTimestampUs="200000">
      <Container:Directory>
        <rdf:Seq>
          <rdf:li rdf:parseType="Resource">
            <Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary" Item:Length="0" Item:Padding="{len(pre_sef)}"/>
          </rdf:li>
          <rdf:li rdf:parseType="Resource">
            <Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="{len(mp4_8k_hevc) + len(post_sef)}" Item:Padding="0"/>
          </rdf:li>
        </rdf:Seq>
      </Container:Directory>
    </rdf:Description>
  </rdf:RDF>
</x:xmpmeta>"""
        (SAMPLES_DIR / "crafted_xiaomi_8k_hevc_live.jpg").write_bytes(
            inject_jpeg_segments(jpg_mi_8k, [
                build_minimal_exif_app1("Xiaomi", "Xiaomi 15 Ultra"),
                build_xmp_app1(xmp_mi_8k),
            ]) + pre_sef + mp4_8k_hevc + post_sef
        )

        # ---- 12. Huawei HarmonyOS Moving Picture JPEG (60B v6_f + LIVE_ footer, NO XMP) ----
        jpg_hw = make_base_jpeg(tmp, "0xC62828", "hw_v6")
        hw_footer = build_huawei_honor_footer(len(mp4_hevc), "v6_f15", 0, 1200)
        (SAMPLES_DIR / "crafted_huawei_harmonyos_v6_live.jpg").write_bytes(
            inject_jpeg_segments(jpg_hw, [build_minimal_exif_app1("HUAWEI", "Pura 70 Ultra")])
            + mp4_hevc + hw_footer
        )

        # ---- 13. Huawei Legacy Minimal 20B LIVE_ Footer JPEG (no v6_f header, 40B padding + 20B LIVE_) ----
        jpg_hw_min = make_base_jpeg(tmp, "0xAD1457", "hw_min")
        hw_min_footer = (b" " * 40) + pad20(f"LIVE_{len(mp4_h264) + 20}")
        (SAMPLES_DIR / "crafted_huawei_harmonyos_minimal_20b.jpg").write_bytes(
            inject_jpeg_segments(jpg_hw_min, [build_minimal_exif_app1("HUAWEI", "Mate 40 Pro")])
            + mp4_h264 + hw_min_footer
        )

        # ---- 13b. Huawei EMUI v3_f31_c +1B offset variance (real-world quirk from pulsejet/memories#1703) ----
        jpg_hw_v3 = make_base_jpeg(tmp, "0xB71C1C", "hw_v3")
        # LIVE_ value is mp4_len + 21 (so fileSize - 40 - rawLen is off by -1 byte; true ftyp is at +1)
        hw_v3_footer = pad20("v3_f31_c") + pad20("0:1200") + pad20(f"LIVE_{len(mp4_h264) + 21}")
        (SAMPLES_DIR / "crafted_huawei_emui_v3_plus1_quirk.jpg").write_bytes(
            inject_jpeg_segments(jpg_hw_v3, [build_minimal_exif_app1("HUAWEI", "P40 Pro")])
            + mp4_h264 + hw_v3_footer
        )

        # ---- 14. Huawei HarmonyOS Moving Picture HEIC (trailing 'free' box wrapping MP4 + 60B v6_f footer) ----
        hw_heic_free = build_isobmff_box(b"free", mp4_hevc + build_huawei_honor_footer(len(mp4_hevc), "v6_f18", 0, 1200))
        (SAMPLES_DIR / "crafted_huawei_harmonyos_heic_free.heic").write_bytes(
            build_heic_with_xmp_and_boxes(base_heic, None, "HUAWEI", [hw_heic_free])
        )

        # ---- 15. Honor MagicOS Moving Picture JPEG (HiHonor_OfflineData pre-gap + 60B v2_f + LIVE_ footer) ----
        jpg_honor = make_base_jpeg(tmp, "0x00838F", "honor_v2")
        honor_gap = b"HiHonor_OfflineData\x00" + b"HiHonor_CWMV2\x00" + (b"\x00" * 30)  # 64B vendor gap after EOI!
        honor_footer = build_huawei_honor_footer(len(mp4_hevc), "v2_f12", 0, 1200)
        (SAMPLES_DIR / "crafted_honor_magicos_v2_live.jpg").write_bytes(
            inject_jpeg_segments(jpg_honor, [build_minimal_exif_app1("HONOR", "Magic7 Pro")])
            + honor_gap + mp4_hevc + honor_footer
        )

        # ---- 16. Honor MagicOS Moving Picture HEIC (trailing 'free' box wrapping MP4 + 60B v2_f footer) ----
        honor_heic_free = build_isobmff_box(b"free", mp4_hevc + build_huawei_honor_footer(len(mp4_hevc), "v2_f10", 0, 1200))
        (SAMPLES_DIR / "crafted_honor_magicos_heic_free.heic").write_bytes(
            build_heic_with_xmp_and_boxes(base_heic, None, "HONOR", [honor_heic_free])
        )

        # ---- NEGATIVE CONTROLS ----
        # N1. Plain JPEG
        (SAMPLES_DIR / "neg_plain_jpeg.jpg").write_bytes(
            inject_jpeg_segments(make_base_jpeg(tmp, "0x546E7A", "plain"), [build_minimal_exif_app1("Canon", "EOS R5")])
        )
        # N2. Disabled MotionPhoto="0" even with trailing MP4 bytes
        xmp_disabled = f"""
<x:xmpmeta xmlns:x="adobe:ns:meta/">
  <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
    <rdf:Description rdf:about=""
      xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
      xmlns:Container="http://ns.google.com/photos/1.0/container/"
      xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
      GCamera:MotionPhoto="0"
      GCamera:MotionPhotoVersion="1">
      <Container:Directory>
        <rdf:Seq>
          <rdf:li rdf:parseType="Resource">
            <Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary" Item:Length="0"/>
          </rdf:li>
          <rdf:li rdf:parseType="Resource">
            <Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="{len(mp4_h264)}"/>
          </rdf:li>
        </rdf:Seq>
      </Container:Directory>
    </rdf:Description>
  </rdf:RDF>
</x:xmpmeta>"""
        (SAMPLES_DIR / "neg_disabled_motionphoto_zero.jpg").write_bytes(
            inject_jpeg_segments(make_base_jpeg(tmp, "0x37474F", "disabled"), [
                build_minimal_exif_app1("Google", "Pixel 9"),
                build_xmp_app1(xmp_disabled),
            ]) + mp4_h264
        )
        # N3. Corrupt / truncated ftyp tail (declared MotionPhoto="1" but truncated junk without moov/mdat)
        corrupt_tail = b"\x00\x00\x00\x18ftypisom\x00\x00\x02\x00isommp41" + b"\x00\x00\x00\xffmdatTRUNCATED"
        xmp_corrupt = f"""
<x:xmpmeta xmlns:x="adobe:ns:meta/">
  <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
    <rdf:Description rdf:about=""
      xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
      xmlns:Container="http://ns.google.com/photos/1.0/container/"
      xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
      GCamera:MotionPhoto="1"
      GCamera:MotionPhotoVersion="1">
      <Container:Directory>
        <rdf:Seq>
          <rdf:li rdf:parseType="Resource">
            <Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary" Item:Length="0"/>
          </rdf:li>
          <rdf:li rdf:parseType="Resource">
            <Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="{len(corrupt_tail)}"/>
          </rdf:li>
        </rdf:Seq>
      </Container:Directory>
    </rdf:Description>
  </rdf:RDF>
</x:xmpmeta>"""
        (SAMPLES_DIR / "neg_truncated_corrupt_ftyp.jpg").write_bytes(
            inject_jpeg_segments(make_base_jpeg(tmp, "0x4E342E", "corrupt"), [
                build_minimal_exif_app1("Xiaomi", "Redmi"),
                build_xmp_app1(xmp_corrupt),
            ]) + corrupt_tail
        )
        # N4. Plain static HEIC
        (SAMPLES_DIR / "neg_plain_heic.heic").write_bytes(base_heic)

    print("All crafted & negative samples generated successfully!")


if __name__ == "__main__":
    main()
