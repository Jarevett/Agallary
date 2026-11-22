# A相册（Agallary）· 开发文档

> 唯一权威文档。对应版本 **1.4.0（versionCode 5）**，最后更新 2026-11-22，代码基线 `f91f603` + 本次文档提交。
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
| 名称 | A相册（Agallary） |
| 版本 | 1.4.0（versionCode 5） |
| 包名 | `com.agallary`；debug `com.agallary.debug`；benchmark `com.agallary.benchmark[.<变体>]`；profiling `com.agallary.profiling` |
| 平台 | Android，minSdk 29（Android 10），targetSdk 35，compileSdk 36 |
| 技术栈 | Kotlin 2.3.0、AGP 8.7.3、Compose BOM 2024.10.01（compose-ui 1.7.5）、Paging 3.3.2、Coil 2.7.0、Media3 1.11.1 + NextLib FFmpeg aar、Haze 1.1.1、DataStore 1.2.0、avif-coder 3.0.0、jxl-coder 2.4.0.5 |
| 代码规模 | `com.agallary` 87 个 Kotlin 文件 22,494 行 + NextLib 补丁 2 个文件 341 行（`wc -l`，含注释空行） |
| 联网 | 没有网络权限：INTERNET、ACCESS_NETWORK_STATE、WAKE_LOCK 在清单里 `tools:node="remove"` |
| 本地数据 | 三个 SQLite 库（`timeline_index.db` 时间流索引、`agallary.db` 相簿/隐藏/收藏、`local_index.db` 全盘扫描）+ 五个 DataStore |
| 产物体积 | release 35,662,190 B（下载体积 16,454,802 B）、benchmark 30,311,525 B〔10-optimise〕；debug 130,040,418 B（`11-final/build/build-info.txt`） |

**过程记录**：这一版是怎么一轮轮做出来的（诊断、五轮修复与改造、各轮的 A/B 数字与被否决的方案），以及发布后的签名口令轮换、模拟器删除与重建、7z 打包，见 [开发记录](开发记录.md)。

**一句话架构**：Compose UI（`AppShell` 两层导航 + 各页面）→ 唯一状态源 `GalleryViewModel` → 数据（`TimelineIndexStore` 时间流索引 ← `MediaSync` ← `MediaStoreRepo`；`AlbumStore`；`SettingsStore`）→ 缩略图（Coil + `ThumbnailFetcher`）/ 解码（`ImageRouter` 及各解码器）→ 查看器（移植自 AvifViewer 的 `com.agallary.av`）。

**五条不能破的红线**（改代码前先记住）：

1. **不写用户媒体**：除用户主动「删除 / 重命名 / 收藏」外不改任何媒体文件；这三样都走系统确认（`createTrashRequest` / `createWriteRequest` / `createFavoriteRequest`）。隐藏、相簿只是本地标记。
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
- 不做图片编辑（裁剪/滤镜），只做查看与整理；查看器的「旋转」只改显示；
- 不接管系统相机，不自动上传任何内容；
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

## 1.5 页面清单与文字原型

截图见 README（`docs/images/`）和〔11-final〕的 `shots/ui/`。

### 1.5.1 首页「照片」

- **顶栏**：大标题「照片」+ 副标题「12,000 项」（索引总数，不是已加载数）；右侧搜索、更多（最近删除 / 隐藏相册 / 设置 / 刷新媒体库）。
- **内容**：组头 `2026年11月21日 · 星期六  4` + 3–8 列方形格子，内容从半透明栏位下面经过。
- **快速滚动条**：静止时只留拇指；拖动或滚动时显示轨道和年份刻度，停下 1.2 秒后收起；拖动时左侧浮出「2021年1月」气泡。
- **底部**：毛玻璃风格是悬浮导航胶囊（照片/相簿/文件夹/音频，选中项有弹簧滑动的指示块）；纯色风格是 M3 NavigationBar。
- **交互**：单击进查看器；长按进多选；双指捏合改列数（`zoom > 1.25` 减一列、`< 0.8` 加一列，范围 3–8）。
- **空态 / 部分授权**：无照片时「还没有照片」+「刷新」；只授权了部分照片时顶部横幅提示。

### 1.5.2 多选

