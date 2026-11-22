package com.agallary.ui.screens

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.material3.FilterChip
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.agallary.BuildConfig
import com.agallary.data.FullScanner
import com.agallary.model.AppSettings
import com.agallary.model.DecodeStrategy
import com.agallary.model.ScreenOrientation
import com.agallary.model.VideoDecodeMode
import com.agallary.ui.GalleryViewModel
import com.agallary.ui.components.ConfirmDialog
import com.agallary.util.Permissions
import kotlinx.coroutines.launch
import com.agallary.data.ThemeStyle
import com.agallary.ui.theme.GlassEdge
import com.agallary.ui.theme.GlassScaffold
import com.agallary.ui.theme.LocalGlass
import com.agallary.ui.theme.glassBarColors
import com.agallary.ui.theme.glassCard
import com.agallary.ui.theme.glassSource
import com.agallary.ui.theme.glassSurface
import com.agallary.ui.theme.plus
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import dev.chrisbanes.haze.HazeState
import androidx.compose.foundation.BorderStroke
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: GalleryViewModel, onBack: () -> Unit, onOpenScanExtras: () -> Unit = {}) {
    val context = LocalContext.current
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    var hasPin by remember { mutableStateOf(false) }
    var clearPin by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val scan by vm.scan.collectAsStateWithLifecycle()

    // 查看器设置与 AvifViewer 共用同一个 DataStore，改完立刻生效
    val viewerStore = remember { com.agallary.av.data.SettingsStore(context) }
    val viewerSettings by viewerStore.settings.collectAsState(initial = AppSettings())

    val allFilesLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (FullScanner.hasAllFilesAccess()) {
            vm.setFullScanEnabled(true)
            vm.startFullScan()
        }
    }

    fun requestAllFilesAccess() {
        if (Build.VERSION.SDK_INT < 30) return
        // 有的 ROM 不认带 package 的 Uri（会静默失败），这里逐个尝试，最后退回不带参数
        val candidates = listOf(
            Intent(
                Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:${context.packageName}")
            ),
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
        )
        candidates.forEach { intent ->
            val ok = runCatching { allFilesLauncher.launch(intent) }.isSuccess
            com.agallary.util.AppLog.i("[Scan] 打开所有文件访问设置：${intent.data} ok=$ok")
            if (ok) return
        }
    }

    LaunchedEffect(Unit) { hasPin = vm.hiddenPinHash() != null }

    GlassScaffold(
        topBar = {
            TopAppBar(
                colors = glassBarColors(),
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "返回") } },
                title = { Text("设置") }
            )
        }
    ) { padding ->
        val listState = androidx.compose.foundation.lazy.rememberLazyListState()
        com.agallary.ui.theme.ReportGlassScrolling(listState)
        LazyColumn(
            Modifier.fillMaxSize(),
            state = listState,
            contentPadding = padding.plus(top = 4.dp, bottom = 24.dp)
        ) {
            item { SectionTitle("外观") }
            item {
                SettingsCard {
                    GlassPreview(prefs.themeStyle)
                    LabeledSegments(
                        label = "风格",
                        options = listOf("毛玻璃", "纯色"),
                        selected = if (prefs.themeStyle == ThemeStyle.GLASS) 0 else 1
                    ) { i -> vm.setThemeStyle(if (i == 0) ThemeStyle.GLASS else ThemeStyle.SOLID) }
                    LabeledSegments(
                        label = "主题",
                        options = listOf("跟随系统", "浅色", "深色"),
                        selected = prefs.themeMode.coerceIn(0, 2)
                    ) { i -> vm.setThemeMode(i) }
                    val spec = LocalGlass.current
                    SwitchRow(
                        "降低特效",
                        prefs.reduceEffects,
                        subtitle = when {
                            prefs.themeStyle != ThemeStyle.GLASS -> "关闭装饰性动效"
                            Build.VERSION.SDK_INT < 32 -> "关闭装饰性动效（本机系统版本不支持实时模糊，已自动使用半透明着色）"
                            !prefs.reduceEffects && !spec.blurActive -> "省电模式下已自动关闭模糊"
                            else -> "关闭实时模糊与装饰性动效，更省电"
                        }
                    ) { vm.setReduceEffects(it) }
                }
            }
            item { SectionTitle("网格") }
            item {
                SettingsCard {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("每行显示", style = rowLabelStyle())
                            Text(
                                "当前 ${prefs.gridColumns} 列（也可以在时间流双指捏合）",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        // 步进器：两个描边圆钮夹一个定宽数字，右缘与开关列对齐（卡片内 16dp）
                        OutlinedIconButton(
                            onClick = { vm.setGridColumns(prefs.gridColumns - 1) },
                            enabled = prefs.gridColumns > 3,
                            modifier = Modifier.size(36.dp),
                            border = stepperBorder(prefs.gridColumns > 3)
                        ) { Icon(Icons.Default.Remove, "减少一列", Modifier.size(18.dp)) }
                        Text(
                            "${prefs.gridColumns}",
                            style = rowLabelStyle(),
                            textAlign = TextAlign.Center,
                            modifier = Modifier.width(32.dp)
                        )
                        OutlinedIconButton(
                            onClick = { vm.setGridColumns(prefs.gridColumns + 1) },
                            enabled = prefs.gridColumns < 8,
                            modifier = Modifier.size(36.dp),
                            border = stepperBorder(prefs.gridColumns < 8)
                        ) { Icon(Icons.Default.Add, "增加一列", Modifier.size(18.dp)) }
                    }
                    CardDivider()
                    SwitchRow("时间流显示视频", prefs.showVideos) { vm.setShowVideos(it) }
                    CardDivider()
                    SwitchRow("最新优先", prefs.newestFirst) { vm.setNewestFirst(it) }
                }
            }

            item { SectionTitle("查看器（AvifViewer）") }
            item {
                SettingsCard {
                    ChoiceRow(
                        label = "图片解码",
                        options = listOf("自动", "硬件", "软件"),
                        selected = viewerSettings.strategy.ordinal
                    ) { i ->
                        scope.launch { viewerStore.setStrategy(DecodeStrategy.entries[i]) }
                    }
                    ChoiceRow(
                        label = "视频解码",
                        options = listOf("自动", "硬件", "软件"),
                        selected = viewerSettings.videoDecode.ordinal
                    ) { i ->
                        scope.launch { viewerStore.setVideoDecodeMode(VideoDecodeMode.entries[i]) }
                    }
                    ChoiceRow(
                        label = "屏幕方向",
                        options = listOf("跟随系统", "纵向", "横向"),
                        selected = viewerSettings.screenOrientation.ordinal
                    ) { i ->
                        scope.launch { viewerStore.setScreenOrientation(ScreenOrientation.entries[i]) }
                    }
                    CardDivider()
                    SwitchRow("HDR 显示", viewerSettings.hdrEnabled) { on ->
                        scope.launch { viewerStore.setHdrEnabled(on) }
                    }
                    SwitchRow("全分辨率解码（更吃内存）", viewerSettings.fullResolution) { on ->
                        scope.launch { viewerStore.setFullResolution(on) }
                    }
                    SwitchRow("实况照片循环播放", viewerSettings.motionPhotoLoop) { on ->
                        scope.launch { viewerStore.setMotionPhotoLoop(on) }
                    }
                    SwitchRow("记住视频播放位置", viewerSettings.resumePlayback) { on ->
                        scope.launch { viewerStore.setResumePlayback(on) }
                    }
                    SwitchRow("启用书签", viewerSettings.bookmarksEnabled) { on ->
                        scope.launch { viewerStore.setBookmarksEnabled(on) }
                    }
                    SwitchRow("记录打开历史", viewerSettings.historyEnabled) { on ->
                        scope.launch { viewerStore.setHistoryEnabled(on) }
                    }
                    SwitchRow("查看器调试日志", viewerSettings.debugLogging) { on ->
                        scope.launch { viewerStore.setDebugLogging(on) }
                    }
                }
            }

            item { SectionTitle("媒体索引") }
            item {
                SettingsCard {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("全盘扫描", style = rowLabelStyle())
                            Text(
                                when {
                                    scan.running -> "正在扫描… 已检查 ${scan.scanned} 个文件，发现 ${scan.found} 条"
                                    scan.error != null -> "扫描失败：${scan.error}"
                                    scan.done -> "已补充 ${scan.found} 条系统未收录的媒体"
                                    prefs.fullScanEnabled && !FullScanner.hasAllFilesAccess() -> "需要「所有文件访问」权限"
                                    else -> "补充 MediaStore 里没有的图片 / 视频 / 音频"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (scan.error != null) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            colors = settingsSwitchColors(),
                            checked = prefs.fullScanEnabled,
                            onCheckedChange = { on ->
                                if (on && !FullScanner.hasAllFilesAccess()) {
                                    vm.setFullScanEnabled(true)
                                    requestAllFilesAccess()
                                } else {
                                    vm.setFullScanEnabled(on)
                                }
                            }
                        )
                    }
                    if (prefs.fullScanEnabled) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(onClick = { vm.startFullScan() }, enabled = !scan.running) {
                                Text("立即重新扫描")
                            }
                            if (!FullScanner.hasAllFilesAccess()) {
                                TextButton(onClick = { requestAllFilesAccess() }) { Text("去授权") }
                            }
                            TextButton(onClick = onOpenScanExtras) { Text("查看扫描补充") }
                        }
                    }
                }
            }

            item { SectionTitle("隐私") }
            item {
                SettingsCard {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("隐藏相册 PIN", style = rowLabelStyle())
                            Text(
                                if (hasPin) "已设置，进入隐藏相册需输入" else "未设置，首次进入时设置",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (hasPin) TextButton(onClick = { clearPin = true }) { Text("清除") }
                    }
                }
            }

            item { SectionTitle("权限") }
            item {
                SettingsCard {
                    Text(
                        Permissions.summary(context),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)
                    )
                    Text(
                        "本应用不申请 INTERNET 权限，照片不会被上传。",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
                    )
                }
            }

            item { SectionTitle("关于") }
            item {
                SettingsCard {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Text("A相册 ${BuildConfig.VERSION_NAME}", style = rowLabelStyle())
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "minSdk 29 · target 35 · 仅 Android",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "日志：files/log/agallary.log",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }

    if (clearPin) {
        ConfirmDialog(
            title = "清除隐藏相册 PIN？",
            text = "清除后，隐藏相册入口不再验证。已隐藏的条目仍会从列表里屏蔽。",
            confirmLabel = "清除",
            destructive = true,
            onConfirm = { scope.launch { vm.setHiddenPin(null) }; hasPin = false },
            onDismiss = { clearPin = false }
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold,
        // 与卡片内文字同一左缘：卡片外边距 16 + 行内边距 16
        modifier = Modifier.padding(start = 32.dp, top = 20.dp, bottom = 8.dp)
    )
}

/** 一组设置：玻璃卡片（纯色下是 surface 卡片），左右 16dp 外边距 */
@Composable
private fun SettingsCard(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .glassCard(RoundedCornerShape(20.dp))
            .padding(vertical = 4.dp),
        content = content
    )
}

