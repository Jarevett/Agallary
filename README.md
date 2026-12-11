# 画廊（Gallary / Agallary）

一个纯本地、不联网（清单里显式移除了 INTERNET）的 Android 相册，Kotlin + Jetpack Compose 原生开发。桌面显示名称：中文 **「画廊」**、英文 **「Gallary」**。当前版本 **2.4.2**（versionCode 37），全面兼容 **Android 10–17（API 29–37，100% 16KB 页对齐）**，提供 **AI 完整版（`full`，`75.25 MiB` / `78.91 MB`，16/16 `.so` `BAD: 0`，含 Apple MobileCLIP2-S2 HQ 混合量化跨模态视觉语义 18 影集分类 + 官方 PP-OCRv5 Mobile 无损 FP16 18,383 字含 `cls` 180° 翻转与透视矫正 OCR）** 与 **轻量无 AI 版（`lite`，`16.25 MiB`，14/14 `.so` `BAD: 0`，零 AI 依赖零模型零 UI）** 双构建变体；同步落地 **视频打开零闪跳（单一稳定 `SurfaceView` + 首帧黑幕帘）**、**图片查看器文字标注底部 Dock（居中红色删除）**、**设置页五大分组重构与视觉极简减负**、**媒体库列表视图支持「影集 / 我的组合」双指缩放切列**、**HDR/杜比视界/全格式视频实时 1/8 微缩帧 StackBlur 动态光学毛玻璃**、**省电模式自动关闭 HDR / 临时切换透明风格** 及 **10 国语言（701 键 × 10 = 7,010 条文案）与阿拉伯语 RTL**。

卖点两条：**能打开别人打不开的图**（AVIF / HEIC / JPEG XL / **JPEG XR** / TIFF / RAW / SVG / 动图 / 实况照片），**大库不卡**（1.2 万张的库冷启动直接从本地索引出版面，快速滚动条一拖到 2021 年）。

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

- **三页签跟手平整切换**：主页「**时间轴 ↔ 媒体库 ↔ 音频**」采用 `HorizontalPager` 1:1 实时跟手左右滑切，底部悬浮毛玻璃胶囊指示器随手势连续平滑移动；时间轴默认整合照片、视频与音频（可在设置「网格 → 时间轴显示音频」控制是否在时间轴混排音频）；时间轴网格支持 **3–12 列**（小米/iOS 相册式**单次阈值触发 + 非线性缓动动画切列**，单次双指捏合精准变 1 档、跨 `8 ↔ 9` 列锚点原位对齐，**9–12 列自动切换按月分组**与紧凑格子样式）；**媒体库**全面重构——合并统一视觉流（取消「自建媒体库 / 文件夹媒体库」分割标题），支持 **2–4 列双指丝滑切列**与列表双视图、**长按多选与合并嵌套组合（防循环嵌套）**、删除/解散/隐藏/书签/分享（≤500 项）及库内 **3–12 列 + 快速滚动条**，并内置**「已筛选 / 已归档」**分组视图
- **2.4.2 端侧 AI 升级 Apple MobileCLIP2-S2 HQ + 视频打开零闪跳 + 查看器文字 Dock 与居中删除 + 设置页重构 + 列表视图双指切列**：
  - **端侧影集分类升级 `Apple MobileCLIP2-S2 HQ`**：视觉骨干由 `MobileCLIP2-S0`（~11M）跃升为 **`Apple MobileCLIP2-S2`**（~36M，DFN-2B 预训练），采用按通道 INT8 + 离群层（`kurtosis > 35` / stem / head / depthwise）无损 FP16 混合量化（相对 136 MiB FP32 余弦相似度 **`0.999555`**），配合无裁剪完整画面 `256×256` 视野与 86 条零泄漏多原型嵌入表（`mc2_s2_prompts_v242.bin.gz`），纯 MLAS CPU EP 零崩溃；72 张高难真实场景基准较 2.4.1 全线跃升——**Precision `90.0% → 94.4%`（`+4.4 pp`，误报 `9 → 5`，`−44.4%`）**、**Recall `84.4% → 88.5%`（`+4.1 pp`，漏报 `15 → 11`，`−26.7%`）**、**Micro-F1 `87.1% → 91.4%`（`+4.3 pp`）**、**Macro-F1 `87.0% → 91.5%`（`+4.5 pp`）**，显著优于 SigLIP2-B16-224 Q4F16（Macro-F1 `84.6%`）；
  - **视频打开零闪跳（SDR & HDR10）**：`PlayerOpenPolicy` 统一常规 SDR 与 HDR/硬解 DV 第 0 帧即挂载单一稳定 `SurfaceView`（零 `TextureView → SurfaceView` 首帧切层重排，`surfaceRecreations = 0`），配合首帧 `firstFrameLatched` 黑幕/封面过渡帘、幂等 `ImmersiveMode`、纯黑查看器宿主底色及视频播放期移除无效 `window.colorMode` 切换，彻底根治点开视频时系统栏与渲染层双闪；
  - **图片查看器文字标注底部 Dock 与居中红色删除**：移除右上角顶栏删除键（仅留 `[旋转 90°, 更多 ⋮]`），底部毛玻璃 Dock 升级为图标 + 短标签（10 国语言全量翻译），「删除」以红色高亮居中放置（静态图 5 槽 `[分享, 编辑, 删除, 书签, 详情]`、动图 5 槽 `[分享, 播放, 删除, 书签, 详情]`、实况 6 槽 `[分享, 编辑, 删除, 动图, 书签, 详情]`）；
  - **设置页五大分组重构与视觉极简减负**：重组为直观 5 组卡片（**外观 / 浏览与播放 / 媒体库与整理 / 缓存与智能分析（Lite：缩略图与缓存）/ 关于与诊断**），移除自明开关与操作项的冗余说明副文，仅保留真实动态状态（实时缓存体积与项数、`较占内存` 提醒、离线版本副标）；
  - **媒体库列表视图支持「影集 / 我的组合」双指缩放切列**：放开列表视图下 `LibraryPinchPolicy` 双指捏合切列，上方「影集」与「我的组合」卡片流在列表视图同样支持 2–4 列实时双指缩放，下方文件夹行保持整行列表样式（`GridItemSpan(maxLineSpan)`）；
  - **双正式包体积与全绿验证**：Full AI 版 **`75.25 MiB`（`78.91 MB` ≪ 100 MB 红线，16/16 `.so` 16KB `BAD: 0`，v2 签名，0 网络权限）**；Lite 无 AI 版 **`16.25 MiB`（`17.04 MB`，0 AI/ORT，14/14 `.so` 16KB `BAD: 0`，v2 签名，0 网络权限）**。