- 顶栏变成「取消 / 已选择 N 项 / 全选」，「已选择」的数字纵向滚动切换；勾选圆点在格子**左上角**（避开右侧滚动条）。
- 底部 `GlassActionBar`：分享、加入相簿、收藏、隐藏、删除（删除为错误色）。相簿详情是 移出/分享/加入相簿/设为封面；文件夹和搜索是 分享/加入相簿/删除；回收站是 恢复；隐藏相册是 取消隐藏。
- 返回键先退出多选（时间流、隐藏相册、回收站、扫描补充都有 BackHandler）。全选从索引取全部可见项（`[Select] 全选 12000 项`，〔2-fix1〕）。

### 1.5.3 相簿 / 文件夹 / 音频

- 相簿页：副标题「0 个相簿 · 9 个文件夹」；第一段「文件夹相簿 9 个」（封面 + 名称 + 数量），第二段「我的相簿」+「新建相簿」。
- 文件夹页：「9 个文件夹」列表，每行 封面 + 名称 + 相对路径 + 数量；点进去是同一套网格（从索引分页）。
- 音频页：标题、时长、大小，点击进播放器；空状态图标为音符。

### 1.5.4 查看器（移植自 AvifViewer）

- **顶栏**：返回、文件名；下一行是解码通道徽标（如「软件解码」）、旋转 90°、删除、更多。
- **更多菜单**：另存为、重命名、复制图片、用其他应用打开、复制文件路径、重新解码，末行显示本次解码耗时。
- **底部程序坞**：分享、详细信息；实况照片多一个「播放动态照片」。
- **手势**：放大后单指平移、双指缩放、双击放大/还原、屏幕左右 48dp 内起手滑动翻页、单击显隐控件。

### 1.5.5 播放器（视频/音频）

画面 + 底部控制条（播放/暂停、进度、时间）、倍速、旋转、循环、缩放模式、轨道信息；探测失败显示错误页（重试/返回）。

### 1.5.6 设置

分组顺序：**外观**（预览卡、风格 毛玻璃/纯色、主题 跟随系统/浅色/深色、降低特效）→ **网格**（每行显示 3–8、时间流显示视频、最新优先）→ **查看器**（图片解码 自动/硬件/软件、视频解码、屏幕方向、HDR 显示、全分辨率解码、实况照片循环播放、记住视频播放位置、启用书签、记录打开历史、查看器调试日志）→ **媒体索引**（全盘扫描、立即重新扫描、查看扫描补充）→ **隐私**（隐藏相册 PIN、清除需先验证当前 PIN）→ **权限** → **关于**。

> 注意：「时间流显示视频」「最新优先」目前只写入 DataStore，没有任何查询读取（见 §15）。

### 1.5.7 回收站 / 隐藏相册 / 扫描补充

- 回收站：网格 + 多选「恢复」，恢复与删除都弹系统确认。
- 隐藏相册：未解锁显示「已锁定」，并说明文件在其他应用里仍可见；输入 PIN 解锁；连续错 5 次显示「错误次数过多，请 N 秒后再试」。
- 扫描补充：只列全盘扫描发现、MediaStore 里没有的文件。

## 1.6 权限清单

| 权限 | 用途 | 是否必需 | 说明 |
| --- | --- | --- | --- |
| `READ_MEDIA_IMAGES` / `READ_MEDIA_VIDEO`（33+） | 读图片/视频 | 是 | 任一读媒体权限为真即视为可用（`Permissions.granted`） |
| `READ_MEDIA_AUDIO`（33+） | 音频页 | 否 | |
| `READ_MEDIA_VISUAL_USER_SELECTED`（34+） | 部分授权 | 否 | `Permissions.partial()` 判断，首页横幅提示；部分授权时同步不跳过 id 对账 |
| `READ_EXTERNAL_STORAGE`（maxSdk 32） | 旧版权限 | 是（旧系统） | |
| `WRITE_EXTERNAL_STORAGE`（maxSdk 29） | Android 10 删除 | 否 | 配合 `requestLegacyExternalStorage`；不参与 `granted()` 判定 |
| `ACCESS_MEDIA_LOCATION` | 信息面板的 GPS | 否 | 与读媒体权限同一流程申请；有它时 `setRequireOriginal` 读原件 |
| `MANAGE_EXTERNAL_STORAGE` | 全盘扫描 | 否（默认关） | 用户在设置里主动开启 |

