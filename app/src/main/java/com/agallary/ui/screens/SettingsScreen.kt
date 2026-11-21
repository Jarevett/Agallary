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

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "返回") } },
                title = { Text("设置") }
            )
        }
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize()) {
            item { SectionTitle("外观") }
            item {
                Column {
                    ThemeRow("跟随系统", 0, prefs.themeMode) { vm.setThemeMode(0) }
                    ThemeRow("浅色", 1, prefs.themeMode) { vm.setThemeMode(1) }
                    ThemeRow("深色", 2, prefs.themeMode) { vm.setThemeMode(2) }
                }
            }
            item { SectionTitle("网格") }
            item {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("每行显示")
                        Text(
                            "当前 ${prefs.gridColumns} 列",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(
                        onClick = { vm.setGridColumns(prefs.gridColumns - 1) },
                        enabled = prefs.gridColumns > 3
                    ) { Text("−") }
                    Text("${prefs.gridColumns}")
                    TextButton(
                        onClick = { vm.setGridColumns(prefs.gridColumns + 1) },
                        enabled = prefs.gridColumns < 8
                    ) { Text("+") }
                }
            }
            item {
                SwitchRow("时间流显示视频", prefs.showVideos) { vm.setShowVideos(it) }
            }
            item {
                SwitchRow("最新优先", prefs.newestFirst) { vm.setNewestFirst(it) }
            }

            item { SectionTitle("查看器（AvifViewer）") }
            item {
                ChoiceRow(
                    label = "图片解码",
                    options = listOf("自动", "硬件", "软件"),
                    selected = viewerSettings.strategy.ordinal
                ) { i ->
                    scope.launch { viewerStore.setStrategy(DecodeStrategy.entries[i]) }
                }
            }
            item {
                ChoiceRow(
                    label = "视频解码",
                    options = listOf("自动", "硬件", "软件"),
                    selected = viewerSettings.videoDecode.ordinal
                ) { i ->
                    scope.launch { viewerStore.setVideoDecodeMode(VideoDecodeMode.entries[i]) }
                }
            }
            item {
                ChoiceRow(
                    label = "屏幕方向",
                    options = listOf("跟随系统", "纵向", "横向"),
                    selected = viewerSettings.screenOrientation.ordinal
                ) { i ->
                    scope.launch { viewerStore.setScreenOrientation(ScreenOrientation.entries[i]) }
                }
            }
            item {
                SwitchRow("HDR 显示", viewerSettings.hdrEnabled) { on ->
                    scope.launch { viewerStore.setHdrEnabled(on) }
                }
            }
            item {
                SwitchRow("全分辨率解码（更吃内存）", viewerSettings.fullResolution) { on ->
                    scope.launch { viewerStore.setFullResolution(on) }
                }
            }
            item {
                SwitchRow("实况照片循环播放", viewerSettings.motionPhotoLoop) { on ->
                    scope.launch { viewerStore.setMotionPhotoLoop(on) }
                }
            }
            item {
                SwitchRow("记住视频播放位置", viewerSettings.resumePlayback) { on ->
                    scope.launch { viewerStore.setResumePlayback(on) }
                }
            }
            item {
                SwitchRow("启用书签", viewerSettings.bookmarksEnabled) { on ->
                    scope.launch { viewerStore.setBookmarksEnabled(on) }
                }
            }
            item {
                SwitchRow("记录打开历史", viewerSettings.historyEnabled) { on ->
                    scope.launch { viewerStore.setHistoryEnabled(on) }
                }
            }
            item {
                SwitchRow("查看器调试日志", viewerSettings.debugLogging) { on ->
                    scope.launch { viewerStore.setDebugLogging(on) }
                }
            }

            item { SectionTitle("媒体索引") }
            item {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("全盘扫描")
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
            }
            if (prefs.fullScanEnabled) {
                item {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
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

            item { SectionTitle("隐私") }
            item {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("隐藏相册 PIN")
                        Text(
                            if (hasPin) "已设置，进入隐藏相册需输入" else "未设置，首次进入时设置",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (hasPin) TextButton(onClick = { clearPin = true }) { Text("清除") }
                }
            }

            item { SectionTitle("权限") }
            item {
                Text(
                    Permissions.summary(context),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                )
            }
            item {
                Text(
                    "本应用不申请 INTERNET 权限，照片不会被上传。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
                )
            }

            item { SectionTitle("关于") }
            item {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text("A相册 ${BuildConfig.VERSION_NAME}")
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
            item { HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)) }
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
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 16.dp, top = 20.dp, bottom = 6.dp)
    )
}

@Composable
private fun ThemeRow(label: String, value: Int, current: Int, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, Modifier.weight(1f))
        RadioButton(selected = current == value, onClick = onClick)
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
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
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEachIndexed { i, text ->
                FilterChip(
                    selected = i == selected,
                    onClick = { onSelect(i) },
                    label = { Text(text, style = MaterialTheme.typography.labelMedium) }
                )
            }
        }
    }
}
