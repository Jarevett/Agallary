# Agallary 2.0.0 Master Forensics Audit & Action Plan

- **Baseline Audited**: `dist/A相册-1.7.3.apk` (`36,566,291 B` / **`34.87 MiB`**)
- **Target**: `versionName = "2.0.0"`, `versionCode = 25`, `minSdk = 29`, **`targetSdk = 35` (UNCHANGED)**, full compatibility across **Android 10–17 (API 29–37)**, 100% offline (`INTERNET` & `ACCESS_NETWORK_STATE` removed).
- **Local Native Toolchain Verified**: NDK `27.1.12297006` (`llvm-readelf`, `aarch64-linux-android21-clang`), CMake `3.22.1`, MSYS2 (`D:\Apps\msys64\usr\bin\bash.exe`).
- **Golden Rule**: Keep `packaging.jniLibs.useLegacyPackaging = false` (uncompressed 16KB-aligned direct `mmap` — Android 15–17 best practice, zero `/data/app/.../lib` double-storage, faster cold start) while slashing the **actual `.so` and DEX payloads** to the theoretical floor!

---

## 1. Byte-Level APK Dissection (`1.7.3` Baseline = `34.87 MiB`)

### 1.1 Top-Level Buckets
| Bucket | Files | Raw Size | Stored in APK | % of APK | Notes |
|---|---:|---:|---:|---:|---|
| `lib/arm64-v8a/*.so` | 21 | `30,411,528 B` | **`29.00 MiB`** | **83.2%** | All STORED uncompressed (`useLegacyPackaging = false`) |
| `classes.dex` | 1 | `5,770,264 B` | **`5.50 MiB`** | **15.8%** | 6,171 classes, `3,826.5 KB` `code_item` |
| `res/` | 123 | `132,141 B` | `0.06 MiB` | 0.2% | Includes ~45 `media3-ui` XML layouts/drawables |
| `resources.arsc` | 1 | `46,152 B` | `0.04 MiB` | 0.1% | Includes 70+ unused locales (`localeFilters` unset) |
| `assets/` | 12 | `67,745 B` | `0.04 MiB` | 0.1% | `45 KB` `nextlib` `libass` COPYING + `10.7 KB` `avif-coder` calibration `.avif` + `10.2 KB` baseline profile |
| `META-INF/` | 71 | `32,586 B` | `0.01 MiB` | 0.03% | `32 KB` `LICENSE.txt` + `*.version` files |
| ZIP headers / manifest / sig | — | — | `0.22 MiB` | 0.6% | — |
| **TOTAL** | — | — | **`34.87 MiB`** | **100%** | — |