已移除：`USE_BIOMETRIC`（生物识别解锁删掉了）、`INTERNET` / `ACCESS_NETWORK_STATE` / `WAKE_LOCK`（Media3 合并进来的，`tools:node="remove"`）。`android:allowBackup="false"`，`dataExtractionRules` 对云备份和设备迁移都排除全部数据：索引、相簿、隐藏表里存的是 MediaStore `_id`，换设备后会指向别的照片。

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
| `show_videos` | Bool | true | **当前无人读取**（§15） |
| `newest_first` | Bool | true | **当前无人读取**（§15） |
| `hidden_pin_hash` | String? | — | `SHA-256("agallary:" + pin)` 十六进制 |
| `hidden_pin_fails` | Int | 0 | PIN 连续错误次数（杀进程不清零） |
| `hidden_pin_lock_until` | Long | 0 | 锁定截止（`currentTimeMillis`）：错 5 次起锁 30 s，之后每错一次翻倍，上限 1 h |
| `full_scan_enabled` | Bool | false | 全盘扫描开关 |

**`viewer_settings`**（`av/data/SettingsStore.kt`，与 AvifViewer 同构）：`decode_strategy`（AUTO）、`video_decode_mode`（AUTO）、`screen_orientation`（SYSTEM，只在查看器/播放器生效，离开时还给系统）、`hdr_enabled`（true）、`full_resolution`（false）、`history_enabled`（**false**）、`bookmarks_enabled`（true，图片查看器的书签按钮已删、播放器保留）、`motion_photo_loop`（true）、`resume_playback`（true）、`debug_logging`（缺省 = `BuildConfig.LOG_DEFAULT`）、`history_default_off_migrated`（一次性迁移：没主动设置过历史的用户，旧默认记下的历史清掉一次）。

另有三份小 DataStore：`bookmarks`、`recent_history`（关闭历史时一并清空；隐藏相册里打开的不记录）、`playback_resume`。两份设置 store 没合并（要写迁移，〔10-optimise〕architecture-split-settings-stores）。

## 3.6 FileProvider 与临时文件

- 全应用唯一授权 `${applicationId}.files`（`res/xml/file_paths.xml`）：`external-path .`、`cache-path motion/`、`cache-path clip/`、`external-files-path .`、`root-path storage/`。**不再开放** `/`、`filesDir`、整个 `cacheDir`：那里有缩略图缓存（含隐藏相册的缩略图）、数据库和日志〔10-optimise〕fileprovider-root-share-exfil。
- 外部传进来的 Uri 先过 `ShareUtil.isPrivateUri`：指向本应用私有数据的（`content://<包名>.files/...` 里除 `motion/`、`clip/` 之外的路径，或 `file:///data/...`）一律拒收（`[Intent] 拒绝外部 Uri`），分享/用其他应用打开也拒绝转出，防 confused deputy。
- 实况视频抽到 `cacheDir/motion/motion_<ts>.mp4`，只留最近 3 个（正在播的不能删）；「复制图片」的 PNG 在 `cacheDir/clip/`。

## 3.7 全盘扫描（可选）

1. 设置里打开 → 检查 `Environment.isExternalStorageManager()`，没有就跳 `ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION`；
2. 遍历外部存储根，跳过 `Android/`、`LOST.DIR`、点开头目录；只收白名单扩展名；
3. 与 MediaStore 已知路径比对，只留系统没有的，写 `local_media`；
4. 补充项转成 `MediaItem`（id = 路径 SHA-1 取 63 位，Uri 走 FileProvider）以 `volume='local'` 写进时间流索引（`MediaSync.replaceLocal`），与 MediaStore 行统一排序；关掉开关时清空；
5. 音频页仍用旧的「先计数、≤ 15,000 条才内存合并」规则（`shouldMergeInMemory`）。

1.4.0 里这条路径（含隐藏补充项）**没有实测**：模拟器上没开「所有文件访问」〔10-optimise〕。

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

## 5.4 缓存与实测决定（ADR-24）

| 层 | 配置 | 说明 |
| --- | --- | --- |
| Coil 内存缓存 | `maxSizePercent(0.25)`，强引用 | 20% 时实测只有 38 MB〔1-fix23〕；25% 在模拟器上是 48 MB（`[Coil] memCacheMax=48MB`，`11-final/logs/issue1-cold.txt`）。上限取决于 memoryClass，以日志为准，不要估算 |
| MediaProvider 缩略图缓存 | 系统的 | 跨重启持久：2022 年区域第一次看 fetchAvg 33 ms，冷启动后再看 16 / 12 ms〔2-fix1〕(c) |
| 应用持久缓存 `cacheDir/thumbs_v1` | 512 MB，Coil `DiskCache`，**只写兜底档** | JXL/TIFF/SVG、系统缩略图失败、视频抽帧、全盘扫描文件；后台单线程写，短边超过档位 15% 先缩小，带透明的存 PNG，其余 JPEG 85 |

