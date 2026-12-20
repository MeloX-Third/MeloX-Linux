package melox.validation

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import java.io.File
import java.util.Locale
import melox.network.MeloXPodcast
import melox.network.NeteaseUniversalSearchClient
import melox.settings.MeloXSettingsPreferences
import melox.ui.desktop.MeloXDesktopPodcastsForClient
import melox.ui.desktop.desktopPodcastEpisodeShow
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import kotlinx.coroutines.runBlocking
import kotlin.test.*

private const val show = """{"id":42,"name":"Studio Atlas","programCount":2,"dj":{"nickname":"Synthetic Host"}}"""
private const val known = """{"id":51,"name":"Visible Fixture Episode","description":"Signed off by the studio fiction team.","duration":125000,"radio":{"id":42,"name":"Studio Atlas"},"mainSong":{"id":551,"name":"Visible Fixture Audio","duration":125000,"artists":[{"id":11,"name":"Synthetic Host"}]}}"""
private const val missing = """{"id":52,"name":"Metadata Only Episode","description":"No audio is offered by this fixture.","duration":66000,"radio":{"id":77,"name":"Other Fixture Studio"}}"""

private fun fixtureClient(record: (String) -> Unit): NeteaseUniversalSearchClient {
    val http = OkHttpClient.Builder().addInterceptor { chain ->
        val path = chain.request().url.encodedPath
        // Pure response fixture. No chain.proceed, authentication, request body inspection, cookie or service traffic.
        val (label, content) = when {
            path.endsWith("/djradio/category/get") -> "categories" to """{"code":200,"categories":[]}"""
            path.endsWith("/djradio/recommend/v1") -> "shows" to """{"code":200,"djRadios":[$show]}"""
            path.endsWith("/program/recommend/v1") -> "episodes" to """{"code":200,"programs":[$known,$missing]}"""
            path.endsWith("/djradio/v2/get") -> "show" to """{"code":200,"data":$show}"""
            path.endsWith("/dj/program/byradio") -> "show-episodes" to """{"code":200,"programs":[$known],"count":1}"""
            else -> error("No fixture was authorized for route $path")
        }
        record(label)
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
            .body(content.toResponseBody("application/json".toMediaType())).build()
    }.build()
    return NeteaseUniversalSearchClient(cookieProvider = { "" }, httpClient = http)
}

class PodcastEpisodeResponseTest {
    @Test fun existingResponseDecodedOnceWithNoAdditionalDetailRoute() = runBlocking<Unit> {
        val calls = mutableListOf<String>()
        val client = fixtureClient { synchronized(calls) { calls += it } }
        val result = client.recommendedPodcastPrograms()
        assertEquals(listOf("episodes"), calls.toList())
        assertEquals(listOf(51L, 52L),result.map { it.id })
        assertEquals("Signed off by the studio fiction team.",result.first().description)
        assertEquals(551L,result.first().playbackSong?.id)
        assertEquals("No audio is offered by this fixture.",result.last().description)
        assertNull(result.last().playbackSong)
        assertEquals(42L, desktopPodcastEpisodeShow(result.first(),listOf(MeloXPodcast(42,"matched")))?.id)
        assertNull(desktopPodcastEpisodeShow(result.last(),listOf(MeloXPodcast(42,"unrelated"))))
        assertNull(desktopPodcastEpisodeShow(result.first().copy(radioId = 0),listOf(MeloXPodcast(0,"invalid"))))
    }
}

fun main(args: Array<String>) {
    Locale.setDefault(Locale.US)
    MeloXSettingsPreferences.initialize()
    val trace = File(args.single()).also { require(!it.exists()) }
    val client = fixtureClient { id -> synchronized(trace) { trace.appendText("$id\n") } }
    application {
        Window(onCloseRequest = ::exitApplication, title = "MeloX synthetic podcast catalog",
            state = rememberWindowState(width = 1100.dp, height = 790.dp)) {
            MaterialTheme { MeloXDesktopPodcastsForClient(client) }
        }
    }
}
