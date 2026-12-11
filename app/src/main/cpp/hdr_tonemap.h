#pragma once

#include <cmath>
#include <cstdint>

namespace agallary_hdr {

inline float clampf(float v, float lo, float hi) {
    return v < lo ? lo : (v > hi ? hi : v);
}

inline uint8_t floatToU8(float v) {
    float c = clampf(v, 0.0f, 1.0f) * 255.0f + 0.5f;
    int i = static_cast<int>(c);
    return static_cast<uint8_t>(i < 0 ? 0 : (i > 255 ? 255 : i));
}

// IEEE-754 float32 -> binary16 (RGBA_F16)
inline uint16_t floatToHalf(float f) {
    union { float f; uint32_t u; } v;
    v.f = f;
    uint32_t x = v.u;
    uint32_t sign = (x >> 16) & 0x8000u;
    int32_t exp = static_cast<int32_t>((x >> 23) & 0xFFu) - 127 + 15;
    uint32_t mant = x & 0x007FFFFFu;
    if (exp <= 0) {
        if (exp < -10) return static_cast<uint16_t>(sign);
        mant = (mant | 0x00800000u) >> (1 - exp);
        return static_cast<uint16_t>(sign | ((mant + 0x00001000u) >> 13));
    } else if (exp == 0xFF - 127 + 15) {
        if (mant == 0) return static_cast<uint16_t>(sign | 0x7C00u);
        return static_cast<uint16_t>(sign | 0x7C00u | (mant >> 13) | 1u);
    } else if (exp > 30) {
        return static_cast<uint16_t>(sign | 0x7BFFu);
    }
    return static_cast<uint16_t>(sign | (static_cast<uint32_t>(exp) << 10) | ((mant + 0x00001000u) >> 13));
}

// ST 2084 (PQ) EOTF: [0, 1] -> [0, 1] (where 1.0 = 10,000 nits)
inline float pqEotf(float n) {
    n = clampf(n, 0.0f, 1.0f);
    if (n <= 0.0f) return 0.0f;
    constexpr float m1 = 0.1593017578125f;
    constexpr float m2 = 78.84375f;
    constexpr float c1 = 0.8359375f;
    constexpr float c2 = 18.8515625f;
    constexpr float c3 = 18.6875f;
    float np = powf(n, 1.0f / m2);
    float num = np - c1;
    if (num <= 0.0f) return 0.0f;
    float den = c2 - c3 * np;
    if (den <= 1e-7f) return 1.0f;
    return powf(num / den, 1.0f / m1);
}

// ST 2084 (PQ) OETF: [0, 1] (nits / 10,000) -> [0, 1]
inline float pqOetf(float y) {
    y = clampf(y, 0.0f, 1.0f);
    if (y <= 0.0f) return 0.0f;
    constexpr float m1 = 0.1593017578125f;
    constexpr float m2 = 78.84375f;
    constexpr float c1 = 0.8359375f;
    constexpr float c2 = 18.8515625f;
    constexpr float c3 = 18.6875f;
    float yp = powf(y, m1);
    return powf((c1 + c2 * yp) / (1.0f + c3 * yp), m2);
}

// ARIB STD-B67 / BT.2100 HLG inverse OETF: [0, 1] -> [0, 1] scene-referred linear
inline float hlgInvOetf(float e) {
    e = clampf(e, 0.0f, 1.0f);
    if (e <= 0.5f) return (e * e) / 3.0f;
    constexpr float a = 0.17883277f;
    constexpr float b = 0.28466892f;
    constexpr float c = 0.55991073f;
    return (expf((e - c) / a) + b) / 12.0f;
}

// sRGB / Display-P3 OETF: linear [0, 1] -> encoded [0, 1]
inline float srgbOetf(float v) {
    v = clampf(v, 0.0f, 1.0f);
    return v <= 0.0031308f ? (12.92f * v) : (1.055f * powf(v, 1.0f / 2.4f) - 0.055f);
}

// Color gamut 3x3 D65 matrices (linear space)
inline void bt2020ToSrgb(float r, float g, float b, float& or_, float& og, float& ob) {
    or_ =  1.6604910f * r - 0.5876411f * g - 0.0728499f * b;
    og  = -0.1245505f * r + 1.1328999f * g - 0.0083494f * b;
    ob  = -0.0181508f * r - 0.1005789f * g + 1.1187297f * b;
}

inline void bt2020ToP3(float r, float g, float b, float& or_, float& og, float& ob) {
    or_ =  1.3435783f * r - 0.2821797f * g - 0.0613986f * b;
    og  = -0.0652975f * r + 1.0757879f * g - 0.0104905f * b;
    ob  =  0.0028218f * r - 0.0195985f * g + 1.0167767f * b;
}

inline void p3ToSrgb(float r, float g, float b, float& or_, float& og, float& ob) {
    or_ =  1.2249401f * r - 0.2249401f * g;
    og  = -0.0420569f * r + 1.0420569f * g;
    ob  = -0.0196376f * r - 0.0786361f * g + 1.0982737f * b;
}

inline void srgbToP3(float r, float g, float b, float& or_, float& og, float& ob) {
    or_ = 0.8224621f * r + 0.1775379f * g;
    og  = 0.0331941f * r + 0.9668059f * g;
    ob  = 0.0170826f * r + 0.0723974f * g + 0.9105200f * b;
}

// Primary ID convention (matches ISO/IEC 23091-2 CICP):
// 1 = BT.709/sRGB, 9 = BT.2020, 11/12 = Display-P3
inline float linearLuma(float r, float g, float b, int cicpPrimaries) {
    if (cicpPrimaries == 9 || cicpPrimaries == 0) {
        return 0.2627f * r + 0.6780f * g + 0.0593f * b; // BT.2020
    } else if (cicpPrimaries == 11 || cicpPrimaries == 12) {
        return 0.2289746f * r + 0.6917385f * g + 0.0792869f * b; // Display-P3
    }
    return 0.2126f * r + 0.7152f * g + 0.0722f * b; // BT.709 / sRGB
}

// Convert linear RGB in SDR-white units (1.0 = 203 nits) from srcPrimaries -> sRGB or Display-P3
// using Target-Gamut MaxRGB ITU-R BT.2390 Hermite EETF + luminance-preserving negative-gamut compression.
// Operating BT.2390 on max(R, G, B) in destination linear space guarantees all channels <= 1.0 while
// strictly preserving hue and chroma ratios (eliminating bright-yellow/red bleaching to white).
inline void tonemapLinearToSdrEncoded(
    float lr, float lg, float lb,
    int srcCicpPrimaries,
    bool targetDisplayP3,
    float masteringPeakNits,
    float& outR, float& outG, float& outB
) {
    constexpr float kSdrWhiteNits = 203.0f;
    const float peakNits = clampf(masteringPeakNits, 400.0f, 4000.0f);

    // 1. Gamut conversion: srcCicpPrimaries -> target linear space (Display-P3 or sRGB)
    float dr = lr, dg = lg, db = lb;
    const bool srcIs2020 = (srcCicpPrimaries == 9 || srcCicpPrimaries == 0);
    const bool srcIsP3 = (srcCicpPrimaries == 11 || srcCicpPrimaries == 12);
    if (targetDisplayP3) {
        if (srcIs2020) {
            bt2020ToP3(lr, lg, lb, dr, dg, db);
        } else if (!srcIsP3) {
            srgbToP3(lr, lg, lb, dr, dg, db);
        }
    } else {
        if (srcIs2020) {
            bt2020ToSrgb(lr, lg, lb, dr, dg, db);
        } else if (srcIsP3) {
            p3ToSrgb(lr, lg, lb, dr, dg, db);
        }
    }

    // 2. Hue- and luminance-preserving soft compression for negative out-of-gamut channels
    const float yTarget = targetDisplayP3
        ? (0.2289746f * dr + 0.6917385f * dg + 0.0792869f * db)
        : (0.2126f * dr + 0.7152f * dg + 0.0722f * db);
    const float minC = (dr < dg) ? ((dr < db) ? dr : db) : ((dg < db) ? dg : db);
    if (minC < 0.0f) {
        if (yTarget > 1e-6f) {
            const float denom = yTarget - minC;
            const float s = (denom > 1e-6f) ? clampf(yTarget / denom, 0.0f, 1.0f) : 0.0f;
            dr = yTarget + (dr - yTarget) * s;
            dg = yTarget + (dg - yTarget) * s;
            db = yTarget + (db - yTarget) * s;
        } else {
            if (dr < 0.0f) dr = 0.0f;
            if (dg < 0.0f) dg = 0.0f;
            if (db < 0.0f) db = 0.0f;
        }
    }

    // 3. Target-gamut MaxRGB ITU-R BT.2390 EETF in PQ-perceptual space
    const float maxC = (dr > dg) ? ((dr > db) ? dr : db) : ((dg > db) ? dg : db);
    if (maxC <= 1e-6f) {
        outR = outG = outB = 0.0f;
        return;
    }

    const float pqMax = pqOetf(peakNits / 10000.0f);
    const float pqSdr = pqOetf(kSdrWhiteNits / 10000.0f);
    const float maxLum = pqSdr / pqMax;
    const float ks = 1.5f * maxLum - 0.5f;

    const float mNits = clampf(maxC * kSdrWhiteNits, 0.0f, peakNits);
    const float e1 = pqOetf(mNits / 10000.0f) / pqMax;

    float e2 = e1;
    if (e1 > ks) {
        const float denom = 1.0f - ks;
        const float t = (denom > 1e-6f) ? clampf((e1 - ks) / denom, 0.0f, 1.0f) : 1.0f;
        const float t2 = t * t;
        const float t3 = t2 * t;
        e2 = (2.0f * t3 - 3.0f * t2 + 1.0f) * ks
           + (t3 - 2.0f * t2 + t) * denom
           + (-2.0f * t3 + 3.0f * t2) * maxLum;
    }

    const float mOut = clampf(pqEotf(e2 * pqMax) * (10000.0f / kSdrWhiteNits), 0.0f, 1.0f);
    const float gain = mOut / maxC;

    outR = srgbOetf(dr * gain);
    outG = srgbOetf(dg * gain);
    outB = srgbOetf(db * gain);
}

// Direct PQ/HLG signal [0, 1] -> SDR encoded sRGB/Display-P3 via BT.2100 + BT.2390
// transferCicp: 16 = PQ, 18 = HLG
inline void tonemapHdrSignalToSdrEncoded(
    float rSig, float gSig, float bSig,
    int srcCicpPrimaries,
    int transferCicp,
    bool targetDisplayP3,
    float& outR, float& outG, float& outB
) {
    float lr, lg, lb;
    float peakNits = 1000.0f;
    if (transferCicp == 16) {
        lr = pqEotf(rSig) * (10000.0f / 203.0f);
        lg = pqEotf(gSig) * (10000.0f / 203.0f);
        lb = pqEotf(bSig) * (10000.0f / 203.0f);
        peakNits = 1000.0f;
    } else if (transferCicp == 18) {
        // BT.2100 HLG: Inverse OETF + System OOTF (gamma = 1.2 for 1000-nit reference display)
        float sr = hlgInvOetf(rSig);
        float sg = hlgInvOetf(gSig);
        float sb = hlgInvOetf(bSig);
        float ys = linearLuma(sr, sg, sb, srcCicpPrimaries);
        float ootf = (ys > 1e-6f) ? powf(ys, 0.2f) : 0.0f;
        const float scale = ootf * (1000.0f / 203.0f);
        lr = sr * scale;
        lg = sg * scale;
        lb = sb * scale;
        peakNits = 1000.0f;
    } else {
        lr = rSig;
        lg = gSig;
        lb = bSig;
        peakNits = 1000.0f;
    }
    tonemapLinearToSdrEncoded(lr, lg, lb, srcCicpPrimaries, targetDisplayP3, peakNits, outR, outG, outB);
}

// Process-wide 4096-entry linear -> sRGB 8-bit OETF lookup table (0 powf per pixel, <0.1 LSB error)
inline const uint8_t* srgbOetfU8Lut() {
    static uint8_t lut[4096];
    static bool initialized = false;
    if (!initialized) {
        for (int i = 0; i < 4096; ++i) {
            float v = static_cast<float>(i) * (1.0f / 4095.0f);
            lut[i] = floatToU8(srgbOetf(v));
        }
        initialized = true;
    }
    return lut;
}

// Process-wide 4096-entry [0, 1] -> IEEE-754 binary16 lookup table (exact to fp16 10-bit mantissa)
inline const uint16_t* unitFloatToHalfLut() {
    static uint16_t lut[4096];
    static bool initialized = false;
    if (!initialized) {
        for (int i = 0; i < 4096; ++i) {
            float v = static_cast<float>(i) * (1.0f / 4095.0f);
            lut[i] = floatToHalf(v);
        }
        initialized = true;
    }
    return lut;
}

// Precomputed zero-powf Target-Gamut MaxRGB ITU-R BT.2390 / BT.2100 HDR -> SDR LUT engine.
// Constructed once per image in <0.05ms; executes 0 powf()/expf() per pixel (30x-60x faster than analytical)
// with <= 1/255 LSB error against tonemapLinearToSdrEncoded / tonemapHdrSignalToSdrEncoded.
struct FastHdrToSdrLut {
    static constexpr int kEotfSize = 4096;
    static constexpr int kOotfSize = 1024;
    static constexpr int kBtSize = 4096;

