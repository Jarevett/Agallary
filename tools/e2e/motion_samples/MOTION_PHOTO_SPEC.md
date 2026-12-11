# Single-File Motion Photo 7-OEM Technical Specification & Decoupled Architecture Blueprint

> **Scope**: Strictly **single-file** embedded Motion Photos (JPEG / HEIC / AVIF) across all 7 target Android OEM ecosystems (**Google Pixel, OPPO/OnePlus/Realme, vivo/iQOO, Samsung, Xiaomi/Redmi/POCO, Huawei, Honor**), covering legacy & modern OS generations, UltraHDR GainMap + MotionPhoto, regular & 8K high-resolution HEVC/AV1 streams, and strict anti-coupling / zero-false-positive guarantees. Dual-file sidecar pairs (`.JPG+.MOV`/`.MP4`) are explicitly out of scope.

---

## 1. Real-World Binary Findings & Current Codebase Gaps

Binary inspection of **14 real public device photos** (including local `格式样张/14-jpg实况.jpg`) plus authoritative open-source OEM specs (`Android Motion Photo Format v1.0`, `deckerst/aves`, `ente-io/motion_photos`, `PetrVys/MotionPhoto2`, `WeiErLiTeo/MotionCraft`, `LengxiQwQ/live-photo-box`, `Map9876/video-to-live-photo-honor`) exposed **6 critical defects** in the current implementation (`MotionPhoto.kt`, `ViewerScreen.kt`, `MotionPhotoPlayer.kt`):

1. **HEIC/AVIF completely gated out in `ViewerScreen.kt`**:
   - All 5 detection sites in `ViewerScreen.kt` (L656, L674, L888, L934, L978) hardcode `format == ImageFormat.JPEG`. Every HEIC Motion Photo (Samsung S20/S23U/S24, Pixel HEIC, OPPO HEIC, Xiaomi HyperOS HEIC, vivo HEIC, Huawei/Honor HarmonyOS/MagicOS HEIC) is silently skipped!
2. **`EOI_GAP_TOLERANCE = 128` breaks real Google Pixel 6 & Honor/Samsung**:
   - Real `real_pixel6_v2.jpg` has a **5,635-byte gap** between the last JPEG `FFD9` (2,704,047) and MP4 `ftyp` (2,709,684), even though XMP `Container:Directory` gives the exact offset (`fileSize - 1,789,460 = 2,709,684`).
   - Requiring `FFD9` within 128 bytes breaks valid XMP/SEF/LIVE_ photos. Validation must instead verify the **MP4 ISO-BMFF top-level box graph** (`ftyp` + `moov`/`moof` + `mdat`).
3. **Unvalidated trailing bytes & Xiaomi↔Samsung coupling trap**:
   - Real `格式样张/14-jpg实况.jpg` (2026 Xiaomi `REDMI K90 Pro Max` HyperOS) writes **BOTH** Google V2 `Container:Directory` **AND** Samsung-compatible SEF (`\x00\x00\x30\x0a...MotionPhoto_Data` pre-header + 75-byte `MotionPhoto_Version=mpv3` + `SEFH` + `SEFT` trailer), AND encodes its video track in **AV1 (`av01`, 1296×1728)**!
   - `Container:Directory` `Item:Length="630554"` includes the 75-byte SEF trailer; pure MP4 ends at `630479`. Similarly, real Samsung S20FE (56B), Tab S9 (111B), S23U HEIC (281B), Ente HEIC (199B nested `sefd` inside `mpvd`!), vivo single-file (377B `uuid` trailer), and Huawei/Honor (60B `LIVE_` ASCII trailer) ALL have trailing bytes after `moov`.
   - Current `MotionPhoto.kt` returns `totalSize - boxGlobal` (leaking trailers into extracted MP4) and accepts truncated `ftyp` garbage without checking `moov`+`mdat`.
   - Worse, a naive SEF-first detector would misclassify modern Xiaomi HyperOS photos as Samsung!
4. **HEIC `meta` box (XMP/EXIF) often lies AFTER multi-MB `mdat`**:
   - Real `real_samsung_s23u_mpv3.heic` layout: `ftyp(0, 24) -> mdat(24, 1.77MB) -> meta(1,772,559, 4136) -> free -> mpvd(1,783,471, 3.55MB) -> sefd(5,339,322, 281)`.
   - Reading only the first 512KB misses HEIC XMP completely! ISOBMFF containers MUST walk top-level boxes via `FileChannel` seeks (O(boxes), ~5–10 seeks even for a 120MB 8K HEIC!).
5. **Three distinct Samsung HEIC generations + Huawei/Honor HEIC `'free'` envelope**:
   - Samsung S20 legacy HEIC (`real_samsung_s20_legacy_seft.heic`): NO XMP, NO `mpvd` — raw MP4 sits directly inside top-level `'sefd'` box after `MotionPhoto_Data`!
   - Samsung S21/S22 HEIC mpv2 (`real_ente_heic_mp.heic`): `'sefd'` is **nested inside `'mpvd'`** AND XMP `Item:Length="80"` is broken/wrong!
   - Samsung S23U/S24/S25 HEIC mpv3 (`real_samsung_s23u_mpv3.heic`): `'mpvd'` + sibling `'sefd'` (`MotionPhoto_Data` holds `"mpv2" + BE32(off) + BE32(len)` pointer, `MotionPhoto_Version="mpv3"`).
   - Huawei/Honor HEIC: NO `'mpvd'`, NO XMP — `[MP4 + 60-byte ASCII LIVE_ trailer]` is wrapped inside the trailing top-level **`'free'`** box!
