package com.agallary.ui.components

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import com.agallary.ui.icons.AppIcons
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import com.agallary.R
import com.agallary.data.Album
import com.agallary.data.FolderEntry
import com.agallary.ui.theme.GalleryTokens
import com.agallary.ui.theme.GlassMenuEntry
import com.agallary.ui.theme.ImmutableList
import com.agallary.ui.theme.LocalGlass
import com.agallary.ui.theme.LocalGlassMenuHost
import com.agallary.ui.theme.Motion
import com.agallary.ui.theme.RegisterModal
import com.agallary.ui.theme.glassCard
import com.agallary.ui.theme.glassModalBorder
import com.agallary.ui.theme.pressScale
import com.agallary.ui.theme.tabular

/**
 * 统一空状态：双层光学晕环 + 优雅舒展的上浮淡入动画 + 胶囊主按钮。
 */
@Composable
fun EmptyState(
    title: String,
    subtitle: String = "",
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    /** 与页面内容对应的图标（音频 = 音符、回收站 = 垃圾桶…），默认是照片 */
    icon: ImageVector = AppIcons.PhotoLibrary
) {
    val spec = LocalGlass.current
    val scheme = MaterialTheme.colorScheme
    val shown = remember { Animatable(if (spec.reduceMotion) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (!spec.reduceMotion) {
            shown.animateTo(1f, Motion.smooth(Motion.LONG))
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                val p = shown.value
                alpha = p
                translationY = (1f - p) * 16.dp.toPx()
                val s = 0.96f + 0.04f * p
                scaleX = s
                scaleY = s
            }
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            Modifier
                .size(104.dp)
                .background(
                    Brush.radialGradient(
                        listOf(
                            scheme.primaryContainer.copy(alpha = if (spec.dark) 0.42f else 0.58f),
                            Color.Transparent
                        )
                    ),
                    CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            Box(
                Modifier
                    .size(74.dp)
                    .clip(CircleShape)
                    .background(
                        if (spec.isGlass) spec.cardTint else scheme.primaryContainer.copy(alpha = 0.55f),
                        CircleShape
                    )
                    .border(
                        0.85.dp,
                        if (spec.isGlass) spec.specularTop.copy(alpha = if (spec.dark) 0.35f else 0.90f)
                        else scheme.primary.copy(alpha = 0.22f),
                        CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    icon,
                    contentDescription = null,
                    modifier = Modifier.size(34.dp),
                    tint = scheme.primary
                )
            }
        }
        Spacer(Modifier.height(18.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        if (subtitle.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.bodyMedium.copy(
                    lineBreak = LineBreak(LineBreak.Strategy.Balanced, LineBreak.Strictness.Strict, LineBreak.WordBreak.Phrase)
                ),
                color = scheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 310.dp)
            )
        }
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(20.dp))
            val btnSource = remember { MutableInteractionSource() }
            Button(
                onClick = onAction,
                interactionSource = btnSource,
                shape = CircleShape,
                contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
                modifier = Modifier.pressScale(btnSource, 0.94f, enabled = !spec.reduceMotion)
            ) {
                Text(actionLabel, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/** 弹窗的底色：毛玻璃下是半透明玻璃（背后的应用被根节点模糊），纯色下是高阶中性容器色 */
@Composable
fun glassDialogColor(): Color {
    val spec = LocalGlass.current
    return if (spec.isGlass) spec.dialogTint else MaterialTheme.colorScheme.surfaceContainerHigh
}

/**
 * 弹窗/底部面板所在的窗口配置：柔和背景压暗 + 关闭三键导航对比度遮罩 + 全屏模式状态栏图标适配 + 可选屏幕常亮。
 */
@Composable
private fun GlassDialogWindow(
    dim: Float?,
    keepScreenOn: Boolean = false,
    edgeToEdgeDark: Boolean? = null
) {
    val view = LocalView.current
    SideEffect {
        val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
        if (dim != null) window.setDimAmount(dim)
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        if (edgeToEdgeDark != null) {
            if (Build.VERSION.SDK_INT < 35) {
                @Suppress("DEPRECATION")
                window.statusBarColor = Color.Transparent.toArgb()
                @Suppress("DEPRECATION")
                window.navigationBarColor = Color.Transparent.toArgb()
            }
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = !edgeToEdgeDark
                isAppearanceLightNavigationBars = !edgeToEdgeDark
            }
        }
        if (keepScreenOn) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
}

/**
 * 统一样式的光学毛玻璃 AlertDialog：
 * 28dp 圆角、方向性镜面高光描边、无色调抬升、舒展缓慢非线性浮现，并同步登记应用根节点模糊。
 */
@Composable
fun GlassAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    properties: androidx.compose.ui.window.DialogProperties = androidx.compose.ui.window.DialogProperties(),
    keepScreenOn: Boolean = false
) {
    RegisterModal()
    val spec = LocalGlass.current
    val dim = if (spec.isGlass) (if (spec.dark) 0.42f else 0.22f) else null
    val appear = remember { Animatable(if (spec.reduceMotion) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (!spec.reduceMotion) {
            appear.animateTo(1f, Motion.smooth(Motion.LONG))
        }
    }
    AlertDialog(
        onDismissRequest = onDismissRequest,
        modifier = Modifier
            .graphicsLayer {
                val p = appear.value
                alpha = p
                val s = 0.93f + 0.07f * p
                scaleX = s
                scaleY = s
                translationY = (1f - p) * 14.dp.toPx()
            }
            .glassModalBorder(GalleryTokens.DialogShape),
        confirmButton = {
            GlassDialogWindow(dim, keepScreenOn)
            confirmButton()
        },
        dismissButton = dismissButton,
        title = title,
        text = text,
        shape = GalleryTokens.DialogShape,
        containerColor = glassDialogColor(),
        tonalElevation = 0.dp,
        properties = properties
    )
}

/**
 * 统一样式的光学毛玻璃底部面板：
 * - [fullScreen] = false（默认）：28dp 顶部大圆角、42×4.5dp 柔光拖动条、柔和背景压暗，适合紧凑选择器（如加入媒体库、另存为）；
 * - [fullScreen] = true（1.7.0 详细信息全屏模式）：铺满整个屏幕（`sheetMaxWidth = Dp.Unspecified` + `fillMaxSize()` +
 *   `skipPartiallyExpanded = true`），自动适配状态栏、刘海与横屏左右安全区，并以舒展缓慢非线性动效显影。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlassBottomSheet(
    onDismissRequest: () -> Unit,
    sheetState: androidx.compose.material3.SheetState? = null,
    fullScreen: Boolean = false,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit
) {
    RegisterModal()
    val spec = LocalGlass.current
    val scheme = MaterialTheme.colorScheme
    val defaultSheetState = androidx.compose.material3.rememberModalBottomSheetState(
        skipPartiallyExpanded = fullScreen
    )
    val resolvedSheetState = sheetState ?: defaultSheetState
    val fullScreenAppear = remember(fullScreen) { Animatable(if (!fullScreen || spec.reduceMotion) 1f else 0f) }
    LaunchedEffect(fullScreen) {
        if (fullScreen && !spec.reduceMotion) {
            fullScreenAppear.animateTo(1f, Motion.smooth(Motion.MEDIUM))
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        modifier = if (fullScreen) Modifier.fillMaxSize() else Modifier,
        sheetState = resolvedSheetState,
        sheetMaxWidth = if (fullScreen) Dp.Unspecified else androidx.compose.material3.BottomSheetDefaults.SheetMaxWidth,
        shape = if (fullScreen) RectangleShape else GalleryTokens.SheetTopShape,
        containerColor = if (spec.isGlass) spec.dialogTint else scheme.surfaceContainerLow,
        contentColor = scheme.onSurface,
        scrimColor = if (spec.isGlass) spec.scrimTint
        else androidx.compose.material3.BottomSheetDefaults.ScrimColor,
        tonalElevation = 0.dp,
        contentWindowInsets = {
            if (fullScreen) WindowInsets(0, 0, 0, 0)
            else androidx.compose.material3.BottomSheetDefaults.windowInsets
        },
        dragHandle = {
            Column(
                Modifier
                    .fillMaxWidth()
                    .then(if (fullScreen) Modifier.statusBarsPadding() else Modifier),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (spec.isGlass && !fullScreen) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(
                                Brush.horizontalGradient(
                                    listOf(
                                        Color.Transparent,
                                        spec.specularTop.copy(alpha = if (spec.dark) 0.45f else 0.95f),
                                        Color.Transparent
                                    )
                                )
                            )
                    )
                }
                Box(
                    Modifier
                        .padding(top = if (fullScreen) 10.dp else 12.dp, bottom = 8.dp)
                        .size(width = 42.dp, height = 4.5.dp)
                        .background(scheme.onSurfaceVariant.copy(alpha = 0.36f), CircleShape)
                )
            }
        },
        content = {
            GlassDialogWindow(dim = null, edgeToEdgeDark = if (fullScreen) spec.dark else null)
            if (fullScreen) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                        .graphicsLayer {
                            val p = fullScreenAppear.value
                            alpha = 0.85f + 0.15f * p
                            translationY = (1f - p) * 14.dp.toPx()
                        },
                    content = content
                )
            } else {
                content()
            }
        }
    )
}

/**
 * 统一样式的毛玻璃下拉菜单（需求 #5）：
 * - 在 [com.agallary.ui.theme.GlassScaffold] / [com.agallary.ui.theme.GlassOverlayContainer] 内时，
 *   通过同窗口 [LocalGlassMenuHost] 渲染在内容兄弟层上，复用光学毛玻璃与舒展锚点展开动效；
 * - 无宿主时回退到统一 20dp 圆角 `DropdownMenu`。
 */
@Composable
fun GlassDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit
) {
    val host = LocalGlassMenuHost.current
    if (host != null) {
        val entry = remember { GlassMenuEntry(Any()) }
        entry.onDismiss = onDismissRequest
        Box(
            Modifier
                .size(0.dp)
                .onGloballyPositioned { coords ->
                    val target = coords.parentLayoutCoordinates ?: coords
                    val rect = Rect(target.positionInWindow(), target.size.toSize())
                    if (entry.anchorInWindow != rect) entry.anchorInWindow = rect
                    val rc = host.rootCoords
                    val localRect = if (rc != null && rc.isAttached && target.isAttached) {
                        runCatching { rc.localBoundingBoxOf(target, clipBounds = false) }.getOrNull()
                    } else null
                    if (localRect != null && entry.anchorInHost != localRect) {
                        entry.anchorInHost = localRect
                    }
                }
        )
        BackHandler(enabled = expanded) { entry.onDismiss() }
        SideEffect {
            entry.content = content
            if (expanded) {
                if (Snapshot.withoutReadObservation { host.active } !== entry) {
                    host.active = entry
                }
            } else {
                if (Snapshot.withoutReadObservation { host.active } === entry) {
                    host.active = null
                }
            }
        }
        DisposableEffect(host, entry) {
            onDispose {
                if (Snapshot.withoutReadObservation { host.active } === entry) {
                    host.active = null
                }
            }
        }
        return
    }

    val spec = LocalGlass.current
    val container = if (spec.isGlass) {
        if (spec.blurActive) spec.barTint.copy(alpha = (spec.barTint.alpha + 0.18f).coerceAtMost(0.88f))
        else spec.fallbackTint
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        shape = GalleryTokens.MenuShape,
        containerColor = container,
        tonalElevation = 0.dp,
        shadowElevation = if (spec.isGlass) 0.dp else 6.dp,
        border = BorderStroke(
            width = 0.85.dp,
            color = if (spec.isGlass) spec.hairline else spec.solidBorder
        ),
        content = content
    )
}

/** 弹窗主操作胶囊按钮（填充主色或警示红） */
@Composable
fun GlassDialogPrimaryButton(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    destructive: Boolean = false
) {
    val scheme = MaterialTheme.colorScheme
    val spec = LocalGlass.current
    val source = remember { MutableInteractionSource() }
    val colors = if (destructive) {
        ButtonDefaults.buttonColors(
            containerColor = scheme.error,
            contentColor = scheme.onError
        )
    } else {
        ButtonDefaults.buttonColors(
            containerColor = scheme.primary,
            contentColor = scheme.onPrimary
        )
    }
    Button(
        onClick = onClick,
        enabled = enabled,
        interactionSource = source,
        shape = CircleShape,
        colors = colors,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
        modifier = Modifier.pressScale(source, 0.94f, enabled = enabled && !spec.reduceMotion)
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
    }
}

/** 弹窗次操作轻胶囊按钮 */
@Composable
fun GlassDialogSecondaryButton(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true
) {
    val spec = LocalGlass.current
    val source = remember { MutableInteractionSource() }
    TextButton(
        onClick = onClick,
        enabled = enabled,
        interactionSource = source,
        shape = CircleShape,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        modifier = Modifier.pressScale(source, 0.94f, enabled = enabled && !spec.reduceMotion)
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun TextInputDialog(
    title: String,
    label: String,
    initial: String = "",
    confirmLabel: String = stringResource(R.string.action_ok),
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var value by remember { mutableStateOf(initial) }
    GlassAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                label = { Text(label) },
                singleLine = true,
                shape = GalleryTokens.ControlShape,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            GlassDialogPrimaryButton(
                label = confirmLabel,
                enabled = value.isNotBlank(),
                onClick = { onConfirm(value.trim()); onDismiss() }
            )
        },
        dismissButton = {
            GlassDialogSecondaryButton(label = stringResource(R.string.action_cancel), onClick = onDismiss)
        }
    )
}

@Composable
fun ConfirmDialog(
    title: String,
    text: String,
    confirmLabel: String = stringResource(R.string.action_ok),
    destructive: Boolean = false,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    GlassAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = {
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        confirmButton = {
            GlassDialogPrimaryButton(
                label = confirmLabel,
                destructive = destructive,
                onClick = { onConfirm(); onDismiss() }
            )
        },
        dismissButton = {
            GlassDialogSecondaryButton(label = stringResource(R.string.action_cancel), onClick = onDismiss)
        }
    )
}

/** 加入组合：旗舰毛玻璃底部弹窗列出全部可用组合 + 新建入口，整行可点并带触感缩放 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlbumPickerSheet(
    albums: ImmutableList<Album>,
    onPick: (Album) -> Unit,
    onCreate: (String) -> Unit,
    onDismiss: () -> Unit,
    title: String = stringResource(R.string.dialog_add_to_library_title),
    subtitle: String? = null,
    emptyHint: String = stringResource(R.string.dialog_no_library_hint)
) {
    var creating by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    val spec = LocalGlass.current
    GlassBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleLarge)
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            subtitle,
                            style = MaterialTheme.typography.labelMedium,
                            color = scheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                }
                if (albums.isNotEmpty()) {
                    TextButton(
                        onClick = { creating = true },
                        shape = CircleShape
                    ) {
                        Text(stringResource(R.string.dialog_new_library), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            HorizontalDivider(
                thickness = 0.75.dp,
                color = scheme.outline.copy(alpha = 0.14f),
                modifier = Modifier.padding(horizontal = 20.dp)
            )
            Spacer(Modifier.height(10.dp))
            if (albums.isEmpty()) {
                Text(
                    emptyHint,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 18.dp),
                    color = scheme.onSurfaceVariant
                )
                val source = remember { MutableInteractionSource() }
                Button(
                    onClick = { creating = true },
                    interactionSource = source,
                    shape = CircleShape,
                    modifier = Modifier
                        .padding(horizontal = 20.dp)
                        .fillMaxWidth()
                        .height(50.dp)
                        .pressScale(source, 0.96f, enabled = !spec.reduceMotion)
                ) {
                    Text(stringResource(R.string.dialog_new_library), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                }
            } else {
                LazyColumn(
                    Modifier.fillMaxWidth().heightIn(max = 340.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(albums, key = { it.id }) { album ->
                        val rowSource = remember { MutableInteractionSource() }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .pressScale(rowSource, 0.97f, enabled = !spec.reduceMotion)
                                .glassCard(GalleryTokens.ControlShape)
                                .clickable(
                                    interactionSource = rowSource,
                                    indication = ripple(),
                                    onClick = { onPick(album) }
                                )
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(scheme.primaryContainer.copy(alpha = 0.6f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    AppIcons.PhotoAlbumOutlined,
                                    contentDescription = null,
                                    tint = scheme.onPrimaryContainer,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    album.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    stringResource(R.string.items_count, album.count),
                                    style = MaterialTheme.typography.labelSmall.tabular(),
                                    color = scheme.onSurfaceVariant
                                )
                            }
                            Box(
                                Modifier
                                    .clip(CircleShape)
                                    .background(scheme.primaryContainer.copy(alpha = 0.72f))
                                    .padding(horizontal = 14.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    stringResource(R.string.action_join_library),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = scheme.onPrimaryContainer
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    if (creating) {
        TextInputDialog(
            title = stringResource(R.string.dialog_new_library),
            label = stringResource(R.string.dialog_new_library_label),
            onConfirm = { onCreate(it) },
            onDismiss = { creating = false }
        )
    }
}

/** 在「我的组合」详情页内添加嵌套子媒体库（列出合法的不成环组合与文件夹） */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NestedLibraryPickerSheet(
    eligibleAlbums: ImmutableList<Album>,
    folders: ImmutableList<FolderEntry>,
    onPickAlbum: (Album) -> Unit,
    onPickFolder: (FolderEntry) -> Unit,
    onDismiss: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val spec = LocalGlass.current
    GlassBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            Text(
                stringResource(R.string.dialog_add_nested_library),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
            )
            HorizontalDivider(
                thickness = 0.75.dp,
                color = scheme.outline.copy(alpha = 0.14f),
                modifier = Modifier.padding(horizontal = 20.dp)
            )
            Spacer(Modifier.height(10.dp))
            if (eligibleAlbums.isEmpty() && folders.isEmpty()) {
                Text(
                    stringResource(R.string.empty_folders_title),
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp)
                )
            } else {
                LazyColumn(
                    Modifier.fillMaxWidth().heightIn(max = 380.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (eligibleAlbums.isNotEmpty()) {
                        item(key = "__sec_albums__") {
                            Text(
                                stringResource(R.string.section_custom_libraries),
                                style = MaterialTheme.typography.labelLarge,
                                color = scheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 4.dp, top = 4.dp, bottom = 2.dp)
                            )
                        }
                        items(eligibleAlbums, key = { "na-${it.id}" }) { album ->
                            val rowSource = remember { MutableInteractionSource() }
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .pressScale(rowSource, 0.97f, enabled = !spec.reduceMotion)
                                    .glassCard(GalleryTokens.ControlShape)
                                    .clickable(interactionSource = rowSource, indication = ripple()) { onPickAlbum(album) }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    Modifier
                                        .size(38.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(scheme.primaryContainer.copy(alpha = 0.6f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(AppIcons.PhotoAlbumOutlined, null, tint = scheme.onPrimaryContainer, modifier = Modifier.size(20.dp))
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(album.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(stringResource(R.string.items_count, album.count), style = MaterialTheme.typography.labelSmall.tabular(), color = scheme.onSurfaceVariant)
                                }
                                Box(
                                    Modifier.clip(CircleShape).background(scheme.primaryContainer.copy(alpha = 0.72f)).padding(horizontal = 12.dp, vertical = 5.dp)
                                ) {
                                    Text(stringResource(R.string.action_add), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = scheme.onPrimaryContainer)
                                }
                            }
                        }
                    }
                    if (folders.isNotEmpty()) {
                        item(key = "__sec_folders__") {
                            Text(
                                stringResource(R.string.section_folder_libraries),
                                style = MaterialTheme.typography.labelLarge,
                                color = scheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 2.dp)
                            )
                        }
                        items(folders, key = { "nf-${it.bucketId}" }) { folder ->
                            val rowSource = remember { MutableInteractionSource() }
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .pressScale(rowSource, 0.97f, enabled = !spec.reduceMotion)
                                    .glassCard(GalleryTokens.ControlShape)
                                    .clickable(interactionSource = rowSource, indication = ripple()) { onPickFolder(folder) }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    Modifier
                                        .size(38.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(scheme.surfaceVariant),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(AppIcons.FolderOutlined, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(folder.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(stringResource(R.string.items_count, folder.count), style = MaterialTheme.typography.labelSmall.tabular(), color = scheme.onSurfaceVariant)
                                }
                                Box(
                                    Modifier.clip(CircleShape).background(scheme.primaryContainer.copy(alpha = 0.72f)).padding(horizontal = 12.dp, vertical = 5.dp)
                                ) {
                                    Text(stringResource(R.string.action_add), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = scheme.onPrimaryContainer)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
