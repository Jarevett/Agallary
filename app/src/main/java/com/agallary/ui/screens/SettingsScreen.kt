package com.agallary.ui.screens

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import com.agallary.R
import com.agallary.ui.icons.AppIcons
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.agallary.BuildConfig
import com.agallary.data.FullScanner
import com.agallary.data.ThemeStyle
import com.agallary.model.AppSettings
import com.agallary.model.DecodeStrategy
import com.agallary.model.ScreenOrientation
import com.agallary.model.VideoDecodeMode
import com.agallary.ui.GalleryViewModel
import com.agallary.ui.components.GlassAlertDialog
import com.agallary.ui.components.GlassDialogPrimaryButton
import com.agallary.ui.components.GlassDialogSecondaryButton
import com.agallary.ui.components.TactileIconButton
import com.agallary.ui.theme.GalleryTokens
import com.agallary.ui.theme.GlassEdge
import com.agallary.ui.theme.GlassScaffold
import com.agallary.ui.theme.ImmutableList
import com.agallary.ui.theme.ImmutableSet
import com.agallary.ui.theme.LocalGlass
import com.agallary.ui.theme.Motion
import com.agallary.ui.theme.ReportGlassScrolling
import com.agallary.ui.theme.glassBarColors
import com.agallary.ui.theme.glassCard
import com.agallary.ui.theme.glassSource
import com.agallary.ui.theme.glassSurface
import com.agallary.ui.theme.immutableListOf
import com.agallary.ui.theme.plus
import com.agallary.ui.theme.pressScale
import com.agallary.ui.theme.tabular
import com.agallary.ui.theme.toImmutableSet
import com.agallary.util.Fmt
import com.agallary.util.LocaleHelper
import com.agallary.util.ThumbPrebuildState
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private val GlassPreviewShape = RoundedCornerShape(18.dp)
private val SegmentTrackShape = RoundedCornerShape(14.dp)
private val SegmentThumbShape = RoundedCornerShape(11.dp)

@androidx.compose.runtime.Immutable
private data class LanguageOption(val tag: String, val endonym: String?)

/** 10 种原生自称语言 + 跟随系统（确保用户切到任意语言后都能轻松切回） */
private val APP_LANGUAGE_OPTIONS = immutableListOf(
    LanguageOption("", null),
    LanguageOption("zh", "简体中文"),
    LanguageOption("en", "English"),
    LanguageOption("fr", "Français"),
    LanguageOption("ru", "Русский"),
    LanguageOption("es", "Español"),
    LanguageOption("ar", "العربية"),
    LanguageOption("de", "Deutsch"),
    LanguageOption("ja", "日本語"),
    LanguageOption("ko", "한국어"),
    LanguageOption("pt", "Português")
)

/** 设置页进程级热缓存：打开设置页首帧直接命中真实偏好与缓存大小，零首帧默认值闪跳（Req #1） */
private object SettingsScreenCache {
    @Volatile var viewerSettings: AppSettings? = null
    @Volatile var cacheStats: com.agallary.util.ThumbCacheStats? = null
    @Volatile var hasDiagLog: Boolean? = null
}

internal suspend fun prewarmSettingsCache(context: Context) {
    if (SettingsScreenCache.viewerSettings == null) {
        runCatching {
            val store = com.agallary.av.data.SettingsStore(context.applicationContext)
            SettingsScreenCache.viewerSettings = store.settings.firstOrNull()
        }
    }
}

