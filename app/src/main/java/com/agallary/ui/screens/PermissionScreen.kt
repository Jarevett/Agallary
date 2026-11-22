package com.agallary.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.agallary.util.Permissions

/**
 * 权限引导页。
 *
 * 说清楚三件事：要什么权限、只在本机做什么、拒绝会怎样。
 * 不做"不给权限就完全白屏"的惩罚式设计 —— 拒绝后仍可停留在本页看说明。
 */
@Composable
fun PermissionScreen(partial: Boolean, onRequest: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.background) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                Icons.Outlined.PhotoLibrary,
                contentDescription = null,
                modifier = Modifier.size(56.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(18.dp))
            Text("需要访问你的照片", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(10.dp))
            Text(
                "A相册只读取本机的照片、视频与音频，用于浏览和整理。\n应用不申请网络权限，不会上传任何文件。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(18.dp))
            SurfaceHint()
            Spacer(Modifier.height(24.dp))
            Button(onClick = onRequest, modifier = Modifier.fillMaxWidth()) {
                Text(if (partial) "管理已选照片" else "允许访问")
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "Android 14 起可选择「仅部分照片」，之后可在系统设置里添加更多。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
    }
}

@Composable
private fun SurfaceHint() {
    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            "将申请：" + Permissions.requested().joinToString("、") {
                when {
                    it.endsWith("READ_MEDIA_IMAGES") -> "照片"
                    it.endsWith("READ_MEDIA_VIDEO") -> "视频"
                    it.endsWith("READ_MEDIA_AUDIO") -> "音频"
                    it.endsWith("VISUAL_USER_SELECTED") -> "部分照片"
                    it.endsWith("ACCESS_MEDIA_LOCATION") -> "照片位置信息"
                    it.endsWith("WRITE_EXTERNAL_STORAGE") -> "删除文件"
                    else -> "存储"
                }
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
