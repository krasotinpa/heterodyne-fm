package fm.heterodyne.sdrhu

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class ProbeJournalTest {
    @Test fun startupAndNegativePlugObservationSurviveReopeningAndCanBeCopied() {
        val context = RuntimeEnvironment.getApplication()
        ProbeJournal(context).append("START devices=0 candidates=0")
        ProbeJournal(context).append("OWNER_PLUGGED devices=0 candidates=0")
        val bytes = ByteArrayOutputStream()
        ProbeJournal(context).copyTo(bytes)
        val lines = bytes.toString("UTF-8").lineSequence().filter { it.isNotBlank() }.toList()
        assertEquals(2, lines.size)
        assertTrue(lines[0], Regex("""utc=\S+Z elapsedMs=\d+ START devices=0 candidates=0""").matches(lines[0]))
        assertTrue(lines[1], lines[1].endsWith("OWNER_PLUGGED devices=0 candidates=0"))
    }
}
