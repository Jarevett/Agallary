**English** | [简体中文](README.zh-CN.md)

# Gallary (Agallary)

A **100% offline, zero-network** native Android gallery and media viewer built with **Kotlin + Jetpack Compose**, supporting **Android 10–17 (API 29–37, full 16KB page-size alignment)**.

> **Privacy First**: `INTERNET` and `ACCESS_NETWORK_STATE` permissions are explicitly removed from the manifest. All media browsing, decoding, editing, and on-device AI run strictly locally.

---

## Key Features

- **Universal Image Formats & True HDR**
  - Native decoding for **AVIF** (still / `avis` animated / HDR), **HEIC / HEIF** (still / `pict` sequence / Motion Photo / HDR), **JPEG XL** (`.jxl`), **JPEG XR** (`.jxr` / `.wdp` / `.hdp`), **TIFF**, **SVG**, **GIF**, **animated WebP**, and multi-brand **RAW** (DNG / CR2 / CR3 / NEF / ARW / RAF / ORF / RW2 / PEF).
  - True **16-bit `RGBA_F16` + BT.2020 PQ/HLG** HDR passthrough on HDR displays, plus adaptive **BT.2390** tone mapping for SDR/LCD panels and pyramid tiled region decoding for ultra-high-resolution images.
  - **360° spherical panorama viewer** (OpenGL ES 2.0 drag, zoom, and gyroscope) and single-file **Motion Photos** across 7 OEMs (Google Pixel, OPPO/OnePlus, vivo, Samsung, Xiaomi, Huawei, Honor).
- **Audio & Video Player**
  - Powered by **Media3 ExoPlayer + custom FFmpeg software decoders** (`nextlib-media3ext`), supporting MP4, MKV (including Dolby Vision Profile 5), TS/FLV/RMVB/MXF, and AC-3/E-AC-3/DTS/TrueHD/ALAC/FLAC audio tracks.
  - Zero-flash video opening, real-time blurred optical glass controls, background/screen-off playback, and smooth orientation transitions.
- **Large-Library Performance & Privacy Vault**
  - Fluid **Timeline ↔ Library ↔ Audio** `HorizontalPager` navigation, 3–12 column pinch-to-zoom grids, fast scroller, persistent timeline index (`timeline_index.db`), and 3-tier pyramid thumbnail storage (`ThumbPyrStore`).
  - Folder albums, nested collections, bookmarks, global folder exclusions, on-demand full-storage scan, system trash, and an **AES-128-CTR encrypted Hidden Vault** with decoy mode on wrong PIN.
- **Built-in Photo Editor**
  - Color adjustments, RGB tone curves, levels, filters & effects, crop/perspective correction, brush/mosaic/blur, text & image watermarks, frames, and EXIF editing with AVIF / JPEG / PNG / WebP export.
- **Offline On-Device AI (`full` Edition)**
  - **Apple MobileCLIP2-S2 HQ** for 18-category cross-modal semantic album classification and **PP-OCRv5 Mobile** with 180° orientation detection and perspective rectification for offline OCR.
- **Modern UI & Localization**
  - **Glass / Transparent / Solid** three-mode aesthetic with battery-saver integration, localized in **10 languages** including full Arabic **RTL** support.

---

## Screenshots

| Glass · Light | Glass · Dark | Multi-Select Bar |
| :---: | :---: | :---: |
| ![Timeline Glass Light](docs/images/01-glass-light-timeline.png) | ![Timeline Glass Dark](docs/images/02-glass-dark-timeline.png) | ![Selection](docs/images/03-glass-light-selection.png) |
| **Albums** | **Settings · Appearance** | **Solid · Dark** |
| ![Albums](docs/images/04-glass-dark-albums.png) | ![Settings](docs/images/05-glass-dark-settings.png) | ![Solid Dark](docs/images/06-solid-dark-timeline.png) |

---

## Build Flavors (v2.4.2)

| Flavor | Description | Release Size | On-Device AI |
| --- | --- | --- | --- |
| `full` | Full AI edition (ONNX Runtime + MobileCLIP2-S2 + PP-OCRv5) | `75.25 MiB` | ✅ |
| `lite` | Lightweight edition (zero AI dependencies or models) | `16.25 MiB` | ❌ |

---

## Quick Build

> Requirements: JDK 17, Gradle 8.9, Android SDK (`compileSdk 36` / `targetSdk 35` / `minSdk 29`), NDK `27.1.12297006`.

```bash
# 1. Configure local paths (create tools/env.sh from tools/env.example.sh and set local.properties)
cp tools/env.example.sh tools/env.sh
source tools/env.sh

# 2. Build Debug / Release APKs
gradle assembleFullDebug        # Full AI Debug
gradle assembleLiteDebug        # Lite Debug
gradle assembleFullRelease      # Full AI Release (arm64-v8a)
gradle assembleLiteRelease      # Lite Release (arm64-v8a)
```

---

## Project Structure & Documentation

```text
app/                  Kotlin / Compose source & C++ JNI decoders (hdrjni / jxljni / jxrjni / rawjni)
app/src/test/         JVM unit tests
docs/                 Detailed architecture, setup guides, and development logs (in Chinese)
tools/                Icon generator, E2E scripts, and Baseline Profile / benchmark tools
```

- **[Full Development Docs](docs/A相册-开发文档.md)** (Chinese)
- **[Environment Setup & Handover](docs/环境搭建与交接.md)** (Chinese)
- **[Development Log](docs/开发记录.md)** (Chinese)
- **[Detailed Quickstart & Changelog](docs/快速开始与版本详录.md)** (Chinese)
