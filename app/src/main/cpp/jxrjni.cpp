#include <android/bitmap.h>
#include <android/log.h>
#include <jni.h>
#include <math.h>
#include <stddef.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <vector>

extern "C" {
#include "JXRGlue.h"
}

#include "hdr_tonemap.h"

#define LOG_TAG "AgallaryJxrJni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

// Decoder-only build stubs for encoder symbols referenced by unused PKImageEncode_*_WMP in JXRGlueJxr.c
// (--gc-sections strips all encoder glue anyway; these satisfy link resolution cleanly with zero encoder bloat)
extern "C" {
Int ImageStrEncInit(CWMImageInfo*, CWMIStrCodecParam*, CTXSTRCODEC*) { return ICERR_ERROR; }
Int ImageStrEncEncode(CTXSTRCODEC, const CWMImageBufferInfo*) { return ICERR_ERROR; }
Int ImageStrEncTerm(CTXSTRCODEC) { return ICERR_ERROR; }
Int WMPhotoTranscode(struct WMPStream*, struct WMPStream*, CWMTranscodingParam*) { return ICERR_ERROR; }
}

namespace {

inline float halfToFloat(uint16_t h) {
    uint32_t sign = static_cast<uint32_t>(h & 0x8000u) << 16;
    uint32_t exp = (h >> 10) & 0x1Fu;
    uint32_t mant = h & 0x03FFu;
    uint32_t fBits;
    if (exp == 0) {
        if (mant == 0) {
            fBits = sign;
        } else {
            exp = 1;
            while ((mant & 0x0400u) == 0) {
                mant <<= 1;
                exp--;
            }
            mant &= 0x03FFu;
            fBits = sign | ((exp + 127 - 15) << 23) | (mant << 13);
        }
    } else if (exp == 31) {
        fBits = sign | 0x7F800000u | (mant << 13);
    } else {
        fBits = sign | ((exp + 127 - 15) << 23) | (mant << 13);
    }
    float out;
    memcpy(&out, &fBits, sizeof(out));
    return (out == out) ? out : 0.0f;
}

inline bool guidEq(const PKPixelFormatGUID& a, const PKPixelFormatGUID& b) {
    return memcmp(&a, &b, sizeof(PKPixelFormatGUID)) == 0;
}

enum class JxrCategory {
    SDR_8,
    INT_16,
    HDR_FLOAT_OR_HALF,
};

struct FormatTraits {
    JxrCategory category = JxrCategory::SDR_8;
    bool hasAlpha = false;
    bool premulAlpha = false;
    int bitsPerChannel = 8;
};

FormatTraits inspectPixelFormat(const PKPixelFormatGUID& pf, bool containerHasAlpha) {
    FormatTraits t;
    // Float / Half / FixedPoint / RGBE (HDR / scRGB)
    if (guidEq(pf, GUID_PKPixelFormat128bppRGBAFloat) ||
        guidEq(pf, GUID_PKPixelFormat128bppPRGBAFloat) ||
        guidEq(pf, GUID_PKPixelFormat96bppRGBFloat) ||
        guidEq(pf, GUID_PKPixelFormat128bppRGBFloat) ||
        guidEq(pf, GUID_PKPixelFormat32bppGrayFloat)) {
        t.category = JxrCategory::HDR_FLOAT_OR_HALF;
        t.bitsPerChannel = 32;
        t.hasAlpha = containerHasAlpha ||
                     guidEq(pf, GUID_PKPixelFormat128bppRGBAFloat) ||
                     guidEq(pf, GUID_PKPixelFormat128bppPRGBAFloat);
        t.premulAlpha = guidEq(pf, GUID_PKPixelFormat128bppPRGBAFloat);
        return t;
    }
    if (guidEq(pf, GUID_PKPixelFormat64bppRGBAHalf) ||
        guidEq(pf, GUID_PKPixelFormat48bppRGBHalf) ||
        guidEq(pf, GUID_PKPixelFormat64bppRGBHalf) ||
        guidEq(pf, GUID_PKPixelFormat16bppGrayHalf) ||
        guidEq(pf, GUID_PKPixelFormat64bppRGBAFixedPoint) ||
        guidEq(pf, GUID_PKPixelFormat48bppRGBFixedPoint) ||
        guidEq(pf, GUID_PKPixelFormat64bppRGBFixedPoint) ||
        guidEq(pf, GUID_PKPixelFormat16bppGrayFixedPoint)) {
        t.category = JxrCategory::HDR_FLOAT_OR_HALF;
        t.bitsPerChannel = 16;
        t.hasAlpha = containerHasAlpha ||
                     guidEq(pf, GUID_PKPixelFormat64bppRGBAHalf) ||
                     guidEq(pf, GUID_PKPixelFormat64bppRGBAFixedPoint);
        t.premulAlpha = false;
        return t;
    }
    if (guidEq(pf, GUID_PKPixelFormat128bppRGBAFixedPoint) ||
        guidEq(pf, GUID_PKPixelFormat96bppRGBFixedPoint) ||
        guidEq(pf, GUID_PKPixelFormat128bppRGBFixedPoint) ||
        guidEq(pf, GUID_PKPixelFormat32bppGrayFixedPoint) ||
        guidEq(pf, GUID_PKPixelFormat32bppRGBE)) {
        t.category = JxrCategory::HDR_FLOAT_OR_HALF;
        t.bitsPerChannel = guidEq(pf, GUID_PKPixelFormat32bppRGBE) ? 8 : 32;
        t.hasAlpha = containerHasAlpha || guidEq(pf, GUID_PKPixelFormat128bppRGBAFixedPoint);
        return t;
    }
    // 16-bit / 10-bit integer
    if (guidEq(pf, GUID_PKPixelFormat64bppRGBA) ||
        guidEq(pf, GUID_PKPixelFormat64bppPRGBA) ||
        guidEq(pf, GUID_PKPixelFormat48bppRGB) ||
        guidEq(pf, GUID_PKPixelFormat16bppGray) ||
        guidEq(pf, GUID_PKPixelFormat64bppCMYK) ||
        guidEq(pf, GUID_PKPixelFormat80bppCMYKAlpha) ||
        guidEq(pf, GUID_PKPixelFormat32bppRGB101010)) {
        t.category = JxrCategory::INT_16;
        t.bitsPerChannel = guidEq(pf, GUID_PKPixelFormat32bppRGB101010) ? 10 : 16;
        t.hasAlpha = containerHasAlpha ||
                     guidEq(pf, GUID_PKPixelFormat64bppRGBA) ||
                     guidEq(pf, GUID_PKPixelFormat64bppPRGBA) ||
                     guidEq(pf, GUID_PKPixelFormat80bppCMYKAlpha);
        t.premulAlpha = guidEq(pf, GUID_PKPixelFormat64bppPRGBA);
        return t;
    }
    // 8-bit SDR
    t.category = JxrCategory::SDR_8;
    t.bitsPerChannel = 8;
    t.hasAlpha = containerHasAlpha ||
                 guidEq(pf, GUID_PKPixelFormat32bppBGRA) ||
                 guidEq(pf, GUID_PKPixelFormat32bppPBGRA) ||
                 guidEq(pf, GUID_PKPixelFormat32bppRGBA) ||
                 guidEq(pf, GUID_PKPixelFormat32bppPRGBA) ||
                 guidEq(pf, GUID_PKPixelFormat40bppCMYKAlpha);
    t.premulAlpha = guidEq(pf, GUID_PKPixelFormat32bppPBGRA) ||
                    guidEq(pf, GUID_PKPixelFormat32bppPRGBA);
    return t;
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
    }
    if (!bmp && !env->ExceptionCheck()) {
        jmethodID midSimple = env->GetStaticMethodID(
            bmpCls, "createBitmap",
            "(IILandroid/graphics/Bitmap$Config;)Landroid/graphics/Bitmap;"
        );
        if (midSimple) {
            bmp = env->CallStaticObjectMethod(bmpCls, midSimple, w, h, config);
        }
    }
    env->DeleteLocalRef(bmpCls);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return nullptr;
    }
    return bmp;
}