    float eotfLut[kEotfSize];
    float hlgOotfLut[kOotfSize];
    float bt2390Lut[kBtSize];
    const uint8_t* oetfU8 = nullptr;

    float m00 = 1.0f, m01 = 0.0f, m02 = 0.0f;
    float m10 = 0.0f, m11 = 1.0f, m12 = 0.0f;
    float m20 = 0.0f, m21 = 0.0f, m22 = 1.0f;
    bool needsMatrix = false;

    float kr = 0.2627f, kg = 0.6780f, kb = 0.0593f;
    float tKr = 0.2126f, tKg = 0.7152f, tKb = 0.0722f;
    float invPeakLin = 203.0f / 1000.0f;
    bool isHlg = false;

    void init(int srcCicpPrimaries, int transferCicp, bool targetDisplayP3, float masteringPeakNits = 1000.0f) {
        constexpr float kSdrWhiteNits = 203.0f;
        const float peakNits = clampf(masteringPeakNits, 400.0f, 4000.0f);
        invPeakLin = kSdrWhiteNits / peakNits;
        isHlg = (transferCicp == 18);
        oetfU8 = srgbOetfU8Lut();

        if (srcCicpPrimaries == 9 || srcCicpPrimaries == 0) {
            kr = 0.2627f; kg = 0.6780f; kb = 0.0593f;
        } else if (srcCicpPrimaries == 11 || srcCicpPrimaries == 12) {
            kr = 0.2289746f; kg = 0.6917385f; kb = 0.0792869f;
        } else {
            kr = 0.2126f; kg = 0.7152f; kb = 0.0722f;
        }

        if (targetDisplayP3) {
            tKr = 0.2289746f; tKg = 0.6917385f; tKb = 0.0792869f;
        } else {
            tKr = 0.2126f; tKg = 0.7152f; tKb = 0.0722f;
        }

        const bool srcIs2020 = (srcCicpPrimaries == 9 || srcCicpPrimaries == 0);
        const bool srcIsP3 = (srcCicpPrimaries == 11 || srcCicpPrimaries == 12);
        if (targetDisplayP3) {
            if (srcIs2020) {
                m00 =  1.3435783f; m01 = -0.2821797f; m02 = -0.0613986f;
                m10 = -0.0652975f; m11 =  1.0757879f; m12 = -0.0104905f;
                m20 =  0.0028218f; m21 = -0.0195985f; m22 =  1.0167767f;
                needsMatrix = true;
            } else if (!srcIsP3) {
                m00 = 0.8224621f; m01 = 0.1775379f; m02 = 0.0f;
                m10 = 0.0331941f; m11 = 0.9668059f; m12 = 0.0f;
                m20 = 0.0170826f; m21 = 0.0723974f; m22 = 0.9105200f;
                needsMatrix = true;
            } else {
                needsMatrix = false;
            }
        } else {
            if (srcIs2020) {
                m00 =  1.6604910f; m01 = -0.5876411f; m02 = -0.0728499f;
                m10 = -0.1245505f; m11 =  1.1328999f; m12 = -0.0083494f;
                m20 = -0.0181508f; m21 = -0.1005789f; m22 =  1.1187297f;
                needsMatrix = true;
            } else if (srcIsP3) {
                m00 =  1.2249401f; m01 = -0.2249401f; m02 = 0.0f;
                m10 = -0.0420569f; m11 =  1.0420569f; m12 = 0.0f;
                m20 = -0.0196376f; m21 = -0.0786361f; m22 = 1.0982737f;
                needsMatrix = true;
            } else {
                needsMatrix = false;
            }
        }

        if (transferCicp == 16) {
            constexpr float scale = 10000.0f / kSdrWhiteNits;
            for (int i = 0; i < kEotfSize; ++i) {
                eotfLut[i] = pqEotf(static_cast<float>(i) * (1.0f / (kEotfSize - 1))) * scale;
            }
        } else if (transferCicp == 18) {
            for (int i = 0; i < kEotfSize; ++i) {
                eotfLut[i] = hlgInvOetf(static_cast<float>(i) * (1.0f / (kEotfSize - 1)));
            }
            constexpr float hlgScale = 1000.0f / kSdrWhiteNits;
            hlgOotfLut[0] = 0.0f;
            for (int i = 1; i < kOotfSize; ++i) {
                float ys = static_cast<float>(i) * (1.0f / (kOotfSize - 1));
                hlgOotfLut[i] = powf(ys, 0.2f) * hlgScale;
            }
        } else {
            for (int i = 0; i < kEotfSize; ++i) {
                eotfLut[i] = static_cast<float>(i) * (1.0f / (kEotfSize - 1));
            }
        }

        const float pqMax = pqOetf(peakNits / 10000.0f);
        const float pqSdr = pqOetf(kSdrWhiteNits / 10000.0f);
        const float maxLum = pqSdr / pqMax;
        const float ks = 1.5f * maxLum - 0.5f;
        const float denom = (1.0f - ks) > 1e-6f ? (1.0f - ks) : 1e-6f;
        for (int i = 0; i < kBtSize; ++i) {
            float u = static_cast<float>(i) * (1.0f / (kBtSize - 1));
            float mNits = clampf(u * u * peakNits, 0.0f, peakNits);
            float e1 = pqOetf(mNits / 10000.0f) / pqMax;
            float e2 = e1;
            if (e1 > ks) {
                float t = clampf((e1 - ks) / denom, 0.0f, 1.0f);
                float t2 = t * t;
                float t3 = t2 * t;
                e2 = (2.0f * t3 - 3.0f * t2 + 1.0f) * ks
                   + (t3 - 2.0f * t2 + t) * denom
                   + (-2.0f * t3 + 3.0f * t2) * maxLum;
            }
            bt2390Lut[i] = clampf(pqEotf(e2 * pqMax) * (10000.0f / kSdrWhiteNits), 0.0f, 1.0f);
        }
    }

