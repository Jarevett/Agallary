package com.agallary.ui.components

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agallary.ui.theme.LocalGlass
import com.agallary.ui.theme.LocalHazeState
import com.agallary.ui.theme.Motion
import com.agallary.ui.theme.glassSurface
import com.agallary.ui.theme.pressScale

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

private val PillShape = RoundedCornerShape(32.dp)

/**
 * 底部导航。
 * 毛玻璃：悬浮的玻璃胶囊（左右 16dp、离手势条 10dp），选中指示器在各项之间弹簧滑动，图标实心/描边交叉淡入。
 * 纯色：保持今天的 M3 NavigationBar（不改变身份）。
 * 再次点当前页签 → [onReselect]（时间流回到顶部）。
 */
@Composable
fun GlassNavBar(
    items: List<NavSpec>,
    selected: Int,
    onSelect: (Int) -> Unit,
    onReselect: (Int) -> Unit = {}
) {
    val spec = LocalGlass.current
    val scheme = MaterialTheme.colorScheme
    if (!spec.isGlass) {
        val navColors = NavigationBarItemDefaults.colors(
            selectedIconColor = scheme.onPrimaryContainer,
            selectedTextColor = scheme.primary,
            indicatorColor = scheme.primaryContainer,
            unselectedIconColor = scheme.onSurfaceVariant,
            unselectedTextColor = scheme.onSurfaceVariant
        )
        NavigationBar(containerColor = scheme.surface) {
            items.forEachIndexed { i, item ->
                NavigationBarItem(
                    selected = selected == i,
                    onClick = { if (selected == i) onReselect(i) else onSelect(i) },
                    icon = { Icon(if (selected == i) item.selectedIcon else item.icon, null) },
                    label = { Text(item.label) },
                    colors = navColors
                )
            }
        }
        return
    }

    Box(
        Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(start = 16.dp, end = 16.dp, bottom = 10.dp)
            .height(64.dp)
            .glassSurface(LocalHazeState.current, PillShape)
    ) {
        BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 6.dp)) {
            val itemW = maxWidth / items.size
            val x by animateDpAsState(
                itemW * selected,
                if (spec.reduceMotion) Motion.standard(Motion.SHORT) else Motion.indicator,
                label = "navIndicator"
            )
            // 滑动指示器：一块胶囊，只动 offset（不重组各项）
            Box(
                Modifier
                    .offset(x = x + 4.dp)
                    .align(Alignment.CenterStart)
                    .width(itemW - 8.dp)
                    .height(52.dp)
                    .background(scheme.primaryContainer.copy(alpha = if (spec.dark) 0.85f else 0.80f), RoundedCornerShape(26.dp))
            )
            Row(Modifier.fillMaxSize()) {
                items.forEachIndexed { i, item ->
                    val isSel = selected == i
                    val source = remember { MutableInteractionSource() }
                    Column(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .pressScale(source, 0.92f, enabled = !spec.reduceMotion)
                            .clickable(
                                interactionSource = source,
                                indication = null,
                                role = Role.Tab
                            ) { if (isSel) onReselect(i) else onSelect(i) },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Crossfade(isSel, animationSpec = Motion.standard(Motion.SHORT), label = "navIcon") { s ->
                            Icon(
                                if (s) item.selectedIcon else item.icon,
                                contentDescription = null,
                                tint = if (s) scheme.onSurface else scheme.onSurfaceVariant,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            item.label,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (isSel) scheme.onSurface else scheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

/**
 * 多选操作条（时间流、相簿、文件夹、搜索、回收站、隐藏相册共用一个实现）。
 * 毛玻璃：与导航同款的悬浮胶囊；纯色：今天的贴底 surface 条。触控目标 ≥ 48dp。
 */
@Composable
fun GlassActionBar(actions: List<BarAction>) {
    val spec = LocalGlass.current
    val scheme = MaterialTheme.colorScheme
    if (!spec.isGlass) {
        // 与 NavigationBar(containerColor = surface) 同色：不加色调抬升（之前 3dp 会染成青绿，进多选时底栏变色）
        Surface(color = scheme.surface, tonalElevation = 0.dp) {
            Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(vertical = 4.dp)) {
                actions.forEach { ActionItem(it, Modifier.weight(1f).height(56.dp), pressable = false) }
            }
        }
        return
    }
    Box(
        Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(start = 16.dp, end = 16.dp, bottom = 10.dp)
            .height(64.dp)
            .glassSurface(LocalHazeState.current, PillShape)
    ) {
        Row(Modifier.fillMaxSize().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            actions.forEach { ActionItem(it, Modifier.weight(1f).fillMaxHeight(), pressable = !spec.reduceMotion) }
        }
    }
}

@Composable
private fun ActionItem(action: BarAction, modifier: Modifier, pressable: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    val tint = if (action.destructive) scheme.error else scheme.onSurface
    Column(
        modifier
            .pressScale(source, 0.9f, enabled = pressable)
            .clickable(
                interactionSource = source,
                indication = ripple(bounded = false, radius = 28.dp),
                role = Role.Button,
                onClick = action.onClick
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(action.icon, contentDescription = action.label, tint = tint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.height(3.dp))
        Text(
            action.label,
            fontSize = 11.sp,
            color = if (action.destructive) scheme.error else scheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** 详情页的多选操作条：进入多选时从底部滑入，退出时滑出 */
@Composable
fun SelectionBottomBar(visible: Boolean, content: @Composable () -> Unit) {
    androidx.compose.animation.AnimatedVisibility(
        visible = visible,
        enter = androidx.compose.animation.slideInVertically(Motion.enter()) { it } +
            androidx.compose.animation.fadeIn(Motion.enter()),
        exit = androidx.compose.animation.slideOutVertically(Motion.exit()) { it } +
            androidx.compose.animation.fadeOut(Motion.exit()),
        label = "selectionBar"
    ) { content() }
}