**为什么系统档不写盘**（benchmark 包冷启动，〔2-fix1〕(c)）：

| 方案 | 端到端 avg | p50 | fetch 平均 |
| --- | --- | --- | --- |
| 只用系统缩略图（磁盘缓存关） | 57 / 50 ms | 42 / 42 ms | 14 / 12 ms |
| 每档都写自家磁盘缓存（命中 110/120） | 63 / 58 ms | 34 / 47 ms | 磁盘命中 22 / 20 ms |
| 第一版：命中时返回 Coil 的 `SourceResult`（debug） | 316 / 342 ms | 165 / 213 ms | — |

自家磁盘命中并不比系统档快，再存一份还白占几百 MB，所以只缓存每次都要整图解码的兜底档；命中时自己用 `BitmapFactory` 解小图，不走 Coil 的解码链。磁盘缓存的 journal 在启动时由后台线程预热：放在首屏缩略图请求里同步初始化，第一批缩略图磁盘平均 351 ms〔2-fix1〕(c)。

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
| JPEG / PNG / WebP / BMP | 魔数 | 平台 `ImageDecoder` / `BitmapFactory` | 大图按预算采样 |
| GIF / 动态 WebP | 魔数 + 帧数 | `AnimatedImageDrawable` | |
| AVIF | `ftyp` + `avif/avis` brand | 平台硬解 → libavif 软解 → 直连 MediaCodec（`DirectStillDecoder`） | 8K 图常见 |
| HEIC / HEIF | `ftyp` + `heic/heix/mif1` | 平台 → `HeicDecoder`（libheif）；序列 `HeifFrameDrawable` | |
| JPEG XL | 签名 / 容器 | jxl-coder；动画 `JxlAnimation` | 16KB 页设备上加载不了（§15） |
| TIFF | `II*\0` / `MM\0*` | `TiffDecoder`（自包含） | 多页取首页 |
| RAW（CR2/NEF/ARW/DNG/RAF） | TIFF 家族 + 厂商 tag | `RawDecoder`（LibRaw，`librawjni.so`，仅 arm64） | 只解预览/半尺寸 |
| SVG | `<svg` | androidsvg | 按 viewport 渲染 |
| 视频 / 音频 | 容器嗅探（`MediaSniffer`/`MediaProbe`） | Media3 硬解优先 + NextLib FFmpeg 兜底（仅 arm64） | 模拟器实测 `c2.goldfish.h264.decoder`〔11-final〕6g |

探测顺序：文件头魔数 → `ftyp` brand → 扩展名。`content://` Uri 往往没有扩展名。

## 6.2 解码决策

入口 `ImageRouter.decode(...)`（`Dispatchers.Default`），返回 `DecodeOutcome`（位图/动画、源尺寸、真实格式、通道、耗时、错误）。策略（设置「图片解码」）：

- **自动**：按设备标定选（`NativePolicy` + `ChannelCalibration`：首次各跑一次原生/软解，之后优先快的）；
- **硬件**：系统 `ImageDecoder`，失败或超限时直连 `MediaCodec`；
- **软件**：libavif / libheif / jxl 等，兼容性最好。

`BitmapBudget` 按进程可用内存算画布上限；超了先降采样，再降位深，最后才报错，不 OOM。**超过堆 1/3 的文件**不再整个读进 Java 堆，改用 2048px 系统缩略图预览并在徽标里说明（日志 `[Viewer] 文件 xMB 超过 yMB，显示预览`）。

`DecodeCache`（`av/data`）：LRU，容量 `maxMemory/4`，夹在 48–192 MB；位图解码完立即进缓存（元数据随后补）；`onTrimMemory(UI_HIDDEN)` 清空、`RUNNING_LOW` 减半。实况照片检测复用解码时同一份字节，结果进缓存（每张 JPEG 不再读两遍）。

动图：`ZoomableImage` 由组合强引用 `Drawable.Callback`（框架只存 WeakReference，GC 后动图停帧）；HEIF 序列 / JXL 动画实现 `ReleasableDrawable`，离开、被替换或解码被取消时释放 retriever / 线程 / 原生解码器。这两项只做了静态检查（模拟器库里没有动图，〔10-optimise〕）。

## 6.3 查看器能力

