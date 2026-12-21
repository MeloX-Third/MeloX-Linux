package melox.download

import java.util.Locale

/** Counts the bytes written into this attempt's private staging file, not billed network traffic. */
class ProviderDownloadProgress internal constructor(
    val receivedBytes: Long,
    val totalBytes: Long?,
    val bytesPerSecond: Long,
) {
    val percent: Int?
        get() = totalBytes?.let { (receivedBytes.toDouble() * 100 / it).toInt().coerceIn(0, 100) }

    /** Unknown-size responses still show honest bytes and rate without a percentage. */
    fun detail(pending: String): String = buildList {
        percent?.let { add("$it%") }
        if (totalBytes != null) add("${byteLabel(receivedBytes)} / ${byteLabel(totalBytes)}")
        else if (receivedBytes > 0) add(byteLabel(receivedBytes))
        if (bytesPerSecond > 0) add("${byteLabel(bytesPerSecond)}/s")
        if (isEmpty()) add(pending)
    }.joinToString(" · ")

    private fun byteLabel(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024))
        bytes >= 1024L -> String.format(Locale.ROOT, "%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }
}

/** At most four rate samples per second after the first visible written chunk. */
internal class ProviderDownloadProgressSampler(expectedBytes: Long, private var time: Long) {
    private var total = expectedBytes.takeIf { it > 0 }
    private var reportedBytes = 0L
    internal fun initial() = ProviderDownloadProgress(0, total, 0)

    internal fun wrote(count: Long, now: Long): ProviderDownloadProgress? {
        val elapsed = now - time
        if (count <= reportedBytes) return null
        // The body may disprove its declared length. Withdraw that basis immediately, even
        // during a throttled interval; the store's original size check still rejects the file.
        val exceededDeclaredTotal = total?.let { count > it } == true
        if (exceededDeclaredTotal) total = null
        if (!exceededDeclaredTotal && reportedBytes != 0L && elapsed < 250_000_000L) return null
        val rate = if (elapsed >= 250_000_000L)
            ((count - reportedBytes) * 1_000_000_000.0 / elapsed).toLong()
        else 0
        time = now
        reportedBytes = count
        return ProviderDownloadProgress(count, total, rate)
    }
}
