#!/usr/bin/env bash
# 采集 App 的 Baseline Profile，写到 app/src/main/baseline-prof.txt（随 APK 发布，安装后由 ProfileInstaller/ART 预编译）。
#
# 不引入 Macrobenchmark 模块，做法与 BaselineProfileRule 相同：
#   1. 装不混淆的 profiling 包（gradle assembleProfiling），清空它的 profile；
#   2. 跑关键路径：冷启动 → 时间流甩动上下 → 快速滚动条拖动 → 打开查看器左右翻 → 相簿/文件夹/搜索；重复 3 轮；
#   3. SIGUSR1 让 ART 立刻落盘 JIT profile，speed-profile 编译一次把 cur 合并进 ref，dump 成文本规则；
#   4. profile 本来就只含本 APK 的 dex；采集前用 SKIP_FILE 让 ProfileInstaller 不装库自带规则（与 Macrobenchmark 相同），
#      所以结果只有实测走到的规则，库规则由 AGP 构建时另行合并。
# 需要：userdebug 模拟器/设备（adb root）、API 33+、照片库里有图。release/benchmark 包构建时 R8 会按混淆映射改写这些规则。
#
# 用法: source tools/env.sh && gradle assembleProfiling && bash tools/baseline-profile.sh
set -e
source "$(dirname "$0")/env.sh"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
APK="${APK:-$ROOT/app/build/outputs/apk/profiling/app-profiling.apk}"
PKG=com.agallary.profiling
OUTTXT="$ROOT/app/src/main/baseline-prof.txt"
A() { $ADB "$@"; }
sw() { A shell input swipe "$@"; }

A root >/dev/null; sleep 2; A wait-for-device
A install -r -d -t "$(cygpath -w "$APK")" | tail -1
for p in READ_MEDIA_IMAGES READ_MEDIA_VIDEO READ_MEDIA_AUDIO; do A shell pm grant $PKG android.permission.$p; done
# 让 ProfileInstaller 跳过安装 APK 自带的（库）profile：否则 dump 出来的是"库规则 ∪ 实测"，文件大几倍又不可复现
A shell am broadcast -a androidx.profileinstaller.action.SKIP_FILE --es EXTRA_SKIP_FILE_OPERATION WRITE_SKIP_FILE   -n $PKG/androidx.profileinstaller.ProfileInstallReceiver | tail -1
A shell am force-stop $PKG
A shell cmd package compile --reset $PKG >/dev/null
A shell am start -W -n $PKG/com.agallary.MainActivity | grep TotalTime
sleep 6
for round in 1 2 3; do
  # 时间流：向下甩 15 次、向上甩 15 次
  for i in $(seq 1 15); do sw 540 1900 540 500 120; sleep 0.3; done
  for i in $(seq 1 15); do sw 540 700 540 2000 120; sleep 0.3; done
  # 快速滚动条：拖到底再拖回顶
  sw 1028 400 1028 1900 1500; sleep 1; sw 1028 1900 1028 380 1500; sleep 1
  # 查看器：点开第一格，左右翻几张，返回
  A shell input tap 180 600; sleep 2
  for i in 1 2 3; do sw 900 1200 150 1200 150; sleep 1; done
  sw 150 1200 900 1200 150; sleep 1
  A shell input keyevent KEYCODE_BACK; sleep 1.5
  # 相簿 / 文件夹 / 回到照片
  A shell input tap 400 2160; sleep 2; sw 540 1600 540 700 150; sleep 1
  A shell input tap 677 2160; sleep 2; sw 540 1600 540 700 150; sleep 1
  A shell input tap 127 2160; sleep 2
  # 搜索页打开再返回
  A shell input tap 880 212; sleep 2; A shell input keyevent KEYCODE_BACK; sleep 1; A shell input keyevent KEYCODE_BACK; sleep 1
done
PID=$(A shell pidof $PKG)
A shell kill -s SIGUSR1 $PID; sleep 3
A shell cmd package compile -f -m speed-profile $PKG >/dev/null
A shell rm -f /data/misc/profman/$PKG-primary.prof.txt
A shell pm dump-profiles --dump-classes-and-methods $PKG
A shell cat /data/misc/profman/$PKG-primary.prof.txt | tr -d '\r' > "$OUTTXT.raw"
A shell am force-stop $PKG
A unroot >/dev/null 2>&1 || true
# 规则排序去重；HSP 标记由 ART 给出（H=热、S=启动、P=启动后）
sort -u "$OUTTXT.raw" | grep -v '^$' > "$OUTTXT"
rm -f "$OUTTXT.raw"
echo "rules: $(wc -l < "$OUTTXT")  classes: $(grep -c '^L' "$OUTTXT")  methods: $(grep -c -- '->' "$OUTTXT")  app(com/agallary): $(grep -c 'com/agallary' "$OUTTXT")"
