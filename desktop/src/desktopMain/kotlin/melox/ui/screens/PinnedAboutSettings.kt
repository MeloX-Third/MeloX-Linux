package melox.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.swing.Swing
import melox.MeloXBuildConfig
import melox.diagnostics.MeloXLogDestinationExistsException
import melox.diagnostics.MeloXLogExporter
import melox.diagnostics.MeloXLogReview
import melox.diagnostics.MeloXProcessLogs
import melox.network.*
import melox.update.DesktopReleaseChecker
import melox.update.DesktopStableRelease
import melox.ui.legal.pinnedString
import melox.ui.glass.MeloXGlassDialog
import androidx.compose.ui.input.key.*
import java.net.URI
import okhttp3.Request
import org.json.JSONObject

internal fun settingsGithubSource(source: MeloXGitHubSource) = pinnedString("settings_about_source_" + when (source) {
    MeloXGitHubSource.Auto -> "auto"; MeloXGitHubSource.GitHubDoh -> "doh"; MeloXGitHubSource.GhFast -> "ghfast"
    MeloXGitHubSource.GhProxy -> "ghproxy"; MeloXGitHubSource.GhProxyOrg -> "ghproxy_org"
})

@Composable
internal fun PinnedAboutSettings() {
    val routing = remember { MeloXGitHubRouting() }
    val scope = rememberCoroutineScope()
    var source by remember { mutableStateOf(routing.selectedSource()) }
    var status by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    var logViewer by remember { mutableStateOf<MeloXLogReview?>(null) }
    var logReview by remember { mutableStateOf<MeloXLogReview?>(null) }
    var logStatus by remember { mutableStateOf<String?>(null) }
    var exporting by remember { mutableStateOf(false) }
    var release by remember { mutableStateOf<DesktopStableRelease?>(null) }
    var dev by remember { mutableStateOf<JSONObject?>(null) }
    val installedRelease = MeloXBuildConfig.DESKTOP_RELEASE_VERSION
    val platform = MeloXBuildConfig.DESKTOP_PLATFORM
    val checker = remember { DesktopReleaseChecker() }
    val commit = melox.MeloXBuildConfig.BUILD_COMMIT
    fun browse(url: String) {
        runCatching { java.awt.Desktop.getDesktop().browse(URI(url)) }.onFailure { status = it.message ?: pinnedString("settings_about_open_link_failed") }
    }
    suspend fun github(path: String): String = withContext(Dispatchers.IO) {
        var failure: Exception? = null
        for (route in routing.candidates()) {
            try {
                val request = Request.Builder().url(routing.routedUrl(route, "${platform.repositoryApi}/$path"))
                    .header("Accept", "application/vnd.github+json").header("User-Agent", platform.repo).build()
                return@withContext routing.client(route).newCall(request).execute().use { response ->
                    check(response.isSuccessful) { "GitHub HTTP ${response.code}" }
                    requireNotNull(response.body).string()
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (e: Exception) { failure = e }
        }
        throw failure ?: java.io.IOException("No GitHub route")
    }
    if (melox.settings.MeloXSettingsRuntime.desktopLayoutEnabled) {
        melox.ui.desktop.DesktopSettingsButton("MeloX", Modifier.testTag("about-build")) { melox.ui.desktop.MeloXDesktopToolWindows.show(melox.ui.desktop.DesktopTool.About) }
    } else SettingsGlassGroup {
        Column(Modifier.padding(18.dp).testTag("about-build")) {
            Text(platform.projectName, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text(if (installedRelease == null) pinnedString("desktop_update_unversioned")
                else pinnedString("desktop_update_version", installedRelease), Modifier.padding(top = 7.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = .62f))
            Text(pinnedString("settings_about_maintainer"), Modifier.padding(top = 14.dp), fontWeight = FontWeight.SemiBold)
            Text(pinnedString("settings_about_upstream"), Modifier.padding(top = 5.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = .58f))
        }
    }
    Spacer(Modifier.height(10.dp))
    SettingsGlassGroup { AboutSponsorsContent() }
    Spacer(Modifier.height(14.dp))
    var showBuildNotes by remember { mutableStateOf(false) }
    SettingsActionButton(pinnedString("desktop_build_notes_title"), Modifier.testTag("about-open-build-notes")) {
        showBuildNotes = true
    }
    if (showBuildNotes) InstalledBuildNotes(installedRelease) { showBuildNotes = false }
    Spacer(Modifier.height(10.dp))
    Text(pinnedString("desktop_update_manual_note"), Modifier.padding(horizontal = 6.dp),
        fontSize = 12.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .58f))
    Spacer(Modifier.height(20.dp))
    SettingsGlassGroup {
        SettingsChoice("settings_about_github_source", "github_source", source, MeloXGitHubSource.entries.map { it to settingsGithubSource(it) }) {
            source = it; routing.selectSource(it)
        }
    }
    Text(routing.effectiveRoute()?.takeIf { source == MeloXGitHubSource.Auto }?.let {
        pinnedString("settings_about_source_selected", settingsGithubSource(it.source), it.latencyMs)
    } ?: pinnedString("settings_about_source_auto_note"), Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
        fontSize = 12.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .5f))
    SettingsActionButton(pinnedString(if (checking) "settings_about_checking" else "settings_about_check_update"), Modifier.testTag("about-check-release"), enabled = !checking) {
        scope.launch {
            checking = true
            release = null
            status = null
            try {
                val result = checker.check(platform, installedRelease).presentation()
                release = result.release
                status = result.text
            } finally { checking = false }
        }
    }
    Spacer(Modifier.height(20.dp))
    Text(pinnedString("settings_about_dev_commit", commit.take(7)), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .42f))
    SettingsActionButton(pinnedString("settings_about_check_dev"), Modifier.testTag("about-check-dev"), enabled = !checking) {
        scope.launch {
            checking = true
            runCatching { JSONObject(github("commits/main")) }.onSuccess {
                dev = it
                status = if (it.getString("sha") == commit) pinnedString("settings_about_dev_current", commit.take(7))
                else pinnedString("settings_about_dev_new", it.getString("sha").take(7), it.getJSONObject("commit").getString("message"))
            }.onFailure { status = it.message ?: pinnedString("settings_about_dev_failed") }
            checking = false
        }
    }
    dev?.takeIf { it.optString("sha") != commit }?.let {
        Spacer(Modifier.height(10.dp))
        Text(pinnedString("settings_about_dev_detail", it.getString("sha").take(7), it.getJSONObject("commit").getJSONObject("author").optString("name"),
            it.getJSONObject("commit").getString("message")), Modifier.padding(top = 8.dp), fontSize = 12.sp, lineHeight = 18.sp)
    }
    status?.let { Text(it, Modifier.padding(top = 10.dp), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .58f)) }
    release?.let {
        Spacer(Modifier.height(10.dp))
        SettingsActionButton(pinnedString("settings_about_open_release", it.tag), Modifier.testTag("about-open-release")) { browse(it.page) }
    }
    Spacer(Modifier.height(24.dp))
    var showPlayerRestore by remember { mutableStateOf(false) }
    SettingsActionButton(pinnedString("settings_about_restore_player"), Modifier.testTag("about-restore-player")) {
        showPlayerRestore = true
    }
    if (showPlayerRestore) RestorePlayerSettingsConfirmation(
        onDismiss = { showPlayerRestore = false },
        onRestored = { status = pinnedString("settings_about_restored") },
    )
    Spacer(Modifier.height(14.dp))
    SettingsGlassGroup {
        Column(Modifier.padding(16.dp)) {
            Text(pinnedString("settings_about_licenses_title"), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Text(pinnedString("settings_about_licenses_body"), Modifier.padding(top = 10.dp), fontSize = 13.sp, lineHeight = 20.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .62f))
        }
    }
    Spacer(Modifier.height(14.dp))
    listOf("github" to platform.repositoryUrl, "ios" to "https://github.com/youshen2/MeloX",
        "upstream_licenses" to "https://github.com/youshen2/MeloX/blob/main/MeloX/Features/Legal/ProjectLicensesView.swift",
        "qq_group" to "https://qm.qq.com/q/wbhFQxj7mo", "sponsor" to "https://ifdian.net/a/lladlam").forEachIndexed { index, (label, url) ->
        if (index > 0) Spacer(Modifier.height(10.dp))
        SettingsActionButton(pinnedString("settings_about_$label"), Modifier.testTag("about-open-$label")) { browse(url) }
    }
    Spacer(Modifier.height(10.dp))
    logStatus?.let {
        Text(it, Modifier.testTag("about-log-export-status").padding(top = 8.dp),
            fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .75f))
    }
    SettingsActionButton(pinnedString("desktop_log_view_action"), Modifier.testTag("about-view-recent-logs")) {
        logViewer = MeloXLogExporter.previewRecentLogs()
    }
    logViewer?.let { snapshot ->
        RecentProcessLogsViewer(snapshot) { logViewer = null }
    }
    Spacer(Modifier.height(10.dp))
    SettingsActionButton(
        pinnedString(if (exporting) "settings_about_exporting" else "settings_about_log_review_action"),
        Modifier.testTag("about-export-logs"),
        enabled = !exporting,
    ) {
        logStatus = null
        logReview = MeloXLogExporter.previewRecentLogs()
    }
    logReview?.let { reviewed ->
        MeloXGlassDialog(true, onDismiss = { logReview = null }, modifier = Modifier.testTag("about-log-export-info")) {
            Text(pinnedString("settings_about_log_review_title"), style = MaterialTheme.typography.titleMedium)
            RecentProcessLogEntries(reviewed)
            logStatus?.let { Text(it, Modifier.testTag("about-log-retry-status")) }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SettingsActionButton(pinnedString("action_cancel"), Modifier.weight(1f).testTag("about-export-cancel")) { logReview = null }
                SettingsActionButton(pinnedString("settings_about_log_review_save"), Modifier.weight(1f).testTag("about-log-review-save")) {
                    logReview = null
                    logStatus = null
                    exporting = true
                    scope.launch {
                        try {
                            val selected = withContext(Dispatchers.Swing) {
                                val chooser = javax.swing.JFileChooser().apply {
                                    selectedFile = java.io.File("MeloX-logs-${System.currentTimeMillis()}.txt")
                                }
                                val window = java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow
                                if (chooser.showSaveDialog(window) == javax.swing.JFileChooser.APPROVE_OPTION) chooser.selectedFile else null
                            }
                            if (selected != null) {
                                val result = withContext(Dispatchers.IO) { MeloXLogExporter.exportReviewedLogs(selected, reviewed) }
                                logStatus = pinnedString("settings_about_log_review_saved", result.lineCount)
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: MeloXLogDestinationExistsException) {
                            logStatus = pinnedString("settings_about_log_review_exists")
                            logReview = reviewed
                        } catch (_: Exception) {
                            logStatus = pinnedString("settings_about_log_review_failed")
                            logReview = reviewed
                        } finally {
                            exporting = false
                        }
                    }
                }
            }
        }
    }
}