### 1.2 All 21 Native `.so` Libraries + 16KB ELF Alignment Audit
| # | `.so` File | Size (MiB) | Source | 16KB `PT_LOAD` (`>=0x4000`) | Verdict / Action |
|---|---|---:|---|---|---|
| 1 | `libcoder.so` | **8.97** | `avif-coder:3.0.0` | PASS (`0x4000`) | **DELETE (-8.97 MiB)**: Used for decode only in 6 files. Replace with `hdrjni.cpp` + `libdav1d.so` (AVIF) + `ImageDecoder`/FFmpeg `libavcodec.so` (HEIC). |
| 2 | `libavcodec.so` | **6.41** | `nextlib` AAR (custom) | PASS (`0x4000`) | **REBUILD `-Os` + trimmed decoders (-1.5~2.2 MiB)**: Keep 100% VVC/AVS2/AVS3/HEVC/H264/AV1/VP8/VP9/MPEG/WMV/ProRes/audio; drop unused image decoders (`jpeg2000/ico/png/tiff/webp`). |
| 3 | `libass.so` | **2.54** | `nextlib` AAR | PASS (`0x4000`) | **DELETE (-2.54 MiB)**: 100% unused (`FfmpegTextRenderer` disabled per `FfmpegMediaSourceFactory.kt:20-21`). Rebuild `libmedia3ext.so` without `libass`. |
| 4 | `libavformat.so` | **1.66** | `jniLibs` (custom) | PASS (`0x4000`) | **REBUILD `-Os` + selective demuxers + `--disable-network` (-0.5~0.8 MiB)**. |
| 5 | `libjxl.so` | **1.61** | `jxl-coder:2.4.0.5` | **FAIL (`0x1000`)** | **CRITICAL 16KB BUG + BLOAT**: Contains full `JxlEncoder`(51 symbols). Tier 1: bump to `2.6.1` (16KB PASS). Tier 2: replace all 7 JXL `.so` (`4.70 MiB`) with ONE decoder-only 16KB `libjxljni.so` (`~1.2 MiB`, **-3.5 MiB**). |
| 6 | `libjxlcoder.so` | **1.54** | `jxl-coder:2.4.0.5` | **FAIL (`0x1000`)** | **CRITICAL 16KB BUG + BLOAT**: Contains `JxlEncoder`(24) + `JxlAnimatedEncoder`. Replace in Tier 2. |
| 7 | `librawjni.so` | **1.25** | `jniLibs` (LibRaw) | PASS (`0x4000`) | Keep (already 16KB PASS; optional `-Oz` + `-DNO_JASPER -DNO_LCMS` pass later if desired). |
| 8 | `libswscale.so` | **1.22** | `nextlib` AAR | PASS (`0x4000`) | Rebuild with `-Os` in FFmpeg pass (`-0.2~0.3 MiB`). |
| 9 | `libavutil.so` | **0.74** | `nextlib` AAR | PASS (`0x4000`) | Rebuild with `-Os` in FFmpeg pass (`-0.1 MiB`). |
| 10 | `libbrotlienc.so` | **0.70** | `jxl-coder:2.4.0.5` | **FAIL (`0x1000`)** | **CRITICAL 16KB BUG + 100% UNUSED PURE ENCODER!** Eliminated in Tier 2. |
| 11 | `libdav1d.so` | **0.68** | `avif-coder:3.0.0` | PASS (`0x4000`) | **KEEP (0.68 MiB)** — extract/vendor into `app/src/main/jniLibs/arm64-v8a/` (or static-link into `libhdrjni.so`) to power ALL AVIF SDR + HDR + alpha + grid + animated decoding! |
| 12 | `libjxl_cms.so` | **0.42** | `jxl-coder:2.4.0.5` | **FAIL (`0x1000`)** | **CRITICAL 16KB BUG** — merged into decoder-only `libjxljni.so` in Tier 2. |
| 13 | `libffdemux.so` | **0.35** | `jniLibs` (custom) | PASS (`0x4000`) | Keep (can optionally fold HEVC/AV1 single-frame still decode here or in `libhdrjni.so`). |
| 14 | `libmedia3ext.so` | **0.32** | `nextlib` AAR | PASS (`0x4000`) | **REBUILD without `libass`/`FfmpegTextRenderer`** (drops `DT_NEEDED: libass.so` -> saves `2.54 MiB`). |
| 15 | `libjxl_threads.so` | **0.26** | `jxl-coder:2.4.0.5` | **FAIL (`0x1000`)** | **CRITICAL 16KB BUG** — static-linked into `libjxljni.so` in Tier 2. |
| 16 | `libbrotlicommon.so` | **0.13** | `jxl-coder:2.4.0.5` | **FAIL (`0x1000`)** | **CRITICAL 16KB BUG** — static-linked into `libjxljni.so` in Tier 2. |
| 17 | `libswresample.so` | **0.10** | `nextlib` AAR | PASS (`0x4000`) | Keep (16KB PASS). |
| 18 | `libdatastore_shared_counter.so` | **0.05** | `androidx.datastore` | PASS (`0x4000`) | Keep (16KB PASS). |
| 19 | `libbrotlidec.so` | **0.04** | `jxl-coder:2.4.0.5` | **FAIL (`0x1000`)** | **CRITICAL 16KB BUG** — static-linked into `libjxljni.so` in Tier 2. |
| 20 | `libhdrjni.so` | **0.02** | `app/src/main/cpp/hdrjni.cpp` | PASS (`0x4000`) | Expand into unified zero-bloat native image decoder (`dav1d` AVIF SDR/HDR/anim + FFmpeg HEVC/AV1 still decode) compiled with `-Oz -flto -Wl,-z,max-page-size=16384`. |
| 21 | `libandroidx.graphics.path.so` | **0.01** | `androidx.graphics` | PASS (`0x4000`) | Keep (16KB PASS). |

> **Maven Central check for `jxl-coder` newer releases**:
> - `io.github.awxkee:jxl-coder:2.6.1` (`-release.aar`): ALL 7 `.so` are `16KB=True`, but `arm64-v8a` grows from `4.70 MiB` → **`5.18 MiB`** (still bundles `libbrotlienc.so` `0.67 MiB` + full `JxlEncoder`).
> - `io.github.awxkee:jxl-coder:3.0.0-alpha12`: `16KB=True`, single `librjxlcoder.so` = **`7.11 MiB`** (even bigger!).
> - Therefore: **`2.6.1` is an instant 1-line Tier-1 16KB emergency fix**, while **building decoder-only `libjxljni.so` (`~1.2 MiB`) in Tier 2 is the true theoretical floor** (`-3.5 MiB` vs `1.7.3`, `-4.0 MiB` vs `2.6.1`).

