"""生成音频、视频和全盘扫描用的测试素材，配合 tools/gen_library.py 使用。

用法：python -I tools/gen_extra_media.py OUT_DIR [SAMPLES_DIR]
输出目录结构（推到 /sdcard 下同名位置）：
  Music/AgallaryTest/      24 段 WAV 正弦音（不同时长、日期），给音频页、音频书签、加密测试
  Movies/AgallaryTest/     从 SAMPLES_DIR 复制的 mp4/mkv（若提供）
  Music/AgallaryTest/      以及 SAMPLES_DIR 里的 mp3/flac（若提供）
  ScanTest/.nomedia        让 MediaStore 不收录这个目录，只有「全盘扫描」能找到
  ScanTest/visible_*.jpg   3 张：全盘扫描应找到
  ScanTest/scan_audio_*.wav 2 段：全盘扫描应找到，并且要进主页「音频」
  ScanTest/.hidden_dir/    以 . 开头的目录：全盘扫描必须跳过
  ScanTest/.dot_photo.jpg  以 . 开头的文件：全盘扫描必须跳过
  ScanTest/ExcludeMe/      用来测「用户排除文件夹」：排除前能扫到，排除后不出现
"""
import math
import os
import shutil
import struct
import sys
import wave
import datetime as dt

from PIL import Image, ImageDraw


def tone(path, seconds, freq, rate=22050):
    n = int(seconds * rate)
    with wave.open(path, 'wb') as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(rate)
        frames = bytearray()
        for i in range(n):
            env = min(1.0, i / 2000, (n - i) / 2000)
            frames += struct.pack('<h', int(9000 * env * math.sin(2 * math.pi * freq * i / rate)))
        w.writeframes(bytes(frames))


def jpg(path, label, color):
    img = Image.new('RGB', (640, 480), color)
    d = ImageDraw.Draw(img)
    d.rectangle([0, 400, 640, 480], fill=(0, 0, 0))
    d.text((20, 415), label, fill=(255, 255, 255), font_size=36)
    img.save(path, 'JPEG', quality=80)


def stamp(path, when):
    ts = when.timestamp()
    os.utime(path, (ts, ts))


def main():
    out = sys.argv[1]
    samples = sys.argv[2] if len(sys.argv) > 2 else None
    music = os.path.join(out, 'Music', 'AgallaryTest')
    movies = os.path.join(out, 'Movies', 'AgallaryTest')
    scan = os.path.join(out, 'ScanTest')
    for d in (music, movies, scan, os.path.join(scan, '.hidden_dir'), os.path.join(scan, 'ExcludeMe')):
        os.makedirs(d, exist_ok=True)

    base = dt.datetime(2021, 3, 1, 9, 0)
    for i in range(24):
        p = os.path.join(music, f'Tone_{i + 1:02d}_{220 + 20 * i}Hz.wav')
        tone(p, 3 + (i % 8), 220 + 20 * i)
        stamp(p, base + dt.timedelta(days=75 * i))

    if samples and os.path.isdir(samples):
        for f in sorted(os.listdir(samples)):
            src = os.path.join(samples, f)
            if not os.path.isfile(src):
                continue
            low = f.lower()
            if low.endswith(('.mp3', '.flac')):
                shutil.copy2(src, os.path.join(music, f))
            elif low.endswith(('.mp4', '.mkv')):
                shutil.copy2(src, os.path.join(movies, f))

    open(os.path.join(scan, '.nomedia'), 'wb').close()
    for i, c in enumerate([(200, 80, 80), (80, 160, 90), (70, 90, 200)]):
        jpg(os.path.join(scan, f'visible_{i + 1}.jpg'), f'ScanTest visible {i + 1}', c)
    for i in range(2):
        tone(os.path.join(scan, f'scan_audio_{i + 1}.wav'), 4, 440 + 110 * i)
    jpg(os.path.join(scan, '.hidden_dir', 'should_not_appear.jpg'), 'HIDDEN DIR - MUST NOT APPEAR', (40, 40, 40))
    jpg(os.path.join(scan, '.dot_photo.jpg'), 'DOT FILE - MUST NOT APPEAR', (40, 40, 40))
    jpg(os.path.join(scan, 'ExcludeMe', 'exclude_me.jpg'), 'ExcludeMe - excluded later', (160, 120, 40))
    tone(os.path.join(scan, 'ExcludeMe', 'exclude_me.wav'), 3, 660)
    print('done:', out)


if __name__ == '__main__':
    main()
