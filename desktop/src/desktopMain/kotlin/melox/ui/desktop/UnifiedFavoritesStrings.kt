package melox.ui.desktop

import java.util.Locale
import java.util.Properties
import melox.settings.MeloXAppLanguage

/** App language, not the JVM default (unless the user chose System). This overlay owns just
 * the favorites workflow; pinned reference text and unrelated desktop labels stay untouched. */
internal object UnifiedFavoritesStrings {
    private val overlays = listOf("en", "zh-Hans", "zh-Hant", "ja", "tr").associateWith { language ->
        lazy {
            Properties().apply {
                checkNotNull(UnifiedFavoritesStrings::class.java.classLoader
                    .getResourceAsStream("desktop-overlay/desktop-port-$language.properties"))
                    .reader(Charsets.UTF_8).use(::load)
            }
        }
    }

    internal fun overlay(locale: Locale): String = when {
        locale.language == "zh" && (locale.script == "Hant" || locale.country in setOf("TW", "HK", "MO")) -> "zh-Hant"
        locale.language == "zh" -> "zh-Hans"
        locale.language == "ja" -> "ja"
        locale.language == "tr" -> "tr"
        else -> "en"
    }

    internal fun text(locale: Locale, key: String, vararg args: Any): String {
        val entry = "ui.unified_favorites.$key"
        val value = checkNotNull(overlays.getValue(overlay(locale)).value.getProperty(entry)) { entry }
        return if (args.isEmpty()) value else String.format(locale, value, *args)
    }
}

internal fun favoritesText(key: String, vararg args: Any): String =
    UnifiedFavoritesStrings.text(MeloXAppLanguage.locale, key, *args)
