package melox.ui.desktop

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import melox.settings.DesktopPageAppearance
import melox.settings.DesktopPageAppearancePreference
import melox.settings.MeloXAppLanguage
import melox.settings.MeloXSettingsRuntime
import melox.ui.glass.MeloXGlassSegmentedControl

/** The main window exposes this choice after its real legal gate, not in the consent sheet. */
internal val LocalDesktopPageAppearanceChoiceAllowed = staticCompositionLocalOf { false }

/** Root requests are separate from the library's own focused-child navigation. */
internal data class DesktopLibraryRootRequest(val page: String?, val replay: Long = 0) {
    fun selectLibrary(page: String?, appearance: DesktopPageAppearance): DesktopLibraryRootRequest =
        DesktopLibraryRootRequest(page, if (appearance == DesktopPageAppearance.Sonify && this.page == page) replay + 1 else replay)

    companion object {
        fun initial(appearance: DesktopPageAppearance, classicStart: () -> String?): DesktopLibraryRootRequest =
            DesktopLibraryRootRequest(if (appearance == DesktopPageAppearance.Sonify) null else classicStart())
    }
}

@Composable
internal fun DesktopPageAppearanceChoice(tag: String) {
    val available = LocalDesktopPageAppearanceChoiceAllowed.current
    val stillAvailable by rememberUpdatedState(available)
    if (!available) return
    val appearance by DesktopPageAppearancePreference.current.collectAsState()
    val (label, note) = pageAppearanceCopy()
    val choices = listOf(DesktopPageAppearance.MeloX to "MeloX", DesktopPageAppearance.Sonify to "Sonify")
    val choose: (DesktopPageAppearance) -> Unit = { selected ->
        if (stillAvailable) DesktopPageAppearancePreference.select(selected)
    }
    val wide = MeloXSettingsRuntime.desktopLayoutEnabled
    val layoutInsets = if (wide) Modifier else Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
    Column(Modifier.fillMaxWidth().then(layoutInsets), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (wide) {
            DesktopSettingsPicker(label, appearance, choices, tag, onChange = choose)
        } else {
            // A compact legal/connect dialog is already modal; show both choices
            // directly rather than nesting a second focusable popup inside it.
            Text(label, style = MaterialTheme.typography.bodyMedium)
            MeloXGlassSegmentedControl(
                items = choices.map { it.second },
                selectedIndex = choices.indexOfFirst { it.first == appearance },
                onSelected = { index -> choices.getOrNull(index)?.first?.let(choose) },
                modifier = Modifier.fillMaxWidth().selectableGroup(),
                tagPrefix = tag,
            )
        }
        Text(note, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, lineHeight = 16.sp)
    }
}

private fun pageAppearanceCopy(): Pair<String, String> {
    val locale = MeloXAppLanguage.locale
    return when (locale.language) {
        "zh" -> if (locale.script == "Hant" || locale.country in setOf("TW", "HK", "MO")) {
            "頁面版面" to "僅變更首頁、探索和音樂庫的版面，立即生效。不會變更主題、播放器、帳號或音樂來源。"
        } else {
            "页面布局" to "只更改首页、探索和音乐库的布局，立即生效。不更改主题、播放器、账号或音乐源。"
        }
        "ja" -> "ページレイアウト" to "ホーム、見つける、ライブラリの表示がすぐに変わります。テーマ、プレイヤー、アカウント、音楽ソースは変わりません。"
        "tr" -> "Sayfa düzeni" to "Ana sayfa, Keşfet ve Kitaplık için hemen uygulanır. Tema, oynatıcı, hesap ve müzik kaynakları değişmez."
        else -> "Page layout" to "Applies immediately to Home, Explore and Library. Your theme, player, account and music sources stay the same."
    }
}
