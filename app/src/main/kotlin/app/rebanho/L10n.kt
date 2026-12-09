package app.rebanho

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import java.util.Locale

/**
 * The app's language. "system" follows the phone; anything else is a language tag the user picked
 * in Settings. Activities wrap their base context with [wrap]; code outside Compose (services,
 * repository, notifications) reads strings through [str] and [plural], which use the same language.
 */
object L10n {
    /** Languages the app ships, as (tag, name in that language). */
    val LANGUAGES = listOf(
        "system" to "",
        "en" to "English",
        "pt-BR" to "Português (Brasil)",
        "es" to "Español",
        "fr" to "Français",
        "de" to "Deutsch",
    )

    private const val PREFS = "rebanho"
    private const val KEY = "language"

    private lateinit var app: Context
    @Volatile private var localized: Context? = null

    fun init(context: Context) {
        app = context.applicationContext
        localized = null
    }

    fun language(context: Context = app): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "system") ?: "system"

    fun setLanguage(tag: String) {
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, tag).apply()
        localized = null
    }

    /** The locale in use: the picked one, or the phone's. */
    fun locale(context: Context = app): Locale {
        val tag = language(context)
        return if (tag == "system") LocaleList.getDefault()[0] else Locale.forLanguageTag(tag)
    }

    /** BCP 47 tag of the language in use, e.g. "pt-BR"; sent to mods so they can answer in it. */
    fun tag(): String = locale().toLanguageTag()

    fun wrap(base: Context): Context {
        if (language(base) == "system") return base
        val config = Configuration(base.resources.configuration)
        config.setLocales(LocaleList(locale(base)))
        return base.createConfigurationContext(config)
    }

    private fun ctx(): Context = localized ?: wrap(app).also { localized = it }

    fun str(@StringRes id: Int, vararg args: Any): String = ctx().getString(id, *args)

    fun plural(@PluralsRes id: Int, count: Int, vararg args: Any): String =
        ctx().resources.getQuantityString(id, count, *(if (args.isEmpty()) arrayOf<Any>(count) else args))
}
