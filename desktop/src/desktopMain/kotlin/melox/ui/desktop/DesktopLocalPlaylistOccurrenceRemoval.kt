package melox.ui.desktop

import androidx.compose.runtime.compositionLocalOf
import melox.library.PlaylistTrackOccurrence
import melox.music.model.MusicPlaylistSummary
import melox.provider.local.LocalProvider
import melox.settings.MeloXAppLanguage

/** A confirmation always refers to the selected row's captured membership, not the current filter. */
internal data class DesktopLocalPlaylistOccurrenceRemoval(
    val playlist: MusicPlaylistSummary,
    val occurrence: PlaylistTrackOccurrence,
    val songTitle: String,
) {
    suspend fun commit() {
        check(LocalProvider().removePlaylistOccurrence(playlist, occurrence)) { staleMessage() }
    }

    fun confirmation(): String {
        val message = desktopFormat("ui.playlists.remove_song.message", songTitle)
        val locale = MeloXAppLanguage.locale
        val scope = when (locale.language) {
            "zh" -> if (locale.script == "Hant" || locale.country in setOf("TW", "HK", "MO"))
                "只會移除選取的這一筆，不會刪除音訊檔案。" else "只移除选中的这一条，不删除音频文件。"
            "ja" -> "選んだ1件だけをプレイリストから取り除きます。音声ファイルは削除されません。"
            "tr" -> "Yalnızca seçili kayıt listeden kaldırılır. Ses dosyası silinmez."
            else -> "Only this entry will be removed. The audio file will not be deleted."
        }
        return "$message\n$scope"
    }

    fun staleMessage(): String = when (MeloXAppLanguage.locale.language) {
        "zh" -> if (MeloXAppLanguage.locale.script == "Hant" || MeloXAppLanguage.locale.country in setOf("TW", "HK", "MO"))
            "歌單已變更，沒有移除曲目。請重新開啟歌單並選取。" else "歌单已变化，未移除曲目。请重新打开歌单并选择。"
        "ja" -> "プレイリストが変更されたため、曲は取り除かれませんでした。開き直して選択してください。"
        "tr" -> "Çalma listesi değişti. Hiçbir parça kaldırılmadı. Listeyi yeniden açıp seçin."
        else -> "The playlist changed. Nothing was removed. Reopen it and choose the entry again."
    }
}

internal val LocalDesktopPlaylistRemoval = compositionLocalOf<DesktopLocalPlaylistOccurrenceRemoval?> { null }
