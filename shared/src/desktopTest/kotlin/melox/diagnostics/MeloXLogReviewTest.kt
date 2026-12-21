package melox.diagnostics

import java.nio.file.Files
import kotlin.test.*

class MeloXLogReviewTest {
    @Test fun reviewIsBoundedRedactedAndExportsOnlyTheFrozenSnapshot() {
        val temp = Files.createTempDirectory("melox-frozen-review").toFile()
        try {
            repeat(407) { MeloXProcessLogs.append("INFO", "fixture", "original ring record $it") }
            repeat(50) { MeloXProcessLogs.append("INFO", "fixture", "高".repeat(4020)) }
            MeloXProcessLogs.append("INFO", "fixture", "token test: https://user:synthetic-private@fixture.invalid/song?secret=value")
            MeloXProcessLogs.append("INFO", "fixture", "Authorization: Bearer synthetic-private")
            MeloXProcessLogs.append("INFO", "fixture", "reviewed-original-marker")
            val sample = MeloXLogExporter.previewRecentLogs()
            assertEquals(MeloXProcessLogs.Capacity, sample.retainedEntries)
            assertTrue(sample.truncated)
            val body = sample.entries.joinToString("\n", postfix = "\n")
            assertTrue(body.toByteArray(Charsets.UTF_8).size <= MeloXLogExporter.PreviewBudgetBytes)
            assertTrue(body.contains("reviewed-original-marker"))
            assertContains(body, "fixture.invalid/<redacted>")
            assertFalse(body.contains("synthetic-private"))
            MeloXProcessLogs.append("INFO", "fixture", "unreviewed-new-entry")
            val output = temp.resolve("preview.txt")
            val result = MeloXLogExporter.exportReviewedLogs(output, sample)
            assertEquals(sample.entries.size, result.lineCount)
            assertEquals(output, result.outputFile)
            assertEquals(listOf("preview.txt"), temp.list().orEmpty().sorted())
            val payload = output.readText()
            assertTrue(payload.endsWith(body))
            assertFalse(payload.contains("unreviewed-new-entry"))
            assertFalse(payload.contains("synthetic-private"))
        } finally { temp.deleteRecursively() }
    }

    @Test fun exporterRejectsExistingRegularFilesAndLinksWithoutTouchingEitherTarget() {
        val folder = Files.createTempDirectory("melox-readonly-logs").toFile()
        try {
            val review = MeloXLogExporter.previewRecentLogs()
            val original = folder.resolve("mine.txt").apply { writeText("synthetic existing file") }
            assertFailsWith<MeloXLogDestinationExistsException> { MeloXLogExporter.exportReviewedLogs(original, review) }
            assertEquals("synthetic existing file", original.readText())
            val link=folder.resolve("link.txt")
            val absent=folder.resolve("absent.txt")
            if (runCatching { Files.createSymbolicLink(link.toPath(), absent.toPath()) }.isSuccess) {
                assertFailsWith<MeloXLogDestinationExistsException> { MeloXLogExporter.exportReviewedLogs(link, review) }
                assertTrue(Files.isSymbolicLink(link.toPath()))
                assertFalse(absent.exists())
            }
            val existingLink = folder.resolve("existing-link.txt")
            if (runCatching { Files.createSymbolicLink(existingLink.toPath(), original.toPath()) }.isSuccess) {
                assertFailsWith<MeloXLogDestinationExistsException> { MeloXLogExporter.exportReviewedLogs(existingLink, review) }
                assertEquals("synthetic existing file", original.readText())
                assertTrue(Files.isSymbolicLink(existingLink.toPath()))
            }
            assertTrue(folder.list().orEmpty().none { it.endsWith(".tmp") })
        } finally { folder.deleteRecursively() }
    }
}
