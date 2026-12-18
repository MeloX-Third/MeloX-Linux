package melox.provider.local

import melox.lyrics.LyricAccompaniment
import melox.lyrics.LyricAgent
import melox.lyrics.LyricAgentAlignment
import melox.lyrics.LyricLine
import melox.lyrics.LyricQuality
import melox.lyrics.LyricSource
import melox.lyrics.LyricSyllable
import melox.lyrics.LyricTimingKind
import melox.lyrics.LyricsDocument
import org.json.JSONArray
import org.json.JSONObject

/** Local cache format. Missing accompaniment/roles in older media indexes remain readable. */
internal object LocalLyricsCodec {
    fun encode(document: LyricsDocument): JSONObject = JSONObject()
        .put("source", document.source.name)
        .put("quality", document.quality.name)
        .put("pseudoTimingAllowed", document.pseudoTimingAllowed)
        .put("lines", jsonArray(document.lines, ::encodeLine))

    private fun encodeLine(line: LyricLine): JSONObject =
        baseLine(line.timeMs, line.durationMs, line.text, line.translation, line.romanization,
            line.agent, line.timingKind, line.syllables)
            .put("adaptTranslation", line.adaptTranslation)
            .put("romanizationSyllables", jsonArray(line.romanizationSyllables, ::encodeSyllable))
            .put("accompaniment", jsonArray(line.accompaniment) { vocal ->
                baseLine(vocal.timeMs, vocal.durationMs, vocal.text, vocal.translation, vocal.romanization,
                    vocal.agent, vocal.timingKind, vocal.syllables)
            })

    private fun baseLine(timeMs: Long, durationMs: Long?, text: String, translation: String?,
        romanization: String?, agent: LyricAgent?, timing: LyricTimingKind, syllables: List<LyricSyllable>): JSONObject =
        JSONObject().put("timeMs", timeMs).put("durationMs", durationMs).put("text", text)
            .put("translation", translation).put("romanization", romanization)
            .put("agent", agent?.let(::encodeAgent)).put("timingKind", timing.name)
            .put("syllables", jsonArray(syllables, ::encodeSyllable))

    private fun encodeAgent(agent: LyricAgent): JSONObject = JSONObject()
        .put("id", agent.id).put("name", agent.name).put("alignment", agent.alignment.name)

    private fun encodeSyllable(value: LyricSyllable): JSONObject = JSONObject()
        .put("text", value.text).put("startTimeMs", value.startTimeMs).put("endTimeMs", value.endTimeMs)

    fun decode(value: JSONObject): LyricsDocument = LyricsDocument(
        lines = value.optJSONArray("lines").readObjects(::decodeLine),
        source = parseEnum(value.optString("source"), LyricSource.Local),
        quality = parseEnum(value.optString("quality"), LyricQuality.Fallback),
        pseudoTimingAllowed = value.optBoolean("pseudoTimingAllowed", true),
    )

    private fun decodeLine(line: JSONObject): LyricLine = LyricLine(
        timeMs = line.optLong("timeMs"),
        durationMs = line.optNumber("durationMs")?.toLong(),
        text = line.optString("text"),
        translation = line.readText("translation"),
        romanization = line.readText("romanization"),
        adaptTranslation = line.optBoolean("adaptTranslation", false),
        agent = line.optJSONObject("agent")?.let(::decodeAgent),
        timingKind = parseEnum(line.optString("timingKind"), LyricTimingKind.Precise),
        syllables = line.optJSONArray("syllables").readObjects(::decodeSyllable),
        romanizationSyllables = line.optJSONArray("romanizationSyllables").readObjects(::decodeSyllable),
        accompaniment = line.optJSONArray("accompaniment").readObjects { vocal ->
            LyricAccompaniment(
                timeMs = vocal.optLong("timeMs"),
                durationMs = vocal.optNumber("durationMs")?.toLong(),
                text = vocal.optString("text"),
                translation = vocal.readText("translation"),
                romanization = vocal.readText("romanization"),
                agent = vocal.optJSONObject("agent")?.let(::decodeAgent),
                timingKind = parseEnum(vocal.optString("timingKind"), LyricTimingKind.Precise),
                syllables = vocal.optJSONArray("syllables").readObjects(::decodeSyllable),
            )
        },
    )

    private fun decodeAgent(value: JSONObject): LyricAgent = LyricAgent(
        value.optString("id"), value.optString("name"),
        parseEnum(value.optString("alignment"), LyricAgentAlignment.Normal),
    )

    private fun decodeSyllable(value: JSONObject): LyricSyllable =
        LyricSyllable(value.optString("text"), value.optLong("startTimeMs"), value.optLong("endTimeMs"))

    private fun JSONObject.readText(key: String): String? = optString(key).takeIf(String::isNotBlank)

    private fun <T> jsonArray(values: Iterable<T>, write: (T) -> JSONObject): JSONArray =
        JSONArray().apply { values.forEach { put(write(it)) } }

    private fun <T> JSONArray?.readObjects(read: (JSONObject) -> T): List<T> = buildList {
        val array = this@readObjects ?: return@buildList
        for (index in 0 until array.length()) array.optJSONObject(index)?.let { add(read(it)) }
    }

    private inline fun <reified T : Enum<T>> parseEnum(name: String, default: T): T =
        enumValues<T>().firstOrNull { it.name == name } ?: default
}