6. **8K / High-Resolution Detection & Playback bottlenecks**:
   - `MAX_SCAN = 64MB` caps large 8K single-file photos; full-file temp copy (`MotionPhoto.extract`) stalls start-of-playback and burns cache flash on 30–120MB 4K/8K photos.
   - `MotionPhotoPlayer` should stream directly via a zero-copy `MotionPhotoSliceDataSource` (`FileChannel` bounded to `[offset, offset+length)`) for seekable URIs, configure `DefaultTrackSelector` with `setExceedVideoConstraintsIfNecessary(true)` + `setExceedRendererCapabilitiesIfNecessary(true)`, keep `EXTENSION_RENDERER_MODE_ON` + `setEnableDecoderFallback(true)` (supporting H.264, HEVC 8/10-bit, 8K HEVC, and Xiaomi AV1 `av01`!), and account for `videoSize.unappliedRotationDegrees` & `pixelWidthHeightRatio`.

---

## 2. Complete 7-OEM Single-File Protocol Matrix

| Brand (`MotionPhotoBrand`) | Generations / Protocols (`MotionPhotoProtocol`) | Container | Binary Layout & Locating Formula | Exact Trailing Bytes Trimmed | Anti-Coupling Discriminator |
|---|---|---|---|---|---|
| **Google Pixel** | `GOOGLE_MICROVIDEO_V1`, `GOOGLE_MOTION_V2`, `GOOGLE_MPVD_HEIC` | JPEG, HEIC, AVIF | • V1: `GCamera:MicroVideo="1"` + `MicroVideoOffset=L` → `offset = size - L`<br>• V2 JPEG: `GCamera:MotionPhoto="1"` + `Container:Directory` (`Primary` [+ `GainMap`] + `MotionPhoto` `Item:Length=L`, both `<Container:Item .../>` attr & `<rdf:li><Item:...>` child syntax) → `offset = size - L` (tolerate arbitrary pre-`ftyp` gap!)<br>• V2 HEIC/AVIF: top-level `mpvd` box payload `[mpvd.start + hdr .. mpvd.end)` | `0` (or validated MP4 end) | No OEM namespace (`OpCamera`/`MiCamera`), no `SEFT`/`LIVE_`/`vivo` trailer; EXIF Make=`Google` or standard fallback |
| **OPPO / OnePlus / Realme** | `OPPO_OLIVE_V2`, `OPPO_OLIVE_HEIC` | JPEG, HEIC | • XMP namespace `http://ns.oplus.com/photos/1.0/camera/` (`OpCamera:`): `OLivePhotoVersion="1"\|"2"`, `MotionPhotoOwner="oplus"`, `OpCamera:VideoLength`, `OpCamera:MotionPhotoPrimaryPresentationTimestampUs`<br>• Plus `GCamera:MotionPhoto="1"` + `Container:Directory` (2-item or 3-item ProXDR UltraHDR `GainMap` + `MotionPhoto`)<br>• EXIF `UserComment` often `oplus_8388608` / `oplus_11534336`<br>• HEIC: top-level `mpvd` box + `OpCamera:` XMP | Any trailing watermark/metadata after last valid MP4 box | `OpCamera:` / `ns.oplus.com` XMP namespace OR EXIF Make in `{OPPO, OnePlus, realme, oplus}` |
| **vivo / iQOO** | `VIVO_SINGLE_V2`, `VIVO_SINGLE_HEIC` | JPEG, HEIC | • OriginOS 4/5/6 (X300+) single-file: Google V2 `Container:Directory` (`Primary` [+ `GainMap`] + `MotionPhoto` `Item:Length = mp4 + uuidTrailer`)<br>• MP4 `moov` may embed `lpex` child box (`LivePhotoExtension{...}`)<br>• Trailing ISO-BMFF `uuid` box wrapping `vivoMediaExtInfo` + JSON (`com.android.camera.livephoto`) + `cameralbum!` + 28B ID + `FFFFFFFF` + 11B magic `1B2A39485766758493A2B3`<br>• HEIC: top-level `mpvd` box + EXIF Make=`vivo` / `lpex` | Exact vivo `uuid` trailer (~377B) stripped by `Mp4BoxValidator` | Tail contains `vivoMediaExtInfo`+`cameralbum!` OR EXIF Make in `{vivo, iqoo}` OR `lpex` box |
| **Samsung** | `SAMSUNG_SEF_JPEG`, `SAMSUNG_SEFD_LEGACY_HEIC`, `SAMSUNG_MPVD_SEFD_HEIC` | JPEG, HEIC | • JPEG Legacy (no XMP) & One UI `mpv2`/`mpv3`: `SEFH`…`SEFT` footer (last 8B = `u32le(sefhLen) + "SEFT"`). Directory entry `tagType=0x0A30` (`MotionPhoto_Data`) has `relOffset` before `SEFH` & `entryLen`; payload starts at `sefhPos - relOffset + 8 + nameLen`<br>• HEIC Gen 1 (S20 legacy): NO XMP, NO `mpvd`; top-level `sefd` box directly contains raw MP4 at `0x0A30` + `SEFH`/`SEFT`<br>• HEIC Gen 2 (S21/S22 `mpv2`): top-level `mpvd` contains `[MP4][sefd]` (XMP `Item:Length` may be broken!)<br>• HEIC Gen 3 (S23U+ `mpv3`): top-level `mpvd` (`[MP4]`) + sibling `sefd` (`MotionPhoto_Data = "mpv2"+BE32(off)+BE32(len)`) | `56B–281B` (`MotionPhoto_Version` + `SEFH..SEFT` or `sefd` box) | Evaluated **AFTER** Xiaomi guard! Owns `SEFT` JPEG (when Make≠Xiaomi/OPPO/vivo), `sefd` legacy HEIC, and `mpvd+sefd` HEIC |
| **Xiaomi / Redmi / POCO** | `XIAOMI_MICROVIDEO_V1`, `XIAOMI_HYPEROS_V2`, `XIAOMI_HYPEROS_HEIC` | JPEG, HEIC | • Legacy MIUI V1: `GCamera:MicroVideo="1"` + `MicroVideoOffset` + optional `MiCamera:XMPMeta` (`http://ns.xiaomi.com/photos/1.0/camera/`)<br>• Modern HyperOS V2 (incl. 4K/8K HEVC & **AV1 `av01`**): `GCamera:MotionPhoto="1"` + `Container:Directory` (`Primary` `Padding=24` [+ `GainMap`] + `MotionPhoto` `Item:Length = mp4 + 75B SEF`) **PLUS** Samsung-compatible SEF `0x0A30` + `MotionPhoto_Version=mpv3` + `SEFH`/`SEFT`<br>• HyperOS HEIC: top-level `mpvd` box + Xiaomi EXIF/`MiCamera:` | `75B` HyperOS SEF `mpv3` trailer cleanly trimmed by `Mp4BoxValidator` | **Strict guard**: EXIF Make in `{Xiaomi, Redmi, POCO, BlackShark}` OR `MiCamera:`/`ns.xiaomi.com` XMP. **NEVER** steals non-Xiaomi files; runs **BEFORE** Samsung SEF so Xiaomi dual-layer photos aren't mislabeled Samsung! |
| **Huawei** | `HUAWEI_LIVE_FOOTER`, `HUAWEI_HEIC_FREE_LIVE` | JPEG, HEIC | • NO Google XMP required!<br>• Fixed **60-byte right-space-padded ASCII footer** at EOF:<br>  `[0..20)`: `v6_f<frame>` (or legacy `v3_f`/`v1_f`, or blank/zeros in minimal 20B variant)<br>  `[20..40)`: `<startMs>:<durMs>` (or blank)<br>  `[40..60)`: `LIVE_<mp4Len + 20>` (or `LIVE_<mp4Len>`)<br>• `videoOffset = (fileSize - 60) - mp4Len`<br>• HEIC HarmonyOS: `[MP4 + 60B footer]` is wrapped inside the trailing top-level **`'free'`** box! | Exact `60B` ASCII footer stripped | Footer ends with `LIVE_\d+` AND NOT Honor (`!v2_f`, Make≠HONOR, no `HiHonor_`) |
| **Honor** | `HONOR_LIVE_FOOTER`, `HONOR_HEIC_FREE_LIVE` | JPEG, HEIC | • Same 60-byte ASCII footer architecture as Huawei, with:<br>  `[0..20)`: **`v2_f<frame>`**<br>  `[20..40)`: `<startMs>:<durMs>`<br>  `[40..60)`: `LIVE_<mp4Len + 20>`<br>• May contain `HiHonor_OfflineData` / `HiHonor_CWMV2` vendor gap bytes between JPEG EOI and MP4 `ftyp`!<br>• HEIC MagicOS: `[MP4 + 60B footer]` inside trailing `'free'` box | Exact `60B` ASCII footer stripped | Footer ends with `LIVE_\d+` AND (`v2_f` prefix OR EXIF Make=`HONOR` OR `HiHonor_` near pre-video gap) |

