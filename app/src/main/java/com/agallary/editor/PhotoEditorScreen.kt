package com.agallary.editor

import android.app.Activity
import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.agallary.R
import com.agallary.data.MediaItem
import com.agallary.ui.components.ConfirmDialog
import com.agallary.ui.components.TactileIconButton
import com.agallary.ui.theme.GalleryTokens
import com.agallary.ui.theme.GlassEdge
import com.agallary.ui.theme.GlassOverlayContainer
import com.agallary.ui.theme.LocalGlass
import com.agallary.ui.theme.Motion
import com.agallary.ui.theme.glassBackdrop
import com.agallary.ui.theme.glassSource
import com.agallary.ui.theme.glassSurface
import com.agallary.ui.theme.pressScale
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Full-featured built-in Photo Editor for Agallary 2.3.0.
 *
 * Strictly aligns with Agallary's Glass / Transparent / Solid design system, dark/light themes,
 * 10-language localization & RTL layout.
 */
@Composable
fun PhotoEditorScreen(
    item: MediaItem,
    onClose: () -> Unit,
    onSaved: (Uri) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val spec = LocalGlass.current
    val scheme = MaterialTheme.colorScheme
    val hazeState = remember { HazeState() }

    // Loaded source bitmaps (full + interactive preview)
    var loadedSource by remember(item.uri) { mutableStateOf<EditorPipeline.LoadedSource?>(null) }
    var loadError by remember(item.uri) { mutableStateOf<String?>(null) }

    // Non-destructive document + undo/redo history stack
    var history by remember(item.uri) { mutableStateOf(EditorHistory()) }
    var initialExif by remember(item.uri) { mutableStateOf(ExifEditState()) }

    // Active tool & UI state
    var activeTool by remember { mutableStateOf(EditorTool.COLOR) }
    var showOriginalButton by remember { mutableStateOf(false) }
    var showOriginalCanvas by remember { mutableStateOf(false) }
    val showOriginal = showOriginalButton || showOriginalCanvas

    // Viewport zoom / pan
    var zoomScale by remember { mutableFloatStateOf(1f) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }

    // Draw & Retouch state
    var brushMode by remember { mutableStateOf(BrushMode.PEN) }
    var brushColorArgb by remember { mutableIntStateOf(0xFFFFFFFF.toInt()) }
    var brushSizeFraction by remember { mutableFloatStateOf(0.035f) }
    var brushOpacity by remember { mutableFloatStateOf(1f) }
    var brushSoftness by remember { mutableFloatStateOf(0.25f) }
    var cloneSource by remember { mutableStateOf(NormPoint(0.35f, 0.35f)) }

    // Overlays selection + sticker bitmap cache
    var selectedOverlayId by remember { mutableStateOf<Long?>(null) }
    val stickerBitmaps = remember { mutableStateMapOf<String, Bitmap>() }

    // Rendered preview bitmap + live histogram
    var renderedPreview by remember { mutableStateOf<Bitmap?>(null) }
    var histogram by remember { mutableStateOf(HistogramData.EMPTY) }

    // Export sheet state
    val avifAvailability = remember { AvifEncoder.probeAvailability() }
    val overwriteFormat = remember(item.volume, item.mime, item.name) {
        EditorExport.resolveOverwriteFormat(item)
    }
    val sourceRelativePath = remember(item.relativePath, item.path, item.volume) {
        EditorExport.resolveSourceRelativePath(item)
    }
    var showExportSheet by remember { mutableStateOf(false) }
    var exportConfig by remember {
        mutableStateOf(
            ExportConfig(
                format = ExportFormat.JPEG,
                quality = 95,
                saveMode = ExportSaveMode.SAVE_COPY,
                preserveOriginalTime = true
            )
        )
    }
    var isExporting by remember { mutableStateOf(false) }
    var exportError by remember { mutableStateOf<String?>(null) }

    // Confirm dialogs
    var showDiscardDialog by remember { mutableStateOf(false) }
    var showResetDialog by remember { mutableStateOf(false) }
    var showOverwriteWarnDialog by remember { mutableStateOf(false) }
    var dismissMediaNotice by remember(item.uri) { mutableStateOf(false) }

    // Pending overwrite permission launcher (Android 10+ MediaStore write request)
    val writePermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            // Re-run export now that write permission is granted
            val src = loadedSource ?: return@rememberLauncherForActivityResult
            scope.launch {
                isExporting = true
                exportError = null
                val r = EditorExport.export(
                    context = context,
                    item = item,
                    sourceFullBitmap = src.fullBitmap,
                    doc = history.present,
                    config = exportConfig,
                    sourceExif = src.sourceExif
                ) { stickerBitmaps[it] }
                isExporting = false
                when (r) {
                    is EditorExport.ExportResult.Success -> {
                        showExportSheet = false
                        Toast.makeText(context, context.getString(R.string.editor_export_success), Toast.LENGTH_SHORT).show()
                        onSaved(r.uri)
                    }
                    is EditorExport.ExportResult.Failure -> exportError = r.message
                    is EditorExport.ExportResult.NeedWritePermission -> exportError = context.getString(R.string.editor_export_perm_denied)
                }
            }
        }
    }

    // Watermark / Sticker picker launcher
    val watermarkPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                val bmp = EditorPipeline.decodeStickerUri(context, uri)
                if (bmp != null) {
                    val key = uri.toString()
                    withContext(Dispatchers.Main) {
                        stickerBitmaps[key] = bmp
                        val layer = OverlayLayer.ImageLayer(
                            id = System.nanoTime(),
                            uriString = key
                        )
                        history = history.push(history.present.copy(overlays = history.present.overlays + layer))
                        selectedOverlayId = layer.id
                    }
                }
            }
        }
    }

    // Load source image + all-format EXIF + HDR/Motion detection
    LaunchedEffect(item.uri) {
        loadError = null
        try {
            val loaded = EditorPipeline.loadSource(context, item)
            val exif = loaded.sourceExif.editState
            loadedSource = loaded
            initialExif = exif
            history = EditorHistory(present = EditorDocument(exif = exif))
        } catch (t: Throwable) {
            loadError = t.message ?: t::class.java.simpleName
        }
    }

    // Release strong bitmap references on exit; API 29+ NativeAllocationRegistry reclaims memory
    // without racing Compose RenderThread draws (`trying to use a recycled bitmap`).
    DisposableEffect(item.uri) {
        onDispose {
            renderedPreview = null
            loadedSource = null
            stickerBitmaps.clear()
        }
    }

    // Debounced off-main-thread preview rendering whenever document or active tool changes
    val doc = history.present
    val skipCropPerspective = activeTool == EditorTool.CROP_TRANSFORM || activeTool == EditorTool.PERSPECTIVE
    val needHist = activeTool == EditorTool.CURVES || activeTool == EditorTool.LEVELS

    LaunchedEffect(loadedSource, doc, skipCropPerspective, needHist, stickerBitmaps.size) {
        val src = loadedSource ?: return@LaunchedEffect
        // Slight debounce during rapid slider motion to avoid queuing stale frames
        delay(16L)
        val out = withContext(Dispatchers.Default) {
            EditorPipeline.render(
                sourceBitmap = src.previewBitmap,
                doc = doc,
                forExport = false,
                skipCropAndPerspective = skipCropPerspective,
                computeHist = needHist,
                stickerLoader = { stickerBitmaps[it] }
            )
        }
        renderedPreview = out.bitmap
        if (needHist) histogram = out.histogram
    }

    // Reset zoom when switching to interactive geometry/draw tools for accurate touch mapping
    LaunchedEffect(activeTool) {
        if (activeTool == EditorTool.CROP_TRANSFORM || activeTool == EditorTool.PERSPECTIVE) {
            zoomScale = 1f
            panOffset = Offset.Zero
        }
    }

    fun requestClose() {
        if (history.isModified) showDiscardDialog = true else onClose()
    }

    BackHandler(enabled = !isExporting) {
        if (showExportSheet) showExportSheet = false else requestClose()
    }

    fun runExport() {
        val src = loadedSource ?: return
        scope.launch {
            isExporting = true
            exportError = null
            val res = EditorExport.export(
                context = context,
                item = item,
                sourceFullBitmap = src.fullBitmap,
                doc = history.present,
                config = exportConfig,
                sourceExif = src.sourceExif
            ) { stickerBitmaps[it] }
            isExporting = false
            when (res) {
                is EditorExport.ExportResult.Success -> {
                    showExportSheet = false
                    Toast.makeText(context, context.getString(R.string.editor_export_success), Toast.LENGTH_SHORT).show()
                    onSaved(res.uri)
                }
                is EditorExport.ExportResult.NeedWritePermission -> {
                    writePermLauncher.launch(IntentSenderRequest.Builder(res.intentSender).build())
                }
                is EditorExport.ExportResult.Failure -> {
                    exportError = res.message
                }
            }
        }
    }

    GlassOverlayContainer(haze = hazeState) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .glassBackdrop()
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // ---------------- Top Optical Glass Bar ----------------
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .glassSurface(
                            state = hazeState,
                            solidColor = scheme.surface,
                            edge = GlassEdge.Bottom
                        )
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TactileIconButton(onClick = { requestClose() }) {
                        Icon(Icons.Default.Close, contentDescription = stringResource(R.string.action_close))
                    }
                    TactileIconButton(
                        enabled = history.canUndo,
                        onClick = { history = history.undo() }
                    ) {
                        Icon(
                            EditorIcons.Undo,
                            contentDescription = stringResource(R.string.editor_undo),
                            tint = if (history.canUndo) scheme.onSurface else scheme.onSurfaceVariant.copy(alpha = 0.35f)
                        )
                    }
                    TactileIconButton(
                        enabled = history.canRedo,
                        onClick = { history = history.redo() }
                    ) {
                        Icon(
                            EditorIcons.Redo,
                            contentDescription = stringResource(R.string.editor_redo),
                            tint = if (history.canRedo) scheme.onSurface else scheme.onSurfaceVariant.copy(alpha = 0.35f)
                        )
                    }

                    // Press-and-hold Compare Original button
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .pointerInput(Unit) {
                                detectTapGestures(
                                    onPress = {
                                        showOriginalButton = true
                                        tryAwaitRelease()
                                        showOriginalButton = false
                                    }
                                )
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            EditorIcons.Compare,
                            contentDescription = stringResource(R.string.editor_compare),
                            tint = if (showOriginal) scheme.primary else scheme.onSurface
                        )
                    }

                    if (zoomScale > 1.05f) {
                        TactileIconButton(onClick = { zoomScale = 1f; panOffset = Offset.Zero }) {
                            Icon(EditorIcons.ZoomReset, contentDescription = stringResource(R.string.editor_zoom_reset))
                        }
                    }

                    Spacer(Modifier.weight(1f))

                    if (history.isModified) {
                        TactileIconButton(onClick = { showResetDialog = true }) {
                            Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.action_reset))
                        }
                    }

                    val saveSource = remember { MutableInteractionSource() }
                    Button(
                        onClick = {
                            exportError = null
                            showExportSheet = true
                        },
                        enabled = loadedSource != null,
                        interactionSource = saveSource,
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = scheme.primary,
                            contentColor = scheme.onPrimary
                        ),
                        modifier = Modifier
                            .height(36.dp)
                            .pressScale(saveSource, 0.94f, enabled = !spec.reduceMotion)
                    ) {
                        Icon(EditorIcons.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.action_save),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                // ---------------- Main Viewport ----------------
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .glassSource(hazeState),
                    contentAlignment = Alignment.Center
                ) {
                    when {
                        loadError != null -> {
                            Text(
                                text = loadError!!,
                                style = MaterialTheme.typography.bodyMedium,
                                color = scheme.error,
                                modifier = Modifier.padding(24.dp)
                            )
                        }
                        loadedSource == null -> {
                            CircularProgressIndicator(color = scheme.primary)
                        }
                        else -> {
                            EditorCanvas(
                                previewBitmap = renderedPreview ?: loadedSource!!.previewBitmap,
                                originalBitmap = loadedSource!!.previewBitmap,
                                showOriginal = showOriginal,
                                activeTool = activeTool,
                                doc = doc,
                                brushMode = brushMode,
                                brushColorArgb = brushColorArgb,
                                brushSizeFraction = brushSizeFraction,
                                brushOpacity = brushOpacity,
                                brushSoftness = brushSoftness,
                                cloneSource = cloneSource,
                                onCloneSourceChange = { cloneSource = it },
                                onCommitStroke = { stroke ->
                                    history = history.push(doc.copy(strokes = doc.strokes + stroke))
                                },
                                onTransformPreview = { t ->
                                    history = history.replacePresent(doc.copy(transform = t))
                                },
                                onTransformCommit = { t ->
                                    history = history.push(doc.copy(transform = t))
                                },
                                selectedOverlayId = selectedOverlayId,
                                onSelectOverlay = { selectedOverlayId = it },
                                onOverlayPreview = { updated ->
                                    val nextList = doc.overlays.map { if (it.id == updated.id) updated else it }
                                    history = history.replacePresent(doc.copy(overlays = nextList))
                                },
                                onOverlayCommit = { updated ->
                                    val nextList = doc.overlays.map { if (it.id == updated.id) updated else it }
                                    history = history.push(doc.copy(overlays = nextList))
                                },
                                zoomScale = zoomScale,
                                panOffset = panOffset,
                                onZoomPanChange = { s, p -> zoomScale = s; panOffset = p },
                                onLongPressCompareChange = { showOriginalCanvas = it },
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                            )

                            // Prominent HDR / Motion Photo notice banner inside editor
                            val srcInfo = loadedSource!!
                            if (!dismissMediaNotice && (srcInfo.isHdr || srcInfo.isMotionPhoto) && !showOriginal) {
                                val noticeText = when {
                                    srcInfo.isHdr && srcInfo.isMotionPhoto ->
                                        stringResource(R.string.editor_warn_hdr_motion)
                                    srcInfo.isHdr ->
                                        stringResource(R.string.editor_warn_hdr)
                                    else ->
                                        stringResource(R.string.editor_warn_motion)
                                }
                                Row(
                                    modifier = Modifier
                                        .align(Alignment.TopCenter)
                                        .padding(horizontal = 14.dp, vertical = 8.dp)
                                        .clip(GalleryTokens.ControlShape)
                                        .background(Color(0xFF2B2010).copy(alpha = 0.84f))
                                        .border(0.85.dp, Color(0xFFE59A2B).copy(alpha = 0.65f), GalleryTokens.ControlShape)
                                        .clickable { dismissMediaNotice = true }
                                        .padding(horizontal = 12.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = noticeText,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color(0xFFFFE4B5),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = stringResource(R.string.action_close),
                                        tint = Color(0xFFFFE4B5).copy(alpha = 0.8f),
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // ---------------- Expandable Tool Panel + Bottom Dock ----------------
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .glassSurface(
                            state = hazeState,
                            shape = GalleryTokens.SheetTopShape,
                            solidColor = scheme.surface,
                            edge = GlassEdge.Top
                        )
                        .navigationBarsPadding()
                        .padding(top = 12.dp, bottom = 8.dp)
                ) {
                    // Active tool controls area
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 96.dp, max = 230.dp)
                            .padding(horizontal = 16.dp)
                    ) {
                        val src = loadedSource
                        val estBase = if (src != null) {
                            EditorPipeline.estimateOutputSize(src.sourceWidth, src.sourceHeight, doc.copy(resize = ResizeState(), frame = FrameState()))
                        } else 1000 to 1000

                        AnimatedContent(
                            targetState = activeTool,
                            transitionSpec = { Motion.fadeThrough() },
                            label = "editorToolPanel"
                        ) { tool ->
                            val commitCurrent: () -> Unit = { history = history.push(history.present) }
                            when (tool) {
                                EditorTool.COLOR -> ColorToolPanel(
                                    color = doc.color,
                                    onPreview = { history = history.replacePresent(doc.copy(color = it)) },
                                    onCommit = { history = history.push(doc.copy(color = it)) },
                                    onCommitCurrent = commitCurrent
                                )
                                EditorTool.CURVES -> CurvesToolPanel(
                                    curves = doc.curves,
                                    histogram = histogram,
                                    onPreview = { history = history.replacePresent(doc.copy(curves = it)) },
                                    onCommit = { history = history.push(doc.copy(curves = it)) }
                                )
                                EditorTool.LEVELS -> LevelsToolPanel(
                                    levels = doc.levels,
                                    histogram = histogram,
                                    onPreview = { history = history.replacePresent(doc.copy(levels = it)) },
                                    onCommit = { history = history.push(doc.copy(levels = it)) },
                                    onCommitCurrent = commitCurrent
                                )
                                EditorTool.EFFECTS -> EffectsToolPanel(
                                    effects = doc.effects,
                                    onPreview = { history = history.replacePresent(doc.copy(effects = it)) },
                                    onCommit = { history = history.push(doc.copy(effects = it)) },
                                    onCommitCurrent = commitCurrent
                                )
                                EditorTool.CROP_TRANSFORM -> CropTransformPanel(
                                    transform = doc.transform,
                                    imageAspect = estBase.first.toFloat() / estBase.second.coerceAtLeast(1).toFloat(),
                                    onPreview = { history = history.replacePresent(doc.copy(transform = it)) },
                                    onCommit = { history = history.push(doc.copy(transform = it)) },
                                    onCommitCurrent = commitCurrent
                                )
                                EditorTool.PERSPECTIVE -> PerspectivePanel(
                                    transform = doc.transform,
                                    onPreview = { history = history.replacePresent(doc.copy(transform = it)) },
                                    onCommit = { history = history.push(doc.copy(transform = it)) },
                                    onCommitCurrent = commitCurrent
                                )
                                EditorTool.RESIZE -> ResizePanel(
                                    baseWidth = estBase.first,
                                    baseHeight = estBase.second,
                                    resize = doc.resize,
                                    onCommit = { history = history.push(doc.copy(resize = it)) }
                                )
                                EditorTool.DRAW -> DrawRetouchPanel(
                                    brushMode = brushMode,
                                    onBrushModeChange = { brushMode = it },
                                    colorArgb = brushColorArgb,
                                    onColorChange = { brushColorArgb = it },
                                    sizeFraction = brushSizeFraction,
                                    onSizeChange = { brushSizeFraction = it },
                                    opacity = brushOpacity,
                                    onOpacityChange = { brushOpacity = it },
                                    softness = brushSoftness,
                                    onSoftnessChange = { brushSoftness = it },
                                    strokeCount = doc.strokes.size,
                                    onClearStrokes = { history = history.push(doc.copy(strokes = emptyList())) }
                                )
                                EditorTool.OVERLAYS -> OverlaysPanel(
                                    overlays = doc.overlays,
                                    selectedId = selectedOverlayId,
                                    onSelect = { selectedOverlayId = it },
                                    onAddText = {
                                        val layer = OverlayLayer.TextLayer(
                                            id = System.nanoTime(),
                                            text = context.getString(R.string.editor_default_text)
                                        )
                                        history = history.push(doc.copy(overlays = doc.overlays + layer))
                                        selectedOverlayId = layer.id
                                    },
                                    onAddShape = { kind ->
                                        val layer = OverlayLayer.ShapeLayer(id = System.nanoTime(), kind = kind)
                                        history = history.push(doc.copy(overlays = doc.overlays + layer))
                                        selectedOverlayId = layer.id
                                    },
                                    onPickWatermark = { watermarkPicker.launch("image/*") },
                                    onUpdateLayer = { updated ->
                                        val nextList = doc.overlays.map { if (it.id == updated.id) updated else it }
                                        history = history.push(doc.copy(overlays = nextList))
                                    },
                                    onDeleteLayer = { id ->
                                        val nextList = doc.overlays.filterNot { it.id == id }
                                        history = history.push(doc.copy(overlays = nextList))
                                        if (selectedOverlayId == id) selectedOverlayId = null
                                    }
                                )
                                EditorTool.FRAME -> FramePanel(
                                    frame = doc.frame,
                                    onPreview = { history = history.replacePresent(doc.copy(frame = it)) },
                                    onCommit = { history = history.push(doc.copy(frame = it)) },
                                    onCommitCurrent = commitCurrent
                                )
                                EditorTool.EXIF -> ExifPanel(
                                    exif = doc.exif,
                                    onCommit = { history = history.push(doc.copy(exif = it)) }
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    // Bottom scrollable category dock
                    EditorToolDock(
                        activeTool = activeTool,
                        onSelectTool = { activeTool = it }
                    )
                }
            }
        }
    }

    // Export bottom sheet
    if (showExportSheet) {
        val src = loadedSource
        val est = if (src != null) {
            EditorPipeline.estimateOutputSize(src.sourceWidth, src.sourceHeight, doc)
        } else 0 to 0
        EditorExportSheet(
            config = exportConfig,
            onConfigChange = { exportConfig = it },
            estimatedWidth = est.first,
            estimatedHeight = est.second,
            avifAvailability = avifAvailability,
            overwriteFormat = overwriteFormat,
            sourceRelativePath = sourceRelativePath,
            isHdr = src?.isHdr == true,
            isMotionPhoto = src?.isMotionPhoto == true,
            isExporting = isExporting,
            errorMessage = exportError,
            onExport = {
                if (exportConfig.saveMode == ExportSaveMode.OVERWRITE && (src?.isHdr == true || src?.isMotionPhoto == true)) {
                    showOverwriteWarnDialog = true
                } else {
                    runExport()
                }
            },
            onDismiss = { showExportSheet = false }
        )
    }

    if (showOverwriteWarnDialog) {
        val src = loadedSource
        val warnBody = when {
            src?.isHdr == true && src.isMotionPhoto -> stringResource(R.string.editor_warn_overwrite_hdr_motion)
            src?.isHdr == true -> stringResource(R.string.editor_warn_overwrite_hdr)
            else -> stringResource(R.string.editor_warn_overwrite_motion)
        }
        ConfirmDialog(
            title = stringResource(R.string.editor_warn_overwrite_title),
            text = warnBody,
            confirmLabel = stringResource(R.string.editor_save_overwrite),
            destructive = true,
            onConfirm = { runExport() },
            onDismiss = { showOverwriteWarnDialog = false }
        )
    }

    if (showDiscardDialog) {
        ConfirmDialog(
            title = stringResource(R.string.editor_discard_title),
            text = stringResource(R.string.editor_discard_message),
            confirmLabel = stringResource(R.string.editor_discard_confirm),
            destructive = true,
            onConfirm = onClose,
            onDismiss = { showDiscardDialog = false }
        )
    }

    if (showResetDialog) {
        ConfirmDialog(
            title = stringResource(R.string.editor_reset_title),
            text = stringResource(R.string.editor_reset_message),
            confirmLabel = stringResource(R.string.action_reset),
            destructive = true,
            onConfirm = {
                history = history.reset(initialExif)
                selectedOverlayId = null
                zoomScale = 1f
                panOffset = Offset.Zero
            },
            onDismiss = { showResetDialog = false }
        )
    }
}

@Composable
private fun EditorToolDock(
    activeTool: EditorTool,
    onSelectTool: (EditorTool) -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val spec = LocalGlass.current
    val tools: List<Triple<EditorTool, Int, ImageVector>> = remember {
        listOf(
            Triple(EditorTool.COLOR, R.string.editor_tool_color, EditorIcons.Tune),
            Triple(EditorTool.CURVES, R.string.editor_tool_curves, EditorIcons.Curves),
            Triple(EditorTool.LEVELS, R.string.editor_tool_levels, EditorIcons.Levels),
            Triple(EditorTool.EFFECTS, R.string.editor_tool_effects, EditorIcons.Effects),
            Triple(EditorTool.CROP_TRANSFORM, R.string.editor_tool_crop, EditorIcons.Crop),
            Triple(EditorTool.PERSPECTIVE, R.string.editor_tool_perspective, EditorIcons.Perspective),
            Triple(EditorTool.RESIZE, R.string.editor_tool_resize, EditorIcons.Resize),
            Triple(EditorTool.DRAW, R.string.editor_tool_draw, EditorIcons.Brush),
            Triple(EditorTool.OVERLAYS, R.string.editor_tool_overlays, EditorIcons.TextFields),
            Triple(EditorTool.FRAME, R.string.editor_tool_frame, EditorIcons.Frame),
            Triple(EditorTool.EXIF, R.string.editor_tool_exif, EditorIcons.Exif)
        )
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        tools.forEach { (tool, labelRes, icon) ->
            val selected = tool == activeTool
            val source = remember { MutableInteractionSource() }
            val bg by animateColorAsState(
                targetValue = if (selected) scheme.primaryContainer.copy(alpha = if (spec.isGlass) 0.86f else 1f) else Color.Transparent,
                animationSpec = Motion.standard(if (spec.reduceMotion) Motion.REDUCE else Motion.MICRO),
                label = "dockItemBg"
            )
            val fg by animateColorAsState(
                targetValue = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                animationSpec = Motion.standard(if (spec.reduceMotion) Motion.REDUCE else Motion.MICRO),
                label = "dockItemFg"
            )
            Column(
                modifier = Modifier
                    .pressScale(source, 0.90f, enabled = !spec.reduceMotion)
                    .clip(RoundedCornerShape(16.dp))
                    .background(bg)
                    .then(
                        if (selected) Modifier.border(0.75.dp, scheme.primary.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                        else Modifier
                    )
                    .clickable(interactionSource = source, indication = null) { onSelectTool(tool) }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(20.dp))
                Spacer(Modifier.height(2.dp))
                Text(
                    text = stringResource(labelRes),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                    ),
                    color = fg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
