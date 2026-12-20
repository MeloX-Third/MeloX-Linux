package melox.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import melox.model.SearchSong
import melox.music.model.MusicArtistRef
import melox.music.model.MusicResourceId
import melox.music.model.MusicSource
import melox.music.model.MusicTrack
import melox.provider.local.LocalProvider
import melox.ui.legal.pinnedString
import melox.ui.theme.MeloXColors
import kotlin.random.Random

internal data class SonifyHomeCard(
    val title: String,
    val subtitle: String,
    val artwork: String?,
    val onOpen: () -> Unit,
)

internal data class SonifyHomeShelf(val key: String, val title: String, val cards: List<SonifyHomeCard>)

/** Read only an existing local index (no scan, acquisition, playback or account setup). */
internal val LocalSonifyHomeIndex = staticCompositionLocalOf<(suspend () -> List<MusicTrack>)?> { null }
internal val LocalSonifyProviderHomeFixture = staticCompositionLocalOf<(suspend () -> melox.music.model.MusicHomeFeed)?> { null }

internal fun sonifyHomeRecommendations(active: List<MusicTrack>, local: List<MusicTrack>, seed: Int): List<MusicTrack> =
    (active.asSequence() + local.asSequence()).distinctBy { it.id }.toList().shuffled(Random(seed)).take(5)

internal fun sonifyNeteaseTrack(song: SearchSong): MusicTrack? =
    song.providerTrack ?: song.neteaseSongId?.takeIf { it > 0 }?.let { id ->
        MusicTrack(MusicResourceId(MusicSource.Netease, id.toString()), song.name,
            listOf(MusicArtistRef(name = song.artists)), artworkUrl = song.artworkUrl,
            durationMs = song.durationMs.takeIf { it > 0 })
    }

@Composable
internal fun DesktopSonifyHome(
    sourceKey: String,
    sourceLabel: String,
    seeds: List<MusicTrack>,
    shelves: List<SonifyHomeShelf>,
    loading: Boolean,
    failed: Boolean,
    onRetry: () -> Unit,
) {
    var local by remember(sourceKey) { mutableStateOf<List<MusicTrack>>(emptyList()) }
    val testIndex = LocalSonifyHomeIndex.current
    LaunchedEffect(sourceKey, testIndex) {
        try {
            val loaded = testIndex?.invoke() ?: withContext(Dispatchers.IO) {
                LocalProvider().aggregationTracks(page = 1, pageSize = 1_000).items
            }
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            local = loaded
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            local = emptyList()
        }
    }
    val recommendations = remember(sourceKey, seeds, local) {
        sonifyHomeRecommendations(seeds, local, sourceKey.hashCode())
    }
    val nonEmptyShelves = shelves.filter { it.cards.isNotEmpty() }
    BoxWithConstraints(Modifier.fillMaxSize().background(MeloXColors.pageBackground()).testTag("sonify-home")) {
        val heroWidth = if (maxWidth < 500.dp) 176.dp else 210.dp
        val columns = ((maxWidth.value - 32f) / 164f).toInt().coerceIn(1, 4)
        LazyColumn(
            Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 100.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item("title") {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(pinnedString("desktop_sonify_home_title"), fontSize = 32.sp, fontWeight = FontWeight.Bold, color = MeloXColors.pageOnBackground())
                    Text(sourceLabel, fontSize = 14.sp, color = MeloXColors.pageOnBackground().copy(alpha = .68f))
                }
            }
            if (recommendations.isNotEmpty()) {
                item("recommendations") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(pinnedString("desktop_sonify_home_recommendations"), fontSize = 22.sp, fontWeight = FontWeight.Bold, color = MeloXColors.pageOnBackground())
                        key(sourceKey, recommendations.first().id) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                items(recommendations, key = { it.id.toString() }) { track ->
                                    SonifyCard(SonifyHomeCard(track.title, track.artists.joinToString(" / ") { it.name }, track.artworkUrl) {
                                        melox.playback.ProviderPlaybackCommands.playQueue(recommendations, track.id)
                                    }, Modifier.width(heroWidth).testTag("sonify-home-recommendation"), hero = true)
                                }
                            }
                        }
                    }
                }
            }
            nonEmptyShelves.forEach { shelf ->
                item(shelf.key + "-heading") {
                    Text(shelf.title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = MeloXColors.pageOnBackground())
                }
                items(shelf.cards.chunked(columns)) { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        row.forEach { card -> SonifyCard(card, Modifier.weight(1f), hero = false) }
                        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
            if (loading && recommendations.isEmpty() && nonEmptyShelves.isEmpty()) item("loading") {
                Box(Modifier.fillMaxWidth().height(68.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            }
            if (!loading && (failed || recommendations.isEmpty() && nonEmptyShelves.isEmpty())) item("status") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(pinnedString(if (failed) "desktop_sonify_home_unavailable" else "desktop_sonify_home_empty"), color = MeloXColors.pageOnBackground())
                    if (failed) Text(pinnedString("desktop_sonify_home_retry"),
                        modifier = Modifier.clickable(role = Role.Button, onClick = onRetry).padding(vertical = 6.dp),
                        color = MeloXColors.pageOnBackground(), fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun SonifyCard(card: SonifyHomeCard, modifier: Modifier, hero: Boolean) {
    Column(
        modifier.clip(RoundedCornerShape(14.dp))
            .background(MeloXColors.pageOnBackground().copy(alpha = .06f))
            .clickable(role = Role.Button, onClick = card.onOpen),
    ) {
        MeloXBrowseArtworkImage(card.artwork, MeloXColors.pageOnBackground().copy(alpha = .10f),
            Modifier.fillMaxWidth().height(if (hero) 155.dp else 108.dp))
        Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(card.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MeloXColors.pageOnBackground())
            if (card.subtitle.isNotBlank()) Text(card.subtitle, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = MeloXColors.pageOnBackground().copy(alpha = .68f))
        }
    }
}
