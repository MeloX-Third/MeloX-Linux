package melox.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import melox.platform.MeloXPreferences
import melox.platform.getPreferences

enum class DesktopShellLayoutMode { Automatic, Wide, Compact }

data class DesktopShellSize(val widthDp: Float, val heightDp: Float)

object DesktopShellGeometry {
    const val WideMinWidthDp = 980f
    const val WideMinHeightDp = 540f
    private const val ExitWidthDp = 940f
    private const val ExitHeightDp = 510f

    fun automaticIsWide(size: DesktopShellSize, lastWasWide: Boolean): Boolean {
        if (!size.widthDp.isFinite() || !size.heightDp.isFinite() || size.widthDp <= 0f || size.heightDp <= 0f) {
            return lastWasWide
        }
        val width = if (lastWasWide) ExitWidthDp else WideMinWidthDp
        val height = if (lastWasWide) ExitHeightDp else WideMinHeightDp
        return size.widthDp >= width && size.heightDp >= height
    }

    fun initialSize(mode: DesktopShellLayoutMode, workArea: DesktopShellSize?): DesktopShellSize {
        val wide = DesktopShellSize(1280f, 800f)
        val compact = DesktopShellSize(427f, 924f)
        if (mode == DesktopShellLayoutMode.Wide) return wide
        if (mode == DesktopShellLayoutMode.Compact) return compact
        if (workArea == null || !workArea.widthDp.isFinite() || !workArea.heightDp.isFinite() ||
            workArea.widthDp <= 0f || workArea.heightDp <= 0f) return wide
        fun DesktopShellSize.fit() = DesktopShellSize(minOf(widthDp, workArea.widthDp), minOf(heightDp, workArea.heightDp))
        val fittedWide = wide.fit()
        return if (automaticIsWide(fittedWide, false)) fittedWide else compact.fit()
    }
}

/** A window resize changes the effective Boolean only; this is the sole persistent mode policy. */
object DesktopShellLayoutPreference {
    const val MODE_KEY = "general_desktop_shell_mode"
    const val LEGACY_KEY = "general_desktop_layout"
    private const val COMPLETED_KEY = "onboarding_completed"
    private var previousPlatformDefault = false

    var mode by mutableStateOf(DesktopShellLayoutMode.Automatic)
        private set

    private fun prefs() = getPreferences("melox_app_settings")
    private fun explicit(value: Boolean) = if (value) DesktopShellLayoutMode.Wide else DesktopShellLayoutMode.Compact

    internal fun resolve(storedMode: String?, legacyValue: String?, completed: Boolean, legacyDefaultWide: Boolean): DesktopShellLayoutMode =
        DesktopShellLayoutMode.entries.firstOrNull { it.name == storedMode }
            ?: legacyValue?.toBooleanStrictOrNull()?.let(::explicit)
            ?: if (completed) explicit(legacyDefaultWide) else DesktopShellLayoutMode.Automatic

    internal fun selectedValues(selected: DesktopShellLayoutMode): Map<String, String?> = mapOf(
        MODE_KEY to selected.name,
        LEGACY_KEY to when (selected) {
            DesktopShellLayoutMode.Automatic -> null
            DesktopShellLayoutMode.Wide -> "true"
            DesktopShellLayoutMode.Compact -> "false"
        }
    )

    internal fun completionValues(storedMode: String?, legacyValue: String?): Map<String, String?> =
        if (storedMode == null && legacyValue == null) {
            mapOf(COMPLETED_KEY to "true", MODE_KEY to DesktopShellLayoutMode.Automatic.name)
        } else {
            mapOf(COMPLETED_KEY to "true")
        }

    /** Use the onboarding session's actual store; preserve atomic persistence. */
    fun completeConnection(prefs: MeloXPreferences) {
        prefs.putValues(completionValues(prefs.getString(MODE_KEY, null), prefs.getString(LEGACY_KEY, null)))
    }

    fun reload(legacyDefaultWide: Boolean = previousPlatformDefault) {
        previousPlatformDefault = legacyDefaultWide
        val user = prefs()
        mode = resolve(user.getString(MODE_KEY, null), user.getString(LEGACY_KEY, null),
            user.getBoolean(COMPLETED_KEY, false), legacyDefaultWide)
        when (mode) {
            DesktopShellLayoutMode.Wide -> MeloXSettingsRuntime.desktopLayoutEnabled = true
            DesktopShellLayoutMode.Compact -> MeloXSettingsRuntime.desktopLayoutEnabled = false
            DesktopShellLayoutMode.Automatic -> Unit // Retain current effective value until the actual window reports size.
        }
    }

    fun select(value: DesktopShellLayoutMode) {
        prefs().putValues(selectedValues(value))
        reload()
    }

    internal fun legacyPreferenceEdited(value: Boolean) {
        val user = prefs()
        if (user.contains(MODE_KEY)) user.putString(MODE_KEY, explicit(value).name)
        reload()
    }

    fun onWindowSize(size: DesktopShellSize, initial: Boolean = false) {
        if (mode == DesktopShellLayoutMode.Automatic) {
            MeloXSettingsRuntime.desktopLayoutEnabled = DesktopShellGeometry.automaticIsWide(
                size, !initial && MeloXSettingsRuntime.desktopLayoutEnabled,
            )
        }
    }
}
