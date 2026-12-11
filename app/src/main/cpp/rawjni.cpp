#include <android/bitmap.h>
#include <android/log.h>
#include <jni.h>
#include <libraw/libraw.h>
#include <math.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <string>

#define LOG_TAG "AgallaryRawJni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

namespace {

LibRaw* gRaw = nullptr;

jobject createArgb8888Bitmap(JNIEnv* env, int w, int h, jobject configArgb8888) {
    if (w <= 0 || h <= 0 || !configArgb8888) return nullptr;
    jclass bmpCls = env->FindClass("android/graphics/Bitmap");
    if (!bmpCls) return nullptr;
    jmethodID createMid = env->GetStaticMethodID(
        bmpCls, "createBitmap",
        "(IILandroid/graphics/Bitmap$Config;)Landroid/graphics/Bitmap;"
    );
    if (!createMid) {
        env->DeleteLocalRef(bmpCls);
        return nullptr;
    }
    jobject bmp = env->CallStaticObjectMethod(bmpCls, createMid, w, h, configArgb8888);
    env->DeleteLocalRef(bmpCls);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return nullptr;
    }
    return bmp;
}

inline uint32_t packRgba8888(uint8_t r, uint8_t g, uint8_t b) {
    // Android ANDROID_BITMAP_FORMAT_RGBA_8888 native memory byte order: [R, G, B, A]
    return 0xFF000000u | (static_cast<uint32_t>(b) << 16) |
           (static_cast<uint32_t>(g) << 8) | static_cast<uint32_t>(r);
}

void writeImageToLockedPixels(
    const libraw_processed_image_t* img,
    uint8_t* dstBase,
    uint32_t dstStrideBytes,
    int dstW,
    int dstH
) {
    const int srcW = static_cast<int>(img->width);
    const int srcH = static_cast<int>(img->height);
    const int channels = static_cast<int>(img->colors);
    const uint8_t* srcData = img->data;

    if (dstW == srcW && dstH == srcH) {
        if (channels == 3) {
            for (int y = 0; y < dstH; ++y) {
                uint32_t* dstRow = reinterpret_cast<uint32_t*>(dstBase + static_cast<size_t>(y) * dstStrideBytes);
                const uint8_t* srcRow = srcData + static_cast<size_t>(y) * static_cast<size_t>(srcW) * 3u;
                for (int x = 0; x < dstW; ++x) {
                    const size_t p = static_cast<size_t>(x) * 3u;
                    dstRow[x] = packRgba8888(srcRow[p], srcRow[p + 1], srcRow[p + 2]);
                }
            }
        } else {
            for (int y = 0; y < dstH; ++y) {
                uint32_t* dstRow = reinterpret_cast<uint32_t*>(dstBase + static_cast<size_t>(y) * dstStrideBytes);
                const uint8_t* srcRow = srcData + static_cast<size_t>(y) * static_cast<size_t>(srcW);
                for (int x = 0; x < dstW; ++x) {
                    const uint8_t v = srcRow[x];
                    dstRow[x] = packRgba8888(v, v, v);
                }
            }
        }
        return;
    }

    // High-quality area-average box downscale in C++ native memory (zero aliasing / moire)
    const double scaleX = static_cast<double>(srcW) / static_cast<double>(dstW);
    const double scaleY = static_cast<double>(srcH) / static_cast<double>(dstH);
    for (int dy = 0; dy < dstH; ++dy) {
        int sy0 = static_cast<int>(floor(dy * scaleY));
        int sy1 = static_cast<int>(ceil((dy + 1) * scaleY));
        if (sy0 < 0) sy0 = 0;
        if (sy1 > srcH) sy1 = srcH;
        if (sy1 <= sy0) sy1 = sy0 + 1;

        uint32_t* dstRow = reinterpret_cast<uint32_t*>(dstBase + static_cast<size_t>(dy) * dstStrideBytes);
        for (int dx = 0; dx < dstW; ++dx) {
            int sx0 = static_cast<int>(floor(dx * scaleX));
            int sx1 = static_cast<int>(ceil((dx + 1) * scaleX));
            if (sx0 < 0) sx0 = 0;
            if (sx1 > srcW) sx1 = srcW;
            if (sx1 <= sx0) sx1 = sx0 + 1;

            uint64_t sumR = 0, sumG = 0, sumB = 0;
            const uint64_t cnt = static_cast<uint64_t>(sy1 - sy0) * static_cast<uint64_t>(sx1 - sx0);
            if (channels == 3) {
                for (int sy = sy0; sy < sy1; ++sy) {
                    const uint8_t* sRow = srcData + static_cast<size_t>(sy) * static_cast<size_t>(srcW) * 3u;
                    for (int sx = sx0; sx < sx1; ++sx) {
                        const size_t p = static_cast<size_t>(sx) * 3u;
                        sumR += sRow[p];
                        sumG += sRow[p + 1];
                        sumB += sRow[p + 2];
                    }
                }
            } else {
                for (int sy = sy0; sy < sy1; ++sy) {
                    const uint8_t* sRow = srcData + static_cast<size_t>(sy) * static_cast<size_t>(srcW);
                    for (int sx = sx0; sx < sx1; ++sx) {
                        const uint8_t v = sRow[sx];
                        sumR += v;
                        sumG += v;
                        sumB += v;
                    }
                }
            }
            const uint64_t half = cnt >> 1;
            dstRow[dx] = packRgba8888(
                static_cast<uint8_t>((sumR + half) / cnt),
                static_cast<uint8_t>((sumG + half) / cnt),
                static_cast<uint8_t>((sumB + half) / cnt)
            );
        }
    }
}

} // namespace

