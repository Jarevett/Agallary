package com.agallary.ui.screens

import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.ui.res.stringResource
import com.agallary.R
import com.agallary.ui.icons.AppIcons
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.agallary.data.HiddenVault
import com.agallary.data.MediaItem
import com.agallary.data.MediaKind
import com.agallary.ui.GalleryViewModel
import com.agallary.ui.SelectionController
import com.agallary.ui.components.BarAction
import com.agallary.ui.components.ConfirmDialog
import com.agallary.ui.components.EmptyState
import com.agallary.ui.components.GlassActionBar
import com.agallary.ui.components.GlassAlertDialog
import com.agallary.ui.components.GlassDialogPrimaryButton
import com.agallary.ui.components.GlassDialogSecondaryButton
import com.agallary.ui.components.MediaCell
import com.agallary.ui.components.RangeSelectButton
import com.agallary.ui.components.SelectionBottomBar
import com.agallary.ui.components.TactileIconButton
import com.agallary.ui.theme.GalleryTokens
import com.agallary.ui.theme.GlassScaffold
import com.agallary.ui.theme.LocalGlass
import com.agallary.ui.theme.Motion
import com.agallary.ui.theme.ReportGlassScrolling
import com.agallary.ui.theme.glassBarColors
import com.agallary.ui.theme.glassCard
import com.agallary.ui.theme.immutableListOf
import com.agallary.ui.theme.plus
import com.agallary.ui.theme.pressScale
import com.agallary.ui.theme.tabular
import com.agallary.util.AppLog
import com.agallary.util.Fmt
import kotlinx.coroutines.launch
import java.io.File

/** 隐藏媒体解锁模式（R3-9 诱饵模式：输错 PIN 静默进入 DECOY 假隐藏媒体库） */
enum class HiddenAccessMode {
    LOCKED,
    REAL,
    DECOY
}

/** 进程级 PIN 存在态缓存：进入隐藏空间首帧即已知 hasPin，杜绝首帧闪现转圈加载态（Req #7） */
private object HiddenPinCache {
    @Volatile var hasPin: Boolean? = null
}

internal suspend fun prewarmHiddenPinCache(vm: GalleryViewModel) {
    if (HiddenPinCache.hasPin == null) {
        runCatching { HiddenPinCache.hasPin = vm.isVaultPinSet() }
    }
}

private val VaultSelectedCellShape = RoundedCornerShape(10.dp)

