#!/usr/bin/env python3
"""
Generate 2 spec-accurate 360° equirectangular panorama JPEG test samples under
tools/e2e/pano_samples/ with Google Photo Sphere (GPano) XMP metadata:
  1. pano_360_4k_compass.jpg  (4096x2048, XMP attribute syntax, InitialHeading=0)
  2. pano_360_8k_equirect.jpg (8192x4096, XMP child-element syntax, InitialHeading=90, Pitch=10)
"""
import io
import os
import struct
import numpy as np
from PIL import Image, ImageDraw, ImageFont

OUT_DIR = os.path.dirname(os.path.abspath(__file__))


def load_font(size: int):
    for path in (
        r"C:\Windows\Fonts\arialbd.ttf",
        r"C:\Windows\Fonts\segoeui.ttf",
        r"C:\Windows\Fonts\arial.ttf",
    ):
        if os.path.exists(path):
            try:
                return ImageFont.truetype(path, size)
            except Exception:
                pass
    return ImageFont.load_default()


def inject_xmp_into_jpeg(jpeg_bytes: bytes, xmp_xml: str) -> bytes:
    """Insert standard APP1 XMP segment right after SOI (0xFFD8)."""
    assert jpeg_bytes[:2] == b"\xff\xd8", "Not a JPEG"
    payload = b"http://ns.adobe.com/xap/1.0/\x00" + xmp_xml.encode("utf-8")
    assert len(payload) + 2 <= 0xFFFF, "XMP exceeds single APP1 segment"
    app1 = b"\xff\xe1" + struct.pack(">H", len(payload) + 2) + payload
    return jpeg_bytes[:2] + app1 + jpeg_bytes[2:]