/**
 * 软件设置页（2.4.2 信息架构重构）：
 * · 精炼为 5 大直觉分组：外观 / 浏览与播放 / 媒体库与整理 / 缓存与智能分析（Lite 版仅显示「缩略图与缓存」） / 关于与诊断；
 * · 克制信息密度：标题已表意清晰的条目不加小字解释（subtitle = null）；保留的小字仅呈现极短实时状态/容量/统计；
 * · Lite 风味严格门控 `BuildConfig.ENABLE_AI && AiEngine.isAvailable`，零 AI 条目与文案。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: GalleryViewModel, onBack: () -> Unit, onOpenScanExtras: () -> Unit = {}) {
    val context = LocalContext.current
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    val powerSaveMode by vm.powerSaveMode.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val scan by vm.scan.collectAsStateWithLifecycle()
    val prebuild by vm.thumbPrebuildState.collectAsStateWithLifecycle()
    val clearingThumbs by vm.clearingThumbs.collectAsStateWithLifecycle()
    val aiEnabled = BuildConfig.ENABLE_AI && com.agallary.ai.AiEngine.isAvailable
    val aiProgress by vm.aiAnalysisProgress.collectAsStateWithLifecycle()
    val aiStats by vm.aiStats.collectAsStateWithLifecycle()
    var showAddExclude by remember { mutableStateOf(false) }
    var showLanguageDialog by remember { mutableStateOf(false) }
    var showPrebuildDialog by remember { mutableStateOf(false) }
    var showClearThumbsConfirm by remember { mutableStateOf(false) }
    var showClearAiConfirm by remember { mutableStateOf(false) }
    var prebuildDismissedByUser by remember { mutableStateOf(false) }
    var cacheSizeTick by remember { mutableIntStateOf(0) }
    var diagLogTick by remember { mutableIntStateOf(0) }
    var exportingLog by remember { mutableStateOf(false) }
    val cacheStats by produceState<com.agallary.util.ThumbCacheStats?>(initialValue = SettingsScreenCache.cacheStats, cacheSizeTick) {
        // 首次进入设置页时延后 420ms 再扫缩略图磁盘目录，避免与转场进场动画争抢双核 CPU
        if (cacheSizeTick == 0) kotlinx.coroutines.delay(420L)
        val stats = vm.thumbCacheStats()
        SettingsScreenCache.cacheStats = stats
        value = stats
    }
    val hasDiagLog by produceState(initialValue = SettingsScreenCache.hasDiagLog ?: false, diagLogTick) {
        val has = withContext(Dispatchers.IO) { vm.hasPrebuildDiagLog() }
        SettingsScreenCache.hasDiagLog = has
        value = has
    }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(420L)
        val (allFiles, hasLog) = withContext(Dispatchers.IO) {
            com.agallary.util.AppLog.flushBlocking()
            FullScanner.hasAllFilesAccess() to vm.hasPrebuildDiagLog()
        }
        if (SettingsScreenCache.hasDiagLog != hasLog) {
            SettingsScreenCache.hasDiagLog = hasLog
            diagLogTick++
        }
        com.agallary.util.AppLog.i(
            "[Settings] 打开设置页 hasAllFilesAccess=$allFiles hasLog=$hasLog"
        )
    }
    LaunchedEffect(prebuild.running, prebuild.finished, prebuild.cancelled, prebuild.aborted) {
        if (prebuild.running || prebuild.finished || prebuild.cancelled || prebuild.aborted) {
            diagLogTick++
        }
        if (prebuild.finished || prebuild.cancelled || prebuild.aborted) {
            cacheSizeTick++
        }
    }

    val appSettingsStore = remember(context) { com.agallary.data.SettingsStore(context.applicationContext) }
    val viewerStore = remember { com.agallary.av.data.SettingsStore(context.applicationContext) }
    val viewerSettings by viewerStore.settings.collectAsState(initial = SettingsScreenCache.viewerSettings ?: AppSettings())
    LaunchedEffect(viewerSettings) {
        SettingsScreenCache.viewerSettings = viewerSettings
    }

    var waitingAllFilesReturn by remember { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && waitingAllFilesReturn) {
                waitingAllFilesReturn = false
                val granted = FullScanner.hasAllFilesAccess()
                com.agallary.util.AppLog.i("[Scan] 所有文件访问授权返回：granted=$granted")
                if (granted) {
                    vm.startFullScan()
                } else {
                    vm.markScanNeedsPermission()
                    Toast.makeText(context, context.getString(R.string.toast_all_files_denied), Toast.LENGTH_SHORT).show()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun requestAllFilesAccess() {
        if (Build.VERSION.SDK_INT < 30) return
        val candidates = listOf(
            Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:${context.packageName}")
            ),
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
        )
        candidates.forEach { intent ->
            val ok = runCatching {
                if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
            }.isSuccess
            com.agallary.util.AppLog.i("[Scan] 打开所有文件访问设置：${intent.action} data=${intent.data} ok=$ok")
            if (ok) {
                waitingAllFilesReturn = true
                return
            }
        }
        com.agallary.util.AppLog.w("[Scan] 无法打开所有文件访问设置页")
        Toast.makeText(context, context.getString(R.string.toast_all_files_open_failed), Toast.LENGTH_SHORT).show()
    }

    val styleGlass = stringResource(R.string.style_glass)
    val styleTransparent = stringResource(R.string.style_transparent)
    val styleSolid = stringResource(R.string.style_solid)
    val styleOptions = remember(styleGlass, styleTransparent, styleSolid) {
        immutableListOf(styleGlass, styleTransparent, styleSolid)
    }
    val themeSystem = stringResource(R.string.theme_system)
    val themeLight = stringResource(R.string.theme_light)
    val themeDark = stringResource(R.string.theme_dark)
    val themeOptions = remember(themeSystem, themeLight, themeDark) {
        immutableListOf(themeSystem, themeLight, themeDark)
    }
    val decodeAuto = stringResource(R.string.decode_auto)
    val decodeHw = stringResource(R.string.decode_hardware)
    val decodeSw = stringResource(R.string.decode_software)
    val decodeOptions = remember(decodeAuto, decodeHw, decodeSw) {
        immutableListOf(decodeAuto, decodeHw, decodeSw)
    }
    val orientSystem = stringResource(R.string.orient_system)
    val orientPortrait = stringResource(R.string.orient_portrait)
    val orientLandscape = stringResource(R.string.orient_landscape)
    val orientationOptions = remember(orientSystem, orientPortrait, orientLandscape) {
        immutableListOf(orientSystem, orientPortrait, orientLandscape)
    }
    val activeLangTag = remember(prefs.appLanguage, context) {
        prefs.appLanguage.ifBlank { LocaleHelper.getSavedTag(context) }
    }
    val followSystemLangLabel = stringResource(R.string.lang_follow_system)
    val activeLangDisplay = remember(activeLangTag, followSystemLangLabel) {
        APP_LANGUAGE_OPTIONS.firstOrNull { it.tag == activeLangTag }?.endonym ?: followSystemLangLabel
    }

    GlassScaffold(
        topBar = {
            TopAppBar(
                colors = glassBarColors(),
                navigationIcon = {
                    TactileIconButton(onClick = onBack) { Icon(AppIcons.ArrowBack, stringResource(R.string.cd_back)) }
                },
                title = { Text(stringResource(R.string.settings_title), style = MaterialTheme.typography.titleLarge) }
            )
        }
    ) { padding ->
        val listState = androidx.compose.foundation.lazy.rememberLazyListState()
        ReportGlassScrolling(listState)
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            Modifier.widthIn(max = 680.dp).fillMaxSize(),
            state = listState,
            contentPadding = padding.plus(top = 6.dp, bottom = 28.dp)
        ) {
            // ---- 1. 外观 ----
            item(key = "sec_appearance") { SectionTitle(stringResource(R.string.settings_sec_appearance)) }
            item(key = "card_appearance") {
                SettingsCard {
                    val effectivePreviewStyle = com.agallary.data.PowerSavePolicy.effectiveThemeStyle(
                        userStyle = prefs.themeStyle,
                        isPowerSave = powerSaveMode,
                        disableGlassOnPowerSave = prefs.powerSaveDisableGlass
                    )
                    GlassPreview(effectivePreviewStyle)
                    LabeledSegments(
                        label = stringResource(R.string.settings_style),
                        options = styleOptions,
                        selected = when (prefs.themeStyle) {
                            ThemeStyle.GLASS -> 0
                            ThemeStyle.TRANSPARENT -> 1
                            ThemeStyle.SOLID -> 2
                        }
                    ) { i ->
                        vm.setThemeStyle(
                            when (i) {
                                0 -> ThemeStyle.GLASS
                                1 -> ThemeStyle.TRANSPARENT
                                else -> ThemeStyle.SOLID
                            }
                        )
                    }
                    LabeledSegments(
                        label = stringResource(R.string.settings_theme),
                        options = themeOptions,
                        selected = prefs.themeMode.coerceIn(0, 2)
                    ) { i -> vm.setThemeMode(i) }
                    CardDivider()
                    SwitchRow(
                        label = stringResource(R.string.settings_power_save_disable_glass),
                        checked = prefs.powerSaveDisableGlass,
                        subtitle = if (powerSaveMode && prefs.powerSaveDisableGlass && prefs.themeStyle == ThemeStyle.GLASS) {
                            stringResource(R.string.settings_power_save_active_now)
                        } else null
                    ) { vm.setPowerSaveDisableGlass(it) }
                    CardDivider()
                    val langRowSource = remember { MutableInteractionSource() }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .pressScale(langRowSource, 0.985f, enabled = !LocalGlass.current.reduceMotion)
                            .clickable(interactionSource = langRowSource, indication = ripple()) {
                                showLanguageDialog = true
                            }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            stringResource(R.string.settings_language),
                            style = rowLabelStyle(),
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            activeLangDisplay,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            AppIcons.ChevronRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            // ---- 2. 浏览与播放 ----
            item(key = "sec_browse_playback") { SectionTitle(stringResource(R.string.settings_sec_browse_playback)) }
            item(key = "card_browse_playback") {
                SettingsCard {
                    SwitchRow(stringResource(R.string.settings_show_videos), prefs.showVideos) { vm.setShowVideos(it) }
                    CardDivider()
                    SwitchRow(stringResource(R.string.settings_show_audio), prefs.showAudioInTimeline) { vm.setShowAudioInTimeline(it) }
                    CardDivider()
                    SwitchRow(stringResource(R.string.settings_newest_first), prefs.newestFirst) { vm.setNewestFirst(it) }
                    CardDivider()
                    SwitchRow(stringResource(R.string.settings_hdr), viewerSettings.hdrEnabled) { on ->
                        scope.launch { viewerStore.setHdrEnabled(on) }
                    }
                    CardDivider()
                    SwitchRow(
                        label = stringResource(R.string.settings_power_save_disable_hdr),
                        checked = prefs.powerSaveDisableHdr,
                        subtitle = if (powerSaveMode && prefs.powerSaveDisableHdr && viewerSettings.hdrEnabled) {
                            stringResource(R.string.settings_power_save_active_now)
                        } else null
                    ) { vm.setPowerSaveDisableHdr(it) }
                    CardDivider()
                    SwitchRow(
                        label = stringResource(R.string.settings_full_res),
                        checked = viewerSettings.fullResolution,
                        subtitle = stringResource(R.string.settings_full_res_sub)
                    ) { on ->
                        scope.launch { viewerStore.setFullResolution(on) }
                    }
                    CardDivider()
                    SwitchRow(stringResource(R.string.settings_motion_loop), viewerSettings.motionPhotoLoop) { on ->
                        scope.launch { viewerStore.setMotionPhotoLoop(on) }
                    }
                    CardDivider()
                    SwitchRow(stringResource(R.string.settings_resume_playback), viewerSettings.resumePlayback) { on ->
                        scope.launch { viewerStore.setResumePlayback(on) }
                    }
                    CardDivider()
                    SwitchRow(stringResource(R.string.settings_bg_video), prefs.backgroundVideoPlay) { on ->
                        scope.launch {
                            appSettingsStore.setBackgroundVideoPlay(on)
                            com.agallary.util.AppLog.i("[Settings] background_video_play -> $on")
                        }
                    }
                    CardDivider()
                    ChoiceRow(
                        label = stringResource(R.string.settings_orientation),
                        options = orientationOptions,
                        selected = viewerSettings.screenOrientation.ordinal
                    ) { i ->
                        scope.launch { viewerStore.setScreenOrientation(ScreenOrientation.entries[i]) }
                    }
                    ChoiceRow(
                        label = stringResource(R.string.settings_image_decode),
                        options = decodeOptions,
                        selected = viewerSettings.strategy.ordinal
                    ) { i ->
                        scope.launch { viewerStore.setStrategy(DecodeStrategy.entries[i]) }
                    }
                    ChoiceRow(
                        label = stringResource(R.string.settings_video_decode),
                        options = decodeOptions,
                        selected = viewerSettings.videoDecode.ordinal
                    ) { i ->
                        scope.launch { viewerStore.setVideoDecodeMode(VideoDecodeMode.entries[i]) }
                    }
                }
            }

            // ---- 3. 媒体库与整理 ----
            item(key = "sec_library_org") { SectionTitle(stringResource(R.string.settings_sec_library_org)) }
            item(key = "card_library_org") {
                SettingsCard {
                    SwitchRow(stringResource(R.string.settings_bookmarks), viewerSettings.bookmarksEnabled) { on ->
                        scope.launch { viewerStore.setBookmarksEnabled(on) }
                    }
                    CardDivider()
                    SwitchRow(stringResource(R.string.settings_history), viewerSettings.historyEnabled) { on ->
                        scope.launch { viewerStore.setHistoryEnabled(on) }
                    }
                    CardDivider()
                    val scanStatusText = when {
                        scan.running -> stringResource(R.string.scan_running, scan.scanned, scan.found)
                        scan.error != null -> stringResource(R.string.scan_failed, scan.error.orEmpty())
                        scan.done -> stringResource(R.string.scan_done, scan.found)
                        scan.needsPermission && !FullScanner.hasAllFilesAccess() -> stringResource(R.string.scan_needs_perm)
                        else -> null
                    }
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                    ) {
                        Text(stringResource(R.string.settings_full_scan), style = rowLabelStyle())
                        if (scanStatusText != null) {
                            Spacer(Modifier.height(2.dp))
                            Text(
                                scanStatusText,
                                style = MaterialTheme.typography.labelSmall.tabular(),
                                color = if (scan.error != null) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            SettingsPillButton(
                                label = stringResource(R.string.action_rescan_now),
                                emphasized = true,
                                enabled = !scan.running,
                                onClick = {
                                    val granted = FullScanner.hasAllFilesAccess()
                                    com.agallary.util.AppLog.i("[Scan] 点击立即重新扫描 hasAllFilesAccess=$granted")
                                    if (granted) {
                                        vm.startFullScan()
                                    } else {
                                        vm.markScanNeedsPermission()
                                        requestAllFilesAccess()
                                    }
                                }
                            )
                            SettingsPillButton(
                                label = stringResource(R.string.action_view_scan_extras),
                                emphasized = false,
                                onClick = {
                                    com.agallary.util.AppLog.i("[Scan] 点击查看扫描补充")
                                    onOpenScanExtras()
                                }
                            )
                        }
                    }

                    CardDivider()
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(stringResource(R.string.settings_excluded_folders), style = rowLabelStyle())
                            if (prefs.excludedFolders.isNotEmpty()) {
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    stringResource(R.string.settings_excluded_count_short, prefs.excludedFolders.size),
                                    style = MaterialTheme.typography.labelSmall.tabular(),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                        }
                        SettingsPillButton(
                            label = stringResource(R.string.action_add),
                            emphasized = false,
                            onClick = { showAddExclude = true }
                        )
                    }
                    val sortedExcluded = remember(prefs.excludedFolders) { prefs.excludedFolders.sorted() }
                    sortedExcluded.forEach { dir ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 10.dp, top = 3.dp, bottom = 3.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                AppIcons.FolderOff,
                                null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                dir,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            TactileIconButton(
                                onClick = { vm.removeExcludedFolder(dir) },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = stringResource(R.string.cd_remove_excluded),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                    if (sortedExcluded.isNotEmpty()) Spacer(Modifier.height(8.dp))
                }
            }

            // ---- 4. 缓存与智能分析（Lite 版仅「缩略图与缓存」） ----
            item(key = "sec_cache") {
                SectionTitle(
                    stringResource(if (aiEnabled) R.string.settings_sec_cache_ai else R.string.settings_sec_cache)
                )
            }
            item(key = "card_cache") {
                SettingsCard {
                    val triggerPrebuild = {
                        if (!clearingThumbs) {
                            prebuildDismissedByUser = false
                            showPrebuildDialog = true
                            if (!prebuild.running) vm.startThumbPrebuild()
                        }
                    }
                    val rowSource = remember { MutableInteractionSource() }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .pressScale(rowSource, 0.985f, enabled = !clearingThumbs && !LocalGlass.current.reduceMotion)
                            .clickable(
                                enabled = !clearingThumbs,
                                interactionSource = rowSource,
                                indication = ripple(),
                                onClick = triggerPrebuild
                            )
                            .padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(stringResource(R.string.settings_prebuild_thumbs), style = rowLabelStyle())
                            Spacer(Modifier.height(2.dp))
                            val cacheText = cacheStats?.let { st ->
                                if (st.bytes > 0L) stringResource(R.string.settings_cache_size, Fmt.size(st.bytes))
                                else stringResource(R.string.settings_cache_zero)
                            } ?: stringResource(R.string.settings_cache_calculating)
                            Text(
                                cacheText,
                                style = MaterialTheme.typography.labelSmall.tabular(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                        SettingsPillButton(
                            label = stringResource(
                                if (prebuild.running && !prebuildDismissedByUser) R.string.action_view_progress
                                else R.string.action_start_prebuild
                            ),
                            emphasized = true,
                            enabled = !clearingThumbs,
                            onClick = triggerPrebuild
                        )
                    }

                    CardDivider()

                    val hasThumbCache = (cacheStats?.files ?: 0) > 0 || (cacheStats?.bytes ?: 0L) > 0L
                    val canClearThumbs = !prebuild.running && !clearingThumbs && hasThumbCache
                    val clearRowSource = remember { MutableInteractionSource() }
                    val clearSubtitleState = when {
                        clearingThumbs -> "clearing"
                        prebuild.running -> "blocked"
                        hasThumbCache -> "used:${cacheStats!!.bytes}:${cacheStats!!.files}"
                        else -> "none"
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .pressScale(clearRowSource, 0.985f, enabled = canClearThumbs && !LocalGlass.current.reduceMotion)
                            .clickable(
                                enabled = canClearThumbs,
                                interactionSource = clearRowSource,
                                indication = ripple(),
                                onClick = { showClearThumbsConfirm = true }
                            )
                            .padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(stringResource(R.string.settings_clear_thumbs), style = rowLabelStyle())
                            if (clearSubtitleState != "none") {
                                Spacer(Modifier.height(2.dp))
                                val reduce = LocalGlass.current.reduceMotion
                                AnimatedContent(
                                    targetState = clearSubtitleState,
                                    transitionSpec = {
                                        val dur = if (reduce) Motion.REDUCE else Motion.MEDIUM
                                        (fadeIn(Motion.smooth(dur)) + slideInVertically(Motion.smooth(dur)) { it / 4 }) togetherWith
                                            (fadeOut(Motion.exit(dur)) + slideOutVertically(Motion.exit(dur)) { -it / 4 })
                                    },
                                    label = "clearThumbsSub"
                                ) { stateKey ->
                                    when {
                                        stateKey == "clearing" -> Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(14.dp),
                                                strokeWidth = 1.8.dp,
                                                color = MaterialTheme.colorScheme.error
                                            )
                                            Text(
                                                stringResource(R.string.settings_clearing_thumbs),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.error,
                                                maxLines = 1
                                            )
                                        }
                                        stateKey == "blocked" -> Text(
                                            stringResource(R.string.clear_thumbs_blocked_prebuild),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1
                                        )
                                        stateKey.startsWith("used:") -> {
                                            val st = cacheStats
                                            if (st != null) {
                                                Text(
                                                    stringResource(R.string.settings_clear_thumbs_sub, Fmt.size(st.bytes), st.files),
                                                    style = MaterialTheme.typography.labelSmall.tabular(),
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1
                                                )
                                            }
                                        }
                                        else -> Unit
                                    }
                                }
                            }
                        }
                        SettingsPillButton(
                            label = stringResource(R.string.action_clear),
                            emphasized = false,
                            destructive = true,
                            enabled = canClearThumbs,
                            onClick = { showClearThumbsConfirm = true }
                        )
                    }

                    if (aiEnabled) {
                        val aiActivity = remember(context) { context.findActivity() }
                        DisposableEffect(aiActivity, aiProgress.running) {
                            val w = aiActivity?.window
                            if (w != null && aiProgress.running) {
                                w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                            }
                            onDispose {
                                w?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                            }
                        }

                        CardDivider()

                        val aiRowSource = remember { MutableInteractionSource() }
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .pressScale(aiRowSource, 0.985f, enabled = !aiProgress.running && !LocalGlass.current.reduceMotion)
                                .clickable(
                                    enabled = !aiProgress.running,
                                    interactionSource = aiRowSource,
                                    indication = ripple(),
                                    onClick = { vm.startAiAnalysis() }
                                )
                                .padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 14.dp)
                        ) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(stringResource(R.string.ai_analyze_all_title), style = rowLabelStyle())
                                    val aiSubText = when {
                                        aiProgress.running -> stringResource(
                                            R.string.ai_analyze_running,
                                            aiProgress.processed,
                                            aiProgress.total
                                        )
                                        aiProgress.errorMessage != null -> aiProgress.errorMessage
                                        aiStats.analyzedMediaCount > 0 -> stringResource(
                                            R.string.ai_stats_summary,
                                            aiStats.analyzedMediaCount,
                                            aiStats.smartAlbumCount
                                        )
                                        aiProgress.finished && aiProgress.total > 0 -> stringResource(
                                            R.string.ai_analyze_done,
                                            aiProgress.analyzed,
                                            aiProgress.skipped
                                        )
                                        else -> null
                                    }
                                    if (aiSubText != null) {
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            aiSubText,
                                            style = MaterialTheme.typography.labelSmall.tabular(),
                                            color = if (aiProgress.errorMessage != null) MaterialTheme.colorScheme.error
                                            else MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                if (aiProgress.running) {
                                    SettingsPillButton(
                                        label = stringResource(R.string.ai_analyze_cancel),
                                        emphasized = false,
                                        destructive = true,
                                        onClick = { vm.cancelAiAnalysis() }
                                    )
                                } else {
                                    SettingsPillButton(
                                        label = stringResource(R.string.action_start_analyze),
                                        emphasized = true,
                                        onClick = { vm.startAiAnalysis() }
                                    )
                                }
                            }
                            if (aiProgress.running) {
                                Spacer(Modifier.height(10.dp))
                                if (aiProgress.total > 0) {
                                    LinearProgressIndicator(
                                        progress = { aiProgress.fraction },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(4.dp)
                                            .clip(CircleShape)
                                    )
                                } else {
                                    LinearProgressIndicator(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(4.dp)
                                            .clip(CircleShape)
                                    )
                                }
                            }
                        }

                        CardDivider()

                        val canClearAi = !aiProgress.running && aiStats.analyzedMediaCount > 0
                        val clearAiSource = remember { MutableInteractionSource() }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .pressScale(clearAiSource, 0.985f, enabled = canClearAi && !LocalGlass.current.reduceMotion)
                                .clickable(
                                    enabled = canClearAi,
                                    interactionSource = clearAiSource,
                                    indication = ripple(),
                                    onClick = { showClearAiConfirm = true }
                                )
                                .padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                stringResource(R.string.ai_clear_title),
                                style = rowLabelStyle(),
                                modifier = Modifier.weight(1f).padding(end = 8.dp)
                            )
                            SettingsPillButton(
                                label = stringResource(R.string.action_clear),
                                emphasized = false,
                                destructive = true,
                                enabled = canClearAi,
                                onClick = { showClearAiConfirm = true }
                            )
                        }
                    }
                }
            }

            // ---- 5. 关于与诊断 ----
            item(key = "sec_about_diag") { SectionTitle(stringResource(R.string.settings_sec_about_diag)) }
            item(key = "card_about_diag") {
                SettingsCard {
                    SwitchRow(
                        label = stringResource(R.string.settings_debug_log),
                        checked = viewerSettings.debugLogging
                    ) { on ->
                        scope.launch {
                            if (on) {
                                com.agallary.util.AppLog.enabled = true
                                com.agallary.util.AppLog.onEnabledChanged(true)
                                viewerStore.setDebugLogging(true)
                                com.agallary.util.AppLog.i("[Log] 用户开启调试日志 (debugBuild=${BuildConfig.DEBUG})")
                                withContext(Dispatchers.IO) { com.agallary.util.AppLog.flushBlocking() }
                            } else {
                                com.agallary.util.AppLog.i("[Log] 用户关闭调试日志 (debugBuild=${BuildConfig.DEBUG})")
                                withContext(Dispatchers.IO) { com.agallary.util.AppLog.flushBlocking() }
                                viewerStore.setDebugLogging(false)
                                com.agallary.util.AppLog.enabled = BuildConfig.DEBUG
                            }
                            diagLogTick++
                        }
                    }
                    AnimatedVisibility(
                        visible = viewerSettings.debugLogging,
                        enter = expandVertically(Motion.smooth(Motion.MEDIUM)) + fadeIn(Motion.smooth(Motion.MEDIUM)),
                        exit = shrinkVertically(Motion.exit(Motion.SHORT)) + fadeOut(Motion.exit(Motion.SHORT)),
                        label = "debugLogExport"
                    ) {
                        Column(Modifier.fillMaxWidth()) {
                            CardDivider()
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    stringResource(R.string.settings_export_log),
                                    style = rowLabelStyle(),
                                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                                )
                                SettingsPillButton(
                                    label = stringResource(R.string.action_save),
                                    emphasized = false,
                                    enabled = hasDiagLog && !exportingLog,
                                    onClick = {
                                        scope.launch {
                                            exportingLog = true
                                            try {
                                                val fileName = vm.savePrebuildDiagLogToDownloads()
                                                com.agallary.util.AppLog.i("[Log] 保存运行日志到 Download -> $fileName")
                                                val msg = if (fileName != null) {
                                                    context.getString(R.string.toast_log_saved, fileName)
                                                } else {
                                                    context.getString(R.string.toast_no_log_export)
                                                }
                                                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                                diagLogTick++
                                            } finally {
                                                exportingLog = false
                                            }
                                        }
                                    }
                                )
                                Spacer(Modifier.width(6.dp))
                                SettingsPillButton(
                                    label = stringResource(R.string.action_share),
                                    emphasized = false,
                                    enabled = hasDiagLog && !exportingLog,
                                    onClick = {
                                        scope.launch {
                                            exportingLog = true
                                            try {
                                                val uri = vm.exportPrebuildDiagLogForShare()
                                                com.agallary.util.AppLog.i("[Log] 分享运行日志 -> ok=${uri != null}")
                                                if (uri == null) {
                                                    Toast.makeText(context, context.getString(R.string.toast_no_log_share), Toast.LENGTH_SHORT).show()
                                                } else {
                                                    val send = Intent(Intent.ACTION_SEND).apply {
                                                        type = "text/plain"
                                                        putExtra(Intent.EXTRA_STREAM, uri)
                                                        putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.share_log_subject))
                                                        clipData = ClipData.newRawUri("runtime_log", uri)
                                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                    }
                                                    val chooser = Intent.createChooser(send, context.getString(R.string.share_log_chooser)).apply {
                                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                        if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                    }
                                                    runCatching { context.startActivity(chooser) }.onFailure {
                                                        Toast.makeText(context, context.getString(R.string.toast_no_share_app), Toast.LENGTH_SHORT).show()
                                                    }
                                                }
                                                diagLogTick++
                                            } finally {
                                                exportingLog = false
                                            }
                                        }
                                    }
                                )
                            }
                        }
                    }
                    CardDivider()
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                        Text(
                            stringResource(R.string.settings_about_title, BuildConfig.VERSION_NAME),
                            style = rowLabelStyle().copy(fontWeight = FontWeight.SemiBold)
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            stringResource(R.string.settings_about_sub),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
        }
    }

    if (showLanguageDialog) {
        LanguagePickerDialog(
            selectedTag = activeLangTag,
            onSelect = { tag ->
                showLanguageDialog = false
                if (tag != activeLangTag) {
                    scope.launch {
                        appSettingsStore.setAppLanguage(tag)
                        LocaleHelper.applyLanguage(context, tag)
                    }
                }
            },
            onDismiss = { showLanguageDialog = false }
        )
    }

    if (showAddExclude) {
        val stableExcluded = remember(prefs.excludedFolders) { prefs.excludedFolders.toImmutableSet() }
        ExcludeFolderDialog(
            alreadyExcluded = stableExcluded,
            onAdd = { path ->
                vm.addExcludedFolder(path)
                showAddExclude = false
            },
            onDismiss = { showAddExclude = false }
        )
    }

    if (aiEnabled && showClearAiConfirm) {
        com.agallary.ui.components.ConfirmDialog(
            title = stringResource(R.string.ai_clear_confirm_title),
            text = stringResource(R.string.ai_clear_confirm_msg),
            confirmLabel = stringResource(R.string.action_clear),
            destructive = true,
            onConfirm = {
                vm.clearAiAnalysis {
                    Toast.makeText(
                        context,
                        context.getString(R.string.ai_clear_done),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            },
            onDismiss = { showClearAiConfirm = false }
        )
    }

    if (showClearThumbsConfirm) {
        val st = cacheStats ?: com.agallary.util.ThumbCacheStats()
        com.agallary.ui.components.ConfirmDialog(
            title = stringResource(R.string.clear_thumbs_title),
            text = stringResource(R.string.clear_thumbs_message, Fmt.size(st.bytes), st.files),
            confirmLabel = stringResource(R.string.action_clear),
            destructive = true,
            onConfirm = {
                scope.launch {
                    val freed = vm.clearAllThumbnails()
                    SettingsScreenCache.cacheStats = com.agallary.util.ThumbCacheStats(0, 0L)
                    cacheSizeTick++
                    Toast.makeText(
                        context,
                        context.getString(R.string.clear_thumbs_done, Fmt.size(freed.bytes)),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            },
            onDismiss = { showClearThumbsConfirm = false }
        )
    }

    if (showPrebuildDialog || (prebuild.running && !prebuildDismissedByUser)) {
        ThumbPrebuildDialog(
            state = prebuild,
            onCancel = {
                prebuildDismissedByUser = true
                showPrebuildDialog = false
                vm.cancelThumbPrebuild()
                cacheSizeTick++
                diagLogTick++
            },
            onRetry = {
                prebuildDismissedByUser = false
                showPrebuildDialog = true
                vm.startThumbPrebuild()
            },
            onDone = {
                prebuildDismissedByUser = true
                showPrebuildDialog = false
                vm.resetThumbPrebuild()
                cacheSizeTick++
                diagLogTick++
            }
        )
    }
}

@Composable
private fun ThumbPrebuildDialog(
    state: ThumbPrebuildState,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onDone: () -> Unit
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val trulyFinished = state.finished && !state.aborted && (state.total == 0 || state.processed >= state.total)
    val earlyAborted = state.aborted || (state.finished && state.total > 0 && state.processed < state.total)
    val keepAwake = state.running || (!trulyFinished && !earlyAborted && !state.cancelled)
    DisposableEffect(activity, keepAwake) {
        val window = activity?.window
        if (window != null && keepAwake) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    val pct = (state.progress * 100f).toInt().coerceIn(0, 100)
    val smoothProgress by animateFloatAsState(
        targetValue = if (trulyFinished) 1f else state.progress.coerceIn(0f, 1f),
        animationSpec = Motion.standard(Motion.MEDIUM),
        label = "prebuildProgress"
    )
    GlassAlertDialog(
        onDismissRequest = { if (!keepAwake) onDone() },
        properties = DialogProperties(
            dismissOnClickOutside = !keepAwake,
            dismissOnBackPress = !keepAwake
        ),
        keepScreenOn = keepAwake,
        title = {
            Text(
                stringResource(
                    when {
                        state.running -> R.string.prebuild_running
                        trulyFinished -> R.string.prebuild_finished
                        earlyAborted -> R.string.prebuild_aborted
                        state.cancelled -> R.string.prebuild_cancelled
                        else -> R.string.prebuild_preparing
                    }
                ),
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column(Modifier.fillMaxWidth()) {
                if (state.total <= 0 && !trulyFinished && !earlyAborted && !state.cancelled) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(7.dp)
                            .clip(CircleShape)
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        stringResource(R.string.prebuild_preparing_ellipsis),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    LinearProgressIndicator(
                        progress = { smoothProgress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(7.dp)
                            .clip(CircleShape)
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "${if (trulyFinished) 100 else pct}%",
                            style = MaterialTheme.typography.titleLarge.tabular(),
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            stringResource(R.string.prebuild_progress, state.processed, state.total),
                            style = MaterialTheme.typography.bodyMedium.tabular(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (state.failed > 0) stringResource(R.string.prebuild_stats_failed, state.generated, state.skipped, state.failed)
                        else stringResource(R.string.prebuild_stats, state.generated, state.skipped),
                        style = MaterialTheme.typography.labelMedium.tabular(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    val statusLine = when {
                        state.running && state.itemsPerSec > 0f -> {
                            val speedText = context.getString(R.string.prebuild_speed, state.itemsPerSec)
                            val etaText = formatEta(context, state.etaSeconds)
                            if (etaText.isNotEmpty()) context.getString(R.string.prebuild_speed_eta, speedText, etaText) else speedText
                        }
                        earlyAborted -> stringResource(R.string.prebuild_aborted_hint, state.processed, state.total)
                        state.cancelled -> stringResource(R.string.prebuild_cancelled_hint)
                        else -> ""
                    }
                    if (statusLine.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            statusLine,
                            style = MaterialTheme.typography.labelSmall.tabular(),
                            color = if (earlyAborted) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (earlyAborted && !state.errorMessage.isNullOrBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            state.errorMessage,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (keepAwake) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            stringResource(R.string.prebuild_keep_awake),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
                        )
                    }
                }
            }
        },
        dismissButton = if (earlyAborted) {
            { GlassDialogSecondaryButton(label = stringResource(R.string.action_close), onClick = onDone) }
        } else null,
        confirmButton = {
            when {
                keepAwake -> GlassDialogSecondaryButton(label = stringResource(R.string.action_cancel), onClick = onCancel)
                earlyAborted -> GlassDialogPrimaryButton(label = stringResource(R.string.action_retry_prebuild), onClick = onRetry)
                else -> GlassDialogPrimaryButton(
                    label = stringResource(if (state.cancelled) R.string.action_close else R.string.action_done),
                    onClick = onDone
                )
            }
        }
    )
}

private fun formatEta(context: Context, seconds: Long): String = when {
    seconds < 0L -> ""
    seconds < 60L -> context.getString(R.string.eta_seconds, seconds.toInt())
    seconds < 3600L -> context.getString(R.string.eta_minutes_seconds, (seconds / 60).toInt(), (seconds % 60).toInt())
    else -> context.getString(R.string.eta_hours_minutes, (seconds / 3600).toInt(), ((seconds % 3600) / 60).toInt())
}

@Composable
private fun LanguagePickerDialog(
    selectedTag: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val spec = LocalGlass.current
    val followSystemLabel = stringResource(R.string.lang_follow_system)
    GlassAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dialog_language_title), style = MaterialTheme.typography.titleLarge) },
        text = {
            LazyColumn(
                Modifier.fillMaxWidth().heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                items(APP_LANGUAGE_OPTIONS, key = { it.tag }) { option ->
                    val selected = option.tag == selectedTag
                    val rowSource = remember { MutableInteractionSource() }
                    val label = option.endonym ?: followSystemLabel
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .pressScale(rowSource, 0.975f, enabled = !spec.reduceMotion)
                            .clip(GalleryTokens.ControlShape)
                            .background(
                                if (selected) scheme.primaryContainer.copy(alpha = if (spec.dark) 0.55f else 0.72f)
                                else Color.Transparent
                            )
                            .clickable(
                                interactionSource = rowSource,
                                indication = ripple(),
                                role = Role.RadioButton
                            ) { onSelect(option.tag) }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            label,
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                            ),
                            color = if (selected) scheme.onPrimaryContainer else scheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        if (selected) {
                            Icon(
                                Icons.Default.Check,
                                contentDescription = null,
                                tint = scheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            GlassDialogSecondaryButton(label = stringResource(R.string.action_close), onClick = onDismiss)
        }
    )
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
private fun ExcludeFolderDialog(
    alreadyExcluded: ImmutableSet<String>,
    onAdd: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val extRoot = remember {
        runCatching { Environment.getExternalStorageDirectory() }.getOrElse { File("/storage/emulated/0") }
    }
    var currentDir by remember { mutableStateOf(extRoot) }
    var manualPath by remember { mutableStateOf("") }

    val subDirs by produceState<List<File>>(initialValue = emptyList(), key1 = currentDir) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                currentDir.listFiles()
                    ?.filter { it.isDirectory && !it.name.startsWith(".") && it.name != "Android" && it.name != "LOST.DIR" }
                    ?.sortedBy { it.name.lowercase() }
                    ?: emptyList()
            }.getOrDefault(emptyList())
        }
    }

    GlassAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dialog_exclude_title), style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = manualPath,
                    onValueChange = { manualPath = it },
                    label = { Text(stringResource(R.string.dialog_exclude_label)) },
                    placeholder = { Text("/sdcard/AgallaryExcludeTest") },
                    singleLine = true,
                    shape = GalleryTokens.ControlShape,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        currentDir.absolutePath,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (currentDir.absolutePath != extRoot.absolutePath) {
                        TextButton(onClick = { currentDir.parentFile?.let { currentDir = it } }, shape = CircleShape) {
                            Text(stringResource(R.string.action_parent_dir))
                        }
                    }
                }
                if (subDirs.isNotEmpty()) {
                    LazyColumn(
                        Modifier.fillMaxWidth().heightIn(max = 220.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(subDirs, key = { it.absolutePath }) { dir ->
                            val path = dir.absolutePath
                            val excluded = path in alreadyExcluded
                            val selected = manualPath == path
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(
                                        if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                        else Color.Transparent
                                    )
                                    .clickable { manualPath = path }
                                    .padding(vertical = 7.dp, horizontal = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    AppIcons.FolderOutlined,
                                    null,
                                    tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    if (excluded) stringResource(R.string.folder_already_excluded, dir.name) else dir.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(
                                    onClick = { currentDir = dir; manualPath = path },
                                    shape = CircleShape,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                                ) {
                                    Text(stringResource(R.string.action_expand), style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            val chosen = manualPath.trim().ifEmpty {
                if (currentDir.absolutePath != extRoot.absolutePath) currentDir.absolutePath else ""
            }
            GlassDialogPrimaryButton(
                label = stringResource(R.string.action_exclude),
                enabled = chosen.isNotEmpty(),
                onClick = { onAdd(chosen) }
            )
        },
        dismissButton = { GlassDialogSecondaryButton(label = stringResource(R.string.action_cancel), onClick = onDismiss) }
    )
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 28.dp, top = 22.dp, bottom = 8.dp)
    )
}

@Composable
private fun SettingsCard(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .glassCard(GalleryTokens.CardShape)
            .padding(vertical = 4.dp),
        content = content
    )
}

@Composable
private fun CardDivider() {
    HorizontalDivider(
        thickness = 0.75.dp,
        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.12f),
        modifier = Modifier.padding(horizontal = 16.dp)
    )
}

@Composable
private fun LabeledSegments(label: String, options: ImmutableList<String>, selected: Int, onSelect: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(label, style = rowLabelStyle())
        Spacer(Modifier.height(10.dp))
        GlassSegmentedControl(options, selected, onSelect)
    }
}

/** 沉浸式实时毛玻璃/纯色材质预览卡：呈现极光微景观 + 悬浮微缩胶囊 Dock */
@Composable
private fun GlassPreview(style: ThemeStyle) {
    val haze = remember { HazeState() }
    val activeHaze = if (style == ThemeStyle.GLASS) haze else null
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .height(112.dp)
            .clip(GlassPreviewShape)
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .then(if (activeHaze != null) Modifier.glassSource(activeHaze) else Modifier)
                .drawWithCache {
                    val bgBrush = Brush.linearGradient(
                        listOf(Color(0xFF105A4B), Color(0xFF28489B), Color(0xFF8B436E)),
                        start = Offset.Zero,
                        end = Offset(size.width, size.height)
                    )
                    val goldCenter = Offset(size.width * 0.20f, size.height * 0.65f)
                    val goldRadius = size.height * 0.56f
                    val goldBrush = Brush.radialGradient(
                        listOf(Color(0xFFFFD875), Color.Transparent),
                        center = goldCenter,
                        radius = goldRadius
                    )
                    val mintCenter = Offset(size.width * 0.60f, size.height * 0.28f)
                    val mintRadius = size.height * 0.52f
                    val mintBrush = Brush.radialGradient(
                        listOf(Color(0xFF7EE0BA), Color.Transparent),
                        center = mintCenter,
                        radius = mintRadius
                    )
                    val glowCenter = Offset(size.width * 0.86f, size.height * 0.72f)
                    val glowRadius = size.height * 0.34f
                    val glowBrush = Brush.radialGradient(
                        listOf(Color.White.copy(alpha = 0.78f), Color.Transparent),
                        center = glowCenter,
                        radius = glowRadius
                    )
                    onDrawBehind {
                        drawRect(bgBrush)
                        drawCircle(goldBrush, radius = goldRadius, center = goldCenter)
                        drawCircle(mintBrush, radius = mintRadius, center = mintCenter)
                        drawCircle(glowBrush, radius = glowRadius, center = glowCenter)
                    }
                }
        )
        Row(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .height(44.dp)
                .glassSurface(activeHaze, CircleShape, edge = GlassEdge.Outline)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                stringResource(
                    when (style) {
                        ThemeStyle.GLASS -> R.string.preview_glass
                        ThemeStyle.TRANSPARENT -> R.string.preview_transparent
                        ThemeStyle.SOLID -> R.string.preview_solid
                    }
                ),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                stringResource(R.string.preview_sample_text),
                style = MaterialTheme.typography.labelMedium,
                color = scheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, subtitle: String? = null, onChange: (Boolean) -> Unit) {
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(interactionSource = source, indication = ripple()) { onChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = rowLabelStyle())
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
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

@Composable
private fun ChoiceRow(
    label: String,
    options: ImmutableList<String>,
    selected: Int,
    onSelect: (Int) -> Unit
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(label, style = rowLabelStyle())
        Spacer(Modifier.height(10.dp))
        GlassSegmentedControl(options, selected, onSelect)
    }
}

