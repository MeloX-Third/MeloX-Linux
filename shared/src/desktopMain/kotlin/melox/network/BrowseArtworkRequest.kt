package melox.network

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.util.concurrent.CancellationException

/** Android's allowlisted artwork policy, used only for explicitly opted-in browse surfaces.
 * The full-resolution player, local images, protected origins and plugins do not use it. */
fun browseThumbnailUrl(original: String, requestedPx: Int): String? {
    val url = original.toHttpUrlOrNull() ?: return null
    if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    if (url.queryParameterNames.any { it.lowercase() in SignedParameters }) return null
    val size = when (requestedPx) {
        in 1..160 -> 160
        in 161..320 -> 320
        else -> 480
    }
    val builder = url.newBuilder()
    val path = url.encodedPath
    val host = url.host
    when {
        host.endsWith(".music.126.net") -> {
            val existing = url.queryParameter("param")?.let { NeteaseSize.matchEntire(it) }
            if (url.queryParameter("param") != null &&
                (existing == null || existing.groupValues[1].toInt() <= size || existing.groupValues[2].toInt() <= size)
            ) return null
            builder.setQueryParameter("param", "${size}y$size")
        }
        host in QQHosts && path.startsWith("/music/photo_new/") -> {
            val target = if (requestedPx in 1..150) 150 else 300
            val match = QQSize.find(path) ?: return null
            if (match.groupValues[1].toInt() <= target) return null
            builder.encodedPath(path.replaceRange(match.range, "R${target}x$target"))
        }
        host.endsWith(".mzstatic.com") -> {
            val match = AppleSize.find(path) ?: return null
            if (minOf(match.groupValues[1].toInt(), match.groupValues[2].toInt()) <= size) return null
            builder.encodedPath(path.replaceRange(match.range, "/${size}x${size}bb."))
        }
        host == "imge.kugou.com" && path.startsWith("/stdmusic/") -> {
            val target = if (requestedPx in 1..150) 150 else return null
            val match = KugouSize.find(path) ?: return null
            if (match.groupValues[1].toInt() <= target) return null
            builder.encodedPath(path.replaceRange(match.range, "/stdmusic/$target/"))
        }
        KuwoHost.matches(host) -> {
            val target = if (requestedPx in 1..120) 120 else 300
            val match = KuwoSize.find(path) ?: return null
            if (match.groupValues[1].toInt() <= target) return null
            builder.encodedPath(path.replaceRange(match.range, "/star/albumcover/$target/"))
        }
        host == "lh3.googleusercontent.com" -> {
            val match = YouTubeSize.find(path) ?: return null
            val width = match.groupValues[1].toInt()
            val height = match.groupValues[2].toInt()
            if (maxOf(width, height) <= size) return null
            val scale = size.toDouble() / maxOf(width, height)
            val newWidth = (width * scale).toInt().coerceAtLeast(1)
            val newHeight = (height * scale).toInt().coerceAtLeast(1)
            builder.encodedPath(path.replaceRange(match.range, "=w$newWidth-h$newHeight"))
        }
        BilibiliHost.matches(host) && path.startsWith("/bfs/") && BilibiliImage.containsMatchIn(path) ->
            builder.encodedPath("$path@${size}w.webp")
        else -> return null
    }
    return builder.build().toString()
}

private val SignedParameters = setOf("auth_key", "signature", "sign", "token", "expires", "x-amz-signature")
private val NeteaseSize = Regex("""(\d{1,5})y(\d{1,5})""")
private val QQHosts = setOf("y.qq.com", "y.gtimg.cn")
private val QQSize = Regex("""R(\d{2,4})x\d{2,4}(?=M)""")
private val AppleSize = Regex("""/(\d{2,5})x(\d{2,5})bb\.(?=[a-z]+$)""")
private val KugouSize = Regex("""^/stdmusic/(\d{2,4})/""")
private val KuwoHost = Regex("""img\d*\.kuwo\.cn""")
private val KuwoSize = Regex("""^/star/albumcover/(\d{2,4})/""")
private val YouTubeSize = Regex("""=w(\d{2,5})-h(\d{2,5})(?=-|$)""")
private val BilibiliHost = Regex("""i\d+\.hdslb\.com""")
private val BilibiliImage = Regex("""/[^/@]+\.(?:jpe?g|png|webp)$""", RegexOption.IGNORE_CASE)

/** Retry the original artwork once if the requested CDN variant is missing or undecodable.
 * Nothing else is retried: no second original attempt and no catching cancellation or VM errors. */
fun <T> readBrowseArtwork(original: String, variant: String?, read: (String) -> T): T {
    if (variant != null && variant != original) {
        try {
            return read(variant)
        } catch (e: Exception) {
            if (e is CancellationException ||
                (e !is IOException && e !is IllegalArgumentException && e !is IllegalStateException)) throw e
        }
    }
    return read(original)
}
