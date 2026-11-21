package com.agallary.av.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.Locale
import com.agallary.model.ImageMeta
import com.agallary.model.MetaRow

/**
 * 需求④：元数据面板。
 * 缺失的字段整行隐藏，不留一堆"未知"占位。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MetadataSheet(
    meta: ImageMeta,
    fileName: String,
    onDismiss: () -> Unit,
    /** 实况照片的内嵌视频信息（普通图片为 null） */
    liveVideo: com.agallary.av.media.MediaInfo? = null
) {
    val context = LocalContext.current

    com.agallary.ui.components.GlassBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxHeight(0.88f)
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .verticalScroll(rememberScrollState())
        ) {
            Text(
                text = "图片元数据",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = fileName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Section("文件", meta.fileRows)
            Section("图像", meta.imageRows)
            liveVideo?.let { info ->
                val rows = buildList {
                    info.video?.let { v ->
                        add(MetaRow("编码", codecLabel(v.mime)))
                        add(MetaRow("尺寸", "${v.width}×${v.height}"))
                        if (v.frameRate > 0f) add(MetaRow("帧率", String.format(Locale.US, "%.1f fps", v.frameRate)))
                        if (v.bitrate > 0) add(MetaRow("视频码率", bitrateText(v.bitrate)))
                    }
                    info.audioTracks.firstOrNull()?.let { a ->
                        add(MetaRow("音频编码", codecLabel(a.mime)))
                        if (a.channels > 0) add(MetaRow("声道", "${a.channels} 声道"))
                        if (a.bitrate > 0) add(MetaRow("音频码率", bitrateText(a.bitrate)))
                        if (a.sampleRate > 0) add(MetaRow("采样率", "${a.sampleRate} Hz"))
                    }
                    if (info.durationMs > 0) {
                        add(MetaRow("时长", String.format(Locale.US, "%.2f 秒", info.durationMs / 1000f)))
                    }
                    if (info.sizeBytes > 0) add(MetaRow("内嵌大小", "${info.sizeBytes / 1024} KB"))
                }
                if (rows.isNotEmpty()) Section("实况视频", rows)
            }
            if (meta.captureRows.isNotEmpty()) Section("拍摄", meta.captureRows)
            if (meta.locationRows.isNotEmpty()) Section("位置", meta.locationRows)

            if (meta.captureRows.isEmpty()) {
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "这张图没有可读取的拍摄信息（EXIF）。可能是截图、导出图或经过压缩处理的图片。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = {
                        copyToClipboard(context, meta.toPlainText())
                        Toast.makeText(context, "已复制全部信息", Toast.LENGTH_SHORT).show()
                    }
                ) { Text("复制全部") }

                val lat = meta.latitude
                val lon = meta.longitude
                if (lat != null && lon != null) {
                    OutlinedButton(
                        onClick = {
                            val geo = Uri.parse("geo:$lat,$lon?q=$lat,$lon")
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, geo))
                            }.onFailure {
                                Toast.makeText(context, "没有可用的地图应用", Toast.LENGTH_SHORT).show()
                            }
                        }
                    ) { Text("在地图中打开") }
                }
            }
            Spacer(Modifier.height(28.dp))
        }
    }
}

@Composable
private fun Section(title: String, rows: List<MetaRow>) {
    if (rows.isEmpty()) return
    Spacer(Modifier.height(16.dp))
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold
    )
    Spacer(Modifier.height(6.dp))
    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
    rows.forEach { row ->
        Row(modifier = Modifier.padding(vertical = 5.dp)) {
            Text(
                text = row.label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.width(82.dp)
            )
            Text(
                text = row.value,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

private fun copyToClipboard(context: Context, text: String) {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    manager.setPrimaryClip(ClipData.newPlainText("图片元数据", text))
}


private fun codecLabel(mime: String): String = when {
    mime.contains("hevc") || mime.contains("h265") -> "H.265/HEVC"
    mime.contains("avc") || mime.contains("h264") -> "H.264/AVC"
    mime.contains("av01") -> "AV1"
    mime.contains("vvc") || mime.contains("h266") -> "H.266/VVC"
    mime.contains("vp9") -> "VP9"
    mime.contains("aac") || mime.contains("mp4a") -> "AAC"
    mime.contains("opus") -> "Opus"
    mime.contains("flac") -> "FLAC"
    mime.contains("mpeg") && mime.startsWith("audio/") -> "MP3"
    else -> mime.substringAfter('/').uppercase(Locale.US)
}

private fun bitrateText(bps: Int): String = when {
    bps >= 1_000_000 -> String.format(Locale.US, "%.2f Mbps", bps / 1_000_000f)
    else -> "${bps / 1000} kbps"
}
