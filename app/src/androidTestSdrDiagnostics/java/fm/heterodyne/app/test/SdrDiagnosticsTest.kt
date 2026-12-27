package fm.heterodyne.app.test

import android.Manifest
import android.os.Bundle
import android.content.ContentUris
import android.provider.MediaStore
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import fm.heterodyne.app.MainActivity
import fm.heterodyne.ui.contract.Admission
import fm.heterodyne.ui.contract.Connection
import fm.heterodyne.ui.contract.PlaybackStatus
import fm.heterodyne.ui.contract.RadioAction
import fm.heterodyne.ui.contract.ScreenMode
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SdrDiagnosticsTest {
    companion object {
        @BeforeClass @JvmStatic fun grantVirtualLocationPermission() {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val pkg = instrumentation.targetContext.packageName
            for (permission in listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)) {
                instrumentation.uiAutomation.grantRuntimePermission(pkg, permission)
            }
        }
    }

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun timedOutStopPersistsPartialTraceAndOpenReadGap() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = context.applicationContext as SdrDiagnosticsEmulatorApplication
        val traces = File(context.filesDir, "sdr-audio")
        val previous = traces.list().orEmpty().toSet()
        compose.waitUntil(15_000) { app.radio.state.value.receiver.connection == Connection.Observing }
        if (app.radio.state.value.mode != ScreenMode.Parking)
            assertEquals(Admission.Accepted, runBlocking { app.radio.dispatch(RadioAction.EnterParking) })
        compose.onNodeWithText("Режим B45T+R").performClick()
        assertEquals(Admission.Accepted, runBlocking { app.radio.dispatch(RadioAction.ExitParking) })
        assertEquals(Admission.Accepted, runBlocking { app.radio.dispatch(RadioAction.TuneFrequency(90200)) })
        compose.waitUntil(15_000) { app.radio.state.value.playback.status == PlaybackStatus.Playing }
        android.os.SystemClock.sleep(700)
        app.delayNextReadMillis.set(3_800L)
        compose.waitUntil(2_000) { app.delayNextReadMillis.get() == 0L }
        android.os.SystemClock.sleep(700)
        assertEquals(Admission.Accepted, runBlocking { app.radio.dispatch(RadioAction.Stop) })
        compose.waitUntil(8_000) { traces.list().orEmpty().any { it.endsWith(".txt") && it !in previous } }
        val report = traces.listFiles().orEmpty().single { it.extension == "txt" && it.name !in previous }.readText()
        assertTrue(report.contains("state=Failed failure=Audio stop timeout"))
        assertTrue(report.contains("stop_join_ns=0"))
        assertTrue(report.contains("pcm_produced=null accepted=null"))
        assertTrue(Regex("open_read_gap_ns=(\\d+)").find(report)!!.groupValues[1].toLong() > 100_000_000L)
    }

    @Test fun bothModesStopAndAResumesWithSeparateCompleteTraces() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val app = context.applicationContext as SdrDiagnosticsEmulatorApplication
        val traces = File(context.filesDir, "sdr-audio")
        compose.waitUntil(15_000) { app.radio.state.value.receiver.connection == Connection.Observing }
        for (mode in listOf("A", "B45T+R", "A")) {
            if (app.radio.state.value.mode != ScreenMode.Parking)
                assertEquals(Admission.Accepted, runBlocking { app.radio.dispatch(RadioAction.EnterParking) })
            val previous = traces.list().orEmpty().toSet()
            compose.onNodeWithText(if (mode == "A") "Режим A" else "Режим B45T+R").performClick()
            compose.onNodeWithText("Выбран $mode").assertExists()
            assertEquals(Admission.Accepted, runBlocking { app.radio.dispatch(RadioAction.ExitParking) })
            assertEquals(Admission.Accepted, runBlocking { app.radio.dispatch(RadioAction.TuneFrequency(90200)) })
            compose.waitUntil(15_000) { app.radio.state.value.playback.status == PlaybackStatus.Playing }
            assertEquals(Admission.Accepted, runBlocking { app.radio.dispatch(RadioAction.EnterParking) })
            compose.onNodeWithText("Режим A").assertIsNotEnabled()
            compose.onNodeWithText("Режим B45T+R").assertIsNotEnabled()
            assertEquals(Admission.Accepted, runBlocking { app.radio.dispatch(RadioAction.ExitParking) })
            // Observe actual positive head position and sustained writes, then use ordinary Stop.
            android.os.SystemClock.sleep(1000)
            if (mode == "B45T+R") app.delayNextReadMillis.set(600)
            android.os.SystemClock.sleep(1000)
            assertEquals(Admission.Accepted, runBlocking { app.radio.dispatch(RadioAction.Stop) })
            compose.waitUntil(15_000) {
                traces.list().orEmpty().any { it.endsWith(".txt") && it !in previous }
            }
            assertEquals(Admission.Accepted, runBlocking { app.radio.dispatch(RadioAction.EnterParking) })
            val file = traces.listFiles().orEmpty().single { it.name.endsWith(".txt") && it.name !in previous }
            compose.waitUntil(15_000) { compose.onAllNodesWithText("Последняя трасса · ${file.name}").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Экспортировать трассу в Download").performClick()
            compose.waitUntil(15_000) {
                compose.onAllNodesWithText("Download/heterodyne-sdr6-pauses-", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val exported = context.contentResolver.query(collection, arrayOf("_id", "is_pending"),
                "_display_name LIKE ?", arrayOf("heterodyne-sdr6-pauses-%-${file.name}"), null)!!.use { rows ->
                assertTrue(rows.moveToFirst())
                assertEquals(0, rows.getInt(1))
                ContentUris.withAppendedId(collection, rows.getLong(0))
            }
            val report = context.contentResolver.openInputStream(exported)!!.bufferedReader().use { it.readText() }
            assertEquals(file.readText(), report)
            assertTrue(report.contains("\nmode=$mode\n"))
            assertTrue(report.contains("state=Stopped failure=none"))
            val rows = report.lineSequence().map { it.split(',') }
            assertEquals("48000", rows.first { it[0] == "track_open" }[3])
            assertTrue(rows.first { it[0] == "play" }[3].toLong() in 24_000L..25_247L)
            assertTrue(rows.any { it[0] == "write" })
            assertTrue(rows.any { it[0] == "track_depth" && it[4].toLong() > 0L })
            assertTrue(report.contains("\nusb_read,"))
            assertTrue(report.contains("\npublish,"))
            assertTrue(report.contains("\niq_end,"))
            assertTrue(report.contains(" iq_nice=0\n"))
            assertTrue(report.contains("lost_audio_rows=0 lost_iq_rows=0"))
            val balance = Regex("pcm_produced=(\\d+) accepted=(\\d+) ring=(\\d+) pending=(\\d+) dropped=(\\d+)")
                .find(report)!!.groupValues.drop(1).map(String::toLong)
            assertTrue(balance[1] > 24_000L)
            assertEquals(0L, balance.last())
            assertEquals(balance.first(), balance.drop(1).sum())
            val waits = report.lineSequence().count { it.startsWith("reserve_wait,") }
            if (mode == "A") assertEquals(0, waits) else {
                assertTrue(waits > 0)
                assertTrue(rows.any { it[0] == "gap" && it[3].toLong() > 100_000_000L })
                assertTrue(report.contains("\nsample_ns="))
            }
            instrumentation.sendStatus(0, Bundle().apply {
                putString("stream", "SDR6_AUDIO $mode $balance reserve_waits=$waits\n" +
                    report.lineSequence().take(9).joinToString("\n") + "\n")
            })
        }
    }
}
