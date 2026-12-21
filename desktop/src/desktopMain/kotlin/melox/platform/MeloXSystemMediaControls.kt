package melox.platform

import melox.lan.MeloXLanRuntime
import melox.music.model.MusicResourceId
import melox.music.model.MusicSource
import melox.playback.PlaybackCommands
import melox.player.AudioPlayer

internal enum class SystemMediaStatus { Playing, Paused, Stopped }

internal data class SystemMediaInput(
    val occurrence: String? = null, // App-private; never handed to an OS adapter.
    val title: String = "",
    val artists: List<String> = emptyList(),
    val album: String = "",
    val playing: Boolean = false,
    val playRequested: Boolean = false,
    val hasMedia: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val previous: Boolean = false,
    val next: Boolean = false,
)

internal data class SystemMediaTrack(val title: String, val artists: List<String>, val album: String, val durationUs: Long)

internal data class SystemMediaSnapshot(
    val revision: Long = 0L,
    val status: SystemMediaStatus = SystemMediaStatus.Stopped,
    val track: SystemMediaTrack? = null,
    val positionUs: Long = 0L,
    val canPlay: Boolean = false,
    val canPause: Boolean = false,
    val canGoPrevious: Boolean = false,
    val canGoNext: Boolean = false,
    val canSeek: Boolean = false,
    val playRequested: Boolean = false,
) {
    val trackId: String? get() = track?.let { "/org/mpris/MediaPlayer2/Track/t$revision" }
}

internal sealed interface SystemMediaCommand {
    data object Play : SystemMediaCommand
    data object Pause : SystemMediaCommand
    data object PlayPause : SystemMediaCommand
    data object Next : SystemMediaCommand
    data object Previous : SystemMediaCommand
    data object Stop : SystemMediaCommand
    data class Seek(val offsetUs: Long) : SystemMediaCommand
    data class SetPosition(val trackId: String, val positionUs: Long) : SystemMediaCommand
}

internal sealed interface SystemMediaAction {
    data object Play : SystemMediaAction
    data object Pause : SystemMediaAction
    data object Next : SystemMediaAction
    data object Previous : SystemMediaAction
    data object Stop : SystemMediaAction
    data class Seek(val positionMs: Long) : SystemMediaAction
}

/** The desktop's public projection and command validation; platform adapters need no file/stream IDs. */
internal class SystemMediaModel {
    private var occurrence: String? = null
    private var serial = 0L
    private var stopped = false
    private var resuming = false

    fun snapshot(value: SystemMediaInput): SystemMediaSnapshot {
        if (occurrence != value.occurrence) {
            occurrence = value.occurrence
            serial++
            stopped = false
            resuming = false
        }
        val retained = occurrence != null
        if (retained && value.playRequested) {
            if (stopped) {
                stopped = false
                resuming = true
            }
        }
        if (resuming && value.hasMedia) resuming = false
        val displayed = retained && !stopped && !resuming && value.hasMedia
        val duration = value.durationMs.toMediaUs()
        val position = if (displayed) value.positionMs.toMediaUs()
            .let { if (duration > 0) it.coerceAtMost(duration) else it } else 0L
        return SystemMediaSnapshot(serial,
            status = when {
                !displayed -> SystemMediaStatus.Stopped
                value.playing -> SystemMediaStatus.Playing
                else -> SystemMediaStatus.Paused
            },
            track = if (displayed) SystemMediaTrack(value.title.systemText(),
                value.artists.take(12).map(String::systemText).filter(String::isNotBlank), value.album.systemText(), duration) else null,
            positionUs = position,
            canPlay = retained,
            canPause = retained && displayed,
            canGoPrevious = retained && value.previous,
            canGoNext = retained && value.next,
            canSeek = displayed && duration > 0L,
            playRequested = retained && value.playRequested)
    }

    fun stop(snapshot: SystemMediaSnapshot) {
        if (snapshot.revision == serial && occurrence != null) {
            stopped = true
            resuming = false
        }
    }
}

