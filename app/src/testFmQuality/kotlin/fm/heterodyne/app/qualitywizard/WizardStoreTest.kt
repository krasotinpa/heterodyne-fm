package fm.heterodyne.app.qualitywizard

import fm.heterodyne.app.sdr.SdrIqTune
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WizardStoreTest {
    @get:Rule val folder = TemporaryFolder()
    private val identity = BuildIdentity("test", "42".repeat(32))
    private val store get() = WizardStore(folder.root, identity) { "2026-12-27T12:00:00Z" }

    @Test fun aLinkedSdrSeriesKeepsTheModuleScenarioAndOriginalAntennaAcrossReload() {
        val module = store.create(Stage.City, receiver = WizardReceiver.Module)
        val step = checkNotNull(module.next)
        val pending = store.begin(module.id, step.id, 90200, 90300, Antenna.Windshield, "model", 100)
        val source = store.rxFile(module.id, pending.id)
        source.writeText("{}\n")
        store.completeModule(module.id, pending.id, ModuleCaptureResult(120, 1, CaptureBoundary(CaptureEnd.Complete, 30120)), JSONObject())
        store.rate(module.id, pending.id, Rating(Quality.Clear, Presence.STATION, Basis.Heard))
        var complete = store.decide(module.id, pending.id, Decision.Next)
        while (complete.next != null) {
            val next = checkNotNull(complete.next)
            complete = store.skip(module.id, next.id, next.antenna, "", null)
        }
        val linked = store.create(Stage.City, module.id, WizardReceiver.Sdr, paired = true)
        val restored = store.load(linked.id)
        assertEquals(WizardReceiver.Sdr, restored.receiver)
        assertEquals(module.id, restored.pairedSessionId)
        assertEquals(module.steps, restored.steps)
        assertEquals(30, restored.next?.seconds)
        assertEquals(Antenna.Windshield, restored.pairedSteps.getValue(step.id).antenna)
        assertThrows(IllegalStateException::class.java) {
            store.begin(restored.id, step.id, 90200, 90300, Antenna.Center, "", 100)
        }
        assertThrows(IllegalStateException::class.java) { store.saveTarget(restored.id, step.id, 90400) }
        val zipBytes = ByteArrayOutputStream().also { store.export(module.id, it) }
        ZipInputStream(ByteArrayInputStream(zipBytes.toByteArray())).use { zip ->
            assertEquals("session.json", zip.nextEntry?.name)
            val document = JSONObject(zip.readBytes().toString(Charsets.UTF_8))
            assertEquals("Super Radio", document.getString("receiver"))
            assertFalse(document.has("iq_format"))
            assertEquals("rx/${pending.id}.jsonl", zip.nextEntry?.name)
            assertEquals("{}\n", zip.readBytes().toString(Charsets.UTF_8))
        }
    }

    @Test fun aMissingFirstRepeatCannotOverrideTheFrequencyFromALaterPairedRepeat() {
        val source = store.create(Stage.City, receiver = WizardReceiver.Module)
        val first = checkNotNull(source.next)
        val second = checkNotNull(store.skip(source.id, first.id, Antenna.Usual, "", null).next)
        val attempt = store.begin(source.id, second.id, 90200, 90300, Antenna.Other, "Model position", 100)
        store.rxFile(source.id, attempt.id).writeText("{}\n")
        store.completeModule(source.id, attempt.id, ModuleCaptureResult(120, 1, CaptureBoundary(CaptureEnd.Complete, 30120)), JSONObject())
        store.rate(source.id, attempt.id, Rating(Quality.Clear, Presence.STATION, Basis.Heard))
        var module = store.decide(source.id, attempt.id, Decision.Next)
        while (module.next != null) {
            val next = checkNotNull(module.next)
            module = store.skip(module.id, next.id, next.antenna, "", null)
        }
        val linked = store.create(Stage.City, module.id, WizardReceiver.Sdr, paired = true)
        assertEquals("Model position", linked.pairedSteps.getValue(second.id).note)
        assertThrows(IllegalStateException::class.java) {
            store.begin(linked.id, first.id, 90200, 90400, Antenna.Usual, "", 100)
        }
        val afterSkip = store.skip(linked.id, first.id, Antenna.Usual, "", 90300)
        store.skip(linked.id, checkNotNull(afterSkip.next).id, Antenna.Other, "", 90300)
        assertEquals(module.attempts, store.load(module.id).attempts)
    }

    @Test fun moduleMetadataWriteFailurePreservesRxAndRecoversTheOriginalAttempt() {
        val session = store.create(Stage.City, receiver = WizardReceiver.Module)
        val attempt = store.begin(session.id, checkNotNull(session.next).id, 90200, 90300, Antenna.Usual, "", 100)
        val rx = store.rxFile(session.id, attempt.id)
        val raw = """{"phase":"Confirmation","confirmed_khz":90300,"elapsed_ms":120}""" + "\n"
        rx.writeText(raw)
        val blocked = checkNotNull(rx.parentFile).resolve("session.json.new")
        assertTrue(blocked.mkdir())
        val result = ModuleCaptureResult(120, 1, CaptureBoundary(CaptureEnd.Complete, 30120))
        assertThrows(java.io.IOException::class.java) { store.completeModule(session.id, attempt.id, result, JSONObject()) }
        assertEquals(raw, rx.readText())
        assertEquals(attempt.id, store.load(session.id).pending?.id)
        assertTrue(blocked.delete())
        assertEquals(CaptureEnd.ProcessInterrupted, store.load(session.id, recover = true).pending?.boundary)
    }

    @Test fun resumesPendingAttemptRetainsOriginalOnRepeatAndExportsOneVerifiedArchive() {
        val started = store.create(Stage.City)
        val step = checkNotNull(started.next)
        val pending = store.begin(started.id, step.id, 90200, 90300, Antenna.Usual, "", 100)
        val raw = byteArrayOf(123, 124, 125, 126)
        store.checkpoint(started.id, pending.id, SdrIqTune(90200, 90300, 110, 125), IqBlock(21, 152),
            "2026-12-27T12:00:00Z", 100)
        store.iqFile(started.id, pending.id).writeBytes(raw)
        val recovered = store.load(started.id, recover = true)
        assertEquals(CaptureEnd.ProcessInterrupted, recovered.pending?.boundary)
        assertEquals(4L, recovered.pending?.bytes)
        val rating = Rating(Quality.Unsure, Presence.STATION, Basis.Recognized)
        store.rate(started.id, pending.id, rating)
        assertThrows(IllegalStateException::class.java) {
            store.rate(started.id, pending.id, Rating(Quality.Clear, Presence.STATION, Basis.Recognized))
        }
        val repeated = store.decide(started.id, pending.id, Decision.Repeat)
        assertEquals(step.id, repeated.next?.id)
        assertEquals(Presence.UNKNOWN, repeated.attempts.single().rating?.presence)
        assertArrayEquals(raw, store.iqFile(started.id, pending.id).readBytes())

        val next = store.begin(started.id, step.id, 90400, 90300, Antenna.Usual, "", 200)
        val result = CaptureResult(0, null, SdrIqTune(90400, 90300, 210, 220), null, null,
            CaptureBoundary(CaptureEnd.UsbFailure, 230))
        val completed = store.complete(started.id, next.id, result, JSONObject())
        assertEquals(next.id, completed.pending?.id)
        val rated = store.rate(started.id, next.id, rating)
        assertEquals(Presence.UNKNOWN, rated.pending?.rating?.presence)
        val skipped = store.decide(started.id, next.id, Decision.Skip)
        assertEquals(2, skipped.attempts.size)
        assertEquals(2, skipped.next?.repeat)

        val output = ByteArrayOutputStream()
        store.export(started.id, output)
        val members = mutableMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(output.toByteArray())).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                members[entry.name] = zip.readBytes()
            }
        }
        assertEquals(setOf("session.json", "rx/${pending.id}.cu8"), members.keys)
        assertArrayEquals(raw, members["rx/${pending.id}.cu8"])
        val document = JSONObject(members.getValue("session.json").toString(Charsets.UTF_8))
        assertEquals(FORMAT_VERSION, document.getInt("format_version"))
        assertEquals(started.id, document.getString("session_id"))
        val first = document.getJSONArray("attempts").getJSONObject(0)
        val recoveredCapture = first.getJSONObject("capture")
        assertEquals(90300, recoveredCapture.getInt("confirmed_khz"))
        assertEquals(152, recoveredCapture.getJSONObject("first_block").getInt("elapsed_ms"))
        assertEquals("b492942e4067c9653efda9ca101acdddd73f5dd6dd93d2942bbaac00fe353814", first.getJSONObject("capture").getString("sha256"))
        assertEquals(identity.sha256, first.getJSONObject("apk").getString("sha256"))
        val followUp = store.create(Stage.Outskirts, started.id)
        assertNotEquals(started.id, followUp.id)
        assertEquals(90300, followUp.frequencies[Condition.Strong.name])
        assertEquals(started.steps, followUp.steps)
    }

    @Test fun failedAssessmentWriteKeepsTheOriginalAttemptAndItsCheckpointAfterReopening() {
        val session = store.create(Stage.City)
        val step = checkNotNull(session.next)
        val attempt = store.begin(session.id, step.id, 90200, 90300, Antenna.Usual, "", 100)
        val tune = SdrIqTune(90200, 90300, 110, 125)
        store.checkpoint(session.id, attempt.id, tune, IqBlock(21, 152), "2026-12-27T12:00:00Z", 100)
        val iq = store.iqFile(session.id, attempt.id)
        iq.writeBytes(byteArrayOf(123, 124, 125, 126))
        store.complete(session.id, attempt.id, CaptureResult(0, null, tune, null, null,
            CaptureBoundary(CaptureEnd.StorageFailure, 200)), JSONObject())
        val temporary = checkNotNull(iq.parentFile).resolve("session.json.new")
        assertTrue(temporary.mkdir())
        val rating = Rating(Quality.Clear, Presence.STATION, Basis.Recognized)
        assertThrows(java.io.IOException::class.java) { store.rate(session.id, attempt.id, rating) }
        val reopened = checkNotNull(store.load(session.id, recover = true).pending)
        assertEquals(attempt.id, reopened.id)
        assertNull(reopened.rating)
        assertEquals(CaptureEnd.StorageFailure, reopened.boundary)
        assertTrue(temporary.delete())
        assertEquals(rating, store.rate(session.id, attempt.id, rating).pending?.rating)
        val output = ByteArrayOutputStream()
        store.export(session.id, output)
        ZipInputStream(ByteArrayInputStream(output.toByteArray())).use { zip ->
            assertEquals("session.json", zip.nextEntry?.name)
            val capture = JSONObject(zip.readBytes().toString(Charsets.UTF_8)).getJSONArray("attempts")
                .getJSONObject(0).getJSONObject("capture")
            assertEquals(152, capture.getJSONObject("first_block").getInt("elapsed_ms"))
        }
        assertArrayEquals(byteArrayOf(123, 124, 125, 126), iq.readBytes())
    }

    @Test fun staleStepOrAttemptCannotOverwriteACompletedOrDifferentSession() {
        val one = store.create(Stage.City)
        val two = store.create(Stage.Outskirts)
        val step = checkNotNull(one.next)
        val afterSkip = store.skip(one.id, step.id, Antenna.Usual, "", null)
        assertNotEquals(step, afterSkip.next)
        assertThrows(IllegalStateException::class.java) { store.begin(one.id, step.id, 90200, 90300, Antenna.Usual, "", 0) }
        val attempt = store.begin(two.id, step.id, 90200, 90300, Antenna.Usual, "", 0)
        assertThrows(IllegalStateException::class.java) { store.decide(one.id, attempt.id, Decision.Skip) }
        assertEquals(attempt.id, store.load(two.id).pending?.id)
        assertEquals(step.id, store.reopen(one.id, step.id).next?.id)
    }
}
