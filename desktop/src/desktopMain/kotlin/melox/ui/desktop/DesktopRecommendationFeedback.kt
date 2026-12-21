package melox.ui.desktop

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import melox.account.NeteaseSessionStore
import melox.model.SearchSong
import melox.music.model.MusicResourceId
import melox.music.model.MusicSource
import melox.network.NeteaseMusicOperationsClient

internal enum class RecommendationFeedbackOutcome { Sent, SessionChanged, Unconfirmed }

/** A user confirmation is single-use even when the provider's reply is lost. */
internal class PendingRecommendationFeedback(
    val songTitle: String,
    private val send: suspend () -> RecommendationFeedbackOutcome,
) {
    private val consumed = AtomicBoolean()
    suspend fun submit(): RecommendationFeedbackOutcome =
        if (consumed.compareAndSet(false, true)) send() else RecommendationFeedbackOutcome.Unconfirmed
}

internal class RecommendationFeedbackGate(
    private val activeSession: () -> Long?,
    private val send: suspend (MusicResourceId, Long) -> RecommendationFeedbackOutcome,
) {
    fun isAvailable(song: SearchSong): Boolean = song.neteaseSongId != null && activeSession() != null
    fun open(song: SearchSong): PendingRecommendationFeedback? {
        val id = song.neteaseSongId ?: return null
        val session = activeSession() ?: return null
        return PendingRecommendationFeedback(song.name) {
            if (activeSession() != session) RecommendationFeedbackOutcome.SessionChanged
            else send(MusicResourceId(MusicSource.Netease, id.toString()), session)
        }
    }
}

private class FeedbackSessionChanged : IllegalStateException()

private fun currentFeedbackSession(): Long? {
    val revision = NeteaseSessionStore.revision.value
    val valid = NeteaseSessionStore.containsMusicU(NeteaseSessionStore.readCookie())
    return revision.takeIf { valid && NeteaseSessionStore.revision.value == revision }
}

private val signedInRecommendationFeedback = RecommendationFeedbackGate(::currentFeedbackSession) { track, revision ->
    if (currentFeedbackSession() != revision) RecommendationFeedbackOutcome.SessionChanged
    else {
        val authorizedCookie = NeteaseSessionStore.readCookie()
        try {
            // Bind the in-flight user decision before handing the request to the existing transport.
            val client = NeteaseMusicOperationsClient(cookieProvider = {
                if (currentFeedbackSession() != revision || NeteaseSessionStore.readCookie() != authorizedCookie) {
                    throw FeedbackSessionChanged()
                }
                authorizedCookie
            })
            client.sendRecommendationFeedback(track)
            RecommendationFeedbackOutcome.Sent
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: FeedbackSessionChanged) {
            RecommendationFeedbackOutcome.SessionChanged
        } catch (_: Exception) {
            RecommendationFeedbackOutcome.Unconfirmed
        }
    }
}

internal val LocalRecommendationFeedbackGate = staticCompositionLocalOf { signedInRecommendationFeedback }

internal data class RecommendationFeedbackCopy(
    val title: String, val description: String, val send: String, val cancel: String,
    val done: String, val sending: String, val sent: String, val sessionChanged: String, val unconfirmed: String,
)

internal fun recommendationFeedbackCopy(chinese: Boolean) = if (chinese) RecommendationFeedbackCopy(
    "减少推荐此类歌曲", "将向当前登录的网易云音乐账号发送推荐反馈。不会隐藏本机音乐、改动搜索结果或删除文件。",
    "发送反馈", "取消", "完成", "正在发送…", "推荐反馈已提交。", "账号已变化，未发送反馈。",
    "未能确认网易云收到反馈。没有自动重试。",
) else RecommendationFeedbackCopy(
    "Reduce recommendations like this", "Send feedback to your signed-in NetEase Music account. This does not hide local music, change search results, or delete files.",
    "Send feedback", "Cancel", "Done", "Sending…", "Recommendation feedback sent.", "Your account changed. No feedback was sent.",
    "We couldn't confirm receipt from NetEase. Nothing was retried automatically.",
)

@Composable
internal fun RecommendationFeedbackDialog(
    request: PendingRecommendationFeedback,
    copy: RecommendationFeedbackCopy,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var submitting by remember(request) { mutableStateOf(false) }
    var result by remember(request) { mutableStateOf<RecommendationFeedbackOutcome?>(null) }
    AlertDialog(
        modifier = Modifier.testTag("netease-feedback-confirmation"),
        onDismissRequest = { if (!submitting) onDismiss() },
        title = { Text(copy.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(request.songTitle)
                Text(copy.description)
                result?.let { outcome ->
                    Text(when (outcome) {
                        RecommendationFeedbackOutcome.Sent -> copy.sent
                        RecommendationFeedbackOutcome.SessionChanged -> copy.sessionChanged
                        RecommendationFeedbackOutcome.Unconfirmed -> copy.unconfirmed
                    }, Modifier.testTag("netease-feedback-result"))
                }
            }
        },
        confirmButton = {
            TextButton(modifier = Modifier.testTag("netease-feedback-submit"), enabled = !submitting, onClick = {
                if (result != null) onDismiss() else if (!submitting) {
                    submitting = true
                    scope.launch {
                        try { result = request.submit() } finally { submitting = false }
                    }
                }
            }) { Text(if (submitting) copy.sending else if (result == null) copy.send else copy.done) }
        },
        dismissButton = {
            if (result == null) {
                TextButton(modifier = Modifier.testTag("netease-feedback-cancel"), enabled = !submitting, onClick = onDismiss) {
                    Text(copy.cancel)
                }
            }
        },
    )
}
