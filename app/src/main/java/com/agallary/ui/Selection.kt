package com.agallary.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.agallary.data.Album
import com.agallary.data.FolderEntry
import com.agallary.data.MediaItem
import com.agallary.util.AppLog

/**
 * 多选状态（支持 R4-6 快速范围多选）。
 *
 * 放在导航层持有，时间轴 / 媒体库详情 / 文件夹详情 / 音频共用同一份选择集。
 * · [rangeMode] 为 true 时，点击目标媒体 B 会一次性选中锚点 A 与 B（含两端）之间的全部媒体并自动关闭连选态；
 * · [rangeAnchorKey] / [rangeAnchorPosition] 记录最近选中的条目，退出多选自动清空。
 */
class SelectionController {
    val map = mutableStateMapOf<String, MediaItem>()
    var active by mutableStateOf(false)
        private set

    /** 是否处于「多选」范围连选激活态（R4-6） */
    var rangeMode by mutableStateOf(false)
        private set

    /** 范围连选的锚点条目 key（选中第一张或最近选中的那张） */
    var rangeAnchorKey by mutableStateOf<String?>(null)
        private set

    /** 范围连选的锚点绝对位置（索引视图跨未加载页时可直接用位置查闭区间） */
    var rangeAnchorPosition by mutableStateOf<Int?>(null)
        private set

    val count: Int get() = map.size
    val items: List<MediaItem> get() = map.values.toList()

    fun enter(item: MediaItem, position: Int? = null) {
        active = true
        map[item.key] = item
        rangeAnchorKey = item.key
        rangeAnchorPosition = position
        rangeMode = false
    }

    fun toggle(item: MediaItem, position: Int? = null) {
        if (map.containsKey(item.key)) {
            map.remove(item.key)
            if (rangeAnchorKey == item.key) {
                rangeAnchorKey = map.keys.lastOrNull()
                rangeAnchorPosition = null
            }
        } else {
            map[item.key] = item
            rangeAnchorKey = item.key
            rangeAnchorPosition = position
        }
        if (map.isEmpty()) clear()
    }

    fun toggleRangeMode() {
        if (!active || map.isEmpty()) {
            rangeMode = false
            return
        }
        rangeMode = !rangeMode
        AppLog.i("[Select] 范围多选=${rangeMode} anchor=$rangeAnchorKey pos=$rangeAnchorPosition")
    }

    fun exitRangeMode() {
        rangeMode = false
    }

    /** 选中一段闭区间媒体并自动退出范围连选态（保留多选态便于继续浏览或操作） */
    fun selectRange(rangeItems: List<MediaItem>, endItem: MediaItem? = null, endPosition: Int? = null) {
        if (rangeItems.isNotEmpty()) {
            active = true
            rangeItems.forEach { map[it.key] = it }
        }
        if (endItem != null) {
            rangeAnchorKey = endItem.key
            rangeAnchorPosition = endPosition
        }
        rangeMode = false
    }

    /**
     * 顺序列表中的多选点击处理（适用于音频、最近删除、隐藏媒体、书签、自建媒体库及兜底网格）：
     * 处于范围连选态时自动连选锚点与 [index] 之间（含两端）的全部媒体，否则普通反选。
     */
    fun handleListClick(
        list: List<MediaItem>,
        index: Int,
        item: MediaItem,
        scene: String = "list"
    ) {
        if (rangeMode) {
            val anchorIdx = rangeAnchorKey?.let { ak -> list.indexOfFirst { it.key == ak } }
                ?.takeIf { it >= 0 }
                ?: rangeAnchorPosition?.takeIf { it in list.indices }
            if (anchorIdx != null && index in list.indices) {
                val lo = minOf(anchorIdx, index)
                val hi = maxOf(anchorIdx, index)
                val slice = list.subList(lo, hi + 1)
                selectRange(slice, endItem = item, endPosition = index)
                AppLog.i("[Select] 范围多选($scene) [$lo..$hi] 新增/覆盖=${slice.size} 总已选=$count")
                return
            }
            rangeMode = false
        }
        toggle(item, position = index)
    }

    fun selectAll(items: List<MediaItem>) {
        active = true
        items.forEach { map[it.key] = it }
        rangeMode = false
    }

    fun clear() {
        map.clear()
        active = false
        rangeMode = false
        rangeAnchorKey = null
        rangeAnchorPosition = null
    }
}

