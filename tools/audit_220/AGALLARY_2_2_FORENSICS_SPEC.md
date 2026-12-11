# Agallary 2.2.0 Technical Forensics & Architecture Specification

- **Baseline**: Agallary `2.1.0` (`versionCode = 26`, `minSdk = 29`, **`targetSdk = 35` UNCHANGED**, `dist/A相册-2.1.0.apk` = `15.23 MiB`, 16KB `BAD: 0/13`, 100% offline).
- **Scope**: Complete evidence-backed root-cause forensics & engineering blueprints for all 4 user requirements in `2.2.0` (`versionCode = 27`), plus verified Microsoft WIC `.jxr/.wdp/.hdp` test samples under `tools/e2e/jxr_samples/`.

---

## Pillar 1: All-Format Video Rotation Animation Missing

### 1.1 Verified Root Causes (Code Evidence)
1. **Video surface has ZERO rotation animation (`PlayerScreen.kt:1202-1215, 1300, 1748, 1973`)**:
   - `orientationSettle = remember { Animatable(1f) }` is triggered on `isLandscape` change, **but it is ONLY read by `playerTopBar` (L1748) and `playerBottomDock` (L1973) as an opacity fade (`0.72f -> 1.0f`)**.
   - The video stage (`DolbyVisionTextureView` L1345, `VideoSurfaceContainer(useTextureView=false)` L1416, `VideoSurfaceContainer(useTextureView=true)` L1437) sits inside a static zero-transform root `Box` (L1300, intentionally kept static in `1.7.0` to prevent `SurfaceView` hole-punch twitching during HUD fade/slide).
2. **Programmatic orientation switch snaps abruptly (`PlayerScreen.kt:2029-2043`, `MainActivity.kt:43`)**:
   - The only rotation action is `RotateChip` (`PlayerScreen.kt:2030`, note also hardcoded Chinese strings at L2421/L2447!) which calls `activity?.requestedOrientation = target`.
   - `MainActivity.kt:43` uses `ROTATION_ANIMATION_CROSSFADE` instead of `ROTATION_ANIMATION_ROTATE`. On Android 12–17 Shell Transitions, `ROTATION_ANIMATION_CROSSFADE` snaps `SurfaceView` layers abruptly with no visible rotation arc.
   - Furthermore, on Android 16–17 large screens (`sw >= 600dp`), `RotateChip` is completely hidden (`L2029`) because the OS ignores `requestedOrientation` — leaving tablets/foldables with NO way to rotate sideways videos!
3. **No manual 90° video rotation support**: Unlike photos (`ViewerScreen` + `ZoomableImage.kt:161-165` `rotationAnim`), videos have no animated 90°/180°/270° in-view rotation.