internal fun SystemMediaSnapshot.actionFor(revisionHint: Long, command: SystemMediaCommand): SystemMediaAction? {
    if (revision != revisionHint) return null
    return when (command) {
        SystemMediaCommand.Play -> SystemMediaAction.Play.takeIf { canPlay && !playRequested }
        SystemMediaCommand.Pause -> SystemMediaAction.Pause.takeIf { playRequested }
        SystemMediaCommand.PlayPause -> if (playRequested) SystemMediaAction.Pause else SystemMediaAction.Play.takeIf { canPlay }
        SystemMediaCommand.Next -> SystemMediaAction.Next.takeIf { canGoNext }
        SystemMediaCommand.Previous -> SystemMediaAction.Previous.takeIf { canGoPrevious }
        SystemMediaCommand.Stop -> SystemMediaAction.Stop.takeIf { canPlay && (track != null || playRequested) }
        is SystemMediaCommand.Seek -> track?.takeIf { canSeek }?.let {
            // Constrain before adding so maliciously large or negative OS values cannot overflow.
            val safe = command.offsetUs.coerceIn(-positionUs, it.durationUs - positionUs)
            SystemMediaAction.Seek((positionUs + safe) / 1_000L)
        }
        is SystemMediaCommand.SetPosition -> track?.takeIf {
            canSeek && trackId == command.trackId && command.positionUs in 0L..it.durationUs
        }?.let { SystemMediaAction.Seek(command.positionUs / 1_000L) }
    }
}

private fun Long.toMediaUs(): Long = coerceIn(0L, Long.MAX_VALUE / 1_000L) * 1_000L

private fun String.systemText(): String = take(512).map { if (it.isISOControl()) ' ' else it }.joinToString("").trim()

/** The real common controller adapter, called only on the Compose main dispatcher. */
internal class MeloXSystemMediaControls {
    private val model = SystemMediaModel()

    fun snapshot(): SystemMediaSnapshot {
        val player = PlaybackCommands.playerController()
        if (player == null || MeloXLanRuntime.isGuest) return model.snapshot(SystemMediaInput())
        val queue = PlaybackCommands.queue.value
        val index = player.currentMediaItemIndex
        val song = queue.songs.getOrNull(index)
        val occurrence = queue.entryIds.getOrNull(index)
        // Queue publication and decoder replacement are separate. Don't export the
        // outgoing decoder's title or clock as though it belongs to the new entry.
        if (song == null || occurrence == null || queue.index != index) return model.snapshot(SystemMediaInput())
        val selected = AudioPlayer.currentTrack.value
        val expected = song.providerTrack?.id ?: MusicResourceId(MusicSource.Netease, song.id.toString())
        val ownsMedia = selected?.id == expected
        val wrap = player.repeatMode.value == PlaybackCommands.REPEAT_ALL && queue.songs.size > 1
        val audio = AudioPlayer.state.value
        return model.snapshot(SystemMediaInput(occurrence, song.name,
            song.providerTrack?.artists?.map { it.name } ?: listOf(song.artists), song.album,
            playing = ownsMedia && audio.isPlaying, playRequested = player.playWhenReady,
            hasMedia = ownsMedia, positionMs = if (ownsMedia) AudioPlayer.positionMs.value else 0L,
            durationMs = if (ownsMedia) AudioPlayer.durationMs.value.takeIf { it > 0L } ?: song.durationMs else 0L,
            previous = index > 0 || wrap, next = index < queue.songs.lastIndex || wrap))
    }

    fun execute(revision: Long, command: SystemMediaCommand): SystemMediaAction? {
        val before = snapshot()
        val action = before.actionFor(revision, command) ?: return null
        val player = PlaybackCommands.playerController() ?: return null
        when (action) {
            SystemMediaAction.Play -> player.play()
            SystemMediaAction.Pause -> player.pause()
            SystemMediaAction.Next -> player.next()
            SystemMediaAction.Previous -> player.previous()
            SystemMediaAction.Stop -> { player.stop(); model.stop(before) }
            is SystemMediaAction.Seek -> player.seekTo(action.positionMs)
        }
        return action
    }
}
