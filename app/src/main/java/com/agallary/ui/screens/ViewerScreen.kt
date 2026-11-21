package com.agallary.ui.screens

import android.graphics.Color as AndroidColor
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PhotoAlbum
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.activity.compose.BackHandler
import com.agallary.data.MediaItem
import com.agallary.decode.ImageRouter
import com.agallary.model.DecodeOutcome
import com.agallary.ui.GalleryViewModel
import com.agallary.ui.ImmersiveMode
import com.agallary.ui.buildExoPlayer
import com.agallary.ui.components.InfoSheet
import com.agallary.ui.decodeImageForViewer
import com.agallary.ui.theme.AgallaryTheme
import com.agallary.ui.ZoomableImage
import com.agallary.util.Fmt
import kotlinx.coroutines.delay
import kotlin.math.max

/**
 * 查看器：图片 / 视频 / 音频共用一个容器。
 *
 * 翻页没有用 HorizontalPager，而是自己维护 index：
 * 缩放组件在「放大状态」下会消费横向拖动，Pager 再叠一层必然冲突
 * （社区常见做法是禁用父级滚动，但边界判断很难做干净）。
 * 这里让 ZoomableImage 在未放大时把左右滑抛出来，翻页直接改 index，行为确定。
 */
@OptIn(UnstableApi::class)
@Composable
fun ViewerScreen(
    vm: GalleryViewModel,
    items: List<MediaItem>,
    startIndex: Int,
    albumId: Long?,
    fromHidden: Boolean,
    onBack: () -> Unit,
    onShare: (MediaItem) -> Unit,
    onDelete: (MediaItem) -> Unit,
    onHide: (MediaItem) -> Unit,
    onAddToAlbum: (MediaItem) -> Unit,
    onSetCover: ((MediaItem) -> Unit)?
) {
    if (items.isEmpty()) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    // 与 AvViewerHost 相同：以 (items, startIndex) 为 key，避免复用组合时留住旧 index
    var index by remember(items, startIndex) { mutableIntStateOf(startIndex.coerceIn(0, items.lastIndex)) }
    val item = items[index.coerceIn(0, items.lastIndex)]
    var chrome by remember { mutableStateOf(true) }
    var menu by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }

    BackHandler { onBack() }
    ImmersiveMode(true)

    // 翻页后把控件显示回来：滑动时通常已经隐藏了浮层，不恢复会让人以为界面卡住
    LaunchedEffect(index) { chrome = true }

    AgallaryTheme(2) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            when {
                item.isVideo -> VideoPage(item)
                item.isAudio -> AudioPage(item)
                else -> ImagePage(
                    vm = vm,
                    item = item,
                    onPrev = { if (index > 0) index-- },
                    onNext = { if (index < items.lastIndex) index++ },
                    onTap = { chrome = !chrome }
                )
            }

            if (chrome) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent)
                            )
                        )
                        .statusBarsPadding()
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "返回", tint = Color.White) }
                    Column(Modifier.weight(1f)) {
                        Text(
                            item.name,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            "${index + 1} / ${items.size}",
                            color = Color.White.copy(alpha = 0.65f),
                            fontSize = 11.sp
                        )
                    }
                    Box {
                        IconButton(onClick = { menu = true }) {
                            Icon(Icons.Default.MoreVert, "更多", tint = Color.White)
                        }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(
                                text = { Text("信息") },
                                leadingIcon = { Icon(Icons.Default.Info, null) },
                                onClick = { menu = false; info = true }
                            )
                            DropdownMenuItem(
                                text = { Text(if (item.isFavorite) "取消收藏" else "收藏") },
                                leadingIcon = {
                                    Icon(if (item.isFavorite) Icons.Default.Star else Icons.Default.StarBorder, null)
                                },
                                onClick = {
                                    menu = false
                                    vm.toggleFavorite(listOf(item), !item.isFavorite)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("加入相簿") },
                                leadingIcon = { Icon(Icons.Default.PhotoAlbum, null) },
                                onClick = { menu = false; onAddToAlbum(item) }
                            )
                            if (onSetCover != null) {
                                DropdownMenuItem(
                                    text = { Text("设为相簿封面") },
                                    onClick = { menu = false; onSetCover(item) }
                                )
                            }
                            if (fromHidden) {
                                DropdownMenuItem(
                                    text = { Text("取消隐藏") },
                                    onClick = { menu = false; vm.unhideItems(listOf(item)); onBack() }
                                )
                            } else {
                                DropdownMenuItem(
                                    text = { Text("隐藏") },
                                    leadingIcon = { Icon(Icons.Default.VisibilityOff, null) },
                                    onClick = { menu = false; onHide(item) }
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("删除") },
                                leadingIcon = { Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error) },
                                onClick = { menu = false; onDelete(item) }
                            )
                        }
                    }
                }
            }

            if (chrome && !item.isVideo) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f))
                            )
                        )
                        .navigationBarsPadding()
                        .padding(vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    ViewerAction("分享", Icons.Default.Share) { onShare(item) }
                    ViewerAction("相簿", Icons.Default.PhotoAlbum) { onAddToAlbum(item) }
                    ViewerAction(
                        if (item.isFavorite) "已收藏" else "收藏",
                        if (item.isFavorite) Icons.Default.Star else Icons.Default.StarBorder
                    ) { vm.toggleFavorite(listOf(item), !item.isFavorite) }
                    ViewerAction("隐藏", Icons.Default.VisibilityOff) { onHide(item) }
                    ViewerAction("删除", Icons.Default.Delete) { onDelete(item) }
                }
            }
        }
    }

    if (info) InfoSheet(item) { info = false }
}

