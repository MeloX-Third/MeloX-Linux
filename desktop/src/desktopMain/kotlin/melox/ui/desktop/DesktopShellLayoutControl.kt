package melox.ui.desktop

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import melox.settings.DesktopShellLayoutMode
import melox.settings.DesktopShellLayoutPreference
import melox.settings.MeloXAppLanguage
import melox.settings.MeloXSettingsRuntime
import melox.ui.glass.MeloXGlassSegmentedControl

private data class ShellLayoutCopy(
    val label: String,
    val automatic: String,
    val wide: String,
    val compact: String,
    val notice: String,
)

private fun shellLayoutCopy(): ShellLayoutCopy {
    val locale = MeloXAppLanguage.locale
    return when (locale.language) {
        "zh" -> if (locale.script == "Hant" || locale.country in setOf("TW", "HK", "MO")) {
            ShellLayoutCopy("視窗配置", "自動", "寬版", "精簡", "自動依視窗大小切換側邊欄和底部導覽。不會更改頁面版面。")
        } else {
            ShellLayoutCopy("窗口布局", "自动", "宽版", "紧凑", "自动按窗口大小切换侧边栏和底部导航。不更改页面布局。")
        }
        "ja" -> ShellLayoutCopy("ウィンドウのレイアウト", "自動", "ワイド", "コンパクト", "自動はウィンドウの大きさに合わせてナビゲーションを切り替えます。ページの表示は変わりません。")
        "tr" -> ShellLayoutCopy("Pencere düzeni", "Otomatik", "Geniş", "Kompakt", "Otomatik, gezinmeyi pencerenin boyutuna göre değiştirir. Sayfa düzeni değişmez.")
        else -> ShellLayoutCopy("Window layout", "Automatic", "Wide", "Compact", "Automatic switches the navigation to fit your window. It doesn't change your page layout.")
    }
}

@Composable
internal fun DesktopShellLayoutControl() {
    val selected = DesktopShellLayoutPreference.mode
    val copy = shellLayoutCopy()
    val choices = listOf(
        DesktopShellLayoutMode.Automatic to copy.automatic,
        DesktopShellLayoutMode.Wide to copy.wide,
        DesktopShellLayoutMode.Compact to copy.compact,
    )
    val wide = MeloXSettingsRuntime.desktopLayoutEnabled
    val insets = if (wide) Modifier else Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
    Column(Modifier.fillMaxWidth().then(insets), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (wide) {
            DesktopSettingsPicker(copy.label, selected, choices, "setting-general_desktop_layout",
                onChange = DesktopShellLayoutPreference::select)
        } else {
            Text(copy.label, style = MaterialTheme.typography.bodyMedium)
            MeloXGlassSegmentedControl(
                items = choices.map { it.second },
                selectedIndex = choices.indexOfFirst { it.first == selected },
                onSelected = { index -> choices.getOrNull(index)?.first?.let(DesktopShellLayoutPreference::select) },
                modifier = Modifier.fillMaxWidth().selectableGroup(),
                tagPrefix = "setting-general_desktop_layout",
            )
        }
        Text(copy.notice, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, lineHeight = 16.sp)
    }
}