- **2.4.1 端侧 AI 跨模态与 OCR 质变大升级 + 同窗毛玻璃分类弹窗 + HDR/杜比视界视频实时光学毛玻璃**：
  - **跨模态视觉语义「影集」分类质变升级（Apple MobileCLIP2-S0 无损 FP16 + 77 原型嵌入表 + 语义门控 UltraFace）**：彻底淘汰 ImageNet-1k 单标签模型，升级为 **Apple MobileCLIP2-S0** 视觉编码器（`256×256` RGB，无损 FP16 余弦相似度 `0.999996`）+ 离线预计算 18 大影集 × 77 条视觉多原型浮点 16 嵌入表（`ACLP`）+ 自适应 Z-Score 双门控多标签打分；优先直读 `thumbs_v3` **512px 清晰档**（绝不降级 96px 糊图）；`UltraFace` 升级为受语义门控辅助确认，彻底根治拉面/宠物/油画误报人像；Android 14 模拟器 23 张覆盖全 18 类的真实多场景照片实测 **23/23（100.0%）精准、0/23 人像误报**；
  - **高精度全场景离线 OCR 质变升级（官方 PP-OCRv5 Mobile 无损 FP16 + `cls` 180° 方向分类 + `MinAreaRect` 透视矫正）**：放弃有损 INT8，升级官方 **PP-OCRv5 Mobile** 无损 FP16 `det`（长边 1280px）+ **`ppocr_cls` 180° 方向分类器** + `rec`（48px 高 × 最高 1600px 动态宽，内置 **18,383 简繁英日符号词表**）；`OcrPostProcess` 落地纯 Kotlin Andrew 凸包 + 最小外接旋转矩形（`MinAreaRect`）+ 面积周长比 `unclip(1.55)` + 双线性透视拉直（`warpQuadToArgb`）+ 整页倒置自动反转行序；Android 14 模拟器实测 **12° 倾斜简繁英订单图 4/4 行 100% 逐字零错**、**180° 倒置文档 8.5s 自动翻转 100% 精准**、**10 行暗色密排小字 10/10 行 342 字精准识别**、**HDR10 AVIF / HEIC 均精准检出 7 块 130+ 字**；
  - **图片详细信息修改分类同窗光学毛玻璃（`MetadataSheet.kt`）**：将 `AiTagsEditOverlay` 重构为 `MetadataSheet` 同窗口全屏叠加层 + `BackHandler`，弹窗开启时按需激活 `.glassSource(sheetHazeState)` + 10dp 平滑背景柔焦，弹窗卡片直采同窗 `sheetHazeState` 实现真实通透光学毛玻璃（兼容毛玻璃/透明/纯色与省电模式）；
  - **HDR / 杜比视界 / 全格式视频实时动态光学毛玻璃（`PlayerScreen.kt` + `VideoSurfaceContainer.kt` + `DolbyVisionTextureView.kt`）**：控件或菜单显示期间异步以 ~12.5fps 抓取 1/8 微缩视频帧（`SurfaceView` 走异步 GPU `PixelCopy`，`TextureView`/DV5 走微缩 `getBitmap`），后台纯 Kotlin 2-Pass StackBlur（`<0.4ms`）后**仅在各控件自身 `clip(shape)` 内按屏幕绝对坐标精确裁切贴底**（顶栏/底栏/锁屏圆钮/更多与倍速下拉菜单均真实透出流动彩色视频模糊），裸露视频区 100% 零遮挡、零抽动、不破坏 HDR 高亮激发，控件隐藏与暂停态零闲置开销；
  - **双正式包体积与全绿验证**：Full AI 版 **`63.35 MiB`（`66.42 MB` ≪ 100 MB 红线，16/16 `.so` 16KB `BAD: 0`，v2 签名，0 网络权限）**；Lite 无 AI 版 **`16.25 MiB`（`17.04 MB`，0 AI/ORT，14/14 `.so` 16KB `BAD: 0`，v2 签名，0 网络权限）**。
- **2.4.0 双版本构建（AI 完整版 ≤50MB / 轻量无 AI 版）+ 纯本地端侧 AI（OCR 与智能「影集」）+ 省电模式联动 + 音视频/编辑器/搜索/预生成全面升级**：
  - **双 Product Flavor 构建（`edition` 维度：`full` / `lite`）**：`full` 完整版引入 MIT 协议 `onnxruntime-android:1.21.1`（16KB 对齐，零 Play Services、零网络权限）+ 6.36 MiB 离线压缩模型（`PP-OCRv4 det/rec + 6625 字中英词表`、`MobileNetV4` 场景分类、`UltraFace-RFB-320` 人脸检测），首次使用流式原子解压至 `noBackupFilesDir/ai_models/v240/`（兼容 AGP 自动剥离 `.gz` 资产），正式签名包仅 **`39.99 MiB`（`41.93 MB`，16/16 `.so` `BAD: 0`）**；`lite` 轻量版编译期零 AI 依赖、零模型资产且通过 `BuildConfig.ENABLE_AI` 100% 隐藏全部 AI 入口，正式签名包仅 **`16.18 MiB`（14/14 `.so` `BAD: 0`）**；
  - **纯本地端侧 AI（文字识别 OCR + 一键分析图片与智能「影集」多标签分类）**：图片查看器溢出菜单新增「文字识别 (OCR)」（覆盖 JPG/WebP/AVIF/HEIC/HDR/动图当前帧/实况静态帧，支持自由框选与一键复制全部，Android 14 模拟器实测 4 行中英文 66 字精准识别）；设置页新增「一键分析图片」（优先复用 `thumbs_v3` 缩略图流式推理防 OOM，分析结果落本地数据库，支持多标签如文档/动物/艺术/人像/风景等并在媒体库自动生成「影集」分组；未分析及「清除分析数据」后彻底隐藏「影集」且绝不触碰原图）；照片详细信息页展示 AI 影集标签并支持**长按手动增删分类标签**；
  - **系统省电模式联动与细节交互精修**：设置「外观」与「查看器」分别新增「省电模式自动关闭毛玻璃」（临时切为透明风格）与「省电模式自动关闭 HDR」（退出省电自动恢复，不覆盖用户原偏好）；移除设置页「每行显示」并升级为**按视图（时间轴、各文件夹/组合、媒体库）独立记忆双指缩放列数**；媒体库长按多选顶栏由「全选」改为「多选」范围连选，文件夹/组合详情多选 Dock 补齐「书签」按钮；搜索升级**全中文本地化日期选择器（零英文 `Select date`/`Entered date`）**并支持 **`&` / `＆` 多条件交集检索**（如 `星期五`、`星期五&人像`、`2025&风景&jpg`）；
  - **查看器/播放器/音频与图片编辑器深度打磨**：图片查看器底部 Dock 尺寸对齐主页并固定 4 槽（静态图）或 5 槽（动图/实况），溢出菜单补齐「用其它方式打开」；视频播放器移出「旋转 90°」、顶栏新增一键「删除」图标并保持 HDR/DV `SurfaceView` 上层光学毛玻璃清晰可见；音频播放器默认后台/息屏继续播放（`VideoBackgroundService` 落地 `FgsLifecycleGate` 状态机彻底根治 Android 14 快速切歌/回前台 FGS 竞态崩溃）、实时显示真实格式徽标（`FLAC` / `WAV · PCM 16-bit` / `OGG · Vorbis` / `MP3`）并居中长标题；图片编辑器补全 HEIC/HEIF/AVIF/HDR/实况照片加载、全格式 EXIF 解析、HDR/实况保存损益提醒、**全分辨率 AVIF（单帧 `clap` + 网格 `grid`）编码导出**，默认 **JPEG 95%**、格式胶囊居中、移除自定义分辨率与「AV1 就绪」冗余副文，支持「源目录 / Gallary / 覆盖原图」与「保留原时间 / 当前时间」；
  - **一键生成全部缩略图提速与 100% 精准跳过**：`ThumbPrebuilder` 切回前台常规优先级 `THREAD_PRIORITY_DEFAULT`、移除 55% CPU 节流、扩至 8 核并发；`ThumbPyrStore` 补齐 `V3KeyIndex` 卷名/本地路径双向别名与 `prevLen` 写入修复，`DiskIo` 扩容至 2048 队列无界防丢写并新增 `awaitDiskWrites`，Android 14 模拟器实测重复运行对已生成缩略图 **`generated=0 skipped=97`（100% 有效命中跳过）**。