/** 媒体库可多选条目的统一键（用于跨「我的组合」与「文件夹」的「多选」范围连选，2.4.0） */
sealed interface LibraryEntryKey {
    data class AlbumKey(val id: Long) : LibraryEntryKey
    data class FolderKey(val bucketId: Long) : LibraryEntryKey
}

/** 纯 Kotlin 媒体库范围连选计算器（2.4.0，纯 JVM 可单测） */
object LibraryRangeSelector {
    fun computeClosedRange(
        ordered: List<LibraryEntryKey>,
        anchor: LibraryEntryKey?,
        clicked: LibraryEntryKey
    ): List<LibraryEntryKey> {
        if (anchor == null || ordered.isEmpty()) return emptyList()
        val aIdx = ordered.indexOf(anchor)
        val cIdx = ordered.indexOf(clicked)
        if (aIdx < 0 || cIdx < 0) return emptyList()
        val lo = minOf(aIdx, cIdx)
        val hi = maxOf(aIdx, cIdx)
        return ordered.subList(lo, hi + 1)
    }
}

/**
 * 媒体库多选控制器（2.3.0 / 2.4.0 支持「多选」范围连选）：
 * 支持在「媒体库」首页长按选中「我的组合」与「文件夹」，复用与时间轴完全一致的毛玻璃顶栏/底栏交互。
 */
class LibrarySelectionController {
    val selectedAlbums = mutableStateMapOf<Long, Album>()
    val selectedFolders = mutableStateMapOf<Long, FolderEntry>()
    var active by mutableStateOf(false)
        private set

    /** 是否处于「多选」范围连选激活态（2.4.0） */
    var rangeMode by mutableStateOf(false)
        private set

    /** 范围连选锚点（最近一次选中的组合或文件夹） */
    var rangeAnchorKey by mutableStateOf<LibraryEntryKey?>(null)
        private set

    val count: Int get() = selectedAlbums.size + selectedFolders.size
    val hasAlbums: Boolean get() = selectedAlbums.isNotEmpty()
    val hasFolders: Boolean get() = selectedFolders.isNotEmpty()
    val onlyAlbums: Boolean get() = hasAlbums && !hasFolders
    val onlyFolders: Boolean get() = hasFolders && !hasAlbums

    val albums: List<Album> get() = selectedAlbums.values.toList()
    val folders: List<FolderEntry> get() = selectedFolders.values.toList()
    val albumIds: Set<Long> get() = selectedAlbums.keys.toSet()
    val folderBucketIds: Set<Long> get() = selectedFolders.keys.toSet()

    /** 快速估算的已选媒体总数（精确去重总数由 ViewModel 异步计算后校准） */
    val estimatedMediaCount: Int
        get() = selectedAlbums.values.sumOf { it.count } + selectedFolders.values.sumOf { it.count }

    fun isAlbumSelected(id: Long): Boolean = selectedAlbums.containsKey(id)
    fun isFolderSelected(bucketId: Long): Boolean = selectedFolders.containsKey(bucketId)

    fun enterAlbum(album: Album) {
        active = true
        selectedAlbums[album.id] = album
        rangeAnchorKey = LibraryEntryKey.AlbumKey(album.id)
        rangeMode = false
    }

    fun toggleAlbum(album: Album) {
        val key = LibraryEntryKey.AlbumKey(album.id)
        if (selectedAlbums.containsKey(album.id)) {
            selectedAlbums.remove(album.id)
            if (rangeAnchorKey == key) {
                rangeAnchorKey = fallbackAnchor()
            }
        } else {
            active = true
            selectedAlbums[album.id] = album
            rangeAnchorKey = key
        }
        if (selectedAlbums.isEmpty() && selectedFolders.isEmpty()) clear()
    }

    fun enterFolder(folder: FolderEntry) {
        active = true
        selectedFolders[folder.bucketId] = folder
        rangeAnchorKey = LibraryEntryKey.FolderKey(folder.bucketId)
        rangeMode = false
    }

