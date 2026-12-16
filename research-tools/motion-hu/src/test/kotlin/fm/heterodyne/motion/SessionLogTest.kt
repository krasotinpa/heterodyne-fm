package fm.heterodyne.motion

import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SessionLogTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun failedExportSurvivesRestartButNextSessionIsIndependent() {
        val log = SessionLog(folder.root)
        log.append(1, "START")
        log.append(2, "OWNER_P")
        log.append(3, "PAUSE")
        assertThrows(IOException::class.java) {
            log.export { throw IOException() }
        }
        val again = SessionLog(folder.root)
        assertEquals(log.name, again.name)
        again.append(4, "RESUME")
        val copy = ByteArrayOutputStream()
        val size = again.export { file -> file.inputStream().use { it.copyTo(copy) } }
        assertEquals(copy.size().toLong(), size)
        val lines = copy.toString("UTF-8").trim().lines()
        assertEquals(listOf("START","OWNER_P","PAUSE","RESUME"), lines.map { it.substringAfterLast(' ') })
        assertTrue(lines.all { "session=" in it && "utc=" in it && "elapsedNs=" in it })
        val next = SessionLog(folder.root)
        assertNotEquals(log.name, next.name)
        next.append(5, "START")
        next.export { assertFalse(it.readText().contains("OWNER_P")) }
    }

    @Test fun failedPublicationAfterEndCanOnlyRetryTheSameFinishedRecording() {
        val log = SessionLog(folder.root)
        log.append(1, "START")
        log.append(2, "END")
        assertThrows(IOException::class.java) { log.export { throw IOException() } }
        val recovered = SessionLog(folder.root)
        assertThrows(IllegalStateException::class.java) { recovered.append(3, "RECOVER") }
        recovered.export { file ->
            assertEquals(listOf("START", "END"), file.readLines().map { it.substringAfterLast(' ') })
        }
    }
}
