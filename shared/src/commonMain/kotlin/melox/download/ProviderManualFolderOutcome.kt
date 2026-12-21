package melox.download

import kotlinx.coroutines.CancellationException
import melox.music.model.MusicTrack
import melox.music.model.TrackAvailability
import java.io.File

/** Safe, display-only result. It carries no account state, source URL, external path or request headers. */
data class ProviderManualFolderOutcome(val title: String, val status: Status, val fileName: String? = null) {
    enum class Status { Saved, Unavailable, PrivateOnly }
}

internal fun publishManualProviderFile(
    folders: DesktopManualDownloadFolder, choice: DesktopManualDownloadFolder.Selection?, track: MusicTrack,
    authorized: Boolean, audio: File, active: () -> Unit,
): ProviderManualFolderOutcome? {
    if(choice==null) return null
    active()
    if(!authorized || track.availability !in setOf(TrackAvailability.Playable,TrackAvailability.Unknown))
        return ProviderManualFolderOutcome(track.title,ProviderManualFolderOutcome.Status.PrivateOnly)
    return try {
        val written=folders.publishProvider(choice,audio,track.title,audio.length(),active)
        ProviderManualFolderOutcome(track.title,ProviderManualFolderOutcome.Status.Saved,written.name)
    } catch(cancelled: CancellationException) { throw cancelled }
      catch(_:Exception) { ProviderManualFolderOutcome(track.title,ProviderManualFolderOutcome.Status.Unavailable) }
}