@Composable
private fun ViewerAction(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        IconButton(onClick = onClick, modifier = Modifier.size(38.dp)) {
            Icon(icon, label, tint = Color.White, modifier = Modifier.size(21.dp))
        }
        Text(label, color = Color.White.copy(alpha = 0.8f), fontSize = 10.sp)
    }
}

@Composable
private fun ImagePage(
    vm: GalleryViewModel,
    item: MediaItem,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onTap: () -> Unit
) {
    val context = LocalContext.current
    var outcome by remember(item.key) { mutableStateOf<DecodeOutcome?>(null) }
    var elapsed by remember(item.key) { mutableStateOf(0L) }

    LaunchedEffect(item.key) {
        val started = System.currentTimeMillis()
        outcome = decodeImageForViewer(context, vm.imageRouter, item)
        elapsed = System.currentTimeMillis() - started
    }

    val imageBitmap = remember(outcome) { outcome?.bitmap?.asImageBitmap() }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        when {
            outcome == null -> CircularProgressIndicator(Modifier.size(30.dp), strokeWidth = 2.dp, color = Color.White)
            outcome?.success == true -> ZoomableImage(
                image = imageBitmap,
                drawable = outcome?.drawable,
                modifier = Modifier.fillMaxSize(),
                onSwipeLeft = onNext,
                onSwipeRight = onPrev,
                onSingleTap = onTap
            )
            else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("无法显示这张图片", color = Color.White)
                Spacer(Modifier.height(6.dp))
                Text(
                    outcome?.error ?: "未知错误",
                    color = Color.White.copy(alpha = 0.7f),
                    style = MaterialTheme.typography.labelSmall
                )
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun VideoPage(item: MediaItem) {
    val context = LocalContext.current
    val player = remember(item.key) { buildExoPlayer(context, item.uri, item.name) }
    DisposableEffect(item.key) {
        onDispose { player.release() }
    }
    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
                this.player = player
                useController = true
                setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                setBackgroundColor(AndroidColor.BLACK)
            }
        },
        modifier = Modifier.fillMaxSize()
    )
}

@OptIn(UnstableApi::class)
@Composable
private fun AudioPage(item: MediaItem) {
    val context = LocalContext.current
    val player = remember(item.key) { buildExoPlayer(context, item.uri, item.name) }
    var playing by remember { mutableStateOf(false) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(item.durationMs) }

    DisposableEffect(item.key) { onDispose { player.release() } }

    LaunchedEffect(item.key) {
        while (true) {
            playing = player.isPlaying
            position = player.currentPosition
            if (player.duration > 0) duration = player.duration
            delay(300)
        }
    }

    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier
                .size(140.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(24.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Outlined.MusicNote, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(56.dp))
        }
        Spacer(Modifier.height(24.dp))
        Text(
            item.name,
            color = Color.White,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(6.dp))
        Text(
            "${Fmt.duration(position)} / ${Fmt.duration(duration)}",
            color = Color.White.copy(alpha = 0.65f),
            style = MaterialTheme.typography.labelSmall
        )
        Spacer(Modifier.height(12.dp))
        Slider(
            value = position.toFloat(),
            onValueChange = { player.seekTo(it.toLong()) },
            valueRange = 0f..max(1L, duration).toFloat(),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        IconButton(
            onClick = {
                if (player.isPlaying) player.pause() else player.play()
            },
            modifier = Modifier.size(64.dp)
        ) {
            Icon(
                if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                contentDescription = if (playing) "暂停" else "播放",
                tint = Color.White,
                modifier = Modifier.size(44.dp)
            )
        }
    }
}