@Composable
private fun CardDivider() {
    HorizontalDivider(
        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.12f),
        modifier = Modifier.padding(horizontal = 16.dp)
    )
}

/** 分段选择：风格 / 主题 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LabeledSegments(label: String, options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(label, style = rowLabelStyle())
        Spacer(Modifier.height(8.dp))
        Segments(options, selected, onSelect)
    }
}

/**
 * 外观实时预览：一块静态的彩色样张，上面压一条当前风格的栏位（毛玻璃时真的在模糊样张）。
 * 样张是它自己的模糊来源，与页面的来源互不嵌套。
 */
@Composable
private fun GlassPreview(style: ThemeStyle) {
    val haze = remember { HazeState() }
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .height(96.dp)
            .clip(RoundedCornerShape(16.dp))
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .glassSource(haze)
                .drawBehind {
                    drawRect(Brush.linearGradient(listOf(Color(0xFF1B6F5C), Color(0xFF3A5BA8), Color(0xFFB0577A))))
                    drawCircle(Color(0xFFFFD36E), radius = size.height * 0.42f, center = Offset(size.width * 0.22f, size.height * 0.62f))
                    drawCircle(Color(0xFF7BD8B4), radius = size.height * 0.34f, center = Offset(size.width * 0.62f, size.height * 0.30f))
                    drawCircle(Color.White.copy(alpha = 0.85f), radius = size.height * 0.20f, center = Offset(size.width * 0.86f, size.height * 0.72f))
                }
        )
        Row(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(44.dp)
                .glassSurface(haze, edge = GlassEdge.Top)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                if (style == ThemeStyle.GLASS) "毛玻璃预览" else "纯色预览",
                style = MaterialTheme.typography.labelLarge,
                color = scheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            Text("Aa 文字清晰", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, subtitle: String? = null, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = rowLabelStyle())
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange, colors = settingsSwitchColors())
    }
}

