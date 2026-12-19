package melox.ui.desktop

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import melox.account.NeteaseSessionStore
import melox.dailyhistory.DailyHistoryCapture
import melox.dailyhistory.DailyHistoryStore
import melox.dailyhistory.MeloXDailyClock
import melox.dailyhistory.openAndArchiveDailyRecommendations
import melox.model.SearchSong
import melox.playback.PlaybackCommands

internal data class DesktopDailyHistoryAccount(val key: String, val signedIn: Boolean)
internal val LocalDailyHistoryDate = compositionLocalOf<() -> java.time.LocalDate> { MeloXDailyClock::today }
internal val LocalDailyHistoryAccount = compositionLocalOf<DesktopDailyHistoryAccount?> { null }

internal suspend fun openDesktopDailyRecommendations(display: (List<SearchSong>) -> Unit): String? {
    val result = openAndArchiveDailyRecommendations(
        store = DailyHistoryStore.instance,
        currentCookie = NeteaseSessionStore.Companion::readCookie,
        canRead = NeteaseSessionStore.Companion::containsMusicU,
        fetch = { cookie -> melox.library.NeteaseLibraryClient(cookieProvider = { cookie }).dailyRecommendedSongs() },
        display = display,
    )
    return when (result) {
        DailyHistoryCapture.LoginRequired -> desktopPlatformString("daily-history-sign-in")
        DailyHistoryCapture.AccountChanged -> desktopPlatformString("daily-history-account-changed")
        DailyHistoryCapture.Empty -> desktopPlatformString("daily-history-no-recommendations")
        DailyHistoryCapture.Saved -> null
        DailyHistoryCapture.LocalSaveFailed -> desktopPlatformString("daily-history-save-failed")
    }
}

