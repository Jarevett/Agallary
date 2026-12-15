package com.agallary.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agallary.R
import com.agallary.ui.LibrarySelectionController
import com.agallary.ui.SelectionController
import com.agallary.ui.theme.GalleryTokens
import com.agallary.ui.theme.ImmutableList
import com.agallary.ui.theme.LocalGlass
import com.agallary.ui.theme.LocalHazeState
import com.agallary.ui.theme.Motion
import com.agallary.ui.theme.glassSurface
import com.agallary.ui.theme.pressScale
import com.agallary.ui.theme.rememberUiFormFactor

/** 底部导航的一项 */
@Immutable
data class NavSpec(val label: String, val icon: ImageVector, val selectedIcon: ImageVector)

/** 操作条的一项 */
@Immutable
data class BarAction(
    val label: String,
    val icon: ImageVector,
    val destructive: Boolean = false,
    val onClick: () -> Unit
)

private val DockShape = GalleryTokens.DockShape
private val ActivePillShape = RoundedCornerShape(27.dp)

/**
 * 底部导航栏。
 * - 毛玻璃：旗舰悬浮液态玻璃胶囊（66dp 高、光学高光边缘 + 柔和环境投影），内置流光激活胶囊，
 *   支持 HorizontalPager 1:1 实时跟手平移（零重组），图标与文字平滑渐变、轻盈按压缩放；
 * - 纯色：简洁精致的 M3 NavigationBar（顶部发丝分割线 + 同色系青玉指示胶囊）。
 * 再次点当前页签 → [onReselect]（时间流回到顶部）。
 */
