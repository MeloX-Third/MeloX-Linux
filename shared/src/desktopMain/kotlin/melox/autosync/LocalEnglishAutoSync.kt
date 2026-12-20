package melox.autosync

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.BufferedInputStream
import java.net.URI
import java.nio.FloatBuffer
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Locale
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import melox.lyrics.LyricQuality
import melox.lyrics.LyricSource
import melox.lyrics.LyricSyllable
import melox.lyrics.LyricTimingKind
import melox.lyrics.LyricsDocument
import melox.music.model.MusicSource
import melox.music.model.MusicTrack
import melox.music.model.ProviderTrackMetadata
import melox.provider.local.LocalMusicRepository
import melox.provider.local.LocalTrackRecord
import melox.provider.local.localDiskStamp
import org.json.JSONObject

/** Beta.4 English, the exact Android/Windows file contract; no model, URL, or private state is bundled. */
object LocalEnglishAutoSync {
    private const val MODEL = "en-wav2vec2-base-960h-int8.onnx"
    private const val VOCAB = "en-vocab.json"
    private const val MODEL_BYTES = 122_373_796
    private const val VOCAB_BYTES = 291
    private const val MODEL_SHA = "1c8213118da7f555e4b68c0e08e85a4c471ea2a3e0fdf5620d27412800babd3f"
    private const val VOCAB_SHA = "19727f8944fe6459fc3f240ae2c198395b740f6a029bd23e06656266b83bcf64"
    private const val MAX_AUDIO_SAMPLES = 16_000 * 360

    class ApprovedPack internal constructor(internal val directory: Path)
    enum class Failure { Unsupported, ModelUnavailable, NoReliableTiming }
    data class Result(val document: LyricsDocument? = null, val failure: Failure? = null)
    private val selected = MutableStateFlow<ApprovedPack?>(null)
    val approvedPack = selected.asStateFlow()
    private val worker = Mutex()

    suspend fun verifySelectedFolder(directory: Path): ApprovedPack? = withContext(Dispatchers.IO) {
        recoverFailure {
            val folder = directory.toAbsolutePath().normalize()
            check(Files.isDirectory(folder, NOFOLLOW_LINKS) && folder == folder.toRealPath())
            val context = currentCoroutineContext()
            check(verify(folder, MODEL, MODEL_BYTES, MODEL_SHA) { context.ensureActive() })
            check(verify(folder, VOCAB, VOCAB_BYTES, VOCAB_SHA) { context.ensureActive() })
            ApprovedPack(folder)
        }
    }

    /** Session-only opt-in; the Settings handler is the only normal caller that can enable it. */
    fun approve(pack: ApprovedPack?) { selected.value = pack }

    fun eligible(track: MusicTrack, document: LyricsDocument): Boolean {
        val uri = (track.providerMetadata as? ProviderTrackMetadata.Local)?.contentUri ?: return false
        return track.id.source == MusicSource.Local &&
            uri.startsWith("file:") && uri.endsWith(".wav", ignoreCase = true) &&
            document.source == LyricSource.Local && document.lines.size in 1..200 &&
            document.lines.all { it.timeMs in 0..360_000 } &&
            document.lines.zipWithNext().all { (a, b) -> a.timeMs <= b.timeMs } &&
            document.lines.any { it.timingKind == LyricTimingKind.LineSynchronized && it.syllables.isEmpty() &&
                LocalCtcWords.eligible(it.text) }
    }

