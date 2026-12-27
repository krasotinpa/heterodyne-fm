package fm.heterodyne.app.test

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import fm.heterodyne.app.DownloadStore
import fm.heterodyne.app.sdrdiagnostics.exportSdrTrace
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SdrTraceExportTest {
    @Test fun staleTargetAndRevokedExportKeepOriginalsAndPublishedFiles() {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val directory = Files.createTempDirectory(cache.toPath(), "sdr-traces").toFile()
        try {
            val shown = directory.resolve("first.txt").apply { writeText("shown") }
            val next = directory.resolve("second.txt").apply { writeText("next") }
            var latest = next
            var allowed = true
            var beforeCopy = {}
            var duringCopy = {}
            var calls = 0
            val published = mutableListOf("previous")
            val store = object : DownloadStore {
                override fun write(name: String, copy: (OutputStream) -> Unit) {
                    calls++
                    beforeCopy()
                    val pending = object : ByteArrayOutputStream() {
                        override fun write(bytes: ByteArray, offset: Int, length: Int) {
                            super.write(bytes, offset, length)
                            duringCopy()
                        }
                    }
                    copy(pending)
                    published += pending.toString(Charsets.UTF_8.name())
                }
            }
            fun export() = exportSdrTrace(shown, store) { allowed && latest == shown }

            assertNull(export()) // The displayed target was already replaced before dispatch.
            assertEquals(0, calls)
            latest = shown
            beforeCopy = { latest = next }
            assertNull(export()) // The queued request lost its target before writing.
            latest = shown
            beforeCopy = {}
            duringCopy = { allowed = false }
            assertNull(export()) // Leaving the screen during IO prevents publication.
            assertEquals(listOf("previous"), published)
            assertEquals("shown", shown.readText())
            assertEquals("next", next.readText())

            allowed = true
            duringCopy = { throw IOException("fixture write failure") }
            assertThrows(IOException::class.java) { export() }
            assertEquals(listOf("previous"), published)
            assertEquals("shown", shown.readText())
            duringCopy = {}
            assertTrue(export()?.startsWith("Download/heterodyne-sdr6-pauses-") == true)
            assertEquals(listOf("previous", "shown"), published)
        } finally { directory.deleteRecursively() }
    }
}