@Composable
private fun rowLabelStyle(): TextStyle = MaterialTheme.typography.bodyLarge.copy(letterSpacing = 0.sp)

/**
 * 旗舰毛玻璃滑动分段选择器：替代生硬边框的 M3 分段按钮，
 * 选中滑块在 graphicsLayer 中以高阻尼弹簧丝滑滑动（零重排、零卡顿）。
 */
@Composable
private fun GlassSegmentedControl(options: ImmutableList<String>, selected: Int, onSelect: (Int) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val spec = LocalGlass.current
    val trackBg = if (spec.isGlass) {
        scheme.onSurface.copy(alpha = if (spec.dark) 0.08f else 0.055f)
    } else {
        scheme.surfaceContainerHigh
    }
    val thumbBg = if (spec.isGlass) {
        scheme.primaryContainer.copy(alpha = if (spec.dark) 0.85f else 0.90f)
    } else {
        scheme.primaryContainer
    }
    val safeSelected = selected.coerceIn(0, (options.size - 1).coerceAtLeast(0))

    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .height(42.dp)
            .clip(SegmentTrackShape)
            .background(trackBg, SegmentTrackShape)
            .border(0.75.dp, if (spec.isGlass) spec.hairline else spec.solidBorder, SegmentTrackShape)
            .padding(3.dp)
    ) {
        val segW = maxWidth / options.size.coerceAtLeast(1)
        val thumbX by animateDpAsState(
            targetValue = segW * safeSelected,
            animationSpec = if (spec.reduceMotion) Motion.standard(Motion.REDUCE) else Motion.gentleSpring(),
            label = "segThumb"
        )
        Box(
            Modifier
                .graphicsLayer {
                    val px = thumbX.toPx()
                    translationX = if (isRtl) -px else px
                }
                .width(segW)
                .fillMaxHeight()
                .clip(SegmentThumbShape)
                .background(thumbBg, SegmentThumbShape)
                .border(
                    0.75.dp,
                    if (spec.isGlass) spec.specularTop.copy(alpha = if (spec.dark) 0.35f else 0.90f)
                    else scheme.primary.copy(alpha = 0.25f),
                    SegmentThumbShape
                )
        )
        Row(Modifier.fillMaxSize()) {
            options.forEachIndexed { i, text ->
                val active = i == safeSelected
                val source = remember { MutableInteractionSource() }
                val textColor by animateColorAsState(
                    targetValue = if (active) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                    animationSpec = Motion.standard(if (spec.reduceMotion) Motion.REDUCE else Motion.MICRO),
                    label = "segText"
                )
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .pressScale(source, 0.95f, enabled = !spec.reduceMotion)
                        .clickable(
                            interactionSource = source,
                            indication = null,
                            role = Role.RadioButton,
                            onClick = { onSelect(i) }
                        )
                        .padding(horizontal = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
                        ),
                        color = textColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun StepperPillButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val spec = LocalGlass.current
    val source = remember { MutableInteractionSource() }
    Box(
        Modifier
            .size(36.dp)
            .pressScale(source, 0.88f, enabled = enabled && !spec.reduceMotion)
            .clip(CircleShape)
            .background(
                if (enabled) scheme.primaryContainer.copy(alpha = if (spec.dark) 0.55f else 0.70f)
                else scheme.onSurface.copy(alpha = 0.05f),
                CircleShape
            )
            .border(
                0.75.dp,
                if (enabled) (if (spec.isGlass) spec.hairline else scheme.primary.copy(alpha = 0.25f))
                else scheme.outline.copy(alpha = 0.14f),
                CircleShape
            )
            .clickable(
                enabled = enabled,
                interactionSource = source,
                indication = ripple(),
                role = Role.Button,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            icon,
            contentDescription = contentDescription,
            tint = if (enabled) scheme.onPrimaryContainer else scheme.onSurfaceVariant.copy(alpha = 0.35f),
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
private fun SettingsPillButton(
    label: String,
    emphasized: Boolean,
    enabled: Boolean = true,
    destructive: Boolean = false,
    onClick: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val spec = LocalGlass.current
    val source = remember { MutableInteractionSource() }
    val bg = when {
        !enabled -> scheme.onSurface.copy(alpha = 0.06f)
        destructive -> scheme.errorContainer
        emphasized -> scheme.primaryContainer
        spec.isGlass -> scheme.onSurface.copy(alpha = if (spec.dark) 0.10f else 0.065f)
        else -> scheme.surfaceContainerHighest
    }
    val fg = when {
        !enabled -> scheme.onSurfaceVariant.copy(alpha = 0.45f)
        destructive -> scheme.onErrorContainer
        emphasized -> scheme.onPrimaryContainer
        else -> scheme.onSurface
    }
    TextButton(
        onClick = onClick,
        enabled = enabled,
        interactionSource = source,
        shape = CircleShape,
        colors = ButtonDefaults.textButtonColors(
            containerColor = bg,
            contentColor = fg,
            disabledContainerColor = bg,
            disabledContentColor = fg
        ),
        border = if (spec.isGlass && enabled) BorderStroke(0.75.dp, spec.hairline) else null,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp),
        modifier = Modifier.pressScale(source, 0.94f, enabled = enabled && !spec.reduceMotion)
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (emphasized || destructive) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun settingsSwitchColors(): SwitchColors {
    val scheme = MaterialTheme.colorScheme
    return SwitchDefaults.colors(
        uncheckedThumbColor = scheme.onSurfaceVariant,
        uncheckedBorderColor = scheme.outline.copy(alpha = 0.45f),
        uncheckedTrackColor = scheme.surfaceVariant.copy(alpha = 0.65f)
    )
}
