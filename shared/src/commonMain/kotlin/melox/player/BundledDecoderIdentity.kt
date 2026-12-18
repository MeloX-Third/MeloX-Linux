package melox.player

import java.io.InputStream
import java.security.MessageDigest
import org.json.JSONObject

/** Packaging integrity, not code signing: the manifest and resources ship together. */
internal object BundledDecoderIdentity {
    data class Observed(val size: Long, val sha256: ByteArray, val prefix: ByteArray)

    fun observe(input: InputStream): Observed {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        val prefix = ByteArray(4)
        var prefixSize = 0
        var size = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (count == 0) continue
            val prefixCount = minOf(prefix.size - prefixSize, count)
            buffer.copyInto(prefix, prefixSize, 0, prefixCount)
            prefixSize += prefixCount
            digest.update(buffer, 0, count)
            size += count
        }
        return Observed(size, digest.digest(), prefix.copyOf(prefixSize))
    }

    fun matches(name: String, data: Observed, manifest: String): Boolean {
        val magic = when (name) {
            "decoder/ffmpeg" -> byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte())
            "decoder/ffmpeg.exe" -> byteArrayOf('M'.code.toByte(), 'Z'.code.toByte())
            else -> return false
        }
        if (data.prefix.size < magic.size || !magic.indices.all { data.prefix[it] == magic[it] }) return false
        val entry = try { JSONObject(manifest).getJSONObject(name.substringAfterLast('/')) }
            catch (_: org.json.JSONException) { return false }
        val declared = entry.optString("sha256")
        if (entry.optLong("size", -1) != data.size || declared.length != 64 ||
            entry.optString("magic") != if (name.endsWith(".exe")) "PE" else "ELF") return false
        return declared.equals(data.sha256.joinToString("") { "%02x".format(it) }, ignoreCase = true)
    }
}