### 1.2 Silky All-Format Rotation Animation Architecture (Zero 1.7.0 Twitch Regression!)
- **Golden Invariant**: When NOT actively rotating (`!isRotating`), `SurfaceView` / `DolbyVisionTextureView` MUST remain in a zero-transform, zero-HazeNode parent chain (preserving 100% of `1.7.0` anti-twitch guarantee during controls show/hide!).
- **Dual-Layer Solution covering SDR (`TextureView`), HDR10/HLG/HW-DV (`SurfaceView`), and Shader-DV5 (`DolbyVisionTextureView`)**:
  1. **System Orientation Transition Upgrade (`MainActivity.kt` + `PlayerScreen.kt`)**:
     - Change `MainActivity.kt:43` `window.attributes.rotationAnimation` from `ROTATION_ANIMATION_CROSSFADE` → **`ROTATION_ANIMATION_ROTATE`** (native hardware-composited 90° rotation arc for all window layers including `SurfaceView`!).
     - **Seamless Pre-Rotate Snapshot + Post-Rotate Settle Overlay (`PlayerRotationTransition`)**:
       - When `RotateChip` is tapped (or when `isLandscape` flips):
         - Grab a quick current-frame snapshot before `activity.requestedOrientation = target`:
           - `TextureView` / `DolbyVisionTextureView`: `view.getBitmap(min(w, 720), ...)` (~3–6ms).
           - `SurfaceView` (non-DRM): async `PixelCopy.request(surfaceView, bmp, ...)` with **35ms timeout** (falls back cleanly if unavailable on protected/HDR surfaces).
         - Right after configuration flips (`isLandscape` toggles), render the snapshot on an ephemeral overlay `Image` with a **320ms `Motion.smooth(Motion.SHORT)`** interpolation from `(rotationZ = ±90°, scale = oldAspectFit)` → `(rotationZ = 0°, scale = 1f)`, then fade out (`alpha 1 -> 0`, 80ms) once the underlying video surface has completed layout. Zero mutation to the `SurfaceView` itself!
  2. **Animated In-View 90° Rotation (`userRotationDeg: Int` stepping `0 -> 90 -> 180 -> 270`, works on ALL formats & tablets/foldables)**:
     - **`DolbyVisionTextureView.kt`**: Add `userRotationDeg: Float` driven by a 320ms `ValueAnimator` (`PathInterpolator(0.18f, 1f, 0.30f, 1f)` matching `Motion.SmoothDecelerate`), rotating `uRotMatrix` AND continuously interpolating the GL viewport fit scale (`lerp` between portrait-fit and landscape-fit) on the GL thread at 60/120fps — zero view relayout, zero EGL recreation!
     - **`VideoSurfaceContainer.kt`**:
       - For `TextureView`: add `setAnimatedRotation(targetDeg: Int)` using `ValueAnimator` updating `Matrix` (`postRotate(deg)` + exact continuous inscribed-box scale `fitScaleForRotation(deg, parentW, parentH, videoW, videoH)`) via `tv.setTransform(matrix)` at 60/120fps!
       - For `SurfaceView` (HDR / HW-DV): `SurfaceView` does not support arbitrary `View.rotation` cleanly; when `userRotationDeg % 360 != 0`, switch container to `TextureView` mode (or keep `SurfaceView` at `0°` and animate via `TextureView` when rotated by user) so 90°/180°/270° rotation works smoothly on EVERY format while `0°` retains 100% direct `SurfaceView` HDR/HW-DV passthrough!
  3. **Localization Bonus Fix**: Replace hardcoded Chinese strings in `RotateChip` (`PlayerScreen.kt:2421,2447`) with `stringResource(R.string.media_*)`.

---

## Pillar 2: HDR Photos Dark/Poor on Non-HDR (LCD) Devices & Washed-Out/Gray When HDR Switch Is Off

### 2.1 Verified Dual Root Causes (Exact Line-by-Line Evidence)

#### A. Why HDR Photos Look DARK & TERRIBLE on Non-HDR (LCD) Phones (HDR Switch ON)
1. **No physical Display HDR capability gating**:
   - `AvViewerHost.kt:354`, `ViewerScreen.kt:1396`, `AvifDecoder.kt:139`, `HeicDecoder.kt:74`, `SoftwareDecoders.kt:188` ONLY check `settings.hdrEnabled`. (`MainActivity.kt:37` logs `display.isHdr` and discards it!)
   - On an **SDR LCD phone** (`display.isHdr == false`, or `hdrCapabilities.supportedHdrTypes.isEmpty()`, or API 34+ `display.isHdrSdrRatioAvailable && display.hdrSdrRatio <= 1.08f`), Agallary STILL:
     - Sets `window.colorMode = COLOR_MODE_HDR` + API 35+ `desiredHdrHeadroom = 0f` — on many OEM LCD ROMs, requesting infinite HDR headroom causes SurfaceFlinger to **dim the SDR plane by 50–75%** while the LCD backlight physically cannot boost!
     - Feeds **un-tonemapped `BT2020_PQ` / `BT2020_HLG` / `LINEAR_EXTENDED_SRGB` `RGBA_F16` Bitmaps** (where 203-nit SDR white = linear `1.0` and 10,000-nit peak = `49.2`) to an SDR-only display compositor, causing linear highlight-headroom collapse (crushing midtones to dark muddy gray) or harsh highlight clipping!

#### B. Why HDR Photos Look WASHED-OUT / GRAY When HDR Switch Is OFF (`hdrEnabled == false`)
1. **C++ Naive Reinhard `x / (1 + x)` Bug (`hdrjni.cpp:526-528` & `jxljni.cpp:666-668`)**:
   - Both `dav1dPicToSdrBitmap()` (AVIF) and `nativeDecodeJxl()` (JXL) scale linear brightness so **203-nit SDR diffuse white = `1.0`**, then apply:
     ```cpp
     sr = sr / (1.0f + sr); // 1.0 -> 0.50 linear -> srgbOetf(0.50) = 0.735 = RGB(187,187,187) GRAY!!
     ```
   - Pure white (`203 nits`) gets crushed to **`#BBBBBB` dull gray**! Middle gray (`0.18`) drops to `0.152`, and per-channel compression desaturates vivid colors into muddy gray!
