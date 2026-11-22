# A相册（Agallary）· 开发文档

> 唯一权威文档。对应版本 **1.3.0（versionCode 4）**，最后更新 2026-11-21。
> 目标读者：接手开发的人、要做二次开发的自己、需要排查线上问题的人。
> 阅读建议：先看第 0、1 章了解产品，再看第 2、3 章理解结构；改代码前务必读 6.5「性能守则」和 9「排障手册」。

## 目录

- [0. 速览](#0-速览)
- [1. 产品与需求](#1-产品与需求)
- [2. 架构](#2-架构)
- [3. 数据层](#3-数据层)
- [4. 解码与渲染](#4-解码与渲染)
- [5. UI 层](#5-ui-层)
- [6. 性能](#6-性能)
- [7. 构建与发布](#7-构建与发布)
- [8. 测试与验收](#8-测试与验收)
- [9. 排障手册](#9-排障手册)
- [10. 代码索引](#10-代码索引)
- [11. 技术决策 ADR](#11-技术决策-adr)
- [12. 变更日志](#12-变更日志)
- [13. 路线图](#13-路线图)

---

# 0. 速览

| 项 | 值 |
| --- | --- |
| 名称 | A相册（Agallary） |
| 包名 | `com.agallary`（调试包 `com.agallary.debug`） |
| 平台 | Android，minSdk 29（Android 10），targetSdk 35，compileSdk 36 |
| 技术栈 | Kotlin 2.x + Jetpack Compose（BOM 2024.10.01）+ Paging 3 + Coil 2.7 + Media3 1.11 |
| 代码规模 | 87 个 Kotlin 文件，约 19,878 行（含移植的查看器） |
| 正式包 | `dist/A相册-1.3.0.apk`（arm64，R8，已签名，约 34MB） |
| 调试包 | `dist/A相册-1.3.0-debug.apk`（arm64 + x86_64，约 98MB） |
| 联网 | **完全没有网络权限**，无 INTERNET |
| 数据 | 媒体走 MediaStore；自有数据在两个 SQLite 库（相簿/相簿项/隐藏/收藏 + 扫描索引，共 5 张表）+ DataStore |

**一句话架构**：UI（Compose）→ 状态（GalleryViewModel）→ 数据（MediaStoreRepo / AlbumStore / LocalIndexStore）→ 解码（ImageRouter 及平台/软件解码器）→ 查看器（移植自 AvifViewer 的 `ViewerScreen`/`PlayerScreen`）。

**三条不能破的红线**（改代码前先记住）：

1. **不写用户媒体**：除用户主动「删除/隐藏/加入相簿」外，应用不修改任何媒体文件；删除走系统回收站。
2. **首屏不扫全库**：任何 O(全库) 的操作都不能放在启动路径上（文件夹聚合、全量索引、全量排序都属于此类）。
3. **FileProvider 只能有一个授权**：`${applicationId}.files`。注册第二个同 class 的 provider 会让 authority 串台，实况视频直接播不了。

---

# 1. 产品与需求

## 1.1 定位与非目标

**定位**：一个纯本地、无广告、格式支持最全的安卓相册。核心差异点是「能打开别人打不开的图」——AVIF / HEIC / JPEG XL / TIFF / RAW / SVG / 动图 / 实况照片，并且大库不卡。

**非目标**（明确不做，避免走偏）：

- 不做云同步、不做账号体系、不联网；
- 不做图片编辑（裁剪/滤镜），只做查看与整理；
- 不做应用商店上架与资质代办；
- 不接管系统相机，不自动上传任何内容。

## 1.2 用户画像与场景

| 用户 | 场景 | 痛点 | 对应功能 |
| --- | --- | --- | --- |
| 摄影爱好者 | 相机拍 AVIF/HEIC/RAW，拷到手机看 | 系统相册打不开或糊 | 全格式解码、原图/全分辨率、EXIF 信息、直方图 |
| 普通用户 | 手机里几万张照片，找图慢 | 滚动卡、加载慢、翻不到头 | keyset 分页、双向游标、快速滚动条、双指列数 |
| 整理控 | 想把照片分类、藏私密照 | 系统相簿不好用 | 多归属相簿、文件夹视图、隐藏相册（PIN/生物识别） |
| 小米/三星用户 | 拍了一堆实况照片 | 换个相册就变静态图 | 实况照片检测、抽取、原地播放 |
| 极客 | 讨厌广告与联网 | 相册偷偷上传 | 无 INTERNET 权限、代码可审计 |

## 1.3 功能清单与优先级

| 模块 | 功能 | 优先级 | 状态 |
| --- | --- | --- | --- |
| 浏览 | 时间流（按日分组、组头显示当天数量） | P0 | 已交付 |
| 浏览 | 文件夹视图（bucket 聚合，封面+数量） | P0 | 已交付 |
| 浏览 | 相簿（用户自建、一张图可属多个相簿、可设封面） | P0 | 已交付 |
| 浏览 | 音频独立列表 | P1 | 已交付 |
| 浏览 | 搜索（文件名 / 相簿内） | P1 | 已交付 |
| 查看 | 图片查看：缩放/双击/旋转/边缘翻页 | P0 | 已交付 |
| 查看 | 视频播放（Media3，硬解优先，FFmpeg 兜底） | P0 | 已交付 |
| 查看 | 实况照片检测与原位播放 | P0 | 已交付（1.3.0 修复） |
| 查看 | 信息面板（EXIF、分辨率、码率、直方图） | P1 | 已交付 |
| 整理 | 多选、分享、收藏、加入相簿、隐藏、删除 | P0 | 已交付 |
| 整理 | 最近删除（系统回收站，30 天） | P1 | 已交付 |
| 隐私 | 隐藏相册（SHA-256 PIN + 生物识别） | P1 | 已交付 |
| 设置 | 主题、列数、显示视频、排序、全盘扫描、查看器选项 | P1 | 已交付 |
| 系统 | 「打开方式」接收图片/视频/音频；分享到本应用 | P1 | 已交付 |
| 扩展 | 全盘扫描（补 MediaStore 未收录文件） | P2 | 已交付（默认关闭） |

## 1.4 版本演进

| 版本 | 内容 |
| --- | --- |
| 1.0.0 | 首版：时间流/文件夹/相簿/音频、回收站、隐藏相册、全格式查看、视频播放、打包签名 |
| 1.1.0 | 查看器整体换成 AvifViewer 实现；全盘扫描；相簿默认按文件夹；注册系统打开方式；主题对齐 |
| 1.2.0 | 分页重做（400/200/预取 400）；快速滚动条重写；首页常驻保位置；双指 3–8 列；性能修复 |
| 1.3.0 | 双向游标+回顶不丢图；滚动条年份分界与年份胶囊；查看器设置项；转场动画；实况播放修复；文档合并 |

## 1.5 页面清单与文字原型

### 1.5.1 首页（照片）

- **顶栏**：标题「照片」+ 当前已加载数量；右侧独立「搜索」图标；「更多」菜单含最近删除、隐藏相册、设置、刷新媒体库。
- **内容**：日期组头（`2026年11月21日 · 星期六  128`）+ 3–8 列方形缩略图。
- **空态**：无照片 → 「还没有照片 / 如果系统相册里有照片，请检查权限是否只授予了『部分照片』」+「刷新」。
- **部分授权横幅**：顶部黄条「当前只授权了部分照片」+「管理」。
- **交互**：单击进查看器；长按进多选；双指捏合改列数；右侧滚动条拖动跳转（显示年份胶囊）。
- **跳转**：图 → 查看器；搜索图标 → 搜索页；「更多」→ 最近删除/隐藏相册/设置/刷新。

### 1.5.2 相簿

- 第一段「文件夹相册」：封面 + 名称 + 数量（点击 → 文件夹详情）。
- 第二段「我的相簿」：封面 + 名称 + 数量 + 「新建相簿」。
- 长按相簿 → 重命名 / 删除 / 设封面（在详情页菜单）。

### 1.5.3 文件夹

- 按 bucket 列出，封面 + 名称 + 数量；点击进入文件夹详情（同一套网格）。

### 1.5.4 音频

- 列表：标题、时长、大小；点击进播放器。

### 1.5.5 查看器（移植自 AvifViewer）

- **顶栏**：返回、文件名、格式徽标（如「动图」「HDR」）、旋转、删除、更多。
- **底栏**：分享、收藏、详细信息、（实况照片时）播放动态照片。
- **手势**：单指拖动平移（放大后）、双指缩放、双击放大/还原、左右边缘 48dp 滑动翻页、单击显隐控件。
- **更多菜单**：另存为、重命名、隐藏、设为相簿封面（相簿内）、删除。
- **信息面板**：尺寸、格式、位深、色彩、EXIF（机型/时间/GPS）、文件大小、路径、码率（视频）。

### 1.5.6 播放器（视频/音频）

- 画面 + 底部控制条（播放/暂停、进度、时间）、倍速、旋转、循环、缩放模式、轨道信息（容器/编码/码率/帧率）。

### 1.5.7 设置

分组顺序：外观（主题）→ 网格（列数 3–8、显示视频、排序）→ **查看器（AvifViewer）** → 媒体索引（全盘扫描）→ 隐私（隐藏相册 PIN）→ 权限 → 关于。

查看器分组包含：图片解码（自动/硬件/软件）、视频解码（自动/硬件/软件）、屏幕方向、HDR、全分辨率、实况循环、播放续播、书签、历史、调试日志。

### 1.5.8 回收站 / 隐藏相册 / 扫描补充

- 回收站：网格 + 恢复/彻底删除提示；隐藏相册：先 PIN/生物识别再进网格；扫描补充：只列全盘扫描发现、MediaStore 里没有的文件。

## 1.6 权限清单

| 权限 | 用途 | 是否必需 | 拒绝后果 |
| --- | --- | --- | --- |
| `READ_MEDIA_IMAGES`（33+） | 读图片 | 是 | 无法显示照片 |
| `READ_MEDIA_VIDEO`（33+） | 读视频 | 是 | 视频不显示 |
| `READ_MEDIA_AUDIO`（33+） | 读音频 | 否 | 音频页为空 |
| `READ_MEDIA_VISUAL_USER_SELECTED`（34+） | 部分授权 | 否 | 只能看到用户勾选的图 |
| `READ_EXTERNAL_STORAGE`（≤32） | 旧版权限 | 是（旧系统） | 同上 |
| `ACCESS_MEDIA_LOCATION` | 读取 EXIF GPS | 否 | 信息面板无 GPS |
| `USE_BIOMETRIC` | 隐藏相册解锁 | 否 | 退回 PIN |
| `MANAGE_EXTERNAL_STORAGE`（可选） | 全盘扫描 | 否（默认关闭） | 扫描补充功能不可用 |

**授权流程**（`util/Permissions.kt`）：按 SDK 分三代申请；`granted()` 只要任一读媒体权限为真即视为可用；`partial()` 判断 Android 14 的「只选几张」状态，首页顶部黄条提示，避免用户以为照片丢了。

## 1.7 可度量的验收标准

| 指标 | 目标 | 现状（真机 19,318 项） |
| --- | --- | --- |
| 冷启动到可交互 | ≤ 1.5s | 463ms（数据就绪） |
| 首屏 400 项 | ≤ 500ms | 151ms |
| 快速滚动卡顿率 | ≤ 5% | 3.26% |
| 快速滚动 p50 帧耗时 | ≤ 16ms | 7ms |
| 文件夹聚合（惰性） | ≤ 1s | 673ms / 21 个文件夹 |
| 缩略图失败率 | 0 | 0（修复前 61） |
| 崩溃 | 0 | 启动崩溃已修（PagingConfig 约束） |

---

# 2. 架构

## 2.1 分层

```
┌─────────────────────────────────────────────────────────────┐
│ UI 层  Compose                                               │
│  AppShell（路由栈 + 首页常驻 + 相簿选择/删除确认）             │
│  screens/*（时间流/相簿/文件夹/音频/设置/回收站/隐藏/搜索）     │
│  components/MediaGrid（分组网格 + 滚动条 + 双指列数）          │
│  av/ui/ViewerScreen · PlayerScreen（移植自 AvifViewer）       │
├─────────────────────────────────────────────────────────────┤
│ 状态层  GalleryViewModel（单 Activity 单 VM）                  │
│  Flow<PagingData>、StateFlow（prefs/albums/folders/scan）      │
│  操作：相簿增删改、收藏、隐藏、删除、列数、主题、扫描           │
├─────────────────────────────────────────────────────────────┤
│ 数据层                                                       │
│  MediaStoreRepo：查询/分页/写操作（回收站、收藏）              │
│  AlbumStore：相簿、隐藏、本地收藏（SQLite）                    │
│  LocalIndexStore：全盘扫描索引（SQLite）                       │
│  SettingsStore：偏好（DataStore Preferences）                 │
├─────────────────────────────────────────────────────────────┤
│ 解码层                                                       │
│  ImageRouter → 平台 ImageDecoder / AvifDecoder / HeicDecoder  │
│               Jxl / Tiff / Raw / SVG / SoftwareDecoders       │
│  BitmapBudget（位图预算）· NativePolicy（策略标定）            │
│  ThumbnailFetcher（三级缓存）                                 │
├─────────────────────────────────────────────────────────────┤
│ 系统                                                         │
│  MediaStore / MediaCodec / ExoPlayer / FileProvider / Biometric│
└─────────────────────────────────────────────────────────────┘
```

## 2.2 关键类职责

| 类 | 职责 | 不该做什么 |
| --- | --- | --- |
| `GalleryViewModel` | 唯一状态源：分页流、偏好、相簿/文件夹缓存、扫描状态、操作入口 | 不做解码、不持有 View、不直接操作 Cursor |
| `MediaStoreRepo` | 所有 MediaStore 读写：投影、过滤、keyset 分页、批量取、计数、删除/收藏 | 不感知 UI 语义（分组、列数） |
| `AlbumStore` | 相簿/隐藏/收藏三张表；URI 级去重 | 不查 MediaStore 内容 |
| `LocalIndexStore` | 全盘扫描索引表；扫描算法与去重 | 不改文件、不写 MediaStore |
| `SettingsStore` | 偏好持久化（DataStore），列数 3–8 强制夹取 | 不存大对象 |
| `ImageRouter` | 按格式与策略选解码器，统一 `DecodeOutcome` | 不负责显示 |
| `ThumbnailFetcher` | 缩略图：系统缩略图 → 平台 ImageDecoder → 采样解码 → 视频帧 | 不做全尺寸解码 |
| `MediaGrid` | 分组、预取、滚动条、列数手势 | 不查数据 |
| `AppNavigation` | 路由栈、首页常驻、覆盖层动画、共享网格状态 | 不做业务 |

## 2.3 线程模型

| 工作 | 线程/调度器 | 说明 |
| --- | --- | --- |
| UI 组合/布局/绘制 | 主线程 | 禁止任何 IO/大计算 |
| MediaStore 查询 | `Dispatchers.IO` | 所有 `repo.*` 方法都是 suspend + withContext(IO) |
| 数据库读写 | `Dispatchers.IO` | 三个 Store 均如此 |
| 图片解码 | `Dispatchers.Default`（ImageRouter 内部） | 大图解码不占主线程 |
| 缩略图 | Coil 的 `Dispatchers.IO.limitedParallelism(6)` | 并发 6，避免打满 IO 与内存 |
| 视频 | ExoPlayer 内部线程 + 主线程渲染 | 回调切回主线程更新状态 |

**约定**：任何可能超过 4ms 的主线程工作都必须搬走。日期分组曾因每条 `Calendar` 调用把主线程拖到 30fps，见 6.3。

## 2.4 启动时序（真机实测）

```
Application.onCreate
  ├─ AppLog 初始化（文件日志）
  ├─ AppContainer 构建（repo/albums/localIndex/settings/imageRouter）
  └─ Coil ImageLoader 装配（内存 20%，磁盘 256MB，并发 6）
Activity.onCreate
  ├─ vm.openIncoming(intent)       // 处理 VIEW/SEND
  └─ setContent { AgallaryTheme { AppRoot(vm) } }
GalleryViewModel.init
  ├─ 读隐藏 URI（AlbumStore）      // 小表，快
  ├─ ready = true                  // ← 首屏放行：463ms
  ├─ 异步 reloadAlbums()           // 不挡首屏
  └─ 观察 MediaStore ContentObserver
首屏
  └─ Pager(keyset) 第一页 400 项   // ← 151ms
```

**为什么相簿列表要放到 ready 之后**：它只影响「相簿」页，却会拖慢首屏；1.1.0 之前是同步的，用户感知为「点开先白一下」。

## 2.5 导航与状态保持

- 自定义路由栈 `mutableStateListOf<Route>`，不用 Navigation-Compose（少一个依赖，且需要「首页常驻」这种非常规行为）。
- `Route` 定义：`Home`、`AlbumDetail(id,name)`、`FolderDetail(bucketId,name)`、`Viewer(items,index,albumId?,hidden)`、`Search`、`Settings`、`Trash`、`Hidden`、`ScanExtras`。
- **首页常驻**：`AppNavigation` 始终组合 `HomeScaffold`，子路由以不透明覆盖层压在上面（`AnimatedVisibility` + 缩放淡入）。好处：返回不重建、位置/分页/缩略图缓存全在；代价：首页在后台仍占内存，覆盖层需要吞掉空白点击。
- 网格状态提升到 `AppNavigation`：`timelineGridState`、`albumGridStates[id]`、`folderGridStates[bucketId]`、`searchGridState`、`trashGridState`、`extrasGridState`。
- 返回键：`BackHandler(enabled = stack.size > 1)` 统一出栈并清空选择。

## 2.6 依赖与版本

| 依赖 | 版本 | 用途 |
| --- | --- | --- |
| Kotlin / AGP | 2.x / 8.x | 语言与构建 |
| Compose BOM | 2024.10.01 | UI |
| Paging | 3.3.2 | 分页 |
| Coil | 2.7.0 | 缩略图 |
| Media3 | 1.11.1 | 视频/音频 |
| nextlib-media3ext | 1.11.1-vvc | FFmpeg 软解兜底（VVC/AVS3/冷门容器，仅 arm64） |
| DataStore | 1.2.0 | 偏好 |
| ExifInterface | 1.3.7 | EXIF |
| Biometric | 1.1.0 | 隐藏相册 |
| avif-coder / jxl-coder / androidsvg / tiff | 3.0.0 / 2.4.0.5 / 1.4 / 3.0.0 | 软解 |

---

# 3. 数据层

## 3.1 MediaStore 访问

### 3.1.1 统一走 Files 集合

所有查询都用 `MediaStore.Files.getContentUri(VOLUME_EXTERNAL)`，不用 `Images/Video` 集合。原因：

- 一次查询拿到图片+视频+音频，少三次 IPC；
- `media_type` 在 Files 表里可用，能在 SQL 层过滤；
- 部分 ROM 对卷级 Uri（`getContentUri(volume)`）会抛 `Volume file not found`。

**踩坑**：不要拿 `images/media/<id>` 这种集合 Uri 去套 Files 的投影（没有 `media_type` 列），会崩——`itemOf()` 已改为按 id 到 Files 查，带 `volume_name`。

### 3.1.2 投影列

```kotlin
"_id", "_display_name", "mime_type", "media_type", "datetaken",
"date_added", "duration", "_size", "width", "height",
"bucket_id", "bucket_display_name", "relative_path", "volume_name",
"_data"          // 仅全盘扫描去重用；Android 10+ 其它用途不可依赖
+ "is_favorite"  // SDK >= 30
```

### 3.1.3 过滤与排序

```sql
is_pending = 0
AND is_trashed = 0            -- SDK >= 30
AND media_type IN (1,2,3)     -- 图片/视频/音频，按页面需要
ORDER BY COALESCE(datetaken, date_added*1000) DESC, _id DESC
```

- `datetaken` 大量为 NULL（尤其微信/下载图），必须 `COALESCE` 退回 `date_added*1000`，否则这些图永远排不进来。
- 排序字段是**表达式**，游标比较时必须 `CAST(? AS INTEGER)`：SQLite 里「数字 < 文本」恒为真，不加 CAST 会导致每页返回同一批。

### 3.1.4 keyset 分页协议（1.3.0 双向）

游标格式：`d:<时间>:<id>`（向下/更旧）或 `a:<时间>:<id>`（向上/更新）。

```kotlin
// 向下
(selection) AND (sort < CAST(? AS INTEGER)
   OR (sort = CAST(? AS INTEGER) AND _id < CAST(? AS INTEGER)))
ORDER BY sort DESC, _id DESC
LIMIT ?

// 向上（prepend）：条件取 >，排序取 ASC，取回后 reverse()
ORDER BY sort ASC, _id ASC
```

返回 `PageData(items, prevKey, nextKey, rawCount)`：

- `nextKey`：本页最后一条 → 下一页；
- `prevKey`：只有「向上取」且还有更多时才给，指向更新的一条；
- 首页 `prevKey = null`（已经在顶部）。

**为什么必须双向**：Paging 的 `maxSize` 会回收远端页。只有 nextKey 时，回收掉的头部无法重新取回——表现就是「滑到底再回顶部，最前面两年的照片消失，2023 年跑到最前，必须重启」。1.3.0 同时把 `maxSize` 提到 30000（19k 库约 5–8MB），双保险。

### 3.1.5 分页参数

```kotlin
PagingConfig(
    pageSize = 200,
    initialLoadSize = 400,
    prefetchDistance = 400,   // 提前两页
    maxSize = 30000,
    enablePlaceholders = false
)
```

**硬约束**：`maxSize >= pageSize + 2*prefetchDistance`。违反会直接抛
`IllegalArgumentException: Maximum size must be at least pageSize + 2*prefetchDist`，
而且是在 ViewModel 构造期抛——表现为「启动即闪退」，1.3.0 调试时踩过。

### 3.1.6 回收站

MediaProvider 默认把已删除项整个隐藏，只写 `is_trashed != 0` 查不到。必须：

```kotlin
bundle.putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
```

删除用 `MediaStore.createTrashRequest(...)`（进回收站，30 天可恢复），不是 `createDeleteRequest`（永久删除）。

### 3.1.7 收藏

- SDK 30+：系统 `is_favorite` 字段，写 `MediaStore.createFavoriteRequest`；
- 全版本：`AlbumStore.favorite_item` 本地表兜底，列表展示时取并集。

## 3.2 本地 SQLite

数据库文件：

- `albums.db`（`AlbumStore`）：相簿、相簿项、隐藏、本地收藏；
- `local_index.db`（`LocalIndexStore`）：全盘扫描索引。

### 3.2.1 albums.db

```sql
CREATE TABLE album(
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  name TEXT NOT NULL,
  cover_uri TEXT,
  sort_index INTEGER NOT NULL DEFAULT 0,
  created_at INTEGER NOT NULL
);

CREATE TABLE album_item(
  album_id INTEGER NOT NULL,
  media_uri TEXT NOT NULL,
  media_id INTEGER NOT NULL,
  volume TEXT NOT NULL,
  added_at INTEGER NOT NULL,
  PRIMARY KEY(album_id, media_uri)
);
CREATE INDEX idx_album_item_media ON album_item(media_uri);

CREATE TABLE hidden_item(media_uri TEXT PRIMARY KEY, added_at INTEGER NOT NULL);
CREATE TABLE favorite_item(media_uri TEXT PRIMARY KEY, added_at INTEGER NOT NULL);
```

设计要点：

- 相簿项存 **URI 字符串**，不存自增 id：MediaStore 重建后 id 可能变，URI 更稳；
- 主键 `(album_id, media_uri)` 天然去重，重复加入不会产生脏数据；
- `idx_album_item_media` 支撑「这张图在哪些相簿」的反查；
- 隐藏/收藏同样用 URI 主键。

### 3.2.2 local_index.db

```sql
CREATE TABLE local_media(
  path TEXT PRIMARY KEY,
  name TEXT NOT NULL,
  mime TEXT NOT NULL,
  kind TEXT NOT NULL,
  size INTEGER NOT NULL,
  mtime INTEGER NOT NULL
);
CREATE INDEX idx_local_mtime ON local_media(mtime DESC);
```

扫描上限 `MAX_FILES = 200_000`，避免极端目录（如解压出来的几十万小文件）把索引撑爆。

## 3.3 偏好（DataStore）

| Key | 类型 | 默认 | 说明 |
| --- | --- | --- | --- |
| `theme_mode` | Int | 0（跟随系统） | 0/1/2 = 系统/浅色/深色 |
| `theme_style` | String | 缺省 = `GLASS` | `GLASS`（毛玻璃，默认，老用户升级也是它）/ `SOLID`（纯色，即 1.3.0 的样子） |
| `reduce_effects` | Bool | false | 降低特效：关实时模糊与装饰性动效 |
| `grid_columns` | Int | 3 | 强制 `coerceIn(3, 8)` |
| `show_videos` | Bool | true | 时间流是否混排视频 |
| `newest_first` | Bool | true | 排序方向 |
| `hidden_pin_hash` | String? | null | `SHA-256("agallary:" + pin)` |
| `full_scan_enabled` | Bool | false | 全盘扫描开关 |

查看器自己的偏好走另一份 DataStore（`com.agallary.av.data.SettingsStore`），字段与 AvifViewer 一致：`strategy`、`videoDecode`、`screenOrientation`、`themeMode`、`hdrEnabled`、`fullResolution`、`motionPhotoLoop`、`resumePlayback`、`bookmarksEnabled`、`historyEnabled`、`debugLogging`。设置页直接写这份 store，改完立即生效。

## 3.4 FileProvider 与临时文件

- **唯一授权**：`${applicationId}.files`，配置在 `res/xml/file_paths.xml`：
  `external-path`、`root-path`、`cache-path`、`files-path`、`external-files-path`。
- 临时文件：
  - 实况视频：`cacheDir/motion/motion_<ts>.mp4`，只保留最近 3 条（避免正在播放的文件被删）；
  - 另存/分享：`cacheDir` 下临时文件。
- **禁止**再注册第二个 `FileProvider`。两个同 class 的 provider 会让 `getUriForFile` 拿到错 authority，实况播放报
  `The authority ... does not match the one of the contentProvider ...`。

## 3.5 全盘扫描（可选功能）

目标：补上 MediaStore 没收录的文件（其它应用私有目录、刚拷进来还没扫描的、被 ROM 漏掉的）。

流程：

1. 用户在设置里打开开关 → 检查 `Environment.isExternalStorageManager()`；
2. 没有权限则跳 `ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION`（带 package Uri，失败再退回不带参）；
3. 扫描根目录：`Environment.getExternalStorageDirectory()` + `getExternalFilesDirs()` 的公共根；
4. 遍历时跳过：`Android/data`、`Android/obb`、`.thumbnails`、隐藏目录、`node_modules` 等；
5. 只收扩展名在白名单里的文件（jpg/jpeg/png/webp/heic/avif/gif/mp4/mkv/mp3/flac…）；
6. 与 MediaStore 已知路径（`_data` 集合）比对，只保留「系统没有的」；
7. 写入 `local_media`，超过 20 万条停止；
8. 时间流是否合并：先 `count()` 估算，`MediaStore + 本地 <= 15000` 才做内存合并，否则时间流仍走 keyset，补充项在「扫描补充」页看。

**规模判断**（1.3.0 新增）：先查一次 `_id` 单列计数（19k 约 100ms），再决定是否全量读取。之前是「先全量读 19k（1.1s）再发现太大跳过」，白花 1 秒。

## 3.6 数据一致性与刷新

- `ContentObserver` 监听 `MediaStore.Files` 的变更（增删改），收到后 `refresh()`：`tick++` 让 Pager 重建，并重算隐藏/收藏。
- 分页流用 `flatMapLatest { Pager(...).flow }.cachedIn(viewModelScope)`：配置变化/页面重建不重新查。
- 文件夹聚合惰性：启动不算，进入「相簿/文件夹」页时 `ensureFoldersLoaded()`，结果缓存在 `_folders`；媒体变更后置空重算。

---

# 4. 解码与渲染

## 4.1 格式矩阵

| 格式 | 探测 | 解码通道 | 备注 |
| --- | --- | --- | --- |
| JPEG / PNG / WebP / BMP | 魔数 | 平台 `ImageDecoder`/`BitmapFactory` | 大图按预算采样 |
| GIF / 动态 WebP | 魔数 + 帧数 | `AnimatedImageDrawable` | 查看器可暂停/继续 |
| AVIF | `ftyp` + `avif/avis` brand | 平台硬解 → libavif 软解 → 直连 MediaCodec | 8K 图很常见，见 4.3 |
| HEIC / HEIF | `ftyp` + `heic/heix/mif1` | 平台 → `HeicDecoder`（libheif） | iPhone 照片 |
| JPEG XL | `0xFF0A` / 容器 | `jxl-coder` | 含动画 JXL |
| TIFF | `II*\0` / `MM\0*` | `TiffDecoder`（自包含） | 多页取首页 |
| RAW（CR2/NEF/ARW/DNG/RAF） | TIFF 家族 + 厂商 tag | `RawDecoder`（LibRaw，落临时文件） | 只解预览/半尺寸，全尺寸很慢 |
| SVG | `<svg` | `androidsvg` | 按 viewport 渲染 |
| 视频 | 容器嗅探 | Media3（硬解优先）+ FFmpeg 兜底 | VVC/AVS3 走 nextlib |

**格式探测顺序**：先看文件头魔数，再看 `ftyp` brand，最后才看扩展名。`content://` 的 Uri 往往没有扩展名，不能靠后缀判断。

## 4.2 解码决策

入口：`ImageRouter.decode(bytes, strategy, budget, dir)`，返回 `DecodeOutcome`（bitmap/动画 drawable、源尺寸、真实格式、通道、耗时、错误）。

三种策略：

- **AUTO**：先按设备标定结果选（`NativePolicy` + `ChannelCalibration`：首次使用各跑一次原生/软解，记录耗时，之后优先快的那条）；
- **NATIVE（硬件解码）**：优先系统 `ImageDecoder`；失败或超限时尝试直连 `MediaCodec`（`DirectStillDecoder`）；
- **SOFTWARE（软件解码）**：libavif/libheif/jxl 等，兼容性最好，大图/宽色深都能解。

**预算**（`BitmapBudget`）：按进程可用内存计算画布上限（示例日志 `画布位图上限：100MB`）。超过上限时：

1. 降低采样（`setTargetSampleSize`）；
2. 仍超则降位深（ARGB_8888 → RGB_565）；
3. 再不行才报错，而不是 OOM 崩掉。

**通道标定日志**示例：

```
系统 AV1 解码器声明：c2.qti.av1.decoder=8192x8192 (hw) ... → 最大单边 8192px，硬件解码器=有
通道标定：原生 261ms、软解 300ms → AUTO 优先原生
```

## 4.3 缩略图

`ThumbnailFetcher` 的四级兜底：

```
1. ContentResolver.loadThumbnail(uri, Size(512,512))   // 系统缩略图，最快
2. ImageDecoder + setTargetSampleSize                  // 平台能解的格式（含 AVIF/HEIF）
3. BitmapFactory 采样解码（inSampleSize 逐级减半）      // 平台缩略图失败时
4. MediaMetadataRetriever.getFrameAtTime               // 视频封面
```

**真实案例（必须记住）**：真机上有 61 张「image/jpeg」实际是 **8192×6144 的 AVIF**。第 1 步系统缩略图失败、第 3 步 BitmapFactory 解不出 AV1，于是出现灰格子。补了第 2 步（平台 `ImageDecoder` + 目标尺寸 512）后失败数降到 **0**——解码器让硬件按目标尺寸解，不会真的分配 8192² 的位图。

**缓存**：Coil 内存 20% + 磁盘 256MB；请求按当前列数计算目标像素（8 列时 135px，3 列时 360px），并设 `RGB_565`、`Precision.INEXACT`、关闭 crossfade；`ImageRequest` 用 `remember(item.uri, thumbSize)` 复用，避免每次重组重建。

## 4.4 查看器

移植自 AvifViewer（`com.agallary.av`），能力：

| 能力 | 实现 |
| --- | --- |
| 双指缩放/双击/平移 | `ZoomableImage`（自绘 matrix，边界回弹） |
| 旋转 | 0/90/180/270，绕视图中心旋转，视频同步转 |
| 翻页 | 屏幕左右各 48dp 边缘滑动（中间区域留给缩放手势） |
| 格式徽标 | 动图/HDR/实况 |
| 另存为 | SAF `CreateDocument`，可选格式/质量 |
| 重命名 | MediaStore 更新 `DISPLAY_NAME`（需 `createWriteRequest`） |
| 分享 | `ACTION_SEND_MULTIPLE` + `FLAG_GRANT_READ_URI_PERMISSION` |
| 信息面板 | EXIF、尺寸、位深、色彩、码率、路径、直方图 |
| 实况 | 见 4.6 |
| 沉浸式 | 隐藏状态栏/导航栏，退出恢复 |

**手势冲突处理**：缩放手势会消费横向拖动，因此不能直接套 Pager；边缘滑动是折中方案，代价是中间区域不翻页。

## 4.5 视频/音频播放

- `PlayerScreen`：Media3 `ExoPlayer` + `PlayerView`（SurfaceView），播放/暂停、进度、倍速（0.25–4x）、旋转、循环、缩放模式（FIT/FILL/ZOOM）。
- 轨道信息：`MediaProbe` 解析容器/编码/分辨率/码率/帧率；容器没写码率时用「文件大小/时长」估算。
- 解码：硬解优先；设备不支持（VVC/AVS3）时由 nextlib 的 FFmpeg 扩展兜底（仅 arm64 生效）。
- 续播：`ResumeStore` 记录每个 URI 的播放位置，设置可关。

## 4.6 实况照片（最容易踩坑的一块）

### 4.6.1 文件结构

一张 JPEG，**末尾追加一段 MP4/AV1 视频**。两代写法：

- 一代：XMP `GCamera:MicroVideoOffset` = 从末尾倒数的字节数；
- 二代：XMP `Container:Directory` + `Item:Length`（Motion Photo v2）。

### 4.6.2 检测算法（`MotionPhoto.detect`）

不依赖 XMP：扫描文件里的 `ftyp`，校验：

1. `ftyp` 前 4 字节是合法 box 长度；
2. 长度不越界；
3. brand 属于 `isom/iso2/iso4/iso5/iso6/mp41/mp42/avc1/hev1/hvc1/qt/M4V`。

三件事同时成立才认。JPEG 熵编码数据里偶然出现的概率可忽略。XMP 只用于加速与校准。扫描上限 64MB。

检测结果 `Segment(offset, length)`，示例日志：

```
实况照片：检测到内嵌视频 708165 字节（偏移 3058992）
```

### 4.6.3 抽取与播放

1. `MotionPhoto.extract()` 把 segment 写成 `cacheDir/motion/motion_<ts>.mp4`；
2. 用 `FileProvider.getUriForFile(context, "${packageName}.files", file)` 生成 content Uri；
3. `MotionPhotoPlayer` 用 Media3 播放，覆盖在照片位置上（容器尺寸 = 照片显示矩形，按视频比例算），支持缩放/旋转/平移跟随照片；
4. 首帧就绪回调 `onReady` 收掉加载转圈；播完回调 `onFinished`，`motionPhotoLoop` 打开时 `REPEAT_MODE_ONE` 循环。

### 4.6.4 两个必须记住的坑

| 坑 | 现象 | 原因 | 修复 |
| --- | --- | --- | --- |
| provider 未注册 | `Couldn't find meta-data for provider with authority ...files` | 只注册了 `.fileprovider` | 注册 `.files`（最终只保留一个） |
| 两个同 class provider | `The authority ...files does not match ... .fileprovider` | FileProvider 授权串台，播放器读流被安全异常打断，UI 静默回静态图 | 全应用只保留一个 FileProvider |

第二个坑的迷惑性在于：抽取日志是成功的（文件写出来了），只有播放器读的时候才炸，所以表现为「点了没反应」。

5. **起播慢**：AV1 软解要 5–8 秒（模拟器），期间黑屏无反馈。1.3.0 加了 `motionStarting` 转圈，`onReady` 才收。

## 4.7 内存与 OOM 防护

- 位图预算：见 4.2；
- 缩略图并发 6，避免几十张同时解码；
- 分页缓存 `maxSize=30000`，19k 项约 5–8MB（MediaItem 是轻量数据类）；
- 查看器一次只解一张；翻页时释放上一张（`DisposableEffect`）；
- 大图解码失败重试一次（降采样），仍失败走 `ErrorState`，不崩。

---

# 5. UI 层

## 5.1 网格（MediaGrid）

### 5.1.1 条目模型

```kotlin
sealed interface GridEntry {
    data class Header(val key: String, val label: String, val count: Int, val year: Int)
    data class Cell(val item: MediaItem, val index: Int)
}
```

分页数据 → 组头+格子，组头用 `GridItemSpan(maxLineSpan)` 整行。

### 5.1.2 增量分组（性能关键）

每次翻页都对全部已加载项重算日期会让主线程掉到 30fps。`appendGridEntries()` 只重排「最后一个日期组及其之后」：

```
旧条目: [H(11-21), C, C, H(11-20), C ... C]
新一页到来 → 找到最后一个 Header 的下标 → 保留它之前的所有条目
→ 从这个 Header 的起始项开始重新分组（因为最后一天可能跨页）
```

复杂度从 O(已加载) 降到 O(新增 + 最后一天)。

### 5.1.3 预取

分组条目绕过了 Paging 的 `items()` 扩展，必须手动触发：

```kotlin
snapshotFlow { PrefetchSignal(first, last, total, itemCount, appendState) }
  .collect { s ->
      if (s.itemCount <= 0) return@collect
      if (s.first in 0..30) items.get(0)              // 顶部：触发 prepend
      if (s.last >= s.total - 30) items.get(s.itemCount - 1)  // 底部：触发 append
  }
```

**两个细节**：

- 必须把 `itemCount` 放进信号：新一页到达后用户停在底部，没有滚动事件，不重新触发就永远不加载下一页；
- 必须访问 `items.get(0)`：不碰头部，Paging 永远不会 prepend，回顶就是「照片消失」。

### 5.1.4 快速滚动条

几何：

- 轨道铺满可用高度（上下各 12dp 内边距），宽 4dp，外层 12dp 柔光；
- 拇指高度 = `max(56dp, 轨道 × 可见项/总项)`；
- 拖动映射：`frac = (y - 拇指高/2) / (轨道高 - 拇指高)`，与视觉完全一致；
- 触摸热区 40dp，按下即跳；
- 拇指画阴影 + 1dp 描边，颜色取 `onSurface`，黑白主题都适配。

年份分界：遍历组头，年份变化处记录比例位置，在轨道上画 7dp 短横线。

年份提示：拖动时在滚动条左侧（全宽容器里，不在 40dp 容器内）浮出横向胶囊「2026年」，700ms 后自动消失。**注意**：早期把它放在滚动条容器里，被挤成竖排文字。

手势：`pointerInput(entries.size)`，key 不能含 `thumbH`（拖动中可见项变化会让拇指高度变，key 一变手势就被取消）。

### 5.1.5 双指列数

- `awaitEachGesture` + `PointerEventPass.Initial`，只有按下指针 ≥2 才计算 zoom 并消费；
- `zoom > 1.25` 列数 -1，`zoom < 0.8` 列数 +1，范围 3–8；
- 改完触发一次 0.985→1 的 200ms 回弹（`Animatable`），避免生硬跳变。

## 5.2 主题

两种风格（`ui/theme/Theme.kt`、`Glass.kt`），设置页「外观」切换：

- **纯色 SOLID**：配色与 1.3.0 完全相同——深色主色 `#7BD8B4`、背景 `#0F1113`、表面 `#16181B`；浅色主色 `#00695C`、背景 `#F7FAF8`。栏位不透明，底部是 M3 NavigationBar。
- **毛玻璃 GLASS（默认）**：背景 `#0B0D10`/`#F3F6F5` 上叠两团柔和色光（青绿 + 蓝）；顶栏与悬浮导航胶囊用 Haze 实时模糊背后滚过的内容。
  - 着色下限（保证文字 ≥ 4.5:1，按"纯白内容在深色玻璃下 / 纯黑内容在浅色玻璃下"最坏情况算）：模糊时深色 0.80、浅色 0.76；无模糊回退 0.94/0.95；弹窗 0.86/0.88（回退 0.97）。
  - 玻璃边缘：深色 白 10% 发丝线，浅色 黑 7% 发丝线 + 上沿白色高光渐变。
  - 模糊只用在"压在内容上方"的栏位/胶囊/面板上（`glassSurface`），**绝不用在格子上**；网格内部的小浮层（年份气泡）用不透明度 0.92 的静态玻璃色（`glassPill`）。
  - 实时模糊开启条件：GLASS 且 API ≥ 32（与 Haze 默认一致，31 有 RenderNode 失效问题）且非省电模式、非低内存设备、未开「降低特效」；否则回退到不模糊的高不透明度着色。日志 `[Theme] style=… blur=…`。
  - 弹窗/底部面板（独立窗口，窗口内模糊够不到）：打开期间把应用根节点 `Modifier.blur(18dp)`，弹窗本身是半透明玻璃色（`RegisterModal()` 计数）。
  - 视频播放器控件、实况播放时的查看器顶栏：不模糊（TextureView 每帧变化），用回退着色。
- 布局：所有页面改为 `GlassScaffold`——内容铺满全屏，Scaffold 的 padding 作为网格/列表的 `contentPadding`，内容从栏位下方经过；快速滚动条、年份气泡、空状态、追加转圈都按 contentPadding 让开栏位。
- 全部颜色走 `MaterialTheme.colorScheme` / `LocalGlass`，不写死白色。

## 5.3 动画

统一令牌在 `ui/theme/Motion.kt`：时长 SHORT 150 / MEDIUM 250 / LONG 350ms；曲线 Standard `(0.2,0,0,1)`、EmphasizedDecelerate（进入）、EmphasizedAccelerate（离开）；弹簧 press / pop / indicator。不再在各处写 tween 字面量。

| 场景 | 实现 | 令牌 |
| --- | --- | --- |
| 打开查看器 | 覆盖层 `AnimatedContent`（targetState = 组合期的栈顶 route，contentKey = navToken）：fadeIn + scaleIn(0.92) | enter MEDIUM/LONG |
| 关闭查看器 | fadeOut + scaleOut(0.96)，下面那页直接在底下（zIndex −1） | exit |
| 进入/退出详情页 | 沿 X 轴共享轴：位移 1/6 宽 + 淡入；返回位移 1/8 + 淡出 | enter / exit |
| 详情页上再开查看器 | 下面那页 `KeepUntilTransitionsFinished`，不露出首页 | — |
| 底部页签切换 | Material fade-through：旧页 90ms 淡出，新页延迟 90ms 淡入 + 0.97→1 | 210ms Standard |
| 顶栏 普通 ↔ 多选 | `AnimatedContent` 纵向错位淡入；「已选择 N 项」数字纵向滚动 | titleSwap |
| 底栏 导航 ↔ 操作条 | 从底部滑入/滑出 | barSwap |
| 悬浮导航指示器 | 一块胶囊在各项之间弹簧滑动；图标实心/描边 Crossfade | indicator spring |
| 按压反馈 | `Modifier.pressScale`（Animatable 只在 graphicsLayer 里读，不重组）：导航项、操作项、相簿卡、文件夹/音频行 | press spring |
| 查看器顶栏/程序坞 | 单击画面滑入/滑出（顶栏向上、程序坞向下 + 缩放） | chromeTop/Bottom |
| 播放器控件 | 淡入淡出 | SHORT / exit |
| 弹窗背景模糊 | 0 ↔ 18dp | MEDIUM |
| 年份气泡 | 从滚动条一侧 scaleIn(0.8) + 淡入，收起保留最后文字 | pop / exit |
| 多选勾选 | 只在多选模式组合：遮罩淡入、勾选圆点弹出（首次组合不播） | pop |
| 列数变化 | `Animatable` 0.985→1 | MEDIUM |
| 缩略图 | 无 crossfade、无逐格动画、无逐格裁剪（滚动热路径，见 6.5） | — |

「降低特效」关闭按压缩放、气泡弹出等装饰动效；系统「动画时长缩放」由 Compose 自动遵守。

## 5.4 多选与操作栏

- 长按进入选择，`SelectionController`（`SnapshotStateMap<uri, item>`）驱动格子上的勾选与蒙层；
- 选择态下点击=切换选中，顶栏变「已选择 N 项 / 取消」，底部操作栏：分享、加入相簿、收藏、隐藏、删除；
- 删除统一走系统确认（`createTrashRequest`），返回后清空选择并刷新。

## 5.5 无障碍与国际化

- 所有图标有 `contentDescription`；
- 文字全部走资源或常量，预留 `zh/en`（`resourceConfigurations`）；
- 点击目标 ≥ 48dp（滚动条 40dp 热区是例外，但它是辅助控件，主操作仍可点缩略图）；
- 深色主题对比度满足 WCAG AA（文字 `#E2E3E5` on `#0F1113`）。

---

# 6. 性能

## 6.1 怎么测

| 指标 | 方法 |
| --- | --- |
| 首屏耗时 | 日志 `[App] 数据就绪` → `[MediaStore] page loaded: 400/400` 的时间差 |
| 滚动卡顿 | `adb shell dumpsys gfxinfo <pkg> reset` → 滚动 → `dumpsys gfxinfo` 看 Janky frames / p50 / p90 |
| 文件夹聚合 | 日志 `文件夹聚合：N 个，耗时 Xms` |
| 缩略图失败 | 日志 `[Thumb] 缩略图失败` 计数 |
| 启动全流程 | `am start -W` 的 TotalTime + 应用内首帧日志 |

**注意**：gfxinfo 的统计包含注入事件本身的开销，测试时固定滑动次数（本文件的数据均为 4–5 次、每次 120–150ms 的滑动）。

## 6.2 真机基线（Redmi 25102RKBEC / Android 17 / 19,318 项）

| 指标 | 1.2.0 之前 | 1.3.0 |
| --- | --- | --- |
| 进程启动 → 数据就绪 | 463ms | 463ms |
| 数据就绪 → 首屏 400 项 | 120/页，翻 4 页 | **151ms / 400 项** |
| 滚动（首次下滑）p50 | 32ms | **7ms** |
| 滚动 Janky | 24/110 = **21.8%** | 9/276 = **3.26%** |
| 滚动 p90 | 125ms | **26ms** |
| 文件夹聚合（21 个） | 位于启动路径 | **673ms（惰性）** |
| 缩略图失败 | 61 条 | **0 条** |
| 缓存区滚动（同一屏来回） | p50 6ms、0% janky | 同左（说明瓶颈不在渲染，在首次加载） |

## 6.3 踩过的性能坑（按影响排序）

| # | 做法 | 后果 | 正确做法 |
| --- | --- | --- | --- |
| 1 | 启动时算文件夹聚合（全表 + 每行 16 列 + 每列 `getColumnIndex` + 每行构造对象） | 19k 项首屏白屏十几秒 | 惰性聚合；只取 7 列；`CursorCols` 一次解析；只为每个 bucket 造 1 个封面 |
| 2 | 日期分组每条调两次 `Calendar` | 2 万条 = 4 万次对象创建，滚动掉帧 | `java.time` 纯计算 `dayKey()` |
| 3 | 每次翻页重建全部条目 | O(n) 重算，p50 从 7ms 涨到 93ms | `appendGridEntries()` 增量重排最后一天 |
| 4 | 滚动停止后批量预热 40 张缩略图 | Coil 队列被打满，反而更卡 | 删除该逻辑；靠 Paging 预取 + Coil 缓存 |
| 5 | 分页源 `loadSize.coerceAtMost(120)` | 配置的 400/200 全失效，460 项要翻 4 页 | 直接用 `params.loadSize` |
| 6 | 预取只监听底部 | 回到顶部不补页，照片「消失」 | 同时访问 `items.get(0)` |
| 7 | `maxSize` 太小 + 只有 nextKey | 头部页被回收后不可恢复 | 双向游标 + `maxSize=30000` |
| 8 | 缩略图固定请求 420px | 8 列时浪费 4 倍解码量 | 按列数算目标像素 |
| 9 | 滚动条放在 40dp 容器里 | 年份提示被挤成竖排 | 提示渲染在网格全宽层 |
| 10 | 把 `thumbH` 放进 `pointerInput` 的 key | 拖动中手势被取消 | key 只留 `entries.size`，尺寸现算 |

## 6.4 复测方法（可复现）

```bash
adb shell am force-stop com.agallary.debug
adb shell am start -n com.agallary.debug/com.agallary.MainActivity
sleep 12
adb shell dumpsys gfxinfo com.agallary.debug reset
for i in 1 2 3 4 5; do adb shell input swipe 600 2100 600 700 120; done
sleep 2
adb shell dumpsys gfxinfo com.agallary.debug | grep -E "Total frames|Janky|percentile"
```

## 6.5 性能守则（改代码前必读）

1. **启动路径只做三件事**：开库、读隐藏列表、放行首屏。其它全部异步或惰性。
2. **任何 O(全库) 的操作都要有「规模判断」**：先 `count()`，再决定要不要全量。
3. **组合期不写状态、不做 IO**：`remember` 里只做纯计算；写状态用 `LaunchedEffect`。
4. **列表推导必须可增量**：新增页只处理新增部分，不要 `map` 全量。
5. **图片请求要 `remember`**：`ImageRequest` 按 `(uri, size)` 记忆化。
6. **手势 key 不要包含会在手势中变化的量**。
7. **不要为了「预加载」把队列打满**：Coil 并发 6 已经够，额外 enqueue 会适得其反。

---

# 7. 构建与发布

## 7.1 环境

| 项 | 版本 |
| --- | --- |
| JDK | 17 |
| Gradle / AGP | 8.x |
| Android SDK | compileSdk 36、build-tools 36 |
| 设备 | 真机 arm64（推荐）；模拟器 x86_64 用 debug 包 |

## 7.2 常用命令

```bash
cd D:/TEMP/1/Andriod/Agallary

gradle assembleDebug          # 调试包（arm64 + x86_64）
gradle assembleRelease        # 正式包（仅 arm64、R8、已签名）
gradle clean assembleDebug    # 增量产物异常时先清
```

> 本项目用系统 `gradle`（不是 `./gradlew`）；如果 Kotlin 守护进程崩溃过，构建产物可能损坏（表现为启动即闪退），此时必须 `clean`。

## 7.3 签名与混淆

- 签名配置在 `app/build.gradle.kts` 的 `signingConfigs.release`，keystore 在 `keystore/agallary-release.jks`；
- 口令明文写在构建脚本里（个人项目取舍；要开源务必移到 `keystore.properties` 并忽略）；
- release 开启 `isMinifyEnabled` + `isShrinkResources`，规则在 `app/proguard-rules.pro`；
- 混淆后如果崩溃栈不可读，用 `mapping.txt`（`app/build/outputs/mapping/release/`）反解。

## 7.4 产物

| 文件 | 用途 | 大小 |
| --- | --- | --- |
| `dist/A相册-1.3.0.apk` | 真机安装 | 约 34MB |
| `dist/A相册-1.3.0-debug.apk` | 模拟器/调试 | 约 98MB |

体积主要来自：nextlib FFmpeg（VVC）、libavif/libheif/jxl 的 so、Compose。debug 包不裁剪 + 双 ABI，所以接近 100MB。

## 7.5 安装与真机调试

```bash
# USB
adb install -r -t dist/A相册-1.3.0-debug.apk

# 无线调试（端口在「开发者选项 → 无线调试」里看，锁屏/重开都会变）
adb connect 192.168.x.x:<port>
adb -s 192.168.x.x:<port> install -r -t dist/A相册-1.3.0-debug.apk
```

**小米/红米注意**：

- 需要打开「USB 安装」与「USB 调试（安全设置）」，否则 `adb install` 返回空错误；
- 无线调试端口会变；本机 adb 服务若随命令退出，连接会断，建议把「连接 + 安装 + 启动」写在同一条命令里；
- MIUI 可能限制第三方应用读 logcat，排查时优先读应用内日志：
  `adb exec-out run-as com.agallary.debug cat files/log/agallary.log`。

## 7.6 iOS

本项目是纯 Android（Compose + MediaStore + Media3），**没有 iOS 版本**。若要做 iOS，需要重写：相册访问（PhotoKit）、解码（ImageIO + libavif）、播放（AVPlayer），不建议直接套 Flutter。

---

# 8. 测试与验收

## 8.1 用例矩阵

| 模块 | 用例 | 预期 |
| --- | --- | --- |
| 权限 | 首次启动拒绝 | 显示权限页，「去授权」可再次申请 |
| 权限 | Android 14 只选 3 张 | 顶部黄条提示，列表只有 3 张 |
| 浏览 | 冷启动 | ≤1s 出现首屏，无白屏 |
| 浏览 | 连续下滑 20 屏 | 每页衔接无「转圈等半天」，无重复/丢项 |
| 浏览 | 滑到底再回顶 | 顶部仍是最新照片（19k 库） |
| 浏览 | 双指捏合 | 3↔8 列切换，位置不跳 |
| 浏览 | 拖动滚动条 | 年份胶囊跟随，落点月份正确 |
| 相簿 | 新建/重命名/删除/设封面 | 立即生效，重启后仍在 |
| 相簿 | 一张图加入两个相簿 | 两个相簿都能看到，移出一个不影响另一个 |
| 查看 | 打开 AVIF 8K（8192×6144） | 能解码，不 OOM |
| 查看 | 打开 HEIC/RAW/SVG | 正常显示，信息面板格式正确 |
| 查看 | 旋转 90° 后视频播放 | 视频同步旋转，不拉伸 |
| 查看 | 边缘滑动翻页 | 上一张/下一张，位置保持 |
| 实况 | 小米 MVIMG（AV1 内嵌） | 点播放出现转圈 → 播放 → 点击停止 |
| 整理 | 删除 | 系统弹确认，进回收站，可恢复 |
| 整理 | 隐藏 | 从时间流消失，隐藏相册可见，需 PIN |
| 系统 | 其它应用「打开方式」 | 直达查看器 |
| 系统 | 分享到本应用 | 直达查看器 |
| 稳定性 | 快速滑动 + 打开大图 + 返回 ×20 | 无崩溃、无 OOM |

## 8.2 证据索引

截图在 `dist/shots/`，命名规则：`序号-场景.png`。

| 编号 | 内容 |
| --- | --- |
| 41 / 47 | AvifViewer 查看器 / 播放器 |
| 46 | 系统「打开方式」直达查看器 |
| 48 / 64 | 相簿按文件夹 / 相簿内滚动条 |
| 49 / 50 | 全盘扫描开关 / 扫描补充 |
| 61 / 62 | 首屏 400 项 / 滚动条与年份气泡 |
| 63 | 返回保留位置 |
| 65 / 66 | 双指 4 列 / 回到 3 列 |
| 70–72 | 真机首屏 / 缩略图修复 |
| 80–90 | 真机回顶、滚动条、年份胶囊 |
| 95–98 | 实况打开与播放（自造 H.264 样本） |
| 105 / 108 | 实况播放成功（测试图案 / 用户真实 MVIMG） |
| 111 | 实况起播转圈 |

日志关键字：`[App] 数据就绪`、`page loaded`、`文件夹聚合`、`[Scan]`、`实况照片：`、`[Thumb] 缩略图失败`、`实况播放：state=`。

## 8.3 已知限制

- 滚动条拖动起点若落在屏幕最顶部（状态栏手势区），会被系统下拉通知栏截走；
- 转场动画只能靠录屏/连续帧判断，静态截图无法证明；
- 模拟器 AV1 软解只有 3fps、起播 5–8 秒，属模拟器限制，真机有硬解；
- RAW 只解预览/半尺寸，全尺寸很慢且吃内存；
- 全盘扫描需要敏感权限，默认关闭。

---

# 9. 排障手册

## 9.1 日志

- 应用内文件：`files/log/agallary.log`，按进程分段（`===== 进程启动 =====`），含时间、级别、线程；
- logcat tag：`Agallary`；
- 关键级别：`I` 正常、`W` 可恢复异常、`E` 功能失败（带异常 message）。

## 9.2 常见问题对照表

| 症状 | 日志关键字 | 原因 | 处理 |
| --- | --- | --- | --- |
| 启动即闪退 | `Maximum size must be at least pageSize + 2*prefetchDist` | PagingConfig 不合法 | `maxSize >= pageSize + 2*prefetchDistance` |
| 启动白屏很久 | `文件夹聚合` 出现在启动后立即 | 聚合被放回启动路径 | 改回 `ensureFoldersLoaded()` |
| 滑到底不加载 | 无新的 `page loaded` | 预取信号没带 `itemCount` / 没访问末项 | 见 5.1.3 |
| 回顶照片消失 | `page loaded` 里 `prev=top` 且没有 `key=a:` | 只有单向游标 / 头部页被回收 | 双向游标 + `maxSize` |
| 缩略图灰块 | `[Thumb] 缩略图失败` | 平台解不了（大 AVIF/HEIF） | 走 `ImageDecoder` 降采样（4.3） |
| 实况点了没反应 | `抽出视频失败 Couldn't find meta-data ...` | provider 未注册 | 注册 `.files` |
| 实况仍无反应 | `authority ... does not match ...` | 两个同 class provider | 只保留一个 |
| 实况起播慢 | `state=BUFFERING` 反复 | 软解大分辨率视频 | 真机硬解；或降低分辨率 |
| 视频黑屏有声音 | `PlaybackException ERROR_CODE_DECODER_INIT_FAILED` | 设备不支持该编码 | nextlib FFmpeg 兜底；或转码 |
| 删除无效 | `[Delete] 无法发起删除确认` | 未拿到 `createTrashRequest` 权限/URI | 检查 URI 是否来自 MediaStore |
| 隐藏相册打不开 | `[Hidden] PIN 校验失败` | PIN 错 / 生物识别取消 | 重试或清除应用数据（会丢相簿） |
| adb 装不上 | 空错误 | 小米未开「USB 安装」 | 开发者选项打开 |
| 无线调试频繁断 | `device not found` | adb 服务随命令退出 / 端口变化 | 连接+操作用同一条命令 |

## 9.3 诊断命令

```bash
# 应用内日志
adb -s <serial> exec-out run-as com.agallary.debug cat files/log/agallary.log

# 退出原因（崩溃/被杀）
adb shell dumpsys activity exit-info com.agallary.debug

# 崩溃栈（部分 ROM 的 logcat 被限制时）
adb shell dumpsys dropbox --print | grep -A 40 agallary

# 帧率
adb shell dumpsys gfxinfo com.agallary.debug

# 媒体库规模
adb shell "content query --uri content://media/external/images/media --projection _id | wc -l"
```

## 9.4 排查顺序（建议）

1. 先看应用内日志最后 50 行，确认是「数据没来」还是「UI 没画」；
2. 再看 `page loaded` / `文件夹聚合` 的耗时，判断是不是性能问题；
3. 崩溃看 `exit-info` / `dropbox`，拿 `Caused by` 第一行；
4. 只有 UI 异常时才去抓 gfxinfo 与截图。

---

# 10. 代码索引

行数为当前工作副本统计（含注释与空行）。`【已废弃】` 的文件确认无引用，可在 V2 删除。

| 文件 | 行数 | 职责 |
| --- | ---: | --- |
| `AgallaryApp.kt` | 75 | Application：初始化日志、AppContainer（repo/albums/localIndex/settings/imageRouter）、Coil ImageLoader |
| `MainActivity.kt` | 36 | 唯一 Activity：edge-to-edge、处理 VIEW/SEND 外部 Uri、挂载 Compose 根 |
| `av/data/BookmarkStore.kt` | 97 | 书签存储 |
| `av/data/DecodeCache.kt` | 50 | 查看器解码结果缓存 |
| `av/data/HistoryStore.kt` | 90 | 最近打开历史 |
| `av/data/ResumeStore.kt` | 85 | 视频续播位置 |
| `av/data/SettingsStore.kt` | 124 | 查看器偏好（与 AvifViewer 同构）：策略/视频解码/方向/HDR/循环/续播/书签/历史/调试 |
| `av/media/AudioMix.kt` | 115 | 音频混流/增益处理 |
| `av/media/CountingDataSource.kt` | 62 | 带字节统计的 DataSource（实时码率） |
| `av/media/MediaCapability.kt` | 170 | 播放能力判定：硬解/软解、HDR |
| `av/media/MediaModels.kt` | 68 | 查看器的媒体模型（轨道、时长、尺寸） |
| `av/media/MediaProbe.kt` | 311 | 容器/轨道探测：编码、分辨率、码率、帧率 |
| `av/media/MediaSniffer.kt` | 164 | 容器嗅探：MP4/MKV/AVI/音频 |
| `av/media/MotionPhoto.kt` | 158 | 实况照片：ftyp 扫描检测、Segment、抽取临时 MP4、FileProvider |
| `av/ui/AppViewModel.kt` | 180 | 查看器内部的 ViewModel：解码、历史、书签 |
| `av/ui/MediaInfoSheet.kt` | 159 | 媒体信息面板：轨道、码率、帧率 |
| `av/ui/MetadataSheet.kt` | 185 | EXIF/文件元数据面板 |
| `av/ui/MotionPhotoPlayer.kt` | 340 | 实况原地播放：TextureView/PlayerView、旋转/缩放跟随、onReady/onFinished |
| `av/ui/PlayerScreen.kt` | 1338 | AvifViewer 视频播放器（移植）：进度/倍速/旋转/循环/轨道信息 |
| `av/ui/ViewerScreen.kt` | 1270 | AvifViewer 图片查看器（移植）：缩放/旋转/翻页/另存/重命名/信息/实况 |
| `data/AlbumStore.kt` | 256 | 相簿/相簿项/隐藏/本地收藏四张表；URI 去重与反查 |
| `data/InMemoryPagingSource.kt` | 28 | 内存分页源：小库把合并后的列表交给 Paging |
| `data/LocalIndexStore.kt` | 281 | 全盘扫描索引表；扫描算法、根目录、与 MediaStore 按路径去重、FileProvider Uri 生成 |
| `data/MediaModels.kt` | 109 | 领域模型：MediaItem/MediaKind/Album/FolderEntry/SearchFilter 等 |
| `data/MediaStoreRepo.kt` | 648 | MediaStore 全部读写：投影、过滤、双向 keyset 分页、批量取、计数、收藏、删除 |
| `data/SettingsStore.kt` | 61 | DataStore 偏好：主题、列数（3–8）、显示视频、排序、PIN 哈希、扫描开关 |
| `decode/AnimatedDecoders.kt` | 83 | GIF/动态 WebP 的 AnimatedImageDrawable 封装 |
| `decode/AvifDecoder.kt` | 501 | libavif 软解：大图采样、宽色深、HDR 处理 |
| `decode/AvifItemExtractor.kt` | 391 | 从 AVIF 容器提取 item/属性，供软解与探测使用 |
| `decode/AvifProbe.kt` | 241 | AVIF 魔数与 brand 判定，输出能力信息 |
| `decode/BitmapBudget.kt` | 70 | 位图预算：按可用内存算画布上限，决定采样/降位深 |
| `decode/ChannelCalibration.kt` | 90 | 通道标定：首次运行比较原生/软解耗时，喂给 AUTO 策略 |
| `decode/CodecDiag.kt` | 308 | 编解码器诊断信息采集（给设置页/日志） |
| `decode/CodecLimits.kt` | 186 | MediaCodec 能力上限（最大宽高/对齐） |
| `decode/DecodeBench.kt` | 146 | 解码性能采样与统计 |
| `decode/DeviceCapabilities.kt` | 191 | 设备能力探测：支持的编码、HDR、ABI |
| `decode/DirectCodecProbe.kt` | 717 | 直连 MediaCodec 的探测实现（绕开 ImageDecoder） |
| `decode/DirectStillDecoder.kt` | 278 | 直连硬解静态图：喂 AV1 码流给 MediaCodec |
| `decode/GlFrameReader.kt` | 489 | OpenGL 读回帧（HDR/宽色深） |
| `decode/HeadlessBench.kt` | 335 | 无界面基准测试：批量解码统计 |
| `decode/HeicDecoder.kt` | 124 | libheif 软解 HEIC/HEIF |
| `decode/HeifFrameDrawable.kt` | 176 | HEIF 序列帧动画 Drawable |
| `decode/HeifProbe.kt` | 168 | HEIF 容器探测 |
| `decode/HevcLimits.kt` | 88 | HEVC 解码能力边界 |
| `decode/ImageRouter.kt` | 213 | 解码总入口：按格式与策略分派到平台/软解，统一 DecodeOutcome |
| `decode/JxlAnimation.kt` | 293 | JPEG XL 动画帧解码与播放 |
| `decode/NativePolicy.kt` | 270 | 策略决策：AUTO 时选原生还是软解 |
| `decode/NativeProbe.kt` | 114 | 原生解码器可用性探测 |
| `decode/NativeSelfTest.kt` | 116 | 自检：启动后跑一次小样本验证解码链 |
| `decode/RawDecoder.kt` | 135 | RAW 解码（LibRaw）：落临时文件、只解预览/半尺寸 |
| `decode/RawDecoderNative.kt` | 35 | RAW native 桥接声明 |
| `decode/SoftwareDecoders.kt` | 256 | WebP/BMP/JXL/SVG 等软解分派 |
| `decode/TiffDecoder.kt` | 511 | 自包含 TIFF 解码（含多页取首页） |
| `format/ImageFormat.kt` | 210 | 格式识别：魔数/brand/扩展名三级判定 |
| `meta/ExifParser.kt` | 437 | EXIF 解析（机型、时间、GPS、方向） |
| `meta/MetaExtractor.kt` | 226 | 元数据聚合：尺寸、码率、色彩、文件信息 |
| `model/Models.kt` | 151 | 查看器模型：DecodeStrategy/VideoDecodeMode/ScreenOrientation/AppSettings/SaveFormat |
| `ui/AppShell.kt` | 649 | 路由栈 + 首页常驻 + 覆盖层动画 + 相簿选择/删除确认/分享 |
| `ui/AvViewerHost.kt` | 152 | 查看器宿主：把 MediaItem 转成 AvifViewer 需要的输入，处理边缘滑动翻页 |
| `ui/GalleryViewModel.kt` | 501 | 唯一状态源：分页流、偏好、相簿/文件夹、扫描、收藏/隐藏/删除/列数等操作 |
| `ui/ImmersiveMode.kt` | 61 | 沉浸式：隐藏/恢复状态栏与导航栏 |
| `ui/MediaLoader.kt` | 111 | 【未使用】早期媒体装载辅助，当前无引用，可删 |
| `ui/Selection.kt` | 42 | 多选状态：SnapshotStateMap、进入/退出/切换/清空 |
| `ui/ZoomableImage.kt` | 245 | 缩放/双击/平移画布，被 `av/ui/ViewerScreen` 使用 |
| `ui/components/Dialogs.kt` | 272 | 通用对话框：文本输入、确认删除、相簿选择等 |
| `ui/components/MediaGrid.kt` | 587 | 分组网格：增量分组、双向预取、快速滚动条（年份分界/年份胶囊/描边）、双指列数、缩略图请求 |
| `ui/components/SelectionBar.kt` | 51 | 多选底部操作栏（分享/相簿/收藏/隐藏/删除） |
| `ui/screens/AlbumsScreen.kt` | 418 | 相簿页 + 相簿详情（相簿列表按文件夹优先展示） |
| `ui/screens/AudioScreen.kt` | 115 | 音频列表，点击进播放器 |
| `ui/screens/FoldersScreen.kt` | 194 | 文件夹列表与文件夹详情 |
| `ui/screens/HiddenScreen.kt` | 277 | 隐藏相册：PIN/生物识别解锁后展示 |
| `ui/screens/PermissionScreen.kt` | 93 | 权限引导页：分代说明、去授权、部分授权提示 |
| `ui/screens/ScanExtrasScreen.kt` | 74 | 扫描补充：全盘扫描发现、MediaStore 没有的文件 |
| `ui/screens/SearchScreen.kt` | 232 | 搜索页：文件名/相簿范围过滤，结果网格 |
| `ui/screens/SettingsScreen.kt` | 393 | 设置页：外观/网格/查看器（AvifViewer 全部选项）/媒体索引/隐私/权限/关于 |
| `ui/screens/TimelineScreen.kt` | 124 | 时间流：双指列数、列数回弹、空态、网格状态外部注入 |
| `ui/screens/TrashScreen.kt` | 139 | 最近删除：网格 + 恢复提示 |
| `ui/screens/ViewerScreen.kt` | 388 | 【已废弃】1.1.0 之前的自研查看器，当前无引用，V2 可删 |
| `ui/theme/Theme.kt` | 82 | Material3 主题：深色青绿 #7BD8B4 / 浅色 #00695C，动态色关闭 |
| `util/AppLog.kt` | 133 | 日志：logcat + 文件（按进程分段），支持级别与关键字 |
| `util/DiagReport.kt` | 62 | 诊断报告：设备信息 + 关键日志导出 |
| `util/Fmt.kt` | 84 | 格式化：日期/月份/年份/dayKey、时长、大小、分辨率 |
| `util/PerfTrace.kt` | 38 | 性能埋点：分段耗时（读取/探测/解码/上屏） |
| `util/Permissions.kt` | 62 | 权限适配：三代规则、部分授权判断、摘要 |
| `util/ShareUtil.kt` | 35 | 分享：FileProvider 转换、多选分享 Intent |
| `util/Thumbnails.kt` | 125 | 缩略图四级兜底：系统缩略图 → ImageDecoder → 采样 → 视频帧 |
| `util/UriIo.kt` | 130 | Uri 读写：content/file 统一入口，限制最大读取 |

---

# 11. 技术决策 ADR

> 格式：**背景 → 决定 → 代价**。只记录「当时为什么这么选」，避免后来人重复踩坑。

## ADR-01 用 Compose 而不是 View/RecyclerView

背景：相册需要大量自定义格子与手势，RecyclerView 的 ViewHolder 复用与 Compose 的组合模型各有千秋。
决定：全 Compose。
代价：低端机上组合开销高于 RecyclerView；必须严格控制重组（见 6.5）。

## ADR-02 单 Activity + 自定义路由栈

背景：需要「首页常驻、查看器覆盖」这种非常规导航。
决定：`mutableStateListOf<Route>` 自己管栈，不用 Navigation-Compose。
代价：没有现成的 deep link/返回栈保存；需要自己实现 BackHandler 与转场。

## ADR-03 分页走 keyset 而不是 OFFSET

背景：19k 项时 OFFSET 越翻越慢，且并发插入会重复/漏项。
决定：`(时间, _id)` 复合游标，双向。
代价：游标必须 CAST 成 INTEGER；排序字段被改时游标语义要跟着改。

## ADR-04 分页大小 400/200，预取 400

背景：120/页在 19k 库上要翻 160 页，滑到底必等。
决定：首屏 400、每页 200、预取两页。
代价：单页查询变重（151ms），内存多占一点；`maxSize` 必须 ≥1000。

## ADR-05 缓存上限 30000

背景：`maxSize` 太小会回收头部页；双向游标虽能补，但旧版本只有单向，导致「回顶照片消失」。
决定：30000（19k 库约 5–8MB），配合双向游标。
代价：超大库（>3 万）仍会回收，需要 prepend 生效。

## ADR-06 首页常驻

背景：`when(route)` 只渲染栈顶，打开查看器销毁首页，返回丢位置且重建卡顿。
决定：始终组合 Home，子路由以不透明覆盖层压上。
代价：首页后台占内存；覆盖层要吞点击，避免穿透。

## ADR-07 网格状态提升到导航层

背景：状态在 `TimelineScreen` 里，页面一卸载就丢。
决定：`LazyGridState` 放在 `AppNavigation`，详情页按 id 建 map。
代价：内存随打开的详情页增长（可接受）。

## ADR-08 分组用「日期组头 + 整行 span」

背景：第三方 sticky header 库增加依赖、行为不可控。
决定：自己算 `GridEntry`，组头用 `GridItemSpan(maxLineSpan)`。
代价：绕过了 Paging 的 `items()`，必须手动触发预取（5.1.3）。

## ADR-09 增量分组

背景：每页重建全部条目把 p50 从 7ms 拖到 93ms。
决定：只重排最后一个日期组。
代价：逻辑复杂度上升；列表非追加变化（刷新/排序）时必须整体重建。

## ADR-10 快速滚动条自绘

背景：Compose 没有系统级 fast scroller；第三方库样式不可控。
决定：Canvas 自绘轨道/拇指/年份刻度，手势自己处理。
代价：几何与手势细节要自己算；容易出「拇指太短/拖不动」这类 bug。

## ADR-11 滚动条提示放在网格层而不是滚动条容器

背景：提示放在 40dp 宽的滚动条 Box 里，被约束成竖排。
决定：把提示渲染在 MediaGrid 的全宽 Box，位置由滚动条回调给出。
代价：两个组件通过回调耦合。

## ADR-12 双指列数只处理两指以上

背景：`detectTransformGestures` 会把单指拖动也吃掉，破坏滚动。
决定：Initial pass 自己判指针数，≥2 才消费。
代价：灵敏度用固定阈值，一次手势只改一档。

## ADR-13 缩略图按列数请求尺寸

背景：固定 420px 在 8 列时浪费 4 倍解码量。
决定：`screenWidth/columns` 计算目标像素，`RGB_565` + `INEXACT`。
代价：改列数会重新请求（有缓存，代价可接受）。

## ADR-14 缩略图四级兜底

背景：真机 61 张「JPEG」实际是 8192 AVIF，系统缩略图与 BitmapFactory 都失败。
决定：系统缩略图 → `ImageDecoder` 降采样 → 采样解码 → 视频帧。
代价：失败路径变长；`ImageDecoder` 在部分 ROM 上对大 AVIF 仍慢。

## ADR-15 查看器直接移植 AvifViewer

背景：用户要求 UI/控件完全一致；重画必然有偏差。
决定：整体迁入 `com.agallary.av`，改包名与引用。
代价：上游更新要重新 diff；两套设置并存。

## ADR-16 查看器翻页用边缘滑动

背景：缩放手势消费横向拖动，Pager 必冲突。
决定：左右各 48dp 边缘滑动翻页。
代价：中间区域不翻页，需要文档说明。

## ADR-17 全盘扫描用 MANAGE_EXTERNAL_STORAGE + 自有索引

背景：Android 10+ 不允许应用代写 MediaStore 的 `_data`；又需要发现系统没收录的文件。
决定：申请「所有文件访问」，自建 SQLite 索引，只读。
代价：敏感权限（默认关闭）；需按路径去重；索引与 MediaStore 可能短暂不一致。

## ADR-18 本地文件统一 FileProvider

背景：`file://` 会触发 FileUriExposedException，解码/分享链路也读不了。
决定：所有本地文件用 `FileProvider` 生成 content Uri。
代价：多一个 provider 与路径配置；缩略图要走 BitmapFactory 兜底。

## ADR-19 只保留一个 FileProvider

背景：注册两个同 class 的 provider 会让 authority 串台，实况播放报
`The authority ... does not match ...`，且抽取日志是成功的，极难定位。
决定：全应用唯一 `${applicationId}.files`，所有模块统一。
代价：旧代码里写死 `.fileprovider` 的地方必须同步改。

## ADR-20 实况照片以「扫 ftyp」为主、XMP 为辅

背景：不同厂商 XMP 写法不同（MicroVideoOffset / Container:Directory），只读 XMP 会漏。
决定：扫 `ftyp` + box 长度 + brand 三重校验，XMP 只做加速。
代价：需要读最多 64MB；极端情况下可能误判（概率可忽略）。

## ADR-21 实况抽取到 cacheDir 并保留最近 3 条

背景：播放器还在读时删文件会导致黑屏/无反应。
决定：`cacheDir/motion/`，按时间保留 3 条。
代价：占用几 MB 缓存。

## ADR-22 实况加 onReady 加载态

背景：AV1 软解起播 5–8 秒，用户以为「点了没反应」。
决定：点击即显示转圈，首帧 READY 才收。
代价：多一个状态与回调。

## ADR-23 主题色取 onSurface 而不是写死白色

背景：滚动条写死 `Color.White`，浅色主题几乎不可见。
决定：所有辅助控件用 `MaterialTheme.colorScheme.onSurface` 加透明度。
代价：透明度需要按主题微调。

## ADR-24 收藏双写（系统 + 本地表）

背景：`is_favorite` 只有 SDK 30+ 且部分 ROM 不支持。
决定：能写系统就写系统，同时写本地表；读取取并集。
代价：两处状态可能短暂不一致，需要在刷新时对齐。

## ADR-25 隐藏相册用 SHA-256 + 生物识别

背景：明文 PIN 不安全；生物识别失败要能退回 PIN。
决定：只存 `SHA-256("agallary:" + pin)`，优先 BiometricPrompt。
代价：忘记 PIN 只能清数据；哈希无盐（个人项目取舍）。

## ADR-26 回收站而不是直接删除

背景：用户误删要能找回。
决定：`createTrashRequest`，30 天内可恢复。
代价：Android 10 没有系统回收站，只能直接删（UI 有提示）。

## ADR-27 相簿项存 URI 而不是 id

背景：MediaStore 重建后自增 id 可能变化。
决定：以 `media_uri` 为主键。
代价：URI 字符串较长；跨卷迁移会失效（可接受）。

## ADR-28 文件夹聚合惰性

背景：启动即聚合是首屏白屏的主因。
决定：进入相簿/文件夹页才算，结果缓存。
代价：第一次进相簿页有可见加载（有 spinner）。

## ADR-29 规模判断后再决定是否内存合并

背景：全盘扫描开启时，19k 项全量读取 + 排序要 1.1s，且合并后时间流失去分页。
决定：先 `count()`，≤15000 才合并；否则时间流走 keyset，补充项单独页。
代价：超大库的补充项不在时间流里混排。

## ADR-30 文档合并为单文件

背景：6 份文档互相引用，改一处要同步多处。
决定：合并为 `docs/A相册-开发文档.md`（本文件），旧文件删除。
代价：单文件较长，靠目录导航。

## ADR-31 毛玻璃用 Haze 1.1.1 + 弹窗根节点模糊 + 视频不模糊

背景：要默认毛玻璃风格，但工程锁在 Compose BOM 2024.10.01（compose-ui 1.7.5）。
决定：`dev.chrisbanes.haze:haze:1.1.1`——它是最后一个精确依赖 compose-ui 1.7.5 的版本（1.3–1.5 依赖 1.7.7/1.7.8 并拉高 core/activity，1.6+ 基于 Compose 1.8）；`dependencyInsight` 确认 ui 仍是 1.7.5。模糊只用于栏位/胶囊；弹窗是独立窗口，改为模糊应用根节点；TextureView 视频不做实时模糊。
代价：查看器/播放器的顶栏样式偏离 AvifViewer 原样（ADR-15 的"完全一致"在外观上不再成立，行为不变）；API 29–31 只有半透明着色。
性能：一直实时模糊时，每条玻璃栏每帧都要把整块内容重放进离屏层再模糊，RenderThread「issue」阶段中位数 1.3→3.0ms，甩动 p90 比 3fbb87e 高 7–9ms（输入缩到 1/2、只模糊顶栏都不够）。最终方案：**内容滚动期间暂停模糊**（着色不变，`LocalGlassScrolling`），停下后恢复。6 对交替 A/B：verify 态 janky +0.19 点、p90 +2.0ms；fresh 态 janky +0.49 点、p90 +2.0ms（`tmp/20261121-verify/7-glass/VERIFY.md`）。
补充（8-polish）：暂停期间叠一层同色"雾"代替清晰的半透明内容（只在绘制阶段读一个 Animatable，进出各一次短动画），三键导航区改由应用画保护层；复测见 `tmp/20261121-verify/8-polish/VERIFY.md`。

---

# 12. 变更日志

## 未发布（2026-11-21，毛玻璃 / 动效）

**新增**

- 界面风格：毛玻璃（默认）/ 纯色（=1.3.0 外观）；设置「外观」：风格、主题分段选择、降低特效、实时预览；DataStore `theme_style`、`reduce_effects`；
- 毛玻璃：Haze 1.1.1 实时模糊顶栏与悬浮导航/操作胶囊（滚动中暂停模糊），弹窗/底部面板时模糊应用背景，玻璃卡片、发丝线与高光；
- 统一动效令牌 `Motion.kt`：页签 fade-through、详情页共享轴、查看器缩放淡入、顶栏/底栏切换、导航指示器弹簧、按压回弹、年份气泡弹出、多选勾选弹出、查看器与播放器控件显隐；
- 所有页面内容铺到栏位下方（contentPadding）；相簿卡片/文件夹行/设置卡片/空状态重新排版；多选时返回键退出多选。

**删除**

- `SelectionBar.kt`（五处操作条合并为 `GlassActionBar`，触控目标 ≥ 48dp）。

**视觉打磨（8-polish，`tmp/20261121-verify/8-polish/VERIFY.md`）**

- 三键导航区：窗口关掉系统导航栏对比度遮罩，由 `GlassScaffold` 画保护层（毛玻璃 0.90→0.97 渐隐带，纯色为不透明背景色）；弹窗/底部面板窗口同样关掉遮罩；
- 滚动中暂停模糊时，栏位叠一层同色"雾"（90ms 淡入、220ms 淡出），合成后深色 0.90 / 浅色 0.92，不再露出清晰的格子缝和文字；
- 纯色/毛玻璃配色补齐容器色阶与 secondaryContainer（中性灰 + 青绿），去掉 M3 默认的紫色弹窗、面板、分段按钮与开关轨道；纯色基础色不变；
- 浅色玻璃主色 #00574C、错误色 #9C1C15，深色玻璃错误色 #FF9E96：玻璃栏最坏情况下文字 ≥ 4.5:1；
- 弹窗变暗与底部面板一致（毛玻璃：深 0.40 / 浅 0.22），浅色弹窗玻璃 0.92；「加入相簿」面板随内容高度、空列表给主按钮、标题 titleLarge；
- 快速滚动条：静止时只留拇指（轨道和年份刻度在滚动/拖动时及其后 1.2s 显示），触摸区收窄到 24dp 且静止时只有拇指附近吃触摸，右列格子的点按不再被吞；拖动以抬手位置为准（主线程忙时 move 会被合并）；多选勾选移到格子左上角；
- 空状态按页面换图标（音频/回收站/搜索/文件夹），副标题均衡断行；相簿页左缘对齐、分组标题降为 titleMedium、统一用「相簿」；设置页行标题统一字样、步进器换成描边圆钮、解码等选项改为分段按钮、关闭态开关可辨；纯色多选操作条不再带色调抬升。

## 1.3.0（2026-11-21）

**新增**

- 双向分页游标（`prev=a:` / `next=d:`）与顶部补页；
- 快速滚动条：年份分界线、年份胶囊提示、阴影与描边、主题自适应；
- 查看器设置项全部搬入设置页（解码/视频/方向/HDR/全分辨率/循环/续播/书签/历史/调试）；
- 进入/退出查看器、页签切换的转场动画；列数变化回弹；
- 实况起播加载态（`onReady`）。

**优化**

- 日期分组增量构建；移除滚动停止后的批量预热；缩略图请求复用 + RGB_565；
- 平台 `ImageDecoder` 缩略图通道（修复 8192 AVIF 灰块）；
- 大库跳过内存合并，改走 keyset；
- 文档合并为单文件。

**修复**

- 回顶照片消失（单向游标 + 缓存回收）；
- 实况抽取失败（provider 未注册）；
- 实况播放无反应（两个 FileProvider 授权串台）；
- `maxSize` 低于 Paging 约束导致启动崩溃；
- 年份提示被窄容器挤成竖排；
- 分页 `loadSize` 被强制压到 120。

## 1.2.0（2026-11-21）

- 分页 400/200/预取 400；首页常驻；滚动条重写；相簿内滚动条（>50 项）；
- 双指 3–8 列；日期分组改 java.time；条目记忆化；崩溃修复（jumpThreshold）。

## 1.1.0（2026-11-21）

- 查看器/播放器替换为 AvifViewer 实现；全盘扫描开关与扫描补充页；
- 相簿默认按文件夹；注册 VIEW/SEND；主题对齐。

## 1.0.0（2026-11-21）

- 首版：时间流/文件夹/相簿/音频、回收站、隐藏相册、全格式查看、视频播放、签名打包。

---

# 13. 路线图

## V2 候选（按优先级）

1. **清理技术债**：删除 `ui/screens/ViewerScreen.kt`（已废弃）、`ui/MediaLoader.kt`（无引用）；把 `av` 包的上游 diff 固化成脚本。
2. **缩略图预取策略**：在不打满 Coil 的前提下，按滚动方向预取下一页的前 8 张（当前完全依赖用户滚动）。
3. **相簿封面自定义**：目前只能从相簿内选，计划支持任意图。
4. **搜索增强**：按日期范围、格式（AVIF/HEIC）、是否实况/视频筛选。
5. **实况兼容性**：补三星/谷歌两代 XMP 的边界样本；HEIC 实况（iOS 导出的 HEIC + MOV）支持。
6. **RAW 全尺寸**：可选开关，明确提示耗时与内存。
7. **大库分页调优**：按库规模自适应 pageSize（小库 100、大库 300）。
8. **无障碍**：TalkBack 朗读顺序、滚动条可聚焦。

## 明确不做

- 云同步/账号（与「无网络权限」冲突）；
- 图片编辑（定位是查看器，不是编辑器）；
- iOS 版（需要另一套技术栈，见 7.6）。
