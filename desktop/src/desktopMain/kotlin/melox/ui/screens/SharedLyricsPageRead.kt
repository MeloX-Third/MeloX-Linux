package melox.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import melox.lyrics.*
import melox.music.model.MusicTrack
import melox.platform.getPreferences
import melox.settings.MeloXSettingsRuntime
import melox.ui.desktop.desktopString
import melox.ui.foundation.MeloXIosListRow
import melox.ui.glass.MeloXGlassToggle
import melox.ui.glass.LocalSettingsGroupRowIndex

private const val preferenceKey = "desktop_shared_lyrics_read"
private const val preferKey = "shared_lyrics_prefer_cloud"
internal object SharedLyricReadPreference {
    private fun prefs() = getPreferences("melox_app_settings")
    var enabled by mutableStateOf(prefs().getBoolean(preferenceKey, false))
        private set
    var preferShared by mutableStateOf(prefs().getBoolean(preferKey, false))
        private set
    fun setPreference(value: Boolean) {
        prefs().putBoolean(preferKey, value)
        preferShared = value
    }
    fun set(value: Boolean) {
        prefs().putBoolean(preferenceKey, value)
        enabled = value
        if (!value) DesktopSharedLyrics.shared.clear()
    }
}
internal val LocalSharedLyricDocument = compositionLocalOf<LyricsDocument?> { null }
internal val LocalSharedLyricLookup = staticCompositionLocalOf<suspend (SharedSongQuery) -> SharedReadResult> {
    { query -> DesktopSharedLyrics.shared.lookup(query) }
}

@Composable
internal fun SharedLyricReadSetting() {
    MeloXIosListRow(title = desktopString("ui.shared_lyrics.opt_in"), subtitle = desktopString("ui.shared_lyrics.privacy"),
        showChevron = false, showTopSeparator = LocalSettingsGroupRowIndex.current.intValue++ > 0,
        trailingContent = { MeloXGlassToggle(SharedLyricReadPreference.enabled, onCheckedChange = SharedLyricReadPreference::set,
            modifier = Modifier.testTag(preferenceKey)) })
    if (SharedLyricReadPreference.enabled) {
        MeloXIosListRow(title = desktopString("ui.shared_lyrics.prefer"), subtitle = desktopString("ui.shared_lyrics.prefer_note"),
            showChevron = false, showTopSeparator = LocalSettingsGroupRowIndex.current.intValue++ > 0,
            trailingContent = { MeloXGlassToggle(SharedLyricReadPreference.preferShared, onCheckedChange = SharedLyricReadPreference::setPreference,
                modifier = Modifier.testTag(preferKey)) })
    }
}

private val PUBLIC_CATALOGS = setOf("netease", "qq_music", "kugou", "kuwo", "apple_music", "bilibili", "spotify", "youtube_music")
internal fun visibleSharedSongQuery(eligible: Boolean, catalog: String?, title: String, artists: List<String>, durationMs: Long?): SharedSongQuery? {
    if (!eligible || catalog !in PUBLIC_CATALOGS) return null
    return SharedSongQuery(title.trim(), artists.filter(String::isNotBlank).joinToString(" / "), durationMs ?: 0L)
        .takeIf(SharedSongQuery::valid)
}

/** A read is owned by a visible, interactive lyrics pane, not the player/queue lifetime. */
@Composable
internal fun VisibleSharedLyrics(
    track: MusicTrack, state: MeloXPlayerLyricsState, active: Boolean, modifier: Modifier,
    content: @Composable (Modifier) -> Unit,
) {
    val enabled = SharedLyricReadPreference.enabled
    val automatic = MeloXSettingsRuntime.automaticLyricSelectionEnabled
    val bound = if (enabled && active && automatic) LyricBindingStore.read(track.id) != null else false
    val query = remember(track, enabled, active, automatic, bound) {
        visibleSharedSongQuery(enabled && active && automatic && !bound, track.id.source.storageValue, track.title,
            track.artists.map { it.name }, track.durationMs)
    }
    if (query == null) { content(modifier); return }
    val lookup = LocalSharedLyricLookup.current
    var result by remember(query, lookup) { mutableStateOf<SharedReadResult?>(null) }
    LaunchedEffect(query, lookup) { result = lookup(query) }
    val preference = requestedLyricPreference()
    val base = state.document
    val preferShared = SharedLyricReadPreference.preferShared
    val selected = remember(base, result, preference, bound, preferShared) {
        chooseSharedLyrics(base, (result as? SharedReadResult.Hit)?.document, bound, preferShared)
            ?.let { MeloXLyricScriptConverter.convert(LyricTimelineProcessor.process(it), preference.script) }
    }
    val status = when (val current = result) {
        null -> "pending"
        is SharedReadResult.Hit -> if (selected != null) { if (current.cached) "cached" else "hit" } else "kept"
        SharedReadResult.Miss -> "miss"
        SharedReadResult.Unavailable -> "unavailable"
    }
    Column(modifier.fillMaxSize()) {
        Text(desktopString("ui.shared_lyrics.$status"), Modifier.testTag("shared-lyrics-status:$status").padding(horizontal = 12.dp, vertical = 2.dp),
            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        CompositionLocalProvider(LocalSharedLyricDocument provides selected) { content(Modifier.weight(1f).fillMaxWidth()) }
    }
}
