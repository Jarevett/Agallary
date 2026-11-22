package com.agallary.ui.components

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import android.os.Build
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.exifinterface.media.ExifInterface
import com.agallary.data.Album
import com.agallary.data.MediaItem
import com.agallary.ui.theme.LocalGlass
import com.agallary.ui.theme.Motion
import com.agallary.ui.theme.RegisterModal
import com.agallary.util.Fmt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun EmptyState(
    title: String,
    subtitle: String = "",
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    /** 与页面内容对应的图标（音频 = 音符、回收站 = 垃圾桶…），默认是照片 */
    icon: ImageVector = Icons.Outlined.PhotoLibrary
) {
    // 进入时轻微上浮淡入（降低特效时直接出现）
    val reduce = LocalGlass.current.reduceMotion
    val shown = remember { androidx.compose.animation.core.Animatable(if (reduce) 1f else 0f) }
    LaunchedEffect(Unit) { shown.animateTo(1f, Motion.enter(Motion.LONG)) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                alpha = shown.value
                translationY = (1f - shown.value) * 12.dp.toPx()
            }
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            Modifier
                .size(88.dp)
                .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                icon,
                contentDescription = null,
                modifier = Modifier.size(40.dp),
                tint = MaterialTheme.colorScheme.onPrimaryContainer
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(title, style = MaterialTheme.typography.titleMedium)
        if (subtitle.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                subtitle,
                // 均衡断行：不让"式。"这类一两个字单独掉到第二行
                style = MaterialTheme.typography.bodyMedium.copy(
                    lineBreak = LineBreak(LineBreak.Strategy.Balanced, LineBreak.Strictness.Strict, LineBreak.WordBreak.Phrase)
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 320.dp)
            )
        }
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(16.dp))
            Button(onClick = onAction) { Text(actionLabel) }
        }
    }
}

/** 弹窗的底色：毛玻璃下是半透明玻璃（背后的应用被根节点模糊），纯色下是今天的默认色 */
@Composable
fun glassDialogColor(): Color {
    val spec = LocalGlass.current
    return if (spec.isGlass) spec.dialogTint else MaterialTheme.colorScheme.surfaceContainerHigh
}

/**
 * 弹窗/底部面板所在的窗口：毛玻璃下把平台默认约 0.6 的变暗降到与底部面板遮罩一致（深 0.40 / 浅 0.22），
 * 并关掉系统导航栏对比度遮罩（三键导航时它会在面板下面画一条白/黑带）。
 * 必须在弹窗自己的组合里调用（LocalView 的父节点才是 DialogWindowProvider）。
 */
@Composable
private fun GlassDialogWindow(dim: Float?) {
    val view = LocalView.current
    SideEffect {
        val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
        if (dim != null) window.setDimAmount(dim)
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
    }
}

/** 统一样式的 AlertDialog：28dp 圆角、玻璃底色、无色调抬升，并登记背景模糊 */
@Composable
fun GlassAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null
) {
    RegisterModal()
    val spec = LocalGlass.current
    val dim = if (spec.isGlass) (if (spec.dark) 0.40f else 0.22f) else null
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = {
            GlassDialogWindow(dim)
            confirmButton()
        },
        dismissButton = dismissButton,
        title = title,
        text = text,
        shape = RoundedCornerShape(28.dp),
        containerColor = glassDialogColor(),
        tonalElevation = 0.dp
    )
}

/** 统一样式的底部面板：玻璃底色、较轻的遮罩、36×4dp 拖动条，并登记背景模糊 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlassBottomSheet(
    onDismissRequest: () -> Unit,
    sheetState: androidx.compose.material3.SheetState = androidx.compose.material3.rememberModalBottomSheetState(),
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit
) {
    RegisterModal()
    val spec = LocalGlass.current
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        containerColor = if (spec.isGlass) spec.dialogTint else MaterialTheme.colorScheme.surfaceContainerLow,
        // 半透明底色推不出内容色，显式给 onSurface（否则标题回落成黑色）
        contentColor = MaterialTheme.colorScheme.onSurface,
        scrimColor = if (spec.isGlass) Color.Black.copy(alpha = if (spec.dark) 0.40f else 0.25f)
        else androidx.compose.material3.BottomSheetDefaults.ScrimColor,
        tonalElevation = 0.dp,
        dragHandle = {
            Box(
                Modifier
                    .padding(top = 10.dp, bottom = 6.dp)
                    .size(width = 36.dp, height = 4.dp)
                    .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f), CircleShape)
            )
        },
        content = {
            GlassDialogWindow(dim = null)
            content()
        }
    )
}

/** 统一样式的下拉菜单：16dp 圆角 + 玻璃底色 */
@Composable
fun GlassDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit
) {
    val spec = LocalGlass.current
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        shape = RoundedCornerShape(16.dp),
        containerColor = if (spec.isGlass) spec.dialogTint else MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 0.dp,
        shadowElevation = if (spec.isGlass) 12.dp else 3.dp,
        border = if (spec.isGlass) androidx.compose.foundation.BorderStroke(1.dp, spec.hairline) else null,
        content = content
    )
}

