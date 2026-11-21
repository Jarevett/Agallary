package com.agallary.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.agallary.data.MediaItem

/**
 * 多选状态。
 *
 * 放在导航层持有，时间流 / 相簿详情 / 文件夹详情共用同一份选择集，
 * 避免"切个页签选择就丢了"这种低级问题。
 */
class SelectionController {
    val map = mutableStateMapOf<String, MediaItem>()
    var active by mutableStateOf(false)
        private set

    val count: Int get() = map.size
    val items: List<MediaItem> get() = map.values.toList()

    fun enter(item: MediaItem) {
        active = true
        map[item.key] = item
    }

    fun toggle(item: MediaItem) {
        if (map.containsKey(item.key)) map.remove(item.key) else map[item.key] = item
        if (map.isEmpty()) active = false
    }

    fun selectAll(items: List<MediaItem>) {
        active = true
        items.forEach { map[it.key] = it }
    }

    fun clear() {
        map.clear()
        active = false
    }
}
