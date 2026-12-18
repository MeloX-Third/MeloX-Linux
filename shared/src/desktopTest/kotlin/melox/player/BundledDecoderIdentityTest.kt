package melox.player

import java.io.ByteArrayInputStream
import org.json.JSONObject
import kotlin.test.*

class BundledDecoderIdentityTest {
    private fun recorded(name: String, bytes: ByteArray, magic: String): String = JSONObject().put(name,
        JSONObject().put("size", bytes.size).put("magic", magic).put("sha256",
            java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })).toString()

    @Test fun declaredSizesHashesAndMagicMustAllMatch() {
        val elf = byteArrayOf(0x7f, 69, 76, 70, 0, 9)
        val pe = byteArrayOf(77, 90, 0, 0)
        val observed = BundledDecoderIdentity.observe(ByteArrayInputStream(elf))
        val correct = recorded("ffmpeg", elf, "ELF")
        assertTrue(BundledDecoderIdentity.matches("decoder/ffmpeg", observed, correct))
        assertTrue(BundledDecoderIdentity.matches("decoder/ffmpeg.exe", BundledDecoderIdentity.observe(pe.inputStream()), recorded("ffmpeg.exe", pe, "PE")))
        assertFalse(BundledDecoderIdentity.matches("decoder/ffmpeg", observed, recorded("ffmpeg", elf, "PE")))
        assertFalse(BundledDecoderIdentity.matches("decoder/ffmpeg", observed, recorded("ffmpeg", elf.copyOf(5), "ELF")))
        assertFalse(BundledDecoderIdentity.matches("decoder/ffmpeg", observed, recorded("ffmpeg", elf.copyOf().also { it[5] = 8 }, "ELF")))
        assertFalse(BundledDecoderIdentity.matches("decoder/ffmpeg", observed, "{}"))
    }

    @Test fun placeholderIsNotADecoderAndNeverExtracted() {
        val placeholder = "version https://git-lfs.github.com/spec/v1\n".toByteArray()
        val manifest = recorded("ffmpeg", placeholder, "ELF")
        val loader = object: ClassLoader(null) {
            override fun getResourceAsStream(name: String) = when(name) {
                "decoder/ffmpeg" -> placeholder.inputStream()
                "decoder/manifest.json" -> manifest.byteInputStream()
                else -> null
            }
        }
        val prior = System.getProperty("java.io.tmpdir")
        val dir = java.nio.file.Files.createTempDirectory("decoder-bundle-check").toFile()
        try {
            System.setProperty("java.io.tmpdir", dir.path)
            assertNull(FfmpegLocator.extract("decoder/ffmpeg", loader))
            assertTrue(dir.list().isNullOrEmpty())
        } finally {
            System.setProperty("java.io.tmpdir", prior)
            dir.delete()
        }
    }
}
