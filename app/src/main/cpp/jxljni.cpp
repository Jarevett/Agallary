#include <android/bitmap.h>
#include <android/log.h>
#include <jni.h>
#include <jxl/cms.h>
#include <jxl/codestream_header.h>
#include <jxl/color_encoding.h>
#include <jxl/decode.h>
#include <jxl/resizable_parallel_runner.h>
#include <math.h>
#include <stddef.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <vector>
#include "hdr_tonemap.h"

#define LOG_TAG "AgallaryJxlJni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

namespace {

inline float clampf(float v, float lo, float hi) {
    return v < lo ? lo : (v > hi ? hi : v);
}

inline uint8_t floatToU8(float v) {
    if (v <= 0.0f) return 0;
    if (v >= 1.0f) return 255;
    return static_cast<uint8_t>(v * 255.0f + 0.5f);
}

inline float srgbOetf(float lin) {
    if (lin <= 0.0f) return 0.0f;
    if (lin >= 1.0f) return 1.0f;
    if (lin <= 0.0031308f) return lin * 12.92f;
    return 1.055f * powf(lin, 1.0f / 2.4f) - 0.055f;
}

inline uint16_t floatToHalf(float f) {
    if (!(f == f)) return 0;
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
    return static_cast<float>(pow((PQ_C1 + PQ_C2 * y) / (1.0 + PQ_C3 * y), PQ_M2));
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

inline void convertHdrRgb(
    float r, float g, float b,
    int srcPrimaries, int srcTransfer, int targetMode,
    float& outR, float& outG, float& outB
) {
    const bool srcPq = (srcTransfer == JXL_TRANSFER_FUNCTION_PQ);
    const bool srcHlg = (srcTransfer == JXL_TRANSFER_FUNCTION_HLG);

    if (srcPrimaries == JXL_PRIMARIES_2100 &&
        ((srcPq && targetMode == 1) || (srcHlg && targetMode == 2))) {
        outR = clampf(r, 0.0f, 1.0f);
        outG = clampf(g, 0.0f, 1.0f);
        outB = clampf(b, 0.0f, 1.0f);
        return;
    }

    float lr = srcPq ? pqEotf(r) : (srcHlg ? hlgInvOetf(r) : r);
    float lg = srcPq ? pqEotf(g) : (srcHlg ? hlgInvOetf(g) : g);
    float lb = srcPq ? pqEotf(b) : (srcHlg ? hlgInvOetf(b) : b);

    if (targetMode == 1 || targetMode == 2) {
        float br = lr, bg = lg, bb = lb;
        if (srcPrimaries == JXL_PRIMARIES_P3) {
            p3ToBt2020(lr, lg, lb, br, bg, bb);
        } else if (srcPrimaries == JXL_PRIMARIES_SRGB) {
            srgbToBt2020(lr, lg, lb, br, bg, bb);
        }
        if (targetMode == 1) {
            float scale = srcHlg ? 0.1f : 1.0f;
            outR = pqOetf(br * scale);
            outG = pqOetf(bg * scale);
            outB = pqOetf(bb * scale);
        } else {
            float scale = srcPq ? 10.0f : 1.0f;
            outR = hlgOetf(br * scale);
            outG = hlgOetf(bg * scale);
            outB = hlgOetf(bb * scale);
        }
    } else {
        float nitScale = srcPq ? (10000.0f / 203.0f) : (srcHlg ? (1000.0f / 203.0f) : 1.0f);
        lr *= nitScale;
        lg *= nitScale;
        lb *= nitScale;
        if (srcPrimaries == JXL_PRIMARIES_2100) {
            bt2020ToSrgb(lr, lg, lb, outR, outG, outB);
        } else if (srcPrimaries == JXL_PRIMARIES_P3) {
            p3ToSrgb(lr, lg, lb, outR, outG, outB);
        } else {
            outR = lr; outG = lg; outB = lb;
        }
    }
}

jobject createBitmapWithCs(
    JNIEnv* env, int w, int h, bool hasAlpha, jobject config, jobject colorSpace
) {
    jclass bmpCls = env->FindClass("android/graphics/Bitmap");
    if (!bmpCls) return nullptr;
    jobject bmp = nullptr;
    if (colorSpace) {
        jmethodID mid = env->GetStaticMethodID(
            bmpCls, "createBitmap",
            "(IILandroid/graphics/Bitmap$Config;ZLandroid/graphics/ColorSpace;)Landroid/graphics/Bitmap;"
        );
        if (mid) {
            bmp = env->CallStaticObjectMethod(
                bmpCls, mid, w, h, config, hasAlpha ? JNI_TRUE : JNI_FALSE, colorSpace
            );
        }
    } else {
        jmethodID mid = env->GetStaticMethodID(
            bmpCls, "createBitmap",
            "(IILandroid/graphics/Bitmap$Config;)Landroid/graphics/Bitmap;"
        );
        if (mid) {
            bmp = env->CallStaticObjectMethod(bmpCls, mid, w, h, config);
        }
    }
    env->DeleteLocalRef(bmpCls);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return nullptr;
    }
    return bmp;
}

jobject rgba8ToBitmap(
    JNIEnv* env,
    const uint8_t* rgba,
    int srcW, int srcH,
    int reqTargetW, int reqTargetH,
    bool hasAlpha,
    bool alreadyPremul,
    jobject configArgb8888,
    jobject colorSpace
) {
    int outW = (reqTargetW > 0 && reqTargetW < srcW) ? reqTargetW : srcW;
    int outH = (reqTargetH > 0 && reqTargetH < srcH) ? reqTargetH : srcH;
    jobject bmp = createBitmapWithCs(env, outW, outH, hasAlpha, configArgb8888, colorSpace);
    if (!bmp) return nullptr;

    AndroidBitmapInfo bmpInfo;
    void* dstVoid = nullptr;
    if (AndroidBitmap_getInfo(env, bmp, &bmpInfo) != ANDROID_BITMAP_RESULT_SUCCESS ||
        AndroidBitmap_lockPixels(env, bmp, &dstVoid) != ANDROID_BITMAP_RESULT_SUCCESS ||
        !dstVoid) {
        return nullptr;
    }

    uint8_t* dstBytes = static_cast<uint8_t*>(dstVoid);
    const bool needPremul = hasAlpha && !alreadyPremul;

    for (int dy = 0; dy < outH; ++dy) {
        const int sy = (outH == srcH) ? dy : static_cast<int>((static_cast<int64_t>(dy) * srcH) / outH);
        const uint8_t* srcRow = rgba + static_cast<size_t>(sy) * static_cast<size_t>(srcW) * 4u;
        uint8_t* dstRow = dstBytes + static_cast<size_t>(dy) * bmpInfo.stride;
        if (outW == srcW && !needPremul && hasAlpha) {
            memcpy(dstRow, srcRow, static_cast<size_t>(srcW) * 4u);
        } else {
            for (int dx = 0; dx < outW; ++dx) {
                const int sx = (outW == srcW) ? dx : static_cast<int>((static_cast<int64_t>(dx) * srcW) / outW);
                const uint8_t* p = srcRow + static_cast<size_t>(sx) * 4u;
                uint8_t r = p[0], g = p[1], b = p[2], a = hasAlpha ? p[3] : 255;
                if (needPremul && a < 255) {
                    r = static_cast<uint8_t>((static_cast<uint32_t>(r) * a + 127u) / 255u);
                    g = static_cast<uint8_t>((static_cast<uint32_t>(g) * a + 127u) / 255u);
                    b = static_cast<uint8_t>((static_cast<uint32_t>(b) * a + 127u) / 255u);
                }
                dstRow[dx * 4 + 0] = r;
                dstRow[dx * 4 + 1] = g;
                dstRow[dx * 4 + 2] = b;
                dstRow[dx * 4 + 3] = a;
            }
        }
    }

    AndroidBitmap_unlockPixels(env, bmp);
    return bmp;
}

struct JxlAnimSession {
    std::vector<uint8_t> data;
    JxlDecoder* dec = nullptr;
    void* runner = nullptr;
    int width = 0;
    int height = 0;
    int loopsCount = 0;
    bool hasAlpha = false;
    bool alreadyPremul = false;
    std::vector<int> durationsMs;
    int lastDecodedIdx = -1;
    std::vector<uint8_t> frameBuf;