- **2.3.0 全功能内置图片编辑器 + 零转圈看图 & JPG 极限提速 + 时间轴零空白与 8–10 万+ 大库缩略图持久存储 + 媒体库全面重构**：
  - **内置专业图片编辑器（`com.agallary.editor.*`，对齐软件三态光学毛玻璃美学与 10 国语言/RTL）**：查看器底部栏一键进入编辑，覆盖 **11 大非破坏性工具组**（色彩 11 项精调 + 自动色阶/自动对比度、RGB/R/G/B 单调三次样条曲线 + 实时直方图、色阶输入输出 + 实时直方图、10 套滤镜预设 + 9 种空间/艺术特效、裁剪/拉直/90° 旋转/镜像、4 角 `setPolyToPoly` 透视校正、锁定纵横比调整尺寸、画笔/橡皮/仿制图章/局部马赛克与模糊、文字/6 种形状/图片水印可拖拽旋转缩放叠加层、纯色/圆角/拍立得/胶片边框、EXIF 保留/清空/编辑与去 GPS），支持 40 步 Undo/Redo、长按原图对比、双指 1×–8× 缩放、零依赖 16KB 安全 **AVIF（`MediaCodec video/av01` + 纯 Kotlin ISO BMFF 封装，通过 `AvifProbe`/`AvifItemExtractor` 验证）/ JPEG / PNG / WebP** 导出与安全防错配覆盖原图；
  - **查看器零转圈模糊→清晰过渡 + JPG / UltraHDR 极限加速**：彻底移除大图打开时的居中转圈 loading 与「正在解码，请等待」遮罩，首帧即用缩略图柔和模糊占位并在主图就绪后丝滑过渡至高清原图；`FastImageDecoder` 新增零分配 64KB JPEG 头部扫描（直取宽高/EXIF 方向/MPF-XMP UltraHDR 信号），标准 SDR JPG 绕开 `ImageDecoder` 直走原生 `BitmapFactory`（`inTempStorage` + `libjpeg-turbo` DCT 降采样，跳过 16 字节 `RGBA_F16` 与冗余 `ExifInterface`），放大 `>1.35×` 自动接管 `BitmapRegionDecoder` 瓦片且相邻 `±1` 静态图低优预热 0ms 滑切；
  - **时间轴零空白自愈 + 三档金字塔预生成 + 彻底修复 8–10 万+ 照片库 1.67GB 存储截断**：修复 `AgallaryApp.onTrimMemory` 将息屏 `TRIM_MEMORY_UI_HIDDEN(20)` 误判为 `RUNNING_CRITICAL(15)` 清空内存缓存的根因；`GridThumbBatchLoader` 落地在飞请求合并（In-Flight Coalescing）、绘制期缺失自愈泵、瞬时失败 45s TTL 及 `ON_RESUME`/查看器退出主动刷新（息屏/亮屏与切回时间轴零空白格）；预生成缩略图升级为 **3 档精简金字塔（`512 / 256 / 96`）** + `thumbs_v3` / `thumbs_v2` 全 6 档无锁查重跳过 + 内存缓存直落盘 + 闭环 `PrebuildCpuPacer` 防发烫；**彻底根治 8 万+ 照片库仅存 ~15,951 项 / 1.67 GB 的 4 重根因**——`ThumbPyrStore.computeMaxBytes(avail, existing)` 统一计算「剩余空间 + 已占空间」可分配池消除重启收缩棘轮，最高允许 75%（硬上限升至 **32 GiB**，保留 ≥1 GiB 系统余量，全程防 32/64 位整型溢出），预生成期间加会话锁严禁边写边淘汰与误删并发 `.tmp`，真磁盘空间不足（`<512 MiB` 或 `ENOSPC`）安全中止并 100% 保留已生成成果；
  - **媒体库全面交互升级**：合并「自建媒体库」与「文件夹媒体库」为统一媒体库网格/列表视图（支持 2–4 列双指切列、书签卡片置顶、顶部「全选 / 反选」与长按多选），新增**自定义嵌套组合（`AlbumStore` 子相簿与子文件夹树 + BFS 防循环嵌套守卫）**、多选删除媒体/解散自建库/隐藏/书签/分享（≤500 项）与单库重命名；媒体库详情页全面对齐时间轴体验（**3–12 列**双指平滑切列 + 快速滚动条 + 嵌套子库顶部入口区）。
