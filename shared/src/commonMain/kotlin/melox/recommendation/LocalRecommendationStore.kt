package melox.recommendation

import melox.platform.getPreferences
import melox.music.model.MusicSource
import melox.music.model.MusicTrack
import melox.music.model.MusicResourceId
import melox.music.model.MusicArtistRef
import melox.music.model.TrackAvailability
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

object LocalRecommendationStore {
    private const val PREFS = "local_recommendation"
    private const val TRACKS = "track_features"
    private const val PREFERENCE_VECTOR = "preference_vector"
    private const val PREFERENCE_UPDATED = "preference_updated_at"
    val progress = mutableStateOf(LocalAnalysisProgress())

    private fun prefs() = getPreferences(PREFS)

    fun isAlgorithmEnabled(): Boolean = prefs().getBoolean("algorithm_enabled", false)
    @Synchronized
    fun setAlgorithmEnabled(value: Boolean) {
        if (isAlgorithmEnabled() == value) return
        prefs().putBoolean("algorithm_enabled", value)
        invalidatePersonalization()
        if (!value) progress.value = LocalAnalysisProgress()
    }
    fun hasPersonalizationConsent(): Boolean = prefs().getBoolean("personalization_consent", false)
    @Synchronized
    fun setPersonalizationConsent(value: Boolean) {
        if (hasPersonalizationConsent() == value) return
        prefs().putBoolean("personalization_consent", value)
        if (!value) {
            prefs().remove("personalization_consent_at")
            prefs().remove(LOCAL_PLAYBACK)
        }
        invalidatePersonalization()
    }
    fun consentAt(): Long = prefs().getLong("personalization_consent_at", 0L)
    @Synchronized
    fun setConsentAt(value: Long) {
        if (consentAt() == value) return
        prefs().putLong("personalization_consent_at", value)
        invalidatePersonalization()
    }

    private const val LOCAL_PLAYBACK = "device_playback_tally_v1"
    private var consentGeneration = 0L
    private val consentPresentation = mutableStateOf(0L)
    private val _personalizationRevision = MutableStateFlow(0L)
    val personalizationRevision: StateFlow<Long> = _personalizationRevision.asStateFlow()

    private fun invalidatePersonalization() {
        consentGeneration++
        consentPresentation.value = consentGeneration
        _personalizationRevision.value++
    }

    @Synchronized
    internal fun playbackConsent(): LocalPlaybackConsent? =
        if (isAlgorithmEnabled() && hasPersonalizationConsent() && consentAt() > 0L) LocalPlaybackConsent(consentGeneration) else null

    /** Read-only facade for the desktop Home module. Raw observations and consent tokens remain private to shared. */
    class HomeRecommendations internal constructor(private val permit: LocalPlaybackConsent) {
        fun isCurrent(): Boolean = isCurrentPersonalization(permit)
        /** The existing explicitly consented local analysis result. No training inputs or account token leave shared. */
        fun savedTracks(): List<MusicTrack> = personalizationTracks(permit)


        fun rank(catalogue: List<MusicTrack>): List<MusicTrack> {
            val ranked = localPlaybackRanking(catalogue, localPlaybackTallies(permit))
            return if (isCurrent()) ranked else emptyList()
        }

        // Re-reading the same consent generation must not reset an already-visible carousel.
        override fun equals(other: Any?): Boolean = other is HomeRecommendations && permit == other.permit
        override fun hashCode(): Int = permit.hashCode()
    }

    fun openHomeRecommendations(): HomeRecommendations? = playbackConsent()?.let(::HomeRecommendations)

    /** Compose root navigation should observe consent changes, not the playback counters. */
    @Synchronized
    internal fun localHomePersonalizationAllowed(): Boolean =
        consentPresentation.value == consentGeneration && playbackConsent() != null

    @Synchronized
    internal fun isCurrentPersonalization(consent: LocalPlaybackConsent): Boolean = consent == playbackConsent()

    @Synchronized
    internal fun fencePlaybackCallbacks() = invalidatePersonalization()

    @Synchronized
    internal fun publishPersonalizationProgress(consent: LocalPlaybackConsent, value: LocalAnalysisProgress) {
        if (isCurrentPersonalization(consent)) progress.value = value
    }

    @Synchronized
    internal fun personalizationInput(consent: LocalPlaybackConsent): List<LocalTrackFeatures>? =
        if (isCurrentPersonalization(consent)) readFeatures() else null

    @Synchronized
    internal fun personalizationTracks(consent: LocalPlaybackConsent): List<MusicTrack> =
        if (isCurrentPersonalization(consent)) readRecommendedTracks() else emptyList()

    @Synchronized
    internal fun storeTrainingSnapshot(consent: LocalPlaybackConsent, features: List<LocalTrackFeatures>, candidates: List<MusicTrack>): Boolean {
        if (!isCurrentPersonalization(consent)) return false
        writeFeatures(features)
        writeCandidateTracks(candidates)
        return true
    }