2. **Missing HLG OOTF (`hdrjni.cpp:517`, `jxljni.cpp:653`)**:
   - Both apply `hlgInvOetf(v) * (1000 / 203)` **without** the BT.2100 HLG OOTF (`Y_display = Y_scene^1.2`), making HLG midtones noticeably flat and milky!
3. **Zero EOTF / Tone-Map / Gamut-Map in `HeicDecoder.kt:487-508` (HEIC FFmpeg SDR fallback)**:
   - When `needHdr == false` on a PQ/HLG BT.2020 HEIC, `yuvOutputToBitmap()` writes raw PQ/HLG BT.2020 YUV→RGB straight into an `sRGB` `ARGB_8888` Bitmap — interpreting a log-like PQ curve + BT.2020 gamut as sRGB produces textbook **milky washed-out gray log footage**!
4. **Raw PQ/HLG Leakage via `DirectStillDecoder` & `SystemDecoder` (`AvifDecoder.kt:340,443`, `HeicDecoder.kt:116`)**:
   - When `hdrEnabled = false`, `wantF16` becomes `false`, so `AvifDecoder` allows `DirectStillDecoder` (`MediaCodec -> GlFrameReader`) and `SystemDecoder` to decode PQ/HLG AVIFs. `GlFrameReader` has NO PQ/HLG tone mapper (outputs raw PQ/HLG YUV as sRGB -> gray washed-out!), and Android 10–13 `ImageDecoder` often drops or mis-tonemaps PQ/HLG!