- **全局快速范围多选**：在**时间轴、媒体库（文件夹/自建/书签）、音频、最近删除、隐藏媒体**及搜索的多选模式下，顶栏「全选」左侧提供「**多选**」范围连选按钮——激活后点击另一张即可一次性选中两张及中间全部媒体（时间轴支持跨未加载页的万级索引区间直查）
- **持久时间流索引与全局排除文件夹**：`timeline_index.db`（`SCHEMA = 3`，含 `excluded` 列）存全部时间流（含照片、视频、音频及全盘扫描补充项）和按天直方图（9–12 列内存中 O(days) 聚合按月直方图）；冷启动直接从索引出版面，后台按 generation 增量同步；设置页「排除文件夹」全局实时生效（同时过滤 MediaStore 与全盘扫描，覆盖时间轴、媒体库、音频页与搜索，增删立即生效无需重启）
- **2.2.6 放大态毛玻璃保持、真高像素 RAW/DNG 全解、安卓真机 HDR 激发修复与一键清空缩略图**：
  - **图片放大时毛玻璃材质不丢失**：移除 `ViewerScreen` 大图瓦片缩放期卸载 `HazeSource` 的 `tiledTransforming` 断连并门控 `ZoomableImage` 无条件中间 `graphicsLayer`，新增 `LocalGlassHeavySource` 在手势期平滑降采样 `inputScale=0.20f`（告别纯色退化与低端机 `0.14f` 马赛克），`ZoomableImage` 延续 `transforming` 至双击/回弹/惯性动画结束，零新增离屏层且不压扁 HDR；
  - **高像素 RAW / DNG 真全分辨率解码（零 OOM）**：`RawStreamDecoder` 新增 O(1) TIFF SubIFD 传感器尺寸探测（优先 `DefaultCropSize 0xC620`），首帧提至 `2560px`、`fullResolution` 解除 `3200px` 截断、放大升格阈值提前至 `>1.35×`（并修复 `ViewerScreen` 放大升格 `LaunchedEffect` 协程自杀 Bug）；重编 16KB 对齐 `librawjni.so`（解除 `half_size=1` 硬编码、修复二次减半 `-4` 失败、补齐 `-lz -Wl,--no-undefined` 链接 `libz.so`）并新增 `nativeDecodeToBitmap` 在 C++ 原生堆直写 `ARGB_8888` 彻底消除 Java 堆双份大数组 OOM（实测 12MP DNG 升格 `4096×3072`、Sony ARW 经 LibRaw 全解 `4920×3276`）；
  - **打破安卓真机 HDR 高亮度激发死锁 + PNG `cICP` HDR 支持**：重构 `DisplayHdrCapability` 拆分面板能力 `canRenderTrueHdr` 与实时观测 `hdrSdrRatio`（API 36+ 用 `display.highestHdrSdrRatio > 1.08f`，API 34–35 不再用空闲必为 `1.0f` 的 `display.hdrSdrRatio` 否决真 HDR OLED，同时保留假 HDR LCD 拦截），`AvViewerHost.ViewerHdrWindowEffect` 单一权威写 `colorMode`/`desiredHdrHeadroom` 消除同帧闪切，真 HDR 态跳过 8-bit SDR 瓦片覆盖，新增 PNG `cICP`（PQ/HLG）HDR 识别并保持 10-bit SDR AVIF 零误报；
  - **设置页新增「清空所有缩略图」**：在设置「缩略图与缓存」卡片实时展示 `noBackupFilesDir/thumbs_v3` + `thumbs_v2` 缓存大小与项数，提供红色危险二次确认弹窗（明示绝不删除原图/视频），执行 ≤1ms 原子重命名清空 + Coil `diskCache.clear()` + 内存状态重置 + `cacheEpoch++`，返回时间轴自动无空白重建（实测 152ms 释放 118 项，回画廊自动重建零空白）。
- **2.2.5 普通 12MP / 50MP SDR AVIF（8-bit & 10-bit）全栈零损深度加速与 10-bit SDR 纠偏**：
  - **原生 ARM64 NEON SIMD + Q14 零浮点整数 YUV→RGBA/RGB565**：`hdrjni.cpp` 为 `arm64-v8a` 实现手写 Q13 精确 8 像素 NEON 向量核（`smlal`/`smlal2`/`sqxtun`/`zip1`/`st4` 覆盖 8-bit & 10-bit 4:2:0/4:2:2/4:4:4，含有限范围黑电平与白电平双端钳位，全矩阵误差 `≤1/255`）与 Q14 零浮点整数 LUT（同步提速 50MP 缩图、旋转图、Grid 与 512px 缩略图）；新增 `nativeDecodeAvifGridTiles`（`AvifTiledRegionDecoder` 底图改走原生 8 核持久化 `Dav1dContext`，零中间位图）与 `nativeCopyRgbaBandToBitmap`（`GlFrameReader` 预乘 RGBA 零交换直拷 Bitmap，消除 12MB `IntArray` 与 `setPixels` 循环）；
  - **修复普通 10-bit SDR AVIF 四重误判**：`AvifDecoder` 将 8 字节 `wantHdrF16` 严格限定为真 HDR 源（普通 10-bit SDR 恢复 100% 分辨率预算并放行硬件 `ImageDecoder` `RGBA_1010102`、消除误标 BT.2390），`HdrSyncProbe` 移除 `bitDepth >= 10` 误判（消除普通 10-bit SDR 顶栏假 `HDR` 徽标与误切 `COLOR_MODE_HDR`）；`NativePolicy` 补齐无硬解机型 `declaredMaxEdge` 守卫（首次开 50MP 免浪费 1s 试探）；
  - **50MP 普通 AVIF 屏幕首帧 32-bit `ARGB_8888` + 查看器零冗余 I/O 与滑页预热**：>20MP 普通单帧 AVIF 首帧按屏幕分辨率（如 `3200×2400`）输出无色带 32-bit `ARGB_8888`（告别旧版 `RGB_565` 色带，显存/上传减半，放大由 50MP 磁盘切块无缝接管，单帧切片 4 核并行）；`UriIo.read` 支持本地文件直读零 Binder IPC，`ViewerScreen` 裁剪 3 次冗余探测、将 `MotionPhoto.detect` 移至首帧上屏后、为 Pager 活跃页加 `ActiveLoadCoordinator` 独享 8 核门控，并新增 **AVIF ±1 相邻低优先级预热**（主用 12MP/50MP AVIF 左右滑页 `0ms` 命中缓存）。
- **2.2.4 AVIF / HDR AVIF / 50MP 超大 HDR AVIF 解码速度极限提升（17×–19×）**：
  - `hdr_tonemap.h` 新增零 `powf()`/`expf()` 预计算 **`FastHdrToSdrLut`**（4096 项 EOTF + 4096 项 BT.2390 + 静态 sRGB OETF 查表，同时加速 AVIF / JXL / JXR）与静态 `unitFloatToHalfLut()`（零位运算 `fp16` 查表）；
  - `hdrjni.cpp` 落地轻量零 STL `pthread` **8 核行条带并行转换**、1D 预计算 `YuvRgbLuts`（零每像素乘除）、解锁 `libdav1d` 至最高 **8 线程**、零拷贝 OBU 切片（消除单帧 2–20MB 二次数组拷贝与容器重解析）、**原地融合 `irot`/`imir` 旋转镜像**（消灭 50MP 竖图二次 65–80MB 位图拷贝）以及全新 **原生多线程并行 Grid 解码器 `nativeDecodeAvifGrid`**（每线程复用单一 `Dav1dContext`，零中间位图，首次支持 50MP Grid HDR 直出 16-bit `RGBA_F16`）；同机实测 50MP 10-bit PQ HDR AVIF 解码由 `12,895ms` 降至 **`741ms`（17.4×，−94.3%）**，12.6MP HDR AVIF 由 `9,236ms` 降至 **`486ms`（19.0×，−94.7%）**。
- **2.2.3 修复高亮度饱和 HDR AVIF/HEIC/JXL/JXR 高光偏白漂白与缩略图色差**：
  - 将共享 C++ `hdr_tonemap.h`（驱动 AVIF `libhdrjni` / JXL `libjxljni` / JXR `libjxrjni`）与 Kotlin 镜像 `HdrToneMapper`（含 `FastSdrLut`，驱动 HEIC）升级为 **目标色域 MaxRGB ITU-R BT.2390 Hermite EETF + 负色域亮度保持软压缩**，移除旧版 `yOut > 0.80` 强制向灰漂白及等亮度 `maxC > 1.0` 灰点压色（根治 350–500 nit 高饱和亮黄/亮红区域发白、发粉偏色）；修复 `hdrjni.cpp` YCbCr→G 通道未截断求解精度；并在 `Thumbnails.kt` 对 HDR AVIF 缩略图跳过 `ImageDecoder(MEMORY_POLICY_LOW_RAM)`，确保全尺寸与缩略图色彩一致准确。