### 1.3 Exact Un-Obfuscated `classes.dex` Breakdown (`5.50 MiB` raw / `3,826.5 KB` `code_item`)
| Package Group | Classes | Methods | Code KB | % Code | Optimization Action |
|---|---:|---:|---:|---:|---|
| `androidx.compose` | 2,257 | 9,950 | `1,154.0` | 30.2% | Keep; R8 `-repackageclasses ''` + `-allowaccessmodification` trims dispatch & strings |
| `com.agallary` | 1,274 | 4,624 | `1,041.8` | 27.2% | Refactor mega-files + remove dead `ChannelCalibration.kt` once `avif-coder` gone |
| `androidx.media3` | 864 | 4,818 | `699.6` | 18.3% | **DELETE `media3-ui` (`54.7 KB` code)**: `PlayerView` only used in `PlayerScreen.kt` with `useController=false`! |
| `kotlinx` + `kotlin` | 431 | 1,834 | `157.9` | 4.1% | Keep |
| **`okhttp3` + `okio`** | **166** | **952** | **`123.4`** | **3.2%** | **DELETE `okhttp3` (`72.7 KB` code, 95 cls)**: Migrate `coil-compose:2.7.0` → `io.coil-kt.coil3:coil-compose:3.6.3` (no `coil-network-*`) in 100% offline app! (`~150–185 KB` raw DEX saved) |
| `androidx.datastore` + proto | 149 | 890 | `111.2` | 2.9% | Keep |
| **`androidx.recyclerview`** | **60** | **604** | **`75.3`** | **2.0%** | **AUTO-DELETED** when `media3-ui` is removed! (`~115 KB` raw DEX saved) |
| `com.caverock.androidsvg` | 87 | 316 | `67.0` | 1.8% | Keep (SVG viewer support) |
| `androidx.paging` | 127 | 418 | `57.1` | 1.5% | Keep |
| `coil` | 146 | 424 | `48.1` | 1.3% | Slimmer in Coil 3 without network fetcher |
| `com.google.common` (Guava) | 104 | 731 | `44.2` | 1.2% | Required by Media3 |
| `io.github.anilbeesetti` | 22 | 267 | `26.6` | 0.7% | Slimmer without `FfmpegTextRenderer` |
| `androidx.exifinterface` | 9 | 83 | `21.7` | 0.6% | Keep |
| `dev.chrisbanes` (haze) | 22 | 74 | `13.8` | 0.4% | Keep |
| `com.awxkee.jxlcoder` | 33 | 239 | `11.9` | 0.3% | **DELETED** in Tier 2 (`libjxljni.so`) |
| `androidx.compose.material` (icons) | 32 | 127 | `10.9` | 0.3% | Only **55 unique icons** used (many in `material-icons-core`); replacing `material-icons-extended` with local `ImageVector`s saves build time + `~15 KB` DEX |
| `com.radzivon.bartoshyk` | 24 | 223 | `9.9` | 0.3% | **DELETED** in Tier 2 (`avif-coder` removal) |
| **`mil.nga:tiff:3.0.0`** | **0** | **0** | **0.0** | **0.0%** | **DEAD DEPENDENCY** in `app/build.gradle.kts:196` — delete immediately! |

---

## 2. Tiered APK Size Reduction Roadmap (`34.87 MiB` → `~14–16 MiB` Theoretical Floor!)

> Every tier preserves **100% of features**, **100% offline privacy**, and **`useLegacyPackaging = false` (16KB uncompressed direct mmap)**.