bool decodeViaConverter(
    PKCodecFactory* codecFactory,
    PKImageDecode* decoder,
    const PKPixelFormatGUID& dstPF,
    int w, int h, int bytesPerPixel,
    std::vector<uint8_t>& outBuf
) {
    PKFormatConverter* conv = nullptr;
    if (Failed(codecFactory->CreateFormatConverter(&conv)) || !conv) return false;
    ERR err = conv->Initialize(conv, decoder, nullptr, dstPF);
    if (Failed(err)) {
        conv->Release(&conv);
        return false;
    }
    const uint32_t stride = static_cast<uint32_t>(w) * static_cast<uint32_t>(bytesPerPixel);
    outBuf.resize(static_cast<size_t>(stride) * static_cast<size_t>(h));
    PKRect rect = {0, 0, w, h};
    err = conv->Copy(conv, &rect, outBuf.data(), stride);
    conv->Release(&conv);
    return !Failed(err);
}

// Convert any linear scRGB float32 RGBA buffer (1.0 = 80 nits) into Bitmap (RGBA_F16 HDR or BT.2390 SDR ARGB_8888)
jobject buildFromScRgbFloat(
    JNIEnv* env,
    const float* rgbaFloat,
    int srcW, int srcH,
    int reqTargetW, int reqTargetH,
    bool hasAlpha,
    bool premulAlpha,
    bool wantHdr,
    bool preferP3,
    jobject configArgb8888,
    jobject configF16,
    jobject csSrgb,
    jobject csDisplayP3,
    jobject csLinearExtSrgb,
    int& outIsHdr
) {
    // Windows scRGB: 1.0 = 80 nits; Android LINEAR_EXTENDED_SRGB: 1.0 = 203 nits
    constexpr float kScRgbToAndroidSdr = 80.0f / 203.0f;

    float peakLin = 0.0f;
    float minLin = 0.0f;
    const size_t totalPx = static_cast<size_t>(srcW) * static_cast<size_t>(srcH);
    const size_t step = (totalPx / 8192) > 1 ? (totalPx / 8192) : 1;
    for (size_t i = 0; i < totalPx; i += step) {
        const float* p = &rgbaFloat[i * 4];
        float a = hasAlpha ? agallary_hdr::clampf(p[3], 0.0f, 1.0f) : 1.0f;
        float invA = (hasAlpha && premulAlpha && a > 1e-5f) ? (1.0f / a) : 1.0f;
        for (int c = 0; c < 3; ++c) {
            float v = p[c] * invA * kScRgbToAndroidSdr;
            if (v == v) {
                if (v > peakLin) peakLin = v;
                if (v < minLin) minLin = v;
            }
        }
    }

    const bool contentIsHdr = (peakLin > 1.05f || minLin < -0.05f);
    const bool outputTrueHdr = (wantHdr && contentIsHdr && configF16 && csLinearExtSrgb);
    outIsHdr = outputTrueHdr ? 1 : 0;

    const int outW = (reqTargetW > 0 && reqTargetW < srcW) ? reqTargetW : srcW;
    const int outH = (reqTargetH > 0 && reqTargetH < srcH) ? reqTargetH : srcH;

    if (outputTrueHdr) {
        jobject bmp = createBitmapWithCs(env, outW, outH, hasAlpha, configF16, csLinearExtSrgb);
        if (!bmp) return nullptr;
        AndroidBitmapInfo info;
        void* dstVoid = nullptr;
        if (AndroidBitmap_getInfo(env, bmp, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
            AndroidBitmap_lockPixels(env, bmp, &dstVoid) != ANDROID_BITMAP_RESULT_SUCCESS ||
            !dstVoid) {
            return nullptr;
        }
        const uint16_t halfOne = agallary_hdr::floatToHalf(1.0f);
        uint8_t* dstBytes = static_cast<uint8_t*>(dstVoid);
        for (int dy = 0; dy < outH; ++dy) {
            const int sy = (outH == srcH) ? dy : static_cast<int>((static_cast<int64_t>(dy) * srcH) / outH);
            const float* srcRow = &rgbaFloat[static_cast<size_t>(sy) * static_cast<size_t>(srcW) * 4u];
            uint16_t* dstRow = reinterpret_cast<uint16_t*>(dstBytes + static_cast<size_t>(dy) * info.stride);
            for (int dx = 0; dx < outW; ++dx) {
                const int sx = (outW == srcW) ? dx : static_cast<int>((static_cast<int64_t>(dx) * srcW) / outW);
                const float* p = &srcRow[static_cast<size_t>(sx) * 4u];
                float a = hasAlpha ? agallary_hdr::clampf(p[3], 0.0f, 1.0f) : 1.0f;
                float r = p[0] * kScRgbToAndroidSdr;
                float g = p[1] * kScRgbToAndroidSdr;
                float b = p[2] * kScRgbToAndroidSdr;
                if (hasAlpha && !premulAlpha) {
                    r *= a; g *= a; b *= a;
                }
                dstRow[dx * 4 + 0] = agallary_hdr::floatToHalf(r);
                dstRow[dx * 4 + 1] = agallary_hdr::floatToHalf(g);
                dstRow[dx * 4 + 2] = agallary_hdr::floatToHalf(b);
                dstRow[dx * 4 + 3] = hasAlpha ? agallary_hdr::floatToHalf(a) : halfOne;
            }
        }
        AndroidBitmap_unlockPixels(env, bmp);
        return bmp;
    }

    // SDR output (BT.2390 tonemap if HDR scRGB, or crisp linear -> sRGB/Display-P3)
    const bool targetP3 = (preferP3 && csDisplayP3 != nullptr);
    jobject bmp = createBitmapWithCs(env, outW, outH, hasAlpha, configArgb8888, targetP3 ? csDisplayP3 : csSrgb);
    if (!bmp) return nullptr;
    AndroidBitmapInfo info;
    void* dstVoid = nullptr;
    if (AndroidBitmap_getInfo(env, bmp, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        AndroidBitmap_lockPixels(env, bmp, &dstVoid) != ANDROID_BITMAP_RESULT_SUCCESS ||
        !dstVoid) {
        return nullptr;
    }
    const float peakNits = agallary_hdr::clampf(peakLin * 203.0f, 400.0f, 4000.0f);
    agallary_hdr::FastHdrToSdrLut fastLut;
    if (contentIsHdr) {
        fastLut.init(/*srcCicpPrimaries=*/1, /*transferCicp=*/0, targetP3, peakNits);
    }
    const uint8_t* oetfU8 = agallary_hdr::srgbOetfU8Lut();
    uint8_t* dstBytes = static_cast<uint8_t*>(dstVoid);
    for (int dy = 0; dy < outH; ++dy) {
        const int sy = (outH == srcH) ? dy : static_cast<int>((static_cast<int64_t>(dy) * srcH) / outH);
        const float* srcRow = &rgbaFloat[static_cast<size_t>(sy) * static_cast<size_t>(srcW) * 4u];
        uint8_t* dstRow = dstBytes + static_cast<size_t>(dy) * info.stride;
        for (int dx = 0; dx < outW; ++dx) {
            const int sx = (outW == srcW) ? dx : static_cast<int>((static_cast<int64_t>(dx) * srcW) / outW);
            const float* p = &srcRow[static_cast<size_t>(sx) * 4u];
            float a = hasAlpha ? agallary_hdr::clampf(p[3], 0.0f, 1.0f) : 1.0f;
            float r = p[0], g = p[1], b = p[2];
            if (hasAlpha && premulAlpha && a > 1e-6f && a < 1.0f) {
                float invA = 1.0f / a;
                r *= invA; g *= invA; b *= invA;
            }
            float lr = r * kScRgbToAndroidSdr;
            float lg = g * kScRgbToAndroidSdr;
            float lb = b * kScRgbToAndroidSdr;
            uint8_t r8, g8, b8;
            if (contentIsHdr) {
                fastLut.mapLinearToU8(lr, lg, lb, r8, g8, b8);
            } else {
                float dr = lr, dg = lg, db = lb;
                if (targetP3) agallary_hdr::srgbToP3(lr, lg, lb, dr, dg, db);
                r8 = oetfU8[static_cast<int>(agallary_hdr::clampf(dr, 0.0f, 1.0f) * 4095.0f + 0.5f)];
                g8 = oetfU8[static_cast<int>(agallary_hdr::clampf(dg, 0.0f, 1.0f) * 4095.0f + 0.5f)];
                b8 = oetfU8[static_cast<int>(agallary_hdr::clampf(db, 0.0f, 1.0f) * 4095.0f + 0.5f)];
            }
            uint8_t a8 = agallary_hdr::floatToU8(a);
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
    return bmp;
}

jobject buildFromRgba8(
    JNIEnv* env,
    const uint8_t* rgba8,
    int srcW, int srcH,
    int reqTargetW, int reqTargetH,
    bool hasAlpha,
    bool premulAlpha,
    jobject configArgb8888,
    jobject csSrgb
) {
    const int outW = (reqTargetW > 0 && reqTargetW < srcW) ? reqTargetW : srcW;
    const int outH = (reqTargetH > 0 && reqTargetH < srcH) ? reqTargetH : srcH;
    jobject bmp = createBitmapWithCs(env, outW, outH, hasAlpha, configArgb8888, csSrgb);
    if (!bmp) return nullptr;
    AndroidBitmapInfo info;
    void* dstVoid = nullptr;
    if (AndroidBitmap_getInfo(env, bmp, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        AndroidBitmap_lockPixels(env, bmp, &dstVoid) != ANDROID_BITMAP_RESULT_SUCCESS ||
        !dstVoid) {
        return nullptr;
    }
    uint8_t* dstBytes = static_cast<uint8_t*>(dstVoid);
    for (int dy = 0; dy < outH; ++dy) {
        const int sy = (outH == srcH) ? dy : static_cast<int>((static_cast<int64_t>(dy) * srcH) / outH);
        const uint8_t* srcRow = &rgba8[static_cast<size_t>(sy) * static_cast<size_t>(srcW) * 4u];
        uint8_t* dstRow = dstBytes + static_cast<size_t>(dy) * info.stride;
        for (int dx = 0; dx < outW; ++dx) {
            const int sx = (outW == srcW) ? dx : static_cast<int>((static_cast<int64_t>(dx) * srcW) / outW);
            const uint8_t* p = &srcRow[static_cast<size_t>(sx) * 4u];
            uint8_t r = p[0], g = p[1], b = p[2], a = hasAlpha ? p[3] : 255;
            if (hasAlpha && !premulAlpha && a < 255) {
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
    AndroidBitmap_unlockPixels(env, bmp);
    return bmp;
}

// Convert decoded native pixel buffer to RGBA8 or RGBAFloat when PKFormatConverter lacks a direct pair
bool unpackNativeToRgba8(
    const PKPixelFormatGUID& pf,
    const uint8_t* raw, int w, int h,
    std::vector<uint8_t>& outRgba8
) {
    const size_t n = static_cast<size_t>(w) * static_cast<size_t>(h);
    outRgba8.resize(n * 4u);
    uint8_t* dst = outRgba8.data();

    if (guidEq(pf, GUID_PKPixelFormat32bppRGBA) || guidEq(pf, GUID_PKPixelFormat32bppPRGBA)) {
        memcpy(dst, raw, n * 4u);
        return true;
    }
    if (guidEq(pf, GUID_PKPixelFormat32bppBGRA) || guidEq(pf, GUID_PKPixelFormat32bppPBGRA)) {
        for (size_t i = 0; i < n; ++i) {
            dst[i * 4 + 0] = raw[i * 4 + 2];
            dst[i * 4 + 1] = raw[i * 4 + 1];
            dst[i * 4 + 2] = raw[i * 4 + 0];
            dst[i * 4 + 3] = raw[i * 4 + 3];
        }
        return true;
    }
    if (guidEq(pf, GUID_PKPixelFormat32bppBGR)) {
        for (size_t i = 0; i < n; ++i) {
            dst[i * 4 + 0] = raw[i * 4 + 2];
            dst[i * 4 + 1] = raw[i * 4 + 1];
            dst[i * 4 + 2] = raw[i * 4 + 0];
            dst[i * 4 + 3] = 255;
        }
        return true;
    }
    if (guidEq(pf, GUID_PKPixelFormat24bppBGR)) {
        for (size_t i = 0; i < n; ++i) {
            dst[i * 4 + 0] = raw[i * 3 + 2];
            dst[i * 4 + 1] = raw[i * 3 + 1];
            dst[i * 4 + 2] = raw[i * 3 + 0];
            dst[i * 4 + 3] = 255;
        }
        return true;
    }
    if (guidEq(pf, GUID_PKPixelFormat24bppRGB)) {
        for (size_t i = 0; i < n; ++i) {
            dst[i * 4 + 0] = raw[i * 3 + 0];
            dst[i * 4 + 1] = raw[i * 3 + 1];
            dst[i * 4 + 2] = raw[i * 3 + 2];
            dst[i * 4 + 3] = 255;
        }
        return true;
    }
    if (guidEq(pf, GUID_PKPixelFormat8bppGray)) {
        for (size_t i = 0; i < n; ++i) {
            uint8_t v = raw[i];
            dst[i * 4 + 0] = v; dst[i * 4 + 1] = v; dst[i * 4 + 2] = v; dst[i * 4 + 3] = 255;
        }
        return true;
    }
    if (guidEq(pf, GUID_PKPixelFormat16bppGray)) {
        const uint16_t* s = reinterpret_cast<const uint16_t*>(raw);
        for (size_t i = 0; i < n; ++i) {
            uint8_t v = static_cast<uint8_t>(s[i] >> 8);
            dst[i * 4 + 0] = v; dst[i * 4 + 1] = v; dst[i * 4 + 2] = v; dst[i * 4 + 3] = 255;
        }
        return true;
    }
    if (guidEq(pf, GUID_PKPixelFormat48bppRGB)) {
        const uint16_t* s = reinterpret_cast<const uint16_t*>(raw);
        for (size_t i = 0; i < n; ++i) {
            dst[i * 4 + 0] = static_cast<uint8_t>(s[i * 3 + 0] >> 8);
            dst[i * 4 + 1] = static_cast<uint8_t>(s[i * 3 + 1] >> 8);
            dst[i * 4 + 2] = static_cast<uint8_t>(s[i * 3 + 2] >> 8);
            dst[i * 4 + 3] = 255;
        }
        return true;
    }
    if (guidEq(pf, GUID_PKPixelFormat64bppRGBA) || guidEq(pf, GUID_PKPixelFormat64bppPRGBA)) {
        const uint16_t* s = reinterpret_cast<const uint16_t*>(raw);
        for (size_t i = 0; i < n; ++i) {
            dst[i * 4 + 0] = static_cast<uint8_t>(s[i * 4 + 0] >> 8);
            dst[i * 4 + 1] = static_cast<uint8_t>(s[i * 4 + 1] >> 8);
            dst[i * 4 + 2] = static_cast<uint8_t>(s[i * 4 + 2] >> 8);
            dst[i * 4 + 3] = static_cast<uint8_t>(s[i * 4 + 3] >> 8);
        }
        return true;
    }
    if (guidEq(pf, GUID_PKPixelFormat32bppCMYK) || guidEq(pf, GUID_PKPixelFormat32bppCMYKDIRECT)) {
        for (size_t i = 0; i < n; ++i) {
            float c = raw[i * 4 + 0] / 255.0f;
            float m = raw[i * 4 + 1] / 255.0f;
            float y = raw[i * 4 + 2] / 255.0f;
            float k = raw[i * 4 + 3] / 255.0f;
            dst[i * 4 + 0] = agallary_hdr::floatToU8((1.0f - c) * (1.0f - k));
            dst[i * 4 + 1] = agallary_hdr::floatToU8((1.0f - m) * (1.0f - k));
            dst[i * 4 + 2] = agallary_hdr::floatToU8((1.0f - y) * (1.0f - k));
            dst[i * 4 + 3] = 255;
        }
        return true;
    }
    if (guidEq(pf, GUID_PKPixelFormat64bppCMYK) || guidEq(pf, GUID_PKPixelFormat64bppCMYKDIRECT)) {
        const uint16_t* s = reinterpret_cast<const uint16_t*>(raw);
        for (size_t i = 0; i < n; ++i) {
            float c = s[i * 4 + 0] / 65535.0f;
            float m = s[i * 4 + 1] / 65535.0f;
            float y = s[i * 4 + 2] / 65535.0f;
            float k = s[i * 4 + 3] / 65535.0f;
            dst[i * 4 + 0] = agallary_hdr::floatToU8((1.0f - c) * (1.0f - k));
            dst[i * 4 + 1] = agallary_hdr::floatToU8((1.0f - m) * (1.0f - k));
            dst[i * 4 + 2] = agallary_hdr::floatToU8((1.0f - y) * (1.0f - k));
            dst[i * 4 + 3] = 255;
        }
        return true;
    }
    return false;
}

int nativeBytesPerPixel(const PKPixelFormatGUID& pf) {
    PKPixelInfo pki;
    pki.pGUIDPixFmt = &pf;
    if (!Failed(PixelFormatLookup(&pki, LOOKUP_FORWARD)) && pki.cbitUnit >= 8) {
        return static_cast<int>((pki.cbitUnit + 7u) / 8u);
    }
    return 0;
}

} // namespace

// ===========================================================================
// JNI: Quick Header Info (width, height, bitsPerChannel, isHdrFloat, hasAlpha)
// ===========================================================================
extern "C" JNIEXPORT jintArray JNICALL
Java_com_agallary_decode_JxrNativeDecoder_nativeGetInfo(
    JNIEnv* env,
    jobject /*thiz*/,
    jbyteArray jBytes
) {
    if (!jBytes) return nullptr;
    const jsize len = env->GetArrayLength(jBytes);
    if (len < 16) return nullptr;
    jbyte* raw = env->GetByteArrayElements(jBytes, nullptr);
    if (!raw) return nullptr;

    PKFactory* factory = nullptr;
    struct WMPStream* stream = nullptr;
    PKImageDecode* decoder = nullptr;
    jintArray out = nullptr;

    do {
        if (Failed(PKCreateFactory(&factory, PK_SDK_VERSION)) || !factory) break;
        if (Failed(factory->CreateStreamFromMemory(&stream, raw, static_cast<size_t>(len))) || !stream) break;
        if (Failed(PKImageDecode_Create_WMP(&decoder)) || !decoder) break;
        if (Failed(decoder->Initialize(decoder, stream))) break;
        I32 w = 0, h = 0;
        if (Failed(decoder->GetSize(decoder, &w, &h)) || w <= 0 || h <= 0) break;
        PKPixelFormatGUID pf;
        memset(&pf, 0, sizeof(pf));
        decoder->GetPixelFormat(decoder, &pf);
        FormatTraits tr = inspectPixelFormat(pf, decoder->WMP.bHasAlpha != 0);
        jint arr[5] = {
            w, h, tr.bitsPerChannel,
            tr.category == JxrCategory::HDR_FLOAT_OR_HALF ? 1 : 0,
            tr.hasAlpha ? 1 : 0
        };
        out = env->NewIntArray(5);
        if (out) env->SetIntArrayRegion(out, 0, 5, arr);
    } while (false);

    if (decoder) decoder->Release(&decoder);
    else if (stream) stream->Close(&stream);
    if (factory) factory->Release(&factory);
    env->ReleaseByteArrayElements(jBytes, raw, JNI_ABORT);
    return out;
}

// ===========================================================================
// JNI: Full JXR Decode (8-bit SDR / 16-bit / 10-bit / scRGB Float & Half HDR)
// ===========================================================================
extern "C" JNIEXPORT jobject JNICALL
Java_com_agallary_decode_JxrNativeDecoder_nativeDecodeJxr(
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
    jobject csLinearExtSrgb,
    jintArray jOutInfo
) {
    if (!jBytes) return nullptr;
    const jsize len = env->GetArrayLength(jBytes);
    if (len < 16) return nullptr;
    jbyte* raw = env->GetByteArrayElements(jBytes, nullptr);
    if (!raw) return nullptr;

    PKFactory* factory = nullptr;
    PKCodecFactory* codecFactory = nullptr;
    struct WMPStream* stream = nullptr;
    PKImageDecode* decoder = nullptr;
    jobject resultBmp = nullptr;

    do {
        if (Failed(PKCreateFactory(&factory, PK_SDK_VERSION)) || !factory) break;
        if (Failed(PKCreateCodecFactory(&codecFactory, PK_SDK_VERSION)) || !codecFactory) break;
        if (Failed(factory->CreateStreamFromMemory(&stream, raw, static_cast<size_t>(len))) || !stream) break;
        if (Failed(PKImageDecode_Create_WMP(&decoder)) || !decoder) break;
        if (Failed(decoder->Initialize(decoder, stream))) break;

        I32 srcW = 0, srcH = 0;
        if (Failed(decoder->GetSize(decoder, &srcW, &srcH)) || srcW <= 0 || srcH <= 0) break;
        if (static_cast<uint64_t>(srcW) * static_cast<uint64_t>(srcH) > 64ULL * 1024ULL * 1024ULL) break;

        PKPixelFormatGUID srcPF;
        memset(&srcPF, 0, sizeof(srcPF));
        if (Failed(decoder->GetPixelFormat(decoder, &srcPF))) break;

        const bool containerHasAlpha = (decoder->WMP.bHasAlpha != 0);
        FormatTraits tr = inspectPixelFormat(srcPF, containerHasAlpha);
        decoder->WMP.wmiSCP.uAlphaMode = tr.hasAlpha ? 2 : 0;
        decoder->WMP.wmiI.oOrientation = O_NONE;

        const int wmpOrientation = decoder->WMP.fOrientationFromContainer
            ? static_cast<int>(decoder->WMP.oOrientationFromContainer) : 0;
        int outIsHdr = 0;

        if (tr.category == JxrCategory::HDR_FLOAT_OR_HALF) {
            std::vector<float> rgbaFloat(static_cast<size_t>(srcW) * static_cast<size_t>(srcH) * 4u, 0.0f);
            bool gotFloat = false;
            PKRect rect = {0, 0, srcW, srcH};

            if (guidEq(srcPF, GUID_PKPixelFormat128bppRGBAFloat) ||
                guidEq(srcPF, GUID_PKPixelFormat128bppPRGBAFloat)) {
                ERR err = decoder->Copy(
                    decoder, &rect,
                    reinterpret_cast<U8*>(rgbaFloat.data()),
                    static_cast<U32>(srcW) * 16u
                );
                gotFloat = !Failed(err);
            } else if (guidEq(srcPF, GUID_PKPixelFormat64bppRGBAHalf)) {
                std::vector<uint16_t> halfBuf(static_cast<size_t>(srcW) * static_cast<size_t>(srcH) * 4u);
                ERR err = decoder->Copy(
                    decoder, &rect,
                    reinterpret_cast<U8*>(halfBuf.data()),
                    static_cast<U32>(srcW) * 8u
                );
                if (!Failed(err)) {
                    const size_t n = static_cast<size_t>(srcW) * static_cast<size_t>(srcH) * 4u;
                    for (size_t i = 0; i < n; ++i) rgbaFloat[i] = halfToFloat(halfBuf[i]);
                    gotFloat = true;
                }
            } else {
                // Use PKFormatConverter -> 128bppRGBAFloat (or 96bppRGBFloat -> expand alpha=1.0)
                std::vector<uint8_t> tmpBytes;
                if (decodeViaConverter(codecFactory, decoder, GUID_PKPixelFormat128bppRGBAFloat, srcW, srcH, 16, tmpBytes)) {
                    memcpy(rgbaFloat.data(), tmpBytes.data(), rgbaFloat.size() * sizeof(float));
                    gotFloat = true;
                } else if (decodeViaConverter(codecFactory, decoder, GUID_PKPixelFormat96bppRGBFloat, srcW, srcH, 12, tmpBytes)) {
                    const float* rgb = reinterpret_cast<const float*>(tmpBytes.data());
                    const size_t n = static_cast<size_t>(srcW) * static_cast<size_t>(srcH);
                    for (size_t i = 0; i < n; ++i) {
                        rgbaFloat[i * 4 + 0] = rgb[i * 3 + 0];
                        rgbaFloat[i * 4 + 1] = rgb[i * 3 + 1];
                        rgbaFloat[i * 4 + 2] = rgb[i * 3 + 2];
                        rgbaFloat[i * 4 + 3] = 1.0f;
                    }
                    gotFloat = true;
                } else if (decodeViaConverter(codecFactory, decoder, GUID_PKPixelFormat32bppGrayFloat, srcW, srcH, 4, tmpBytes)) {
                    const float* g = reinterpret_cast<const float*>(tmpBytes.data());
                    const size_t n = static_cast<size_t>(srcW) * static_cast<size_t>(srcH);
                    for (size_t i = 0; i < n; ++i) {
                        rgbaFloat[i * 4 + 0] = g[i];
                        rgbaFloat[i * 4 + 1] = g[i];
                        rgbaFloat[i * 4 + 2] = g[i];
                        rgbaFloat[i * 4 + 3] = 1.0f;
                    }
                    gotFloat = true;
                }
            }

            if (gotFloat) {
                resultBmp = buildFromScRgbFloat(
                    env, rgbaFloat.data(), srcW, srcH, reqTargetW, reqTargetH,
                    tr.hasAlpha, tr.premulAlpha, wantHdr == JNI_TRUE, preferP3 == JNI_TRUE,
                    configArgb8888, configF16, csSrgb, csDisplayP3, csLinearExtSrgb, outIsHdr
                );
            }
        }

        if (!resultBmp) {
            // SDR 8-bit / 16-bit integer / 10-bit / CMYK / Gray / BlackWhite path
            std::vector<uint8_t> rgba8;
            bool gotRgba8 = false;
            const int nativeBpp = nativeBytesPerPixel(srcPF);
            if (nativeBpp > 0) {
                std::vector<uint8_t> rawPixels(static_cast<size_t>(srcW) * static_cast<size_t>(srcH) * static_cast<size_t>(nativeBpp));
                PKRect rect = {0, 0, srcW, srcH};
                if (!Failed(decoder->Copy(decoder, &rect, rawPixels.data(), static_cast<U32>(srcW * nativeBpp)))) {
                    gotRgba8 = unpackNativeToRgba8(srcPF, rawPixels.data(), srcW, srcH, rgba8);
                }
            }
            if (!gotRgba8) {
                std::vector<uint8_t> tmp;
                if (decodeViaConverter(codecFactory, decoder, GUID_PKPixelFormat32bppRGBA, srcW, srcH, 4, tmp)) {
                    rgba8.swap(tmp);
                    gotRgba8 = true;
                } else if (decodeViaConverter(codecFactory, decoder, GUID_PKPixelFormat24bppRGB, srcW, srcH, 3, tmp)) {
                    const size_t n = static_cast<size_t>(srcW) * static_cast<size_t>(srcH);
                    rgba8.resize(n * 4u);
                    for (size_t i = 0; i < n; ++i) {
                        rgba8[i * 4 + 0] = tmp[i * 3 + 0];
                        rgba8[i * 4 + 1] = tmp[i * 3 + 1];
                        rgba8[i * 4 + 2] = tmp[i * 3 + 2];
                        rgba8[i * 4 + 3] = 255;
                    }
                    gotRgba8 = true;
                } else if (decodeViaConverter(codecFactory, decoder, GUID_PKPixelFormat8bppGray, srcW, srcH, 1, tmp)) {
                    const size_t n = static_cast<size_t>(srcW) * static_cast<size_t>(srcH);
                    rgba8.resize(n * 4u);
                    for (size_t i = 0; i < n; ++i) {
                        uint8_t v = tmp[i];
                        rgba8[i * 4 + 0] = v; rgba8[i * 4 + 1] = v; rgba8[i * 4 + 2] = v; rgba8[i * 4 + 3] = 255;
                    }
                    gotRgba8 = true;
                }
            }
            if (gotRgba8) {
                resultBmp = buildFromRgba8(
                    env, rgba8.data(), srcW, srcH, reqTargetW, reqTargetH,
                    tr.hasAlpha, tr.premulAlpha, configArgb8888, csSrgb
                );
            }
        }

        if (resultBmp && jOutInfo && env->GetArrayLength(jOutInfo) >= 6) {
            jint infoArr[6] = {
                srcW, srcH, tr.bitsPerChannel, outIsHdr, tr.hasAlpha ? 1 : 0, wmpOrientation
            };
            env->SetIntArrayRegion(jOutInfo, 0, 6, infoArr);
        }
    } while (false);

    if (decoder) decoder->Release(&decoder);
    else if (stream) stream->Close(&stream);
    if (codecFactory) codecFactory->Release(&codecFactory);
    if (factory) factory->Release(&factory);
    env->ReleaseByteArrayElements(jBytes, raw, JNI_ABORT);
    return resultBmp;
}