    ~JxlAnimSession() {
        if (dec) JxlDecoderDestroy(dec);
        if (runner) JxlResizableParallelRunnerDestroy(runner);
    }

    bool rewindAndPrepare() {
        if (!dec) return false;
        JxlDecoderRewind(dec);
        if (runner) {
            JxlDecoderSetParallelRunner(dec, JxlResizableParallelRunner, runner);
        }
        const JxlCmsInterface* cms = JxlGetDefaultCms();
        if (cms) JxlDecoderSetCms(dec, *cms);
        if (JxlDecoderSubscribeEvents(
                dec, JXL_DEC_BASIC_INFO | JXL_DEC_COLOR_ENCODING | JXL_DEC_FRAME | JXL_DEC_FULL_IMAGE
            ) != JXL_DEC_SUCCESS) {
            return false;
        }
        if (JxlDecoderSetInput(dec, data.data(), data.size()) != JXL_DEC_SUCCESS) {
            return false;
        }
        JxlDecoderCloseInput(dec);
        lastDecodedIdx = -1;
        return true;
    }
};

inline void setSrgbEncoding(JxlColorEncoding* enc) {
    memset(enc, 0, sizeof(*enc));
    enc->color_space = JXL_COLOR_SPACE_RGB;
    enc->white_point = JXL_WHITE_POINT_D65;
    enc->primaries = JXL_PRIMARIES_SRGB;
    enc->transfer_function = JXL_TRANSFER_FUNCTION_SRGB;
    enc->rendering_intent = JXL_RENDERING_INTENT_RELATIVE;
}

} // namespace

