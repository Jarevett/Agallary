#include <android/bitmap.h>
#include <android/log.h>
#include <atomic>
#include <dlfcn.h>
#include <errno.h>
#include <jni.h>
#include <math.h>
#include <pthread.h>
#include <stddef.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#if defined(__aarch64__)
#include <arm_neon.h>
#endif
#include "hdr_tonemap.h"

#define LOG_TAG "AgallaryHdrJni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

// ---------------------------------------------------------------------------
// IEEE 754 binary32 -> binary16 (round-to-nearest-even, finite clamped)
// ---------------------------------------------------------------------------
inline uint16_t floatToHalf(float f) {
    if (!(f == f)) return 0; // NaN -> 0
    if (f > 65504.0f) f = 65504.0f;
    if (f < -65504.0f) f = -65504.0f;
    uint32_t x;
    memcpy(&x, &f, sizeof(x));
    uint32_t sign = (x >> 16) & 0x8000u;
    uint32_t mantissa = x & 0x007FFFFFu;
    int32_t exp = static_cast<int32_t>((x >> 23) & 0xFFu) - 127 + 15;

    if (exp <= 0) {
        if (exp < -10) return static_cast<uint16_t>(sign);
        mantissa = (mantissa | 0x00800000u) >> (1 - exp);
        // round to nearest even
        if ((mantissa & 0x00001000u) && ((mantissa & 0x00000FFFu) || (mantissa & 0x00002000u))) {
            mantissa += 0x00002000u;
        }
        return static_cast<uint16_t>(sign | (mantissa >> 13));
    } else if (exp >= 31) {
        return static_cast<uint16_t>(sign | 0x7BFFu);
    } else {
        uint32_t roundBit = mantissa & 0x00001000u;
        if (roundBit && ((mantissa & 0x00000FFFu) || (mantissa & 0x00002000u))) {
            mantissa += 0x00002000u;
            if (mantissa & 0x00800000u) {
                mantissa = 0;
                exp += 1;
                if (exp >= 31) return static_cast<uint16_t>(sign | 0x7BFFu);
            }
        }
        return static_cast<uint16_t>(sign | (static_cast<uint32_t>(exp) << 10) | (mantissa >> 13));
    }
}

inline float clampf(float v, float lo, float hi) {
    return v < lo ? lo : (v > hi ? hi : v);
}

// ---------------------------------------------------------------------------
// HDR Transfer Functions (SMPTE ST 2084 PQ & ITU-R BT.2100 HLG)
// ---------------------------------------------------------------------------
constexpr double PQ_M1 = 2610.0 / 16384.0;
constexpr double PQ_M2 = 2523.0 / 4096.0 * 128.0;
constexpr double PQ_C1 = 3424.0 / 4096.0;
constexpr double PQ_C2 = 2413.0 / 4096.0 * 32.0;
constexpr double PQ_C3 = 2392.0 / 4096.0 * 32.0;

inline float pqEotf(float v) {
    if (v <= 0.0f) return 0.0f;
    double vp = pow(static_cast<double>(v), 1.0 / PQ_M2);
    double num = vp - PQ_C1;
    if (num <= 0.0) return 0.0f;
    double den = PQ_C2 - PQ_C3 * vp;
    if (den < 1e-9) den = 1e-9;
    return static_cast<float>(pow(num / den, 1.0 / PQ_M1));
}

inline float pqOetf(float lin) {
    if (lin <= 0.0f) return 0.0f;
    if (lin >= 1.0f) return 1.0f;
    double y = pow(static_cast<double>(lin), PQ_M1);
    double num = PQ_C1 + PQ_C2 * y;
    double den = 1.0 + PQ_C3 * y;
    return static_cast<float>(pow(num / den, PQ_M2));
}

constexpr double HLG_A = 0.17883277;
constexpr double HLG_B = 0.28466892;
constexpr double HLG_C = 0.55991073;

inline float hlgInvOetf(float v) {
    if (v <= 0.0f) return 0.0f;
    double d = static_cast<double>(v);
    if (d <= 0.5) return static_cast<float>((d * d) / 3.0);
    return static_cast<float>((exp((d - HLG_C) / HLG_A) + HLG_B) / 12.0);
}

inline float hlgOetf(float lin) {
    if (lin <= 0.0f) return 0.0f;
    double d = static_cast<double>(lin);
    if (d <= 1.0 / 12.0) return static_cast<float>(sqrt(3.0 * d));
    return static_cast<float>(HLG_A * log(12.0 * d - HLG_B) + HLG_C);
}

// ---------------------------------------------------------------------------
// 3x3 Color Gamut Conversion Matrices (D65)
// ---------------------------------------------------------------------------
inline void bt2020ToSrgb(float r, float g, float b, float& or_, float& og, float& ob) {
    or_ =  1.6604910f * r - 0.5876411f * g - 0.0728499f * b;
    og  = -0.1245505f * r + 1.1328999f * g - 0.0083494f * b;
    ob  = -0.0181508f * r - 0.1005789f * g + 1.1187297f * b;
}

inline void p3ToSrgb(float r, float g, float b, float& or_, float& og, float& ob) {
    or_ =  1.2249402f * r - 0.2249402f * g;
    og  = -0.0420570f * r + 1.0420570f * g;
    ob  = -0.0196376f * r - 0.0786360f * g + 1.0982736f * b;
}

inline void p3ToBt2020(float r, float g, float b, float& or_, float& og, float& ob) {
    or_ =  0.7538330f * r + 0.1985974f * g + 0.0475696f * b;
    og  =  0.0457438f * r + 0.9417772f * g + 0.0124789f * b;
    ob  = -0.0012103f * r + 0.0176017f * g + 0.9836086f * b;
}

inline void srgbToBt2020(float r, float g, float b, float& or_, float& og, float& ob) {
    or_ =  0.6274039f * r + 0.3292830f * g + 0.0433131f * b;
    og  =  0.0690973f * r + 0.9195404f * g + 0.0113623f * b;
    ob  =  0.0163914f * r + 0.0880133f * g + 0.8955953f * b;
}

// Convert non-linear (PQ or HLG) RGB in `srcPrimaries` (1=BT709/sRGB, 9=BT2020, 11/12=P3)
// into target encoding:
//   targetMode == 1: BT2020_PQ  (PQ-encoded BT.2020 [0..1])
//   targetMode == 2: BT2020_HLG (HLG-encoded BT.2020 [0..1])
//   targetMode == 3: LINEAR_EXTENDED_SRGB (linear sRGB where 1.0 = 203 nits)
inline void convertHdrRgb(
    float r, float g, float b,
    int srcPrimaries, int srcTransfer, int targetMode,
    float& outR, float& outG, float& outB
) {
    const bool srcPq = (srcTransfer == 16);
    const bool srcHlg = (srcTransfer == 18);

    // Fast path: source is already BT.2020 PQ -> BT2020_PQ or BT.2020 HLG -> BT2020_HLG!
    if (srcPrimaries == 9 && ((srcPq && targetMode == 1) || (srcHlg && targetMode == 2))) {
        outR = clampf(r, 0.0f, 1.0f);
        outG = clampf(g, 0.0f, 1.0f);
        outB = clampf(b, 0.0f, 1.0f);
        return;
    }

    // Linearize
    float lr = srcPq ? pqEotf(r) : (srcHlg ? hlgInvOetf(r) : r);
    float lg = srcPq ? pqEotf(g) : (srcHlg ? hlgInvOetf(g) : g);
    float lb = srcPq ? pqEotf(b) : (srcHlg ? hlgInvOetf(b) : b);

    if (targetMode == 1 || targetMode == 2) {
        // Convert primaries to BT.2020 if needed
        float br = lr, bg = lg, bb = lb;
        if (srcPrimaries == 11 || srcPrimaries == 12) {
            p3ToBt2020(lr, lg, lb, br, bg, bb);
        } else if (srcPrimaries == 1) {
            srgbToBt2020(lr, lg, lb, br, bg, bb);
        }
        if (targetMode == 1) {
            // If source was HLG (peak 1000 nits), scale 1000/10000 = 0.1 for PQ
            float scale = srcHlg ? 0.1f : 1.0f;
            outR = pqOetf(br * scale);
            outG = pqOetf(bg * scale);
            outB = pqOetf(bb * scale);
        } else {
            // Target HLG
            float scale = srcPq ? 10.0f : 1.0f;
            outR = hlgOetf(br * scale);
            outG = hlgOetf(bg * scale);
            outB = hlgOetf(bb * scale);
        }
    } else {
        // Target LINEAR_EXTENDED_SRGB (1.0 = 203 nits)
        float nitScale = srcPq ? (10000.0f / 203.0f) : (srcHlg ? (1000.0f / 203.0f) : 1.0f);
        lr *= nitScale;
        lg *= nitScale;
        lb *= nitScale;
        if (srcPrimaries == 9 || srcPrimaries == 0) {
            bt2020ToSrgb(lr, lg, lb, outR, outG, outB);
        } else if (srcPrimaries == 11 || srcPrimaries == 12) {
            p3ToSrgb(lr, lg, lb, outR, outG, outB);
        } else {
            outR = lr;
            outG = lg;
            outB = lb;
        }
    }
}

jobject createF16Bitmap(
    JNIEnv* env, int w, int h, bool hasAlpha, jobject configF16, jobject colorSpace
) {
    jclass bmpCls = env->FindClass("android/graphics/Bitmap");
    if (!bmpCls) return nullptr;
    jmethodID mid = env->GetStaticMethodID(
        bmpCls, "createBitmap",
        "(IILandroid/graphics/Bitmap$Config;ZLandroid/graphics/ColorSpace;)Landroid/graphics/Bitmap;"
    );
    if (!mid) {
        env->DeleteLocalRef(bmpCls);
        return nullptr;
    }
    jobject bmp = env->CallStaticObjectMethod(
        bmpCls, mid, w, h, configF16, hasAlpha ? JNI_TRUE : JNI_FALSE, colorSpace
    );
    env->DeleteLocalRef(bmpCls);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return nullptr;
    }
    return bmp;
}

void* openSharedLib(const char* name) {
    void* h = dlopen(name, RTLD_NOW | RTLD_NOLOAD);
    if (!h) h = dlopen(name, RTLD_NOW);
    return h;
}

// ===========================================================================
// PART 1: libdav1d (1.5.1, API 7.0.0) Direct AVIF HDR Decoder
// ===========================================================================
struct Dav1dContext;

// Matches libdav1d 1.5.1 (API 7.0.0) ABI (verified via disassembly of libdav1d.so)
struct Dav1dSettings {
    int n_threads;
    int max_frame_delay;
    int apply_grain;
    int operating_point;
    int all_layers;
    unsigned frame_size_limit;
    void* allocator_cookie;
    void* allocator_alloc;
    void* allocator_release;
    void* logger_cookie;
    void* logger_callback;
    int strict_std_compliance;
    int output_invisible_frames;
    int inloop_filters;
    int decode_frame_type;
    uint8_t reserved[16];
};

struct Dav1dData {
    const uint8_t* data;
    size_t sz;
    void* ref;
    int64_t timestamp;
    int64_t duration;
    int64_t offset;
    size_t size;
    const uint8_t* user_data;
    void* user_data_ref;
    uint8_t pad[64];
};

struct Dav1dPictureParameters {
    int w;
    int h;
    int layout; // 0=I400, 1=I420, 2=I422, 3=I444
    int bpc;    // 8, 10, 12
};

struct Dav1dPicture {
    void* seq_hdr;
    void* frame_hdr;
    void* data[3];
    ptrdiff_t stride[2];
    Dav1dPictureParameters p;
    uint8_t rest[448]; // generous slack covering Dav1dDataProps + refs + reserved
};

struct Dav1dApi {
    bool loaded = false;
    void (*default_settings)(Dav1dSettings*) = nullptr;
    int (*open)(Dav1dContext**, const Dav1dSettings*) = nullptr;
    int (*data_wrap)(Dav1dData*, const uint8_t*, size_t, void (*)(const uint8_t*, void*), void*) = nullptr;
    int (*send_data)(Dav1dContext*, Dav1dData*) = nullptr;
    int (*get_picture)(Dav1dContext*, Dav1dPicture*) = nullptr;
    void (*picture_unref)(Dav1dPicture*) = nullptr;
    void (*data_unref)(Dav1dData*) = nullptr;
    void (*flush)(Dav1dContext*) = nullptr;
    void (*close)(Dav1dContext**) = nullptr;
};

Dav1dApi& getDav1dApi() {
    static Dav1dApi api;
    static bool attempted = false;
    if (attempted) return api;
    attempted = true;
    void* handle = openSharedLib("libdav1d.so");
    if (!handle) {
        LOGW("dlopen(libdav1d.so) failed: %s", dlerror());
        return api;
    }
    api.default_settings = reinterpret_cast<decltype(api.default_settings)>(dlsym(handle, "dav1d_default_settings"));
    api.open             = reinterpret_cast<decltype(api.open)>(dlsym(handle, "dav1d_open"));
    api.data_wrap        = reinterpret_cast<decltype(api.data_wrap)>(dlsym(handle, "dav1d_data_wrap"));
    api.send_data        = reinterpret_cast<decltype(api.send_data)>(dlsym(handle, "dav1d_send_data"));
    api.get_picture      = reinterpret_cast<decltype(api.get_picture)>(dlsym(handle, "dav1d_get_picture"));
    api.picture_unref    = reinterpret_cast<decltype(api.picture_unref)>(dlsym(handle, "dav1d_picture_unref"));
    api.data_unref       = reinterpret_cast<decltype(api.data_unref)>(dlsym(handle, "dav1d_data_unref"));
    api.flush            = reinterpret_cast<decltype(api.flush)>(dlsym(handle, "dav1d_flush"));
    api.close            = reinterpret_cast<decltype(api.close)>(dlsym(handle, "dav1d_close"));
    api.loaded = api.default_settings && api.open && api.data_wrap &&
                 api.send_data && api.get_picture && api.picture_unref &&
                 api.data_unref && api.close;
    if (!api.loaded) {
        LOGW("libdav1d.so symbol lookup incomplete");
    }
    return api;
}

inline float srgbOetf(float lin) {
    if (lin <= 0.0f) return 0.0f;
    if (lin >= 1.0f) return 1.0f;
    if (lin <= 0.0031308f) return lin * 12.92f;
    return 1.055f * powf(lin, 1.0f / 2.4f) - 0.055f;
}

inline uint8_t floatToU8(float v) {
    if (v <= 0.0f) return 0;
    if (v >= 1.0f) return 255;
    return static_cast<uint8_t>(v * 255.0f + 0.5f);
}

jobject createSdrBitmap(
    JNIEnv* env,
    int w, int h,
    bool hasAlpha,
    bool useRgb565,
    jobject configArgb8888,
    jobject configRgb565,
    jobject csSrgb,
    jobject csDisplayP3,
    bool useDisplayP3
) {
    jclass bmpCls = env->FindClass("android/graphics/Bitmap");
    if (!bmpCls) return nullptr;
    jobject bmp = nullptr;
    if (useRgb565 && !hasAlpha && configRgb565) {
        jmethodID mid = env->GetStaticMethodID(
            bmpCls, "createBitmap",
            "(IILandroid/graphics/Bitmap$Config;)Landroid/graphics/Bitmap;"
        );
        if (mid) {
            bmp = env->CallStaticObjectMethod(bmpCls, mid, w, h, configRgb565);
        }
    } else {
        jobject cs = (useDisplayP3 && csDisplayP3) ? csDisplayP3 : csSrgb;
        jmethodID mid = env->GetStaticMethodID(
            bmpCls, "createBitmap",
            "(IILandroid/graphics/Bitmap$Config;ZLandroid/graphics/ColorSpace;)Landroid/graphics/Bitmap;"
        );
        if (mid && cs) {
            bmp = env->CallStaticObjectMethod(
                bmpCls, mid, w, h, configArgb8888, hasAlpha ? JNI_TRUE : JNI_FALSE, cs
            );
        } else {
            jmethodID midSimple = env->GetStaticMethodID(
                bmpCls, "createBitmap",
                "(IILandroid/graphics/Bitmap$Config;)Landroid/graphics/Bitmap;"
            );
            if (midSimple) {
                bmp = env->CallStaticObjectMethod(bmpCls, midSimple, w, h, configArgb8888);
            }
        }
    }
    env->DeleteLocalRef(bmpCls);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return nullptr;
    }
    return bmp;
}

struct Av1SeqColorConfig {
    bool valid = false;
    int primaries = 2; // CICP Unspecified
    int transfer = 2;
    int matrix = 2;
    bool fullRange = true;
};

struct Av1BitReader {
    const uint8_t* data;
    size_t sizeBytes;
    size_t bitPos;

    bool hasBits(size_t n) const {
        return (bitPos + n) <= (sizeBytes * 8u);
    }

    uint32_t readBits(int n) {
        if (n <= 0 || !hasBits(static_cast<size_t>(n))) {
            bitPos = sizeBytes * 8u + 1u;
            return 0u;
        }
        uint32_t v = 0u;
        for (int i = 0; i < n; ++i) {
            uint8_t byte = data[bitPos >> 3];
            uint32_t bit = (byte >> (7u - (bitPos & 7u))) & 1u;
            v = (v << 1) | bit;
            ++bitPos;
        }
        return v;
    }

    void skipUvlc() {
        int leadingZeros = 0;
        while (hasBits(1)) {
            if (readBits(1) != 0u) break;
            ++leadingZeros;
            if (leadingZeros >= 32) return;
        }
        if (leadingZeros > 0 && leadingZeros < 32) {
            readBits(leadingZeros);
        }
    }

