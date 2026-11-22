#!/usr/bin/env bash
# 交叉编译 FFmpeg（arm64-v8a），在 NextLib 原有解码器列表基础上加入 VVC。
# 用 MSYS2 的 bash 执行（需要 make / nasm / pkg-config）。
set -e

NDK=/d/Apps/Android/Sdk/ndk/27.1.12297006
TC=$NDK/toolchains/llvm/prebuilt/windows-x86_64
ROOT=/d/TEMP/1/Andriod/AvifViewer/tools/native
SRC=$ROOT/ffmpeg-n9.0.1
OUT=$ROOT/ffbuild/arm64
JOBS=${JOBS:-8}

if [ ! -x "$TC/bin/aarch64-linux-android21-clang" ]; then
  echo "NDK toolchain not found: $TC"; exit 1
fi

mkdir -p "$OUT"
cd "$SRC"
make distclean >/dev/null 2>&1 || true

DECODERS="vorbis opus flac alac pcm_mulaw pcm_alaw mp3 amrnb amrwb aac ac3 eac3 dca mlp truehd h264 hevc mpeg2video mpegvideo vp8 vp9 pgssub dvdsub dvbsub vvc av1 mpeg4 wmv3 vc1 msmpeg4v2 msmpeg4v3 wmav1 wmav2 wmapro avs2 avs3 jpeg2000 ico png theora wmv2 mpeg1video flv vp6 vp6a vp6f h263p cook rv40 mjpeg tiff webp"

# 16KB 页对齐：max-page-size 只改 ELF 头里声明的 p_align，不会把 PT_LOAD 的
# 实际 p_offset/p_vaddr 排到 16KB 边界（实测仍然只有 4KB 粒度），Android 16 的
# linker64（FixMinAlignFor16KiB）与兼容性检查会因此判定失败。
# 必须再加 separate-loadable-segments，让每个 LOAD 真正从 16KB 边界开始。
PAGE_FLAGS="-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384 -Wl,-z,separate-loadable-segments"

OPTS=""
for d in $DECODERS; do OPTS="$OPTS --enable-decoder=$d"; done

./configure \
  --prefix="$OUT" \
  --enable-cross-compile \
  --arch=aarch64 \
  --cpu=armv8-a \
  --cc="$TC/bin/aarch64-linux-android21-clang" \
  --cxx="$TC/bin/aarch64-linux-android21-clang++" \
  --host-cc=/mingw64/bin/gcc.exe \
  --nm="$TC/bin/llvm-nm" \
  --ar="$TC/bin/llvm-ar" \
  --ranlib="$TC/bin/llvm-ranlib" \
  --strip="$TC/bin/llvm-strip" \
  --extra-cflags="-O3 -fPIC" \
  --extra-ldflags="$PAGE_FLAGS" \
  --target-os=android \
  --enable-shared \
  --disable-static \
  --disable-doc \
  --disable-programs \
  --disable-everything \
  --disable-vulkan \
  --disable-avdevice \
  --disable-avfilter \
  --disable-symver \
  --enable-parsers \
  --enable-demuxers \
  --enable-swresample \
  --enable-avformat \
  --enable-protocol=file,http,https,pipe \
  --disable-debug \
  $OPTS

make -j"$JOBS"
make install
echo "=== FFmpeg arm64 done: $OUT ==="
ls -la "$OUT/lib"/*.so
