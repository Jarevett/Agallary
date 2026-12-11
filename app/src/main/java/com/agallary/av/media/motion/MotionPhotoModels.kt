package com.agallary.av.media

/**
 * 单文件实况照片（Motion Photo / Live Photo）品牌归属。
 * 严格限定单文件嵌入式封装（JPEG / HEIC / AVIF），不包含双文件 sidecar 配对。
 */
enum class MotionPhotoBrand(val displayName: String) {
    GOOGLE_PIXEL("Google Pixel / 标准"),
    OPPO("OPPO / OnePlus / Realme"),
    VIVO("vivo / iQOO"),
    SAMSUNG("三星 Galaxy"),
    XIAOMI("小米 / Redmi / POCO"),
    HUAWEI("华为"),
    HONOR("荣耀"),
    GENERIC("通用实况")
}

/**
 * 实况照片封装协议标识（用于解耦策略遥测与「更多信息」展示）。
 */
enum class MotionPhotoProtocol {
    GOOGLE_MOTION_V2,
    GOOGLE_MICROVIDEO_V1,
    GOOGLE_MPVD_HEIC,
    OPPO_OLIVE_V2,
    OPPO_OLIVE_HEIC,
    VIVO_SINGLE_V2,
    VIVO_SINGLE_HEIC,
    SAMSUNG_SEF_JPEG,
    SAMSUNG_MPVD_SEFD_HEIC,
    SAMSUNG_SEFD_LEGACY_HEIC,
    XIAOMI_HYPEROS_V2,
    XIAOMI_MICROVIDEO_V1,
    XIAOMI_HYPEROS_HEIC,
    HUAWEI_LIVE_FOOTER,
    HUAWEI_HEIC_FREE_LIVE,
    HONOR_LIVE_FOOTER,
    HONOR_HEIC_FREE_LIVE,
    GENERIC_TAIL_SCAN
}
