package com.agallary.util

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * 轻量 10 语言切换与 RTL 本地化引擎（零 AppCompat 依赖，全兼容 Android 10–17 / API 29–37）：
 * - 支持：跟随系统 (`""`) + 10 种语言：`zh`, `en`, `fr`, `ru`, `es`, `ar`(RTL), `de`, `ja`, `ko`, `pt`；
 * - Android 10–12（API 29–32）：同步 `SharedPreferences` + `MainActivity.attachBaseContext()` 第 0 帧无闪屏生效；
 * - Android 13+（API 33+）：同步写入系统 `LocaleManager.applicationLocales` 与 `SharedPreferences`，
 *   并触发即时 `Activity.recreate()` 使 Compose `stringResource` 与阿拉伯语 RTL 布局立即切换。
 */
object LocaleHelper {

    private const val PREFS_NAME = "agallary_locale"
    private const val KEY_LANG = "app_language"

    /** 支持的 10 个语言标签（顺序与设置页选择器一致） */
    val SUPPORTED_TAGS: List<String> = listOf(
        "zh", "en", "fr", "ru", "es", "ar", "de", "ja", "ko", "pt"
    )

    /** 规范化语言标签：合法标签返回 2 字母码，非法或空值返回 `""`（跟随系统） */
    fun normalizeTag(raw: String?): String {
        val cleaned = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (cleaned.isEmpty()) return ""
        val primary = cleaned.substringBefore('-').substringBefore('_')
        return if (primary in SUPPORTED_TAGS) primary else ""
    }

    /** 是否为从右到左（RTL）书写语言 */
    fun isRtlTag(tag: String): Boolean = normalizeTag(tag) == "ar"

    /** 将规范化标签转为 JVM `Locale`；`""` 表示跟随系统，返回 null */
    fun localeForTag(tag: String): Locale? = when (val norm = normalizeTag(tag)) {
        "" -> null
        "zh" -> Locale.SIMPLIFIED_CHINESE
        else -> Locale.forLanguageTag(norm)
    }

    /** 读取已保存的语言标签（同步 O(1)，`attachBaseContext` 可安全调用） */
    fun getSavedTag(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = normalizeTag(prefs.getString(KEY_LANG, ""))
        if (saved.isNotEmpty()) return saved
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val sysLocales = runCatching {
                context.getSystemService(LocaleManager::class.java)?.applicationLocales
            }.getOrNull()
            if (sysLocales != null && !sysLocales.isEmpty) {
                val fromSys = normalizeTag(sysLocales[0]?.language)
                if (fromSys.isNotEmpty()) return fromSys
            }
        }
        return ""
    }

    /**
     * 构造仅覆盖语言与 RTL 布局方向的「空」`Configuration`：
     * - **严禁**拷贝 `base.resources.configuration`，否则会把启动时的 `orientation` / `screenWidthDp` /
     *   `screenHeightDp` / `uiMode` 永久固化，导致横竖屏旋转时 `LocalConfiguration.current` 无法更新！
     * - 其余字段全部保持 `0 / UNDEFINED`，配合 `Activity.applyOverrideConfiguration(...)` 动态继承系统实时变化。
     */
    fun buildLocaleOnlyConfiguration(locale: Locale): Configuration = Configuration().apply {
        setLocales(LocaleList(locale))
        setLayoutDirection(locale)
    }

    /**
     * 在 `Activity.attachBaseContext` 中准备语言覆盖配置：
     * - 跟随系统（`""`）时同步 `Locale.setDefault` 并返回 `null`（不覆盖 Activity `Configuration`）；
     * - 显式指定语言时返回仅含 `locales` + `layoutDirection` 的增量 `Configuration`，供 `applyOverrideConfiguration` 调用。
     */
    fun prepareOverrideConfiguration(base: Context): Configuration? {
        val tag = runCatching { getSavedTag(base) }.getOrDefault("")
        val locale = localeForTag(tag)
        if (locale == null) {
            val sysLocale = runCatching {
                base.resources.configuration.locales[0]
            }.getOrNull()
            if (sysLocale != null) Locale.setDefault(sysLocale)
            return null
        }
        Locale.setDefault(locale)
        return buildLocaleOnlyConfiguration(locale)
    }

    /** 非 Activity 场景（如 Service / Application）按需包裹上下文，同样只覆盖语言与方向，绝不固化屏幕尺寸与朝向 */
    fun wrapContext(base: Context): Context {
        val overrideConfig = prepareOverrideConfiguration(base) ?: return base
        return base.createConfigurationContext(overrideConfig)
    }

    /**
     * 立即应用用户选择的语言（`""` = 跟随系统，或 10 个支持标签之一）：
     * - 同步落盘至 `SharedPreferences`（确保 `recreate()` 第 0 帧读到最新值）；
     * - API 33+ 同步更新系统 `LocaleManager.applicationLocales`；
     * - 若 `context` 关联 `Activity`，触发平滑 `recreate()` 使全部字符串与 RTL 布局即时生效。
     */
    fun applyLanguage(context: Context, tag: String) {
        val norm = normalizeTag(tag)
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val prev = normalizeTag(prefs.getString(KEY_LANG, ""))
        prefs.edit().putString(KEY_LANG, norm).commit()

        val targetLocale = localeForTag(norm) ?: runCatching {
            android.content.res.Resources.getSystem().configuration.locales[0]
        }.getOrNull()
        if (targetLocale != null) {
            Locale.setDefault(targetLocale)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching {
                val lm = context.getSystemService(LocaleManager::class.java)
                val target = if (norm.isEmpty()) {
                    LocaleList.getEmptyLocaleList()
                } else {
                    LocaleList.forLanguageTags(if (norm == "zh") "zh-CN" else norm)
                }
                lm?.applicationLocales = target
            }.onFailure {
                AppLog.w("[Locale] LocaleManager update failed: ${it.message}")
            }
        }

        AppLog.i("[Locale] applyLanguage prev='$prev' -> new='$norm' rtl=${isRtlTag(norm)}")
        val activity = context.findActivity()
        if (activity != null && prev != norm) {
            activity.recreate()
        }
    }

    private tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }
}