// ===========================================================================
// JNI: Fast header-only probe
// ===========================================================================
extern "C" JNIEXPORT jintArray JNICALL
Java_com_agallary_decode_JxlNativeDecoder_nativeGetInfo(
    JNIEnv* env, jobject /*thiz*/, jbyteArray jBytes
) {
    if (!jBytes) return nullptr;
    const jsize len = env->GetArrayLength(jBytes);
    if (len <= 0) return nullptr;
    jbyte* raw = env->GetByteArrayElements(jBytes, nullptr);
    if (!raw) return nullptr;

    JxlDecoder* dec = JxlDecoderCreate(nullptr);
    if (!dec) {
        env->ReleaseByteArrayElements(jBytes, raw, JNI_ABORT);
        return nullptr;
    }
    JxlBasicInfo info;
    memset(&info, 0, sizeof(info));
    bool ok = false;
    if (JxlDecoderSubscribeEvents(dec, JXL_DEC_BASIC_INFO) == JXL_DEC_SUCCESS &&
        JxlDecoderSetInput(dec, reinterpret_cast<const uint8_t*>(raw), static_cast<size_t>(len)) == JXL_DEC_SUCCESS) {
        JxlDecoderCloseInput(dec);
        JxlDecoderStatus st = JxlDecoderProcessInput(dec);
        if (st == JXL_DEC_BASIC_INFO && JxlDecoderGetBasicInfo(dec, &info) == JXL_DEC_SUCCESS) {
            ok = (info.xsize > 0 && info.ysize > 0);
        }
    }
    JxlDecoderDestroy(dec);
    env->ReleaseByteArrayElements(jBytes, raw, JNI_ABORT);
    if (!ok) return nullptr;

    jintArray out = env->NewIntArray(5);
    if (!out) return nullptr;
    jint arr[5] = {
        static_cast<jint>(info.xsize),
        static_cast<jint>(info.ysize),
        info.have_animation ? 1 : 0,
        static_cast<jint>(info.bits_per_sample),
        static_cast<jint>(info.animation.num_loops)
    };
    env->SetIntArrayRegion(out, 0, 5, arr);
    return out;
}

