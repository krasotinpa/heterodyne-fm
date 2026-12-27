package fm.heterodyne.app.qualitywizard

import android.Manifest
import android.content.ContentUris
import android.provider.MediaStore
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import fm.heterodyne.app.BuildConfig
import fm.heterodyne.app.MainActivity
import fm.heterodyne.app.sdr.SdrIqTune
import java.io.File
import java.time.Instant
import java.util.zip.ZipInputStream
import org.json.JSONObject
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

    @Test fun recordedSampleIsRatedRepeatedAndExportedThroughMediaStore() {
        val (session, attempt) = sample(Stage.City, interrupted = false)
        openWizard(session)
        compose.onNodeWithText("Пар на границе амплитуды", substring = true).assertDoesNotExist()
        click("Чистый звук")
        click("Станция присутствует")
        click("Узнал Станцию на слух")
        click("Сохранить оценку")
        waitText("Пар на границе амплитуды", exact = false)
        click("Повторить измерение")
        waitText("Шаг 1 из", exact = false)
        click("Экспортировать ZIP в Download")
        waitText("Download/heterodyne-fm-iq-$session", exact = false)
        val uri = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val output = context.contentResolver.query(uri, arrayOf("_id", "is_pending", "mime_type"), "_display_name LIKE ?",
            arrayOf("heterodyne-fm-iq-$session-%"), null)?.use { rows ->
            assertTrue(rows.moveToFirst())
            assertEquals(0, rows.getInt(1))
            assertEquals("application/zip", rows.getString(2))
            ContentUris.withAppendedId(uri, rows.getLong(0))
        } ?: error("Missing archive")
        val archive = context.contentResolver.openInputStream(output)?.use { input ->
            ZipInputStream(input).use { zip -> buildMap<String, ByteArray> {
                while (true) {
                    val entry = zip.nextEntry ?: break
                    put(entry.name, zip.readBytes())
                }
            } }
        } ?: error("Unreadable archive")
        val capture = archive.getValue("rx/$attempt.cu8")
        assertEquals(4_800_000, capture.size)
        assertArrayEquals(byteArrayOf(0, -1, 126, 126), capture.copyOf(4))
        val record = JSONObject(archive.getValue("session.json").toString(Charsets.UTF_8)).getJSONArray("attempts").getJSONObject(0)
        assertEquals("Repeat", record.getString("decision"))
        assertEquals(64, record.getJSONObject("capture").getString("sha256").length)
    }

    @Test fun interruptedSampleResumesAfterRecreationAndCanBeSkippedAndReopened() {
        val (session, _) = sample(Stage.Outskirts, interrupted = true)
        openWizard(session)
        compose.activityRule.scenario.recreate()
        openWizard(session)
        click("Не уверен", first = true)
        click("Сохранить оценку")
        waitText("Сохранён участок до завершения процесса приложения.")
        click("Не удалось воспроизвести условие")
        waitText("Шаг 2 из", exact = false)
    }

    private fun openWizard(session: String) {
        if (compose.onAllNodesWithText("Мастер качества FM").fetchSemanticsNodes().isEmpty()) {
            compose.onNodeWithContentDescription("Стоянка").assertIsDisplayed().performClick()
        }
        click("Мастер качества FM")
        val stage = store().load(session).stage.label
        waitText("Открыть · $stage", exact = false)
        click("Открыть · $stage", exact = false)
        waitText("Как звучал эфир?")
    }

    private fun waitText(value: String, exact: Boolean = true) = compose.waitUntil(15_000) {
        compose.onAllNodesWithText(value, substring = !exact).fetchSemanticsNodes().isNotEmpty()
    }

    private fun click(value: String, exact: Boolean = true, first: Boolean = false) {
        waitText(value, exact)
        val node = if (first) compose.onAllNodesWithText(value, substring = !exact)[0]
            else compose.onNodeWithText(value, substring = !exact)
        runCatching { node.performScrollTo() }
        node.performClick()
    }

    private fun store() = WizardStore(File(context.filesDir, "fm-quality"),
        BuildIdentity(BuildConfig.VERSION_NAME, File(context.applicationInfo.sourceDir).sha256())) { Instant.now().toString() }

    private fun sample(stage: Stage, interrupted: Boolean): Pair<String, String> {
        val store = store()
        val session = store.create(stage)
        val step = checkNotNull(session.next)
        val attempt = store.begin(session.id, step.id, 90200, 90300, Antenna.Usual, "Модельный поток", 100)
        val file = store.iqFile(session.id, attempt.id)
        if (interrupted) file.writeBytes(byteArrayOf(0, -1, 126, 126))
        else {
            val capture = IqCapture(step.bytes) { 200 }
            capture.tuned(SdrIqTune(90200, 90300, 100, 110))
            val source = ByteArray(16_384) { 126 }.apply { this[0] = 0; this[1] = -1 }
            val producer = Thread {
                var sequence = 0L
                var ongoing = true
                while (ongoing) {
                    if (capture.receivedBytes - file.length() > 200_000) Thread.yield()
                    else ongoing = capture.samples(sequence++, 120 + sequence * 34, source)
                }
            }
            val result = file.outputStream().use { out ->
                producer.start()
                capture.writeTo(out)
            }
            producer.join(5000)
            assertFalse(producer.isAlive)
            assertEquals(CaptureEnd.Complete, result.boundary.reason)
            store.complete(session.id, attempt.id, result, JSONObject())
        }
        return session.id to attempt.id
    }
}