| 能力 | 实现 |
| --- | --- |
| 缩放 / 双击 / 平移 | `ZoomableImage`（自绘 matrix，边界回弹）；变换用 `snapshotFlow` 外抛，捏合不再每帧重组；捏合/拖动中栏位暂停实时模糊 |
| 旋转 | 0/90/180/270，**只改显示**，不写 EXIF、不改文件〔11-final〕N7 |
| 翻页 | 屏幕左右各 48dp 边缘起手滑动（中间留给缩放手势，ADR-41）；时间流里按位置从索引读（4.6） |
| 删除 | `createTrashRequest`（进「最近删除」，与网格一致）；Android 10 处理 `RecoverableSecurityException` |
| 重命名 | API 30+ `createWriteRequest` 后改 `DISPLAY_NAME`；29 用异常里的授权动作〔11-final〕6e |
| 另存为 / 复制图片 / 复制路径 / 用其他应用打开 | SAF `CreateDocument`；复制图片落到 `cacheDir/clip/`；转出前过 `isPrivateUri` |
| 信息面板 | EXIF、尺寸、位深、色彩、码率、路径；有 `ACCESS_MEDIA_LOCATION` 时 `setRequireOriginal` 读原件拿 GPS（GPS 显示未实测：合成库没有 GPS） |
| 实况照片 | 见 6.5 |
| 屏幕方向 | 设置「屏幕方向」只在查看器/播放器里生效，离开时还给系统 |
| 历史 | 默认关；隐藏相册里打开的不记录 |

## 6.4 播放器

`PlayerScreen`：Media3 `ExoPlayer`，播放/暂停、进度、倍速、旋转、循环、缩放模式、轨道信息（`MediaProbe`：容器/编码/分辨率/码率/帧率；容器没写码率时用「大小/时长」估算）。探测用 `MediaItem` 里已知的大小和文件名、只投影需要的列；杜比视界只在 MP4 的 `moov` 里找（非 ISO 容器扫开头 1 MB）。探测失败显示错误页（重试/返回），以前是黑屏。续播位置存 `playback_resume`，设置可关。「小窗播放」已删除（不生效）。控件栏是玻璃样式但**不模糊**（背后是每帧变化的视频）。

## 6.5 实况照片

一张 JPEG 末尾追加一段 MP4。检测（`MotionPhoto.detect`）不依赖 XMP：扫描文件里的 `ftyp`，同时校验 box 长度合法、不越界、brand 属于 `isom/iso2/…/hvc1/qt/M4V`，三件事都成立才认；扫描上限 64 MB；XMP（`MicroVideoOffset` / `Container:Directory`）只用于加速。抽取到 `cacheDir/motion/motion_<ts>.mp4`（保留最近 3 个），`FileProvider.getUriForFile(context, "${packageName}.files", file)` 生成 Uri，`MotionPhotoPlayer` 覆盖在照片显示矩形上播放，首帧 `onReady` 才收掉转圈（模拟器上 AV1 只能软解，起播要等好几秒）。播放期间查看器顶栏不模糊。

两个必须记住的坑（ADR-43、ADR-44）：只注册了 `.fileprovider` 时抽取报 `Couldn't find meta-data for provider`；注册两个同 class provider 时报 `The authority … does not match`，抽取日志是成功的、播放器读流时才炸，表现为「点了没反应」。

## 6.6 外部打开与分享

- `ACTION_VIEW` / `ACTION_SEND` 进来的 Uri 先过 `isPrivateUri`；`intent.data` 是 MediaStore Uri 时按索引项打开，否则按 MIME 构造（`getType` 在 IO 线程，对方 provider 可能是冷的）。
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

`base` = 深色 `#14171B` / 浅色白色。