// ===========================================================================
// JNI: Unified Still JXL Decode (True HDR RGBA_F16 + Display-P3/sRGB/ICC ARGB_8888)
// ===========================================================================
extern "C" JNIEXPORT jobject JNICALL
Java_com_agallary_decode_JxlNativeDecoder_nativeDecodeJxl(
    JNIEnv* env,
    jobject /*thiz*/,
    jbyteArray jBytes,
    jint reqTargetW,
    jint reqTargetH,
    jboolean wantHdr,
    jboolean preferP3,
    jobject configArgb8888,
    jobject configF16,
    jobject csSrgb,
    jobject csDisplayP3,
    jobject csBt2020Pq,
    jobject csBt2020Hlg,
    jobject csLinearExtSrgb,
    jintArray jOutInfo
) {
    if (!jBytes) return nullptr;
    const jsize len = env->GetArrayLength(jBytes);
    if (len <= 0) return nullptr;
    jbyte* raw = env->GetByteArrayElements(jBytes, nullptr);
    if (!raw) return nullptr;

    JxlDecoder* dec = JxlDecoderCreate(nullptr);
    void* runner = JxlResizableParallelRunnerCreate(nullptr);
    auto cleanup = [&]() {
        if (dec) JxlDecoderDestroy(dec);
        if (runner) JxlResizableParallelRunnerDestroy(runner);
        env->ReleaseByteArrayElements(jBytes, raw, JNI_ABORT);
    };

    if (!dec) {
        cleanup();
        return nullptr;
    }
    if (runner) {
        JxlDecoderSetParallelRunner(dec, JxlResizableParallelRunner, runner);
    }
    const JxlCmsInterface* cms = JxlGetDefaultCms();
    if (cms) {
        JxlDecoderSetCms(dec, *cms);
    }

    if (JxlDecoderSubscribeEvents(
            dec, JXL_DEC_BASIC_INFO | JXL_DEC_COLOR_ENCODING | JXL_DEC_FULL_IMAGE
        ) != JXL_DEC_SUCCESS ||
        JxlDecoderSetInput(dec, reinterpret_cast<const uint8_t*>(raw), static_cast<size_t>(len)) != JXL_DEC_SUCCESS) {
        cleanup();
        return nullptr;
    }
    JxlDecoderCloseInput(dec);

    JxlBasicInfo info;
    memset(&info, 0, sizeof(info));
    bool gotInfo = false;

    bool isHdrColor = false;
    bool useDisplayP3 = false;
    bool useFloatBuf = false;
    int srcPrimaries = JXL_PRIMARIES_SRGB;
    int srcTransfer = JXL_TRANSFER_FUNCTION_SRGB;

    std::vector<float> rgbaFloat;
    std::vector<uint8_t> rgba8;
    bool decodedFull = false;

    while (true) {
        JxlDecoderStatus st = JxlDecoderProcessInput(dec);
        if (st == JXL_DEC_ERROR || st == JXL_DEC_NEED_MORE_INPUT) {
            cleanup();
            return nullptr;
        } else if (st == JXL_DEC_BASIC_INFO) {
            if (JxlDecoderGetBasicInfo(dec, &info) != JXL_DEC_SUCCESS ||
                info.xsize == 0 || info.ysize == 0 ||
                static_cast<uint64_t>(info.xsize) * static_cast<uint64_t>(info.ysize) > 64ULL * 1024ULL * 1024ULL) {
                cleanup();
                return nullptr;
            }
            gotInfo = true;
            if (runner) {
                uint32_t t = JxlResizableParallelRunnerSuggestThreads(info.xsize, info.ysize);
                if (t > 4) t = 4;
                if (t < 1) t = 1;
                JxlResizableParallelRunnerSetThreads(runner, t);
            }
        } else if (st == JXL_DEC_COLOR_ENCODING) {
            JxlColorEncoding dataEnc, origEnc;
            memset(&dataEnc, 0, sizeof(dataEnc));
            memset(&origEnc, 0, sizeof(origEnc));
            bool hasData = (JxlDecoderGetColorAsEncodedProfile(
                dec, JXL_COLOR_PROFILE_TARGET_DATA, &dataEnc) == JXL_DEC_SUCCESS);
            bool hasOrig = (JxlDecoderGetColorAsEncodedProfile(
                dec, JXL_COLOR_PROFILE_TARGET_ORIGINAL, &origEnc) == JXL_DEC_SUCCESS);

            auto isPqOrHlg = [](JxlTransferFunction tf) {
                return tf == JXL_TRANSFER_FUNCTION_PQ || tf == JXL_TRANSFER_FUNCTION_HLG;
            };

            if (hasData && dataEnc.color_space == JXL_COLOR_SPACE_RGB && isPqOrHlg(dataEnc.transfer_function)) {
                isHdrColor = true;
                srcPrimaries = dataEnc.primaries;
                srcTransfer = dataEnc.transfer_function;
            } else if (hasOrig && origEnc.color_space == JXL_COLOR_SPACE_RGB && isPqOrHlg(origEnc.transfer_function)) {
                JxlColorEncoding desired;
                memset(&desired, 0, sizeof(desired));
                desired.color_space = JXL_COLOR_SPACE_RGB;
                desired.white_point = JXL_WHITE_POINT_D65;
                desired.primaries = JXL_PRIMARIES_2100;
                desired.transfer_function = origEnc.transfer_function;
                desired.rendering_intent = JXL_RENDERING_INTENT_RELATIVE;
                if (JxlDecoderSetOutputColorProfile(dec, &desired, nullptr, 0) == JXL_DEC_SUCCESS) {
                    isHdrColor = true;
                    srcPrimaries = JXL_PRIMARIES_2100;
                    srcTransfer = origEnc.transfer_function;
                } else if (hasData && dataEnc.color_space == JXL_COLOR_SPACE_RGB &&
                           dataEnc.transfer_function == JXL_TRANSFER_FUNCTION_LINEAR) {
                    isHdrColor = true;
                    srcPrimaries = dataEnc.primaries;
                    srcTransfer = dataEnc.transfer_function;
                }
            } else if (hasData && dataEnc.color_space == JXL_COLOR_SPACE_RGB &&
                       dataEnc.transfer_function == JXL_TRANSFER_FUNCTION_LINEAR &&
                       (wantHdr == JNI_TRUE || info.exponent_bits_per_sample > 0 || info.intensity_target > 255.0f)) {
                isHdrColor = true;
                srcPrimaries = dataEnc.primaries;
                srcTransfer = dataEnc.transfer_function;
            }

            if (isHdrColor) {
                // Float output preserves full dynamic range (either for RGBA_F16 HDR or clean SDR tonemapping)
                useFloatBuf = true;
            } else {
                // SDR / Wide-gamut path: preserve Display-P3 natively if source is P3; otherwise convert to sRGB via skcms
                JxlColorEncoding targetEnc;
                memset(&targetEnc, 0, sizeof(targetEnc));
                if (csDisplayP3 &&
                    ((hasOrig && origEnc.color_space == JXL_COLOR_SPACE_RGB && origEnc.primaries == JXL_PRIMARIES_P3) ||
                     (hasData && dataEnc.color_space == JXL_COLOR_SPACE_RGB && dataEnc.primaries == JXL_PRIMARIES_P3))) {
                    targetEnc.color_space = JXL_COLOR_SPACE_RGB;
                    targetEnc.white_point = JXL_WHITE_POINT_D65;
                    targetEnc.primaries = JXL_PRIMARIES_P3;
                    targetEnc.transfer_function = JXL_TRANSFER_FUNCTION_SRGB;
                    targetEnc.rendering_intent = JXL_RENDERING_INTENT_RELATIVE;
                    if (JxlDecoderSetOutputColorProfile(dec, &targetEnc, nullptr, 0) == JXL_DEC_SUCCESS) {
                        useDisplayP3 = true;
                        srcPrimaries = JXL_PRIMARIES_P3;
                        srcTransfer = JXL_TRANSFER_FUNCTION_SRGB;
                    }
                }
                if (!useDisplayP3) {
                    setSrgbEncoding(&targetEnc);
                    JxlDecoderSetOutputColorProfile(dec, &targetEnc, nullptr, 0);
                    srcPrimaries = JXL_PRIMARIES_SRGB;
                    srcTransfer = JXL_TRANSFER_FUNCTION_SRGB;
                }
                useFloatBuf = false;
            }
        } else if (st == JXL_DEC_NEED_IMAGE_OUT_BUFFER) {
            if (!gotInfo) {
                cleanup();
                return nullptr;
            }
            JxlPixelFormat fmt = {
                4,
                useFloatBuf ? JXL_TYPE_FLOAT : JXL_TYPE_UINT8,
                JXL_NATIVE_ENDIAN,
                0
            };
            size_t bufSize = 0;
            if (JxlDecoderImageOutBufferSize(dec, &fmt, &bufSize) != JXL_DEC_SUCCESS) {
                cleanup();
                return nullptr;
            }
            if (useFloatBuf) {
                size_t minBytes = static_cast<size_t>(info.xsize) * static_cast<size_t>(info.ysize) * 4u * sizeof(float);
                size_t need = bufSize > minBytes ? bufSize : minBytes;
                rgbaFloat.resize((need + sizeof(float) - 1) / sizeof(float));
                if (JxlDecoderSetImageOutBuffer(dec, &fmt, rgbaFloat.data(), need) != JXL_DEC_SUCCESS) {
                    cleanup();
                    return nullptr;
                }
            } else {
                size_t minBytes = static_cast<size_t>(info.xsize) * static_cast<size_t>(info.ysize) * 4u;
                size_t need = bufSize > minBytes ? bufSize : minBytes;
                rgba8.resize(need);
                if (JxlDecoderSetImageOutBuffer(dec, &fmt, rgba8.data(), need) != JXL_DEC_SUCCESS) {
                    cleanup();
                    return nullptr;
                }
            }
        } else if (st == JXL_DEC_FULL_IMAGE) {
            decodedFull = true;
            break;
        } else if (st == JXL_DEC_SUCCESS) {
            break;
        }
    }

    cleanup();
    if (!decodedFull || !gotInfo) return nullptr;

    const int srcW = static_cast<int>(info.xsize);
    const int srcH = static_cast<int>(info.ysize);
    const bool hasAlpha = (info.alpha_bits > 0);
    const bool alreadyPremul = (info.alpha_premultiplied != 0);

    // Path 1: SDR uint8 output
    if (!useFloatBuf) {
        jobject bmp = rgba8ToBitmap(
            env, rgba8.data(), srcW, srcH, reqTargetW, reqTargetH,
            hasAlpha, alreadyPremul, configArgb8888, useDisplayP3 ? csDisplayP3 : csSrgb
        );
        if (bmp && jOutInfo && env->GetArrayLength(jOutInfo) >= 7) {
            jint arr[7] = {
                srcW, srcH, 0, static_cast<jint>(info.bits_per_sample),
                srcPrimaries, srcTransfer, 0
            };
            env->SetIntArrayRegion(jOutInfo, 0, 7, arr);
        }
        return bmp;
    }

    // Path 2: Float output (either true HDR RGBA_F16, or BT.2390 SDR tonemap if wantHdr == false or linear SDR)
    float linearScale = 1.0f;
    bool linearExceedsSdr = false;
    bool actualHdr = (wantHdr == JNI_TRUE);
    if (srcTransfer == JXL_TRANSFER_FUNCTION_LINEAR) {
        float maxRgb = 0.0f;
        const size_t pxCount = static_cast<size_t>(srcW) * static_cast<size_t>(srcH);
        const size_t step = (pxCount / 4096) > 1 ? (pxCount / 4096) : 1;
        for (size_t i = 0; i < pxCount; i += step) {
            const float* p = &rgbaFloat[i * 4];
            if (p[0] > maxRgb) maxRgb = p[0];
            if (p[1] > maxRgb) maxRgb = p[1];
            if (p[2] > maxRgb) maxRgb = p[2];
        }
        if (info.intensity_target > 255.0f) {
            linearScale = info.intensity_target / 203.0f;
        }
        linearExceedsSdr = (maxRgb * linearScale > 1.05f);
        if (!linearExceedsSdr) {
            actualHdr = false;
        }
    }

    int outW = (reqTargetW > 0 && reqTargetW < srcW) ? reqTargetW : srcW;
    int outH = (reqTargetH > 0 && reqTargetH < srcH) ? reqTargetH : srcH;

    if (!actualHdr) {
        // Tonemap HDR/Linear float -> crisp Display-P3 or sRGB ARGB_8888 via ITU-R BT.2390
        const bool targetP3 = (preferP3 == JNI_TRUE && csDisplayP3 != nullptr);
        jobject bmp = createBitmapWithCs(env, outW, outH, hasAlpha, configArgb8888, targetP3 ? csDisplayP3 : csSrgb);
        if (!bmp) return nullptr;
        AndroidBitmapInfo bmpInfo;
        void* dstVoid = nullptr;
        if (AndroidBitmap_getInfo(env, bmp, &bmpInfo) != ANDROID_BITMAP_RESULT_SUCCESS ||
            AndroidBitmap_lockPixels(env, bmp, &dstVoid) != ANDROID_BITMAP_RESULT_SUCCESS ||
            !dstVoid) {
            return nullptr;
        }
        const int cicpPrim = (srcPrimaries == JXL_PRIMARIES_2100) ? 9
                           : (srcPrimaries == JXL_PRIMARIES_P3 ? 12 : 1);
        const bool isPq = (srcTransfer == JXL_TRANSFER_FUNCTION_PQ);
        const bool isHlg = (srcTransfer == JXL_TRANSFER_FUNCTION_HLG);
        agallary_hdr::FastHdrToSdrLut fastLut;
        if (isPq || isHlg) {
            fastLut.init(cicpPrim, isPq ? 16 : 18, targetP3, 1000.0f);
        } else if (linearExceedsSdr) {
            const float peakNits = (info.intensity_target > 400.0f) ? info.intensity_target : 1000.0f;
            fastLut.init(cicpPrim, 0, targetP3, peakNits);
        }
        const uint8_t* oetfU8 = agallary_hdr::srgbOetfU8Lut();
        uint8_t* dstBytes = static_cast<uint8_t*>(dstVoid);
        for (int dy = 0; dy < outH; ++dy) {
            const int sy = (outH == srcH) ? dy : static_cast<int>((static_cast<int64_t>(dy) * srcH) / outH);
            const float* srcRow = &rgbaFloat[static_cast<size_t>(sy) * static_cast<size_t>(srcW) * 4u];
            uint8_t* dstRow = dstBytes + static_cast<size_t>(dy) * bmpInfo.stride;
            for (int dx = 0; dx < outW; ++dx) {
                const int sx = (outW == srcW) ? dx : static_cast<int>((static_cast<int64_t>(dx) * srcW) / outW);
                const float* px = &srcRow[static_cast<size_t>(sx) * 4u];
                float r = px[0], g = px[1], b = px[2];
                float a = hasAlpha ? clampf(px[3], 0.0f, 1.0f) : 1.0f;
                if (hasAlpha && alreadyPremul && a > 1e-6f && a < 1.0f) {
                    float invA = 1.0f / a;
                    r *= invA; g *= invA; b *= invA;
                }
                uint8_t r8, g8, b8;
                if (isPq || isHlg) {
                    fastLut.mapSignalToU8(r, g, b, r8, g8, b8);
                } else if (linearExceedsSdr) {
                    fastLut.mapLinearToU8(r * linearScale, g * linearScale, b * linearScale, r8, g8, b8);
                } else {
                    float sr = r * linearScale, sg = g * linearScale, sb = b * linearScale;
                    if (targetP3) {
                        if (cicpPrim == 9) agallary_hdr::bt2020ToP3(sr, sg, sb, sr, sg, sb);
                        else if (cicpPrim != 12) agallary_hdr::srgbToP3(sr, sg, sb, sr, sg, sb);
                    } else {
                        if (cicpPrim == 9) agallary_hdr::bt2020ToSrgb(sr, sg, sb, sr, sg, sb);
                        else if (cicpPrim == 12) agallary_hdr::p3ToSrgb(sr, sg, sb, sr, sg, sb);
                    }
                    r8 = oetfU8[static_cast<int>(clampf(sr, 0.0f, 1.0f) * 4095.0f + 0.5f)];
                    g8 = oetfU8[static_cast<int>(clampf(sg, 0.0f, 1.0f) * 4095.0f + 0.5f)];
                    b8 = oetfU8[static_cast<int>(clampf(sb, 0.0f, 1.0f) * 4095.0f + 0.5f)];
                }
                uint8_t a8 = floatToU8(a);
                if (hasAlpha && a8 < 255) {
                    r8 = static_cast<uint8_t>((static_cast<uint32_t>(r8) * a8 + 127u) / 255u);
                    g8 = static_cast<uint8_t>((static_cast<uint32_t>(g8) * a8 + 127u) / 255u);
                    b8 = static_cast<uint8_t>((static_cast<uint32_t>(b8) * a8 + 127u) / 255u);
                }
                dstRow[dx * 4 + 0] = r8;
                dstRow[dx * 4 + 1] = g8;
                dstRow[dx * 4 + 2] = b8;
                dstRow[dx * 4 + 3] = a8;
            }
        }
        AndroidBitmap_unlockPixels(env, bmp);
        if (jOutInfo && env->GetArrayLength(jOutInfo) >= 7) {
            jint arr[7] = {
                srcW, srcH, 0, static_cast<jint>(info.bits_per_sample),
                srcPrimaries, srcTransfer, 0
            };
            env->SetIntArrayRegion(jOutInfo, 0, 7, arr);
        }
        return bmp;
    }

    // True HDR RGBA_F16 output (un-tonemapped BT2020_PQ / BT2020_HLG / LINEAR_EXTENDED_SRGB)
    int targetMode = 3;
    jobject targetCs = csLinearExtSrgb;
    if (srcTransfer == JXL_TRANSFER_FUNCTION_PQ && csBt2020Pq != nullptr) {
        targetMode = 1;
        targetCs = csBt2020Pq;
    } else if (srcTransfer == JXL_TRANSFER_FUNCTION_HLG && csBt2020Hlg != nullptr) {
        targetMode = 2;
        targetCs = csBt2020Hlg;
    }

    jobject bmp = createBitmapWithCs(env, outW, outH, hasAlpha, configF16, targetCs);
    if (!bmp) return nullptr;

    AndroidBitmapInfo bmpInfo;
    void* dstVoid = nullptr;
    if (AndroidBitmap_getInfo(env, bmp, &bmpInfo) != ANDROID_BITMAP_RESULT_SUCCESS ||
        AndroidBitmap_lockPixels(env, bmp, &dstVoid) != ANDROID_BITMAP_RESULT_SUCCESS ||
        !dstVoid) {
        return nullptr;
    }

    const uint16_t halfOne = floatToHalf(1.0f);
    uint8_t* dstBytes = static_cast<uint8_t*>(dstVoid);

    for (int dy = 0; dy < outH; ++dy) {
        const int sy = (outH == srcH) ? dy : static_cast<int>((static_cast<int64_t>(dy) * srcH) / outH);
        const float* srcRow = &rgbaFloat[static_cast<size_t>(sy) * static_cast<size_t>(srcW) * 4u];
        uint16_t* dstRow = reinterpret_cast<uint16_t*>(dstBytes + static_cast<size_t>(dy) * bmpInfo.stride);
        for (int dx = 0; dx < outW; ++dx) {
            const int sx = (outW == srcW) ? dx : static_cast<int>((static_cast<int64_t>(dx) * srcW) / outW);
            const float* px = &srcRow[static_cast<size_t>(sx) * 4u];
            float r = px[0], g = px[1], b = px[2];
            float a = hasAlpha ? clampf(px[3], 0.0f, 1.0f) : 1.0f;
            if (hasAlpha && alreadyPremul && a > 1e-6f && a < 1.0f) {
                float invA = 1.0f / a;
                r *= invA; g *= invA; b *= invA;
            }
            float or_, og, ob;
            if (srcTransfer == JXL_TRANSFER_FUNCTION_LINEAR) {
                float lr = r * linearScale;
                float lg = g * linearScale;
                float lb = b * linearScale;
                if (srcPrimaries == JXL_PRIMARIES_2100) {
                    bt2020ToSrgb(lr, lg, lb, or_, og, ob);
                } else if (srcPrimaries == JXL_PRIMARIES_P3) {
                    p3ToSrgb(lr, lg, lb, or_, og, ob);
                } else {
                    or_ = lr; og = lg; ob = lb;
                }
            } else {
                convertHdrRgb(r, g, b, srcPrimaries, srcTransfer, targetMode, or_, og, ob);
            }
            uint16_t ha = halfOne;
            if (hasAlpha) {
                or_ *= a; og *= a; ob *= a;
                ha = floatToHalf(a);
            }
            dstRow[dx * 4 + 0] = floatToHalf(or_);
            dstRow[dx * 4 + 1] = floatToHalf(og);
            dstRow[dx * 4 + 2] = floatToHalf(ob);
            dstRow[dx * 4 + 3] = ha;
        }
    }

    AndroidBitmap_unlockPixels(env, bmp);
    if (jOutInfo && env->GetArrayLength(jOutInfo) >= 7) {
        jint arr[7] = {
            srcW, srcH, targetMode, static_cast<jint>(info.bits_per_sample),
            srcPrimaries, srcTransfer, 1
        };
        env->SetIntArrayRegion(jOutInfo, 0, 7, arr);
    }
    return bmp;
}