    @Synchronized
    internal fun storeAnalysisResults(consent: LocalPlaybackConsent, items: List<LocalRecommendationItem>, metadata: LocalModelMetadata): Boolean {
        if (!isCurrentPersonalization(consent)) return false
        writeRecommendations(items)
        writeModelMetadata(metadata)
        _personalizationRevision.value++
        return true
    }

    @Synchronized
    internal fun localPlaybackTallies(consent: LocalPlaybackConsent): Map<String, LocalPlaybackTally> =
        if (isCurrentPersonalization(consent)) readLocalPlaybackTallies() else emptyMap()

    @Synchronized
    internal fun recordLocalPlayback(signal: LocalPlaybackSignal): Boolean {
        if (!isCurrentPersonalization(signal.consent) || !signal.key.matches(Regex("[a-f0-9]{64}"))) return false
        val current = readLocalPlaybackTallies().toMutableMap()
        val next = (current.remove(signal.key) ?: LocalPlaybackTally()).adding(signal.kind)
        current[signal.key] = next
        val payload = JSONArray()
        current.entries.toList().takeLast(1_000).forEach { (key, tally) ->
            payload.put(JSONObject().put("key", key).put("started", tally.started)
                .put("completed", tally.completed).put("skipped", tally.skipped))
        }
        prefs().putString(LOCAL_PLAYBACK, payload.toString())
        _personalizationRevision.value++
        return true
    }

    private fun readLocalPlaybackTallies(): Map<String, LocalPlaybackTally> = runCatching {
        val saved = JSONArray(prefs().getString(LOCAL_PLAYBACK, "[]").orEmpty())
        buildMap {
            for (index in 0 until minOf(saved.length(), 1_000)) {
                val row = saved.optJSONObject(index) ?: continue
                val key = row.optString("key")
                if (!key.matches(Regex("[a-f0-9]{64}"))) continue
                put(key, LocalPlaybackTally(
                    row.optInt("started").coerceIn(0, 1_000),
                    row.optInt("completed").coerceIn(0, 1_000),
                    row.optInt("skipped").coerceIn(0, 1_000),
                ))
            }
        }
    }.getOrDefault(emptyMap())