---

## 3. Decoupled Architecture Blueprint (`com.agallary.av.media.motion.*`)

Keep `MotionPhoto` (`com.agallary.av.media.MotionPhoto`) as the clean public facade (preserving source compatibility for `ViewerScreen.kt`, `DecodeCache.kt`, and existing tests), backed by strictly decoupled, single-responsibility internal components:

### 3.1 Public Data Models
```kotlin
enum class MotionPhotoBrand(val displayName: String) {
    GOOGLE_PIXEL("Google Pixel"),
    OPPO("OPPO / OnePlus / Realme"),
    VIVO("vivo / iQOO"),
    SAMSUNG("Samsung"),
    XIAOMI("Xiaomi / Redmi"),
    HUAWEI("Huawei"),
    HONOR("Honor"),
    GENERIC("Motion Photo")
}

enum class MotionPhotoProtocol {
    GOOGLE_MICROVIDEO_V1, GOOGLE_MOTION_V2, GOOGLE_MPVD_HEIC,
    OPPO_OLIVE_V2, OPPO_OLIVE_HEIC,
    VIVO_SINGLE_V2, VIVO_SINGLE_HEIC,
    SAMSUNG_SEF_JPEG, SAMSUNG_SEFD_LEGACY_HEIC, SAMSUNG_MPVD_SEFD_HEIC,
    XIAOMI_MICROVIDEO_V1, XIAOMI_HYPEROS_V2, XIAOMI_HYPEROS_HEIC,
    HUAWEI_LIVE_FOOTER, HUAWEI_HEIC_FREE_LIVE,
    HONOR_LIVE_FOOTER, HONOR_HEIC_FREE_LIVE,
    GENERIC_TAIL_SCAN
}

data class Segment(
    val offset: Long,
    val length: Long,
    val brand: MotionPhotoBrand = MotionPhotoBrand.GENERIC,
    val protocol: MotionPhotoProtocol = MotionPhotoProtocol.GENERIC_TAIL_SCAN,
    val presentationTimestampUs: Long = 0L,
    val trailingBytesTrimmed: Long = 0L
) {
    val end: Long get() = offset + length
}
```
And add:
```kotlin
fun isCandidateFormat(format: ImageFormat?): Boolean =
    format == ImageFormat.JPEG || format == ImageFormat.HEIF || format == ImageFormat.AVIF
```

### 3.2 Zero-Copy Random-Access Abstraction (`MotionSource`)
Eliminate duplicated `ByteArray` vs `FileChannel` detection logic! Every strategy runs identically against:
```kotlin
internal interface MotionSource {
    val size: Long
    fun readAt(offset: Long, length: Int): ByteArray?
}
```
Two tiny implementations: `ByteArrayMotionSource(bytes)` and `FileChannelMotionSource(channel, fileSize)` (capped at safe per-read sizes, ZERO full-file heap load — works seamlessly on 120MB+ 8K Live Photos!).