@Composable
fun TextInputDialog(
    title: String,
    label: String,
    initial: String = "",
    confirmLabel: String = "确定",
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var value by remember { mutableStateOf(initial) }
    GlassAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                label = { Text(label) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(
                enabled = value.isNotBlank(),
                onClick = { onConfirm(value.trim()); onDismiss() }
            ) { Text(confirmLabel) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
fun ConfirmDialog(
    title: String,
    text: String,
    confirmLabel: String = "确定",
    destructive: Boolean = false,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    GlassAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(onClick = { onConfirm(); onDismiss() }) {
                Text(confirmLabel, color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

/** 加入相簿：底部弹窗列出全部相簿 + 新建入口 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlbumPickerSheet(
    albums: List<Album>,
    onPick: (Album) -> Unit,
    onCreate: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var creating by remember { mutableStateOf(false) }
    GlassBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 与弹窗标题同一层级（titleLarge 20sp SemiBold）
                Text("加入相簿", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                if (albums.isNotEmpty()) TextButton(onClick = { creating = true }) { Text("新建相簿") }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.15f))
            if (albums.isEmpty()) {
                // 空列表：面板只包住内容（不再留 320dp 的空玻璃），给一个明确的主操作
                Text(
                    "还没有相簿，先新建一个",
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 16.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = { creating = true },
                    modifier = Modifier.padding(horizontal = 20.dp).fillMaxWidth().height(48.dp)
                ) { Text("新建相簿") }
            } else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                items(albums, key = { it.id }) { album ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(album.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "${album.count} 项",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        TextButton(onClick = { onPick(album) }) { Text("加入") }
                    }
                }
            }
        }
    }
    if (creating) {
        TextInputDialog(
            title = "新建相簿",
            label = "相簿名称",
            onConfirm = { onCreate(it) },
            onDismiss = { creating = false }
        )
    }
}

/** 信息面板：文件事实 + EXIF（有则显示） */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InfoSheet(item: MediaItem, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var rows by remember(item.key) { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    LaunchedEffect(item.key) {
        rows = withContext(Dispatchers.IO) { buildInfoRows(context, item) }
    }
    GlassBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp)
        ) {
            Text(item.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(12.dp))
            rows.forEach { (label, value) ->
                Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                    Text(
                        label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.width(96.dp)
                    )
                    Text(value, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

private fun buildInfoRows(context: Context, item: MediaItem): List<Pair<String, String>> {
    val rows = mutableListOf<Pair<String, String>>()
    rows += "文件名" to item.name
    rows += "类型" to when {
        item.isVideo -> "视频"
        item.isAudio -> "音频"
        else -> "图片"
    }
    rows += "格式" to item.mime.ifBlank { "未知" }
    rows += "大小" to Fmt.size(item.sizeBytes)
    if (item.isImage || item.isVideo) rows += "分辨率" to Fmt.resolution(item.width, item.height)
    if (item.isVideo || item.isAudio) rows += "时长" to Fmt.duration(item.durationMs)
    rows += "拍摄时间" to if (item.timelineTime > 0) Fmt.full(item.timelineTime) else "未知"
    rows += "路径" to item.relativePath.ifBlank { item.uri.toString() }
    rows += "收藏" to if (item.isFavorite) "是" else "否"

    if (item.isImage || item.isVideo) {
        runCatching {
            context.contentResolver.openInputStream(item.uri)?.use { input ->
                val exif = ExifInterface(input)
                fun add(label: String, value: String?) {
                    if (!value.isNullOrBlank()) rows += label to value
                }
                add("相机", listOfNotNull(
                    exif.getAttribute(ExifInterface.TAG_MAKE),
                    exif.getAttribute(ExifInterface.TAG_MODEL)
                ).joinToString(" ").ifBlank { null })
                add("光圈", exif.getAttribute(ExifInterface.TAG_F_NUMBER)?.let { "f/$it" })
                add("快门", exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME)?.let { "$it s" })
                add("ISO", exif.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY))
                add("焦距", exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH))
                val latLong = exif.latLong
                if (latLong != null && latLong.size == 2) {
                    rows += "位置" to String.format("%.5f, %.5f", latLong[0], latLong[1])
                }
            }
        }
    }
    return rows
}
