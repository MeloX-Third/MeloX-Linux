package melox.diagnostics

/** Bounded current-process diagnostics. Credentials and signed URLs never enter the buffer. */
object MeloXProcessLogs {
    const val Capacity = 400
    private const val MaxEntryChars = 4_000
    private data class Entry(val text: String, val shortened: Boolean)
    private val entries = ArrayDeque<Entry>()
    private var discardedOlderEntries = false
    private val secrets = Regex("(?i)cookie|authorization|music_u|api[-_ ]?key|access[-_ ]?token|refresh[-_ ]?token|password|client[-_ ]?secret")
    private val urls = Regex("https?://[^\\s\\[\\]\\\"<>]+")
    val file: java.io.File by lazy { java.io.File(melox.platform.meloXDataDir(), "logs/melox-debug.log") }
    private val disk by lazy { MeloXRotatingLog(file) }
    private var diskFailureReported = false

    fun redact(message: String): String = message.lineSequence().joinToString("\n") { line ->
        if (secrets.containsMatchIn(line)) "[sensitive diagnostic omitted]" else urls.replace(line) { match ->
            runCatching { java.net.URI(match.value).let { "${it.scheme}://${it.host ?: "redacted"}/<redacted>" } }
                .getOrDefault("<redacted URL>")
        }
    }.replace(System.getProperty("user.home").orEmpty().takeIf(String::isNotBlank) ?: "\u0000", "~")

    fun append(level: String, tag: String, message: String): String {
        val redacted = redact(message)
        val safe = redacted.take(MaxEntryChars).trimEnd { Character.isHighSurrogate(it) }
        val label = redact("$level $tag").replace('\n', ' ').replace('\r', ' ').take(96)
        val entry = "${System.currentTimeMillis()} [$label] $safe"
        synchronized(entries) {
            while (entries.size >= Capacity) {
                entries.removeFirst()
                discardedOlderEntries = true
            }
            entries.addLast(Entry(entry, redacted.length > safe.length))
            try { disk.append(entry) } catch (error: Exception) {
                // A read-only/full data directory must not turn a diagnostic into a playback failure.
                if (!diskFailureReported) {
                    diskFailureReported = true
                    System.err.println("MeloX debug log could not be written: ${redact(error.message.orEmpty())}")
                }
            }
        }
        return "[$label] $safe"
    }

    fun snapshot(): List<String> = synchronized(entries) { entries.map { it.text } }

    /** Copy only already-sanitized entries. Never access the rotating file or OS logs. */
    internal fun reviewSnapshot(maxUtf8Bytes: Int): MeloXLogReview {
        val (available, discarded) = synchronized(entries) { entries.toList() to discardedOlderEntries }
        var size = 0
        val newest = mutableListOf<Entry>()
        for (entry in available.asReversed()) {
            val next = entry.text.toByteArray(Charsets.UTF_8).size + 1
            if (size + next > maxUtf8Bytes) break
            newest.add(entry)
            size += next
        }
        return MeloXLogReview(
            entries = java.util.Collections.unmodifiableList(newest.asReversed().map { it.text }),
            retainedEntries = available.size,
            truncated = discarded || newest.size != available.size || newest.any(Entry::shortened),
        )
    }

    fun describe(error: Throwable): String {
        val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Throwable, Boolean>())
        return generateSequence(error) { it.cause }.takeWhile { seen.add(it) }.take(5)
            .joinToString(" <- ") { "${it.javaClass.simpleName}: ${it.message.orEmpty()}" }
    }
}

internal class MeloXRotatingLog(private val file: java.io.File, private val maximumBytes: Long = 1_048_576L) {
    @Synchronized fun append(entry: String) {
        val bytes = (entry + "\n").toByteArray(Charsets.UTF_8)
        file.parentFile?.mkdirs()
        if (file.isFile && file.length() + bytes.size > maximumBytes) {
            java.nio.file.Files.move(file.toPath(), java.io.File(file.path + ".1").toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }
        java.nio.file.Files.write(file.toPath(), bytes, java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND)
    }
}
