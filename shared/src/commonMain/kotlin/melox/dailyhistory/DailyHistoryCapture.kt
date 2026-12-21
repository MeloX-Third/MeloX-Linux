package melox.dailyhistory

import java.time.LocalDate
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive
import melox.model.SearchSong

enum class DailyHistoryCapture { LoginRequired, AccountChanged, Empty, Saved, LocalSaveFailed }

/**
 * Hand off a successful daily list to the actual user-visible view, then file it
 * locally under the same account and the local date at hand-off. Revisiting an
 * archive never calls this capture path or the provider's recommendation API.
 */
suspend fun openAndArchiveDailyRecommendations(
    store: DailyHistoryStore,
    currentCookie: () -> String,
    canRead: (String) -> Boolean,
    fetch: suspend (String) -> List<SearchSong>,
    display: (List<SearchSong>) -> Unit,
    today: () -> LocalDate = { MeloXDailyClock.today() },
): DailyHistoryCapture {
    val cookie = currentCookie()
    if (!canRead(cookie)) return DailyHistoryCapture.LoginRequired
    val songs = fetch(cookie)
    coroutineContext.ensureActive()
    if (currentCookie() != cookie) return DailyHistoryCapture.AccountChanged
    if (songs.isEmpty()) return DailyHistoryCapture.Empty
    val date = today().toString()
    display(songs)
    return if (store.archive(DailyHistoryStore.accountKey(cookie), date, songs)) DailyHistoryCapture.Saved
    else DailyHistoryCapture.LocalSaveFailed
}