| Tier | Item | Est. APK Savings | Running APK Size | Risk | Owner |
|---|---|---:|---:|---|---|
| **Baseline** | `1.7.3` release APK (`arm64-v8a`, `useLegacyPackaging = false`) | — | **`34.87 MiB`** | — | — |
| **T1 (Safe Quick Wins)** | 1. Remove dead `mil.nga:tiff:3.0.0`<br>2. Replace `PlayerView` in `PlayerScreen.kt` with 70-line `SurfaceView`/`TextureView` + aspect box → delete `media3-ui` + `recyclerview` + `view_player.xml` + ~45 res<br>3. Migrate `coil-compose:2.7.0` → `coil3:coil-compose:3.6.3` (no `coil-network-*`) → delete `okhttp3`<br>4. R8 `-repackageclasses ''` + `-allowaccessmodification` + narrow `-keep` rules + `android.enableR8.fullMode=true`<br>5. `localeFilters += listOf("zh", "en")` + exclude `META-INF/androidx/**/LICENSE.txt`, `META-INF/*.version`, `META-INF/version-control-info.textproto`<br>6. Replace `material-icons-extended` with `material-icons-core` + ~25 local `ImageVector`s<br>7. (Interim 16KB guard until T2-B lands: bump `jxl-coder:2.4.0.5` → `2.6.1`, `+0.48 MiB` temporarily, then `-4.0 MiB` in T2-B) | **`-0.65 ~ -0.85 MiB`** DEX/res/META-INF | **`~34.1 MiB`** (pure DEX/res win) | Low | `@fixer` (Gradle/R8/Coil3/PlayerScreen) + `@ui-designer` (local `ImageVector`s) |
| **T2-A (Native #1)** | **Delete `avif-coder:3.0.0` (`libcoder.so` `8.97 MiB`!)**<br>• Keep 16KB `libdav1d.so` (`0.68 MiB`) in `jniLibs/arm64-v8a/` (or statically link into `libhdrjni.so`)<br>• Extend `app/src/main/cpp/hdrjni.cpp` to decode AVIF SDR (`RGBA_8888`/`RGB_565`) + HDR (`RGBA_F16`) + grid tiles + alpha + animated AVIF frames via `libdav1d` + `AvifItemExtractor.kt`<br>• Route HEIC software fallback (10-bit/HDR/non-platform HEIC) to Android `ImageDecoder` (API 29+) + direct JNI `libavcodec.so` (`AV_CODEC_ID_HEVC`) inside `hdrjni.cpp` (also eliminates fragile `FfmpegVideoDecoder` reflection in `HeicDecoder.kt:360-374`!)<br>• Delete `ChannelCalibration.kt` + `assets/calib.avif` + `assets/warmup.avif` + `assets/selftest.avif` (`10.7 KB`) | **`-8.95 MiB`** | **`~25.1 MiB`** | Medium (test all AVIF SDR/HDR/alpha/grid/tiled/anim + HEIC SDR/HDR/10-bit/anim samples!) | `@fixer` |
| **T2-B (Native #2)** | **Replace `jxl-coder` (`4.70 MiB`, 4KB-aligned!) with decoder-only 16KB `libjxljni.so`**<br>• Build upstream `libjxl` (`JPEGXL_ENABLE_TOOLS=OFF`, `JPEGXL_ENABLE_DOXYGEN=OFF`, `JPEGXL_ENABLE_BENCHMARK=OFF`, `JPEGXL_ENABLE_EXAMPLES=OFF`, `JPEGXL_ENABLE_JNI=OFF`, `JPEGXL_ENABLE_SJPEG=OFF`, `JPEGXL_ENABLE_OPENEXR=OFF`, `JPEGXL_ENABLE_SKCMS=ON` or minimal CMS, **DECODER ONLY `jxl_dec-static` + `brotlidec-static` + `brotlicommon-static`**) using NDK `27.1.12297006` + CMake `3.22.1` with `-Oz -flto -ffunction-sections -fdata-sections -Wl,--gc-sections -Wl,-z,max-page-size=16384`<br>• Expose tiny JNI surface in `libjxljni.so` for `SoftwareDecoders.kt` (static SDR `RGBA_8888` + HDR `RGBA_F16` + `getSize` + resize) and `JxlAnimation.kt` (animated frame count, duration, frame decode)<br>• Zero `libbrotlienc.so` (`0.70 MiB`), zero `JxlEncoder`, **100% 16KB PASS**! | **`-3.4 ~ -3.7 MiB`** | **`~21.5 MiB`** | Medium (test static SDR/HDR/alpha + animated JXL!) | `@fixer` |
| **T2-C (Native #3)** | **Strip unused `libass.so` (`2.54 MiB`) + `assets/native-dependencies/` (`45 KB`) from NextLib**<br>• Rebuild `libmedia3ext.so` (`331 KB` wrapper) from `anilbeesetti/nextlib` source WITHOUT `libass` / `FfmpegTextRenderer` (only `FfmpegAudioDecoder`, `FfmpegVideoDecoder`, `FfmpegLibrary`) linked against existing `libavcodec.so`/`libavutil.so`/`libswresample.so`/`libswscale.so` (`16KB` aligned)<br>• Update `NextRenderersFactory` subclass (`LiveBitrateTracker.kt`, `AudioMix.kt`) so no `FfmpegTextRenderer` is instantiated | **`-2.58 MiB`** | **`~18.9 MiB`** | Low-Medium (verify video/audio playback + VVC/AVS2/AVS3/AC3/DTS/FLAC!) | `@fixer` |
| **T3 (Native #4 — Deep Floor)** | **Rebuild FFmpeg (`libavcodec.so` + `libavformat.so` + `libswscale.so` + `libavutil.so`) with `-Os` + `--disable-network` + trimmed decoders/demuxers**<br>• Compile C code with `-Os` (Arm64 NEON asm hot loops untouched -> zero decode FPS regression!), `-ffunction-sections -fdata-sections -Wl,--gc-sections -Wl,-z,max-page-size=16384`<br>• Disable `--disable-network`, `--disable-protocols` (only `file`), `--disable-avdevice`, `--disable-avfilter`, `--disable-postproc`, unused image decoders (`jpeg2000`, `ico`, `png`, `tiff`, `webp`) & exotic broadcast/console demuxers while preserving **100% of video/audio codecs (VVC/H.266, AVS2, AVS3, HEVC, H.264, AV1, VP8, VP9, MPEG-1/2/4, WMV/VC-1, ProRes, RMVB, FLV, MJPEG, AAC/MP3/Opus/Vorbis/FLAC/AC3/EAC3/DTS/ALAC/TrueHD/PCM/WMA/AMR)** and all standard media containers | **`-2.0 ~ -3.5 MiB`** | **`~15.4 ~ 16.9 MiB`** | Medium-High (separate round after T1+T2 verified green!) | `@fixer` |

> **Summary**: **`34.87 MiB` → `~18.9 MiB` after T1+T2 (-46%, 100% 16KB PASS!)**, and **`~15.4–16.9 MiB` after T3 (-52~56%)**, ALL while keeping `useLegacyPackaging = false` (true uncompressed 16KB direct mmap)! *(Note: if measured with legacy ZIP compression it would be ~7–8 MiB, but we intentionally keep `useLegacyPackaging = false` for optimal Android 15–17 install size and cold-start mmap performance.)*

---

## 3. Android 10–17 (API 29–37) Compatibility Audit (`targetSdk = 35` UNCHANGED)

| Severity | Android Version(s) | File & Line(s) | Exact Issue | Concrete Fix | Owner |
|---|---|---|---|---|---|
| **P0 CRITICAL** | **Android 15–17 (API 35–37)** | `jxl-coder:2.4.0.5` (7 `.so` files) | All 7 `.so` (`libjxl.so`, `libjxlcoder.so`, `libbrotlienc.so`, `libjxl_cms.so`, `libjxl_threads.so`, `libbrotlicommon.so`, `libbrotlidec.so`) have `PT_LOAD p_align = 0x1000` (4KB). Fails `dlopen`/triggers compatibility warning or crash on 16KB page-size devices! | Tier 1: bump to `2.6.1`; Tier 2: replace with 16KB-compiled `libjxljni.so` (`-Wl,-z,max-page-size=16384`). Verify ALL `.so` in final APK pass `tools/native-ref/check_16kb.py` (`BAD: 0 / N`). | `@fixer` |
| **P1 HIGH** | **Android 10–17 (API 29–37)** | `HeicDecoder.kt:360-374` | Reflection into internal `FfmpegVideoDecoder` constructor + `setOutputMode` (`isAccessible = true`). Fragile under R8 `-repackageclasses` & NextLib rebuilds. | Replace with direct JNI `libavcodec` (`AV_CODEC_ID_HEVC`) single-frame decode in `hdrjni.cpp` (part of T2-A). | `@fixer` |
| **P1 HIGH** | **Android 15–17 (API 35–37)** | `Theme.kt:302,309`, `Dialogs.kt:220,222` | `window.statusBarColor = Color.Transparent.toArgb()` & `window.navigationBarColor = Color.Transparent.toArgb()` deprecated in API 35 (Android 15) and no-ops/warnings on API 35–37 edge-to-edge windows. | Guard `if (Build.VERSION.SDK_INT < 35)` around `statusBarColor`/`navigationBarColor` writes; keep `WindowCompat.getInsetsController` light/dark bar icon polarity + `isNavigationBarContrastEnforced = false` (API 29+). | `@ui-designer` |
| **P1 HIGH** | **Android 16–17 (API 36–37)** | `PlayerScreen.kt:707,1968`, `AvViewerHost.kt:326-333` | On large screens (`sw >= 600dp`), tablets, foldables, and multi-window (and strictly enforced on API 36–37), `activity.requestedOrientation` may be ignored by the OS. | Verify `RotateChip` & `ViewerOrientationEffect` NEVER assume `requestedOrientation` succeeded: derive `isLandscape` solely from actual window bounds (`WindowMetrics` / `BoxWithConstraints` `maxWidth > maxHeight`), never loop on orientation mismatch, and on large screens gracefully fall back to in-view rotation or hide/disable forced-orientation toggle when OS ignores it. | `@fixer` |
| **P2 MED** | **Android 11–17 (API 30–37)** | `ViewerScreen.kt:464` | Uses `context.resources.displayMetrics` (deprecated full-display size) for `screenMaxSidePx`; inaccurate in split-screen, desktop windowing, and foldables on Android 12–17. | Use `WindowManager.currentWindowMetrics.bounds` on API 30+ (fallback to `resources.displayMetrics` on API 29) and key `remember` on window bounds (`LocalConfiguration` / `BoxWithConstraints`). | `@fixer` |
| **P2 MED** | **Android 10–17 (API 29–37)** | `BitmapBudget.kt:30` | `Class.forName("android.os.SystemProperties")` hidden API reflection. Safe `runCatching` exists, but triggers StrictMode / greylist log noise on Android 15–17. | Keep safe fallback, avoid unnecessary hidden-API call on API 31+ where `ActivityManager.MemoryInfo` + `Runtime.maxMemory()` + GL max texture cap already give accurate budget (or document & gate cleanly). | `@fixer` |
| **P2 MED** | **Android 17 (API 37 all-apps)** | Whole app (`BitmapBudget`, `Thumbnails`, `MediaGrid`, Coil `MemoryCache`) | Android 17 enforces stricter system-wide app RAM limits & proactive outlier killing regardless of `targetSdk`, plus lock-free `MessageQueue` (zero reflection used — verified clean!). | Cap thumbnail/Coil memory cache proportionally via `ActivityManager.getMemoryClass()` + `onTrimMemory(TRIM_MEMORY_RUNNING_LOW / UI_HIDDEN)` handler in `AgallaryApp` to immediately shed non-visible caches under memory pressure! | `@fixer` |
| **VERIFIED CLEAN** | **Android 10–17** | `Permissions.kt`, `AppShell.kt`, `TrashScreen.kt`, `MediaProbe.kt`, `HiddenVault.kt`, `HeifFrameDrawable.kt`, `Thumbnails.kt`, `AndroidManifest.xml` | • Zero dynamic `registerReceiver` (Android 14–17 `RECEIVER_EXPORTED` clean)<br>• Zero `MessageQueue` reflection (Android 17 lock-free clean)<br>• `MediaMetadataRetriever` calls `.release()` at all 4 sites (API 29+ clean)<br>• `createTrashRequest`/`createDeleteRequest` guarded `SDK_INT >= 30` (API 29 clean)<br>• `READ_MEDIA_VISUAL_USER_SELECTED` (Android 14+) + `READ_MEDIA_IMAGES/VIDEO/AUDIO` (Android 13+) + `READ_EXTERNAL_STORAGE` (Android 10–12) handled cleanly<br>• `android:enableOnBackInvokedCallback="true"` + `BackHandler` across screens (verify `ViewerScreen`/`PlayerScreen` back handling during Round 2). | Maintain; add `onTrimMemory` hook in `AgallaryApp`. | `@fixer` |

---

## 4. Full-Pipeline Performance & Clean Architecture Refactoring Audit

### 4.1 Mega-File Decomposition Targets (Zero Behavior Change, Faster Incremental Builds & Cleaner Ownership)
| File | Current Lines | Key Coupling / Hotspots | Proposed Clean Split | Owner |
|---|---:|---|---|---|
| `util/Thumbnails.kt` | **5,203** | Mixes disk/memory cache, image thumbnail decode, video frame extraction (`MMR` + FFmpeg), AVIF/HEIC/JXL/RAW/SVG thumbs, and Coil `Fetcher` in one monolith | Split into `ThumbCache.kt`, `VideoThumbExtractor.kt`, `ImageThumbDecoders.kt`, `ThumbnailFetcher.kt` (thin `Thumbnails` facade preserves public API) | `@fixer` |
| `ui/components/MediaGrid.kt` | **3,536** | Mixes Paging/index math, fast-scroller/zoom-level state, custom tile image loader, and Compose grid UI | Extract pure state/layout math & `GridThumbLoader` helper; audit Compose `@Immutable`/`@Stable` parameters & `key`/`contentType` in `LazyVerticalGrid` (sync with `@emu-tester`'s Compose stability report!) | `@ui-designer` |
| `av/ui/ViewerScreen.kt` | **2,776** | Mixes gesture physics, MediaStore delete/share/exif actions, tiled region decode lifecycle, motion photo overlay, and UI chrome | Extract `ViewerActions.kt` (MediaStore delete/trash/share/info) + `ViewerDecodeController.kt` (tile + HDR + decode state) | `@fixer` |
| `av/ui/PlayerScreen.kt` | **2,583** | Mixes `PlayerView` (to be replaced!), PiP/orientation/audio-mix/stats controller, and Compose controls chrome | Replace `PlayerView` with `VideoSurfaceContainer.kt` (kills `media3-ui` + `recyclerview`!) + extract `PlayerStatsAndTracks.kt` | `@fixer` |
| `data/GalleryViewModel.kt` | **1,713** | Mixes MediaStore observe/refresh, album grouping, search/filter, trash/hidden mutations | Extract pure query/sort/filter helpers and keep `StateFlow` snapshots `@Immutable` for zero wasted grid recompositions | `@fixer` |
| `decode/AvifTiledRegionDecoder.kt` | **1,742** | Couples directly to `avif-coder` `Coder` | Migrate tile decode backend directly to `hdrjni.cpp` + `libdav1d` (T2-A) | `@fixer` |

### 4.2 End-to-End Performance Hotspots Identified
1. **Cold Start & Classloading**:
   - Eliminating `okhttp3` (95 classes), `recyclerview` (59 classes), `media3-ui`, `avif-coder` Java/native + `ChannelCalibration` startup calibration decode (`assets/calib.avif` + `warmup.avif` + `selftest.avif`!), and `libass.so` cuts both DEX classload/verify time and native `dlopen`/relocation work at startup.
   - Generate/refresh **Baseline Profile** (`assets/dexopt/baseline.prof`) or keep existing profile updated for 2.0.0 hot paths (cold start -> grid scroll -> viewer open -> video play).
2. **Scrolling & Compose Recomposition**:
   - Align with `@emu-tester`'s Round-1 `-PcomposeReports` stability report (`app/build/compose_compiler/`): mark all UI data/state models (`MediaItem`, `AlbumItem`, `GlassSpec`, settings snapshots, `SelectionState` readouts) `@Immutable` / `@Stable` and eliminate unstable `List<T>` / lambda captures in `MediaGrid`, `AlbumsScreen`, `SettingsScreen`, `ViewerScreen`, and `PlayerScreen`.
   - Ensure `PlayerScreen` progress ticker (`positionState`) reads inside deferred `graphicsLayer` / small leaf composable so the root `PlayerScreen` never recomposes every 200ms!
3. **Decode & Memory Pipeline (Android 17 RAM-Cap Ready)**:
   - Direct `libdav1d` JNI decode in `hdrjni.cpp` eliminates `avif-coder`'s intermediate buffer copies and channel-swap workaround (`ChannelCalibration.kt`).
   - Replacing `LayoutInflater.inflate(R.layout.view_player)` with lightweight `SurfaceView`/`TextureView` speeds up `PlayerScreen` first-frame attach.
   - Add `AgallaryApp.onTrimMemory` to shed thumbnail/decoded-image memory caches on `TRIM_MEMORY_UI_HIDDEN` / `TRIM_MEMORY_RUNNING_LOW`, preventing Android 17 background kills.

---

## 5. Strict Zero-Overlap Round-2 Task Split (`@fixer` vs `@ui-designer`)

> **File Ownership Boundary**: ZERO shared files edited simultaneously!
> - **`@fixer`** owns: `app/build.gradle.kts`, `gradle.properties`, `app/proguard-rules.pro`, `app/src/main/cpp/**`, `app/src/main/jniLibs/**`, `app/libs/**`, `app/src/main/assets/**`, `app/src/main/res/layout/view_player.xml`, `app/src/main/java/com/agallary/{AgallaryApp.kt,MainActivity.kt,av/**,data/**,decode/**,meta/**,util/**}`, and `app/src/main/java/io/github/anilbeesetti/**`.
> - **`@ui-designer`** owns: `app/src/main/java/com/agallary/ui/**` (EXCLUDING `av/ui/**` which is `@fixer`'s!).

### `@fixer` Execution Sequence (Staged for Clean Incremental Verification)
- **Stage F1 (Tier 1 Quick Wins + Android 10–17 Core Compat)**:
  1. Remove dead `mil.nga:tiff:3.0.0` from `app/build.gradle.kts`.
  2. Replace `PlayerView` in `PlayerScreen.kt` with custom `VideoSurfaceContainer` (`SurfaceView`/`TextureView` + `onVideoSizeChanged` aspect fit), delete `res/layout/view_player.xml`, and remove `androidx.media3:media3-ui` (auto-drops `androidx.recyclerview`).
  3. Migrate `coil-compose:2.7.0` → `io.coil-kt.coil3:coil-compose:3.6.3` (no `coil-network-*`, drops `okhttp3`) — coordinate import updates in `ui/` with `@ui-designer` (or expose a tiny `com.agallary.util.AgallaryImageLoader` wrapper so `ui/` only swaps imports cleanly!).
  4. Tighten `app/proguard-rules.pro` (`-repackageclasses ''`, `-allowaccessmodification`, narrow `-keep`) + `gradle.properties` (`android.enableR8.fullMode=true`) + `app/build.gradle.kts` (`localeFilters += listOf("zh", "en")`, `packaging.resources.excludes` for `META-INF/androidx/**/LICENSE.txt`, `META-INF/*.version`, `META-INF/version-control-info.textproto`).
  5. Android 10–17 core fixes: `ViewerScreen.kt:464` `currentWindowMetrics` (API 30+), `PlayerScreen.kt` & `AvViewerHost.kt` large-screen `requestedOrientation` resilience (Android 16–17), `BitmapBudget.kt` hidden-API cleanup, `AgallaryApp.onTrimMemory` cache trimming (Android 17 RAM cap).
  6. Interim 16KB safety: bump `jxl-coder:2.4.0.5` → `2.6.1` right away (until F3 replaces it completely) OR go straight to F3.
- **Stage F2 (Tier 2-A: Delete `avif-coder` `-8.95 MiB`!)**:
  1. Vendor 16KB `libdav1d.so` (`0.68 MiB`) in `app/src/main/jniLibs/arm64-v8a/` (extracted cleanly from `avif-coder:3.0.0` or built from upstream `dav1d`).
  2. Extend `app/src/main/cpp/hdrjni.cpp` with `dav1d` SDR (`RGBA_8888`/`RGB_565`) + HDR (`RGBA_F16`) + grid tile + alpha + animated AVIF frame decode AND direct `libavcodec.so` (`AV_CODEC_ID_HEVC`) still-frame decode for HEIC fallback.
  3. Migrate `AvifDecoder.kt`, `HeicDecoder.kt` (removing `FfmpegVideoDecoder` reflection!), `AnimatedDecoders.kt`, `AvifTiledRegionDecoder.kt`, `Thumbnails.kt` off `com.radzivon.bartoshyk.avif.coder.*`; delete `ChannelCalibration.kt` + `assets/{calib,warmup,selftest}.avif`; remove `avif-coder` from `app/build.gradle.kts`.
- **Stage F3 (Tier 2-B: Decoder-Only 16KB `libjxljni.so` `-3.5 MiB` + 100% 16KB PASS!)**:
  1. Build decoder-only `libjxl_dec` + `libbrotlidec` + `libjxl_threads` + thin JNI wrapper (`libjxljni.so`, `~1.2 MiB`, `-Oz -flto -Wl,-z,max-page-size=16384`) using NDK 27 + CMake 3.22.1.
  2. Migrate `SoftwareDecoders.kt` & `JxlAnimation.kt` off `com.awxkee.jxlcoder.*`; remove `jxl-coder` from `app/build.gradle.kts`.
- **Stage F4 (Tier 2-C: Strip Unused `libass.so` `-2.58 MiB`!)**:
  1. Rebuild `libmedia3ext.so` from `anilbeesetti/nextlib` source without `libass`/`FfmpegTextRenderer`; remove `libass.so` & `assets/native-dependencies/**` from the vendored AAR/jniLibs; update `LiveBitrateTracker.kt` & `AudioMix.kt`.
- **Stage F5 (Refactoring + Optional Tier 3 FFmpeg `-Os` Trim `-2~3.5 MiB`)**:
  1. Decompose `Thumbnails.kt` (5,203L), `ViewerScreen.kt` (2,776L), `PlayerScreen.kt` (2,583L), `GalleryViewModel.kt` (1,713L) into cohesive modules.
  2. Rebuild FFmpeg (`libavcodec.so`/`libavformat.so`/`libswscale.so`/`libavutil.so`) with `-Os`, `--disable-network`, selective demuxers/parsers & zero unused image decoders (preserving 100% of VVC/AVS2/AVS3/HEVC/H264/AV1/audio formats).

### `@ui-designer` Execution Sequence (Strictly Inside `com.agallary.ui/**`)
- **Stage U1 (Android 15–17 Edge-to-Edge + Local Icons + Coil 3 UI Imports)**:
  1. Guard deprecated `window.statusBarColor` / `window.navigationBarColor` with `Build.VERSION.SDK_INT < 35` in `ui/theme/Theme.kt:302,309` and `ui/components/Dialogs.kt:220,222`.
  2. Create `ui/icons/AppIcons.kt` providing the ~25 non-core Material `ImageVector`s used across the app (out of 55 total icons) so `@fixer` can drop `material-icons-extended` (`material-icons-core` stays) for faster builds & smaller DEX.
  3. Update `ui/**` Coil imports (`coil.*` → `coil3.*`) in sync with `@fixer`'s Coil 3 migration (note: `MediaGrid.kt`, `AlbumsScreen.kt`, etc.).
- **Stage U2 (Compose Stability + Zero-Jank UI Performance — aligned with `@emu-tester`'s `-PcomposeReports`)**:
  1. Fix every unstable composable parameter/class reported by `-PcomposeReports` in `ui/**` (`MediaGrid.kt`, `AlbumsScreen.kt`, `SettingsScreen.kt`, `Glass.kt`, `AppShell.kt`, `Dialogs.kt`).
  2. Decompose `MediaGrid.kt` (3,536L) cleanly into cohesive sub-files (grid layout/zoom math, tile image binding, fast-scroller) while preserving 100% of gestures & optical glass polish.
  3. Audit large-screen (`sw >= 600dp` tablet/foldable/landscape multi-window) responsive padding, grid column calculation, and `GlassBottomBar`/`GlassTopBar` layout for Android 16–17 adaptive windowing.

---

## 6. Verification Checklist (for `@emu-tester` After Each Round)
1. **16KB Gate**: `python tools/native-ref/check_16kb.py` on ALL extracted `.so` in the built release APK MUST report **`BAD: 0 / N`**.
2. **APK Size Gate**: Record exact byte size of `dist/A相册-2.0.0.apk`, `lib/arm64-v8a/` total, and `classes.dex` vs `1.7.3` baseline (`34.87 MiB` / `29.00 MiB` `.so` / `5.50 MiB` DEX).
3. **Full Format & Feature Matrix (Zero Regression)**:
   - AVIF (static SDR, 10-bit HDR, alpha, tiled/grid >24MP, animated AVIF)
   - HEIC (static SDR, 10-bit HDR, animated HEIC, motion photo HEIC)
   - JXL (static SDR, 10-bit/16-bit HDR, alpha, animated JXL)
   - RAW/DNG, SVG, GIF/WebP/APNG, JPEG UltraHDR, 7-OEM Motion Photos
   - Video playback (H.264, HEVC, AV1, 8K, Dolby Vision, VVC/AVS2/AVS3 software fallback, multi-track audio, PiP, lock screen, orientation toggle)
4. **Performance & Stability Gate**:
   - `-PcomposeReports` unstable composable/class count reduction vs `1.7.3` baseline
   - Cold start latency, grid scroll jank/frame times, memory RSS under `dumpsys meminfo`, zero `FATAL` / `UnsatisfiedLinkError` / `HiddenApi` crashes on `emulator-5554`.
