package melox.update

import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject

enum class DesktopReleasePlatform(val repo: String) {
    Windows("MeloX-Windows"), Linux("MeloX-Linux");

    val projectName get() = repo.replace('-', ' ')
    val repositoryUrl get() = "https://github.com/MeloX-Third/$repo"
    val repositoryApi get() = "https://api.github.com/repos/MeloX-Third/$repo"
    val releaseIndexUrl get() = "$repositoryUrl/releases"
}

/** Manual, first-party stable-release lookup. Never fetches assets or uses account credentials. */
class DesktopReleaseChecker(
    private val http: OkHttpClient = directHttp,
) {
    suspend fun check(platform: DesktopReleasePlatform, installedRelease: String?): DesktopReleaseResult =
        try {
            val latest = get("${platform.repositoryApi}/releases/latest")
            if (latest.code == 404) {
                // GitHub returns 404 for both empty stable releases and a missing repository.
                // Verify the exact public repo rather than misreporting a network/API error as up-to-date.
                val repo = get(platform.repositoryApi)
                classifyFailure(repo)?.let { it } ?: if (
                    JSONObject(repo.content).optString("full_name").equals("MeloX-Third/${platform.repo}", true)
                ) DesktopReleaseResult.NoStableRelease else DesktopReleaseResult.Failed(DesktopCheckFailure.InvalidResponse)
            } else {
                classifyFailure(latest) ?: parseStableRelease(platform, installedRelease, JSONObject(latest.content))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            DesktopReleaseResult.Failed(DesktopCheckFailure.Connection)
        } catch (_: JSONException) {
            DesktopReleaseResult.Failed(DesktopCheckFailure.InvalidResponse)
        }

    private fun classifyFailure(response: Wire): DesktopReleaseResult.Failed? = when {
        response.code == 200 && response.tooLarge -> DesktopReleaseResult.Failed(DesktopCheckFailure.InvalidResponse)
        response.code == 200 -> null
        response.code == 429 || (response.code == 403 && response.limited) ->
            DesktopReleaseResult.Failed(DesktopCheckFailure.RateLimited)
        else -> DesktopReleaseResult.Failed(DesktopCheckFailure.Service)
    }

    private data class Wire(val code: Int, val limited: Boolean, val tooLarge: Boolean, val content: String)

    private suspend fun get(url: String): Wire = suspendCancellableCoroutine { continuation ->
        val call = http.newCall(Request.Builder().url(url)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "MeloX-Desktop-ReleaseCheck")
            .build())
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                response.use {
                    val wire = try {
                        val bytes = if (it.code == 200) it.peekBody(MaxBytes + 1L).bytes() else byteArrayOf()
                        Wire(it.code, it.header("X-RateLimit-Remaining") == "0" || it.header("Retry-After") != null,
                            bytes.size > MaxBytes, if (bytes.size <= MaxBytes) bytes.toString(Charsets.UTF_8) else "")
                    } catch (e: IOException) {
                        continuation.resumeWithException(e)
                        return
                    }
                    continuation.resume(wire)
                }
            }
        })
    }

    private companion object {
        const val MaxBytes = 1_048_576
        // Independent client: no general routing, mirror, authenticator, cookie jar or redirects.
        val directHttp = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .callTimeout(12, TimeUnit.SECONDS).build()
    }
}

data class DesktopStableRelease(
    val tag: String,
    val page: String,
    val relation: DesktopReleaseRelation,
)

enum class DesktopReleaseRelation { Newer, Same, Older, UnknownInstalled }
enum class DesktopCheckFailure { RateLimited, Connection, InvalidResponse, Service }

sealed interface DesktopReleaseResult {
    data class Stable(val release: DesktopStableRelease) : DesktopReleaseResult
    data object NoStableRelease : DesktopReleaseResult
    data class Failed(val reason: DesktopCheckFailure) : DesktopReleaseResult
}

internal fun parseStableRelease(
    platform: DesktopReleasePlatform,
    installedRelease: String?,
    value: JSONObject,
): DesktopReleaseResult {
    val invalid = DesktopReleaseResult.Failed(DesktopCheckFailure.InvalidResponse)
    if (value.opt("draft") != false || value.opt("prerelease") != false) return invalid
    val tag = value.optString("tag_name")
    val releaseVersion = ReleaseVersion.parse(tag)?.takeUnless { it.prerelease } ?: return invalid
    val installedVersion = installedRelease?.let(ReleaseVersion::parse)
    val relation = if (installedVersion == null) DesktopReleaseRelation.UnknownInstalled else {
        val cmp = releaseVersion.compareTo(installedVersion)
        when {
            cmp > 0 -> DesktopReleaseRelation.Newer
            cmp < 0 -> DesktopReleaseRelation.Older
            else -> DesktopReleaseRelation.Same
        }
    }
    // Build a canonical HTTPS release page; ignore supplied html_url, redirects, notes and asset URLs.
    val page = platform.releaseIndexUrl.toHttpUrl().newBuilder().addPathSegment("tag").addPathSegment(tag).build()
    return DesktopReleaseResult.Stable(DesktopStableRelease(tag, page.toString(), relation))
}

private data class ReleaseVersion(val major: Int, val minor: Int, val patch: Int, val prerelease: Boolean) :
    Comparable<ReleaseVersion> {
    // Only stable releases are compared on the left; pre-release identifier ordering is not needed.
    override fun compareTo(other: ReleaseVersion): Int =
        compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch }, { !it.prerelease })

    companion object {
        private val pattern = Regex(
            """v?(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})(-[A-Za-z0-9]+(?:[.\-][A-Za-z0-9]+)*)?(\+[A-Za-z0-9]+(?:[.\-][A-Za-z0-9]+)*)?""",
            RegexOption.IGNORE_CASE,
        )
        fun parse(text: String): ReleaseVersion? {
            if (text.length > 96) return null
            val m = pattern.matchEntire(text.trim().lowercase(Locale.ROOT)) ?: return null
            return ReleaseVersion(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt(),
                m.groupValues[4].isNotEmpty())
        }
    }
}
