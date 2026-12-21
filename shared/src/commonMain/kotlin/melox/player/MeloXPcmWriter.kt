package melox.player

import java.io.IOException
import javax.sound.sampled.SourceDataLine
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import melox.platform.logDebug

/** Cap the amount of already gained PCM the app hands to a mixer that rounds up its buffer.
 * Do not flush queued music or depend on the optional MASTER_GAIN control. */
internal class MeloXPcmQueueBudget(
    private val nanoTime: () -> Long = System::nanoTime,
) {
    private var blockedSince: Long? = null
    private var observeQueue = true

    fun onPause() { blockedSince = null }

    fun allowance(remaining: Int, capacity: Int, available: Int): Int {
        val target = MeloXPcmOutput.BufferBytes
        if (!observeQueue || capacity <= target || available !in 0..capacity) {
            blockedSince = null
            return remaining
        }
        val room = (target - (capacity - available)).coerceAtLeast(0)
        val aligned = minOf(room, remaining) / AudioPlayer.PCM_BYTES_PER_FRAME * AudioPlayer.PCM_BYTES_PER_FRAME
        if (aligned > 0) {
            blockedSince = null
            return aligned
        }
        val now = nanoTime()
        val start = blockedSince ?: now.also { blockedSince = it }
        // Some mixers do not update available() as they drain. Keep the existing
        // blocking write in that case instead of indefinitely starving playback.
        if (now - start >= 300_000_000L) {
            observeQueue = false
            return remaining
        }
        return 0
    }
}

/** Preserve already-processed PCM across Java Sound's legal stop/short-write returns. */
internal suspend fun writePcmBlock(
    line: SourceDataLine, bytes: ByteArray, count: Int,
    isCurrent: () -> Boolean, isPaused: () -> Boolean, pauseVersion: () -> Long,
    startIfPlaying: () -> Boolean, queueBudget: MeloXPcmQueueBudget = MeloXPcmQueueBudget(),
    onAccepted: (Int) -> Unit,
): Int {
    var offset = 0
    while (offset < count && isCurrent()) {
        currentCoroutineContext().ensureActive()
        val version = pauseVersion()
        if (isPaused()) { queueBudget.onPause(); delay(10); continue }
        val canWrite = try { startIfPlaying() }
        catch (error: Exception) { throw AudioPlaybackFailure(AudioFailureKind.Output, error) }
        if (!canWrite) { delay(10); continue }
        if (!isCurrent()) break
        if (isPaused()) continue
        val remaining = count - offset
        val capacity = runCatching { line.bufferSize }.getOrDefault(0)
        val available = if (capacity > MeloXPcmOutput.BufferBytes) runCatching { line.available() }.getOrDefault(-1) else -1
        val requested = queueBudget.allowance(remaining, capacity, available)
        if (requested == 0) { delay(4); continue }
        val accepted = try { line.write(bytes, offset, requested) }
        catch (error: Exception) { throw AudioPlaybackFailure(AudioFailureKind.Output, error) }
        if (accepted == 0 && isCurrent() && line.isOpen && (isPaused() || pauseVersion() != version)) {
            // pause may already have been followed by resume before write returns.
            // Retain the offset and do not run EQ/volume processing a second time.
            logDebug("AudioPlayer", "PCM write interrupted by pause: offset=$offset remaining=$remaining paused=${isPaused()} pauseVersion=$version->${pauseVersion()}")
            continue
        }
        if (!isCurrent()) break
        if (accepted <= 0 || accepted > requested || accepted % AudioPlayer.PCM_BYTES_PER_FRAME != 0) {
            val details = "accepted=$accepted requested=$requested offset=$offset open=${line.isOpen} running=${line.isRunning} " +
                "paused=${isPaused()} pauseVersion=$version->${pauseVersion()} framePosition=${runCatching { line.longFramePosition }.getOrNull()} " +
                "buffer=${runCatching { line.bufferSize }.getOrNull()} available=${runCatching { line.available() }.getOrNull()}"
            throw AudioPlaybackFailure(AudioFailureKind.Output, IOException("Audio output stopped accepting aligned PCM frames ($details)"))
        }
        melox.lan.LanPcmTap.accepted(bytes, offset, accepted)
        onAccepted(accepted)
        offset += accepted
    }
    return offset
}