    bool ok() const {
        return bitPos <= sizeBytes * 8u;
    }
};

// Parse AV1 Sequence Header OBU (obu_type == 1) color_config() per AV1 Spec §5.5.1 & §6.4.2.
// ABI-independent (does not depend on Dav1dSequenceHeader struct layout).
bool parseAv1SeqColorConfig(const uint8_t* obu, size_t obuLen, Av1SeqColorConfig& out) {
    out = Av1SeqColorConfig{};
    if (!obu || obuLen < 4) return false;

    size_t pos = 0;
    while (pos < obuLen) {
        uint8_t hdr = obu[pos++];
        if ((hdr & 0x80u) != 0u) break; // obu_forbidden_bit must be 0
        int obuType = (hdr >> 3) & 0x0F;
        bool hasExt = ((hdr >> 2) & 1u) != 0u;
        bool hasSize = ((hdr >> 1) & 1u) != 0u;
        if (hasExt) {
            if (pos >= obuLen) break;
            ++pos;
        }
        size_t payloadSize = 0;
        if (hasSize) {
            uint64_t sz = 0;
            int shift = 0;
            bool done = false;
            while (pos < obuLen && shift <= 56) {
                uint8_t b = obu[pos++];
                sz |= static_cast<uint64_t>(b & 0x7Fu) << shift;
                if ((b & 0x80u) == 0u) {
                    done = true;
                    break;
                }
                shift += 7;
            }
            if (!done || sz > (obuLen - pos)) break;
            payloadSize = static_cast<size_t>(sz);
        } else {
            payloadSize = obuLen - pos;
        }

        if (obuType == 1 && payloadSize >= 4) {
            Av1BitReader br{obu + pos, payloadSize, 0};
            uint32_t seqProfile = br.readBits(3);
            /* still_picture */ br.readBits(1);
            uint32_t reducedStill = br.readBits(1);
            if (reducedStill) {
                br.readBits(5); // seq_level_idx[0]
            } else {
                uint32_t timingPresent = br.readBits(1);
                uint32_t decModelPresent = 0;
                uint32_t bufDelayLen = 0;
                if (timingPresent) {
                    br.readBits(32); // num_units_in_display_tick
                    br.readBits(32); // time_scale
                    if (br.readBits(1)) { // equal_picture_interval
                        br.skipUvlc();
                    }
                    decModelPresent = br.readBits(1);
                    if (decModelPresent) {
                        bufDelayLen = br.readBits(5) + 1u;
                        br.readBits(32);
                        br.readBits(5);
                        br.readBits(5);
                    }
                }
                uint32_t initDispPresent = br.readBits(1);
                uint32_t opCnt = br.readBits(5) + 1u;
                for (uint32_t i = 0; i < opCnt && br.ok(); ++i) {
                    br.readBits(12); // operating_point_idc
                    uint32_t lv = br.readBits(5);
                    if (lv > 7u) br.readBits(1); // seq_tier
                    if (decModelPresent) {
                        if (br.readBits(1)) {
                            br.readBits(static_cast<int>(bufDelayLen));
                            br.readBits(static_cast<int>(bufDelayLen));
                            br.readBits(1);
                        }
                    }
                    if (initDispPresent) {
                        if (br.readBits(1)) br.readBits(4);
                    }
                }
            }
            uint32_t fwBits = br.readBits(4) + 1u;
            uint32_t fhBits = br.readBits(4) + 1u;
            br.readBits(static_cast<int>(fwBits));
            br.readBits(static_cast<int>(fhBits));
            if (!reducedStill) {
                if (br.readBits(1)) { // frame_id_numbers_present_flag
                    br.readBits(4);
                    br.readBits(3);
                }
            }
            br.readBits(1); // use_128x128_superblock
            br.readBits(1); // enable_filter_intra
            br.readBits(1); // enable_intra_edge_filter
            if (!reducedStill) {
                br.readBits(4); // interintra, masked, warped, dual
                uint32_t orderHint = br.readBits(1);
                if (orderHint) br.readBits(2); // jnt_comp, ref_frame_mvs
                uint32_t chooseSct = br.readBits(1);
                uint32_t forceSct = chooseSct ? 2u : br.readBits(1);
                if (forceSct > 0u) {
                    if (!br.readBits(1)) br.readBits(1); // choose/force integer_mv
                }
                if (orderHint) br.readBits(3); // order_hint_bits_minus_1
            }
            br.readBits(3); // superres, cdef, restoration
            // color_config()
            uint32_t highBitdepth = br.readBits(1);
            if (seqProfile == 2u && highBitdepth) {
                br.readBits(1); // twelve_bit
            }
            uint32_t monoChrome = (seqProfile == 1u) ? 0u : br.readBits(1);
            uint32_t colorDescPresent = br.readBits(1);
            int cp = 2, tc = 2, mc = 2;
            if (colorDescPresent) {
                cp = static_cast<int>(br.readBits(8));
                tc = static_cast<int>(br.readBits(8));
                mc = static_cast<int>(br.readBits(8));
            }
            bool fullRange = false;
            if (monoChrome) {
                fullRange = (br.readBits(1) != 0u);
            } else if (cp == 1 && tc == 13 && mc == 0) {
                fullRange = true;
            } else {
                fullRange = (br.readBits(1) != 0u);
            }
            if (!br.ok()) return false;
            out.valid = true;
            out.primaries = cp;
            out.transfer = tc;
            out.matrix = mc;
            out.fullRange = fullRange;
            return true;
        }
        pos += payloadSize;
    }
    return false;
}

// Resolve effective CICP color properties per AVIF / MIAF §7.3.6.4:
// Container nclx overrides AV1 sequence header when specified (!= 2 / >= 0);
// otherwise fall back to AV1 sequence header, then AVIF spec defaults.
inline void resolveAvifColorParams(
    int containerPrimaries,
    int containerTransfer,
    int containerMatrix,
    int containerColorRange, // -1=unspecified, 0=limited, 1=full
    const Av1SeqColorConfig* seqColor,
    int layout,
    int& effPrimaries,
    int& effTransfer,
    int& effMatrix,
    bool& effFullRange
) {
    auto isSpecified = [](int v) -> bool { return v >= 0 && v != 2; };

    effPrimaries = isSpecified(containerPrimaries)
        ? containerPrimaries
        : ((seqColor && seqColor->valid && isSpecified(seqColor->primaries)) ? seqColor->primaries : 1);

    effTransfer = isSpecified(containerTransfer)
        ? containerTransfer
        : ((seqColor && seqColor->valid && isSpecified(seqColor->transfer)) ? seqColor->transfer : 13);

    if (isSpecified(containerMatrix)) {
        effMatrix = containerMatrix;
    } else if (seqColor && seqColor->valid && isSpecified(seqColor->matrix)) {
        effMatrix = seqColor->matrix;
    } else {
        // AVIF / libavif default when both nclx and AV1 seq_hdr leave matrix unspecified (2):
        // BT.2020 NCL for BT.2020/HDR, BT.601 (6) for SDR.
        effMatrix = (effPrimaries == 9 || effTransfer == 16 || effTransfer == 18) ? 9 : 6;
    }

    // AV1 Spec §6.4.2: MC_IDENTITY (0 = GBR planar RGB) is ONLY legal for 4:4:4 (layout == 3).
    // Guard against malformed containers setting matrix=0 on 4:2:0/4:2:2/4:0:0 (prevents green corruption!).
    if (effMatrix == 0 && layout != 3) {
        effMatrix = (seqColor && seqColor->valid && isSpecified(seqColor->matrix) && seqColor->matrix != 0)
            ? seqColor->matrix
            : ((effPrimaries == 9 || effTransfer == 16 || effTransfer == 18) ? 9 : 1);
    }

    if (containerColorRange >= 0) {
        effFullRange = (containerColorRange != 0);
    } else if (seqColor && seqColor->valid) {
        effFullRange = seqColor->fullRange;
    } else {
        effFullRange = true;
    }
}

inline void matrixCoeffsFor(int effMatrix, float& kr, float& kb) {
    switch (effMatrix) {
        case 9:
        case 10:
            kr = 0.2627f; kb = 0.0593f; break; // BT.2020
        case 4:
            kr = 0.3000f; kb = 0.1100f; break; // FCC
        case 5:
        case 6:
            kr = 0.2990f; kb = 0.1140f; break; // BT.601 / BT.470BG
        case 7:
            kr = 0.2120f; kb = 0.0870f; break; // SMPTE 240M
        default:
            kr = 0.2126f; kb = 0.0722f; break; // BT.709
    }
}

inline int64_t monotonicNowMs() {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return static_cast<int64_t>(ts.tv_sec) * 1000LL + static_cast<int64_t>(ts.tv_nsec) / 1000000LL;
}

inline int hardwareCoresCapped(int cap) {
    long c = sysconf(_SC_NPROCESSORS_ONLN);
    if (c < 1) c = 1;
    if (c > cap) c = cap;
    return static_cast<int>(c);
}

// Tiny zero-STL RAII int buffer (keeps libhdrjni.so ~45KB without pulling libstdc++ allocator/throw code)
struct IntBuf {
    int* data = nullptr;
    int cap = 0;
    IntBuf() = default;
    explicit IntBuf(int n) { reserve(n); }
    ~IntBuf() { free(data); }
    IntBuf(const IntBuf&) = delete;
    IntBuf& operator=(const IntBuf&) = delete;
    bool reserve(int n) {
        if (n <= cap && data) return true;
        int* p = static_cast<int*>(realloc(data, static_cast<size_t>(n) * sizeof(int)));
        if (!p) return false;
        data = p;
        cap = n;
        return true;
    }
    int& operator[](int i) { return data[i]; }
};

// Lightweight pthread row-stripe parallel executor (zero std::thread/libstdc++ bloat).
// Calling thread executes the final stripe directly; spawns (workers - 1) pthreads.
struct RowRangeTask {
    void (*fn)(int yStart, int yEnd, void* ctx);
    void* ctx;
    int yStart;
    int yEnd;
};

void* rowRangeWorkerEntry(void* arg) {
    auto* t = static_cast<RowRangeTask*>(arg);
    t->fn(t->yStart, t->yEnd, t->ctx);
    return nullptr;
}

inline void runParallelRows(int totalRows, int totalPixels, int maxWorkers, void (*fn)(int, int, void*), void* ctx) {
    int workers = hardwareCoresCapped(maxWorkers > 0 ? maxWorkers : 8);
    if (workers <= 1 || totalPixels < 131072 || totalRows < 32) {
        fn(0, totalRows, ctx);
        return;
    }
    if (workers > 8) workers = 8;
    if (workers > totalRows / 8) workers = totalRows / 8;
    if (workers <= 1) {
        fn(0, totalRows, ctx);
        return;
    }

    pthread_t tids[8];
    RowRangeTask tasks[8];
    int spawned = 0;
    for (int w = 0; w < workers; ++w) {
        int y0 = (totalRows * w) / workers;
        int y1 = (totalRows * (w + 1)) / workers;
        tasks[w] = {fn, ctx, y0, y1};
        if (w < workers - 1) {
            if (pthread_create(&tids[spawned], nullptr, rowRangeWorkerEntry, &tasks[w]) == 0) {
                ++spawned;
            } else {
                // Fallback inline on creation failure
                fn(y0, y1, ctx);
            }
        } else {
            // Execute last stripe on calling thread
            fn(y0, y1, ctx);
        }
    }
    for (int i = 0; i < spawned; ++i) {
        pthread_join(tids[i], nullptr);
    }
}

inline uint8_t clampIntToU8(int32_t v) {
    return static_cast<uint8_t>(v < 0 ? 0 : (v > 255 ? 255 : v));
}

// Precomputed 1D YUV -> RGB lookup tables (size <= 4096, L1-cache resident, 0 divides per pixel).
// Includes BOTH float tables (for HDR / F16 / BT.2390 tonemap) AND Q14 fixed-point integer tables
// + Q13 ARM64 NEON SIMD coefficients (for zero-float SDR 8-bit/10-bit/12-bit conversion).
struct YuvRgbLuts {
    int bpc = 8;
    int tableLen = 256;
    bool isFull = true;
    bool isIdentity = false;
    bool isYCgCo = false;
    // Fixed-point Q13 coefficients for ARM64 NEON 8/10-bit fast path
    int16_t neonYOffset = 0;
    int16_t neonYMax = 255;
    int16_t neonMid = 128;
    int16_t neonYC = 8192;
    int16_t neonCrRC = 0;
    int16_t neonCbBC = 0;
    int16_t neonCrGC = 0;
    int16_t neonCbGC = 0;
    // Q14 integer tables (value * 255 * 16384; yInt has +8192 rounding bias baked in)
    int32_t yInt[4096];
    int32_t crRInt[4096];
    int32_t cbBInt[4096];
    int32_t crGInt[4096];
    int32_t cbGInt[4096];
    // Float [0..1] tables (HDR / F16 / BT.2390)
    float yTable[4096];
    float crToR[4096];
    float cbToB[4096];
    float crToG[4096];
    float cbToG[4096];

    void init(int bitDepth, int effMatrix, int layout, bool fullRange, bool needFloat = true) {
        bpc = (bitDepth == 10 || bitDepth == 12) ? bitDepth : 8;
        tableLen = 1 << bpc;
        isFull = fullRange;
        isIdentity = (effMatrix == 0 && layout == 3);
        isYCgCo = (effMatrix == 8);

        float kr = 0.2126f, kb = 0.0722f;
        matrixCoeffsFor(effMatrix, kr, kb);
        const float kg = 1.0f - kr - kb;
        const float rCrCoeff = 2.0f * (1.0f - kr);
        const float bCbCoeff = 2.0f * (1.0f - kb);
        const float gCrCoeff = -(kr * rCrCoeff) / kg;
        const float gCbCoeff = -(kb * bCbCoeff) / kg;

        const float maxVal = static_cast<float>(tableLen - 1);
        const float invMax = 1.0f / maxVal;
        const float mid = static_cast<float>(1 << (bpc - 1));
        const float yMin = static_cast<float>(16 << (bpc - 8));
        const float invYRange = 1.0f / static_cast<float>(219 << (bpc - 8));
        const float invCRange = 1.0f / static_cast<float>(224 << (bpc - 8));

        // NEON Q13 coefficients (exact for 8-bit & 10-bit non-identity/non-YCgCo)
        neonYOffset = fullRange ? 0 : static_cast<int16_t>(16 << (bpc - 8));
        neonYMax = fullRange ? static_cast<int16_t>((1 << bpc) - 1) : static_cast<int16_t>(219 << (bpc - 8));
        neonMid = static_cast<int16_t>(1 << (bpc - 1));
        const float yScale = (fullRange ? invMax : invYRange) * 255.0f * 8192.0f;
        const float cScale = (fullRange ? invMax : invCRange) * 255.0f * 8192.0f;
        neonYC   = static_cast<int16_t>(lrintf(yScale));
        neonCrRC = static_cast<int16_t>(lrintf(rCrCoeff * cScale));
        neonCbBC = static_cast<int16_t>(lrintf(bCbCoeff * cScale));
        neonCrGC = static_cast<int16_t>(lrintf(gCrCoeff * cScale));
        neonCbGC = static_cast<int16_t>(lrintf(gCbCoeff * cScale));

        constexpr float Q14_255 = 255.0f * 16384.0f;
        for (int i = 0; i < tableLen; ++i) {
            float raw = static_cast<float>(i);
            float yf = fullRange ? (raw * invMax) : clampf((raw - yMin) * invYRange, 0.0f, 1.0f);
            float c = fullRange ? ((raw - mid) * invMax) : ((raw - mid) * invCRange);
            yInt[i] = static_cast<int32_t>(lrintf(yf * Q14_255)) + 8192;
            if (isYCgCo) {
                crRInt[i] = static_cast<int32_t>(lrintf(c * Q14_255));
                cbBInt[i] = static_cast<int32_t>(lrintf(c * Q14_255));
                crGInt[i] = 0;
                cbGInt[i] = 0;
            } else {
                crRInt[i] = static_cast<int32_t>(lrintf(rCrCoeff * c * Q14_255));
                cbBInt[i] = static_cast<int32_t>(lrintf(bCbCoeff * c * Q14_255));
                crGInt[i] = static_cast<int32_t>(lrintf(gCrCoeff * c * Q14_255));
                cbGInt[i] = static_cast<int32_t>(lrintf(gCbCoeff * c * Q14_255));
            }
            if (needFloat) {
                yTable[i] = yf;
                if (isYCgCo) {
                    crToR[i] = c;
                    cbToB[i] = c;
                    crToG[i] = 0.0f;
                    cbToG[i] = 0.0f;
                } else {
                    crToR[i] = rCrCoeff * c;
                    cbToB[i] = bCbCoeff * c;
                    crToG[i] = gCrCoeff * c;
                    cbToG[i] = gCbCoeff * c;
                }
            }
        }
    }

