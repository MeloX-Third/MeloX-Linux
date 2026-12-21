package melox.ui.desktop

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import melox.account.NeteaseSessionStore
import melox.dailyhistory.DailyHistoryCapture
import melox.dailyhistory.DailyHistoryStore
import melox.dailyhistory.MeloXDailyClock
import melox.dailyhistory.openAndArchiveDailyRecommendations
import melox.model.SearchSong
import melox.playback.PlaybackCommands
import melox.ui.player.LocalMeloXWindowForeground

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
    val generation = NeteaseSessionStore.revision.collectAsState().value
    val viewer = LocalDailyHistoryAccount.current ?: remember(generation) {
        // Resolve the account and its epoch from the same committed session revision.
        val cookie = NeteaseSessionStore.readCookie()
        DesktopDailyHistoryAccount(DailyHistoryStore.accountKey(cookie), cookie.isNotBlank())
    }
    val currentDate = LocalDailyHistoryDate.current
    var today by remember { mutableStateOf(currentDate()) }
    val account = viewer.key
    var dates by remember(account, generation) { mutableStateOf<List<String>>(emptyList()) }
    var selected by remember(account) { mutableStateOf<String?>(today.toString()) }
    var detailOpen by remember(account) { mutableStateOf(false) }
    var month by remember(account) { mutableStateOf(java.time.YearMonth.from(today)) }
    var songs by remember(account, generation, selected) { mutableStateOf<List<SearchSong>>(emptyList()) }
    var loading by remember(account, generation, selected) { mutableStateOf(true) }
    var reading by remember(account, generation, selected) { mutableStateOf(true) }
    var error by remember(account, generation, selected) { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }

    fun refreshArchive() {
        today = currentDate()
        refresh++
    }

    // Main already combines focus, visibility and minimization. Losing focus
    // never schedules a read; regaining it refreshes only this visible archive.
    val foreground = LocalMeloXWindowForeground.current
    var wasForeground by remember { mutableStateOf(foreground) }
    LaunchedEffect(foreground) {
        if (foreground && !wasForeground) refreshArchive()
        wasForeground = foreground
    }

    melox.ui.navigation.MeloXBackHandler(enabled = detailOpen) { detailOpen = false }
    val queue by PlaybackCommands.queue.collectAsState()
    val playback by melox.player.AudioPlayer.state.collectAsState()
    val requestedDate = selected
    LaunchedEffect(account, generation, requestedDate, refresh) {
        val expectedGeneration = generation
        val date = requestedDate
        val store = DailyHistoryStore.instance
        reading = true
        error = null
        try {
            val latestDates = store.listDates(account)
            val hasDate = date != null && date in latestDates
            val entry = if (hasDate) store.read(account, date) else null
            coroutineContext.ensureActive()
            if (NeteaseSessionStore.revision.value != expectedGeneration) return@LaunchedEffect
            dates = latestDates
            songs = entry?.songs.orEmpty()
            if (hasDate && entry == null) error = desktopPlatformString("daily-history-unreadable")
            // A missing archive is an empty local result, not a navigation event.
            // Keep both calendar/selection and any open detail on this account.
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            coroutineContext.ensureActive()
            if (NeteaseSessionStore.revision.value == expectedGeneration) {
                error = desktopPlatformString("daily-history-unreadable")
            }
        } finally {
            if (coroutineContext.isActive && NeteaseSessionStore.revision.value == expectedGeneration) {
                loading = false
                reading = false
            }
        }
    }
    if (detailOpen && selected != null) {
        CompositionLocalProvider(
            LocalDesktopCollectionIndexedSong provides { song, index ->
                PlaybackCommands.playQueue(songs, song.id, selectedQueueIndex = index)
            },
        ) {
            MeloXDesktopCollectionDetail(
                kind = desktopPlatformString("daily-history"), title = selected.orEmpty(), subtitle = null,
                metadata = desktopFormat("ui.common.song_count", songs.size), description = null,
                artworkUrl = null, songs = songs, loading = loading, error = error,
                playingId = queue.songs.getOrNull(queue.index)?.id, isPlaying = playback.isPlaying,
                onBack = { detailOpen = false },
                onPlayAll = { songs.firstOrNull()?.let { PlaybackCommands.playQueue(songs, it.id) } },
                onShuffle = { songs.shuffled().let { shuffled -> shuffled.firstOrNull()?.let { PlaybackCommands.playQueue(shuffled, it.id) } } },
                onRetry = ::refreshArchive, onSong = { PlaybackCommands.playQueue(songs, it.id) },
                tag = "desktop-daily-history-detail")
        }
        return
    }
    val scroll = androidx.compose.foundation.lazy.rememberLazyListState()
    LazyColumn(Modifier.fillMaxSize().background(melox.ui.theme.MeloXColors.pageBackground())
        .desktopPromotedDragScroll(scroll).testTag("desktop-daily-history"),
        state = scroll, contentPadding = PaddingValues(34.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DesktopDialogButton("ui.common.back", onClick = onBack)
                DesktopDialogButton("ui.common.refresh", enabled = !reading, tag = "daily-history-refresh", onClick = ::refreshArchive)
            }
        }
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
                today = now
                month = java.time.YearMonth.from(now)
                selected = now.toString()
            })
        }
        when {
            loading -> item { CircularProgressIndicator() }
            error != null -> item {
                Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
                DesktopDialogButton("ui.common.retry", onClick = ::refreshArchive)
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
                itemsIndexed(songs, key = { index, song -> "daily-history-preview:${song.id}:$index" }) { index, song ->
                    Column(Modifier.fillMaxWidth().testTag("daily-history-preview-song:${song.id}")
                        .clickable { PlaybackCommands.playQueue(songs, song.id, selectedQueueIndex = index) }.padding(12.dp)) {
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
