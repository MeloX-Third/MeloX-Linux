package melox.ui.screens

import melox.ui.legal.pinnedString
import melox.update.*

internal data class DesktopReleasePresentation(
    val text: String,
    val release: DesktopStableRelease? = null,
    val failed: Boolean = false,
)

internal fun DesktopReleaseResult.presentation(): DesktopReleasePresentation = when (this) {
    is DesktopReleaseResult.Stable -> DesktopReleasePresentation(
        pinnedString(when (release.relation) {
            DesktopReleaseRelation.Newer -> "desktop_update_newer"
            DesktopReleaseRelation.Same -> "desktop_update_same"
            DesktopReleaseRelation.Older -> "desktop_update_older"
            DesktopReleaseRelation.UnknownInstalled -> "desktop_update_latest"
        }, release.tag), release,
    )
    DesktopReleaseResult.NoStableRelease -> DesktopReleasePresentation(pinnedString("desktop_update_none"))
    is DesktopReleaseResult.Failed -> DesktopReleasePresentation(
        pinnedString(when (reason) {
            DesktopCheckFailure.RateLimited -> "desktop_update_rate"
            DesktopCheckFailure.Connection -> "desktop_update_network"
            DesktopCheckFailure.InvalidResponse -> "desktop_update_invalid"
            DesktopCheckFailure.Service -> "settings_about_update_failed"
        }), failed = true,
    )
}
