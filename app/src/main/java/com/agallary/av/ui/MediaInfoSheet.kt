package com.agallary.av.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agallary.av.media.MediaCapability
import com.agallary.av.media.MediaInfo
import com.agallary.av.media.TrackInfo

/**
 * 媒体信息面板：容器 / 轨道 / 判定结果 / 实际解码器。
 *
 * 刻意把"判定"和"实际"分开显示：
 *  · 判定是我们进来之前算的（能不能硬解、为什么）；
 *  · 实际是 ExoPlayer 真正初始化的解码器名（ffmpeg 开头 = 软解）。
 * 两者不一致时，说明边界判断需要修正 —— 这正是真机调试最需要看的信息。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MediaInfoSheet(
    info: MediaInfo,
    decision: MediaCapability.Decision,
    actualDecoder: String?,
    name: String,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    com.agallary.ui.components.GlassBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
        ) {
            Text("媒体信息", fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
            Spacer(Modifier.height(12.dp))

            InfoRow("文件", name)
            InfoRow("容器", info.container)
            InfoRow("时长", fmtDuration(info.durationMs))
            InfoRow("大小", fmtSize(info.sizeBytes))

            info.video?.let { v ->
                SectionTitle("视频轨")
                InfoRow("编码", "${MediaCapability.codecLabel(v.mime)} ${v.profileName}".trim())
                InfoRow("分辨率", "${v.width}×${v.height}" + (if (v.rotation != 0) "（容器旋转 ${v.rotation}°）" else ""))
                if (v.frameRate > 0) InfoRow("帧率", "%.2f fps".format(v.frameRate))
                if (v.bitrate > 0) InfoRow("码率", "${v.bitrate / 1000} kbps")
                InfoRow("位深", "${v.bitDepth} bit" + if (v.hdr) "（HDR）" else "")
                InfoRow("色域", colorText(v))
            }

            if (info.audioTracks.isNotEmpty()) {
                SectionTitle("音频轨")
                info.audioTracks.forEachIndexed { index, a ->
                    InfoRow(
                        if (info.audioTracks.size > 1) "轨道 ${index + 1}" else "编码",
                        MediaCapability.codecLabel(a.mime) +
                            (if (a.channels > 0) " · ${channelTextOf(a)}" else "")
                    )
                    if (a.sampleRate > 0) InfoRow("采样率", "${a.sampleRate} Hz")
                    if (a.bitrate > 0) InfoRow("码率", "${a.bitrate / 1000} kbps")
                }
            }

            SectionTitle("解码")
            InfoRow("方式", decodeModeText(decision, actualDecoder))
            InfoRow("实际解码器", actualDecoder ?: "尚未初始化")
        }
    }
}

/** 只显示"硬件解码/软件解码"，具体通道名另起一行 */
private fun decodeModeText(decision: MediaCapability.Decision, actual: String?): String = when {
    actual != null && com.agallary.av.ui.isSoftwareCodec(actual) -> "软件解码"
    actual != null -> "硬件解码"
    decision.channel == MediaCapability.Channel.SOFTWARE -> "软件解码"
    decision.channel == MediaCapability.Channel.HARDWARE -> "硬件解码"
    decision.channel == MediaCapability.Channel.NONE -> "无需解码"
    else -> "无法解码"
}

/**
 * 色域：把 MediaFormat 的 color-standard / color-transfer 常量翻成人话。
 * 取值来自 android.media.MediaFormat（1=BT709、2=BT601_PAL、4=BT2020、6=BT601_NTSC；
 * transfer 2=SDR、3=gamma2.2、6=ST2084(PQ)、7=HLG）。
 */
private fun colorText(t: TrackInfo): String {
    val standard = when (t.colorStandard) {
        1 -> "BT.709"
        2 -> "BT.601 (PAL)"
        4 -> "BT.2020"
        6 -> "BT.601 (NTSC)"
        0 -> "未标注"
        else -> "标准=${t.colorStandard}"
    }
    val transfer = when (t.colorTransfer) {
        1 -> "线性"
        2 -> "SDR"
        3 -> "Gamma 2.2"
        4 -> "Gamma 2.8"
        6 -> "PQ (HDR10)"
        7 -> "HLG"
        0 -> null
        else -> "传递=${t.colorTransfer}"
    }
    return if (transfer != null) "$standard · $transfer" else standard
}

@Composable
private fun SectionTitle(text: String) {
    Spacer(Modifier.height(14.dp))
    Text(text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(label, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Text(value, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

private fun channelTextOf(t: TrackInfo): String = when (t.channels) {
    1 -> "单声道"
    2 -> "立体声"
    else -> "${t.channels} 声道"
}

private fun fmtDuration(ms: Long): String {
    if (ms <= 0) return "未知"
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}

private fun fmtSize(bytes: Long): String = when {
    bytes <= 0 -> "未知"
    bytes >= 1L shl 30 -> "%.2f GB".format(bytes / 1073741824.0)
    bytes >= 1L shl 20 -> "%.1f MB".format(bytes / 1048576.0)
    else -> "${bytes / 1024} KB"
}