def render_equirect_panorama(width: int, height: int, theme: str, subtitle: str) -> Image.Image:
    y = np.linspace(-1.0, 1.0, height, dtype=np.float32)[:, None]  # -1=zenith, 0=horizon, +1=nadir
    x = np.linspace(0.0, 1.0, width, dtype=np.float32)[None, :]
    img_arr = np.zeros((height, width, 3), dtype=np.uint8)

    if theme == "day":
        # Sky (y < 0): deep zenith blue -> warm horizon glow
        sky_t = np.clip(-y, 0.0, 1.0)
        # Ground (y >= 0): slate horizon -> deep terrain
        gnd_t = np.clip(y, 0.0, 1.0)
        wave = 0.08 * np.sin(x * 2.0 * np.pi * 4.0)

        r_sky = (245 * (1 - sky_t) ** 1.6 + 22 * sky_t + 15 * wave).clip(0, 255)
        g_sky = (188 * (1 - sky_t) ** 1.4 + 66 * sky_t + 10 * wave).clip(0, 255)
        b_sky = (140 * (1 - sky_t) ** 1.8 + 155 * (sky_t ** 0.65) + 40).clip(0, 255)

        r_gnd = (78 * (1 - gnd_t) + 28 * gnd_t).clip(0, 255)
        g_gnd = (96 * (1 - gnd_t) + 46 * gnd_t).clip(0, 255)
        b_gnd = (82 * (1 - gnd_t) + 38 * gnd_t).clip(0, 255)

        mask = (y < 0.0)
        img_arr[:, :, 0] = np.where(mask, r_sky, r_gnd).astype(np.uint8)
        img_arr[:, :, 1] = np.where(mask, g_sky, g_gnd).astype(np.uint8)
        img_arr[:, :, 2] = np.where(mask, b_sky, b_gnd).astype(np.uint8)
    else:
        # Night aurora 8K theme
        sky_t = np.clip(-y, 0.0, 1.0)
        gnd_t = np.clip(y, 0.0, 1.0)
        aurora = np.exp(-((y + 0.35 + 0.08 * np.sin(x * 2.0 * np.pi * 3.0)) / 0.14) ** 2)

        r_sky = (18 + 30 * (1 - sky_t) + 55 * aurora * (0.5 + 0.5 * np.cos(x * 2.0 * np.pi * 2.0))).clip(0, 255)
        g_sky = (24 + 35 * (1 - sky_t) + 175 * aurora).clip(0, 255)
        b_sky = (58 + 50 * (1 - sky_t) + 145 * aurora).clip(0, 255)

        r_gnd = (32 * (1 - gnd_t) + 14 * gnd_t).clip(0, 255)
        g_gnd = (40 * (1 - gnd_t) + 18 * gnd_t).clip(0, 255)
        b_gnd = (56 * (1 - gnd_t) + 28 * gnd_t).clip(0, 255)

        mask = (y < 0.0)
        img_arr[:, :, 0] = np.where(mask, r_sky, r_gnd).astype(np.uint8)
        img_arr[:, :, 1] = np.where(mask, g_sky, g_gnd).astype(np.uint8)
        img_arr[:, :, 2] = np.where(mask, b_sky, b_gnd).astype(np.uint8)

    img = Image.fromarray(img_arr, mode="RGB")
    draw = ImageDraw.Draw(img)
    scale = width / 4096.0
    lw_thin = max(2, int(3 * scale))
    lw_bold = max(4, int(6 * scale))

    # Draw longitude meridians every 30 degrees (12 segments)
    for deg in range(0, 360, 30):
        px = int((deg / 360.0) * width) % width
        color = (255, 255, 255) if deg % 90 == 0 else (195, 210, 225)
        w = lw_bold if deg % 90 == 0 else lw_thin
        draw.line([(px, 0), (px, height)], fill=color, width=w)

    # Draw latitude parallels every 30 degrees (-60, -30, 0, +30, +60)
    font_sm = load_font(int(48 * scale))
    font_lg = load_font(int(120 * scale))
    font_md = load_font(int(64 * scale))

    for lat in (-60, -30, 0, 30, 60):
        py = int(((90 - lat) / 180.0) * height)
        is_horizon = (lat == 0)
        color = (255, 230, 120) if is_horizon else (200, 215, 230)
        draw.line([(0, py), (width, py)], fill=color, width=lw_bold if is_horizon else lw_thin)
        label = "HORIZON 0°" if is_horizon else f"LAT {lat:+d}°"
        for deg in (45, 135, 225, 315):
            px = int((deg / 360.0) * width)
            draw.text((px + int(16 * scale), py - int(58 * scale)), label, fill=color, font=font_sm)

    # Equirectangular center x=W/2 corresponds to heading 0° (North),
    # x=3W/4 = E 90°, x=W/4 = W 270°, x=0 / x=W = S 180° seam.
    cardinals = [
        (0.50, "N  0°", (235, 72, 72)),
        (0.75, "E  90°", (64, 210, 120)),
        (0.25, "W  270°", (245, 178, 52)),
        (0.00, "S  180°", (76, 165, 255)),
        (1.00, "S  180°", (76, 165, 255)),
    ]
    cy = height // 2
    box_w = int(420 * scale)
    box_h = int(200 * scale)
    for frac, text, accent in cardinals:
        cx = int(frac * width)
        draw.rounded_rectangle(
            [cx - box_w // 2, cy - box_h // 2, cx + box_w // 2, cy + box_h // 2],
            radius=int(28 * scale),
            fill=(18, 22, 32),
            outline=accent,
            width=int(8 * scale),
        )
        bbox = draw.textbbox((0, 0), text, font=font_lg)
        tw, th = bbox[2] - bbox[0], bbox[3] - bbox[1]
        draw.text((cx - tw // 2, cy - th // 2 - int(10 * scale)), text, fill=(255, 255, 255), font=font_lg)

    # Subtitle banner under North & East
    for frac in (0.50, 0.75):
        cx = int(frac * width)
        bbox = draw.textbbox((0, 0), subtitle, font=font_md)
        tw = bbox[2] - bbox[0]
        draw.text((cx - tw // 2, cy + box_h // 2 + int(24 * scale)), subtitle, fill=(240, 245, 255), font=font_md)

    # Polar bands (Zenith / Nadir)
    draw.text((width // 2 - int(220 * scale), int(48 * scale)), "ZENITH +90°", fill=(255, 255, 255), font=font_md)
    draw.text((width // 2 - int(200 * scale), height - int(120 * scale)), "NADIR -90°", fill=(235, 240, 255), font=font_md)
    return img


def build_xmp_attr(w: int, h: int, heading: int, pitch: int, fov: int) -> str:
    return (
        '<?xpacket begin="\ufeff" id="W5M0MpCehiHzreSzNTczkc9d"?>\n'
        '<x:xmpmeta xmlns:x="adobe:ns:meta/">\n'
        ' <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">\n'
        '  <rdf:Description rdf:about=""\n'
        '    xmlns:GPano="http://ns.google.com/photos/1.0/panorama/"\n'
        '    GPano:UsePanoramaViewer="True"\n'
        '    GPano:ProjectionType="equirectangular"\n'
        f'    GPano:FullPanoWidthPixels="{w}"\n'
        f'    GPano:FullPanoHeightPixels="{h}"\n'
        f'    GPano:CroppedAreaImageWidthPixels="{w}"\n'
        f'    GPano:CroppedAreaImageHeightPixels="{h}"\n'
        '    GPano:CroppedAreaLeftPixels="0"\n'
        '    GPano:CroppedAreaTopPixels="0"\n'
        f'    GPano:InitialViewHeadingDegrees="{heading}"\n'
        f'    GPano:InitialViewPitchDegrees="{pitch}"\n'
        f'    GPano:InitialHorizontalFOVDegrees="{fov}"\n'
        '    GPano:PoseHeadingDegrees="0.0"\n'
        '    GPano:StitchingSoftware="Agallary 360 Test Generator"/>\n'
        ' </rdf:RDF>\n'
        '</x:xmpmeta>\n'
        '<?xpacket end="w"?>'
    )


def build_xmp_child(w: int, h: int, heading: int, pitch: int, fov: int) -> str:
    return (
        '<?xpacket begin="\ufeff" id="W5M0MpCehiHzreSzNTczkc9d"?>\n'
        '<x:xmpmeta xmlns:x="adobe:ns:meta/">\n'
        ' <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">\n'
        '  <rdf:Description rdf:about="" xmlns:GPano="http://ns.google.com/photos/1.0/panorama/">\n'
        '   <GPano:UsePanoramaViewer>True</GPano:UsePanoramaViewer>\n'
        '   <GPano:ProjectionType>equirectangular</GPano:ProjectionType>\n'
        f'   <GPano:FullPanoWidthPixels>{w}</GPano:FullPanoWidthPixels>\n'
        f'   <GPano:FullPanoHeightPixels>{h}</GPano:FullPanoHeightPixels>\n'
        f'   <GPano:CroppedAreaImageWidthPixels>{w}</GPano:CroppedAreaImageWidthPixels>\n'
        f'   <GPano:CroppedAreaImageHeightPixels>{h}</GPano:CroppedAreaImageHeightPixels>\n'
        '   <GPano:CroppedAreaLeftPixels>0</GPano:CroppedAreaLeftPixels>\n'
        '   <GPano:CroppedAreaTopPixels>0</GPano:CroppedAreaTopPixels>\n'
        f'   <GPano:InitialViewHeadingDegrees>{heading}</GPano:InitialViewHeadingDegrees>\n'
        f'   <GPano:InitialViewPitchDegrees>{pitch}</GPano:InitialViewPitchDegrees>\n'
        f'   <GPano:InitialHorizontalFOVDegrees>{fov}</GPano:InitialHorizontalFOVDegrees>\n'
        '   <GPano:PoseHeadingDegrees>90.0</GPano:PoseHeadingDegrees>\n'
        '   <GPano:StitchingSoftware>Insta360 Studio (Test Sample)</GPano:StitchingSoftware>\n'
        '  </rdf:Description>\n'
        ' </rdf:RDF>\n'
        '</x:xmpmeta>\n'
        '<?xpacket end="w"?>'
    )


def save_sample(filename: str, w: int, h: int, theme: str, subtitle: str, xmp: str, quality: int = 86):
    img = render_equirect_panorama(w, h, theme, subtitle)
    buf = io.BytesIO()
    img.save(buf, format="JPEG", quality=quality, subsampling=2)
    final_bytes = inject_xmp_into_jpeg(buf.getvalue(), xmp)
    out_path = os.path.join(OUT_DIR, filename)
    with open(out_path, "wb") as f:
        f.write(final_bytes)
    # Verify round-trip decode + XMP presence
    check = Image.open(out_path)
    assert check.size == (w, h), f"Size mismatch: {check.size}"
    raw = open(out_path, "rb").read()
    assert b"http://ns.adobe.com/xap/1.0/\x00" in raw
    assert b"GPano:ProjectionType" in raw
    assert b"equirectangular" in raw
    print(f"OK {filename}: {w}x{h}, {len(raw):,} bytes ({len(raw)/1024:.1f} KB)")


def main():
    os.makedirs(OUT_DIR, exist_ok=True)
    save_sample(
        "pano_360_4k_compass.jpg",
        4096, 2048,
        theme="day",
        subtitle="360° EQUIRECTANGULAR 4K (ATTR XMP)",
        xmp=build_xmp_attr(4096, 2048, heading=0, pitch=0, fov=75),
        quality=86,
    )
    save_sample(
        "pano_360_8k_equirect.jpg",
        8192, 4096,
        theme="night",
        subtitle="360° EQUIRECTANGULAR 8K (CHILD XMP, H=90° P=+10°)",
        xmp=build_xmp_child(8192, 4096, heading=90, pitch=10, fov=80),
        quality=82,
    )


if __name__ == "__main__":
    main()