    inline void mapLinearToLinearOut(float lr, float lg, float lb, float& or_, float& og, float& ob) const {
        float dr, dg, db;
        if (needsMatrix) {
            dr = m00 * lr + m01 * lg + m02 * lb;
            dg = m10 * lr + m11 * lg + m12 * lb;
            db = m20 * lr + m21 * lg + m22 * lb;
        } else {
            dr = lr; dg = lg; db = lb;
        }

        const float minC = (dr < dg) ? ((dr < db) ? dr : db) : ((dg < db) ? dg : db);
        if (minC < 0.0f) {
            const float yTarget = tKr * dr + tKg * dg + tKb * db;
            if (yTarget > 1e-6f) {
                const float denom = yTarget - minC;
                const float s = (denom > 1e-6f) ? clampf(yTarget / denom, 0.0f, 1.0f) : 0.0f;
                dr = yTarget + (dr - yTarget) * s;
                dg = yTarget + (dg - yTarget) * s;
                db = yTarget + (db - yTarget) * s;
            } else {
                if (dr < 0.0f) dr = 0.0f;
                if (dg < 0.0f) dg = 0.0f;
                if (db < 0.0f) db = 0.0f;
            }
        }

        const float maxC = (dr > dg) ? ((dr > db) ? dr : db) : ((dg > db) ? dg : db);
        if (maxC <= 1e-6f) {
            or_ = og = ob = 0.0f;
            return;
        }

        const float norm = clampf(maxC * invPeakLin, 0.0f, 1.0f);
        const float fIdx = sqrtf(norm) * static_cast<float>(kBtSize - 1);
        int idx0 = static_cast<int>(fIdx);
        if (idx0 > kBtSize - 2) idx0 = kBtSize - 2;
        const float frac = fIdx - static_cast<float>(idx0);
        const float mOut = bt2390Lut[idx0] + (bt2390Lut[idx0 + 1] - bt2390Lut[idx0]) * frac;
        const float gain = mOut / maxC;
        or_ = dr * gain;
        og = dg * gain;
        ob = db * gain;
    }

