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

    /**
     * 这个 Uri 是否指向本应用的私有数据：本应用自己的 FileProvider（content://<包名>.files/...，
     * 只允许实况/复制图片的两个临时目录），或 file:// 落在应用数据目录里（/data/data、/data/user/N 别名都算）。
     * 外部打开、分享、用其他应用打开都要挡住它们，否则会带着读权限把私有文件转给别的应用。
     */
    fun isPrivateUri(context: Context, uri: Uri): Boolean {
        val pkg = context.packageName
        if (uri.scheme == "content") {
            val auth = uri.authority ?: return false
            if (auth == "$pkg.files") {
                val root = uri.pathSegments.firstOrNull()
                return root != "motion" && root != "clip"
            }
            return auth.startsWith("$pkg.")
        }
        if (uri.scheme == "file") {
            val path = uri.path ?: return true
            return runCatching {
                val canon = java.io.File(path).canonicalPath
                val roots = listOfNotNull(context.applicationInfo.dataDir, context.dataDir?.path, context.filesDir?.parent)
                    .map { java.io.File(it).canonicalPath }
                roots.any { canon == it || canon.startsWith("$it/") }
            }.getOrDefault(true)
        }
        return false
    }

    fun share(context: Context, uri: Uri, mime: String, title: String) {
        if (isPrivateUri(context, uri)) {
            AppLog.w("[Share] 拒绝分享应用私有数据：$uri")
            return
        }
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
