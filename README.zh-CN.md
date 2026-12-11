[English](README.md) | **简体中文**

# 画廊（Gallary / Agallary）

一个**纯本地、完全不联网**的 Android 原生相册与多媒体应用，使用 **Kotlin + Jetpack Compose** 构建，全面兼容 **Android 10–17（API 29–37，100% 16KB 页对齐）**。

> **隐私承诺**：清单中已显式移除 `INTERNET` 与 `ACCESS_NETWORK_STATE` 权限，所有浏览、解码、编辑与端侧 AI 均在本地完成。

---

## 核心特性

- **全格式兼容与真 HDR 渲染**
  - 原生解码 **AVIF**（静态 / `avis` 动图 / HDR）、**HEIC / HEIF**（静态 / `pict` 序列 / 实况 / HDR）、**JPEG XL**（`.jxl`）、**JPEG XR**（`.jxr` / `.wdp` / `.hdp`）、**TIFF**、**SVG**、**GIF**、**动态 WebP** 及多品牌 **RAW**（DNG / CR2 / CR3 / NEF / ARW / RAF / ORF / RW2 / PEF）。
  - 支持 **16-bit `RGBA_F16` + BT.2020 PQ/HLG** 真 HDR 直通渲染，以及非 HDR/LCD 屏幕下的 **BT.2390** 自适应色调映射；超阈值大图自动启用金字塔切块解码。
  - 支持 **360° 球面全景照片**（OpenGL ES 2.0 拖动、缩放与陀螺仪体感）及 **7 大品牌单文件实况照片**（Google Pixel、OPPO/一加、vivo、三星、小米、华为、荣耀）。
- **音视频播放器**
  - 基于 **Media3 ExoPlayer + 定制 FFmpeg 软解**，支持 MP4、MKV（含杜比视界 Profile 5）、TS/FLV/RMVB/MXF 与 AC-3/E-AC-3/DTS/TrueHD/ALAC/FLAC 等音轨。
  - 支持零闪跳打开、实时微缩帧动态光学毛玻璃控件、后台/息屏续播与横竖屏无缝切换。
- **万级大库流畅体验与隐私管理**
  - **时间轴 ↔ 媒体库 ↔ 音频**三页签跟手切换，支持 3–12 列双指捏合缩放、快速滚动条、持久时间流索引（`timeline_index.db`）与三档金字塔缩略图缓存（`ThumbPyrStore`）。
  - 支持文件夹相簿、嵌套组合、书签、全局排除文件夹、按需全盘扫描、系统回收站与 **AES-128-CTR 加密隐藏空间**（支持错误 PIN 伪装模式）。
- **内置专业图片编辑器**
  - 覆盖色彩微调、RGB 曲线、色阶、滤镜特效、裁剪/透视矫正、涂鸦/局部马赛克、文字水印、边框与 EXIF 编辑，支持导出 AVIF / JPEG / PNG / WebP。
- **纯离线端侧 AI（`full` 版）**
  - 集成 **Apple MobileCLIP2-S2 HQ**（18 类跨模态智能「影集」分类）与 **PP-OCRv5 Mobile**（支持 180° 翻转与透视矫正的中英日简繁符号离线 OCR）。
- **现代质感与多语言**
  - 支持**毛玻璃 / 透明 / 纯色**三态风格与省电模式联动，适配 **10 国语言**及阿拉伯语 **RTL** 布局。

---

## 界面预览

| 毛玻璃 · 浅色 | 毛玻璃 · 深色 | 多选操作条 |
| :---: | :---: | :---: |
| ![时间流（毛玻璃浅色）](docs/images/01-glass-light-timeline.png) | ![时间流（毛玻璃深色）](docs/images/02-glass-dark-timeline.png) | ![多选](docs/images/03-glass-light-selection.png) |
| **相簿（文件夹相簿）** | **设置 · 外观** | **纯色风格 · 深色** |
| ![相簿](docs/images/04-glass-dark-albums.png) | ![设置](docs/images/05-glass-dark-settings.png) | ![纯色](docs/images/06-solid-dark-timeline.png) |

---

## 双构建变体（v2.4.2）

| 变体 | 说明 | Release 体积 | 端侧 AI |
| --- | --- | --- | --- |
| `full` | AI 完整版（ONNX Runtime + MobileCLIP2-S2 + PP-OCRv5） | `75.25 MiB` | ✅ |
| `lite` | 轻量纯净版（零 AI 依赖、零模型资产） | `16.25 MiB` | ❌ |

---

## 快速构建

> 环境要求：JDK 17、Gradle 8.9、Android SDK（`compileSdk 36` / `targetSdk 35` / `minSdk 29`）、NDK `27.1.12297006`。

```bash
# 1. 配置本地路径（需先按 tools/env.example.sh 创建 tools/env.sh 与 local.properties）
cp tools/env.example.sh tools/env.sh
source tools/env.sh

# 2. 构建 Debug / Release APK
gradle assembleFullDebug        # AI 完整版 Debug
gradle assembleLiteDebug        # 轻量版 Debug
gradle assembleFullRelease      # AI 完整版 Release（arm64-v8a）
gradle assembleLiteRelease      # 轻量版 Release（arm64-v8a）
```

---

## 项目结构与文档

```text
app/                  Kotlin / Compose 源码与 C++ JNI 解码器（hdrjni / jxljni / jxrjni / rawjni）
app/src/test/         JVM 单元测试
docs/                 详细开发文档、环境搭建与历史记录
tools/                图标生成、E2E 脚本与性能/Baseline Profile 工具
```

- **[完整开发文档](docs/A相册-开发文档.md)**：需求规格、架构设计、数据层与性能方法
- **[环境搭建与交接](docs/环境搭建与交接.md)**：Windows 从零配置工具链与原生库重建指南
- **[开发记录](docs/开发记录.md)**：各版本迭代决策、打包与验证记录
- **[快速开始与版本详录](docs/快速开始与版本详录.md)**：v1.x – v2.4.2 详细更新日志与模拟器配置说明