    fun toggleFolder(folder: FolderEntry) {
        val key = LibraryEntryKey.FolderKey(folder.bucketId)
        if (selectedFolders.containsKey(folder.bucketId)) {
            selectedFolders.remove(folder.bucketId)
            if (rangeAnchorKey == key) {
                rangeAnchorKey = fallbackAnchor()
            }
        } else {
            active = true
            selectedFolders[folder.bucketId] = folder
            rangeAnchorKey = key
        }
        if (selectedAlbums.isEmpty() && selectedFolders.isEmpty()) clear()
    }

    fun toggleRangeMode() {
        if (!active || count < 1) {
            rangeMode = false
            return
        }
        if (rangeAnchorKey == null) rangeAnchorKey = fallbackAnchor()
        rangeMode = !rangeMode
        AppLog.i("[Select] 媒体库范围多选=$rangeMode anchor=$rangeAnchorKey")
    }

    fun exitRangeMode() {
        rangeMode = false
    }

    /** 多选模式下点击某个组合或文件夹：处于范围连选态时选中锚点与点击项（含两端）之间全部条目并自动关闭连选态 */
    fun handleEntryClick(
        orderedAlbums: List<Album>,
        orderedFolders: List<FolderEntry>,
        clicked: LibraryEntryKey
    ) {
        if (rangeMode) {
            val ordered = ArrayList<LibraryEntryKey>(orderedAlbums.size + orderedFolders.size).apply {
                orderedAlbums.forEach { add(LibraryEntryKey.AlbumKey(it.id)) }
                orderedFolders.forEach { add(LibraryEntryKey.FolderKey(it.bucketId)) }
            }
            val slice = LibraryRangeSelector.computeClosedRange(ordered, rangeAnchorKey, clicked)
            if (slice.isNotEmpty()) {
                val albumMap = orderedAlbums.associateBy { it.id }
                val folderMap = orderedFolders.associateBy { it.bucketId }
                active = true
                for (entry in slice) {
                    when (entry) {
                        is LibraryEntryKey.AlbumKey -> albumMap[entry.id]?.let { selectedAlbums[entry.id] = it }
                        is LibraryEntryKey.FolderKey -> folderMap[entry.bucketId]?.let { selectedFolders[entry.bucketId] = it }
                    }
                }
                rangeAnchorKey = clicked
                rangeMode = false
                AppLog.i("[Select] 媒体库范围多选命中=${slice.size} 总已选=$count")
                return
            }
            rangeMode = false
        }
        when (clicked) {
            is LibraryEntryKey.AlbumKey -> orderedAlbums.firstOrNull { it.id == clicked.id }?.let { toggleAlbum(it) }
            is LibraryEntryKey.FolderKey -> orderedFolders.firstOrNull { it.bucketId == clicked.bucketId }?.let { toggleFolder(it) }
        }
    }

    private fun fallbackAnchor(): LibraryEntryKey? =
        selectedAlbums.keys.lastOrNull()?.let { LibraryEntryKey.AlbumKey(it) }
            ?: selectedFolders.keys.lastOrNull()?.let { LibraryEntryKey.FolderKey(it) }

    fun selectAll(albumsList: List<Album>, foldersList: List<FolderEntry>) {
        if (albumsList.isEmpty() && foldersList.isEmpty()) return
        active = true
        albumsList.forEach { selectedAlbums[it.id] = it }
        foldersList.forEach { selectedFolders[it.bucketId] = it }
        rangeMode = false
    }

    /** 底层数据刷新后同步最新计数并移除已不存在的项 */
    fun syncWith(albumsList: List<Album>, foldersList: List<FolderEntry>) {
        if (!active) return
        val albumMap = albumsList.associateBy { it.id }
        val folderMap = foldersList.associateBy { it.bucketId }
        val staleAlbums = selectedAlbums.keys.filter { it !in albumMap }
        staleAlbums.forEach { selectedAlbums.remove(it) }
        selectedAlbums.keys.toList().forEach { id -> albumMap[id]?.let { selectedAlbums[id] = it } }

        val staleFolders = selectedFolders.keys.filter { it !in folderMap }
        staleFolders.forEach { selectedFolders.remove(it) }
        selectedFolders.keys.toList().forEach { bid -> folderMap[bid]?.let { selectedFolders[bid] = it } }

        if (selectedAlbums.isEmpty() && selectedFolders.isEmpty()) clear()
    }

    fun clear() {
        selectedAlbums.clear()
        selectedFolders.clear()
        active = false
        rangeMode = false
        rangeAnchorKey = null
    }
}
