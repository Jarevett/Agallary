# A相册（Agallary）· 开发文档

> 唯一权威文档。对应版本 **2.4.2（versionCode 37）**，最后更新 2026-12-07，代码基线 `f91f603` + 1.5.x–2.4.2 全面重构升级（双版本 `full` AI 完整版 / `lite` 轻量无 AI 版）。
> 目标读者：接手开发的人、要做二次开发的自己、要排查问题或做性能测量的人。
> 阅读建议：先看第 0、1 章了解产品，第 2–4 章理解结构；改网格/缩略图/主题前读第 5、7、8 章和 12「编码规范」；遇到环境问题直接翻第 11 章。
> 在新机器上把项目跑起来的步骤在仓库根目录的 `README.md`，这里不重复；在空白机器上从零重建整套环境（`D:\Apps` 布局与安装命令、原生库构建链、模拟器）和交接清单在 [`环境搭建与交接.md`](环境搭建与交接.md)。
> 1.3.0 → 1.4.0 这一轮的过程（时间线、每轮决策与放弃的方案、环境部署、签名口令轮换、模拟器删除与重建、打包归档、证据索引）在 [`开发记录.md`](开发记录.md)。

**证据引用约定**：所有数字都来自验证记录，写作〔目录名〕的指 `tmp/20261121-verify/<目录名>/VERIFY.md`（例如〔7-glass〕），〔diag〕指 `tmp/20261121-diag/diagnosis.json`，其它文件写相对 `tmp/20261121-verify/` 的路径。`tmp/` 不入库，只在原开发机上；新机器上要复现，按第 8、10 章的命令重新测。没有证据文件的数字本文不写；做不到的地方明确标「未实测」。

## 目录

- [0. 速览](#0-速览)
- [1. 产品与需求](#1-产品与需求)
- [2. 架构](#2-架构)
- [3. 数据层](#3-数据层)
- [4. 分页模型](#4-分页模型)
- [5. 缩略图管线与缓存](#5-缩略图管线与缓存)
- [6. 查看器与播放器](#6-查看器与播放器)
- [7. 毛玻璃主题与动效](#7-毛玻璃主题与动效)
- [8. 性能方法与基线](#8-性能方法与基线)
- [9. 构建与发布](#9-构建与发布)
- [10. 测试与验收](#10-测试与验收)
- [11. 排障手册](#11-排障手册)
- [12. 编码规范](#12-编码规范)
- [13. 代码索引](#13-代码索引)
- [14. 技术决策 ADR](#14-技术决策-adr)
- [15. 已知限制与待办](#15-已知限制与待办)
- [16. 变更日志](#16-变更日志)
- [17. 路线图](#17-路线图)
- [附：开发记录（1.3.0 → 1.4.0 的过程）](开发记录.md)
- [附：环境搭建与交接](环境搭建与交接.md)

---

# 0. 速览

| 项 | 值 |
| --- | --- |
| 名称 | 画廊 / Gallary（工程代号 Agallary，中文系统桌面显示「画廊」，英文系统显示「Gallary」） |
| 版本 | 2.4.2（versionCode 37） |
| 包名 | `com.agallary`（`full` AI 版 / `lite` 轻量版双 flavor）；debug `com.agallary.debug`；benchmark `com.agallary.benchmark[.<变体>]`；profiling `com.agallary.profiling` |
| 平台 | Android 10–17（API 29–37 全兼容，100% 16KB 页对齐，10 国语言 + 阿拉伯语 RTL），minSdk 29，targetSdk 35，compileSdk 36 |
| 技术栈 | Kotlin 2.3.0、AGP 8.7.3、Compose BOM 2024.10.01（compose-ui 1.7.5 + `compose_compiler_config.conf`）、Paging 3.3.2（去 `recyclerview`）、**Coil 3.0.4**（纯离线零 OkHttp）、Media3 ExoPlayer 1.11.1（自研 `VideoSurfaceContainer` 去 `media3-ui`，含零闪跳单一 `SurfaceView` 与 1/8 微缩帧 2-Pass StackBlur 实时 HDR 毛玻璃）+ 精简 `-Os` FFmpeg `n9.0.1`（全电影音频软解，去 `libass`）、Haze 1.1.1、DataStore 1.2.0、自建 16KB `libhdrjni`+`libdav1d` / `libjxljni` / `libjxrjni` / `librawjni`（共享 `hdr_tonemap.h` BT.2390 EETF）、OpenGL ES 2.0 `Panorama360View`、内置图片编辑器 `com.agallary.editor.*` + 零依赖全分辨率 `AvifEncoder`（`MediaCodec video/av01` + 纯 Kotlin ISO BMFF 单帧 `clap`/网格 `grid` 封装）、**`full` 独享纯离线 ONNX Runtime 1.21.1（Apple MobileCLIP2-S2 HQ 混合量化跨模态视觉语义分类 + 语义门控 UltraFace + 官方 PP-OCRv5 Mobile 无损 FP16 18,383 字含 `cls` 180° 翻转与透视矫正）** |
| 代码规模 | `com.agallary`（`main` + `full` + `lite`）156 个主源码 Kotlin 文件 76,625 行 + 22 个纯 JVM 单元测试文件 6,775 行（Full/Lite 各 22 组 183 条用例）+ 原生 JNI 5 个 C++/头文件（`hdrjni.cpp`/`hdr_tonemap.h`/`jxljni.cpp`/`jxrjni.cpp`/`rawjni.cpp`）5,431 行 + 10 套多语言资源（701 键 × 10 = 7,010 条）+ NextLib 补丁 2 个文件 341 行（含注释空行） |
| 联网 | 没有网络权限：INTERNET、ACCESS_NETWORK_STATE 在清单里 `tools:node="remove"`（`full` 与 `lite` 均 0 网络权限，仅按需保留 `WAKE_LOCK` 供音视频息屏续播） |
| 本地数据 | 四个 SQLite 库（`timeline_index.db` 时间流索引、`agallary.db` 相簿/隐藏/收藏/嵌套、`local_index.db` 全盘扫描、`ai_tags.db` 端侧 AI 影集多标签）+ 五个 DataStore |
| 产物体积 | **2.4.2 签名 release：`full` AI 版 78,907,317 B（75.25 MiB / 78.91 MB，16KB `BAD: 0 / 16`，v2 签名，0 网络权限）；`lite` 轻量版 17,041,857 B（16.25 MiB / 17.04 MB，0 AI/ORT，16KB `BAD: 0 / 14`，v2 签名，0 网络权限）**；2.4.1 full 63.35 MiB / lite 16.25 MiB；2.4.0 full 39.99 MiB / lite 16.18 MiB；2.3.0 release 16.06 MiB；2.2.6 release 15.66 MiB；2.2.5 release 15.64 MiB；2.2.0 release 15.69 MiB；2.0.0 极简基线 release 14.90 MiB |

**过程记录**：这一版是怎么一轮轮做出来的（诊断、五轮修复与改造、各轮的 A/B 数字与被否决的方案），以及发布后的签名口令轮换、模拟器删除与重建、7z 打包，见 [开发记录](开发记录.md)。

**一句话架构**：Compose UI（`AppShell` 两层导航 + 各页面）→ 唯一状态源 `GalleryViewModel` → 数据（`TimelineIndexStore` 时间流索引 ← `MediaSync` ← `MediaStoreRepo`；`AlbumStore`；`SettingsStore`）→ 缩略图（Coil + `ThumbnailFetcher`）/ 解码（`ImageRouter` 及各解码器）→ 查看器（移植自 AvifViewer 的 `com.agallary.av`）。

**五条不能破的红线**（改代码前先记住）：

1. **不写用户媒体**：除用户主动「删除 / 永久删除 / 重命名 / 收藏 / 加密隐藏移入私有目录与取消隐藏恢复 / 图片编辑器显式另存或覆盖原图」外不改任何媒体文件；公共目录的删除、永久删除、重命名、覆盖原图与跨应用收藏都走系统确认（`createTrashRequest` / `createDeleteRequest` / `createWriteRequest` / `createFavoriteRequest`）。自建媒体库、嵌套组合与书签只是本地标记。
2. **冷启动不查 MediaStore**：时间流的版面和分页只从本地索引出；任何 O(全库) 的 MediaStore 操作都只能在后台同步里做，且排在首屏内容上屏之后。
3. **排序键三处一致**：`QuerySpec.TIMELINE_SORT`、`MediaItem.timelineTime`、索引 `t` 列必须是同一个表达式（ADR-11）。不一致 = 分页漏行/重复行 = LazyGrid 重复 key 崩溃。
4. **网格格子是滚动热路径**：格子里不加动画、不加逐格裁剪、不用 `AsyncImage`、不在组合期读位图状态；毛玻璃绝不用在格子上（第 5、7 章）。
5. **FileProvider 只有一个**：`${applicationId}.files`，只开放 `motion/`、`clip/` 两个缓存目录、外部存储和 `/storage`。注册第二个同 class 的 provider 会让 authority 串台。

---

# 1. 产品与需求

## 1.1 定位与非目标

**定位**：一个纯本地、无广告、格式支持最全的安卓相册。核心差异点是「能打开别人打不开的图」（AVIF / HEIC / JPEG XL / TIFF / RAW / SVG / 动图 / 实况照片），并且万级的库不卡。

**非目标**（明确不做）：

- 不做云同步、账号体系，不联网；
- 不接管系统相机，不自动上传任何内容；
- 查看器的快速「旋转」仍只改显示（如需持久化裁剪/旋转/调色/滤镜/透视/涂鸦/文字/水印/边框与导出，使用 2.3.0 内置专业图片编辑器）；
- 没有 iOS 版本（相册访问、解码、播放都要重写：PhotoKit / ImageIO + libavif / AVPlayer）。

## 1.2 用户与场景

| 用户 | 场景 | 痛点 | 对应功能 |
| --- | --- | --- | --- |
| 摄影爱好者 | 相机拍 AVIF/HEIC/RAW，拷到手机看 | 系统相册打不开或糊 | 全格式解码、全分辨率、EXIF、HDR |
| 普通用户 | 手机里几万张照片 | 冷启动从今天开始重读、翻不到 2021 年、滚动卡 | 持久时间流索引、按位置跳读、快速滚动条、双指列数 |
| 整理控 | 分类、藏私密照 | 系统相簿不好用 | 多归属相簿、文件夹相簿、隐藏相册（PIN） |
| 小米/三星用户 | 拍了很多实况照片 | 换个相册就成了静态图 | 实况照片检测与原位播放 |
| 极客 | 讨厌广告与联网 | 相册偷偷上传 | 无网络权限、代码可审计、数据不随备份/换机迁移 |

## 1.3 功能清单

| 模块 | 功能 | 优先级 | 状态（1.4.0） |
| --- | --- | --- | --- |
| 浏览 | 时间流（按天分组，组头带当天数量），冷启动从索引出版面 | P0 | 已交付 |
| 浏览 | 快速滚动条：按位置跳读、年份刻度、年月气泡 | P0 | 已交付 |
| 浏览 | 文件夹（索引 `GROUP BY bucket_id`，封面 + 数量；详情从索引分页） | P0 | 已交付 |
| 浏览 | 相簿：文件夹相簿 + 我的相簿（一张图可属多个相簿、可设封面） | P0 | 已交付 |
| 浏览 | 音频独立页 | P1 | 已交付（模拟器库里没有音频，只看过空状态） |
| 浏览 | 搜索（文件名、类型、日期范围） | P1 | 已交付 |
| 查看 | 图片查看：缩放/双击/旋转/边缘翻页/信息面板/HDR | P0 | 已交付 |
| 查看 | 视频/音频播放（Media3，硬解优先，FFmpeg 兜底仅 arm64） | P0 | 已交付（模拟器 H.264 实测，〔11-final〕6g） |
| 查看 | 实况照片检测与原位播放 | P0 | 已交付 |
| 整理 | 多选：分享（≤500 项）、加入相簿、收藏、隐藏、删除 | P0 | 已交付 |
| 整理 | 最近删除（系统回收站）与恢复 | P1 | 已交付（API 30+） |
| 整理 | 重命名（系统授权）、另存为、复制图片、复制路径、用其他应用打开 | P1 | 已交付 |
| 隐私 | 隐藏相册：PIN、错误退避、后台 30 秒重新上锁、最近任务不留截图 | P1 | 已交付 |
| 外观 | 毛玻璃（默认）/ 纯色；跟随系统/浅色/深色；降低特效 | P1 | 已交付 |
| 系统 | 「用 A相册 打开」图片/视频/音频；分享到本应用 | P1 | 已交付 |
| 扩展 | 全盘扫描（补 MediaStore 未收录文件，默认关闭） | P2 | 已交付（1.4.0 的索引路径未实测） |

## 1.4 版本演进

| 版本 | 内容 |
| --- | --- |
| 1.0.0 | 首版：时间流/文件夹/相簿/音频、回收站、隐藏相册、全格式查看、视频播放、打包签名 |
| 1.1.0 | 查看器整体换成 AvifViewer 实现；全盘扫描；相簿默认按文件夹；注册系统打开方式 |
| 1.2.0 | 分页 400/200/预取 400；快速滚动条重写；首页常驻保位置；双指 3–8 列 |
| 1.3.0 | 双向游标；滚动条年份分界与气泡；查看器设置项；转场动画；实况播放修复；文档合并 |
| 1.4.0 | 持久时间流索引 + 增量同步；查看器「显示上一张」与时间流丢图修复；滑动卡顿治理（Baseline Profile、格子只重画）；毛玻璃/纯色主题与统一动效；新图标；R8/ABI/打包瘦身；隐私与安全修复（见第 16 章） |
| 1.5.0 | 首轮 21 项 + 二轮 13 项升级：隐藏媒体 5 连击入口 + PIN `AES-128-CTR` 私有目录文件/文件名加密与恢复；首页三底栏「时间轴 / 媒体库 / 音频」与设置「时间轴显示音频」；全局「排除文件夹」实时过滤（`SCHEMA = 3`）；「媒体库」自建置顶/书签库/文件夹网格列表双视图；全量 1GB 本地缩略图缓存 + 困难视频三层抽帧兜底；常驻通透毛玻璃 + 滚动条毛玻璃气泡 + 全场景毛玻璃菜单 + 视频/音频悬浮圆角胶囊 Dock；视频「拍摄机型」、真实实时码率 HUD、杜比视界 Profile 5 GLES 还原与 10-bit HEVC 能力校验、视频横屏铺满刘海；照片菜单精简与位置去「来源」；最近删除永久清除、最近打开历史、全盘扫描跳过点文件；浅/深色光棱花瓣自适应图标 |
| 1.5.1 | 三轮 9 项 + 四轮 7 项旗舰体验升级与版本迭代（`versionCode = 7`，同签名覆盖升级 1.5.0）：桌面名称本地化（中文「画廊」/ 英文「Gallary」）；查看器与主页三页签全面升级 `HorizontalPager` 实现 iOS/小米相册级 1:1 跟手平整滑切 + 底栏胶囊实时跟随；网格扩展至 **3–12 列**（新增 128px 缩略图档、**9–12 列自动按月分组**与紧凑格子样式）+ 双指捏合实时视觉跟手连续多档无顿挫缩放与 `8 ↔ 9` 跨边界锚点保位；全局**快速范围多选**（「全选」左侧「多选」按钮，覆盖时间轴/媒体库/音频/最近删除/隐藏媒体/搜索）；视频第 0 帧同帧挂载完整顶栏/Dock/封面层彻底消灭闪屏；最近删除同步系统外部彻底删除与幽灵行过滤、回收站与隐藏媒体去分享/书签并置「恢复」图标、隐藏媒体输错 PIN 静默进伪装空库；低功耗近似瞬时看图、顶栏单行省略、进度条去描边 |
| 1.5.2 | **超多列（12 列）主页性能架构重构 + 双指缩放灵敏度精调**（`versionCode = 8`，同签名覆盖升级 1.5.1）：`TimelineGrid` 重构为 `PackedTimelineLayout` + **整行单 Canvas 批量绘制（`TimelineMediaRow`）**（12 列子组合数 312 → ~26 直降 12 倍、零 per-cell `LaunchedEffect`）；新增 `96px` 微缩略图档（单张 ~18KB）与 `GridThumbBatchLoader` 绕过 Coil 主线程 `ImageRequest` 直读 `thumbs_v2`；时间流 Paging 升级至 `pageSize=240 / initial=480 / maxSize=6000`、`GlassSpec.inputScale=0.35f`、`HomeScaffold` `beyondViewportPageCount=1`（R8 benchmark 实测 3 列 `p90=18ms / p99=19ms / Slow UI=0`、12 列缓存态 `p90=32ms`、首屏 `+611ms`）；双指缩放改用「16dp 死区 + 1.38×/0.72× 与 48dp 双因子触发 + 240ms 步进冷却」稳健手感，实测微动 0 步 / 单捏精准 1 步 / 持续大幅捏合平稳 3 步 |
| 1.5.3 | **2 亿像素 & 50MP Grid AVIF 金字塔区域切块解码 + 16 GB 动态缩略图缓存一键多核预生成 + 小米式单次非线性切列 + 「画廊」品牌统一**（`versionCode = 9`，同签名覆盖升级）：抽象统一 `TileDecoder` 接口，`TiledRegionDecoder`（JPEG/PNG/WebP/HEIC `BitmapRegionDecoder`）与自研 `AvifTiledRegionDecoder`（ISO BMFF `grid` 随机单块读取 + 复用单个 AV1 `MediaCodec` + libavif 回退）共同实现 200MP JPEG 与 50MP Grid AVIF 零 OOM 1:1 像素级切块渲染（36 MB 有界 LRU、最高 32×、三段式双击）；`thumbs_v2` 缓存上限动态扩充至 **16 GB**，新增 `ThumbPrebuilder` 单次解码 + 内存金字塔下采样（`512→96`）多核预生成引擎与设置页「一键生成全部缩略图」亮屏进度弹窗；双指缩放升级为小米式单次阈值提交 + `280ms` 非线性缓动动画切列；设置「关于」与应用内文案统一改名「画廊 / Gallary」 |
| 1.5.4 | **紧急缺陷修复：根治「一键生成全部缩略图」真机卡死与无法取消（`versionCode = 10`，同签名覆盖升级）**：深度根因定位并一次性消除 7 项并发/解码/UI 死锁隐患——`ThumbPrebuilder` 切换至独立线程池 + 原子 `runSeq` 0ms 瞬时取消并广播 `CancellationSignal.cancel()` 与 `Thread.interrupt()`；新增单文件 8 秒超时看门狗（`withTimeoutOrNull(8_000L)`）与 `ReentrantLock.tryLock` 超时保护防永久阻塞；200MP 级 JPEG 绕开系统 MediaProvider 改走低内存 DCT 采样，AVIF 改走专用安全通道（Grid AVIF 复用 `AvifTiledRegionDecoder`、超大单帧串行 `RGB_565`、损坏 AVIF 极速拦截），损坏视频收紧 MMR 3.5s 预算并外层全量 `Throwable` 隔离 OOM；UI/ViewModel 拆分 `prebuildDismissedByUser` 与 `prebuildPrepJob`/`prebuildGeneration` 实现点「取消」`<250ms` 瞬时关窗并释放 `FLAG_KEEP_SCREEN_ON`。零缓存冷压测（含 200MP JPEG / 50MP Grid AVIF / 24MP 单帧 AVIF / 2KB 截断 MP4 / 96B 损坏 AVIF + 12,031 项）连续生成 2,015 项零卡死/零超时/零 OOM，取消 `<250ms` 即时关窗，二次重开跳过已缓存达 `514–527 张/秒` |
| 1.5.5 | **多核 CPU 满载优化与无锁 256 分桶单文件金字塔存储 `ThumbPyrStore`（`thumbs_v3`，`versionCode = 11`，同签名覆盖升级）**：彻底打通 6 大真机 CPU 吃不满瓶颈——常规静态图（JPEG/PNG/WebP/BMP/GIF）跳过跨进程 `MediaProvider` Binder 锁直走进程内本地零 IPC 多核解码（先缩放到 `512px` 再做 EXIF 方向校正省 4× 旋转开销）；计算池满开 `cores.coerceIn(4, 10)` 并显式设为 `Process.THREAD_PRIORITY_DEFAULT`（nice 0，释放 EAS 超大核/大核调度）；原生紧循环 + 单共享 250ms 看门狗替代每项 `CompletableDeferred`/`withTimeoutOrNull`；新建无锁 256 分桶单文件金字塔存储 **`ThumbPyrStore`（`cacheDir/thumbs_v3/<hh>/<sha256>.pyr`，68B Big-Endian 头 + 6 档连续字节块）**彻底消除 Coil `DiskLruCache` 单全局锁与每图 12 次文件创建/重命名/`journal.flush()` 阻塞（inode 直降 12×，支持动态 16 GB 后台 LRU 淘汰与全链路 O(1) 无锁局部切片读取）。4 核模拟器实测系统 CPU 占用达 **90.5%（进程峰值 `300%` / 均值 `275.9%`，4 计算线程均衡满跑 `53.8–61.5% R`）**，纯 JPEG 稳态冷生成飙升至 **`178–192 张/秒`**（较 1.5.4 `55–61 张/秒` 提速 **>3×**），二次跳过已缓存飙升至 **`3,698 张/秒`**（峰值 `9,259 张/秒`，提速 **7×+**），并完整通过 5 份高危文件、EXIF 90° 正立、`thumbs_v2` 全删后直读 `thumbs_v3` 冷启出图与 `<250ms` 瞬时取消验收 |
| 1.5.6 | **紧急修复：大库预生成 worker 配额耗尽提前终止与误报「所有缩略图已生成」（`versionCode = 12`，同签名覆盖升级）**：定位真机 19,322 张大库在 `2714/19322（14 个跳过）` 提前结束的 5 处根因（原单调 `replacementsUsed` 上限 6 永不回收，`8 + 6 = 14` 次慢超时即耗光全部 worker；线程池上限偏小；非取消态 `CANCELLED` 误杀 worker；`finished` 未校验 `processed >= total`；一刀切 8s 超时过严）。改为追踪**可回收的滞留线程数 `stuckThreads`**（上限 24，慢线程退出即归还永不枯竭）+ 弹性线程池（`cores + 32`）+ 自愈补编 + 自适应超时（普通图 `10s` / 视频·AVIF·RAW·>24MP 重型媒体 `20s`）+ 严格完成态（仅 `processed >= total` 才置 `finished = true`，极端中止走 `aborted` + 「重新继续生成」绝不误报）。API 34 4 核模拟器 0%→100% 全量实测（12,048 项含 21 个高危/损坏样本）：**60.5 秒完整跑满 `12,048 / 12,048`（100%，`199.1 张/秒`，4 计算线程 `56–68% R`、`267–273%` 进程 CPU）**，全库 12,048 项二次重开跳过仅 **2.17 秒（`5,559.8 张/秒`，峰值 `8,895.5 张/秒`）**，0 Crash / 0 ANR / 0 OOM |
| 1.5.7 | **非 JPG 全格式满核无锁提速 + 2.5s 实时滑动窗口速度 + 精简清爽预生成弹窗（`versionCode = 13`，同签名覆盖升级）**：彻底拔除导致旧照片区（AVIF/HEIC/TIFF/RAW/SVG/WebP/JXL/视频）退化成 1–2 核、2–3 张/秒的 6 大瓶颈——移除一刀切 `prebuildHeavySem(2)`（仅对 `>20MP` 单帧/`>12MP` Grid 巨图保留窄保护 `giantNativeSem(2)`），纯 TIFF 跳过单锁 `RawLock` 直走线程安全 `TiffDecoder`，RAW 优先无锁零拷贝提取内嵌 JPEG 预览（快 50×），AVIF/HEIC/SVG/JXL 全部本地 `File` 零 IPC 满核并发（常规单帧 AVIF 跳过无谓 `tryOpenGrid` 探测），视频放开至 `(cores/2).coerceIn(3, 6)` 路并发并直走本地 `mmr.setDataSource(path)` + `getScaledFrameAtTime(..., 512, 512)` 一次出帧；速度与预计剩余改为 **2.5s 环形滑动窗口实时速度 + 0.65/0.35 轻度 EMA**；设置页预生成弹窗移除大段绿色提示框与长文，精简为标题/进度条/实时速度与一行极简小字「请保持前台亮屏」。4 核模拟器 100 张非 JPG（60 AVIF + 15 TIFF + 15 WebP + 10 SVG）压测实测 **4.65 秒全部扫完（`21.5 张/秒`，较旧版提速 7–10×，4 线程全 `R` 态 `31–55%`）**，切入 JPG 区 2 秒内实时速度直跳 **`130.1 张/秒`**（同期累计均速仅 `48.8 张/秒`），全部 100 张非 JPG 缩略图清晰出图，0 Crash / 0 ANR / 0 OOM |
| 1.5.8 | **非 JPG 真机暗坑再加固 + 正式包始终在线预生成诊断日志与一键保存/分享（`versionCode = 14`，同签名覆盖升级）**：Grid AVIF 切块保护阈值从 12MP 抬升至 `>24MP`（12.2MP `4032×3024`–20MP 相机 Grid AVIF 直接无锁多核 `Coder.decodeSampled`，不再误入 `giantNativeSem(2)` + `AvifTiledRegionDecoder` + EGL）；新增 AVIF `meta/iref/thmb` 内嵌缩略图 0.01ms 过滤与极速提取；`readBytesCapped` 非直读回退合并为单 FD 降 IPC；新增独立于 `AppLog.enabled`/`BuildConfig.LOG_DEFAULT` 的**始终在线诊断日志 `PrebuildDiagSession`**（正式 Release 包也自动落盘 `files/log/prebuild_diag.log`，上限 2MB），记录设备/全库格式分布、每 2 秒快照（`/proc/self/stat` 实时进程 CPU%、`liveSpeed`/`avgSpeed`、解码/压缩/写盘/锁等待均值、本地直读命中率、活跃线程阶段）、脱敏慢文件明细（仅记 `bucketName`/`ext`/`dim`/`sizeKB`，绝无路径与个人文件名）及按格式总耗时降序汇总表；设置页「缩略图与缓存」新增「导出缩略图运行日志 → **保存**（写入 `Download/Gallary_thumb_log_*.txt` 并 Toast 提示）/ **分享**（经 `FileProvider` 拉起系统分享面板）」 |
| 1.5.9 | **基于小米 8 核真机 1.9 万张实测诊断日志的 5 大根因精准根治（`versionCode = 15`，同签名覆盖升级）**：① 视频分支 `content://media/...` 优先 0 信号量直走 `videoSys`（真机 3–17ms 命中）、新增 `videoMmr` 自适应熔断（消除 104/104 死等 8.1s 饿死 JPG 线程池）并显式 `setHasAlpha(false)` 强制视频按 JPEG 压缩（根治 `videoCodec` 误压无损 PNG 导致 `pyr` 暴涨 213–1,088ms）；② 重写 `fastLocalImageDecode` 全程 **1 次 `open()`** 复用 FD，内联 128KB 头扫描直接解析 EXIF 并对 `>12MP/>6MB` 大 JPG 优先提取 `>=240px` 内嵌 EXIF 缩略图（`jpgExifThumb`，1–3ms 零发热），无内嵌缩略图超大 JPG 试 `jpgHugeSys`（慢即熔断）；③ `PrebuildRuntimeHints` 新增 8.2s FUSE/I/O 0%-CPU 阻塞自适应绕行（`imgSysBypass` → `fastLocalFd`，每 128 张探针回检）；④ DNG 改为 `rawSys → rawExifThumb → rawImgDec → 16MB 前缀预览 → rawLibRaw` 阶梯路径根治 50MP DNG 6/6 失败；⑤ `PrebuildDiagSession` 拆分为 `SLOW(500..1999ms, 120条)` + 独立 `EXTREME(>=2000ms)/FAIL/TIMEOUT(200条)` 并追加 `sub=...` 子阶段计时与 `MODE` 切换日志。模拟器实测纯 JPG 刷新历史记录飙升至 **`216.9 张/秒`（`avgDec=4ms`、进程 CPU `293%`）**，50MP EXIF 缩略图 JPG 全部命中 `jpgExifThumb`（EXIF 90° 正立），DNG 3/3 全部 **`7ms`** 成功，MKV 降至 `26ms`，MP4 均耗时由 615ms 降至 `147ms`，0 Crash / 0 ANR / 0 OOM |
| 1.5.10 | **魔数优先分流彻底根治「伪装 `.jpg` AVIF 踩系统 `HeifDecoderImpl` 4s/8s 超时坑」+ 实时网格同步保护（`versionCode = 16`，同签名覆盖升级）**：v1.5.9 真机日志在实现快区 21× 提速（峰值 `402.7 张/秒`）、DNG 6/6 `25ms`、MP4 提速 34× 后，借由 `sub=open:1,hdr:4003,pix:4068` 彻底破案旧照片区慢区终极真相——海量伪装 `.jpg` 后缀（`mime=image/jpeg`）的真实 `ftypavif` 文件被送入 `BitmapFactory`/`ImageDecoder` 触发小米 `HeifDecoderImpl` 精准 4,000ms×2 超时。本版在 `decodeFromOpenFd` 128KB 头部对非 `FF D8` 文件立即执行 `FormatSniffer` 魔数分流（真 JPEG 零开销），AVIF 零二次 `open()` 直交多核无锁 `avifCoder`（预生成 100% 跳过 `avifImgDec`、`FastLocalOutcome.HandledNull` 彻底阻断落入 `platformFb`）；实时网格浏览 `ThumbnailFetcher.fetch()` 同步前置 64B 魔数嗅探直解伪装 AVIF；并补齐 `heicImgDec` 1s 熔断、`video/x-matroska`（MKV 改名 `.mp4`）3s 黑名单、`mmrCircuitOpen` 2 次/2.5s 提速熔断、`giantNativeSem` 扩至 2–4 路与 50MP Grid AVIF 禁压 PNG。模拟器 21 张伪装 AVIF-as-`.jpg`（含 24MP/50MP Grid/损坏）+ MKV-as-`.mp4` 压测全项通过：`MODE detected disguised AVIF` 瞬时触发、零 `avifImgDec`/零 `platformFb`/零超时、伪装 AVIF 4 核 `247%` 满跑、纯 JPG 刷新记录 **`218.9 张/秒`**，实时无缓存滑时间轴伪装 AVIF 秒出图，0 Crash / 0 ANR / 0 OOM |
| 1.5.11 | **13 项全链路体验升级：查看器/Dock 信息收敛、超大像素专属切块与 JPG 实况修复、16 样本多品牌 RAW 全通、多帧动图与 HDR 完善、设置精简/统一日志/时间轴平滑删除动画 + 低端机全链路无损性能优化（`versionCode = 17`，同签名覆盖升级）**：查看器左上角仅在 HDR 时显示 `HDR` 徽标、三点菜单移除解码速度，解码方式/耗时/简洁统一说明与切块准确格式全部汇入 Dock「更多信息」；切块阈值统一抬升至 `>24 MP` 或 `>6000 px`（小图不切块）并与 JPG 实况照片流式 `FileChannel` 检测彻底解耦；DNG 接入 `ImageDecoder`/`SkRawCodec` 与多品牌 RAW（DNG/CR2/NEF/ARW/CR3/RAF/ORF/RW2/PEF）16/16 全通；JXL/WebP 动图结束自动复原 Dock 播放三角、AVIF `avis` 与 HEIC `pict` 多帧序列流畅播放、HEIC/JXL/AVIF 动态开启 `COLOR_MODE_HDR` 与 `RGBA_F16` 并准确解析 HEIC PQ 广色域与 AVIF High 10-bit 4:4:4 16-bit 浮点元数据；设置移除全盘扫描开关/说明直出「立即重新扫描」「查看扫描补充」、合并两处日志为单一「诊断与日志」卡片、时间轴删除新增 `TimelineDeleteTransitionOverlay` 平滑补位动画；低端机全链路无损优化（`ActiveLoadCoordinator`/`DevicePerfTier`/`InFlightCoalescer`/缩略图 `prepareToDraw` 离主线程/滚动期跳过慢生成/本地视频 `DefaultLoadControl`/SQLite 去冷启 DDL），2 核 2.5GB 低端模拟器实测时间轴掉帧 `9.75%→6.19%（−36.5%）`、文件夹 `16.01%→3.66%（−77.1%）`、音频页 `11.82%→3.97%（−66.4%）`、50MP 切块 `31.25%→23.53%`、时间轴内存 PSS `−33.6%（−54 MB）`、预生成吞吐 `2.9×`，39/39 单元测试 + 13 项日志截图全项 PASS |
| 1.5.12 | **根治 AVIF 与 JXL 真 HDR 显示不生效（`versionCode = 18`，同签名覆盖升级）**：二进制反汇编定位根因——`avif-coder:3.0.0`（`gainforge/src/tonemapper.rs`）与 `jxl-coder:2.4.0.5`（`applyColorMatrix16Bit` + `REC2408`）遇到 PQ/HLG 时均强制 tone-map 压缩至 SDR `[0, 1]` 并丢弃 `BT2020_PQ`/`BT2020_HLG` 色彩空间（仅输出 headroom `1.0×`）。本版新增 16KB 对齐零 STL 依赖原生直通库 **`libhdrjni.so`**（`app/src/main/cpp/hdrjni.cpp`，`arm64-v8a` 20.6 KB / `x86_64` 22.5 KB），动态 `dlopen` 复用包内 `libdav1d.so`（1.5.1）与 `libjxl.so`（0.10.2）+ `libjxl_threads.so`，零 tone-map 直出 **`RGBA_F16` + `BT2020_PQ`/`BT2020_HLG`**（API 34+）或 `LINEAR_EXTENDED_SRGB`（API 29–33），同步新增 `HdrDiagnostics` 像素级 `[HDR] pixel-verify` 诊断日志与 API 35+ `window.desiredHdrHeadroom`。API 34 模拟器实测：`08-avif-hdr.avif` 达 `dav1d-HDR / BT2020_PQ / maxNits=1037.7 / headroom=5.11×`、`10-jxl-hdr.jxl` 达 `libjxl-HDR / BT2020_PQ / maxNits=1005.7 / headroom=4.95×`、`09-heic-hdr.heic` 保持 `3.76×` 且 SDR 零回归，41/41 单元测试 PASS，R8 release DEX 与 `lib/arm64-v8a/libhdrjni.so` 核验无误 |
| 1.6.0 | **全软件现代光学毛玻璃 UI 与放慢非线性动效重构 + 视频锁屏自动沉浸 + 真全机横屏旋转与杜比视界修复 + 二次全软件深度性能优化（`versionCode = 19`，同签名覆盖升级）**：建立统一 `GalleryTokens` 圆角/间距/等宽数字排版（`tabular()`）、左上高光折射边光学毛玻璃（`Glass`）与放慢优雅非线性动效/零抖动阻尼弹簧体系（`Motion`，`MEDIUM=380ms`/`LONG=480ms`/`TIMELINE_DELETE_MS=420ms`、`pressScale`、`staggeredEntrance`），重构全部 17+ 图库页面、弹窗、菜单、圆形毛玻璃 PIN 键盘及查看器/播放器/信息面板，并在 `ZoomableImage` 加入流畅双击缩放、惯性平移与下滑橡皮筋退出；新增**视频锁屏自动沉浸**（`PlayerLockLogic` 2.5s 自动隐藏解锁胶囊、轻触唤出/再隐、全沉浸系统栏）；移除伪 Compose 旋转改用**真全机 `Activity.requestedOrientation`（`SENSOR_LANDSCAPE ↔ PORTRAIT`）**，同步修复杜比视界 Profile 5 `0°/90°` 旋转后画幅拉伸与 `EGLWindowSurface` 尺寸错位及横屏弹窗/信息面板布局；重构后完成**二次全软件性能优化**（1/8 分辨率预烘焙 `AmbientBackdropCache`、遮挡与条件式 `glassSource` 释放 Haze 离屏 FBO、单遍 `glassCard` 零逐格裁剪、`ZoomableImage` 同步零分配手势、纯色/无模糊视频直切硬件零拷贝 `SurfaceView`）：2 核 2.4GB 低端模拟器实测冷启动 `273ms/365ms`、时间轴滚动 `1.56%（p99=18ms）`、文件夹 `1.30%`、**50MP 切块缩放 `0.40%（p99=18ms，PSS 207.2MB 较 1.5.11 再降 70MB）`**、视频隐藏 HUD 毛玻璃 GPU p50 降 **93%（15→1ms）**、纯色模式 **`0.0%` 掉帧（0 HWUI 帧）**，50/50 单元测试全通过 |
| 1.6.1 | **18 项细节精雕与全链路缺陷根治 + 第三轮无损性能优化（`versionCode = 20`，同签名覆盖升级）**：根治进入设置/媒体库相簿/隐藏空间的 1 帧闪烁（`AppShell` 按路由身份绑定遮挡 + `SettingsScreenCache`/`HiddenPinCache` 第 0 帧预置 + Paging 防空态误闪）；HDR 照片第 0 帧预激活 `COLOR_MODE_HDR` 并同步加载（`HdrSyncProbe` + 同步 `DecodeCache` 命中）消除 SDR→HDR 闪烁；图片 90° 连续拟合旋转动画与视频横竖屏 `ROTATION_ANIMATION_CROSSFADE`；`GlassMenuOverlay` 改用 `MutableTransitionState(false)` 修复三点菜单首次展开动画缺失并支持底栏锚点向上展开彻底修复横屏倍速按钮；修复全视频格式（含杜比视界 Profile 5/MKV/短片）续播失效；全应用滚动条上下各缩进 10% 适配大 R 角；图片左上角新增与 `HDR` 同款可点击 `动图` 胶囊（切换动图/实况帧率码率并移除三点菜单项）；精简视频左上角编码徽标（如 `H.265 · AAC` / `Dolby Vision · E-AC-3`）；设置页升级三选一**「毛玻璃 / 透明 / 纯色」**（删除省电降级与旧「降低特效」）、精简网格/音频副标题、调试日志关闭自动折叠导出项；照片详情新增 EXIF **「焦段」**并移除「显示分辨率」「位置来源」；修复视频横竖屏播放 `FLAG_KEEP_SCREEN_ON` 防熄屏；第三轮优化（零子组合 `PressScaleNode`、封面 `RGB_565`、SQLite `NORMAL`/`mmap_size=16MB`、离主线程 `StatFs`）实现冷启 DB `−30%`（`7ms`）、全盘扫描 `−23%`（`326ms`）、时间轴空闲内存 `−4.9MB`（`84.4MB`）、50MP 首解 `−46%`（`141ms`）、音频首帧 `−38%`（`16ms`），58/58 单元测试 + 全部 18 项实测 PASS |
| 1.7.0 | **7 大品牌单文件实况照片全兼容解耦引擎 + 杜比视界/HDR 点击控件零抽动修复 + 全屏默认详细信息面板（`versionCode = 21`，同签名覆盖升级）**：全新构建严格解耦的 `av/media/motion/` 单文件实况引擎（8 路防耦合策略 + `Mp4BoxValidator` 严格剥离尾部私有盒 + `IsoBmffBoxWalker` 全文件盒遍历 + 零拷贝 Media3 `MotionPhotoSliceDataSource` 流式直播），全面兼容 **Google Pixel**（V1/V2/大 EOI 间隙/UltraHDR/HEIC `mpvd`）、**OPPO**（OLive V2/UltraHDR/HEIC）、**vivo**（OriginOS 单文件+裁切 `vivoMediaExtInfo` `uuid`/HEIC）、**三星**（SEFT `0x0A30`/One UI `mpv2`/`mpv3`/HEIC `sefd`&`mpvd`）、**小米**（MIUI/HyperOS 双重 SEF+V2 含 AV1 与 **8K 7680×4320 HEVC**，与三星彻底防耦合）、**华为**（HarmonyOS `LIVE_` 20B/60B `v6_f` 与 HEIC `'free'` 盒）与 **荣耀**（MagicOS `v2_f`+`HiHonor_OfflineData` 与 HEIC `'free'` 盒，与华为彻底防耦合），33 样本双路径单元测试 + 模拟器 25/25 直播与阴性对照全通过；将 DV/HDR `SurfaceView`/`DolbyVisionTextureView` 彻底移出 `glassSource` 与祖先 `graphicsLayer` 并去重表面绑定，实测点击控件显隐中心像素差 **`0.0` RGB / 0 次 `surfaceChanged`**；照片 `MetadataSheet`（新增 `实况协议` 行）与视频/音频 `MediaInfoSheet` 统一升级 `GlassBottomSheet(fullScreen = true)` 默认全屏毛玻璃详情页，61/61 单元测试全通过 |
| 1.7.1 | **二轮真机实拍野图极限压测与 3 项实况解析器精准加固（`versionCode = 22`，同签名覆盖升级）**：将 7 品牌实况验证库由 33 样张扩充至 **57 样张（37 份真机实拍野图 [+23 份新采集] + 20 份规范样张，49 阳 + 8 阴）**，覆盖 OPPO Find X8 Ultra ColorOS 15（2.5KB `jxrs`）/ Find X9 哈苏 ColorOS 16 24.9MB 3840×3360 双流 OLive、vivo S60 常规与 4K HEVC（`VCamera:` + 2.2KB `uuid`）、小米 2025/2026/4K UltraHDR 混合实况、三星 One UI 5/6/7（605KB `AutoPlay` 副流 / `.heif` / Smart-Switch 迁移 Apple HEIC）、Pixel 2/6Pro/8a（64-bit `mdat`）与 AndroidX 官方 HEIC/视频移除阴性样本；针对真机野图暴露的 3 处边界落地加固（`OppoOLiveJpegStrategy` 严格 `OpCamera:` 守卫防误收一加 GCam、`VivoSingleJpegStrategy` 增补 `VCamera:` 与 16KB 尾探、`HuaweiHonorLiveFooterStrategy` 支持 60/40/20/80B + ±64B `ftyp` 偏移校准、`Mp4BoxValidator` 16KB `uuid` 上限与双流第二 `ftyp` 止步守卫）；57/57 双路径单元测试与 24/24 新增野图模拟器实测全通过（61/61 单元测试 PASS） |
| 1.7.2 | **RAW 全格式完整 EXIF 展示 + 根治 RAW-to-RAW 翻页卡顿（`versionCode = 23`，同签名覆盖升级）**：新增纯 Kotlin 流式 `RawExifParser`（仅读数 KB，覆盖 Canon CR3 `CMT1/CMT2/CMT4`、Fuji RAF 内嵌 JPEG、DNG/CR2/NEF/ARW/PEF、Olympus ORF `IIRO`/`IIRS` 与 Panasonic RW2 `IIU\0`），补齐 `0x9004 DateTimeDigitized` 兜底、品牌首词去重（`NIKON D3200`）与 `曝光补偿`/`白平衡`/`测光模式`/`闪光灯` 完整拍摄分区，9/9 RAW 格式在 `MetadataSheet` 13–49ms 呈现完整 EXIF；新增 `RawStreamDecoder`（16KB 分类零整文件入堆、O(1) 结构化内嵌预览直读拒 `SOF3`、DNG 原生 FD 流式解码、`<=1600px` 智能首帧预览与放大 `>1.8×` 无损升格、独立低优单线程 `rawDispatcher` + `DecodeCache` 去重 + 滑动期间严格门控与 DNG 80ms 防抖），2 核低配模拟器 14 张 10–22.6MB RAW 实测正常翻页掉帧 `15.78%→10.58%（−33%）`/`gpu_p99 4950→25ms（−99.5%）`、快速连滑 `12.20%→5.30%（−57%）`/`missed_vsync 6→0`、翻页内存 PSS `−48MB（199MB）`、单张提速 `2.7×–23×`，64/64 单元测试 + 9 截图全项 PASS |
| 1.7.3 | **新增设置开关「视频后台与息屏继续播放」并覆盖全视频管线（`versionCode = 24`，同签名覆盖升级）**：在设置「查看器」卡片新增**「视频后台与息屏继续播放」**（`background_video_play`，默认关，重启持久化），新增 Android 14/15 `mediaPlayback` 前台服务 `VideoBackgroundService`（静音低优通知含点击返回与暂停/停止控制，仅在开启且播放中入后台/息屏时启动，返回前台/暂停/结束/退出立即停止）及 `PlayerBackgroundLogic` 策略与动态 `C.WAKE_MODE_LOCAL`；切后台/息屏期间对 `SurfaceView`/`TextureView`/`DolbyVisionTextureView` 全管线优雅 `clearVideoSurface()` 防解码器死等并在切回/亮屏瞬复同步画面。模拟器实测开关关闭保持默认暂停，开启后 H.264 MP4、HEVC MKV、杜比视界 Profile 5 均在切 Home 与息屏（`Asleep`）持续推进并无偏色复画，Back 退出彻底清理，70/70 单元测试 + 6 截图全项 PASS |
| 2.0.0 | **旗舰大版本架构重构：APK 极致瘦身 −57.3%（`14.90 MiB` / 下载 `6.82 MiB`）+ 100% 16KB 页对齐（Android 10–17 全兼容）+ 全栈性能优化与 2.0 Baseline Profile（`versionCode = 25`，`targetSdk = 35` 不变，同签名覆盖升级）**：彻底移除 `avif-coder`（−8.97 MiB）、4KB `jxl-coder`（−4.70 MiB + 彻底告别 `libc++_shared.so`）、`libass.so`（−2.58 MiB）、`mil.nga:tiff`、`media3-ui`（自研 `VideoSurfaceContainer` + Compose 字幕）、`material-icons-extended`（`@Immutable AppIcons`）、`androidx.recyclerview` 与 `OkHttp`（迁移纯离线 **Coil 3.0.4**）；自建 16KB 纯解码器 `libjxljni.so`（1.22 MiB）、`libhdrjni`+`libdav1d` 全 AVIF 通道、`-Os` 精简 FFmpeg `n9.0.1` 与 `-Oz` 重编 `librawjni.so`（−170KB + 修复 `com_agallary` JNI 前缀），13 个 `arm64-v8a` `.so` 总计仅 `9.57 MiB`（较 1.7.3 `−67.0%`，`check_16kb.py` **BAD 0/13**）；启用 `R8 fullMode` + `-repackageclasses ''` + `compose_compiler_config.conf`（不稳定命名 Composable `61/133→14/133`，数据类 0 unstable）；模块化拆分 `MediaGrid.kt` 与 `Thumbnails.kt`、新增 `ThumbPyrStore` 线程局部零 LOS 缓冲与 `failedVideoUris` 坏视频缩略图负缓存；补齐 Android 10–17 适配（API 35 边到边守卫、API 36+ `sw>=600dp` 宽屏居中布局与方向守卫、去除隐藏 `SystemProperties` 反射）；重采 **31,891 条** 2.0 Baseline Profile；2 核低端模拟器 `speed-profile` 全面领先 1.7.3：冷启动 `1052→680ms（−35.4%）`、时间轴 `13.53%→6.26%（−53.7%）`、Tab/设置 `16.60%→12.19%`、查看器 `9.30%→7.57%`、RAW 正常翻页 `10.58%→7.37%`、RAW 快滑 `5.30%→4.33%（PSS 173.8MB）`，78/78 单元测试 + 全格式/全视频实测 PASS |
| 2.1.0 | **电影级音频全识别与内嵌 FFmpeg 软解 + 360° 球面全景照片查看 + 10 国语言与阿拉伯语 RTL 完整国际化（`versionCode = 26`，`targetSdk = 35` 不变，同签名覆盖升级）**：根治电影音频显示 `unknown`（`MediaProbe` 深度探测 MP4 `stsd` FourCC/`dec3` Atmos 与 MKV EBML `CodecID` + `PlayerScreen` `onTracksChanged` 实时音轨合并 + 统一 `MediaCapability.codecLabel`），重编 16KB `-Os` FFmpeg 并补齐 `nextlib` 映射新增 `mp1`/`mp2`/`pcm_bluray`/`aac_latm`/`wmalossless`（完整覆盖 AC-3/E-AC-3/Atmos/TrueHD/MLP/DTS/DTS-HD/DTS:X/ALAC/FLAC/Opus/Vorbis/MP1-3/AAC/PCM/WMA，模拟器 6/6 真实电影音轨含 `ffmpegLavc63.1.101-eac3` 全通）；新增流式 `PanoramaProbe`（GPano XMP 属性与子元素双语法）+ 零依赖 OpenGL ES 2.0 `Panorama360View`（360° 拖转惯性、FOV `35°–110°` 捏合缩放、双击复位、可选陀螺仪体感、`RENDERMODE_WHEN_DIRTY`）+ 顶栏 `360°`/`陀螺仪` 胶囊与全景元数据（4K/8K 实测全通）；新增 10 国语言自由切换（跟随系统 + 中/英/法/俄/西/阿/德/日/韩/葡，451 键 × 10 = 4,510 条文案）+ 阿拉伯语 RTL 镜像 + 本地化 `DateTimeFormatter` 时间轴日期头与 `MetaLabels` 图片元数据（零中文残留），正式包 `15.23 MiB`（下载 `6.93 MiB`，16KB `BAD 0/13`），86/86 单元测试 + 13 张真机截图全项 PASS |
| 2.2.0 | **全格式视频旋转双层丝滑动画 + 非 HDR/LCD 屏 BT.2390 自适应 HDR 色调映射 + 原生 JPEG XR 全格式支持 + 全格式系统「打开方式」零劫持注册（`versionCode = 27`，`targetSdk = 35` 不变，同签名覆盖升级）**：全视频管线（SDR `TextureView` / HDR `SurfaceView` / DV5 `DolbyVisionTextureView`）升级 `ROTATION_ANIMATION_ROTATE` + `captureFrameSnapshot()` 320ms `Motion.smooth` 旋转弧过渡与 60/120fps 画面内 90° 平滑旋转（100% 保持 1.7.0 非旋转态零抽动、修复暂停/播完 `TextureView.invalidate()` 与 `LocaleHelper` 固化 `Configuration` 锁死横屏按钮、7 条旋转文案同步 10 国语言）；新增 `DisplayHdrCapability` 实时探测 `display.isHdr` + API 34+ `hdrSdrRatio > 1.08f` 消除 LCD 屏 `COLOR_MODE_HDR` 压暗，新增共享 C++ `hdr_tonemap.h` 与预计算 LUT `HdrToneMapper.FastSdrLut`（ITU-R BT.2390 Hermite EETF 203 nits + HLG `γ=1.2` OOTF + BT.2020→P3/sRGB 色域映射，HEIC HDR 映射提速 5.8× 至 940ms）彻底根治关 HDR 发灰；基于 BSD-2-Clause `jxrlib` 自建 16KB 对齐纯解码器 `libjxrjni.so`（`arm64-v8a` `402.6 KiB`，零 `libc++_shared.so`）覆盖 `.jxr/.wdp/.hdp` 8-bit SDR/Alpha/CMYK/16-bit 及 Windows/Xbox/NVIDIA scRGB HDR 并完成 10 点全链路集成（6/6 微软 WIC 样张全通）；`AndroidManifest.xml` 补齐 5 组严格白名单 Intent Filter（17/17 MIME + 26/26 `octet-stream` 扩展名命中，9/9 `.pdf/.zip/.apk/.txt/.docx` 零劫持）与 `GalleryViewModel.itemForUri` IO 线程 3 层魔数分派；正式包 `15.69 MiB`（下载 `7.11 MiB`，16KB **`BAD 0/14`**，0 网络权限），95/95 单元测试 + 12 张真机截图全线 PASS |
| 2.2.1–2.2.5 | **AVIF/HDR 色彩与极限提速 + 缩略图持久化系列迭代（`versionCode 28–32`）**：2.2.1 修复仅含 ICC 无 `nclx` AVIF 发绿；2.2.2 将缩略图 `thumbs_v3`/`thumbs_v2` 永久迁至 `noBackupFilesDir` 消除升级丢失；2.2.3 升级目标色域 MaxRGB BT.2390 消除高亮饱和 HDR 漂白；2.2.4 落地 `FastHdrToSdrLut` + 8 核并行 + 原生 Grid 解码，50MP/12.6MP HDR AVIF 提速 17.4×–19.0×；2.2.5 落地 ARM64 NEON Q13/Q14 整数核、修复 10-bit SDR AVIF 四重误判与 AVIF ±1 相邻预热 |
| 2.2.6 | **放大态毛玻璃保持 + 真高像素 RAW/DNG 全解 + 安卓真机 HDR 高亮度激发修复 + 设置页一键清除所有缩略图（`versionCode = 33`，`targetSdk = 35` 不变，同签名覆盖升级）**：移除 `ViewerScreen` 瓦片缩放卸载 `HazeSource` 的 `tiledTransforming` 并新增 `LocalGlassHeavySource`（手势期 `inputScale=0.20f` 不失真）与 `ZoomableImage` 连续动画态保持 + 门控 `graphicsLayer`；`RawStreamDecoder` 新增 O(1) TIFF SubIFD 传感器尺寸探测（首帧 `2560px`、`fullResolution` 解除 `3200px` 截断、放大 `>1.35×` 升格修复 `LaunchedEffect` 协程自杀），重编 16KB `librawjni.so`（解除 `half_size=1`、新增 `nativeDecodeToBitmap` 零 Java 堆双数组 OOM、补链 `-lz -Wl,--no-undefined` 解决 `uncompress` 加载失败）；重构 `DisplayHdrCapability` 打破 Android 14–17 空闲 `hdrSdrRatio=1.0f` HDR 激发死锁、`AvViewerHost` 单一权威写 `colorMode`/`desiredHdrHeadroom`、真 HDR 跳 8-bit 瓦片覆盖、新增 PNG `cICP` PQ/HLG 识别并保留 10-bit SDR AVIF 防误报；设置页新增带实时大小/项数与危险二次确认的「清空所有缩略图」（`ThumbPyrStore` 原子重命名 + Coil `diskCache.clear()` + `cacheEpoch++` 无空白重建）；正式包 `15.66 MiB`（下载 `7.17 MiB`，16KB **`BAD 0/14`**，0 网络权限），108/108 单元测试 + 10 张实机截图 100% PASS |
| 2.3.0 | **全功能内置专业图片编辑器 + 零转圈模糊→清晰看图 & JPG 极限提速 + 时间轴零空白自愈与 8–10 万+ 大库缩略图 32 GiB 持久存储 + 媒体库全面重构（`versionCode = 34`，`targetSdk = 35` 不变，同签名覆盖升级）**：新增内置非破坏性图片编辑器 `com.agallary.editor.*`（11 大工具组：色彩 11 项 + 自动色阶/对比度、RGB/R/G/B 样条曲线 + 实时直方图、色阶、10 预设 + 9 空间/艺术特效、裁剪/拉直/旋转/镜像、4 角 `setPolyToPoly` 透视校正、调整尺寸、画笔/橡皮/仿制图章/局部马赛克与模糊、文字/6 形状/水印可拖拽缩放旋转叠加层、4 风格边框、EXIF 保留/清空/编辑 + 去 GPS，40 步 Undo/Redo + 长按对比 + 零依赖 16KB `AvifEncoder` 支持 AVIF/JPEG/PNG/WebP 导出与格式对齐覆写防护）；移除查看器居中转圈 loading 与文字提示，首帧缩略图柔和模糊→高清主图丝滑淡入，`FastImageDecoder` 新增零分配 64KB JPEG 头部扫描与 SDR JPG 原生 `BitmapFactory` 极速通道（跳过 `RGBA_F16` 与冗余 `ExifInterface`），放大 `>1.35×` 接管瓦片并预热 `±1` 相邻图；修复 `AgallaryApp.onTrimMemory` 误清息屏缓存、`GridThumbBatchLoader` 落地在飞请求合并 + 绘制期缺失自愈泵 + 瞬时失败 45s TTL + `ON_RESUME`/退查看器自动补图，预生成缩略图升级三档精简金字塔（`512/256/96`）+ 全 6 档无锁查重跳过 + 闭环 `PrebuildCpuPacer`，并**彻底根治 8 万+ 照片库仅存 ~15,951 项 / 1.67 GB Bug**（`computeMaxBytes` 合并可用+已占空间消重启收缩棘轮、最高 75% / 硬上限 **32 GiB** 防溢出、预生成会话锁禁边写边删、`<512 MiB`/`ENOSPC` 显式中止保成果）；媒体库重构为统一视图流（2–4 列双指切列、书签置顶、长按多选与**防循环嵌套组合**、批量删除/解散/隐藏/书签/分享 ≤500 项，库内升级 3–12 列 + 快速滚动条）；10 国语言扩展至 **617 键 × 10 = 6,170 条**；正式包 **`16.06 MiB`**（16KB **`BAD 0/14`**，v2 签名），**18 组 152 条纯 JVM 单元测试 100% PASS** |

## 1.5 页面清单与文字原型

截图见 README（`docs/images/`）和〔11-final〕的 `shots/ui/`。

### 1.5.1 首页「时间轴」

- **顶栏**：大标题「时间轴」+ 副标题「12,045 项」（当前可见总数）；右侧依次为「最近打开」（仅开启「记录打开历史」时显示）、搜索、更多（最近删除 / 设置 / 刷新媒体库；不含「隐藏相册」，二级菜单通过同窗口 `GlassMenuHost` 与顶栏毛玻璃背景一致）。
- **内容**：移除旧版顶部筛选胶囊，界面更简洁；默认按天混排照片、视频与音频（音频格显示居中音符符号与文件名/时长），可在设置「网格 → 时间轴显示音频」（默认开）控制是否在时间轴显示音频（关掉后仅从时间轴隐藏，底部「音频」页签仍完整展示）；3–8 列方形格子，内容从通透毛玻璃栏位下面经过。
- **快速滚动条**：默认与手指滑动照片列表时仅留拇指滑块（隐藏轨道）；触屏拖动滑块时淡入轨道与左侧通过 `GlassScrubOverlay` 渲染的**真实毛玻璃年月气泡**（「2026年10月」），松手后收起轨道；年份分割线为透明（无红色横线）。
- **底部**：三项悬浮毛玻璃导航胶囊「**时间轴 / 媒体库 / 音频**」（移除独立文件夹 Dock；选中项有弹簧滑动指示块）；纯色风格是 M3 NavigationBar。
- **交互**：单击进查看器/播放器；长按进多选（支持分享、加入媒体库、书签、加密隐藏、删除）；双指捏合改列数（`zoom > 1.25` 减一列、`< 0.8` 加一列，范围 3–8）。
- **空态 / 部分授权**：无媒体时显示空态与刷新；只授权了部分照片时顶部横幅提示。

### 1.5.2 多选

- 顶栏变成「取消 / 已选择 N 项 / 全选」，「已选择」的数字纵向滚动切换；勾选圆点在格子**左上角**（避开右侧滚动条）。
- 底部 `GlassActionBar`：时间轴/音频为 分享、加入媒体库、书签、隐藏、删除（删除为错误色）；自建媒体库详情是 移出/分享/加入媒体库/设为封面；文件夹和搜索是 分享/加入媒体库/删除；回收站是 恢复、永久删除；隐藏媒体是 取消隐藏。
- 返回键先退出多选（时间轴、隐藏媒体、回收站、扫描补充都有 BackHandler）。全选从索引取全部可见项（`[Select] 全选 12000 项`，〔2-fix1〕）。

### 1.5.3 媒体库（自建媒体库 / 书签 / 文件夹媒体库）

- 顶栏大标题「媒体库」（副标题「N 个自建 · M 个文件夹」）；**连续点击顶部「媒体库」大字 5 下（1.5 s 窗口）进入「隐藏媒体」**。
- 第一段置顶「自建媒体库」：首位为系统「书签」媒体库（实时读取 `BookmarkStore`，汇聚所有已加书签的图片/视频/音频），后接用户自建媒体库卡片（图片/视频/音频均可加入，纯音频封面显示居中音符占位）与「新建媒体库」。
- 第二段「文件夹媒体库」：包含图片/视频/音频文件夹，标题栏右侧提供**网格视图 / 列表视图**两个切换按钮（持久化 `folder_view_list`）；点进去是同一套索引分页网格。

### 1.5.4 查看器（移植自 AvifViewer）

- **顶栏**：返回、文件名；左上角仅按需显示 **`HDR`** 徽标（HDR 图片）与可点击 **`动图`** 玻璃胶囊（1.6.1 新增，所有动图与 JPG 实况显示，点击切换实时帧率与码率 HUD，移除三点菜单对应开关及旧硬件/软件/切块解码徽标）；右上角含旋转 90°（1.6.1 连续拟合旋转动画）、删除（在最近删除内打开时走永久删除）、更多（`GlassOverlayContainer` 实时毛玻璃三点菜单，1.6.1 修复首次打开展开动画：加入媒体库、另存为、重命名、复制图片、复制文件路径、重新解码；不含解码速度、动图信息开关、「隐藏」与「用其他应用打开」）。
- **底部程序坞**：分享、**书签按钮**（已书签金色高亮）、**详细信息（更多信息）**（含准确格式、`解码方式`、`解码耗时`、简洁统一 `解码说明`、色域/位深/HDR 详情、EXIF **「焦段」**等；1.6.1 彻底移除「显示分辨率」与位置「来源」提示）；实况/动图多一个播放/暂停按钮（JXL / WebP / GIF 动图播完自动复原为播放三角图标）。
- **手势**：未放大（`scale <= 1.02f`）时**全屏任意位置左右滑动**切换下一项/上一项（支持跨图片/视频/音频无缝切换）；放大后单指平移并在推到边缘继续横滑时翻页；双指缩放、双击放大/还原、单击显隐控件。

### 1.5.5 播放器（视频/音频）

- 画面（毛玻璃启用时 `TextureView`、纯色/非模糊模式自动切换硬件零拷贝 `SurfaceView`、杜比视界 Profile 5 使用 `DolbyVisionTextureView`）/ 音频氛围光晕居中音符页 + **底部悬浮圆角光学毛玻璃胶囊 Dock**（进度条、播放/暂停、快退/快进 10 秒、锁定交互、旋转、倍速，视频画面与音频背景光晕在其下方实时模糊）；右上角含分享、**书签按钮**（支持视频与音频）、媒体信息（视频支持展示「拍摄机型」）、实时毛玻璃更多菜单（加入媒体库、隐藏、音轨、字幕、睡眠定时、调试实时码率 HUD 等）。
- **锁屏自动沉浸与真全机横屏（1.6.0）**：点击锁定后经 `PlayerLockLogic` 状态机全沉浸隐藏系统栏与控件，解锁胶囊 2.5s 自动隐藏呈现 100% 无遮挡视频画面，轻触屏幕唤出/再次轻触或 2.5s 自动复隐；旋转按钮改为调用真实 `Activity.requestedOrientation`（`SENSOR_LANDSCAPE ↔ PORTRAIT`）并退出自动恢复基线方向，杜比视界 Profile 5 `0°/90°` 均保持准确色域与非拉伸比例，横屏三点菜单自动预留 88dp 避让底栏且 `MediaInfoSheet` 居中对齐。

### 1.5.6 设置

分组顺序：**外观**（预览卡、1.6.1 三选一风格 **毛玻璃 / 透明 / 纯色**——旧「降低特效」迁移为「透明」并彻底删除省电模式自动降级、主题 跟随系统/浅色/深色、**语言** [2.1.0 新增：毛玻璃 10 国语言选择器含跟随系统，立即切换并支持阿拉伯语 RTL]）→ **网格**（每行显示 3–12、副标题精简为 `9 - 12列按月分组`、**时间轴显示音频**（默认开，实时生效，无多余副标题）、时间流显示视频、最新优先）→ **缩略图与缓存**（一键生成全部缩略图、清理缓存）→ **查看器**（图片解码、视频解码、屏幕方向、HDR 显示、全分辨率解码、**实况照片循环播放**（默认关）、记住视频播放位置、**视频后台与息屏继续播放**（1.7.3 新增，默认关）、启用书签、记录打开历史）→ **媒体索引**（直接展示**「立即重新扫描」**与**「查看扫描补充」**，**排除文件夹**列表与目录选择弹窗全局作用于 MediaStore 与全盘扫描并即时生效）→ **诊断与日志**（统一「调试日志」开关——1.6.1 关闭时平滑折叠隐藏导出行、开启时平滑展开「导出运行日志」一键保存/分享，合并 `prebuild_diag.log` 与 `agallary.log`）→ **关于**。已移除原「隐私 / 隐藏相册 PIN」分区与「权限」说明分区。

> 注意：「时间流显示视频」「最新优先」目前只写入 DataStore，没有任何查询读取（见 §15）。

### 1.5.7 最近删除 / 隐藏媒体 / 最近打开 / 扫描补充

- 最近删除：`TrashScreen` 订阅 `trashRefreshTick`（覆盖 `ContentObserver`、回前台 `ON_RESUME`、进入页面、永久删除/恢复完成与查看器单张删除返回 5 类时机），配合 `MediaStoreRepo` 60 秒内存墓碑与 `isTrashFileAlive()` 幽灵行过滤，自动同步系统外部彻底删除并杜绝二次永久删除后残留或报「找不到文件」；多选底栏仅保留「**恢复**」「**永久删除**」（无分享/收藏）；从回收站打开查看器/播放器亦移除分享与书签，替换为「**恢复**」图标（点击走 `createTrashRequest(..., false)` 恢复回时间轴）。
- 隐藏媒体：仅通过「媒体库」页顶部大字 5 连击进入；首次进入设置 4–6 位 PIN；**入口解锁采用伪装诱饵模式（`HiddenAccessMode`：`LOCKED` / `REAL` / `DECOY`）**：输入错误 PIN 时零报错、零倒计时，静默进入伪装「隐藏媒体」页并仅在中央显示一行小字「**暂无隐藏媒体**」（无「修改 PIN」、不解密任何真实数据），返回即重锁；输入正确 PIN 解锁真实加密库，采用 PIN 派生密钥 + `AES/CTR/NoPadding` 流加密同时加密文件内容与文件名存入 `filesDir/vault/` 并删除原公共文件；解锁后快速流式解密到 `cacheDir/vault_tmp/` 供查看/播放（不写入打开历史，切换/退出/后台 >30 s 清空临时文件并清零内存密钥）；隐藏媒体多选底栏及隐藏照片/视频/音频查看播放界面均隐藏分享/书签并提供「**恢复**」图标一键解密恢复回原公共目录；页内「修改 PIN」仍严格校验旧 PIN。
- 最近打开：开启「记录打开历史」后主页右上角搜索旁显示时钟图标，点击查看按时间倒序的最近打开列表，支持点开、单条移除与清空。
- 扫描补充：列全盘扫描发现、MediaStore 未收录的图片/视频/音频（自动跳过 `.` 开头隐藏文件/目录及排除文件夹）。

## 1.6 权限清单

| 权限 | 用途 | 是否必需 | 说明 |
| --- | --- | --- | --- |
| `READ_MEDIA_IMAGES` / `READ_MEDIA_VIDEO`（33+） | 读图片/视频 | 是 | 任一读媒体权限为真即视为可用（`Permissions.granted`） |
| `READ_MEDIA_AUDIO`（33+） | 音频页 | 否 | |
| `READ_MEDIA_VISUAL_USER_SELECTED`（34+） | 部分授权 | 否 | `Permissions.partial()` 判断，首页横幅提示；部分授权时同步不跳过 id 对账 |
| `READ_EXTERNAL_STORAGE`（maxSdk 32） | 旧版权限 | 是（旧系统） | |
| `WRITE_EXTERNAL_STORAGE`（maxSdk 29） | Android 10 删除 | 否 | 配合 `requestLegacyExternalStorage`；不参与 `granted()` 判定 |
| `ACCESS_MEDIA_LOCATION` | 信息面板的 GPS | 否 | 与读媒体权限同一流程申请；有它时 `setRequireOriginal` 读原件 |
| `MANAGE_EXTERNAL_STORAGE` | 全盘扫描 | 否（按需引导） | 用户点击「立即重新扫描」时引导授权 |
| `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_MEDIA_PLAYBACK` / `POST_NOTIFICATIONS` / `WAKE_LOCK` | 视频后台与息屏继续播放（1.7.3） | 否（默认关） | 仅在开启「视频后台与息屏继续播放」且播放中退入后台/息屏时激活 `VideoBackgroundService` 与 `C.WAKE_MODE_LOCAL` |

已移除：`USE_BIOMETRIC`（生物识别解锁删掉了）、`INTERNET` / `ACCESS_NETWORK_STATE`（Media3 等依赖可能带入的联网权限，`tools:node="remove"`）。`android:allowBackup="false"`，`dataExtractionRules` 对云备份和设备迁移都排除全部数据：索引、相簿、隐藏表里存的是 MediaStore `_id`，换设备后会指向别的照片。

## 1.7 可度量的验收标准

全部是 x86_64 模拟器（API 34，`-gpu host`，12,000 张合成库）上的 benchmark 包数据；1.4.0 **没有真机数据**。

| 指标 | 门槛 | 现状（1.4.0 / f91f603） |
| --- | --- | --- |
| 冷启动不查 MediaStore | 冷启动日志 `[MediaStore] page loaded` = 0 行，`cold layout from DB` 先于任何 MediaStore 查询 | 满足〔2-fix1〕〔11-final〕1a |
| 冷启动首屏内容（`first content frame`，相对进程启动） | ≤ 1.5 s | 中位 1337 ms（7 次，verify 态）〔10-optimise〕Cold v2 |
| `am start -W` TotalTime | 不回退 | 中位 664 ms〔10-optimise〕Cold v2 |
| 甩动（verify 态） | janky ≤ 6%、p90 ≤ 40 ms、p99 ≤ 60 ms、slow UI ≤ 30（〔4-profile〕§5 提出） | 2.45% / 31.8 / 45.0 / 9.8（n=4）〔11-final〕3a |
| 甩动（fresh/speed-profile 态） | janky ≤ 对照 + 1.5 点、p90 ≤ 对照 + 8 ms、p99 ≤ 对照 + 12 ms、帧数 ≥ 600 | speed-profile 1.86% / 27.0 / 33.3，对照 0.60%〔11-final〕3b |
| 视觉/功能改动的回归门槛 | 交替 A/B 配对差：janky ≤ +1.5 点、p90 ≤ +5 ms（verify 态） | 7-glass +0.19 / +2.0，8-polish +0.97 / +3.0 |
| 查看器「打开 B 显示 B」 | 连续 4 次不同打开（时间流 + 文件夹）都显示点中的那张 | 满足〔11-final〕2a/2b |
| 甩动后无卡住的空白格 | 停下后所有格子都有缩略图 | 满足〔11-final〕3c |
| 崩溃 / ANR | 0 | 0〔11-final〕7 |

---

# 2. 架构

## 2.1 分层

```
┌──────────────────────────────────────────────────────────────────────┐
│ UI 层  Compose                                                        │
│  MainActivity → AgallaryTheme（风格/明暗/模糊开关、弹窗根模糊）→ GalleryRoot │
│  AppShell：路由栈 + 首页常驻 + 第一层（详情页）+ 第二层（查看器）            │
│  screens/*：时间流/相簿/文件夹/音频/搜索/设置/回收站/隐藏/扫描补充          │
│  components/MediaGrid：TimelineGrid（索引版面）/ MediaGrid（兜底）         │
│  components/GlassBars、Dialogs；theme/Glass、Motion、Theme               │
│  av/ui/ViewerScreen · PlayerScreen（移植自 AvifViewer）                  │
├──────────────────────────────────────────────────────────────────────┤
│ 状态层  GalleryViewModel（单 Activity 单 VM）                            │
│  timelineState（Loading/NoIndex/Ready(TimelineLayout)）、timeline 分页流  │
│  prefs、albums、folders、scan；同步调度、隐藏/收藏/相簿/删除/PIN            │
├──────────────────────────────────────────────────────────────────────┤
│ 数据层                                                                │
│  TimelineIndexStore（timeline_index.db）← MediaSync ← MediaStoreRepo     │
│  AlbumStore（agallary.db）· LocalIndexStore（local_index.db）· SettingsStore │
│  分页源：IndexedTimeline/IndexedFolder/MediaPaging(keyset)/Album/InMemory │
├──────────────────────────────────────────────────────────────────────┤
│ 缩略图 / 解码层                                                         │
│  Coil ImageLoader + ThumbnailFetcher（系统缩略图 → 平台解码 → 采样 → 抽帧） │
│  ImageRouter → 平台 ImageDecoder / AvifDecoder / HeicDecoder / JXL /     │
│                Tiff / Raw / SVG；BitmapBudget · NativePolicy · DecodeCache │
├──────────────────────────────────────────────────────────────────────┤
│ 系统  MediaStore / MediaProvider 缩略图 / MediaCodec / ExoPlayer / FileProvider │
└──────────────────────────────────────────────────────────────────────┘
```

## 2.2 关键类职责

| 类 | 职责 | 不该做什么 |
| --- | --- | --- |
| `AgallaryApp` / `AppContainer` | 手写依赖容器（不用 Hilt/Koin）；日志初始化；Coil 装配；**冷启动在 IO 线程预读索引版面**（`earlyLayout`） | 不做 MediaStore 查询 |
| `MainActivity` | edge-to-edge；外部 VIEW/SEND；前后台状态交给 VM；首个重量级组合最多等版面 150 ms | 不持有业务状态 |
| `GalleryViewModel` | 唯一状态源：版面状态、分页流、同步调度（启动/观察者/回前台/刷新）、相簿/隐藏/收藏/删除/PIN | 不做解码、不直接操作 Cursor |
| `TimelineIndexStore` | `timeline_index.db`：时间流行、按天直方图、文件夹聚合、位置查询、meta；所有写走 `write {}`（提交后 `version+1`） | 不查 MediaStore |
| `MediaSync` | MediaStore → 索引的后台同步：FULL / DELTA / id 对账 / API 29 签名；隐藏标记落库；全部串行（Mutex） | 不碰 UI，结果 `changed=false` 时界面什么都不做 |
| `MediaStoreRepo` | 所有 MediaStore 读写：投影、可见性、keyset 分页（兜底/搜索/音频/回收站）、同步用的流式读取、收藏、删除 | 不感知 UI 语义 |
| `IndexedTimelinePagingSource` / `TimelineLayout` | 时间流按位置分页（placeholder + jumping）；按天直方图推出组头/格子/年份刻度 | |
| `AlbumStore` | `agallary.db`：相簿、相簿项、隐藏项、API 29 本地收藏；SQL 里排除隐藏项 | 不查 MediaStore 内容 |
| `LocalIndexStore` / `FullScanner` | 全盘扫描与 `local_index.db` | 不写文件、不写 MediaStore |
| `SettingsStore`（两份） | `agallary_settings`（界面）/ `viewer_settings`（查看器） | 不存大对象 |
| `ThumbnailFetcher` | Coil 的 MediaStore 缩略图取图器：档位、取消、系统缩略图、兜底解码、兜底档持久缓存 | 不做全尺寸解码 |
| `MediaGrid.kt` | `TimelineGrid`、`MediaGrid`、`MediaCell`、`FastScroller`、`rememberCellThumb` | 不查数据 |
| `AppShell.kt` | 路由栈、两层 `AnimatedContent`、分享/删除/收藏确认、隐藏相册解锁状态与重新上锁 | 不做业务 |
| `Glass.kt` / `Motion.kt` / `Theme.kt` | 设计令牌、`glassSurface`、`GlassScaffold`、动效令牌、配色 | |
| `AvViewerHost` / `IndexedViewerHost` | 把 `MediaItem` 交给 AvifViewer 的查看器/播放器；边缘滑动翻页；时间流按位置翻页 | |

## 2.3 线程模型

| 工作 | 线程 / 调度器 | 说明 |
| --- | --- | --- |
| 组合 / 布局 / 绘制 | 主线程 | 禁止 IO；滚动热路径上的状态只在绘制阶段读 |
| 位图上传、Haze 模糊 | RenderThread | 缩略图在 IO 线程上先 `prepareToDraw()` |
| 索引读写、MediaStore 查询、相簿库 | `Dispatchers.IO` | 分页源 `load()`、`earlyLayout`、所有 Store 方法 |
| `MediaSync` | `Dispatchers.IO` + `Mutex` | 同步、隐藏标记、本地补充项替换全部串行 |
| 缩略图取图（Coil fetcher） | `Dispatchers.IO.limitedParallelism(6)` | 6 个缩略图线程 |
| 网格缩略图的 Coil 拦截器链 | `Dispatchers.Default`（`GridThumbLoader`） | 默认的 Main.immediate 在甩动时占主线程样本 7.8%〔4-profile〕§2 |
| 相簿/文件夹封面 `AsyncImage` | 全局 loader（Main.immediate） | 保留同步命中内存缓存、首帧即出图 |
| 持久缩略图写盘 | `ThumbDiskWriter` 单线程，最低优先级，队列 48，满了丢弃 | 写盘不占加载时间 |
| 缩略图统计 | `ThumbStats` 单线程（仅 debug + 日志开） | 主线程只做原子操作 |
| 文件日志 | `AppLog-writer` 单线程，最低优先级，按需刷写 | release 默认不写 |
| 查看器解码 | `Dispatchers.Default`（`ImageRouter`），读文件在 IO | HEIF 序列 / JXL 动画各有一个 HandlerThread |
| ContentObserver 回调 | 主线程 Handler → `viewModelScope` 合并 1.5 s 后发起同步 | 后台时只记一笔 |

## 2.4 启动时序（实测）

```
进程启动
Application.onCreate
  ├─ AppLog.enabled = BuildConfig.LOG_DEFAULT；挂文件日志
  ├─ AppContainer：AlbumStore / MediaStoreRepo / TimelineIndexStore / SettingsStore
  │    └─ earlyLayout = async(IO) { TimelineLayout.from(index) }   ← 读按天直方图，db 15–59 ms
  ├─ 「调试日志」设置从这里开始生效
  └─ Coil：IO 并发 6、内存 25%、磁盘 cacheDir/thumbs_v1 512MB；后台线程预热磁盘 journal
MainActivity.onCreate
  ├─ openIncoming(intent)（仅 savedInstanceState == null）
  └─ setContent：等 DataStore 首值 + 版面（最多 150 ms）→ AgallaryTheme → GalleryRoot
GalleryViewModel.init
  ├─ await earlyLayout → TimelineState.Ready（无索引则 NoIndex，走 MediaStore keyset 兜底）
  │    日志 `[Index] cold layout from DB … (进程启动后 +N ms，尚未查询 MediaStore)`
  ├─ 读隐藏集合与本地收藏 → 等 DataStore 首值 → ready = true
  ├─ requestSync("startup")：等首屏内容上屏（最多 2 s）→ MediaSync（代号未变跳过对账）
  └─ reloadAlbums()；注册 ContentObserver
TimelineScreen
  └─ 第一页数据到位后的第一帧 → `[Index] first content frame +N ms` → vm.onFirstContentFrame()
```

| 测点 | benchmark（R8，verify 态） | debug（可调试、无 R8） |
| --- | --- | --- |
| `am start -W` TotalTime | 中位 664 ms（7 次）〔10-optimise〕Cold v2 | 2791 ms（`11-final/logs/issue1-amstart.txt`） |
| 版面就绪（cold layout，相对进程启动） | +631 ms（重装后首启，〔11-final〕N1）；读库本身 15–59 ms〔2-fix1〕(b) | +1179 ms，读库 36 ms（`11-final/logs/issue1-cold.txt`） |
| 首屏内容（first content frame） | 中位 1337 ms〔10-optimise〕Cold v2；重装后首启 +1211 ms〔11-final〕N1 | +4904 ms（同上日志） |
| 启动同步（NOOP） | 中位 42 ms〔10-optimise〕Cold v2 | 25 ms（同上日志） |
| 首次安装全量建索引（12,000 行） | 1842 ms〔2-fix1〕(a) | 7330 ms〔2-fix1〕(a) |

**为什么同步要等首屏**：有索引时首屏已经从索引画出来了，同步（MediaStore 查询 + 对账）晚一点跑，不和首帧抢 4 个 vCPU。这一改动（加上版面预读）让首屏内容在 verify 态提前 109 ms（5/5 对）、启动同步缩短 48 ms（7/7 对）〔10-optimise〕Cold v1。首次安装（NoIndex）要靠同步建索引，不等。

## 2.5 导航与状态保持

- 自定义路由栈 `mutableStateListOf<Route>`，不用 Navigation-Compose（需要「首页常驻」「查看器盖在任意页上」这种非常规行为）。
- `Route`：`Home`、`AlbumDetail(id,name)`、`FolderDetail(bucketId,name)`、`Viewer(items, index, albumId?, hidden, navToken, timelinePosition?)`、`Search`、`Settings`、`Trash`、`Hidden`、`ScanExtras`。
- **三层画面**（`AppShell`）：
  1. **首页** `HomeScaffold` 始终组合（返回不重建、位置/分页/缩略图都在）；
  2. **第一层（详情页）**：`AnimatedContent(targetState = baseRoute)`，压栈用共享轴进入、出栈时离开的页画在上面（`targetContentZIndex = -1`），详情页上再开详情页时下面那页 `KeepUntilTransitionsFinished`；
  3. **第二层（查看器）**：`AnimatedContent(targetState = viewerRoute, contentKey = navToken)`。查看器盖在搜索/隐藏相册/回收站上时，第一层的目标不变，下面那页原样保留（搜索词、结果、滚动位置、解锁状态都在）。
- **路由规则（ADR-03）**：两层的 `targetState` 都是**组合期由栈直接推出**的值，不经过任何 `LaunchedEffect` 或状态副本；查看器实例按入栈令牌 `navToken` 区分；`AvViewerHost` 的 `index` 以 `(items, startIndex)` 为 key。
- 被完全盖住、转场已结束的层 `graphicsLayer { alpha = 0 }`，跳过绘制。
- 网格状态提升到导航层：`timelineGridState`、`albumGridStates[id]`、`folderGridStates[bucketId]`、`searchGridState`、`trashGridState`、`extrasGridState`。
- 返回键：`BackHandler(enabled = stack.size > 1)` 出栈；多选时先退出多选。外部「打开方式」冷启动进来的，查看器返回直接 `finish()` 回到调用方。
- **隐藏相册**：解锁状态放在导航层；后台超过 30 秒（`HIDDEN_RELOCK_MS`）回来重新上锁并关掉上面的查看器；隐藏相册在栈里时，API 33+ `setRecentsScreenshotEnabled(false)`，更早的系统加 `FLAG_SECURE`。

## 2.6 依赖与版本

| 依赖 | 版本 | 用途 / 说明 |
| --- | --- | --- |
| AGP / Kotlin | 8.7.3 / 2.3.0 | avif-coder 的二进制元数据要求 Kotlin ≥ 2.3.0 |
| Compose BOM | 2024.10.01 | compose-ui 1.7.5；不要升级，Haze 1.1.1 精确依赖它 |
| Haze | 1.1.1 | 毛玻璃，见 ADR-27 |
| core-ktx / activity-compose / lifecycle | 1.13.1 / 1.9.3 / 2.8.7 | |
| profileinstaller | 1.3.1 | 安装时按 Baseline Profile 预编译 |
| Paging | 3.3.2 | runtime + compose |
| Coil | 2.7.0 | 缩略图（Coil 2 只有 HTTP 取图器读写 DiskCache，自定义 fetcher 自己读写） |
| Media3 | 1.11.1 | exoplayer + ui |
| NextLib media3ext | 1.11.1-vvc（`app/libs/*.aar`） | FFmpeg 软解兜底（VVC/AVS3/冷门容器），仅 arm64 |
| DataStore Preferences | 1.2.0 | |
| ExifInterface | 1.3.7 | |
| kotlinx-coroutines-android | 1.9.0 | |
| avif-coder / jxl-coder / androidsvg / tiff | 3.0.0 / 2.4.0.5 / 1.4 / 3.0.0 | jxl-coder 排除 material/appcompat/constraintlayout |
| junit | 4.13.2（testImplementation） | 目前没有单元测试源码 |

原生库：`app/src/main/jniLibs/arm64-v8a/` 下 `libavformat.so`、`libffdemux.so`、`librawjni.so`（由 AvifViewer 工程用 NDK 27.1.12297006 构建，与 AvifViewer 里的文件 md5 相同）；NextLib aar 里的 arm64 `libavcodec/libavutil/libswresample/libswscale` 与 `libavformat.so` 是同一次构建，aar 里另有 `libmedia3ext.so`、`libass.so`（来源没有记录）；其余 `.so` 来自 Maven 依赖。构建脚本的参考副本在 `tools/native-ref/`（`build_ffmpeg_arm64.sh`、`build_libraw_arm64.sh` 与两个 16 KB 页检查脚本）；逐个文件的来源、脚本里写死的路径、怎么重建和换进来见 [`环境搭建与交接.md`](环境搭建与交接.md) 第 3 章。`libffdemux.so` 的构建步骤没有记录。

---

# 3. 数据层

## 3.1 MediaStore 访问（`MediaStoreRepo`）

### 3.1.1 统一走 Files 集合

所有查询用 `MediaStore.Files.getContentUri(VOLUME_EXTERNAL)`：一次拿到图片 + 视频 + 音频，`media_type` 能在 SQL 里过滤。单条读取 `itemOf(uri)` 只认 `authority == media` 的 Uri（别的 provider 的 `content://x/external/123` 末段也是数字，以前会被当成 `_id=123`），按 `_id + volume_name` 到 Files 集合里查。

但有两处**必须换成媒体集合 Uri**：

- **缩略图**用 `MediaItem.thumbUri`（`images/media/<id>` / `video/media/<id>`）：MediaProvider 只为这两个集合提供系统缩略图和它的持久缓存；拿 files Uri 去要，图片会退化成整图采样解码，视频一路失败到抽帧〔diag〕critique #7。`media_type=0` 的 JXL/TIFF/SVG 在 images 表里没有行，保留 files Uri。
- **删除/回收站/重命名**用 `collectionUri()`：`createTrashRequest` / `createDeleteRequest` / `createWriteRequest` 只认媒体集合地址，传 files Uri 抛 `All requested items must be Media items`（API 34 实测，〔10-optimise〕Viewer delete / rename 行）。

### 3.1.2 投影与可见性

```kotlin
"_id", "_display_name", "mime_type", "datetaken", "date_added", "duration", "_size",
"width", "height", "bucket_id", "bucket_display_name", "relative_path", "volume_name",
"media_type", "_data", "date_modified"
+ "is_favorite", "generation_modified"      // SDK >= 30
```

时间流可见行（`QuerySpec.timeline()`，同步用的 `isTimelineRow()` 在应用层复核同一规则）：

```sql
is_pending = 0
AND is_trashed = 0                                   -- SDK >= 30
AND (media_type IN (1,3) OR (media_type = 0 AND (
     _display_name LIKE '%.jxl' OR _display_name LIKE '%.svg' OR
     _display_name LIKE '%.tif' OR _display_name LIKE '%.tiff')))
```

AOSP 把 JPEG XL 归成 `media_type=0 + application/octet-stream`，不按文件名补进来就永远看不到 `.jxl`（模拟器库里没有这类文件，未实测）。

### 3.1.3 排序键（ADR-11）

```sql
ORDER BY (CASE WHEN datetaken > 0 THEN datetaken ELSE date_added*1000 END) DESC, _id DESC
```

- Kotlin 侧 `MediaItem.timelineTime = if (dateTaken > 0) dateTaken else dateAdded`（`dateAdded` 已换算成毫秒），索引的 `t` 列写的就是 `timelineTime`。**三处必须一字不差地等价**。
- 以前 SQL 用 `COALESCE(datetaken, date_added*1000)`，游标值却是 `timelineTime`：`datetaken = 0` 或负数的行 SQL 排序值与游标值不同，下一页会漏行或重复行，重复行 = LazyGrid 重复 key = 崩溃〔diag〕critique #10。
- 游标比较必须 `CAST(? AS INTEGER)`：参数只能是 String，表达式没有类型亲和力，SQLite 里「数字 < 文本」恒真。
- 搜索的日期条件也用同一个表达式（列名是 `datetaken`，没有下划线）。

### 3.1.4 keyset 分页（兜底 / 搜索 / 音频 / 回收站）

时间流不再走这条路（见第 4 章），只在首次安装索引未建好时兜底；文件夹详情在索引未就绪时也用它。游标 `d:<时间>:<id>`（向下/更旧）或 `a:<时间>:<id>`（向上/更新），双向：

```sql
-- 向下
(selection) AND (sort < CAST(? AS INTEGER) OR (sort = CAST(? AS INTEGER) AND _id < CAST(? AS INTEGER)))
ORDER BY sort DESC, _id DESC LIMIT ?
-- 向上（prepend）：条件取 >，排序 ASC，取回后 reverse()
```

返回 `PageData(items, prevKey, nextKey, rawCount)`；首页 `prevKey = null`。隐藏项在应用层剔除（隐藏量很小）。

### 3.1.5 回收站与收藏

- 回收站查询要 `QUERY_ARG_MATCH_TRASHED = MATCH_ONLY`（只写 `is_trashed != 0` 查不到）。删除用 `createTrashRequest`（进「最近删除」），恢复同样弹系统确认。Android 10 没有回收站：`deleteDirect` 直接删，配合 `WRITE_EXTERNAL_STORAGE(maxSdk 29)` + `requestLegacyExternalStorage`；查看器里处理 `RecoverableSecurityException`（只做了静态检查，〔10-optimise〕correctness-api29-delete-always-fails）。
- 收藏（ADR-19）：API 30+ 直接 `update(is_favorite)`，**看返回值**：别的应用的照片 MediaProvider 静默返回 0 行，这时交给界面用 `createFavoriteRequest` 弹系统确认，确认后才写索引。API 29 写 `agallary.db` 的 `favorite_item`，读出时合并（`rowToItem` 里 `fav == 1 || uri in localFavorites`）。〔10-optimise〕实测：照片 997（属主 com.android.shell）`写入=false → 需系统确认 1 → resultCode=-1`，MediaStore `is_favorite=1`。

## 3.2 持久时间流索引（`timeline_index.db`，ADR-08）

解决的问题：每次冷启动都从今天开始重读 MediaStore、记不住照片一直到 2021 年、快速滚动条只覆盖已加载的页（基线 3 次拖到底只到 2025-12-29，〔0-baseline〕）。现在时间流的排序、总数、按天直方图、文件夹聚合全从这张本地表出；MediaStore 只在后台做增量同步。

```sql
CREATE TABLE media(
  volume TEXT NOT NULL, id INTEGER NOT NULL,
  t INTEGER NOT NULL,              -- = MediaItem.timelineTime（毫秒），见 3.1.3
  day INTEGER NOT NULL,            -- 本地时区 epochDay（= Fmt.dayKey(t)），时区变了整表重建
  date_taken INTEGER NOT NULL, date_added INTEGER NOT NULL, date_modified INTEGER NOT NULL,
  gen INTEGER NOT NULL,            -- generation_modified（API 30+）
  name TEXT NOT NULL, mime TEXT NOT NULL, media_type INTEGER NOT NULL, kind INTEGER NOT NULL,
  w INTEGER NOT NULL, h INTEGER NOT NULL, dur INTEGER NOT NULL, size INTEGER NOT NULL,
  bucket_id INTEGER NOT NULL, bucket_name TEXT NOT NULL, rel_path TEXT NOT NULL, path TEXT NOT NULL,
  fav INTEGER NOT NULL,
  hidden INTEGER NOT NULL DEFAULT 0,
  uri TEXT,                        -- 只有全盘扫描补充项（volume='local'）存 FileProvider 地址
  PRIMARY KEY(volume, id)
);
CREATE INDEX idx_media_t        ON media(hidden, t DESC, id DESC);            -- 时间流分页
CREATE INDEX idx_media_day      ON media(hidden, day);                        -- 按天直方图
CREATE INDEX idx_media_bucket   ON media(bucket_id);                          -- 文件夹聚合
CREATE INDEX idx_media_bucket_t ON media(hidden, bucket_id, t DESC, id DESC); -- 文件夹详情（onOpen 里 IF NOT EXISTS 补建）
CREATE TABLE meta(k TEXT PRIMARY KEY, v TEXT);
```

| meta 键 | 含义 |
| --- | --- |
| `schema` | 索引结构版本（`SCHEMA = 1`）；不等 → FULL |
| `tz` | 建索引时的时区 id；不等 → FULL（`day` 按本地时区算） |
| `ver:<卷>` | `MediaStore.getVersion`；不等（数据库被重建）→ FULL |
| `gen:<卷>` | 上次同步到的 `MediaStore.getGeneration`（API 30+） |
| `sig:<卷>` | API 29 签名 `行数:MAX(_id):MAX(date_modified)` |
| `local_key_ver` | 全盘扫描补充项的 id/Uri 规则版本（当前 `2`：路径 SHA-1 取 63 位、`/storage` 根） |

约定：

- **结构变了就删表重建**（`onUpgrade` = drop + `onCreate`，下次同步全量补回：索引只是 MediaStore 的缓存）。所以**后加的索引不改 `SCHEMA`**，在 `onOpen` 里 `CREATE INDEX IF NOT EXISTS`（`idx_media_bucket_t` 就是这样加的，代价是库多 536 KB，〔10-optimise〕Size）。
- **WAL**：同步在一个事务里整批写入时，分页读仍读到提交前的旧快照，不会读到一半、不会闪空。
- **写入版本**：所有写都走 `index.write {}`，提交后 `version + 1`；分页源构造时记下版本，之后版本变了就返回 `LoadResult.Invalid()`（偏移错一位 = 同一个 key 出现两次 = LazyGrid 崩溃）。
- **`hidden` 在 SQL 里过滤**：总数和偏移量才精确（应用层过滤会让 placeholder 位置错位）。
- 全盘扫描补充项以 `volume='local'` 入同一张表，与 MediaStore 行统一排序；文件夹聚合排除 `local`。
- 读接口：`count()`、`dayHistogram()`（新 → 旧，5 年约 2k 行，12,000 张库是 2,151 天）、`page(offset, limit)`、`folderPage()`、`positionOf(volume, id)`、`folders()`（`GROUP BY bucket_id`，封面取 SQLite `MAX()` 裸列语义下的最新一条）、`all()`（全选）。

## 3.3 增量同步（`MediaSync`，ADR-09 / ADR-10）

每个外部卷各自判定：

1. 卷已拔出 → 删掉该卷的行与 meta；
2. `schema`/`tz` 不符，或 `MediaStore.getVersion` 变了，或（API 30+）代号缺失/回退 → **FULL**：单事务内先删后插（`streamTimeline` 流式读，不排序、不在内存攒列表），隐藏标记在**同一事务**里落好；
3. API 30+ 代号变大 → **DELTA**：只查 `generation_modified > 上次代号` 的行（含回收站/待定），不再可见的删、其余 upsert；
4. **id 对账**：删除不会改动幸存行的 `generation_modified`，所以拿「MediaStore 可见 `_id` 列表」与索引比对，差集补删/补加（只取一列）。**代号没变时跳过对账**（启动/观察者/回前台三种原因，且不是部分授权）：MediaProvider 每个写事务都推进代号，删除也不例外；部分授权时用户改选择不推进代号，必须对账；
5. API 29 没有代号：签名 `(行数, MAX(_id), MAX(date_modified))` 变了就 FULL。

结果 `changed=false` 时界面什么都不做（不重算版面、不 invalidate、不回顶部）。有变化时 `reloadLayout()`：从索引重算直方图，`currentSource.invalidate()`，Paging 按锚点原位重载；文件夹详情的分页源一起失效。

**隐藏标记（ADR-10）**：所有改 `hidden` 列的写入（同步、隐藏/取消隐藏、本地补充项）都持同一把 `Mutex`，并且在**每个写事务里现取**隐藏集合（`hiddenUris: () -> Set<String>`），不在同步开始时拍快照。否则一次跑几秒的 FULL 会用开始时的旧集合把用户刚隐藏的项写回可见。〔3-repair〕复现过这个竞态：FULL 进行中（8.9 秒）隐藏 _11998，修复后最终 `sum(hidden)=2`、total=11998；FULL 带 1 个隐藏项时不存在 12000 的中间态。

**触发时机**：

| 原因 | 何时 | 说明 |
| --- | --- | --- |
| `startup` | 冷启动，等首屏内容上屏（最多 2 s） | 代号不变跳过对账；NOOP 中位 42 ms〔10-optimise〕 |
| `observer` | `ContentObserver`（`Files` 集合，含子路径）回调后合并 1.5 s | 应用在后台时只记一笔，回前台用 `resume` 同步一次 |
| `resume` | `ON_START` 且后台期间有变化 | |
| `permission` | 授权完成后补跑之前因无权限跳过的同步 | 首次安装走这里建索引：`sync reason=permission mode=FULL +12000`〔11-final〕4a |
| `refresh` / `delete` | 「刷新媒体库」/ API 29 直接删除后 | |

实测（〔2-fix1〕(d)）：adb 推 3 张 + `scan_file` → `DELTA gen 36423→36435 rows=3` → `对账一致 n=12005`；`adb shell rm` 1 张 → DELTA rows=0（硬删除不改代号），对账 `补删=1`；两次变化前后网格首个可见项不变、画面逐像素一致。修复「版面与分页数据同帧切换」之前，同样的测试会让视图漂一行（`d01-side-by-side.png`）。

## 3.4 其他 SQLite 库

### 3.4.1 `agallary.db`（`AlbumStore`，版本 1）

```sql
CREATE TABLE album(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, cover_uri TEXT,
                   sort_index INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL);
CREATE TABLE album_item(album_id INTEGER NOT NULL, media_uri TEXT NOT NULL, media_id INTEGER NOT NULL,
                        volume TEXT NOT NULL, added_at INTEGER NOT NULL, PRIMARY KEY(album_id, media_uri));
CREATE INDEX idx_album_item_media ON album_item(media_uri);
CREATE TABLE hidden_item(media_uri TEXT PRIMARY KEY, added_at INTEGER NOT NULL);
CREATE TABLE favorite_item(media_uri TEXT PRIMARY KEY, added_at INTEGER NOT NULL);   -- 仅 API 29 用
```

- 相簿项存 files Uri 字符串，主键 `(album_id, media_uri)` 天然去重；删除相簿只删关联行，绝不动媒体文件。
- 相簿列表的数量与封面**在 SQL 里排除 `hidden_item`**：封面被隐藏时换成相簿里最新加入的未隐藏条目〔10-optimise〕Hidden items in user albums。
- 这是用户数据：`onUpgrade` 里写迁移，**不准 drop**（与索引相反）。

### 3.4.2 `local_index.db`（`LocalIndexStore`，全盘扫描）

```sql
CREATE TABLE local_media(path TEXT PRIMARY KEY, name TEXT NOT NULL, mime TEXT NOT NULL,
                         kind TEXT NOT NULL, size INTEGER NOT NULL, mtime INTEGER NOT NULL);
CREATE INDEX idx_local_mtime ON local_media(mtime DESC);
```

扫描上限 `MAX_FILES = 200_000`；每 500 个文件检查一次取消（关掉开关立刻停 IO）。

## 3.5 偏好（DataStore）

**`agallary_settings`**（`data/SettingsStore.kt`）：

| Key | 类型 | 默认 | 说明 |
| --- | --- | --- | --- |
| `theme_mode` | Int | 0 | 0 跟随系统 / 1 浅色 / 2 深色 |
| `theme_style` | String | 缺省 = `GLASS` | `GLASS` 毛玻璃（默认，老用户升级也是它）/ `SOLID` 纯色（= 3fbb87e 的外观）；非法值回退 `GLASS` |
| `reduce_effects` | Bool | false | 降低特效：关实时模糊与装饰性动效 |
| `grid_columns` | Int | 3 | 读写都 `coerceIn(3, 8)` |
| `show_audio_in_timeline` | Bool | true | 时间轴是否混排音频；关闭后仅从时间轴隐藏，底部「音频」页签仍完整展示 |
| `folder_view_list` | Bool | false | 文件夹媒体库网格/列表视图持久化 |
| `full_scan_excluded_folders` | StringSet | 空 | 全局排除文件夹（同时过滤 MediaStore 与全盘扫描，覆盖时间轴/媒体库/音频/搜索，即时生效） |
| `show_videos` | Bool | true | **当前无人读取**（§15） |
| `newest_first` | Bool | true | **当前无人读取**（§15） |
| `hidden_pin_hash` | String? | — | `SHA-256("agallary:" + pin)` 十六进制 |
| `hidden_pin_fails` | Int | 0 | PIN 连续错误次数（杀进程不清零） |
| `hidden_pin_lock_until` | Long | 0 | 锁定截止（`currentTimeMillis`）：错 5 次起锁 30 s，之后每错一次翻倍，上限 1 h |
| `full_scan_enabled` | Bool | false | 全盘扫描开关 |

**`viewer_settings`**（`av/data/SettingsStore.kt`，与 AvifViewer 同构）：`decode_strategy`（AUTO）、`video_decode_mode`（AUTO）、`screen_orientation`（SYSTEM，只在查看器/播放器生效，离开时还给系统）、`hdr_enabled`（true）、`full_resolution`（false）、`history_enabled`（**false**）、`bookmarks_enabled`（true，照片查看器与视频/音频播放器均提供书签按钮）、`motion_photo_loop`（**false**，1.5.0 起默认关闭）、`resume_playback`（true）、`debug_logging`（缺省 = `BuildConfig.LOG_DEFAULT`）、`history_default_off_migrated`（一次性迁移：没主动设置过历史的用户，旧默认记下的历史清掉一次）。

另有三份小 DataStore：`bookmarks`、`recent_history`（关闭历史时一并清空；隐藏相册里打开的不记录）、`playback_resume`。两份设置 store 没合并（要写迁移，〔10-optimise〕architecture-split-settings-stores）。

## 3.6 FileProvider 与临时文件

- 全应用唯一授权 `${applicationId}.files`（`res/xml/file_paths.xml`）：`external-path .`、`cache-path motion/`、`cache-path clip/`、`external-files-path .`、`root-path storage/`。**不再开放** `/`、`filesDir`、整个 `cacheDir`：那里有缩略图缓存（含隐藏相册的缩略图）、数据库和日志〔10-optimise〕fileprovider-root-share-exfil。
- 外部传进来的 Uri 先过 `ShareUtil.isPrivateUri`：指向本应用私有数据的（`content://<包名>.files/...` 里除 `motion/`、`clip/` 之外的路径，或 `file:///data/...`）一律拒收（`[Intent] 拒绝外部 Uri`），分享/用其他应用打开也拒绝转出，防 confused deputy。
- 实况视频抽到 `cacheDir/motion/motion_<ts>.mp4`，只留最近 3 个（正在播的不能删）；「复制图片」的 PNG 在 `cacheDir/clip/`。

## 3.7 全盘扫描与全局排除文件夹

1. 设置「媒体索引」移除旧版「全盘扫描」开关与说明文案，直接提供**「立即重新扫描」**与**「查看扫描补充」**；触发扫描时检查 `Environment.isExternalStorageManager()`，未授权时直接引导至 `ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION`；
2. 遍历外部存储根（1.5.11 改为显式目录栈遍历 + 纯词法排除前缀匹配，消除 20 万次 `canonicalPath` 系统调用，并在滚动/看图时经 `ActiveLoadCoordinator` 主动让步），跳过 `Android/`、`LOST.DIR`、**所有 `.` 开头隐藏目录与文件**（`file.name.startsWith(".")`），以及用户在设置「排除文件夹」中添加的目录（归一化兼容 `/sdcard/...` 与 `/storage/emulated/0/...`，持久化在 `full_scan_excluded_folders`）；只收白名单扩展名；
3. 与 MediaStore 已知路径比对，只留系统没有的，写 `local_media`；
4. 补充项（含图片、视频与**音频**）转成 `MediaItem`（id = 路径 SHA-1 取 63 位，Uri 走 FileProvider，`local_key_ver = 3`）以 `volume='local'` 写进时间流索引（`TimelineIndexStore` 升级至 **`SCHEMA = 3`**，新增 `excluded INTEGER NOT NULL DEFAULT 0` 列与索引），与 MediaStore 行统一排序；关掉开关时清空；
5. **全局排除文件夹即时生效**：用户在设置页增删「排除文件夹」时，无需重启即可通过 `MediaSync.applyExcludedFolders()`（`[Index] 应用排除文件夹规则：excluded=N prefixes=M`）与 `ExcludedFolders` 统一过滤 **MediaStore 与全盘扫描两类媒体**，覆盖时间轴、文件夹媒体库、自建媒体库、书签媒体库、底部「音频」页签与搜索结果；移除排除项后立即恢复显示。

## 3.8 隐藏媒体加密保险库（`HiddenVault`，`filesDir/vault/`）

取代旧版仅靠 `hidden_item` 标记的「访问控制式隐藏相册」，实现真实文件隔离与流式加密：

1. **密钥体系**：首次 5 连击进入「隐藏媒体」时设置 4–6 位 PIN；随机生成 32B 主密钥，由 PIN 派生密钥加密包裹后存入 `filesDir/vault/vault_key.dat`（68B）；修改 PIN 仅重包主密钥，无需重加密全部媒体。保留错 5 次锁定 30 s 翻倍退避与后台 > 30 s 自动重锁（重锁时清零内存主密钥并清空临时解密缓存）。
2. **文件与文件名加密**：每条隐藏媒体（图片/视频/音频均支持）分配随机 32 位十六进制 `vaultId`，文件元数据（含原始文件名、相对路径、MIME、尺寸/时长等）与文件本体使用 `AES/CTR/NoPadding` + 128 KB 分块流式加密落盘为 `<vaultId>.vlt`（图片/视频另存加密小缩略图 `<vaultId>.th`），磁盘目录与文件名均不可见原名与扩展名（并放置 `.nomedia`）。
3. **原文件删除与原子回滚**：密文落盘完成后删除原公共文件（API 30+ 经 `MediaStore.createDeleteRequest` 系统确认；本地扫描文件直接删）；若用户取消系统删除确认，自动回滚删除刚生成的 `.vlt`/`.th` 密文，避免重复文件或数据丢失。
4. **解密预览与取消隐藏恢复**：
   - 预览/播放：解锁后通过 `AvViewerHost.resolveMediaUri` 流式解密到私有临时目录 `cacheDir/vault_tmp/`（实测单文件解密约 3 ms），查看器显示原 `item.name`，严禁写入 `HistoryStore` / `ResumeStore` / `DecodeCache` / `thumbs_v2`，并禁止转发外部应用；切换条目、退出查看器或重锁时立即删除临时解密文件。
   - 取消隐藏：将 `.vlt` 流式解密后通过 MediaStore `IS_PENDING` 写回原公共目录（Pictures/Movies/Music 对应相对路径）并删除私有密文，完成恢复。

---

# 4. 分页模型

## 4.1 三套 PagingConfig

| 用途 | 分页源 | pageSize / initial / prefetch | placeholder | jumpThreshold | maxSize |
| --- | --- | --- | --- | --- | --- |
| 时间流（索引就绪） | `IndexedTimelinePagingSource`（按位置 OFFSET） | 120 / 240 / 240 | **开** | 1200 | 2000 |
| 时间流兜底（首次安装）、文件夹（索引未就绪）、搜索、音频、回收站、扫描补充、相簿 | `MediaPagingSource`（keyset）/ `AlbumPagingSource` / `InMemoryPagingSource` | 200 / 400 / 400 | 关 | — | 30000 |
| 文件夹详情（索引就绪） | `IndexedFolderPagingSource`（按位置） | 同上 200 / 400 / 400 | 关（查看器要连续的已加载列表） | — | 30000 |

硬约束：`maxSize >= pageSize + 2 * prefetchDistance`，违反会在 ViewModel 构造期抛 `IllegalArgumentException`，表现为启动即闪退。

## 4.2 时间流：按位置分页（ADR-12）

- 每页都带 `itemsBefore` / `itemsAfter`：开 placeholder 后 `LazyPagingItems.itemCount` 第一帧就等于全库条数，2021 年的位置一开始就「存在」；快速滚动条拖到底时 Paging 用 jumping 直接加载那一段（`page Refresh offset=11875 n=125 took=29ms`，〔2-fix1〕(b)）。
- 本地 `LIMIT ? OFFSET ?` 走 `idx_media_t`，几万行上也只要几十毫秒（debug 包 append 一页 11–50 ms、Refresh 62–97 ms，`11-final/logs/issue1-cold.txt`）。
- `getRefreshKey` 取锚点附近（`anchor - initialLoadSize/2`）：同步发现变化、隐藏/收藏之后 `invalidate()` 停在原位，不回到今天。
- 写入版本变了就 `Invalid`（3.2）。
- `maxSize 2000`：内存里只留当前附近两千条，远处的页丢掉后变回 placeholder，滚回来再按位置读。

## 4.3 `TimelineLayout`：版面与条目

版面由按天直方图算出，冷启动直接从索引读，不等 MediaStore：

- 条目（行）= 每天一个组头 + 当天的格子；第 k 个组头的条目下标 `headerRow[k] = startPos[k] + k`；`rowCount = total + 天数`（12,000 张 / 2,151 天 → 14,151 行，`[Grid] after-layout … rows=14151`）。
- 条目下标 ↔ 绝对位置用二分查找（`dayIndexOfRow` / `positionOfRow` / `rowOfPosition`），O(log 天数)。
- 年份刻度 `yearMarks()`、气泡文字 `scrubLabel()`（「2021年1月」）都来自版面：冷启动就有 2021–2026 全部刻度。
- `@Immutable`，Compose 可以跳过。

`TimelineGrid`（`MediaGrid.kt`）：`LazyVerticalGrid` 的 `items(count = layout.rowCount)`，组头整行 span；格子的 key 已加载时用真实 key（插入新照片时 LazyGrid 能按 key 保持位置），未加载时用位置 key `p-<pos>`；访问 `items[pos]` 本身就是 Paging 的加载提示，不需要自定义预取；未加载的格子画 `PlaceholderCell`（同尺寸底色块，不起协程，不裁圆角）。

**版面与数据同帧切换**（`TimelineScreen.LayoutHolder`）：同步增删后新版面先到、新数据晚一两帧才到，中间那帧「新版面 + 旧数据」的 key 错位，LazyGrid 按 key 追位置会漂一行。所以新版面先压着，等分页条数对上了再一起换；条数没变的更新直接换〔2-fix1〕(d)。

## 4.4 兜底网格 `MediaGrid` 与 `appendGridEntries`（ADR-14）

首次安装（NoIndex）时间流、相簿、文件夹、搜索、回收站、隐藏相册用的是「从已加载列表推出组头」的 `MediaGrid`：

- `buildGridEntries()` 全量分组；`appendGridEntries()` 只重算「最后一个日期组及其之后」，复杂度 O(新增 + 最后一天)。
- **下标陷阱**：旧条目里的位置是「条目下标」（含组头），新列表里的是「媒体下标」。旧实现把 `lastHeader + 1`（条目下标）当成媒体下标去重算，每追加一页就丢掉「已加载组头数」那么多张照片：在真实的 12,000 行 MediaStore 顺序上离线模拟丢了 **1,822 张**；而且一旦差值超过一页，每次追加都退化成主线程上的 O(n) 全量重建〔0-baseline〕〔diag〕critique #4。现在从最后一组第一个格子的 `Cell.index` 重新开始；头部被插入/替换（prepend、刷新）时检测到 key 不一致就老老实实全量重建。修复后设备上每次追加 cells == items，单次 13–18 ms〔1-fix23〕。
- 预取：按可见格子的**媒体下标**发 hint（不是条目下标），顶部同样处理。

## 4.5 分页流的生命周期

- 时间流 `timeline` 和兜底流在 ViewModel 里 `cachedIn(viewModelScope)`（全局只有一条）。
- 文件夹 / 相簿 / 搜索 / 扫描补充的流由**页面作用域**缓存：`rememberPagingFlow(key) { vm.folderFlow(id) }`（`ui/PagingFlows.kt`），页面离开组合就连同已加载的页一起释放。以前在 ViewModel 里 `cachedIn`，每进一次文件夹、每个搜索词都留下一条永远活着的共享流。搜索换词用 `flatMapLatest`。
- 查看器盖在页面上时，下面那页保持组合（两层导航），返回时直接复用已加载的页。

## 4.6 查看器的分页

- **时间流打开**（`IndexedViewerHost`，ADR-42）：路由只带「点中的那条 + 绝对位置」。点中的那条直接显示，打开后先用 `(卷, id)` 在索引里校准位置（打开前后可能刚好同步进新照片），左右翻页时当前位置附近没缓存就读一段（前后各 30 条，`timelineWindow(from, 61)`）。placeholder 下「已加载列表」不完整，不能再把它传给查看器。日志 `[Viewer] indexed start key=… pos=a→b total=…`。
- **其他页面打开**（`AvViewerHost`）：传已加载列表 `itemSnapshotList` + 下标；`index` 以 `(items, startIndex)` 为 key（ADR-03）。

---

# 5. 缩略图管线与缓存

## 5.1 从格子到位图

```
MediaCell（drawWithCache 画缩略图/占位色/收藏点）
  └─ rememberCellThumb(item, thumbSize)
       ├─ key = th:v1:<卷>:<id>:<date_modified>:<档位>
       ├─ 同步查 Coil 内存缓存 → 命中直接画，不起协程
       └─ 未命中 → LaunchedEffect → GridThumbLoader.execute(ImageRequest(item.thumbUri))
                                         （拦截器链在 Dispatchers.Default）
            └─ ThumbnailFetcher（Dispatchers.IO.limitedParallelism(6)）
                 ├─ 持久缓存命中（只有兜底档会写盘）→ BitmapFactory 直接解小图
                 ├─ 1. SystemThumbs：缓存的 ContentProviderClient → MediaProvider 缩略图
                 │     → ImageDecoder 解到档位（短边 = 档位）+ EXIF 方向 + 软件位图
                 ├─ 视频：直接 MediaMetadataRetriever 抽帧（不再白开两三次文件）
                 ├─ 2. 平台 ImageDecoder + setTargetSampleSize（AVIF/HEIF 等）
                 ├─ 3. BitmapFactory 采样解码（RGB_565）
                 └─ 4. 抽帧兜底
            → bitmap.prepareToDraw()（IO 线程上触发异步上传）→ 写进 CellThumb.bitmap（只在绘制阶段读）
```

## 5.2 档位（ADR-21）

请求尺寸 = `(屏宽 − 4dp) / 列数`，再归到固定档位 **192 / 256 / 384 / 512**（取不小于请求边长的最小档，超过 512 也只给 512）。同一张图在相邻列数之间切换能命中同一份缓存。3 列时 `thumbPx = 356` → 384 档〔4-profile〕§3。

这取代了旧文档「按列数请求尺寸、固定 420px、`RGB_565`」的写法：系统缩略图档实际拿到的是 `ARGB_8888`；`RGB_565` 只剩采样解码兜底在用。

## 5.3 系统缩略图（`SystemThumbs`，ADR-22）

等价于 `ContentResolver.loadThumbnail`，针对网格改了三处（profile 依据〔4-profile〕）：

1. **解到档位**：MediaProvider 缓存的是 640×480，`loadThumbnail` 原样返回（3 列时是格子像素的 2.4 倍）；现在 `ImageDecoder.setTargetSize` 让短边 = 档位，384 档拿到 512×384，像素少 36%，RenderThread 上传和 native 分配触发的 GC 都跟着少（debug 日志 `tier=system cfg=ARGB_8888 512x384 reqPx=384`，〔5-jank-fix〕Changes 5）。
2. **EXIF 方向**：MediaProvider 通过 extras（`android.content.extra.ORIENTATION`）传回，按平台做法旋转。
3. **复用一个 unstable `ContentProviderClient`**：`loadThumbnail` 每次 acquire/release provider，6 个缩略图线程在 `ActivityThread` 的 provider 锁上一次甩动累计排队约 500 ms（单次最长 31 ms）〔4-profile〕§2。MediaProvider 进程死掉（`DeadObjectException`）时重新获取一次。

**取消**：格子滑出屏幕 Coil 会取消协程，但各级解码都是阻塞调用。每级之前 `ensureActive()`；`CancellationSignal` 传给系统侧，回调必须注册成 `invokeOnCompletion(onCancelling = true, invokeImmediately = true)`：普通 `invokeOnCompletion` 要等协程完全结束才回调，而协程卡在阻塞调用里结束不了，旧写法还在 `finally` 里先 `dispose`，信号**从未发出**。JVM 上用 kotlinx-coroutines 1.9.0 验证：旧写法回调永不触发，新写法在 `cancel()` 那一刻（65 ms）触发〔3-repair〕Evidence。

**硬件位图不用（ADR-23）**：试过 `ALLOCATOR_HARDWARE`（把上传挪到解码线程）。模拟器上每张硬件位图都走 goldfish 管道分配 gralloc 缓冲，verify 态甩动 janky 从 24.6% 涨到 75.4%（5 对全输），p90 54 → 143 ms，之后连「设置」对照都到了 27%，模拟器必须重启〔5-jank-fix〕s4。没有真机数据之前不采用，代码里留了注释。

## 5.4 全量本地缓存、音频占位与智能预加载（更新，取代旧 ADR-24）

| 层 | 配置 | 说明 |
| --- | --- | --- |
| Coil 内存缓存 | `maxSizePercent(0.35)`，强引用 | 模拟器实测 `memCacheMax=67MB` |
| 无锁单文件金字塔主缓存 `cacheDir/thumbs_v3`（+ 兜底 `thumbs_v2`） | **动态上限 16 GB**（可用空间 25%，夹在 `512 MB..16 GB` 且 ≤ 可用空间 50%） | 1.5.5 引入 `ThumbPyrStore`：按 `SHA-256("v3:<vol>:<id>:<mtime>")` 前 16B 分 256 桶目录（`thumbs_v3/<hh>/<hex32>.pyr`），单文件 68B Big-Endian 头（`magic="APYR"`, `ver=1`, `count`, 6×10B 槽位 `[tier, offset, len]`）打包 `512/384/256/192/128/96` 全 6 档位，单次无锁原子写盘（0 全局锁、0 journal flush、inode 降 12×）并支持后台按 `lastModified` 淘汰至上限 90%；`GridThumbBatchLoader`、`ThumbnailFetcher`、`readDiskThumbFast` 全链路 O(1) `RandomAccessFile` 无锁局部直读单档切片，未命中回退既有 `thumbs_v2`；隐藏媒体 `vault://` 严格跳过写盘防泄密；设置页「一键生成全部缩略图」（1.5.7 全格式满核 + 2.5s 实时速度 + 精简弹窗）满开 `cores.coerceIn(4, 10)` 计算线程（`Process.THREAD_PRIORITY_DEFAULT` nice 0），全面解除非 JPG 的 `Semaphore(2)` 与跨进程 IPC 限制（纯 TIFF 直走 `TiffDecoder`、RAW 零拷贝提内嵌预览、AVIF/HEIC/SVG/JXL 本地直解、视频 3–6 路直连 `getScaledFrameAtTime`）并配合可回收 `stuckThreads(24)` 与严格完成态校验；4 核模拟器实测 **100 张非 JPG（60 AVIF/15 TIFF/15 WebP/10 SVG）4.65s 扫完（`21.5 张/秒`，提速 7–10×）、60.5 秒跑满全库 12,048/12,048（`199.1 张/秒`）、全库重开跳过仅 2.17 秒（`5,559.8 张/秒`）** |
| 双通道并发 | 本地缓存读取 **12 路** IO / 生成通道常规 6 路 / 重型软解与抽帧 2 路信号量 | 本地磁盘读取用 `RGB_565`（含透明 PNG 自动升 `ARGB_8888`），实测 `diskFetchAvg=10ms`（p50=12ms, p90=16ms） |
| 智能预加载 `ThumbPrefetcher` | 前进方向预热 48 张 + 反向 18 张进内存/磁盘，停稳后渐进预热更远处 60 张 | 监听可见范围与滚动方向，大幅减少快速向下翻页等待空白 |
| 全格式自制兜底 | 图片：`FormatSniffer` 识别头魔数 → `SoftwareDecoders`（SVG/JXL/WebP/BMP）/ `TiffDecoder` / `RawDecoder` / `Coder.decodeSampled`（AVIF）/ `HeicDecoder`；视频：`SystemThumbs` → `MediaMetadataRetriever` 多时间点**跳过黑屏帧**抽帧 → `MediaCodec` + `GlFrameReader` 三层兜底 | 对 `.svg`/`.tif`/`.jxl` 跳过无效系统 IPC；对片头全黑视频自动跳过黑帧取彩色画面；对 MKV/DV 等容器走 `MediaCodec` 兜底（日志 `[Thumb] video-fallback tier=codec ...`）；当设备无对应解码器（如 x86_64 模拟器遇 VVC H.266）时渲染干净的居中播放图标占位而非空灰块 |
| 音频占位 | `AudioMediaCell` 居中音符符号 + 文件名/时长 | 网格与媒体库封面遇音频不发缩略图请求，`ThumbnailFetcher` 入口亦拦截音频 Uri |

测量开关：`adb shell setprop log.tag.AgallaryNoThumbDisk D` 关掉磁盘缓存读写（进程启动时读一次）。

## 5.5 格子只重画不重组（ADR-25）

- 不用 Coil 的 `AsyncImage`：它每格要建 CoroutineScope + snapshotFlow + 拦截器链，滑出时逐个取消，debug 包滚动时主线程约 15–20% 花在 `AsyncImagePainter` 上〔1-fix23〕。
- `MediaCell`：缩略图、占位色、收藏点在**一个** `drawWithCache` 里画，手写等价于 `ContentScale.Crop` 的居中裁剪；位图放在只有绘制阶段读的状态对象里，到达时只 invalidate 绘制：不重组、不重测、不多一个 `Image` 节点。
- `combinedClickable` 换成 `pointerInput { detectTapGestures }` + 显式 semantics（onClick/onLongClick/contentDescription）；每格的 `clip(RoundedCornerShape(2.dp))` 去掉（格子变成直角、点按没有涟漪）。
- 日期组头是一个 `Text(AnnotatedString)`，不是 `Row` + 两个 `Text`：12,000 张有 2,000 多个组头，甩动时组头和格子一样要现场组合/测量。
- 拦截器链放到 `Dispatchers.Default`（`GridThumbLoader` = 全局 loader 的 `newBuilder().interceptorDispatcher(Default)`，共用缓存与 fetcher）。

这一组改动（加上 Baseline Profile 和档位解码）把 verify 态 janky 从 9.66% 降到 5.52%（5/5 对）〔5-jank-fix〕，独立复核 10.05 → 5.51、10.00 → 5.89（12/12 对）〔6-jank-check〕。

## 5.6 统计日志

`ThumbStats` 只在 `AppLog.verbose`（debug 包且日志开）时采样：样本 512 个环形缓冲，分位数在低优先级线程上算，每 20 次加载打一行 `[Thumb] stats … mem= disk= gen= avg= p50= p90= fetchAvg= tiers={system=…} cancelledInFlight=…`。release 里主线程不做任何统计〔3-repair〕findings 3+5。

---

# 6. 查看器与播放器

## 6.1 格式矩阵

| 格式 | 探测 | 解码通道 | 备注 |
| --- | --- | --- | --- |
| JPEG / PNG / WebP / BMP / ICO | 魔数（无符号 `& 0xFF`） | 平台 `ImageDecoder` / `BitmapFactory` | `>24 MP` 或 `>6000px` 走流式区域切块；常规小图不切块 |
| GIF / 动态 WebP | 魔数 + 帧数 | `AnimatedImageDrawable`（注册 `Animatable2.AnimationCallback`） | 播完自动复原 Dock 播放三角 |
| AVIF | `ftyp` + `avif/avis` brand | 2.0.0 移除 `avif-coder`：全路径直走 16KB `libhdrjni` + `libdav1d`（`AvifSoftwareDecoder`：真 HDR 屏 `RGBA_F16` + `BT2020_PQ`/`BT2020_HLG`；2.2.0 非 HDR/LCD 或关 HDR 统一经 `hdr_tonemap.h` BT.2390 + 色域映射，阻断无色调映射通道泄漏；支持 SDR/P3/Alpha、单块切块与 `avis` 状态机多帧动图）+ 平台硬解 / 直连 MediaCodec | 准确解析 `av1C`/`colr`/`nclx`（`High`、`10 bit`、`4:4:4`、`16 bit 浮点`），真 HDR 屏实测 headroom `5.11×`，非 HDR LCD 实测 `p99=255` 零发灰 |
| HEIC / HEIF | `ftyp` + `heic/heix/mif1/msf1` | 静态：平台 `ImageDecoder` → `HeicDecoder`（FFmpeg HEVC 16-bit PQ/HLG，2.2.0 非 HDR/LCD 经 `HdrToneMapper.FastSdrLut` BT.2390 映射仅 `940ms`）；序列 `pict`：`HeifFrameDrawable`（`HeifSequenceExtractor` + `MediaCodec` + `GlFrameReader`，回退 `MMR`） | 准确识别 `Perceptual Quantizer Encoding（BT.2020 · 广色域）`，真 HDR 屏实测 headroom `3.76×`，LCD 实测 `p99=255` |
| JPEG XL | 签名 / 容器 | 2.0.0 移除 4KB `jxl-coder`：全路径直走自建 **16KB 纯解码器 `libjxljni.so`**（`v0.11.1` + `skcms` + `brotlidec` + `hwy`，`JxlNativeDecoder` 统一承担真 HDR `RGBA_F16`、2.2.0 `hdr_tonemap.h` BT.2390 LCD/SDR 映射、Display-P3/sRGB/ICC + 状态机多帧动画 `JxlFrameDrawable`） | 播完自动复原 Dock 播放三角；真 HDR 屏实测 headroom `4.95×`，LCD 实测 `p99=255`；**100% 兼容 Android 15–17 16KB 页设备** |
| JPEG XR（`.jxr/.wdp/.hdp`，2.2.0） | 魔数 `49 49 BC 01`（排在 `isTiff` 前）+ `JxrProbe` IFD GUID | 自建 **16KB 纯解码器 `libjxrjni.so`**（BSD-2-Clause `jxrlib`，剔除编码器，`arm64-v8a` `402.6 KiB`，零 `libc++_shared.so`）+ `JxrNativeDecoder`；覆盖 8-bit SDR（BGR24/RGB24/BGRA32/RGBA32/PBGRA32/Gray8/BlackWhite/CMYK32，支持 Planar Alpha `uAlphaMode=2`）、10-bit/16-bit 整数与 Windows/Xbox/NVIDIA **scRGB Float/Half/Fixed/RGBE HDR**（`80/203` 归一化：真 HDR 屏输出 `RGBA_F16 LINEAR_EXTENDED_SRGB`，非 HDR/LCD 走 `hdr_tonemap.h` BT.2390） | 完整打通 `MediaStoreRepo`（`media_type=0` 兜底）/`FullScanner`/`Thumbnails`/`HdrSyncProbe`/IFD Orientation 自动旋转与 EXIF 元数据；6/6 微软 WIC 样张全通 |
| TIFF | `II*\0` / `MM\0*`（排除 RAW/DNG 厂商标签） | `TiffDecoder`（自包含） | 多页取首页 |
| RAW（DNG/CR2/NEF/ARW/CR3/RAF/ORF/RW2/PEF/X3F） | 16KB 流式魔数 + TIFF SubIFD 传感器尺寸（2.2.6 优先 `DefaultCropSize 0xC620`） | `RawStreamDecoder` 零整文件读堆：首帧上限 `2560px`（快滑预热 `1600px`），放大 `>1.35×` 或全分辨率模式解除 `3200px` 截断按 `BitmapBudget` 升格；`ImageDecoder` 或内嵌 JPEG `<0.75×` 传感器长边时自动流式回落 `librawjni.so`（2.2.6 解除 `half_size=1`、`nativeDecodeToBitmap` C++ 原生堆直写零 Java 堆双数组 OOM、补链 `libz.so`）；`RawExifParser` 流式全 EXIF（含 CR3 `CMT1/2/4`） | 9/9 格式 EXIF（13–49ms）全通；2.2.6 实测 12MP DNG 放大升格 `4096×3072`、Sony ARW 经 LibRaw 全解 `4920×3276` |
| SVG | `<svg` | androidsvg | 按 viewport 渲染 |
| 视频 / 音频 | 容器嗅探（`MediaSniffer`/`MediaProbe`） | Media3 硬解优先（本地播放 `DefaultLoadControl` 低内存 2.5s–8s / 标准 5s–15s）+ NextLib FFmpeg 兜底（仅 arm64） | 模拟器实测 `c2.goldfish.h264.decoder`〔11-final〕6g |

探测顺序：文件头魔数 → `ftyp` brand → 扩展名。`content://` Uri 往往没有扩展名。

## 6.2 解码决策

入口 `ImageRouter.decode(...)`（`Dispatchers.Default`），返回 `DecodeOutcome`（位图/动画、源尺寸、真实格式、通道、耗时、错误）。策略（设置「图片解码」）：

- **自动**：按设备标定选（`NativePolicy` + `ChannelCalibration`：首次各跑一次原生/软解，之后优先快的）；
- **硬件**：系统 `ImageDecoder`，失败或超限时直连 `MediaCodec`；
- **软件**：libavif / libheif / jxl 等，兼容性最好。

`BitmapBudget` 按进程可用内存算画布上限；超了先降采样，再降位深，最后才报错，不 OOM。**超过堆 1/3 的文件**不再整个读进 Java 堆，改用 2048px 系统缩略图预览并在徽标里说明（日志 `[Viewer] 文件 xMB 超过 yMB，显示预览`）。

`DecodeCache`（`av/data`）：LRU，容量 `maxMemory/4`，夹在 48–192 MB；位图解码完立即进缓存（元数据随后补）；`onTrimMemory(UI_HIDDEN)` 清空、`RUNNING_LOW` 减半。实况照片检测复用解码时同一份字节，结果进缓存（每张 JPEG 不再读两遍）。

动图：`ZoomableImage` 由组合强引用 `Drawable.Callback`（框架只存 WeakReference，GC 后动图停帧）；HEIF 序列 / JXL 动画实现 `ReleasableDrawable`，离开、被替换或解码被取消时释放 retriever / 线程 / 原生解码器。这两项只做了静态检查（模拟器库里没有动图，〔10-optimise〕）。

### 6.2.1 超高像素区域切块解码（`TileDecoder`）vs `RGB_565` 适用边界（1.5.3）

2 亿像素（`16384×12288`）整帧解码需 800 MB（`ARGB_8888`）或 400 MB（`RGB_565`），远超 Android `RecordingCanvas` 100 MB 单图上限与 GPU `GL_MAX_TEXTURE_SIZE`。1.5.3 采用与系统相册一致的**「`ARGB_8888` 底图 + 统一 `TileDecoder` 金字塔按需切块」**架构，并明确 `RGB_565` 的唯一适用边界：

| 维度 | `TiledRegionDecoder`（JPEG/PNG/WebP/HEIC） | `AvifTiledRegionDecoder`（AVIF） | `RGB_565` 降位深兜底 |
| --- | --- | --- | --- |
| 触发条件 | 静态 JPEG/PNG/WebP/HEIC（HEIC API 31+）且满足统一大像素阈值 **`>24 MP` 或单边 `>6000 px`**（1.5.11 由旧 `>12 MP / >4096px` 抬升，常规小图/12MP 照片不再触发切块并记 `[Tile] skip`） | 静态 AVIF（`grid` 或单帧）且满足同一 **`>24 MP` 或单边 `>6000 px`** 阈值 | 仅不支持区域解码的非透明整帧格式（JXL / TIFF / RAW 等）超 `ARGB_8888` 预算时，以及网格缩略图管线 |
| 打开方式 | `ParcelFileDescriptor` 流式创建原生 `BitmapRegionDecoder`（不读整文件进堆，解除 `heapCap` 限制） | 主路径：`FileChannel` 仅读 `meta` 盒解析 ISO BMFF `grid`（`pitm/iinf/iloc/iref/iprp/irot/imir`，1.5.11 补盒数量边界保护），按视口随机 `seek` 读取单个 `av01` 子块（几 KB–几十 KB）；兜底：非 `grid` 单帧超大 AVIF 放大 `>1.25×` 时切片落盘 `cacheDir/avif_tiles/` | 整帧按 `BitmapBudget` 降采样 / 降位深 |
| 解码引擎 | 平台原生 `BitmapRegionDecoder`（`TileExecutorPool` 有界 2 槽线程亲和池串行保护） | 复用单个已预热 `MediaCodec("video/av01")` + `GlFrameReader`（跨块 `flush()` 零重建，单块 `1024×1024` 实测 `21–36ms`）；10/12-bit、4:4:4、Alpha 或异常自动无损封装单图 AVIF 回退 `avif-coder`（libavif/dav1d）单块软解 | 对应软解器 |
| 切块与缓存 | 输出切块 `512×512`，采样金字塔 `1/2/4/8/16`，自适应有界 LRU（低内存 **`16 MB`** / 标准 **`36 MB`**） | 同 `512×512` + `1/2/4/8/16`；单块 `>512px` 时采用原始网格块 + 输出切块双层 LRU（严格遵循自适应上限 `16/36 MB`） | 整图受 `DecodeCache` 管控 |
| 交互与缩放 | `maxScale = max(6f, (srcMaxDim / viewMinDim) * 1.5f).coerceAtMost(32f)`，三段式双击 `1× → 4× → 1:1 → 1×`，`scale > 1.25×` 自动零缝叠加切块并禁止触发整图全分辨率重解 | 与左侧共用统一 `TileDecoder` 接口与 `ZoomableImage` 渲染管线 | 常规最大 6× |
| 1.5.3 实测 | 200MP `16384×12288` JPEG：`decode-fast=277ms`，1:1 切块 `sample=1 tiles=24 memMB=36.0`，进程总 PSS `266 MB`，14px 微文字与 2px 棋盘格锐利清晰 | 50.3MP `8192×6144`（48 块 `1024×1024` Grid AVIF）：底图 `722ms`，复用 `c2.android.av1.decoder` 单块 `21–36ms`，`sample=1 memMB=36.0`，总 PSS `208 MB`，跨 4 块接缝 13px 微文字零错位 | — |

## 6.3 查看器能力

| 能力 | 实现 |
| --- | --- |
| 缩放 / 双击 / 平移 | `ZoomableImage`（自绘 matrix，边界回弹）；变换用 `snapshotFlow` 外抛，捏合不再每帧重组 |
| 旋转 | 0/90/180/270，**只改显示**，不写 EXIF、不改文件〔11-final〕N7；1.6.1 改为单调累计角度 + `ZoomableImage` 内 `Motion.smooth(MEDIUM)` 连续 cos/sin 拟合缩放动画（零切角零跳变） |
| 全屏左右滑翻页 | 移除旧 48dp 边缘限制：未放大（`scale <= 1.02f`）时**全屏任意位置左右滑**平滑切换上一项/下一项（支持跨图片/视频/音频无缝切换）；放大后先平移，推至边缘继续横滑翻页；外层 `PointerEventPass.Final` 兜底播放器/错误页 |
| 书签 | 底部悬浮 Dock（横屏右上角）恢复书签按钮，读写 `BookmarkStore` 并实时同步到媒体库「书签」媒体库 |
| 动图/实况、自适应 HDR 与左上角徽标 | 左上角徽标栏按需显示 **`HDR`**（或关 HDR 时的 `HDR（已关）`）与可点击 **`动图`** 光学毛玻璃胶囊；2.2.6 重构 **`DisplayHdrCapability`** 拆分面板能力 `canRenderTrueHdr` 与实时观测 `hdrSdrRatio`（API 36+ 用 `display.highestHdrSdrRatio > 1.08f`，API 34–35 按 `display.isHdr && supportedHdrTypes.isNotEmpty()` 且仅拦截假 HDR LCD，彻底打破空闲 `hdrSdrRatio=1.0f` 导致真 HDR OLED 永远无法提亮的死锁），Pager 内由 `AvViewerHost.ViewerHdrWindowEffect` 单一权威写 `COLOR_MODE_HDR` / `desiredHdrHeadroom`（真 HDR 态跳过 8-bit SDR 瓦片覆盖防放大熄灭 HDR，新增 PNG `cICP` PQ/HLG 识别，10-bit SDR AVIF 保持零误报），非 HDR 屏或关 HDR 时经目标色域 MaxRGB BT.2390 映射通透明亮呈现；JXL / WebP / GIF 动图播完自动复原 Dock 播放三角图标 |
| 删除 | 默认 `createTrashRequest`（进「最近删除」）；从最近删除进入时 `permanentDelete = true` 走 `createDeleteRequest` 永久删除；Android 10 处理 `RecoverableSecurityException` |
| 重命名 | API 30+ `createWriteRequest` 后改 `DISPLAY_NAME`；29 用异常里的授权动作〔11-final〕6e |
| 更多菜单（毛玻璃） | 图片查看器右上角三点菜单通过 `GlassOverlayContainer` + `GlassDropdownMenu` 呈现实时毛玻璃背景（1.6.1 `MutableTransitionState(false)` 修复首次展开动画缺失）；包含加入媒体库、另存为、重命名、复制图片、复制文件路径、重新解码；不含「速度：***ms」、动图帧率开关、「隐藏」与「用其他应用打开」 |
| 信息面板（Dock「详细信息」） | 1.7.0 升级为 **`GlassBottomSheet(fullScreen = true)` 默认全屏毛玻璃详情页**（横竖屏居中 `widthIn(max=720.dp)` + 顶右关闭按钮），汇总准确格式（修复 `MetaExtractor` 有符号字节嗅探缺陷并透传 `knownFormat`、统一流式 `collectStreaming`）、`解码方式`、`解码耗时`、全格式简洁统一 `解码说明`、EXIF **「焦段」**（有理数安全解析，如 `5.7mm（等效 26mm）`）、**「实况协议」**（1.7.0 新增，如 `小米 / Redmi / POCO (XIAOMI_HYPEROS_V2)`）、尺寸、位深、色域/HDR、码率、路径；有 `ACCESS_MEDIA_LOCATION` 时 `setRequireOriginal` 读原件拿 GPS；已彻底移除「显示分辨率」与位置「来源」提示 |
| 360° 全景照片（2.1.0） | `PanoramaProbe` 流式 128KB 解析 GPano XMP（属性与子元素双语法）+ OEM EXIF 与 2:1 手动切换；`Panorama360View` 基于零依赖 OpenGL ES 2.0 球面渲染（360° 拖转惯性、FOV `35°–110°` 捏合缩放、双击复位、可选陀螺仪体感随屏幕旋转重映射、`GL_MAX_TEXTURE_SIZE` 自适应缩放、`RENDERMODE_WHEN_DIRTY` 静置省电），顶栏提供可点击 `360°`/`陀螺仪` 胶囊，全景模式自动锁定 `HorizontalPager`，`MetadataSheet` 展示投影/初始视角/拼接软件 |
| 实况照片 | 见 6.5 |
| 屏幕方向 | 设置「屏幕方向」只在查看器/播放器里生效，离开时还给系统 |
| 历史 | 默认关；开启后主页显示「最近打开」入口；隐藏媒体打开严格不写入历史 |

## 6.4 播放器

`PlayerScreen`：Media3 `ExoPlayer`，播放/暂停、进度、快退/快进 10 秒、倍速、旋转、循环、缩放模式、轨道信息与媒体信息面板。

- **悬浮圆角光学毛玻璃胶囊 Dock、锁屏自动沉浸与零拷贝视频通道（1.6.0 升级）**：毛玻璃启用时视频走 `TextureView`（DV Profile 5 走 `DolbyVisionTextureView`），纯色/低内存/关闭模糊模式常规视频自动切至硬件零拷贝 **`SurfaceView`**（隐藏 HUD 时 0 HWUI 帧）；`.glassSource(playerHaze, enabled = ...)` 仅在控制栏/菜单/解锁胶囊可见时启用（隐藏即释放 1080×2400 离屏 RenderNode，GPU p50 降 93%）；新增 `PlayerLockLogic` 锁屏自动沉浸（2.5s 自动隐藏解锁胶囊、轻触唤出/再隐、全沉浸系统栏）。右上角提供**书签按钮**（支持视频与音频，写入 `BookmarkStore`）与更多菜单（加入媒体库、隐藏、音轨、字幕、睡眠定时、调试 HUD 等）。
- **视频「拍摄机型」解析**：`MediaProbe` 解析 MP4/MOV 的 `moov/meta/keys+ilst`（`com.android.manufacturer` / `com.android.model` / `com.apple.quicktime.make` / `com.apple.quicktime.model`）、`udta` 及 Media3 `MdtaMetadataEntry` 元数据，提取厂商与机型并在视频媒体信息面板中展示「拍摄机型」。
- **真实实时视频/音频码率（`av/media/LiveBitrateTracker.kt`）**：新增 `LiveBitrateTracker` + `LiveBitrateRenderersFactory` + `MeteringExtractorsFactory`，按滑动时间窗统计解封装/解码后的真实视频与音频字节流速率（`[HUD] live source=player|motion vBitrate=… aBitrate=…`），在视频播放器调试 HUD 与实况照片 HUD 中均实时跳变反映 VBR 码率波动，不再写死容器平均码率。
- **杜比视界 Profile 5 色彩还原、10-bit HEVC 校验与旋转/画幅修复**：
  - 当 `MediaProbe` 检测到杜比视界 Profile 5（`dvProfile == 5 && blCompat == 0`）且设备无硬件 DV 解码器时，解封装层将轨道 MIME 从 `video/dolby-vision` 改写为 `video/hevc` 交给普通 HEVC 解码器输出到 `DolbyVisionTextureView`（`av/ui/DolbyVisionTextureView.kt`），由自研 OpenGL ES 2.0 片段着色器实时完成 `IPTPQc2 → LMS → PQ EOTF → BT.2020 → BT.709 → sRGB` 色域与色调映射（日志 `[Player] DV Profile 5 GLES IPTPQc2→sRGB 渲染管线已就绪`），彻底消除绿/紫偏色；1.6.0 修复旋转与 `VideoSize` 竞态（新增 `ensureEglSurfaceMatchesView` 重建守卫与 SAR 感知零分配 `computeViewport`），实测 `0°` 与 `90°` 旋转 DV Profile 5 横竖屏均精准无拉伸；1.7.0 将硬件 DV / HDR10 / `DolbyVisionTextureView` `SurfaceView` 彻底移出 `Modifier.glassSource(playerHaze)` 与祖先 `graphicsLayer` 并去重表面绑定（`attachedDvPairRef`），彻底消除点击显隐控件时的视频抽动（横竖屏实测中心像素 `0.0` RGB 差、`0` 次 `surfaceChanged`）；`MediaInfoSheet` 同步升级 `GlassBottomSheet(fullScreen = true)` 默认全屏显示。
  - `MediaProbe` 解析 HEVC/DV 位深与 Profile，`MediaCapability` 校验硬件 HEVC 解码器是否声明 `CodecProfileLevel.HEVCProfileMain10`，遇到 10-bit HEVC 但硬解仅支持 8-bit Main 的设备（如 Android 14 x86_64 模拟器 `c2.goldfish.hevc.decoder`）自动跳过硬解回退软解/FFmpeg，避免 `Error 0xe` 崩溃。
- **电影音频全识别与内嵌 FFmpeg 软解（2.1.0）**：`MediaProbe` 新增 MP4 `moov/stsd` 音频 FourCC（含 `dec3` JOC Atmos）与 MKV EBML `0x86` `CodecID` 深度探测，叠加 `PlayerScreen` 实时 `onTracksChanged`（`MediaInfoTrackMerger`）回填与统一 `MediaCapability.codecLabel` 彻底消除 `unknown`/`X-UNKNOWN`；重编 16KB `-Os` FFmpeg 并补齐 `nextlib` `FfmpegLibrary`/`FfmpegAudioDecoder` 映射，完整内嵌 AC-3、E-AC-3、Atmos、TrueHD、MLP、DTS/DTS-HD/DTS:X、ALAC、FLAC、Opus、Vorbis、MP1/MP2/MP3、AAC/LATM、PCM（含 Blu-ray/DVD PCM）与 WMA/WMA Pro/WMA Lossless 软解；`MediaInfoSheet` 实时展示实际生效音频解码器名称（如 `ffmpegLavc63.1.101-eac3`）。
- **FFmpeg 惰性兜底**：`PlayerScreen` 惰性检测 `libffdemux.so`（`hasFfmpegDemux`），仅当库可用且为 ASF / MPEG-PS / 含视频轨的 Ogg 时启用 `FfmpegMediaSourceFactory`，纯音频 Ogg 及无 `libffdemux.so` 架构统一回退 Media3 默认解封装，避免 `UnsatisfiedLinkError`。探测失败显示错误页（重试/返回）。
- **视频后台与息屏继续播放（1.7.3 新增）**：设置「查看器 → 视频后台与息屏继续播放」（`background_video_play`，默认关）；关闭时维持 `ON_STOP` 自动暂停并保存断点；开启后 `PlayerScreen` 动态启用 `player.setWakeMode(C.WAKE_MODE_LOCAL)`，在 `ON_PAUSE` 预启动 `VideoBackgroundService`（`foregroundServiceType="mediaPlayback"`，避免 Android 14/15 `ForegroundServiceStartNotAllowedException`），`ON_STOP` 时若仍在播放则保持续播并对全部管线（`SurfaceView`/`TextureView`/`DolbyVisionTextureView`）执行 `clearVideoSurface()` 避免离屏解码器阻塞，切回前台/亮屏（`ON_START`/`ON_RESUME`）立即停止前台服务并无缝重绑视频表面同步复画；退出播放器（`Back`/`onDispose`）无条件释放播放器并停止服务。
- **全格式视频旋转双层丝滑动画、防熄屏、精简编码徽标与全格式续播（1.6.0–2.2.0）**：
  - **2.2.0 双层旋转动画（严格保持 1.7.0 非旋转态零抽动红线）**：非旋转态视频画布、`SurfaceView` 与 `DolbyVisionTextureView` 保持零 `graphicsLayer`/零 `HazeNode` 父链；整机横竖屏切换由 `MainActivity` `ROTATION_ANIMATION_ROTATE` + `VideoSurfaceContainer`（`TextureView.getBitmap` / `SurfaceView` API 29+ 异步 `PixelCopy` 35ms 超时兜底）与 `DolbyVisionTextureView` 的 `captureFrameSnapshot()` 驱动，在临时浮层执行 **`320ms Motion.smooth` 旋转弧（`±90°→0°`）+ 比例自适应缩放**并在新方向稳定后 `80ms` 淡出；同时新增全格式 **60/120fps 画面内 90° 平滑旋转**（`DolbyVisionTextureView.setAnimatedRotation` 在 GL 线程驱动 `uRotMatrix` + 视口内接拟合零重建 EGL；`VideoSurfaceContainer` `TextureView` 驱动 `Matrix` + 紧跟 `tv.invalidate()` 确保暂停/播完帧同步重绘，`SurfaceView` 在 `0°` 保持 100% 硬件直出、仅非 `0°` 无缝切 `TextureView`）；手机端在更多菜单新增「旋转 90°」且大屏 `sw>=600dp` 底栏常驻 `RotateChip`，旋转文案全部纳入 10 国语言 `strings.xml`，并修复 `LocaleHelper` 用空 `Configuration()` + `applyOverrideConfiguration` 防止锁死横屏后的 `orientation` 状态。
  - 横屏三点菜单自动预留 88dp 避让底栏、底栏倍速按钮自动向上展开且 `MediaInfoSheet`/`MetadataSheet` 对称居中；视频横竖屏播放期间双重施加 `FLAG_KEEP_SCREEN_ON` 与 `view.keepScreenOn` 阻止熄屏（暂停/结束/退出立即清除）；左上角编码徽标经 `VideoBadgeFormatter` 精简为 `H.265 · AAC` / `Dolby Vision · E-AC-3`；`ResumePolicy` + `AppViewModel.awaitResumeTarget` 支持全视频格式与短片精准续播。

## 6.5 实况照片（7 品牌单文件解耦引擎，1.7.0–1.7.1）

仅兼容**单文件嵌入实况照片**（覆盖 JPEG / HEIC / AVIF 容器，`MotionPhoto.isCandidateFormat`，完整协议规范与 57 样张清单见 `tools/e2e/motion_samples/MOTION_PHOTO_SPEC.md`）：

- **统一流式底座与盒校验（`av/media/motion/`）**：`MotionSource` 统一抽象 `FileChannel`（零整文件入堆，支持 8K/100MB 实况）与 `ByteArray`；`IsoBmffBoxWalker` 通过 `FileChannel` `seek` 遍历顶层盒（正确处理三星 S23U `meta` 位于 1.77MB 之后与 16B 扩展长度 `mpvd`）并硬拒绝多帧动图序列（`msf1`/`avis`/顶层 `moov`）；`Mp4BoxValidator` 严格验证内嵌 MP4 同时包含合法 `ftyp` 视频 brand + `moov`/`moof` + `mdat`（含 64-bit `mdat`），并在 `hasMoov && hasMdat` 后遇到第二 `ftyp`（如 OPPO ColorOS 16 双流副 MP4 / 三星 One UI 7 `AutoPlay`）或最大 16KB 尾部 SEF/`LIVE_`/vivo `uuid` 私有盒时精准止步裁切，彻底移除曾误杀 Google Pixel 6（5,635B EOI 间隙）的 128B 固定间隙限制。
- **8 路防耦合策略管线（`MotionPhotoStrategies.kt`，硬拒 `MotionPhoto <= 0`）**：
  1. `HuaweiHonorLiveFooterStrategy`（华为 HarmonyOS 60/40/20/80B `v6_f`/`v3_f31_c` + ±64B `ftyp` 偏移校准与荣耀 MagicOS `v2_f`/`HiHonor_OfflineData` 的 JPEG 及 HEIC `'free'` 盒，严格按 `v2_f`/Make 区分防耦合）；
  2. `IsoBmffMotionStrategy`（HEIC `mpvd` 与三星 S20/Smart-Switch `sefd` 裸 MP4，免疫异常 XMP `Item:Length`）；
  3. `OppoOLiveJpegStrategy`（OPPO ColorOS 15 `jxrs` / ColorOS 16 双流 OLive `OpCamera:`/`ns.oplus.com` 严格守卫，优先 `dirLength` 再试 `opLength`，防止一加 GCam 误归 OPPO）；
  4. `VivoSingleJpegStrategy`（vivo OriginOS `VCamera:`/`ns.vivo.com` 单文件 `Container:Directory` + 16KB 尾探裁切 `vivoMediaExtInfo`/`cameralbum!` `uuid`）；
  5. `XiaomiJpegStrategy`（优先于三星 SEF，严格 `Xiaomi/Redmi/POCO` 或 `MiCamera:` 守卫，覆盖 MIUI/HyperOS 双重 SEF+V2、UltraHDR 混合、AV1 与 **8K 7680×4320 HEVC** 而不与三星耦合）；
  6. `SamsungSefJpegStrategy`（三星旧版无 XMP SEFT `0x0A30` 与 One UI 5–7 `mpv2`/`mpv3`，精准剥离 56B–605KB SEF/`AutoPlay` 尾部）；
  7. `GoogleStandardJpegStrategy`（Pixel V1 `MicroVideoOffset`、V2 属性与 `<rdf:li>` 子节点语法、UltraHDR 3 项 GainMap+MotionPhoto 与一加 GCam）；
  8. `GenericTailScanFallbackStrategy`（128MB 上限 + 严格 `Mp4BoxValidator`）。
- **零拷贝流式播放与 8K 兼容（`MotionPhotoSliceDataSource.kt`、`MotionPhotoPlayer.kt`）**：可定位文件优先经 Media3 `MotionPhotoSliceDataSource` 直接在 `[offset, offset+length)` 切片内零拷贝流式播放（不可定位时才回落 `MotionPhoto.extract` 裁切至 `cacheDir/motion/`）；播放器启用 `DefaultTrackSelector`（`setExceedVideoConstraintsIfNecessary(true)` + `setExceedRendererCapabilitiesIfNecessary(true)`）与 `EXTENSION_RENDERER_MODE_ON` + 解码器回退，流畅覆盖 8K HEVC、10-bit HEVC 与小米 AV1，并按 `pixelWidthHeightRatio` 与 `unappliedRotationDegrees` 校正画幅。

两个历史 FileProvider 坑仍需谨记（ADR-43、ADR-44）：只注册了 `.fileprovider` 时回落抽取会报 `Couldn't find meta-data for provider`；注册两个同 class provider 时会报 `The authority … does not match`。

## 6.6 外部打开与分享（2.2.0 全格式零劫持升级）

- **五组精准 Intent Filter（`AndroidManifest.xml`）与零劫持边界**：除标准 `image/*`、`video/*`、`audio/*` 外，2.2.0 新增非媒体前缀容器 MIME（`application/x-matroska`、`application/ogg`、`application/vnd.rn-realmedia` / `vnd.rn-realmedia-vbr`、`application/mxf`、`application/x-flac`、`application/vnd.ms-asf`）以及仅限 `data/MediaExtensions.kt` 严格媒体白名单的 `content://` 与 `file://` `pathPattern`（覆盖 `.jxr/.wdp/.hdp/.jxl/.avif/.hif`/全系 RAW/小众视频 `.mkv/.m2ts/.mts/.ts/.flv/.f4v/.rmvb/.rm/.vob/.mxf/.ogv/.asf/.wmv/.divx/.mpg/.mpeg/.m4v`/音频 `.flac/.ape/.opus/.oga/.mka/.ac3/.eac3/.dts/.thd/.mlp/.wv/.dsf/.dff/.aif/.aiff/.caf/.wma`），严禁注册裸 `application/octet-stream` / `*/*`，实测 `.pdf/.zip/.apk/.txt/.docx` **0 误劫持**。
- **3 层外部 Intent 分派（`GalleryViewModel.itemForUri`）**：`ACTION_VIEW` / `ACTION_SEND` 进来的 Uri 先过 `ShareUtil.isPrivateUri` 防护；在 IO 线程读取 `OpenableColumns.DISPLAY_NAME` 并按 **① `MediaSniffer.peek` 魔数探测**（支持 `content://` 与 `file://`，2.2.0 补齐 `.RMF`/MXF/M2TS 192B/APE/WavPack/DSF/DFF/AIFF/CAF/AC-3/E-AC-3/DTS/TrueHD 魔数）→ **② `MediaExtensions` 白名单扩展名** → **③ `contentResolver.getType` MIME 兜底** 精准路由至看图页/视频播放器/音频播放器，彻底修复文件管理器以 `application/octet-stream` 打开 `.mkv`/`.jxr`/音频时误进看图页报错。
- 冷启动进来的，查看器返回直接 `finish()` 回到调用方；Activity 重建（`savedInstanceState != null`）时不重放已关闭的外部 intent；`configChanges` 覆盖 orientation/screenSize/smallestScreenSize/screenLayout/keyboardHidden/uiMode/density/fontScale/locale/layoutDirection。VIEW 去掉了 BROWSABLE。
- 分享：`ACTION_SEND_MULTIPLE` + `FLAG_GRANT_READ_URI_PERMISSION`，一次最多 500 项（Uri 列表走 binder；`AppShell.kt` 注释估算 500 项约 220 KB，远低于 1 MB 事务上限）。全选 12,000 张再分享以前是 `TransactionTooLargeException` 崩在主线程，现在提示「一次最多分享 500 项」〔10-optimise〕。

---

# 7. 毛玻璃主题与动效

## 7.1 风格与配色

两种风格（`ThemeStyle`，设置「外观 → 风格」，DataStore `theme_style`）：

- **毛玻璃 GLASS（默认）**：页面背景是近黑/近白底上叠两团柔和色光（青绿 `#7BD8B4` + 蓝）；顶栏、悬浮导航胶囊、多选操作条、查看器顶栏与程序坞用 Haze 实时模糊背后滚过的内容；卡片是静态玻璃色。
- **纯色 SOLID**：基础色与 3fbb87e 完全相同（深色主色 `#7BD8B4`、背景 `#0F1113`、表面 `#16181B`；浅色主色 `#00695C`、背景 `#F7FAF8`），栏位不透明，底部是 M3 NavigationBar。

两种风格都补齐了 M3 的容器色阶（`surfaceContainer*`、`surfaceDim/Bright`）和 `secondaryContainer`（中性灰 + 青绿）：M3 默认偏紫的 `#2B2930`、`#4A4458` 会漏到弹窗、底部面板、分段按钮、开关轨道上〔8-polish〕#3。毛玻璃配色在纯色基础上 `copy()`：深色背景 `#0B0D10`、表面 `#14171B`、错误色 `#FF9E96`；浅色背景 `#F3F6F5`、主色 `#00574C`、错误色 `#9C1C15`（为了 7.5 的对比度下限）。所有颜色走 `MaterialTheme.colorScheme` / `LocalGlass`，不写死白色。

## 7.2 设计令牌（`GlassSpec`，`ui/theme/Glass.kt`）

`base` = 深色 `#14171B` / 浅色白色。为增强全局毛玻璃通透感，已下调各层着色不透明度并取消滚动暂停遮罩：

| 令牌 | 深色 | 浅色 | 用途 |
| --- | --- | --- | --- |
| `barTint` | base × 0.62 | base × 0.60 | 模糊时顶栏/底栏/同窗三点菜单着色 |
| `fallbackTint` | 0.88 | 0.90 | 不模糊时栏位着色 |
| `pillTint` | `#1A1E23` × 0.78 | 白 × 0.80 | 内容内部小浮层（年份气泡、筛选胶囊） |
| `cardTint` | 0.48 | 0.52 | 静态卡片（设置分组、空状态） |
| `dialogTint` | 0.72 | 0.76 | 弹窗/底部面板 |
| `hairline` | 白 12% | 黑 8% | 玻璃边缘发丝线（0.75dp） |
| `highlight` | 白 8% | 白 70% | 上沿高光渐变 |
| `barBlur` / `pillBlur` | 24dp / 20dp | 同 | 模糊半径 |
| `inputScale` | 0.5 | 同 | 模糊输入缩到 1/2（离屏缓冲只有 1/4 像素） |
| 弹窗根模糊 | 18dp | 同 | 弹窗/底部面板打开期间模糊应用根节点 |

修饰符：`glassSurface(state, shape)`（栏位/胶囊/面板/菜单/年月气泡）、`glassCard()`、`glassPill()`、`glassBackdrop()`；容器 `GlassScaffold` 内置同窗口 `GlassMenuHost` + `GlassMenuOverlay` + `GlassScrubOverlay`（均位于 `glassSource(haze)` 兄弟节点），使主页/照片/视频/音频三点 `GlassDropdownMenu`、滚动条拖动年月气泡、以及视频/音频播放器底部悬浮胶囊 Dock 全部复用与顶栏一致的实时毛玻璃（毛玻璃模式）或纯色背景（纯色模式），消除跨窗 Popup 失糊割裂感。

## 7.3 始终实时模糊（更新，取代旧 7.4「滚动时暂停模糊」）

```kotlin
blurActive = style == GLASS && SDK_INT >= 32 && !powerSave && !lowRamDevice && !reduceEffects
```

- 取消滚动时暂停模糊（`alwaysBlur = true`）与 `pausedVeil` 半透明遮罩：`glassSurface` 在 `blurActive` 为真时无论静止还是滚动均保持实时毛玻璃（保留 `ReportGlassScrolling` 签名兼容调用方）；日志 `[Theme] style=GLASS dark=… blur=true alwaysBlur=true barAlpha=0.60`。
- API 29–31、省电模式、低内存设备、「降低特效」仍退回 `fallbackTint`；弹窗/底部面板模糊应用根节点；视频与音频播放器通过 `TextureView` / 氛围光晕实现顶栏、悬浮胶囊 Dock 与三点菜单的实时毛玻璃模糊（实况照片原位播放期间查看器顶栏保持简洁不模糊）。

## 7.4 性能规则：滚动时暂停模糊（ADR-29）

一直实时模糊时，每条玻璃栏每帧都要把整块内容的 display list 重放进自己的离屏层再模糊。只有 RenderThread 的 issue 阶段变长：中位 1.3 → 3.0 ms，p90 2.2 → 4.5 ms；输入、动画、布局、record、sync 都不变〔7-glass〕。试过的方案（每组 3 对交替 A/B，相对 3fbb87e）：

| 探针 | 方案 | janky Δ | p90 Δ |
| --- | --- | --- | --- |
| p1 | 一直模糊（24dp，噪点 0.03） | +1.4 | **+8.7 ms** |
| p2 | 毛玻璃布局 + 「降低特效」（不模糊） | −0.8 | 0 |
| p3 | 输入缩到 0.5、无噪点 | ≈ +0.6 | +6.7 ms |
| q1 | 只模糊顶栏 | −1.0 | +7.3 ms |
| q0 | 一直模糊（i1 构建） | +0.9 | +6.7 ms |
| q2 | **内容滚动时暂停模糊**（采用） | +0.5 | +2.0 ms |

结论：玻璃布局、半透明和多出来的组合本身不花钱（p2），花钱的是滚动中的模糊。最终实现：

- 网格/列表调用 `ReportGlassScrolling(state)`，把 `isScrollInProgress` 写进 `LocalGlassScrolling`；`glassSurface` 在 Haze 的 `block` 里读它设 `blurEnabled`，**不触发重组**，只让这一个节点更新。暂停期间 Haze 画的 `fallbackTint` 设成与 `barTint` 相同，所以切换只是「糊/不糊」，对比度下限不变。
- 暂停时叠一层同色雾（`pausedVeil`）：90 ms `LinearOutSlowIn` 淡入、220 ms `FastOutSlowIn` 淡出，由 `Animatable` 驱动、**只在 `drawBehind` 里读**。合成后深色 0.90、浅色 0.92 不透明，不再露出清晰的格子缝和文字；实测 α ≈ 0.90〔8-polish〕#2。没有渐变模糊半径：滚动中的模糊帧正是破坏门槛的原因。
- 列表在滚动中被移除（切页签）时把暂停状态复位为 false。

最终门槛（6 对交替 A/B，相对 3fbb87e）：verify 态 janky **+0.19** 点、p90 **+2.0 ms**；fresh 态 +0.49 / +2.0 ms，门槛 +1.5 点 / +5 ms 内〔7-glass〕。视觉打磨之后再测：verify +0.97 / +3.0 ms，fresh −0.09 / +0.75 ms，仍在门槛内；把雾、导航保护层、新滚动条全部关掉的消融构建测不出差别，判为 run-to-run 噪声〔8-polish〕。

## 7.5 对比度下限

规则（`Glass.kt` 注释）：按最坏情况算——深色玻璃下是纯白内容、浅色玻璃下是纯黑内容，sRGB 合成后算 WCAG 对比度。深色 ≥ 0.80、浅色 ≥ 0.76 时 onSurfaceVariant 文字仍 ≥ 5:1、onSurface ≥ 7:1。文字下面的玻璃永远不低于这两个值；不模糊时提到 0.94/0.95。

最坏情况计算值〔8-polish〕Contrast：

| 玻璃栏上的文字 | 改前 | 现在（静止） | 现在（暂停 + 雾） |
| --- | --- | --- | --- |
| 浅色主色（取消/全选） | 3.71（`#00695C`） | **4.77**（`#00574C`） | 7.11 |
| 浅色错误色（删除） | 3.66（`#B3261E`） | **4.54**（`#9C1C15`） | 6.78 |
| 深色错误色 | 4.19（`#FF8A80`） | **4.82**（`#FF9E96`） | 6.85 |
| 深色主色 `#7BD8B4` | 5.61 | 5.61 | 7.98 |
| 深色未选中开关（拇指 vs 轨道） | 1.17 | **8.35** | — |

截图采样的典型值都 ≥ 4.5:1（深色标题压在移动的亮格子上 11.8，浅色标题 14.1，浅色删除 6.4 等，〔7-glass〕Contrast）。

## 7.6 三键导航区

窗口关掉系统的导航栏对比度遮罩（`isNavigationBarContrastEnforced = false`，透明导航栏），由 `GlassScaffold` 的 `NavButtonsProtection` 画保护层，只在 `WindowInsets.tappableElement.bottom > 0`（三键导航）时画：毛玻璃是 20dp 渐隐到背景色 0.90、再到 0.97；纯色是不透明背景色。画在内容之上、栏位之下，不接触摸。弹窗与底部面板的窗口同样关掉遮罩。以前浅色下是一条几乎不透明的白带、深色下是半透明黑带，按钮下透出清晰的文字〔8-polish〕#1。手势导航不变。

## 7.7 动效令牌（`ui/theme/Motion.kt`）

时长 `SHORT 150` / `MEDIUM 250` / `LONG 350` ms；曲线 `Standard (0.2,0,0,1)`、`EmphasizedDecelerate (0.05,0.7,0.1,1)`（进入）、`EmphasizedAccelerate (0.3,0,0.8,0.15)`（离开）；弹簧 `press`（阻尼 0.6）、`pop`（0.55）、`indicator`（0.8，MediumLow）。不再在各处写 `tween(180)` 之类的字面量。

| 场景 | 实现 | 令牌 |
| --- | --- | --- |
| 底部页签切换 | Material fade-through：旧页 90 ms 淡出，新页延迟 90 ms 淡入 + 0.97 → 1 | 210 ms Standard |
| 进入 / 退出详情页 | X 轴共享轴：位移 1/6 宽 + 淡入；返回位移 1/8 + 淡出 | enter / exit |
| 打开 / 关闭查看器 | 淡入 + `scaleIn(0.92)`；关闭淡出 + `scaleOut(0.96)`，下面的页直接在底下 | enter(MEDIUM/LONG) / exit |
| 顶栏 普通 ↔ 多选 | 纵向错位淡入，「已选择 N 项」数字纵向滚动 | `titleSwap` |
| 底栏 导航 ↔ 操作条 | 从底部滑入/滑出 | `barSwap` |
| 悬浮导航指示器 | 一块胶囊在各项之间弹簧滑动；图标实心/描边 Crossfade | `indicator` |
| 按压反馈 | `Modifier.pressScale`（Animatable 只在 graphicsLayer 里读）：导航项、操作项、相簿卡、文件夹/音频行；**格子不用** | `press` |
| 查看器顶栏 / 程序坞 | 单击画面滑入/滑出 + 缩放 | `chromeTop*` / `chromeBottom*` |
| 弹窗背景模糊 | 0 ↔ 18dp | MEDIUM Standard |
| 年份气泡 | 从滚动条一侧 `scaleIn(0.8)` + 淡入，700 ms 后收起、收起期间保留文字 | `pop` / exit |
| 多选勾选 | 只在多选模式组合；首次组合不播 | `pop` |
| 列数变化 | 网格 0.985 → 1 回弹 | MEDIUM Standard |
| 缩略图 | 无 crossfade、无逐格动画、无逐格裁剪 | — |

录屏帧（〔11-final〕4f）：页签切换约 170 ms 交叉淡化、导航胶囊滑动；关闭查看器约 180 ms 淡回网格。

「降低特效」关掉按压缩放、气泡弹出等装饰动效（切页仍保留最短的淡入淡出）；系统「动画时长缩放」由 Compose 自动遵守。

---

# 8. 性能方法与基线

## 8.1 三条原则

1. **只用 benchmark 包下结论**。debug 包可调试 + 无 R8，ART 不能用 nterp（主线程热点是 `ExecuteSwitchImplCpp`，冷启动约 26% 在做类校验），甩动掉帧约 60%；同一份代码的 benchmark 包约 11–12%〔1-fix23〕。
2. **只比同一会话内交替跑的 A/B**。不同会话、不同模拟器开机时长的绝对数字不可比：同一个 HEAD 在健康模拟器上 verify 态 9.66%，在退化的模拟器上 76–89%〔2-fix1〕〔3-repair〕〔4-profile〕。
3. **先过健康闸门，并钉住编译状态**。后台 dexopt 会悄悄把 verify 变成 speed-profile〔4-profile〕§4。

## 8.2 模拟器健康闸门

模拟器会退化：开机 25–60 分钟后，或做过某些负载（大量硬件位图分配、采 Baseline Profile 的路线要开查看器），连系统「设置」的列表都会掉帧：对照组 janky 从 0.35% 涨到 53–57%（帧间隔 33 ms，`5-jank-fix/ab/s1c-health.csv`），或 76–80%（`4-profile/calib/runs.csv`），而主机 CPU 只有 5–14%〔4-profile〕〔5-jank-fix〕。`adb emu kill` 重启每次都能恢复。

**闸门**（每个测量会话开头 3 次，中途每 2 对 1 次，结尾 2 次）：

| 条件 | 阈值 | 依据 |
| --- | --- | --- |
| 「设置」对照 janky | **≤ 1.4%** | 健康模拟器的对照范围 0.52–1.38%〔4-profile〕；〔11-final〕的闸门 0.52/0.52/0.53% |
| 对照帧数（15 次滑动） | ≥ 550 | 〔4-profile〕§5 |
| 对照时客户机 CPU | ≤ 30%（建议） | 健康 25–29%，退化时 33–37%，比 janky 更早报警〔5-jank-fix〕〔6-jank-check〕 |
| 主机上模拟器之外的 CPU | ≤ 25% | 历次会话实际 4–8%〔5-jank-fix〕 |

〔6-jank-check〕v1 是反例：开机 25–41 分钟时对照 1.29% 仍过了 ≤ 2% 的旧闸门，但两个 App 分组的 janky 都翻倍（10.0 → 18.6%），客户机 CPU 已经 33–36%。

模拟器自带的、真机上不存在的开销（〔4-profile〕§1）：客户机时钟源只有 `hpet`，每次 `clock_gettime` 都陷入，占主线程样本 45%、RenderThread 41%；goldfish 管道往返占 RenderThread 26–30%。所以绝对帧耗时（对照 p50 就有 22 ms）只在与对照相比时才有意义。

## 8.3 编译状态

| 状态 | 含义 | 钉住命令 |
| --- | --- | --- |
| **verify** | `adb install` 之后的样子：解释 + JIT。最能区分代码好坏 | `cmd package compile -m verify -f <pkg>` |
| **fresh** | 模拟「侧载后后台 dexopt 过、只有 APK 自带 profile」 | `am force-stop`；`cmd package compile --reset`；启动一次；`am broadcast -a androidx.profileinstaller.action.INSTALL_PROFILE -n <pkg>/androidx.profileinstaller.ProfileInstallReceiver`；`force-stop`；`cmd package compile -m speed-profile -f` |
| **speed-profile** | 按累积 profile（Baseline + JIT 采样）AOT | `cmd package compile -m speed-profile -f <pkg>` |
| **speed** | 全量 AOT | `cmd package compile -m speed -f <pkg>` |

查当前状态：`$ADB shell dumpsys package dexopt | grep -A2 "\[<pkg>\]" | grep -o 'status=[a-z-]*'`。会话前后各查一次，确认没变。

〔4-profile〕的标定说明了编译状态有多重要（同一个 APK）：verify 13.80%，speed-profile 1.71%，speed 1.34%，只有库规则的 profile 3.52%，空 profile 17.96%；「设置」对照 0.79%。

## 8.4 单次甩动测量（标准协议）

所有轮次用同一个手势原语（`tmp/20261121-verify/scripts/measure.sh` → 各轮 `scripts/run1.sh`）：

```bash
source tools/env.sh
P=com.agallary.benchmark                       # 或 com.agallary.benchmark.<变体>
$ADB shell am force-stop $P
$ADB shell am start -W -n $P/com.agallary.MainActivity >/dev/null
sleep 8
$ADB shell dumpsys gfxinfo $P reset >/dev/null
for i in $(seq 1 15); do $ADB shell input swipe 540 1900 540 500 120; sleep 0.3; done
sleep 1
$ADB shell dumpsys gfxinfo $P framestats > gfx-$P.txt
grep -E "Total frames rendered|Janky frames|percentile|Number Slow UI|Number Slow issue|Frame deadline missed" gfx-$P.txt
$ADB exec-out screencap -p > end-$P.png          # 停下后的画面：检查有没有卡住的空白格
```

「设置」对照用同样的滑动，但上下交替（列表不贴边）：`am start -W -a android.settings.SETTINGS`，`sleep 3`，奇数次 `swipe 540 1900 540 500 120`、偶数次 `swipe 540 700 540 2000 120`。客户机 CPU 用 `/proc/stat` 首行前后两次采样算；主机负载 1 Hz 记录（`scripts/hostlog.ps1`）后按时间戳并入每次运行（`scripts/join.py`）。

## 8.5 交替 A/B 会话

1. 重启模拟器，等 `sys.boot_completed`，再等 load average < 1.0；
2. 两个版本用 `-PbenchVariant=a` / `-PbenchVariant=b` 打包，并排安装（`com.agallary.benchmark.a` / `.b`），**各自先冷启动一次建索引**（每个包有自己的 `timeline_index.db`）；
3. 3 次「设置」闸门 → 钉住两边的编译状态 → N 对（≥ 5–6 对），顺序 A B / B A 交替，每 2 对插 1 次对照 → 2 次收尾对照 → 再查一次编译状态；
4. 报告：每组均值 [范围]、p50/p90/p99、slow UI、帧数；**配对差**（B − A）和「B 更好的对数」。janky 接近 1–2% 的地板时对帧管线相位很敏感，p90/p99/slow UI 更稳〔5-jank-fix〕。

冷启动 A/B（`10-optimise/scripts/cold.sh`）：每次 `force-stop` → `sleep 1.5` → `logcat -c` → `am start -W`（取 TotalTime/WaitTime）→ 等 6 秒 → 从 logcat 取 `first content frame +N`、`cold layout … +N`、`sync reason=startup mode=… took=N`；A/B 交替。

## 8.6 当前基线与历次结果

**1.4.0（f91f603）单臂基线**，模拟器开机后 2–8 分钟，闸门 0.52/0.52/0.53%〔11-final〕3a/3b：

| 状态 | n | janky % 均值 [范围] | p50 / p90 / p99 ms | slow UI | 帧数 |
| --- | --- | --- | --- | --- | --- |
| 「设置」对照 | 9 | 0.60 [0.35–0.88] | 23.1 / 27.1 / 32.2 | 0.8 | 576 |
| verify | 4 | **2.45** [1.41–3.67] | 24.3 / 31.8 / 45.0 | 9.8 | 635 |
| speed-profile | 4 | **1.86** [1.74–2.07] | 20.5 / 27.0 / 33.3 | 1.3 | 630 |

**历次交替 A/B**（benchmark 包，verify 态，健康模拟器；A → B 均值，配对差）：

| 轮次 | 比较 | janky % | p90 ms | 证据 |
| --- | --- | --- | --- | --- |
| 1-fix23 | 2dac2ba → c1ea9bc（5 对，未钉编译状态） | 12.5 → 11.2（5/5） | 48 → 48 | 〔1-fix23〕 |
| 2-fix1、3-repair | 模拟器 GPU 管道已退化（两边都 76–89%），**数据作废** | — | — | 〔4-profile〕Emulator health |
| 5-jank-fix | fe0c41f → 3fbb87e | 9.66 → 5.52（−4.1，5/5） | 47.2 → 34.0 | 〔5-jank-fix〕s6 |
| 6-jank-check | 独立复核同一对 | 10.05 → 5.51；10.00 → 5.89（12/12） | 47–48 → 35–36 | 〔6-jank-check〕 |
| 7-glass | 3fbb87e → 3583ab3 | 6.21 → 6.40（+0.19） | 34.0 → 36.0（+2.0） | 〔7-glass〕 |
| 8-polish | 3fbb87e → 2d43a46 | 6.01 → 6.98（+0.97） | 35.7 → 38.7（+3.0） | 〔8-polish〕v2 |
| 10-optimise | 40d324a → f91f603 | 10.13 → 6.30（−3.83，6/6） | 44.7 → 35.7（−9.0） | 〔10-optimise〕Fling v1 |

注意 10-optimise 的 A 臂（40d324a）是 10.13%，而 8-polish 测同一份视觉代码约 7%：会话之间差几个点很正常，所以只看会话内配对差。10-optimise 在 verify 态的明显改善与 R8 开启优化一致。

**fresh / speed-profile 态**：5-jank-fix 之后各轮都在 1.6–2.6% 之间，A/B 差在噪声内（7-glass +0.49、8-polish −0.09、10-optimise −0.19）。有一个**没查清的残差**：AOT 态下 3fbb87e 比 fe0c41f janky 多 0.5–0.7 点、每轮少 8–10 帧，但 p50/p90/p99 每对都更好；多出来的掉帧是 RenderThread 侧的 slow issue draw commands（每轮 11.5 → 13.3），不是 UI 线程〔5-jank-fix〕〔6-jank-check〕。

**冷启动**〔10-optimise〕（A = 40d324a，B = f91f603 前后）：verify 态首屏内容 1230 → 1106 ms（−109，5/5）、启动同步 81 → 60 ms（7/7）；fresh 态 TotalTime 656 → 602 ms（4/6）、同步 149 → 9 ms（6/6）；最终构建 v2：TotalTime 665 → 664 ms，首屏 1412 → 1337 ms（6/7），同步 94 → 42 ms（6/7）。

**1.5.11 低端设备全链路无损优化基准（Pre-M5 vs Post-M5，2026-12-01）**：在同配置低端模拟器（`emulator-5554`：`nproc=2`、`MemTotal=2,534,552 kB`、`1080×2400`、`-gpu host`、`com.agallary.benchmark`、默认 3 列、`loop=OFF`、12,115 项媒体库，零静态视觉画质损失）同口径前后实测：

| 场景 / 指标 | Pre-M5 | Post-M5（1.5.11） | 变化 |
| --- | ---: | ---: | --- |
| 时间轴滚动（空闲）掉帧率 | 9.75% (35/359) | **6.19%** (24/388) | **−36.5%**（MissedVsync 9→4，SlowDraw 33→22，p95 42→38ms） |
| 时间轴滚动（全盘扫描并发）掉帧率 | 9.22% (19/206) | **6.64%** (16/241) | **−28.0%**（MissedVsync 4→1，SlowBmp 6→1，p90 42→36ms，p99 61→48ms） |
| 相机文件夹（8,001 项）滚动掉帧率 | 16.01% (53/331) | **3.66%** (15/410) | **−77.1%**（MissedVsync 11→1，SlowUI 21→10，SlowDraw 48→14，p95 44→32ms） |
| 媒体库页滚动掉帧率 | 17.39% (44/253) | **14.89%** (39/262) | **−14.4%**（SlowDraw 37→30，GPU p50 16→5ms） |
| 音频页滚动掉帧率 | 11.82% (26/220) | **3.97%** (10/252) | **−66.4%**（MissedVsync 4→0，SlowUI 13→3，SlowDraw 22→8，p50 23→20ms，p99 46→32ms） |
| 50MP 切块缩放平移（掉帧 / p50 / p99） | 31.25% / 22ms / 46ms | **23.53% / 18ms / 36ms** | **−24.7% 掉帧 / −18.2% p50 / −21.7% p99**（MissedVsync 2→0） |
| 查看器左右滑切（5 次翻页）掉帧率 | 24.18% (37/153) | **19.54%** (34/174) | **−19.2%**（MissedVsync 13→4，SlowDraw 31→25） |
| 视频播放 3s（掉帧 / p50 / SlowUI） | 43.37% / 16ms / 21 | **40.23% / 13ms / 2** | **−7.2% 掉帧 / −18.8% p50 / −90.5% SlowUI**（MissedVsync 1→0） |
| 音频播放 3s（p50 / p99 / SlowUI） | 42ms / 46ms / 4 | **17ms / 18ms / 0** | **−59.5% p50 / −60.9% p99 / −100% SlowUI** |
| 搜索页（`IMG` 滚动）掉帧率 | 11.65% (24/206) | **11.40%** (22/193) | **−2.1%**（SlowUI 16→12，SlowDraw 23→20） |
| 最近删除页滚动掉帧率 | 14.24% (45/316) | **11.29%** (35/310) | **−20.7%**（SlowUI 26→17，SlowDraw 41→32） |
| 隐藏媒体页滚动掉帧率 | 15.37% (67/436) | **12.96%** (56/432) | **−15.7%**（SlowDraw 59→48） |
| 缩略图预生成（8s 采样） | 3000/12077（均速 547.2/s） | **4500/12080（均速 1591.8/s）** | **+191% 吞吐（2.9×）** |
| 内存：时间轴滚动后（PSS / Native） | 164,857 / 118,552 KB | **109,526 / 78,284 KB** | **−33.6% PSS（−54.0 MB） / −34.0% Native（−39.3 MB）** |
| 内存：查看器 HDR HEIC（PSS / Native） | 267,097 / 201,284 KB | **229,631 / 167,084 KB** | **−14.0% PSS（−36.6 MB） / −17.0% Native（−33.4 MB）** |
| 冷启动（`am TotalTime` / `cold_layout_took`） | 520ms / 251ms 中位 | 598ms 中位（最佳 501ms）/ Run3 **0ms** | 移除 `onOpen` 同步 DDL 后热库首帧齐平 |

**1.6.0 全软件 UI/动效重构后二次深度性能优化基准（Pre-M5 → 1.5.11 → 1.6.0-R1 → 1.6.0-Final，2026-12-01）**：在同配置低端模拟器（`emulator-5554`：`nproc=2`、`MemTotal=2.42 GiB`、`1080×2400`、`-gpu host`、`com.agallary.benchmark`、默认 3 列、`loop=OFF`、浅色毛玻璃）实测：

| 场景 / 指标 | Pre-M5 | 1.5.11 | 1.6.0-R1（重构初版） | **1.6.0-Final（二次优化后）** | R1 → Final 变化 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 冷启动中位（`am TotalTime` / 首屏） | 599ms / 1372ms | 598ms / 1083ms | 307ms / 414ms | **273ms / 365ms** | **−11% / −12%** |
| 全盘扫描耗时 / 扫描并发时间轴掉帧 | 1152ms / 16.5% | 995ms / 6.64% | 417ms / 1.78%（`p99=27ms`） | **422ms / 1.32%（`p99=18ms`，legacy `0%`）** | **−26% 掉帧 / −33% p99** |
| 时间轴空闲滚动掉帧（`p50/p95/p99`） | 22.9% | 6.19%（`29/38/85ms`） | 1.56%（`17/18/19ms`） | **1.56%（`17/18/18ms`，legacy `0%`）** | **gpu p99 16→15ms** |
| 相机文件夹滚动掉帧 | 17.5% | 3.66% | 1.56% | **1.30%（legacy `0%`）** | **−17% 掉帧** |
| 媒体库滚动掉帧（`p95` / legacy） | 22.7% | 14.89%（`53ms` / `69.5%`） | 7.48%（`28ms` / `22.8%`） | **6.72%（`24ms` / `13.4%`）** | **−10% / −14% p95 / −41% legacy** |
| 音频页滚动掉帧 | 9.8% | 3.97% | 3.56% | **2.78%（legacy `0%`）** | **−22% 掉帧** |
| **50MP 切块缩放平移（`p50/p95/p99`，`gpu p50/p95`，legacy）** | 41.2% | 23.53%（`18/32/36ms`） | 0.79%（`24/30/40ms`，`gpu 16/21ms`，`55.3%`） | **0.40%（`17/18/18ms`，`gpu 13/15ms`，`0.00%`）** | **−29% p50 / −55% p99 / −100% legacy** |
| 查看器滑切翻页（`p95` / `gpu p95`） | 34.0% | 19.54%（`53ms`） | 4.40%（`26ms` / `20ms`） | **5.52%（`23ms` / `19ms`）** | **−12% p95** |
| 50MP 查看器内存 PSS | 312 MB | 277.1 MB | 210.9 MB | **207.2 MB** | **−3.8 MB（较 1.5.11 −70 MB）** |
| 视频播放首帧 / `p95` / `p99`（HUD 可见） | 865ms | 706ms / `34ms` / `48ms` | 295ms / `20ms` / `69ms` | **253ms / `18ms` / `28ms`** | **−14% / −10% / −59% p99** |
| **视频 3s 隐藏 HUD（毛玻璃 A/B）** | — | — | `59.34%`（`p50=16ms`，`gpu=15ms`） | **`29.67%`（`p50=5ms`，`gpu=1ms`）** | **−50% 掉帧 / −93% GPU p50** |
| **视频 3s 隐藏 HUD（纯色 A/B，`SurfaceView`）** | — | — | `51.65%`（`91` HWUI 帧，`gpu=12ms`） | **`0.0%`（`0` HWUI 帧）** | **100% 硬件图层零拷贝** |
| 最近删除滚动（`p95/p99`，legacy） | 21.4% | 11.29%（`42/73ms`） | 3.58%（`20/23ms`，`6.61%`） | **3.86%（`18/18ms`，`0.00%`）** | **−22% p99 / −100% legacy** |
| 隐藏媒体滚动（`p95/p99`，legacy） | 24.8% | 12.96%（`44/93ms`） | 3.34%（`21/24ms`，`6.97%`） | **3.33%（`18/18ms`，`0.00%`）** | **−25% p99 / −100% legacy** |

**1.6.1 第三轮全链路无损优化基准（1.6.0-Final vs 1.6.1 Pass-3，2026-12-02）**：同配置低端模拟器（`nproc=2`，`com.agallary.benchmark`，3 列，`loop=OFF`，浅色毛玻璃）实测：

| 场景 / 指标 | 1.6.0-Final | **1.6.1（Pass-3）** | 变化 |
| --- | ---: | ---: | --- |
| 冷启动中位（`am TotalTime` / `cold_db_ms`） | 273ms / 10ms | **291ms（最佳 271ms）/ 7ms** | **−30% 冷启 DB** |
| 全盘扫描耗时（12,159 文件） | 422ms | **326ms** | **−23% 提速** |
| 时间轴空闲内存（PSS / Native Heap） | 89.3 MB / 56.8 MB | **84.4 MB / 51.3 MB** | **−4.9 MB PSS（−5.4 MB Native）** |
| 时间轴滚动后内存 PSS | 118.1 MB | **115.9 MB** | **−2.2 MB** |
| 时间轴空闲滚动掉帧（`p50/p95/p99`，legacy） | 1.56%（`17/18/18ms`，`0%`） | **1.82%（`17/18/18ms`，`0%`）** | **持平（`0%` legacy）** |
| 50MP 切块缩放掉帧 / 极速首解 | 0.40% / 262ms | **0.40% / 141ms** | **−46% 首解提速** |
| HDR 解码（`08-avif` / `10-jxl` / `14-jpg实况`） | 63ms / 114ms / 188ms | **60ms / 102ms / 164ms** | **−5% / −11% / −13%** |
| 音频播放首帧 | 26ms | **16ms** | **−38%** |
| 最近删除 / 隐藏媒体（`p95`） | 18ms / 18ms | **21ms / 18ms** | **持平** |

**2.0.0 终验低端机全场景对比（1.7.3 基线 vs 2.0.0 Final，含全新 2.0 Baseline Profile，2026-12-02）**：同配置低端模拟器（`emulator-5554`：`nproc=2`、`MemTotal=2,534,552 kB`、`com.agallary.benchmark`、`speed-profile`）实测：

| 场景 / 指标 | 1.7.3 基线 | **2.0.0 Final** | 提升幅度 |
| --- | ---: | ---: | --- |
| **Area 1 冷启动（3 次中位数）** | 1052 ms | **680 ms**（最快 `603 ms`） | **−35.4%（−372 ms）** |
| **Area 2 时间轴滚动 + 快速甩动** | 13.53%（`p95=48ms, p99=65ms, slow_ui=59, slow_bmp=15`） | **6.26%**（`p95=38ms, p99=53ms, slow_ui=25, slow_bmp=7`） | **−53.7% jank / −58% slow_ui** |
| **Area 3 Tab 切换 + 打开设置** | 16.60%（`p95=85ms, p99=250ms, slow_ui=25`） | **12.19%**（`p95=48ms, p99=200ms, slow_ui=14`） | **−26.6% jank / −43.5% p95** |
| **Area 4 查看器常规滑图 + 缩放** | 9.30%（`p50=26ms, p99=48ms, slow_ui=23, mv=2`） | **7.57%**（`p50=22ms, p99=40ms, slow_ui=8, mv=0`） | **−18.6% jank / −65% slow_ui / 0 mv** |
| **Area 5A RAW-to-RAW 正常翻页（15 次）** | 10.58%（`p95=34ms, p99=61ms, slow_ui=35, slow_bmp=1, mv=5`） | **7.37%**（`p95=31ms, p99=32ms, slow_ui=10, slow_bmp=0, mv=0`） | **−30.3% jank / −47.5% p99 / −71% slow_ui** |
| **Area 5B RAW-to-RAW 快速连滑（16 次）** | 5.30%（`slow_ui=10`，PSS `192.0 MB`） | **4.33%**（`slow_ui=3`，PSS **`173.8 MB`**） | **−18.3% jank / −70% slow_ui / −18.2 MB** |

## 8.7 Perfetto 与 simpleperf

- 模拟器上**不要用完整的 atrace 配置**：它会记录每个 GL 调用，把「设置」从 0.7% 推到 24.8%、首页从 9% 推到 70%。用轻量配置（sched、view、dalvik、input、app sections、frametimeline），「设置」仍在 1.0%〔4-profile〕§2。配置文件和分析脚本在 `tmp/20261121-verify/4-profile/scripts/`（`trace-light.pbtx`、`analyze.py`、`perframe.py`、`gcoverlap.py`、`contention.py`，trace_processor v59.1）。
- 3fbb87e 之前的热点排序（AOT，主线程）：LazyGrid `onScroll → measure → subcompose` 21.9%、Coil `executeMain` 7.8%、`Recomposer` 2.6%、Paging `accessHint` 1.9%〔4-profile〕§2。
- Compose 稳定性报告：`gradle assembleDebug -PcomposeReports --rerun-tasks`，输出到 `app/build/compose_compiler/`。热路径上的 composable 都可重启可跳过；`MediaItem`、`TimelineLayout`、`SelectionController` 稳定〔4-profile〕§3。

## 8.8 App Baseline Profile（ADR-33）

`app/src/main/baseline-prof.txt` 随 APK 发布，安装后由 ProfileInstaller/ART 预编译热路径。**2.0.0 已全新重采**：共 **31,891 条规则**（3,620,746 B，含 `3,621` 类 / `28,194` 方法 / **`5,486` 条 `com/agallary`** [1.4.0 为 2,222 条] / **`980` 条 `coil3/`**，完整覆盖 `TimelineMediaRow`、`ThumbPyrStore`、`AppIcons`、`VideoSurfaceContainer`、`AvifSoftwareDecoder`、`JxlNativeDecoder`、`RawStreamDecoder` 等 2.0 全链路新类）。

**什么时候要重采**：改了冷启动、时间流、网格、查看器、导航、主题这些热路径之后；或者 `10-optimise` 那种「profile 里缺新类」的情况（3fbb87e 之后加的 Glass/GlassBars/Motion/AppShell 规则直到 9c7224d 才补上）。

```bash
# 前提：userdebug 模拟器（adb root 可用）、API 33+、刚重启过、照片库在、1080×2400（脚本里的点击坐标按这个分辨率写）
source tools/env.sh
gradle -Dorg.gradle.jvmargs=-Xmx3g assembleProfiling
bash tools/baseline-profile.sh     # 输出：rules: N  classes: N  methods: N  app(com/agallary): N
gradle --stop
```

脚本做的事（不引 Macrobenchmark 模块，做法与 `BaselineProfileRule` 相同）：装不混淆的 profiling 包 → `SKIP_FILE` 让 ProfileInstaller 不装库自带规则 → `compile --reset` → 冷启动 → 3 轮路线（时间流上下各甩 15 次、快速滚动条拖到底再拖回、点开查看器左右翻、相簿/文件夹/照片页签、搜索页）→ `SIGUSR1` 落盘 JIT profile → `speed-profile` 合并 → `pm dump-profiles --dump-classes-and-methods` → 排序去重写回 `baseline-prof.txt`。release/benchmark 构建时 R8 按混淆映射改写规则。

采完要检查：`git diff --stat app/src/main/baseline-prof.txt`；确认新热路径的类都在（`grep -c 'com/agallary/ui/theme/Glass'` 等）；路线没走到的页（9c7224d 那次是文件夹页签）从旧文件并入；然后按 8.5 做一次 fresh 态 A/B。覆盖检查的参考：3fbb87e 时，在随包 profile 之上再跑一遍完整 JIT 路线，编译的方法只从 26,870 涨到 27,130〔5-jank-fix〕Changes 1。

## 8.9 性能守则（改代码前必读）

1. **冷启动路径**：读索引版面、读隐藏集合、放行首屏。MediaStore 同步排在首屏内容上屏之后；任何 O(全库) 操作都要有规模判断。
2. **组合期不写状态、不做 IO**；`remember` 里只做纯计算。
3. **滚动热路径上的状态只在绘制阶段读**（缩略图位图、雾的 alpha、滚动条轨道 alpha）；用 `drawWithCache` / `drawBehind` / `graphicsLayer {}`。
4. **格子里不加**：逐格动画、`animateItem`、`pressScale`、逐格 `clip`、`AsyncImage`、多余的布局节点。
5. **Coil 拦截器链不要跑在主线程**（网格用 `GridThumbLoader`）；不要为「预加载」额外 enqueue（会打满 6 个缩略图线程）。
6. **手势的 `pointerInput` key 不要包含手势中会变的量**（滚动条拇指高度）；回调用 `rememberUpdatedState`。
7. **新视觉效果先过 A/B 门槛**（janky ≤ +1.5 点、p90 ≤ +5 ms，verify 态，6 对）；模糊类效果默认滚动时暂停。
8. **改热路径后重采 Baseline Profile**（8.8）。
9. **日志**：每帧/每页的日志必须包在 `if (AppLog.verbose)` 里（只在 debug 包且日志开时为真）。

---

# 9. 构建与发布

## 9.1 环境

| 项 | 要求 | 原开发机 |
| --- | --- | --- |
| JDK | 17 | Temurin 17.0.21.1，`D:\Apps\jdk-17` |
| Gradle | 8.9，**没有 wrapper** | `D:\Apps\gradle-8.9`，`GRADLE_USER_HOME=D:\Apps\.gradle` |
| Android SDK | platform 35、36；build-tools；**NDK 27.1.12297006**；emulator；platform-tools | `D:\Apps\Android\Sdk`（另有 build-tools 34/35/36、cmake 3.22.1、cmdline-tools）；emulator 已于 2026-11-22 卸载 |
| 系统镜像 | `system-images;android-34;default;x86_64` | AVD `agallary`：2026-11-22 已删除（连同镜像），重建见[开发记录 §6](开发记录.md#6-模拟器删除记录与重建步骤) |
| Shell | Git Bash（`tools/env.sh`）；PowerShell 用来后台起模拟器、跑 sdkmanager/avdmanager（11.2） | Windows 11 |

仓库镜像源：`settings.gradle.kts` 先走阿里云镜像（gradle-plugin / google / public），再 google / mavenCentral / gradlePluginPortal。

`gradle.properties`：Gradle `-Xmx3g`、Kotlin 守护进程 `-Xmx2g`（不写时它继承 Gradle 的堆上限，两个大 JVM 抢内存；`gradle.properties` 注释记录的实测工作集约 1.65 GB）、parallel、caching、`android.suppressUnsupportedCompileSdk=36`（avif-coder 要求 compileSdk 36，AGP 8.7.3 官方上限 35）。本机约 13 GB 内存要和 3 GB 的模拟器共用：**一次只跑一个构建**，用完 `gradle --stop`。

`tools/env.sh` 与 `local.properties` 的写法见 README；工具的下载地址、安装命令、环境变量和逐项核对见 [`环境搭建与交接.md`](环境搭建与交接.md) 第 1、2 章。

## 9.2 构建类型

| 类型 | applicationId | ABI | minify / shrinkRes | debuggable | 签名 | `LOG_DEFAULT` |
| --- | --- | --- | --- | --- | --- | --- |
| debug | `.debug` 后缀 | arm64-v8a + x86_64 | 否 | 是 | debug | true |
| release | `com.agallary` | arm64-v8a | 是 / 是（`proguard-android-optimize.txt` + `proguard-rules.pro`） | 否 | release（有口令时） | false |
| benchmark | `.benchmark`（`-PbenchVariant=x` 再加 `.x`） | x86_64（`abiFilters.clear()` 后只加它） | 同 release（`initWith(release)`） | 否 | debug | true |
| profiling | `.profiling` | x86_64 | 否 / 否（`initWith(benchmark)`） | 否 | debug | true |

- ABI **按 buildType 声明，不在 `defaultConfig` 里设**：buildType 的 `abiFilters` 与 defaultConfig 的是并集，在 defaultConfig 写两种后 release 里 `clear()` 也去不掉 x86_64，1.3.0 正式包因此多带了约 10 MB x86_64 库（ADR-35）。
- `LOG_DEFAULT`：release 默认不写日志（设置「查看器调试日志」可以打开）；debug/benchmark/profiling 默认开，性能脚本靠 benchmark 包的 logcat 取 `[Index] first content frame` 等打点。
- benchmark 与 release 同样的 R8 和资源压缩、不可调试，但用 debug 签名、只打 x86_64，可以直接装到模拟器上测。
- 按需 Compose 编译器报告：`-PcomposeReports`。

## 9.3 常用命令

```bash
source tools/env.sh
gradle -Dorg.gradle.jvmargs=-Xmx3g assembleDebug                      # app/build/outputs/apk/debug/app-debug.apk
gradle -Dorg.gradle.jvmargs=-Xmx3g assembleBenchmark -PbenchVariant=a # → com.agallary.benchmark.a
gradle -Dorg.gradle.jvmargs=-Xmx3g assembleProfiling                  # 采 Baseline Profile 用
gradle -Dorg.gradle.jvmargs=-Xmx3g assembleRelease                    # 有签名口令时 app-release.apk，否则 app-release-unsigned.apk
gradle clean                                                          # 增量产物异常（Kotlin 守护进程崩过）时
gradle --stop
```

## 9.4 签名

`keystore/agallary-release.jks`（不入库）。口令按顺序读：Gradle 属性（`-P` 或用户级 `gradle.properties`，本机 `GRADLE_USER_HOME=D:\Apps\.gradle`，所以是 `D:\Apps\.gradle\gradle.properties`）→ 环境变量 → `local.properties`；键名 `AGALLARY_STORE_PW`、`AGALLARY_KEY_PW`（缺省同 STORE_PW）、`AGALLARY_KEY_ALIAS`（缺省 `agallary`）。签名文件或口令缺失时（干净检出、CI）正式包不签名，其它构建完全不依赖它们。

**1.5.0 新正式密钥（2026-11-22，属主确认原密钥遗失后新建）**：新建 PKCS12 正式签名库 `keystore/agallary-release.jks`（`alias=agallary`，RSA 4096-bit，有效期 10000 天，`CN=Agallary, O=Agallary, C=CN`），32 位随机强口令仅保存在本地未入库的 `local.properties` 中。1.5.0 正式包 `dist/A相册-1.5.0.apk`（35,827,855 B，下载体积 16,550,674 B）已通过 `apksigner verify --print-certs -v` 校验（APK Signature Scheme v2 = true），当前正式证书 SHA-256 指纹为 `2921fb38efd3606044f5ca56861702d95c16e8ee785820067ef4b9a6c583b083`。注意：因证书变更，已装旧版 1.4.0（证书 `264910c8…53eb7e3`）的设备升级至 1.5.0 前需先卸载旧版；**`keystore/` 与 `local.properties` 为唯一副本，请妥善单独备份。**

**历史记录（1.4.0 口令轮换，2026-11-22，〔10-optimise〕privacy-paths-ux-07）**：旧口令曾以明文写在 `app/build.gradle.kts` 里（基线提交 2dac2ba 加入，c1ea9bc 移出），轮换后 1.4.0 正式包证书 SHA-256 为 `264910c8…53eb7e3`，过程见[开发记录 §5](开发记录.md#5-签名口令轮换记录)。

## 9.5 R8 与 keep 规则（ADR-36）

- 用 `proguard-android-optimize.txt`：旧的 `proguard-android.txt` 带 `-dontoptimize`，R8 只收缩/混淆，不内联、不合并类（在那之前的所有性能数字都是在未优化的字节码上测的）。
- `proguard-rules.pro` **只保留原生代码按名字找的类**：带 `native` 方法的类（含描述符类）、avif-coder 的 `com.radzivon.bartoshyk.avif.coder.**`、jxl-coder 的 `com.awxkee.jxlcoder.**`（旧规则写的 `io.github.awxkee.**` 什么都没匹配到）、`RawDecoderNative`、NextLib JNI 访问的 `FfmpegAudioDecoder` / `FfmpegVideoDecoder` / `SimpleDecoderOutputBuffer` / `VideoDecoderOutputBuffer`；`FfmpegProgressiveMediaExtractor` 自带 `@Keep`。名字来自对 `lib*.so` 的字符串扫描，并在 `mapping.txt` 里逐个核对过〔10-optimise〕Size。
- 以前整包 `-keep androidx.media3.** / coil.** / com.agallary.decode.** / com.agallary.format.**`，R8 一行都删不掉（`proguard-rules.pro` 注释记的是约 1.9 MB dex，包括没人调用的诊断类；整体 dex 变化见 9.7）。
- 保留行号：`-keepattributes SourceFile,LineNumberTable`；崩溃栈用 `app/build/outputs/mapping/release/mapping.txt` 反解。
- **新增 JNI 依赖时**：扫描它的 `.so` 里的 `FindClass`/`GetMethodID` 名字，写 keep，打 release 后在 mapping 里核对名字没变。

## 9.6 原生库打包（ADR-37）

`packaging.jniLibs.useLegacyPackaging = false`：`.so` 不压缩、安装时不解压，直接从 APK 里 mmap。取舍：APK 里原生库的存储大小从 23,857,360 B（两种 ABI、压缩）变成 30,390,840 B（仅 arm64、不压缩），APK 文件因此 +0.4%；但装机后不再在 `/data/app/.../lib` 存一份解压的库。benchmark 包在模拟器上的装机占用 60,028 KB → 29,840 KB（−50.3%，其中 `lib/` 24,600 → 16 KB）〔10-optimise〕。arm64 正式包的装机占用是估算（约 66 MB → 35.7 MB），没有真机实测。

`ndkVersion = "27.1.12297006"`：不写时 AGP 8.7.3 去找未安装的 27.0.x，`stripReleaseDebugSymbols` 跳过全部 `.so`（`libffdemux.so` 带着符号表进包，构建日志里有 `Unable to strip`）。

另外排除了 `okhttp3/internal/publicsuffix/publicsuffixes.gz`（应用不联网，Coil 2 带进来的）和 `**/*.kotlin_builtins`（只有 kotlin-reflect 读，本应用不用反射）；jxl-coder 排除 material/appcompat/constraintlayout（它的 POM 声明了但代码没用）；`resourceConfigurations += zh, en`。

## 9.7 APK 体积预算

基线来自〔10-optimise〕Size（`size/apksize.py` 统计 zip 条目 + `apkanalyzer apk download-size`），单位字节：

| | release 1.4.0 | release 1.7.3 | release 2.0.0 | release 2.1.0 | release 2.2.0 | **release 2.2.6** |
| --- | --- | --- | --- | --- | --- | --- |
| APK 文件 | 35,662,190 | 36,566,291 (34.87 MiB) | 15,624,553 (14.90 MiB) | 15,966,873 (15.23 MiB) | 16,450,033 (15.69 MiB) | **16,422,965 (15.66 MiB)** |
| 下载体积 | 16,454,802 | 16,933,187 (16.15 MiB) | 7,148,061 (6.82 MiB) | 7,271,715 (6.93 MiB) | 7,459,027 (7.11 MiB) | **7,514,339 (7.17 MiB)** |
| dex | 4,913,652 | 5,770,264 (5.50 MiB) | 5,337,872 (5.09 MiB) | — | 5,447,952 (5.20 MiB) | **5,486,568 (5.23 MiB)** |
| 原生库（仅 arm64，不压缩 mmap） | 30,390,840 | 30,413,568（21 个 `.so`） | 10,032,536（13 个 `.so`，9.57 MiB） | 10,048,920（13 个 `.so`，9.58 MiB） | 10,461,160（14 个 `.so`，9.98 MiB） | **10,425,560（14 个 `.so`，9.94 MiB，含 `librawjni.so` 链 `libz.so`）** |
| 16KB 页对齐（`check_16kb.py`） | 7 BAD | 7 BAD | BAD: 0 / 13 | BAD: 0 / 13 | BAD: 0 / 14 | **BAD: 0 / 14（100% PASS，0 `x86_64`，0 `libc++_shared.so`）** |
| `res/` / `resources.arsc` / `META-INF/` | 47K / 43K / — | 60.6K / 46K / 32.6K | 42.4K / 22K / 184 B | 10 国语言 | 94.6K / 284.8K / 184 B | **94.6K / 290.5K（10 国语言 4,650 条） / 184 B** |

**预算规则**（约定，不是测出来的）：以上表 1.4.0 列为基线。新增依赖或资源的提交要在说明里给出 release 的下载体积与 dex 变化（`apkanalyzer apk download-size app-release.apk`、`unzip -lv`）；release 里出现 x86_64 库、`res/` 文件数大幅回涨、dex 回涨超过约 0.5 MB 都要先解释原因。debug 包（双 ABI、无 R8，130,040,418 B，`11-final/build/build-info.txt`）不设预算。

体积大头仍是原生库：FFmpeg（libavformat/libffdemux/libmedia3ext，VVC/AVS3）、libavif/libheif/jxl、libass（libmedia3ext 链接它，要删得重建 aar）。FFmpeg 裁剪要在 AvifViewer 工程里重建 libavformat，且 arm64 上的 .ogv/.wmv/.mpg 解复用这里测不了，所以没做〔10-optimise〕apk-size-ffmpeg-overbuilt。

## 9.8 产物与真机

- 产物在 `app/build/outputs/apk/<类型>/`；发布时手动复制到 `dist/`（不入库）：`A相册-<versionName>.apk`（正式，arm64，已签名）、`A相册-<versionName>-debug.apk`。`dist/` 里现在是 1.4.0 的正式包（已签名，35,662,190 B）与 debug 包，以及 1.3.0 的两个 APK（开发记录 §4.6）。
- 真机 USB：`adb install -r -t <apk>`；无线调试：`adb connect <ip>:<port>`（端口在「开发者选项 → 无线调试」里看，锁屏/重开都会变）；一键脚本 `bash tools/realdevice.sh <ip:port>`（连接 → 安装最新 `dist/*-debug.apk` → 授权 → 冷启动 → 抓日志/截图 → 媒体规模）。
- 小米/红米：要打开「USB 安装」和「USB 调试（安全设置）」，否则 `adb install` 返回空错误；HyperOS 的 user 版本可能关掉 logcat，读应用内日志：`adb exec-out run-as com.agallary.debug cat files/log/agallary.log`。
- 改版本：`app/build.gradle.kts` 的 `versionCode` / `versionName`，同时更新本文件头部与第 16 章。

---

# 10. 测试与验收

1.5.11 起已建立**纯 JVM 单元测试**（`app/src/test/java/com/agallary/`，2.2.6 扩充至 14 个测试集 **108 项**，`gradle :app:testDebugUnitTest`，覆盖切块阈值与实况检测、RAW 嗅探/预览提取、动图回调与真 HDR 像素信号/色彩元数据解析、查看器/Dock 元数据统一描述、M5 低端机性能协调、`PlayerLockAndOrientationTest` 9 项、`Fixer161Test` 8 项、`MotionPhoto7OemTest` 57 样张 7 品牌实况、`RawExifAndPagingTest` 15 份真实 RAW、`BackgroundPlaybackTest` 6 项、`Agallary200Test` 8 项、`Agallary210Test` 8 项、`Agallary220Test` 14 项，以及 `Agallary226Test` 8 项 DNG SubIFD 传感器尺寸/升格判定/`DisplayHdrCapability` API 29–36 防死锁/PNG `cICP` PQ·HLG/10-bit SDR 防误报测试）以及 **E2E 模拟器黑盒验收套件**（`tools/e2e/`，含 16 份多品牌 RAW 样张、57 份 7 品牌单文件实况样张、4K/8K 360° 全景样张、6 份微软 WIC JXR/WDP/HDP 样张与日志截图核验脚本）。历史 1.4.0 验收证据位于 `tmp/<日期>-verify/<步骤>/`，`VERIFY.md` 用「声明 | 证据文件」表格写，截图在引用前均人工复核。

## 10.1 准备

- 模拟器刚重启（性能测量必须）；照片库 12,000 张（`content query --uri content://media/external/images/media --projection _id | wc -l`）；
- debug 包做功能检查和截图，benchmark 包做性能；重装 benchmark 后补授权（README）；
- 需要干净状态时 `pm clear com.agallary.debug`（会清掉索引、相簿、PIN，然后走一次首次安装流程）。
- **不要往 `/sdcard` 写任何东西**：`uiautomator dump` 写到 `/sdcard` 会触发 ContentObserver、400 ms 后整条时间流刷新〔0-baseline〕；`screenrecord` 的 mp4 会被 MediaStore 索引（总数变成 12,001）〔11-final〕N4。都写到 `/data/local/tmp/`。

## 10.2 回归用例与复现方法

| # | 检查 | 怎么做 | 通过标准 |
| --- | --- | --- | --- |
| R1 | 冷启动从索引出版面 | `am force-stop` → `logcat -c` → `am start -W` → `logcat -d -s Agallary` | 先有 `[Index] cold layout from DB total=12000 range=2021-01..2026-11 days=2151 … 尚未查询 MediaStore`，`first content frame` 之后才有 `sync reason=startup mode=NOOP`；没有 `[MediaStore] page loaded` |
| R2 | 冷启动后拖滚动条到底 | `input swipe 1028 400 1028 1900 1500`（拇指在右缘） | 0.4 s 内显示 2021年1月 组头与气泡，1 s 内缩略图到位（#…001–…009）〔11-final〕1c |
| R3 | 打开 B 显示 B（时间流） | 依次点 4 个不同格子，每次截图后 BACK | 每张大图左下角的 `#序号` 与点中的格子一致；日志 `[Viewer] indexed start key=… pos=n→n` 的 key 互不相同 |
| R4 | 打开 B 显示 B（文件夹） | 文件夹页签 → Trip_2024 → 点 3 个格子（中间滚动一次） | 同上；日志 `[Viewer] startIndex=… name=…` |
| R5 | 快速重开 | BACK 后 300 ms 内点另一张 | 显示新点的那张〔1-fix23〕。注意：BACK 后约 200 ms 内的点击会被正在退出的查看器吞掉（已知行为，§15），脚本里要等够 |
| R6 | 增量同步保位置 | `adb push` 3 张 + `content call --uri content://media --method scan_file --arg <路径>`；再 `adb shell rm` 1 张 + scan | `DELTA … rows=3`；对账 `补删=1`；`[Grid] after-layout` 首个可见 key 不变 |
| R7 | 甩动帧率 | 8.4 / 8.5 | 1.7 节门槛；停下后无空白格 |
| R8 | 主题默认与切换 | `pm clear` 后首启；设置里切 纯色/深色；`force-stop` 后冷启动 | `[Theme] style=GLASS dark=false blur=true`；`[Settings] theme_style -> SOLID`；重启后 `[Theme] style=SOLID` |
| R9 | 冒烟：搜索、相簿、隐藏/PIN、删除/恢复、重命名、分享、视频、旋转 | 见〔11-final〕6a–6h 的步骤 | 系统确认框按预期弹出；MediaStore 状态与界面一致（`content query` 核对） |
| R10 | 外部打开 | `am start -W -a android.intent.action.VIEW -d content://media/external/images/media/<id> -t image/jpeg -n com.agallary.debug/com.agallary.MainActivity` | COLD 启动直达查看器；BACK 回到桌面；私有 Uri 被拒（`拒绝外部 Uri`） |
| R11 | 隐藏相册安全 | 设 PIN → 错 5 次 → 后台 31 s 回来 → 设置里清除 PIN | 「错误次数过多，请 N 秒后再试」；`后台 31s，已重新上锁`；清除前要求当前 PIN〔10-optimise〕 |
| R12 | 无崩溃 | `logcat -b all -c` → 跑一遍 → `logcat -b all -d > all.txt`；`grep -E "FATAL EXCEPTION|ANR in|StrictMode|E Agallary"`；`dumpsys dropbox` 看 `data_app_crash/anr` | 0 条。`uiautomator` 自己的 `AndroidRuntime` START/Shutting down 行（uid 2000）不算 |
| R13 | 收尾 | 删掉测试相簿、清 PIN、取消隐藏、把改过的名字改回去 | 图片 12000、视频 0、`.trashed-*`/`.pending-*` 0；索引 12000 行 hidden=0；`agallary.db` 三张表为空〔11-final〕6j |

合成库里每张图都印着 `#序号 时间`，所以「打开的是不是点中的那张」看截图就能判断；格子坐标可以用 `uiautomator dump /data/local/tmp/ui.xml` 取。

## 10.3 日志关键字

| 关键字 | 含义 |
| --- | --- |
| `[App] 启动，版本 …` / `[App] 数据就绪` | 进程启动 / 隐藏集合与首个偏好到位 |
| `[Coil] memCacheMax=` | 实际的内存缓存上限 |
| `[Index] cold layout from DB … (进程启动后 +N ms，尚未查询 MediaStore)` | 冷启动版面就绪 |
| `[Index] first content frame +N ms` | 首屏内容上屏（f91f603 起每次冷启动都有） |
| `[Index] sync reason=… mode=FULL/DELTA/NOOP … took=N ms changed=…` | 一次同步；`对账 … 补加= 补删=`、`FULL … rows=` 是细节 |
| `[Index] layout reason=… total= days=` | 版面重算 |
| `[Index] page Refresh/Append/Prepend offset= n= took=`（verbose） | 索引分页 |
| `[Folder] 文件夹 N 个，来源=索引 took=`、`[Folder] index page …` | 文件夹聚合 / 详情分页 |
| `[Viewer] indexed start key= pos=a→b`、`[Viewer] startIndex= index= key=` | 查看器打开了哪张 |
| `[Nav] route=… drawn=…`（verbose） | 覆盖层画的是哪个路由 |
| `[Thumb] stats …`、`[Thumb] tier=… cfg=… WxH reqPx=`（verbose） | 缩略图来源与耗时 |
| `[Theme] style= dark= blur=`、`[Settings] theme_style -> …` | 主题 |
| `[Scrub] down/up … frac= target=`（verbose） | 快速滚动条 |
| `[Share] 超过上限`、`[Media] 收藏 … 需系统确认 N`、`[Hidden] …`、`[Intent] …` | 各操作 |
| `[Frame] total= input= anim= layout= draw= sync= gpu=` | 慢帧拆分，仅 debug 且 `setprop log.tag.AgallaryFrames D` |

## 10.4 证据索引（`tmp/20261121-verify/`）

| 目录 | 内容 |
| --- | --- |
| `0-baseline` | 2dac2ba：查看器显示上一张复现、appendGridEntries 丢 1,822 张的离线模拟、滚动条只覆盖已加载页 |
| `1-fix23` | c1ea9bc：查看器修复、appendGridEntries 修复、debug vs benchmark、CellThumbnail |
| `2-fix1` | 14b20f5：持久索引（首次建立、冷启动、增量、缩略图持久缓存的测量与决定） |
| `3-repair` | fe0c41f：隐藏标记与同步串行、取消信号、ThumbStats |
| `4-profile` | 模拟器标定、编译状态、Perfetto/simpleperf 热点、PASS 门槛（无代码改动） |
| `5-jank-fix` / `6-jank-check` | 3fbb87e：卡顿治理与独立复核；硬件位图被拒 |
| `7-glass` / `8-polish` | 3583ab3 / 2d43a46：毛玻璃主题、A/B 门槛、对比度、截图 |
| `9-icon` | 40d324a：启动图标 |
| `10-optimise` | 8ef579e…f91f603：体积、R8、冷启动、正确性/隐私修复 |
| `11-final` | f91f603：独立 QA 回归（冷启动、查看器、甩动、主题、冒烟、无崩溃） |
| `interleaved`、`scripts`、`apk-size`、`audit-correctness`、`build-logs` | 早期的交替测量、公共脚本、体积探针、审计截图、构建日志 |

每个目录的时间、对应提交和「先看哪些文件」见[开发记录 §9](开发记录.md#9-证据索引)。

---

# 11. 排障手册

## 11.1 日志

- logcat tag 统一 `Agallary`；应用内文件 `files/log/agallary.log`（超过 512 KB 滚存一份 `.1`，每次进程启动写一行 `===== 进程启动 … =====`）：`adb exec-out run-as com.agallary.debug cat files/log/agallary.log`。
- release 默认不写日志；设置「查看器调试日志」从进程启动起生效。`AppLog.verbose` = debug 包且日志开，只有它为真时才打每帧/每页的日志。
- 级别：`I` 正常、`W` 可恢复异常、`E` 功能失败（带异常 message）。

## 11.2 环境与工具问题

| 症状 | 原因 | 处理 |
| --- | --- | --- |
| `adb shell ls /sdcard` 报 `C:/Program Files/Git/sdcard` 不存在 | Git Bash 把以 `/` 开头的参数当 POSIX 路径改写 | `export MSYS_NO_PATHCONV=1`（`tools/env.sh` 已设）；单条命令也可以写 `//sdcard` |
| 设了 `MSYS_NO_PATHCONV=1` 后 `adb install /d/xxx.apk` 找不到文件 | `adb.exe` 是 Windows 程序，不认 `/d/...` | 用相对路径，或 `"$(cygpath -w /d/xxx.apk)"`（`tools/baseline-profile.sh` 就是这样） |
| Gradle 报 SDK location not found | `ANDROID_HOME=/d/Apps/Android/Sdk` 是 MSYS 路径，Java 不认（env.sh 已改为 `D:/...` 写法，并且 `GRADLE_USER_HOME=/d/...` 曾被 Java 解析成 `D:\d\Apps\.gradle`，多出 2.5 GB 重复缓存） | `local.properties` 写 `sdk.dir=D\:/Apps/Android/Sdk`（冒号转义） |
| release 构建日志 `Unable to strip …` | NDK 27.1.12297006 没装 | `sdkmanager "ndk;27.1.12297006"` |
| 构建后启动即闪退、改了的代码不生效 | Kotlin 守护进程崩过，增量产物损坏 | `gradle clean` 再构建 |
| 构建很慢 / 系统卡死 | 两个大 JVM + 模拟器抢内存 | 一次一个构建；`gradle --stop`；不要同时跑两个 Gradle |
| 测出来的帧率突然很差（几十个百分点） | 模拟器退化（8.2） | 跑「设置」对照；> 1.4% 就 `adb emu kill` 重启 |
| 同一个包两次测量编译状态不同 | 后台 dexopt 改了状态 | 每个会话先钉状态（8.3），结尾再查 |
| benchmark 包重装后首页空白 / 权限页 | `adb install` 不保留运行时权限 | `pm grant … READ_MEDIA_*`（README） |
| 测量时首页先跑了一次全量同步 | 新装的变体包还没有自己的索引 | 每个包先冷启动一次建索引（8.5） |
| `adb push` 的照片不出现 | MediaStore 不会自动扫 | `content call --uri content://media --method scan_file --arg <路径>` 或 `scan_volume --arg external_primary` |
| 自动化脚本点了没反应 | 查看器退出动画期间（约 200 ms）的点击被吞 | BACK 之后等 ≥ 300 ms 再点 |
| 冷启动日志缺 `first content frame` | f91f603 之前的打点竞态 | 用 f91f603 之后的构建 |
| Perfetto 下帧率暴跌 | 完整 atrace 配置在模拟器上记录每个 GL 调用 | 用轻量配置（8.7） |
| sdkmanager 把包装进了 `D:\AppsAndroidSdk` | Git Bash 里 `--sdk_root=D:\\Apps\\Android\\Sdk` 的反斜杠被吃掉 | 在 PowerShell 里跑 sdkmanager，或正斜杠 + `MSYS2_ARG_CONV_EXCL='*'`（开发记录 §1.3） |
| PowerShell 里 keytool 报参数错 | PowerShell 改坏了 `-J-Duser.language=en` | keytool 在 Git Bash 里跑 |
| `Expand-Archive` 解压失败 | 深层目录下路径太长 | 直接解压到短路径 |
| `emulator -avd agallary` 起不来（找不到 `emulator` 命令或 AVD） | 2026-11-22 已删除 AVD、emulator 与系统镜像 | 按 [环境搭建与交接](环境搭建与交接.md) 第 5 章重建并重新灌照片库 |
| 新开的 PowerShell 里 `java -version` 是 24.0.1 | 系统 PATH 里的 Oracle `javapath` 排在用户 PATH 前面 | 不影响构建（Gradle 用 `JAVA_HOME`，`tools/env.sh` 把 JDK 17 放在 Git Bash 的 PATH 最前） |
| Git Bash 里直接跑 `apksigner.bat` 没有输出 | 没查清 | `java -jar "$(cygpath -w "$ANDROID_HOME/build-tools/35.0.0/lib/apksigner.jar")" verify --print-certs -v <apk>`，或在 PowerShell 里跑 |

## 11.3 应用问题对照表

| 症状 | 日志关键字 | 原因 | 处理 |
| --- | --- | --- | --- |
| 启动即闪退 | `Maximum size must be at least pageSize + 2*prefetchDist` | PagingConfig 不合法 | `maxSize >= pageSize + 2*prefetchDistance`（4.1） |
| 冷启动首页先空白很久 | 没有 `cold layout from DB` | 索引不存在（首次安装、`pm clear`、索引结构升级） | 正常：等 `sync … mode=FULL` 建完；之后不会再发生 |
| 每次启动都 FULL | `FULL … rows=` 每次都出现 | `tz`/`ver:` meta 每次都不一致，或 `SCHEMA` 被改 | 查 meta 表（`sqlite3 timeline_index.db "select * from meta"`，需 run-as） |
| 删了照片时间流里还在（没复现过，排查用） | `sync … mode=NOOP` 且代号没变 | 同步按「代号不变就没变」跳过了对账（ADR-09 的前提不成立） | 「刷新媒体库」走 `refresh`（不跳过对账）确认；能复现就记录 ROM 与日志，考虑对该 ROM 关闭跳过 |
| 网格停下后漂了一行 | `[Grid] after-layout` 首个 key 变了 | 版面与数据没同帧切换 | 检查 `TimelineScreen.LayoutHolder` 的条件（4.3） |
| LazyGrid 崩溃 `Key … was already used` | — | 分页漏行/重复行：排序键不一致或旧偏移读新数据 | 核对三处排序键（3.1.3）；索引写是否都走 `write {}`（3.2） |
| 查看器显示上一张 | `[Nav] route=X drawn=Y` 不一致 | 覆盖层用了状态副本 | ADR-03 |
| 缩略图灰块 | `[Thumb] 缩略图失败` | 平台解不了（大 AVIF/HEIF）或 Uri 用错集合 | `thumbUri`（3.1.1）；兜底链（5.1） |
| 隐藏的照片又出现 | `layout reason=hidden` 之后 `sync … FULL` | 写 hidden 没走 `MediaSync` 的锁 | ADR-10 |
| 收藏点出现又消失 | `收藏 … 写入=false` | 别的应用的照片，MediaProvider 静默忽略 | 走 `createFavoriteRequest`（3.1.5） |
| 删除/重命名无效 | `All requested items must be Media items` | 传了 files Uri | `collectionUri()` |
| 分享崩溃 | `TransactionTooLargeException` | 一次分享太多 Uri | 上限 500 项（6.6） |
| 实况点了没反应 | `Couldn't find meta-data …` / `authority … does not match` | provider 未注册 / 两个 provider | 6.5 |
| 视频黑屏 | `ERROR_CODE_DECODER_INIT_FAILED` | 设备不支持该编码 | 真机 FFmpeg 兜底；模拟器只有 goldfish 解码器 |
| 毛玻璃不模糊 | `[Theme] … blur=false` | API < 32、省电、低内存或开了「降低特效」 | 正常回退 |
| 快速滚动条拖不到顶 | `[Scrub] up … frac=0.108` | 主线程忙时 move 事件被合并 | 已改为以抬手位置为准（8-polish） |

## 11.4 诊断命令

```bash
$ADB shell dumpsys activity exit-info com.agallary.debug        # 退出原因（崩溃/被杀）
$ADB shell dumpsys dropbox --print | grep -A 40 agallary         # logcat 被限制时找崩溃栈
$ADB shell dumpsys gfxinfo com.agallary.benchmark framestats    # 帧统计
$ADB shell dumpsys package dexopt | grep -A2 "\[com.agallary"   # 编译状态
$ADB shell content query --uri content://media/external/images/media --projection _id | wc -l
$ADB shell run-as com.agallary.debug ls databases/              # timeline_index.db / agallary.db / local_index.db
$ADB exec-out run-as com.agallary.debug cat databases/timeline_index.db > timeline_index.db   # 拷出来用 sqlite3 看（先停应用，WAL）
$ADB shell setprop log.tag.AgallaryFrames D                     # debug 包慢帧拆分日志（INFO 关闭）
$ADB shell setprop log.tag.AgallaryNoThumbDisk D                # 关掉缩略图持久缓存（测量用，重启进程生效）
```

排查顺序：先看应用内日志最后 50 行，判断是「数据没来」还是「界面没画」；再看 `sync` / `page` / `first content frame` 的耗时；崩溃看 `exit-info` / `dropbox` 的 `Caused by`；只有界面问题才抓 gfxinfo 和截图。

---

# 12. 编码规范

## 12.1 语言与风格

- Kotlin 官方风格（`kotlin.code.style=official`），JVM target 17。
- 注释、日志、提交说明、文档用中文；注释写「为什么」和实测依据（例如「实测 debug 包首屏前几张要多等 200ms+」），不写「做了什么」的复述。
- 不引入注解处理器（kapt/KSP）：不用 Room、Hilt。数据库手写 `SQLiteOpenHelper`，依赖手写 `AppContainer`（构建稳定性优先，避免与 Kotlin 2.3 的版本对齐问题）。
- 新依赖先 `gradle :app:dependencyInsight --configuration debugRuntimeClasspath --dependency androidx.compose.ui:ui` 确认没把 compose-ui 抬离 1.7.5。

## 12.2 Compose

- 路由、覆盖层、选中态这类「画哪个」的状态必须在**组合期**从真实来源推出，不准用 `LaunchedEffect` 复制一份（ADR-03）。
- `remember` 的 key 要覆盖所有输入（`AvViewerHost` 的 `index` 以 `(items, startIndex)` 为 key）。
- 回调用 `rememberUpdatedState` 保持稳定；`pointerInput` 的 key 只放不会在手势中变化的量。
- 高频变化的值（滚动、动画进度、位图到达）只在 `drawWithCache` / `drawBehind` / `graphicsLayer {}` 里读。
- 网格格子遵守 8.9 第 4 条。所有颜色走 `MaterialTheme.colorScheme` / `LocalGlass`；所有时长和曲线走 `Motion`。
- 压在内容上方的栏位用 `glassSurface`，列表/网格调用 `ReportGlassScrolling(state)`，内容区用 `GlassScaffold` 给的 padding 做 `contentPadding`。
- 无障碍：图标都有 `contentDescription`；格子用显式 semantics；可点目标 ≥ 48dp（操作条已满足，滚动条拇指是辅助控件）。

## 12.3 数据

- 所有 IO 在 `Dispatchers.IO`；Store 的方法要么是 `suspend` + `withContext(IO)`，要么注明「必须在 IO 线程调用」。
- **索引的写必须走 `TimelineIndexStore.write {}`**（它负责 `version + 1`，让旧分页源失效）；**改 `hidden` 列的写必须走 `MediaSync` 的锁**，隐藏集合在写事务内现取。
- 排序键改动要三处同改（3.1.3）。
- 索引结构：加索引用 `onOpen` 里的 `CREATE INDEX IF NOT EXISTS`；改表结构才动 `SCHEMA`（会触发全量重建）。`agallary.db` 是用户数据，升级必须写迁移。
- MediaStore 写操作只用系统确认的方式（红线 1）；拿 Uri 去删除/重命名用 `collectionUri()`，去要缩略图用 `thumbUri`。
- 外部来的 Uri 先过 `ShareUtil.isPrivateUri`。

## 12.4 日志

- 用 `AppLog.i/w/e/d`，消息以 `[模块]` 开头（`[Index]`、`[Thumb]`、`[Viewer]`…），方便 grep。
- 每帧、每页、每张缩略图的日志包在 `if (AppLog.verbose)` 里。性能脚本依赖的打点（`cold layout`、`first content frame`、`sync reason=`）是 `i` 级，benchmark 包默认开日志，**不要改它们的格式**，否则 `cold.sh` 之类的脚本取不到数。

## 12.5 提交与证据

- 只在本地提交，**不 push**：`git -c user.name=agallary-dev -c user.email=dev@local commit`。
- 标题「模块：做了什么」（中文），正文分条写改动与原因，带证据路径（`tmp/<日期>-verify/<步骤>/VERIFY.md`）；性能改动必须附交替 A/B 结果。
- 按文件/主题分提交（10-optimise 的 R8 keep、R8 optimize、仓库卫生各是一个提交）。
- `tools/env.sh`、`local.properties`、`keystore/`、`dist/`、`tmp/*`、`.kotlin/`、`.workbuddy/` 不入库。

## 12.6 文档

- 本文件是唯一权威文档；改了行为就改对应章节，并在第 16 章记一条。
- 数字必须能指到证据文件；做不到就写「未实测」。决定写成 ADR（背景 → 决定 → 代价 → 证据），被推翻的 ADR 标「已取代」而不是删掉理由。

---

# 13. 代码索引

行数为 1.4.0 工作副本统计（含注释与空行）。路径相对 `app/src/main/java/com/agallary/`。

| 文件 | 行数 | 职责 |
| --- | ---: | --- |
| `AgallaryApp.kt` | 138 | Application + `AppContainer`：日志、依赖、Coil 装配、冷启动预读版面 `earlyLayout` |
| `MainActivity.kt` | 103 | 唯一 Activity：edge-to-edge、外部 VIEW/SEND、前后台、等偏好与版面、debug 慢帧日志 |
| **数据** | | |
| `data/TimelineIndexStore.kt` | 431 | `timeline_index.db`：表结构、直方图、分页、文件夹、位置、meta、`write {}` 与 `applyHidden` |
| `data/MediaSync.kt` | 260 | MediaStore → 索引同步：FULL / DELTA / 对账 / API 29 签名 / 隐藏 / 本地补充项 |
| `data/IndexedTimelinePagingSource.kt` | 177 | 时间流按位置分页源 + `TimelineLayout`（版面、二分查找、年份刻度、气泡文字） |
| `data/IndexedFolderPagingSource.kt` | 57 | 文件夹详情从索引分页 |
| `data/MediaStoreRepo.kt` | 821 | MediaStore 全部读写：投影、可见性、排序键、keyset 分页、同步用的流式读取、收藏、删除 |
| `data/AlbumStore.kt` | 269 | `agallary.db`：自建媒体库、媒体库项、旧隐藏兼容、API 29 收藏 |
| `data/HiddenVault.kt` | — | 隐藏媒体私有目录加密库（`filesDir/vault/`）：PIN 包裹主密钥、`AES/CTR/NoPadding` 文件与文件名加密、缩略图加密、临时流式解密预览、取消隐藏恢复 |
| `data/LocalIndexStore.kt` | — | 全盘扫描（`FullScanner`，自动跳过点文件与排除目录，支持音频入索引）与 `local_index.db` |
| `data/MediaModels.kt` | 140 | `MediaItem`（`key`、`timelineTime`）、`thumbUri`、`collectionUri()`、`FolderEntry`、`Album`、`SearchFilter` |
| `data/SettingsStore.kt` | 86 | `agallary_settings`：主题、风格、降低特效、列数、PIN 哈希与退避、全盘扫描 |
| `data/InMemoryPagingSource.kt` | 28 | 内存列表分页（扫描补充、小库音频合并） |
| **界面** | | |
| `ui/AppShell.kt` | 892 | 路由栈、首页常驻、两层 `AnimatedContent`、分享/删除/收藏确认、隐藏相册解锁与重新上锁 |
| `ui/GalleryViewModel.kt` | 863 | 唯一状态源：版面状态、分页流、同步调度、相簿/隐藏/收藏/删除/PIN、全盘扫描 |
| `ui/AvViewerHost.kt` | 311 | `AvViewerHost`（列表 + 下标）与 `IndexedViewerHost`（按位置）；边缘滑动翻页；屏幕方向 |
| `ui/ZoomableImage.kt` | 256 | 缩放/双击/平移画布；动图回调强引用；手势中暂停模糊 |
| `ui/PagingFlows.kt` | 19 | `rememberPagingFlow`：页面作用域的 `cachedIn` |
| `ui/Selection.kt` | 42 | 多选状态 |
| `ui/ImmersiveMode.kt` | 61 | 沉浸式：隐藏/恢复系统栏 |
| `ui/components/MediaGrid.kt` | 1095 | `TimelineGrid`、`MediaGrid`、`appendGridEntries`、`MediaCell`、`FastScroller`、年份气泡、`rememberCellThumb`、`GridThumbLoader` |
| `ui/components/GlassBars.kt` | 235 | `GlassNavBar`（悬浮导航胶囊/纯色导航栏）、`GlassActionBar`、`SelectionBottomBar` |
| `ui/components/Dialogs.kt` | 344 | `EmptyState`、`GlassAlertDialog`、`GlassBottomSheet`、`GlassDropdownMenu`、文本输入/确认对话框、`AlbumPickerSheet` |
| `ui/screens/TimelineScreen.kt` | 196 | 时间流：双指列数、列数回弹、版面与数据同帧切换、首屏打点、兜底网格 |
| `ui/screens/AlbumsScreen.kt` | 456 | 相簿页（文件夹相簿 + 我的相簿）与相簿详情 |
| `ui/screens/FoldersScreen.kt` | 210 | 文件夹列表与详情 |
| `ui/screens/AudioScreen.kt` | 130 | 音频列表 |
| `ui/screens/SearchScreen.kt` | 292 | 搜索：文件名/类型/日期 |
| `ui/screens/SettingsScreen.kt` | 561 | 设置：外观（预览）/ 网格 / 查看器 / 媒体索引 / 隐私 / 权限 / 关于 |
| `ui/screens/HiddenScreen.kt` | — | 隐藏媒体：5 连击入口、首设 PIN、PIN 解锁与退避提示、页内修改 PIN、取消隐藏解密恢复 |
| `ui/screens/HistoryScreen.kt` | — | 最近打开历史页（搜索旁入口）：按时间倒序展示打开记录，支持点开、单条移除与清空 |
| `ui/screens/TrashScreen.kt` | — | 最近删除：恢复与再次删除永久清除（`createDeleteRequest`） |
| `ui/screens/ScanExtrasScreen.kt` | 78 | 扫描补充 |
| `ui/screens/PermissionScreen.kt` | 95 | 权限引导 |
| `ui/theme/Glass.kt` | 434 | `GlassSpec` 令牌、`glassSurface/Card/Pill/Backdrop`、暂停模糊与雾、`GlassScaffold`、导航区保护层、弹窗根模糊计数 |
| `ui/theme/Motion.kt` | 127 | 动效令牌与组合转场、`pressScale` |
| `ui/theme/Theme.kt` | 241 | 四套配色、字体、形状、`blurActive` 判定、省电监听、窗口栏位设置、弹窗根模糊 |
| **查看器（移植自 AvifViewer，`av/`）** | | |
| `av/ui/ViewerScreen.kt` | 1469 | 图片查看器：解码、缩放/旋转、信息、另存/重命名/删除、实况、大文件预览 |
| `av/ui/PlayerScreen.kt` | 1338 | 视频/音频播放器：进度/倍速/旋转/循环/轨道信息/错误页/续播 |
| `av/ui/AppViewModel.kt` | 194 | 查看器 ViewModel：设置、`DecodeCache`、`onTrimMemory`、历史 |
| `av/ui/MotionPhotoPlayer.kt` | 340 | 实况原位播放 |
| `av/ui/MetadataSheet.kt` / `MediaInfoSheet.kt` | 185 / 159 | EXIF/文件信息面板、轨道信息面板 |
| `av/media/MotionPhoto.kt` | 158 | 实况检测（ftyp 扫描）、抽取、FileProvider Uri |
| `av/media/MediaProbe.kt` / `MediaSniffer.kt` | 362 / 164 | 容器/轨道探测、容器嗅探 |
| `av/media/MediaCapability.kt` | 170 | 硬解/软解、HDR 判定 |
| `av/media/AudioMix.kt` / `CountingDataSource.kt` / `MediaModels.kt` | 115 / 62 / 68 | 音频处理、带字节统计的 DataSource、播放器模型 |
| `av/data/SettingsStore.kt` | 127 | `viewer_settings` |
| `av/data/DecodeCache.kt` | 57 | 解码结果 LRU |
| `av/data/BookmarkStore.kt` / `HistoryStore.kt` / `ResumeStore.kt` | 97 / 90 / 85 | 书签、打开历史、续播位置 |
| **解码** | | |
| `decode/ImageRouter.kt` | 213 | 解码总入口，按格式与策略分派 |
| `decode/AvifDecoder.kt` / `AvifItemExtractor.kt` / `AvifProbe.kt` | 501 / 391 / 241 | libavif 软解、AVIF item 提取、AVIF 探测 |
| `decode/DirectStillDecoder.kt` | 278 | 直连 MediaCodec 解静态图 |
| `decode/HeicDecoder.kt` / `HeifProbe.kt` / `HeifFrameDrawable.kt` / `HevcLimits.kt` | 124 / 168 / 176 / 88 | HEIC 软解、探测、序列动画、HEVC 能力边界 |
| `decode/JxlAnimation.kt` | 293 | JXL 动画 |
| `decode/TiffDecoder.kt` / `RawDecoder.kt` / `RawDecoderNative.kt` | 511 / 135 / 35 | TIFF、RAW（LibRaw JNI） |
| `decode/SoftwareDecoders.kt` / `AnimatedDecoders.kt` | 256 / 83 | WebP/BMP/JXL/SVG 软解分派、GIF/动态 WebP |
| `decode/BitmapBudget.kt` / `NativePolicy.kt` / `ChannelCalibration.kt` / `NativeSelfTest.kt` | 70 / 270 / 90 / 116 | 位图预算、AUTO 策略、通道标定、自检 |
| `decode/CodecLimits.kt` / `DeviceCapabilities.kt` / `GlFrameReader.kt` | 186 / 191 / 489 | 编解码器上限、设备能力、GL 读回 |
| `decode/ReleasableDrawable.kt` | 14 | 可释放原生资源的 Drawable 接口 |
| **其他** | | |
| `format/ImageFormat.kt` | 210 | 魔数/brand/扩展名三级格式识别 |
| `meta/ExifParser.kt` / `MetaExtractor.kt` | 437 / 226 | EXIF 解析、元数据聚合 |
| `model/Models.kt` | 140 | 查看器模型：解码策略、视频解码、屏幕方向、`AppSettings`、另存格式 |
| `util/Thumbnails.kt` | 488 | `ThumbnailFetcher`、`SystemThumbs`、持久缓存写盘、`ThumbStats` |
| `util/AppLog.kt` | 162 | 日志：logcat + 文件，单线程写，`verbose` |
| `util/Permissions.kt` / `ShareUtil.kt` / `UriIo.kt` / `Fmt.kt` / `PerfTrace.kt` | 81 / 66 / 156 / 84 / 38 | 权限、分享与私有 Uri 判定、Uri 读写、格式化、分段耗时 |
| `io/github/anilbeesetti/nextlib/media3ext/ffdecoder/*.kt`（不在 com.agallary 下） | 99 + 242 | NextLib 的 FFmpeg 媒体源工厂与渐进式解复用器（`libffdemux.so` 回调，`@Keep`） |

1.4.0 删掉的文件：`ui/screens/ViewerScreen.kt`（旧自研查看器）、`ui/MediaLoader.kt`、`ui/components/SelectionBar.kt`、`decode/{DirectCodecProbe,HeadlessBench,CodecDiag,DecodeBench,NativeProbe}.kt`、`util/DiagReport.kt`。

---

# 14. 技术决策 ADR

> 格式：**背景 → 决定 → 代价 → 证据**。只记录「当时为什么这么选」。1.4.0 重新编号；旧编号（1.3.0 文档里的 ADR-01…31）写在括号里。被推翻的决定标「已取代」，理由保留。

## A. 架构与导航

### ADR-01 全 Compose（旧 01）
背景：大量自定义格子与手势。决定：全 Compose，不用 RecyclerView。代价：组合开销高于 RecyclerView，必须严格控制重组（8.9）。

### ADR-02 单 Activity + 自定义路由栈（旧 02）
背景：需要首页常驻、查看器可以盖在任意页上。决定：`mutableStateListOf<Route>` 自己管栈，不用 Navigation-Compose。代价：没有现成的 deep link / 返回栈保存，BackHandler 与转场自己实现。

### ADR-03 覆盖层路由在组合期推出，查看器按入栈令牌区分（新）
背景：基线 2dac2ba 上点 999 显示 #11999、再点 996 仍显示 #11999、再点 998 显示 #11996〔0-baseline〕。原因：覆盖层画的是 `overlayRoute`，它只在 `LaunchedEffect(route)` 里更新，晚一帧，且返回时从不清空；从首页连续打开两次查看器时，第一帧复用了上一个查看器实例。更隐蔽的放大器：退出动画（180–200 ms）没播完就点下一张时，同一个 `AvViewerHost` 被复用，不带 key 的 `remember` 留住了旧 index〔diag〕critique #1、#2。
决定：
1. 覆盖层显示的路由**在组合期由栈直接推出**，不经过任何 `LaunchedEffect` 或状态副本（c1ea9bc 用 `shownRoute` + `SideEffect` 记 `lastOverlay`；3583ab3 起是 `AnimatedContent(targetState = route)`；695ecfd 拆成两层，查看器层 `targetState = viewerRoute`）；
2. `Route.Viewer` 带 `navToken = System.nanoTime()`，查看器层 `contentKey = navToken`：同一位置连续打开两张图，必定是全新的查看器。**不用 data class 的 equals 做 key**（会逐项比较整个 items 列表）；
3. `AvViewerHost` 的 `index` 以 `(items, startIndex)` 为 key（必需，不是保险）。
代价：两层 `AnimatedContent` 的转场规则要自己维护；退出动画期间约 200 ms 内的点击会被正在退出的层吞掉（§15）。
证据：修复后连续 4 次打开 999/996/998/997 都显示点中的那张，BACK 后 300 ms 重开也正确〔1-fix23〕；此后每轮回归都复测〔2-fix1〕〔3-repair〕〔5-jank-fix〕〔7-glass〕〔8-polish〕〔11-final〕2a/2b。

### ADR-04 首页常驻，被盖住的层不画（旧 06，更新）
背景：只渲染栈顶时，打开查看器会销毁首页，返回丢位置且重建卡顿。决定：首页 `HomeScaffold` 始终组合；第一层/第二层盖在上面；被完全盖住且转场结束的层 `alpha = 0`，跳过绘制。代价：首页在后台占内存；覆盖层要吞掉空白处的点击。GPU 收益没测〔10-optimise〕。

### ADR-05 网格状态提升到导航层（旧 07）
决定：`LazyGridState` 放在 `AppShell`，详情页按 id 建 map。代价：内存随打开过的详情页增长。

### ADR-06 单一 ViewModel + 手写依赖容器（新，记录既有决定）
背景：数据源只有一个 MediaStore + 几个本地库；「收藏后时间流、相簿详情、查看器都要刷新」在多个 VM 之间很难同步。决定：全局唯一 `GalleryViewModel`；依赖由 `AppContainer` 手写，不用 Hilt/Koin。代价：VM 文件大（863 行）。

### ADR-07 不用 Room / 注解处理器（新，记录既有决定）
决定：所有库手写 `SQLiteOpenHelper`。原因：只有几张表；避开 kapt/KSP 与 Kotlin 2.3 的版本对齐问题（构建稳定性优先）。代价：迁移、游标映射手写。

## B. 数据与分页

### ADR-08 持久时间流索引（新）
背景：每次冷启动从今天开始读 MediaStore keyset，记不住全库；快速滚动条只覆盖已加载页（3 次拖到底只到 2025-12-29）〔0-baseline〕。决定：`timeline_index.db` 存全部时间流行和 `day` 列，冷启动从按天直方图出版面、按位置分页；MediaStore 只在后台同步（3.2）。代价：首次安装要全量建一次（12,000 行 benchmark 1.8 s / debug 7.3 s）；索引是 MediaStore 的缓存，结构变了要删表重建；多一份几 MB 的库。证据：冷启动 `[MediaStore] page loaded` 0 行，拖到底直接加载 offset 11875〔2-fix1〕(b)。

### ADR-09 同步：FULL / DELTA / id 对账 / API 29 签名，代号不变跳过对账（新）
背景：要在不扫全库的前提下发现增删改。决定：见 3.3。删除不改幸存行的 `generation_modified`，所以要对账；代号不变时跳过对账（跳过前冷启动 NOOP 同步 benchmark 68–180 ms、debug 244–335 ms〔2-fix1〕(b)〔3-repair〕），部分授权例外。代价：依赖「MediaProvider 每个写事务都推进代号」这一行为；API 29 只能靠签名做全量。证据：增 3 删 1 都正确且视图不动〔2-fix1〕(d)；启动同步 −48 ms（7/7）、fresh −129 ms（6/6）〔10-optimise〕。

### ADR-10 隐藏标记在 SQL 里过滤，并与同步共用一把锁（新）
背景：隐藏是本地标记，MediaStore 不知道。应用层过滤会让 placeholder 的总数和偏移错位；review 发现 FULL 先以 hidden=0 提交、事后另开事务补，且隐藏写在锁外、同步用开始时的快照〔3-repair〕findings 1、2。决定：`hidden` 列 + SQL 过滤；FULL 在同一事务内落隐藏标记；所有改 hidden 的写持 `MediaSync` 的 Mutex，在写事务内现取集合。代价：隐藏/取消隐藏要等正在跑的同步结束。证据：FULL 中途隐藏的竞态复现与修复〔3-repair〕。

### ADR-11 排序键统一为 `CASE WHEN datetaken > 0 …`（新）
背景：SQL 用 `COALESCE(datetaken, date_added*1000)`，游标值用 `timelineTime`，`datetaken = 0` 或负数时两者不同，会漏行/重复行，重复 key 让 LazyGrid 崩溃〔diag〕critique #10。决定：SQL、`MediaItem.timelineTime`、索引 `t` 三处同一表达式；游标参数 `CAST(? AS INTEGER)`。代价：改排序语义要三处同改。

### ADR-12 时间流按位置分页：placeholder + jumping + 写入版本失效（新；取代旧 03/04/05 对时间流的适用）
背景：keyset 分页无法跳到任意位置，`maxSize` 回收后要靠 prepend 补；滚动条只能覆盖已加载部分。决定：索引上 `LIMIT/OFFSET`（本地几十毫秒），`itemsBefore/After` 让 `itemCount` 一开始就是全库；`jumpThreshold 1200`、`maxSize 2000`；分页源记下索引写入版本，变了就 `Invalid`。代价：OFFSET 依赖索引在两次读之间不变（靠版本号兜住）；查看器不能再拿「已加载列表」（ADR-42）。

### ADR-13 MediaStore keyset 分页保留给兜底/搜索/音频/回收站（旧 03/04/05，更新）
决定：`(时间, _id)` 双向游标，`200/400/400`，`maxSize 30000`。代价：游标必须 CAST；排序字段被改时游标语义要跟着改（ADR-11）。

### ADR-14 `appendGridEntries` 从最后一组首个格子的 `Cell.index` 重算（旧 09，修订）
背景：增量分组本身是对的（每页对全部已加载项全量重算是主线程上的 O(n)），但旧实现把条目下标当媒体下标，每页丢「已加载组头数」张照片，12,000 张丢 1,822 张，并且差值超过一页后每次追加都在主线程上全量重建〔0-baseline〕〔diag〕critique #4。决定：从 `Cell.index` 重算；头部不一致时全量重建。代价：逻辑更复杂；非追加的变化（刷新、prepend）走全量。证据：修复后 cells == items、单次 13–18 ms〔1-fix23〕。现在只有兜底网格用它（时间流由 `TimelineLayout` 决定条目）。

### ADR-15 日期组头 + 整行 span（旧 08）
决定：自己算组头，`GridItemSpan(maxLineSpan)`，不用第三方 sticky header。时间流的组头由 `TimelineLayout` 给出；兜底网格由 `buildGridEntries` 推出。代价：兜底网格绕过了 Paging 的 `items()`，要手动按媒体下标发预取 hint。

### ADR-16 文件夹聚合与文件夹详情走索引（旧 28，更新）
背景：以前进相簿页才把整库从 MediaStore 流一遍做聚合（惰性但仍是 O(全库)）；文件夹详情让 MediaProvider 对 CASE 表达式排序做全表扫描。决定：索引 `GROUP BY bucket_id`（9 个文件夹 73 ms，〔2-fix1〕Other）；详情用 `IndexedFolderPagingSource` + `idx_media_bucket_t`（debug 一页 400 项 82 ms，〔10-optimise〕）。索引未就绪时退回 MediaStore。代价：库多 536 KB。

### ADR-17 分页流由页面作用域缓存（新）
背景：每进一次文件夹/相簿、每个搜索词都在全局 VM 里留下一条永远活着的 `cachedIn` 流。决定：`rememberPagingFlow` 用页面的 `rememberCoroutineScope`；搜索换词 `flatMapLatest`。代价：页面离开组合就丢缓存（查看器盖住时不离开组合，所以返回仍能复用）。

### ADR-18 相簿项存 URI 字符串（旧 27）
决定：`media_uri` 为主键的一部分。代价：URI 较长；跨卷迁移失效；换设备后 `_id` 全变，所以数据迁移排除全部数据（1.6）。

### ADR-19 收藏：系统列优先，写不进就走系统确认（旧 24，更新）
背景：API 30+ 别的应用的照片 MediaProvider 会静默忽略 `is_favorite` 写入，旧代码不看返回值照样写进索引，界面显示了一个并不存在的收藏，直到下次全量重建才消失。决定：看返回值；失败的交给 `createFavoriteRequest`，确认后才写索引；API 29 用本地表。代价：多一次系统弹窗。证据：〔10-optimise〕Favourite。

### ADR-20 全盘扫描：MANAGE_EXTERNAL_STORAGE + 自有索引，补充项进时间流索引（旧 17/29，更新）
决定：申请「所有文件访问」（默认关），自建 `local_index.db`，只读；补充项以 `volume='local'` 写进时间流索引统一排序（id = 路径 SHA-1 取 63 位，原来 `String.hashCode` 31 位会撞 key 让 LazyGrid 崩）。代价：敏感权限；1.4.0 这条路径未实测。旧的「≤ 15,000 条才内存合并，否则补充项只在扫描补充页」只剩音频页在用。

## C. 缩略图

### ADR-21 缩略图用媒体集合 Uri + 固定档位（新；**取代旧 ADR-13「缩略图按列数请求尺寸」**）
背景：旧做法按 `屏宽/列数` 请求、拿 files Uri 去要缩略图：files Uri 拿不到系统缩略图缓存（图片退化成整图采样、视频一路失败到抽帧），每个列数各一份缓存〔diag〕critique #7。决定：`thumbUri`（images/video 集合）；请求尺寸归到 192/256/384/512 档；key `th:v1:卷:id:修改时间:档位`。代价：档位比格子略大（3 列 356 px → 384 档）。

### ADR-22 系统缩略图：复用 provider client、解到档位（新）
见 5.3。证据：384 档拿到 512×384 而不是 640×480（像素 −36%）〔5-jank-fix〕；provider 锁排队约 500 ms/次甩动〔4-profile〕。

### ADR-23 不用硬件位图（新，已否决的方案）
背景：想把位图上传挪出 RenderThread。决定：**不采用** `ALLOCATOR_HARDWARE`。证据：模拟器上 verify 态 janky 24.6% → 75.4%（0/5），p90 54 → 143 ms，之后连「设置」对照都 27%〔5-jank-fix〕s4。代价：上传仍在 RenderThread（用 `prepareToDraw()` 在 IO 线程提前触发）。重新评估的前提：有 arm64 真机的交替 A/B 数据。

### ADR-24 持久缩略图缓存只存兜底档（新，实测决定）
背景：想让冷启动后缩略图不再重新生成。决定：MediaProvider 已经跨重启缓存了系统缩略图，自家磁盘命中（fetch 20–22 ms）并不比系统档（12–14 ms）快，端到端 p50 34–47 ms 对 42 ms；所以 `cacheDir/thumbs_v1`（512 MB）只写每次都要整图解码的兜底档，命中时用 `BitmapFactory` 直接解，不走 Coil 的 `SourceResult`（那条路 p50 165–213 ms）〔2-fix1〕(c)。代价：两套缓存并存，测量时要知道是哪一档（`[Thumb] stats` 的 `tiers`）。

### ADR-25 格子只重画不重组（新）
见 5.5。证据：verify 态 10.28 → 7.15%（5/5），单独这一步〔5-jank-fix〕s3。代价：格子变直角、没有点按涟漪、组头数字基线对齐。

### ADR-26 缩略图兜底链（旧 14，更新）
背景：1.3.0 时真机上有一批标成 image/jpeg、实际是大尺寸 AVIF 的照片，系统缩略图和 `BitmapFactory` 都失败，出现灰格子（`tmp/real-app.log` 有 30 行 `[Thumb] 缩略图失败`；当时的统计没有留下证据文件）。决定：系统缩略图 → 平台 `ImageDecoder` + `setTargetSampleSize` → `BitmapFactory` 采样 → 抽帧；视频直接抽帧；每级之前检查取消。代价：失败路径长；兜底档结果写盘（ADR-24）。

## D. 主题与动效

### ADR-27 Haze 锁定 1.1.1（新）
背景：要默认毛玻璃，但工程锁在 Compose BOM 2024.10.01（compose-ui 1.7.5），升级 Compose 不在范围内。决定：`dev.chrisbanes.haze:haze:1.1.1`，它是最后一个精确依赖 `ui-android 1.7.5` 的版本：1.3.x 拉 1.7.7，1.4–1.5.0 拉 1.7.8 和 core-ktx 1.15，1.5.4 拉 activity 1.10.1，1.6.0+ 基于 Compose Multiplatform 1.8。`dependencyInsight` 确认 ui 仍是 1.7.5、activity 1.9.3、core 1.13.1〔7-glass〕Dependency gate。API 名是 `Modifier.haze` / `hazeChild`。代价：用不到新版 Haze 的特性；升级 Compose 时要同时评估 Haze。

### ADR-28 模糊只用在内容上方的栏位；弹窗模糊根节点；视频不模糊（旧 31 拆分）
见 7.3。代价：查看器/播放器的栏位样式偏离 AvifViewer 原样（行为不变）；API 29–31 只有半透明着色。

### ADR-29 内容滚动时暂停模糊，叠同色雾（新）
见 7.4。证据：一直模糊 p90 +8.7 ms → 暂停后 +2.0 ms〔7-glass〕；雾与导航保护层的消融测不出代价〔8-polish〕。代价：滚动开始/结束时玻璃在「糊/不糊」之间切换，靠 90/220 ms 的雾遮住。

### ADR-30 三键导航区由应用画保护层（新）
见 7.6〔8-polish〕#1。代价：要自己判断三键/手势导航（`tappableElement`）。

### ADR-31 统一动效令牌（新）
决定：所有时长/曲线/弹簧从 `Motion` 取；装饰性动效受「降低特效」控制；格子不加任何动效。代价：新动效要先在令牌里定义。

### ADR-32 辅助控件取主题色，不写死白色（旧 23）
背景：滚动条写死 `Color.White`，浅色主题几乎不可见。决定：用 `colorScheme` / `LocalGlass`。

## E. 性能与构建

### ADR-33 App Baseline Profile：profiling 包 + 脚本采集（新）
背景：侧载/adb 安装后代码解释或 JIT 执行，APK 里只有库规则；同一个 APK verify 13.80% vs speed-profile 1.71%〔4-profile〕。决定：`tools/baseline-profile.sh` 在不混淆的 profiling 包上跑路线采集，不引 Macrobenchmark 模块；R8 按映射改写。代价：要 userdebug 模拟器；路线坐标绑定 1080×2400；热路径改了要重采（8.8）。证据：退化中的模拟器上 fresh 态 8.44 → 6.09%（5/5），健康时中性〔5-jank-fix〕s1/s2。

### ADR-34 性能结论只认 benchmark 包 + 交替 A/B + 健康闸门（新）
见第 8 章。代价：一次可信的比较要 30–60 分钟（含重启模拟器）。反例：2-fix1/3-repair 在退化的模拟器上测出 76–89% 的 janky，结论全部作废〔4-profile〕。

### ADR-35 ABI 按 buildType 声明（新）
见 9.2。证据：release 去掉漏进来的 x86_64 后压缩体积 −9.9 MB〔10-optimise〕。

### ADR-36 R8 optimize + 只按 JNI 实际引用 keep（新）
见 9.5。证据：dex 10,794,812 → 4,913,652 B（−54.5%），verify 态甩动 −3.83 点（6/6）〔10-optimise〕。代价：新增 JNI 依赖时要手工核对 keep；FFmpeg/libass/AVIF/HEIC/JXL/RAW/TIFF 的原生路径没在 arm64 上回归（§15）。

### ADR-37 原生库不压缩（`useLegacyPackaging = false`）（新）
见 9.6。代价：APK 文件变大；jxl-coder 的 4KB 对齐库在 16KB 页设备上两种模式都加载不了（与本决定无关，但同处记录）。

### ADR-38 日志默认随构建类型（新）
背景：以前 `AppLog.enabled = true` 无条件，正式版每次冷启动都写日志文件。决定：`BuildConfig.LOG_DEFAULT`（release false，其余 true），设置从进程启动起生效；写线程按需刷写（不再每秒唤醒）。代价：release 用户报问题时要先让他打开「调试日志」。

### ADR-39 冷启动：Application 里预读版面，首个重量级组合最多等 150 ms，同步推迟到首屏之后（新）
背景：版面要等 VM 创建后才开始读，结果排在首个重组后面，首页先按 Loading（空白）画一遍。决定：见 2.4。代价：`MainActivity` 多一个 150 ms 的门；启动同步最多推迟 2 s。证据：首屏内容 −109 ms（5/5）〔10-optimise〕。

## F. 查看器与媒体

### ADR-40 查看器移植 AvifViewer（旧 15）
背景：要求 UI/控件与 AvifViewer 一致。决定：整体迁入 `com.agallary.av`。代价：上游更新要重新 diff；两套设置 store 并存；毛玻璃之后外观已不完全一致。

### ADR-41 查看器翻页用屏幕边缘滑动（旧 16）
背景：缩放手势消费横向拖动，套 Pager 必冲突。决定：左右各 48dp 内起手才翻页。代价：中间区域不翻页。

### ADR-42 时间流打开查看器只带点中项 + 绝对位置（新）
背景：开 placeholder 后「已加载列表」不完整；快速滚动到 2021 年点开一张时尤其如此。决定：`Route.Viewer(items = [点中项], timelinePosition = pos)`，`IndexedViewerHost` 先按 `(卷,id)` 校准位置，再按需读前后 30 条。证据：2021 年的照片经快速滚动条打开正确（#00002 pos 11998）〔2-fix1〕(e)。

### ADR-43 单一 FileProvider，只开放必要目录（旧 18/19，更新）
背景：两个同 class 的 provider 会让 authority 串台；旧的 `root-path /`、`files-path`、整个 `cacheDir` 让别的应用经分享拿到数据库、日志和（含隐藏相册的）缩略图缓存。决定：唯一 `${applicationId}.files`，只开放 `motion/`、`clip/`、外部存储、`/storage`；外部 Uri 过 `isPrivateUri`。代价：新的临时目录要显式加到 `file_paths.xml`。

### ADR-44 实况照片：扫 ftyp 为主、抽取保留 3 个、首帧才收转圈（旧 20/21/22）
见 6.5。代价：最多读 64 MB；起播慢时有转圈。

### ADR-45 删除走系统回收站（旧 26，更新）
决定：`createTrashRequest`（查看器与网格一致）；Android 10 走旧存储模型直接删。代价：Android 10 删除不可恢复；API 29 路径只做了静态检查。

### ADR-46 隐藏相册：PIN 哈希 + 退避 + 重新上锁；是访问控制不是加密（旧 25，更新）
决定：只存 `SHA-256("agallary:" + pin)`；连续错 5 次锁 30 s 并翻倍（上限 1 h，存 DataStore，杀进程不清零）；清除/修改 PIN 先验证当前 PIN；后台 > 30 s 重新上锁；在栈里时最近任务不留截图；删掉生物识别；文案「已锁定」并说明文件在其他应用里可见。没有上 PBKDF2：4–6 位数字只有约 111 万种组合，加盐慢哈希价值低〔10-optimise〕privacy-paths-ux-06。代价：忘记 PIN 只能清数据。

## G. 其他

### ADR-47 双指列数只处理两指以上（旧 12）
决定：`PointerEventPass.Initial` 自己判按下的指针数，≥ 2 才算 zoom 并消费；一次手势改一档。代价：固定阈值。

### ADR-48 快速滚动条自绘；静止只留拇指（旧 10/11，更新）
决定：自绘轨道/拇指/年份刻度；气泡渲染在网格全宽层（放在窄容器里会被挤成竖排）；静止时只留拇指，轨道与刻度在滚动/拖动时及其后 1.2 s 显示（alpha 在绘制阶段读）；触摸条 24dp，静止时只有拇指附近 ±16dp 可点（以前 40dp 的兄弟 `pointerInput` 即使不消费也会挡住右列格子的点按）；拖动以抬手位置为准（主线程忙时 move 会被合并，1.2 s 的拖动只处理了 5–7 个 move，停在 11% 处）〔8-polish〕#7/#13、Extra fixes。代价：几何与手势细节自己算。

### ADR-49 启动图标：`tools/icon/build_icon.py` 是唯一几何来源（新）
背景：自适应图标要同时产出 VectorDrawable、SVG、预览，并满足安全区。决定：所有几何写在脚本里，SVG 与 VectorDrawable 从同一节点列表生成，直接写入 `res/drawable/`（**不要手改那三个 XML**）；脚本断言前景任意绘制点距中心 ≤ 33dp（当前 31.42dp，缩放 0.91）、单色层 ≤ 30dp（27.76dp，缩放 0.84）；不提供 PNG mipmap（minSdk 29 全走 adaptive-icon）〔9-icon〕、`tools/icon/NOTES.md`。运行：`python tools/icon/build_icon.py`（需 resvg-py、Pillow、shapely）。代价：改图标要改代码。

### ADR-50 文档合并为单文件（旧 30）
决定：`docs/A相册-开发文档.md` 唯一权威，README 只讲上手。代价：单文件很长，靠目录导航。

---

# 15. 已知限制与待办

## 15.1 已知限制

| 项 | 说明 | 证据 |
| --- | --- | --- |
| 没有真机数据 | 1.4.0 的所有性能数字来自 x86_64 模拟器；arm64 装机占用是估算 | 〔10-optimise〕 |
| 原生路径未在 arm64 回归 | FFmpeg 解复用/解码、libass、AVIF、HEIC、JXL 动画、RAW、TIFF 在新的 R8 keep 规则下没有在 arm64 设备上跑过（JNI 名字只在 mapping 里核对过） | 〔10-optimise〕 |
| ~~16KB 页设备上 JXL 不可用~~ | **2.0.0 已彻底解决**：移除 4KB 对齐 `jxl-coder`，自建 16KB 对齐纯解码器 `libjxljni.so`（静态链接无 `libc++_shared.so`），2.0.0 正式包 13/13 `.so` 100% 通过 `check_16kb.py`（`BAD: 0 / 13`） | 2026-12-02 2.0.0 终验 |
| 两个设置项无效 | 「时间流显示视频」（`show_videos`）「最新优先」（`newest_first`）只写 DataStore，没有任何查询读取：时间流总是混排视频、最新在前 | 代码检索 `showVideos` / `newestFirst` 只出现在 `SettingsStore.kt` 与 `SettingsScreen.kt` |
| 新照片插在可见区上方 | 停在顶部时新增的照片出现在可见区上方（滚动锚点留在原来的组），要往上滑或拖滚动条才看得到 | 〔11-final〕N3 |
| 退出动画吞点击 | BACK 后约 200 ms 内落在画面上的点击被正在退出的查看器层吞掉（3fbb87e 的 `AnimatedVisibility` 也一样） | 〔7-glass〕〔8-polish〕 |
| ~~查看器打开时短暂转圈~~ | **2.3.0 已彻底解决**：移除查看器居中转圈 loading 与「正在解码，请等待」遮罩，首帧即呈现缩略图柔和模糊占位，主图解码完成后以 `Motion.MICRO` 丝滑过渡至高清画面 | 2026-12-06 2.3.0 验收 |
| 旋转只改显示 | 不写 EXIF、不改文件 | 〔11-final〕N7 |
| 隐藏媒体加密与忘记 PIN | 已升级为应用私有目录 `filesDir/vault/` + PIN `AES-128-CTR` 流加密与文件名加密，系统相册与其他应用不可见；忘记 PIN 无法解密已加密的私有文件 | 2026-11-22 验收实测 |
| Android 10 | 没有系统回收站，删除不可恢复；API 29 删除/重命名路径只做了静态检查 | 〔10-optimise〕 |
| 全盘扫描 | 需要「所有文件访问」权限；已在 API 34 模拟器实测点文件跳过、排除文件夹与扫描音频入时间轴/音频列表 | 2026-11-22 验收实测 |
| AOT 态残差 | fresh/speed-profile 态下 3fbb87e 以来的代码 janky 比 fe0c41f 高 0.5–0.7 点、少 8–10 帧（p90/p99 更好），来源是 RenderThread 的 slow issue draw commands，未查清 | 〔5-jank-fix〕〔6-jank-check〕 |
| 模拟器限制 | 只有 goldfish 硬解码器（H.264 实测 `c2.goldfish.h264.decoder`），AV1 只能软解、很慢；FFmpeg 解复用（`libffdemux.so`）仅 arm64（无库时自动回退 Media3 默认解封装） | 〔11-final〕6g / 2026-11-22 |
| GPS 未实测 | 合成库无 GPS EXIF；动图（GIF/动态 WebP）与实况照片（`MVIMG_*.jpg`）已在 2026-11-22 完成模拟器实测 | 2026-11-22 验收实测 |

## 15.2 待办（来自 10-optimise 的未完成项与本次整理）

1. ~~轮换签名口令并清理诊断文件~~：2026-11-22 已完成（9.4）。剩下的是把 `keystore/` 与 `local.properties` 单独备份。
2. **查看器全分辨率按需解码**：现在只做了解码线程上的 `prepareToDraw`；按显示尺寸采样解码 + 放大时升级到全分辨率需要把源尺寸传进 `ZoomableImage`，并在升级时保持缩放与偏移，640×480 的合成库验证不了〔10-optimise〕performance-viewer-fullres-decode。
3. **查看器用网格缩略图做占位、预取前后张**（同上，依赖第 2 项）。
4. ~~**FFmpeg / libass 裁剪**~~：2.0.0 已完成——重编 `-Os --enable-small --disable-network` FFmpeg `n9.0.1` 与无 `libass` `libmedia3ext.so`，总原生库由 29.00 MiB 压至 9.57 MiB（−67.0%）。
5. **接上或删掉两个无效设置项**（`show_videos`、`newest_first`）：接上需要在索引查询里加条件并让版面直方图一致。
6. **新照片可见性**（N3）：同步后若新增项在可见区上方且用户在顶部，考虑滚到顶。
7. **合并两份设置 store**（需要 DataStore 迁移）。
8. **arm64 真机回归 + 性能基线**，包括硬件位图（ADR-23）在真机上的重新评估。
9. **查清 AOT 态残差**：用 Perfetto FrameTimeline 对比 fe0c41f 与当前代码的 fresh 态。
10. **单元测试（持续扩展）**：1.5.11–2.3.0 已补充 **18 组 152 项纯 JVM 单元测试**（`app/src/test/`），后续可继续扩展 `TimelineLayout` 下标换算与 `MediaSync` 对账差集覆盖。

---

# 16. 变更日志

## 2.4.2（2026-12-07，versionCode 37）

**端侧 AI 视觉骨干升级 `Apple MobileCLIP2-S2 HQ` + 视频打开零闪跳（SDR/HDR10）+ 查看器文字标注底部 Dock（居中红色删除）+ 设置页五大分组极简重构 + 列表视图「影集/我的组合」双指缩放切列（Full Release `75.25 MiB` / `78.91 MB` ≪ 100 MB，Lite Release `16.25 MiB` / `17.04 MB`）**

- **#5 端侧影集分类质变再升级：`Apple MobileCLIP2-S2 HQ` 混合量化（`SceneClassifier`、`AiClipScorer`、`AiModelCache`、`app/src/full/assets/ai/`）**：
  - 视觉骨干由 `MobileCLIP2-S0`（~11M）升级为 **`Apple MobileCLIP2-S2`**（~36M，DFN-2B 预训练），采用按通道 INT8 + 高离群层（`kurtosis > 35` / stem / head / depthwise）无损 FP16 混合量化（`mc2_s2_vision.onnx.gz` `32.06 MiB`，相对 136 MiB FP32 余弦相似度 **`0.999555`**）；
  - 同步升级为无裁剪完整画面 `256×256` 视野与 18 大影集 × 86 条零泄漏多原型嵌入表（`mc2_s2_prompts_v242.bin.gz` `80 KiB`），缓存目录升级至 `noBackupFilesDir/ai_models/v242/` 并自动清理旧版 `v240/`/`v241/`，继续全量走 ORT 1.21.1 原生 MLAS CPU EP（`addXnnpack = 0`）；
  - **72 张真实高难生活照基准（2.4.1 `MobileCLIP2-S0` vs 2.4.2 `MobileCLIP2-S2 HQ` vs 候选 `SigLIP2-B16-224 Q4F16`）**：

    | 指标 | 2.4.1 `MobileCLIP2-S0` | 候选 `SigLIP2-B16 Q4F16` | **2.4.2 `MobileCLIP2-S2 HQ`** | 相对 2.4.1 提升 |
    | --- | ---: | ---: | ---: | ---: |
    | **Precision** | 90.0%（FP 9） | 78.6%（FP 22） | **94.4%（FP 5）** | **+4.4 pp（误报 −44.4%）** |
    | **Recall** | 84.4%（FN 15） | 92.4%（FN 7） | **88.5%（FN 11）** | **+4.1 pp（漏报 −26.7%）** |
    | **Micro-F1** | 87.1% | 84.9% | **91.4%** | **+4.3 pp（错误率 −33.3%）** |
    | **Macro-F1** | 87.0% | 84.6% | **91.5%** | **+4.5 pp（错误率 −34.6%）** |
    | **单图耗时（桌面 CPU）** | ~85 ms | 275.8 ms | **~128.4 ms** | 1.5× 以内 |
    | **Full Release APK** | 66.42 MB | ~95.5 MB | **78.91 MB** | 低于 100 MB 红线 21+ MB |

  - Android 14 模拟器 28 张高难实测样张现场分析实证：`[AI-Model] Extracted mc2_s2_vision.onnx (37499 KB) in 692ms`，全库 153 张零崩溃完成，远景登山人像精准双标 `[landscape:0.86, portrait:0.64]`、日本寺庙精准判 `[architecture:0.99]` 并门控拦截人脸误报（`face=0.73`）、4/4 饮品、4/4 美食、4/4 宠物（0 人像误报）、2/2 野生动物全通。
- **#2 视频打开零闪跳修复（`PlayerScreen.kt`、`VideoSurfaceContainer.kt`、`AvViewerHost.kt`）**：
  - 新增 `PlayerOpenPolicy.resolveSurfaceChannel`：除杜比视界 Profile 5 GL 着色器外，常规 SDR 与 HDR/硬解 DV 视频自第 0 帧即统一挂载单一稳定 **`SurfaceView`**（彻底根治 2.4.1 首帧从 `TextureView` 动态切到 `SurfaceView` 引发的黑屏重建闪烁，`surfaceRecreations = 0`），并保留 2.4.1 `PixelCopy` 1/8 微缩帧实时光学毛玻璃；
  - 叠加 `firstFrameLatched` 首帧纯黑/封面过渡帘、幂等 `ImmersiveMode` 防系统栏连跳、纯黑查看器宿主底色，且视频页不再无效来回切 `window.colorMode`（仅图片页切 HDR 窗口色域）；
  - Android 14 模拟器实测：SDR（`vid_02_sdr_portrait_vivid.mp4`）`[PlayerOpen] mode=SurfaceView(SDR) surfaceCreated=1 firstFrameMs=1623 recreations=0 poster=true`；HDR10（`vid_03_hdr10_portrait_vivid.mp4`）`[PlayerOpen] mode=SurfaceView(SDR) surfaceCreated=1 firstFrameMs=435 recreations=0 poster=false` → 无缝原地升级 `[PlayerGlass] backdrop active mode=SurfaceView(HDR) size=90x160`（0 重建、肉眼截屏流畅通透）。
- **#3 图片查看器文字标注底部 Dock 与居中红色删除（`ViewerScreen.kt`、`strings.xml` × 10 语种）**：
  - 移除查看器右上角顶栏删除按钮（仅保留 `[旋转 90°, 更多 ⋮]`）；
  - 底部毛玻璃 Dock 升级为「图标 + 短文字标注」风格，将「删除」以红色高亮置中（静态图 5 槽 `[分享, 编辑, 删除(cx=540), 书签, 详情]`；动图 5 槽 `[分享, 播放, 删除(cx=540), 书签, 详情]`；实况 6 槽 `[分享, 编辑, 删除, 动图, 书签, 详情]`），新增 `viewer_dock_info` / `viewer_dock_play` / `viewer_dock_rotate` 补齐 10 国语言防折行截断，肉眼截屏实测全三态对称零裁切。
- **#4 设置页五大分组极简重构（`SettingsScreen.kt`、`strings.xml` × 10 语种）**：
  - 将设置页按使用心智重组为 **5 张直观卡片**：`外观`、`浏览与播放`、`媒体库与整理`、`缓存与智能分析`（Lite 自动标题 `缩略图与缓存` 且零 AI 项）、`关于与诊断`；
  - 删去自明开关与操作项的冗长说明副文，仅保留高价值动态信息（实时缓存体积/项数、`较占内存` 提示、`Android 10+ · 纯本地无联网`），10 国语言同步更新 `strings.xml`（343 键 × 10，全应用 **701 键 × 10 = 7,010 条** 零缺失），肉眼截屏三屏核验清爽克制。
- **#1 媒体库列表视图支持「影集 / 我的组合」双指缩放切列（`AlbumsScreen.kt`）**：
  - 抽出 `LibraryPinchPolicy.isPinchEnabled(isSelectionMode, hasCustomOrSmartSections)`，在文件夹列表视图下同步放开双指捏合缩放：上方「影集」与「我的组合」卡片流实时响应 2–4 列切列，下方文件夹列表行通过 `GridItemSpan(maxLineSpan)` 保持整行铺满不变形，肉眼截屏与单测双验通过。
- **验证与双包交付**：
  - Full & Lite 纯 JVM 单元测试各 **22 组 183 条 100% PASS**（新增 `LibraryPinchPolicy` 与 `PlayerOpenPolicy` 单测）；Android 14 (`API 34`) 模拟器 Full + Lite 全功能 E2E + 肉眼截屏 + Logcat 验证 **100% PASS、0 Java/Native Crash**；
  - 最终双签名正式包：`dist/A相册-2.4.2-ai.apk`（**`78,907,317 B` / `75.25 MiB` / `78.91 MB`**，SHA-256 `0a76ea1aceb48a97…`，7 份模型 `41.58 MiB`，16KB `BAD: 0 / 16`，v2 签名 PASS，0 网络权限）与 `dist/A相册-2.4.2-lite.apk`（**`17,041,857 B` / `16.25 MiB` / `17.04 MB`**，SHA-256 `47eb4b8137194ac0…`，0 AI/ORT，16KB `BAD: 0 / 14`，v2 签名 PASS，0 网络权限）。

## 2.4.1（2026-12-07，versionCode 36）

**端侧 AI 质变大升级（Apple MobileCLIP2-S0 跨模态视觉语义影集 + 官方 PP-OCRv5 Mobile 无损 FP16 含 `cls` 180° 翻转与透视矫正）+ 同窗毛玻璃分类弹窗 + HDR/杜比视界视频实时动态光学毛玻璃（Full Release `63.35 MiB` ≪ 100 MB，Lite Release `16.25 MiB`）**

- **#1 影集分类质变升级（`AiClipScorer`、`SceneClassifier`、`AiBitmapDecoder`、`AiModelCache`）**：
  - 彻底替换 ImageNet-1k 单标签模型，升级为 **Apple MobileCLIP2-S0** 视觉编码器（`mc2_s0_vision.onnx.gz` `20.17 MiB`，无损 FP16 余弦相似度 `0.999996`）+ 离线预计算 18 大影集 × 77 条多原型文本嵌入表（`mc2_prompts_v241.bin.gz` `0.07 MiB`）+ 自适应 Z-Score 双门控多标签打分与 `PET→ANIMAL` 蕴含；
  - `UltraFace` 升级为受 MobileCLIP2 语义门控辅助确认（彻底根治拉面/宠物/油画误报人像）；`AiBitmapDecoder.decodeForScene` 优先直读 `thumbs_v3` **512px 清晰档**（绝不降级 96px 糊图）；缓存目录升至 `noBackupFilesDir/ai_models/v241/` 并自动清理旧版 `v240/`；
  - Android 14 模拟器 23 张覆盖全 18 类的真实多场景照实测：**23/23（100.0%）精准、0/23 人像误报**（宠物猫狗 `face=0.89/0.84` 均被语义门控拦截），15s 生成全部 18 个影集。
- **#4 OCR 质变升级（`OcrEngine`、`OcrPostProcess`、`AiEngineProvider`）**：
  - 彻底放弃有损 INT8，升级官方 **PP-OCRv5 Mobile 无损 FP16** `det`（`1.74 MiB`，长边 `1280px`）+ **`ppocr_cls` 180° 方向分类器**（`0.49 MiB`）+ `rec`（`6.65 MiB`，高 48px 动态宽最高 `1600px`，内置 **18,383 简繁英日符号词表**）；`decodeForOcr` 升级至 `2048px` 高清解码；
  - `OcrPostProcess` 落地纯 Kotlin Andrew 凸包 + `MinAreaRect` 旋转最小外接矩形 + DBNet 面积周长比 `unclip(1.55)` + 双线性透视拉直（`warpQuadToArgb`）+ 原地 180° 翻转与整页倒置阅读序自动纠正；
  - `AiEngineProvider` 全部 Session 走 ORT 1.21.1 原生 MLAS CPU EP（消除动态形状 XNNPACK pthreadpool 越界 `SIGSEGV`），动态形状 OCR 设 `OptLevel.BASIC_OPT` + `MemoryPattern(false)` + `CPUArena(false)`；
  - Android 14 模拟器实测：12° 倾斜简繁英订单图 **4/4 行 100% 逐字零错**、180° 倒置文档 **8.5s 自动翻转 100% 精准**、10 行暗色密排小字 **27.4s 10/10 行 342 字精准识别**、HDR10 AVIF / HEIC 均 **14.4s 精准识别 7 块 130+ 字**，全程 **0 Crash**。
- **#2 详细信息修改分类同窗毛玻璃修复（`MetadataSheet.kt`）**：
  - 将 `AiTagsEditOverlay` 重构为 `MetadataSheet` 同窗口全屏叠加层 + `BackHandler`，弹窗打开时按需启用 `.glassSource(sheetHazeState)` + 10dp 背景柔焦，弹窗卡片直采同窗 `sheetHazeState` 实现真实通透光学毛玻璃（兼容毛玻璃/透明/纯色与省电降级），肉眼截屏验证通过。
- **#3 HDR / 杜比视界 / 全格式视频实时动态毛玻璃（`PlayerScreen.kt`、`VideoSurfaceContainer.kt`、`DolbyVisionTextureView.kt`）**：
  - 新增 `captureMicroFrame(maxSide = 160)`（`SurfaceView` 异步 GPU `PixelCopy`，`TextureView`/DV5 微缩 `getBitmap`）+ 后台纯 Kotlin 2-Pass StackBlur（`<0.4ms`）+ 按控件屏幕绝对坐标精确裁切映射的 `playerGlassSurface` 与 `PlayerVideoGlassOverlayContainer`；
  - 仅在各控件（顶栏、底栏 Dock、锁屏钮、更多/倍速/解码下拉菜单）自身 `clip(shape)` 内绘制实时模糊视频底图，裸露视频播放区 100% 零遮挡零抽动；控件隐藏/暂停/省电/纯色态零闲置开销；Android 14 模拟器播放 HDR10 视频实测 `[PlayerGlass] backdrop active mode=SurfaceView(HDR) size=90x160 blurMs=4.82` 且肉眼截屏确认顶栏/底栏/菜单清晰呈现与视频严丝合缝对齐的彩色光学模糊。
- **验证与双包交付**：
  - Full & Lite 单元测试各 **22 组 181 条 100% PASS**；Lite 版模拟器实测 100% 零 AI 入口、0 Crash；
  - 最终双签名正式包：`dist/A相册-2.4.1-ai.apk`（`66,423,694 B` / `63.35 MiB` / `66.42 MB`，16KB `BAD: 0 / 16`，v2 签名 PASS，0 网络权限）与 `dist/A相册-2.4.1-lite.apk`（`17,037,889 B` / `16.25 MiB` / `17.04 MB`，0 AI/ORT，16KB `BAD: 0 / 14`，v2 签名 PASS，0 网络权限）。

## 2.4.0（2026-12-07，versionCode 35）

**双版本构建（AI 完整版 `39.99 MiB` / 轻量无 AI 版 `16.18 MiB`）+ 纯本地端侧 AI（PP-OCRv4 文字识别 & MobileNetV4+UltraFace 智能「影集」多标签分类）+ 省电模式自动联动 + 音视频/编辑器/搜索/预生成全面打磨（支持同签名直接覆盖升级）**

- **双 Product Flavor 构建与纯离线端侧 AI 引擎（`app/build.gradle.kts`、`app/proguard-rules.pro`、`com.agallary.ai.*`、`src/full/`、`src/lite/`）**：
  - `edition` 维度拆分为 `full`（`BuildConfig.ENABLE_AI = true`，含 `onnxruntime-android:1.21.1` 与 5 个离线模型共 6.36 MiB，R8 keep `ai.onnxruntime.**`）与 `lite`（`BuildConfig.ENABLE_AI = false`，零 ORT 依赖、零模型资产、编译期裁剪并 100% 隐藏全部 AI UI）。
  - `AiModelCache` 支持 AGP `mergeAssets` 自动剥离 `.gz` 与原样 `.gz` 双路径并按前 2 字节魔数 `0x1F 0x8B` 自动判定流式原子写入 `noBackupFilesDir/ai_models/v240/`（`.tmp` + `fsync` + `renameTo`）。
  - **端侧 OCR（`OnnxOcrEngine` + `AiBitmapDecoder`）**：基于 PP-OCRv4（det + rec + 6,625 字中英词表），覆盖 JPG/WebP/AVIF/HEIC/HDR/动图当前帧/实况静态帧，提供自由框选与一键复制全部。
  - **一键分析图片与智能「影集」（`OnnxSceneAnalyzer` + `AiTagStore` + `AiHeuristics`）**：MobileNetV4 场景分类 + UltraFace-RFB-320 人脸检测 + 启发式夜景/蓝天/文档增强，优先复用 `thumbs_v3` 缩略图流式推理防 OOM；支持一图多标签，分析后在媒体库自动展示「影集」，未分析及设置「清除分析数据」后隐藏「影集」（绝不触碰原图）；`MetadataSheet` 展示 AI 影集标签并支持长按弹窗手动修改分类。
- **省电模式联动、独立视图列数、媒体库多选与 `&` 多维搜索（`SettingsScreen`、`AppShell`、`AlbumsScreen`、`IndexedSearchPagingSource`）**：
  - 监听系统 `ACTION_POWER_SAVE_MODE_CHANGED`：设置新增「省电模式自动关闭 HDR」与「省电模式自动关闭毛玻璃（临时切为透明）」，退出省电自动恢复原偏好。
  - 移除设置页「每行显示」，按视图（时间轴、各文件夹/组合、媒体库）独立持久化网格列数；媒体库长按顶栏由「全选」改为「多选」范围连选；文件夹/组合详情多选 Dock 补齐「书签」。
  - 搜索支持全中文本地化日期选择器（消除 Material3 英文 `Select date`/`Entered date`）与半角 `&` / 全角 `＆` 组合交集搜索（覆盖文件名、文件夹、格式、星期、年份与 AI 影集标签，如 `星期五&人像`）。
- **查看器、视频/音频播放器与 Android 14 FGS 状态机加固（`ViewerScreen`、`PlayerScreen`、`VideoBackgroundService`、`MediaProbe`）**：
  - 图片查看器底部 Dock 尺寸对齐主页底部胶囊（静态图 4 槽 / 动图与实况 5 槽），三点菜单补齐「用其它方式打开」与（`full` 专属）「文字识别 (OCR)」。
  - 视频播放器移除「旋转 90°」、顶栏新增快捷「删除」按钮并保证 HDR/DV `SurfaceView` 上层光学毛玻璃清晰不消失。
  - 音频播放器默认后台/息屏继续播放、顶栏真实格式徽标按容器/编码精准输出（`FLAC` / `WAV · PCM 16-bit` / `OGG · Vorbis` / `MP3`，告别恒显 MP3）且长文件名水平居中；`VideoBackgroundService` 新增 `FgsLifecycleGate` 状态机（拦截 0.5s 内 `start→stop` 抢跑 `stopService()` 并去重 `ON_PAUSE+ON_STOP` 重复 `startForegroundService()`），彻底根治 Android 14 `ForegroundServiceDidNotStartInTimeException` 崩溃。
- **图片编辑器全格式兼容、全分辨率 AVIF 与导出精简（`EditorPipeline`、`EditorExif`、`AvifEncoder`、`EditorExport`、`EditorExportSheet`）**：
  - 补全 HEIC/HEIF/AVIF/HDR/实况照片稳定加载、全格式 EXIF 探测与 HDR/实况编辑/覆盖损益提示；`AvifEncoder` 新增 `planGrid` + `muxGridAvif` 与单帧对齐 `clap` CleanApertureBox 支持全分辨率无降采 AVIF 导出；导出面板默认 JPEG 95%、格式胶囊居中、移除自定义分辨率与「AV1 就绪」副文，支持「源目录 / Gallary / 覆盖原图」与「保留原时间 / 当前时间」。
- **一键预生成缩略图满核提速与 100% 精准跳过（`ThumbPrebuilder`、`ThumbPyrStore`、`Thumbnails`）**：
  - 预生成恢复前台 `THREAD_PRIORITY_DEFAULT`、移除 55% CPU 节流并放开 8 核并发；`ThumbPyrStore` 新增 `V3KeyIndex` 双向卷名/路径别名与 `prevLen` 修正，`DiskIo` 扩容至 2048 队列并补齐 `awaitDiskWrites`，消除重复运行重复解码。
- **验证与交付汇总**：
  - 纯 JVM 单元测试：`testFullDebugUnitTest` & `testLiteDebugUnitTest` 均 **22 组 181 条 100% PASS**；10 国语言 `690 键 × 10 = 6,900 条` 零缺失。
  - Android 14 (`API 34`, `agallary` AVD) 实机模拟器 Full + Lite 全链路端到端 + Logcat 验证 **100% PASS、0 Crash**：覆盖省电联动、音频 FLAC/WAV/OGG/MP3 后台息屏与快速切歌 FGS 压测（日志实证 `stop_deferred` 履约零崩溃）、视频删键/去旋转90°、查看器 4/5 槽 Dock、编辑器 HEIC/AVIF/HDR/实况加载与全分辨率 `1600×1200` AVIF & `1280×960` JPEG 95 源目录保时间导出、PP-OCRv4 4 行中英文 66 字精准识别、一键 AI 分析生成「影集 (8 个)」+ 元数据多标签 + 清空隐藏、中文日期选择器零英文、缩略图预生成 `generated=0 skipped=97`（100% 命中跳过）以及 Lite 版 100% 零 AI 入口。
  - 最终签名双正式包：`dist/A相册-2.4.0-ai.apk`（`41,932,288 B` / `39.99 MiB` / `41.93 MB`，16KB `BAD: 0 / 16`，v2 签名 PASS，0 网络权限）与 `dist/A相册-2.4.0-lite.apk`（`16,964,497 B` / `16.18 MiB` / `16.96 MB`，0 AI/ORT，16KB `BAD: 0 / 14`，v2 签名 PASS，0 网络权限）。

## 2.3.0（2026-12-06，versionCode 34）

**全功能内置专业图片编辑器 + 零转圈模糊→清晰看图 & JPG 极限提速 + 时间轴零空白自愈与 8–10 万+ 大库缩略图 32 GiB 持久存储 + 媒体库全面重构（`minSdk = 29`，`targetSdk = 35` 不变，`compileSdk = 36`；支持同签名直接覆盖升级 1.5.0–2.2.6；签名 release APK `app-release.apk` 16,844,941 B / 16.06 MiB；16KB `BAD: 0 / 14`；v2 签名通过；0 网络权限）**

- **模块 1：查看器零转圈模糊→清晰过渡 + JPG / UltraHDR 极限提速（`FastImageDecoder.kt`、`ImageRouter.kt`、`TiledRegionDecoder.kt`、`BitmapBudget.kt`、`DecodeCache.kt`、`ZoomableImage.kt`、`ViewerScreen.kt`）**：
  - **彻底移除大图 loading 转圈动画**：删除 `ViewerScreen` 中 `CircularProgressIndicator` 与「正在解码，请等待」遮罩，确保首帧优先展示已有缩略图柔和模糊底图并在主图解码完成后在 `ZoomableImage` 中通过 `revealAnim`（`Motion.MICRO` / `Motion.REDUCE`）丝滑交叉淡入至清晰原图；同时修正 `hasVisualContent` 在加载失败且仅有缩略图预览时不阻塞 `ErrorState` 展示；
  - **JPG / UltraHDR 全链路极致加速**：`FastImageDecoder` 新增 64KB 零分配 JPEG 头部扫描 `probeJpegHead`（单次解析宽高、IFD0 完整度校验 `orientationKnown` 及 MPF/XMP UltraHDR 信号，不再为非 HDR 常规 JPG 构造重型 `ExifInterface`）；常规 SDR JPG 直走原生 `BitmapFactory` + 16KB 线程局部 `inTempStorage` + `libjpeg-turbo` DCT 2 的幂采样（绕开 `ImageDecoder` 在部分机型分配 16 字节 `RGBA_F16` 导致耗时与显存暴涨，并加 `Os.lseek` 重置与 `hasGainmap` 精准守卫）；`TiledRegionDecoder` 同步复核方向解析与 1.35× 放大无缝升格，相邻 `±1` 静态图低优预热实现 0ms 左右滑切。
- **模块 2：时间轴零空白自愈、三档精简金字塔缩略图与 8–10 万+ 照片库 1.67 GB 存储截断根治（`AgallaryApp.kt`、`PerfCoordinator.kt`、`ThumbPyrStore.kt`、`Thumbnails.kt`、`ThumbPrebuilder.kt`、`GridThumbLoader.kt`、`TimelineMediaRow.kt`、`TimelineScreen.kt`）**：
  - **息屏/亮屏与切回时间轴零空白格**：修复 `AgallaryApp.onTrimMemory` 将 `TRIM_MEMORY_UI_HIDDEN (20)` 误判为 `>= TRIM_MEMORY_RUNNING_CRITICAL (15)` 导致息屏即清空全部 Coil 内存缓存的经典缺陷（抽出 `DevicePerfTier.trimActionForMemoryLevel` 严格分级）；`GridThumbBatchLoader` 实现**在飞请求合并等待（In-Flight Coalescing）**（彻底消除滚动批次与预加载并发冲突静默丢弃重绘通知）、**绘制期未命中自愈泵（Row Miss Recovery）**、45s 瞬时失败 TTL 与取消免疫（`CancellationException`/`OperationCanceledException` 绝不污染失败集）；`TimelineScreen` 监听 `ON_RESUME` 与查看器退出触发 `Thumbnails.requestVisibleReload()` 瞬时补齐被驱逐的可见行；
  - **三档金字塔加速 + 全链路跳过检测 + CPU 温控**：`ThumbPrebuilder` 精简金字塔为 **3 档（`512 / 256 / 96`）**（缩减 ~45% 缩放/编码 CPU 与 ~40% 写盘体积，完美覆盖全部 6 网格档且 `128px` 借 `256px` 走 libjpeg-turbo 1/2 IDCT），兼容旧 6 档 APYR v1 文件；落盘前执行三层 O(1) 无锁查重（`thumbs_v3` 含空卷/`local mtime=0` 别名 → `thumbs_v2` `V2KeyIndex` 全 6 档无锁 SHA-256 索引 + 非标准兜底 → Coil 内存缓存直接复用落盘零原图解码）；实时浏览 `DiskIo` 统一写入 `thumbs_v3`；引入 `PrebuildCpuPacer` 闭环 CPU 节流（目标 40–55%/核防发烫）与零分配 `parseExifOrientationInline`；
  - **彻底根治 8 万+ 照片库仅存 ~15,951 项 / 1.67 GB 且「跑完却不存储」Bug**：精准定位 4 重根因（旧 `avail * 25%` 在 7.4 GB 剩余空间下仅给 `1.85 GB` 并在预生成中途触发后台 LRU 淘汰至 `90% ≈ 1.67 GB` ≈ `15,951` 项；重启未计入已占空间引发预算收缩棘轮；淘汰线程误删并发活跃 `.tmp`；`ENOSPC` 被静默吞掉）。重构 `ThumbPyrStore.computeMaxBytes(availBytes, existingBytes)` 以 `totalPool = avail + existing` 消除重启收缩棘轮、采用先除后乘杜绝 32/64 位整型溢出、最高允许 75% 且硬上限升至 **32 GiB**（保留 `min(1 GiB, totalPool / 4)` 系统余量，8 万张三档约 3.0 GB 在 7.4 GB 剩余空间即可 100% 完整持久化）；新增 `beginPrebuildSession()`/`endPrebuildSession()` 严禁预生成期间边写边淘汰，淘汰仅清超 60s 孤儿 `.tmp`；预生成启动前及每 2 秒看门狗监测 `PREBUILD_MIN_FREE_BYTES (512 MiB)` 并显式识别 `ENOSPC`/`EDQUOT`，真磁盘不足时温和中止并 100% 保留已生成成果。
- **模块 3：媒体库全面重构与嵌套组合管理（`AlbumStore.kt`、`GalleryViewModel.kt`、`AppShell.kt`、`AvViewerHost.kt`、`AlbumsScreen.kt`、`FoldersScreen.kt`、`MediaGrid.kt`、`Dialogs.kt`、`SettingsStore.kt`、`strings.xml` × 10 语种）**：
  - 合并统一媒体库视觉流（移除「自建媒体库 / 文件夹媒体库」分割文案），支持 **2–4 列双指丝滑切列**与网格/列表双视图切换，书签置顶，顶部支持多选计数/全选/反选与底部毛玻璃操作栏（批量**删除所含媒体 / 解散自建媒体库 / 嵌套组合入目标媒体库 / 隐藏 / 书签 / 分享 ≤500 项**与单库重命名）；
  - `AlbumStore` 扩展嵌套存储（`childAlbumIds` + `childFolderBucketIds`），落地 **BFS 防循环嵌套守卫**与递归聚合媒体计数/封面；媒体库详情页对齐时间轴升级为 **3–12 列**双指平滑切列 + 快速滚动条 + 嵌套子库顶部入口区（同步修复 `MediaGrid` `headerOffset` 预取对齐与 `AppShell` `isViewerOpen` 在 `Route.PhotoEditor` 覆盖期保持底层遮挡态）。
- **模块 4：全功能内置专业图片编辑器与零依赖 AVIF 导出（`editor/*` 12 文件 + `strings_editor.xml` × 10 语种）**：
  - 从查看器底部栏点击「编辑」无缝进入全屏 `PhotoEditorScreen`（完整继承三态光学毛玻璃 `Glass` / `GalleryTokens` / `Motion` / `tabular()`、深浅色与 10 国语言/RTL 镜像）；
  - 覆盖 **11 大非破坏性工具组**：色彩 11 项精调 + 自动色阶/自动对比度、RGB/R/G/B Fritsch-Carlson 单调三次样条曲线 + 实时直方图、色阶输入输出 + 实时直方图、10 套滤镜预设 + 9 种空间/艺术特效（3 遍盒模糊/锐化/暗角/胶片颗粒/铅笔素描/油画/色调分离/像素马赛克/反色）、裁剪（8 种比例 + 三分线）/拉直（±45° 自动内接缩放）/90° 旋转/水平垂直镜像、4 角凸四边形 `Matrix.setPolyToPoly` 透视校正 + 纵横梯形滑块、像素/百分比尺寸调整（锁定/解锁纵横比）、涂鸦与修图（画笔/橡皮/仿制图章/局部马赛克/局部模糊）、叠加层（文字/6 种矢量形状/图片水印，支持画布点选拖拽双指缩放旋转）、4 种边框（纯色/圆角/拍立得配字/胶片齿孔）、EXIF 元数据（保留/全清空/编辑拍摄字段/去 GPS）；
  - 40 步不可变 Undo/Redo（连续拖拽单步提交、滑块双击重置）、长按画布/顶栏按钮原图对比、双指 1×–8× 缩放检视；新增零依赖 16KB 安全 **`AvifEncoder`**（自动探测硬件/`c2.android.av1.encoder` `video/av01` 编码单帧并按 ISO/IEC 23008-12 封装完整 `ftyp`/`meta`/`hdlr`/`pitm`/`iinf`/`iref`/`iprp`(`ispe`/`pixi`/`av1C`/`colr`)/`iloc`/`mdat` + 可选 EXIF item，100% 通过 `FormatSniffer`/`AvifSoftwareDecoder`/`AvifItemExtractor`/`AvifProbe` 验证），支持 **AVIF / JPEG / PNG / WebP** 导出与另存 `Pictures/Gallary` 或格式严格对齐的安全覆盖原图（对加密 `vault` 与 RAW/HEIC/JXL/TIFF 自动禁用覆写防损坏）。
- **全量构建、测试与发布门禁验收**：`gradle :app:testDebugUnitTest`、`:app:assembleDebug`、`:app:assembleRelease` + `gradle --stop` 全绿——**18 组 152 条纯 JVM 单元测试 100% PASS**（0 失败 0 错误；新增 4 组 44 条：`JpgAndViewer230Test` 7、`TimelineAndThumb230Test` 13、`LibraryAndNesting230Test` 11、`PhotoEditor230Test` 13）；10 国语言资源 `strings.xml`（318 键）+ `strings_media.xml`（164 键）+ `strings_editor.xml`（135 键）= **617 键 × 10 = 6,170 条** 0 缺键/重复键；签名 Release APK 实测 **`16,844,941 B`（`16.06 MiB`）**，单 `arm64-v8a` 14 个 `.so` `check_16kb.py` **`BAD: 0 / 14`**，`apksigner verify` v2 签名 PASS，0 网络权限。

## 2.2.6（2026-12-05，versionCode 33）

**放大态毛玻璃保持 + 真高像素 RAW/DNG 全解（零 OOM）+ 安卓真机 HDR 高亮度激发修复 + 设置页一键清除所有缩略图（`minSdk = 29`，`targetSdk = 35` 不变，`compileSdk = 36`；支持同签名直接覆盖升级 1.5.0–2.2.5；证书 SHA-256 `2921fb38…583b083`；签名 release APK `dist/A相册-2.2.6.apk` 16,422,965 B / 15.66 MiB，下载体积 7,514,339 B / 7.17 MiB，APK SHA-256 `d4ce05ca…3038c142`；16KB `BAD: 0 / 14`；0 网络权限）**

- **需求 1：图片放大时毛玻璃材质不丢失（`ui/theme/Glass.kt`、`ui/ZoomableImage.kt`、`av/ui/ViewerScreen.kt`）**：
  - 根因定位：① `ViewerScreen` 对已挂接切块解码器的大图（`>24MP` / 单边 `>6000px`）在手势期间设 `tiledTransforming=true` 卸载 `HazeSource`，导致顶/底栏与菜单回落到 `0.86–0.90` 不透明纯色 `fallbackTint`；② `ZoomableImage` 松手即置 `transforming=false` 导致回弹/惯性中途重建毛玻璃闪跳，双击缩放未置 `transforming`；③ 低端机 `adaptiveScrollThrottle` 将 `inputScale` 压至 `0.14f` 产生马赛克；④ `ViewerScreen` 在 `ZoomableImage` 上无条件挂 `.graphicsLayer` 易在非瓦片放大时吞掉 `HazeNode` 重绘。
  - 修复实现：移除 `tiledTransforming` 断连；在 `Glass.kt` 新增 `LocalGlassHeavySource`（由 `ViewerScreen` 按 `tiledDecoder != null` 提供），手势期平滑降采样至 `inputScale = 0.20f` 且全程保持 `blurEnabled = true`；`ZoomableImage` 将 `transforming` 延续至双击/回弹/惯性动画完整结束；将 `ViewerScreen` 上 `ZoomableImage` 的 `.graphicsLayer` 严格门控为仅 `likelyHdr && hdrRevealAlpha < 0.999f` 时挂载，零新增离屏层且不压扁 HDR。
  - 实测：`6400×4800`（30.7MP 瓦片 JPEG）放大平移态下顶/底栏毛玻璃透色模糊清晰（`topSpan=689, topSat=56.0; botSpan=502, botSat=75.1`），零纯色退化、零马赛克。
- **需求 2：高像素 RAW / DNG 真全分辨率解码与零 OOM（`app/src/main/cpp/rawjni.cpp`、`librawjni.so`、`RawDecoderNative.kt`、`RawDecoder.kt`、`RawStreamDecoder.kt`、`ViewerScreen.kt`）**：
  - 根因定位：① `RawStreamDecoder` 首帧限 `1600px` 且 `fullResolution=true` 仍被 `coerceIn(1600, 3200)` 截断；② 多 SubIFD 手机 DNG 上系统 `ImageDecoder` 常只解 `IFD0` 低清预览导致 `scaledDown=false` 永不升格；③ `rawjni.cpp` 硬编码 `half_size=1` 且与 `RawDecoder.kt` 叠做二次减半触发 `return -4` 全量静默失败，Java 堆双份大数组（150MB+200MB）在 50MP DNG 必 OOM；④ 实测阶段再抓出 2 个 P0 真 Bug：`ViewerScreen` 放大升格 `LaunchedEffect` 把 `fullResUpgradeStarted` 与连续 `zoomScale` 放进 key 导致协程自杀夭折，以及 `librawjni.so` 含 `U uncompress` 却漏链 `-lz` 导致 `loadLibrary("rawjni")` 静默失败。
  - 修复实现：`RawStreamDecoder` 新增 O(1) TIFF SubIFD 传感器尺寸探测 `probeSensorDimensions`（过滤 `NewSubfileType bit 0`、优先 `DefaultCropSize 0xC620` 叠加 `Orientation`），首帧提至 `2560px`、`fullResolution=true` 解除 `3200px` 截断改按 `BitmapBudget.fullBytes()/4`，`ImageDecoder` 或内嵌 JPEG 长边 `<0.75×` 传感器长边时放大 `>1.35×` 自动流式回落 `LibRaw` 全解；`ViewerScreen` 升格 `LaunchedEffect` 改用稳定 key + `snapshotFlow { ... zoomScale > 1.35f }.first { it }`；`rawjni.cpp` 解除 `half_size=1` 启用 AHD（`user_qual=3`）、始终返回真实未减半传感器尺寸、新增 `nativeDecodeToBitmap` 在 C++ 原生堆直写 `ARGB_8888`（超预算时 C++ 面积平均下采样），NDK 27.1.12297006 补 `-lz -Wl,--no-undefined` 重编 16KB 对齐 `librawjni.so`（`DT_NEEDED` 含 `libz.so`、零 `libc++_shared.so`），`RawDecoderNative.ensureLoaded()` 记录失败日志不再静默吞异常。
  - 实测：12MP 多 SubIFD Bayer DNG 首帧 `2560×1920`（源 `4096×3072`）双击放大升格至真 **`4096×3072`**；Sony NEX-6 ARW（内嵌 `1616×1080` vs 传感器 `4928×3276`）放大经 `librawjni.so` 零 Java 堆全解 **`4920×3276`**（`direct-to-bitmap OK`）。
- **需求 3：打破安卓真机 HDR 高亮度激发死锁 + PNG `cICP` HDR 支持（`util/DisplayHdrCapability.kt`、`ui/AvViewerHost.kt`、`av/ui/ViewerScreen.kt`、`decode/HdrDiagnostics.kt`、`decode/FastImageDecoder.kt`）**：
  - 根因定位：Android 14–17 上 `Display.getHdrSdrRatio()` 返回当前活跃比值，窗口空闲 `COLOR_MODE_DEFAULT` 下真 HDR OLED 必然返回 `1.0f`，旧版 `physicalHdr && ratio > 1.08f` 直接判 `canRenderTrueHdr = false` 并主动剥离 Gainmap/压 SDR，形成鸡生蛋死锁；此外 `AvViewerHost` 与 `ViewerScreen` 存在同帧 `colorMode` 争抢，>24MP UltraHDR/HDR 挂 8-bit SDR 瓦片会在放大时熄灭 HDR，且漏检 PNG `cICP`。
  - 修复实现：`DisplayHdrCapability` 拆分面板能力 `canRenderTrueHdr` 与实时观测 `hdrSdrRatio`（API 36+ 用 `display.highestHdrSdrRatio > 1.08f`，API 34–35 按 `display.isHdr && supportedHdrTypes.isNotEmpty()` 判定并仅对 `!isHdrSdrRatioAvailable && desiredMaxLuminance in 1f..280f` 拦截假 HDR LCD）；切页以 `HdrSyncProbe.isCachedHdr(uri)` 初始化 `activeMediaIsHdr`，Pager 内由 `AvViewerHost.ViewerHdrWindowEffect` 单一权威写 `window.colorMode`/`desiredHdrHeadroom`；`effectiveHdr && isHdrBitmap` 时跳过 8-bit SDR 瓦片挂接；新增 PNG `cICP`（PQ=16/HLG=18）识别及非 HDR SDR 目标色域保护；`evaluateIsHdrBitmap` 对 `RGBA_1010102` 严格要求结合 `isWideHdrColorSpace || likelyHdr` 守住 2.2.5 防误报。
  - 实测：`08-avif-hdr.avif` 与 `03_cicp_pq_hdr.png` 均准确识别 HDR（`HDR` 徽章、`p99=255`、零同帧争抢），`04_sdr_10bit_bt709.avif` 零误报。
- **需求 4：设置页新增「清空所有缩略图」（`util/ThumbPyrStore.kt`、`util/Thumbnails.kt`、`ui/GalleryViewModel.kt`、`ui/components/MediaGrid.kt`、`ui/screens/SettingsScreen.kt`、`res/values*/strings.xml` × 10 语种）**：
  - `ThumbPyrStore` 新增 `ThumbCacheStats` / `stats()` 与 ≤1ms 原子重命名清空 `clearAll()`（`thumbs_v3.trash-*` 后台低优删除 + 清理旧 `cacheDir` 残留，绝不直接删活的 `noBackupFilesDir/thumbs_v2` 或原图/加密库）；`Thumbnails` 新增 `cacheEpoch: StateFlow<Int>` 与 `resetInMemoryState()`；`GalleryViewModel.clearAllThumbnails()` 经 `Mutex` + `NonCancellable` 依次取消预生成 → 清理 v3 与 Coil `diskCache.clear()` → 清 `memoryCache` 与内存状态 + `cacheEpoch++`；`SettingsScreen` `card_cache` 实时展示缓存占用与项数，提供红色危险按钮与 `ConfirmDialog(destructive=true)` 二次确认（明示不删原图）及释放体积 Toast，`TimelineGrid` 监听 `cacheEpoch` 返回画廊自动平滑重建；新增 7 键至 10 国语言 `strings.xml`（`465` 键 × 10 = `4,650` 条）。
  - 实测：设置页实时显示 `2.0 MB · 113 项` → 确认清空 `[ThumbClear] freed=2MB (2180034B) files=118 took=152ms` + Toast `已释放 2.1 MB` + 磁盘清零 → 返回时间轴原图完好、自动平滑重建 222 项零空白格。
- **全量构建、16KB 与发布门禁验收**：`gradle :app:testDebugUnitTest :app:assembleRelease` + `gradle --stop` 全绿，**108/108 单元测试 PASS**（14 组，新增 `Agallary226Test` 8/8）；14 个 `arm64-v8a` `.so` 总计 `10,425,560 B`（`9.94 MiB`，0 `x86_64`，0 `libc++_shared.so`），`check_16kb.py` **`BAD: 0 / 14`**，`librawjni.so` `DT_NEEDED` 确认含 `libz.so`；`aapt2 dump permissions` 确认 0 `INTERNET` / 0 `ACCESS_NETWORK_STATE`（`minSdk=29`, `targetSdk=35`, `versionCode=33`）；Release DEX 核验 `HdrNativeDecoder`/`JxlNativeDecoder`/`JxrNativeDecoder`/`RawDecoderNative`/`VideoBackgroundService` 完整保留且零 `okhttp3`/`recyclerview`/`mil.nga.tiff`；`apksigner verify` v2 签名 PASS，10 张实机截图全线 PASS。

## 2.2.5（2026-12-05，versionCode 32）

**普通 12MP / 50MP SDR AVIF（8-bit & 10-bit）全栈零损深度加速与 10-bit SDR 误判根治（`minSdk = 29`，`targetSdk = 35` 不变，`compileSdk = 36`；同签名覆盖升级 1.5.0–2.2.4；签名 release APK `dist/A相册-2.2.5.apk` 16,400,881 B / 15.64 MiB；16KB `BAD: 0 / 14`；0 网络权限）**

- **原生 C++ SIMD 与零拷贝加速（`app/src/main/cpp/hdrjni.cpp`）**：
  - 实现 `arm64-v8a` 手写 **ARM64 NEON Q13 精确 8 像素向量化 YUV→RGBA8888/RGB565 内核**（`smlal`/`smlal2`/`sqxtun`/`zip1`/`st4`，覆盖 8-bit & 10-bit 4:2:0/4:2:2/4:4:4，含有限范围 `0..yMax` 双端钳位，全矩阵误差 `≤1/255`），并全线补齐 **Q14 零浮点整数 LUT + 色度对复用**（提速 50MP 缩图、融合旋转、Grid 瓦片与 512px `RGB_565` 缩略图）；
  - 新增 `nativeDecodeAvifGridTiles`（`AvifTiledRegionDecoder.decodeBaseBitmap` 改走 8 核原生持久化 `Dav1dContext` 并行拼装，零中间 Bitmap）与 `nativeCopyRgbaBandToBitmap`（配合 `GlFrameReader` 预乘 RGBA 着色器单次 `memcpy` 读回 Bitmap，彻底移除 12MB Java `IntArray` 与 `setPixels` 逐像素交换）；
  - `DirectStillDecoder` 透传 `parsedHint` 免重复解析容器并补齐 `irot`/`imir` 方向变换；`libhdrjni.so` 保持 `-static-libstdc++` 零 `libc++_shared.so` 依赖（`arm64-v8a` 仅 `56,960 B`）。
- **普通 10-bit SDR AVIF 误判与 50MP 画质/速度双修复**：
  - `AvifDecoder` 将 8 字节 `wantHdrF16` 严格收敛为 `wideColor && isHdrSource`（普通 10-bit SDR 恢复 4 字节完整分辨率预算、允许硬件 `ImageDecoder` 输出 10-bit `RGBA_1010102`、消除误标 BT.2390）；修复多处 `info` 未改用 `resolvedInfo`；
  - `HdrSyncProbe` 移除 `bitDepth >= 10` 宽泛 HDR 判定（消除普通 10-bit SDR 顶栏假 `HDR` 徽标与 `ViewerScreen` 误切 `COLOR_MODE_HDR`）；`NativePolicy` 补齐无硬件 AV1 机型 `declaredMaxEdge` 预筛（首次打开 50MP 免浪费 ~1s 试探与误污染 `nativeScalingBad`）；
  - 非原图模式下 >20MP 普通单帧 AVIF（如 50MP `8192×6144`）首帧按屏幕匹配上限（`screenMaxSidePx`，如 `3200×2400`）直接输出无色带 32-bit `ARGB_8888`（彻底告别旧版 `RGB_565` 色带，像素转换与显存上传降 2–3×；放大时由 50MP 磁盘切块无缝接管，且 `prepareSingleFrameDiskTiles` 解锁 `libdav1d` 8 核 + 4 核并行切片）。
- **查看器零冗余 I/O、首帧去阻塞与 AVIF 相邻预热（`ViewerScreen.kt`、`UriIo.kt`、`Thumbnails.kt`）**：
  - `UriIo.read` 优先直读 `mediaItem.path` 本地文件（零 Binder IPC / FUSE 代理）；`ViewerScreen` 针对已知 AVIF 与 `≤24MP` 跳过 3 次冗余打开（`tryOpenGrid`/`FastImageDecoder`/`RawStreamDecoder`）并复用 `mediaItem` 元数据；将 `MotionPhoto.detect(file.bytes)` 后移至 `withFrameNanos { }` 首帧上屏之后；
  - 为活跃 AVIF 页加上 `ActiveLoadCoordinator.beginViewerDecode()` 与 Pager 离屏 ±1 页错峰避让（确保活跃页独享 8 核），并在停稳 150ms 后新增低优先级 **AVIF ±1 相邻预热**进 `DecodeCache`（滑切 12MP/50MP AVIF `0ms` 秒出）；`Thumbnails.kt` 将内嵌 `thmb` 改为零拷贝切片 + 方向融合，实时浏览 50MP 缩略图解锁 6 线程。
- **验证**：100/100 纯 JVM 单元测试全通（新增 `avifSdr225_neonQ13AndQ14MathMatchesFloatWithinOneLsb` 与 `avifSdr225_tenBitSdrNotMisclassifiedAsHdrF16`）；API 34 模拟器实测 12MP 8-bit 满分辨率 `4096×3072 ARGB_8888` 原生解码 **`427ms`**（首帧 `902ms`）、50MP 8-bit `8192×6144 → 3200×2400 ARGB_8888` 原生解码 **`898ms`**（首帧 `1,575ms`，自动挂接 50MP 切块），3 张截图色彩与锐度 100% 精准。

## 2.2.4（2026-12-05，versionCode 31）

**AVIF / HDR AVIF / 50MP 超大 HDR AVIF 全链路极致提速（17.4×–19.0×，零画质损失；`minSdk = 29`，`targetSdk = 35` 不变，`compileSdk = 36`；同签名覆盖升级 1.5.0–2.2.3；签名 release APK `dist/A相册-2.2.4.apk` 16,368,113 B / 15.61 MiB；16KB `BAD: 0 / 14`；0 网络权限）**

- **核心性能瓶颈定位**：
  1. `dav1dPicToSdrBitmap` 对 HDR AVIF 逐像素调用解析式 BT.2390（每像素 **17 次 `powf()`**，50MP 输出 `4655×3491` 高达 **2.76 亿次 `powf()`**）且仅单线程运行；
  2. `nativeDecodeAvifHdr`（真 HDR OLED 通道）单线程做千万级 64 位整数除法与软件 `floatToHalf()` / 双精度 `pow()`；
  3. `decodeSingleAv1Frame` 将 `libdav1d` 线程数硬上限锁在 `4`（8 核手机浪费一半核心）；
  4. 单帧 AVIF 二次解析容器并 `copyOfRange` 拷贝整段 OBU，`irot`/`imir` 旋转还需再分配一份 65–80MB `Bitmap` 单线程拷贝；
  5. `AvifSoftwareDecoder.decodeGrid` 串行逐块开关 64–192 次 `Dav1dContext` 并分配等量中间位图，且 Grid HDR AVIF 缺失真 HDR `RGBA_F16` 直通。
- **全链路优化落地**：
  1. **[hdr_tonemap.h](app/src/main/cpp/hdr_tonemap.h)**：新增 `<0.05ms` 构造的零 `powf()`/`expf()` 预计算 **`FastHdrToSdrLut`**（4096 项 EOTF + 1024 项 HLG OOTF + 4096 项 sqrt 分段 BT.2390 + 静态 4096 项 sRGB OETF 8-bit 表，误差 `≤ 1/255 LSB`）与静态 `unitFloatToHalfLut()`（零位运算 `fp16` 查表），同步接入 `hdrjni.cpp`、`jxljni.cpp` 与 `jxrjni.cpp`；
  2. **[hdrjni.cpp](app/src/main/cpp/hdrjni.cpp)**：实现零 STL 膨胀的轻量 `pthread` **8 核行条带并行**与 `IntBuf`（`arm64-v8a/libhdrjni.so` 仅 `47,448 B`）、1D `YuvRgbLuts`（零每像素乘除）、`rxToSx/ryToSy` 坐标表（零千万级 64 位除法）、**原地融合 `irot`/`imir` 旋转镜像**、零拷贝 OBU 切片（`offset + length`）、`libdav1d` 查看器全核 `maxThreads = 8`（缩略图保持 `4` 防并发超订）及全新 **原生多线程并行 Grid 解码器 `nativeDecodeAvifGrid`**（每线程 1 个持久 `Dav1dContext` + `dav1d_flush` 复用，无锁直写单一目标位图，支持 50MP Grid SDR & 真 HDR `RGBA_F16`）；
  3. **[AvifProbe.kt](app/src/main/java/com/agallary/decode/AvifProbe.kt)** / **[HdrNativeDecoder.kt](app/src/main/java/com/agallary/decode/HdrNativeDecoder.kt)** / **[AvifSoftwareDecoder.kt](app/src/main/java/com/agallary/decode/AvifSoftwareDecoder.kt)** / **[AvifDecoder.kt](app/src/main/java/com/agallary/decode/AvifDecoder.kt)** / **[ViewerScreen.kt](app/src/main/java/com/agallary/av/ui/ViewerScreen.kt)**：复用 `ContainerInfo.parsedItem` 消除二次容器解析、零拷贝切片传递、真 HDR 屏浏览 HDR Grid AVIF 自动切入原生 `RGBA_F16` 多线程网格解码。
- **同机 A/B 实测（API 34 模拟器 `agallary`，4 核）**：
  - **50MP 10-bit PQ HDR AVIF**（`8192×6144` → `4655×3491`）：解码耗时 `12,895ms` → **`741ms`（17.4×，−94.3%）**（其中 `dav1d=314ms`, `conv=394ms`），首帧上屏 `14,326ms` → **`1,333ms`（10.7×）**；
  - **12.6MP 10-bit PQ HDR AVIF**（`4096×3072`）：解码耗时 `9,236ms` → **`486ms`（19.0×，−94.7%）**（其中 `dav1d=159ms`, `conv=305ms`），首帧上屏 `10,887ms` → **`983ms`（11.1×）**；
  - 截图肉眼复核画质与 2.2.3 100% 一致，98/98 单测 PASS。

## 2.2.3（2026-12-05，versionCode 30）

**彻底修复高亮度高饱和 HDR（PQ/HLG）AVIF/HEIC/JXL/JXR 高光偏白漂白与缩略图色差（`minSdk = 29`，`targetSdk = 35` 不变，`compileSdk = 36`；同签名覆盖升级 1.5.0–2.2.2；签名 release APK `dist/A相册-2.2.3.apk` 16,351,729 B / 15.59 MiB；16KB `BAD: 0 / 14`；0 网络权限）**

- **精确根因**：
  1. 旧版 `hdr_tonemap.h` 与 `HdrToneMapper.kt` 在 BT.2020 源空间按纯亮度 `Y` 做 BT.2390 缩放后，对 `yOut > 0.80` 施加 65% 向灰点 `(yOut, yOut, yOut)` 强去饱和，转换至目标 sRGB/P3 后若饱和通道 `maxC > 1.0` 再做等亮度向灰点拉回 `s = (1 - yOut) / (maxC - yOut)`；当 HDR 照片含大量 200–500 nit 高饱和色彩（如 456/396/72 nit 亮黄、228/87/3 nit 橙红）时，蓝色通道被大量抬高（`0.166 → 0.630`），肉眼呈现明显偏白/发粉漂白，而中低亮度 HDR 样本因主色低于 203 nit 未触发该分支故表现正常；
  2. `Thumbnails.kt` 对 `≤ 4096×4096` 的非预生成 AVIF 缩略图允许走系统 `ImageDecoder(MEMORY_POLICY_LOW_RAM)`，而 `> 4096` 的 AVIF 走 `libdav1d`，造成不同分辨率 HDR AVIF 缩略图色调映射路径不一致；
  3. `hdrjni.cpp` YCbCr→RGB 先对 `R/B` 截断 `[0, 1]` 再反推 `G`，高饱和像素边界存在轻微色偏。
- **修复内容**：
  1. `app/src/main/cpp/hdr_tonemap.h` 与 `HdrToneMapper.kt`（含 `FastSdrLut`）全面升级为 **目标色域 MaxRGB ITU-R BT.2390 Hermite EETF**（与 AOSP `libtonemap` / ITU-R BT.2408 一致）：先做 `srcPrimaries → target (sRGB/Display-P3)` 线性矩阵转换并向目标亮度软压缩负色域通道，再以 `max(R, G, B)` 走 BT.2390 曲线按同比例 `mOut / maxC` 缩放三通道，数学保证全部通道 `≤ 1.0` 且 100% 保持色相/饱和度比例、零高光漂白；
  2. `hdrjni.cpp` 改为未截断 `rU/bU` 求解 `gU` 后再统一限幅；重编 16KB 对齐 `libhdrjni.so`（`28.3 KiB`）、`libjxljni.so`（`1.20 MiB`）、`libjxrjni.so`（`379.8 KiB`）（`--gc-sections --exclude-libs,ALL --icf=safe`，正式包再瘦身 `114.7 KiB`）；
  3. `Thumbnails.kt` 为 `avifImgDec` 增加 `info?.color?.isHdr != true` 守卫，所有 HDR AVIF 缩略图统一经 `libdav1d` + MaxRGB BT.2390 输出。
- **验收**：`Agallary220Test` 新增 456/396/72 nit 亮黄与 228/87/3 nit 橙红防漂白 + `FastSdrLut` 对齐单测（**98/98 PASS**）；API 34 模拟器对两张用户真实 10-bit BT.2020 PQ AVIF 样本实测日志与截图双验通过（亮黄与红棕高光色彩饱满还原，与 Windows 照片一致）。

## 2.2.2（2026-12-05，versionCode 29）

**彻底根治升级丢失软件生成缩略图并加固冷重启持久性（`minSdk = 29`，`targetSdk = 35` 不变，`compileSdk = 36`；同签名覆盖升级 1.5.0–2.2.1；签名 release APK `dist/A相册-2.2.2.apk` 16,466,413 B / 15.70 MiB；16KB `BAD: 0 / 14`；0 网络权限）**

- **双层根因**：① `2.2.1` `AgallaryApp` 引入的一次性缓存轮转直接清空了 `thumbs_v3` 与 `thumbs_v2`；② 历史版本将缩略图放在易失的 `cacheDir`，在 Android 系统低存储回收、厂商「手机管家」一键清理或部分 OEM 覆盖安装流程下存在被系统清空风险。
- **修复内容**：
  1. 彻底移除 `AgallaryApp.migrateStaleThumbCachesIfNeeded()`，杜绝任何版本升级自动清缓存；
  2. 将 `ThumbPyrStore`（`thumbs_v3`）、Coil 3 `DiskCache`（`thumbs_v2`）与 `ThumbPrebuilder.cacheSizeBytes()` 统一迁至 **`noBackupFilesDir`**（升级/重开/系统清缓存均受保护，且自动不参与云备份）；
  3. 新增 `ThumbPyrStore.migrateLegacyCacheDirsIfNeeded()`，首次启动 `<1ms` 原子 `renameTo`（或按分桶逐个无损合并 `.pyr`）迁徙旧版 `cacheDir` 已有缩略图，零拷贝零丢失。
- **验收**：`Agallary220Test` 新增持久化与无损迁移单测（**97/97 PASS**）；模拟器实测三场景（旧版 `cacheDir` 哨兵 `.pyr` 无损迁入 `no_backup`、`am force-stop` 强杀重开 `47/47 + 1/1` 零丢失、清空 `cache/*` 叠加 `adb install -r` 覆盖升级 `47/47 + 1/1` 零丢失）全部 PASS。

## 2.2.1（2026-12-05，versionCode 28）

**彻底根治仅含 ICC（`colr(prof)`/`rICC`）无 `nclx` 的 AVIF 全图解码与缩略图发绿问题（`minSdk = 29`，`targetSdk = 35` 不变，`compileSdk = 36`；同签名覆盖升级 1.5.0–2.2.0；签名 release APK `dist/A相册-2.2.1.apk` 16,466,417 B / 15.70 MiB；16KB `BAD: 0 / 14`；0 网络权限）**

- **精确根因**：部分 AVIF（如 Photoshop/Lightroom/相机转换器导出的带 ICC Profile AVIF）容器仅含 `colr(prof)` 而无 `nclx` 盒，`AvifProbe.ColorInfo` 旧实现默认 `matrix = 0`（在 CICP 规范中 `0` 为 `MC_IDENTITY` GBR 平面而非未指定 `2`），`AvifSoftwareDecoder` / `hdrjni.cpp` 遂将 4:2:0 YUV 误作 GBR 解码导致整图发绿（小图查看器走系统 `ImageDecoder` 正常、缩略图走 `libdav1d` 发绿；大图或软解回退时两者均发绿）。
- **修复内容**：
  1. `AvifProbe` 将 `ColorInfo` 缺省值改为 CICP `2`（Unspecified）并新增 `hasNclx` 标记；`AvifSoftwareDecoder` / `HdrNativeDecoder` / `AnimatedDecoders` 在无 `nclx` 时传 `2` 与 `colorRange = -1`。
  2. `app/src/main/cpp/hdrjni.cpp` 新增 ABI 无关的 AV1 Sequence Header OBU `color_config()` 解析（按 AVIF/MIAF §7.3.6.4 优先用容器 `nclx`，缺失时读 AV1 码流权威 `pri/trc/mtrx/color_range`）、非 `4:4:4` 禁用 `MC_IDENTITY` 安全守卫以及 `MC_YCGCO (8)` / `FCC (4)` / `SMPTE240 (7)` 矩阵支持，重编 16KB 对齐双架构 `libhdrjni.so`。
  3. `AgallaryApp` 新增 `<1ms` 一次性 `thumb_cache_epoch = 221` 轮转，升级后自动后台清理旧版已落盘的发绿缩略图并重绘。
- **验证**：`Agallary220Test` 增补回归单测（96/96 PASS）；用真实 4912×7360 伪装 `.jpg` ICC-only AVIF 样本在模拟器上通过时间轴缩略图（`green_dom=0.001`）与全图 `libdav1d` 解码（`green_dom=0.001`，蓝墙 `R=172.4 G=191.0 B=200.5`）日志 + 截图双重验收。

## 2.2.0（2026-12-05，versionCode 27）

**全格式视频旋转双层丝滑动画 + 非 HDR/LCD 屏 BT.2390 自适应 HDR 色调映射 + 原生 JPEG XR 全格式支持 + 全格式系统「打开方式」零劫持注册（`minSdk = 29`，`targetSdk = 35` 不变，`compileSdk = 36`；支持同签名直接覆盖升级 1.5.0–2.1.0；证书 SHA-256 `2921fb38…583b083`；签名 release APK `dist/A相册-2.2.0.apk` 16,450,033 B / 15.69 MiB，下载体积 7,459,027 B / 7.11 MiB；debug APK 70,998,472 B / 67.71 MiB；16KB `BAD: 0 / 14`；0 网络权限）**

- **需求 1：全格式视频旋转双层丝滑动画（`MainActivity.kt`、`av/ui/VideoSurfaceContainer.kt`、`av/ui/DolbyVisionTextureView.kt`、`av/ui/PlayerScreen.kt`、`util/LocaleHelper.kt`、`res/values*/strings.xml` × 10 语种）**：
  - **100% 保持 1.7.0 零抽动红线**：非旋转态视频画布根容器、`SurfaceView` 与 `DolbyVisionTextureView` 严格保持零 `graphicsLayer`、零 `HazeNode` 包裹；
  - **全格式横竖屏平滑旋转弧**：`MainActivity` 切为 `ROTATION_ANIMATION_ROTATE`；为 `VideoSurfaceContainer`（`TextureView.getBitmap` 与 `SurfaceView` API 29+ 异步 `PixelCopy` 35ms 超时安全兜底）及 `DolbyVisionTextureView` 新增 `captureFrameSnapshot()`，横竖屏切换时在临时快照浮层播放 **`320ms Motion.smooth` 旋转弧（`±90°→0°`）+ 比例自适应缩放**并在新布局稳定后 `80ms` 平滑淡出；
  - **全格式 60/120fps 画面内 90° 平滑旋转**：`DolbyVisionTextureView.setAnimatedRotation` 通过 `320ms PathInterpolator(0.18f, 1f, 0.30f, 1f)` 在 GL 线程实时驱动 `uRotMatrix` 与视口连续内接拟合（零重建 EGL）；`VideoSurfaceContainer` 在 `TextureView` 模式实时更新 `Matrix` 并紧跟 `tv.invalidate()` + `invalidate()`（彻底修复暂停/播完无新帧时画面定格），`SurfaceView` 模式在 `0°` 保持 100% 硬件直出、仅非 `0°` 无缝切至 `TextureView` 承载旋转动画；手机端更多菜单新增「旋转 90°」、大屏 `sw>=600dp` 保留底栏 `RotateChip`；消灭 `RotateChip` 硬编码中文并同步 7 枚旋转/重试键至全部 10 国语言 `strings.xml`（`458` 键 × 10 = `4,580` 条），升级三处返回图标为自动镜像 `AppIcons.ArrowBack`；
  - **根治横屏锁死 Bug**：重构 `LocaleHelper` 为 `buildLocaleOnlyConfiguration(locale)`（空 `Configuration()` 仅写入 `Locales` 与 `LayoutDirection`）配合 `MainActivity.applyOverrideConfiguration`，根治横屏后 `orientation` 被固化导致 `RotateChip` 卡死在“横屏”的问题；
  - **模拟器实测**：SDR H.264、HEVC MKV、杜比视界 Profile 5 三条管线的横竖屏双向切换（`2400×1080 ↔ 1080×2400`，`snapshot=true`，`[Immersive] orientation=2`，0 抽动）、含暂停/播完态的 `0°→90°→180°` 内旋（`MAD=121–127`）及英/阿双语旋转文案（`Landscape↔Portrait`/`Rotate 90°`、`أفقي↔عمودي`/`تدوير 90°`）全部 PASS。
- **需求 2：非 HDR / LCD 屏幕 HDR 过暗与关 HDR 发灰彻底根治（`util/DisplayHdrCapability.kt`、`app/src/main/cpp/hdr_tonemap.h`、`decode/HdrToneMapper.kt`、`hdrjni.cpp`、`jxljni.cpp`、`AvifDecoder.kt`、`HeicDecoder.kt`、`SoftwareDecoders.kt`、`FastImageDecoder.kt`、`ImageRouter.kt`、`AvViewerHost.kt`、`ViewerScreen.kt`）**：
  - 新增 `DisplayHdrCapability` 实时探测 `display.isHdr`、`supportedHdrTypes`、API 34+ `isHdrSdrRatioAvailable` + `hdrSdrRatio > 1.08f`（监听 `HdrSdrRatioChanged`）与 `isWideColorGamut`；仅当 `effectiveHdr = settings.hdrEnabled && displayCap.canRenderTrueHdr` 且媒体为 HDR 时启用 `COLOR_MODE_HDR` / `desiredHdrHeadroom = 0f`，彻底消除非 HDR LCD 屏因强制 HDR 模式被 SurfaceFlinger 压暗 50–75%；
  - 新增共享 C++ `hdr_tonemap.h`（供 `hdrjni.cpp` / `jxljni.cpp` / `jxrjni.cpp` 共用）与预计算 LUT 版 Kotlin 镜像 `HdrToneMapper.FastSdrLut`（1024 项 EOTF/HLG OOTF LUT + 4096 项 BT.2390/sRGB OETF LUT，每像素 0 次 `Math.pow`）：实现 **ITU-R BT.2390 亮度保持 Hermite EETF（203 nits SDR 参考白：暗部与中间调 1:1 零压暗、纯白映射至亮白彻底消除旧版 Reinhard `sr/(1+sr)` `#BBBBBB` 发灰）+ BT.2100 HLG `γ=1.2` OOTF + BT.2020→Display-P3/sRGB 色相保持色域映射**；阻断 `!effectiveHdr` 时 PQ/HLG AVIF/HEIC 泄漏至无色调映射通道，UltraHDR 在 `!effectiveHdr` 时安全剥离增益图保留相机精调 SDR 基图，`effectiveHdr` 与 `preferP3` 写入 `DecodeCache` 键实现切换瞬刷，顶部 `HDR` / `HDR（已关）` 角标准确保留；
  - **模拟器实测（`displayIsHdr=false, canRenderTrueHdr=false, windowColorMode=0`）**：AVIF HDR（`mean=146.5, p99=255`）、JXL HDR（`mean=146.5, p99=255`）、HEIC HDR（`mean=149.1, p99=255`，`FastSdrLut` 将耗时从 `5,429ms` 提速 **5.8×** 降至 **`940ms`**）、Pixel 9 UltraHDR JPEG（`mean=106.2, p99=217`）与 JXR scRGB HDR（`mean=218.6, p99=255`）在 HDR 开/关双态 10/10 全部亮白通透 PASS。
- **需求 3：全面原生支持 JPEG XR（`.jxr` / `.wdp` / `.hdp`）（`app/src/main/cpp/jxrjni.cpp`、`libjxrjni.so`、`decode/JxrProbe.kt`、`decode/JxrNativeDecoder.kt`、`format/FormatSniffer.kt`、`data/MediaStoreRepo.kt`、`data/LocalIndexStore.kt`、`util/Thumbnails.kt`、`meta/MetaExtractor.kt`、`proguard-rules.pro`）**：
  - 基于 BSD-2-Clause `jxrlib` 编译仅解码器 16KB 对齐 `libjxrjni.so`（`arm64-v8a` `412,240 B` / `402.6 KiB` + `x86_64`，零 `libc++_shared.so`），完整覆盖 8-bit SDR（BGR24/RGB24/BGRA32/RGBA32/PBGRA32/Gray8/BlackWhite/CMYK32 及 Planar Alpha `uAlphaMode=2`）、10-bit/16-bit 整数及 **Windows/Xbox/NVIDIA HDR 截图 scRGB Float32/Half16/Fixed/RGBE**（`80/203` 归一化：真 HDR 屏直出 `RGBA_F16 LINEAR_EXTENDED_SRGB`，非 HDR 屏走 `hdr_tonemap.h` BT.2390）；
  - 完成 10 点全链路集成（`49 49 BC 01` 魔数排在 `isTiff` 前、`MediaStoreRepo` 补齐 `media_type=0` 的 `.jxr/.wdp/.hdp` 索引、全盘扫描、缩略图、`HdrSyncProbe`、IFD Orientation 自动旋转与 EXIF 元数据）；
  - **模拟器实测（`tools/e2e/jxr_samples/` 6/6 真实微软 WIC 样张 PASS）**：时间轴 6 张缩略图完整呈现；8-bit BGR24、BGRA32 Alpha、16-bit RGBA64、scRGB Float32 HDR（带 `HDR` 角标）、`.wdp` 及 `.hdp` EXIF 90° 自动旋转 + `MetadataSheet`（`JPEG XR` / `libjxr 软解` / `Microsoft WIC JXR Reference`）全部 PASS。
- **需求 4：全格式系统「打开方式」精准注册与 3 层外部 Intent 路由（`AndroidManifest.xml`、`data/MediaExtensions.kt`、`av/media/MediaSniffer.kt`、`ui/GalleryViewModel.kt`）**：
  - `AndroidManifest.xml` 补齐五组精准 Intent Filter（标准媒体 MIME + 非媒体前缀容器 MIME + `MediaExtensions` 严格白名单 `content://`/`file://` 扩展名 + 扩展 `ACTION_SEND`），零裸通配符；
  - `MediaSniffer` 补全 `file://` 探测及 `.RMF`/MXF/M2TS 192B/APE/WavPack/DSF/DFF/AIFF/CAF/AC-3/E-AC-3/DTS/TrueHD 魔数；`GalleryViewModel.itemForUri` 升级 IO 线程 `OpenableColumns` + 3 层分派（魔数 → 白名单扩展名 → MIME 兜底），保留 `ShareUtil.isPrivateUri` 防护；
  - **模拟器实测**：`cmd package query-activities` **17/17 MIME 命中**、**26/26 `application/octet-stream` 扩展名命中**、**9/9 反劫持安全**（`.pdf/.zip/.apk/.txt/.docx` 0 匹配）；实测 `am start -a ACTION_VIEW -t application/octet-stream` 拉起 `.jxr` 直达看图页、拉起 `.mkv` 直达视频播放器（`H.264 · AC-3`）全部 PASS。
- **全量构建、16KB 与发布门禁验收**：`gradle :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease` + `gradle --stop` 全绿，**95/95 单元测试 PASS**（13 组，含 `Agallary220Test` 9/9）；14 个 `arm64-v8a` `.so` 总计 `10,461,160 B`（`9.98 MiB`，0 `x86_64`，0 `libc++_shared.so`），`check_16kb.py` **`BAD: 0 / 14`**；Release DEX 核验 `HdrNativeDecoder`、`JxlNativeDecoder`、`JxrNativeDecoder`、`RawDecoderNative`、`VideoBackgroundService` 完整保留且零 `okhttp3`/`recyclerview`/`mil.nga.tiff`；合并 Manifest 核验 `minSdk=29`、`targetSdk=35`、`versionCode=27`、零 `INTERNET`/零 `ACCESS_NETWORK_STATE`；`apksigner verify` v2 签名 PASS，12 张 2.2.0 全屏实机截图全线 PASS。

## 2.1.0（2026-12-02，versionCode 26）

**电影级音频全识别与内嵌 FFmpeg 软解 + 360° 球面全景照片查看 + 10 国语言与阿拉伯语 RTL 完整国际化（`minSdk = 29`，`targetSdk = 35` 不变；支持同签名直接覆盖升级 1.5.0–2.0.0；证书 SHA-256 `2921fb38…583b083`；签名 release APK `dist/A相册-2.1.0.apk` 15,966,873 B / 15.23 MiB，下载体积 7,271,715 B / 6.93 MiB；16KB `BAD: 0 / 13`）**

- **电影音频 `unknown` 根治 + 内嵌 FFmpeg 电影音频软解（`av/media/MediaProbe.kt`、`MediaCapability.kt`、`PlayerControllerLogic.kt`、`PlayerScreen.kt`、`MediaInfoSheet.kt`、`MetadataSheet.kt`、16KB FFmpeg + `nextlib` AAR）**：
  - 根因修复：`MediaProbe` 新增 MP4 `moov/stsd` 音频 FourCC（含 `dec3` JOC Atmos）与 MKV EBML `0x86` `CodecID` 深度探测；`PlayerScreen` 在 `onTracksChanged` 经 `MediaInfoTrackMerger` 将实时 ExoPlayer 音轨格式回填至 `effectiveInfo`、徽标与 `AudioTrackSheet`；全链路统一 `MediaCapability.codecLabel(mime, codecs, pcmEncoding)`，杜绝 `unknown` / `X-UNKNOWN`。
  - 重编 16KB `-Os --enable-small` `arm64-v8a` FFmpeg 并在 `nextlib-media3ext-1.11.1-vvc.aar` 修补 `FfmpegLibrary` 与 `FfmpegAudioDecoder`（修复 `audio/mpeg-L1/L2` 映射至 `mp1`/`mp2`，补齐 `dts.uhd`/`dts.hd;profile=lbr`/`mlp`/`wma*`/`pcm_bluray`/`aac_latm`/`wmalossless`）。
  - 模拟器 6/6 真实电影音轨全通过：AC-3 5.1（`H.264 · AC-3`）、E-AC-3 5.1（`H.264 · E-AC-3`，`MediaInfoSheet` 实测 `E-AC-3 · 6 声道 / 48000 Hz / 320 kbps` + **`ffmpegLavc63.1.101-eac3`**）、DTS 5.1（`H.264 · DTS`）、TrueHD 5.1（`H.264 · TrueHD`）、MP2（`H.264 · MP2`）、ALAC（`H.264 · ALAC`），0 个 `unknown`。
- **360° 球面全景照片查看（`meta/PanoramaProbe.kt`、`av/ui/Panorama360View.kt`、`ViewerScreen.kt`、`AvViewerHost.kt`、`MetadataSheet.kt`）**：
  - `PanoramaProbe` 流式 128KB 解析 Google Photo Sphere GPano XMP（同时支持属性与子元素双语法）、OEM 360° EXIF 与 2:1 等距柱状投影手动切换；
  - 零依赖 OpenGL ES 2.0 `Panorama360View` 实现 360° 触控拖转与惯性衰减、双指 FOV（`35°–110°`）缩放、双击复位、单击显隐控件、可选陀螺仪体感（随屏幕旋转重映射）、`GL_MAX_TEXTURE_SIZE` 防 OOM 缩放与 `RENDERMODE_WHEN_DIRTY` 静置省电；
  - 顶栏接入可点击 `360°` 与 `陀螺仪` 玻璃胶囊并自动锁定翻页手势，`MetadataSheet` 展示 `Projection` / `Initial View` / `Stitcher`；模拟器 4K（`pano_360_4k_compass.jpg`，属性 XMP 精准指向 `N 0°`，触控拖转 `pan_MAD=40.99`）与 8K（`pano_360_8k_equirect.jpg`，子元素 XMP 自动指向 `E 90° / Pitch +10°`，零 OOM）双样张全通过。
- **10 国语言自由切换 + 阿拉伯语 RTL 完整适配 + 零硬编码中文残留**：
  - 新增 `util/LocaleHelper.kt`、`MainActivity.attachBaseContext`、`res/xml/locales_config.xml`、`data/SettingsStore.kt`（`appLanguage`）与设置页「外观 → 语言」毛玻璃 `LanguagePickerDialog`，支持「跟随系统」+ 10 种原生语言名（`简体中文 / English / Français / Русский / Español / العربية / Deutsch / 日本語 / 한국어 / Português`）；
  - 全量外置 **451 键 × 10 语言 = 4,510 条**资源（`strings.xml` 287 键 + `strings_media.xml` 164 键，0 冲突 0 缺失）；`util/Fmt.kt` 与 `IndexedTimelinePagingSource.kt` 改用随语言动态刷新的 `DateTimeFormatter`（日语 `2026年12月2日 · 水曜日`、阿语 `2 ديسمبر 2026 · الأربعاء`）；`MetaExtractor.kt` 接入 `MetaLabels.from(context)` 与按语言隔离的 `DecodeCache` 键；`AppIcons.ArrowBack` 开启 `autoMirror = true`，全量修复阿拉伯语 RTL 下顶栏返回键、底栏指示器、分段滑块、快速滚动条与弹窗锚点镜像。
- **全量构建、16KB 与实测验收**：`gradle :app:assembleDebug :app:testDebugUnitTest :app:assembleRelease` 全绿，**86/86 单元测试 PASS**（新增 `Agallary210Test` 8/8）；13 个 `arm64-v8a` `.so` 总计 `9.58 MiB`，`check_16kb.py` **BAD 0/13**；Release DEX 核验 `HdrNativeDecoder`、`JxlNativeDecoder`、`RawDecoderNative`、`VideoBackgroundService` 完整保留且零 `okhttp3`/`recyclerview`/`mil.nga.tiff`/`x86_64`，`apksigner verify` v2 签名通过，13 张真机全屏截图全项 PASS。

## 2.0.0（2026-12-02，versionCode 25）

**旗舰大版本深度重构：APK 极致瘦身 −57.3%（`14.90 MiB` / 下载 `6.82 MiB`）+ 100% 16KB 页对齐（Android 10–17 全兼容）+ 全栈性能优化与 2.0 Baseline Profile（`minSdk = 29`，`targetSdk = 35` 不变；支持同签名直接覆盖升级 1.5.0–1.7.3；证书 SHA-256 `2921fb38…583b083`；签名 release APK `dist/A相册-2.0.0.apk` 15,624,553 B / 14.90 MiB，下载体积 7,148,061 B / 6.82 MiB；debug APK 69,501,019 B / 66.28 MiB）**

- **目标 1：原生库与依赖极致瘦身至理论下限（APK `34.87 → 14.90 MiB`，−57.3%；下载 `16.15 → 6.82 MiB`，−57.8%；16KB 页 `BAD: 0 / 13`）**：
  - **移除 `avif-coder:3.0.0`（−8.97 MiB）**：内置 16KB `libdav1d.so`（`arm64-v8a` 713 KB），扩展 `hdrjni.cpp`（51 KB，`-nostdlib++`，零 `libc++_shared.so`）支持 AV1 OBU SDR/P3/Alpha/切块与状态机 `avis` 动图，新增 `AvifSoftwareDecoder.kt` + `AvifTrackParser`，全量迁移 AVIF/HEIC/切块/缩略图并删除 `ChannelCalibration.kt` 与冗余校准资产。
  - **移除 4KB `jxl-coder:2.4.0.5`（−4.70 MiB + 彻底根治 Android 15–17 16KB 页崩溃 + 消除 1.30 MiB `libc++_shared.so`）**：自建纯解码器 16KB `libjxljni.so`（`v0.11.1` + `skcms` + `brotlidec` + `hwy`，静态 `c++_static`，`arm64-v8a` 仅 `1.22 MiB`），由 `JxlNativeDecoder.kt` 统一承载 HDR `RGBA_F16` + Display-P3/sRGB/ICC + 状态机多帧动画。
  - **FFmpeg `-Os` 精简 + 移除 `libass.so`（−7.68 MiB）+ 重编 `librawjni.so`（−170 KB + 修复 JNI 前缀 bug）**：以 `-Os --enable-small --disable-network --enable-protocol=file,pipe` + 全 NEON + 16KB 三联参数重编 `arm64-v8a` FFmpeg `n9.0.1` 与无 `libass` 的 `libmedia3ext.so`（259 KB），以 `AgallaryFfmpegRenderersFactory` 替换 `NextRenderersFactory`；以 `-Oz -fno-rtti --gc-sections -static-libstdc++` 重编 `librawjni.so`（`1,307,856 → 1,134,224 B`）并同步修复历史遗留 `Java_com_aviewer_decode_RawDecoderNative_* → Java_com_agallary_decode_RawDecoderNative_*` 符号名缺陷。最终 13 个 `arm64-v8a` `.so` 仅 **`9.57 MiB`（较 1.7.3 `29.00 MiB` 直降 `−67.0%`）**，`check_16kb.py` **BAD 0/13**。
  - **DEX / 资源 / 依赖彻底零冗余**：升级离线 **`io.coil-kt.coil3:coil-compose:3.0.4`**（彻底清除 `OkHttp`/`okio`）；`material-icons-extended` 降为 `material-icons-core` 并收敛 34 枚非核心图标至零 lambda 的 `@Immutable object AppIcons`；移除 `androidx.media3:media3-ui`（以自研 `VideoSurfaceContainer` + Compose `SubtitleOverlay` 替代 `PlayerView`）、`mil.nga:tiff` 及 `paging-runtime-ktx` 传递引入的 `androidx.recyclerview`；开启 `android.enableR8.fullMode=true`、`-repackageclasses ''`、`-allowaccessmodification` 与精简 `META-INF`（`classes.dex −432 KB`、`resources.arsc 46K → 22K`、`META-INF 32.6K → 184 B`）。
- **目标 2：架构模块化拆分、Compose 稳定性治理、零 LOS 分配与全新 2.0 Baseline Profile（详细对比见 §8.6）**：
  - **模块化拆分**：`MediaGrid.kt`（3,536 行）拆分为 `MediaGrid.kt`、`TimelineMediaRow.kt`、`TimelineDeleteTransition.kt`、`FastScroller.kt`、`GridThumbLoader.kt`；`Thumbnails.kt`（5,198 行）拆分为 `Thumbnails.kt`、`ThumbPyrStore.kt`、`ThumbPrebuilder.kt`、`ThumbStats.kt`。
  - **Compose 稳定性治理**：新增 `app/compose_compiler_config.conf` + 零依赖 `@Immutable` 容器 `StableCollections.kt`（`ImmutableList`/`ImmutableSet`），将不稳定命名 Composable 由 **`61/133` 压降至 `14/133`**（核心页面与数据类 **0 unstable**），`markedStableClasses 14 → 47`，`knownUnstableArguments −34.3%`。
  - **消除时间轴 893ms 坏视频重试与 34.8ms LOS GC 停顿 + Tab/设置优化**：`ThumbPyrStore` 改用 `ThreadLocal<ByteArray>`（`tlReadBuf`）消除滚屏大对象分配；`Thumbnails` 新增 `failedVideoUris` 进程级有界负缓存（256 条 / 10min TTL）阻断坏视频 `MediaCodec err -14` 重试风暴；`HomeScaffold` 在详情页推入时即时释放底层 Haze FBO、切页节流 Haze `inputScale=0.14f` 并延迟设置页磁盘扫描 420ms。
  - **重采全新 2.0 Baseline Profile（`app/src/main/baseline-prof.txt`）**：**31,891 条规则**（`5,486` 条 `com/agallary` + `980` 条 `coil3/`，全覆盖 2.0 所有新类），驱动 2 核低端机冷启动 `−35.4%`、时间轴滚动 `−53.7%`、Tab/设置 `p95 −43.5%`、查看器 `0 missed vsync`、RAW 翻页 `p99 −47.5%`、RAW 快滑内存再降 `18.2 MB`（`173.8 MB`）。
- **目标 3：Android 10–17（API 29–37）全版本兼容（`targetSdk = 35` 不变）**：
  - 全量 13/13 `.so` 16KB 对齐原生兼容 Android 15–17 16KB 页设备；API 35+ 边到边状态/导航栏色守卫；API 30+ 统一使用 `WindowManager.currentWindowMetrics.bounds`；API 36+ 大屏/折叠屏（`sw>=600dp`）方向守卫与居中自适应布局（悬浮底栏 `520.dp`、媒体库 2/3/4 列自适应、设置 `680.dp`、隐藏/权限页 `520.dp`）；移除 API 31+ 隐藏 `SystemProperties` 反射并完善 `AgallaryApp.onTrimMemory` 缓存回收。
- **全量构建、R8/JNI 与实测验收**：`gradle :app:assembleDebug :app:testDebugUnitTest :app:assembleRelease` 全绿，**78/78 单元测试 PASS**（新增 `Agallary200Test` 8/8）；全格式（AVIF SDR/HDR/50MP Grid/动图 16/16、JXL SDR/HDR/动图 16/16、HEIC HDR/动图、TIFF、实况、全 9 种 RAW EXIF、H.264/HEVC MKV/DV Profile 5 视频）+ 12 张全屏截图 100% PASS；Release DEX 核验 `HdrNativeDecoder`、`JxlNativeDecoder`、`RawDecoderNative`、`VideoBackgroundService` 完整保留且零 `okhttp3`/`recyclerview`/`mil.nga.tiff`/`x86_64`，`apksigner verify` v2 签名通过。

## 1.7.3（2026-12-02，versionCode 24）

**新增设置开关「视频后台与息屏继续播放」并完整适配全视频管线（支持同签名直接覆盖升级 1.5.0–1.7.2；证书 SHA-256 `2921fb38…583b083`；签名 release APK `dist/A相册-1.7.3.apk` 36,566,291 B / 34.87 MiB，下载体积 16,933,187 B / 16.15 MiB）**

- **设置开关与持久化（`data/SettingsStore.kt`、`ui/screens/SettingsScreen.kt`）**：
  - `AppPrefs` 新增 `backgroundVideoPlay: Boolean = false`（DataStore 键 `background_video_play`），在设置页「查看器」卡片紧邻「记住视频播放位置」下方新增光学毛玻璃开关项**「视频后台与息屏继续播放」**（副标题：`切到后台或息屏时不暂停视频播放`），预载进 `vm.prefs` 零第 0 帧闪跳并持久化保存。
- **Android 14/15 前台服务与全视频管线后台/息屏续播（`AndroidManifest.xml`、`av/media/VideoBackgroundService.kt`、`av/ui/AppViewModel.kt`、`av/ui/PlayerControllerLogic.kt`、`av/ui/PlayerScreen.kt`）**：
  - 清单声明 `FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_MEDIA_PLAYBACK`、`POST_NOTIFICATIONS` 与 `WAKE_LOCK`（严格仅在开启开关时用于 ExoPlayer `C.WAKE_MODE_LOCAL`；`INTERNET` 与 `ACCESS_NETWORK_STATE` 继续保持 `tools:node="remove"`），注册 `VideoBackgroundService`（`foregroundServiceType="mediaPlayback"`、`exported="false"`，静音低优常驻通知含点击返回与暂停/停止动作，通过令牌安全的 `VideoBackgroundBridge` 联动）。
  - 新增纯策略类 `PlayerBackgroundLogic`：`ON_PAUSE` 预启动服务规避 Android 14/15 `ForegroundServiceStartNotAllowedException`；开关关闭时维持 `ON_STOP` 自动暂停并保存断点；开关开启且播放中入后台/息屏时保持播放并经 `clearVideoSurface()` 优雅解绑全管线表面（`SurfaceView` / `TextureView` / `DolbyVisionTextureView`），切回前台或亮屏立即停服并无黑屏无缝重绑复画；按返回退出播放器时无条件释放播放器与停止服务。
- **模拟器全场景端到端验收（Android 14，ALL PASS，0 错误）**：
  - S1–S3：默认关闭；关闭态下 `KEYCODE_HOME` 与 `KEYCODE_SLEEP`（`Asleep`）均走 `action=pause` 且不启服务；开启后 `force-stop` 重启仍保持 `checked=true`；
  - S4（开启态切 Home + 息屏持续推进 + 复画 + Back 清理）：

  | 视频管线 | 实测样本 | 切 Home 后台推进 / 服务 / 复画 | 息屏（`Asleep`）推进 / 服务 / 复画 | Back 清理 |
  | --- | --- | --- | --- | --- |
  | H.264 MP4（`PlayerView`） | `VID_161_resume_h264_30s.mp4` | `1217→5534ms`（`+4317ms`），FGS 启停正常，复画 `luma=53.0` | `10603→14972ms`（`+4369ms`），FGS 启停正常，复画 `luma=54.0` | PASS（0 err） |
  | HEVC MKV（`PlayerView`） | `VID_161_resume_hevc_mkv_30s.mkv` | `2216→6520ms`（`+4304ms`），FGS 启停正常，复画 `luma=54.3` | `11175→13797ms`（`+2622ms`），FGS 启停正常，复画 `luma=53.6` | PASS（0 err） |
  | Dolby Vision Profile 5（`dvShader=true`） | `VID_161_resume_dv_p5_24s.mp4` | `2015→6332ms`（`+4317ms`），`detach/reattach` 色彩无偏 | `11192→15859ms`（`+4667ms`），`detach/reattach` 色彩无偏 | PASS（0 err） |

- **全量构建、R8/JNI 与实测验收**：`gradle :app:assembleDebug :app:testDebugUnitTest :app:assembleRelease` 全绿，**70/70 单元测试 PASS**（新增 `BackgroundPlaybackTest` 6/6）；R8 Release DEX 核验 `HdrNativeDecoder` native 方法与 `VideoBackgroundService` 均完整保留、`lib/arm64-v8a/libhdrjni.so`（21 个 arm64 `.so` / 0 个 x86_64）与 `apksigner verify` v2 签名全部通过。

## 1.7.2（2026-12-02，versionCode 23）

**RAW 全格式完整 EXIF 展示 + 根治 RAW-to-RAW 翻页卡顿（支持同签名直接覆盖升级 1.5.0–1.7.1；证书 SHA-256 `2921fb38…583b083`；签名 release APK `dist/A相册-1.7.2.apk` 36,549,699 B / 34.86 MiB，下载体积 16,918,888 B / 16.14 MiB）**

- **需求 1：全部 9 种 RAW 格式完整 EXIF 展示（`meta/RawExifParser.kt`、`meta/ExifParser.kt`、`meta/MetaExtractor.kt`）**：
  - 新增纯 Kotlin 流式 **`RawExifParser`**（仅经 `FileChannel` 读取数 KB 头部与目标 IFD，零 20–80MB 整文件堆分配）：原生解析 **Canon CR3**（`moov/uuid(85c0b687…)/CMT1 + CMT2 + CMT4`）、**Fujifilm RAF**（bytes `84..91` 内嵌 JPEG APP1）、**TIFF 家族 RAW**（DNG/CR2/NEF/ARW/PEF）、**Olympus ORF**（`IIRO`/`IIRS`/`MMOR`）及 **Panasonic RW2**（`IIU\0` + `0x0017` ISO + `0x002E` 预览 EXIF 合并），补齐 `0x9004 DateTimeDigitized` 兜底（如 Leica M9 DNG）。
  - `MetaExtractor.extractTiffStreaming` 改为合并 `RawExifParser` 与可定位 `ExifInterface(FileDescriptor)`；`collectPure` 新增 `formatDeviceLabel` 去除重复品牌前缀（如 `NIKON CORPORATION NIKON D3200 → NIKON D3200`），并展示与普通照片完全一致的「拍摄」分区（拍摄时间/设备/镜头/焦段/曝光/曝光补偿/白平衡/测光模式/闪光灯/软件，严格保持零「显示分辨率」/零「位置来源」）。
  - **模拟器 9/9 RAW 格式 EXIF 与流式解码实测矩阵（`MetadataSheet` 截图 + `[RAW] exif_parsed` 双核验 PASS）**：

  | 格式 | 实测样张 | EXIF 字段 / 耗时 | 预览尺寸 / 耗时 | 核验摘要 |
  | --- | --- | ---: | ---: | --- |
  | DNG | `dng_leica_m9.dng` | 12 项 / 43ms | 1600×1065 / 1059ms | Leica M9，50mm，1/45s ISO640 |
  | CR2 | `cr2_canon_eos_7d_sraw2.cr2` | 13 项 / 13ms | 1296×864 / 184ms | Canon EOS 7D，EF-S15-85，1/25s f/3.5 ISO1250 |
  | CR3 | `cr3_canon_eos_m50.cr3` | 13 项 / 16ms | 1620×1080 / 91ms | Canon EOS M50，EF-M15-45，1/60s f/4.0 ISO1000 |
  | NEF | `nef_nikon_d3200.nef` | 14 项 / 49ms | 1632×1080 / 68ms | NIKON D3200（去重），50mm 等效 75mm，1/60s f/2.8 ISO800 |
  | ARW | `arw_sony_nex6.arw` | 15 项 / 25ms | 1616×1080 / 52ms | SONY NEX-6，E 60mm F2.8，1/1s f/11 ISO200 |
  | RAF | `raf_fujifilm_xs1.raf` | 13 项 / 25ms | 2048×1536 / 79ms | FUJIFILM X-S1，36.2mm，1/250s f/4.5 ISO400 |
  | ORF | `orf_olympus_ep3.orf` | 13 项 / 42ms | 1600×1200 / 82ms | OLYMPUS E-P3，34mm，1/500s f/8.0 ISO200 |
  | RW2 | `rw2_panasonic_gf6.rw2` | 14 项 / 27ms | 1920×1080 / 45ms | Panasonic DMC-GF6，29mm 等效 63mm，1/2s f/8 ISO160 |
  | PEF | `pef_pentax_kx.pef` | 14 项 / 22ms | 2144×1424 / 102ms | PENTAX K-x，55mm 等效 82mm，1/20s f/5.6 ISO2000 |

- **需求 2：根治 RAW-to-RAW 翻页卡顿（`decode/RawStreamDecoder.kt`、`ui/AvViewerHost.kt`、`av/ui/ViewerScreen.kt`）**：
  - **零整文件读堆 + 结构化内嵌预览直出**：仅读前 16KB 分类 `DNG`/`CAMERA_RAW`；Camera RAW 按容器结构 O(1) 定位所有可显示 JPEG 预览（拒 `SOF3` 无损 CFA），翻页首帧经 `selectBestPreview` 优选最小 `>=1600px` 预览（如 CR3 `PRVW 314KB`、NEF `732KB`）并直用 `inSampleSize` DCT 缩放，GPU 纹理直降 4×（6–11MB vs 27–31MB），放大 `>1.8×` 无损升格至全分辨率；DNG 走原生 FD `ImageDecoder`（`allocBytes=0`）。
  - **低优单线程防重复解码 + 滑动门控**：独立单线程 `RawStreamDecoder.rawDispatcher`（`THREAD_PRIORITY_BACKGROUND`）为 2 核低配机留足 UI/RenderThread 算力；全部 RAW 解码经 `vm.decodeCache.getOrDecode` 去重，滑动期（`isPagerScrolling`）严禁启动 RAW 解码与 EXIF 解析，DNG 增加 80ms 落稳防抖，跳过无谓的 `HdrSyncProbe`/`MotionPhoto` 探测。
  - **低配 2 核模拟器（`com.agallary.benchmark`，14 张 10–22.6MB RAW）同机前后压测**：
    - 正常翻页 15 次：掉帧 **`15.78% → 10.58%`（−33%）**、`p95 53 → 34ms（−36%）`、**`gpu_p99 4950 → 25ms（−99.5%）`**、`slow_ui 68 → 35（−49%）`、`slow_bmp 5 → 1（−80%）`；
    - 快速连滑 16 次：掉帧 **`12.20% → 5.30%`（−57%）**、`p99 65 → 34ms（−48%）`、`slow_ui 40 → 10（−75%）`、**`missed_vsync 6 → 0（−100%）`**；
    - 单张提速：NEF D3200 `865+430ms → 37ms`（**23×**）、NEF D40X `429+483ms → 78ms`（**5.5×**）、PEF K-x `476+576ms → 89ms`（**5.3×**）、CR3 M50 `456ms → 91ms`（**5×**）、CR2 7D `576ms → 126ms`（**4.6×**）、DNG Leica M9 `3123ms → 1145ms`（**2.7×**）；
    - 内存稳定（PSS）：翻页后 `247.1 → 199.0 MB`（**−48 MB / −19.5%**），快滑后 `235.1 → 192.0 MB`（**−43 MB / −18.3%**）。
- **全量构建、R8/JNI 与实测验收**：`gradle :app:assembleDebug :app:testDebugUnitTest :app:assembleRelease` 全绿，**64/64 单元测试 PASS**（新增 `RawExifAndPagingTest` 3/3 覆盖 15 份真实 RAW）；R8 Release DEX `HdrNativeDecoder` native 方法、`lib/arm64-v8a/libhdrjni.so`（21 个 arm64 `.so` / 0 个 x86_64）与 `apksigner verify` v2 签名全部核验通过。

## 1.7.1（2026-12-02，versionCode 22）

**二轮真机实拍野图极限压测（33 → 57 样张，含 37 份真实相机实拍）+ 实况解析器 3 项实战加固（支持同签名直接覆盖升级 1.5.0–1.7.0；证书 SHA-256 `2921fb38…583b083`；签名 release APK `dist/A相册-1.7.1.apk` 36,500,547 B / 34.81 MiB，下载体积 16,896,185 B / 16.11 MiB）**

- **二轮真机野图样本库扩充（`tools/e2e/motion_samples/` + `MANIFEST.json` + `MOTION_PHOTO_SPEC.md §6`）**：新增 **+23 份真机实拍单文件实况 + 1 份华为 EMUI 偏移边界样张**，总库扩充至 **57 样张（37 `real_public` + 20 `spec_crafted` | 49 阳 + 8 阴）**，全部通过封面解码与 `ffprobe` 校验。
- **针对真实相机野图暴露的 3 处解析加固（`MotionPhotoStrategies.kt`、`MotionValidators.kt`）**：
  1. **`OppoOLiveJpegStrategy` 严格协议守卫**：改为严格校验 `OpCamera:` / `ns.oplus.com` / `opLength != null`（保留 `dirLength` 优先于 `opLength`），确保一加使用 Google Camera V2 拍摄的无 `OpCamera:` 样张正确归属 `GOOGLE_MOTION_V2`，同时完整支持 OPPO Find X9 ColorOS 16 双流 OLive；
  2. **`VivoSingleJpegStrategy` 真机 `VCamera:` 与 16KB 尾探**：增补 `VCamera:` / `ns.vivo.com` XMP 识别，将 `uuid` 尾部探测上限由 4KB 放宽至 `16384L`（兼容大体积人脸框 JSON），同步识别 `cameralbum!` + `vivoMediaExtInfo` / 11B 魔数；
  3. **`HuaweiHonorLiveFooterStrategy` 多尺寸尾部与 ±64B `ftyp` 偏移校准 + 双流止步守卫**：支持 `60 / 40 / 20 / 80B` 四种尾部长度，并在 `Mp4BoxValidator` 精准校验失败时于 ±64B 窗口内自动对齐 `ftyp`（根治真实华为 `v3_f31_c` +1B 偏移差异）；`Mp4BoxValidator` 同步将 `uuid` 校验上限提至 `16384L` 并新增 `hasMoov && hasMdat` 后遇第二 `ftyp` 止步守卫（干净裁切双流副 MP4）。
- **二轮 24 份新增样张模拟器实测矩阵（检测 24/24 PASS 100%，可播封面 22/22 `mode=slice` `errs=0`，阴性 1/1 零误报）**：

  | 品牌 | 二轮实测真机野图样张 | 实测验证结果 |
  | --- | --- | --- |
  | **OPPO / 一加（3 真实）** | `real_oppo_coloros15_ultrahdr.jpg`（Find X8 Ultra, 13.4MB）、`real_oppo_coloros16_dualstream_ultrahdr.jpg`（Find X9 哈苏, 24.9MB 3840×3360 双流）、`real_pixel_2021_mp.jpg`（OnePlus GCam） | Find X8U 裁切 `2,572B` `jxrs`；**Find X9 精准剥离 `1,737,391B` 副 MP4 流并直播 `16.38MB` 主流**；一加 GCam 准确归属 `GOOGLE_MOTION_V2`。3/3 `mode=slice` `errs=0` |
  | **vivo（2 真实）** | `real_vivo_single_sdr_01.jpg`（vivo S60 元气版）、`real_vivo_single_sdr_02.jpg`（vivo S60 4K 3840×2880 HEVC） | `VIVO_SINGLE_V2`（`VCamera:` + 精准裁切 `2,208B` / `2,231B` `vivoMediaExtInfo`/`cameralbum!` `uuid`）。2/2 `mode=slice` `errs=0` |
  | **小米（3 真实）** | `real_xiaomi_ultrahdr_v1.jpg`（4K UltraHDR）、`real_xiaomi_mvimg_2025.jpg`（UltraHDR+V1 混合）、`real_xiaomi_mvimg_2026.jpg` | `XIAOMI_HYPEROS_V2` / `XIAOMI_MICROVIDEO_V1`，全部激活 HDR。3/3 `mode=slice` `errs=0` |
  | **三星（8 真实）** | `real_samsung_ultrahdr_01.heic`（One UI 7，裁切 `605,040B` `AutoPlay`）、`ultrahdr_02.jpg`、`oneui5.jpg`、`oneui6.heic`、`a34_mpv2.jpg`、`s20fe_mpv2.heif`（`.heif`）、`2026_lpc.heic`、`smartswitch_heic.heic` | 8/8 精准检出（含 Smart-Switch 迁移 Apple HEIC `SAMSUNG_SEFD_LEGACY_HEIC`）；7/7 可播封面 `mode=slice` `errs=0`（Smart-Switch 分块 HEIC 封面仅受 `x86_64` 模拟器无 HEVC 解码 ABI 限制，真机 `arm64-v8a` 原生支持） |
  | **Google Pixel / AndroidX（7 真实）** | `real_pixel2_2018_mvimg.jpg`、`real_pixel6pro_immich.jpg`、`real_pixel8a_immich.jpg`（64-bit `mdat`）、`real_androidx_sample_mp.heic`（16B 扩展 `mpvd`）、`real_androidx_pixel_2hevc.jpg`、`real_androidx_pixel_noexif.jpg`、`neg_real_androidx_video_removed.jpg` | 6/6 阳性精准检出并 `mode=slice` `errs=0`；1/1 官方视频移除阴性样张 0 误报 |
  | **华为（1 偏移边界）** | `crafted_huawei_emui_v3_plus1_quirk.jpg` | ±64B `ftyp` 校准精准定位 `offset=2087 / length=314930 / trimmed=60`，`mode=slice` `errs=0` |

- **全量构建、R8/JNI 与实测验收**：`gradle :app:assembleDebug :app:testDebugUnitTest :app:assembleRelease` 全绿，**61/61 单元测试 PASS**（`MotionPhoto7OemTest` 覆盖全部 **57/57** 样张 `ByteArray` + `FileChannel` 双路径 + 二轮防耦合断言）；R8 Release DEX `HdrNativeDecoder` native 方法、`lib/arm64-v8a/libhdrjni.so`（21 个 arm64 `.so` / 0 个 x86_64）与 `apksigner verify` v2 签名全部核验通过。

## 1.7.0（2026-12-02，versionCode 21）

**7 大品牌单文件实况照片全兼容解耦引擎 + 杜比视界/HDR 点击控件零抽动修复 + 全屏默认详细信息面板（支持同签名直接覆盖升级 1.5.0–1.6.1；证书 SHA-256 `2921fb38…583b083`；签名 release APK `dist/A相册-1.7.0.apk` 36,500,547 B / 34.81 MiB，下载体积 16,896,207 B / 16.11 MiB）**

- **7 品牌单文件实况照片解耦架构与零拷贝流式播放（`av/media/motion/*`、`MotionPhoto.kt`、`MotionPhotoSliceDataSource.kt`、`MotionPhotoPlayer.kt`、`ViewerScreen.kt`，完整规范见 `tools/e2e/motion_samples/MOTION_PHOTO_SPEC.md`）**：
  - **解除 HEIC/AVIF 容器限制与 128B 间隙误杀**：将 `ViewerScreen` 全部 5 处 `format == JPEG` 改为 `MotionPhoto.isCandidateFormat`（`JPEG`/`HEIF`/`AVIF`）；构建 `MotionSource`（`FileChannel` + `ByteArray` 统一流式接口）、`IsoBmffBoxWalker`（全文件顶层盒 `seek` 遍历，支持 `meta` 位于多 MB `mdat` 之后并硬拒绝 `msf1`/`avis`/顶层 `moov` 动图序列）与 `Mp4BoxValidator`（要求合法 `ftyp` 视频 brand + `moov`/`moof` + `mdat` 并精准剥离尾部 SEF/`LIVE_`/vivo `uuid` 私有盒，彻底解决 Pixel 6 5,635B EOI 间隙被拒问题）。
  - **8 路独立防耦合策略管线（`MotionPhotoStrategies.kt`）**：严格按序隔离华为/荣耀 `LIVE_`（按 `v2_f`/Make 彻底隔离防耦合）、HEIC `mpvd`/`sefd`、OPPO OLive、vivo OriginOS 单文件、小米 MIUI/HyperOS（置三星 SEF 之前并加 `Xiaomi/Redmi/POCO`/`MiCamera:` 严格守卫，彻底防止双重 SEF `mpv3` 耦合至三星）、三星 SEFT `0x0A30`、Google Pixel V1/V2/UltraHDR 与通用尾扫兜底，全路径硬拒 `MotionPhoto <= 0`。
  - **零拷贝流式切片播放与 8K/AV1 兼容**：新增 Media3 `MotionPhotoSliceDataSource` 直接在原文件 `[offset, offset+length)` 内零拷贝流式播放（8K/100MB 单文件实况零临时复制），`MotionPhotoPlayer` 开启 `DefaultTrackSelector` 突破分辨率/解码器限制 + `EXTENSION_RENDERER_MODE_ON` 回退并校正 `pixelWidthHeightRatio` 与 `unappliedRotationDegrees`；`MetadataSheet` 新增 `实况协议` 展示行。
  - **模拟器 25/25 端到端实测矩阵（20/20 阳性全数准确识别并 `mode=slice` 零拷贝直播，5/5 阴性 0 误报）**：

  | 品牌 | 实测样张（JPEG + HEIC + 特殊格式） | 识别品牌 / 协议 / 尾部裁切 / 播放 |
  | --- | --- | --- |
  | **Google Pixel** | `real_pixel6_v2.jpg`（5,635B 间隙）、`real_pixel9_ultrahdr_v2.jpg`（UltraHDR）、`real_pixel_v1_microvideo.jpg`、`crafted_pixel_heic_mpvd_v2.heic` | `GOOGLE_PIXEL`（`GOOGLE_MOTION_V2` / `V1` / `GOOGLE_MPVD_HEIC`），4/4 `mode=slice` PASS |
  | **OPPO** | `crafted_oppo_coloros_olive_v2.jpg`、`crafted_oppo_coloros_ultrahdr_hevc.jpg`、`crafted_oppo_coloros_olive.heic` | `OPPO`（`OPPO_OLIVE_V2` / `OPPO_OLIVE_HEIC`），3/3 `mode=slice` PASS |
  | **vivo** | `crafted_vivo_originos_single_x300.jpg`（裁切 `377B` vivo `uuid`）、`crafted_vivo_originos_single.heic` | `VIVO`（`VIVO_SINGLE_V2` / `VIVO_SINGLE_HEIC`），2/2 `mode=slice` PASS |
  | **三星** | `real_samsung_legacy_seft.jpg`（裁切 `56B`）、`real_samsung_s20_legacy_seft.heic`（裸 `sefd`）、`real_samsung_s23u_mpv3.heic`（`meta` @ 1.77MB，裁切 `281B`）、`real_ente_heic_mp.heic`（容错破损 `Item:Length=80`，裁切 `199B`） | `SAMSUNG`（`SAMSUNG_SEF_JPEG` / `SAMSUNG_SEFD_LEGACY_HEIC` / `SAMSUNG_MPVD_SEFD_HEIC`），4/4 `mode=slice` PASS |
  | **小米** | `real_xiaomi_redmi_k90_hyperos.jpg`（实拍 AV1 + 双重 SEF 裁切 `75B`，与三星零耦合）、`crafted_xiaomi_hyperos_heic.heic`、**`crafted_xiaomi_8k_hevc_live.jpg`（8K 7680×4320 HEVC）** | `XIAOMI`（`XIAOMI_HYPEROS_V2` / `XIAOMI_HYPEROS_HEIC`），3/3 `mode=slice` PASS |
  | **华为** | `crafted_huawei_harmonyos_v6_live.jpg`（裁切 `60B`）、`crafted_huawei_harmonyos_heic_free.heic`（`'free'` 盒裁切 `60B`） | `HUAWEI`（`HUAWEI_LIVE_FOOTER` / `HUAWEI_HEIC_FREE_LIVE`），2/2 `mode=slice` PASS |
  | **荣耀** | `crafted_honor_magicos_v2_live.jpg`（`v2_f` 裁切 `60B`，与华为零耦合）、`crafted_honor_magicos_heic_free.heic`（裁切 `60B`） | `HONOR`（`HONOR_LIVE_FOOTER` / `HONOR_HEIC_FREE_LIVE`），2/2 `mode=slice` PASS |
  | **阴性对照（5）** | `neg_plain_jpeg.jpg`、`neg_real_pixel8_ultrahdr_only.jpg`、`neg_animated_heic_msf1.heic`、`neg_disabled_motionphoto_zero.jpg`、`neg_truncated_corrupt_ftyp.jpg` | **5/5 干净拒绝**（0 误报，多帧 HEIC 动图正常保留为动图） |

- **根治杜比视界 / HDR 视频点击控件时画面抽动（`PlayerScreen.kt`、`DolbyVisionTextureView.kt`）**：
  - 将硬件 DV、HDR10/HLG `SurfaceView` 与 `DolbyVisionTextureView` 彻底移出 `Modifier.glassSource(playerHaze)` 及祖先 `Modifier.graphicsLayer`（避免控件动画期间动态增删 `HazeNode` 引发 SurfaceFlinger 挖孔重排与抽动），将 `orientationSettle` 过渡限定在顶/底控制栏并去重 `setVideoSurface` / `PlayerView.player` 绑定；
  - 模拟器对杜比视界 Profile 5 连续执行 4 次竖屏 + 2 次横屏（`2400×1080`）控件显隐切换实测：中心画面像素差 **`0.0` RGB**（像素级纹丝不动），期间 `[DV] surfaceChanged`、`recreating EGLSurface` 与 `[Player] surface_attach` 重绑次数全部为 **`0`**。
- **照片与视频/音频「详细信息」默认全屏铺满（`Dialogs.kt`、`MetadataSheet.kt`、`MediaInfoSheet.kt`）**：
  - `GlassBottomSheet` 新增 `fullScreen: Boolean = false`（`skipPartiallyExpanded = true`、`fillMaxSize()`、`sheetMaxWidth = Dp.Unspecified`、`RectangleShape`、横竖屏 `safeDrawing` 边到边安全区）；`MetadataSheet` 与 `MediaInfoSheet` 均默认启用 `fullScreen = true`，配备顶右触感关闭按钮（`contentDescription="关闭"`）与 `widthIn(max = 720.dp)` 居中滚动布局，横竖屏均信息饱满美观。
- **全量构建、R8/JNI 与实测验收**：`gradle :app:assembleDebug :app:testDebugUnitTest :app:assembleRelease` 全绿，**61/61 单元测试 PASS**（新增 `MotionPhoto7OemTest` 数据驱动校验全部 33 样张 `ByteArray` + `FileChannel` 双路径 + 防耦合断言）；R8 Release DEX `HdrNativeDecoder` native 方法、`lib/arm64-v8a/libhdrjni.so`（21 个 arm64 `.so` / 0 个 x86_64）与 `apksigner verify` v2 签名全部核验通过。

## 1.6.1（2026-12-02，versionCode 20）

**18 项细节打磨与全链路缺陷根治 + 第三轮无损性能优化（支持同签名直接覆盖升级 1.5.0–1.6.0；证书 SHA-256 `2921fb38…583b083`；签名 release APK `dist/A相册-1.6.1.apk` 36,467,779 B / 34.78 MiB，下载体积 16,879,446 B / 16.10 MiB）**

- **消除所有页面打开 1 帧闪烁（需求 1、2、7，`AppShell.kt`、`SettingsScreen.kt`、`MediaGrid.kt`、`AudioScreen.kt`、`AlbumsScreen.kt`、`HiddenScreen.kt`）**：
  - 修复 `AppShell` 残留 `baseSettled`/`viewerSettled` 布尔状态导致二次进入子页第 0 帧变透明的缺陷，改为严格按路由对象与 `navToken` 绑定遮挡并在首页启动后异步预热 `SettingsScreenCache` 与 `HiddenPinCache`；`SettingsScreen` 与 `HiddenScreen` 第 0 帧直接读取预热值（零 DataStore 默认值闪跳），网格页通过 `refreshSeenLoading` / `140ms` 宽限消除进入相簿时的空态/转圈误闪。
- **HDR 照片同步无缝加载与旋转过渡动画（需求 3、4，`HdrDiagnostics.kt`、`AvViewerHost.kt`、`ViewerScreen.kt`、`ZoomableImage.kt`、`MainActivity.kt`、`PlayerScreen.kt`）**：
  - `ViewerHdrWindowEffect` 与 `ViewerScreen` 在第 0 帧主动开启 `COLOR_MODE_HDR`（Android 15+ `desiredHdrHeadroom = 0f`）并在滑动翻页间保持稳定；新增 `<2ms` `HdrSyncProbe` + 同步 `DecodeCache` 第 0 帧命中，对 HDR 照片抑制 8-bit SDR 缩略图闪烁并以 `hdrRevealAlpha` 丝滑呈现真 HDR 画面；
  - 图片旋转改为单调累计角度（`0→90→180→270→360…`）配合 `ZoomableImage` 内 `Motion.smooth(MEDIUM)` 连续 cos/sin 拟合缩放动画（零切角零跳变），视频横竖屏切换启用 `ROTATION_ANIMATION_CROSSFADE` 过渡。
- **修复三点菜单首次动画缺失与横屏倍速按钮展开（需求 5、16，`Glass.kt`、`PlayerScreen.kt`）**：
  - `GlassMenuOverlay` 与 `GlassScrubOverlay` 改用 `remember { MutableTransitionState(false) }`，彻底修复首次打开媒体后第一次点击右上角三点菜单丢失展开动画的问题；
  - 新增底栏锚点向上展开逻辑（`(anchorTop + anchorBottom) / 2 > maxH / 2` 时按上方空间测量并以 `TransformOrigin(0.95f, 1f)` 向上展开），彻底修复横屏（`2400×1080`）点击倍速按钮无法展开的问题。
- **修复杜比视界与全视频格式续播 + 播放期间防熄屏 + 精简编码徽标（需求 6、10、17，`ResumeStore.kt`、`AppViewModel.kt`、`PlayerScreen.kt`、`PlayerControllerLogic.kt`、`MediaCapability.kt`）**：
  - 修复 `MediaProbe` 切杜比视界 GLES / 10-bit HEVC / FFmpeg 重建播放器时 `DisposableEffect(uri, player)` 误将进度清零与重建后丢失 `pendingSeek` 的根因；新增 `ResumePolicy`（自适应短片头尾阈值与 `resolveRebuildPosition`）与 `AppViewModel.awaitResumeTarget`，实测 H.264 MP4（`15.5s`）、HEVC MKV（`16.1s`）与 **Dolby Vision Profile 5（`13.0s`，`carry_over dvShader=true`）** 全部精准续播；
  - 视频横竖屏播放期间双重施加 `WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON` 与 `view.keepScreenOn`（暂停/结束/退出立即清除，日志 `[Player] keepScreenOn=true/false` + `dumpsys window` 核验）；
  - `VideoBadgeFormatter` 精简视频左上角徽标为 `H.264 · AAC`、`H.265 · AAC`、`Dolby Vision · E-AC-3`（去容器与冗长别名）。
- **全局滚动条上下缩进 10%、图片左上角可点击「动图」胶囊、详情新增「焦段」与设置页三选一焕新（需求 8、9、11–15）**：
  - 全应用 `FastScroller` 轨道上下各缩进 10%（居中 80% 区域，精准映射 0%–100% 拖拽与气泡），完美适配大 R 角手机；
  - 图片查看器左上角新增与 `HDR` 风格一致的可点击 **`动图`** 玻璃胶囊（覆盖 GIF/WebP/JXL/AVIF/HEIC 动图与 JPG 实况，点击切换实时帧率/码率 HUD 并移除三点菜单对应项）；
  - 设置页升级为**「毛玻璃 / 透明 / 纯色」三选一**（`ThemeStyle { GLASS, TRANSPARENT, SOLID }`，自动迁移旧 `reduceEffects` 至「透明」，彻底删除省电模式自动降级与旧「降低特效」行）；网格列数副标题精简为 `9 - 12列按月分组`；移除「时间轴显示音频」副标题；「调试日志」关闭时平滑隐藏导出项、开启时平滑展开「导出运行日志（保存/分享）」；
  - `MetaExtractor` / `ExifParser` 新增有理数安全解析与独立 **「焦段」** 行（如 `5.7mm（等效 26mm）`），彻底移除「显示分辨率」与位置「来源」行。
- **第三轮全链路无损性能优化（需求 18，详细对比见 §8.6）**：
  - `Motion.kt` 将 `Modifier.pressScale` 重写为零子组合 `ModifierNodeElement`（`PressScaleNode`，按压前零 `Animatable`/零 `graphicsLayer` 分配）；媒体库/文件夹/历史封面启用 `RGB_565` + `Precision.INEXACT` + 自适应 `384/512px` 减半封面纹理带宽；`AgallaryApp` 将 `StatFs` 移出主线程 `onCreate` 并惰性化 `hiddenVault`/`thumbPrebuilder`；`TimelineIndexStore` 启用 `PRAGMA synchronous=NORMAL`、`temp_store=MEMORY`、`mmap_size=16MB`；`ViewerScreen` 新增同步 `DecodeCache` 第 0 帧命中。2 核低端模拟器实测冷启 DB **`7ms（−30%）`**、全盘扫描 **`326ms（−23%）`**、时间轴空闲内存 **`84.4 MB（−4.9 MB）`**、50MP 首解 **`141ms（−46%）`**、音频首帧 **`16ms（−38%）`**。
- **全量构建、R8/JNI 与实测验收**：`gradle :app:assembleDebug :app:testDebugUnitTest :app:assembleRelease` 全绿，**58/58 单元测试 PASS**（新增 `Fixer161Test` 8 项 + `PlayerLockAndOrientationTest` 9 项 + M1–M5 41 项）；全部 18 项需求经模拟器日志 + 多帧防闪检查 + 15 张全屏截图逐项 PASS；R8 Release DEX `HdrNativeDecoder` native 方法、`lib/arm64-v8a/libhdrjni.so`（21 个 arm64 `.so` / 0 个 x86_64）与 `apksigner verify` v2 签名全部核验通过。

## 1.6.0（2026-12-01，versionCode 19）

**全软件现代光学毛玻璃 UI 与放慢非线性动效重构 + 视频锁屏自动沉浸 + 真全机横屏旋转与杜比视界修复 + 二次全软件深度性能优化（支持同签名直接覆盖升级 1.5.0–1.5.12；证书 SHA-256 `2921fb38…583b083`；签名 release APK `dist/A相册-1.6.0.apk` 36,451,395 B / 34.76 MiB，下载体积 16,871,305 B / 16.09 MiB）**

- **全软件现代光学毛玻璃设计语言与放慢非线性动效重构（需求 1）**：
  - **统一设计令牌与动效地基（`ui/theme/Theme.kt`、`Glass.kt`、`Motion.kt`）**：建立 `GalleryTokens` 全套圆角层级（`Micro=8 / Thumb=12 / Control=16 / Menu=20 / Card=22 / Dialog=28 / Sheet=28 / Dock=33dp`）、间距体系与 `TextStyle.tabular()` 等宽数字排版（日期/数量/时间戳/码率/分辨率）；升级多层光学毛玻璃（左上方向高光折射边 `specularTop` + 内部柔光 `innerSheen` + 浅色通透雾霜 / 深色深邃黑曜石 / 纯色优雅降级）；全面放慢非线性曲线与零抖动阻尼弹簧（`SmoothDecelerate`、`MEDIUM=380ms`、`LONG=480ms`、`EMPHASIZED=540ms`、`TIMELINE_DELETE_MS=420ms`、`gentleSpring`/`tactileSpring`/`expressiveSpring`，以及仅在 `graphicsLayer` 读写零重组的 `pressScale` 与 `staggeredEntrance`）。
  - **全量页面与交互组件精雕（`GlassBars.kt`、`Dialogs.kt`、`ZoomableImage.kt`、`AppShell.kt`、全部 11 个图库页面及查看器/播放器/信息面板）**：重塑 `66dp` 液态玻璃悬浮底栏（含 1:1 跟手滑移发光胶囊指示器与 `TactileIconButton`）、带高光顶边的 `GlassAlertDialog`/`GlassBottomSheet` 与锚点缓展 `GlassMenuOverlay`；`ZoomableImage` 支持丝滑双击缩放、捏合橡皮筋回弹、放大惯性平移与下滑橡皮筋阻尼退出查看器；重塑时间轴（编辑排版分组头、胶囊时长标签、480ms 捏合切列动画、平滑滚动条形变与多选内缩反馈）、媒体库/文件夹（20dp 封面卡片 + 底部可读性压暗 + 滑块双视图切换）、音频（光学毛玻璃卡片列表）、搜索（悬浮玻璃搜索胶囊与筛选胶囊）、设置（沉浸毛玻璃实时预览卡与自定义分段滑块）、隐藏媒体（旗舰圆形毛玻璃 PIN 触感键盘与跳动密码点）及查看器/播放器/信息面板（统一 `chromeTopEnter/Exit`、`chromeBottomEnter/Exit` 与卡片式结构化元数据）。完整保留全部 R1–R4 与 1.5.12 真 HDR 能力零回归。
- **视频锁屏自动沉浸（需求 2，`av/ui/PlayerControllerLogic.kt`、`PlayerScreen.kt`）**：
  - 新增 `PlayerLockLogic` 锁定状态机与代际防竞态定时：`锁定交互` 后立即进入全沉浸隐藏系统栏与播放控件，光学毛玻璃 `解锁` 胶囊于 **2.5s 自动隐藏**（呈现 100% 无遮挡视频画面）；锁定态轻触屏幕丝滑唤出解锁胶囊（再轻触或 2.5s 后自动复隐），点击解锁平滑恢复全套控制栏；新增 `[Player] lock_state` 诊断日志并由单元测试与模拟器完整验证 `user_lock → auto_hide → tap_reveal → auto_hide → tap_reveal → user_unlock` 全链路。
- **真全机横屏旋转、杜比视界 Profile 5 旋转修复与横屏弹窗适配（需求 3，`PlayerScreen.kt`、`DolbyVisionTextureView.kt`、`AvViewerHost.kt`、`Glass.kt`、`MediaInfoSheet.kt`、`MetadataSheet.kt`）**：
  - 彻底移除旧版伪 Compose `requiredSize`/`rotationZ` 方案，改由真实 **`Activity.requestedOrientation`（`SENSOR_LANDSCAPE ↔ PORTRAIT`）** 驱动全机真实横竖屏切换（`1080×2400 ↔ 2400×1080`），退出或切换时干净恢复基线方向；
  - 根治杜比视界 Profile 5 `SurfaceView` + OpenGL ES 着色器旋转拉伸与尺寸竞态（阻断 `onVideoOutputColor` 与 `LaunchedEffect(info.video)` 覆写 `VideoSize` 或重复叠加容器旋转，新增 `ensureEglSurfaceMatchesView` EGLWindowSurface 尺寸守卫与 SAR 感知零分配 `computeViewport`），实测 H.264 `16:9`/`9:16` 与 DV Profile 5 `0°`/`90°` 旋转样张均精准正立无偏色无拉伸；
  - 横屏下 `GlassMenuOverlay` 自动预留 `88dp` 底部避让底栏，`MediaInfoSheet` / `MetadataSheet` 仅保留底部导航栏安全边距实现横屏对称居中显示。
- **UI 重构后二次全软件深度性能优化（需求 4，详细对比见 §8.6）**：
  - **渲染与 Haze 离屏 FBO 治理（`Glass.kt`、`AppShell.kt`、`ViewerScreen.kt`、`PlayerScreen.kt`、`AvViewerHost.kt`）**：将 3 层全屏实时径向渐变替换为 1/8 分辨率预烘焙 `135×240` `AmbientBackdropCache` 纹理单次绘制（背景 GPU 填充开销降 >90%）；新增条件式 `Modifier.glassSource(state, enabled)` 与 `LocalScreenOccluded`，在页面被遮挡、查看器非活动页/隐藏控制栏/50MP 切块平移缩放、及视频隐藏控制栏/锁屏沉浸期间自动释放 1080×2400 Haze 离屏 RenderNode（免除每帧 +3ms GPU 税并释放 ~10–20MB 原生堆）；低端设备自适应调节滚动/播放模糊尺度（`20dp / 0.25f / 0.14f`）。
  - **列表、手势与播放零开销路径（`Glass.kt`、`GlassBars.kt`、`AlbumsScreen.kt`、`AudioScreen.kt`、`ZoomableImage.kt`、`PlayerScreen.kt`）**：合并单遍 `glassCard(..., clipContent = false)` 消除热列表每帧 14 次圆角裁剪与 28 遍过度绘制，移除悬浮底栏 `Modifier.shadow` 网格细分，媒体库封面去背景占位过绘并收敛解码边至 `480px`；`ZoomableImage` 手势拖动期改为零分配同步 `mutableFloatStateOf` 且 `onTransform == null` 时跳过 `snapshotFlow`；纯色/非模糊模式常规视频自动切至硬件零拷贝 **`SurfaceView`**（隐藏 HUD 实测 `0` HWUI 帧、`0.0%` 掉帧），并隔离底部 Dock 模糊层与隐藏控制栏期跳过 500ms 进度态写入消除音频 2Hz 重模糊。
- **全量构建、R8/JNI 与实测验收**：`gradle :app:assembleDebug :app:testDebugUnitTest :app:assembleRelease` 全绿，**50/50 单元测试 PASS**（新增 `PlayerLockAndOrientationTest` 9 项 + M1–M5 41 项）；2 核 2.4GB 低端模拟器覆盖浅色毛玻璃/深色毛玻璃/纯色全页面、锁屏自动沉浸、H.264 + DV Profile 5 `0°/90°` 真横屏及 6 大区域性能基准全部 PASS；`apkanalyzer dex packages` 复核 `HdrNativeDecoder` native 方法未混淆、`lib/arm64-v8a/libhdrjni.so` 完整打包（21 个 arm64 `.so`，0 个 x86_64 泄漏），`apksigner verify` v2 签名通过。

## 1.5.12（2026-12-01，versionCode 18）

**真机反馈专项修复：彻底根治 AVIF 与 JXL 识别为 HDR 但真 HDR 亮度不生效（支持同签名直接覆盖升级 1.5.0–1.5.11；证书 SHA-256 `2921fb38…583b083`；签名 release APK `dist/A相册-1.5.12.apk` 36,385,867 B / 34.70 MiB，下载体积 16,834,946 B / 16.06 MiB）**

- **根因定位（二进制反汇编 `libcoder.so` / `libjxlcoder.so` + 像素实测）**：
  1. **AVIF（`avif-coder:3.0.0`）**：`AvifDecoder` 原路径将 HDR AVIF 交给 `Coder.decode(..., RGBA_F16)`，而 `libcoder.so` 内部遇到 PQ(16)/HLG(18) 会强制调用 `gainforge/src/tonemapper.rs` 把 HDR 压回 SDR `[0, 1]`（置 `tone_mapped=1`）并抹去 `BT2020_PQ`/`BT2020_HLG` 色彩空间（仅输出默认 `scRGB-nl`、`headroom = 1.0×`）。
  2. **JXL（`jxl-coder:2.4.0.5`）**：`decodeSampledImageImpl` 强制执行 `applyColorMatrix16Bit(..., dstTransfer=0 [SRGB], toneMapper=REC2408)` 并调用无 `ColorSpace` 参数的 3 参 `Bitmap.createBitmap(w, h, RGBA_F16)`，产出同样是 tone-mapped SDR `[0, 1]`（`headroom = 1.0×`）。
  3. **对照 HEIC（真机正常）**：`HeicDecoder` 在 Android 14+ 通过 `SystemDecoder`（或回退 FFmpeg）直接产出未经 tone-map 压缩的 `RGBA_F16` + `BT2020_PQ` / `LINEAR_EXTENDED_SRGB`（高光 `> 1.0`），因此能真正激发 HDR 屏幕提亮。
- **架构修复（`app/src/main/cpp/hdrjni.cpp` + `libhdrjni.so` + Kotlin 直通管线）**：
  - **新增 16KB 对齐原生 HDR 直通库 `libhdrjni.so`**：编译 `app/src/main/jniLibs/{arm64-v8a,x86_64}/libhdrjni.so`（`arm64-v8a` 20,688 B / `x86_64` 22.5 KB，`-nostdlib++` 零 C++ STL 依赖，`check_16kb.py` BAD 0）。通过 `dlopen` 直接复用 APK 内已自带的官方 `libdav1d.so`（1.5.1，API 7.0）与 `libjxl.so`（0.10.2）+ `libjxl_threads.so`，解码 AVIF HDR（Main 4:2:0 / High 10-bit 4:4:4 / 12-bit + Alpha + 预算缩放）与 JXL HDR（PQ / HLG / 扩展线性浮点）并**零 tone-map 直出 `Bitmap.Config.RGBA_F16` + `ColorSpace.Named.BT2020_PQ` / `BT2020_HLG`**（API 34+）或 `LINEAR_EXTENDED_SRGB`（API 29–33）。
  - **解码与渲染接入**：新增 `decode/HdrNativeDecoder.kt` 与 `decode/HdrDiagnostics.kt`（像素级输出 `[HDR] pixel-verify` 含 `config`/`colorSpace`/`space`/`hasGainmap`/`rawMaxRgb`/`maxNits`/`p99Nits`/`hdrHeadroom`/`pctAboveSdr`/`realHdrSignal`）；`AvifItemExtractor.kt` 补齐 `irot`/`imir` 旋转镜像；`AvifDecoder.kt` 优先走 `dav1d-HDR`（Grid/特殊情况回退 API 34+ `SystemDecoder`）；`SoftwareDecoders.kt` 的 `decodeJxl` 优先走 `libjxl-HDR`（SDR JXL 无缝回退 `jxl-coder`）；`ViewerScreen.kt` 将 `LINEAR_EXTENDED_SRGB` 纳入宽色域 HDR 识别并补齐 API 35+ `window.desiredHdrHeadroom`（HDR 置 `0f` 放开全余量 / 非 HDR 置 `1f`）。
- **API 34 模拟器真 HDR 像素信号实测与 SDR 零回归（`com.agallary.debug`）**：

  | 样张 | 解码通道 | Config / ColorSpace | `maxNits` / `p99Nits` | `hdrHeadroom` | `pctAboveSdr` | `realHdrSignal` | `window colorMode` | 视觉与 Dock 核验 |
  | --- | --- | --- | ---: | ---: | ---: | :---: | :---: | --- |
  | `08-avif-hdr.avif` | **`dav1d-HDR`** | `RGBA_F16` / `BT2020_PQ`（`wideGamut=true`） | **1037.7 / 1001.2** | **5.11×** | **8.3%** | **true** | **2**（`COLOR_MODE_HDR`） | 左上角仅 `HDR`；Dock `High（进阶档）`/`10 bit`/`4:4:4`/`16 bit 浮点`/`libdav1d 软解（16bit HDR）` |
  | `10-jxl-hdr.jxl` | **`libjxl-HDR`** | `RGBA_F16` / `BT2020_PQ`（`wideGamut=true`） | **1005.7 / 1001.2** | **4.95×** | **8.4%** | **true** | **2**（`COLOR_MODE_HDR`） | 左上角仅 `HDR`；Dock `16 bit`/`16 bit 浮点`/`Perceptual Quantizer encoding（广色域）`/`libjxl 软解（16bit HDR）` |
  | `09-heic-hdr.heic` | `FFmpeg-HEVC` | `RGBA_F16` / `LINEAR_EXTENDED_SRGB`（`wideGamut=true`） | **763.6 / 736.7** | **3.76×** | **10.3%** | **true** | **2**（`COLOR_MODE_HDR`） | 左上角仅 `HDR`；Dock `10 bit`/`16 bit 浮点`/`Perceptual Quantizer Encoding（BT.2020 · 广色域）` |
  | `01-jxl-still.jxl`（SDR） | `jxl-coder` | `ARGB_8888` / `sRGB IEC61966-2.1` | SDR | 1.0× | 0% | N/A | **0** | 无徽标，渲染正常无回归 |
  | `05-avif-animated.avif`（SDR） | `ImageDecoder` | `AnimatedImageDrawable` | SDR | 1.0× | 0% | N/A | **0** | 动图播放与结束复原正常无回归 |

  - 视觉一致性核验：`08-avif-hdr.avif` 与 `10-jxl-hdr.jxl` 同源 HDR10 测试图渲染结果像素一致（均值 `mean_luma=128.60`、`std_luma=109.33`），高光过渡平滑、无偏色/断层/花屏。
- **构建、R8/JNI 与签名验收**：`gradle :app:assembleDebug :app:testDebugUnitTest :app:assembleRelease` 全绿，**41/41 单元测试 PASS**（`M2AnimationAndHdrTest` 12/12）；`apkanalyzer dex packages` 确认 `release` DEX 中 `com.agallary.decode.HdrNativeDecoder` 及 `nativeDecodeAvifHdr`/`nativeDecodeJxlHdr` 完整未混淆；APK 内 `lib/arm64-v8a/libhdrjni.so`（20,688 B）连同 `libdav1d.so`/`libjxl.so`/`libjxl_threads.so` 完整打包（共 21 个 arm64 `.so`，0 个 x86_64 泄漏），`apksigner verify` v2 签名通过。

## 1.5.11（2026-12-01，versionCode 17）

**13 项全链路体验升级 + 16 样本多品牌 RAW 全通 + 低端机全链路无损性能优化（支持同签名直接覆盖升级 1.5.0–1.5.10；证书 SHA-256 `2921fb38…583b083`；签名 release APK `dist/A相册-1.5.11.apk` 36,353,027 B / 34.67 MiB，下载体积 16,819,650 B / 16.04 MiB）**

- **查看器 UI 净化与 Dock「更多信息」统一整合（需求 1、2、4、5）**：
  - `av/ui/ViewerScreen.kt`：图片查看器左上角徽标栏**仅在 HDR 内容时显示 `HDR` 徽标**，移除原硬件/软件/切块解码方法徽标；右上角三点菜单移除「解码速度」项。
  - `meta/MetaExtractor.kt`、`av/ui/ViewerScreen.kt`、`av/ui/MetadataSheet.kt`：修复 `MetaExtractor.detectFormat` 有符号字节（`0xFF`/`0x89`）嗅探缺陷并透传 `knownFormat`，统一 `gridAvif` 与超大文件预览的流式元数据提取（`vm.metaExtractor.collectStreaming`，移除重复 `collectStreamingMeta`），确保切块模式下 Dock 准确显示 `JPEG`/`AVIF` 等格式而非「未知」；在 Dock「更多信息」中统一展示简洁一致的 `解码方式`、`解码耗时` 与 `解码说明`。
- **超大像素专属区域切块解码与 JPG 实况照片解耦修复（需求 3、9）**：
  - `decode/TiledRegionDecoder.kt`、`decode/AvifTiledRegionDecoder.kt`、`decode/FastImageDecoder.kt`、`av/ui/ViewerScreen.kt`：全路径统一大像素切块阈值为 **`>24 MP` 或单边 `>6000 px`**（常规小图与 12.6MP 照片均走 `[Tile] skip ... reason=below_threshold(>24000000px||>6000px)` 不触发切块，50.3MP 等巨图正常 `[Tile] attach`）。
  - `av/media/MotionPhoto.kt`、`av/ui/ViewerScreen.kt`：彻底解除 JPG 实况照片检测与切块/快速路径的耦合，改为可定位 `FileChannel` 流式检测与抽取（支持 V1 `MicroVideoOffset`、V2 `Container:Directory` 属性及 `<rdf:li>` 子节点语法与 OEM `MotionPhoto_Data` EOI 间隙容错）；`14-jpg实况.jpg` 精准检出内嵌 `630,554 B` 视频并经 Dock 播放按钮流畅原位播放。
- **DNG 修复与 16 份多品牌 RAW 实测矩阵（需求 6）**：
  - `format/ImageFormat.kt`、`decode/ImageRouter.kt`、`decode/RawDecoder.kt`：新增 CR3/RAF/X3F/ORF/RW2 魔数嗅探并将 TIFF 细分为 `DNG` / `CAMERA_RAW` / `PLAIN_TIFF`；DNG 优先走系统 `ImageDecoder`/`SkRawCodec`，优化内嵌 JPEG 提取器 `findJpegEnd`（按 JPEG 段结构跳过 APP1 嵌套缩略图 `FFD9`）、补齐 EXIF 方向校正与预算缩放，并按边长分级设置 `minPreviewBytesForEdge()`（`>=1024px` 32KB / 回退小预览 4KB）；`arm64-v8a` 正式包额外内置 `librawjni.so` 提供完整 LibRaw 去马赛克兜底。
  - **x86_64 模拟器 16/16 RAW 全格式实测结果（`com.agallary.debug`，0 Crash / 0 错误页）**：

  | 格式 | 机型 | 样张文件 | 结果 | 总耗时 / Dock | Dock 格式 / 解码方式 / 解码说明 |
  | --- | --- | --- | --- | ---: | --- |
  | DNG | Synthetic Test DNG | `IMG_20261123_TEST_RAW.dng` | PASS（`std_luma=63.6`） | 575ms / 180ms | DNG / 软件解码 / 内置 TIFF 解码器 |
  | DNG | Apple iPhone 6s Plus | `dng_apple_iphone_6s_plus.dng` | PASS（`std_luma=85.6`） | 212ms / 19ms | DNG / 软件解码 / 系统 ImageDecoder |
  | DNG | Ricoh GR | `dng_ricoh_gr.dng` | PASS（`std_luma=85.7`） | 131ms / 8ms | DNG / 软件解码 / 系统 ImageDecoder |
  | DNG | Leica M9 | `dng_leica_m9.dng` | PASS（`std_luma=98.2`） | 2456ms / 2234ms | DNG / 软件解码 / 系统 ImageDecoder（按预算缩放） |
  | CR2 | Canon EOS 350D | `cr2_canon_eos_350d.cr2` | PASS（`std_luma=86.8`） | 434ms / 251ms | RAW / 软件解码 / 内嵌预览（3456×2304） |
  | CR2 | Canon EOS 7D (sRAW2) | `cr2_canon_eos_7d_sraw2.cr2` | PASS（`std_luma=81.0`） | 547ms / 378ms | RAW / 软件解码 / 内嵌预览（4478×2985） |
  | CR2（损坏） | Canon EOS 350D (broken) | `cr2_canon_350d_broken.cr2` | PASS（`std_luma=81.1`，完整预览兜底） | 358ms / 178ms | RAW / 软件解码 / 内嵌预览（3456×2304） |
  | NEF | Nikon D40X | `nef_nikon_d40x.nef` | PASS（`std_luma=87.2`） | 237ms / 108ms | RAW / 软件解码 / 内嵌预览（3872×2592） |
  | NEF | Nikon D3200 | `nef_nikon_d3200.nef` | PASS（`std_luma=71.7`） | 649ms / 497ms | RAW / 软件解码 / 内嵌预览（4484×2981） |
  | ARW | Sony SLT-A57 | `arw_sony_slt_a57.arw` | PASS（`std_luma=98.9`） | 214ms / 46ms | RAW / 软件解码 / 内嵌预览（1616×1080） |
  | ARW | Sony NEX-6 | `arw_sony_nex6.arw` | PASS（`std_luma=56.4`） | 225ms / 64ms | RAW / 软件解码 / 内嵌预览（1616×1080） |
  | CR3 | Canon EOS M50 | `cr3_canon_eos_m50.cr3` | PASS（`std_luma=49.5`） | 719ms / 425ms | RAW / 软件解码 / 内嵌预览（4478×2985） |
  | RAF | Fujifilm X-S1 | `raf_fujifilm_xs1.raf` | PASS（`std_luma=74.3`） | 216ms / 73ms | RAW / 软件解码 / 内嵌预览（2048×1536） |
  | ORF | Olympus E-P3 | `orf_olympus_ep3.orf` | PASS（`std_luma=85.0`） | 262ms / 101ms | RAW / 软件解码 / 内嵌预览（3200×2400） |
  | RW2 | Panasonic DMC-GF6 | `rw2_panasonic_gf6.rw2` | PASS（`std_luma=78.2`） | 218ms / 72ms | RAW / 软件解码 / 内嵌预览（1920×1080） |
  | PEF | Pentax K-x | `pef_pentax_kx.pef` | PASS（`std_luma=63.3`） | 283ms / 138ms | RAW / 软件解码 / 内嵌预览（4288×2848） |

- **多帧动图与 HDR 全面完善（需求 10、11、12）**：
  - `decode/AnimatedDecoders.kt`、`decode/JxlAnimation.kt`、`decode/HeifFrameDrawable.kt`、`av/ui/ViewerScreen.kt`：抽象统一 `AnimatedPlayable` 接口（`forceLoop` + `onAnimationEnd`），并为 WebP/GIF `AnimatedImageDrawable` 注册 `Animatable2.AnimationCallback`，实测 JXL 与 WebP 动图播完第 `16/16` 帧后自动触发 `onAnimationEnd animRunning=false` 将 Dock 按钮复原为播放三角图标；接入 `AvifAnimatedDrawable`（`libavif`/`dav1d`）播放 `avis` AVIF 动图（实测 `11/16` 帧流畅）与 `HeifFrameDrawable`（`HeifSequenceExtractor` + `MediaCodec(video/hevc)` + `GlFrameReader`，回退 `MMR`）播放 `pict` HEIC 序列（实测 `10/16` 帧流畅）。
  - `MainActivity.kt`、`decode/FastImageDecoder.kt`、`decode/HeicDecoder.kt`、`decode/AvifDecoder.kt`、`decode/SoftwareDecoders.kt`、`decode/AvifProbe.kt`、`decode/HeifProbe.kt`：动态启用 `ActivityInfo.COLOR_MODE_HDR`（`colorMode=2`）；HDR HEIC 绕开 `FastImageDecoder` 确保全链输出 `RGBA_F16`（修复 `SoftwareDecoders` 反向 `f16Budget` 判定并为 `HeicDecoder` 补齐 FFmpeg HEVC 16-bit PQ/HLG 兜底）；解析 `colr`/`nclx`/`clli`/`av1C`/`hvcC`/JXL 头信息，实测 HEIC 准确识别 `Perceptual Quantizer Encoding（BT.2020 · 广色域）`，AVIF 准确识别 `High（进阶档）`、`10 bit`、`4:4:4`、`16 bit 浮点`。
- **设置页全盘扫描精简、双日志合一与时间轴平滑删除动画（需求 7、8、13-日志）**：
  - `ui/screens/SettingsScreen.kt`、`data/SettingsStore.kt`、`ui/screens/ScanExtrasScreen.kt`：移除全盘扫描长说明与开关，直接展示「立即重新扫描」与「查看扫描补充」（缺权限时自动引导申请）。
  - `util/AppLog.kt`、`util/Thumbnails.kt`、`ui/screens/SettingsScreen.kt`：将两处日志设置合并为单一「诊断与日志」卡片（「调试日志」开关 + 统一「导出运行日志」一键保存/分享，合并 `prebuild_diag.log` 与 `agallary.log` 尾部并补充诊断日志标签；实测一键导出至 `Download/Gallary_log_*.txt`）。
  - `ui/components/MediaGrid.kt`、`ui/theme/Motion.kt`：保留整行单 Canvas 渲染架构并新增 `TimelineDeleteTransitionOverlay`（已删格淡出缩放、留存格含跨行折行平滑位置插值、分组头随动/淡出与查看器遮挡同步），兜底网格启用 `Modifier.animateItem`；实测删除后 280ms 过渡平滑补位（`[Anim] timeline_delete ... moved=15 wrapped=11 deletedVis=1 ... finish elapsedMs=382 frames=9`，多帧逐帧像素单调过渡无硬切）。
- **低端机全链路无损性能优化（需求 13，零静态视觉画质损失，详细对比数据见 §8.6）**：
  - **调度与分级（`util/PerfCoordinator.kt`）**：新增 `ActiveLoadCoordinator`（滚动或查看器解码时自动让步后台 `FullScanner`/`ThumbPrebuilder`/冷启预热）、`DevicePerfTier`（按 RAM/核数自适应并发与缓存档位）、`TileExecutorPool`（2 槽线程亲和切块池）。
  - **冷启与索引（`AgallaryApp.kt`、`data/TimelineIndexStore.kt`、`data/MediaSync.kt`、`data/LocalIndexStore.kt`、`data/IndexedSearchPagingSource.kt`、`ui/GalleryViewModel.kt`）**：启动后 2.5s 再做非关键预热；3 个复合索引移入 `onCreate` 并移除 `onOpen` 同步 DDL（改为异步 `ensureExtraIndexes()`）；冷启日期范围改为从 `finalLayout.days` O(1) 推导并延迟 `audioCount` 至首帧后；`ThumbPrebuilder` 线程池惰性初始化；`FullScanner` 改显式栈 + 纯词法排除免去 20 万次 `canonicalPath` 系统调用；新增基于 SQLite 索引的 `IndexedSearchPagingSource`。
  - **网格滚动、缩略图与内存（`AgallaryApp.kt`、`util/Thumbnails.kt`、`ui/components/MediaGrid.kt`、`ui/theme/Glass.kt`、`ui/theme/Theme.kt`）**：低内存自适应 Coil 内存缓存（`0.24` vs 标准 `0.35`）、IO/解码并发收敛（`4/2` vs `12/4`）；`GridThumbBatchLoader.loadOne` 将 `bmp.prepareToDraw()` / `memoryCache.set()` / `rememberKey()` 全量移入 `fastDiskDispatcher` 脱离主线程；`TimelineGrid` 批量 worker 切至 `Dispatchers.Default`，滚动中采用 `diskOnly = sig.scrolling` 跳过慢速实时生成、32ms 合并刷新并短路 `SnapshotCaptureSignal`；Haze 仅在主动滚动期间临时切换 `inputScale = 0.18f`（停稳 50ms 复原 `0.35f`，静止弹窗 18dp 背景模糊 100% 保留）。
  - **查看器、切块与本地播放（`av/data/DecodeCache.kt`、`av/ui/ViewerScreen.kt`、`av/ui/PlayerScreen.kt`、`decode/TiledRegionDecoder.kt`、`decode/AvifTiledRegionDecoder.kt`、`decode/AvifItemExtractor.kt`）**：新增 `InFlightCoalescer` 去重并发查看/预热解码；低内存切块缓存 `16 MB`（标准 `36 MB`）与单侧相邻预热；EXIF 与实况检测全程流式零整文件入堆；`AvifItemExtractor` 盒计数安全夹紧；本地视频播放配置无损 Media3 `DefaultLoadControl`（低内存 2.5s–8s / 标准 5s–15s，起播 500ms）。
  - **可选有损高收益提案（本版均未启用，保留供用户评估决定）**：
    1. 低端 GPU（`≤4 核` 或 `≤3 GB RAM`）滚动期间暂停 Haze 实时模糊 / 关闭弹窗 18dp 背景模糊：可再降 RenderThread GPU 开销约 30–50%，代价是滚动或弹窗背景退化为半透明纯色。
    2. 低内存设备查看器 8-bit 无透明底图改用 `RGB_565`：可使查看器底图内存与 GPU 纹理上传减半（峰值内存约降 50%），代价是平滑色彩渐变可能出现轻微 5-6-5 色带。
    3. 磁盘缩略图 JPEG 压缩质量由 `85` 降至 `70` 或 3–5 列网格降 1 档分辨率：可再降缩略图 IO 与空间占用约 25–35%，代价是网格缩略图略软。
    4. 50MP–200MP 切块在手指主动缩放/拖拽期间锁定粗一档 `sample * 2`（松手后精绘至 1:1）：可消除低核设备拖动中的单帧切块抖动，代价是拖拽过程中瞬时细节略柔和。
- **全量验证汇总**：`gradle :app:assembleDebug :app:testDebugUnitTest :app:assembleRelease` 构建全绿，**39/39 纯 JVM 单元测试全通过**，`apksigner verify` v2 签名校验通过，低端 2 核 2.5GB 模拟器 Post-M5 基准、16/16 RAW 矩阵与全部 13 项需求日志 + 全屏截图逐项核验 PASS（**0 Crash / 0 ANR / 0 OOM**）。

## 1.5.10（2026-11-23，versionCode 16）

**魔数优先分流彻底根治「伪装 `.jpg` 后缀 AVIF 踩系统 `HeifDecoderImpl` 4s/8s 超时坑」+ 实时网格同步保护（支持同签名直接覆盖升级 1.5.0–1.5.9）**

- **基于 v1.5.9 小米真机日志的终极破案与 4 项架构根治（`util/Thumbnails.kt`）**：
  - *背景*：v1.5.9 在小米 8 核真机实测已令快区速度提速 **21×**（峰值 `402.7 张/秒`）、DNG `6/6` `25ms`、MP4 `182/182` 提速 **34×**（`270ms`）；新 `sub=open:1,hdr:4003,pix:4068` 字段精准抓住旧照片区慢区元凶——海量后缀 `.jpg`（`mime=image/jpeg`）但魔数为 `ftypavif` 的文件被送进 `BitmapFactory`/`ImageDecoder` 踩中系统 `HeifDecoderImpl` 精确 4,000ms×2 超时（单张浪费 8–20s），而交由 `avifCoder`（libavif/dav1d）仅需 `73–236ms`。
  1. **`decodeFromOpenFd` 128KB 头部魔数优先分流 + 零二次 `open()` 交接**：前 2 字节为 `0xFF 0xD8` 的真 JPEG 保持零额外开销（维持 `400+/s`）；非 `FF D8` 立即 `FormatSniffer.detect`：识别为 `AVIF` 时零二次打开复用当前 `fd` 直交 `decodeAvifThumbFromBytes`（首次伪装输出 `MODE detected disguised AVIF`），`HEIF`/`JXL`/`TIFF`/`SVG` 同步精准分流；新增 `FastLocalOutcome`（`Hit` / `HandledNull` / `Miss`）彻底阻断已魔数分流条目（含损坏 AVIF）误入 `platformFb` 4s 坑与占用 `giantNativeSem`。
  2. **彻底清除 AVIF 踩 `ImageDecoder` 4s 坑 + 提升 50MP 并发**：预生成路径 100% 跳过 `avifImgDec` 直走 `avifThmb → 多核无锁 avifCoder`；实时浏览路径接入进程级 `avifPlatformBroken` 熔断（任一次 `>=800ms` 或失败即永久转 `avifCoder`）；`giantNativeSem` 扩至 `(cores / 2).coerceIn(2, 4)`（8 核开 4 路、4 核保 2 路），50MP Grid AVIF 无 alpha 时显式 `setHasAlpha(false)` 避免误压 PNG（`pyr` 降至 `8–15ms`）。
  3. **HEIC / `video/x-matroska` / MMR / `imgSysBypass` 精准熔断**：HEIC 先 64B 魔数嗅探再带 `heicImgDecBroken`（1s/失败切 `heicSys → heicSoft`）；`PrebuildRuntimeHints.sysVideoBrokenMimes` 对任一 `SystemThumbs >= 1000ms` 返回 `null` 的视频 MIME（如 MKV 改名 `.mp4`）立即拉黑直跳 `videoCodec`；`mmrCircuitOpen` 提速至单次失败 `>=2.5s` 或连败 2 次立刻熔断；`imgSysBypass` 仅对真 FUSE `openMs >= 1000ms` 或真光栅图异常触发。
  4. **实时网格浏览同步保护（`ThumbnailFetcher.fetch()`）**：缓存未命中进入系统通道前新增 64B 轻量魔数嗅探 `sniffFormat64()`，遇到未预生成的伪装 `.jpg` AVIF 直接走 `decodeAvifThumbSafe`，滑时间轴不再卡 4–8s。
- **API 34 4 核模拟器伪装集实测（21 张伪装 AVIF-as-`.jpg` 含 24MP/50MP Grid/损坏 + 2×MKV-as-`.mp4` + 3×50MP EXIF JPG + 3×DNG + 12,000+ JPG）**：
  - **实时无缓存网格浏览**：清空全部缓存直接进时间轴，伪装 50MP Grid AVIF-as-`.jpg`、常规 AVIF-as-`.jpg`、DNG、50MP EXIF JPG、MKV-as-`.mp4` 秒出图；
  - **冷预生成魔数分流**：`+146ms` 精准触发 `MODE detected disguised AVIF (ext=jpg, mime=image/jpeg) -> direct multi-core avifCoder`，17 张合法伪装 AVIF 全走 `avifCoder`/`avifGrid`（零 `avifImgDec`、零 `platformFb`、零超时），2 张损坏伪装 AVIF 仅 `3–4ms` 安全失败，伪装 AVIF 突发区 4 核 CPU 达 **`247%`（`active=[avifCoder:4]`）**；
  - **全格式吞吐与回归**：纯 JPG 再创新高 **`218.9 张/秒`**（`avgDec=4ms`，`cpu=287–289%`），`mp4`（含 MKV-as-`.mp4`）均耗时 **`117ms`**、`dng` 3/3 **`15ms`**、`<250ms` 瞬时取消与时间轴全量核验通过，**0 Crash / 0 ANR / 0 OOM**。

## 1.5.9（2026-11-23，versionCode 15）

**基于小米 8 核真机（`Xiaomi 25102RKBEC`, `sdk=37`, 19,322 项）1.5.8 实测诊断日志的 5 大根因精准根治（支持同签名直接覆盖升级 1.5.0–1.5.8）**

- **5 项实证根因修复（`util/Thumbnails.kt`）**：
  1. **视频极速路径 + `videoMmr` 8.1s 熔断 + 消灭 `videoCodec` 误压 PNG**：真机日志实锤 `videoMmr` 104/104 失败且单条死等 `8,100–8,250ms` 饿死半数线程池，而 `videoSys` 23/23 成功仅 `3–17ms`；现 `content://media/...` 视频 **0 信号量优先直走 `videoSys`**，兜底路径加入 MMR 自适应熔断（连续 2 次 `>=1500ms` 失败或连续 3 次失败置 `mmrCircuitOpen=true` 直跳 `videoCodec`）；对 `videoFrameCodec` 与 `item.isVideo` 显式 `setHasAlpha(false)` 强制 JPEG 压缩，彻底消除视频误压无损 PNG 导致的 `pyr` 暴涨（`213–1,088ms` → `~14ms`）。
  2. **50MP/200MP 大 JPG 1–3ms 零发热路径 + 单次 `open()` 消除 3× FUSE 打开**：取消入口前置裸 FUSE `stat`；`fastLocalImageDecode` + `decodeFromOpenFd` 全程仅 **1 次 `open()`** 复用 FD，先以 128KB 线程局部缓冲内联扫描 JPEG 头解析 EXIF 方向（不触碰动态照片尾部 MP4）；对 `>12MP / >6MB` 大 JPG 优先提取内存内嵌 `>=240px` EXIF 缩略图并严格校验方向与宽高比（`<=8%`），命中记 `jpgExifThumb`（1–3ms 免读 40MB 防热降频）；无合格内嵌缩略图超大 JPG 优先试 `jpgHugeSys`（连续慢即熔断退回单 FD 直解）。
  3. **旧照片区 `~8,200ms` 0%-CPU FUSE 阻塞自适应绕行（`PrebuildRuntimeHints`）**：连续 2 次命中 `openMs >= 1000ms` 或 `<=16MP` 常规图 `decMs >= 1500ms` 时自动切换 `imgSysBypass`（每 128 张探针回检恢复直解）；若 `imgSysBypass` 连续失败/慢则自动改走 `fastLocalFd`（`ContentResolver.openFileDescriptor` 绕开裸 `/storage/emulated/0/` FUSE 路径），所有模式切换写入 `MODE` 日志。
  4. **DNG / RAW 阶梯零大内存修复（根治 50MP DNG 6/6 失败）**：`decodeRawThumbFast` 改为 `rawSys → rawExifThumb → rawImgDec → 16MB 前缀流式预览 → rawLibRaw`，不再因文件超过 48MB 被 `readBytesCapped` 直接拒绝。
  5. **诊断日志 `PrebuildDiagSession` 消灭 200 条盲区**：拆分为 `SLOW`（`500..1999ms`，120 条）+ 独立 `EXTREME (>=2000ms) / FAIL / TIMEOUT`（200 条），追加 `sub=...` 子阶段计时（`open/hdr/pix/exif/sys/mmr/codec`）与 `MODE` 切换记录。
- **API 34 4 核模拟器混合压测实测（5×50MP 内嵌 EXIF 缩略图 JPG + 3×合法 DNG + AVIF + MP4/MKV + 12,000+ JPG）**：
  - **纯 JPG 刷新历史记录**：`avgDec` 由 `8ms` 降至 **`4ms`**、`avgMs` 降至 **`19ms`**（含 50MP/200MP 全程 `maxMs=102ms`），实时速率飙升至 **`216.9 张/秒`**，进程 CPU **`287–293%`（`72–73%/核`）**；
  - **50MP 内嵌 EXIF 缩略图 JPG**：全部命中 `jpgExifThumb`（`jpgExifThumb:6`，零 `SLOW`），时间轴验证 EXIF Orientation=6 完全正立、清晰无裁切；
  - **DNG / MP4 / MKV**：`dng` 3/3 成功仅 **`7ms`（`avgDec=2ms`，`rawSys:3`）**，`mkv` 由 440ms 降至 **`26ms`**（提速 17×），`mp4` 由 615ms 降至 **`147ms`（`videoSys:7, videoCodec:5`，`avgLock=0ms`）**，日志实证 `MODE mmrCircuitOpen=true` 自动触发、`sub=sys:10,mmr:75,codec:18` 与 `<250ms` 瞬时取消正常，全程 **0 Crash / 0 ANR / 0 OOM**。

## 1.5.8（2026-11-23，versionCode 14）

**非 JPG 真机暗坑修复 + 正式包全自动预生成诊断日志与一键保存/分享（支持同签名直接覆盖升级 1.5.0–1.5.7）**

- **非 JPG 隐藏暗坑修复（`util/Thumbnails.kt`）**：
  1. **Grid AVIF 阈值从 12MP/4096px 抬升至 `>24MP`**：真机常见 12.2MP（`4032×3024`）–20MP 相机 Grid AVIF 不再误入 `giantNativeSem(2)` + `AvifTiledRegionDecoder` + EGL，直接无锁满核走 `ThreadLocal<Coder>.decodeSampled(..., RGB_565)` 并发解码。
  2. **AVIF 内嵌 `thmb` 极速提取**：`extractEmbeddedAvifThmb` 前 128KB 0.01ms 过滤 `"thmb"` 并严格校验 `meta/iref/thmb` 指向 `primary.id`（避开 HDR gainmap/深度图），命中 `≥192px` 内嵌缩略图免全图解码。
  3. **`readBytesCapped()` 单 FD 降 IPC + 全链路 `DecodeTrace` 锁等待/通道埋点**：`localFile == null` 时合并为单次 `openFileDescriptor("r")` + `statSize`，全程精确统计 `localFileHit`、`lockWaitMs`（覆盖全部锁/信号量）与最终解码阶段（20 类细分通道）。
- **始终在线脱敏预生成诊断日志 + 设置页一键保存/分享（`util/Thumbnails.kt`、`ui/GalleryViewModel.kt`、`ui/screens/SettingsScreen.kt`）**：
  - 新增 `PrebuildDiagSession`，完全独立于 `AppLog.enabled` / `BuildConfig.LOG_DEFAULT`，**Release 正式包无需开启调试日志开关也会自动落盘 `files/log/prebuild_diag.log`（硬上限 2MB）**；
  - 完整包含：应用版本/设备/芯片/ABI/堆/全库格式分布头、每 2 秒 `SNAP` 性能快照（`/proc/self/stat` 实时进程 CPU%、`liveSpeed`/`avgSpeed`、本地直读率、`dec/pyr/wr/lock` 均值、窗口格式与通道分布、活跃线程阶段）、脱敏 `SLOW (>250ms)` / `FAIL` / `TIMEOUT` 明细（仅含 `bucketName`/`ext`/`mime`/`dim`/`sizeKB`，零敏感路径与个人文件名）及按总耗时降序的 `Per-Format Summary` 汇总表；
  - 设置页「缩略图与缓存」新增「导出缩略图运行日志」条目：**「保存」**一键经 `MediaStore.Downloads` 写入 `Download/Gallary_thumb_log_<时间>.txt` 并弹 Toast 提示文件名；**「分享」**经唯一 `FileProvider`（`cacheDir/clip/`）拉起系统分享面板发送 `.txt` 日志（自动附带 `agallary.log` 尾 200 行）。
- **模拟器全链路实测验证**：
  - 跑完 12s（覆盖 100 张非 JPG + 高危文件 + JPG 共 1,087 项）取消后自动产出 `9,211 B` 结构化 `prebuild_diag.log`，含清晰每 2s `SNAP`（如 `cpu=183%`、`cpu=265% live=177.2/s`）、脱敏 `SLOW` 与完整 `Per-Format Summary` 表；
  - 点「保存」实测弹出 Toast `已保存至 Download/Gallary_thumb_log_20261123_115322.txt` 并确认写入 `39,541 B` 非空文件；点「分享」正常拉起系统分享面板展示 `gallary_thumb_log_*.txt`，零 `FileUriExposedException` / `isPrivateUri` 拦截 / Crash / ANR / OOM。

## 1.5.7（2026-11-23，versionCode 13）

**非 JPG 全格式满核无锁提速 + 2.5s 实时滑动窗口速度 + 精简预生成弹窗（支持同签名直接覆盖升级 1.5.0–1.5.6）**

- **拔除 6 大「非 JPG 旧照片区低 CPU / 2–3 张每秒」根因（`util/Thumbnails.kt`）**：
  1. **移除一刀切 `prebuildHeavySem(2)` 并发锁**：彻底放开 AVIF / HEIC / TIFF / RAW / SVG / JXL / WebP 到全部 `computeWorkers` 满核并发，仅对单张原生内存 >80 MB 的巨图（`>20MP` 单帧或 `>12MP` Grid）保留窄保护 `giantNativeSem(2)` 防 OOM。
  2. **纯 TIFF 彻底告别单锁 `RawLock`**：此前 `.tif/.tiff` 每次都先抢 1 核串行 `RawLock` 并落盘临时文件调 LibRaw 失败后再回落 `TiffDecoder`；现纯 TIFF 100% 无锁直走线程安全的 `TiffDecoder`。
  3. **RAW 优先零拷贝提取内嵌 JPEG 预览**：新增 `isRawHint()` + `extractRawEmbeddedPreview()` 无锁直扫 DNG/CR2/NEF/ARW/RAF 内嵌预览图 + `BitmapFactory` 采样 + `ExifInterface` 旋转（比 LibRaw 去马赛克快 50×），仅无预览才回落 `RawLock + RawDecoder`。
  4. **常规 AVIF / HEIC / SVG / JXL 零 IPC 满核直解**：`readBytesCapped` 优先 `resolveReadableLocalFile()` 绕开 2 次 `ContentResolver` Binder IPC；常规单帧 AVIF（`≤20MP`）跳过无谓的 `AvifTiledRegionDecoder.tryOpenGrid` 探测，API 31+ 硬件 `ImageDecoder` 可用时优先硬件并发、否则全部计算线程无锁并行 `ThreadLocal<Coder>.decodeSampled(..., RGB_565)`。
  5. **视频并发放开至 `(cores / 2).coerceIn(3, 6)` + 本地一次出帧**：跳过慢速 MediaProvider 缩略图 IPC，优先 `mmr.setDataSource(localFile.path)` + `getScaledFrameAtTime(-1L, OPTION_CLOSEST_SYNC, 512, 512)` 一次出帧（仅检测到全黑首帧才补探）。
- **2.5 秒实时滑动窗口速度与动态 ETA（`util/Thumbnails.kt`）**：
  - 取代旧版从头累计的滞后均速，改为 32 槽环形采样窗口覆盖近 `2.5s` 并叠加 `0.65 * rawLive + 0.35 * prevLive` 轻度 EMA 平滑，Watchdog 每 500ms 兜底刷新慢区速度防冻结；日志在 `done=100` 及每 `500` 项同时记录 `liveSpeed` 与 `avgSpeed`。
- **精简清爽预生成弹窗与设置条目（`ui/screens/SettingsScreen.kt`）**：
  - 彻底移除弹窗顶部大段绿色提示卡片与长段说明文字，仅留标题、进度条、百分比/已完成计数、实时速度/预计剩余、简洁统计行与运行中极简小字「请保持前台亮屏」；设置页条目副标题精简为单行「当前缩略图缓存：…」。
- **API 34 4 核模拟器 100 张非 JPG 压测实测（60 AVIF + 15 TIFF + 15 WebP + 10 SVG 置顶，清空 `thumbs_v3 + thumbs_v2`）**：
  - **非 JPG 区域 7–10× 提速**：全部 100 张非 JPG 仅 **`4.65 秒` 扫完（`21.5 张/秒`，`timeouts=0`）**，`top -H` 4 条计算线程全部处于活跃 `R` 态（`50.0% / 50.0% / 46.1% / 30.7%`，另含 `media.swcodec` AV1 软解并发），彻底告别 1–2 核 2–3 张/秒瓶颈。
  - **实时速度跳变实证**：离开非 JPG 区时 `liveSpeed=18.8/s`（首屏 20 张 `37.8/s`），进入常规 JPG 区仅数秒后（`done=500`）实时速度立即跳升至 **`130.1 张/秒`**（同期旧式累计均速仍滞留在 `48.8 张/秒`，快 2.7× 如实反映当前速率）。
  - **UI 与视觉回归**：弹窗简洁无大段长文；`<250ms` 瞬时取消并清除 `KEEP_SCREEN_ON`；时间轴 100 张非 JPG（60 AVIF / 15 TIFF / 15 WebP / 10 SVG）+ 200MP/50MP Grid AVIF/EXIF 90° 全部清晰出图；全程 **0 Crash / 0 ANR / 0 OOM**。

## 1.5.6（2026-11-23，versionCode 12）

**紧急缺陷修复：根治大库预生成 worker 配额耗尽提前终止与误报「所有缩略图已生成」（支持同签名直接覆盖升级 1.5.5 / 1.5.4 / 1.5.3 / 1.5.2 / 1.5.1 / 1.5.0）**

- **5 处根因定位与彻底根治（`util/Thumbnails.kt`、`ui/screens/SettingsScreen.kt`）**：
  1. **废弃永不回收的 `replacementsUsed` 上限，改为可回收滞留计数 `stuckThreads`（上限 24）**：原 8 核真机 `computeWorkers = 8` + `MAX_WATCHDOG_REPLACEMENTS = 6`（`8 + 6 = 14`），大库中只要陆续出现 14 个慢文件超时即永久耗尽全部 worker 并在 `2714/19322` 提前退出。新版在被 Watchdog 剥离的慢线程稍后从原生解码退出时于 `finally` 调用 `stuckThreads.decrementAndGet()` 归还配额并打印 `[ThumbPrebuild] detached-worker-exited`，即便大库含数百个慢视频也永不枯竭，确保 100% 跑完。
  2. **弹性线程池 + Watchdog 满编自愈 + 非取消态保活**：`computePool` 上限扩至 `computeWorkerCount + 32`（`SynchronousQueue` + 15s 空闲回收）彻底消除 `RejectedExecutionException`；Watchdog 每次扫描自动 CAS 补回低于满编的活跃 worker；worker 循环仅在 `runSeq` 变更、被 Watchdog 剥离或 `cursor >= total` 时退出，杜绝非取消态 `Outcome.CANCELLED` 误杀正常线程。
  3. **自适应单文件超时（`timeoutMsFor(item)`）**：普通静态图（≤24MP）放宽至 **`10_000ms`**，视频 / AVIF / RAW / TIFF / JXL / SVG / `>24MP` 或单边 `>8192px` 重型媒体放宽至 **`20_000ms`**，大幅减少满核竞争下慢文件的误超时，同时真卡死损坏文件仍能在 10–20s 内安全跳过。
  4. **严格完成态语义与提前中断 UI 防误导**：`ThumbPrebuildState` 新增 `aborted: Boolean` 与 `errorMessage: String?`，仅当 `!wasCancelled && processed >= total` 时才置 `finished = true`；`SettingsScreen.kt` 严禁在 `processed < total` 时拉满进度条或显示「所有缩略图已生成」——真正跑完时展示「已完成全部处理（成功 X、跳过已缓存 Y、异常跳过 Z）」，极端提前中断则明确提示「处理提前中断（已完成 X / Y），可点击重新继续生成」并提供一键续跑按钮，同时即时释放 `FLAG_KEEP_SCREEN_ON`。
- **API 34 4 核模拟器 0% → 100% 全量端到端实测（12,048 项含 21 个高危/损坏样本，超过 `4+6` 阈值 2 倍）**：
  - **Run 1 瞬时取消**：4s 后点「取消」，**`<250ms`** 关窗且 `KEEP_SCREEN_ON` 立即清空。
  - **Run 2 完整跑满 100%**：**`60.5 秒` 完成全部 `12,048 / 12,048`（100%）**——`generated=11644, skipped=383, failed=21, timeouts=0, stuck=0`，全库平均速率 **`199.1 张/秒`**；稳态 4 条计算线程 `ThumbPrebuild-C1..C4` 满跑 **`56–68% R`**，进程 CPU **`270–273%`**（`/proc/stat` 均值 `267.3%`）；完成后弹窗精确展示 `100% 已完成 12048 / 12048` 与「已完成全部处理（成功 11644、跳过已缓存 383、异常跳过 21）」，`KEEP_SCREEN_ON` 自动清除，全库 `12,027` 个 `.pyr` 占 **`837.9 MB`（`du` 910M）**。
  - **Run 3 全库 12,048 项二次跳过**：仅耗时 **`2.167 秒`（`5,559.8 张/秒`**，纯 `.pyr` 跳过阶段 1.35 秒过 12,000 项达 **`8,895.5 张/秒`**）；时间轴核验 200MP JPEG / 50MP Grid AVIF / 24MP AVIF / EXIF 90° 正立全部清晰无错位；全程 **0 Crash / 0 ANR / 0 OOM**。

## 1.5.5（2026-11-23，versionCode 11）

**多核 CPU 满载优化与无锁 256 分桶单文件金字塔缓存 `ThumbPyrStore`（`thumbs_v3`，支持同签名直接覆盖升级 1.5.4 / 1.5.3 / 1.5.2 / 1.5.1 / 1.5.0）**

- **彻底打通 6 大真机「一键生成全部缩略图」CPU 吃不满瓶颈（`util/Thumbnails.kt`、`AgallaryApp.kt`）**：
  1. **新建无锁 256 分桶单文件金字塔存储 `ThumbPyrStore`（`cacheDir/thumbs_v3/<hh>/<sha256_32hex>.pyr`）**：根治 `top -H` 实锤的头号残余瓶颈——此前每张图写入 6 个 Coil `DiskLruCache` 条目触发 12 次全局 `synchronized` 锁 + 12 次临时文件 rename + 12 次 `journal.flush()`，导致所有计算线程被背压堵死在 `S` 态（仅 19–27% CPU）。新格式以 68B Big-Endian 头（`magic="APYR"`, `version=1`, `count=1..6`, 6 槽 `tier/offset/length`）+ 连续压缩字节块，每张图仅 **1 次无锁原子 `write + renameTo`**（0 全局锁、0 journal flush、inode 数量直降 12×）；保留动态 **16 GB** 上限（`avail * 25%` 夹在 `512MB..16GB`）与 `AtomicLong` 追踪 + 后台按 `lastModified` 淘汰至 90%，`AgallaryApp` 启动后台扫描清理残留 `.tmp`，`cacheSizeBytes()` 联合统计 `thumbs_v3 + thumbs_v2`。
  2. **全链路 O(1) 无锁局部切片直读**：`GridThumbBatchLoader`、`ThumbnailFetcher`、`Thumbnails.readDiskThumbFast` 优先用 `RandomAccessFile` O(1) 仅读 68B 头与命中的单个档位切片（几 KB 字节直接 `BitmapFactory.decodeByteArray`），12 路网格并发零锁竞争，未命中无缝回退既有 `thumbs_v2`。
  3. **进程内零 `MediaProvider` Binder IPC 多核直解**：90%+ 常规静态图（JPEG/PNG/WebP/BMP/GIF，含 200MP JPEG）跳过跨进程 `SystemThumbs` 序列化锁，直接读本地 `File(item.path)`（或单次 `openFileDescriptor` + `Os.lseek(0)` 复用同一 fd + `ThreadLocal<ByteArray>(16KB)` `inTempStorage`），JPEG/BMP 直出 `RGB_565`，并**先缩放到 `512px` 再做 EXIF 方向旋转**（省 4× 像素旋转开销）；顺手修复 `resolveReadableLocalFile()` 括号优先级导致的潜在 NPE。
  4. **满核计算池 + `Process.THREAD_PRIORITY_DEFAULT`（nice 0）释放大核调度**：计算线程数满开 `cores.coerceIn(4, 10)`（4 核 4 路、8 核 8 路），显式 `Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT)` 防止 Android EAS/uclamp 把线程锁死在小核；移除写盘队列背压，单线程本地完成查重 → 解码 → 锁外金字塔缩放压缩 → 无锁落盘。
  5. **原生紧循环 + 单共享 250ms Watchdog**：消除每张图的 `CompletableDeferred` 与 `withTimeoutOrNull` 协程/定时器抖动，由单共享 250ms 看门狗监控全部活跃 `WorkerSlot` 并在单文件超 `8_000ms` 时原子认领超时、精准 `signal.cancel()` + `thread.interrupt()` 并动态补齐替补计算线程（上限 +6），完整保留 1.5.4 全部安全护栏（0ms 瞬时取消、50MP Grid AVIF / 24MP 单帧 AVIF / 200MP JPEG / 坏视频与 OOM 隔离）。
- **API 34 4 核模拟器定量实测对比（完全清空 `thumbs_v3 + thumbs_v2`，12,032 项含 5 份高危文件 + EXIF Orientation=6 测试图）**：
  - **多核 CPU 占用**：系统总 CPU 满载 **`90.5%`**（`362%/400%`，仅 `38% idle`）；应用进程 `top` 峰值 **`300%`**、稳态 **`259–300%`**，`/proc/<pid>/stat` 实测均值 **`275.9%`**（较单锁版 `208.4%` 飙升）；`top -H` 4 条计算线程 `ThumbPrebuild-C1..C4` 从 `19–27% S 休眠` 跃升至 **`53.8% / 61.5% / 61.5% / 61.5% R 态满跑`**。
  - **冷生成吞吐飙升 >3×**：纯 JPEG 稳态速率 **`178–192 张/秒`**（累计含高危文件 **`148.0 张/秒`**），对比 1.5.4（`55–61 张/秒`）提速 **>3×**、对比单锁 RC1（`65–74 张/秒`）提速 **2.5×**；仅生成 `3,069` 个 `.pyr` 文件（`213 MB`，较旧版 12× 减少文件数）。
  - **二次重开跳过飙升 7×+**：无锁 `stat()` 查重 0.675 秒跳过 2,500 项达 **`3,698.2 张/秒`**（区间峰值 **`9,259 张/秒`**，对比 1.5.4 `514–527 张/秒`）。
  - **安全与视觉回归全项 PASS**：5 份高危文件全过（`timeouts=0`）；EXIF Orientation=6（90° CW）缩略图正立无倒置；点「取消」`<250ms` 瞬时关窗并立即清空 `KEEP_SCREEN_ON`；删除 `thumbs_v2` 后冷启动时间轴 100% 从 `thumbs_v3` 秒出图；全程 **0 Crash / 0 ANR / 0 OOM**。

## 1.5.4（2026-11-22，versionCode 10）

**紧急缺陷修复：根治设置页「一键生成全部缩略图」真机卡死与无法取消（支持同签名直接覆盖升级 1.5.3 / 1.5.2 / 1.5.1 / 1.5.0）**

- **引擎层 5 项死锁与阻塞根因修复（`util/Thumbnails.kt`）**：
  1. **0ms 原子瞬时取消（根治点「取消」永久挂起）**：旧版 `ThumbPrebuilder.cancel()` 仅调用 `activeJob?.cancel()` 并等待 `coroutineScope` `joinAll()` 结束后才在 `finally` 置 `running = false`，只要任意 1 个 worker 阻塞在 native JNI / Binder 中就会导致进度框永不关闭。新版引入单调 `runSeq` 与 `stateLock`：点取消瞬间同步将 `running = false, cancelled = true`，旧 run 的迟到回写按 `runSeq` 自动丢弃，同时向全部在途 worker 广播 `CancellationSignal.cancel()` 并对阻塞中的 native/IO 线程发出 `Thread.interrupt()`，彻底解耦弹窗与底层阻塞。
  2. **独立预生成线程池 + 单文件 8 秒超时看门狗 + 限时锁**：预生成从共享 `Dispatchers.IO` 隔离至独立 `prebuildPool`（不拖垮主列表滑动），为单文件解码加装 `withTimeoutOrNull(8_000L)` 看门狗（超时自动记 `failed++ / timeouts++` 跳过）；重型并发改用独立 `prebuildHeavySem(2)`，`GlFrameReader` 与 `RawDecoder` 改用 `ReentrantLock.tryLock(2~5s)` 替代无限 `synchronized` 杜绝级联死锁。
  3. **AVIF 专用安全缩略图通道（`decodeAvifThumbSafe`）**：拦截真机高像素 AVIF 走系统 `MediaProvider/ImageDecoder` 卡死或 50MP 整图 `libavif` 解码 OOM——Grid AVIF 复用自研 `AvifTiledRegionDecoder.tryOpenGrid` 仅解低倍率预览，大尺寸单帧 AVIF 串行 `AvifLargeLock` + `RGB_565`，96B 损坏 AVIF 在 `coder.getSize()` 阶段极速失败不再误调 `coder.decode()`。
  4. **200MP 超高像素 JPEG 低内存采样直通**：像素 `>24 MP` 或边长 `>8192px` 的大图绕开系统 `MediaProvider` 并发通道，改走 `BitmapFactory` DCT `inSampleSize` 采样 + EXIF 方向校正，将单张 200MP JPEG 内存峰值从数百 MB 压低至 `~1 MB`。
  5. **全量 `Throwable` OOM 隔离与损坏视频抽帧收紧**：`decodeForPrebuild()` 移入 `try / catch(Throwable)` 避免单文件 `OutOfMemoryError` 击穿整个 `coroutineScope`；视频 `MediaMetadataRetriever` 在预生成模式下加入 3.5 秒总预算并在 0 时长/损坏文件首探即早退，防止 12 轮无效探针卡死。
- **UI 与 ViewModel 2 项交互与竞态修复（`SettingsScreen.kt` + `GalleryViewModel.kt`）**：
  6. **点击「取消」瞬时关窗并释放亮屏锁**：拆分 `prebuildDismissedByUser` 状态，点击取消立即隐藏弹窗与恢复 `FLAG_KEEP_SCREEN_ON`，不等底层解码线程退出；弹窗说明补充「若遇到损坏、超时或超大不支持的文件将自动跳过」。
  7. **全库查询阶段防僵尸重启**：`startThumbPrebuild()` 新增 `prebuildPrepJob` + `prebuildGeneration` 原子令牌，在 `index.all()` 万级数据库读取窗口内点击取消可立刻中止，绝不会在关窗后僵尸式重新启动预生成。
- **极端高危压力实测验证（API 34 模拟器，完全清空 `cache/thumbs_v2` 冷启动，12,031 项含 5 个高危边界文件）**：
  - 全部高危边界文件置顶首遇：`200MP 16384×12288 JPEG`（<2s 正常生成）、`50.3MP 8192×6144 Grid AVIF`（`2177ms` 正常生成）、`24MP 6000×4000 单帧 AVIF`（<2s 正常生成）、`2KB 截断损坏 MP4`（`81ms` 安全跳过）、`96B 损坏 AVIF`（瞬时安全跳过）——无一卡死、无一超时（`timeouts=0`）。
  - 连续冷生成 36 秒突破 **2,015 / 12,031 项**（`generated=2010, failed=5`，稳定速度 **`55.3–61.4 张/秒`**）；点击「取消」后 **`250ms` 内弹窗已彻底消失**且 `dumpsys window windows` 确认 `KEEP_SCREEN_ON` 标志立即清除；紧接着二次重启预生成 3 秒内以 **`514.6–527.4 张/秒`** 极速跳过 2,011 项已缓存文件并再次瞬时取消；全程 **0 Crash / 0 ANR / 0 OOM**。

## 1.5.3（2026-11-22，versionCode 9）

**2 亿像素 & 50MP Grid AVIF 金字塔区域切块解码 + 16 GB 动态缩略图缓存一键预生成 + 小米式单次切列 + 品牌名统一（支持同签名直接覆盖升级 1.5.2 / 1.5.1 / 1.5.0）**

- **2 亿像素 `BitmapRegionDecoder` 区域切块解码（R6-4）**：新增 `decode/TiledRegionDecoder.kt`（抽象统一 `TileDecoder` 接口），对 `>12 MP` 或单边 `>4096px` 的 JPEG/PNG/WebP/HEIC 通过 `ParcelFileDescriptor` 流式创建原生区域解码器并解除大文件堆 1/3 截断，以 `ARGB_8888` 底图 + `512×512` 金字塔按需切块（`inSampleSize 1..16`，`36 MB` 有界 LRU，中心优先单线程调度，最高 `32×` 与三段式双击 `1×→4×→1:1→1×`）彻底告别 OOM；实测 200MP（`16384×12288`）JPEG `277ms` 秒开、1:1 切块 `memMB=36.0`、总 PSS `266 MB`，14px 微文字与 2px 棋盘格像素级清晰。
- **AVIF 媲美原生 `BitmapRegionDecoder` 的区域切块解码（R6-5）**：新增 `decode/AvifTiledRegionDecoder.kt` 并接入统一 `TileDecoder`；主路径针对 ISO BMFF `grid` AVIF 仅流式解析头部 `meta` 盒，按放大视口随机 `FileChannel.read` 读取单个 `av01` 子块并复用单个预热 `MediaCodec("video/av1")` + `GlFrameReader`（跨块 `flush()` 零重建，10/12-bit/4:4:4/Alpha 自动零重编码封装单图 AVIF 回退 `avif-coder` 单块软解），配合 `12 MB + 24 MB`（总 `≤36 MB`）双层 LRU；非 `grid` 超大单帧 AVIF 走 `cacheDir/avif_tiles/` 磁盘切片兜底；实测 50.3MP（`8192×6144`，48 块 `1024×1024`）Grid AVIF 复用 `c2.android.av1.decoder` 单块 `21–36ms`、`sample=1 memMB=36.0`、总 PSS `208 MB`，跨 4 块接缝 13px 微文字零接缝零错位。
- **16 GB 动态缩略图缓存 + 多核一键金字塔预生成全部缩略图（R6-3）**：`AgallaryApp.kt` 将 `thumbs_v2` 磁盘缓存上限动态扩充至 **16 GB**（可用空间 25% 夹在 `512 MB..16 GB`）；新增 `ThumbPrebuilder` 单次解码最高缺失档 + 内存金字塔下采样（`512→384→256→192→128→96`）多核并发引擎（模拟器 3 worker 实测 `88 张/秒`）；设置页新增「缩略图与缓存 → 一键生成全部缩略图」毛玻璃进度弹窗，实时展示进度条/百分比/速度/剩余时间与「保持前台亮屏」提示，运行期间双重启用 `FLAG_KEEP_SCREEN_ON` 并在取消/完成后即时恢复。
- **小米式单次非线性动画双指切列（R6-1）**：重构 `TimelineScreen.kt` 双指缩放为「手势中仅做柔和橡皮筋预览，超过 `1.32×/0.76×` 与 `40dp` 阈值后**单次手势只提交 1 次列数变更**（松手前锁死不再二次触发）+ `280ms` `EmphasizedDecelerate` 非线性过渡 + 跨 `8↔9` 锚点保位」；实测即使 `667px (~254dp)` 大幅持续捏合也严格精准只切 1 列。
- **应用内品牌名统一为「画廊 / Gallary」（R6-2）**：更新 `SettingsScreen.kt`「关于」（`画廊 1.5.3` / `Gallary`）与 `PermissionScreen.kt` 文案，彻底清除界面残留旧名 `A相册`。

## 1.5.2（2026-11-22，versionCode 8）

**超多列（12 列）主页浏览性能重构 + 双指缩放灵敏度精调（支持同签名直接覆盖升级 1.5.1 / 1.5.0）**

- **整行单 Canvas 批量绘制（`PackedTimelineLayout` + `TimelineMediaRow`）**：`TimelineLayout.packedFor(columns)` 将每组按列打包为「组头行 + 媒体行」，`TimelineGrid` 切换为单列 `LazyVerticalGrid` 每行仅 1 个零分配 `TimelineMediaRow` Canvas 与 1 个 `pointerInput`（精确列号命中支持单击/长按/范围连选），12 列一屏子组合数由 ~312 降至 ~26（直降 12 倍），消除全部 per-cell `LaunchedEffect` 与测量开销；由顶层单协程按可见行驱动 `GridThumbBatchLoader` + `RowRedrawRegistry` 定向重绘单行，高速甩动跳过慢速系统 IPC 防雪崩。
- **`96px` 微缩略图档位 + 零 `ImageRequest` 批量直读 + Paging/模糊调优**：`Thumbnails` 扩展为 `96 / 128 / 192 / 256 / 384 / 512` 六档位（10–12 列命中 96 档单张仅 ~18KB，实测 2,521 缩略图仅占 12MB）；`GridThumbBatchLoader` 绕过 Coil 主线程 `ImageRequest` 构造开销 12 路并发直读 `thumbs_v2`；时间流 Paging 升至 `pageSize=240 / initialLoadSize=480 / prefetchDistance=480 / maxSize=6000 / jumpThreshold=2400`；`GlassSpec.inputScale` 调优至 `0.35f`；`HomeScaffold` 设 `beyondViewportPageCount=1` 并稳定化页签订阅与回调。
  - **R8 benchmark 模拟器实测（12,052 项，`verify` 态）**：冷启动 `am start` `349–375ms`、`cold layout` `+61ms`、`first content frame` `+611ms`（较 1.4.0 基线 1,337ms 提速 >2×）；3 列 15 次甩动 **`Janky 2.20% / p50 17ms / p90 18ms / p99 19ms / Slow UI 0`**；12 列（312 格/屏，15 甩横跨 8,000 张）缓存态 **`Janky 13.64% / p50 24ms / p90 32ms / p99 46ms`**，停下零空白格。
- **双指缩放列数灵敏度精调**：重构 `TimelineScreen.kt` 双指手势为 **「16dp 防误触死区 + 双因子触发（倍率 `>=1.38× / <=0.72×` 且物理间距增量 `>=48dp`）+ 240ms 步进冷却 + 错峰抬手防误滚」**，视觉缩放收束至柔和 `0.90f..1.10f` 并适配 `PackedTimelineLayout` 锚点保位。模拟器 `/dev/input/event2` 三档真实多点触控定量验证：微动 ~26dp `steps=0`（零误触）、单次常规捏合 ~72dp `steps=1`（精准切 1 列）、持续大幅捏合 ~254dp/1s `steps=3`（平稳跨 `9↔8` 按月/按天边界不回顶）。

## 1.5.1（2026-11-22，versionCode 7）

**版本迭代、三轮 9 项体验收官 + 四轮 7 项旗舰交互升级（支持同签名直接覆盖升级 1.5.0）**

- **版本迭代与桌面本地化命名（R4-7）**：`versionCode` `6 → 7`、`versionName` `1.5.0 → 1.5.1`，保持同一发布证书（RSA 4096，SHA-256 `2921fb38…583b083`）签名；桌面与系统分享/打开方式文案本地化为中文 **「画廊」**（`res/values-zh/strings.xml`）与英文 **「Gallary」**（`res/values/strings.xml`）。
- **查看器/播放器 `HorizontalPager` 1:1 跟手平整切换（R4-1）**：`AvViewerHost` 与 `IndexedViewerHost` 全面改用 `HorizontalPager`（`beyondViewportPageCount = 1`、`pageSpacing = 16.dp`），相邻页离屏预渲染实现手指 1:1 跟手并排平移零切后等待；`ZoomableImage` 重构为 child-first 手势协同（未放大放行翻页、放大后优先平移且推至左右边缘平滑切页）；音视频仅活跃停稳页挂载 ExoPlayer，离屏仅渲染轻量预览页。
- **主页三页签 1:1 跟手平整切换（R4-2）**：`HomeScaffold` 改用 `HorizontalPager(beyondViewportPageCount = 2)`，支持手指左右 1:1 跟手滑切「时间轴 ↔ 媒体库 ↔ 音频」（多选与双指缩放期间自动禁用横滑）；`GlassNavBar` 通过绘制期 `pageOffsetProvider` 让底部悬浮毛玻璃指示胶囊随手势实时连续跟随。
- **网格扩展至 12 列 + 9–12 列按月分组（R4-3）**：全局列数扩展为 `3..12`，`Thumbnails` 新增 `128px` 缩略图档位（`128/192/256/384/512`），`columns >= 9` 自动启用紧凑格子样式并在 `TimelineLayout.groupBy(true)` 中 O(days) 内存聚合按月分组（`2026年11月  N`，零 SQLite 重查），`3..8` 列恢复按天分组。
- **视频打开零闪屏：封面与文字 UI / Dock 第 0 帧同帧呈现（R4-4）**：新增 `quickVideoInfo(item)` 与 `PlayerScreen` `isProvisional` 无缝补全机制，点击视频在第 0 帧（`[Player] ui-mounted-frame0 took=0ms`）同时呈现缓存缩略图封面、顶部文件名/按钮与底部悬浮毛玻璃 Dock，`MediaProbe` 在后台静默补全精确轨道与 DV Profile 5 参数，彻底消灭「视频先出、文字和遮罩后出」的闪屏。
- **时间轴双指缩放列数平滑无顿挫（R4-5）**：双指捏合期间通过纯绘制期 `graphicsLayer` 实时视觉跟手缩放，单次捏合可连续多档切列（实测 12→3 连续 9 档），锁定视口 `anchorPos` 跨 `8 ↔ 9` 按天/按月边界精准对齐不跳回顶部，松手后 `Spring.DampingRatioNoBouncy` 阻尼归位并仅写一次 DataStore 彻底消除手势中 IO 顿挫。
- **全局快速范围多选（R4-6）**：`SelectionController` 与顶栏 `RangeSelectButton` 在已选 ≥1 项时于「全选」左侧提供「**多选**」范围连选按钮（激活高亮胶囊），再点另一项即一次性选中两项及中间全部媒体，完整覆盖**时间轴（`TimelineIndexStore.rangeItems` 跨未加载页直查）、媒体库（文件夹/自建/书签）、音频、最近删除、隐藏媒体**与搜索。
- **最近删除双向同步与体验闭环（R3-1 / R3-2 / R3-3）**：`GalleryViewModel` 新增 `trashRefreshTick`（覆盖 `ContentObserver`/回前台/进页/永久删除/恢复后 5 类刷新时机），`MediaStoreRepo` 新增 60s 内存墓碑与 `isTrashFileAlive()` 幽灵行过滤，自动同步系统外部彻底删除并根治二次永久删除残留与「找不到文件」；回收站多选底栏及查看器/播放器移除分享与收藏/书签控件，替换为「**恢复**」图标支持一键恢复回时间轴。
- **隐藏媒体伪装诱饵模式与一键恢复（R3-4 / R3-9）**：隐藏媒体入口解锁支持伪装诱饵模式（`HiddenAccessMode.DECOY`），输错 PIN 无错误提示/无倒计时直接进入假隐藏媒体库仅展示一行小字「暂无隐藏媒体」（不解密任何真实数据）；真实隐藏媒体多选底栏及隐藏照片/视频/音频查看播放界面均移除分享/书签并置「**恢复**」图标一键解密恢复回原公共目录。
- **低功耗近似瞬时看图与零黑屏启播（R3-5 / R3-6 / R3-7 / R3-8）**：`Thumbnails.peekMemoryThumb` / `readDiskThumbFast` + `decode/FastImageDecoder.kt` 零拷贝直连屏幕分辨率首解（6000×4000 实测 295ms 无转圈，仅 `±1` 相邻图低功耗预热实现 0ms 左右滑切，放大 `>1.8×` 按需原图升级）；音频第 0 帧直出主题氛围页、视频第 0 帧以缓存缩略图平滑过渡首帧消除黑屏；照片/视频/音频顶栏文件名强制单行 `…` 省略；视频/音频进度条改用无描边实心圆点光标与零断缝轨道。

## 1.5.0（2026-11-22，versionCode 6）

**新增与核心升级（首轮 21 项 + 二轮 13 项 + 三轮 9 项打磨）**

- **隐藏媒体真实加密保险库与伪装诱饵模式（R1 #6/#12/#13 + R3 #4/#9）**：移除三点菜单与设置页中的「隐藏相册」入口，改为在「媒体库」页**连续点击顶部「媒体库」大字 5 下**进入「隐藏媒体」；新增 `HiddenVault`（`filesDir/vault/`），以 PIN 包裹主密钥对照片、视频、音频的**文件内容与文件名**做 `AES/CTR/NoPadding` 流加密落盘为随机 32 位 hex `.vlt`/`.th` 并经系统确认删除原公共文件（取消自动回滚）；入口解锁新增**伪装诱饵模式**（`HiddenAccessMode.DECOY`），输错 PIN 无任何错误提示/倒计时直接进入假库仅展示一行「暂无隐藏媒体」小字且绝不解密真实数据；正确 PIN 解锁后 3ms 级流式解密到 `cacheDir/vault_tmp/` 供预览（不写入打开历史，多选底栏与隐藏照片/视频/音频查看播放界面均移除分享/书签并置「**恢复**」图标一键解密恢复回原公共目录），页内修改 PIN 仍严格校验旧 PIN。
- **最近删除双向同步与体验闭环（R1 #2 + R3 #1/#2/#3）**：「最近删除」多选与查看器内再次删除均走 `MediaStore.createDeleteRequest` 永久清除；`GalleryViewModel` 新增 `trashRefreshTick` 在 `ContentObserver`/回前台/进页/删后/恢复后即时刷新，`MediaStoreRepo` 新增 60s 墓碑与 `isTrashFileAlive()` 幽灵行过滤，自动同步系统外部彻底删除并根治二次永久删除残留与「找不到文件」报错；回收站多选底栏及查看器/播放器移除分享与收藏/书签控件，替换为「**恢复**」图标并支持单张一键恢复回时间轴。
- **低功耗近似瞬时看图与零黑屏启播（R3 #5/#6/#7/#8）**：
  - `Thumbnails.peekMemoryThumb`（O(1) 同步读 Coil 内存缩略图）+ `readDiskThumbFast`（极速读 `thumbs_v2` 缓存）贯通网格与查看器/播放器；
  - 照片查看器第 0 帧即显示缓存缩略图占位消灭「正在解码」转圈，`decode/FastImageDecoder.kt` 走 `ImageDecoder` 零拷贝直连屏幕分辨率首解（6000×4000 实测 `decode-fast=295ms`），EXIF 与实况探测延后至首帧之后异步执行，非省电模式仅静默预热 `±1` 相邻图实现 0ms 左右滑切，放大 `>1.8×` 按需升级原图且保持手势；
  - 音频播放第 0 帧即显柔和主题氛围界面（`first-frame=64–103ms`），视频播放第 0 帧展示缓存缩略图封面并在 `onRenderedFirstFrame` 后 120ms 平滑淡出，彻底消除播放前黑屏闪现；
  - 照片/视频/音频查看器与播放器顶部文件名强制单行 `TextOverflow.Ellipsis` 不换行；视频/音频进度条改用无描边实心圆点 `thumb` 与零断缝 `Track`。
- **信息架构、三底栏与媒体库重塑（R1 #4/#11/#12/#14/#20 + R2 #1）**：主页「照片」改名「**时间轴**」并恢复**三页签悬浮底栏「时间轴 / 媒体库 / 音频」**（移除时间轴顶部筛选条与独立文件夹 Dock），设置「网格」新增**「时间轴显示音频」**（默认开；关闭后仅从时间轴隐藏音频、底部「音频」页签仍完整展示）；「相簿」改名「**媒体库**」，「自建媒体库」置顶且首位新增「**书签**」媒体库（汇聚照片/视频/音频书签），「文件夹相簿」改名「**文件夹媒体库**」并在标题栏右侧新增**网格/列表双视图切换按钮**；音频全面支持加入自建媒体库、书签、加密隐藏与纯音频封面音符占位。
- **全局排除文件夹与全盘扫描增强（R1 #8/#10 + R2 #3）**：`FullScanner` 严格跳过所有 `.` 开头隐藏文件与目录；`TimelineIndexStore` 升至 `SCHEMA = 3`（新增 `excluded` 列），设置页「媒体索引 → **排除文件夹**」全面升级为**全局即时过滤**，同时过滤 MediaStore 与全盘扫描两类媒体，覆盖时间轴、文件夹媒体库、自建媒体库、书签与音频页/搜索，增删立即生效无需重启；扫描补充音频自动进入时间轴与音频页。
- **最近打开历史与设置精简（R1 #9/#15）**：开启「记录打开历史」后主页右上角搜索旁显示「**最近打开**」入口及 `HistoryScreen`；设置页移除「权限」说明分区。
- **高性能全量本地缩略图缓存与困难视频三层抽帧兜底（R1 #21 + R2 #8）**：Coil 内存缓存升至 35%，启用 `cacheDir/thumbs_v2` 1GB 全量本地持久缓存 + 12 路读取并发 + 滚动方向智能预加载（`ThumbPrefetcher`），实测本地磁盘命中 `diskFetchAvg=10ms`；系统无缩略图图片（SVG/TIFF/JXL/AVIF/RAW/大图等）自动走自研解码器兜底；视频强化为「系统缩略图 → `MediaMetadataRetriever` 跳过黑屏帧抽帧 → `MediaCodec` + `GlFrameReader`」三层兜底，无解码器时展示居中播放图标占位而非空灰块；音频格统一居中音符占位不发缩略图请求。
- **全场景通透毛玻璃与滚动条打磨（R1 #1/#3/#5/#7 + R2 #2/#4/#11）**：取消滚动中暂停模糊，全程保持更通透的实时毛玻璃（`barTint 0.62/0.60`、`alwaysBlur=true`）；通过 `GlassMenuHost` / `GlassOverlayContainer` / `GlassScrubOverlay` 实现主页、图片查看器、视频播放器、音频播放器三点菜单与快速滚动条拖动年月气泡全量实时毛玻璃；视频与音频播放器底部控制条重设计为**悬浮圆角毛玻璃胶囊 Dock**（视频画面与音频氛围光晕背后实时模糊）；快速滚动条默认及手指滑照片时仅留拇指滑块、触屏滑块才显示轨道与毛玻璃年月气泡，年份分割横线改为透明。
- **查看器与播放器深度升级（R1 #4/#17/#18/#19 + R2 #5/#6/#7/#9/#10/#12/#13）**：
  - 照片查看器：恢复底部 Dock 书签按钮；放开全屏任意位置左右滑切换上一项/下一项（跨图片/视频/音频无缝切换）；三点菜单「速度：***ms」统一字体样式并精简移除「隐藏」与「用其他应用打开」；位置信息移除「来源」提示；「实况照片循环播放」默认关闭（`false`），动图与实况播放默认隐藏实时帧率/码率、点击左上角「动图」徽标切换。
  - 视频/音频播放器：右上角新增书签按钮；视频信息面板新增解析并展示**「拍摄机型」**（`moov/meta/keys+ilst` + `udta` + `MdtaMetadataEntry`）；视频与实况 HUD 均接入 `LiveBitrateTracker` 展示**真实实时视频/音频码率**；新增 `DolbyVisionTextureView` 实现**杜比视界 Profile 5 OpenGL ES `IPTPQc2→sRGB` 色彩还原**并校验 10-bit HEVC `HEVCProfileMain10` 硬件能力自动回退软解；视频旋转横屏铺满全屏含前置摄像头刘海；修复无 `libffdemux.so` 架构播放 `.ogg` 音频崩溃问题。
- **全新自适应启动图标（R1 #16）**：「Luminous Prism Bloom（光棱花瓣）」自适应图标，新增 `res/drawable-night/` 完整适配深色模式（暗夜黑曜石底 + 霓虹晶透花瓣）并更新单色主题图标，`tools/icon/build_icon.py` 零外部二进制依赖生成全部 XML 与预览。

## 1.4.0（2026-11-22，versionCode 5）

基于 1.3.0（2dac2ba）的 17 个提交（c1ea9bc … f91f603）加本次文档提交。证据见 10.4。

**新增**

- 持久时间流索引 `timeline_index.db` 与 `MediaSync` 增量同步：冷启动直接从索引出版面和分页，不查 MediaStore；增删后网格停在原位（14b20f5）。
- 时间流按位置分页（placeholder + jumping）、`TimelineLayout`、快速滚动条覆盖全库（拖到底即 2021 年）；查看器在时间流里按位置翻页。
- 毛玻璃主题（默认）+ 纯色主题 + 「降低特效」；Haze 1.1.1；滚动中暂停模糊并叠雾；弹窗根模糊；三键导航区保护层；统一动效令牌（3583ab3、2d43a46）。
- glass-stack 自适应启动图标（含主题图标单色层），`tools/icon/build_icon.py`（40d324a）。
- App Baseline Profile 与 `tools/baseline-profile.sh`；`benchmark`（`-PbenchVariant`）与 `profiling` 构建类型（3fbb87e、9c7224d）。
- 隐藏相册：PIN 错误退避、后台 30 秒重新上锁、最近任务不留截图、清除 PIN 先验证（695ecfd）。
- 申请 `ACCESS_MEDIA_LOCATION` 并读原件（信息面板 GPS）；查看器/播放器探测失败的错误页；设置「屏幕方向」生效（13a88ae、695ecfd）。
- 文件夹详情从索引分页（`IndexedFolderPagingSource`）（8fca148）。
- `tools/gen_library.py`（合成 12,000 张测试库）、`tools/env.example.sh`、README 截图（本次）。

**修复**

- 查看器「显示上一张」：覆盖层路由在组合期推出 + `navToken`（c1ea9bc）。
- 时间流丢图：`appendGridEntries` 每页丢「组头数」张，12,000 张丢 1,822 张（c1ea9bc）。
- 排序键与游标值不一致导致的漏行/重复 key（c1ea9bc）；搜索日期列名 `date_taken` → `datetaken`。
- 隐藏标记：FULL 中途隐藏会被写回可见；FULL 先以 hidden=0 提交（fe0c41f）。
- 缩略图取消信号从未发出（fe0c41f）。
- 隐藏项出现在用户相簿的数量和封面里；补充项无法隐藏；补充项 id 冲突（8fca148）。
- 收藏对别的应用的照片静默失败、索引与 MediaStore 不一致（8fca148、695ecfd）。
- 全选 12,000 张分享崩溃（TransactionTooLargeException）（695ecfd）。
- 查看器删除没进回收站、重命名不生效（files Uri）；动图 GC 后停帧、HEIF/JXL 动图泄漏（13a88ae）。
- Android 10 删除总是 0 项（695ecfd，静态）。
- 外部打开：返回回到调用方、拒收私有 Uri、重建不重放 intent（695ecfd）。
- 快速滚动条拖不到顶（主线程忙时 move 被合并）；滚动条吞右列格子的点按（2d43a46）。
- 冷启动打点 `first content frame` 约一半缺失（f91f603）。

**性能**

- verify 态甩动 janky 9.66% → 5.52%（Baseline Profile、格子只重画、拦截器离开主线程、缩略图解到档位，3fbb87e）〔5-jank-fix〕；R8 optimize 后再 −3.83 点〔10-optimise〕；最终单臂 2.45%〔11-final〕。
- 冷启动首屏内容 −109 ms、启动同步 −48 ms（verify 态）〔10-optimise〕。
- 下载体积 28.7 MB → 16.5 MB（−42.8%），dex −54.5%，benchmark 装机占用 −50.3%〔10-optimise〕。
- 媒体库回调在后台只记一笔；代号不变跳过对账；日志 release 默认关、按需刷写。

**变更 / 删除**

- 删除：生物识别解锁（及 `USE_BIOMETRIC`）、「小窗播放」、图片查看器的书签按钮、旧自研查看器、诊断/基准类、`SelectionBar.kt`、`ui/MediaLoader.kt`。
- 打开历史默认关，隐藏相册里打开的不记录，旧默认历史一次性清掉。
- FileProvider 只开放 `motion/`、`clip/`、外部存储、`/storage`；数据迁移排除全部数据；移除 Media3 带进来的网络/唤醒锁权限；VIEW 去掉 BROWSABLE。
- ABI 按 buildType；NDK 27.1.12297006；原生库不压缩；jxl-coder 排除 View 体系依赖。
- Coil 内存缓存 20% → 25%。
- 发布后（2026-11-22）：签名口令轮换（证书不变，9.4）；验收用的模拟器与系统镜像已删除；新增 `docs/开发记录.md`（过程记录与证据索引）；新增 `docs/环境搭建与交接.md`（从零重建环境、原生库来源与重建、16 KB 页检查结果、模拟器重建、交接清单）与 `tools/native-ref/`（AvifViewer 原生构建/检查脚本的参考副本）；排障表补「AVD 已删除」「PATH 上的 JDK 24」「Git Bash 里 apksigner.bat 无输出」三条。
- 文档：README 与本文件按 1.4.0 代码重写；删除过时内容（旧 ADR-13「缩略图按列数请求尺寸」、1.3.0 的真机基线表、`dist/shots` 证据索引、旧 JDK/构建说明、已删除文件的代码索引）。

## 1.3.0（2026-11-21）

- 新增：双向分页游标与顶部补页；滚动条年份分界、年份胶囊、阴影与描边；查看器设置项搬入设置页；进入/退出查看器与页签转场；列数回弹；实况起播加载态。
- 优化：日期分组增量构建；移除滚动停止后的批量预热；平台 `ImageDecoder` 缩略图通道（修复 8192 AVIF 灰块）；大库跳过内存合并；文档合并为单文件。
- 修复：回顶照片消失；实况抽取失败（provider 未注册）；实况播放无反应（两个 FileProvider）；`maxSize` 低于 Paging 约束导致启动崩溃；年份提示被挤成竖排；分页 `loadSize` 被压到 120。

## 1.2.0（2026-11-21）

- 分页 400/200/预取 400；首页常驻；滚动条重写；相簿内滚动条（> 50 项）；双指 3–8 列；日期分组改 `java.time`；条目记忆化；崩溃修复（jumpThreshold）。

## 1.1.0（2026-11-21）

- 查看器/播放器替换为 AvifViewer 实现；全盘扫描开关与扫描补充页；相簿默认按文件夹；注册 VIEW/SEND。

## 1.0.0（2026-11-21）

- 首版：时间流/文件夹/相簿/音频、回收站、隐藏相册、全格式查看、视频播放、签名打包。

---

# 17. 路线图

## 下一版候选（按优先级）

1. **arm64 真机回归与基线**：原生解码路径、冷启动、甩动；硬件位图重新评估（§15.2 第 8 项）。
2. ~~安全收尾：轮换签名口令~~：2026-11-22 已完成（§9.4）；签名材料单独备份。
3. **查看器**：全分辨率按需解码、网格缩略图占位、前后张预取（§15.2 第 2、3 项）。
4. **设置项清理**：接上或删掉 `show_videos` / `newest_first`；合并两份设置 store。
5. **单元测试**：索引与分页的纯 JVM 测试（§15.2 第 10 项）。
6. **体积**：FFmpeg 裁剪；评估 libass 是否需要（要重建 aar，属产品决定）。
7. **搜索增强**：按格式（AVIF/HEIC）、是否实况/视频筛选；改为从索引搜索。
8. **实况兼容性**：三星/谷歌两代 XMP 的边界样本；iOS 导出的 HEIC + MOV。
9. **无障碍**：TalkBack 朗读顺序、滚动条可聚焦。

## 明确不做

- 云同步/账号（与「无网络权限」冲突）；
- iOS 版（需要另一套技术栈）。
