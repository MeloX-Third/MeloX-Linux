package melox.music.model

import java.util.Locale

/** An optional catalog recording identifier, never used to request or authorize playback. */
internal fun catalogRecordingCode(raw: String?): String? {
    if (raw == null || raw.length > 32) return null
    val code = raw.trim().uppercase(Locale.ROOT)
    return code.takeIf { catalogIsrcShape.matches(it) }
}
private val catalogIsrcShape = Regex("[A-Z]{2}[A-Z0-9]{3}[0-9]{7}")