/** Bundled desktop notes. This path does not query GitHub, open a browser, or infer a release version. */
@Composable
internal fun InstalledBuildNotes(installedRelease: String?, dismiss: () -> Unit) {
    val title = pinnedString("desktop_build_notes_title")
    val owner = remember { java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow }
    val scale = androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceIn(1f, 2f)
    androidx.compose.ui.window.DialogWindow(
        onCloseRequest = dismiss, title = title, resizable = true,
        state = androidx.compose.ui.window.rememberDialogState(width = 416.dp, height = (354 * scale).coerceAtMost(620f).dp),
        onPreviewKeyEvent = {
            if (it.key == Key.Escape && it.type == KeyEventType.KeyUp) { dismiss(); true } else false
        },
    ) {
        LaunchedEffect(owner) { if (owner != null) window.setLocationRelativeTo(owner) }
        androidx.compose.material3.Surface(Modifier.fillMaxSize().testTag("about-build-notes")) {
            Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(if (installedRelease == null) pinnedString("desktop_update_unversioned")
                    else pinnedString("desktop_update_version", installedRelease),
                    Modifier.testTag("about-build-notes-version"), style = MaterialTheme.typography.labelLarge)
                LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag("about-build-notes-list"),
                    verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    items(listOf("downloads", "player", "search", "local"), key = { it }) { id ->
                        Text(pinnedString("desktop_build_notes_" + id),
                            Modifier.testTag("about-build-note-" + id), style = MaterialTheme.typography.bodyMedium)
                    }
                }
                SettingsActionButton(pinnedString("desktop_build_notes_done"), Modifier.fillMaxWidth().testTag("about-build-notes-close"), onClick = dismiss)
            }
        }
    }
}