@Composable
fun GlassNavBar(
    items: ImmutableList<NavSpec>,
    selected: Int,
    onSelect: (Int) -> Unit,
    onReselect: (Int) -> Unit = {},
    /** 连续页签偏移（如 HorizontalPager 的 currentPage + currentPageOffsetFraction），驱动指示胶囊 1:1 实时跟手（R4-2） */
    pageOffsetProvider: (() -> Float)? = null
) {
    val spec = LocalGlass.current
    val scheme = MaterialTheme.colorScheme
    val formFactor = rememberUiFormFactor()
    val horizontalNav = formFactor.navBarHorizontalLayout
    val safeBottomAndHorizontalInsets = WindowInsets.navigationBars.union(
        WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)
    )

    if (!spec.isGlass) {
        if (horizontalNav) {
            Column(Modifier.fillMaxWidth()) {
                HorizontalDivider(thickness = 0.75.dp, color = spec.solidBorder)
                Surface(color = scheme.surface, tonalElevation = 0.dp) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .windowInsetsPadding(safeBottomAndHorizontalInsets)
                            .height(formFactor.navSolidHeight)
                            .padding(horizontal = formFactor.navOuterHorizontalPadding),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        items.forEachIndexed { i, item ->
                            val isSel = selected == i
                            val source = remember { MutableInteractionSource() }
                            Row(
                                Modifier
                                    .widthIn(max = formFactor.navSolidItemMaxWidth)
                                    .weight(1f)
                                    .height(formFactor.navSolidItemHeight)
                                    .clip(CircleShape)
                                    .background(if (isSel) scheme.primaryContainer else Color.Transparent, CircleShape)
                                    .pressScale(source, 0.94f, enabled = !spec.reduceMotion)
                                    .clickable(
                                        interactionSource = source,
                                        indication = null,
                                        role = Role.Tab
                                    ) { if (isSel) onReselect(i) else onSelect(i) },
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Crossfade(isSel, animationSpec = Motion.standard(Motion.MICRO), label = "solidNavIcon") { s ->
                                    Icon(
                                        if (s) item.selectedIcon else item.icon,
                                        contentDescription = null,
                                        tint = if (isSel) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                                        modifier = Modifier.size(formFactor.navIconSize)
                                    )
                                }
                                Spacer(Modifier.width(formFactor.navItemSpacing))
                                Text(
                                    item.label,
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontSize = formFactor.navLabelFontSize,
                                        fontWeight = if (isSel) FontWeight.SemiBold else FontWeight.Medium
                                    ),
                                    color = if (isSel) scheme.primary else scheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
            return
        }
        val navColors = NavigationBarItemDefaults.colors(
            selectedIconColor = scheme.onPrimaryContainer,
            selectedTextColor = scheme.primary,
            indicatorColor = scheme.primaryContainer,
            unselectedIconColor = scheme.onSurfaceVariant,
            unselectedTextColor = scheme.onSurfaceVariant
        )
        Column(Modifier.fillMaxWidth()) {
            HorizontalDivider(thickness = 0.75.dp, color = spec.solidBorder)
            NavigationBar(containerColor = scheme.surface, tonalElevation = 0.dp) {
                items.forEachIndexed { i, item ->
                    NavigationBarItem(
                        selected = selected == i,
                        onClick = { if (selected == i) onReselect(i) else onSelect(i) },
                        icon = {
                            Crossfade(selected == i, animationSpec = Motion.standard(Motion.MICRO), label = "solidNavIcon") { s ->
                                Icon(if (s) item.selectedIcon else item.icon, null)
                            }
                        },
                        label = { Text(item.label, style = MaterialTheme.typography.labelMedium) },
                        colors = navColors
                    )
                }
            }
        }
        return
    }

    val dockHeight = formFactor.navDockHeight
    val pillHeight = formFactor.navActivePillHeight
    val dockMaxWidth = formFactor.navDockMaxWidth
    val dockShape = if (horizontalNav) CircleShape else DockShape
    val activeShape = if (horizontalNav) CircleShape else ActivePillShape

    Box(
        Modifier
            .fillMaxWidth()
            .then(
                if (formFactor.isLandscape) {
                    Modifier.windowInsetsPadding(safeBottomAndHorizontalInsets)
                } else {
                    Modifier.navigationBarsPadding()
                }
            )
            .padding(
                start = formFactor.navOuterHorizontalPadding,
                end = formFactor.navOuterHorizontalPadding,
                bottom = formFactor.navOuterBottomPadding
            ),
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier
                .widthIn(max = dockMaxWidth)
                .fillMaxWidth()
                .height(dockHeight)
                .glassSurface(LocalHazeState.current, dockShape)
        ) {
            BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = formFactor.navInnerHorizontalPadding)) {
            val itemW = maxWidth / items.size
            val animatedX by animateDpAsState(
                targetValue = itemW * selected,
                animationSpec = if (spec.reduceMotion) Motion.standard(Motion.REDUCE) else Motion.indicator,
                label = "navIndicator"
            )
            val pillBrush = remember(scheme, spec) {
                Brush.verticalGradient(
                    0f to scheme.primaryContainer.copy(alpha = if (spec.dark) 0.88f else 0.86f),
                    1f to scheme.primaryContainer.copy(alpha = if (spec.dark) 0.62f else 0.68f)
                )
            }
            val pillRim = remember(spec) {
                Brush.verticalGradient(
                    0f to spec.specularTop.copy(alpha = if (spec.dark) 0.42f else 0.90f),
                    1f to spec.hairline.copy(alpha = 0.15f)
                )
            }
            val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
            // 流光激活胶囊：传入 pageOffsetProvider 时在绘制阶段 1:1 跟手平移（零重组，支持 RTL 镜像）
            Box(
                Modifier
                    .graphicsLayer {
                        val px = if (pageOffsetProvider != null) {
                            val off = pageOffsetProvider().coerceIn(0f, (items.size - 1).coerceAtLeast(0).toFloat())
                            (itemW * off + 3.dp).toPx()
                        } else {
                            (animatedX + 3.dp).toPx()
                        }
                        translationX = if (isRtl) -px else px
                    }
                    .align(Alignment.CenterStart)
                    .width(itemW - 6.dp)
                    .height(pillHeight)
                    .clip(activeShape)
                    .background(pillBrush, activeShape)
                    .border(0.75.dp, pillRim, activeShape)
            )
            Row(Modifier.fillMaxSize()) {
                items.forEachIndexed { i, item ->
                    val isSel = selected == i
                    val source = remember { MutableInteractionSource() }
                    val contentColor by animateColorAsState(
                        targetValue = if (isSel) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                        animationSpec = Motion.standard(if (spec.reduceMotion) Motion.REDUCE else Motion.MEDIUM),
                        label = "navTint"
                    )
                    val iconScale by animateFloatAsState(
                        targetValue = if (isSel) 1.06f else 1f,
                        animationSpec = if (spec.reduceMotion) Motion.standard(Motion.REDUCE) else Motion.gentleSpring(),
                        label = "navScale"
                    )
                    if (horizontalNav) {
                        Row(
                            Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .pressScale(source, 0.92f, enabled = !spec.reduceMotion)
                                .clickable(
                                    interactionSource = source,
                                    indication = null,
                                    role = Role.Tab
                                ) { if (isSel) onReselect(i) else onSelect(i) },
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier.graphicsLayer {
                                    scaleX = iconScale
                                    scaleY = iconScale
                                }
                            ) {
                                Crossfade(
                                    targetState = isSel,
                                    animationSpec = Motion.standard(if (spec.reduceMotion) Motion.REDUCE else Motion.MICRO),
                                    label = "navIcon"
                                ) { s ->
                                    Icon(
                                        if (s) item.selectedIcon else item.icon,
                                        contentDescription = null,
                                        tint = contentColor,
                                        modifier = Modifier.size(formFactor.navIconSize)
                                    )
                                }
                            }
                            Spacer(Modifier.width(formFactor.navItemSpacing))
                            Text(
                                item.label,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontSize = formFactor.navLabelFontSize,
                                    fontWeight = if (isSel) FontWeight.SemiBold else FontWeight.Medium
                                ),
                                color = contentColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    } else {
                        Column(
                            Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .pressScale(source, 0.91f, enabled = !spec.reduceMotion)
                                .clickable(
                                    interactionSource = source,
                                    indication = null,
                                    role = Role.Tab
                                ) { if (isSel) onReselect(i) else onSelect(i) },
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Box(
                                Modifier.graphicsLayer {
                                    scaleX = iconScale
                                    scaleY = iconScale
                                }
                            ) {
                                Crossfade(
                                    targetState = isSel,
                                    animationSpec = Motion.standard(if (spec.reduceMotion) Motion.REDUCE else Motion.MICRO),
                                    label = "navIcon"
                                ) { s ->
                                    Icon(
                                        if (s) item.selectedIcon else item.icon,
                                        contentDescription = null,
                                        tint = contentColor,
                                        modifier = Modifier.size(formFactor.navIconSize)
                                    )
                                }
                            }
                            Spacer(Modifier.height(formFactor.navItemSpacing))
                            Text(
                                item.label,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontSize = formFactor.navLabelFontSize,
                                    fontWeight = if (isSel) FontWeight.SemiBold else FontWeight.Medium
                                ),
                                color = contentColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
        }
    }
}

/**
 * 多选操作条（时间流、媒体库、文件夹、搜索、回收站、隐藏媒体共用）。
 * - 毛玻璃：手机竖屏 66dp 悬浮光学玻璃胶囊，紧凑手机横屏 48dp 单行胶囊，平板横屏 62dp 舒展大胶囊；
 * - 纯色：简洁贴底表面 + 顶部微分割线。触控目标 ≥ 48dp。
 */
@Composable
fun GlassActionBar(actions: ImmutableList<BarAction>) {
    val spec = LocalGlass.current
    val scheme = MaterialTheme.colorScheme
    val formFactor = rememberUiFormFactor()
    val horizontalBar = formFactor.actionBarHorizontalLayout
    val compactActions = actions.size >= 6
    val iconSize = formFactor.actionIconSize(compactActions)
    val labelFontSize = formFactor.actionLabelFontSize(compactActions)
    val itemSpacing = formFactor.actionItemSpacing(compactActions)
    val safeBottomAndHorizontalInsets = WindowInsets.navigationBars.union(
        WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)
    )

    if (!spec.isGlass) {
        Column(Modifier.fillMaxWidth()) {
            HorizontalDivider(thickness = 0.75.dp, color = spec.solidBorder)
            Surface(color = scheme.surface, tonalElevation = 0.dp) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .then(
                            if (formFactor.isLandscape) Modifier.windowInsetsPadding(safeBottomAndHorizontalInsets)
                            else Modifier.navigationBarsPadding()
                        )
                        .padding(vertical = if (formFactor.isCompactLandscape) 2.dp else 4.dp)
                ) {
                    actions.forEach {
                        ActionItem(
                            action = it,
                            modifier = Modifier.weight(1f).height(formFactor.actionBarSolidItemHeight),
                            pressable = !spec.reduceMotion,
                            horizontal = horizontalBar,
                            iconSize = iconSize,
                            labelFontSize = labelFontSize,
                            itemSpacing = itemSpacing
                        )
                    }
                }
            }
        }
        return
    }
    val outerHorizontalPadding = if (compactActions && !formFactor.isTablet) 10.dp else formFactor.navOuterHorizontalPadding
    Box(
        Modifier
            .fillMaxWidth()
            .then(
                if (formFactor.isLandscape) Modifier.windowInsetsPadding(safeBottomAndHorizontalInsets)
                else Modifier.navigationBarsPadding()
            )
            .padding(
                start = outerHorizontalPadding,
                end = outerHorizontalPadding,
                bottom = formFactor.navOuterBottomPadding
            ),
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier
                .widthIn(max = formFactor.actionBarMaxWidth(compactActions))
                .fillMaxWidth()
                .height(formFactor.actionBarHeight)
                .glassSurface(LocalHazeState.current, if (horizontalBar) CircleShape else DockShape)
        ) {
            Row(
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = if (formFactor.isTablet) 14.dp else if (compactActions) 6.dp else 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                actions.forEach {
                    ActionItem(
                        action = it,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        pressable = !spec.reduceMotion,
                        horizontal = horizontalBar,
                        iconSize = iconSize,
                        labelFontSize = labelFontSize,
                        itemSpacing = itemSpacing
                    )
                }
            }
        }
    }
}