| 令牌 | 深色 | 浅色 | 用途 |
| --- | --- | --- | --- |
| `barTint` | base × 0.80 | base × 0.76 | 模糊时栏位着色（**对比度下限**） |
| `fallbackTint` | 0.94 | 0.95 | 不模糊时栏位着色 |
| `pausedVeil` | base × 0.50 | base × 0.667 | 滚动中暂停模糊时叠的「雾」，合成后 0.90 / 0.92 |
| `pillTint` | `#1A1E23` × 0.92 | 白 × 0.92 | 内容内部的小浮层（年份气泡），不能模糊 |
| `cardTint` | 0.62 | 0.66 | 静态卡片（设置分组、空状态） |
| `dialogTint` | 0.86（不模糊 0.97） | 0.92（不模糊 0.97） | 弹窗/底部面板/菜单 |
| `hairline` | 白 10% | 黑 7% | 玻璃边缘发丝线（0.75dp） |
| `highlight` | 白 7% | 白 65% | 上沿高光渐变 |
| `barBlur` / `pillBlur` | 24dp / 20dp | 同 | 模糊半径 |
| `inputScale` | 0.5 | 同 | 模糊输入缩到 1/2（离屏缓冲只有 1/4 像素） |
| `noise` | 0 | 同 | 噪点多一次混合，实测不值得 |
| 弹窗根模糊 | 18dp | 同 | 弹窗/底部面板打开期间模糊应用根节点 |
| 弹窗变暗（毛玻璃） | 0.40 | 0.22 | 与底部面板一致〔8-polish〕#5 |

修饰符：`glassSurface(state, shape)`（栏位/胶囊/面板）、`glassCard()`、`glassPill()`、`glassBackdrop()`；容器 `GlassScaffold`（内容铺满全屏，Scaffold 的 padding 作为网格/列表的 `contentPadding`，内容从半透明栏位下面经过）。

## 7.3 什么时候真的在模糊

```kotlin
blurActive = style == GLASS && SDK_INT >= 32 && !powerSave && !lowRamDevice && !reduceEffects
```

- API 32 起与 Haze 1.1.1 默认一致（31 上 RenderNode 有已知失效问题）；API 29–31、省电模式（广播实时切换）、低内存设备、「降低特效」都退回不模糊的 `fallbackTint`。日志 `[Theme] style=… dark=… blur=… api=… powerSave=… lowRam=… reduce=…`。
- **只模糊压在内容上方的栏位**（内容的兄弟节点），**绝不用在格子上**；网格内部的浮层用 `glassPill`。Haze 的硬约束：`glassSurface` 的调用方不能在对应的来源节点内部。
- 弹窗/底部面板是独立窗口，窗口内模糊够不到背后，所以反过来在打开期间把应用根节点 `Modifier.blur(18dp)`（`RegisterModal()` 计数），弹窗本身是半透明玻璃色。
- 视频播放器控件、实况播放时的查看器顶栏：不模糊（背后每帧变化），用回退着色。
- **以下情况暂停模糊（7.4）**：时间流/列表 `isScrollInProgress`、查看器捏合/拖动中。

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

## 8.7 Perfetto 与 simpleperf

- 模拟器上**不要用完整的 atrace 配置**：它会记录每个 GL 调用，把「设置」从 0.7% 推到 24.8%、首页从 9% 推到 70%。用轻量配置（sched、view、dalvik、input、app sections、frametimeline），「设置」仍在 1.0%〔4-profile〕§2。配置文件和分析脚本在 `tmp/20261121-verify/4-profile/scripts/`（`trace-light.pbtx`、`analyze.py`、`perframe.py`、`gcoverlap.py`、`contention.py`，trace_processor v59.1）。
- 3fbb87e 之前的热点排序（AOT，主线程）：LazyGrid `onScroll → measure → subcompose` 21.9%、Coil `executeMain` 7.8%、`Recomposer` 2.6%、Paging `accessHint` 1.9%〔4-profile〕§2。
- Compose 稳定性报告：`gradle assembleDebug -PcomposeReports --rerun-tasks`，输出到 `app/build/compose_compiler/`。热路径上的 composable 都可重启可跳过；`MediaItem`、`TimelineLayout`、`SelectionController` 稳定〔4-profile〕§3。

## 8.8 App Baseline Profile（ADR-33）

`app/src/main/baseline-prof.txt` 随 APK 发布，安装后由 ProfileInstaller/ART 预编译热路径。当前 21,623 行（`wc -l`），其中含 `com/agallary` 的 2,222 行；由 9c7224d 重新采集（脚本输出 21,598 条 + 手工并入 25 条 `FoldersScreenKt`，`10-optimise/logs/baseline-profile-2.log`）。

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