    inline void sampleRgbU8(
        int layout, int yRaw, int uRaw, int vRaw,
        uint8_t& r8, uint8_t& g8, uint8_t& b8
    ) const {
        const int mask = tableLen - 1;
        const int yi = yRaw & mask;
        if (layout == 0) {
            const uint8_t v = clampIntToU8(yInt[yi] >> 14);
            r8 = g8 = b8 = v;
            return;
        }
        const int ui = uRaw & mask;
        const int vi = vRaw & mask;
        if (isIdentity) {
            g8 = clampIntToU8(yInt[yi] >> 14);
            b8 = clampIntToU8(yInt[ui] >> 14);
            r8 = clampIntToU8(yInt[vi] >> 14);
        } else if (isYCgCo) {
            const int32_t yv = yInt[yi];
            const int32_t cg = cbBInt[ui];
            const int32_t co = crRInt[vi];
            const int32_t t = yv - cg;
            r8 = clampIntToU8((t + co) >> 14);
            g8 = clampIntToU8((yv + cg) >> 14);
            b8 = clampIntToU8((t - co) >> 14);
        } else {
            const int32_t yv = yInt[yi];
            r8 = clampIntToU8((yv + crRInt[vi]) >> 14);
            g8 = clampIntToU8((yv + crGInt[vi] + cbGInt[ui]) >> 14);
            b8 = clampIntToU8((yv + cbBInt[ui]) >> 14);
        }
    }

    inline void sampleRgb(
        int layout, int yRaw, int uRaw, int vRaw,
        float& rf, float& gf, float& bf
    ) const {
        const int mask = tableLen - 1;
        const int yi = yRaw & mask;
        if (layout == 0) {
            rf = gf = bf = yTable[yi];
            return;
        }
        const int ui = uRaw & mask;
        const int vi = vRaw & mask;
        if (isIdentity) {
            gf = yTable[yi];
            bf = yTable[ui];
            rf = yTable[vi];
        } else if (isYCgCo) {
            const float yf = yTable[yi];
            const float cg = cbToB[ui];
            const float co = crToR[vi];
            const float t = yf - cg;
            rf = clampf(t + co, 0.0f, 1.0f);
            gf = clampf(yf + cg, 0.0f, 1.0f);
            bf = clampf(t - co, 0.0f, 1.0f);
        } else {
            const float yf = yTable[yi];
            rf = clampf(yf + crToR[vi], 0.0f, 1.0f);
            bf = clampf(yf + cbToB[ui], 0.0f, 1.0f);
            gf = clampf(yf + crToG[vi] + cbToG[ui], 0.0f, 1.0f);
        }
    }
};

#if defined(__aarch64__)
// ARM64 NEON exact Q13 8-pixel vectorized YUV -> RGBA8888 / RGB565 core
static inline void neonYuv8PixelsToDst(
    int16x8_t y16, int16x8_t u16, int16x8_t v16,
    int16_t yC, int16_t crRC, int16_t cbBC, int16_t crGC, int16_t cbGC,
    bool outIs565, uint8_t* dstRgba, uint16_t* dst565
) {
    const int32x4_t bias = vdupq_n_s32(4096);
    const int32x4_t yLo = vmlal_n_s16(bias, vget_low_s16(y16), yC);
    const int32x4_t yHi = vmlal_high_n_s16(bias, y16, yC);

    const int32x4_t rLo = vmlal_n_s16(yLo, vget_low_s16(v16), crRC);
    const int32x4_t rHi = vmlal_high_n_s16(yHi, v16, crRC);

    const int32x4_t gLo = vmlal_n_s16(vmlal_n_s16(yLo, vget_low_s16(v16), crGC), vget_low_s16(u16), cbGC);
    const int32x4_t gHi = vmlal_high_n_s16(vmlal_high_n_s16(yHi, v16, crGC), u16, cbGC);

    const int32x4_t bLo = vmlal_n_s16(yLo, vget_low_s16(u16), cbBC);
    const int32x4_t bHi = vmlal_high_n_s16(yHi, u16, cbBC);

    const uint8x8_t r8 = vqmovun_s16(vcombine_s16(vshrn_n_s32(rLo, 13), vshrn_n_s32(rHi, 13)));
    const uint8x8_t g8 = vqmovun_s16(vcombine_s16(vshrn_n_s32(gLo, 13), vshrn_n_s32(gHi, 13)));
    const uint8x8_t b8 = vqmovun_s16(vcombine_s16(vshrn_n_s32(bLo, 13), vshrn_n_s32(bHi, 13)));

    if (outIs565) {
        const uint16x8_t r5 = vshlq_n_u16(vshrq_n_u16(vmovl_u8(r8), 3), 11);
        const uint16x8_t g6 = vshlq_n_u16(vshrq_n_u16(vmovl_u8(g8), 2), 5);
        const uint16x8_t b5 = vshrq_n_u16(vmovl_u8(b8), 3);
        vst1q_u16(dst565, vorrq_u16(vorrq_u16(r5, g6), b5));
    } else {
        uint8x8x4_t rgba;
        rgba.val[0] = r8;
        rgba.val[1] = g8;
        rgba.val[2] = b8;
        rgba.val[3] = vdup_n_u8(255);
        vst4_u8(dstRgba, rgba);
    }
}
#endif

// Map final oriented destination pixel (dx, dy) -> pre-orientation (rx, ry) in [0..rawOutW-1] x [0..rawOutH-1]
inline void mapOrientedToRaw(
    int dx, int dy, int dispW, int dispH, int rawOutW, int rawOutH,
    int rotDeg, int mirrorAxis,
    int& rx, int& ry
) {
    int mx = (mirrorAxis == 1) ? (dispW - 1 - dx) : dx;
    int my = (mirrorAxis == 0) ? (dispH - 1 - dy) : dy;
    switch (rotDeg) {
        case 90:
            rx = my;
            ry = rawOutH - 1 - mx;
            break;
        case 180:
            rx = rawOutW - 1 - mx;
            ry = rawOutH - 1 - my;
            break;
        case 270:
            rx = rawOutW - 1 - my;
            ry = mx;
            break;
        default:
            rx = mx;
            ry = my;
            break;
    }
}

struct SdrConvertCtx {
    const Dav1dPicture* pic;
    const Dav1dPicture* alphaPic;
    bool hasAlpha;
    bool outIs565;
    bool isHdrTonemap;
    int rotDeg;
    int mirrorAxis;
    int rawOutW;
    int rawOutH;
    int dispW;
    int dispH;
    int cw;
    int ch;
    const int* rxToSx;
    const int* ryToSy;
    const YuvRgbLuts* yuvLuts;
    const agallary_hdr::FastHdrToSdrLut* hdrLut;
    uint8_t* dstBytes;
    size_t dstStride;
    float aInvMax;
};

void sdrConvertStripe(int yStart, int yEnd, void* vctx) {
    const auto* c = static_cast<const SdrConvertCtx*>(vctx);
    const Dav1dPicture& pic = *c->pic;
    const int bpc = pic.p.bpc;
    const int layout = pic.p.layout;
    const bool is8 = (bpc == 8);
    const bool hasChroma = (layout != 0 && pic.data[1] != nullptr && pic.data[2] != nullptr);
    const bool subX = (layout == 1 || layout == 2);
    const bool subY = (layout == 1);
    const int cwMax = c->cw - 1;
    const int chMax = c->ch - 1;

    const uint8_t* yBase = static_cast<const uint8_t*>(pic.data[0]);
    const uint8_t* uBase = static_cast<const uint8_t*>(pic.data[1]);
    const uint8_t* vBase = static_cast<const uint8_t*>(pic.data[2]);
    const ptrdiff_t yStride = pic.stride[0];
    const ptrdiff_t cStride = pic.stride[1];

    const uint8_t* aBase = c->hasAlpha ? static_cast<const uint8_t*>(c->alphaPic->data[0]) : nullptr;
    const ptrdiff_t aStride = c->hasAlpha ? c->alphaPic->stride[0] : 0;
    const bool aIs8 = c->hasAlpha ? (c->alphaPic->p.bpc == 8) : true;
    const float aInvMax = c->aInvMax;

    const bool fastUnrotated = (c->rotDeg == 0 && c->mirrorAxis < 0);
    const int dispW = c->dispW;
    const int dispH = c->dispH;
    const int rawOutW = c->rawOutW;
    const int rawOutH = c->rawOutH;
    const int* rxToSx = c->rxToSx;
    const int* ryToSy = c->ryToSy;
    const YuvRgbLuts& yuv = *c->yuvLuts;
    const agallary_hdr::FastHdrToSdrLut* hdrLut = c->hdrLut;
    const bool isHdrTonemap = c->isHdrTonemap;
    const bool outIs565 = c->outIs565;
    const bool hasAlpha = c->hasAlpha;

    if (fastUnrotated) {
        // Ultra-fast zero-float SDR opaque path (ARM64 NEON + Q14 integer LUT)
        if (!isHdrTonemap && !hasAlpha && hasChroma && !yuv.isIdentity && !yuv.isYCgCo) {
            const bool unscaledX = (rawOutW == pic.p.w);
            const int32_t* yInt = yuv.yInt;
            const int32_t* crRInt = yuv.crRInt;
            const int32_t* cbBInt = yuv.cbBInt;
            const int32_t* crGInt = yuv.crGInt;
            const int32_t* cbGInt = yuv.cbGInt;
            const int mask = yuv.tableLen - 1;

            for (int dy = yStart; dy < yEnd; ++dy) {
                const int sy = ryToSy[dy];
                const int cy = subY ? ((sy >> 1) < chMax ? (sy >> 1) : chMax) : sy;
                const uint8_t* yRow8 = yBase + static_cast<ptrdiff_t>(sy) * yStride;
                const uint8_t* uRow8 = uBase + static_cast<ptrdiff_t>(cy) * cStride;
                const uint8_t* vRow8 = vBase + static_cast<ptrdiff_t>(cy) * cStride;
                const uint16_t* yRow16 = reinterpret_cast<const uint16_t*>(yRow8);
                const uint16_t* uRow16 = reinterpret_cast<const uint16_t*>(uRow8);
                const uint16_t* vRow16 = reinterpret_cast<const uint16_t*>(vRow8);

                uint8_t* dstRow8 = c->dstBytes + static_cast<size_t>(dy) * c->dstStride;
                uint16_t* dstRow16 = reinterpret_cast<uint16_t*>(dstRow8);
                uint32_t* dstRow32 = reinterpret_cast<uint32_t*>(dstRow8);

                if (unscaledX) {
                    int dx = 0;
#if defined(__aarch64__)
                    if (is8) {
                        const int16x8_t vYOff = vdupq_n_s16(yuv.neonYOffset);
                        const int16x8_t vYMax = vdupq_n_s16(yuv.neonYMax);
                        const int16x8_t vMid = vdupq_n_s16(yuv.neonMid);
                        const int16x8_t vZero = vdupq_n_s16(0);
                        for (; dx + 8 <= dispW; dx += 8) {
                            const uint8x8_t y8 = vld1_u8(yRow8 + dx);
                            int16x8_t y16 = vsubq_s16(vreinterpretq_s16_u16(vmovl_u8(y8)), vYOff);
                            y16 = vminq_s16(vmaxq_s16(y16, vZero), vYMax);
                            uint8x8_t u8, v8;
                            if (subX) {
                                uint32_t u4, v4;
                                memcpy(&u4, uRow8 + (dx >> 1), 4);
                                memcpy(&v4, vRow8 + (dx >> 1), 4);
                                const uint8x8_t uTmp = vreinterpret_u8_u32(vdup_n_u32(u4));
                                const uint8x8_t vTmp = vreinterpret_u8_u32(vdup_n_u32(v4));
                                u8 = vzip1_u8(uTmp, uTmp);
                                v8 = vzip1_u8(vTmp, vTmp);
                            } else {
                                u8 = vld1_u8(uRow8 + dx);
                                v8 = vld1_u8(vRow8 + dx);
                            }
                            const int16x8_t u16 = vsubq_s16(vreinterpretq_s16_u16(vmovl_u8(u8)), vMid);
                            const int16x8_t v16 = vsubq_s16(vreinterpretq_s16_u16(vmovl_u8(v8)), vMid);
                            neonYuv8PixelsToDst(
                                y16, u16, v16,
                                yuv.neonYC, yuv.neonCrRC, yuv.neonCbBC, yuv.neonCrGC, yuv.neonCbGC,
                                outIs565, dstRow8 + dx * 4, dstRow16 + dx
                            );
                        }
                    } else if (bpc == 10) {
                        const uint16x8_t vMask10 = vdupq_n_u16(0x03FFu);
                        const int16x8_t vYOff = vdupq_n_s16(yuv.neonYOffset);
                        const int16x8_t vYMax = vdupq_n_s16(yuv.neonYMax);
                        const int16x8_t vMid = vdupq_n_s16(yuv.neonMid);
                        const int16x8_t vZero = vdupq_n_s16(0);
                        for (; dx + 8 <= dispW; dx += 8) {
                            const uint16x8_t yU16 = vandq_u16(vld1q_u16(yRow16 + dx), vMask10);
                            int16x8_t y16 = vsubq_s16(vreinterpretq_s16_u16(yU16), vYOff);
                            y16 = vminq_s16(vmaxq_s16(y16, vZero), vYMax);
                            uint16x8_t uU16, vU16;
                            if (subX) {
                                const uint16x4_t u4 = vld1_u16(uRow16 + (dx >> 1));
                                const uint16x4_t v4 = vld1_u16(vRow16 + (dx >> 1));
                                uU16 = vandq_u16(vcombine_u16(vzip1_u16(u4, u4), vzip2_u16(u4, u4)), vMask10);
                                vU16 = vandq_u16(vcombine_u16(vzip1_u16(v4, v4), vzip2_u16(v4, v4)), vMask10);
                            } else {
                                uU16 = vandq_u16(vld1q_u16(uRow16 + dx), vMask10);
                                vU16 = vandq_u16(vld1q_u16(vRow16 + dx), vMask10);
                            }
                            const int16x8_t u16 = vsubq_s16(vreinterpretq_s16_u16(uU16), vMid);
                            const int16x8_t v16 = vsubq_s16(vreinterpretq_s16_u16(vU16), vMid);
                            neonYuv8PixelsToDst(
                                y16, u16, v16,
                                yuv.neonYC, yuv.neonCrRC, yuv.neonCbBC, yuv.neonCrGC, yuv.neonCbGC,
                                outIs565, dstRow8 + dx * 4, dstRow16 + dx
                            );
                        }
                    }
#endif
                    // Chroma-pair sharing Q14 integer loop (x86_64 main path & ARM64 <8px tail)
                    if (subX) {
                        for (; dx + 1 < dispW; dx += 2) {
                            const int cx = dx >> 1;
                            const int ui = (is8 ? uRow8[cx] : uRow16[cx]) & mask;
                            const int vi = (is8 ? vRow8[cx] : vRow16[cx]) & mask;
                            const int32_t rAdd = crRInt[vi];
                            const int32_t gAdd = crGInt[vi] + cbGInt[ui];
                            const int32_t bAdd = cbBInt[ui];

                            const int32_t y0 = yInt[(is8 ? yRow8[dx] : yRow16[dx]) & mask];
                            const int32_t y1 = yInt[(is8 ? yRow8[dx + 1] : yRow16[dx + 1]) & mask];
                            const uint8_t r0 = clampIntToU8((y0 + rAdd) >> 14);
                            const uint8_t g0 = clampIntToU8((y0 + gAdd) >> 14);
                            const uint8_t b0 = clampIntToU8((y0 + bAdd) >> 14);
                            const uint8_t r1 = clampIntToU8((y1 + rAdd) >> 14);
                            const uint8_t g1 = clampIntToU8((y1 + gAdd) >> 14);
                            const uint8_t b1 = clampIntToU8((y1 + bAdd) >> 14);
                            if (outIs565) {
                                dstRow16[dx] = static_cast<uint16_t>(((r0 >> 3) << 11) | ((g0 >> 2) << 5) | (b0 >> 3));
                                dstRow16[dx + 1] = static_cast<uint16_t>(((r1 >> 3) << 11) | ((g1 >> 2) << 5) | (b1 >> 3));
                            } else {
                                dstRow32[dx] = 0xFF000000u | (static_cast<uint32_t>(b0) << 16) | (static_cast<uint32_t>(g0) << 8) | r0;
                                dstRow32[dx + 1] = 0xFF000000u | (static_cast<uint32_t>(b1) << 16) | (static_cast<uint32_t>(g1) << 8) | r1;
                            }
                        }
                    }
                    for (; dx < dispW; ++dx) {
                        const int cx = subX ? ((dx >> 1) < cwMax ? (dx >> 1) : cwMax) : dx;
                        const int32_t yv = yInt[(is8 ? yRow8[dx] : yRow16[dx]) & mask];
                        const int ui = (is8 ? uRow8[cx] : uRow16[cx]) & mask;
                        const int vi = (is8 ? vRow8[cx] : vRow16[cx]) & mask;
                        const uint8_t r8 = clampIntToU8((yv + crRInt[vi]) >> 14);
                        const uint8_t g8 = clampIntToU8((yv + crGInt[vi] + cbGInt[ui]) >> 14);
                        const uint8_t b8 = clampIntToU8((yv + cbBInt[ui]) >> 14);
                        if (outIs565) {
                            dstRow16[dx] = static_cast<uint16_t>(((r8 >> 3) << 11) | ((g8 >> 2) << 5) | (b8 >> 3));
                        } else {
                            dstRow32[dx] = 0xFF000000u | (static_cast<uint32_t>(b8) << 16) | (static_cast<uint32_t>(g8) << 8) | r8;
                        }
                    }
                } else {
                    // Downscaled SDR fast Q14 integer path (50MP -> 3200px or 512px thumbnails: zero float!)
                    if (is8) {
                        for (int dx = 0; dx < dispW; ++dx) {
                            const int sx = rxToSx[dx];
                            const int cx = subX ? ((sx >> 1) < cwMax ? (sx >> 1) : cwMax) : sx;
                            const int32_t yv = yInt[yRow8[sx]];
                            const int ui = uRow8[cx];
                            const int vi = vRow8[cx];
                            const uint8_t r8 = clampIntToU8((yv + crRInt[vi]) >> 14);
                            const uint8_t g8 = clampIntToU8((yv + crGInt[vi] + cbGInt[ui]) >> 14);
                            const uint8_t b8 = clampIntToU8((yv + cbBInt[ui]) >> 14);
                            if (outIs565) {
                                dstRow16[dx] = static_cast<uint16_t>(((r8 >> 3) << 11) | ((g8 >> 2) << 5) | (b8 >> 3));
                            } else {
                                dstRow32[dx] = 0xFF000000u | (static_cast<uint32_t>(b8) << 16) | (static_cast<uint32_t>(g8) << 8) | r8;
                            }
                        }
                    } else {
                        for (int dx = 0; dx < dispW; ++dx) {
                            const int sx = rxToSx[dx];
                            const int cx = subX ? ((sx >> 1) < cwMax ? (sx >> 1) : cwMax) : sx;
                            const int32_t yv = yInt[yRow16[sx] & mask];
                            const int ui = uRow16[cx] & mask;
                            const int vi = vRow16[cx] & mask;
                            const uint8_t r8 = clampIntToU8((yv + crRInt[vi]) >> 14);
                            const uint8_t g8 = clampIntToU8((yv + crGInt[vi] + cbGInt[ui]) >> 14);
                            const uint8_t b8 = clampIntToU8((yv + cbBInt[ui]) >> 14);
                            if (outIs565) {
                                dstRow16[dx] = static_cast<uint16_t>(((r8 >> 3) << 11) | ((g8 >> 2) << 5) | (b8 >> 3));
                            } else {
                                dstRow32[dx] = 0xFF000000u | (static_cast<uint32_t>(b8) << 16) | (static_cast<uint32_t>(g8) << 8) | r8;
                            }
                        }
                    }
                }
            }
            return;
        }

        // General unrotated path (HDR tonemap / Alpha / Identity / YCgCo / Monochrome)
        for (int dy = yStart; dy < yEnd; ++dy) {
            const int sy = ryToSy[dy];
            const int cy = subY ? ((sy >> 1) < chMax ? (sy >> 1) : chMax) : sy;
            const uint8_t* yRow8 = yBase + static_cast<ptrdiff_t>(sy) * yStride;
            const uint8_t* uRow8 = hasChroma ? (uBase + static_cast<ptrdiff_t>(cy) * cStride) : nullptr;
            const uint8_t* vRow8 = hasChroma ? (vBase + static_cast<ptrdiff_t>(cy) * cStride) : nullptr;
            const uint16_t* yRow16 = reinterpret_cast<const uint16_t*>(yRow8);
            const uint16_t* uRow16 = reinterpret_cast<const uint16_t*>(uRow8);
            const uint16_t* vRow16 = reinterpret_cast<const uint16_t*>(vRow8);
            const uint8_t* aRow8 = aBase ? (aBase + static_cast<ptrdiff_t>(sy) * aStride) : nullptr;
            const uint16_t* aRow16 = reinterpret_cast<const uint16_t*>(aRow8);

            uint8_t* dstRow8 = c->dstBytes + static_cast<size_t>(dy) * c->dstStride;
            uint16_t* dstRow16 = reinterpret_cast<uint16_t*>(dstRow8);

            for (int dx = 0; dx < dispW; ++dx) {
                const int sx = rxToSx[dx];
                const int cx = subX ? ((sx >> 1) < cwMax ? (sx >> 1) : cwMax) : sx;
                const int yRaw = is8 ? yRow8[sx] : yRow16[sx];
                const int uRaw = hasChroma ? (is8 ? uRow8[cx] : uRow16[cx]) : 0;
                const int vRaw = hasChroma ? (is8 ? vRow8[cx] : vRow16[cx]) : 0;

                uint8_t r8, g8, b8;
                if (isHdrTonemap) {
                    float rf, gf, bf;
                    yuv.sampleRgb(hasChroma ? layout : 0, yRaw, uRaw, vRaw, rf, gf, bf);
                    hdrLut->mapSignalToU8(rf, gf, bf, r8, g8, b8);
                } else {
                    yuv.sampleRgbU8(hasChroma ? layout : 0, yRaw, uRaw, vRaw, r8, g8, b8);
                }

                if (outIs565) {
                    dstRow16[dx] = static_cast<uint16_t>(
                        ((static_cast<uint32_t>(r8) >> 3) << 11) |
                        ((static_cast<uint32_t>(g8) >> 2) << 5) |
                        (static_cast<uint32_t>(b8) >> 3)
                    );
                } else {
                    uint8_t a8 = 255;
                    if (hasAlpha) {
                        float af = clampf((aIs8 ? static_cast<float>(aRow8[sx]) : static_cast<float>(aRow16[sx])) * aInvMax, 0.0f, 1.0f);
                        a8 = static_cast<uint8_t>(af * 255.0f + 0.5f);
                        if (a8 < 255) {
                            r8 = static_cast<uint8_t>((static_cast<uint32_t>(r8) * a8 + 127u) / 255u);
                            g8 = static_cast<uint8_t>((static_cast<uint32_t>(g8) * a8 + 127u) / 255u);
                            b8 = static_cast<uint8_t>((static_cast<uint32_t>(b8) * a8 + 127u) / 255u);
                        }
                    }
                    dstRow8[dx * 4 + 0] = r8;
                    dstRow8[dx * 4 + 1] = g8;
                    dstRow8[dx * 4 + 2] = b8;
                    dstRow8[dx * 4 + 3] = a8;
                }
            }
        }
    } else {
        // Fused zero-copy irot/imir path: writes directly in final display orientation (zero float for SDR!)
        for (int dy = yStart; dy < yEnd; ++dy) {
            uint8_t* dstRow8 = c->dstBytes + static_cast<size_t>(dy) * c->dstStride;
            uint16_t* dstRow16 = reinterpret_cast<uint16_t*>(dstRow8);
            for (int dx = 0; dx < dispW; ++dx) {
                int rx, ry;
                mapOrientedToRaw(dx, dy, dispW, dispH, rawOutW, rawOutH, c->rotDeg, c->mirrorAxis, rx, ry);
                const int sx = rxToSx[rx];
                const int sy = ryToSy[ry];
                const int cx = subX ? ((sx >> 1) < cwMax ? (sx >> 1) : cwMax) : sx;
                const int cy = subY ? ((sy >> 1) < chMax ? (sy >> 1) : chMax) : sy;
                const uint8_t* yRow8 = yBase + static_cast<ptrdiff_t>(sy) * yStride;
                const uint8_t* uRow8 = hasChroma ? (uBase + static_cast<ptrdiff_t>(cy) * cStride) : nullptr;
                const uint8_t* vRow8 = hasChroma ? (vBase + static_cast<ptrdiff_t>(cy) * cStride) : nullptr;
                const int yRaw = is8 ? yRow8[sx] : reinterpret_cast<const uint16_t*>(yRow8)[sx];
                const int uRaw = hasChroma ? (is8 ? uRow8[cx] : reinterpret_cast<const uint16_t*>(uRow8)[cx]) : 0;
                const int vRaw = hasChroma ? (is8 ? vRow8[cx] : reinterpret_cast<const uint16_t*>(vRow8)[cx]) : 0;

                uint8_t r8, g8, b8;
                if (isHdrTonemap) {
                    float rf, gf, bf;
                    yuv.sampleRgb(hasChroma ? layout : 0, yRaw, uRaw, vRaw, rf, gf, bf);
                    hdrLut->mapSignalToU8(rf, gf, bf, r8, g8, b8);
                } else {
                    yuv.sampleRgbU8(hasChroma ? layout : 0, yRaw, uRaw, vRaw, r8, g8, b8);
                }

                if (outIs565) {
                    dstRow16[dx] = static_cast<uint16_t>(
                        ((static_cast<uint32_t>(r8) >> 3) << 11) |
                        ((static_cast<uint32_t>(g8) >> 2) << 5) |
                        (static_cast<uint32_t>(b8) >> 3)
                    );
                } else {
                    uint8_t a8 = 255;
                    if (hasAlpha) {
                        const uint8_t* aRow8 = aBase + static_cast<ptrdiff_t>(sy) * aStride;
                        float af = clampf(
                            (aIs8 ? static_cast<float>(aRow8[sx]) : static_cast<float>(reinterpret_cast<const uint16_t*>(aRow8)[sx])) * aInvMax,
                            0.0f, 1.0f
                        );
                        a8 = static_cast<uint8_t>(af * 255.0f + 0.5f);
                        if (a8 < 255) {
                            r8 = static_cast<uint8_t>((static_cast<uint32_t>(r8) * a8 + 127u) / 255u);
                            g8 = static_cast<uint8_t>((static_cast<uint32_t>(g8) * a8 + 127u) / 255u);
                            b8 = static_cast<uint8_t>((static_cast<uint32_t>(b8) * a8 + 127u) / 255u);
                        }
                    }
                    dstRow8[dx * 4 + 0] = r8;
                    dstRow8[dx * 4 + 1] = g8;
                    dstRow8[dx * 4 + 2] = b8;
                    dstRow8[dx * 4 + 3] = a8;
                }
            }
        }
    }
}