### 3.3 Shared Low-Level Validators & Container Parsers (Zero OEM Logic!)
1. **`Mp4BoxValidator.validate(source, startOffset, maxEnd): Pair<Long, Long>?`**:
   - Reads only 8–16 byte box headers via `source.readAt()` (never reads `mdat` payload bytes into RAM!).
   - Verifies first box is `ftyp` (`16 <= size <= 256`), major brand ∈ `MP4_VIDEO_BRANDS` (`isom`, `iso2`, `iso4`, `iso5`, `iso6`, `mp41`, `mp42`, `avc1`, `hev1`, `hvc1`, `qt  `, `M4V `, `3gp4`, `3gp5`, `msnv`) and ∉ `NOT_VIDEO_BRANDS` (`heic`, `avif`, `msf1`, `avis`, `M4A `, etc.).
   - Walks top-level boxes (max 256 steps) while box type ∈ `VALID_MP4_TOP_BOXES` (`ftyp`, `moov`, `mdat`, `free`, `skip`, `wide`, `udta`, `meta`, `moof`, `mfra`, `uuid`, `pdin`, `styp`, `sidx`).
   - Stops cleanly BEFORE any non-MP4 box (`sefd`), raw OEM ASCII/SEF trailer, OR trailing OEM `uuid` box containing `vivoMediaExtInfo`/`cameralbum!` (when `hasMoov && hasMdat` is already true).
   - **Requires BOTH `hasMoov` (`moov` or `moof`) AND `hasMdat`**, returning exact `(startOffset, cleanEnd - startOffset)`. This simultaneously kills corrupt/truncated false positives AND trims every OEM footer to the exact byte!
2. **`IsoBmffBoxWalker.scanTopLevel(source): List<BoxInfo>`**:
   - Seeks top-level boxes in O(boxes) without touching `mdat` bytes (so 15MB `mdat` before `meta` takes 1 seek!).
   - Hard-rejects animated sequences upfront: if `ftyp` contains `msf1`/`avis` OR any top-level `moov` box exists → NOT a Motion Photo (return `null` immediately!).
3. **`MotionProbeContext`** (computed once per file before running strategies):
   - `container`: `JPEG` or `ISOBMFF`
   - `topBoxes`: top-level boxes (if `ISOBMFF`)
   - `xmp`: extracted from JPEG head (≤512KB) OR ISOBMFF `meta`/`uuid` boxes (even after multi-MB `mdat`!)
   - `exifMakeBrand`: lightweight TIFF IFD0 `0x010F` (Make) reader scanning JPEG APP1 / ISOBMFF `meta`/`Exif` boxes (no full-file read, handles multiple `Exif\x00\x00` hits!)
   - `presentationTimestampUs`: parsed from `GCamera:MotionPhotoPresentationTimestampUs` / `OpCamera:MotionPhotoPrimaryPresentationTimestampUs` / `GCamera:MicroVideoPresentationTimestampUs`
   - `containerMotionLength`: parsed from `Container:Directory` (both `<Container:Item .../>` attribute syntax AND `<rdf:li><Item:...>` child syntax)
   - `microVideoOffset`: parsed from `GCamera:MicroVideoOffset`
   - `opVideoLength`: parsed from `OpCamera:VideoLength`
   - **Hard negative guard**: `isMotionExplicitlyDisabled(xmp)` (`MotionPhoto <= 0`, or `MicroVideo <= 0` without `MotionPhoto="1"` or valid `Container:Directory` `MotionPhoto` item) → immediately abort and return `null`!
4. **`SefTrailerParser`**:
   - Pure parser for Samsung Extensible Format (`SEFH`..`SEFT`) trailer at the end of a file or `sefd` box; resolves tag `0x0A30` (`MotionPhoto_Data`) via `sefhPos - relOffset + 8 + nameLen` with zero full-file scan!

### 3.4 Decoupled Strategy Pipeline (Strict Priority Order, Zero Cross-Coupling!)
```kotlin
internal fun interface MotionPhotoStrategy {
    fun detect(source: MotionSource, ctx: MotionProbeContext): MotionPhoto.Segment?
}
```
Ordered strategy registry (each in its own isolated strategy class/object):
1. **`HuaweiHonorLiveFooterStrategy`** (JPEG & HEIC trailing `'free'` box):
   - Reads only the final 60 bytes of `source`. Matches `LIVE_<digits>` in `[40..60)`.
   - Tries `candLen = rawLen - 20` then `rawLen`; validates MP4 bounds via `Mp4BoxValidator` inside `[0 .. size - 60]`.
   - Discriminates **Honor** vs **Huawei** strictly via `v2_f` prefix OR `exifMakeBrand == HONOR` OR `HiHonor_` in 4KB pre-video gap.
2. **`IsoBmffMotionStrategy`** (HEIC / AVIF only):
   - Sub-branch A (`mpvd` box): validates MP4 inside `[mpvd.payloadStart .. mpvd.end]` (automatically trims nested `sefd` inside `mpvd`, immune to broken XMP `Item:Length="80"`!). Discriminates brand strictly: `OpCamera:`/`OPPO` → `OPPO_OLIVE_HEIC`; `MiCamera:`/`ns.xiaomi.com`/`XIAOMI` → `XIAOMI_HYPEROS_HEIC`; `VIVO` or `lpex` inside `moov` → `VIVO_SINGLE_HEIC`; sibling/nested `sefd` or `SAMSUNG` → `SAMSUNG_MPVD_SEFD_HEIC`; else `GOOGLE_MPVD_HEIC`.
   - Sub-branch B (Samsung S20 legacy `sefd` without `mpvd`): parses `SEFH..SEFT` inside `sefd` box, locates `0x0A30` (`MotionPhoto_Data`), validates raw MP4 via `Mp4BoxValidator` → `SAMSUNG_SEFD_LEGACY_HEIC`.
   - Sub-branch C (unwrapped appended MP4 after last HEIC box): if XMP declares `MotionPhoto` length and valid MP4 exists after last HEIC box.
   - Returns `null` for ISOBMFF if none matched (never falls into JPEG strategies!).
