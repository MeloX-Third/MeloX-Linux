package melox.platform

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopAudioOutputSelectionTest {
    @Test fun prefersSupportedExecutableOverEarlierSearchEntriesButSkipsDirectories() = inTemporaryRoot { root ->
        val earlier = File(root, "earlier").apply { mkdir() }
        val later = File(root, "later").apply { mkdir() }
        val invalid = File(earlier, "pavucontrol").apply { mkdir() }
        placeholder(earlier, "gnome-control-center")
        val search = listOf(earlier.absolutePath, later.absolutePath)

        assertTrue(invalid.isDirectory)
        assertEquals(listOf("gnome-control-center", "sound"), selectLinuxSystemAudioOutputCommand(search))

        placeholder(later, "pavucontrol")
        assertEquals(listOf("pavucontrol"), selectLinuxSystemAudioOutputCommand(search))
    }

    @Test fun selectsKdeOnlyWhenAvailableAndDoesNotInventAnAbsentCommand() = inTemporaryRoot { root ->
        val search = listOf(root.absolutePath, File(root, "missing").absolutePath)
        assertNull(selectLinuxSystemAudioOutputCommand(search))

        placeholder(root, "systemsettings")
        assertEquals(listOf("systemsettings", "kcm_pulseaudio"), selectLinuxSystemAudioOutputCommand(search))
        assertNull(selectLinuxSystemAudioOutputCommand(emptyList()))
    }

    private inline fun inTemporaryRoot(check: (File) -> Unit) {
        val root = Files.createTempDirectory("melox-audio-output-choice-").toFile()
        try { check(root) } finally { root.deleteRecursively() }
    }

    private fun placeholder(directory: File, name: String) {
        // Deliberately not a runnable program. Only filesystem selection is exercised.
        val file = File(directory, name).apply { writeText("MeloX command choice fixture\n") }
        assertTrue(file.setExecutable(true, true))
        assertTrue(file.canExecute())
    }
}