jobject dav1dPicToSdrBitmap(
    JNIEnv* env,
    const Dav1dPicture& pic,
    const Dav1dPicture* alphaPic,
    int primaries,
    int transfer,
    int matrix,
    int colorRange,
    const Av1SeqColorConfig* seqColor,
    int reqTargetW,
    int reqTargetH,
    bool useRgb565,
    bool preferP3,
    int rotDeg,
    int mirrorAxis,
    int maxWorkers,
    jobject configArgb8888,
    jobject configRgb565,
    jobject csSrgb,
    jobject csDisplayP3
) {
    const int srcW = pic.p.w;
    const int srcH = pic.p.h;
    const int bpc = pic.p.bpc;
    const int layout = pic.p.layout;
    if (srcW <= 0 || srcH <= 0 || (bpc != 8 && bpc != 10 && bpc != 12)) return nullptr;

    int effPrimaries = 1, effTransfer = 13, effMatrix = 1;
    bool isFull = true;
    resolveAvifColorParams(
        primaries, transfer, matrix, colorRange, seqColor, layout,
        effPrimaries, effTransfer, effMatrix, isFull
    );

    const bool hasAlpha = (alphaPic != nullptr && alphaPic->data[0] != nullptr &&
                           alphaPic->p.w == srcW && alphaPic->p.h == srcH);
    const bool isHdrTonemap = (effTransfer == 16 || effTransfer == 18);
    const bool useP3 = (!useRgb565 && csDisplayP3 != nullptr) &&
                       (isHdrTonemap ? preferP3 : (effPrimaries == 12));

    const int rawOutW = (reqTargetW > 0 && reqTargetW < srcW) ? reqTargetW : srcW;
    const int rawOutH = (reqTargetH > 0 && reqTargetH < srcH) ? reqTargetH : srcH;
    const bool swapped = (rotDeg == 90 || rotDeg == 270);
    const int dispW = swapped ? rawOutH : rawOutW;
    const int dispH = swapped ? rawOutW : rawOutH;

    jobject bmp = createSdrBitmap(
        env, dispW, dispH, hasAlpha, useRgb565,
        configArgb8888, configRgb565, csSrgb, csDisplayP3, useP3
    );
    if (!bmp) return nullptr;

    AndroidBitmapInfo bmpInfo;
    void* dstVoid = nullptr;
    if (AndroidBitmap_getInfo(env, bmp, &bmpInfo) != ANDROID_BITMAP_RESULT_SUCCESS ||
        AndroidBitmap_lockPixels(env, bmp, &dstVoid) != ANDROID_BITMAP_RESULT_SUCCESS ||
        !dstVoid) {
        return nullptr;
    }

    YuvRgbLuts yuvLuts;
    yuvLuts.init(bpc, effMatrix, layout, isFull, isHdrTonemap);

    agallary_hdr::FastHdrToSdrLut hdrLut;
    if (isHdrTonemap) {
        hdrLut.init(effPrimaries, effTransfer, useP3, 1000.0f);
    }

    IntBuf rxToSx(rawOutW);
    IntBuf ryToSy(rawOutH);
    if (!rxToSx.data || !ryToSy.data) {
        AndroidBitmap_unlockPixels(env, bmp);
        return nullptr;
    }
    for (int x = 0; x < rawOutW; ++x) {
        rxToSx[x] = (rawOutW == srcW) ? x : static_cast<int>((static_cast<int64_t>(x) * srcW) / rawOutW);
    }
    for (int y = 0; y < rawOutH; ++y) {
        ryToSy[y] = (rawOutH == srcH) ? y : static_cast<int>((static_cast<int64_t>(y) * srcH) / rawOutH);
    }

    SdrConvertCtx ctx{};
    ctx.pic = &pic;
    ctx.alphaPic = alphaPic;
    ctx.hasAlpha = hasAlpha;
    ctx.outIs565 = (bmpInfo.format == ANDROID_BITMAP_FORMAT_RGB_565);
    ctx.isHdrTonemap = isHdrTonemap;
    ctx.rotDeg = rotDeg;
    ctx.mirrorAxis = mirrorAxis;
    ctx.rawOutW = rawOutW;
    ctx.rawOutH = rawOutH;
    ctx.dispW = dispW;
    ctx.dispH = dispH;
    ctx.cw = (layout == 1 || layout == 2) ? ((srcW + 1) >> 1) : srcW;
    ctx.ch = (layout == 1) ? ((srcH + 1) >> 1) : srcH;
    ctx.rxToSx = rxToSx.data;
    ctx.ryToSy = ryToSy.data;
    ctx.yuvLuts = &yuvLuts;
    ctx.hdrLut = isHdrTonemap ? &hdrLut : nullptr;
    ctx.dstBytes = static_cast<uint8_t*>(dstVoid);
    ctx.dstStride = bmpInfo.stride;
    ctx.aInvMax = hasAlpha ? (1.0f / static_cast<float>((1 << alphaPic->p.bpc) - 1)) : 1.0f;

    runParallelRows(dispH, dispW * dispH, maxWorkers, sdrConvertStripe, &ctx);

    AndroidBitmap_unlockPixels(env, bmp);
    return bmp;
}

struct Av1AnimSession {
    Dav1dContext* colorCtx = nullptr;
    Dav1dContext* alphaCtx = nullptr;
    Av1SeqColorConfig seqColor{};
};

void noopDav1dFree(const uint8_t*, void*) {}

enum class AnimSampleStatus : int {
    OK = 0,
    NO_OUTPUT = 1,
    ERROR = -1
};

AnimSampleStatus decodeAnimSample(
    const Dav1dApi& api,
    Dav1dContext* ctx,
    const uint8_t* obu,
    size_t obuLen,
    Dav1dPicture& outPic
) {
    memset(&outPic, 0, sizeof(outPic));
    if (!ctx || !obu || obuLen == 0) return AnimSampleStatus::ERROR;
    Dav1dData data;
    memset(&data, 0, sizeof(data));
    if (api.data_wrap(&data, obu, obuLen, noopDav1dFree, nullptr) < 0) {
        return AnimSampleStatus::ERROR;
    }

    bool gotPic = false;
    bool hadError = false;
    int spin = 0;
    while (data.sz > 0 && spin++ < 64) {
        int res = api.send_data(ctx, &data);
        if (res < 0 && res != -EAGAIN) {
            hadError = true;
            break;
        }
        for (int gAttempt = 0; gAttempt < 16; ++gAttempt) {
            Dav1dPicture tmp;
            memset(&tmp, 0, sizeof(tmp));
            int g = api.get_picture(ctx, &tmp);
            if (g == 0) {
                if (tmp.data[0] != nullptr && tmp.p.w > 0 && tmp.p.h > 0) {
                    if (gotPic) api.picture_unref(&outPic);
                    outPic = tmp;
                    gotPic = true;
                } else {
                    api.picture_unref(&tmp);
                }
            } else if (g == -EAGAIN) {
                break;
            } else {
                hadError = true;
                break;
            }
        }
        if (hadError) break;
        if (res == 0 && data.sz == 0) break;
    }

    if (!hadError && !gotPic) {
        for (int attempt = 0; attempt < 16; ++attempt) {
            Dav1dPicture tmp;
            memset(&tmp, 0, sizeof(tmp));
            int g = api.get_picture(ctx, &tmp);
            if (g == 0) {
                if (tmp.data[0] != nullptr && tmp.p.w > 0 && tmp.p.h > 0) {
                    if (gotPic) api.picture_unref(&outPic);
                    outPic = tmp;
                    gotPic = true;
                } else {
                    api.picture_unref(&tmp);
                }
            } else if (g == -EAGAIN) {
                break;
            } else {
                hadError = true;
                break;
            }
        }
    }

    api.data_unref(&data);
    if (gotPic) return AnimSampleStatus::OK;
    if (hadError) return AnimSampleStatus::ERROR;
    return AnimSampleStatus::NO_OUTPUT;
}

bool decodeSingleAv1Frame(
    const Dav1dApi& api,
    const uint8_t* obu, size_t obuLen,
    Dav1dPicture& outPic,
    int maxThreads = 8
) {
    memset(&outPic, 0, sizeof(outPic));
    Dav1dSettings settings;
    memset(&settings, 0, sizeof(settings));
    api.default_settings(&settings);
    settings.n_threads = hardwareCoresCapped(maxThreads > 0 ? maxThreads : 8);
    settings.max_frame_delay = 1;
    settings.apply_grain = 1;

    Dav1dContext* ctx = nullptr;
    if (api.open(&ctx, &settings) < 0 || !ctx) {
        LOGW("dav1d_open failed");
        return false;
    }

    const AnimSampleStatus status = decodeAnimSample(api, ctx, obu, obuLen, outPic);
    api.close(&ctx);
    return status == AnimSampleStatus::OK && outPic.data[0] != nullptr && outPic.p.w > 0 && outPic.p.h > 0;
}