- **2.2.2 根治升级丢失缩略图并将缩略图迁至受保护持久目录**：
  - 移除 `2.2.1` 误加的一次性缓存目录轮转；将 `thumbs_v3`（金字塔缩略图）与 `thumbs_v2`（Coil 磁盘缓存）从易被系统/厂商清理器与升级清空的 `cacheDir` 永久迁至 **`noBackupFilesDir`**，升级时 `<1ms` 无损原子迁移旧目录（绝不清空任何有效缩略图），覆盖安装与冷重开均零丢失。
- **2.2.1 修复仅含 ICC (`colr(prof)`) 无 `nclx` 的 AVIF 解码与缩略图发绿**：
  - `AvifProbe` 修正 `ColorInfo` 缺省值为 CICP `2`（Unspecified）并新增 `hasNclx` 标识，根治含 ICC 无 `nclx` 时 `matrix` 默认 `0` 被 `hdrjni` 误判为 `MC_IDENTITY`（GBR 平面）导致的整图/缩略图发绿；`hdrjni.cpp` 新增 AV1 Sequence Header OBU `color_config()` 权威解析、非 `4:4:4` 禁用 Identity 守卫与 `MC_YCGCO (8)` 支持，并增补升级一次性缩略图缓存轮转以自动替换历史发绿缩略图。
- **2.2.0 全格式视频旋转双层动画、非 HDR/LCD 自适应 BT.2390 色调映射、原生 JPEG XR 与全格式「打开方式」**：
  - **全格式视频旋转丝滑动画**：全覆盖普通 SDR（`TextureView`）、HDR/硬解 DV（`SurfaceView`）与着色器杜比视界 Profile 5（`DolbyVisionTextureView`）且 100% 保持 1.7.0「非旋转态零抽动」；整机横竖屏切为 `ROTATION_ANIMATION_ROTATE` + `captureFrameSnapshot()`（`PixelCopy`/`getBitmap`）320ms `Motion.smooth` 旋转弧过渡；新增 60/120fps 画面内 90° 平滑旋转（手机更多菜单「旋转 90°」+ 大屏 `sw>=600dp` 底栏常驻，支持暂停/播完态实时 `invalidate()` 刷新，全部旋转文案完成 10 国语言本地化并修复横屏后 `LocaleHelper` 固化 `Configuration` 问题）。
  - **非 HDR / LCD 屏幕 HDR 照片过暗与关 HDR 发灰彻底根治**：新增 `DisplayHdrCapability` 实时探测屏幕 HDR 能力（`display.isHdr` + API 34+ `hdrSdrRatio > 1.08f` + 广色域），仅在真 HDR 屏且用户开启 HDR 时启用 `COLOR_MODE_HDR` / `desiredHdrHeadroom = 0f`（彻底消灭 LCD 屏被 SurfaceFlinger 压暗 50–75%）；共享 C++ `hdr_tonemap.h` 与 Kotlin LUT 镜像 `HdrToneMapper.FastSdrLut`（提速 5.8×，HEIC HDR 940ms）实现 **ITU-R BT.2390 亮度保持 Hermite EETF（203 nits 基准）+ BT.2100 HLG OOTF + BT.2020→P3/sRGB 色域映射**，UltraHDR 在非 HDR 态安全剥离增益图保留相机精调 SDR 基图，全格式在 LCD 屏开/关 HDR 均通透明亮、零 `#BBBBBB` 发灰。
  - **全面原生支持 JPEG XR（`.jxr` / `.wdp` / `.hdp`）**：基于 BSD-2-Clause `jxrlib` 自建纯解码器 16KB 对齐 `libjxrjni.so`（`arm64-v8a` 仅 `402.6 KiB`，零 `libc++_shared.so`），完整覆盖 8-bit SDR（含透明通道/CMYK/灰度）、16-bit 整数与 **Windows/Xbox/NVIDIA HDR 截图 scRGB Half/Float32/RGBE/10-bit**（真 HDR 屏直出 `RGBA_F16 LINEAR_EXTENDED_SRGB`，非 HDR 屏走 BT.2390），并打通时间轴索引、全盘扫描、缩略图、IFD 方向自动旋转与 EXIF 元数据（6/6 真实微软 WIC 样张实测全通）。
  - **全格式系统「打开方式」精准注册与 3 层外部 Intent 路由**：`AndroidManifest.xml` 补齐 5 组 Intent Filter（覆盖标准媒体、非媒体前缀容器 MIME 如 `application/x-matroska`/`application/ogg`/`application/mxf`/`application/x-flac`/`application/vnd.rn-realmedia*` 及全套白名单扩展名 `.jxr/.wdp/.hdp/.jxl/.avif/.hif`/全系 RAW/小众视频与无损音频），严格零劫持 `.pdf/.zip/.apk/.txt/.docx`；`GalleryViewModel.itemForUri` 升级 IO 线程 3 层分派（扩展魔数 `MediaSniffer` → 统一白名单 `MediaExtensions` → MIME 兜底），彻底解决外部以 `application/octet-stream` 打开 `.mkv`/`.jxr`/音频时误进看图页报错。
- **2.1.0 电影级音频全识别与软解、360° 球面全景照片、10 国语言与阿拉伯语 RTL**：
  - **电影音频彻底告别 `unknown` + 内嵌 FFmpeg 音频软解**：在 `MediaProbe` 新增 MP4 `moov/stsd` FourCC（含 `dec3` JOC Atmos）与 MKV EBML `CodecID` 深度探测，叠加 `PlayerScreen` 实时 `onTracksChanged` 回填与统一 `MediaCapability.codecLabel`；重编 16KB `-Os` FFmpeg 并补齐 `nextlib` 映射，内置 **AC-3 / E-AC-3 / Atmos / TrueHD / MLP / DTS / DTS-HD / DTS:X / ALAC / FLAC / Opus / Vorbis / MP1 / MP2 / MP3 / AAC / PCM (含 Blu-ray/DVD PCM) / WMA Pro / WMA Lossless** 全套电影音轨软解（6/6 真实电影音轨 AC-3/E-AC-3/DTS/TrueHD/MP2/ALAC 模拟器实测全通，`ffmpegLavc63.1.101-eac3` 实证）。
  - **360° 球面全景照片查看（`PanoramaProbe` + `Panorama360View`）**：流式 128KB 解析 Google Photo Sphere GPano XMP（属性与子元素双语法）+ OEM EXIF 与 2:1 手动切换；零依赖 OpenGL ES 2.0 球面渲染支持 360° 拖转惯性、双指 FOV（`35°–110°`）缩放、双击复位、可选陀螺仪体感（随屏幕旋转重映射）与 `RENDERMODE_WHEN_DIRTY` 静置省电；顶栏可点击 `360°`/`陀螺仪` 玻璃胶囊，`MetadataSheet` 展示投影/初始视角/拼接软件（4K 与 8K 实测全通）。
  - **10 国语言自由切换与阿拉伯语 RTL 完整适配**：设置「外观 → 语言」提供毛玻璃语言选择器，支持「跟随系统」及 **简体中文 / English / Français / Русский / Español / العربية / Deutsch / 日本語 / 한국어 / Português** 10 种原生语言（`strings.xml` 287 键 + `strings_media.xml` 164 键共 **4,510 条**本地化文案），`AppIcons.ArrowBack` 自动镜像、阿拉伯语 RTL 布局/滚动条/胶囊/菜单全量镜像，时间轴日期头与图片详情元数据全量随语言动态切换（英/日/德/阿/中实测零中文残留）。
