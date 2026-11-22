# tools/native-ref · 原生库构建脚本（参考副本）

这里的四个脚本是**参考副本**，2026-11-22 从兄弟工程逐字节复制过来，没有改过一个字：

来源目录：`D:\Temp\1\Andriod\AvifViewer\tools\native\`（脚本里写作 `/d/TEMP/1/Andriod/AvifViewer/tools/native`）。

| 文件 | SHA-256（复制时与来源一致） |
| --- | --- |
| `build_ffmpeg_arm64.sh` | `f27c25846224e7a1d478ae0b0fa81bb0d4aa358a058a38303f6addc13501e05d` |
| `build_libraw_arm64.sh` | `11b2390dcf48061f8cbad6d15ee0d5a651f8a570c2216cafe306b1592b659eef` |
| `check_16kb.py` | `856fab83c1eb06df295ee5bb6094ac6e8f22c3c931df5932fa0d65379641b55b` |
| `check_overlap.py` | `43cee9fffc3d7815f74874988dd4c34e2bc5c92df12329529fa979c7fe41bbcd` |

只复制了这四个文本脚本；源码、源码包、构建日志和产物都留在来源目录。

为什么放在这里：Agallary 的 `app/src/main/jniLibs/arm64-v8a/` 里的 `libavformat.so`、`librawjni.so`，以及 `app/libs/nextlib-media3ext-1.11.1-vvc.aar` 里 arm64 的 `libavcodec/libavutil/libswresample/libswscale`，都是在 AvifViewer 工程里用这两个构建脚本编出来的（md5 与 AvifViewer 的产物相同）；`libffdemux.so` 以及 aar 里的 `libmedia3ext.so`、`libass.so` 不是这两个脚本的产物，构建步骤没有记录（见 `docs/环境搭建与交接.md` 3.1）。本仓库以前没有任何构建记录。放一份副本，接手的人不用先拿到 AvifViewer 才知道它们怎么来的。

**不要在 Agallary 里直接跑两个 `build_*.sh`**：它们的 `ROOT` 指向 AvifViewer 的目录，源码（`ffmpeg-n9.0.1/`、`libraw/LibRaw-0.22.3/`）、LibRaw 的 `CMakeLists.txt` 与 JNI 封装 `libraw/src/rawjni.cpp`、NextLib 源码 `nextlib-src/` 都在那边，不随本工程分发。两个检查脚本是纯 Python，可以在这里直接用。

## 脚本期望的路径

| 脚本 | 写死的路径 / 参数 | 能否用环境变量覆盖 |
| --- | --- | --- |
| `build_ffmpeg_arm64.sh` | `NDK=/d/Apps/Android/Sdk/ndk/27.1.12297006` | 否，改这一行 |
| | `TC=$NDK/toolchains/llvm/prebuilt/windows-x86_64`（`--cc/--cxx` 用 `aarch64-linux-android21-clang(++)`，`--nm/--ar/--ranlib/--strip` 用 `llvm-*`） | 跟着 NDK |
| | `ROOT=/d/TEMP/1/Andriod/AvifViewer/tools/native`，`SRC=$ROOT/ffmpeg-n9.0.1`，`OUT=$ROOT/ffbuild/arm64` | 否，改 `ROOT` 这一行 |
| | `--host-cc=/mingw64/bin/gcc.exe`（MSYS2 内部路径，要求在 MSYS2 的 MINGW64 环境里跑并装了 `mingw-w64-x86_64-gcc`） | 否 |
| | `JOBS=${JOBS:-8}` | 是 |
| `build_libraw_arm64.sh` | `NDK=${NDK:-/d/Apps/Android/Sdk/ndk/27.1.12297006}` | 是 |
| | `CMAKE=${CMAKE:-/d/Apps/Android/Sdk/cmake/3.22.1/bin/cmake.exe}`、`NINJA=${NINJA:-…/cmake/3.22.1/bin/ninja.exe}` | 是 |
| | `ROOT=/d/TEMP/1/Andriod/AvifViewer/tools/native/libraw`，`SRC=$ROOT/LibRaw-0.22.3`，`BUILD=$ROOT/build-arm64` | 否，改 `ROOT` 这一行 |
| | `API=${API:-21}`、`JOBS=${JOBS:-8}` | 是 |
| | 仅 `SELFTEST=1`：`/d/Apps/msys64/mingw64/bin/g++.exe`、PATH 前加 `/d/Apps/msys64/mingw64/bin`、`$ROOT/tests/make_test_dng.py`；PATH 上找不到 python 时退回原作者机器上的一个 `/c/Users/…/python`（新机器上不存在） | 否 |
| `check_16kb.py` | `READELF = D:/Apps/Android/Sdk/ndk/27.1.12297006/toolchains/llvm/prebuilt/windows-x86_64/bin/llvm-readelf.exe`，只用于最后一列（GNU property 注记）；找不到时那一列显示 `ERR …`，对齐判定不受影响 | 否 |
| `check_overlap.py` | 无；第一个参数是目录（必填） | — |

`/d/TEMP` 与磁盘上的 `D:\Temp` 是同一个目录（NTFS 不区分大小写）；`Andriod` 是目录的真实拼写。

## 怎么跑

构建脚本在 MSYS2 的 MINGW64 环境里跑（Git Bash 没有 `make`/`pkg-config`/`nasm`，它的 `/mingw64` 里也没有 gcc）：

```bash
# Git Bash 里这样起一个 MINGW64 登录 shell（PowerShell 的写法见 docs/环境搭建与交接.md 3.4）
MSYSTEM=MINGW64 /d/Apps/msys64/usr/bin/bash.exe -lc "bash /d/Temp/1/Andriod/AvifViewer/tools/native/build_ffmpeg_arm64.sh"
MSYSTEM=MINGW64 /d/Apps/msys64/usr/bin/bash.exe -lc "bash /d/Temp/1/Andriod/AvifViewer/tools/native/build_libraw_arm64.sh"
```

检查脚本（在 Agallary 根目录，Git Bash）：

```bash
python -I tools/native-ref/check_16kb.py   app/src/main/jniLibs/arm64-v8a
python -I tools/native-ref/check_overlap.py app/src/main/jniLibs/arm64-v8a
```

产物怎么换进 Agallary、APK 整包怎么查 16 KB 对齐、两种目录布局怎么选，见 [`docs/环境搭建与交接.md`](../../docs/环境搭建与交接.md) 第 3 章。