// Forward-orient raw (rx, ry) in [0..rawOutW-1]x[0..rawOutH-1] -> final oriented (dx, dy)
inline void mapRawToOriented(
    int rx, int ry, int rawOutW, int rawOutH, int dispW, int dispH,
    int rotDeg, int mirrorAxis,
    int& dx, int& dy
) {
    int ox, oy;
    switch (rotDeg) {
        case 90:
            ox = rawOutH - 1 - ry;
            oy = rx;
            break;
        case 180:
            ox = rawOutW - 1 - rx;
            oy = rawOutH - 1 - ry;
            break;
        case 270:
            ox = ry;
            oy = rawOutW - 1 - rx;
            break;
        default:
            ox = rx;
            oy = ry;
            break;
    }
    dx = (mirrorAxis == 1) ? (dispW - 1 - ox) : ox;
    dy = (mirrorAxis == 0) ? (dispH - 1 - oy) : oy;
}

// Fast HDR -> RGBA_F16 conversion helper (zero pow() on BT2020_PQ/HLG & LINEAR_EXTENDED_SRGB)
struct HdrF16FastLut {
    bool directPass = false; // true when srcPrimaries == 9 and (PQ->PQ or HLG->HLG)
    int srcPrimaries = 9;
    int srcTransfer = 16;
    int targetMode = 1;
    const uint16_t* halfUnit = nullptr;
    float eotfLut[4096];

    void init(int effPrimaries, int effTransfer, int mode) {
        srcPrimaries = effPrimaries;
        srcTransfer = effTransfer;
        targetMode = mode;
        halfUnit = agallary_hdr::unitFloatToHalfLut();
        const bool srcPq = (effTransfer == 16);
        const bool srcHlg = (effTransfer == 18);
        directPass = (effPrimaries == 9 && ((srcPq && mode == 1) || (srcHlg && mode == 2)));
        if (!directPass) {
            for (int i = 0; i < 4096; ++i) {
                float s = static_cast<float>(i) * (1.0f / 4095.0f);
                eotfLut[i] = srcPq ? pqEotf(s) : (srcHlg ? hlgInvOetf(s) : s);
            }
        }
    }

    inline void mapToHalf(
        float rP, float gP, float bP,
        bool hasAlpha, float af,
        uint16_t& hr, uint16_t& hg, uint16_t& hb, uint16_t& ha
    ) const {
        if (directPass && !hasAlpha) {
            hr = halfUnit[static_cast<int>(clampf(rP, 0.0f, 1.0f) * 4095.0f + 0.5f)];
            hg = halfUnit[static_cast<int>(clampf(gP, 0.0f, 1.0f) * 4095.0f + 0.5f)];
            hb = halfUnit[static_cast<int>(clampf(bP, 0.0f, 1.0f) * 4095.0f + 0.5f)];
            ha = halfUnit[4095];
            return;
        }
        float or_, og, ob;
        if (directPass) {
            or_ = clampf(rP, 0.0f, 1.0f);
            og = clampf(gP, 0.0f, 1.0f);
            ob = clampf(bP, 0.0f, 1.0f);
        } else {
            float lr = eotfLut[static_cast<int>(clampf(rP, 0.0f, 1.0f) * 4095.0f + 0.5f)];
            float lg = eotfLut[static_cast<int>(clampf(gP, 0.0f, 1.0f) * 4095.0f + 0.5f)];
            float lb = eotfLut[static_cast<int>(clampf(bP, 0.0f, 1.0f) * 4095.0f + 0.5f)];
            if (targetMode == 1 || targetMode == 2) {
                float br = lr, bg = lg, bb = lb;
                if (srcPrimaries == 11 || srcPrimaries == 12) {
                    p3ToBt2020(lr, lg, lb, br, bg, bb);
                } else if (srcPrimaries == 1) {
                    srgbToBt2020(lr, lg, lb, br, bg, bb);
                }
                if (targetMode == 1) {
                    float scale = (srcTransfer == 18) ? 0.1f : 1.0f;
                    or_ = pqOetf(br * scale);
                    og = pqOetf(bg * scale);
                    ob = pqOetf(bb * scale);
                } else {
                    float scale = (srcTransfer == 16) ? 10.0f : 1.0f;
                    or_ = hlgOetf(br * scale);
                    og = hlgOetf(bg * scale);
                    ob = hlgOetf(bb * scale);
                }
            } else {
                float nitScale = (srcTransfer == 16) ? (10000.0f / 203.0f) : ((srcTransfer == 18) ? (1000.0f / 203.0f) : 1.0f);
                lr *= nitScale; lg *= nitScale; lb *= nitScale;
                if (srcPrimaries == 9 || srcPrimaries == 0) {
                    bt2020ToSrgb(lr, lg, lb, or_, og, ob);
                } else if (srcPrimaries == 11 || srcPrimaries == 12) {
                    p3ToSrgb(lr, lg, lb, or_, og, ob);
                } else {
                    or_ = lr; og = lg; ob = lb;
                }
            }
        }
        if (hasAlpha) {
            or_ *= af; og *= af; ob *= af;
            ha = halfUnit[static_cast<int>(af * 4095.0f + 0.5f)];
        } else {
            ha = halfUnit[4095];
        }
        if (targetMode == 1 || targetMode == 2) {
            hr = halfUnit[static_cast<int>(clampf(or_, 0.0f, 1.0f) * 4095.0f + 0.5f)];
            hg = halfUnit[static_cast<int>(clampf(og,  0.0f, 1.0f) * 4095.0f + 0.5f)];
            hb = halfUnit[static_cast<int>(clampf(ob,  0.0f, 1.0f) * 4095.0f + 0.5f)];
        } else {
            hr = floatToHalf(or_);
            hg = floatToHalf(og);
            hb = floatToHalf(ob);
        }
    }
};

struct HdrF16ConvertCtx {
    const Dav1dPicture* pic;
    const Dav1dPicture* alphaPic;
    bool hasAlpha;
    int rotDeg;
    int mirrorAxis;
    int rawOutW;
    int rawOutH;
    int dispW;
    int dispH;
    int cw;
    int ch;
    const int* rxToSx;
    const int* ryToSy;
    const YuvRgbLuts* yuvLuts;
    const HdrF16FastLut* f16Lut;
    uint8_t* dstBytes;
    size_t dstStride;
    float aInvMax;
};

void hdrF16ConvertStripe(int yStart, int yEnd, void* vctx) {
    const auto* c = static_cast<const HdrF16ConvertCtx*>(vctx);
    const Dav1dPicture& pic = *c->pic;
    const int bpc = pic.p.bpc;
    const int layout = pic.p.layout;
    const bool is8 = (bpc == 8);
    const bool hasChroma = (layout != 0 && pic.data[1] != nullptr && pic.data[2] != nullptr);
    const bool subX = (layout == 1 || layout == 2);
    const bool subY = (layout == 1);
    const int cwMax = c->cw - 1;
    const int chMax = c->ch - 1;

    const uint8_t* yBase = static_cast<const uint8_t*>(pic.data[0]);
    const uint8_t* uBase = static_cast<const uint8_t*>(pic.data[1]);
    const uint8_t* vBase = static_cast<const uint8_t*>(pic.data[2]);
    const ptrdiff_t yStride = pic.stride[0];
    const ptrdiff_t cStride = pic.stride[1];

    const uint8_t* aBase = c->hasAlpha ? static_cast<const uint8_t*>(c->alphaPic->data[0]) : nullptr;
    const ptrdiff_t aStride = c->hasAlpha ? c->alphaPic->stride[0] : 0;
    const bool aIs8 = c->hasAlpha ? (c->alphaPic->p.bpc == 8) : true;
    const float aInvMax = c->aInvMax;

    const bool fastUnrotated = (c->rotDeg == 0 && c->mirrorAxis < 0);
    const int dispW = c->dispW;
    const int dispH = c->dispH;
    const int rawOutW = c->rawOutW;
    const int rawOutH = c->rawOutH;
    const int* rxToSx = c->rxToSx;
    const int* ryToSy = c->ryToSy;
    const YuvRgbLuts& yuv = *c->yuvLuts;
    const HdrF16FastLut& f16 = *c->f16Lut;
    const bool hasAlpha = c->hasAlpha;

    if (fastUnrotated) {
        for (int dy = yStart; dy < yEnd; ++dy) {
            const int sy = ryToSy[dy];
            const int cy = subY ? ((sy >> 1) < chMax ? (sy >> 1) : chMax) : sy;
            const uint8_t* yRow8 = yBase + static_cast<ptrdiff_t>(sy) * yStride;
            const uint8_t* uRow8 = hasChroma ? (uBase + static_cast<ptrdiff_t>(cy) * cStride) : nullptr;
            const uint8_t* vRow8 = hasChroma ? (vBase + static_cast<ptrdiff_t>(cy) * cStride) : nullptr;
            const uint16_t* yRow16 = reinterpret_cast<const uint16_t*>(yRow8);
            const uint16_t* uRow16 = reinterpret_cast<const uint16_t*>(uRow8);
            const uint16_t* vRow16 = reinterpret_cast<const uint16_t*>(vRow8);
            const uint8_t* aRow8 = aBase ? (aBase + static_cast<ptrdiff_t>(sy) * aStride) : nullptr;
            const uint16_t* aRow16 = reinterpret_cast<const uint16_t*>(aRow8);
            uint16_t* dstRow = reinterpret_cast<uint16_t*>(c->dstBytes + static_cast<size_t>(dy) * c->dstStride);

            for (int dx = 0; dx < dispW; ++dx) {
                const int sx = rxToSx[dx];
                const int cx = subX ? ((sx >> 1) < cwMax ? (sx >> 1) : cwMax) : sx;
                const int yRaw = is8 ? yRow8[sx] : yRow16[sx];
                const int uRaw = hasChroma ? (is8 ? uRow8[cx] : uRow16[cx]) : 0;
                const int vRaw = hasChroma ? (is8 ? vRow8[cx] : vRow16[cx]) : 0;

                float rP, gP, bP;
                yuv.sampleRgb(hasChroma ? layout : 0, yRaw, uRaw, vRaw, rP, gP, bP);
                float af = 1.0f;
                if (hasAlpha) {
                    af = clampf((aIs8 ? static_cast<float>(aRow8[sx]) : static_cast<float>(aRow16[sx])) * aInvMax, 0.0f, 1.0f);
                }
                uint16_t hr, hg, hb, ha;
                f16.mapToHalf(rP, gP, bP, hasAlpha, af, hr, hg, hb, ha);
                dstRow[dx * 4 + 0] = hr;
                dstRow[dx * 4 + 1] = hg;
                dstRow[dx * 4 + 2] = hb;
                dstRow[dx * 4 + 3] = ha;
            }
        }
    } else {
        for (int dy = yStart; dy < yEnd; ++dy) {
            uint16_t* dstRow = reinterpret_cast<uint16_t*>(c->dstBytes + static_cast<size_t>(dy) * c->dstStride);
            for (int dx = 0; dx < dispW; ++dx) {
                int rx, ry;
                mapOrientedToRaw(dx, dy, dispW, dispH, rawOutW, rawOutH, c->rotDeg, c->mirrorAxis, rx, ry);
                const int sx = rxToSx[rx];
                const int sy = ryToSy[ry];
                const int cx = subX ? ((sx >> 1) < cwMax ? (sx >> 1) : cwMax) : sx;
                const int cy = subY ? ((sy >> 1) < chMax ? (sy >> 1) : chMax) : sy;
                const uint8_t* yRow8 = yBase + static_cast<ptrdiff_t>(sy) * yStride;
                const uint8_t* uRow8 = hasChroma ? (uBase + static_cast<ptrdiff_t>(cy) * cStride) : nullptr;
                const uint8_t* vRow8 = hasChroma ? (vBase + static_cast<ptrdiff_t>(cy) * cStride) : nullptr;
                const int yRaw = is8 ? yRow8[sx] : reinterpret_cast<const uint16_t*>(yRow8)[sx];
                const int uRaw = hasChroma ? (is8 ? uRow8[cx] : reinterpret_cast<const uint16_t*>(uRow8)[cx]) : 0;
                const int vRaw = hasChroma ? (is8 ? vRow8[cx] : reinterpret_cast<const uint16_t*>(vRow8)[cx]) : 0;

                float rP, gP, bP;
                yuv.sampleRgb(hasChroma ? layout : 0, yRaw, uRaw, vRaw, rP, gP, bP);
                float af = 1.0f;
                if (hasAlpha) {
                    const uint8_t* aRow8 = aBase + static_cast<ptrdiff_t>(sy) * aStride;
                    af = clampf(
                        (aIs8 ? static_cast<float>(aRow8[sx]) : static_cast<float>(reinterpret_cast<const uint16_t*>(aRow8)[sx])) * aInvMax,
                        0.0f, 1.0f
                    );
                }
                uint16_t hr, hg, hb, ha;
                f16.mapToHalf(rP, gP, bP, hasAlpha, af, hr, hg, hb, ha);
                dstRow[dx * 4 + 0] = hr;
                dstRow[dx * 4 + 1] = hg;
                dstRow[dx * 4 + 2] = hb;
                dstRow[dx * 4 + 3] = ha;
            }
        }
    }
}

// ===========================================================================
// Parallel Native Grid Decoder (1 persistent Dav1dContext per pthread, SDR & F16 HDR)
// ===========================================================================
struct GridDecodeCtx {
    const Dav1dApi* api;
    const uint8_t* container;
    size_t containerSize;
    const jint* tileOffsets;
    const jint* tileLengths;
    const jint* alphaOffsets;
    const jint* alphaLengths;
    const uint8_t* const* tilePtrs;
    const uint8_t* const* alphaPtrs;
    int rows;
    int cols;
    int totalTiles;
    int gridOutW;
    int gridOutH;
    int tileW;
    int tileH;
    int rawOutW;
    int rawOutH;
    int dispW;
    int dispH;
    int rotDeg;
    int mirrorAxis;
    bool hasAlpha;
    bool outputF16;
    bool outIs565;
    bool isHdrTonemap;
    int effPrimaries;
    int effTransfer;
    int effMatrix;
    bool isFull;
    const agallary_hdr::FastHdrToSdrLut* hdrLut;
    const HdrF16FastLut* f16Lut;
    uint8_t* dstBytes;
    size_t dstStride;
    std::atomic<int> nextTile;
    std::atomic<int> decodedCount;
    std::atomic<int> detectedBpc;
    std::atomic<int> detectedLayout;
};

