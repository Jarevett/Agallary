# A相册（Agallary）

一个纯本地、不联网、不申请网络权限的 Android 相册。Kotlin + Jetpack Compose 原生开发。

- **三种组织方式**：时间流（按日分组）、文件夹、相簿（默认按文件夹分组，也可建多归属相簿）
- **查看器/播放器沿用 AvifViewer**：旋转、另存、重命名、实况照片、HDR、FFmpeg 播放，UI 与控件完全一致
- **全格式**：AVIF / HEIC / JPEG XL / TIFF / SVG / GIF / 动图；视频与音频用 Media3
- **全盘扫描**：补充 MediaStore 未收录的媒体（需「所有文件访问」，默认关闭）
- **系统打开方式**：图片/视频/音频可直接「用 A相册 打开」
- **独立音频相册**、**最近删除**、**隐藏相册（PIN）**
- **万级库不卡**：首屏 400 项、每页 200、预取两页；惰性文件夹聚合；三级缩略图缓存
- **手感**：全屏高度快速滚动条（拇指 ≥56dp、按下即跳）、双指捏合 3–8 列、返回保留位置

---

## 环境

| 项 | 版本 |
| --- | --- |
| JDK | 17（本机 `D:\Apps\jdk-17`，通过 `JAVA_HOME` 指定） |
| Android SDK | `D:\Apps\Android\Sdk`（platform 35/36、build-tools 35） |
| Gradle | 8.9 |
| AGP / Kotlin | 8.7.3 / 2.3.0 |
| min / target / compile | 29 / 35 / 36 |

## 构建

项目没有 gradlew，需要 PATH 上有 Gradle 8.9。Git Bash 下可直接 `source tools/env.sh`；
`ANDROID_HOME` 是 `/d/...` 这种 POSIX 路径时 Gradle 认不出，需在 `local.properties`（不入库）写 `sdk.dir=D\:/Apps/Android/Sdk`。

```bash
gradle assembleDebug      # 调试包（arm64 + x86_64）：app/build/outputs/apk/debug/
gradle assembleRelease    # 正式包（arm64）：app/build/outputs/apk/release/
gradle assembleBenchmark  # 性能测量包（x86_64，R8 + 不可调试 + debug 签名）：测帧率用它，不要用 debug 包
gradle assembleDebug -PcomposeReports   # 额外输出 Compose 编译器稳定性报告到 app/build/compose_compiler/
```

产物同时输出到 `dist/`：

- `dist/A相册-1.3.0.apk`（正式，arm64，已签名）
- `dist/A相册-1.3.0-debug.apk`（调试，可装 x86_64 模拟器）

签名文件：`keystore/agallary-release.jks`（不入库）。密码不再写在 `app/build.gradle.kts` 里，
按顺序读取 Gradle 属性 / 环境变量 / `local.properties` 的 `AGALLARY_STORE_PW`、`AGALLARY_KEY_PW`
（别名可选 `AGALLARY_KEY_ALIAS`，默认 `agallary`）；没有签名文件时正式包不签名，调试包不受影响。

## 安装

```bash
adb install -r dist/A相册-1.3.0-debug.apk
adb shell am start -n com.agallary.debug/com.agallary.MainActivity
```

首次启动需授予「照片和视频 / 音频」权限；Android 14 可选择「仅部分照片」。

## 模拟器验收

本机已有 AVD `agallary`（android-34 / x86_64）：

```bash
"$ANDROID_HOME/emulator/emulator.exe" -avd agallary -no-window -no-audio \
  -no-boot-anim -gpu host -memory 3072
```

测帧率/掉帧时必须用 `-gpu host`：`swiftshader_indirect` 是 CPU 软光栅，测出来的 GPU 与掉帧数据没有参考价值。

灌测试素材后需要触发扫描（`adb push` 不会自动入库）：

```bash
adb shell 'for f in /sdcard/DCIM/Camera/*; do \
  am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d "file://$f" >/dev/null; done'
```

截图与日志：

```bash
adb exec-out screencap -p > shot.png
adb logcat -s Agallary:*
# 应用内日志：files/log/agallary.log
```

## 目录

```
app/          源码
docs/         需求、架构、技术决策、开发规范、验收报告、CHANGELOG
dist/         APK 与验收截图
tmp/          临时文件（不入库，可随时清空）
keystore/     签名（不入库）
```

## 文档

| 文档 | 内容 |
| --- | --- |
| `docs/A相册-开发文档.md` | **合集（唯一权威）**：需求、架构、ADR、规范、验收、变更日志 |

## 已知限制

- JPEG XL 文件在 AOSP 上被归为 `media_type=0`，应用无法枚举（解码器已集成）。
- VVC / AVS3 / RAW 需要 arm64 真机（FFmpeg / libraw 原生库），模拟器未验证。
- 隐藏相册是**访问控制**，不是文件加密；文件仍在原路径。
- 全盘扫描需要「所有文件访问」这一敏感权限，默认关闭；只在本地建索引，不上传、不修改文件。
- 库超过 1.5 万条时，扫描补充项在「扫描补充」页查看，不混排进时间流。
- Android 10 无系统回收站，删除不可恢复。
