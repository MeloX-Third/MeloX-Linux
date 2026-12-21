package melox.playback

import melox.platform.MeloXPreferences
import melox.platform.getPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

object MeloXPlaybackModeRuntime {
    var heartModeActive by mutableStateOf(false)
        internal set
    var shuffleEnabled by mutableStateOf(false)
        internal set
    var autoplayEnabled by mutableStateOf(false)
        internal set
    var autoMixEnabled by mutableStateOf(false)
        internal set
    var smartQueueEnabled by mutableStateOf(false)
        internal set
}

object MeloXPlaybackModePreferences {
    private const val NAME = "melox_playback_modes"
    private const val KEY_SHUFFLE = "shuffle"
    private const val KEY_AUTOPLAY = "autoplay"
    private const val KEY_AUTOMIX = "auto_mix"
    private const val KEY_AUTOMIX_FADE_CURVE = "automix_fade_curve"
    private const val KEY_SKIP_QUIET_OPENING = "automix_skip_quiet_opening"

    // The render thread reads this once, at the start of an overlap; no
    // preference access or observer dispatch in the render loop.
    @Volatile private var nextFadeCurve: MeloXAutoMixFadeCurve? = null
    private fun fadeCurve(value: String?) =
        MeloXAutoMixFadeCurve.entries.firstOrNull { it.name == value } ?: MeloXAutoMixFadeCurve.EqualPower

    internal fun fadeCurveAtMixStart(prepared: MeloXAutoMixFadeCurve): MeloXAutoMixFadeCurve =
        nextFadeCurve ?: prepared


    private fun prefs() = getPreferences(NAME)

    /** Loads the process snapshot once so playback hot paths never poll preferences. */
    fun initialize() {
        val preferences = prefs()
        nextFadeCurve = fadeCurve(preferences.getString(KEY_AUTOMIX_FADE_CURVE, null))
        MeloXPlaybackModeRuntime.shuffleEnabled = preferences.getBoolean(KEY_SHUFFLE, false)
        MeloXPlaybackModeRuntime.autoplayEnabled = preferences.getBoolean(KEY_AUTOPLAY, false)
        MeloXPlaybackModeRuntime.autoMixEnabled = preferences.getBoolean(KEY_AUTOMIX, false)
        MeloXPlaybackModeRuntime.smartQueueEnabled = preferences.getBoolean("smart_queue", false)
    }

    fun shuffle(): Boolean = prefs().getBoolean(KEY_SHUFFLE, false)

    fun autoplay(): Boolean = prefs().getBoolean(KEY_AUTOPLAY, false)

    fun autoMix(): Boolean = prefs().getBoolean(KEY_AUTOMIX, false)

    /** The historical settings default is not an explicit decision to cut a track's opening. */
    fun skipQuietOpeningExplicitlyEnabled(preferences: MeloXPreferences = prefs()): Boolean =
        preferences.contains(KEY_SKIP_QUIET_OPENING) && preferences.getBoolean(KEY_SKIP_QUIET_OPENING, false)

    fun setShuffle(enabled: Boolean) {
        MeloXPlaybackModeRuntime.shuffleEnabled = enabled
        prefs().putBoolean(KEY_SHUFFLE, enabled)
    }

    fun setAutoplay(enabled: Boolean) {
        MeloXPlaybackModeRuntime.autoplayEnabled = enabled
        prefs().putBoolean(KEY_AUTOPLAY, enabled)
    }

    fun setAutoMix(enabled: Boolean) {
        MeloXPlaybackModeRuntime.autoMixEnabled = enabled
        prefs().putBoolean(KEY_AUTOMIX, enabled)
    }

    fun setAutoMixString(key: String, value: String) {
        prefs().putString(key, value)
        if (key == KEY_AUTOMIX_FADE_CURVE) nextFadeCurve = fadeCurve(value)
    }
    fun setAutoMixInt(key: String, value: Int) = prefs().putInt(key, value)
    fun setAutoMixLong(key: String, value: Long) = prefs().putLong(key, value)
    fun setAutoMixBoolean(key: String, value: Boolean) = prefs().putBoolean(key, value)
    fun setAutoMixFloat(key: String, value: Float) = prefs().putFloat(key, value)

    fun smartQueue(): Boolean = prefs().getBoolean("smart_queue", false)

    fun setSmartQueue(enabled: Boolean) {
        MeloXPlaybackModeRuntime.smartQueueEnabled = enabled
        prefs().putBoolean("smart_queue", enabled)
    }

    fun reset() {
        MeloXPlaybackModeRuntime.shuffleEnabled = false
        MeloXPlaybackModeRuntime.autoplayEnabled = false
        MeloXPlaybackModeRuntime.autoMixEnabled = false
        MeloXPlaybackModeRuntime.smartQueueEnabled = false
        prefs().clear()
        nextFadeCurve = MeloXAutoMixFadeCurve.EqualPower
    }
}