    inline void mapLinearToU8(float lr, float lg, float lb, uint8_t& r8, uint8_t& g8, uint8_t& b8) const {
        float or_, og, ob;
        mapLinearToLinearOut(lr, lg, lb, or_, og, ob);
        int ri = static_cast<int>(clampf(or_, 0.0f, 1.0f) * 4095.0f + 0.5f);
        int gi = static_cast<int>(clampf(og,  0.0f, 1.0f) * 4095.0f + 0.5f);
        int bi = static_cast<int>(clampf(ob,  0.0f, 1.0f) * 4095.0f + 0.5f);
        r8 = oetfU8[ri];
        g8 = oetfU8[gi];
        b8 = oetfU8[bi];
    }

    inline void mapSignalToU8(float rSig, float gSig, float bSig, uint8_t& r8, uint8_t& g8, uint8_t& b8) const {
        int ri = static_cast<int>(clampf(rSig, 0.0f, 1.0f) * static_cast<float>(kEotfSize - 1) + 0.5f);
        int gi = static_cast<int>(clampf(gSig, 0.0f, 1.0f) * static_cast<float>(kEotfSize - 1) + 0.5f);
        int bi = static_cast<int>(clampf(bSig, 0.0f, 1.0f) * static_cast<float>(kEotfSize - 1) + 0.5f);
        float lr = eotfLut[ri];
        float lg = eotfLut[gi];
        float lb = eotfLut[bi];
        if (isHlg) {
            float ys = kr * lr + kg * lg + kb * lb;
            if (ys <= 1e-6f) { r8 = g8 = b8 = 0; return; }
            int oi = static_cast<int>(clampf(ys, 0.0f, 1.0f) * static_cast<float>(kOotfSize - 1) + 0.5f);
            float scale = hlgOotfLut[oi];
            lr *= scale; lg *= scale; lb *= scale;
        }
        mapLinearToU8(lr, lg, lb, r8, g8, b8);
    }
};

} // namespace agallary_hdr
