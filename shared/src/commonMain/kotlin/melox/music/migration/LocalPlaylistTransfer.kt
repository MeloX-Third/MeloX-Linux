package melox.music.migration

import java.text.Normalizer
import java.util.Locale
import java.util.UUID

/** A plan contains all source occurrences, including unmatched and repeated rows. No remote writes. */
data class TransferTrack(val key: String, val title: String, val artist: String, val durationMs: Long?)
data class TransferRow(val original: TransferTrack, val local: TransferTrack?)
data class LocalTransferPlan(val operationId: String, val name: String, val rows: List<TransferRow>) {
    val matched: Int get() = rows.count { it.local != null }
}

object LocalPlaylistTransfer {
    private val separators = Regex("[\\p{P}\\p{Z}\\s]+")
    private fun text(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).replace(separators, "")
    private fun group(t: TransferTrack) = text(t.title) to text(t.artist)
    private fun duration(t: TransferTrack) = t.durationMs?.takeIf { it > 0 }

    fun preview(name: String, source: List<TransferTrack>, local: List<TransferTrack>,
                checkActive: () -> Unit = {}): LocalTransferPlan {
        require(name.isNotBlank())
        val index = local.groupBy { checkActive(); group(it) }
        val rows = source.map { original ->
            checkActive()
            val key = group(original)
            val found = if (key.first.isEmpty() || key.second.isEmpty()) emptyList()
                else index[key].orEmpty().distinctBy { it.key }
            val duration = duration(original)
            val ranked = found.mapNotNull { option ->
                val other = duration(option)
                val delta = if (duration != null && other != null) kotlin.math.abs(duration - other) else null
                if (delta != null && delta > 3_000L) null else option to (delta ?: Long.MAX_VALUE)
            }
            val closest = ranked.minOfOrNull { it.second }
            TransferRow(original, ranked.singleOrNull { it.second == closest }?.first)
        }
        return LocalTransferPlan(UUID.randomUUID().toString(), name.trim(), rows)
    }

    /** Recheck the reviewed matches; never replace a missing item with an unreviewed candidate. */
    fun confirmedKeys(plan: LocalTransferPlan, current: List<TransferTrack>): List<String> {
        val indexed = current.associateBy { it.key }
        val matches = plan.rows.mapNotNull { it.local }
        require(matches.isNotEmpty()) { "没有可导入的曲目" }
        check(matches.all { indexed[it.key] == it }) { "本地曲库已变化，请重新预览" }
        return matches.map { it.key }
    }
}
