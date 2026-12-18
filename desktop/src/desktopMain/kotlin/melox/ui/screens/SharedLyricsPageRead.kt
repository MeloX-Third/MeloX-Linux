package melox.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.ensureActive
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
    fun set(value: Boolean, client: DesktopSharedLyrics) {
        if (value == enabled) return
        if (!value) client.clear()
        prefs().putBoolean(preferenceKey, value)
        enabled = value
    }
}
internal val LocalSharedLyricDocument = compositionLocalOf<LyricsDocument?> { null }
internal val LocalSharedLyricClient = staticCompositionLocalOf { DesktopSharedLyrics.shared }

@Composable
internal fun SharedLyricReadSetting() {
    val client = LocalSharedLyricClient.current
    MeloXIosListRow(title = desktopString("ui.shared_lyrics.opt_in"), subtitle = desktopString("ui.shared_lyrics.privacy"),
        showChevron = false, showTopSeparator = LocalSettingsGroupRowIndex.current.intValue++ > 0,
        trailingContent = { MeloXGlassToggle(SharedLyricReadPreference.enabled, onCheckedChange = { SharedLyricReadPreference.set(it, client) },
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
    val client = LocalSharedLyricClient.current
    val generation by client.generation.collectAsState()
    // The resource id, including its source, disambiguates identical-looking recordings.
    // This id belongs to the local cache and effect, not to the endpoint payload.
    val id = track.id
    var result by remember(id, query, client, generation) { mutableStateOf<SharedReadResult?>(null) }
    LaunchedEffect(id, query, client, generation) {
        val reply = client.lookup(query, "${id.source.storageValue}:${id.value}", generation)
        ensureActive()
        if (SharedLyricReadPreference.enabled && client.generation.value == generation) result = reply
    }
    val hit = result as? SharedReadResult.Hit
    val token = hit?.versionToken
    val hidden = token != null && token in SharedLyricHiddenVersionPreference.tokens
    val preference = requestedLyricPreference()
    val base = state.document
    val preferShared = SharedLyricReadPreference.preferShared
    val selected = remember(base, hit, hidden, preference, bound, preferShared) {
        if (hidden) null else chooseSharedLyrics(base, hit?.document, bound, preferShared)
            ?.let { MeloXLyricScriptConverter.convert(LyricTimelineProcessor.process(it), preference.script) }
    }
    val status = when (val current = result) {
        null -> "pending"
        is SharedReadResult.Hit -> when {
            hidden -> "hidden_on_device"
            selected == null -> "kept"
            current.cached -> "cached"
            else -> "hit"
        }
        SharedReadResult.Miss -> "miss"
        SharedReadResult.Unavailable -> "unavailable"
    }
    Column(modifier.fillMaxSize()) {
        if (token != null && (selected != null || hidden)) {
            key(id, generation, token) { ReviewLocalSharedVersion(token, hidden, status) }
        } else {
            SharedLyricReadStatus(status, Modifier.padding(horizontal = 12.dp, vertical = 2.dp))
        }
        CompositionLocalProvider(LocalSharedLyricDocument provides selected) { content(Modifier.weight(1f).fillMaxWidth()) }
    }
}

/** An explicit, reversible local display choice; there is no uploader or report transport here. */
private object SharedLyricHiddenVersionPreference {
    private const val KEY = "desktop_hidden_versions"
    private fun prefs() = getPreferences("melox_shared_lyrics")
    private val digest = Regex("[0-9a-f]{64}")
    var tokens by mutableStateOf(prefs().getString(KEY, null).orEmpty().take(8192)
        .split(',').filter(digest::matches).distinct().takeLast(64))
        private set

    fun set(token: String, hidden: Boolean) {
        if (!digest.matches(token)) return
        val updated = if (hidden) ((tokens - token) + token).takeLast(64) else tokens - token
        if (updated == tokens) return
        prefs().putString(KEY, updated.joinToString(","))
        tokens = updated
    }
}

@Composable
private fun SharedLyricReadStatus(status: String, modifier: Modifier = Modifier) {
    Text(desktopString("ui.shared_lyrics.$status"), modifier.testTag("shared-lyrics-status:$status"),
        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ReviewLocalSharedVersion(token: String, hidden: Boolean, status: String) {
    var reviewing by remember { mutableStateOf(false) }
    // The lyric backdrop may be dark artwork even when the rest of the app is light.
    // Use an opaque theme surface for readable consent text and input affordances.
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 2.dp),
        shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.padding(horizontal = 10.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                SharedLyricReadStatus(status, Modifier.weight(1f))
                if (hidden) {
                    TextButton(
                        onClick = { SharedLyricHiddenVersionPreference.set(token, false) },
                        modifier = Modifier.testTag("shared-version-restore"),
                    ) { Text(desktopString("ui.shared_lyrics.restore_version")) }
                } else if (!reviewing) {
                    TextButton(
                        onClick = { reviewing = true },
                        modifier = Modifier.testTag("shared-version-review"),
                    ) { Text(desktopString("ui.shared_lyrics.review_version")) }
                }
            }
            if (reviewing && !hidden) {
                Text(desktopString("ui.shared_lyrics.hide_preview"), Modifier.testTag("shared-version-preview"),
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row {
                    TextButton(
                        onClick = { reviewing = false; SharedLyricHiddenVersionPreference.set(token, true) },
                        modifier = Modifier.testTag("shared-version-confirm-hide"),
                    ) { Text(desktopString("ui.shared_lyrics.hide_confirm")) }
                    TextButton(
                        onClick = { reviewing = false },
                        modifier = Modifier.testTag("shared-version-cancel-hide"),
                    ) { Text(desktopString("ui.shared_lyrics.hide_cancel")) }
                }
            }
        }
    }
}
