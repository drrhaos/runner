package com.runner.academy.util

import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.runner.academy.BuildConfig
import java.util.Locale

/**
 * The app's language: the system's unless the user picks one in Settings (or, on Android 13+, in
 * the system's per-app language list). AndroidX stores the choice (`autoStoreLocales` in the
 * manifest); the framework does on Android 13+.
 *
 * The languages come from the `res/values-*` folders that hold a `strings.xml` (app/build.gradle.kts
 * writes them into [BuildConfig.APP_LANGUAGES]), so a new translation needs no code.
 */
object AppLanguage {

    /** "" in [current] and [set]: follow the system language. */
    const val SYSTEM = ""

    /** BCP 47 tags of the languages the app has strings for; the first is the base language. */
    val supported: List<String> = BuildConfig.APP_LANGUAGES.toList()

    val supportedLocales: List<Locale> get() = supported.map(Locale::forLanguageTag)

    /** The chosen language, one of [supported], or [SYSTEM]. */
    fun current(): String = match(AppCompatDelegate.getApplicationLocales().toLanguageTags())

    fun set(tag: String) {
        AppCompatDelegate.setApplicationLocales(
            if (tag == SYSTEM) LocaleListCompat.getEmptyLocaleList() else LocaleListCompat.forLanguageTags(tag)
        )
    }

    /** The language's name in that language ("Deutsch", "Русский"), so anyone can find their own. */
    fun nativeName(tag: String): String {
        val locale = Locale.forLanguageTag(tag)
        return locale.getDisplayName(locale).replaceFirstChar { it.titlecase(locale) }
    }

    /**
     * Versions up to this one kept the choice in [UserPreferences] and set it on every start,
     * with English when nothing was chosen. Hands a stored choice over to AndroidX once.
     */
    fun migrateLegacy(preferences: UserPreferences) {
        preferences.takeLegacyAppLanguage()?.let { set(match(it)) }
    }

    /**
     * The [supported] tag for the first of [tags] (comma-separated): exact, or by language
     * ("ru-RU" picks "ru"); [SYSTEM] when none.
     */
    internal fun match(tags: String, supported: List<String> = this.supported): String {
        val first = tags.substringBefore(',').trim()
        if (first.isEmpty()) return SYSTEM
        supported.firstOrNull { it.equals(first, ignoreCase = true) }?.let { return it }
        val language = Locale.forLanguageTag(first).language
        return supported.firstOrNull { Locale.forLanguageTag(it).language == language } ?: SYSTEM
    }
}
