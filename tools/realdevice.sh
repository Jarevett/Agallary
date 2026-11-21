#!/usr/bin/env bash
# 真机一键验收：连接 → 安装 → 授权 → 启动 → 抓启动耗时 / 截图
# 用法：bash tools/realdevice.sh 192.168.137.39:33093
# 安全说明：只安装应用、只读媒体库；不删除/不移动/不改名任何用户文件。
set -u
ADDR="${1:-}"
if [ -z "$ADDR" ]; then
  echo "用法: bash tools/realdevice.sh <ip:port>"
  exit 1
fi
PKG="com.agallary.debug"
# 取 dist/ 下最新的调试包，不再写死版本号（之前一直指向早已不存在的 1.1.0）
APK="$(ls -t dist/*-debug.apk 2>/dev/null | head -1)"
if [ -z "$APK" ]; then
  echo "dist/ 下没有 *-debug.apk，请先 gradle assembleDebug"
  exit 1
fi
OUT="dist/shots"
mkdir -p "$OUT" tmp/realdevice-logs

echo "== 1. 连接 =="
adb start-server >/dev/null 2>&1
adb connect "$ADDR" 2>&1 | tail -1
for i in $(seq 1 15); do
  state=$(adb devices | grep "$ADDR" | awk '{print $2}')
  [ "$state" = "device" ] && break
  sleep 1
done
if [ "${state:-}" != "device" ]; then
  echo "连接失败：$state（请确认手机解锁、无线调试仍开启、端口未变）"
  exit 2
fi
echo "已连接：$ADDR"

echo "== 2. 安装（保留数据，不卸载） =="
adb -s "$ADDR" install -r -t "$APK" 2>&1 | tail -3

echo "== 3. 授权（只授予读媒体，不改其它权限） =="
for p in READ_MEDIA_IMAGES READ_MEDIA_VIDEO READ_MEDIA_AUDIO READ_MEDIA_VISUAL_USER_SELECTED ACCESS_MEDIA_LOCATION; do
  adb -s "$ADDR" shell pm grant "$PKG" "android.permission.$p" 2>/dev/null && echo "granted $p"
done

echo "== 4. 启动并计时 =="
adb -s "$ADDR" logcat -c
adb -s "$ADDR" shell am force-stop "$PKG"
adb -s "$ADDR" shell am start -n "$PKG/com.agallary.MainActivity" >/dev/null 2>&1
sleep 20
adb -s "$ADDR" logcat -d -s Agallary:* > tmp/realdevice-logs/logcat.txt
adb -s "$ADDR" exec-out run-as "$PKG" cat files/log/agallary.log > tmp/realdevice-logs/agallary.log 2>/dev/null
adb -s "$ADDR" exec-out screencap -p > "$OUT/real-01-home.png"

echo "== 5. 关键日志 =="
grep -E "启动|数据就绪|page loaded|文件夹聚合|合并列表|全量读取" tmp/realdevice-logs/logcat.txt | tail -12

echo "== 6. 媒体规模 =="
for t in images video audio; do
  n=$(adb -s "$ADDR" shell "content query --uri content://media/external/$t/media --projection _id 2>/dev/null | wc -l")
  echo "$t: $n"
done

echo "完成。截图：$OUT/real-01-home.png；日志：tmp/realdevice-logs/"
