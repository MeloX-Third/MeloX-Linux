package melox.playback

import melox.audio.MusicQuality
import melox.audio.MusicQualityPreferences
import melox.audio.MusicQualityRuntime
import melox.music.model.AudioQualityTier
import melox.music.model.MusicResourceId
import melox.music.model.MusicSource
import melox.music.model.MusicTrack
import melox.music.model.ProviderTrackMetadata
import melox.model.SearchSong
import melox.library.PlaylistTrackOccurrence
import java.util.UUID

/** Queue entry point for QQ/Kugou and future mixed-provider results. */
object ProviderPlaybackCommands {
    fun playQueue(
        tracks: List<MusicTrack>,
        selectedTrackId: MusicResourceId,
        startPositionMs: Long = 0L,
        onFailure: ((Throwable) -> Unit)? = null,
    ) = playDesktopQueue(tracks, selectedTrackId, startPositionMs, null, onFailure)

    fun playQueue(
        tracks: List<MusicTrack>,
        selectedTrackId: MusicResourceId,
        startPositionMs: Long = 0L,
        selectedQueueIndex: Int,
        onFailure: ((Throwable) -> Unit)? = null,
    ) = playDesktopQueue(tracks, selectedTrackId, startPositionMs, selectedQueueIndex, onFailure)

    internal fun playIndexedLocalQueue(
        tracks: List<MusicTrack>, selectedQueueIndex: Int, occurrences: List<PlaylistTrackOccurrence?>,
    ) {
        val selectedTrack = tracks.getOrNull(selectedQueueIndex) ?: return
        playDesktopQueue(tracks, selectedTrack.id, 0L, selectedQueueIndex, null, occurrences)
    }

    private fun playDesktopQueue(
        tracks: List<MusicTrack>,
        selectedTrackId: MusicResourceId,
        startPositionMs: Long,
        selectedQueueIndex: Int?,
        onFailure: ((Throwable) -> Unit)?,
        playlistOccurrences: List<PlaylistTrackOccurrence?> = emptyList(),
    ) {
        if (tracks.isEmpty()) return
        ProviderPlaybackRuntime.initialize()
        val neteaseQuality = MusicQualityPreferences.read()
        MusicQualityRuntime.selected = neteaseQuality
        val qualityTier = neteaseQuality.toCommonTier()
        val startIndex = resolveDesktopQueueIndex(tracks, selectedQueueIndex) { it.id == selectedTrackId }
        val items = tracks.mapIndexed { index, track ->
            track.toMediaItem(
                neteaseQuality = neteaseQuality,
                qualityTier = qualityTier,
                originalIndex = index,
            )
        }
        val player = (PlaybackCommands.activeController) as? MeloXDesktopPlayer ?: run {
            val newPlayer = MeloXDesktopPlayer()
            PlaybackCommands.adoptController(newPlayer)
            newPlayer
        }
        player.onFailure = onFailure
        player.setMediaItems(
            tracks.map { track -> melox.music.provider.MeloXLegacyUiBridge.track(track) },
            startIndex, startPositionMs, emptyList(), emptyList(), playlistOccurrences,
        )
        player.prepare()
        player.play()
        PlaybackCommands.publishQueue(player)
    }

    internal fun mediaItemFor(
        track: MusicTrack,
        neteaseQuality: MusicQuality = MusicQuality.Standard,
        qualityTier: AudioQualityTier = neteaseQuality.toCommonTier(),
        queueOrigin: String = PlaybackCommands.QUEUE_ORIGIN_BASE,
        originalIndex: Int = PlaybackCommands.QUEUE_ORIGINAL_INDEX_UNSET,
    ): Any = track.toMediaItem(neteaseQuality, qualityTier, queueOrigin, originalIndex)

    private fun MusicTrack.toMediaItem(
        neteaseQuality: MusicQuality,
        qualityTier: AudioQualityTier,
        queueOrigin: String = PlaybackCommands.QUEUE_ORIGIN_BASE,
        originalIndex: Int,
    ): Any = this
}

internal fun MusicQuality.toCommonTier(): AudioQualityTier = when (this) {
    MusicQuality.Standard -> AudioQualityTier.Standard
    MusicQuality.High -> AudioQualityTier.High
    MusicQuality.Lossless -> AudioQualityTier.Lossless
    MusicQuality.HiResolution -> AudioQualityTier.HiResolution
    MusicQuality.HighDefinitionSurround,
    MusicQuality.ImmersiveSurround,
    MusicQuality.Dolby -> AudioQualityTier.Immersive
    MusicQuality.UltraClearMaster -> AudioQualityTier.Master
}

internal fun normalizedQueueDurationMs(durationMs: Long?): Long = durationMs?.coerceAtLeast(0L) ?: 0L