@Composable
internal fun MeloXDesktopDailyHistory(onBack: () -> Unit) {
    val viewer = LocalDailyHistoryAccount.current ?: run {
        val session = melox.account.rememberNeteaseSessionStore()
        DesktopDailyHistoryAccount(DailyHistoryStore.accountKey(session.cookie), session.isLoggedIn)
    }
    val currentDate = LocalDailyHistoryDate.current
    val today = currentDate()
    val account = viewer.key
    var dates by remember(account) { mutableStateOf<List<String>>(emptyList()) }
    var selected by remember(account) { mutableStateOf<String?>(today.toString()) }
    var detailOpen by remember(account) { mutableStateOf(false) }
    var month by remember(account) { mutableStateOf(java.time.YearMonth.from(today)) }
    var songs by remember(account, selected) { mutableStateOf<List<SearchSong>>(emptyList()) }
    var loading by remember(account, selected) { mutableStateOf(true) }
    var error by remember(account, selected) { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    melox.ui.navigation.MeloXBackHandler(enabled = detailOpen) { detailOpen = false }
    val queue by PlaybackCommands.queue.collectAsState()
    val playback by melox.player.AudioPlayer.state.collectAsState()
    LaunchedEffect(account, selected, retry) {
        songs = emptyList()
        error = null
        val date = selected
        loading = true
        try {
            dates = DailyHistoryStore.instance.listDates(account)
            if (date != null && date in dates) {
                val entry = DailyHistoryStore.instance.read(account, date)
                songs = entry?.songs.orEmpty()
                if (entry == null) error = desktopPlatformString("daily-history-unreadable")
            } else {
                detailOpen = false
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (failure: Exception) { error = failure.message ?: desktopPlatformString("daily-history-unreadable") }
        finally { loading = false }
    }
    if (detailOpen && selected != null) {
        MeloXDesktopCollectionDetail(
            kind = desktopPlatformString("daily-history"), title = selected.orEmpty(), subtitle = null,
            metadata = desktopFormat("ui.common.song_count", songs.size), description = null,
            artworkUrl = null, songs = songs, loading = loading, error = error,
            playingId = queue.songs.getOrNull(queue.index)?.id, isPlaying = playback.isPlaying,
            onBack = { detailOpen = false },
            onPlayAll = { songs.firstOrNull()?.let { PlaybackCommands.playQueue(songs, it.id) } },
            onShuffle = { songs.shuffled().let { shuffled -> shuffled.firstOrNull()?.let { PlaybackCommands.playQueue(shuffled, it.id) } } },
            onRetry = { retry++ }, onSong = { PlaybackCommands.playQueue(songs, it.id) },
            tag = "desktop-daily-history-detail")
        return
    }
    val scroll = androidx.compose.foundation.lazy.rememberLazyListState()
    LazyColumn(Modifier.fillMaxSize().background(melox.ui.theme.MeloXColors.pageBackground())
        .desktopPromotedDragScroll(scroll).testTag("desktop-daily-history"),
        state = scroll, contentPadding = PaddingValues(34.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { DesktopDialogButton("ui.common.back", onClick = onBack) }
        item {
            Text(desktopPlatformString("daily-history"), style = MaterialTheme.typography.headlineLarge)
            Text(desktopPlatformString("daily-history-retention"), Modifier.testTag("daily-history-retention"))
        }
        if (!viewer.signedIn) item {
            Text(desktopPlatformString("daily-history-sign-in"), Modifier.testTag("daily-history-sign-in"))
        }
        item {
            DesktopDailyHistoryCalendar(month, dates, selected, today = today, onMonth = {
                month = it
                selected = MeloXDailyClock.selectionForMonth(it, selected, today = today, dates = dates)
            }, onDate = { selected = it }, onToday = {
                val now = currentDate()
                month = java.time.YearMonth.from(now)
                selected = now.toString()
            })
        }
        when {
            loading -> item { CircularProgressIndicator() }
            error != null -> item {
                Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
                DesktopDialogButton("ui.common.retry", onClick = { retry++ })
            }
            dates.isEmpty() -> item { Text(desktopPlatformString("daily-history-empty"), Modifier.testTag("daily-history-empty")) }
            selected != null && selected !in dates -> item {
                Text(desktopPlatformString("daily-history-empty-day"), Modifier.testTag("daily-history-empty-day"))
            }
            dates.none { melox.dailyhistory.MeloXDailyClock.parseKey(it)?.let(java.time.YearMonth::from) == month } -> item {
                Text(desktopPlatformString("daily-history-empty-month"), Modifier.testTag("daily-history-empty-month"))
            }
            songs.isNotEmpty() -> {
                item {
                    Text(selected.orEmpty(), style = MaterialTheme.typography.titleMedium)
                    Text(desktopFormat("ui.common.song_count", songs.size))
                    TextButton(onClick = { detailOpen = true }, modifier = Modifier.testTag("daily-history-open-playlist")) {
                        Text(desktopPlatformString("daily-history-open-playlist"))
                    }
                }
                items(songs, key = { "${it.providerTrack?.id}:${it.id}" }) { song ->
                    Column(Modifier.fillMaxWidth().testTag("daily-history-preview-song:${song.id}")
                        .clickable { PlaybackCommands.playQueue(songs, song.id) }.padding(12.dp)) {
                        Text(song.name)
                        Text(listOf(song.artists, song.album).filter(String::isNotBlank).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            else -> items(dates.filter { melox.dailyhistory.MeloXDailyClock.parseKey(it)?.let(java.time.YearMonth::from) == month }, key = { it }) { date ->
                Text(date, Modifier.fillMaxWidth().testTag("daily-history-date:$date")
                    .clickable(role = androidx.compose.ui.semantics.Role.Button) { selected = date }.padding(16.dp))
            }
        }
    }
}

@Composable
private fun DesktopDailyHistoryCalendar(month: java.time.YearMonth, dates: List<String>,
    selected: String?,
    today: java.time.LocalDate,
    onMonth: (java.time.YearMonth) -> Unit, onDate: (String) -> Unit, onToday: () -> Unit) {
    val locale = melox.settings.MeloXAppLanguage.locale
    val archived = dates.toSet()
    Column(Modifier.widthIn(max = 560.dp).testTag("daily-history-calendar"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            TextButton(onClick = { onMonth(month.minusMonths(1)) }, modifier = Modifier.testTag("daily-history-previous-month")) {
                Text("‹", style = MaterialTheme.typography.titleLarge)
            }
            Text(month.format(java.time.format.DateTimeFormatter.ofPattern("LLLL yyyy", locale)), Modifier.weight(1f),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            TextButton(onClick = onToday,
                modifier = Modifier.testTag("daily-history-today")) { Text(desktopPlatformString("daily-history-today")) }
            TextButton(onClick = { onMonth(month.plusMonths(1)) }, modifier = Modifier.testTag("daily-history-next-month")) {
                Text("›", style = MaterialTheme.typography.titleLarge)
            }
        }
        Row(Modifier.fillMaxWidth()) {
            java.time.DayOfWeek.entries.forEach { day -> Text(day.getDisplayName(java.time.format.TextStyle.SHORT, locale),
                Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
        }
        melox.dailyhistory.MeloXDailyClock.monthCells(month).chunked(7).forEach { week ->
            Row(Modifier.fillMaxWidth()) {
                week.forEach { date ->
                    Box(Modifier.weight(1f).height(52.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
                        if (date != null) {
                            val key = date.toString()
                            TextButton(onClick = { onDate(key) },
                                colors = ButtonDefaults.textButtonColors(containerColor = if (selected == key)
                                    MaterialTheme.colorScheme.primaryContainer else androidx.compose.ui.graphics.Color.Transparent),
                                modifier = Modifier.testTag("daily-history-calendar-date:$key")) {
                                Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                                    Text(date.dayOfMonth.toString(), fontWeight = if (date == today) androidx.compose.ui.text.font.FontWeight.Bold else null)
                                    Text(if (key in archived) "•" else " ", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