void* gridDecodeWorker(void* arg) {
    auto* g = static_cast<GridDecodeCtx*>(arg);
    const Dav1dApi& api = *g->api;

    Dav1dSettings settings;
    memset(&settings, 0, sizeof(settings));
    api.default_settings(&settings);
    settings.n_threads = 1;
    settings.max_frame_delay = 1;
    settings.apply_grain = 1;

    Dav1dContext* colorCtx = nullptr;
    if (api.open(&colorCtx, &settings) < 0 || !colorCtx) return nullptr;

    Dav1dContext* alphaCtx = nullptr;
    if (g->hasAlpha) {
        if (api.open(&alphaCtx, &settings) < 0) alphaCtx = nullptr;
    }

    YuvRgbLuts yuvLuts;
    int cachedBpc = -1;
    int cachedLayout = -1;
    IntBuf localSx;

    while (true) {
        const int ti = g->nextTile.fetch_add(1, std::memory_order_relaxed);
        if (ti >= g->totalTiles) break;

        const uint8_t* tileData = nullptr;
        const int len = g->tileLengths[ti];
        if (len <= 0) continue;
        if (g->tilePtrs != nullptr) {
            tileData = g->tilePtrs[ti];
            if (!tileData) continue;
        } else {
            const int off = g->tileOffsets[ti];
            if (off < 0 || static_cast<size_t>(off) + static_cast<size_t>(len) > g->containerSize) {
                continue;
            }
            tileData = g->container + off;
        }

        if (api.flush) api.flush(colorCtx);
        Dav1dPicture pic;
        if (decodeAnimSample(api, colorCtx, tileData, static_cast<size_t>(len), pic) != AnimSampleStatus::OK) {
            continue;
        }

        const int tw = pic.p.w;
        const int th = pic.p.h;
        const int bpc = pic.p.bpc;
        const int layout = pic.p.layout;
        if (tw <= 0 || th <= 0 || (bpc != 8 && bpc != 10 && bpc != 12)) {
            api.picture_unref(&pic);
            continue;
        }

        if (bpc != cachedBpc || layout != cachedLayout) {
            yuvLuts.init(bpc, g->effMatrix, layout, g->isFull, g->outputF16 || g->isHdrTonemap);
            cachedBpc = bpc;
            cachedLayout = layout;
            int expected = 0;
            g->detectedBpc.compare_exchange_strong(expected, bpc, std::memory_order_relaxed);
            g->detectedLayout.store(layout, std::memory_order_relaxed);
        }

        Dav1dPicture alphaPic;
        memset(&alphaPic, 0, sizeof(alphaPic));
        bool tileHasAlpha = false;
        if (alphaCtx && g->alphaLengths) {
            const uint8_t* alphaData = nullptr;
            const int aLen = g->alphaLengths[ti];
            if (aLen > 0) {
                if (g->alphaPtrs != nullptr) {
                    alphaData = g->alphaPtrs[ti];
                } else if (g->alphaOffsets != nullptr) {
                    const int aOff = g->alphaOffsets[ti];
                    if (aOff >= 0 && static_cast<size_t>(aOff) + static_cast<size_t>(aLen) <= g->containerSize) {
                        alphaData = g->container + aOff;
                    }
                }
            }
            if (alphaData) {
                if (api.flush) api.flush(alphaCtx);
                if (decodeAnimSample(api, alphaCtx, alphaData, static_cast<size_t>(aLen), alphaPic) == AnimSampleStatus::OK) {
                    if (alphaPic.p.w == tw && alphaPic.p.h == th) {
                        tileHasAlpha = true;
                    } else {
                        api.picture_unref(&alphaPic);
                    }
                }
            }
        }

        const int r = ti / g->cols;
        const int c = ti % g->cols;
        const int effTileW = (g->tileW > 0) ? g->tileW : tw;
        const int effTileH = (g->tileH > 0) ? g->tileH : th;
        const int srcX0 = c * effTileW;
        const int srcY0 = r * effTileH;
        const int srcX1 = (srcX0 + effTileW < g->gridOutW) ? (srcX0 + effTileW) : g->gridOutW;
        const int srcY1 = (srcY0 + effTileH < g->gridOutH) ? (srcY0 + effTileH) : g->gridOutH;

        if (srcX0 < g->gridOutW && srcY0 < g->gridOutH) {
            // Exact disjoint partition of [0..rawOutW) x [0..rawOutH)
            const int rx0 = static_cast<int>((static_cast<int64_t>(srcX0) * g->rawOutW + g->gridOutW - 1) / g->gridOutW);
            const int rx1 = static_cast<int>((static_cast<int64_t>(srcX1) * g->rawOutW + g->gridOutW - 1) / g->gridOutW);
            const int ry0 = static_cast<int>((static_cast<int64_t>(srcY0) * g->rawOutH + g->gridOutH - 1) / g->gridOutH);
            const int ry1 = static_cast<int>((static_cast<int64_t>(srcY1) * g->rawOutH + g->gridOutH - 1) / g->gridOutH);

            const int spanW = rx1 - rx0;
            if (spanW > 0 && ry1 > ry0 && localSx.reserve(spanW)) {
                for (int i = 0; i < spanW; ++i) {
                    const int rx = rx0 + i;
                    int gx = static_cast<int>((static_cast<int64_t>(rx) * g->gridOutW) / g->rawOutW);
                    int sx = gx - srcX0;
                    if (sx < 0) sx = 0;
                    if (sx >= tw) sx = tw - 1;
                    localSx[i] = sx;
                }

                const bool is8 = (bpc == 8);
                const bool hasChroma = (layout != 0 && pic.data[1] != nullptr && pic.data[2] != nullptr);
                const bool subX = (layout == 1 || layout == 2);
                const bool subY = (layout == 1);
                const int cwMax = ((layout == 1 || layout == 2) ? ((tw + 1) >> 1) : tw) - 1;
                const int chMax = ((layout == 1) ? ((th + 1) >> 1) : th) - 1;
                const uint8_t* yBase = static_cast<const uint8_t*>(pic.data[0]);
                const uint8_t* uBase = static_cast<const uint8_t*>(pic.data[1]);
                const uint8_t* vBase = static_cast<const uint8_t*>(pic.data[2]);
                const ptrdiff_t yStride = pic.stride[0];
                const ptrdiff_t cStride = pic.stride[1];
                const uint8_t* aBase = tileHasAlpha ? static_cast<const uint8_t*>(alphaPic.data[0]) : nullptr;
                const ptrdiff_t aStride = tileHasAlpha ? alphaPic.stride[0] : 0;
                const bool aIs8 = tileHasAlpha ? (alphaPic.p.bpc == 8) : true;
                const float aInvMax = tileHasAlpha ? (1.0f / static_cast<float>((1 << alphaPic.p.bpc) - 1)) : 1.0f;
                const bool fastUnrotated = (g->rotDeg == 0 && g->mirrorAxis < 0);

                for (int ry = ry0; ry < ry1; ++ry) {
                    int gy = static_cast<int>((static_cast<int64_t>(ry) * g->gridOutH) / g->rawOutH);
                    int sy = gy - srcY0;
                    if (sy < 0) sy = 0;
                    if (sy >= th) sy = th - 1;
                    const int cy = subY ? ((sy >> 1) < chMax ? (sy >> 1) : chMax) : sy;
                    const uint8_t* yRow8 = yBase + static_cast<ptrdiff_t>(sy) * yStride;
                    const uint8_t* uRow8 = hasChroma ? (uBase + static_cast<ptrdiff_t>(cy) * cStride) : nullptr;
                    const uint8_t* vRow8 = hasChroma ? (vBase + static_cast<ptrdiff_t>(cy) * cStride) : nullptr;
                    const uint16_t* yRow16 = reinterpret_cast<const uint16_t*>(yRow8);
                    const uint16_t* uRow16 = reinterpret_cast<const uint16_t*>(uRow8);
                    const uint16_t* vRow16 = reinterpret_cast<const uint16_t*>(vRow8);
                    const uint8_t* aRow8 = aBase ? (aBase + static_cast<ptrdiff_t>(sy) * aStride) : nullptr;
                    const uint16_t* aRow16 = reinterpret_cast<const uint16_t*>(aRow8);

                    for (int i = 0; i < spanW; ++i) {
                        const int rx = rx0 + i;
                        const int sx = localSx[i];
                        const int cx = subX ? ((sx >> 1) < cwMax ? (sx >> 1) : cwMax) : sx;
                        const int yRaw = is8 ? yRow8[sx] : yRow16[sx];
                        const int uRaw = hasChroma ? (is8 ? uRow8[cx] : uRow16[cx]) : 0;
                        const int vRaw = hasChroma ? (is8 ? vRow8[cx] : vRow16[cx]) : 0;

                        int dx, dy;
                        if (fastUnrotated) {
                            dx = rx; dy = ry;
                        } else {
                            mapRawToOriented(rx, ry, g->rawOutW, g->rawOutH, g->dispW, g->dispH, g->rotDeg, g->mirrorAxis, dx, dy);
                        }

                        if (g->outputF16) {
                            float rf, gf, bf;
                            yuvLuts.sampleRgb(hasChroma ? layout : 0, yRaw, uRaw, vRaw, rf, gf, bf);
                            float af = 1.0f;
                            if (tileHasAlpha) {
                                af = clampf((aIs8 ? static_cast<float>(aRow8[sx]) : static_cast<float>(aRow16[sx])) * aInvMax, 0.0f, 1.0f);
                            }
                            uint16_t hr, hg, hb, ha;
                            g->f16Lut->mapToHalf(rf, gf, bf, tileHasAlpha, af, hr, hg, hb, ha);
                            uint16_t* dstPx = reinterpret_cast<uint16_t*>(g->dstBytes + static_cast<size_t>(dy) * g->dstStride) + dx * 4;
                            dstPx[0] = hr; dstPx[1] = hg; dstPx[2] = hb; dstPx[3] = ha;
                        } else {
                            uint8_t r8, g8, b8;
                            if (g->isHdrTonemap) {
                                float rf, gf, bf;
                                yuvLuts.sampleRgb(hasChroma ? layout : 0, yRaw, uRaw, vRaw, rf, gf, bf);
                                g->hdrLut->mapSignalToU8(rf, gf, bf, r8, g8, b8);
                            } else {
                                yuvLuts.sampleRgbU8(hasChroma ? layout : 0, yRaw, uRaw, vRaw, r8, g8, b8);
                            }
                            if (g->outIs565) {
                                uint16_t* dstRow16 = reinterpret_cast<uint16_t*>(g->dstBytes + static_cast<size_t>(dy) * g->dstStride);
                                dstRow16[dx] = static_cast<uint16_t>(
                                    ((static_cast<uint32_t>(r8) >> 3) << 11) |
                                    ((static_cast<uint32_t>(g8) >> 2) << 5) |
                                    (static_cast<uint32_t>(b8) >> 3)
                                );
                            } else {
                                uint8_t a8 = 255;
                                if (tileHasAlpha) {
                                    float af = clampf((aIs8 ? static_cast<float>(aRow8[sx]) : static_cast<float>(aRow16[sx])) * aInvMax, 0.0f, 1.0f);
                                    a8 = static_cast<uint8_t>(af * 255.0f + 0.5f);
                                    if (a8 < 255) {
                                        r8 = static_cast<uint8_t>((static_cast<uint32_t>(r8) * a8 + 127u) / 255u);
                                        g8 = static_cast<uint8_t>((static_cast<uint32_t>(g8) * a8 + 127u) / 255u);
                                        b8 = static_cast<uint8_t>((static_cast<uint32_t>(b8) * a8 + 127u) / 255u);
                                    }
                                }
                                uint8_t* dstPx = g->dstBytes + static_cast<size_t>(dy) * g->dstStride + dx * 4;
                                dstPx[0] = r8; dstPx[1] = g8; dstPx[2] = b8; dstPx[3] = a8;
                            }
                        }
                    }
                }
            }
            g->decodedCount.fetch_add(1, std::memory_order_relaxed);
        }

        if (tileHasAlpha) api.picture_unref(&alphaPic);
        api.picture_unref(&pic);
    }

    if (alphaCtx) api.close(&alphaCtx);
    api.close(&colorCtx);
    return nullptr;
}

} // namespace

// ===========================================================================
// JNI: Avif HDR Decode via libdav1d (multi-threaded, zero-copy slice, fused irot/imir)
// ===========================================================================
extern "C" JNIEXPORT jobject JNICALL
Java_com_agallary_decode_HdrNativeDecoder_nativeDecodeAvifHdr(
    JNIEnv* env,
    jobject /*thiz*/,
    jbyteArray jPrimaryBuf,
    jint primaryOffset,
    jint primaryLength,
    jbyteArray jAlphaBuf,
    jint alphaOffset,
    jint alphaLength,
    jint primaries,
    jint transfer,
    jint matrix,
    jint colorRange,
    jint reqTargetW,
    jint reqTargetH,
    jint rotDeg,
    jint mirrorAxis,
    jint maxThreads,
    jobject configF16,
    jobject csBt2020Pq,
    jobject csBt2020Hlg,
    jobject csLinearExtSrgb,
    jintArray jOutInfo
) {
    const Dav1dApi& api = getDav1dApi();
    if (!api.loaded || !jPrimaryBuf) return nullptr;

    const jsize bufLen = env->GetArrayLength(jPrimaryBuf);
    if (primaryOffset < 0 || primaryLength <= 0 || primaryOffset + primaryLength > bufLen) return nullptr;
    jbyte* priBytes = env->GetByteArrayElements(jPrimaryBuf, nullptr);
    if (!priBytes) return nullptr;

    const int64_t t0 = monotonicNowMs();
    const uint8_t* obuPtr = reinterpret_cast<const uint8_t*>(priBytes) + primaryOffset;
    Av1SeqColorConfig seqColor;
    parseAv1SeqColorConfig(obuPtr, static_cast<size_t>(primaryLength), seqColor);

    Dav1dPicture pic;
    bool ok = decodeSingleAv1Frame(api, obuPtr, static_cast<size_t>(primaryLength), pic, maxThreads);
    env->ReleaseByteArrayElements(jPrimaryBuf, priBytes, JNI_ABORT);
    if (!ok) {
        LOGW("AVIF HDR dav1d primary decode failed");
        return nullptr;
    }
    const int64_t tDav1d = monotonicNowMs();

    const int srcW = pic.p.w;
    const int srcH = pic.p.h;
    const int bpc = pic.p.bpc;
    const int layout = pic.p.layout;

    if (srcW <= 0 || srcH <= 0 || (bpc != 8 && bpc != 10 && bpc != 12)) {
        api.picture_unref(&pic);
        return nullptr;
    }

    // Optional alpha plane
    Dav1dPicture alphaPic;
    memset(&alphaPic, 0, sizeof(alphaPic));
    bool hasAlpha = false;
    if (jAlphaBuf && alphaLength > 0 && alphaOffset >= 0) {
        const jsize aBufLen = env->GetArrayLength(jAlphaBuf);
        if (alphaOffset + alphaLength <= aBufLen) {
            jbyte* aBytes = env->GetByteArrayElements(jAlphaBuf, nullptr);
            if (aBytes) {
                if (decodeSingleAv1Frame(
                        api, reinterpret_cast<const uint8_t*>(aBytes) + alphaOffset,
                        static_cast<size_t>(alphaLength), alphaPic, maxThreads)) {
                    if (alphaPic.p.w == srcW && alphaPic.p.h == srcH) {
                        hasAlpha = true;
                    } else {
                        api.picture_unref(&alphaPic);
                    }
                }
                env->ReleaseByteArrayElements(jAlphaBuf, aBytes, JNI_ABORT);
            }
        }
    }

    const int rawOutW = (reqTargetW > 0 && reqTargetW < srcW) ? reqTargetW : srcW;
    const int rawOutH = (reqTargetH > 0 && reqTargetH < srcH) ? reqTargetH : srcH;
    const bool swapped = (rotDeg == 90 || rotDeg == 270);
    const int dispW = swapped ? rawOutH : rawOutW;
    const int dispH = swapped ? rawOutW : rawOutH;

    int effPrimaries = 9, effTransfer = 16, effMatrix = 9;
    bool isFull = true;
    resolveAvifColorParams(
        primaries, transfer, matrix, colorRange, &seqColor, layout,
        effPrimaries, effTransfer, effMatrix, isFull
    );
    if (effTransfer != 16 && effTransfer != 18) effTransfer = 16;

    int targetMode = 3;
    jobject targetCs = csLinearExtSrgb;
    if (effTransfer == 16 && csBt2020Pq != nullptr) {
        targetMode = 1;
        targetCs = csBt2020Pq;
    } else if (effTransfer == 18 && csBt2020Hlg != nullptr) {
        targetMode = 2;
        targetCs = csBt2020Hlg;
    }

    jobject bmp = createF16Bitmap(env, dispW, dispH, hasAlpha, configF16, targetCs);
    if (!bmp) {
        if (hasAlpha) api.picture_unref(&alphaPic);
        api.picture_unref(&pic);
        return nullptr;
    }

    AndroidBitmapInfo bmpInfo;
    void* dstVoid = nullptr;
    if (AndroidBitmap_getInfo(env, bmp, &bmpInfo) != ANDROID_BITMAP_RESULT_SUCCESS ||
        AndroidBitmap_lockPixels(env, bmp, &dstVoid) != ANDROID_BITMAP_RESULT_SUCCESS ||
        !dstVoid) {
        if (hasAlpha) api.picture_unref(&alphaPic);
        api.picture_unref(&pic);
        return nullptr;
    }

    YuvRgbLuts yuvLuts;
    yuvLuts.init(bpc, effMatrix, layout, isFull, true);

    HdrF16FastLut f16Lut;
    f16Lut.init(effPrimaries, effTransfer, targetMode);

    IntBuf rxToSx(rawOutW);
    IntBuf ryToSy(rawOutH);
    if (!rxToSx.data || !ryToSy.data) {
        AndroidBitmap_unlockPixels(env, bmp);
        if (hasAlpha) api.picture_unref(&alphaPic);
        api.picture_unref(&pic);
        return nullptr;
    }
    for (int x = 0; x < rawOutW; ++x) {
        rxToSx[x] = (rawOutW == srcW) ? x : static_cast<int>((static_cast<int64_t>(x) * srcW) / rawOutW);
    }
    for (int y = 0; y < rawOutH; ++y) {
        ryToSy[y] = (rawOutH == srcH) ? y : static_cast<int>((static_cast<int64_t>(y) * srcH) / rawOutH);
    }

    HdrF16ConvertCtx ctx{};
    ctx.pic = &pic;
    ctx.alphaPic = hasAlpha ? &alphaPic : nullptr;
    ctx.hasAlpha = hasAlpha;
    ctx.rotDeg = rotDeg;
    ctx.mirrorAxis = mirrorAxis;
    ctx.rawOutW = rawOutW;
    ctx.rawOutH = rawOutH;
    ctx.dispW = dispW;
    ctx.dispH = dispH;
    ctx.cw = (layout == 1 || layout == 2) ? ((srcW + 1) >> 1) : srcW;
    ctx.ch = (layout == 1) ? ((srcH + 1) >> 1) : srcH;
    ctx.rxToSx = rxToSx.data;
    ctx.ryToSy = ryToSy.data;
    ctx.yuvLuts = &yuvLuts;
    ctx.f16Lut = &f16Lut;
    ctx.dstBytes = static_cast<uint8_t*>(dstVoid);
    ctx.dstStride = bmpInfo.stride;
    ctx.aInvMax = hasAlpha ? (1.0f / static_cast<float>((1 << alphaPic.p.bpc) - 1)) : 1.0f;

    runParallelRows(dispH, dispW * dispH, maxThreads, hdrF16ConvertStripe, &ctx);

    AndroidBitmap_unlockPixels(env, bmp);
    if (hasAlpha) api.picture_unref(&alphaPic);
    api.picture_unref(&pic);

    const int64_t tDone = monotonicNowMs();
    if (static_cast<int64_t>(srcW) * srcH >= 1000000LL) {
        LOGI("[Perf] AVIF-HDR %dx%d->%dx%d (%dbit rot=%d) dav1d=%lldms conv=%lldms total=%lldms threads=%d",
             srcW, srcH, dispW, dispH, bpc, rotDeg,
             static_cast<long long>(tDav1d - t0),
             static_cast<long long>(tDone - tDav1d),
             static_cast<long long>(tDone - t0),
             hardwareCoresCapped(maxThreads > 0 ? maxThreads : 8));
    }

    if (jOutInfo && env->GetArrayLength(jOutInfo) >= 6) {
        jint infoArr[6] = {srcW, srcH, targetMode, bpc, effPrimaries, effTransfer};
        env->SetIntArrayRegion(jOutInfo, 0, 6, infoArr);
    }
    return bmp;
}