@Composable
private fun ActionItem(
    action: BarAction,
    modifier: Modifier,
    pressable: Boolean,
    horizontal: Boolean = false,
    iconSize: Dp = 22.dp,
    labelFontSize: TextUnit = 11.sp,
    itemSpacing: Dp = 3.dp
) {
    val scheme = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    val tint = if (action.destructive) scheme.error else scheme.onSurface
    val labelColor = if (action.destructive) scheme.error else scheme.onSurfaceVariant
    val clickMod = modifier
        .pressScale(source, 0.89f, enabled = pressable)
        .clickable(
            interactionSource = source,
            indication = ripple(bounded = false, radius = 28.dp),
            role = Role.Button,
            onClick = action.onClick
        )
    if (horizontal) {
        Row(
            clickMod.padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(action.icon, contentDescription = action.label, tint = tint, modifier = Modifier.size(iconSize))
            Spacer(Modifier.width(itemSpacing))
            Text(
                action.label,
                style = MaterialTheme.typography.labelSmall,
                fontSize = labelFontSize,
                color = labelColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    } else {
        Column(
            clickMod,
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(action.icon, contentDescription = action.label, tint = tint, modifier = Modifier.size(iconSize))
            Spacer(Modifier.height(itemSpacing))
            Text(
                action.label,
                style = MaterialTheme.typography.labelSmall,
                fontSize = labelFontSize,
                color = labelColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** 详情页的多选操作条：优雅缓慢地从底部浮起并轻微放大显影 */
@Composable
fun SelectionBottomBar(visible: Boolean, content: @Composable () -> Unit) {
    val reduce = LocalGlass.current.reduceMotion
    AnimatedVisibility(
        visible = visible,
        enter = if (reduce) {
            fadeIn(Motion.standard(Motion.REDUCE))
        } else {
            slideInVertically(Motion.smooth<IntOffset>(Motion.MEDIUM)) { (it * 0.75f).toInt() } +
                scaleIn(Motion.smooth(Motion.MEDIUM), initialScale = 0.94f) +
                fadeIn(Motion.smooth(Motion.MEDIUM))
        },
        exit = if (reduce) {
            fadeOut(Motion.exit(Motion.REDUCE))
        } else {
            slideOutVertically(Motion.exit<IntOffset>(Motion.SHORT)) { (it * 0.7f).toInt() } +
                scaleOut(Motion.exit(Motion.SHORT), targetScale = 0.95f) +
                fadeOut(Motion.exit(Motion.SHORT - 30))
        },
        label = "selectionBar"
    ) { content() }
}

/**
 * 顶栏「多选」范围连选按钮（R4-6）：置于「全选」按钮左侧。
 * 已选 ≥ 1 项时显示；激活后高亮流光胶囊并带平滑色阶与按压缩放动画。
 */
@Composable
fun RangeSelectButton(selection: SelectionController) {
    if (!selection.active || selection.count < 1) return
    RangeSelectTogglePill(active = selection.rangeMode, onClick = { selection.toggleRangeMode() })
}

/** 媒体库多选顶栏右上角「多选」范围连选按钮（2.4.0：替代「全选」） */
@Composable
fun LibraryRangeSelectButton(librarySelection: LibrarySelectionController) {
    if (!librarySelection.active || librarySelection.count < 1) return
    RangeSelectTogglePill(active = librarySelection.rangeMode, onClick = { librarySelection.toggleRangeMode() })
}

@Composable
private fun RangeSelectTogglePill(active: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val spec = LocalGlass.current
    val source = remember { MutableInteractionSource() }
    val containerColor by animateColorAsState(
        targetValue = if (active) scheme.primaryContainer else Color.Transparent,
        animationSpec = Motion.standard(if (spec.reduceMotion) Motion.REDUCE else Motion.MICRO),
        label = "rangeBg"
    )
    val contentColor by animateColorAsState(
        targetValue = if (active) scheme.onPrimaryContainer else scheme.primary,
        animationSpec = Motion.standard(if (spec.reduceMotion) Motion.REDUCE else Motion.MICRO),
        label = "rangeFg"
    )
    val borderColor by animateColorAsState(
        targetValue = if (active) scheme.primary.copy(alpha = 0.55f) else Color.Transparent,
        animationSpec = Motion.standard(if (spec.reduceMotion) Motion.REDUCE else Motion.MICRO),
        label = "rangeBorder"
    )
    TextButton(
        onClick = onClick,
        interactionSource = source,
        shape = CircleShape,
        colors = ButtonDefaults.textButtonColors(
            containerColor = containerColor,
            contentColor = contentColor
        ),
        border = if (borderColor.alpha > 0.01f) BorderStroke(1.dp, borderColor) else null,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
        modifier = Modifier
            .padding(end = 4.dp)
            .pressScale(source, 0.93f, enabled = !spec.reduceMotion)
    ) {
        Text(
            stringResource(R.string.action_range_select),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1
        )
    }
}

/** 带丝滑按压缩放反馈的通用图标按钮（用于顶栏与轻交互区域） */
@Composable
fun TactileIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit
) {
    val source = remember { MutableInteractionSource() }
    val reduce = LocalGlass.current.reduceMotion
    IconButton(
        onClick = onClick,
        enabled = enabled,
        interactionSource = source,
        modifier = modifier.pressScale(source, 0.88f, enabled = enabled && !reduce),
        content = content
    )
}
