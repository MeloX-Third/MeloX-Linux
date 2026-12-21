package melox.download

import java.io.File
import java.io.IOException
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.Call

/** Copies an already-authorized native audio response; does not resolve URLs or request resumed ranges. */
internal object NativeAudioDownload {
    @OptIn(InternalCoroutinesApi::class)
    suspend fun transfer(
        call: Call,
        staging: File,
        limitBytes: Long = AudioDownloadLimit.MAX_BYTES,
        publish: suspend (received: Long, expected: Long?, bytesPerSecond: Long) -> Unit = { _, _, _ -> },
    ): Long {
        require(limitBytes in 1..AudioDownloadLimit.MAX_BYTES)
        val owner = currentCoroutineContext()
        val cancellation = requireNotNull(owner[Job]).invokeOnCompletion(onCancelling = true, invokeImmediately = true) { cause ->
            if (cause != null) call.cancel()
        }
        try {
            owner.ensureActive()
            return call.execute().use { response ->
                if (!response.isSuccessful) throw IOException("下载失败：HTTP ${response.code}")
                if (response.code == 206 || response.header("Content-Range") != null)
                    throw IOException("下载未完整：服务返回了部分音频")
                val body = response.body
                val expected = body.contentLength().takeIf { it >= 0L }
                if (expected != null && expected > limitBytes) throw IOException("下载文件超过大小限制")
                val started = System.nanoTime()
                var received = 0L
                var lastPublished = 0L
                var lastPublishedAt = started
                fun speed(now: Long) = received * 1_000L / ((now - started) / 1_000_000L).coerceAtLeast(1L)
                publish(0L, expected, 0L)
                staging.outputStream().buffered().use { out ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE * 4)
                        while (true) {
                            owner.ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (count == 0) continue
                            received += count
                            if (received > limitBytes) throw IOException("下载文件超过大小限制")
                            if (expected != null && received > expected) throw IOException("下载未完整：长度不一致")
                            out.write(buffer, 0, count)
                            val now = System.nanoTime()
                            if (received - lastPublished >= 64L * 1024L || now - lastPublishedAt >= 120_000_000L) {
                                publish(received, expected, speed(now))
                                lastPublished = received
                                lastPublishedAt = now
                            }
                        }
                    }
                }
                owner.ensureActive()
                if (received <= 0L) throw IOException("下载得到空文件")
                if (expected != null && received != expected) throw IOException("下载未完整：长度不一致")
                publish(received, expected ?: received, speed(System.nanoTime()))
                received
            }
        } catch (failure: IOException) {
            owner.ensureActive() // OkHttp cancellation can arrive as IOException; never publish it as a failure.
            throw failure
        } finally {
            cancellation.dispose()
        }
    }
}