// ===========================================================================
// JNI: Stateful Animated JXL Session (zero all-frames-in-RAM OOM)
// ===========================================================================
extern "C" JNIEXPORT jlong JNICALL
Java_com_agallary_decode_JxlNativeDecoder_nativeAnimOpen(
    JNIEnv* env, jobject /*thiz*/, jbyteArray jBytes, jintArray jOutMeta
) {
    if (!jBytes) return 0L;
    const jsize len = env->GetArrayLength(jBytes);
    if (len <= 0) return 0L;

    auto* sess = new JxlAnimSession();
    sess->data.resize(static_cast<size_t>(len));
    env->GetByteArrayRegion(jBytes, 0, len, reinterpret_cast<jbyte*>(sess->data.data()));

    sess->dec = JxlDecoderCreate(nullptr);
    sess->runner = JxlResizableParallelRunnerCreate(nullptr);
    if (!sess->dec) {
        delete sess;
        return 0L;
    }
    if (sess->runner) {
        JxlDecoderSetParallelRunner(sess->dec, JxlResizableParallelRunner, sess->runner);
    }

    // Fast header scan: BASIC_INFO + FRAME headers (skipping pixel decode) to count frames & durations
    if (JxlDecoderSubscribeEvents(sess->dec, JXL_DEC_BASIC_INFO | JXL_DEC_FRAME) != JXL_DEC_SUCCESS ||
        JxlDecoderSetInput(sess->dec, sess->data.data(), sess->data.size()) != JXL_DEC_SUCCESS) {
        delete sess;
        return 0L;
    }
    JxlDecoderCloseInput(sess->dec);

    JxlBasicInfo info;
    memset(&info, 0, sizeof(info));
    bool gotInfo = false;

    while (true) {
        JxlDecoderStatus st = JxlDecoderProcessInput(sess->dec);
        if (st == JXL_DEC_BASIC_INFO) {
            if (JxlDecoderGetBasicInfo(sess->dec, &info) != JXL_DEC_SUCCESS ||
                !info.have_animation || info.xsize == 0 || info.ysize == 0) {
                delete sess;
                return 0L;
            }
            gotInfo = true;
            sess->width = static_cast<int>(info.xsize);
            sess->height = static_cast<int>(info.ysize);
            sess->loopsCount = static_cast<int>(info.animation.num_loops);
            sess->hasAlpha = (info.alpha_bits > 0);
            sess->alreadyPremul = (info.alpha_premultiplied != 0);
            if (sess->runner) {
                uint32_t t = JxlResizableParallelRunnerSuggestThreads(info.xsize, info.ysize);
                if (t > 4) t = 4;
                if (t < 1) t = 1;
                JxlResizableParallelRunnerSetThreads(sess->runner, t);
            }
        } else if (st == JXL_DEC_FRAME) {
            JxlFrameHeader fh;
            memset(&fh, 0, sizeof(fh));
            int durMs = 100;
            if (JxlDecoderGetFrameHeader(sess->dec, &fh) == JXL_DEC_SUCCESS &&
                info.animation.tps_numerator > 0) {
                double ms = (static_cast<double>(fh.duration) * 1000.0 *
                             static_cast<double>(info.animation.tps_denominator)) /
                            static_cast<double>(info.animation.tps_numerator);
                durMs = static_cast<int>(ms + 0.5);
                if (durMs <= 0) durMs = 100;
            }
            sess->durationsMs.push_back(durMs);
            if (sess->durationsMs.size() >= 10000) break;
        } else if (st == JXL_DEC_SUCCESS) {
            break;
        } else {
            break;
        }
    }

    if (!gotInfo || sess->durationsMs.size() <= 1 || !sess->rewindAndPrepare()) {
        delete sess;
        return 0L;
    }

    if (jOutMeta && env->GetArrayLength(jOutMeta) >= 4) {
        jint meta[4] = {
            sess->width,
            sess->height,
            static_cast<jint>(sess->durationsMs.size()),
            sess->loopsCount
        };
        env->SetIntArrayRegion(jOutMeta, 0, 4, meta);
    }
    return reinterpret_cast<jlong>(sess);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_agallary_decode_JxlNativeDecoder_nativeAnimGetDuration(
    JNIEnv* /*env*/, jobject /*thiz*/, jlong handle, jint index
) {
    if (handle == 0L) return 100;
    auto* sess = reinterpret_cast<JxlAnimSession*>(handle);
    if (index < 0 || static_cast<size_t>(index) >= sess->durationsMs.size()) return 100;
    return sess->durationsMs[static_cast<size_t>(index)];
}

extern "C" JNIEXPORT jobject JNICALL
Java_com_agallary_decode_JxlNativeDecoder_nativeAnimDecodeFrame(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong handle,
    jint targetIndex,
    jint reqTargetW,
    jint reqTargetH,
    jobject configArgb8888,
    jobject csSrgb
) {
    if (handle == 0L) return nullptr;
    auto* sess = reinterpret_cast<JxlAnimSession*>(handle);
    if (targetIndex < 0 || static_cast<size_t>(targetIndex) >= sess->durationsMs.size()) return nullptr;

    if (targetIndex <= sess->lastDecodedIdx) {
        if (!sess->rewindAndPrepare()) return nullptr;
    }

    JxlPixelFormat fmt = {4, JXL_TYPE_UINT8, JXL_NATIVE_ENDIAN, 0};
    bool decodedTarget = false;

    while (sess->lastDecodedIdx < targetIndex) {
        JxlDecoderStatus st = JxlDecoderProcessInput(sess->dec);
        if (st == JXL_DEC_ERROR || st == JXL_DEC_NEED_MORE_INPUT || st == JXL_DEC_SUCCESS) {
            break;
        } else if (st == JXL_DEC_COLOR_ENCODING) {
            JxlColorEncoding srgb;
            setSrgbEncoding(&srgb);
            JxlDecoderSetOutputColorProfile(sess->dec, &srgb, nullptr, 0);
        } else if (st == JXL_DEC_NEED_IMAGE_OUT_BUFFER) {
            size_t need = 0;
            if (JxlDecoderImageOutBufferSize(sess->dec, &fmt, &need) != JXL_DEC_SUCCESS) break;
            size_t minBytes = static_cast<size_t>(sess->width) * static_cast<size_t>(sess->height) * 4u;
            if (need < minBytes) need = minBytes;
            if (sess->frameBuf.size() < need) sess->frameBuf.resize(need);
            if (JxlDecoderSetImageOutBuffer(sess->dec, &fmt, sess->frameBuf.data(), need) != JXL_DEC_SUCCESS) break;
        } else if (st == JXL_DEC_FULL_IMAGE) {
            sess->lastDecodedIdx++;
            if (sess->lastDecodedIdx == targetIndex) {
                decodedTarget = true;
                break;
            }
        }
    }

    if (!decodedTarget) return nullptr;
    return rgba8ToBitmap(
        env, sess->frameBuf.data(), sess->width, sess->height,
        reqTargetW, reqTargetH, sess->hasAlpha, sess->alreadyPremul,
        configArgb8888, csSrgb
    );
}

extern "C" JNIEXPORT void JNICALL
Java_com_agallary_decode_JxlNativeDecoder_nativeAnimClose(
    JNIEnv* /*env*/, jobject /*thiz*/, jlong handle
) {
    if (handle == 0L) return;
    auto* sess = reinterpret_cast<JxlAnimSession*>(handle);
    delete sess;
}
