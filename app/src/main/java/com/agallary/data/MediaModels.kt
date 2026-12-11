package com.agallary.data

import android.content.ContentUris
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.runtime.Immutable

/** 媒体大类。MediaStore 的 media_type：1=图片，2=音频，3=视频（不是 4）。 */
enum class MediaKind {
    IMAGE, VIDEO, AUDIO;

    companion object {
        fun of(type: Int): MediaKind? = when (type) {
            MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE -> IMAGE
            MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO -> VIDEO
            MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO -> AUDIO
            else -> null
        }
    }
}

/** 时间轴筛选：全部（图片+视频+音频）/ 照片视频 / 音频 */
enum class TimelineFilter(val label: String) {
    ALL("全部"),
    VISUAL("照片视频"),
    AUDIO("音频")
}

/**
 * 相册里的一条媒体。
 *
 * 刻意不持有 Bitmap / 不持有 Cursor：列表可能有几万条，只在需要显示时才解码。
 * [uri] 是带 volume 的完整地址（SD 卡也能正确定位）；[key] 用于去重与选中态。
 *
 * 标 @Immutable：所有字段都是只读值（Uri 本身不可变），Compose 才能在网格滚动时
 * 跳过参数没变的格子；否则 android.net.Uri 被判为"不稳定"，每个格子每次都重组。
 */
@androidx.compose.runtime.Immutable
data class MediaItem(
    val uri: Uri,
    val id: Long,
    val volume: String,
    val name: String,
    val mime: String,
    val kind: MediaKind,
    val dateTaken: Long,
    val dateAdded: Long,
    val durationMs: Long,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
    val bucketId: Long,
    val bucketName: String,
    val relativePath: String,
    val isFavorite: Boolean,
    /** MediaStore 的 _data 绝对路径；全盘扫描去重与本地文件比对用 */
    val path: String = "",
    /** MediaStore 原始 media_type（1 图片 / 2 音频 / 3 视频 / 0 其它）；-1 表示不是来自 MediaStore */
    val mediaType: Int = -1,
    /** date_modified（秒）；缩略图缓存失效判断用 */
    val dateModified: Long = 0L,
    /** generation_modified（API 30+）；0 表示没有 */
    val generationModified: Long = 0L
) {
    /** 存成字段：网格的 item key、选中态查询每帧都要用，不能每次拼一个新字符串 */
    val key: String = "$volume:$id"

    /** 懒缓存网格缩略图 cacheKey，避免每次 draw/enqueue 拼接长字符串 */
    @Volatile
    internal var cachedGridThumbKeyPx: Int = -1
    @Volatile
    internal var cachedGridThumbKey: String? = null

    /** 时间流与分组用的时间：拍摄时间缺失时退回添加时间 */
    val timelineTime: Long get() = if (dateTaken > 0) dateTaken else dateAdded

    val isVideo: Boolean get() = kind == MediaKind.VIDEO
    val isAudio: Boolean get() = kind == MediaKind.AUDIO
    val isImage: Boolean get() = kind == MediaKind.IMAGE

    /** 文件所在目录（展示用） */
    val folderPath: String get() = relativePath.trimEnd('/')
}

/** 文件夹聚合项 */
@Immutable
data class FolderEntry(
    val bucketId: Long,
    val name: String,
    val path: String,
    val count: Int,
    val cover: MediaItem?
)

/** 嵌套媒体库类型：另一个「我的组合」或「文件夹」 */
enum class NestedLibraryType { ALBUM, FOLDER }

/** 「我的组合」中记录的一条嵌套媒体库引用 */
@Immutable
data class NestedLibraryRef(
    val parentAlbumId: Long,
    val targetType: NestedLibraryType,
    val targetId: Long,
    val targetName: String = "",
    val addedAt: Long = 0L
)

/** 解析后的嵌套媒体库卡片信息（供「我的组合」详情页顶部单行展示） */
@Immutable
data class ResolvedNestedLibrary(
    val ref: NestedLibraryRef,
    val name: String,
    val count: Int,
    val coverUri: String?,
    val coverIsAudio: Boolean = false
)

/** 用户「我的组合」（原自建媒体库） */
@Immutable
data class Album(
    val id: Long,
    val name: String,
    val coverUri: String?,
    val count: Int,
    val createdAt: Long,
    /** 封面条目是否为音频（纯音频媒体库显示音符图标占位，不请求缩略图） */
    val coverIsAudio: Boolean = false,
    /** 直接嵌套的子媒体库数量（子组合 + 文件夹） */
    val nestedCount: Int = 0
)

/** 搜索条件 */
@Immutable
data class SearchFilter(
    val query: String = "",
    val fromDate: Long? = null,
    val toDate: Long? = null,
    val kind: MediaKind? = null
) {
    val isEmpty: Boolean get() = query.isBlank() && fromDate == null && toDate == null && kind == null
}

/** 把 MediaStore 里的 volume + id 还原成可直接打开的 Uri */
fun mediaUri(volume: String, id: Long): Uri {
    val collection = MediaStore.Files.getContentUri(volume.ifBlank { MediaStore.VOLUME_EXTERNAL })
    return ContentUris.withAppendedId(collection, id)
}

/**
 * 缩略图用的 Uri。
 *
 * MediaProvider 只为 images/media、video/media 的条目提供系统缩略图（有持久缓存）；
 * 拿 files 集合的 Uri 去 loadThumbnail，图片会退化成整图采样解码，
 * 视频会一路失败到 MediaMetadataRetriever 抽帧。
 * media_type=0 的 JXL/TIF/SVG 在 images 表里没有行，必须保留 files Uri。
 */
val MediaItem.thumbUri: Uri
    get() {
        if (volume == HiddenVault.VAULT_VOLUME && path.isNotBlank()) {
            return Uri.fromFile(java.io.File(path))
        }
        val v = volume.ifBlank { MediaStore.VOLUME_EXTERNAL_PRIMARY }
        return when (mediaType) {
            MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE ->
                ContentUris.withAppendedId(MediaStore.Images.Media.getContentUri(v), id)
            MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO ->
                ContentUris.withAppendedId(MediaStore.Video.Media.getContentUri(v), id)
            else -> uri
        }
    }

/**
 * 删除 / 回收站要用的「媒体集合」Uri。
 *
 * MediaStore.createDeleteRequest / createTrashRequest 只认 images/media、video/media、
 * audio/media 这几种集合地址；传 files 的 Uri 会抛
 * "All requested items must be Media items"（实测 API 34）。
 */
fun MediaItem.collectionUri(): Uri {
    val v = volume.ifBlank { MediaStore.VOLUME_EXTERNAL_PRIMARY }
    val collection = when (kind) {
        MediaKind.IMAGE -> MediaStore.Images.Media.getContentUri(v)
        MediaKind.VIDEO -> MediaStore.Video.Media.getContentUri(v)
        MediaKind.AUDIO -> MediaStore.Audio.Media.getContentUri(v)
    }
    return ContentUris.withAppendedId(collection, id)
}