    fun readFeatures(): List<LocalTrackFeatures> = runCatching {
        val array = JSONArray(prefs().getString(TRACKS, "[]").orEmpty())
        buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                add(LocalTrackFeatures(item.getString("trackKey"), item.getString("title"), item.getString("artist"), item.getInt("playCount"), item.getInt("completedCount"), item.getInt("skipCount"), item.getBoolean("liked"), item.getLong("lastPlayedAtMs"), item.optInt("sourceCount", 1), item.getString("versionKind").ifBlank { "Studio" }, item.optDouble("qualityPreference", 0.0).toFloat()))
            }
        }
    }.getOrDefault(emptyList())

    fun writeFeatures(features: List<LocalTrackFeatures>) {
        val array = JSONArray()
        features.forEach { item ->
            array.put(JSONObject().apply {
                put("trackKey", item.trackKey); put("title", item.title); put("artist", item.artist)
                put("playCount", item.playCount); put("completedCount", item.completedCount); put("skipCount", item.skipCount)
                put("liked", item.liked); put("lastPlayedAtMs", item.lastPlayedAtMs); put("sourceCount", item.sourceCount)
                put("versionKind", item.versionKind); put("qualityPreference", item.qualityPreference)
            })
        }
        prefs().putString(TRACKS, array.toString())
    }

    fun recordPlayback(trackKey: String, title: String, artist: String, completed: Boolean = false, skipped: Boolean = false) {
        val current = readFeatures().toMutableList()
        val index = current.indexOfFirst { it.trackKey == trackKey }
        val old = current.getOrNull(index) ?: LocalTrackFeatures(trackKey, title, artist)
        val updated = old.copy(
            playCount = old.playCount + if (!completed && !skipped) 1 else 0,
            completedCount = old.completedCount + if (completed) 1 else 0,
            skipCount = old.skipCount + if (skipped) 1 else 0,
            lastPlayedAtMs = System.currentTimeMillis(),
        )
        if (index >= 0) current[index] = updated else current += updated
        writeFeatures(current.takeLast(2_000))
        updatePreference(
            title = title,
            artist = artist,
            reward = when {
                skipped -> -1.5f
                completed -> 1.25f
                else -> .25f
            },
        )
    }

    fun writeRecommendations(items: List<LocalRecommendationItem>) {
        val array = JSONArray()
        items.forEach { item ->
            array.put(JSONObject().apply { put("trackKey", item.trackKey); put("title", item.title); put("artist", item.artist); put("score", item.score); put("ruleScore", item.ruleScore); put("modelScore", item.modelScore); put("reason", item.reason) })
        }
        prefs().putString("recommendations", array.toString())
    }

    fun readRecommendations(): List<LocalRecommendationItem> = runCatching {
        val array = JSONArray(prefs().getString("recommendations", "[]").orEmpty())
        buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                add(LocalRecommendationItem(item.getString("trackKey"), item.getString("title"), item.getString("artist"), item.getDouble("score").toFloat(), item.getDouble("ruleScore").toFloat(), item.getDouble("modelScore").toFloat(), item.getString("reason")))
            }
        }
    }.getOrDefault(emptyList())

    fun writeCandidateTracks(tracks: List<MusicTrack>) {
        val array = JSONArray()
        tracks.forEach { track ->
            array.put(JSONObject().apply {
                put("source", track.id.source.storageValue); put("id", track.id.value); put("title", track.title)
                put("artist", track.artistText); put("artwork", track.artworkUrl); put("durationMs", track.durationMs ?: 0L)
            })
        }
        prefs().putString("candidate_tracks", array.toString())
    }

    fun readCandidateTracks(): List<MusicTrack> = runCatching {
        val array = JSONArray(prefs().getString("candidate_tracks", "[]").orEmpty())
        buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                // Historical records omit nullable artwork. An invalid row is not a reason to
                // discard the rest or to attribute an unknown service's row to another source.
                fun field(name: String): String? = (item.opt(name) as? String)?.takeIf(String::isNotBlank)
                val source = MusicSource.entries.firstOrNull { it.storageValue == field("source") } ?: continue
                val id = field("id") ?: continue
                val title = field("title") ?: continue
                val artist = field("artist").orEmpty()
                add(MusicTrack(
                    id = MusicResourceId(source, id),
                    title = title,
                    artists = listOf(MusicArtistRef(name = artist)),
                    artworkUrl = field("artwork"),
                    durationMs = item.optLong("durationMs", 0L).takeIf { it > 0L },
                    availability = TrackAvailability.Playable,
                ))
            }
        }
    }.getOrDefault(emptyList())

    fun readRecommendedTracks(): List<MusicTrack> {
        val candidates = readCandidateTracks()
        val recommendations = readRecommendations()
        return recommendations.mapNotNull { recommendation ->
            candidates.firstOrNull { track ->
                track.title == recommendation.title && track.artistText == recommendation.artist
            }
        }
    }

    @Synchronized
    fun clearPersonalization() {
        invalidatePersonalization()
        prefs().apply {
            remove(LOCAL_PLAYBACK)
            remove(TRACKS); remove(PREFERENCE_VECTOR); remove(PREFERENCE_UPDATED); remove("model_weights")
            remove("recommendations"); remove("candidate_tracks"); remove("model_metadata")
            remove("personalization_consent"); remove("personalization_consent_at")
        }
        progress.value = LocalAnalysisProgress()
    }

    fun preferenceVector(): FloatArray = runCatching {
        val array = JSONArray(prefs().getString(PREFERENCE_VECTOR, "[]").orEmpty())
        FloatArray(64) { index -> array.optDouble(index, 0.0).toFloat() }
    }.getOrDefault(FloatArray(64))

    fun updatePreference(title: String, artist: String, reward: Float) {
        val vector = preferenceVector()
        val now = System.currentTimeMillis()
        val previous = prefs().getLong(PREFERENCE_UPDATED, 0L)
        val days = if (previous <= 0L) 0.0 else ((now - previous).coerceAtLeast(0L) / 86_400_000.0)
        val decay = kotlin.math.exp(kotlin.math.ln(.98) * days).toFloat().coerceIn(.25f, 1f)
        val sample = featureVector(title, artist)
        vector.indices.forEach { index ->
            vector[index] = ((vector[index] * decay) + .08f * reward * sample[index]).coerceIn(-1f, 1f)
        }
        val array = JSONArray()
        vector.forEach(array::put)
        prefs().apply {
            putString(PREFERENCE_VECTOR, array.toString())
            putLong(PREFERENCE_UPDATED, now)
        }
    }

    fun featureVector(title: String, artist: String): FloatArray {
        val vector = FloatArray(64)
        (title.lowercase() + " " + artist.lowercase())
            .windowed(size = 2, step = 1, partialWindows = true)
            .forEach { token -> vector[(token.hashCode() and Int.MAX_VALUE) % vector.size] += 1f }
        val norm = kotlin.math.sqrt(vector.sumOf { (it * it).toDouble() }).toFloat()
        if (norm > 0f) vector.indices.forEach { vector[it] /= norm }
        return vector
    }

    fun writeModelMetadata(metadata: LocalModelMetadata) {
        prefs().putString("model_metadata", JSONObject().apply {
            put("version", metadata.version); put("sampleCount", metadata.sampleCount); put("trackCount", metadata.trackCount)
            put("trainedAtMs", metadata.trainedAtMs); put("backend", metadata.backend)
        }.toString())
    }

    fun readModelMetadata(): LocalModelMetadata = runCatching {
        val value = JSONObject(prefs().getString("model_metadata", "{}").orEmpty())
        LocalModelMetadata(value.optInt("version", 2), value.optInt("sampleCount"), value.optInt("trackCount"), value.optLong("trainedAtMs"), value.optString("backend", "本地线性模型"))
    }.getOrDefault(LocalModelMetadata())
}