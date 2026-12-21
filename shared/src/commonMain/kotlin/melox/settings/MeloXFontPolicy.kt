package melox.settings

/**
 * Android b02c6624 font scope, without the Android-only PingFangSC download.
 * The bundled face stands in for PingFangSC: it is the default, and lyrics use
 * it unless the user opts every surface into the system font.
 */
object MeloXFontPolicy {
    const val SCOPE_OFF = "off"
    const val SCOPE_NON_LYRICS = "nonlyrics"
    const val SCOPE_ALL = "all"
    val scopes = listOf(SCOPE_OFF, SCOPE_NON_LYRICS, SCOPE_ALL)

    fun resolve(stored: String?, legacySystemFont: Boolean): String = when (stored) {
        SCOPE_OFF, SCOPE_NON_LYRICS, SCOPE_ALL -> stored
        else -> if (legacySystemFont) SCOPE_NON_LYRICS else SCOPE_OFF
    }

    fun usesSystemUiFont(scope: String): Boolean = scope != SCOPE_OFF
    fun usesSystemLyricFont(scope: String): Boolean = scope == SCOPE_ALL
    fun usesBundledLyricFont(scope: String): Boolean = !usesSystemLyricFont(scope)
}