/**
 * 隐藏媒体（需求 #11 / #12 / #13 & 第三轮 R3-4 / R3-9）：
 * · 入口：在「媒体库」视图中连续点击顶部「媒体库」大字 5 下进入；
 * · 全新旗舰毛玻璃数字键盘（弹簧按压 + 圆点弹性亮起 + 平滑解锁过渡）；
 * · R3-9 诱饵保护：输入错误 PIN 零错误提示，静默进入假隐藏媒体库显示「暂无隐藏媒体」；
 * · R3-4 恢复控件：多选底栏提供清晰的「恢复」图标控件与「永久删除」。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun HiddenScreen(
    vm: GalleryViewModel,
    mode: HiddenAccessMode,
    onModeChange: (HiddenAccessMode) -> Unit,
    onBack: () -> Unit,
    onOpen: (List<MediaItem>, Int) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val hiddenRefreshTick by vm.hiddenRefreshTick.collectAsStateWithLifecycle()

    val cachedHasPin = HiddenPinCache.hasPin
    var hasPin by remember { mutableStateOf(cachedHasPin ?: false) }
    var ready by remember { mutableStateOf(cachedHasPin != null) }
    var settingPin by remember { mutableStateOf(cachedHasPin == false) }
    var verifyingOldPin by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf("") }
    var items by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var itemsLoaded by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var showSlowLoading by remember { mutableStateOf(false) }
    var busyMessage by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf<List<MediaItem>?>(null) }
    val selection = remember { SelectionController() }

    androidx.activity.compose.BackHandler(enabled = selection.active) { selection.clear() }

    LaunchedEffect(Unit) {
        val set = vm.isVaultPinSet()
        HiddenPinCache.hasPin = set
        hasPin = set
        ready = true
        if (!set) settingPin = true
    }

    fun reload() {
        scope.launch {
            loading = true
            items = vm.vaultItems()
            itemsLoaded = true
            loading = false
        }
    }

    LaunchedEffect(loading) {
        if (loading) {
            kotlinx.coroutines.delay(140L)
            if (loading) showSlowLoading = true
        } else {
            showSlowLoading = false
        }
    }

    LaunchedEffect(mode, hiddenRefreshTick) {
        if (mode == HiddenAccessMode.REAL && vm.isVaultUnlocked) reload()
    }

    val isRealUnlocked = mode == HiddenAccessMode.REAL && vm.isVaultUnlocked

    GlassScaffold(
        topBar = {
            AnimatedContent(
                targetState = isRealUnlocked && selection.active,
                transitionSpec = { Motion.titleSwap(up = targetState) using null },
                label = "hiddenTopBar"
            ) { selecting ->
                if (selecting) {
                    TopAppBar(
                        colors = glassBarColors(MaterialTheme.colorScheme.surface),
                        navigationIcon = { TextButton(onClick = { selection.clear() }) { Text(stringResource(R.string.action_cancel)) } },
                        title = {
                            AnimatedContent(
                                targetState = selection.count,
                                transitionSpec = { Motion.titleSwap(up = targetState > initialState) using null },
                                label = "hiddenSelCount"
                            ) { n -> Text(stringResource(R.string.selected_count, n), style = MaterialTheme.typography.titleLarge.tabular()) }
                        },
                        actions = {
                            if (items.isNotEmpty()) {
                                RangeSelectButton(selection)
                                TextButton(onClick = { selection.selectAll(items) }) { Text(stringResource(R.string.action_select_all)) }
                            }
                        }
                    )
                } else {
                    TopAppBar(
                        colors = glassBarColors(),
                        navigationIcon = {
                            TactileIconButton(onClick = onBack) { Icon(AppIcons.ArrowBack, stringResource(R.string.cd_back)) }
                        },
                        title = { Text(stringResource(R.string.hidden_title), style = MaterialTheme.typography.titleLarge) },
                        actions = {
                            if (isRealUnlocked) {
                                TextButton(onClick = { verifyingOldPin = true }, shape = CircleShape) {
                                    Text(stringResource(R.string.action_change_pin), style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }
                    )
                }
            }
        },
        bottomBar = {
            SelectionBottomBar(isRealUnlocked && selection.active) {
                GlassActionBar(
                    immutableListOf(
                        BarAction(stringResource(R.string.action_restore), AppIcons.Restore) {
                            val target = selection.items
                            selection.clear()
                            scope.launch {
                                busyMessage = context.getString(R.string.hidden_busy_restoring, target.size)
                                val n = vm.unhideVaultItems(target)
                                busyMessage = null
                                Toast.makeText(context, context.getString(R.string.toast_decrypted_restored_count, n), Toast.LENGTH_SHORT).show()
                                reload()
                            }
                        },
                        BarAction(stringResource(R.string.action_delete_permanently), AppIcons.DeleteForever, destructive = true) {
                            confirmDelete = selection.items
                        }
                    )
                )
            }
        }
    ) { padding ->
        val gridPadding = padding.plus(horizontal = 2.dp, top = 2.dp, bottom = 8.dp)
        val hiddenGrid = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
        ReportGlassScrolling(hiddenGrid)
        val stageKey = when {
            busyMessage != null -> 0
            !ready -> -1
            mode == HiddenAccessMode.DECOY -> 1
            !isRealUnlocked -> 2
            !itemsLoaded -> if (showSlowLoading) 3 else -1
            items.isEmpty() -> 4
            else -> 5
        }
        AnimatedContent(
            targetState = stageKey,
            transitionSpec = { Motion.fadeThrough() },
            modifier = Modifier.fillMaxSize(),
            label = "hiddenStage"
        ) { stage ->
            when (stage) {
                -1 -> Box(Modifier.fillMaxSize())
                0 -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
                        if (busyMessage != null) {
                            Spacer(Modifier.height(12.dp))
                            Text(busyMessage!!, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                // R3-9：输错 PIN 静默进入诱饵模式，仅显示一行简洁小字
                1 -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                    Text(
                        stringResource(R.string.hidden_decoy_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                2 -> GlassPinKeypadStage(
                    input = input,
                    onDigit = { d -> if (input.length < 6) input += d },
                    onBackspace = { if (input.isNotEmpty()) input = input.dropLast(1) },
                    onClear = { input = "" },
                    onSubmit = {
                        val attempt = input
                        input = ""
                        scope.launch {
                            val ok = vm.tryUnlockVaultSilent(attempt)
                            if (ok) {
                                AppLog.i("[Hidden] PIN 正确，进入真实隐藏媒体")
                                onModeChange(HiddenAccessMode.REAL)
                                reload()
                            } else {
                                AppLog.i("[Hidden] PIN 不匹配，静默进入假隐藏媒体库")
                                onModeChange(HiddenAccessMode.DECOY)
                            }
                        }
                    },
                    modifier = Modifier.fillMaxSize().padding(padding)
                )
                3 -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.dp)
                }
                4 -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                    EmptyState(
                        title = stringResource(R.string.empty_hidden_title),
                        subtitle = stringResource(R.string.empty_hidden_subtitle),
                        icon = Icons.Default.Lock
                    )
                }
                else -> LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    state = hiddenGrid,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    contentPadding = gridPadding,
                    modifier = Modifier.fillMaxSize()
                ) {
                    itemsIndexed(items, key = { _, it -> it.key }) { index, item ->
                        if (item.volume == HiddenVault.VAULT_VOLUME) {
                            VaultMediaCell(
                                item = item,
                                selection = selection,
                                vm = vm,
                                onClick = {
                                    if (selection.active) selection.handleListClick(items, index, item, scene = "hidden")
                                    else onOpen(items, index)
                                },
                                onLongClick = { selection.enter(item, position = index) }
                            )
                        } else {
                            MediaCell(
                                item = item,
                                selection = selection,
                                onClick = {
                                    if (selection.active) selection.handleListClick(items, index, item, scene = "hidden")
                                    else onOpen(items, index)
                                },
                                onLongClick = { selection.enter(item, position = index) }
                            )
                        }
                    }
                }
            }
        }
    }

    if (verifyingOldPin) {
        VaultUnlockDialog(
            vm = vm,
            title = stringResource(R.string.dialog_verify_pin_title),
            message = stringResource(R.string.dialog_verify_pin_msg),
            confirmLabel = stringResource(R.string.action_next),
            onUnlocked = {
                verifyingOldPin = false
                settingPin = true
            },
            onDismiss = { verifyingOldPin = false }
        )
    }

    if (settingPin) {
        VaultPinDialog(
            firstTime = !hasPin,
            onConfirm = { pin ->
                scope.launch {
                    if (!hasPin) {
                        vm.setupVaultPin(pin)
                        HiddenPinCache.hasPin = true
                        hasPin = true
                        onModeChange(HiddenAccessMode.REAL)
                        reload()
                    } else {
                        val ok = vm.changeVaultPin(pin)
                        Toast.makeText(
                            context,
                            context.getString(if (ok) R.string.toast_pin_changed else R.string.toast_pin_change_failed),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                settingPin = false
            },
            onDismiss = {
                settingPin = false
                if (!hasPin) onBack()
            }
        )
    }

    confirmDelete?.let { target ->
        ConfirmDialog(
            title = stringResource(R.string.dialog_perm_delete_hidden_title, target.size),
            text = stringResource(R.string.dialog_perm_delete_hidden_text),
            confirmLabel = stringResource(R.string.action_delete_permanently),
            destructive = true,
            onConfirm = {
                selection.clear()
                confirmDelete = null
                scope.launch {
                    val n = vm.deleteVaultItemsPermanently(target)
                    Toast.makeText(context, context.getString(R.string.toast_perm_deleted_count, n), Toast.LENGTH_SHORT).show()
                    reload()
                }
            },
            onDismiss = { confirmDelete = null }
        )
    }
}

/** 旗舰毛玻璃数字 PIN 解锁台：柔和光晕锁徽 + 弹性亮起圆点 + 3×4 圆形玻璃按键 + 主解锁胶囊 */
@Composable
private fun GlassPinKeypadStage(
    input: String,
    onDigit: (String) -> Unit,
    onBackspace: () -> Unit,
    onClear: () -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = MaterialTheme.colorScheme
    val spec = LocalGlass.current
    val haptics = LocalHapticFeedback.current

    Column(
        modifier = modifier
            .widthIn(max = 520.dp)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 28.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier
                .size(84.dp)
                .background(
                    Brush.radialGradient(
                        listOf(scheme.primaryContainer.copy(alpha = if (spec.dark) 0.45f else 0.62f), Color.Transparent)
                    ),
                    CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            Box(
                Modifier
                    .size(58.dp)
                    .glassCard(CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Lock, null, modifier = Modifier.size(26.dp), tint = scheme.primary)
            }
        }
        Spacer(Modifier.height(14.dp))
        Text(stringResource(R.string.hidden_locked_title), style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.hidden_locked_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 280.dp)
        )

        // 6 格弹性发光 PIN 圆点
        Spacer(Modifier.height(24.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            for (idx in 0 until 6) {
                val filled = idx < input.length
                val scale by animateFloatAsState(
                    targetValue = if (filled) 1.18f else 1f,
                    animationSpec = if (spec.reduceMotion) Motion.standard(Motion.REDUCE) else Motion.expressiveSpring(),
                    label = "pinDotScale"
                )
                val dotColor by animateColorAsState(
                    targetValue = if (filled) scheme.primary else Color.Transparent,
                    animationSpec = Motion.standard(if (spec.reduceMotion) Motion.REDUCE else Motion.MICRO),
                    label = "pinDotColor"
                )
                Box(
                    Modifier
                        .size(13.dp)
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                        }
                        .clip(CircleShape)
                        .background(dotColor, CircleShape)
                        .border(
                            width = 1.5.dp,
                            color = if (filled) scheme.primary else scheme.onSurfaceVariant.copy(alpha = if (idx < 4) 0.45f else 0.24f),
                            shape = CircleShape
                        )
                )
            }
        }

        // 3×4 触感圆形毛玻璃键盘
        Spacer(Modifier.height(28.dp))
        val rows = remember {
            listOf(
                listOf("1", "2", "3"),
                listOf("4", "5", "6"),
                listOf("7", "8", "9")
            )
        }
        Column(
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            rows.forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    row.forEach { d ->
                        PinDigitKey(digit = d) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onDigit(d)
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                PinActionKey(
                    label = stringResource(R.string.action_clear),
                    enabled = input.isNotEmpty(),
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onClear()
                    }
                )
                PinDigitKey(digit = "0") {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onDigit("0")
                }
                PinIconKey(
                    icon = AppIcons.Backspace,
                    contentDescription = stringResource(R.string.cd_backspace),
                    enabled = input.isNotEmpty(),
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onBackspace()
                    }
                )
            }
        }

        Spacer(Modifier.height(24.dp))
        val unlockEnabled = input.length >= 4
        val unlockSource = remember { MutableInteractionSource() }
        Button(
            onClick = onSubmit,
            enabled = unlockEnabled,
            interactionSource = unlockSource,
            shape = CircleShape,
            contentPadding = PaddingValues(horizontal = 36.dp, vertical = 14.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = scheme.primary,
                contentColor = scheme.onPrimary
            ),
            modifier = Modifier
                .widthIn(min = 180.dp)
                .pressScale(unlockSource, 0.94f, enabled = unlockEnabled && !spec.reduceMotion)
        ) {
            Text(stringResource(R.string.action_unlock), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun PinDigitKey(digit: String, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val spec = LocalGlass.current
    Box(
        Modifier
            .size(68.dp)
            .pressScale(source, 0.88f, enabled = !spec.reduceMotion)
            .glassCard(CircleShape)
            .clickable(
                interactionSource = source,
                indication = ripple(),
                role = Role.Button,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            digit,
            style = MaterialTheme.typography.headlineSmall.tabular(),
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun PinActionKey(label: String, enabled: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val spec = LocalGlass.current
    Box(
        Modifier
            .size(68.dp)
            .pressScale(source, 0.88f, enabled = enabled && !spec.reduceMotion)
            .clip(CircleShape)
            .clickable(
                enabled = enabled,
                interactionSource = source,
                indication = ripple(),
                role = Role.Button,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 0.90f else 0.35f)
        )
    }
}

@Composable
private fun PinIconKey(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val source = remember { MutableInteractionSource() }
    val spec = LocalGlass.current
    Box(
        Modifier
            .size(68.dp)
            .pressScale(source, 0.88f, enabled = enabled && !spec.reduceMotion)
            .clip(CircleShape)
            .clickable(
                enabled = enabled,
                interactionSource = source,
                indication = ripple(),
                role = Role.Button,
                onClick = onClick
            )
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 0.90f else 0.35f),
            modifier = Modifier.size(22.dp)
        )
    }
}

/** 隐藏媒体格子：统一选中内缩动画与胶囊时长角标 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VaultMediaCell(
    item: MediaItem,
    selection: SelectionController,
    vm: GalleryViewModel,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val selected by remember(selection, item.key) {
        derivedStateOf { selection.map.containsKey(item.key) }
    }
    val scheme = MaterialTheme.colorScheme
    val spec = LocalGlass.current
    val context = LocalContext.current
    val thumbPath by produceState<String?>(
        initialValue = item.path.takeIf { it.isNotBlank() },
        key1 = item.key,
        key2 = item.path
    ) {
        if (item.kind == MediaKind.AUDIO) {
            value = null
        } else if (value.isNullOrBlank()) {
            value = vm.ensureVaultThumb(item)
        }
    }
    val thumbRequest = remember(context, thumbPath) {
        thumbPath?.takeIf { it.isNotBlank() }?.let { p ->
            ImageRequest.Builder(context)
                .data(File(p))
                .size(384)
                .diskCachePolicy(CachePolicy.DISABLED)
                .memoryCachePolicy(CachePolicy.ENABLED)
                .crossfade(false)
                .build()
        }
    }
    val selInsetScale = if (selection.active) {
        animateFloatAsState(
            targetValue = if (selected) 0.90f else 1f,
            animationSpec = if (spec.reduceMotion) Motion.standard(Motion.REDUCE) else Motion.tactileSpring(),
            label = "vaultCellScale"
        ).value
    } else 1f

    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .background(if (selection.active && selected) scheme.primaryContainer.copy(alpha = 0.25f) else Color.Transparent)
            .graphicsLayer {
                if (selInsetScale != 1f) {
                    scaleX = selInsetScale
                    scaleY = selInsetScale
                    clip = true
                    shape = VaultSelectedCellShape
                }
            }
            .background(
                if (item.kind == MediaKind.AUDIO) scheme.primaryContainer.copy(alpha = 0.45f)
                else scheme.surfaceVariant
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        when {
            item.kind == MediaKind.AUDIO -> {
                Column(
                    Modifier.fillMaxSize().padding(8.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        AppIcons.MusicNoteOutlined,
                        contentDescription = stringResource(R.string.cd_audio),
                        tint = scheme.onPrimaryContainer,
                        modifier = Modifier.size(32.dp)
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        item.name,
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center
                    )
                }
            }
            thumbRequest != null -> {
                AsyncImage(
                    model = thumbRequest,
                    contentDescription = item.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
            else -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Lock, null, tint = scheme.onSurfaceVariant.copy(alpha = 0.5f))
                }
            }
        }

        if (item.isVideo) {
            Row(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(5.dp)
                    .clip(CircleShape)
                    .background(Color(0x9E0A0E12))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.PlayArrow, null, tint = Color.White, modifier = Modifier.size(11.dp))
                if (item.durationMs > 0) {
                    Text(
                        Fmt.duration(item.durationMs),
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        if (selection.active) {
            val p by animateFloatAsState(
                targetValue = if (selected) 1f else 0f,
                animationSpec = if (spec.reduceMotion) Motion.standard(Motion.REDUCE) else Motion.pop(),
                label = "vaultCheck"
            )
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.30f))
                    .border(1.5.dp, Color.White.copy(alpha = 0.90f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = p
                            scaleY = p
                            alpha = p.coerceIn(0f, 1f)
                        }
                        .background(scheme.primary, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Check, null, tint = scheme.onPrimary, modifier = Modifier.size(14.dp))
                }
            }
        }
    }
}

/** 设置或修改隐藏媒体 PIN 的对话框 */
@Composable
fun VaultPinDialog(firstTime: Boolean, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var pin by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    GlassAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (firstTime) R.string.dialog_setup_pin_title else R.string.dialog_change_pin_title), style = MaterialTheme.typography.titleLarge) },
        text = {
            Column {
                Text(
                    stringResource(R.string.dialog_pin_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = pin,
                    onValueChange = { pin = it.filter { c -> c.isDigit() }.take(6) },
                    label = { Text(stringResource(R.string.label_new_pin)) },
                    singleLine = true,
                    shape = GalleryTokens.ControlShape,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = confirm,
                    onValueChange = { confirm = it.filter { c -> c.isDigit() }.take(6) },
                    label = { Text(stringResource(R.string.label_confirm_pin)) },
                    singleLine = true,
                    shape = GalleryTokens.ControlShape,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            GlassDialogPrimaryButton(
                label = stringResource(R.string.action_ok),
                enabled = pin.length >= 4 && pin == confirm,
                onClick = { onConfirm(pin) }
            )
        },
        dismissButton = { GlassDialogSecondaryButton(label = stringResource(R.string.action_cancel), onClick = onDismiss) }
    )
}

/** 锁定提示：还要等多久 */
internal fun lockedText(context: android.content.Context, untilMs: Long): String {
    val sec = ((untilMs - System.currentTimeMillis()) / 1000).coerceAtLeast(1)
    return if (sec >= 60) {
        context.getString(R.string.pin_locked_minutes, ((sec + 59) / 60).toInt())
    } else {
        context.getString(R.string.pin_locked_seconds, sec.toInt())
    }
}

/** 验证 PIN（修改 PIN 前验证旧 PIN，或在时间轴/查看器触发「隐藏」但尚未解锁时使用） */
@Composable
fun VaultUnlockDialog(
    vm: GalleryViewModel,
    title: String = stringResource(R.string.dialog_enter_pin_title),
    message: String = stringResource(R.string.dialog_enter_pin_msg),
    confirmLabel: String = stringResource(R.string.action_verify_and_hide),
    onUnlocked: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    GlassAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = {
            Column {
                Text(message, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = pin,
                    onValueChange = { pin = it.filter { c -> c.isDigit() }.take(6); error = null },
                    label = { Text(stringResource(R.string.label_current_pin)) },
                    singleLine = true,
                    shape = GalleryTokens.ControlShape,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    modifier = Modifier.fillMaxWidth()
                )
                if (error != null) {
                    Spacer(Modifier.height(6.dp))
                    Text(error!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                }
            }
        },
        confirmButton = {
            GlassDialogPrimaryButton(
                label = confirmLabel,
                enabled = pin.length >= 4,
                onClick = {
                    val attempt = pin
                    scope.launch {
                        when (val r = vm.unlockVault(attempt)) {
                            GalleryViewModel.PinCheck.Ok -> onUnlocked()
                            is GalleryViewModel.PinCheck.Wrong -> error = context.getString(R.string.error_pin_wrong)
                            is GalleryViewModel.PinCheck.Locked -> error = lockedText(context, r.untilMs)
                        }
                    }
                }
            )
        },
        dismissButton = { GlassDialogSecondaryButton(label = stringResource(R.string.action_cancel), onClick = onDismiss) }
    )
}
