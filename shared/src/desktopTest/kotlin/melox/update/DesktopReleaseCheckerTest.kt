package melox.update

import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class DesktopReleaseCheckerTest {
    private val windows = DesktopReleasePlatform.Windows
    private val linux = DesktopReleasePlatform.Linux

    @Test fun platformsUseOnlyTheirOfficialApiAndReleasePages() = runBlocking {
        for (platform in DesktopReleasePlatform.entries) {
            val checker = fake { req ->
                assertEquals("${platform.repositoryApi}/releases/latest", req.url.toString())
                assertEquals("GET", req.method)
                assertNull(req.header("Authorization"))
                assertNull(req.header("Cookie"))
                reply(req, 200, stable("v0.10.0"))
            }
            val actual = (checker.check(platform, "0.9.9") as DesktopReleaseResult.Stable).release
            assertEquals(DesktopReleaseRelation.Newer, actual.relation)
            assertEquals("${platform.repositoryUrl}/releases/tag/v0.10.0", actual.page)
        }
    }

    @Test fun packageBuildVersionIsNeverInferredAndSemverIsOrdered() = runBlocking {
        val checker = fake { req -> reply(req, 200, stable("v0.1.0")) }
        fun expect(result: DesktopReleaseResult, relation: DesktopReleaseRelation) =
            assertEquals(relation, (result as DesktopReleaseResult.Stable).release.relation)
        expect(checker.check(windows, null), DesktopReleaseRelation.UnknownInstalled)
        expect(checker.check(windows, "local"), DesktopReleaseRelation.UnknownInstalled)
        expect(checker.check(windows, "0.1.0"), DesktopReleaseRelation.Same)
        expect(checker.check(windows, "0.1.0-rc.1"), DesktopReleaseRelation.Newer)
        expect(checker.check(windows, "0.1.0+packaged.1"), DesktopReleaseRelation.Same)
        expect(checker.check(windows, "0.2.0-rc.1"), DesktopReleaseRelation.Older)
        expect(checker.check(windows, "1.0.0"), DesktopReleaseRelation.Older)
    }

    @Test fun emptyStableChannelIsOnlyReportedForVerifiedPublicRepo() = runBlocking {
        val paths = mutableListOf<String>()
        val checker = fake { req ->
            paths += req.url.toString()
            if (req.url.encodedPath.endsWith("/releases/latest")) reply(req, 404)
            else reply(req, 200, """{"full_name":"MeloX-Third/MeloX-Linux"}""")
        }
        assertEquals(DesktopReleaseResult.NoStableRelease, checker.check(linux, null))
        assertEquals(listOf("${linux.repositoryApi}/releases/latest", linux.repositoryApi), paths)
        assertEquals(DesktopReleaseResult.Failed(DesktopCheckFailure.Service), fake { reply(it, 404) }.check(linux, null))
    }

    @Test fun rateLimitedOrRedirectedOrUnavailableIsNotNoRelease() = runBlocking {
        val limited = DesktopReleaseResult.Failed(DesktopCheckFailure.RateLimited)
        val service = DesktopReleaseResult.Failed(DesktopCheckFailure.Service)
        assertEquals(limited, fake { reply(it, 429) }.check(windows, null))
        assertEquals(limited, fake { reply(it, 403, headers = mapOf("X-RateLimit-Remaining" to "0")) }.check(windows, null))
        assertEquals(service, fake { reply(it, 403) }.check(windows, null))
        assertEquals(service, fake { reply(it, 500) }.check(windows, null))
        assertEquals(service, fake { reply(it, 302, headers = mapOf("Location" to "https://fixture.invalid/")) }.check(windows, null))
    }

    @Test fun badMetadataDraftsAndPreReleasesAreNeverAnnouncedAsStable() = runBlocking {
        val invalid = DesktopReleaseResult.Failed(DesktopCheckFailure.InvalidResponse)
        for (response in listOf("not json", "[]", "{}", stable("latest"), stable("../install"), stable("v0.9.0-beta"),
            stable("v0.9.0").replace("\"draft\":false", "\"draft\":true"),
            stable("v0.9.0").replace("\"prerelease\":false", "\"prerelease\":true"),
            stable("v0.9.0") + " ".repeat(1_048_577))) {
            assertEquals(response.take(100), invalid, fake { reply(it, 200, response) }.check(windows, null))
        }
    }

    @Test fun timeoutOrIoFailureIsSeparateFromServiceResponse() = runBlocking {
        assertEquals(DesktopReleaseResult.Failed(DesktopCheckFailure.Connection), fake {
            throw IOException("synthetic offline")
        }.check(windows, null))
    }

    private fun stable(tag: String) =
        """{"tag_name":"$tag","prerelease":false,"draft":false,"html_url":"https://fixture.invalid/misleading","assets":[{"browser_download_url":"https://fixture.invalid/run.exe"}]}"""

    private fun fake(answer: (Request) -> Response) = DesktopReleaseChecker(
        OkHttpClient.Builder().followRedirects(false).addInterceptor { answer(it.request()) }.build(),
    )

    private fun reply(req: Request, code: Int, raw: String = "", headers: Map<String,String> = emptyMap()) =
        Response.Builder().request(req).message("synthetic").protocol(Protocol.HTTP_1_1).code(code)
            .body(raw.toResponseBody("application/json".toMediaType()))
            .apply { headers.forEach { header(it.key,it.value) } }.build()
}