- **2.0.0 极致瘦身、全栈 16KB 对齐、Android 10–17 兼容与全新 Baseline Profile**：
  - **体积突破 `<15 MiB`（较 1.7.3 直降 57.3%）**：移除 `avif-coder`（−8.97 MiB）、4KB 对齐 `jxl-coder`（−4.70 MiB + 彻底告别 `libc++_shared.so`）、`libass.so`（−2.58 MiB）、`mil.nga:tiff`、`media3-ui`（改用自研轻量 `VideoSurfaceContainer` + Compose 字幕）、`material-icons-extended`（收敛至 `@Immutable AppIcons`）、`androidx.recyclerview` 与 `OkHttp`（升级纯离线 **Coil 3.0.4**）；自建 16KB 对齐 `libjxljni.so`（v0.11.1 纯解码器 1.22 MiB）、`libhdrjni.so`+`libdav1d.so` 直通解码器、`-Os` 精简 FFmpeg `n9.0.1` 与 `-Oz` 重编 `librawjni.so`（修复 `com_agallary` JNI 前缀并 −170KB）；正式包 13 个 `arm64-v8a` `.so` 总计仅 `9.57 MiB`（`check_16kb.py` **BAD 0/13**），启用 `R8 fullMode` + `-repackageclasses ''`。
  - **全新 2.0 性能与 Compose 稳定性飞跃**：重采 **31,891 条** 2.0 Baseline Profile（覆盖 `coil3.*`/`TimelineMediaRow`/`ThumbPyrStore`/`AppIcons`/`VideoSurfaceContainer`/`RawStreamDecoder`），命名 Composable 不稳定参数由 `61/133` 降至 `14/133`（数据类 **0 unstable**），新增 `ThumbPyrStore` 线程局部零 LOS 读缓冲与 `failedVideoUris` 坏视频缩略图负缓存；低端 2 核模拟器 `speed-profile` 较 1.7.3 全面跃升：冷启动 **`1052→680ms（−35.4%）`**、时间轴滚动 **`13.53%→6.26%（−53.7%）`**、Tab/设置 **`16.60%→12.19%（p95 −43.5%）`**、查看器滑图 **`9.30%→7.57%（0 missed vsync）`**、RAW 翻页 **`10.58%→7.37%（p99 −47.5%）`**、RAW 快滑 **`5.30%→4.33%（PSS 173.8 MB）`**。
  - **Android 10–17（API 29–37）全版本适配（`targetSdk = 35` 不变）**：API 35+ 边到边状态/导航栏守卫、API 30+ `WindowManager.currentWindowMetrics`、API 36+ 大屏/折叠屏（`sw>=600dp`）自适应宽屏居中布局与方向请求守卫、移除隐藏 `SystemProperties` 反射、100% 16KB 页对齐原生库。
- **高性能整行单 Canvas 网格、16 GB 无锁金字塔缩略图存储与统一诊断日志**：时间轴 `TimelineGrid` 采用 `PackedTimelineLayout` + **整行单 Canvas 批量绘制（`TimelineMediaRow`）**，12 列下子组合数直降 12 倍（312 → ~26），并在删除条目后以 **`TimelineDeleteTransitionOverlay`** 平滑补位（420ms 非线性淡出缩放 + 跨行位移插值，无硬切）；采用无锁 256 分桶单文件金字塔存储 **`ThumbPyrStore`（`cacheDir/thumbs_v3/<hh>/<sha256>.pyr`）**（动态上限 **16 GB**，6 档单文件零全局锁写盘、inode 直降 12×、O(1) 无锁局部直读）；设置页**「一键生成全部缩略图」**采用 **128KB 头部魔数优先分流 + 零二次 `open()` 直交多核无锁 `libdav1d`**，彻底阻断伪装 `.jpg` AVIF 误踩系统 `HeifDecoderImpl` 4s/8s 超时坑；设置页将两处日志入口合并为单一**「诊断与日志」**卡片（统一「调试日志」开关与「导出运行日志」一键**保存/分享**，合并 `prebuild_diag.log` 与 `agallary.log`）
- **快速滚动条**：默认及手指滑动照片时仅留拇指滑块，全应用滚动条上下各缩进 10%（居中 80% 区域，贴合大 R 角屏幕不误触），触屏拖动滑块时平滑展开轨道与**真实光学毛玻璃年月气泡**（无红色年份分割横线），拖到底立刻跳读至最早年份
- **2 亿像素与高像素 AVIF 区域切块查看器/播放器**（移植并深度重构自 AvifViewer）：
  - **仅超大像素启用金字塔切块解码（`TileDecoder`）**：统一阈值 **`>24 MP` 或单边 `>6000 px`**（常规及 12MP 照片不触发切块，避免无谓开销并与 JPG 实况照片检测彻底解耦）；超阈值静态 JPEG / PNG / WebP / HEIC 走流式 `ParcelFileDescriptor` + `BitmapRegionDecoder`，**AVIF** 通过自研 **`AvifTiledRegionDecoder`** 流式解析 ISO BMFF `grid` 容器并复用单个 AV1 `MediaCodec`（软解回退 `avif-coder`）实现零整图解码的随机单块读取（最高 32× 零接缝放大、切块缓存低内存 `16 MB` / 标准 `36 MB` 零 OOM）。
  - **清爽查看器界面与全屏默认「详细信息」**：图片查看器左上角仅按需显示 **`HDR`** 与可点击 **`动图`** 玻璃胶囊（点击「动图」切换动图/实况的实时帧率与码率 HUD，移除三点菜单对应开关与旧硬件/软件/切块解码徽标）；右上角三点菜单移除「解码速度」并修复首次展开动画；1.7.0 将照片 `MetadataSheet` 与视频/音频 `MediaInfoSheet` 统一升级为**默认全屏毛玻璃详情页**（横竖屏自适应安全边距 + 顶右关闭按钮），汇集准确格式、解码方式/耗时/说明、EXIF **「焦段」** 与 **「实况协议」**（去除冗余「显示分辨率」「位置来源」）。
  - **1:1 跟手滑切、丝滑旋转、真全机横屏、DV/HDR 零抽动、锁屏自动沉浸、后台/息屏续播与全格式断点**：基于 `HorizontalPager` 实现 iOS/小米相册级 1:1 跟手平整切换，并支持下滑橡皮筋阻尼退出查看器、平滑惯性缩放与 90° 连续拟合旋转动画；HDR 照片第 0 帧即预激活 `COLOR_MODE_HDR` 并同步加载消除 SDR→HDR 闪烁；彻底消除杜比视界/HDR 视频点击控件时画面抽动（实测 `0.0` RGB 像素差）；1.7.3 在设置「查看器」新增**「视频后台与息屏继续播放」**开关（默认关闭，开启后通过 `VideoBackgroundService` `mediaPlayback` 前台服务 + `C.WAKE_MODE_LOCAL` + 离屏表面平滑解绑/重绑，支持 H.264 MP4 / HEVC MKV / 杜比视界 Profile 5 等全视频管线在切回桌面与息屏期间持续播放并切回瞬复画面，返回退出即刻停止释放）；同时保留视频锁屏自动沉浸、真全机横屏旋转（含横屏倍速向上展开与杜比视界 `0°/90°` 修复）、播放期间 `FLAG_KEEP_SCREEN_ON` 防熄屏、全视频格式精准断点续播与精简编码徽标。