### 2.2 Industry-Standard Scientific Solution (`DisplayHdrCapability` + Unified BT.2390 Tone Mapper)
1. **Real-Time Display HDR Capability Probe (`util/DisplayHdrCapability.kt`)**:
   - Query `Display` (`activity.display` on API 30+, `windowManager.defaultDisplay` on API 29):
     - `isDisplayHdr = display.isHdr && (display.hdrCapabilities?.supportedHdrTypes?.isNotEmpty() == true)`
     - On API 34+: `hdrSdrRatio = if (display.isHdrSdrRatioAvailable) display.hdrSdrRatio else if (isDisplayHdr) 2.0f else 1.0f`
     - `canRenderTrueHdr = isDisplayHdr && hdrSdrRatio > 1.08f` (also support `registerHdrSdrRatioChangedListener` on API 34+ so external displays / battery-saver / brightness changes update live!).
     - `isWideColorGamut = display.isWideColorGamut` (enables **Display-P3** SDR output on wide-gamut LCDs!).
   - Define **`effectiveHdr = settings.hdrEnabled && displayCap.canRenderTrueHdr`**:
     - **True HDR screen + `hdrEnabled == true`**: 100% lossless HDR passthrough (`BT2020_PQ` / `BT2020_HLG` / `LINEAR_EXTENDED_SRGB` `RGBA_F16` + UltraHDR Gainmap + `COLOR_MODE_HDR` + API 35+ `desiredHdrHeadroom = 0f`).
     - **Non-HDR LCD screen OR `hdrEnabled == false`**:
       - Window stays strictly in **`COLOR_MODE_DEFAULT`** (API 35+ `desiredHdrHeadroom = 1f`) — **ZERO LCD SDR dimming!**
       - All HDR sources (AVIF PQ/HLG, JXL PQ/HLG/Linear, HEIC PQ/HLG, JXR scRGB Float/Half) route through our **Unified Native BT.2390 Tone Mapper** (never `DirectStillDecoder` or raw `yuvOutputToBitmap`, and for UltraHDR JPEG `COLOR_MODE_DEFAULT` + `desiredHdrHeadroom = 1f` renders the camera's native tone-mapped SDR base cleanly, optionally stripping gainmap when `!effectiveHdr`!).
       - Include `effectiveHdr` in `ViewerScreen` `DecodeCache` key so toggling HDR or plugging into an external display re-decodes cleanly.
2. **Unified Native BT.2390 EETF + Luminance-Preserving Gamut Mapper (`app/src/main/cpp/hdr_tonemap.h`, shared by `hdrjni.cpp`, `jxljni.cpp`, `jxrjni.cpp`, plus Kotlin helper for `HeicDecoder.kt`)**:
   - **Step 1 — Exact Scene/Display Linearization (in normalized SDR-white units where `1.0 = 203 nits`)**:
     - PQ (`transfer == 16`): `lin = pqEotf(v) * (10000.0f / 203.0f)`
     - HLG (`transfer == 18`): `lin_s = hlgInvOetf(v)`, compute scene luma `Ys = dot(lin_s, srcLuma)`, apply **BT.2100 HLG OOTF (`gamma = 1.2`)**: `lin = lin_s * powf(max(Ys, 1e-6f), 0.2f) * (1000.0f / 203.0f)`!
     - scRGB (JXR / Linear JXL): `lin = v * (80.0f / 203.0f)` (for Windows scRGB where `1.0 = 80 nits`) or `v * (intensityTarget / 203.0f)`.
   - **Step 2 — ITU-R BT.2390 Hermite Spline EETF in PQ-Perceptual Luminance Space (Luminance-Preserving!)**:
     - Compute luminance `Y_nits = max(dot(lin, srcLuma) * 203.0f, 0.0f)`.
     - Assume mastering peak `L_max = 1000.0f` nits (or `maxCLL` clamped to `[400, 4000]` if known; default `1000` for HLG / `1000–2000` for PQ/scRGB) and target SDR display peak `L_sdr = 203.0f` nits:
       - Convert `Y_nits`, `L_max`, `L_sdr` to PQ space: `E1 = pqOetf(Y_nits / 10000.0f) / pqOetf(L_max / 10000.0f)`, `maxLum = pqOetf(L_sdr / 10000.0f) / pqOetf(L_max / 10000.0f)`.
       - Knee start: `KS = 1.5f * maxLum - 0.5f`.
       - For `E1 < KS`: **`E2 = E1` (100% 1:1 untouched blacks, shadows & midtones — ZERO darkening, ZERO gray washout!)**.
       - For `KS <= E1 <= 1.0`: smooth cubic Hermite spline `P(E1)` rolling smoothly from `(KS, KS)` with slope `1` to `(1.0, maxLum)` with slope `0`!
       - Convert back: `Y_tm_sdr = pqEotf(E2 * pqOetf(L_max / 10000.0f)) * (10000.0f / 203.0f)`.
     - Scale RGB by `gain = Y_tm_sdr / max(Y_lin, 1e-6f)` — **preserves exact hue & saturation!** For super-bright speculars (`Y_tm_sdr > 0.85`), apply subtle natural highlight desaturation toward D65 white so blown-out sun/neon highlights roll cleanly to white instead of clipping one channel.
   - **Step 3 — Gamut Mapping (`BT.2020 -> Display-P3` on wide-gamut LCDs, `BT.2020 -> sRGB` on sRGB LCDs)**:
     - Apply exact D65 3×3 matrix (`bt2020ToP3` or `bt2020ToSrgb`).
     - Soft chroma-preserving clip (desaturate out-of-gamut negative channels toward pixel luminance `Y_tm_sdr` instead of hard clamping to `0`), then apply exact `srgbOetf()` (both sRGB and Display-P3 use the sRGB transfer curve!).

---

## Pillar 3: Full JXR (`.jxr` / `.wdp` / `.hdp`) Image Format Support

### 3.1 Native Library & Build Blueprint (`libjxrjni.so`, BSD-2-Clause)
- **Upstream Source**: `https://github.com/4creators/jxrlib` (Microsoft BSD-2-Clause reference library; also `glencoesoftware/jxrlib`) — clone to `D:\Temp\agallary_native_build\jxrlib`.
- **Decoder-Only CMake Build** (built with local NDK `27.1.12297006` + CMake `3.22.1` for BOTH `arm64-v8a` and `x86_64`):
  - Include ONLY decoder & glue sources (`image/decode/*.c`, `image/sys/*.c`, `jxrgluelib/JXRGlue.c`, `jxrgluelib/JXRGluePFC.c`, `jxrgluelib/JXRMeta.c`, `jxrtestlib/JXRTest.c` or tiny in-memory `WMPStream`), omitting all `image/encode/*.c`!
  - Compiler/linker flags: `-Oz -fno-rtti -ffunction-sections -fdata-sections -D__ANSI__ -DDISABLE_PERF_MEASUREMENT -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384 -Wl,-z,separate-loadable-segments` (no `libc++_shared.so`).
  - **APK Size Budget**: **`~180–260 KB`** (`0.18–0.25 MiB`) for `arm64-v8a`, `check_16kb.py` **`BAD: 0`**!

### 3.2 Full JXR Format & HDR/Metadata Coverage
- **Magic Header**: `49 49 BC 01` (offset 0: little-endian `II`, magic `0xBC`, version `0x01`). **MUST be checked BEFORE `isTiff()`** in `FormatSniffer.kt`!
- **Pixel Formats**:
  - **8-bit SDR**: `BGR24`, `RGB24`, `BGRA32`, `RGBA32`, `PBGRA32`, `BGR32`, `Gray8`, `BlackWhite`, `CMYK32` -> `ARGB_8888` (with premultiplied alpha when alpha channel present).
  - **16-bit Integer**: `RGB48`, `RGBA64`, `PRGBA64`, `Gray16`, `CMYK64` -> `ARGB_8888` (or `RGBA_F16` if wide/HDR).
  - **HDR / Float / Wide-Gamut (Windows Game Bar / Xbox / NVIDIA RTX HDR)**:
    - `64bppRGBAHalf`, `48bppRGBHalf`, `64bppPRGBAHalf`, `64bppRGBHalf` (16-bit half-float scRGB)
    - `128bppRGBAFloat`, `96bppRGBFloat`, `128bppPRGBAFloat`, `128bppRGBFloat` (32-bit float scRGB)
    - `32bppRGBE`, `32bppBGR101010`, `32bppR10G10B10A2`, `48bppRGBFixedPoint`, `64bppRGBAFixedPoint`
    - Use `PKPixelConverter` to convert float/half/fixed/RGBE formats into `GUID_PKPixelFormat128bppRGBAFloat` (linear scRGB where **`1.0 = 80 nits`**), multiply by **`80.0f / 203.0f`** to convert to Android linear SDR-white units:
      - If `effectiveHdr && (peakLinear > 1.05f || minLinear < -0.05f)` -> output **`RGBA_F16` + `LINEAR_EXTENDED_SRGB`**!
      - Otherwise -> run shared **`hdr_tonemap.h` BT.2390** -> crisp `ARGB_8888` (`Display-P3` or `sRGB`)!
- **Container Metadata**: Parse JXR IFD tags (`0x0112` Orientation `1..8` -> auto-rotate decoded Bitmap, `0x010F` Make, `0x0110` Model, `0x8769` ExifIFD, `0x02BC` XMP, `0x8773` ICC Profile, `0xBC01` PixelFormat GUID).

### 3.3 Full Agallary Integration Map (10 Touchpoints)
1. `format/ImageFormat.kt`: Add `JXR("JPEG XR")` + `isJxr(bytes)` (`49 49 BC 01`).
2. `cpp/jxrjni.cpp` + `jniLibs/{arm64-v8a,x86_64}/libjxrjni.so` + `decode/JxrNativeDecoder.kt` + `decode/JxrProbe.kt` (fast header-only IFD parser for `width`, `height`, `pixelFormatGuid`, `isHdr`, `orientation`, `hasAlpha`, `make`/`model`).
3. `decode/SoftwareDecoders.kt` + `decode/ImageRouter.kt`: Route `ImageFormat.JXR` with `effectiveHdr` & `BitmapBudget`.
4. `decode/HdrDiagnostics.kt` (`HdrSyncProbe.isLikelyHdrHeader`): Add `ImageFormat.JXR -> JxrProbe.isLikelyHdr(header)`.
5. `data/MediaStoreRepo.kt`: Add `'%.jxr'`, `'%.wdp'`, `'%.hdp'` to `EXTRA_IMAGE` (L45), `VISUAL_ONLY` (L50), and `kindOf()` (L916) *(critical because Android MediaStore classifies `.jxr/.wdp/.hdp` as `media_type = 0`!)*.
6. `data/LocalIndexStore.kt` (`FullScanner.IMAGE_EXT` L190): Add `"jxr", "wdp", "hdp"`, `"hif"`, `"ico"`.
7. `util/Thumbnails.kt`: Add `"jxr", "wdp", "hdp"` to `IMAGE_EXTS` (L2817) & `CUSTOM_FIRST_EXTS` (L2822) + `ImageFormat.JXR` decode branch (SDR tonemapped!).
8. `meta/MetaExtractor.kt`: Extract JXR container info (pixel format, bit depth, HDR/scRGB, EXIF Make/Model/Orientation).
9. `res/values*/strings_media.xml`: Localized JXR decode labels (all 10 locales).
10. `AndroidManifest.xml`: Register `.jxr/.wdp/.hdp` + `image/vnd.ms-photo` + `image/jxr` (see Pillar 4).

### 3.4 Verified Microsoft WIC Test Samples (`tools/e2e/jxr_samples/`)
Generated directly via Windows' native `WmpBitmapEncoder` and round-trip verified via `WmpBitmapDecoder` (magic `[49 49 BC 01]`):
- `jxr_sdr_8bit_bgr24.jxr` (`1280×720`, 8-bit SDR BGR24 color bars + grayscale ramp + gradient)
- `jxr_sdr_8bit_bgra32_alpha.jxr` (`800×600`, 8-bit SDR BGRA32 with smooth radial transparency/alpha)
- `jxr_16bit_rgba64.jxr` (`1024×512`, 16-bit integer `Rgba64` smooth gradient)
- `jxr_hdr_scrgb_float32.jxr` (`1280×720`, **true Windows/Xbox/NVIDIA scRGB `Rgba128Float` HDR** with luminance step wedge `20 / 80 / 203 / 400 / 1000 / 2000 nits` + 1000-nit HDR sun!)
- `jxr_legacy_ext.wdp` (`1280×720`, `.wdp` legacy extension test)
- `jxr_exif_rotated_90.hdp` (`1280×720`, `.hdp` extension + embedded EXIF `Make="Microsoft"`, `Model="WIC JXR Reference"`, `Orientation=6 [90° CW]`)

---

## Pillar 4: Complete System "Open With" Registration & External Intent Routing Audit

### 4.1 Complete Inventory of Formats Supported by Agallary vs `AndroidManifest.xml` Gaps
Currently `AndroidManifest.xml:67-82` ONLY registers `image/*`, `video/*`, `audio/*`. On Android 10–17, the following supported formats **FAIL to show Agallary in "Open With" OR crash/fail on open**:

| Category | Supported Formats Missing/Broken on Android 10–17 | Why System "Open With" Fails Today |
|---|---|---|
| **Images** | `.jxr`, `.wdp`, `.hdp`, `.jxl`, `.avif` (API 29–30), `.hif`, `.cr3`, `.raf`, `.orf`, `.rw2`, `.rwl`, `.pef`, `.srw`, `.x3f`, `.nrw`, `.sr2`, `.dng`/`.cr2`/`.nef`/`.arw` (OEMs) | Android `MimeTypeMap` returns `null` / `application/octet-stream` -> does NOT match `image/*`! |
| **Videos** | `.mkv`, `.m2ts`, `.mts`, `.ts`, `.flv`, `.f4v`, `.rmvb`, `.rm`, `.vob`, `.mxf`, `.ogv`, `.asf`, `.wmv`, `.divx`, `.mpg`, `.mpeg`, `.m4v` | File managers send `application/x-matroska`, `application/ogg`, `application/vnd.rn-realmedia-vbr`, `application/mxf`, `application/vnd.ms-asf`, or `application/octet-stream` -> does NOT match `video/*`! |
| **Audio** | `.ogg`, `.oga`, `.opus`, `.flac`, `.ape`, `.mka`, `.ac3`, `.eac3`, `.dts`, `.thd`, `.mlp`, `.wv`, `.dsf`, `.dff`, `.aif`, `.aiff`, `.caf`, `.wma` | File managers send `application/ogg`, `application/x-flac`, `application/x-matroska`, or `application/octet-stream` -> does NOT match `audio/*`! |

### 4.2 Critical Code Bug in `GalleryViewModel.kt:328-355` (`itemForUri`)
Even if a user forces opening an `.mkv` / `.rmvb` / `.flac` / `.opus` / `.m2ts` file with `application/octet-stream` or `application/x-matroska` or `application/ogg`:
- `GalleryViewModel.itemForUri()` ONLY checks `mime.startsWith("video/")` / `mime.startsWith("audio/")` and defaults EVERYTHING else to **`MediaKind.IMAGE`**!
- It also uses `uri.lastPathSegment` instead of querying `OpenableColumns.DISPLAY_NAME` (losing the filename/extension on SAF/Download `content://` URIs)!
- **Result**: Opening an `.mkv`/`.ogg`/`.rmvb`/`.flac` via external Intent opens the **Image Viewer** and fails with `"无法识别的图片格式"`!

### 4.3 Precision Zero-Hijack Registration & Magic-Byte Fallback Plan
1. **`AndroidManifest.xml` (4 Clean `<intent-filter>` Blocks — ZERO Hijacking of `.pdf`/`.zip`/`.apk`/`.txt`)**:
   - **Filter A (`ACTION_VIEW`, standard media)**: `image/*`, `video/*`, `audio/*`.
   - **Filter B (`ACTION_VIEW`, non-media-prefix container MIMEs)**:
     `application/ogg`, `application/x-matroska`, `application/vnd.rn-realmedia`, `application/vnd.rn-realmedia-vbr`, `application/mxf`, `application/x-flac`, `application/vnd.ms-asf`.
   - **Filter C (`ACTION_VIEW`, extension-scoped `content://` + `file://` with `mimeType="*/*"` AND Filter D without `mimeType`)**:
     Register `android:pathPattern` (lowercase + uppercase + multi-dot `.*\\..*\\.ext` on API 29–30, plus `android:pathSuffix` safe or pure `pathPattern` for universal API 29–37 compatibility!) **strictly** for our verified media extension allowlist:
     - Images: `jxr`, `wdp`, `hdp`, `jxl`, `avif`, `heic`, `heif`, `hif`, `dng`, `cr2`, `cr3`, `nef`, `nrw`, `arw`, `sr2`, `raf`, `orf`, `rw2`, `rwl`, `pef`, `srw`, `x3f`, `tif`, `tiff`, `svg`, `ico`
     - Videos: `mkv`, `m2ts`, `mts`, `ts`, `flv`, `f4v`, `rmvb`, `rm`, `vob`, `mxf`, `ogv`, `asf`, `wmv`, `divx`, `mpg`, `mpeg`, `m4v`
     - Audio: `flac`, `ape`, `opus`, `oga`, `mka`, `ac3`, `eac3`, `dts`, `thd`, `mlp`, `wv`, `dsf`, `dff`, `aif`, `aiff`, `caf`, `wma`
   - **Filter E (`ACTION_SEND`)**: `image/*`, `video/*`, `audio/*`, `application/ogg`, `application/x-matroska`, `application/vnd.rn-realmedia-vbr`, `application/mxf`, `application/x-flac`.
2. **`GalleryViewModel.itemForUri()` + `MediaSniffer.kt` Magic-Byte Fallback**:
   - Query `OpenableColumns.DISPLAY_NAME` & `OpenableColumns.SIZE` on `Dispatchers.IO`.
   - Classify `MediaKind` via **3-tier fallback**:
     1. **Magic-byte sniffing (`MediaSniffer.peek(ctx, uri)`)**: Checks `FormatSniffer.detect()` (including JXR/JXL/AVIF/HEIC/RAW) first, then container headers (extend `MediaSniffer.kt` with `.RMF` RMVB/RM, `06 0E 2B 34` MXF, `MAC ` APE, `wvpk` WavPack, `DSD ` DSF, `FRM8` DFF, `FORM..AIFF` AIFF, `caff` CAF, `0B 77` AC-3, `7F FE 80 01` DTS, `F8 72 6F BA` TrueHD!).
     2. **Display-name / URI extension allowlist** (unified `MediaExtensions` object shared by `MediaStoreRepo`, `LocalIndexStore.FullScanner`, `Thumbnails`, and `GalleryViewModel`!).
     3. **MIME type fallback** (`video/*`, `audio/*`, `image/*`, `application/x-matroska` -> VIDEO [or AUDIO if `.mka`], `application/ogg` -> AUDIO [or VIDEO if `.ogv`], `application/vnd.rn-realmedia*` / `application/mxf` / `application/vnd.ms-asf` -> VIDEO, `application/x-flac` -> AUDIO).
   - Also keep `ShareUtil.isPrivateUri` security guard intact!