**口令已轮换（2026-11-22，〔10-optimise〕privacy-paths-ux-07，属主决定）**：旧口令曾以明文写在 `app/build.gradle.kts` 里（基线提交 2dac2ba 加入，c1ea9bc 移出）。keystore 是 PKCS12（key 口令与 store 口令相同），在副本上用 `keytool -storepasswd` 改口令，核对新口令能开、旧口令被拒、证书不变后替换；新口令只在 `local.properties`；正式包用新口令重签，`apksigner verify --print-certs` 证书 SHA-256 仍是 `264910c8…53eb7e3`。诊断文件与编排记录里的旧口令已等长打码；git 历史按属主决定不改写（旧口令仍在 2dac2ba / c1ea9bc 里，但已打不开 keystore）。过程见[开发记录 §5](开发记录.md#5-签名口令轮换记录)。**`keystore/` 与 `local.properties` 是唯一副本，要单独备份，不放进共享归档。**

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

| | release 40d324a | **release 1.4.0** | benchmark 1.4.0 |
| --- | --- | --- | --- |
| APK 文件 | 35,519,435 | **35,662,190** | 30,311,525 |
| 下载体积 | 28,747,501 | **16,454,802**（−42.8%） | 12,489,268 |
| dex | 10,794,812 | **4,913,652**（−54.5%） | 4,913,752 |
| 原生库（存储 / 解压） | 23,857,360 / 55,618,008（arm64 + 漏进来的 x86_64） | 30,390,840 / 30,390,840（仅 arm64，不压缩） | 25,062,296（仅 x86_64） |
| res/（文件数） | 248,874（618） | 47,213（94） | 72,259（150） |
| resources.arsc | 399,020 | 43,232 | 52,948 |
| 其他（assets、META-INF、profile…） | 116,818 | 54,319 | 54,332 |

**预算规则**（约定，不是测出来的）：以上表 1.4.0 列为基线。新增依赖或资源的提交要在说明里给出 release 的下载体积与 dex 变化（`apkanalyzer apk download-size app-release.apk`、`unzip -lv`）；release 里出现 x86_64 库、`res/` 文件数大幅回涨、dex 回涨超过约 0.5 MB 都要先解释原因。debug 包（双 ABI、无 R8，130,040,418 B，`11-final/build/build-info.txt`）不设预算。

体积大头仍是原生库：FFmpeg（libavformat/libffdemux/libmedia3ext，VVC/AVS3）、libavif/libheif/jxl、libass（libmedia3ext 链接它，要删得重建 aar）。FFmpeg 裁剪要在 AvifViewer 工程里重建 libavformat，且 arm64 上的 .ogv/.wmv/.mpg 解复用这里测不了，所以没做〔10-optimise〕apk-size-ffmpeg-overbuilt。

## 9.8 产物与真机

- 产物在 `app/build/outputs/apk/<类型>/`；发布时手动复制到 `dist/`（不入库）：`A相册-<versionName>.apk`（正式，arm64，已签名）、`A相册-<versionName>-debug.apk`。`dist/` 里现在是 1.4.0 的正式包（已签名，35,662,190 B）与 debug 包，以及 1.3.0 的两个 APK（开发记录 §4.6）。
- 真机 USB：`adb install -r -t <apk>`；无线调试：`adb connect <ip>:<port>`（端口在「开发者选项 → 无线调试」里看，锁屏/重开都会变）；一键脚本 `bash tools/realdevice.sh <ip:port>`（连接 → 安装最新 `dist/*-debug.apk` → 授权 → 冷启动 → 抓日志/截图 → 媒体规模）。
- 小米/红米：要打开「USB 安装」和「USB 调试（安全设置）」，否则 `adb install` 返回空错误；HyperOS 的 user 版本可能关掉 logcat，读应用内日志：`adb exec-out run-as com.agallary.debug cat files/log/agallary.log`。
- 改版本：`app/build.gradle.kts` 的 `versionCode` / `versionName`，同时更新本文件头部与第 16 章。

---

# 10. 测试与验收

没有单元测试或仪器测试源码（`junit` 只是声明了依赖）。验收全部在模拟器上用 adb 脚本 + 日志 + 截图完成，每一轮的证据放 `tmp/<日期>-verify/<步骤>/`，`VERIFY.md` 用「声明 | 证据文件」表格写，截图在引用前要实际打开看过。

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
| `data/AlbumStore.kt` | 269 | `agallary.db`：相簿、相簿项、隐藏、API 29 收藏；SQL 里排除隐藏项 |
| `data/LocalIndexStore.kt` | 298 | 全盘扫描（`FullScanner`）与 `local_index.db` |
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
| `ui/screens/HiddenScreen.kt` | 348 | 隐藏相册：PIN 解锁、退避提示、取消隐藏 |
| `ui/screens/TrashScreen.kt` | 153 | 最近删除与恢复 |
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
| 16KB 页设备上 JXL 不可用 | jxl-coder 自带的 libjxl*/libbrotli* 只有 4KB 对齐。对 1.4.0 正式包的整包扫描：20 个 `.so` 里正好是这 7 个不过（`Align 0x1000`），其余 13 个通过，`zipalign -c -P 16` 通过；没有 16 KB 设备上的实测 | 〔10-optimise〕、`app/build.gradle.kts` 注释、[环境搭建与交接](环境搭建与交接.md) 3.6 |
| 两个设置项无效 | 「时间流显示视频」（`show_videos`）「最新优先」（`newest_first`）只写 DataStore，没有任何查询读取：时间流总是混排视频、最新在前 | 代码检索 `showVideos` / `newestFirst` 只出现在 `SettingsStore.kt` 与 `SettingsScreen.kt` |
| 新照片插在可见区上方 | 停在顶部时新增的照片出现在可见区上方（滚动锚点留在原来的组），要往上滑或拖滚动条才看得到 | 〔11-final〕N3 |
| 退出动画吞点击 | BACK 后约 200 ms 内落在画面上的点击被正在退出的查看器层吞掉（3fbb87e 的 `AnimatedVisibility` 也一样） | 〔7-glass〕〔8-polish〕 |
| 查看器打开时短暂转圈 | debug 包打开查看器时「正在解码，请等待」约 0.4 s，源缩略图没有带进转场；benchmark 包没录屏 | 〔11-final〕N2 |
| 旋转只改显示 | 不写 EXIF、不改文件 | 〔11-final〕N7 |
| 隐藏相册不是加密 | 文件仍在原路径，别的应用照样能看到 | |
| Android 10 | 没有系统回收站，删除不可恢复；API 29 删除/重命名路径只做了静态检查 | 〔10-optimise〕 |
| 全盘扫描 | 需要敏感权限；1.4.0 的「补充项进时间流索引」「隐藏补充项」没有实测 | 〔10-optimise〕 |
| AOT 态残差 | fresh/speed-profile 态下 3fbb87e 以来的代码 janky 比 fe0c41f 高 0.5–0.7 点、少 8–10 帧（p90/p99 更好），来源是 RenderThread 的 slow issue draw commands，未查清 | 〔5-jank-fix〕〔6-jank-check〕 |
| 模拟器限制 | 只有 goldfish 硬解码器（H.264 实测 `c2.goldfish.h264.decoder`），AV1 只能软解、很慢；FFmpeg 兜底只有 arm64 库 | 〔11-final〕6g |
| 动图/GPS 未实测 | 合成库没有动图、没有 GPS EXIF：`Drawable.Callback` 强引用、`ReleasableDrawable`、信息面板 GPS 都只做了静态检查 | 〔10-optimise〕 |

## 15.2 待办（来自 10-optimise 的未完成项与本次整理）

1. ~~轮换签名口令并清理诊断文件~~：2026-11-22 已完成（9.4）。剩下的是把 `keystore/` 与 `local.properties` 单独备份。
2. **查看器全分辨率按需解码**：现在只做了解码线程上的 `prepareToDraw`；按显示尺寸采样解码 + 放大时升级到全分辨率需要把源尺寸传进 `ZoomableImage`，并在升级时保持缩放与偏移，640×480 的合成库验证不了〔10-optimise〕performance-viewer-fullres-decode。
3. **查看器用网格缩略图做占位、预取前后张**（同上，依赖第 2 项）。
4. **FFmpeg 裁剪**：在 AvifViewer 工程里重建 libavformat；要 arm64 设备验证 .ogv/.wmv/.mpg。
5. **接上或删掉两个无效设置项**（`show_videos`、`newest_first`）：接上需要在索引查询里加条件并让版面直方图一致。
6. **新照片可见性**（N3）：同步后若新增项在可见区上方且用户在顶部，考虑滚到顶。
7. **合并两份设置 store**（需要 DataStore 迁移）。
8. **arm64 真机回归 + 性能基线**，包括硬件位图（ADR-23）在真机上的重新评估。
9. **查清 AOT 态残差**：用 Perfetto FrameTimeline 对比 fe0c41f 与当前代码的 fresh 态。
10. **单元测试**：`TimelineLayout` 的下标换算、`appendGridEntries`、排序键一致性、`MediaSync` 对账差集都适合纯 JVM 测试。

---

# 16. 变更日志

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
- 图片编辑（定位是查看器，不是编辑器）；
- iOS 版（需要另一套技术栈）。
