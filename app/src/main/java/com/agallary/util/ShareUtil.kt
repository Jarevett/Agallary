package com.agallary.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.agallary.util.AppLog

/**
 * 分享：图片和音视频共用。
 *
 * content:// 直接转发并授予读权限；file:// 必须换成 FileProvider 的 content:// ，
 * 否则 Android 7+ 会抛 FileUriExposedException。
 */
object ShareUtil {

    fun share(context: Context, uri: Uri, mime: String, title: String) {
        runCatching {
            val shareUri = if (uri.scheme == "file") {
                FileProvider.getUriForFile(context, "${context.packageName}.files", java.io.File(uri.path!!))
            } else {
                uri
            }
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, shareUri)
                putExtra(Intent.EXTRA_SUBJECT, title)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "分享到"))
        }.onFailure {
            AppLog.w("分享失败：${it.message}")
        }
    }
}
