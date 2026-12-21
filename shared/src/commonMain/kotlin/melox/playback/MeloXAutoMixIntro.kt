package melox.playback

import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import melox.lyrics.LrcLyricsParser
import melox.lyrics.LyricBindingStore
import melox.lyrics.LyricsDocument
import melox.music.model.MusicResourceId
import melox.music.model.MusicSource
import melox.music.model.MusicTrack
import melox.music.model.ProviderTrackMetadata
import melox.provider.local.LocalMusicRepository

internal object MeloXAutoMixIntro {
    const val MaxTrimMs = 2_000L
    private const val LyricLeadMs = 250L
    private const val MaxLrcBytes = 1024 * 1024
    private val lyricExtensions = setOf("lrc", "txt", "krc", "qrc", "ttml", "lys", "lyl", "yrc")

    fun skipMs(enabled: Boolean, continuousZeroMs: Long, firstProtectedLineMs: Long?): Long {
        if (!enabled) return 0
        val beforeLyrics = firstProtectedLineMs?.coerceAtLeast(LyricLeadMs)?.minus(LyricLeadMs) ?: MaxTrimMs
        return minOf(continuousZeroMs.coerceIn(0, MaxTrimMs), beforeLyrics)
    }

    // A stable local file generation, not a title/track ID or a service rendition.
    // No URL or pathname is persisted. Missing identity cannot prove a current opening.
    fun openingStamp(location: String): String? = runCatching {
        val path = localPath(location) ?: return@runCatching null
        if (path.toRealPath() != path) return@runCatching null
        val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        val fileKey = attrs.fileKey() ?: return@runCatching null
        if (!attrs.isRegularFile || attrs.size() <= 0) return@runCatching null
        listOf(fileKey, attrs.size(), attrs.lastModifiedTime(), attrs.creationTime()).joinToString("|")
    }.getOrNull()

    /** Only look at the incoming track's own indexed, ordinary local lyric clues. When the
     * association, access, file kind or timing is unknown, protect the whole opening (0).
     * A confirmed absence of local lyrics yields null and adds no restriction to quiet PCM. */
    suspend fun firstProtectedLineMs(
        track: MusicTrack, playedUri: String, openingAnalysisStamp: String?,
        repository: LocalMusicRepository = LocalMusicRepository(),
    ): Long? = withContext(Dispatchers.IO) {
        try {
            val local = track.providerMetadata as? ProviderTrackMetadata.Local ?: return@withContext 0L
            if (track.id != MusicResourceId(MusicSource.Local, local.fileKey)) return@withContext 0L
            val record = repository.track(local.fileKey) ?: return@withContext 0L
            val audio = localPath(playedUri) ?: return@withContext 0L
            if (localPath(local.contentUri) != audio || localPath(record.contentUri) != audio ||
                !Files.isRegularFile(audio, NOFOLLOW_LINKS) || audio.toRealPath() != audio) return@withContext 0L
            if (openingAnalysisStamp == null || openingStamp(playedUri) != openingAnalysisStamp ||
                LyricBindingStore.read(track.id) != null) return@withContext 0L

            var limit: Long? = record.cachedLyrics?.let(::earliestLyric)
            if (limit == 0L) return@withContext limit
            val parent = audio.parent ?: return@withContext 0L
            val basename = audio.fileName.toString().substringBeforeLast('.')
            var names = 0
            Files.newDirectoryStream(parent) { path ->
                check(++names <= 4_096) { "Local lyric scope is too large for safe intro trim" }
                val name = path.fileName.toString()
                name.substringBeforeLast('.').equals(basename, ignoreCase = true) &&
                    name.substringAfterLast('.', "").lowercase(Locale.ROOT) in lyricExtensions
            }.use { sidecars ->
                var count = 0
                for (candidate in sidecars) {
                    // Unsupported, ambiguous, malformed or unreadable sidecars are never opened.
                    if (++count > 8 || !candidate.fileName.toString().endsWith(".lrc", ignoreCase = true) ||
                        !Files.isRegularFile(candidate, NOFOLLOW_LINKS) || candidate.toRealPath() != candidate ||
                        Files.size(candidate) > MaxLrcBytes) return@withContext 0L
                    val raw = Files.newInputStream(candidate, NOFOLLOW_LINKS).use { it.readNBytes(MaxLrcBytes + 1) }
                    if (raw.size > MaxLrcBytes) return@withContext 0L
                    val text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString().removePrefix("\uFEFF")
                    val first = earliestLyric(LrcLyricsParser.parse(text))
                    limit = minOf(limit ?: first, first)
                }
            }
            if (openingStamp(playedUri) == openingAnalysisStamp) limit else 0L
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            0L
        }
    }

    private fun earliestLyric(document: LyricsDocument): Long {
        if (document.isUnsynchronized) return 0L
        return document.lines.flatMap { line ->
            listOfNotNull(line.timeMs.takeIf { line.text.isNotBlank() }) +
                line.accompaniment.filter { it.text.isNotBlank() }.map { it.timeMs }
        }.minOrNull()?.coerceAtLeast(0L) ?: 0L
    }

    private fun localPath(value: String): Path? {
        val path = when {
            value.startsWith("file:", ignoreCase = true) -> URI(value).let { if (it.authority != null) return null else Path.of(it) }
            value.contains("://") -> return null
            else -> Path.of(value)
        }
        val native = path.toString()
        return path.takeIf { it.isAbsolute && !native.startsWith("//") && !native.startsWith("\\\\") }?.normalize()
    }
}
