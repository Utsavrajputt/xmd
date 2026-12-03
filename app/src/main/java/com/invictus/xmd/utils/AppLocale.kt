package com.invictus.xmd.utils

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/**
 * In-app language choice. Stored in its own tiny prefs file (not [com.invictus.xmd.preferences.Settings])
 * so it can be read in `attachBaseContext`, before Settings is initialised. Blank = follow the system.
 */
object AppLocale {
    data class Language(val tag: String, val nativeName: String)

    val LANGUAGES = listOf(
        Language("en", "English"),
        Language("hi", "हिन्दी"),
        Language("es", "Español"),
        Language("ja", "日本語"),
        Language("zh-CN", "简体中文"),
        Language("ru", "Русский"),
        Language("ar", "العربية"),
        Language("pt-BR", "Português (Brasil)"),
        Language("fr", "Français"),
        Language("de", "Deutsch"),
        Language("id", "Bahasa Indonesia"),
        Language("tr", "Türkçe"),
    )

    private const val PREFS = "xmd_locale"
    private const val KEY = "tag"

    fun saved(context: Context?): String =
        context?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.getString(KEY, "").orEmpty()

    fun set(context: Context, tag: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, tag).commit()
    }

    fun localeOf(tag: String): Locale = Locale.forLanguageTag(tag)

    /** Fills [config] with the chosen locale and its layout direction (RTL for Arabic). */
    fun applyTo(config: Configuration, tag: String) {
        if (tag.isBlank()) return
        val locale = localeOf(tag)
        Locale.setDefault(locale)
        config.setLocale(locale)
        config.setLayoutDirection(locale)
    }

    /** For non-activity contexts (Application, Services) so notifications use the chosen language too. */
    fun wrap(base: Context): Context {
        val tag = saved(base)
        if (tag.isBlank()) return base
        val config = Configuration(base.resources.configuration)
        applyTo(config, tag)
        return base.createConfigurationContext(config)
    }
}
