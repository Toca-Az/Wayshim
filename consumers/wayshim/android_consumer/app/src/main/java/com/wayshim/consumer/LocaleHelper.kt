package com.wayshim.consumer

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/**
 * Applies the user-selected app UI language ("system", "zh-CN", "zh-TW", "en")
 * consistently across Activities and Services.
 */
internal object LocaleHelper {
    const val KEY_APP_LANGUAGE = "app_language"
    const val LANG_SYSTEM = "system"
    const val LANG_ZH_CN = "zh-CN"
    const val LANG_ZH_TW = "zh-TW"
    const val LANG_EN = "en"

    @JvmField
    val LANGUAGE_VALUES = arrayOf(LANG_SYSTEM, LANG_ZH_CN, LANG_ZH_TW, LANG_EN)

    @JvmStatic
    fun getSavedLanguage(context: Context?): String {
        if (context == null) return LANG_SYSTEM
        return AppSettingsStore.prefs(context).getString(KEY_APP_LANGUAGE, LANG_SYSTEM) ?: LANG_SYSTEM
    }

    @JvmStatic
    fun indexOf(lang: String?): Int = LANGUAGE_VALUES.indexOf(lang).coerceAtLeast(0)

    @JvmStatic
    fun wrap(base: Context): Context {
        val target = when (getSavedLanguage(base)) {
            LANG_ZH_CN -> Locale.SIMPLIFIED_CHINESE
            LANG_ZH_TW -> Locale.TRADITIONAL_CHINESE
            LANG_EN -> Locale.ENGLISH
            else -> return base
        }
        Locale.setDefault(target)
        val config = Configuration(base.resources.configuration).apply {
            setLocale(target)
            setLayoutDirection(target)
        }
        return base.createConfigurationContext(config)
    }
}
