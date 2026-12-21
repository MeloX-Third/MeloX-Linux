package melox

import melox.update.DesktopReleasePlatform

object MeloXBuildConfig {
    val SPOTIFY_CLIENT_ID: String = ""
    val DEBUG: Boolean = false
    val DESKTOP_PLATFORM = DesktopReleasePlatform.Linux
    private val releaseInfo by lazy {
        java.util.Properties().apply {
            MeloXBuildConfig::class.java.classLoader.getResourceAsStream("parity/build-info.properties")
                ?.reader(Charsets.UTF_8)?.use(::load)
        }
    }
    val BUILD_COMMIT: String get() = releaseInfo.getProperty("commit", "local development / unavailable")
    /** Set this when stamping a published artifact. The jpackage placeholder is not a release version. */
    val DESKTOP_RELEASE_VERSION: String? get() = releaseInfo.getProperty("release.version")?.trim()?.takeIf(String::isNotEmpty)
}
