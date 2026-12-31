package fm.heterodyne.app.qualitywizard

import android.Manifest
import android.content.ContentUris
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import fm.heterodyne.app.MainActivity
import fm.heterodyne.ui.contract.Admission
import fm.heterodyne.ui.contract.Connection
import fm.heterodyne.ui.contract.PlaybackStatus
import fm.heterodyne.ui.contract.RadioAction
import fm.heterodyne.ui.contract.ReceiverId
import fm.heterodyne.ui.contract.ScreenMode
import fm.heterodyne.ui.contract.SettingChange
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipInputStream
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WizardEmulatorTest {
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
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val app get() = context.applicationContext as WizardEmulatorApplication
    private val session get() = compose.runOnIdle { checkNotNull(app.wizard.session) }

    @Test fun moduleRatingPrecedesTechnicalFieldsAndTheCompletedSeriesCanBeRepeatedOnSdr() {
        if (app.radio.state.value.mode != ScreenMode.Parking) dispatch(RadioAction.EnterParking)
        selectReceiver(WizardReceiver.Module)
        dispatch(RadioAction.ExitParking)
        dispatch(RadioAction.Start)
        compose.waitUntil(15_000) {
            app.radio.state.value.playback.status == PlaybackStatus.Playing &&
                app.radio.state.value.tuning.confirmed?.frequencyKhz == 90200
        }
        openWizard()
        compose.runOnIdle {
            app.wizard.create(Stage.City, WizardReceiver.Sdr)
            assertFalse(app.wizard.busy)
            assertNull(app.wizard.session)
        }
        click("Начать · Город")
        waitText("Шаг 1 из", exact = false)
        compose.runOnIdle { assertNull(app.radio.state.value.tuning.rds) }
        click("У бокового стекла")
        click("Настроить и записать 30 с")
        compose.waitUntil(45_000) { app.wizard.session?.pending != null && !app.wizard.measuring }
        waitText("Как звучал эфир?")
        val first = checkNotNull(session.pending)
        assertEquals(CaptureEnd.Complete, first.boundary)
        compose.onNodeWithText("Не подтверждено", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Поле +7", substring = true).assertDoesNotExist()
        click("Чистый звук")
        click("Станция присутствует")
        click("Узнал Станцию на слух")
        click("Сохранить оценку")
        waitText("Сообщение Super Radio (Не подтверждено) · FIXTURE MESSAGE")
        waitText("Поле +7 · 40 (без единиц)")
        click("Следующий шаг")
        waitText("Шаг 2 из", exact = false)
        while (session.next != null) {
            val before = session
            val step = checkNotNull(before.next)
            compose.runOnIdle { app.wizard.skip(before.id, step, step.antenna, "", null) }
            compose.waitUntil(10_000) { app.wizard.session?.next != step }
        }
        val id = session.id
        click("Экспортировать ZIP в Download")
        waitText("Download/heterodyne-fm-rx-$id", exact = false)
        val archive = download(id, "rx")
        val frames = archive.getValue("rx/${first.id}.jsonl").toString(Charsets.UTF_8)
            .lineSequence().filter { it.isNotBlank() }.map(::JSONObject).toList()
        assertTrue(frames.any { it.optString("phase") == "Confirmation" })
        assertTrue(frames.any { it.optInt("attributed_khz") == 90300 && it.optInt("byte7") == 40 })
        assertFalse(archive.keys.any { it.endsWith(".cu8") })
        click("К радио")
        dispatch(RadioAction.ExitParking)
        dispatch(RadioAction.Stop)
        dispatch(RadioAction.EnterParking)
        selectReceiver(WizardReceiver.Sdr)
        openWizard()
        click(id.take(8), exact = false)
        click("Повторить эту серию на SDR6 V4")
        waitText("Антенна · У бокового стекла")
        assertEquals(id, session.pairedSessionId)
        assertEquals(PairedStep(90300, Antenna.SideWindow), session.pairedSteps.values.single())
        assertEquals(WizardReceiver.Sdr, session.receiver)
        val pairId = session.id
        click("К радио")
        startRadio()
        openWizard()
        click(pairId.take(8), exact = false)
        click("Настроить и записать 30 с")
        compose.waitUntil(45_000) { app.wizard.session?.pending != null && !app.wizard.measuring }
        val sdr = checkNotNull(session.pending)
        assertEquals(CaptureEnd.Complete, sdr.boundary)
        assertEquals(Antenna.SideWindow, sdr.antenna)
        click("Не уверен", first = true)
        click("Сохранить оценку")
        click("Следующий шаг")
        click("Экспортировать ZIP в Download")
        waitText("Download/heterodyne-fm-iq-$pairId", exact = false)
        val pairedArchive = download(pairId)
        assertEquals(14_400_000, pairedArchive.getValue("rx/${sdr.id}.cu8").size)
        assertEquals(id, JSONObject(pairedArchive.getValue("session.json").toString(Charsets.UTF_8)).getString("paired_session_id"))
    }

    @Test fun liveRecordingIsRatedRepeatedAndExportedThroughMediaStore() {
        startRadio()
        openWizard()
        click("Начать · Город")
        click("Настроить и записать 10 с")
        waitText("Как звучал эфир?")
        val first = checkNotNull(session.pending)
        assertEquals(CaptureEnd.Complete, first.boundary)
        compose.onNodeWithText("Пар на границе амплитуды", substring = true).assertDoesNotExist()
        click("Чистый звук")
        click("Станция присутствует")
        click("Узнал Станцию на слух")
        click("Сохранить оценку")
        waitText("Пар на границе амплитуды", exact = false)
        click("Повторить измерение")
        waitText("Шаг 1 из", exact = false)
        click("90,4 МГц")
        waitText("Подтверждённая частота 90,4 МГц.")
        click("Настроить и записать 10 с")
        waitForCaptureProgress()
        click("Прервать запись")
        waitText("Как звучал эфир?")
        val repeated = checkNotNull(session.pending)
        assertNotEquals(first.id, repeated.id)
        assertEquals(CaptureEnd.Cancelled, repeated.boundary)
        assertTrue(checkNotNull(repeated.bytes) in 1 until 4_800_000)
        click("Не уверен", first = true)
        click("Сохранить оценку")
        waitText("Запись остановлена.")
        click("Экспортировать ZIP в Download")
        val id = session.id
        waitText("Download/heterodyne-fm-iq-$id", exact = false)
        val archive = download(id)
        val capture = archive.getValue("rx/${first.id}.cu8")
        assertEquals(4_800_000, capture.size)
        assertArrayEquals(byteArrayOf(0, -1, 126, 126), capture.copyOf(4))
        assertEquals(repeated.bytes, archive.getValue("rx/${repeated.id}.cu8").size.toLong())
        val record = JSONObject(archive.getValue("session.json").toString(Charsets.UTF_8)).getJSONArray("attempts").getJSONObject(0)
        assertEquals("Repeat", record.getString("decision"))
        assertEquals(90300, record.getJSONObject("capture").getInt("confirmed_khz"))
        assertEquals(64, record.getJSONObject("capture").getString("sha256").length)
    }

    @Test fun recreatingDuringLiveCapturePreservesItsPrefixAndRejectsAnOldScreenAction() {
        startRadio()
        openWizard()
        click("Начать · Загородная точка")
        waitText("Шаг 1 из", exact = false)
        val oldScreen = session
        click("Настроить и записать 10 с")
        waitForCaptureProgress()
        compose.activityRule.scenario.recreate()
        openWizard()
        click("Открыть · Загородная точка", exact = false)
        waitText("Как звучал эфир?")
        val interrupted = checkNotNull(session.pending)
        assertEquals(CaptureEnd.Cancelled, interrupted.boundary)
        assertTrue(checkNotNull(interrupted.bytes) in 1 until 4_800_000)
        click("Не уверен", first = true)
        click("Сохранить оценку")
        waitText("Запись остановлена.")
        click("Не удалось воспроизвести условие")
        waitText("Шаг 2 из", exact = false)
        compose.runOnIdle {
            val commands = app.transitions.get()
            app.wizard.listen(oldScreen, 90300, 90400)
            assertFalse(app.wizard.busy)
            assertEquals(commands, app.transitions.get())
            app.module.updateDriving(true)
            try {
                assertFalse(app.radio.tuneForSdrMeasurement(90400, 90300, null, { true }) {})
            } finally { app.module.updateDriving(false) }
        }
    }

    @After fun resetReferenceTone() { app.playReferenceTone = false }

    @Test fun sdrContinuesThroughHomeAndLogsBothVisibilityChanges() {
        app.playReferenceTone = true
        startRadio()
        compose.waitUntil(5_000) { app.module.audioCounters.bytes >= 96_000 }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val scenario = compose.activityRule.scenario
        fun shell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand(command),
        ).bufferedReader().use { it.readText() }
        fun observe(phase: String, expectedState: Lifecycle.State) {
            compose.waitUntil(5_000) { scenario.state == expectedState }
            val before = app.module.audioCounters
            instrumentation.sendStatus(0, Bundle().apply { putString("stream", "SDR6_HOME_BEGIN $phase\n") })
            SystemClock.sleep(3_000)
            val after = app.module.audioCounters
            assertEquals(expectedState, scenario.state)
            instrumentation.sendStatus(0, Bundle().apply {
                putString("stream", "SDR6_HOME $phase bytes=${after.bytes - before.bytes} " +
                    "underruns=${after.underruns - before.underruns} maxReadGapMs=${after.maxReadGapMs}\n")
            })
            assertEquals(PlaybackStatus.Playing, app.radio.state.value.playback.status)
            assertTrue("PCM did not advance in $phase", after.bytes > before.bytes)
            assertEquals("AudioTrack underruns in $phase", before.underruns, after.underruns)
        }
        val checkpoint = "sdr6 home test ${SystemClock.elapsedRealtimeNanos()}"
        app.module.usb.probeEvent(checkpoint)
        val beforeHome = app.module.audioCounters
        observe("visible", Lifecycle.State.RESUMED)
        assertEquals("", shell("input keyevent KEYCODE_HOME").trim())
        observe("background", Lifecycle.State.CREATED)
        assertTrue(shell("am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER " +
            "-n ${context.packageName}/fm.heterodyne.app.MainActivity").contains("Status: ok"))
        observe("returned", Lifecycle.State.RESUMED)
        assertEquals("AudioTrack underruns across both transitions", beforeHome.underruns, app.module.audioCounters.underruns)
        val journal = AtomicReference<String>()
        app.diagnostics.readJournal { journal.set(it) }
        compose.waitUntil(5_000) { journal.get() != null }
        val changes = journal.get().substringAfter(checkpoint, "")
        assertFalse("Playback restarted during Home/return", "Audio stop" in changes)
        val events = changes.lineSequence().filter { "receiver=preflight EVENT sdr6 visibility=" in it }.toList()
        assertEquals("Expected background and foreground visibility events after PCM continuity checks", 2, events.size)
        assertTrue("visibility=background" in events[0])
        assertTrue("visibility=foreground" in events[1])
        for (event in events) {
            assertTrue("state=Playing" in event)
            for (counter in listOf("observedAtMs", "pcmBytes", "iqBlocks")) {
                assertTrue("Missing or zero $counter in $event", Regex("\\b$counter=[1-9]\\d*\\b").containsMatchIn(event))
            }
            for (counter in listOf("underruns", "longPauses", "pcmQueued", "pcmDropped")) {
                assertTrue("Missing counter $counter in $event", Regex("\\b$counter=\\d+\\b").containsMatchIn(event))
            }
            assertTrue("Missing focus snapshot in $event",
                Regex("фокус=(granted|denied), громкость=\\d+\\.\\d+").containsMatchIn(event))
        }
        dispatch(RadioAction.Stop)
    }

    private fun startRadio() {
        compose.waitUntil(15_000) { app.radio.state.value.receiver.connection == Connection.Observing }
        if (app.radio.state.value.receiver.selected?.value != WizardReceiver.Sdr.kind) {
            if (app.radio.state.value.mode != ScreenMode.Parking) dispatch(RadioAction.EnterParking)
            selectReceiver(WizardReceiver.Sdr)
        }
        if (app.radio.state.value.mode == ScreenMode.Parking)
            assertEquals(Admission.Accepted, runBlocking { app.radio.dispatch(RadioAction.ExitParking) })
        assertEquals(Admission.Accepted, runBlocking { app.radio.dispatch(RadioAction.TuneFrequency(90200)) })
        compose.waitUntil(15_000) {
            val state = app.radio.state.value
            state.playback.status == PlaybackStatus.Playing && state.tuning.confirmed?.frequencyKhz == 90200
        }
    }

    private fun dispatch(action: RadioAction) = assertEquals(Admission.Accepted, runBlocking { app.radio.dispatch(action) })

    private fun selectReceiver(receiver: WizardReceiver) {
        dispatch(RadioAction.ChangeSetting(SettingChange.Receiver(ReceiverId(receiver.kind))))
        compose.waitUntil(15_000) {
            app.radio.state.value.receiver.connection == Connection.Observing &&
                app.radio.state.value.receiver.selected?.value == receiver.kind
        }
    }

    private fun openWizard() {
        if (compose.onAllNodesWithText("Мастер качества FM").fetchSemanticsNodes().isEmpty()) {
            compose.onNodeWithContentDescription("Стоянка").assertIsDisplayed().performClick()
        }
        click("Мастер качества FM")
    }

    private fun download(session: String, kind: String = "iq"): Map<String, ByteArray> {
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val output = context.contentResolver.query(collection, arrayOf("_id", "is_pending", "mime_type"), "_display_name LIKE ?",
            arrayOf("heterodyne-fm-$kind-$session-%"), null)?.use { rows ->
            assertTrue(rows.moveToFirst())
            assertEquals(0, rows.getInt(1))
            assertEquals("application/zip", rows.getString(2))
            ContentUris.withAppendedId(collection, rows.getLong(0))
        } ?: error("Missing archive")
        return context.contentResolver.openInputStream(output)?.use { input ->
            ZipInputStream(input).use { zip -> buildMap<String, ByteArray> {
                while (true) {
                    val entry = zip.nextEntry ?: break
                    put(entry.name, zip.readBytes())
                }
            } }
        } ?: error("Unreadable archive")
    }

    private fun waitText(value: String, exact: Boolean = true) = compose.waitUntil(25_000) {
        compose.onAllNodesWithText(value, substring = !exact).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitForCaptureProgress() = compose.waitUntil(25_000) {
        app.wizard.measuring && app.wizard.progressBytes > 0 &&
            compose.onAllNodesWithText("из 10 с", substring = true).fetchSemanticsNodes().isNotEmpty()
    }

    private fun click(value: String, exact: Boolean = true, first: Boolean = false) {
        val action = hasText(value, substring = !exact) and hasClickAction() and isEnabled()
        compose.waitUntil(25_000) { compose.onAllNodes(action).fetchSemanticsNodes().isNotEmpty() }
        val node = if (first) compose.onAllNodes(action)[0] else compose.onNode(action)
        runCatching { node.performScrollTo() }
        node.performClick()
    }
}