- **7 大品牌单文件实况照片全兼容 + 全格式动图、真 HDR 与多品牌 RAW**：
  - **7 品牌单文件实况照片解耦引擎（1.7.0–1.7.1 真机野图加固）**：内置严格解耦的 8 路独立策略管线（`av/media/motion/`），全面兼容 **Google Pixel**（V1 `MicroVideoOffset` / V2 `Container:Directory` 含大 EOI 间隙、64-bit `mdat` 与 UltraHDR GainMap / HEIC `mpvd`）、**OPPO / 一加**（ColorOS 15 `jxrs` 与 ColorOS 16 双流 3840×3360 OLive V2 / ProXDR UltraHDR / HEIC，严格按 `OpCamera:` 隔离一加 GCam）、**vivo**（OriginOS `VCamera:` 单文件 + 裁切最大 16KB 尾部 `vivoMediaExtInfo`/`cameralbum!` `uuid` / 4K HEVC / HEIC）、**三星**（旧版无 XMP SEFT `0x0A30` / One UI 5–7 `mpv2`/`mpv3` 自动跳过 `AutoPlay` 副流 / `.heif` / Smart-Switch 迁移 Apple HEIC）、**小米**（MIUI / HyperOS 双重 SEF+V2 含 AV1、UltraHDR 混合与 **8K 7680×4320 HEVC**，严格防耦合不误判三星）、**华为**（HarmonyOS `LIVE_` 20B/40B/60B/80B + ±64B `ftyp` 偏移校准与 HEIC `'free'` 盒）与 **荣耀**（MagicOS `v2_f` + `HiHonor_OfflineData` 与 HEIC `'free'` 盒，严格防耦合不误判华为）；支持 JPEG / HEIC / AVIF 容器、精准剥离 OEM 尾部私有盒与双流副 MP4、Media3 `MotionPhotoSliceDataSource` **零拷贝流式直播**；**57 样张基准库（37 份真机实拍野图 + 20 份规范样张，49 阳 + 8 阴）** 双路径单元测试与模拟器实测全通过（0 误报）。
  - **全格式与零卡顿 RAW 完整 EXIF 查看（1.7.2 升级）**：AVIF（静态 / `avis` 多帧动图 / HDR）/ HEIC（静态 / `pict` 多帧序列 / 实况 / HDR）/ JPEG XL（静态 / 动图 / HDR）/ TIFF / **RAW（DNG / CR2 / CR3 / NEF / ARW / RAF / ORF / RW2 / PEF，9/9 格式流式 `RawExifParser` 完整展示同普通照片一致的拍摄 EXIF，含 Canon CR3 `CMT1/2/4`、Fuji RAF 与去重设备名；`RawStreamDecoder` 零整文件读堆 + 低优单线程防重复解码 + `<=1600px` 智能内嵌预览直出与放大 `>1.8×` 无损升格，低配 2 核模拟器实测 RAW 连滑掉帧 `12.20%→5.30%（−57%）`、`gpu_p99 4950→25ms`、PSS `−48MB`、单张提速 `2.7×–23×`）** / SVG / GIF / 动态 WebP / MP4 / MKV（含 Dolby Vision Profile 5）/ WAV / MP3 / FLAC / OGG
  - **动图与真 HDR 直通渲染完善**：JXL / WebP / GIF 动图播完后自动将底部 Dock 按钮复原为播放三角图标；AVIF `avis` 与 HEIC `pict` 多帧动图流畅播放；1.5.12 新增原生 HDR 直通通道 `libhdrjni.so`（`dlopen` 复用包内 `libdav1d.so` / `libjxl.so`），绕开 `avif-coder`/`jxl-coder` 内置 SDR 强制色调映射，直出未压缩的 **`RGBA_F16` + `BT2020_PQ` / `BT2020_HLG`**（API 34+）与 `LINEAR_EXTENDED_SRGB`（API 29–33），配合动态 `COLOR_MODE_HDR` 与 API 35+ `desiredHdrHeadroom`，实测 AVIF HDR `5.11×`（`1037.7 nits`）、JXL HDR `4.95×`（`1005.7 nits`）、HEIC HDR `3.76×` 真 HDR 亮度信号直达屏幕；HEIC 准确识别 `Perceptual Quantizer Encoding（BT.2020 · 广色域）`，AVIF 准确识别 `High（进阶档）`、`10 bit`、`4:4:4`、`16 bit 浮点`。
