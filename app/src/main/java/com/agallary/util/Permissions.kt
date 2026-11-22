package com.agallary.util

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * 媒体权限适配。
 *
 * 三代规则：
 * · Android 10–12：一个 READ_EXTERNAL_STORAGE
 * · Android 13：拆成 READ_MEDIA_IMAGES / VIDEO / AUDIO
 * · Android 14+：多了 READ_MEDIA_VISUAL_USER_SELECTED（部分授权），
 *   用户只选几张时也算「有权限」，但列表里只有那几张 —— 必须让用户知道，否则会以为照片丢了。
 */
object Permissions {

    /**
     * 一次申请里带上的全部权限：媒体读取 + ACCESS_MEDIA_LOCATION（读原图 GPS，同属照片权限组，
     * 通常不会多弹一个框）+ Android 10 上的 WRITE_EXTERNAL_STORAGE（旧存储模型下删除才生效）。
     * 后两个不参与 [granted] 的判定：没有它们相册照样能用。
     */
    fun requested(): Array<String> {
        val extra = buildList {
            add(Manifest.permission.ACCESS_MEDIA_LOCATION)
            if (Build.VERSION.SDK_INT == 29) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        return media() + extra
    }

    /** 尚未拿到、可以静默补申请的附加权限（老用户升级后首次进入时补一次） */
    fun missingExtras(context: Context): Array<String> = buildList {
        add(Manifest.permission.ACCESS_MEDIA_LOCATION)
        if (Build.VERSION.SDK_INT == 29) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }.filterNot { isGranted(context, it) }.toTypedArray()

    private fun media(): Array<String> = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_AUDIO,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
        )
        Build.VERSION.SDK_INT >= 33 -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_AUDIO
        )
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    fun granted(context: Context): Boolean = media().any { isGranted(context, it) }

    /** 是否处于「只选了几张」的部分授权状态（Android 14+） */
    fun partial(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 34) return false
        val full = isGranted(context, Manifest.permission.READ_MEDIA_IMAGES) ||
            isGranted(context, Manifest.permission.READ_MEDIA_VIDEO)
        val partial = isGranted(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        return partial && !full
    }

    fun isGranted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    fun summary(context: Context): String = buildString {
        listOf(
            Manifest.permission.READ_MEDIA_IMAGES to "图片",
            Manifest.permission.READ_MEDIA_VIDEO to "视频",
            Manifest.permission.READ_MEDIA_AUDIO to "音频",
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED to "部分选择",
            Manifest.permission.READ_EXTERNAL_STORAGE to "存储(旧版)"
        ).forEach { (perm, label) ->
            if (Build.VERSION.SDK_INT >= 33 || perm != Manifest.permission.READ_MEDIA_IMAGES) {
                append(label).append('=').append(if (isGranted(context, perm)) "1" else "0").append(' ')
            }
        }
    }.trim()
}
