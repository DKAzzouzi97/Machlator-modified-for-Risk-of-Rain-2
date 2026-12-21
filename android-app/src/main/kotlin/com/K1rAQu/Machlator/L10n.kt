package com.K1rAQu.Machlator

import android.content.Context

/** Interface language for the launcher and the in-game panel. */
object L10n {
    const val AUTO = "auto"
    const val EN = "en"
    const val RU = "ru"
    const val UK = "uk"
    const val PT_BR = "pt-BR"
    const val ES = "es"
    private const val KEY_LANGUAGE = "ui_language"

    val LANGUAGES: List<Pair<String, String>> = listOf(
        AUTO to "System / Sistema",
        EN to "English",
        PT_BR to "Português (Brasil)",
        ES to "Español",
        UK to "Українська",
        RU to "Русский"
    )

    @Volatile
    var selection: String = AUTO
        private set

    @Volatile
    var language: String = EN
        private set

    val russian: Boolean get() = language == RU
    val ukrainian: Boolean get() = language == UK

    /** Resolve the first system locale to a supported interface language. */
    private fun ofSystem(ctx: Context): String {
        val locales = ctx.resources.configuration.locales
        for (i in 0 until locales.size()) {
            when (locales[i].language.lowercase()) {
                "pt" -> return PT_BR
                "es" -> return ES
                "uk" -> return UK
                "ru" -> return RU
                "en" -> return EN
            }
        }
        return EN
    }

    fun load(ctx: Context) {
        val saved = ctx.getSharedPreferences(LogStorage.PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_LANGUAGE, null)
        selection = saved?.takeIf { code -> LANGUAGES.any { it.first == code } } ?: AUTO
        language = if (selection == AUTO) ofSystem(ctx) else selection
    }

    fun set(ctx: Context, code: String) {
        if (LANGUAGES.none { it.first == code }) return
        selection = code
        language = if (code == AUTO) ofSystem(ctx) else code
        ctx.getSharedPreferences(LogStorage.PREFS_NAME, Context.MODE_PRIVATE).edit().putString(KEY_LANGUAGE, code).apply()
    }
}

/** Text in the interface language, with English as the fallback for untranslated text. */
fun tr(en: String, ru: String, uk: String? = null, pt: String? = null, es: String? = null): String = when (L10n.language) {
    L10n.RU -> ru
    L10n.UK -> uk ?: en
    L10n.PT_BR -> pt ?: en
    L10n.ES -> es ?: en
    else -> en
}