- **整理与历史**：多选（分享上限 500 项）、加入媒体库、书签、加密隐藏、删除进系统回收站（「最近删除」自动同步系统外部彻底删除并过滤幽灵残留行，支持多选及单张查看器直接点「恢复」图标或永久清除，移除回收站中的分享与收藏控件）；开启「记录打开历史」后主页右上角搜索旁显示「最近打开」入口
- **隐藏媒体（私有目录加密库 + 伪装诱饵模式）**：在「媒体库」页连续点击顶部「媒体库」大字 5 下进入（三点菜单与设置页不暴露入口）；基于 PIN 派生主密钥进行 AES-128-CTR 流式加密并加密文件名，移入应用私有目录 `files/vault/`（随机 32 位 hex `.vlt`/`.th`）并删除公共目录原文件；**输入错误 PIN 零报错静默进入伪装假隐藏媒体库**（仅展示一行「暂无隐藏媒体」小字，绝不解密真实数据）；输入正确 PIN 解锁后快速解密预览（不写入打开历史，预览界面与多选栏均提供一键「恢复」图标并屏蔽分享/书签防泄密），支持解密恢复回原公共目录与页内修改 PIN，保留后台 30 秒重锁与最近任务防截屏
- **三态现代光学毛玻璃美学（毛玻璃 / 透明 / 纯色）、零闪烁页面切换与放慢优雅非线性动效**：全软件统一 `GalleryTokens` 圆角层级（`12/16/20/22/28/33dp`）、等宽数字排版（`tabular()`）、左上高光折射边光学毛玻璃与 `Motion` 放慢优雅非线性缓动/零抖动阻尼弹簧体系；1.6.1 升级为**「毛玻璃 / 透明 / 纯色」三选一**（移除旧「降低特效」开关与省电模式自动降级），彻底消除进入设置、媒体库相簿与隐藏媒体空间的 1 帧闪烁，并重构 `pressScale` 为零子组合 `ModifierNodeElement` 配合冷启动与全盘扫描第三轮优化（冷启 DB `7ms`、全盘扫描 `326ms`、时间轴空闲内存 `84.4 MB`、50MP 首解 `141ms`）；全新「光棱花瓣」自适应启动图标，完整适配浅色、深色模式（`drawable-night`）与单色主题图标
- **系统集成**：「用 A相册 打开」全套已支持图片（含 JXR/JXL/AVIF/HEIC/全系 RAW）、视频（含 MKV/M2TS/TS/FLV/RMVB/MXF 等）与音频（含 FLAC/APE/OPUS/AC-3/DTS/DSF 等）及 `application/octet-stream` 外部 Intent 智能魔数分派，严格零劫持 `.pdf/.zip/.apk/.txt`，支持分享到本应用
- **全盘扫描**（按需触发）：设置页「媒体索引」移除冗长说明与开关，直接展示**「立即重新扫描」**与**「查看扫描补充」**（首次点击自动引导授予「所有文件访问」权限），补充 MediaStore 未收录的图片/视频/音频（自动并入时间轴与音频页），强制跳过 `.` 开头隐藏文件/目录，配合全局「排除文件夹」实时生效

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
| AGP / Kotlin | 8.7.3 / 2.3.0 |
| Compose / Haze / Coil | BOM 2024.10.01（compose-ui 1.7.5）/ Haze 1.1.1（锁死，ADR-27）/ Coil 3.0.4（纯离线零 OkHttp） |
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
| fullDebug / liteDebug | `gradle assembleFullDebug` / `assembleLiteDebug` | `com.agallary.debug` | arm64-v8a + x86_64 | 否 | 是 | debug | 开 | 日常开发、AI/无AI 双变体功能验证与模拟器 E2E。**不能拿来测帧率** |
| fullBenchmark / liteBenchmark | `gradle assembleFullBenchmark`（`-PbenchVariant=x` → `com.agallary.benchmark.x`） | `com.agallary.benchmark` | x86_64 | 与 release 相同（optimize） | 否 | debug | 开 | 模拟器上测甩动帧率、冷启动；`-PbenchVariant` 让新旧两版并排安装做交替 A/B |
| fullProfiling / liteProfiling | `gradle assembleFullProfiling` | `com.agallary.profiling` | x86_64 | 不混淆、不压缩资源 | 否 | debug | 开 | 只给 `tools/baseline-profile.sh` 采 Baseline Profile |
| fullRelease / liteRelease | `gradle assembleFullRelease` / `assembleLiteRelease` | `com.agallary` | arm64-v8a | 是（optimize + 按 JNI/ORT 保留） | 否 | release（有口令时） | 关 | 发给真机（`full` 含离线端侧 AI，`lite` 精简无 AI） |

产物在 `app/build/outputs/apk/<full|lite>/<类型>/`。发布时复制到 `dist/`（不入库），命名 `A相册-<版本>-ai.apk`（AI 完整版）与 `A相册-<版本>-lite.apk`（轻量无 AI 版）。**2.4.2 签名 release 实测体积：`full` AI 完整版 78,907,317 B（75.25 MiB / 78.91 MB，7 份模型 41.58 MiB，16KB `BAD: 0 / 16`，v2 签名通过，0 网络权限）；`lite` 轻量无 AI 版 17,041,857 B（16.25 MiB / 17.04 MB，0 AI/ORT，16KB `BAD: 0 / 14`，v2 签名通过，0 网络权限）**；2.4.1 full 63.35 MiB / lite 16.25 MiB；2.4.0 full 39.99 MiB / lite 16.18 MiB；2.3.0 release 16.06 MiB；2.2.6 release 15.66 MiB；2.2.5 release 15.64 MiB；2.2.0 release 15.69 MiB；2.0.0 极简基线 release 14.90 MiB；1.4.0 基线 benchmark 30.3MB。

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
app/                 源码（com.agallary.*，查看器在 com.agallary.av.*，图片编辑器在 com.agallary.editor.*）
app/src/test/        纯 JVM 单元测试（Full/Lite 各 22 组 183 项，`gradle :app:testFullDebugUnitTest :app:testLiteDebugUnitTest`）
app/src/main/baseline-prof.txt   2.0 App Baseline Profile（31,891 条规则，tools/baseline-profile.sh 生成）
docs/                开发文档（唯一权威）与 README 截图
docs/开发记录.md     开发过程记录、环境部署、口令轮换、模拟器重建、打包、证据索引
docs/环境搭建与交接.md  从零重建 D:\Apps 环境、原生库构建链、模拟器；交接清单（7z 里没有什么）
tools/e2e/           模拟器端到端回归、16 份 RAW 样张、57 份 7 品牌实况样张（`motion_samples/`）、4K/8K 360° 全景样张（`pano_samples/`）与 6 份微软 WIC JXR/WDP/HDP 样张（`jxr_samples/`）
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
- ~~jxl-coder 4KB 对齐在 16KB 页设备上不可用~~：**2.0.0–2.3.0 已彻底解决**——移除 `jxl-coder` 并自建 16KB 对齐纯解码器 `libjxljni.so` 与 `libjxrjni.so`，2.3.0 内置图片编辑器与 AVIF 封装器纯 Kotlin + 系统 `MediaCodec` 零新增 `.so`，正式包 14/14 `.so` 100% 通过 `check_16kb.py`（`BAD: 0 / 14`），完整支持 Android 15–17 16KB 页设备。
- 设置里「时间流显示视频」「最新优先」只写进 DataStore，当前没有任何查询读取它们（时间流总是混排视频、最新在前）。
- 时间流停在顶部时新增的照片插在可见区上方，要往上滑才看得到（`11-final` N3）。
- 隐藏媒体已于 1.5.0 升级为应用私有目录（`files/vault/`）PIN + `AES-128-CTR` 流加密与文件名加密，其他应用不可见；忘记 PIN 无法恢复密文。
- 查看器的「旋转 90°」只改显示，不写 EXIF、不改文件。
- Android 10 没有系统回收站；那里的删除走旧存储模型，直接删除（只做了静态检查，没有 API 29 镜像实测）。
- 全盘扫描需要「所有文件访问」这一敏感权限，设置页提供「立即重新扫描」与「查看扫描补充」按需触发，只读不写；已在模拟器实测点文件跳过、全局排除文件夹与扫描补充音频进入时间轴/音频页。