// ===========================================================================
// JNI: AV1 OBU SDR/Tile Decode via libdav1d (multi-threaded, zero-copy slice, FastHdrToSdrLut, fused irot/imir)
// ===========================================================================
extern "C" JNIEXPORT jobject JNICALL
Java_com_agallary_decode_HdrNativeDecoder_nativeDecodeAv1ObuSdr(
    JNIEnv* env,
    jobject /*thiz*/,
    jbyteArray jPrimaryBuf,
    jint primaryOffset,
    jint primaryLength,
    jbyteArray jAlphaBuf,
    jint alphaOffset,
    jint alphaLength,
    jint primaries,
    jint transfer,
    jint matrix,
    jint colorRange,
    jint reqTargetW,
    jint reqTargetH,
    jint rotDeg,
    jint mirrorAxis,
    jint maxThreads,
    jboolean useRgb565,
    jboolean preferP3,
    jobject configArgb8888,
    jobject configRgb565,
    jobject csSrgb,
    jobject csDisplayP3,
    jintArray jOutInfo
) {
    const Dav1dApi& api = getDav1dApi();
    if (!api.loaded || !jPrimaryBuf) return nullptr;

    const jsize bufLen = env->GetArrayLength(jPrimaryBuf);
    if (primaryOffset < 0 || primaryLength <= 0 || primaryOffset + primaryLength > bufLen) return nullptr;
    jbyte* priBytes = env->GetByteArrayElements(jPrimaryBuf, nullptr);
    if (!priBytes) return nullptr;

    const int64_t t0 = monotonicNowMs();
    const uint8_t* obuPtr = reinterpret_cast<const uint8_t*>(priBytes) + primaryOffset;
    Av1SeqColorConfig seqColor;
    parseAv1SeqColorConfig(obuPtr, static_cast<size_t>(primaryLength), seqColor);

    Dav1dPicture pic;
    bool ok = decodeSingleAv1Frame(api, obuPtr, static_cast<size_t>(primaryLength), pic, maxThreads);
    env->ReleaseByteArrayElements(jPrimaryBuf, priBytes, JNI_ABORT);
    if (!ok) return nullptr;
    const int64_t tDav1d = monotonicNowMs();

    Dav1dPicture alphaPic;
    memset(&alphaPic, 0, sizeof(alphaPic));
    bool hasAlpha = false;
    if (jAlphaBuf && alphaLength > 0 && alphaOffset >= 0) {
        const jsize aBufLen = env->GetArrayLength(jAlphaBuf);
        if (alphaOffset + alphaLength <= aBufLen) {
            jbyte* aBytes = env->GetByteArrayElements(jAlphaBuf, nullptr);
            if (aBytes) {
                if (decodeSingleAv1Frame(
                        api, reinterpret_cast<const uint8_t*>(aBytes) + alphaOffset,
                        static_cast<size_t>(alphaLength), alphaPic, maxThreads)) {
                    if (alphaPic.p.w == pic.p.w && alphaPic.p.h == pic.p.h) {
                        hasAlpha = true;
                    } else {
                        api.picture_unref(&alphaPic);
                    }
                }
                env->ReleaseByteArrayElements(jAlphaBuf, aBytes, JNI_ABORT);
            }
        }
    }

    jobject bmp = dav1dPicToSdrBitmap(
        env, pic, hasAlpha ? &alphaPic : nullptr,
        primaries, transfer, matrix, colorRange, &seqColor,
        reqTargetW, reqTargetH, useRgb565 == JNI_TRUE, preferP3 == JNI_TRUE,
        rotDeg, mirrorAxis, maxThreads,
        configArgb8888, configRgb565, csSrgb, csDisplayP3
    );
    const int64_t tDone = monotonicNowMs();

    if (bmp && static_cast<int64_t>(pic.p.w) * pic.p.h >= 1000000LL) {
        LOGI("[Perf] AVIF-SDR %dx%d->%dx%d (%dbit tr=%d rot=%d) dav1d=%lldms conv=%lldms total=%lldms threads=%d",
             pic.p.w, pic.p.h,
             (reqTargetW > 0 && reqTargetW < pic.p.w) ? reqTargetW : pic.p.w,
             (reqTargetH > 0 && reqTargetH < pic.p.h) ? reqTargetH : pic.p.h,
             pic.p.bpc, transfer, rotDeg,
             static_cast<long long>(tDav1d - t0),
             static_cast<long long>(tDone - tDav1d),
             static_cast<long long>(tDone - t0),
             hardwareCoresCapped(maxThreads > 0 ? maxThreads : 8));
    }

    if (jOutInfo && env->GetArrayLength(jOutInfo) >= 4) {
        jint arr[4] = {pic.p.w, pic.p.h, pic.p.bpc, pic.p.layout};
        env->SetIntArrayRegion(jOutInfo, 0, 4, arr);
    }

    if (hasAlpha) api.picture_unref(&alphaPic);
    api.picture_unref(&pic);
    return bmp;
}

// ===========================================================================
// JNI: Multi-Threaded Native Grid AVIF Decoder (BOTH SDR & TRUE HDR RGBA_F16!)
// ===========================================================================
extern "C" JNIEXPORT jobject JNICALL
Java_com_agallary_decode_HdrNativeDecoder_nativeDecodeAvifGrid(
    JNIEnv* env,
    jobject /*thiz*/,
    jbyteArray jContainer,
    jintArray jTileOffsets,
    jintArray jTileLengths,
    jintArray jAlphaOffsets,
    jintArray jAlphaLengths,
    jint rows,
    jint cols,
    jint gridOutW,
    jint gridOutH,
    jint tileW,
    jint tileH,
    jint primaries,
    jint transfer,
    jint matrix,
    jint colorRange,
    jint reqTargetW,
    jint reqTargetH,
    jint rotDeg,
    jint mirrorAxis,
    jboolean wantHdr,
    jboolean useRgb565,
    jboolean preferP3,
    jobject configF16,
    jobject configArgb8888,
    jobject configRgb565,
    jobject csBt2020Pq,
    jobject csBt2020Hlg,
    jobject csLinearExtSrgb,
    jobject csSrgb,
    jobject csDisplayP3,
    jintArray jOutInfo
) {
    const Dav1dApi& api = getDav1dApi();
    if (!api.loaded || !jContainer || !jTileOffsets || !jTileLengths) return nullptr;
    if (rows <= 0 || cols <= 0 || gridOutW <= 0 || gridOutH <= 0) return nullptr;

    const int totalTiles = rows * cols;
    if (env->GetArrayLength(jTileOffsets) < totalTiles || env->GetArrayLength(jTileLengths) < totalTiles) {
        return nullptr;
    }

    const int64_t t0 = monotonicNowMs();
    const jsize containerLen = env->GetArrayLength(jContainer);
    jbyte* containerBytes = env->GetByteArrayElements(jContainer, nullptr);
    jint* tileOffsets = env->GetIntArrayElements(jTileOffsets, nullptr);
    jint* tileLengths = env->GetIntArrayElements(jTileLengths, nullptr);
    if (!containerBytes || !tileOffsets || !tileLengths) {
        if (tileLengths) env->ReleaseIntArrayElements(jTileLengths, tileLengths, JNI_ABORT);
        if (tileOffsets) env->ReleaseIntArrayElements(jTileOffsets, tileOffsets, JNI_ABORT);
        if (containerBytes) env->ReleaseByteArrayElements(jContainer, containerBytes, JNI_ABORT);
        return nullptr;
    }

    const bool hasAlpha = (jAlphaOffsets != nullptr && jAlphaLengths != nullptr &&
                           env->GetArrayLength(jAlphaOffsets) >= totalTiles &&
                           env->GetArrayLength(jAlphaLengths) >= totalTiles);
    jint* alphaOffsets = hasAlpha ? env->GetIntArrayElements(jAlphaOffsets, nullptr) : nullptr;
    jint* alphaLengths = hasAlpha ? env->GetIntArrayElements(jAlphaLengths, nullptr) : nullptr;

    // Parse AV1 Sequence Header color_config() from tile 0
    Av1SeqColorConfig seqColor;
    if (tileOffsets[0] >= 0 && tileLengths[0] > 0 && tileOffsets[0] + tileLengths[0] <= containerLen) {
        parseAv1SeqColorConfig(
            reinterpret_cast<const uint8_t*>(containerBytes) + tileOffsets[0],
            static_cast<size_t>(tileLengths[0]),
            seqColor
        );
    }

    int effPrimaries = 1, effTransfer = 13, effMatrix = 1;
    bool isFull = true;
    resolveAvifColorParams(
        primaries, transfer, matrix, colorRange, &seqColor, /*layout=*/1,
        effPrimaries, effTransfer, effMatrix, isFull
    );

    const bool isHdrSource = (effTransfer == 16 || effTransfer == 18);
    const bool outputF16 = (wantHdr == JNI_TRUE && isHdrSource && configF16 != nullptr);
    const bool isHdrTonemap = (!outputF16 && isHdrSource);
    const bool useP3 = (!outputF16 && useRgb565 != JNI_TRUE && csDisplayP3 != nullptr) &&
                       (isHdrTonemap ? (preferP3 == JNI_TRUE) : (effPrimaries == 12));

    const int rawOutW = (reqTargetW > 0 && reqTargetW < gridOutW) ? reqTargetW : gridOutW;
    const int rawOutH = (reqTargetH > 0 && reqTargetH < gridOutH) ? reqTargetH : gridOutH;
    const bool swapped = (rotDeg == 90 || rotDeg == 270);
    const int dispW = swapped ? rawOutH : rawOutW;
    const int dispH = swapped ? rawOutW : rawOutH;

    int targetMode = 0;
    jobject bmp = nullptr;
    if (outputF16) {
        targetMode = 3;
        jobject targetCs = csLinearExtSrgb;
        if (effTransfer == 16 && csBt2020Pq != nullptr) {
            targetMode = 1;
            targetCs = csBt2020Pq;
        } else if (effTransfer == 18 && csBt2020Hlg != nullptr) {
            targetMode = 2;
            targetCs = csBt2020Hlg;
        }
        bmp = createF16Bitmap(env, dispW, dispH, hasAlpha, configF16, targetCs);
    } else {
        bmp = createSdrBitmap(
            env, dispW, dispH, hasAlpha, useRgb565 == JNI_TRUE,
            configArgb8888, configRgb565, csSrgb, csDisplayP3, useP3
        );
    }

    AndroidBitmapInfo bmpInfo;
    void* dstVoid = nullptr;
    if (!bmp ||
        AndroidBitmap_getInfo(env, bmp, &bmpInfo) != ANDROID_BITMAP_RESULT_SUCCESS ||
        AndroidBitmap_lockPixels(env, bmp, &dstVoid) != ANDROID_BITMAP_RESULT_SUCCESS ||
        !dstVoid) {
        if (alphaLengths) env->ReleaseIntArrayElements(jAlphaLengths, alphaLengths, JNI_ABORT);
        if (alphaOffsets) env->ReleaseIntArrayElements(jAlphaOffsets, alphaOffsets, JNI_ABORT);
        env->ReleaseIntArrayElements(jTileLengths, tileLengths, JNI_ABORT);
        env->ReleaseIntArrayElements(jTileOffsets, tileOffsets, JNI_ABORT);
        env->ReleaseByteArrayElements(jContainer, containerBytes, JNI_ABORT);
        return nullptr;
    }

    agallary_hdr::FastHdrToSdrLut hdrLut;
    if (isHdrTonemap) {
        hdrLut.init(effPrimaries, effTransfer, useP3, 1000.0f);
    }
    HdrF16FastLut f16Lut;
    if (outputF16) {
        f16Lut.init(effPrimaries, effTransfer, targetMode);
    }

    GridDecodeCtx ctx{};
    ctx.api = &api;
    ctx.container = reinterpret_cast<const uint8_t*>(containerBytes);
    ctx.containerSize = static_cast<size_t>(containerLen);
    ctx.tileOffsets = tileOffsets;
    ctx.tileLengths = tileLengths;
    ctx.alphaOffsets = alphaOffsets;
    ctx.alphaLengths = alphaLengths;
    ctx.rows = rows;
    ctx.cols = cols;
    ctx.totalTiles = totalTiles;
    ctx.gridOutW = gridOutW;
    ctx.gridOutH = gridOutH;
    ctx.tileW = tileW;
    ctx.tileH = tileH;
    ctx.rawOutW = rawOutW;
    ctx.rawOutH = rawOutH;
    ctx.dispW = dispW;
    ctx.dispH = dispH;
    ctx.rotDeg = rotDeg;
    ctx.mirrorAxis = mirrorAxis;
    ctx.hasAlpha = hasAlpha;
    ctx.outputF16 = outputF16;
    ctx.outIs565 = (!outputF16 && bmpInfo.format == ANDROID_BITMAP_FORMAT_RGB_565);
    ctx.isHdrTonemap = isHdrTonemap;
    ctx.effPrimaries = effPrimaries;
    ctx.effTransfer = effTransfer;
    ctx.effMatrix = effMatrix;
    ctx.isFull = isFull;
    ctx.hdrLut = isHdrTonemap ? &hdrLut : nullptr;
    ctx.f16Lut = outputF16 ? &f16Lut : nullptr;
    ctx.dstBytes = static_cast<uint8_t*>(dstVoid);
    ctx.dstStride = bmpInfo.stride;
    ctx.nextTile.store(0);
    ctx.decodedCount.store(0);
    ctx.detectedBpc.store(0);
    ctx.detectedLayout.store(1);

    int workers = hardwareCoresCapped(8);
    if (workers > totalTiles) workers = totalTiles;
    if (workers <= 1) {
        gridDecodeWorker(&ctx);
    } else {
        pthread_t tids[8];
        int spawned = 0;
        for (int w = 0; w < workers - 1; ++w) {
            if (pthread_create(&tids[spawned], nullptr, gridDecodeWorker, &ctx) == 0) {
                ++spawned;
            }
        }
        gridDecodeWorker(&ctx);
        for (int i = 0; i < spawned; ++i) {
            pthread_join(tids[i], nullptr);
        }
    }

    AndroidBitmap_unlockPixels(env, bmp);
    if (alphaLengths) env->ReleaseIntArrayElements(jAlphaLengths, alphaLengths, JNI_ABORT);
    if (alphaOffsets) env->ReleaseIntArrayElements(jAlphaOffsets, alphaOffsets, JNI_ABORT);
    env->ReleaseIntArrayElements(jTileLengths, tileLengths, JNI_ABORT);
    env->ReleaseIntArrayElements(jTileOffsets, tileOffsets, JNI_ABORT);
    env->ReleaseByteArrayElements(jContainer, containerBytes, JNI_ABORT);

    const int decodedTiles = ctx.decodedCount.load();
    const int64_t elapsed = monotonicNowMs() - t0;
    LOGI("[Perf] AVIF-GRID-%s %dx%d (%dx%d=%d tiles) -> %dx%d ok=%d/%d took=%lldms workers=%d",
         outputF16 ? "HDR" : "SDR", gridOutW, gridOutH, rows, cols, totalTiles,
         dispW, dispH, decodedTiles, totalTiles, static_cast<long long>(elapsed), workers);

    if (decodedTiles <= 0) return nullptr;

    if (jOutInfo && env->GetArrayLength(jOutInfo) >= 6) {
        const int bpc = ctx.detectedBpc.load() > 0 ? ctx.detectedBpc.load() : 8;
        jint infoArr[6] = {gridOutW, gridOutH, targetMode, bpc, effPrimaries, effTransfer};
        env->SetIntArrayRegion(jOutInfo, 0, 6, infoArr);
    }
    return bmp;
}

// ===========================================================================
// JNI: Stateful Animated AVIF (`avis`) Decoder via libdav1d
// ===========================================================================
extern "C" JNIEXPORT jlong JNICALL
Java_com_agallary_decode_HdrNativeDecoder_nativeAv1AnimOpen(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jint threads,
    jboolean hasAlpha
) {
    const Dav1dApi& api = getDav1dApi();
    if (!api.loaded) return 0L;

    Dav1dSettings settings;
    memset(&settings, 0, sizeof(settings));
    api.default_settings(&settings);
    int t = threads > 0 ? threads : 2;
    if (t > 4) t = 4;
    settings.n_threads = t;
    settings.max_frame_delay = 1;
    settings.apply_grain = 1;

    auto* sess = static_cast<Av1AnimSession*>(calloc(1, sizeof(Av1AnimSession)));
    if (!sess) return 0L;
    if (api.open(&sess->colorCtx, &settings) < 0 || !sess->colorCtx) {
        free(sess);
        return 0L;
    }
    if (hasAlpha == JNI_TRUE) {
        Dav1dSettings aSettings = settings;
        aSettings.n_threads = 1;
        if (api.open(&sess->alphaCtx, &aSettings) < 0) {
            sess->alphaCtx = nullptr;
        }
    }
    return reinterpret_cast<jlong>(sess);
}

extern "C" JNIEXPORT void JNICALL
Java_com_agallary_decode_HdrNativeDecoder_nativeAv1AnimReset(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong handle
) {
    if (handle == 0L) return;
    const Dav1dApi& api = getDav1dApi();
    if (!api.loaded || !api.flush) return;
    auto* sess = reinterpret_cast<Av1AnimSession*>(handle);
    if (sess->colorCtx) api.flush(sess->colorCtx);
    if (sess->alphaCtx) api.flush(sess->alphaCtx);
}