/** The viewer has no save callback, file chooser or access to persisted diagnostics. */
@Composable
private fun RecentProcessLogsViewer(snapshot: MeloXLogReview, dismiss: () -> Unit) {
    val title = pinnedString("desktop_log_view_title")
    val owner = remember { java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow }
    androidx.compose.ui.window.DialogWindow(
        onCloseRequest = dismiss, title = title, resizable = true,
        state = androidx.compose.ui.window.rememberDialogState(width = 510.dp, height = 472.dp),
        onPreviewKeyEvent = {
            if (it.key == Key.Escape && it.type == KeyEventType.KeyUp) { dismiss(); true } else false
        },
    ) {
        LaunchedEffect(owner) { if (owner != null) window.setLocationRelativeTo(owner) }
        androidx.compose.material3.Surface(Modifier.fillMaxSize().testTag("about-log-view")) {
            Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    RecentProcessLogEntries(snapshot, readOnly = true)
                }
                SettingsActionButton(pinnedString("desktop_log_view_done"), Modifier.fillMaxWidth().testTag("about-log-view-done"), onClick = dismiss)
            }
        }
    }
}

@Composable
private fun RecentProcessLogEntries(reviewed: MeloXLogReview, readOnly: Boolean = false) {
    Text(pinnedString("settings_about_log_review_scope", MeloXProcessLogs.Capacity, MeloXLogExporter.PreviewBudgetBytes / 1024),
        fontSize = 13.sp, lineHeight = 19.sp)
    Text(pinnedString("settings_about_log_review_count", reviewed.entries.size, reviewed.retainedEntries),
        Modifier.testTag("about-log-review-count"), fontSize = 13.sp)
    if (reviewed.truncated) Text(pinnedString(if (readOnly) "desktop_log_view_truncated" else "settings_about_log_review_truncated"),
        Modifier.testTag("about-log-review-truncated"), fontSize = 13.sp)
    if (reviewed.entries.isEmpty()) Text(pinnedString("settings_about_log_review_empty"),
        Modifier.testTag("about-log-review-empty"), fontSize = 13.sp)
    else {
        val scroll = rememberLazyListState(initialFirstVisibleItemIndex = reviewed.entries.lastIndex)
        LazyColumn(
            Modifier.fillMaxWidth().height(212.dp).testTag("about-log-review-entries"),
            state = scroll,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(vertical = 6.dp),
        ) {
            items(reviewed.entries) { entry ->
                Text(entry, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp)
            }
        }
    }
}