extern "C" JNIEXPORT jint JNICALL
Java_com_agallary_decode_RawDecoderNative_nativeOpen(
    JNIEnv* env, jobject /*thiz*/, jstring jPath, jboolean halfSize
) {
    if (gRaw) {
        gRaw->recycle();
        delete gRaw;
        gRaw = nullptr;
    }
    if (!jPath) return -1;
    const char* path = env->GetStringUTFChars(jPath, nullptr);
    if (!path) return -1;

    gRaw = new LibRaw();
    gRaw->imgdata.params.half_size = (halfSize == JNI_TRUE) ? 1 : 0;
    gRaw->imgdata.params.use_camera_wb = 1;
    gRaw->imgdata.params.output_bps = 8;
    gRaw->imgdata.params.output_color = 1; // sRGB
    gRaw->imgdata.params.no_auto_bright = 0;
    gRaw->imgdata.params.user_qual = 3; // AHD high-quality demosaic

    int rc = gRaw->open_file(path);
    env->ReleaseStringUTFChars(jPath, path);
    if (rc != LIBRAW_SUCCESS) {
        gRaw->recycle();
        delete gRaw;
        gRaw = nullptr;
        return rc;
    }
    return 0;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_agallary_decode_RawDecoderNative_nativeWidth(JNIEnv*, jobject) {
    if (!gRaw) return 0;
    const auto& s = gRaw->imgdata.sizes;
    // Always return un-halved true sensor display width (never double-halved when half_size=1)
    const bool swapped = (s.flip == 5 || s.flip == 6);
    const int rawW = s.width > 0 ? static_cast<int>(s.width) : static_cast<int>(s.iwidth);
    const int rawH = s.height > 0 ? static_cast<int>(s.height) : static_cast<int>(s.iheight);
    return static_cast<jint>(swapped ? rawH : rawW);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_agallary_decode_RawDecoderNative_nativeHeight(JNIEnv*, jobject) {
    if (!gRaw) return 0;
    const auto& s = gRaw->imgdata.sizes;
    const bool swapped = (s.flip == 5 || s.flip == 6);
    const int rawW = s.width > 0 ? static_cast<int>(s.width) : static_cast<int>(s.iwidth);
    const int rawH = s.height > 0 ? static_cast<int>(s.height) : static_cast<int>(s.iheight);
    return static_cast<jint>(swapped ? rawW : rawH);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_agallary_decode_RawDecoderNative_nativeColors(JNIEnv*, jobject) {
    if (!gRaw) return 0;
    return static_cast<jint>(gRaw->imgdata.idata.colors);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_agallary_decode_RawDecoderNative_nativeBitsPerSample(JNIEnv*, jobject) {
    if (!gRaw) return 0;
    unsigned m = gRaw->imgdata.color.maximum;
    if (m > 16383u) return 16;
    if (m > 4095u) return 14;
    if (m > 1023u) return 12;
    if (m > 255u) return 10;
    return 8;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_agallary_decode_RawDecoderNative_nativeCameraModel(JNIEnv* env, jobject) {
    if (!gRaw) return nullptr;
    std::string make(gRaw->imgdata.idata.make);
    std::string model(gRaw->imgdata.idata.model);
    std::string full;
    if (!make.empty() && !model.empty()) {
        if (model.find(make) == 0) full = model;
        else full = make + " " + model;
    } else {
        full = !model.empty() ? model : make;
    }
    if (full.empty()) return nullptr;
    return env->NewStringUTF(full.c_str());
}

/**
 * Direct-to-Bitmap zero-Java-heap LibRaw decode:
 * Demosaics in native memory and writes directly into a locked ARGB_8888 Bitmap.
 * Only downscales (via crisp area-averaging) when pixel count exceeds maxTargetPixels.
 * Populates jOutWH = [memImgW, memImgH, dstW, dstH] (supports len >= 2).
 */
extern "C" JNIEXPORT jobject JNICALL
Java_com_agallary_decode_RawDecoderNative_nativeDecodeToBitmap(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong maxTargetPixels,
    jobject configArgb8888,
    jintArray jOutWH
) {
    if (!gRaw || !configArgb8888) return nullptr;

    int rc = gRaw->unpack();
    if (rc != LIBRAW_SUCCESS) {
        LOGW("LibRaw unpack failed: rc=%d", rc);
        return nullptr;
    }
    rc = gRaw->dcraw_process();
    if (rc != LIBRAW_SUCCESS) {
        LOGW("LibRaw dcraw_process failed: rc=%d", rc);
        return nullptr;
    }

    int err = 0;
    libraw_processed_image_t* img = gRaw->dcraw_make_mem_image(&err);
    if (!img || err != LIBRAW_SUCCESS) {
        if (img) LibRaw::dcraw_clear_mem(img);
        LOGW("LibRaw dcraw_make_mem_image failed: err=%d", err);
        return nullptr;
    }
    if (img->type != LIBRAW_IMAGE_BITMAP || img->bits != 8 ||
        (img->colors != 3 && img->colors != 1) || img->width == 0 || img->height == 0) {
        LOGW("Unsupported LibRaw mem image: type=%d colors=%d bits=%d %ux%u",
             img->type, img->colors, img->bits, img->width, img->height);
        LibRaw::dcraw_clear_mem(img);
        return nullptr;
    }

    const int srcW = static_cast<int>(img->width);
    const int srcH = static_cast<int>(img->height);
    int dstW = srcW;
    int dstH = srcH;
    const int64_t totalPx = static_cast<int64_t>(srcW) * static_cast<int64_t>(srcH);
    if (maxTargetPixels > 0 && totalPx > maxTargetPixels) {
        const double scale = sqrt(static_cast<double>(maxTargetPixels) / static_cast<double>(totalPx));
        dstW = static_cast<int>(floor(srcW * scale));
        dstH = static_cast<int>(floor(srcH * scale));
        if (dstW < 1) dstW = 1;
        if (dstH < 1) dstH = 1;
        if (dstW > srcW) dstW = srcW;
        if (dstH > srcH) dstH = srcH;
    }

    jobject bmp = createArgb8888Bitmap(env, dstW, dstH, configArgb8888);
    if (!bmp) {
        LibRaw::dcraw_clear_mem(img);
        LOGW("Bitmap.createBitmap(%dx%d) failed", dstW, dstH);
        return nullptr;
    }

    AndroidBitmapInfo bInfo;
    void* pixels = nullptr;
    if (AndroidBitmap_getInfo(env, bmp, &bInfo) != ANDROID_BITMAP_RESULT_SUCCESS ||
        AndroidBitmap_lockPixels(env, bmp, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS ||
        !pixels) {
        LibRaw::dcraw_clear_mem(img);
        LOGW("AndroidBitmap_lockPixels failed for %dx%d", dstW, dstH);
        return nullptr;
    }

    writeImageToLockedPixels(
        img,
        reinterpret_cast<uint8_t*>(pixels),
        bInfo.stride,
        dstW,
        dstH
    );

    AndroidBitmap_unlockPixels(env, bmp);
    LibRaw::dcraw_clear_mem(img);

    if (jOutWH) {
        const jsize outLen = env->GetArrayLength(jOutWH);
        if (outLen >= 4) {
            jint wh4[4] = {srcW, srcH, dstW, dstH};
            env->SetIntArrayRegion(jOutWH, 0, 4, wh4);
        } else if (outLen >= 2) {
            jint wh2[2] = {srcW, srcH};
            env->SetIntArrayRegion(jOutWH, 0, 2, wh2);
        }
    }
    LOGI("LibRaw direct-to-bitmap OK: mem=%dx%d -> dst=%dx%d", srcW, srcH, dstW, dstH);
    return bmp;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_agallary_decode_RawDecoderNative_nativeDecodeToRgb(
    JNIEnv* env, jobject /*thiz*/, jbyteArray jRgb, jintArray jOutWH
) {
    if (!gRaw || !jRgb || !jOutWH) return -1;

    int rc = gRaw->unpack();
    if (rc != LIBRAW_SUCCESS) return rc < 0 ? rc : -rc;

    rc = gRaw->dcraw_process();
    if (rc != LIBRAW_SUCCESS) return rc < 0 ? rc : -rc;

    int err = 0;
    libraw_processed_image_t* img = gRaw->dcraw_make_mem_image(&err);
    if (!img || err != LIBRAW_SUCCESS) {
        if (img) LibRaw::dcraw_clear_mem(img);
        return err < 0 ? err : -2;
    }
    if (img->type != LIBRAW_IMAGE_BITMAP || img->colors != 3 || img->bits != 8) {
        LibRaw::dcraw_clear_mem(img);
        return -3;
    }

    const size_t need = static_cast<size_t>(img->width) * static_cast<size_t>(img->height) * 3u;
    const jsize cap = env->GetArrayLength(jRgb);
    if (need == 0 || static_cast<size_t>(cap) < need) {
        LOGW("rgb buffer too small: cap=%d need=%zu", static_cast<int>(cap), need);
        LibRaw::dcraw_clear_mem(img);
        return -4;
    }

    env->SetByteArrayRegion(jRgb, 0, static_cast<jsize>(need), reinterpret_cast<const jbyte*>(img->data));
    jint wh[2] = {static_cast<jint>(img->width), static_cast<jint>(img->height)};
    env->SetIntArrayRegion(jOutWH, 0, 2, wh);
    LibRaw::dcraw_clear_mem(img);
    return 0;
}

extern "C" JNIEXPORT void JNICALL
Java_com_agallary_decode_RawDecoderNative_nativeClose(JNIEnv*, jobject) {
    if (gRaw) {
        gRaw->recycle();
        delete gRaw;
        gRaw = nullptr;
    }
}