static jobject av1AnimDecodeImpl(
    JNIEnv* env,
    jlong handle,
    jbyteArray jPrimaryObu,
    jbyteArray jAlphaObu,
    jint primaries,
    jint transfer,
    jint matrix,
    jint colorRange,
    jint reqTargetW,
    jint reqTargetH,
    jobject configArgb8888,
    jobject csSrgb,
    jobject csDisplayP3,
    jintArray jOutStatus
) {
    auto writeStatus = [&](int code) {
        if (jOutStatus && env->GetArrayLength(jOutStatus) >= 1) {
            jint st = code;
            env->SetIntArrayRegion(jOutStatus, 0, 1, &st);
        }
    };
    if (handle == 0L || !jPrimaryObu) {
        writeStatus(static_cast<int>(AnimSampleStatus::ERROR));
        return nullptr;
    }
    const Dav1dApi& api = getDav1dApi();
    if (!api.loaded) {
        writeStatus(static_cast<int>(AnimSampleStatus::ERROR));
        return nullptr;
    }
    auto* sess = reinterpret_cast<Av1AnimSession*>(handle);
    if (!sess->colorCtx) {
        writeStatus(static_cast<int>(AnimSampleStatus::ERROR));
        return nullptr;
    }

    const jsize priLen = env->GetArrayLength(jPrimaryObu);
    if (priLen <= 0) {
        writeStatus(static_cast<int>(AnimSampleStatus::ERROR));
        return nullptr;
    }
    jbyte* priBytes = env->GetByteArrayElements(jPrimaryObu, nullptr);
    if (!priBytes) {
        writeStatus(static_cast<int>(AnimSampleStatus::ERROR));
        return nullptr;
    }

    Av1SeqColorConfig parsedSeq;
    if (parseAv1SeqColorConfig(reinterpret_cast<const uint8_t*>(priBytes), static_cast<size_t>(priLen), parsedSeq)) {
        sess->seqColor = parsedSeq;
    }

    Dav1dPicture pic;
    const AnimSampleStatus status = decodeAnimSample(
        api, sess->colorCtx,
        reinterpret_cast<const uint8_t*>(priBytes), static_cast<size_t>(priLen), pic
    );
    env->ReleaseByteArrayElements(jPrimaryObu, priBytes, JNI_ABORT);
    if (status != AnimSampleStatus::OK) {
        writeStatus(static_cast<int>(status));
        if (status == AnimSampleStatus::ERROR) {
            LOGW("nativeAv1AnimDecode sample error len=%d", static_cast<int>(priLen));
        }
        return nullptr;
    }

    Dav1dPicture alphaPic;
    memset(&alphaPic, 0, sizeof(alphaPic));
    bool hasAlpha = false;
    if (jAlphaObu && sess->alphaCtx) {
        const jsize aLen = env->GetArrayLength(jAlphaObu);
        if (aLen > 0) {
            jbyte* aBytes = env->GetByteArrayElements(jAlphaObu, nullptr);
            if (aBytes) {
                if (decodeAnimSample(
                        api, sess->alphaCtx,
                        reinterpret_cast<const uint8_t*>(aBytes), static_cast<size_t>(aLen), alphaPic) == AnimSampleStatus::OK) {
                    if (alphaPic.p.w == pic.p.w && alphaPic.p.h == pic.p.h) {
                        hasAlpha = true;
                    } else {
                        api.picture_unref(&alphaPic);
                    }
                }
                env->ReleaseByteArrayElements(jAlphaObu, aBytes, JNI_ABORT);
            }
        }
    }

    jobject bmp = dav1dPicToSdrBitmap(
        env, pic, hasAlpha ? &alphaPic : nullptr,
        primaries, transfer, matrix, colorRange, sess->seqColor.valid ? &sess->seqColor : nullptr,
        reqTargetW, reqTargetH, false, false,
        0, -1, 4,
        configArgb8888, nullptr, csSrgb, csDisplayP3
    );

    if (hasAlpha) api.picture_unref(&alphaPic);
    api.picture_unref(&pic);
    writeStatus(bmp ? static_cast<int>(AnimSampleStatus::OK) : static_cast<int>(AnimSampleStatus::ERROR));
    return bmp;
}

extern "C" JNIEXPORT jobject JNICALL
Java_com_agallary_decode_HdrNativeDecoder_nativeAv1AnimDecode(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong handle,
    jbyteArray jPrimaryObu,
    jbyteArray jAlphaObu,
    jint primaries,
    jint transfer,
    jint matrix,
    jint colorRange,
    jint reqTargetW,
    jint reqTargetH,
    jobject configArgb8888,
    jobject csSrgb,
    jobject csDisplayP3
) {
    return av1AnimDecodeImpl(
        env, handle, jPrimaryObu, jAlphaObu,
        primaries, transfer, matrix, colorRange,
        reqTargetW, reqTargetH,
        configArgb8888, csSrgb, csDisplayP3, nullptr
    );
}

extern "C" JNIEXPORT jobject JNICALL
Java_com_agallary_decode_HdrNativeDecoder_nativeAv1AnimDecodeEx(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong handle,
    jbyteArray jPrimaryObu,
    jbyteArray jAlphaObu,
    jint primaries,
    jint transfer,
    jint matrix,
    jint colorRange,
    jint reqTargetW,
    jint reqTargetH,
    jobject configArgb8888,
    jobject csSrgb,
    jobject csDisplayP3,
    jintArray jOutStatus
) {
    return av1AnimDecodeImpl(
        env, handle, jPrimaryObu, jAlphaObu,
        primaries, transfer, matrix, colorRange,
        reqTargetW, reqTargetH,
        configArgb8888, csSrgb, csDisplayP3, jOutStatus
    );
}

extern "C" JNIEXPORT void JNICALL
Java_com_agallary_decode_HdrNativeDecoder_nativeAv1AnimClose(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong handle
) {
    if (handle == 0L) return;
    const Dav1dApi& api = getDav1dApi();
    auto* sess = reinterpret_cast<Av1AnimSession*>(handle);
    if (api.loaded && api.close) {
        if (sess->colorCtx) api.close(&sess->colorCtx);
        if (sess->alphaCtx) api.close(&sess->alphaCtx);
    }
    free(sess);
}

// ===========================================================================
// JNI: Multi-Threaded Native Grid AVIF Base Decoder from tile byte[][] (streaming FileChannel)
// ===========================================================================
extern "C" JNIEXPORT jobject JNICALL
Java_com_agallary_decode_HdrNativeDecoder_nativeDecodeAvifGridTiles(
    JNIEnv* env,
    jobject /*thiz*/,
    jobjectArray jTileObus,
    jobjectArray jAlphaObus,
    jint rows,
    jint cols,
    jint gridOutW,
    jint gridOutH,
    jint tileW,
    jint tileH,
    jint primaries,
    jint transfer,
    jint matrix,
    jint colorRange,
    jint reqTargetW,
    jint reqTargetH,
    jint rotDeg,
    jint mirrorAxis,
    jboolean useRgb565,
    jboolean preferP3,
    jobject configArgb8888,
    jobject configRgb565,
    jobject csSrgb,
    jobject csDisplayP3
) {
    const Dav1dApi& api = getDav1dApi();
    if (!api.loaded || !jTileObus || rows <= 0 || cols <= 0 || gridOutW <= 0 || gridOutH <= 0) return nullptr;
    const int totalTiles = rows * cols;
    if (env->GetArrayLength(jTileObus) < totalTiles) return nullptr;

    const int64_t t0 = monotonicNowMs();
    auto** tileArrs = static_cast<jbyteArray*>(calloc(static_cast<size_t>(totalTiles), sizeof(jbyteArray)));
    auto** tilePtrs = static_cast<const uint8_t**>(calloc(static_cast<size_t>(totalTiles), sizeof(uint8_t*)));
    auto* tileLens = static_cast<jint*>(calloc(static_cast<size_t>(totalTiles), sizeof(jint)));
    if (!tileArrs || !tilePtrs || !tileLens) {
        free(tileArrs); free(tilePtrs); free(tileLens);
        return nullptr;
    }

    const bool hasAlpha = (jAlphaObus != nullptr && env->GetArrayLength(jAlphaObus) >= totalTiles);
    jbyteArray* alphaArrs = hasAlpha ? static_cast<jbyteArray*>(calloc(static_cast<size_t>(totalTiles), sizeof(jbyteArray))) : nullptr;
    const uint8_t** alphaPtrs = hasAlpha ? static_cast<const uint8_t**>(calloc(static_cast<size_t>(totalTiles), sizeof(uint8_t*))) : nullptr;
    jint* alphaLens = hasAlpha ? static_cast<jint*>(calloc(static_cast<size_t>(totalTiles), sizeof(jint))) : nullptr;

    for (int i = 0; i < totalTiles; ++i) {
        auto* arr = static_cast<jbyteArray>(env->GetObjectArrayElement(jTileObus, i));
        if (arr) {
            tileArrs[i] = arr;
            tileLens[i] = env->GetArrayLength(arr);
            tilePtrs[i] = reinterpret_cast<const uint8_t*>(env->GetByteArrayElements(arr, nullptr));
        }
        if (hasAlpha && alphaArrs && alphaPtrs && alphaLens) {
            auto* aArr = static_cast<jbyteArray>(env->GetObjectArrayElement(jAlphaObus, i));
            if (aArr) {
                alphaArrs[i] = aArr;
                alphaLens[i] = env->GetArrayLength(aArr);
                alphaPtrs[i] = reinterpret_cast<const uint8_t*>(env->GetByteArrayElements(aArr, nullptr));
            }
        }
    }

    Av1SeqColorConfig seqColor;
    for (int i = 0; i < totalTiles; ++i) {
        if (tilePtrs[i] && tileLens[i] > 0) {
            parseAv1SeqColorConfig(tilePtrs[i], static_cast<size_t>(tileLens[i]), seqColor);
            break;
        }
    }

    int effPrimaries = 1, effTransfer = 13, effMatrix = 1;
    bool isFull = true;
    resolveAvifColorParams(
        primaries, transfer, matrix, colorRange, &seqColor, /*layout=*/1,
        effPrimaries, effTransfer, effMatrix, isFull
    );
    const bool isHdrTonemap = (effTransfer == 16 || effTransfer == 18);
    const bool useP3 = (useRgb565 != JNI_TRUE && csDisplayP3 != nullptr) &&
                       (isHdrTonemap ? (preferP3 == JNI_TRUE) : (effPrimaries == 12));

    const int rawOutW = (reqTargetW > 0 && reqTargetW < gridOutW) ? reqTargetW : gridOutW;
    const int rawOutH = (reqTargetH > 0 && reqTargetH < gridOutH) ? reqTargetH : gridOutH;
    const bool swapped = (rotDeg == 90 || rotDeg == 270);
    const int dispW = swapped ? rawOutH : rawOutW;
    const int dispH = swapped ? rawOutW : rawOutH;

    jobject bmp = createSdrBitmap(
        env, dispW, dispH, hasAlpha, useRgb565 == JNI_TRUE,
        configArgb8888, configRgb565, csSrgb, csDisplayP3, useP3
    );

    AndroidBitmapInfo bmpInfo;
    void* dstVoid = nullptr;
    bool ok = (bmp != nullptr &&
               AndroidBitmap_getInfo(env, bmp, &bmpInfo) == ANDROID_BITMAP_RESULT_SUCCESS &&
               AndroidBitmap_lockPixels(env, bmp, &dstVoid) == ANDROID_BITMAP_RESULT_SUCCESS &&
               dstVoid != nullptr);

    int decodedTiles = 0;
    if (ok) {
        agallary_hdr::FastHdrToSdrLut hdrLut;
        if (isHdrTonemap) {
            hdrLut.init(effPrimaries, effTransfer, useP3, 1000.0f);
        }

        GridDecodeCtx ctx{};
        ctx.api = &api;
        ctx.tileLengths = tileLens;
        ctx.alphaLengths = alphaLens;
        ctx.tilePtrs = tilePtrs;
        ctx.alphaPtrs = alphaPtrs;
        ctx.rows = rows;
        ctx.cols = cols;
        ctx.totalTiles = totalTiles;
        ctx.gridOutW = gridOutW;
        ctx.gridOutH = gridOutH;
        ctx.tileW = tileW;
        ctx.tileH = tileH;
        ctx.rawOutW = rawOutW;
        ctx.rawOutH = rawOutH;
        ctx.dispW = dispW;
        ctx.dispH = dispH;
        ctx.rotDeg = rotDeg;
        ctx.mirrorAxis = mirrorAxis;
        ctx.hasAlpha = hasAlpha;
        ctx.outputF16 = false;
        ctx.outIs565 = (bmpInfo.format == ANDROID_BITMAP_FORMAT_RGB_565);
        ctx.isHdrTonemap = isHdrTonemap;
        ctx.effPrimaries = effPrimaries;
        ctx.effTransfer = effTransfer;
        ctx.effMatrix = effMatrix;
        ctx.isFull = isFull;
        ctx.hdrLut = isHdrTonemap ? &hdrLut : nullptr;
        ctx.dstBytes = static_cast<uint8_t*>(dstVoid);
        ctx.dstStride = bmpInfo.stride;
        ctx.nextTile.store(0);
        ctx.decodedCount.store(0);
        ctx.detectedBpc.store(0);
        ctx.detectedLayout.store(1);

        int workers = hardwareCoresCapped(8);
        if (workers > totalTiles) workers = totalTiles;
        if (workers <= 1) {
            gridDecodeWorker(&ctx);
        } else {
            pthread_t tids[8];
            int spawned = 0;
            for (int w = 0; w < workers - 1; ++w) {
                if (pthread_create(&tids[spawned], nullptr, gridDecodeWorker, &ctx) == 0) {
                    ++spawned;
                }
            }
            gridDecodeWorker(&ctx);
            for (int i = 0; i < spawned; ++i) {
                pthread_join(tids[i], nullptr);
            }
        }
        AndroidBitmap_unlockPixels(env, bmp);
        decodedTiles = ctx.decodedCount.load();
        LOGI("[Perf] AVIF-GRID-TILES %dx%d (%dx%d=%d) -> %dx%d ok=%d/%d took=%lldms workers=%d",
             gridOutW, gridOutH, rows, cols, totalTiles, dispW, dispH,
             decodedTiles, totalTiles, static_cast<long long>(monotonicNowMs() - t0), workers);
    }

    for (int i = 0; i < totalTiles; ++i) {
        if (tileArrs[i]) {
            if (tilePtrs[i]) {
                env->ReleaseByteArrayElements(tileArrs[i], reinterpret_cast<jbyte*>(const_cast<uint8_t*>(tilePtrs[i])), JNI_ABORT);
            }
            env->DeleteLocalRef(tileArrs[i]);
        }
        if (alphaArrs && alphaArrs[i]) {
            if (alphaPtrs && alphaPtrs[i]) {
                env->ReleaseByteArrayElements(alphaArrs[i], reinterpret_cast<jbyte*>(const_cast<uint8_t*>(alphaPtrs[i])), JNI_ABORT);
            }
            env->DeleteLocalRef(alphaArrs[i]);
        }
    }
    free(tileArrs); free(tilePtrs); free(tileLens);
    free(alphaArrs); free(alphaPtrs); free(alphaLens);
    return (ok && decodedTiles > 0) ? bmp : nullptr;
}

// ===========================================================================
// JNI: Zero-swizzle direct memcpy from glReadPixels RGBA ByteBuffer -> ARGB_8888 Bitmap
// ===========================================================================
extern "C" JNIEXPORT jboolean JNICALL
Java_com_agallary_decode_HdrNativeDecoder_nativeCopyRgbaBandToBitmap(
    JNIEnv* env,
    jobject /*thiz*/,
    jobject jSrcBuf,
    jobject jDstBmp,
    jint dstY,
    jint rows
) {
    if (!jSrcBuf || !jDstBmp || dstY < 0 || rows <= 0) return JNI_FALSE;
    auto* src = static_cast<const uint8_t*>(env->GetDirectBufferAddress(jSrcBuf));
    const jlong srcCap = env->GetDirectBufferCapacity(jSrcBuf);
    if (!src || srcCap <= 0) return JNI_FALSE;

    AndroidBitmapInfo info;
    void* dstVoid = nullptr;
    if (AndroidBitmap_getInfo(env, jDstBmp, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
        static_cast<uint32_t>(dstY + rows) > info.height) {
        return JNI_FALSE;
    }
    const size_t rowBytes = static_cast<size_t>(info.width) * 4u;
    if (static_cast<size_t>(srcCap) < rowBytes * static_cast<size_t>(rows)) {
        return JNI_FALSE;
    }
    if (AndroidBitmap_lockPixels(env, jDstBmp, &dstVoid) != ANDROID_BITMAP_RESULT_SUCCESS || !dstVoid) {
        return JNI_FALSE;
    }

    auto* dst = static_cast<uint8_t*>(dstVoid) + static_cast<size_t>(dstY) * info.stride;
    if (info.stride == rowBytes) {
        memcpy(dst, src, rowBytes * static_cast<size_t>(rows));
    } else {
        for (int r = 0; r < rows; ++r) {
            memcpy(dst + static_cast<size_t>(r) * info.stride, src + static_cast<size_t>(r) * rowBytes, rowBytes);
        }
    }
    AndroidBitmap_unlockPixels(env, jDstBmp);
    return JNI_TRUE;
}
