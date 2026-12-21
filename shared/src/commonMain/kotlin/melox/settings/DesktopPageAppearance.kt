package melox.settings

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Page content presentation only; independent from the window shell, theme and player. */
enum class DesktopPageAppearance {
    MeloX, Sonify;

    companion object {
        fun fromStoredValue(value: String?): DesktopPageAppearance =
            entries.firstOrNull { it.name == value } ?: MeloX
    }
}

/** Shared by Home, Explore and Library. No user-facing picker is enabled here. */
object DesktopPageAppearancePreference {
    internal const val storageKey = "page_appearance"

    private fun read() = DesktopPageAppearance.fromStoredValue(MeloXSettingsPreferences.string(storageKey))
    private val state = MutableStateFlow(read())

    val current: StateFlow<DesktopPageAppearance> = state.asStateFlow()

    fun select(mode: DesktopPageAppearance) {
        MeloXSettingsPreferences.setString(storageKey, mode.name)
        reload()
    }

    fun reload() {
        state.value = read()
    }
}
