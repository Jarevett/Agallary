"""Generate a large synthetic photo library (JPEG with EXIF DateTimeOriginal) spread 2021-01-01 .. 2026-11-21.
Usage: python -I gen_library.py OUT_DIR COUNT
Files are grouped in subfolders (Camera / Screenshots / WeChat / Trip_YYYY) to exercise folder aggregation.
File mtime is set to the taken time so MediaStore date_modified/date_added are plausible too.
Needs Pillow.

Push to the emulator and index it (Git Bash, after `source tools/env.sh`; see README):
  python -I tools/gen_library.py tmp/20261121-bigtest/lib 12000
  tar -cf tmp/lib.tar -C tmp/20261121-bigtest/lib .
  $ADB push tmp/lib.tar /data/local/tmp/lib.tar
  $ADB shell 'mkdir -p /sdcard/DCIM && cd /sdcard/DCIM && tar -xf /data/local/tmp/lib.tar && rm /data/local/tmp/lib.tar'
  $ADB shell content call --uri content://media/ --method scan_volume --arg external_primary
COUNT=12000 gives 9 folders: Camera 8001, Screenshots 1333, WeChat 1333, Trip_2021..Trip_2026 1333 in total
(202..227 each). The emulator library used in tmp/20261121-verify was made this way.
"""
import os, sys, random, datetime as dt, colorsys
from multiprocessing import Pool
from PIL import Image, ImageDraw

START = dt.datetime(2021, 1, 1, 8, 0, 0)
END = dt.datetime(2026, 11, 21, 20, 0, 0)
FOLDERS = ["Camera"] * 6 + ["Screenshots", "WeChat", "Trip"]


def make(args):
    out, i, n = args
    rnd = random.Random(i)
    # monotone-ish spread with jitter so every month has photos
    frac = i / max(1, n - 1)
    t = START + (END - START) * frac + dt.timedelta(minutes=rnd.randint(-600, 600))
    folder = FOLDERS[i % len(FOLDERS)]
    if folder == "Trip":
        folder = f"Trip_{t.year}"
    d = os.path.join(out, folder)
    os.makedirs(d, exist_ok=True)
    w, h = (640, 480) if i % 5 else (480, 640)
    h1 = rnd.random()
    c1 = tuple(int(255 * v) for v in colorsys.hsv_to_rgb(h1, 0.55, 0.95))
    c2 = tuple(int(255 * v) for v in colorsys.hsv_to_rgb((h1 + 0.25) % 1, 0.7, 0.45))
    img = Image.new("RGB", (w, h), c1)
    dr = ImageDraw.Draw(img)
    for y in range(0, h, 8):  # vertical gradient
        a = y / h
        dr.rectangle([0, y, w, y + 8], fill=tuple(int(c1[k] * (1 - a) + c2[k] * a) for k in range(3)))
    for _ in range(6):
        x0, y0 = rnd.randint(0, w), rnd.randint(0, h)
        r = rnd.randint(20, 120)
        dr.ellipse([x0 - r, y0 - r, x0 + r, y0 + r], outline=(255, 255, 255), width=3)
    label = f"#{i:05d}  {t:%Y-%m-%d %H:%M}"
    dr.rectangle([0, h - 70, w, h], fill=(0, 0, 0))
    dr.text((20, h - 55), label, fill=(255, 255, 255), font_size=36)
    exif = Image.Exif()
    stamp = t.strftime("%Y:%m:%d %H:%M:%S")
    exif[0x0132] = stamp  # DateTime
    exif[0x010F] = "AgallaryTest"
    exif[0x0110] = "Synthetic"
    ifd = exif.get_ifd(0x8769)
    ifd[0x9003] = stamp  # DateTimeOriginal
    ifd[0x9004] = stamp
    name = os.path.join(d, f"IMG_{t:%Y%m%d_%H%M%S}_{i:05d}.jpg")
    img.save(name, "JPEG", quality=72, exif=exif)
    ts = t.timestamp()
    os.utime(name, (ts, ts))
    return 1


if __name__ == "__main__":
    out, n = sys.argv[1], int(sys.argv[2])
    os.makedirs(out, exist_ok=True)
    with Pool(8) as p:
        done = sum(p.imap_unordered(make, [(out, i, n) for i in range(n)], chunksize=64))
    print("generated", done)