    suspend fun align(track: MusicTrack, base: LyricsDocument, pack: ApprovedPack): Result = withContext(Dispatchers.IO) {
        worker.withLock {
            val context = currentCoroutineContext()
            fun current() { context.ensureActive(); if (selected.value !== pack) throw kotlinx.coroutines.CancellationException() }
            current()
            if (!eligible(track, base)) return@withLock Result(failure = Failure.Unsupported)
            val metadata = track.providerMetadata as ProviderTrackMetadata.Local
            val repository = LocalMusicRepository()
            val indexed = repository.track(metadata.fileKey)?.takeIf {
                it.fileKey == track.id.value && it.contentUri == metadata.contentUri
            } ?: return@withLock Result(failure = Failure.Unsupported)
            val media = recoverFailure { readIndexedWave(indexed, ::current) } ?: return@withLock Result(failure = Failure.Unsupported)
            current()
            // ORT loads verified, exact bytes rather than resolving an arbitrary model path/external resources.
            val inputs = recoverFailure {
                val weights = load(pack.directory, MODEL, MODEL_BYTES, MODEL_SHA, ::current)
                current()
                val vocabulary = LocalCtcWords.vocabulary(load(pack.directory, VOCAB, VOCAB_BYTES, VOCAB_SHA, ::current))
                weights to vocabulary
            } ?: return@withLock Result(failure = Failure.ModelUnavailable)
            current()
            val result = try {
                OrtSession.SessionOptions().use { options ->
                    options.setIntraOpNumThreads(1)
                    options.setInterOpNumThreads(1)
                    val runtime = OrtEnvironment.getEnvironment()
                    runtime.createSession(inputs.first, options).use { session ->
                        require(session.inputNames == setOf("input_values") && "logits" in session.outputNames)
                        LocalCtcWords.alignDocument(base, media.samples.size * 1000L / 16_000, inputs.second) { start, end, targets ->
                            current()
                            val from = (start * 16).toInt()
                            val to = (end * 16).toInt().coerceAtMost(media.samples.size)
                            if (to - from < 400) return@alignDocument null
                            val pcm = FloatArray(to - from) { media.samples[from + it] / 32768f }
                            if (pcm.none { kotlin.math.abs(it) >= .001f }) return@alignDocument null
                            OnnxTensor.createTensor(runtime, FloatBuffer.wrap(pcm), longArrayOf(1, pcm.size.toLong())).use { audio ->
                                session.run(mapOf("input_values" to audio)).use scoresResult@{ scores ->
                                    val logits = (scores.get("logits").orElse(null) as? OnnxTensor) ?: return@scoresResult null
                                    val shape = logits.info.shape
                                    require(shape.size == 3 && shape[0] == 1L && shape[1] in 1..620 && shape[2] == 32L)
                                    val frames = shape[1].toInt()
                                    val buffer = logits.floatBuffer
                                    require(buffer.remaining() == frames * 32)
                                    val rows = Array(frames) {
                                        CtcForcedAligner.logSoftmax(FloatArray(32).also { row -> buffer.get(row) })
                                    }
                                    if (rows.any { row -> row.any { !it.isFinite() } }) null else CtcForcedAligner.align(rows, targets)
                                }
                            }
                        }
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { return@withLock Result(failure = Failure.ModelUnavailable) }
            catch (_: LinkageError) { return@withLock Result(failure = Failure.ModelUnavailable) }
            current()
            // Index refresh, removal, or file replacement must not publish a result for the old recording.
            if (repository.track(indexed.fileKey) != indexed ||
                !recoverFailure { media.path == media.path.toRealPath() && localDiskStamp(media.path) == media.stamp }.orFalse()
            ) return@withLock Result(failure = Failure.Unsupported)
            if (result == null) Result(failure = Failure.NoReliableTiming) else Result(document = result)
        }
    }

    internal data class Wave(val path: Path, val stamp: melox.provider.local.LocalDiskStamp, val samples: ShortArray)
    internal fun readIndexedWave(record: LocalTrackRecord, current: () -> Unit): Wave {
        val uri = URI(record.contentUri)
        require(uri.scheme == "file" && uri.rawAuthority == null)
        val path = Path.of(uri).toAbsolutePath().normalize()
        require(path == path.toRealPath() && path.fileName.toString().endsWith(".wav", ignoreCase = true))
        val stamp = localDiskStamp(path)
        require(stamp.size in 44..(MAX_AUDIO_SAMPLES * 2L + 4096) &&
            stamp.size == record.sizeBytes && stamp.modifiedMs == record.lastModifiedMs &&
            (record.fileModifiedStamp == null || record.fileModifiedStamp == stamp.modifiedStamp) &&
            (record.fileObjectKey == null || record.fileObjectKey == stamp.objectKey))
        val samples = Files.newInputStream(path, NOFOLLOW_LINKS).use { bytes ->
            val buffer = BufferedInputStream(bytes)
            buffer.mark(12)
            val magic = buffer.readNBytes(12)
            require(magic.size == 12 && magic.decodeToString(0, 4) == "RIFF" && magic.decodeToString(8, 12) == "WAVE")
            buffer.reset()
            AudioSystem.getAudioInputStream(buffer).use { pcm ->
                val format = pcm.format
                require(format.encoding == AudioFormat.Encoding.PCM_SIGNED && !format.isBigEndian &&
                    format.sampleRate == 16_000f && format.sampleSizeInBits == 16 &&
                    format.channels == 1 && format.frameSize == 2)
                require(pcm.frameLength in 400..MAX_AUDIO_SAMPLES.toLong())
                val output = ShortArray(pcm.frameLength.toInt())
                val chunk = ByteArray(8192)
                var at = 0
                while (at < output.size) {
                    current()
                    val count = minOf(chunk.size, (output.size - at) * 2)
                    var filled = 0
                    while (filled < count) {
                        val next = pcm.read(chunk, filled, count - filled)
                        require(next > 0 && next % 2 == 0)
                        filled += next
                    }
                    for (i in 0 until count step 2) {
                        output[at++] = (((chunk[i + 1].toInt() and 255) shl 8) or (chunk[i].toInt() and 255)).toShort()
                    }
                }
                output
            }
        }
        require(path == path.toRealPath() && localDiskStamp(path) == stamp)
        return Wave(path, stamp, samples)
    }

    private fun file(directory: Path, name: String, bytes: Int): Path {
        check(directory == directory.toRealPath())
        val path = directory.resolve(name)
        check(Files.isRegularFile(path, NOFOLLOW_LINKS) && path == path.toRealPath() && Files.size(path) == bytes.toLong())
        return path
    }

    private fun verify(directory: Path, name: String, bytes: Int, expected: String, current: () -> Unit): Boolean {
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(65_536)
        var count = 0L
        Files.newInputStream(file(directory, name, bytes), NOFOLLOW_LINKS).use { input ->
            while (count <= bytes) {
                current()
                val n = input.read(buffer)
                if (n < 0) break
                count += n
                hash.update(buffer, 0, n)
            }
        }
        return count == bytes.toLong() && hash.digest().hex() == expected
    }

    private fun load(directory: Path, name: String, size: Int, expected: String, current: () -> Unit): ByteArray =
        Files.newInputStream(file(directory, name, size), NOFOLLOW_LINKS).use { stream ->
            val data = ByteArray(size)
            val hash = MessageDigest.getInstance("SHA-256")
            var offset = 0
            while (offset < size) {
                current()
                val count = stream.read(data, offset, minOf(65_536, size - offset))
                require(count > 0)
                hash.update(data, offset, count)
                offset += count
            }
            require(stream.read() == -1 && hash.digest().hex() == expected)
            data
        }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun Boolean?.orFalse() = this == true
    private inline fun <T> recoverFailure(block: () -> T): T? = try { block() }
    catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
    catch (_: Exception) { null }
}

internal object LocalCtcWords {
    private val word = Regex("[A-Za-z]+(?:['’‘][A-Za-z]+)*")
    private val nonEnglishLetters = Regex("[^\\x00-\\x7F‘’“”–—…]")
    private val credit = Regex("(?i)^\\s*(?:\\[.*]|[(].*[)]|(?:lyrics|written|produced|music|arranged|mixed|mastered) by\\b|instrumental\\b)")
    private fun normalized(text: String) = text.uppercase(Locale.ROOT).replace('’', '\'').replace('‘', '\'')
    fun eligible(text: String) = text.length in 2..160 && !credit.containsMatchIn(text) &&
        !nonEnglishLetters.containsMatchIn(text) && !text.any(Char::isDigit) && word.containsMatchIn(text)

    fun vocabulary(bytes: ByteArray): Map<String, Int> {
        val source = JSONObject(bytes.decodeToString(throwOnInvalidSequence = true))
        val values = source.keys().asSequence().associateWith(source::getInt)
        require(values.size == 32 && values.values.toSet() == (0..31).toSet() &&
            values["<pad>"] == 0 && values["|"] == 4 && ('A'..'Z').all { it.toString() in values })
        return values
    }

    /** Confidence gates this experimental result; it cannot replace existing authored timing or invent time. */
    fun alignDocument(base: LyricsDocument, duration: Long, vocab: Map<String, Int>,
        run: (Long, Long, List<Int>) -> CtcForcedAligner.Alignment?,
    ): LyricsDocument? {
        var count = 0
        val lines = base.lines.mapIndexed lineMap@{ index, line ->
            if (line.timingKind != LyricTimingKind.LineSynchronized || line.syllables.isNotEmpty() || !eligible(line.text)) return@lineMap line
            val words = word.findAll(line.text).toList()
            val tokens = words.map { w -> normalized(w.value).map { c -> vocab[c.toString()] ?: return@lineMap line } }
            val delimiter = vocab["|"] ?: return@lineMap line
            val target = tokens.flatMapIndexed { i, ids -> if (i == 0) ids else listOf(delimiter) + ids }
            val start = line.timeMs
            val end = minOf(base.lines.getOrNull(index + 1)?.timeMs ?: duration, duration, start + 12_000L)
            if (end - start < 250 || target.size !in 2..160) return@lineMap line
            val alignment = run(start, end, target) ?: return@lineMap line
            if (!alignment.feasible || !alignment.meanScore.isFinite() || alignment.meanScore < -2.5 ||
                alignment.spans.size != target.size || alignment.spans.any { it == null || !it.score.isFinite() || it.score < -5.0 }
            ) return@lineMap line
            var token = 0
            var prior = start
            val units = words.mapIndexed { i, w ->
                if (i != 0) token++  // Skip the trained delimiter.
                val a = start + 20L * checkNotNull(alignment.spans[token]).startFrame
                token += tokens[i].size
                val b = start + 20L * (checkNotNull(alignment.spans[token - 1]).endFrame + 1)
                if (a !in prior until b || b > end) return@lineMap line
                prior = b
                val from = if (i == 0) 0 else w.range.first
                val to = words.getOrNull(i + 1)?.range?.first ?: line.text.length
                LyricSyllable(line.text.substring(from, to), a, b)
            }
            if (units.joinToString("") { it.text } != line.text) return@lineMap line
            count++
            line.copy(syllables = units, timingKind = LyricTimingKind.Precise)
        }
        return if (count == 0) null else base.copy(lines = lines, quality = LyricQuality.WordSynchronized, pseudoTimingAllowed = false)
    }
}