/** 三个以内枚举选项的横向选择行 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChoiceRow(
    label: String,
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit
) {
    // 与「风格 / 主题」同一种控件：同类的单选不再一处分段按钮、一处散开的筛选标签
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(label, style = rowLabelStyle())
        Spacer(Modifier.height(8.dp))
        Segments(options, selected, onSelect)
    }
}

/** 设置页所有行标题的统一字样：16sp、不加 M3 bodyLarge 的 0.5sp 字距（中文加字距显得松散） */
@Composable
private fun rowLabelStyle(): TextStyle = MaterialTheme.typography.bodyLarge.copy(letterSpacing = 0.sp)

/** 分段单选：选中底色走 secondaryContainer（青绿调），描边用 onSurfaceVariant 半透明（深色下 outline 只有约 1.6:1） */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Segments(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val border = scheme.onSurfaceVariant.copy(alpha = 0.5f)
    val colors = SegmentedButtonDefaults.colors(activeBorderColor = border, inactiveBorderColor = border)
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { i, text ->
            SegmentedButton(
                selected = i == selected,
                onClick = { onSelect(i) },
                shape = SegmentedButtonDefaults.itemShape(index = i, count = options.size),
                colors = colors,
                label = { Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1) }
            )
        }
    }
}

/** 未选中的开关：拇指与描边用 onSurfaceVariant（默认 outline 在深色下与轨道只有约 1.1:1，看不出"关"） */
@Composable
private fun settingsSwitchColors(): SwitchColors {
    val scheme = MaterialTheme.colorScheme
    return SwitchDefaults.colors(
        uncheckedThumbColor = scheme.onSurfaceVariant,
        uncheckedBorderColor = scheme.onSurfaceVariant,
        uncheckedTrackColor = scheme.surfaceVariant
    )
}

@Composable
private fun stepperBorder(enabled: Boolean) = BorderStroke(
    1.dp,
    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 0.5f else 0.2f)
)
