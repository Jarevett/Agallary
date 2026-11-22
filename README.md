# A相册（Agallary）

一个纯本地、不联网（清单里显式移除了 INTERNET）的 Android 相册，Kotlin + Jetpack Compose 原生开发。当前版本 **1.4.0**（versionCode 5）。

卖点两条：**能打开别人打不开的图**（AVIF / HEIC / JPEG XL / TIFF / RAW / SVG / 动图 / 实况照片），**大库不卡**（1.2 万张的库冷启动直接从本地索引出版面，快速滚动条一拖到 2021 年）。

完整的需求、架构、数据层、性能方法、ADR、排障与变更日志在 **[`docs/A相册-开发文档.md`](docs/A相册-开发文档.md)**（唯一权威文档）。本页只讲"在一台新机器上跑起来"。1.3.0 → 1.4.0 这一轮是怎么做出来的（时间线、每轮决策与放弃的方案、环境部署、签名口令轮换、模拟器删除与重建、打包归档）记在 **[`docs/开发记录.md`](docs/开发记录.md)**。在一台空白的 Windows 机器上从零重建整套环境（`D:\Apps` 布局、可直接粘贴的下载/安装命令、原生库构建链、模拟器重建）和交接清单（哪些东西不在 7z 包里、必须单独带走）见 **[`docs/环境搭建与交接.md`](docs/环境搭建与交接.md)**。

## 截图

模拟器（API 34，1080×2400）+ 合成的 12,000 张照片库，1.4.0 代码。

| 毛玻璃 · 浅色 | 毛玻璃 · 深色 | 多选操作条 |
| :---: | :---: | :---: |
| ![时间流（毛玻璃浅色）](docs/images/01-glass-light-timeline.png) | ![时间流（毛玻璃深色）](docs/images/02-glass-dark-timeline.png) | ![多选](docs/images/03-glass-light-selection.png) |
| **相簿（文件夹相簿）** | **设置 · 外观** | **纯色风格 · 深色** |
| ![相簿](docs/images/04-glass-dark-albums.png) | ![设置](docs/images/05-glass-dark-settings.png) | ![纯色](docs/images/06-solid-dark-timeline.png) |

来源：`tmp/20261121-verify/11-final/shots/ui/` 与 `8-polish/shots/glass-light-selection.png`，用 Pillow 缩到 540px 宽。

## 功能

- **四个页签**：照片（时间流，按天分组）、相簿（文件夹相簿 + 我的相簿，一张图可属多个相簿）、文件夹、音频
- **持久时间流索引**：`timeline_index.db` 存全部时间流行和按天直方图；冷启动不查 MediaStore，后台按 generation 增量同步，增删后网格停在原位
- **快速滚动条**：拖到底立刻是最早的年份（按位置跳读），年份刻度与「2021年1月」气泡来自索引
- **查看器/播放器**（移植自 AvifViewer）：缩放、旋转、边缘滑动翻页、另存为、重命名（系统授权）、信息面板、HDR、实况照片原位播放；Media3 播放，FFmpeg 软解兜底（arm64）
- **全格式**：AVIF / HEIC / JPEG XL / TIFF / RAW / SVG / GIF / 动态 WebP / 动画 JXL / HEIF 序列
- **整理**：多选（分享上限 500 项）、加入相簿、收藏（别的应用的照片走系统确认）、隐藏、删除进系统回收站（「最近删除」可恢复）
- **隐藏相册**：PIN（只存 SHA-256），连续错 5 次起锁定并翻倍，后台 30 秒重新上锁，最近任务不留截图。是访问控制，不是加密
- **两种界面风格**：毛玻璃（默认，Haze 实时模糊，滚动时暂停模糊）/ 纯色；跟随系统/浅色/深色；「降低特效」
- **系统集成**：「用 A相册 打开」图片/视频/音频，分享到本应用
- **全盘扫描**（可选，默认关）：补充 MediaStore 没收录的文件，需要「所有文件访问」

## 快速开始

### 1. 环境

