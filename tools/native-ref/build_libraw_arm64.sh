#!/usr/bin/env bash
# 交叉编译 LibRaw 0.22.3 + JNI 封装（arm64-v8a），产出 librawjni.so
# 用法（MSYS2 / Git Bash 均可）：
#   MSYSTEM=MINGW64 /d/Apps/msys64/usr/bin/bash.exe -lc "bash /d/TEMP/1/Andriod/AvifViewer/tools/native/build_libraw_arm64.sh"
#
# 注意（沿用 build_ffmpeg_arm64.sh 的教训）：NDK 只有 clang/clang++，没有 aarch64-linux-android-g++，
# 所以不要用 autotools 的 --cross-prefix，这里直接用 CMake 的 android.toolchain.cmake（内部已指定 clang）。
set -euo pipefail

NDK=${NDK:-/d/Apps/Android/Sdk/ndk/27.1.12297006}
CMAKE=${CMAKE:-/d/Apps/Android/Sdk/cmake/3.22.1/bin/cmake.exe}
NINJA=${NINJA:-/d/Apps/Android/Sdk/cmake/3.22.1/bin/ninja.exe}
ROOT=/d/TEMP/1/Andriod/AvifViewer/tools/native/libraw
SRC=$ROOT/LibRaw-0.22.3
VER=0.22.3
BUILD=$ROOT/build-arm64
API=${API:-21}
JOBS=${JOBS:-8}

win() { cygpath -w "$1" 2>/dev/null || echo "$1"; }

if [ ! -x "$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin/clang.exe" ] && \
   [ ! -x "$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin/clang" ]; then
  echo "ERROR: NDK toolchain not found: $NDK"; exit 1
fi

# ---------------------------------------------------------------- 1. 源码
if [ ! -f "$SRC/libraw/libraw.h" ]; then
  mkdir -p "$ROOT"
  cd "$ROOT"
  echo "== fetching LibRaw $VER =="
  ok=0
  for url in \
    "https://codeload.github.com/LibRaw/LibRaw/tar.gz/refs/tags/$VER" \
    "https://gitee.com/mirrors/LibRaw/repository/archive/$VER.tar.gz" \
    "https://github.com/LibRaw/LibRaw/archive/refs/tags/$VER.tar.gz"
  do
    echo "-- try $url"
    rm -f "LibRaw-$VER.tar.gz.part"
    if curl -sSL --retry 2 -m 300 -o "LibRaw-$VER.tar.gz.part" "$url" && gzip -t "LibRaw-$VER.tar.gz.part" 2>/dev/null; then
      mv "LibRaw-$VER.tar.gz.part" "LibRaw-$VER.tar.gz"
      ok=1; break
    fi
    echo "   failed"
  done
  [ "$ok" = 1 ] || { echo "ERROR: 所有镜像均下载失败"; exit 1; }
  tar xzf "LibRaw-$VER.tar.gz"
  [ -f "$SRC/libraw/libraw.h" ] || { echo "ERROR: 解压后结构异常"; ls; exit 1; }
  echo "== source ready: $SRC =="
fi

# ---------------------------------------------------------------- 2. 编译
rm -rf "$BUILD"
"$CMAKE" -S "$(win "$ROOT")" -B "$(win "$BUILD")" -G Ninja \
  -DCMAKE_MAKE_PROGRAM="$(win "$NINJA")" \
  -DCMAKE_TOOLCHAIN_FILE="$(win "$NDK/build/cmake/android.toolchain.cmake")" \
  -DANDROID_ABI=arm64-v8a \
  -DANDROID_PLATFORM="android-$API" \
  -DANDROID_STL=c++_static \
  -DCMAKE_BUILD_TYPE=Release \
  -DLIBRAW_SRC="$(win "$SRC")"

"$CMAKE" --build "$(win "$BUILD")" -j "$JOBS"

SO=$BUILD/librawjni.so
[ -f "$SO" ] || { echo "ERROR: $SO not produced"; exit 1; }

# ---------------------------------------------------------------- 3. strip + 校验
TC=$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin
cp -f "$SO" "$BUILD/librawjni.unstripped.so"
"$TC/llvm-strip.exe" --strip-unneeded "$SO"

echo
echo "== output =="
ls -l "$SO"
echo
echo "== size =="
du -h "$SO"
echo
echo "== exported symbols =="
"$TC/llvm-nm.exe" -D --defined-only "$SO"
echo
echo "== LOAD align (expect 0x4000) =="
"$TC/llvm-readelf.exe" -l "$SO" | grep -E "^  LOAD"
echo
echo "== needed libs =="
"$TC/llvm-readelf.exe" -d "$SO" | grep -i "NEEDED" || true
echo
echo "=== DONE: $SO ==="

# ---------------------------------------------------------------- 4.（可选）主机端跑通解码链路
# SELFTEST=1 时用 MSYS2 的 mingw g++ 编一个 x86_64 版本，用 tests/make_test_dng.py 造的
# 最小 DNG 验证 open -> unpack -> dcraw_process -> make_mem_image 真的能出图。
if [ "${SELFTEST:-0}" = "1" ]; then
  GXX=/d/Apps/msys64/mingw64/bin/g++.exe
  [ -x "$GXX" ] || { echo "skip selftest: mingw g++ not found"; exit 0; }
  export PATH=/d/Apps/msys64/mingw64/bin:$PATH   # cc1plus 需要 mingw64/bin 里的 DLL
  HB=$ROOT/host-build
  rm -rf "$HB"; mkdir -p "$HB"
  echo "== host selftest: building LibRaw (x86_64) =="
  find "$SRC/src" -name "*.cpp" ! -name "*_ph.cpp" -print0 |
    xargs -0 -P "${JOBS}" -n 1 bash -c '
      f="$1"; o="'"$HB"'/$(echo "$f" | sed "s|/|_|g").o"
      g++ -std=c++14 -O1 -w -D_USE_MATH_DEFINES -DLIBRAW_USE_AUTOPTR -DUSE_ZLIB -DLIBRAW_NODLL \
          -I "'"$SRC"'" -c "$f" -o "$o"' _
  g++ -std=c++14 -O1 -w -D_USE_MATH_DEFINES -DRAWJNI_HOST_TEST -DLIBRAW_USE_AUTOPTR -DUSE_ZLIB \
      -DLIBRAW_NODLL -I "$SRC" "$ROOT/src/rawjni.cpp" "$HB"/*.o -lz -lws2_32 -o "$HB/rawtest.exe"
  PY=$(command -v python || command -v python3 || true)
  [ -n "$PY" ] || PY=/c/Users/Huayu/.workbuddy/binaries/python/versions/3.13.12/python
  "$PY" "$ROOT/tests/make_test_dng.py" "$HB/test.dng" 128 96
  "$HB/rawtest.exe" "$HB/test.dng"
  echo "=== SELFTEST DONE ==="
fi