3. **`OppoOLiveJpegStrategy`**:
   - Guard: `OpCamera:` / `ns.oplus.com` in XMP (or `exifMakeBrand == OPPO` with declared video length).
   - Resolves `containerMotionLength` / `opVideoLength` via `resolveDeclaredLength()` + `Mp4BoxValidator` → `OPPO_OLIVE_V2`.
4. **`VivoSingleJpegStrategy`**:
   - Guard: last 4KB contains `vivoMediaExtInfo` + `cameralbum!`, OR `exifMakeBrand == VIVO` with declared video length.
   - Resolves `containerMotionLength` / `microVideoOffset` via `resolveDeclaredLength()` + `Mp4BoxValidator` (which strips the trailing vivo `uuid` box!) → `VIVO_SINGLE_V2`.
5. **`XiaomiJpegStrategy`** (**Explicitly runs BEFORE Samsung SEF!**):
   - Strict guard: `exifMakeBrand == XIAOMI` OR `MiCamera:`/`ns.xiaomi.com` in XMP.
   - If `containerMotionLength != null` → `resolveDeclaredLength()` + `Mp4BoxValidator` (trims 75B HyperOS SEF `mpv3` trailer!) → `XIAOMI_HYPEROS_V2`.
   - Else if `microVideoOffset != null` → `resolveDeclaredLength()` + `Mp4BoxValidator` → `XIAOMI_MICROVIDEO_V1`.
   - Never matches non-Xiaomi photos!
6. **`SamsungSefJpegStrategy`**:
   - Guard: file ends with `"SEFT"`.
   - Parses `SEFH..SEFT` via `SefTrailerParser` (reading only the tail directory + `0x0A30` header, zero full-file scan!), validates MP4 bounds inside `[mpOff .. min(sefhPos, entryEnd)]` → `SAMSUNG_SEF_JPEG` (respecting EXIF brand if another OEM borrowed SEF without XMP).