原开发机（Windows 11 + Git Bash）的配置，新机器照着装即可（下载地址、安装命令和逐项核对见 [环境搭建与交接 §1–2](docs/环境搭建与交接.md#1-目录布局与版本)）：

| 项 | 版本 / 路径 |
| --- | --- |
| JDK | 17（Temurin 17.0.21.1），`D:\Apps\jdk-17` |
| Gradle | 8.9，`D:\Apps\gradle-8.9`。**仓库里没有 gradlew**，用 PATH 上的 `gradle` |
| Android SDK | `D:\Apps\Android\Sdk`：platforms android-35 / android-36，build-tools 34 / 35 / 36，**NDK 27.1.12297006**，cmake 3.22.1，platform-tools；emulator 与 system-images `android-34;default;x86_64` 只用于验收，2026-11-22 已从原开发机卸载，**现在没有可用的 AVD**（重建见 [环境搭建与交接 §5](docs/环境搭建与交接.md#5-模拟器与测试照片库)、[开发记录 §6](docs/开发记录.md#6-模拟器删除记录与重建步骤)） |
| Gradle 缓存 | `GRADLE_USER_HOME=D:\Apps\.gradle` |
| MSYS2（可选） | `D:\Apps\msys64`：gcc、make、nasm、pkgconf。只有在兄弟工程 AvifViewer 里重编原生库（`libavformat.so`、`librawjni.so` 等）时才需要，见 [环境搭建与交接 §3](docs/环境搭建与交接.md#3-原生库来源写死的路径与重建) |
| AGP / Kotlin | 8.7.3 / 2.3.0（avif-coder 的元数据要求 Kotlin ≥ 2.3.0） |
| Compose / Haze | BOM 2024.10.01（compose-ui 1.7.5）/ Haze 1.1.1（锁死，原因见文档 ADR-27） |
| minSdk / target / compile | 29 / 35 / 36（`android.suppressUnsupportedCompileSdk=36`） |
| Python（可选） | 3.12 + Pillow：`tools/gen_library.py`；图标脚本另需 resvg-py、shapely |

NDK 必须是这个版本：`app/build.gradle.kts` 写死了 `ndkVersion`，没装时 release 构建会报 `Unable to strip`，原生库带着符号表进包。

### 2. tools/env.sh

`tools/env.sh` 是本机路径，**不入库**。从模板复制后改路径：

```bash
cp tools/env.example.sh tools/env.sh
source tools/env.sh          # JAVA_HOME、ANDROID_HOME、GRADLE_USER_HOME、PATH、MSYS_NO_PATHCONV=1、$ADB
```

`MSYS_NO_PATHCONV=1` 不能省：否则 Git Bash 会把 `adb shell ls /sdcard` 里的 `/sdcard` 改写成 `C:/Program Files/Git/sdcard`。副作用是传给 `adb.exe` 的**本地绝对路径**要自己转：`$ADB install "$(cygpath -w /d/xxx/app-debug.apk)"`（相对路径不受影响）。

### 3. local.properties

在仓库根目录建 `local.properties`（已 gitignore）：

```properties
# env.sh 里的 ANDROID_HOME 是 /d/... 形式，Gradle（Java）不认，必须在这里写 Windows 路径（冒号要转义）
sdk.dir=D\:/Apps/Android/Sdk
# 正式包签名（keystore/agallary-release.jks，不入库）。没有这几项时正式包不签名，其它构建不受影响
AGALLARY_STORE_PW=<keystore 口令>
AGALLARY_KEY_PW=<key 口令，缺省同 STORE_PW>
AGALLARY_KEY_ALIAS=<别名，缺省 agallary>
```

签名口令的读取顺序：Gradle 属性（`-P` 或用户级 `gradle.properties`；本机设了 `GRADLE_USER_HOME`，所以是 `D:\Apps\.gradle\gradle.properties`）→ 环境变量 → `local.properties`。

`keystore/` 与 `local.properties` 是签名材料的唯一副本：不入库，也不放进项目的 7z 归档，要单独备份。口令已于 2026-11-22 轮换（证书不变），过程见 [开发记录 §5](docs/开发记录.md#5-签名口令轮换记录)。

### 4. 构建

```bash
source tools/env.sh
gradle -Dorg.gradle.jvmargs=-Xmx3g assembleDebug      # 一次只跑一个构建
gradle --stop                                          # 用完停掉守护进程（本机内存要和 3GB 的模拟器共用）
```

`gradle.properties` 已经把 Gradle 限到 3g、Kotlin 守护进程限到 2g。Kotlin 守护进程崩过之后产物可能损坏（表现为启动即闪退），这时 `gradle clean` 再构建。

## 构建类型：什么时候用哪个

| 类型 | 命令 | 包名 | ABI | R8 | 可调试 | 签名 | 日志默认 | 用途 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| debug | `gradle assembleDebug` | `com.agallary.debug` | arm64-v8a + x86_64 | 否 | 是 | debug | 开 | 日常开发、功能验证、截图。**不能拿来测帧率**（可调试 + 无 R8，甩动掉帧约 60%，同一份代码 benchmark 包约 11%，见 `1-fix23`） |
| benchmark | `gradle assembleBenchmark`（`-PbenchVariant=x` → `com.agallary.benchmark.x`） | `com.agallary.benchmark` | x86_64 | 与 release 相同（optimize） | 否 | debug | 开 | 模拟器上测甩动帧率、冷启动；`-PbenchVariant` 让新旧两版并排安装做交替 A/B |
| profiling | `gradle assembleProfiling` | `com.agallary.profiling` | x86_64 | 不混淆、不压缩资源 | 否 | debug | 开 | 只给 `tools/baseline-profile.sh` 采 Baseline Profile |
| release | `gradle assembleRelease` | `com.agallary` | arm64-v8a | 是（optimize + 按 JNI 保留） | 否 | release（有口令时） | 关 | 发给真机 |

产物在 `app/build/outputs/apk/<类型>/`。发布时手动复制到 `dist/`（不入库），命名 `A相册-<版本>.apk`（正式）/ `A相册-<版本>-debug.apk`。实测体积（`10-optimise`、`11-final`）：release 35.7MB（下载体积 16.5MB）、benchmark 30.3MB、debug 130MB。

## 安装与运行

```bash
$ADB install -r -d app/build/outputs/apk/debug/app-debug.apk
$ADB shell am start -n com.agallary.debug/com.agallary.MainActivity
$ADB logcat -s Agallary:*                       # 日志 tag 统一是 Agallary
$ADB exec-out run-as com.agallary.debug cat files/log/agallary.log   # 应用内文件日志（logcat 被 ROM 关掉时用）
```

首次启动授予「照片和视频 / 音频」；Android 14 可以只选部分照片（首页会有横幅提示）。首次启动没有索引，先用 MediaStore 分页出首屏，后台全量建索引（1.2 万张：debug 7.3 秒，benchmark 1.8 秒，见 `2-fix1`）。

benchmark 包用 `adb install` 重装后没有媒体权限，测量前补授权：

```bash
for p in READ_MEDIA_IMAGES READ_MEDIA_VIDEO READ_MEDIA_AUDIO ACCESS_MEDIA_LOCATION; do
  $ADB shell pm grant com.agallary.benchmark android.permission.$p; done
```

真机（无线调试）一键安装/授权/抓日志：`bash tools/realdevice.sh <ip:port>`（取 `dist/` 里最新的 `*-debug.apk`）。

## 模拟器

> 2026-11-22 起原开发机上已删除 AVD `agallary`、emulator 包和系统镜像（约 8.3 GB），**目前没有模拟器**，下面的启动命令和照片库都要先重建才能用。下面是原来的配置，也就是重建方法；可直接粘贴的完整步骤（装包、建 AVD、改 config.ini、WHPX 检查、灌测试库）见 [环境搭建与交接 §5](docs/环境搭建与交接.md#5-模拟器与测试照片库)，删除记录见 [开发记录 §6](docs/开发记录.md#6-模拟器删除记录与重建步骤)。

### AVD `agallary`（已删除，重建时照这个配置）

| 项 | 值（`~/.android/avd/agallary.avd/config.ini`） |
| --- | --- |
| 系统镜像 | `system-images;android-34;default;x86_64`（无 Play 商店，`adb root` 可用：采 Baseline Profile 要它） |
| 屏幕 | 1080 × 2400，420 dpi，三键导航 |
| CPU / 内存 / 数据分区 | 4 核 / 3072 MB / 8 GB |
| GPU | `hw.gpu.mode=host` |

重建（PowerShell 里跑 sdkmanager，Git Bash 里带 `--sdk_root=D:\\...` 会把包装错地方）：

```powershell
sdkmanager "emulator" "system-images;android-34;default;x86_64"
avdmanager create avd -n agallary -k "system-images;android-34;default;x86_64" -d pixel_6
# pixel_6 已是 1080×2400 / 420 dpi；再改 config.ini：hw.ramSize=3072、disk.dataPartition.size=8G、hw.gpu.enabled=yes、hw.gpu.mode=host、hw.cpu.ncore=4
```

### 启动 / 重启

测帧率必须 `-gpu host`：`swiftshader_indirect` 是 CPU 软光栅，测出来的数字没有参考价值。

```powershell
# PowerShell（后台、无窗口）
Start-Process D:\Apps\Android\Sdk\emulator\emulator.exe -ArgumentList '-avd','agallary','-no-window','-no-audio','-no-boot-anim','-gpu','host','-memory','3072','-no-snapshot-save' -WindowStyle Hidden
```

```bash
# Git Bash：等开机完成；重启用 emu kill 再按上面启动
$ADB wait-for-device
until [ "$($ADB shell getprop sys.boot_completed | tr -d '\r')" = "1" ]; do sleep 2; done
$ADB emu kill
```

**模拟器会退化**：开机 25–60 分钟后、或分配过大量硬件位图之后，连系统「设置」的列表都会掉帧（对照组从 0.5% 涨到 53–80%，见 `4-profile`、`5-jank-fix`）。任何性能测量前都要重启，并先过「设置」对照闸门（janky ≤ 1.4%），方法见开发文档 §8。重建并灌好照片库以后**不要 wipe 数据**：照片库在里面。

### 合成照片库（12,000 张）

`tools/gen_library.py` 生成 2021-01-01 … 2026-11-21 均匀分布、带 EXIF 拍摄时间的 JPEG，分 9 个文件夹（Camera 8001、Screenshots 1333、WeChat 1333、Trip_2021…2026 共 1333）。每张图左下角印着 `#序号 时间`，截图里一眼能看出点开的是哪张。

```bash
python -I tools/gen_library.py tmp/20261121-bigtest/lib 12000
tar -cf tmp/lib.tar -C tmp/20261121-bigtest/lib .
$ADB push tmp/lib.tar /data/local/tmp/lib.tar
$ADB shell 'mkdir -p /sdcard/DCIM && cd /sdcard/DCIM && tar -xf /data/local/tmp/lib.tar && rm /data/local/tmp/lib.tar'
$ADB shell content call --uri content://media/ --method scan_volume --arg external_primary   # adb push 不会自动入库
$ADB shell content query --uri content://media/external/images/media --projection _id | wc -l  # 应为 12000
```

单个文件入库用 `content call --uri content://media --method scan_file --arg /sdcard/DCIM/Camera/xxx.jpg`。

## 目录

```
app/                 源码（com.agallary.*，查看器在 com.agallary.av.*）
app/src/main/baseline-prof.txt   App Baseline Profile（tools/baseline-profile.sh 生成）
docs/                开发文档（唯一权威）与 README 截图
docs/开发记录.md     1.3.0 → 1.4.0 的过程记录、环境部署、口令轮换、模拟器重建、打包、证据索引
docs/环境搭建与交接.md  从零重建 D:\Apps 环境、原生库构建链、模拟器；交接清单（7z 里没有什么）
tools/env.example.sh 环境模板（复制成 tools/env.sh，后者不入库）
tools/native-ref/    AvifViewer 原生库构建脚本与 16KB 页检查脚本的参考副本（来源与路径见其 README）
tools/baseline-profile.sh        重新采集 Baseline Profile
tools/gen_library.py             合成测试照片库
tools/icon/          启动图标的唯一几何来源 build_icon.py 与预览
tools/realdevice.sh  真机一键验收
tmp/                 临时文件与验证证据（不入库，只有 tmp/README.md 入库）
dist/ keystore/      APK 与签名（不入库）
```

## 已知限制（摘要，完整列表见开发文档 §15）

- 性能数据全部来自 x86_64 模拟器；1.4.0 没有在 arm64 真机上测过。FFmpeg、libass、AVIF、HEIC、JXL 动画、RAW、TIFF 的原生路径在 1.4.0 的 R8 规则下**没有在 arm64 设备上验证**（`10-optimise`）。
- jxl-coder 自带的 libjxl/libbrotli 只有 4KB 对齐，16KB 页的设备上加载不了（JXL 不可用）。
- 设置里「时间流显示视频」「最新优先」只写进 DataStore，当前没有任何查询读取它们（时间流总是混排视频、最新在前）。
- 时间流停在顶部时新增的照片插在可见区上方，要往上滑才看得到（`11-final` N3）。
- 隐藏相册是访问控制，不是文件加密；文件仍在原路径，别的应用照样能看到。
- 查看器的「旋转 90°」只改显示，不写 EXIF、不改文件。
- Android 10 没有系统回收站；那里的删除走旧存储模型，直接删除（只做了静态检查，没有 API 29 镜像实测）。
- 全盘扫描需要「所有文件访问」这一敏感权限，默认关闭，只读不写；扫描补充项进时间流的路径没有实测过。