7. **`GoogleStandardJpegStrategy`**:
   - Handles Pixel V2 (`Container:Directory` attr & `<rdf:li>` child, UltraHDR 3-item `Primary`+`GainMap`+`MotionPhoto`, arbitrary pre-`ftyp` gap like Pixel 6's 5,635B!) → `GOOGLE_MOTION_V2`, and Pixel V1 (`MicroVideoOffset`) → `GOOGLE_MICROVIDEO_V1`.
8. **`GenericTailScanFallbackStrategy`** (strictly guarded last-resort JPEG fallback):
   - Only runs if NO strategy above matched AND `xmp` does NOT explicitly disable motion AND container is JPEG.
   - Chunked 1MB backward scan up to `MAX_SCAN = 128MB` (raised from 64MB for 8K!), looking for `ftyp` that passes BOTH `Mp4BoxValidator` (full `ftyp` + `moov`/`moof` + `mdat`!) AND has a preceding JPEG `FFD9` within 4KB.

### 3.5 Zero-Copy Streaming Playback & 8K Support
1. **`MotionPhotoSliceDataSource` (`com.agallary.av.media.MotionPhotoSliceDataSource`)**:
   - Subclass of Media3 `BaseDataSource(isNetwork = false)` accepting `(context, sourceUri, segment.offset, segment.length)`.
   - Opens `ParcelFileDescriptor` → `FileInputStream(pfd.fileDescriptor).channel` (`FileChannel`).
   - Translates `dataSpec.position` to `segment.offset + dataSpec.position` and clamps `bytesRemaining` to `segment.length - dataSpec.position`.
   - **Zero temp-file copy**, **zero heap bloat**, **instant O(1) seek for `moov`-at-end 8K/100MB MP4s**, and **100% invisible OEM trailing footers**!
   - Keep `MotionPhoto.extract()` (now strictly copying `[segment.offset, segment.offset + segment.length)` with trailing bytes trimmed!) as fallback when `sourceUri` is non-seekable or when `MediaProbe.probe` needs a file URI.
2. **`MotionPhotoPlayer.kt` upgrades**:
   - Accept optional `segment: MotionPhoto.Segment?` alongside `uri: Uri`; when `segment != null` and `uri` is seekable, feed `MotionPhotoSliceDataSource.Factory(context, uri, segment)` directly to `DefaultMediaSourceFactory`!
   - Configure `DefaultTrackSelector(context)` with:
     ```kotlin
     parameters = buildUponParameters()
         .setExceedVideoConstraintsIfNecessary(true)
         .setExceedRendererCapabilitiesIfNecessary(true)
         .build()
     ```
     combined with existing `EXTENSION_RENDERER_MODE_ON` + `setEnableDecoderFallback(true)` so **8K HEVC (7680×4320), 4K 10-bit HEVC, and Xiaomi AV1 (`av01`)** select the video track and fall back to software/extension codecs cleanly if hardware codec max resolution is exceeded!
   - In `onVideoSizeChanged`, compute visual aspect using `pixelWidthHeightRatio` and swap W/H if `videoSize.unappliedRotationDegrees % 180 != 0`.
3. **`ViewerScreen.kt` integration**:
   - Replace all 5 `format == ImageFormat.JPEG` gates with `MotionPhoto.isCandidateFormat(format)`.
   - Log structured detection telemetry on every hit:
     `AppLog.i("[MotionPhoto] detect brand=${seg.brand.name} protocol=${seg.protocol.name} format=${fmt.label} offset=${seg.offset} length=${seg.length} trimmed=${seg.trailingBytesTrimmed} ptsUs=${seg.presentationTimestampUs} name=$name")`
   - In `MetadataSheet` (full-screen info sheet!), display a clean row when `motionSegment != null`, e.g., `实况协议`: `"${seg.brand.displayName} (${seg.protocol.name})"`.

---

## 4. Verified Test Sample Suite (`tools/e2e/motion_samples/`)

All **33 samples** (14 `real_public` + 19 `spec_crafted` | **26 positive** across all 7 OEMs + **7 negative controls**) have been binary-analyzed via `analyze_samples.py`, verified for cover-image decode (`ffmpeg`, 0/33 failures), and verified for clean extracted MP4 playability (`ffprobe`, 26/26 valid, 0/7 false positives). Full machine-readable ground truth is in `tools/e2e/motion_samples/MANIFEST.json`.

### Positive Samples (26)
| File | Source | Brand | Protocol | Offset | Clean Len | Trimmed | Video Track (`ffprobe`) |
|---|---|---|---|---:|---:|---:|---|
| `real_pixel_v1_microvideo.jpg` | `real_public` | `GOOGLE_PIXEL` | `GOOGLE_MICROVIDEO_V1` | 4,132,498 | 3,355,275 | 0 | h264 1024×768 30.5fps 2.17s |
| `real_pixel6_v2.jpg` | `real_public` | `GOOGLE_PIXEL` | `GOOGLE_MOTION_V2` | 2,709,684 | 1,789,460 | 0 | hevc 1440×1080 27.5fps 0.98s *(5,635B EOI gap!)* |
| `real_pixel9_ultrahdr_v2.jpg` | `real_public` | `GOOGLE_PIXEL` | `GOOGLE_MOTION_V2` | 1,754,545 | 3,022,367 | 0 | hevc 1920×1080 28.7fps 1.64s *(UltraHDR GainMap)* |
| `crafted_pixel_heic_mpvd_v2.heic` | `spec_crafted` | `GOOGLE_PIXEL` | `GOOGLE_MPVD_HEIC` | 63,190 | 314,930 | 0 | h264 640×480 24fps 1.2s |
| `crafted_google_v2_rdf_child_syntax.jpg` | `spec_crafted` | `GOOGLE_PIXEL` | `GOOGLE_MOTION_V2` | 3,299 | 314,930 | 0 | h264 640×480 24fps 1.2s *(`<rdf:li>` child syntax)* |
| `crafted_oppo_coloros_olive_v2.jpg` | `spec_crafted` | `OPPO` | `OPPO_OLIVE_V2` | 3,456 | 314,930 | 0 | h264 640×480 24fps 1.2s |
| `crafted_oppo_coloros_ultrahdr_hevc.jpg` | `spec_crafted` | `OPPO` | `OPPO_OLIVE_V2` | 4,327 | 276,891 | 0 | hevc 1280×720 30fps 1.2s *(ProXDR GainMap)* |
| `crafted_oppo_coloros_olive.heic` | `spec_crafted` | `OPPO` | `OPPO_OLIVE_HEIC` | 63,361 | 276,891 | 0 | hevc 1280×720 30fps 1.2s |
| `crafted_vivo_originos_single_x300.jpg` | `spec_crafted` | `VIVO` | `VIVO_SINGLE_V2` | 3,123 | 315,014 | 377 | h264 640×480 24fps 1.2s *(`lpex`+`uuid` trimmed)* |
| `crafted_vivo_originos_ultrahdr_single.jpg` | `spec_crafted` | `VIVO` | `VIVO_SINGLE_V2` | 4,027 | 276,975 | 377 | hevc 1280×720 30fps 1.2s *(UltraHDR+`uuid`)* |
| `crafted_vivo_originos_single.heic` | `spec_crafted` | `VIVO` | `VIVO_SINGLE_HEIC` | 63,186 | 276,975 | 0 | hevc 1280×720 30fps 1.2s |
| `real_samsung_legacy_seft.jpg` | `real_public` | `SAMSUNG` | `SAMSUNG_SEF_JPEG` | 3,366,251 | 4,647,675 | 56 | h264 1440×1080 15fps 2.93s *(NO XMP!)* |
| `real_samsung_s20fe_mpv2.jpg` | `real_public` | `SAMSUNG` | `SAMSUNG_SEF_JPEG` | 2,416,286 | 3,000,815 | 56 | h264 1440×1080 30fps 1.57s |
| `real_samsung_tabs9_mpv3.jpg` | `real_public` | `SAMSUNG` | `SAMSUNG_SEF_JPEG` | 6,270,614 | 1,386,527 | 111 | hevc 1440×1080 30fps 1.03s |
| `real_samsung_s20_legacy_seft.heic` | `real_public` | `SAMSUNG` | `SAMSUNG_SEFD_LEGACY_HEIC` | 2,749,488 | 3,005,799 | 56 | hevc 1440×1080 30fps 2.93s *(raw MP4 in `sefd`!)* |
| `real_samsung_s23u_mpv3.heic` | `real_public` | `SAMSUNG` | `SAMSUNG_MPVD_SEFD_HEIC` | 1,783,479 | 3,555,843 | 281 | hevc 1440×1080 30fps 2.80s *(`meta` after 1.77MB `mdat`!)* |
| `real_ente_heic_mp.heic` | `real_public` | `SAMSUNG` | `SAMSUNG_MPVD_SEFD_HEIC` | 1,455,411 | 2,193,459 | 199 | hevc 1440×1080 29.8fps 2.08s *(nested `sefd`, broken XMP!)* |
| `real_xiaomi_redmi_k90_hyperos.jpg` | `real_public` | `XIAOMI` | `XIAOMI_HYPEROS_V2` | 3,180,099 | 630,479 | 75 | **av1** 1296×1728 28.6fps 3.11s *(dual SEF `mpv3`!)* |
| `crafted_xiaomi_miui_legacy_v1.jpg` | `spec_crafted` | `XIAOMI` | `XIAOMI_MICROVIDEO_V1` | 2,745 | 314,930 | 0 | h264 640×480 24fps 1.2s *(`MiCamera:XMPMeta`)* |
| `crafted_xiaomi_hyperos_heic.heic` | `spec_crafted` | `XIAOMI` | `XIAOMI_HYPEROS_HEIC` | 63,253 | 276,891 | 0 | hevc 1280×720 30fps 1.2s |
| `crafted_xiaomi_8k_hevc_live.jpg` | `spec_crafted` | `XIAOMI` | `XIAOMI_HYPEROS_V2` | 13,710 | 1,782,316 | 75 | **hevc 7680×4320 (8K)** 10fps 0.4s *(SEF `mpv3`)* |
| `crafted_huawei_harmonyos_v6_live.jpg` | `spec_crafted` | `HUAWEI` | `HUAWEI_LIVE_FOOTER` | 2,093 | 276,891 | 60 | hevc 1280×720 30fps 1.2s *(`v6_f15`+`LIVE_`)* |
| `crafted_huawei_harmonyos_minimal_20b.jpg` | `spec_crafted` | `HUAWEI` | `HUAWEI_LIVE_FOOTER` | 2,091 | 314,930 | 60 | h264 640×480 24fps 1.2s *(minimal 20B `LIVE_`)* |
| `crafted_huawei_harmonyos_heic_free.heic` | `spec_crafted` | `HUAWEI` | `HUAWEI_HEIC_FREE_LIVE` | 62,133 | 276,891 | 60 | hevc 1280×720 30fps 1.2s *(trailing `'free'` box!)* |
| `crafted_honor_magicos_v2_live.jpg` | `spec_crafted` | `HONOR` | `HONOR_LIVE_FOOTER` | 2,153 | 276,891 | 60 | hevc 1280×720 30fps 1.2s *(`v2_f12`+`HiHonor_OfflineData`)* |
| `crafted_honor_magicos_heic_free.heic` | `spec_crafted` | `HONOR` | `HONOR_HEIC_FREE_LIVE` | 62,131 | 276,891 | 60 | hevc 1280×720 30fps 1.2s *(trailing `'free'` box!)* |

### Negative Controls (7 — MUST ALL return `null`)
- `neg_real_pixel8_ultrahdr_only.jpg` (`real_public`, UltraHDR GainMap-only JPEG)
- `neg_plain_jpeg.jpg` (`spec_crafted`, ordinary JPEG)
- `neg_disabled_motionphoto_zero.jpg` (`spec_crafted`, `GCamera:MotionPhoto="0"` with stale MP4 tail)
- `neg_truncated_corrupt_ftyp.jpg` (`spec_crafted`, `MotionPhoto="1"` with corrupt truncated tail)
- `neg_plain_heic.heic` (`real_public`, static HDR HEIC)
- `neg_animated_heic_msf1.heic` (`real_public`, animated HEIC sequence `msf1` + top-level `moov`)
- `neg_animated_avif.avif` (`real_public`, animated AVIF sequence)

---

## 6. Wave-2 Real-World Wild Sample Stress-Test Findings (+23 Real Camera Photos → 57 Total)

Expanded `tools/e2e/motion_samples/` from 33 to **57 verified samples** (**37 `real_public` + 20 `spec_crafted` | 49 positive + 8 negative controls**), adding **23 genuine wild camera-shot files** spanning OPPO ColorOS 15 & ColorOS 16 Dual-Stream, OnePlus GCam, vivo S60 & 4K single-file, Xiaomi 2025/2026/4K UltraHDR, Samsung One UI 5/6/7 UltraHDR + Galaxy A34 + S20FE `.heif` + Smart-Switch migrated Apple→Samsung HEIC + 2026 Samsung HEIC, Google Pixel 2 (2018 MVIMG) / 6 Pro / 8a, and official AndroidX Media3 `sample_MP.heic` / 2-HEVC-track / no-EXIF / video-removed negative control, plus 1 crafted Huawei `v3_f31_c` +1B offset-variance vector (`pulsejet/memories PR #1703`).

### 7 Newly Discovered Real-World Wild Quirks
1. **OPPO Find X9 ColorOS 16 Dual-Stream UltraHDR (`real_oppo_coloros16_dualstream_ultrahdr.jpg`, 24.9MB)**:
   - Contains **TWO embedded `ftypmp42` streams**! `Container:Directory` `Item:Length="18120097"` spans `[main 3840×3360 HEVC MP4 (16,382,706B)] + [18,732B OPPO Find X9 metadata/hassel_style block] + [1.71MB secondary MP4 stream] + [jxrs footer]`.
   - `OpCamera:VideoLength="16382706"` equals the exact primary MP4 length. Because `OppoOLiveJpegStrategy` resolves `dirLength` first (`fileSize - 18,120,097 = 6,809,684`) and `Mp4BoxValidator` stops cleanly at the end of the first valid MP4, it extracts the EXACT 16,382,706-byte 4K HDR video and trims **1,737,391 bytes** cleanly!
2. **OPPO Find X8 Ultra ColorOS 15 (`real_oppo_coloros15_ultrahdr.jpg`, 13.4MB)**:
   - Appends a **2,572-byte `jxrs` JSON watermark/metadata footer** (`watermark.device`, `private.emptyspace`, `jxrs\r\x01\x00\x00`) AFTER `moov` inside `Container:Directory` `Item:Length` (`8,749,137` vs pure MP4 `8,746,565 = OpCamera:VideoLength`). Cleanly trimmed by `Mp4BoxValidator`!
3. **Real vivo S60 & 4K Single-File Live Photos (`real_vivo_single_sdr_01.jpg`, `02.jpg`, 3840×2880 HEVC)**:
   - Declares `xmlns:VCamera="http://ns.vivo.com/photos/1.0/camera/"`, `VCamera:VMotionPhotoVersion="1"`, `VCamera:VMotionPhotoSource="1"`, `VCamera:VMediaKitVersion="1.0.0.7"`.
   - Appends a **2,208–2,231B** top-level `uuid` box (`vivoMediaExtInfo` + JSON face-tracking boxes + `cameralbum!` + `motionphoto00010000000000000` + `FFFFFFFF` + 11B magic `1B2A39485766758493A2B3`) — confirming our Stage-1 spec byte-for-byte!
   - **Hardening upgrade for `VivoSingleJpegStrategy`**: Also match `VCamera:` / `ns.vivo.com` XMP, expand tail probe from 4KB → 16KB (for large face-box JSON), and accept `cameralbum!` + 11B vivo magic even without `vivoMediaExtInfo`.
4. **OnePlus GCam without `OpCamera:` (`real_pixel_2021_mp.jpg`)**:
   - EXIF `Make="OnePlus"`, pure Google V2 XMP (NO `OpCamera:`/`ns.oplus.com`).
   - **Hardening upgrade for `OppoOLiveJpegStrategy`**: Require `OpCamera:` / `ns.oplus.com` / `ctx.opLength != null` (or trailing `jxrs` marker) so pure GCam photos shot on OnePlus/OPPO cleanly fall through to `GoogleStandardJpegStrategy` → `(brand=OPPO, protocol=GOOGLE_MOTION_V2)` instead of mislabeling as `OPPO_OLIVE_V2`.
5. **Samsung One UI 7 `MotionPhoto_AutoPlay` (`0x0A33`) Dual-MP4 (`real_samsung_ultrahdr_01.heic`, `02.jpg`)**:
   - `real_samsung_ultrahdr_02.jpg` embeds **TWO `ftypmp42` streams** (`0x0A33` `MotionPhoto_AutoPlay` 466KB preview + `0x0A30` `MotionPhoto_Data` 1.06MB full video); `SefTrailerParser` picks `0x0A30` cleanly!
   - `real_samsung_ultrahdr_01.heic` puts a **605KB `sefd` box** (containing 604KB `MotionPhoto_AutoPlay`) after `mpvd`; `IsoBmffMotionStrategy` cleanly slices `mpvd` and trims 605,040B!
6. **Samsung Smart-Switch Migrated Apple Live Photo (`real_samsung_smartswitch_heic.heic`) & Pixel 8a 64-bit `mdat` (`real_pixel8a_immich.jpg`) & Xiaomi 2025 Hybrid (`real_xiaomi_mvimg_2025.jpg`)**:
   - Smart Switch keeps EXIF `Make="Apple"` and wraps raw QuickTime (`ftypqt  ` + `wide` + `pcm_s16le` audio!) inside Samsung `sefd` `0x0A30` — caught 100% by `SAMSUNG_SEFD_LEGACY_HEIC`!
   - Real Pixel 8a writes a **64-bit extended `mdat` box (`size == 1`)** even for a 2.97MB MP4 — handled cleanly by `Mp4BoxValidator`'s `sz == 1L` 64-bit box reader!
   - Real Xiaomi 2025 writes an **UltraHDR `Container:Directory` (`Primary`+`GainMap` ONLY, no `MotionPhoto` item)** + **`GCamera:MicroVideoOffset`** — caught cleanly by `XiaomiJpegStrategy` V1 fallback!
7. **Huawei EMUI `v3_f31_c` +1B Offset Variance (`crafted_huawei_emui_v3_plus1_quirk.jpg`, verified via `pulsejet/memories PR #1703`)**:
   - Real Huawei `v3_f31_c` files can have `LIVE_<mp4Len + 21>` (offset off by +1B) or 40B footers.
   - **Hardening upgrade for `HuaweiHonorLiveFooterStrategy`**: Check `footerSizes = intArrayOf(60, 40, 20, 80)` and add a ±64B `ftyp` calibration window around `vidOff` validated strictly by `Mp4BoxValidator`.

---

## 5. Verification Checklist for `@fixer` & `@emu-tester`

1. **JVM Unit Tests (`@fixer` writes, `@emu-tester` runs)**:
   - Data-driven JUnit test loading `tools/e2e/motion_samples/MANIFEST.json` and running BOTH `MotionPhoto.detect(ByteArray)` AND `FileChannel` streaming detection on ALL **33 samples**, asserting 100% exact match on `isMotion`, `brand`, `protocol`, `offset`, `length`, and `trailingBytesTrimmed`!
2. **Emulator Dual Verification — Screenshot + Logcat (`@emu-tester`)**:
   - Push representative samples covering all **7 OEMs** (including real Pixel 9 UltraHDR, real Pixel 6 5.6KB-gap, real Samsung S23U HEIC, real Samsung S20 legacy HEIC, real Samsung legacy SEFT JPG, real Xiaomi REDMI K90 AV1 HyperOS, crafted Xiaomi 8K HEVC, OPPO OLive, vivo OriginOS X300 single-file, Huawei HarmonyOS JPEG & HEIC `free`, Honor MagicOS JPEG & HEIC `free`, plus `neg_real_pixel8_ultrahdr_only.jpg` & `neg_animated_heic_msf1.heic`).
   - Verify for every positive sample: `[MotionPhoto] detect brand=... protocol=...`, live badge/play button visible in screenshot, tap play → `实况播放：state=READY` + `实况播放：首帧已渲染` in logcat + live playback screenshot!
   - Verify for every negative sample: NO `[MotionPhoto] detect` hit and NO Motion Photo play button!
